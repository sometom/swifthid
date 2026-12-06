package com.example.hid

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHidDevice
import android.bluetooth.BluetoothHidDeviceAppSdpSettings
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException

/**
 * Pure Android-framework (API 28+) BluetoothHidDevice controller for Windows, Linux & Android hosts.
 */
class BluetoothHidMouseController(
    context: Context,
    private val getLastConnectedAddress: () -> String?,
    private val onHostConnectedCallback: (String) -> Unit
) {
    private val appContext = context.applicationContext
    private val bluetoothManager =
        appContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private val hidExecutor = Executors.newSingleThreadExecutor()
    private val accumulator = HidReportAccumulator()
    private val mouseBuf5 = ByteArray(5)
    private val bootBuf3 = ByteArray(3)
    private val consumerBuf1 = ByteArray(1)

    @Volatile
    var currentState: ConnectionState = ConnectionState.BluetoothDisabled
        private set

    var onStateChanged: ((ConnectionState) -> Unit)? = null
        set(value) {
            field = value
            value?.invoke(currentState)
        }

    @Volatile private var hidDevice: BluetoothHidDevice? = null
    @Volatile private var connectedDevice: BluetoothDevice? = null
    @Volatile private var pendingConnectAddress: String? = null
    @Volatile private var isAppRegistered = false
    @Volatile private var proxyAcquireInFlight = false
    @Volatile private var appRegisterInFlight = false
    @Volatile private var triedComboFallback = false
    @Volatile private var isBootProtocol = false
    @Volatile private var currentButtons = 0
    @Volatile private var currentConsumerKeys = 0
    @Volatile private var userRequestedDisconnect = false
    @Volatile
    internal var isPausedForBackground = false
        private set

    private var receiverRegistered = false
    private var connectTimeoutRunnable: Runnable? = null
    private var readinessWatchdogRunnable: Runnable? = null

    private fun currentAdapter(): BluetoothAdapter? = bluetoothManager?.adapter

    private val bluetoothReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            when (intent?.action) {
                BluetoothAdapter.ACTION_STATE_CHANGED -> {
                    val btState = intent.getIntExtra(
                        BluetoothAdapter.EXTRA_STATE,
                        BluetoothAdapter.ERROR
                    )
                    if (btState == BluetoothAdapter.STATE_OFF ||
                        btState == BluetoothAdapter.STATE_TURNING_OFF
                    ) {
                        isPausedForBackground = false
                        teardownHidProxy()
                        publishState(ConnectionState.BluetoothDisabled)
                    } else if (btState == BluetoothAdapter.STATE_ON && !isPausedForBackground) {
                        refreshAndEnsureInitialized()
                    }
                }
                BluetoothDevice.ACTION_BOND_STATE_CHANGED -> {
                    if (!isPausedForBackground &&
                        (currentState is ConnectionState.ReadyDisconnected ||
                            currentState is ConnectionState.Error)
                    ) {
                        publishReadyState()
                    }
                }
            }
        }
    }

    private fun publishState(next: ConnectionState) {
        currentState = next
        if (Looper.myLooper() == Looper.getMainLooper()) {
            onStateChanged?.invoke(next)
        } else {
            mainHandler.post { onStateChanged?.invoke(currentState) }
        }
    }

    private fun publishError(message: String) {
        publishState(ConnectionState.Error(message = message, bondedHosts = loadBondedHosts()))
    }

    private fun resetSession(clearHost: Boolean = true) {
        if (clearHost) connectedDevice = null
        pendingConnectAddress = null
        isBootProtocol = false
        currentButtons = 0
        currentConsumerKeys = 0
        accumulator.reset()
    }

    fun start() {
        if (!receiverRegistered) {
            val filter = IntentFilter().apply {
                addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
                addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                appContext.registerReceiver(bluetoothReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                appContext.registerReceiver(bluetoothReceiver, filter)
            }
            receiverRegistered = true
        }
        refreshAndEnsureInitialized()
    }

    fun refreshAndEnsureInitialized(clearError: Boolean = false) {
        isPausedForBackground = false
        val adapter = currentAdapter()
        if (adapter == null ||
            !appContext.packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH)
        ) {
            publishState(ConnectionState.Unsupported("This device does not support Bluetooth hardware."))
            return
        }
        if (!hasConnectPermission()) {
            publishState(ConnectionState.PermissionRequired)
            return
        }
        if (!isBluetoothEnabled(adapter)) {
            teardownHidProxy()
            publishState(ConnectionState.BluetoothDisabled)
            return
        }

        if (currentState is ConnectionState.BluetoothDisabled ||
            currentState is ConnectionState.PermissionRequired ||
            currentState is ConnectionState.Unsupported ||
            (clearError && currentState is ConnectionState.Error)
        ) {
            publishReadyState()
        }

        val deviceProxy = hidDevice
        if (deviceProxy == null) {
            if (!proxyAcquireInFlight) {
                acquireHidProfileProxy(adapter)
            }
            return
        }
        if (!isAppRegistered) {
            if (!appRegisterInFlight) {
                triedComboFallback = false
                registerHidApp(useComboFallback = false)
            }
            return
        }

        val currentConnected = connectedDevice
        if (currentConnected != null) {
            val linkState = try {
                deviceProxy.getConnectionState(currentConnected)
            } catch (_: SecurityException) {
                BluetoothProfile.STATE_CONNECTED
            }
            if (linkState == BluetoothProfile.STATE_CONNECTED) {
                if (currentState !is ConnectionState.Connected) {
                    publishState(
                        ConnectionState.Connected(
                            safeDeviceName(currentConnected),
                            currentConnected.address
                        )
                    )
                }
                return
            } else {
                resetSession()
            }
        }

        val activeDevice = try {
            deviceProxy.connectedDevices.firstOrNull()
        } catch (_: SecurityException) {
            null
        }
        if (activeDevice != null) {
            resetSession()
            connectedDevice = activeDevice
            onHostConnectedCallback(activeDevice.address)
            publishState(ConnectionState.Connected(safeDeviceName(activeDevice), activeDevice.address))
        } else if (currentState !is ConnectionState.Connecting &&
            (clearError || currentState !is ConnectionState.Error)
        ) {
            publishReadyState()
        }
    }

    fun hasConnectPermission(): Boolean {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            appContext.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) ==
            PackageManager.PERMISSION_GRANTED
    }

    @SuppressLint("MissingPermission")
    private fun isBluetoothEnabled(adapter: BluetoothAdapter): Boolean {
        return try {
            adapter.isEnabled
        } catch (_: SecurityException) {
            false
        }
    }

    private val hidProfileListener = object : BluetoothProfile.ServiceListener {
        override fun onServiceConnected(profile: Int, proxy: BluetoothProfile?) {
            if (profile == BluetoothProfile.HID_DEVICE && proxy is BluetoothHidDevice) {
                proxyAcquireInFlight = false
                if (isPausedForBackground) {
                    cancelReadinessWatchdog()
                    currentAdapter()?.closeProfileProxy(BluetoothProfile.HID_DEVICE, proxy)
                    return
                }
                hidDevice = proxy
                triedComboFallback = false
                registerHidApp(useComboFallback = false)
            }
        }

        override fun onServiceDisconnected(profile: Int) {
            if (profile == BluetoothProfile.HID_DEVICE) {
                proxyAcquireInFlight = false
                appRegisterInFlight = false
                cancelConnectTimeout()
                cancelReadinessWatchdog()
                hidDevice = null
                isAppRegistered = false
                resetSession()
                if (!isPausedForBackground) {
                    refreshAndEnsureInitialized()
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun acquireHidProfileProxy(adapter: BluetoothAdapter) {
        proxyAcquireInFlight = true
        scheduleReadinessWatchdog()
        val ok = try {
            adapter.getProfileProxy(appContext, hidProfileListener, BluetoothProfile.HID_DEVICE)
        } catch (_: SecurityException) {
            false
        }
        if (!ok) {
            proxyAcquireInFlight = false
            cancelReadinessWatchdog()
            publishState(
                ConnectionState.Unsupported(
                    "Bluetooth HID Device profile is not enabled on this phone's ROM."
                )
            )
        }
    }

    internal val hidAppCallback = object : BluetoothHidDevice.Callback() {
        override fun onAppStatusChanged(pluggedDevice: BluetoothDevice?, registered: Boolean) {
            appRegisterInFlight = false
            isAppRegistered = registered
            val deviceProxy = hidDevice ?: return
            if (!registered) {
                cancelConnectTimeout()
                resetSession()
                if (!triedComboFallback && !isPausedForBackground &&
                    currentAdapter()?.isEnabled == true && hasConnectPermission()
                ) {
                    triedComboFallback = true
                    mainHandler.post { registerHidApp(useComboFallback = true) }
                    return
                }
                cancelReadinessWatchdog()
                if (!isPausedForBackground &&
                    currentAdapter()?.isEnabled == true &&
                    hasConnectPermission()
                ) {
                    publishError(
                        "Bluetooth HID registration failed. Disable battery restrictions for SwiftHID, close competing BT remote apps, and tap here to retry."
                    )
                }
                return
            }

            cancelReadinessWatchdog()
            triedComboFallback = false
            val activeDevice = deviceProxy.connectedDevices.firstOrNull()
                ?: pluggedDevice?.takeIf {
                    deviceProxy.getConnectionState(it) == BluetoothProfile.STATE_CONNECTED
                }
            if (activeDevice != null) {
                resetSession()
                connectedDevice = activeDevice
                onHostConnectedCallback(activeDevice.address)
                publishState(ConnectionState.Connected(safeDeviceName(activeDevice), activeDevice.address))
            } else {
                val queuedAddress = pendingConnectAddress
                if (queuedAddress != null) {
                    mainHandler.post { connect(queuedAddress) }
                } else {
                    publishReadyState()
                }
            }
        }

        override fun onConnectionStateChanged(device: BluetoothDevice?, state: Int) {
            if (device == null) return
            when (state) {
                BluetoothProfile.STATE_CONNECTING -> {
                    cancelReadinessWatchdog()
                    userRequestedDisconnect = false
                    pendingConnectAddress = device.address
                    val hostName = safeDeviceName(device)
                    scheduleConnectTimeout(device.address, hostName)
                    publishState(ConnectionState.Connecting(hostName, device.address))
                }
                BluetoothProfile.STATE_CONNECTED -> {
                    cancelConnectTimeout()
                    cancelReadinessWatchdog()
                    if (userRequestedDisconnect &&
                        pendingConnectAddress == null &&
                        connectedDevice == null
                    ) {
                        val proxy = hidDevice
                        if (proxy != null && hasConnectPermission()) {
                            dispatchHidWork {
                                try {
                                    proxy.disconnect(device)
                                } catch (_: SecurityException) {
                                    // Ignored
                                }
                            }
                        }
                        publishReadyState()
                        return
                    }
                    userRequestedDisconnect = false
                    resetSession()
                    connectedDevice = device
                    val hostName = safeDeviceName(device)
                    onHostConnectedCallback(device.address)
                    publishState(ConnectionState.Connected(hostName, device.address))
                }
                BluetoothProfile.STATE_DISCONNECTED -> {
                    val matched = connectedDevice?.address == device.address ||
                        pendingConnectAddress == device.address
                    val wasConnectingThisHost = connectedDevice == null &&
                        pendingConnectAddress == device.address &&
                        !userRequestedDisconnect
                    userRequestedDisconnect = false

                    if (matched) {
                        cancelConnectTimeout()
                        resetSession()
                        if (wasConnectingThisHost) {
                            publishError(
                                "Could not open HID link with ${safeDeviceName(device)}. On Windows & Linux, forget old pairings on both PC & Phone, keep SwiftHID open while pairing (Windows 11: Advanced discovery), then tap Connect."
                            )
                        } else {
                            publishReadyState()
                        }
                    } else if (currentState is ConnectionState.Connecting) {
                        cancelConnectTimeout()
                        resetSession()
                        publishReadyState()
                    }
                }
            }
        }

        override fun onGetReport(device: BluetoothDevice?, type: Byte, id: Byte, bufferSize: Int) {
            val deviceProxy = hidDevice ?: return
            if (device == null || !hasConnectPermission()) return
            if (type != BluetoothHidDevice.REPORT_TYPE_INPUT) {
                deviceProxy.reportError(device, BluetoothHidDevice.ERROR_RSP_UNSUPPORTED_REQ)
                return
            }
            if (isBootProtocol) {
                deviceProxy.replyReport(
                    device,
                    type,
                    id,
                    HidReportAccumulator.encodeMouseReport(currentButtons, 0, 0, 0, 0, bootMode = true)
                )
                return
            }
            when (id.toInt()) {
                HidMouseDescriptor.REPORT_ID_MOUSE,
                HidMouseDescriptor.REPORT_ID_BOOT -> deviceProxy.replyReport(
                    device,
                    type,
                    HidMouseDescriptor.REPORT_ID_MOUSE.toByte(),
                    HidReportAccumulator.encodeMouseReport(currentButtons, 0, 0, 0, 0, bootMode = false)
                )
                HidMouseDescriptor.REPORT_ID_CONSUMER -> deviceProxy.replyReport(
                    device,
                    type,
                    HidMouseDescriptor.REPORT_ID_CONSUMER.toByte(),
                    HidReportAccumulator.encodeConsumerReport(currentConsumerKeys)
                )
                else -> deviceProxy.reportError(device, BluetoothHidDevice.ERROR_RSP_INVALID_RPT_ID)
            }
        }

        override fun onSetReport(device: BluetoothDevice?, type: Byte, id: Byte, data: ByteArray?) {
            val deviceProxy = hidDevice ?: return
            if (device != null && hasConnectPermission()) {
                deviceProxy.reportError(device, BluetoothHidDevice.ERROR_RSP_SUCCESS)
            }
        }

        override fun onSetProtocol(device: BluetoothDevice?, protocol: Byte) {
            isBootProtocol = (protocol.toInt() == HidMouseDescriptor.PROTOCOL_BOOT_MODE)
        }

        override fun onVirtualCableUnplug(device: BluetoothDevice?) {
            if (device != null && connectedDevice?.address == device.address) {
                resetSession()
                publishReadyState()
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun registerHidApp(useComboFallback: Boolean = false) {
        val deviceProxy = hidDevice ?: return
        if (!hasConnectPermission()) {
            publishState(ConnectionState.PermissionRequired)
            return
        }
        appRegisterInFlight = true
        scheduleReadinessWatchdog()

        val subclass = if (useComboFallback) {
            BluetoothHidDevice.SUBCLASS1_COMBO
        } else {
            BluetoothHidDevice.SUBCLASS1_MOUSE
        }
        val sdpSettings = BluetoothHidDeviceAppSdpSettings(
            "SwiftHID Mouse",
            "Wireless Mouse & Media Remote",
            "SwiftHID",
            subclass,
            HidMouseDescriptor.REPORT_DESCRIPTOR
        )

        val initiated = try {
            deviceProxy.registerApp(sdpSettings, null, null, hidExecutor, hidAppCallback)
        } catch (_: SecurityException) {
            appRegisterInFlight = false
            cancelReadinessWatchdog()
            publishState(ConnectionState.PermissionRequired)
            return
        }

        if (!initiated) {
            appRegisterInFlight = false
            if (!useComboFallback && !triedComboFallback) {
                triedComboFallback = true
                registerHidApp(useComboFallback = true)
            } else {
                cancelReadinessWatchdog()
                publishError(
                    "Bluetooth HID profile is busy. Close other BT remote apps, toggle Bluetooth, and tap here to retry."
                )
            }
        }
    }

    @SuppressLint("MissingPermission")
    fun connect(hostAddress: String) {
        isPausedForBackground = false
        val adapter = currentAdapter() ?: return
        if (!hasConnectPermission()) {
            publishState(ConnectionState.PermissionRequired)
            return
        }
        val deviceProxy = hidDevice ?: run {
            if (currentState !is ConnectionState.Unsupported) {
                pendingConnectAddress = hostAddress
                refreshAndEnsureInitialized(clearError = true)
            }
            return
        }
        if (!isAppRegistered) {
            pendingConnectAddress = hostAddress
            if (!appRegisterInFlight) {
                triedComboFallback = false
                registerHidApp(useComboFallback = false)
            }
            return
        }

        val target = try {
            adapter.bondedDevices?.firstOrNull { it.address == hostAddress }
                ?: adapter.getRemoteDevice(hostAddress)
        } catch (_: IllegalArgumentException) {
            null
        } catch (_: SecurityException) {
            publishState(ConnectionState.PermissionRequired)
            return
        } ?: return

        val hostName = safeDeviceName(target)
        val targetType = try {
            target.type
        } catch (_: SecurityException) {
            BluetoothDevice.DEVICE_TYPE_UNKNOWN
        }
        if (targetType == BluetoothDevice.DEVICE_TYPE_LE) {
            publishError(
                "$hostName is paired over Bluetooth LE only. Forget it on both PC & Phone, keep SwiftHID open while pairing in system Bluetooth Settings, then connect."
            )
            return
        }

        val existingState = try {
            deviceProxy.getConnectionState(target)
        } catch (_: SecurityException) {
            publishState(ConnectionState.PermissionRequired)
            return
        }
        if (existingState == BluetoothProfile.STATE_CONNECTED) {
            cancelConnectTimeout()
            cancelReadinessWatchdog()
            userRequestedDisconnect = false
            resetSession()
            connectedDevice = target
            onHostConnectedCallback(target.address)
            publishState(ConnectionState.Connected(hostName, target.address))
            return
        }

        cancelReadinessWatchdog()
        userRequestedDisconnect = false
        pendingConnectAddress = target.address
        scheduleConnectTimeout(target.address, hostName)
        publishState(ConnectionState.Connecting(hostName, target.address))
        if (existingState == BluetoothProfile.STATE_CONNECTING) return

        val started = try {
            deviceProxy.connect(target)
        } catch (_: SecurityException) {
            cancelConnectTimeout()
            pendingConnectAddress = null
            publishState(ConnectionState.PermissionRequired)
            return
        }
        if (!started) {
            cancelConnectTimeout()
            pendingConnectAddress = null
            publishError(
                "Unable to connect to $hostName. Forget old pairings on both PC & Phone, keep SwiftHID open while pairing, then tap Connect."
            )
        }
    }

    @SuppressLint("MissingPermission")
    fun disconnect() {
        cancelConnectTimeout()
        val deviceProxy = hidDevice
        val active = connectedDevice
        if (active == null) {
            val pendingAddr = pendingConnectAddress
                ?: (currentState as? ConnectionState.Connecting)?.hostAddress
            userRequestedDisconnect = (pendingAddr != null)
            resetSession()
            if (deviceProxy != null && pendingAddr != null && hasConnectPermission()) {
                val target = try {
                    currentAdapter()?.getRemoteDevice(pendingAddr)
                } catch (_: Exception) {
                    null
                }
                if (target != null) {
                    dispatchHidWork {
                        try {
                            deviceProxy.disconnect(target)
                        } catch (_: SecurityException) {
                            // Ignored
                        }
                    }
                }
            }
            if (currentState !is ConnectionState.BluetoothDisabled &&
                currentState !is ConnectionState.PermissionRequired &&
                currentState !is ConnectionState.Unsupported
            ) {
                publishReadyState()
            }
            return
        }

        if (deviceProxy == null || !hasConnectPermission()) {
            resetSession()
            if (currentState !is ConnectionState.BluetoothDisabled &&
                currentState !is ConnectionState.PermissionRequired &&
                currentState !is ConnectionState.Unsupported
            ) {
                publishReadyState()
            }
            return
        }

        userRequestedDisconnect = true
        val needButtonReset = currentButtons != 0
        val needConsumerReset = currentConsumerKeys != 0
        currentButtons = 0
        currentConsumerKeys = 0
        dispatchHidWork {
            if (needButtonReset) sendMouseReportOnWorker(0, 0, 0, 0, 0)
            if (needConsumerReset) sendConsumerReportOnWorker(0)
            try {
                deviceProxy.disconnect(active)
            } catch (_: SecurityException) {
                // Ignored
            }
        }
    }

    fun pauseIfDisconnected(): Boolean {
        if (connectedDevice != null ||
            currentState is ConnectionState.Connected ||
            currentState is ConnectionState.Connecting
        ) {
            return false
        }
        isPausedForBackground = true
        teardownHidProxy()
        return true
    }

    fun resetMotionAccumulator() = accumulator.reset()

    fun movePointer(dx: Float, dy: Float) {
        if (!accumulator.consumeMoveStep(dx, dy)) return
        sendMouseMotion(accumulator.consumedX, accumulator.consumedY, 0, 0)
    }

    fun scroll(dWheel: Float, dPan: Float) {
        if (!accumulator.consumeScrollStep(dWheel, dPan)) return
        sendMouseMotion(0, 0, accumulator.consumedWheel, accumulator.consumedPan)
    }

    fun setButtonPressed(buttonMask: Int, pressed: Boolean) {
        val next = if (pressed) currentButtons or buttonMask else currentButtons and buttonMask.inv()
        if (next == currentButtons) return
        currentButtons = next
        dispatchHidWork { sendMouseReportOnWorker(next, 0, 0, 0, 0) }
    }

    fun clickButton(buttonMask: Int) {
        val prev = currentButtons
        val pressed = prev or buttonMask
        val released = prev and buttonMask.inv()
        currentButtons = released
        dispatchHidWork {
            sendMouseReportOnWorker(pressed, 0, 0, 0, 0)
            sendMouseReportOnWorker(released, 0, 0, 0, 0)
        }
    }

    fun setConsumerKeyPressed(keyMask: Int, pressed: Boolean) {
        val next = if (pressed) currentConsumerKeys or keyMask else currentConsumerKeys and keyMask.inv()
        if (next == currentConsumerKeys) return
        currentConsumerKeys = next
        dispatchHidWork { sendConsumerReportOnWorker(next) }
    }

    fun clickConsumerKey(keyMask: Int) {
        val prev = currentConsumerKeys
        val pressed = prev or keyMask
        val released = prev and keyMask.inv()
        currentConsumerKeys = released
        dispatchHidWork {
            sendConsumerReportOnWorker(pressed)
            sendConsumerReportOnWorker(released)
        }
    }

    fun releaseAllHeldInputs() {
        if (currentButtons != 0) {
            currentButtons = 0
            dispatchHidWork { sendMouseReportOnWorker(0, 0, 0, 0, 0) }
        }
        if (currentConsumerKeys != 0) {
            currentConsumerKeys = 0
            dispatchHidWork { sendConsumerReportOnWorker(0) }
        }
    }

    private inline fun dispatchHidWork(crossinline block: () -> Unit) {
        if (hidExecutor.isShutdown) return
        try {
            hidExecutor.execute { block() }
        } catch (_: RejectedExecutionException) {
            // Ignored
        }
    }

    private fun sendMouseMotion(dx: Int, dy: Int, wheel: Int, pan: Int) {
        val buttons = currentButtons
        dispatchHidWork {
            var rx = dx
            var ry = dy
            var rw = wheel
            var rp = pan
            while (rx != 0 || ry != 0 || rw != 0 || rp != 0) {
                val sx = rx.coerceIn(-HidReportAccumulator.MAX_DELTA, HidReportAccumulator.MAX_DELTA)
                val sy = ry.coerceIn(-HidReportAccumulator.MAX_DELTA, HidReportAccumulator.MAX_DELTA)
                val sw = rw.coerceIn(-HidReportAccumulator.MAX_DELTA, HidReportAccumulator.MAX_DELTA)
                val sp = rp.coerceIn(-HidReportAccumulator.MAX_DELTA, HidReportAccumulator.MAX_DELTA)
                if (!sendMouseReportOnWorker(buttons, sx, sy, sw, sp)) break
                rx -= sx
                ry -= sy
                rw -= sw
                rp -= sp
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun sendMouseReportOnWorker(buttons: Int, dx: Int, dy: Int, wheel: Int, pan: Int): Boolean {
        val deviceProxy = hidDevice ?: return false
        val host = connectedDevice ?: return false
        if (!hasConnectPermission()) return false

        val boot = isBootProtocol
        val reportId = if (boot) HidMouseDescriptor.REPORT_ID_BOOT else HidMouseDescriptor.REPORT_ID_MOUSE
        val payload = if (boot) bootBuf3 else mouseBuf5
        HidReportAccumulator.encodeMouseReportInto(payload, buttons, dx, dy, wheel, pan, boot)
        return try {
            deviceProxy.sendReport(host, reportId, payload)
        } catch (_: SecurityException) {
            false
        }
    }

    @SuppressLint("MissingPermission")
    private fun sendConsumerReportOnWorker(consumerMask: Int) {
        val deviceProxy = hidDevice ?: return
        val host = connectedDevice ?: return
        if (!hasConnectPermission() || isBootProtocol) return

        HidReportAccumulator.encodeConsumerReportInto(consumerBuf1, consumerMask)
        try {
            deviceProxy.sendReport(host, HidMouseDescriptor.REPORT_ID_CONSUMER, consumerBuf1)
        } catch (_: SecurityException) {
            // Ignored
        }
    }

    @SuppressLint("MissingPermission")
    fun loadBondedHosts(): List<BondedHost> {
        val adapter = currentAdapter() ?: return emptyList()
        if (!hasConnectPermission()) return emptyList()
        val lastAddress = getLastConnectedAddress()

        val devices = try {
            adapter.bondedDevices.orEmpty()
        } catch (_: SecurityException) {
            emptySet()
        }

        val list = ArrayList<BondedHost>(devices.size)
        for (device in devices) {
            val type = try {
                device.type
            } catch (_: SecurityException) {
                BluetoothDevice.DEVICE_TYPE_UNKNOWN
            }
            if (type == BluetoothDevice.DEVICE_TYPE_LE) continue
            list.add(
                BondedHost(
                    name = safeDeviceName(device),
                    address = device.address,
                    category = classifyDevice(device),
                    isLastConnected = device.address == lastAddress
                )
            )
        }
        list.sortWith { a, b ->
            if (a.isLastConnected != b.isLastConnected) {
                if (a.isLastConnected) -1 else 1
            } else if (a.category != b.category) {
                a.category.ordinal.compareTo(b.category.ordinal)
            } else {
                a.name.compareTo(b.name, ignoreCase = true)
            }
        }
        return list
    }

    private fun publishReadyState() {
        val hosts = loadBondedHosts()
        val preferred = hosts.firstOrNull { it.isLastConnected } ?: hosts.singleOrNull()
        publishState(ConnectionState.ReadyDisconnected(bondedHosts = hosts, preferredHost = preferred))
    }

    @SuppressLint("MissingPermission")
    private fun safeDeviceName(device: BluetoothDevice): String {
        return try {
            device.name?.takeIf { it.isNotBlank() } ?: device.address
        } catch (_: SecurityException) {
            device.address
        }
    }

    @SuppressLint("MissingPermission")
    private fun classifyDevice(device: BluetoothDevice): HostCategory {
        val majorClass = try {
            device.bluetoothClass?.majorDeviceClass
        } catch (_: SecurityException) {
            null
        }
        return when (majorClass) {
            BluetoothClass.Device.Major.COMPUTER -> HostCategory.COMPUTER
            BluetoothClass.Device.Major.PHONE -> HostCategory.PHONE_OR_TABLET
            else -> HostCategory.OTHER
        }
    }

    @SuppressLint("MissingPermission")
    private fun scheduleConnectTimeout(hostAddress: String, hostName: String) {
        cancelConnectTimeout()
        val runnable = Runnable {
            connectTimeoutRunnable = null
            if (connectedDevice == null && pendingConnectAddress == hostAddress) {
                userRequestedDisconnect = true
                resetSession()
                val proxy = hidDevice
                val adapter = currentAdapter()
                if (proxy != null && adapter != null && hasConnectPermission()) {
                    val target = try {
                        adapter.getRemoteDevice(hostAddress)
                    } catch (_: Exception) {
                        null
                    }
                    if (target != null) {
                        dispatchHidWork {
                            try {
                                proxy.disconnect(target)
                            } catch (_: SecurityException) {
                                // Ignored
                            }
                        }
                    }
                }
                publishError(
                    "Connection to $hostName timed out. Forget old pairings on both PC & Phone, keep SwiftHID open while pairing, then tap Connect."
                )
            }
        }
        connectTimeoutRunnable = runnable
        mainHandler.postDelayed(runnable, CONNECT_TIMEOUT_MS)
    }

    private fun cancelConnectTimeout() {
        connectTimeoutRunnable?.let { mainHandler.removeCallbacks(it) }
        connectTimeoutRunnable = null
    }

    private fun scheduleReadinessWatchdog() {
        cancelReadinessWatchdog()
        val runnable = Runnable {
            readinessWatchdogRunnable = null
            if (isPausedForBackground || !hasConnectPermission()) return@Runnable
            if (currentAdapter()?.isEnabled != true) return@Runnable
            if (currentState is ConnectionState.Connecting || currentState is ConnectionState.Connected) {
                return@Runnable
            }
            if (hidDevice == null) {
                proxyAcquireInFlight = false
                publishState(
                    ConnectionState.Unsupported(
                        "Bluetooth HID Device service did not respond on this phone's ROM."
                    )
                )
            } else if (!isAppRegistered) {
                appRegisterInFlight = false
                publishError(
                    "Bluetooth HID registration timed out. Toggle Bluetooth or disable battery restrictions, then tap here to retry."
                )
            }
        }
        readinessWatchdogRunnable = runnable
        mainHandler.postDelayed(runnable, HID_READY_TIMEOUT_MS)
    }

    private fun cancelReadinessWatchdog() {
        readinessWatchdogRunnable?.let { mainHandler.removeCallbacks(it) }
        readinessWatchdogRunnable = null
    }

    @SuppressLint("MissingPermission")
    private fun teardownHidProxy() {
        cancelConnectTimeout()
        cancelReadinessWatchdog()
        try {
            if (hasConnectPermission()) {
                connectedDevice?.let { hidDevice?.disconnect(it) }
                if (isAppRegistered) hidDevice?.unregisterApp()
            }
            hidDevice?.let {
                currentAdapter()?.closeProfileProxy(BluetoothProfile.HID_DEVICE, it)
            }
        } catch (_: SecurityException) {
            // Ignored
        }
        hidDevice = null
        isAppRegistered = false
        proxyAcquireInFlight = false
        appRegisterInFlight = false
        triedComboFallback = false
        resetSession()
    }

    fun release() {
        cancelConnectTimeout()
        cancelReadinessWatchdog()
        if (receiverRegistered) {
            try {
                appContext.unregisterReceiver(bluetoothReceiver)
            } catch (_: IllegalArgumentException) {
                // Ignored
            }
            receiverRegistered = false
        }
        teardownHidProxy()
        hidExecutor.shutdownNow()
    }

    private companion object {
        const val CONNECT_TIMEOUT_MS = 10_000L
        const val HID_READY_TIMEOUT_MS = 3_000L
    }
}
