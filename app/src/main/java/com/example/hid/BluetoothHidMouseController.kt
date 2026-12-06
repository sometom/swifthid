package com.example.hid

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHidDevice
import android.bluetooth.BluetoothHidDeviceAppQosSettings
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

    @Volatile
    var currentState: ConnectionState = ConnectionState.BluetoothDisabled
        private set

    var onStateChanged: ((ConnectionState) -> Unit)? = null
        set(value) {
            field = value
            value?.invoke(currentState)
        }

    private val hidExecutor = Executors.newSingleThreadExecutor()
    private val accumulator = HidReportAccumulator()
    private val workerMouseBuffer5 = ByteArray(5)
    private val workerBootBuffer3 = ByteArray(3)
    private val workerConsumerBuffer1 = ByteArray(1)

    @Volatile private var hidDevice: BluetoothHidDevice? = null
    @Volatile private var connectedDevice: BluetoothDevice? = null
    @Volatile private var pendingConnectAddress: String? = null
    @Volatile private var cancelledConnectAddress: String? = null
    @Volatile private var isAppRegistered = false
    @Volatile private var isBootProtocol = false
    @Volatile private var currentButtons = 0
    @Volatile private var currentConsumerKeys = 0
    private var receiverRegistered = false
    @Volatile private var userRequestedDisconnect = false
    @Volatile
    internal var isPausedForBackground = false
        private set
    private var connectTimeoutRunnable: Runnable? = null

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
            mainHandler.post {
                onStateChanged?.invoke(currentState)
            }
        }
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

    fun refreshAndEnsureInitialized() {
        isPausedForBackground = false
        val adapter = currentAdapter()
        if (adapter == null ||
            !appContext.packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH)
        ) {
            publishState(
                ConnectionState.Unsupported("This device does not support Bluetooth hardware.")
            )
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
            currentState is ConnectionState.Unsupported
        ) {
            publishReadyState()
        }

        val deviceProxy = hidDevice
        if (deviceProxy == null) {
            acquireHidProfileProxy(adapter)
            return
        }
        if (!isAppRegistered) {
            registerHidApp()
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
                connectedDevice = null
                currentButtons = 0
                currentConsumerKeys = 0
                isBootProtocol = false
                accumulator.reset()
            }
        }

        val activeDevice = try {
            deviceProxy.connectedDevices.firstOrNull()
        } catch (_: SecurityException) {
            null
        }
        if (activeDevice != null) {
            connectedDevice = activeDevice
            pendingConnectAddress = null
            isBootProtocol = false
            currentButtons = 0
            currentConsumerKeys = 0
            accumulator.reset()
            onHostConnectedCallback(activeDevice.address)
            publishState(ConnectionState.Connected(safeDeviceName(activeDevice), activeDevice.address))
        } else if (currentState !is ConnectionState.Connecting &&
            currentState !is ConnectionState.Error
        ) {
            publishReadyState()
        }
    }

    fun hasConnectPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            appContext.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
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
                if (isPausedForBackground) {
                    currentAdapter()?.closeProfileProxy(BluetoothProfile.HID_DEVICE, proxy)
                    return
                }
                hidDevice = proxy
                registerHidApp()
            }
        }

        override fun onServiceDisconnected(profile: Int) {
            if (profile == BluetoothProfile.HID_DEVICE) {
                cancelConnectTimeout()
                hidDevice = null
                isAppRegistered = false
                connectedDevice = null
                pendingConnectAddress = null
                cancelledConnectAddress = null
                currentButtons = 0
                currentConsumerKeys = 0
                isBootProtocol = false
                if (!isPausedForBackground) {
                    refreshAndEnsureInitialized()
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun acquireHidProfileProxy(adapter: BluetoothAdapter) {
        adapter.getProfileProxy(appContext, hidProfileListener, BluetoothProfile.HID_DEVICE)
    }

    internal val hidAppCallback = object : BluetoothHidDevice.Callback() {
            override fun onAppStatusChanged(pluggedDevice: BluetoothDevice?, registered: Boolean) {
                isAppRegistered = registered
                val deviceProxy = hidDevice ?: return
                if (!registered) {
                    cancelConnectTimeout()
                    connectedDevice = null
                    pendingConnectAddress = null
                    cancelledConnectAddress = null
                    currentButtons = 0
                    currentConsumerKeys = 0
                    isBootProtocol = false
                    if (currentAdapter()?.isEnabled == true && hasConnectPermission()) {
                        publishState(
                            ConnectionState.Error(
                                message = "Could not register Bluetooth HID service.",
                                bondedHosts = loadBondedHosts()
                            )
                        )
                    }
                    return
                }

                val activeDevice = deviceProxy.connectedDevices.firstOrNull()
                    ?: pluggedDevice?.takeIf {
                        deviceProxy.getConnectionState(it) == BluetoothProfile.STATE_CONNECTED
                    }
                if (activeDevice != null) {
                    connectedDevice = activeDevice
                    pendingConnectAddress = null
                    isBootProtocol = false
                    currentButtons = 0
                    currentConsumerKeys = 0
                    accumulator.reset()
                    val hostName = safeDeviceName(activeDevice)
                    onHostConnectedCallback(activeDevice.address)
                    publishState(ConnectionState.Connected(hostName, activeDevice.address))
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
                        userRequestedDisconnect = false
                        cancelledConnectAddress = null
                        pendingConnectAddress = device.address
                        val hostName = safeDeviceName(device)
                        scheduleConnectTimeout(device.address, hostName)
                        publishState(
                            ConnectionState.Connecting(
                                hostName = hostName,
                                hostAddress = device.address
                            )
                        )
                    }
                    BluetoothProfile.STATE_CONNECTED -> {
                        cancelConnectTimeout()
                        if (cancelledConnectAddress == device.address && pendingConnectAddress == null) {
                            cancelledConnectAddress = null
                            userRequestedDisconnect = true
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
                        cancelledConnectAddress = null
                        pendingConnectAddress = null
                        connectedDevice = device
                        isBootProtocol = false
                        currentButtons = 0
                        currentConsumerKeys = 0
                        accumulator.reset()
                        val hostName = safeDeviceName(device)
                        onHostConnectedCallback(device.address)
                        publishState(ConnectionState.Connected(hostName, device.address))
                    }
                    BluetoothProfile.STATE_DISCONNECTED -> {
                        val wasMatchingPending = pendingConnectAddress == device.address
                        val wasMatchingConnected = connectedDevice?.address == device.address
                        if (cancelledConnectAddress == device.address) {
                            cancelledConnectAddress = null
                        }
                        val wasConnectingThisHost =
                            connectedDevice == null &&
                                wasMatchingPending &&
                                !userRequestedDisconnect

                        if (wasMatchingConnected || wasMatchingPending) {
                            cancelConnectTimeout()
                            userRequestedDisconnect = false
                            connectedDevice = null
                            pendingConnectAddress = null
                            currentButtons = 0
                            currentConsumerKeys = 0
                            isBootProtocol = false
                            accumulator.reset()

                            if (wasConnectingThisHost) {
                                publishState(
                                    ConnectionState.Error(
                                        message = "Could not open HID link with ${safeDeviceName(device)}. On Windows & Linux, forget old pairings on both PC & Phone, keep SwiftHID open while pairing (Windows 11: Advanced discovery), then tap Connect.",
                                        bondedHosts = loadBondedHosts()
                                    )
                                )
                            } else {
                                publishReadyState()
                            }
                        } else if (connectedDevice == null && pendingConnectAddress == null) {
                            userRequestedDisconnect = false
                            if (currentState is ConnectionState.Connecting) {
                                cancelConnectTimeout()
                                publishReadyState()
                            }
                        }
                    }
                }
            }

            override fun onGetReport(
                device: BluetoothDevice?,
                type: Byte,
                id: Byte,
                bufferSize: Int
            ) {
                val deviceProxy = hidDevice ?: return
                if (device == null || !hasConnectPermission()) return
                if (type != BluetoothHidDevice.REPORT_TYPE_INPUT) {
                    deviceProxy.reportError(device, BluetoothHidDevice.ERROR_RSP_UNSUPPORTED_REQ)
                    return
                }
                if (isBootProtocol) {
                    val payload = HidReportAccumulator.encodeMouseReport(
                        buttons = currentButtons,
                        dx = 0,
                        dy = 0,
                        wheel = 0,
                        pan = 0,
                        bootMode = true
                    )
                    deviceProxy.replyReport(device, type, id, payload)
                    return
                }

                when (id.toInt()) {
                    HidMouseDescriptor.REPORT_ID_MOUSE,
                    HidMouseDescriptor.REPORT_ID_BOOT -> {
                        val payload = HidReportAccumulator.encodeMouseReport(
                            buttons = currentButtons,
                            dx = 0,
                            dy = 0,
                            wheel = 0,
                            pan = 0,
                            bootMode = false
                        )
                        deviceProxy.replyReport(
                            device,
                            type,
                            HidMouseDescriptor.REPORT_ID_MOUSE.toByte(),
                            payload
                        )
                    }
                    HidMouseDescriptor.REPORT_ID_CONSUMER -> {
                        deviceProxy.replyReport(
                            device,
                            type,
                            HidMouseDescriptor.REPORT_ID_CONSUMER.toByte(),
                            HidReportAccumulator.encodeConsumerReport(currentConsumerKeys)
                        )
                    }
                    else -> {
                        deviceProxy.reportError(device, BluetoothHidDevice.ERROR_RSP_INVALID_RPT_ID)
                    }
                }
            }

            override fun onSetReport(
                device: BluetoothDevice?,
                type: Byte,
                id: Byte,
                data: ByteArray?
            ) {
                val deviceProxy = hidDevice ?: return
                if (device == null || !hasConnectPermission()) return
                deviceProxy.reportError(device, BluetoothHidDevice.ERROR_RSP_SUCCESS)
            }

            override fun onSetProtocol(device: BluetoothDevice?, protocol: Byte) {
                isBootProtocol = (protocol.toInt() == HidMouseDescriptor.PROTOCOL_BOOT_MODE)
            }

            override fun onVirtualCableUnplug(device: BluetoothDevice?) {
                if (device == null) return
                if (connectedDevice?.address == device.address) {
                    connectedDevice = null
                    pendingConnectAddress = null
                    currentButtons = 0
                    currentConsumerKeys = 0
                    isBootProtocol = false
                    accumulator.reset()
                    publishReadyState()
                }
            }
        }

    @SuppressLint("MissingPermission")
    private fun registerHidApp() {
        val deviceProxy = hidDevice ?: return
        if (!hasConnectPermission()) {
            publishState(ConnectionState.PermissionRequired)
            return
        }

        val sdpSettings = BluetoothHidDeviceAppSdpSettings(
            "SwiftHID Mouse",
            "Wireless Mouse & Media Remote",
            "SwiftHID",
            BluetoothHidDevice.SUBCLASS1_COMBO,
            HidMouseDescriptor.REPORT_DESCRIPTOR
        )
        val bestEffortQos = BluetoothHidDeviceAppQosSettings(
            BluetoothHidDeviceAppQosSettings.SERVICE_BEST_EFFORT,
            800,
            9,
            9,
            11250,
            BluetoothHidDeviceAppQosSettings.MAX
        )

        val initiated = try {
            deviceProxy.registerApp(sdpSettings, bestEffortQos, bestEffortQos, hidExecutor, hidAppCallback)
        } catch (_: SecurityException) {
            publishState(ConnectionState.PermissionRequired)
            return
        }

        if (!initiated) {
            publishState(
                ConnectionState.Error(
                    message = "Bluetooth HID profile is busy. Toggle Bluetooth or try again.",
                    bondedHosts = loadBondedHosts()
                )
            )
        }
    }

    @SuppressLint("MissingPermission")
    fun connect(hostAddress: String) {
        isPausedForBackground = false
        cancelledConnectAddress = null
        val adapter = currentAdapter() ?: return
        val deviceProxy = hidDevice ?: run {
            refreshAndEnsureInitialized()
            return
        }
        if (!hasConnectPermission()) {
            publishState(ConnectionState.PermissionRequired)
            return
        }
        if (!isAppRegistered) {
            pendingConnectAddress = hostAddress
            registerHidApp()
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

        val targetType = try {
            target.type
        } catch (_: SecurityException) {
            BluetoothDevice.DEVICE_TYPE_UNKNOWN
        }
        if (targetType == BluetoothDevice.DEVICE_TYPE_LE) {
            publishState(
                ConnectionState.Error(
                    message = "${safeDeviceName(target)} is paired over Bluetooth LE only. Forget it on both PC & Phone, keep SwiftHID open while pairing in system Bluetooth Settings (Windows 11: Advanced discovery), then connect.",
                    bondedHosts = loadBondedHosts()
                )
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
            connectedDevice = target
            pendingConnectAddress = null
            cancelledConnectAddress = null
            isBootProtocol = false
            currentButtons = 0
            currentConsumerKeys = 0
            accumulator.reset()
            onHostConnectedCallback(target.address)
            publishState(ConnectionState.Connected(safeDeviceName(target), target.address))
            return
        }
        val hostName = safeDeviceName(target)
        if (existingState == BluetoothProfile.STATE_CONNECTING) {
            pendingConnectAddress = target.address
            scheduleConnectTimeout(target.address, hostName)
            publishState(ConnectionState.Connecting(hostName, target.address))
            return
        }

        userRequestedDisconnect = false
        pendingConnectAddress = target.address
        scheduleConnectTimeout(target.address, hostName)
        publishState(ConnectionState.Connecting(hostName, target.address))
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
            publishState(
                ConnectionState.Error(
                    message = "Unable to connect to $hostName. Forget old pairings on both PC & Phone, keep SwiftHID open while pairing, then tap Connect on your PC or Phone.",
                    bondedHosts = loadBondedHosts()
                )
            )
        }
    }

    @SuppressLint("MissingPermission")
    fun disconnect() {
        cancelConnectTimeout()
        val deviceProxy = hidDevice
        val activeDevice = connectedDevice
        if (activeDevice == null) {
            val pendingAddr = pendingConnectAddress
                ?: (currentState as? ConnectionState.Connecting)?.hostAddress
            userRequestedDisconnect = true
            cancelledConnectAddress = pendingAddr
            pendingConnectAddress = null
            currentButtons = 0
            currentConsumerKeys = 0
            isBootProtocol = false
            accumulator.reset()
            if (pendingAddr != null) {
                mainHandler.postDelayed({
                    if (cancelledConnectAddress == pendingAddr) {
                        cancelledConnectAddress = null
                    }
                }, CANCEL_GUARD_MS)
            }
            if (deviceProxy != null && pendingAddr != null && hasConnectPermission()) {
                val pendingTarget = try {
                    currentAdapter()?.getRemoteDevice(pendingAddr)
                } catch (_: Exception) {
                    null
                }
                if (pendingTarget != null) {
                    dispatchHidWork {
                        try {
                            deviceProxy.disconnect(pendingTarget)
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
            connectedDevice = null
            pendingConnectAddress = null
            currentButtons = 0
            currentConsumerKeys = 0
            isBootProtocol = false
            accumulator.reset()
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
            if (needButtonReset) {
                sendMouseReportOnWorker(0, 0, 0, 0, 0)
            }
            if (needConsumerReset) {
                sendConsumerReportOnWorker(0)
            }
            try {
                deviceProxy.disconnect(activeDevice)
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

    fun resetMotionAccumulator() {
        accumulator.reset()
    }

    fun movePointer(dx: Float, dy: Float) {
        if (!accumulator.consumeMoveStep(dx, dy)) return
        sendMouseMotion(accumulator.consumedX, accumulator.consumedY, 0, 0)
    }

    fun scroll(dWheel: Float, dPan: Float) {
        if (!accumulator.consumeScrollStep(dWheel, dPan)) return
        sendMouseMotion(0, 0, accumulator.consumedWheel, accumulator.consumedPan)
    }

    fun setButtonPressed(buttonMask: Int, pressed: Boolean) {
        val nextButtons = if (pressed) {
            currentButtons or buttonMask
        } else {
            currentButtons and buttonMask.inv()
        }
        if (nextButtons == currentButtons) return
        currentButtons = nextButtons
        sendMouseRawReport(nextButtons, 0, 0, 0, 0)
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
        val nextMask = if (pressed) {
            currentConsumerKeys or keyMask
        } else {
            currentConsumerKeys and keyMask.inv()
        }
        if (nextMask == currentConsumerKeys) return
        currentConsumerKeys = nextMask
        sendConsumerRawReport(nextMask)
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
            sendMouseRawReport(0, 0, 0, 0, 0)
        }
        if (currentConsumerKeys != 0) {
            currentConsumerKeys = 0
            sendConsumerRawReport(0)
        }
    }

    private inline fun dispatchHidWork(crossinline block: () -> Unit) {
        if (hidExecutor.isShutdown) return
        try {
            hidExecutor.execute { block() }
        } catch (_: RejectedExecutionException) {
            // Ignored when shutting down
        }
    }

    private fun sendMouseMotion(dx: Int, dy: Int, wheel: Int, pan: Int) {
        val buttons = currentButtons
        dispatchHidWork {
            var rx = dx
            var ry = dy
            var rw = wheel
            var rp = pan
            if (rx == 0 && ry == 0 && rw == 0 && rp == 0) {
                sendMouseReportOnWorker(buttons, 0, 0, 0, 0)
                return@dispatchHidWork
            }
            while (rx != 0 || ry != 0 || rw != 0 || rp != 0) {
                val stepX = rx.coerceIn(-HidReportAccumulator.MAX_DELTA, HidReportAccumulator.MAX_DELTA)
                val stepY = ry.coerceIn(-HidReportAccumulator.MAX_DELTA, HidReportAccumulator.MAX_DELTA)
                val stepW = rw.coerceIn(-HidReportAccumulator.MAX_DELTA, HidReportAccumulator.MAX_DELTA)
                val stepP = rp.coerceIn(-HidReportAccumulator.MAX_DELTA, HidReportAccumulator.MAX_DELTA)
                if (!sendMouseReportOnWorker(buttons, stepX, stepY, stepW, stepP)) {
                    break
                }
                rx -= stepX
                ry -= stepY
                rw -= stepW
                rp -= stepP
            }
        }
    }

    private fun sendMouseRawReport(buttons: Int = currentButtons, dx: Int, dy: Int, wheel: Int, pan: Int) {
        dispatchHidWork {
            sendMouseReportOnWorker(buttons, dx, dy, wheel, pan)
        }
    }

    private fun sendConsumerRawReport(consumerMask: Int = currentConsumerKeys) {
        dispatchHidWork {
            sendConsumerReportOnWorker(consumerMask)
        }
    }

    @SuppressLint("MissingPermission")
    private fun sendMouseReportOnWorker(buttons: Int, dx: Int, dy: Int, wheel: Int, pan: Int): Boolean {
        val deviceProxy = hidDevice ?: return false
        val host = connectedDevice ?: return false
        if (!hasConnectPermission()) return false

        val boot = isBootProtocol
        val reportId = if (boot) {
            HidMouseDescriptor.REPORT_ID_BOOT
        } else {
            HidMouseDescriptor.REPORT_ID_MOUSE
        }
        val payload = if (boot) workerBootBuffer3 else workerMouseBuffer5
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
        if (!hasConnectPermission()) return
        if (isBootProtocol) return

        HidReportAccumulator.encodeConsumerReportInto(workerConsumerBuffer1, consumerMask)
        try {
            deviceProxy.sendReport(host, HidMouseDescriptor.REPORT_ID_CONSUMER, workerConsumerBuffer1)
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

        return devices
            .filter { device ->
                val type = try {
                    device.type
                } catch (_: SecurityException) {
                    BluetoothDevice.DEVICE_TYPE_UNKNOWN
                }
                type != BluetoothDevice.DEVICE_TYPE_LE
            }
            .map { device ->
                BondedHost(
                    name = safeDeviceName(device),
                    address = device.address,
                    category = classifyDevice(device),
                    isLastConnected = device.address == lastAddress
                )
            }.sortedWith(
                compareByDescending<BondedHost> { it.isLastConnected }
                    .thenBy { it.category.ordinal }
                    .thenBy { it.name.lowercase() }
            )
    }

    private fun publishReadyState() {
        val hosts = loadBondedHosts()
        val preferred = hosts.firstOrNull { it.isLastConnected }
            ?: hosts.singleOrNull()
        publishState(
            ConnectionState.ReadyDisconnected(
                bondedHosts = hosts,
                preferredHost = preferred
            )
        )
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

    private fun scheduleConnectTimeout(hostAddress: String, hostName: String) {
        cancelConnectTimeout()
        val runnable = Runnable {
            connectTimeoutRunnable = null
            if (connectedDevice == null && pendingConnectAddress == hostAddress) {
                userRequestedDisconnect = true
                cancelledConnectAddress = hostAddress
                pendingConnectAddress = null
                currentButtons = 0
                currentConsumerKeys = 0
                isBootProtocol = false
                accumulator.reset()
                mainHandler.postDelayed({
                    if (cancelledConnectAddress == hostAddress) {
                        cancelledConnectAddress = null
                    }
                }, CANCEL_GUARD_MS)
                val proxy = hidDevice
                val adapter = currentAdapter()
                val target = if (adapter != null && hasConnectPermission()) {
                    try {
                        adapter.getRemoteDevice(hostAddress)
                    } catch (_: Exception) {
                        null
                    }
                } else {
                    null
                }
                if (proxy != null && target != null) {
                    dispatchHidWork {
                        try {
                            proxy.disconnect(target)
                        } catch (_: SecurityException) {
                            // Ignored
                        }
                    }
                }
                publishState(
                    ConnectionState.Error(
                        message = "Connection to $hostName timed out. Forget old pairings on both PC & Phone, keep SwiftHID open while pairing, then tap Connect.",
                        bondedHosts = loadBondedHosts()
                    )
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

    @SuppressLint("MissingPermission")
    private fun teardownHidProxy() {
        cancelConnectTimeout()
        try {
            if (hasConnectPermission()) {
                connectedDevice?.let { hidDevice?.disconnect(it) }
                if (isAppRegistered) {
                    hidDevice?.unregisterApp()
                }
            }
            hidDevice?.let {
                currentAdapter()?.closeProfileProxy(BluetoothProfile.HID_DEVICE, it)
            }
        } catch (_: SecurityException) {
            // Ignored
        }
        hidDevice = null
        connectedDevice = null
        pendingConnectAddress = null
        cancelledConnectAddress = null
        isAppRegistered = false
        isBootProtocol = false
        currentButtons = 0
        currentConsumerKeys = 0
        accumulator.reset()
    }

    fun release() {
        cancelConnectTimeout()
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
        const val CONNECT_TIMEOUT_MS = 12_000L
        const val CANCEL_GUARD_MS = 5_000L
    }
}
