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

/**
 * Pure Android-framework (API 28+) BluetoothHidDevice controller for Windows 10/11 & Android hosts.
 */
class BluetoothHidMouseController(
    context: Context,
    private val getLastConnectedAddress: () -> String?,
    private val onHostConnectedCallback: (String) -> Unit
) {
    private val appContext = context.applicationContext
    private val bluetoothManager =
        appContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    private val bluetoothAdapter: BluetoothAdapter? = bluetoothManager?.adapter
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

    @Volatile private var hidDevice: BluetoothHidDevice? = null
    @Volatile private var connectedDevice: BluetoothDevice? = null
    @Volatile private var pendingConnectAddress: String? = null
    @Volatile private var isAppRegistered = false
    @Volatile private var isBootProtocol = false
    @Volatile private var currentButtons = 0
    @Volatile private var currentConsumerKeys = 0
    private var receiverRegistered = false
    @Volatile private var userRequestedDisconnect = false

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
                        teardownHidProxy()
                        publishState(ConnectionState.BluetoothDisabled)
                    } else if (btState == BluetoothAdapter.STATE_ON) {
                        refreshAndEnsureInitialized()
                    }
                }
                BluetoothDevice.ACTION_BOND_STATE_CHANGED -> {
                    if (currentState is ConnectionState.ReadyDisconnected ||
                        currentState is ConnectionState.Error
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
        val adapter = bluetoothAdapter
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
            publishState(ConnectionState.BluetoothDisabled)
            return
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

    @SuppressLint("MissingPermission")
    private fun acquireHidProfileProxy(adapter: BluetoothAdapter) {
        val listener = object : BluetoothProfile.ServiceListener {
            override fun onServiceConnected(profile: Int, proxy: BluetoothProfile?) {
                if (profile == BluetoothProfile.HID_DEVICE && proxy is BluetoothHidDevice) {
                    hidDevice = proxy
                    registerHidApp()
                }
            }

            override fun onServiceDisconnected(profile: Int) {
                if (profile == BluetoothProfile.HID_DEVICE) {
                    hidDevice = null
                    isAppRegistered = false
                    connectedDevice = null
                    pendingConnectAddress = null
                    currentButtons = 0
                    currentConsumerKeys = 0
                    isBootProtocol = false
                    refreshAndEnsureInitialized()
                }
            }
        }
        adapter.getProfileProxy(appContext, listener, BluetoothProfile.HID_DEVICE)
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
            BluetoothHidDevice.SUBCLASS1_MOUSE,
            HidMouseDescriptor.REPORT_DESCRIPTOR
        )

        val callback = object : BluetoothHidDevice.Callback() {
            override fun onAppStatusChanged(pluggedDevice: BluetoothDevice?, registered: Boolean) {
                isAppRegistered = registered
                if (!registered) {
                    connectedDevice = null
                    pendingConnectAddress = null
                    currentButtons = 0
                    currentConsumerKeys = 0
                    isBootProtocol = false
                    if (bluetoothAdapter?.isEnabled == true && hasConnectPermission()) {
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
                        pendingConnectAddress = device.address
                        publishState(
                            ConnectionState.Connecting(
                                hostName = safeDeviceName(device),
                                hostAddress = device.address
                            )
                        )
                    }
                    BluetoothProfile.STATE_CONNECTED -> {
                        userRequestedDisconnect = false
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
                        val wasConnectingThisHost =
                            connectedDevice == null &&
                                pendingConnectAddress == device.address &&
                                !userRequestedDisconnect
                        userRequestedDisconnect = false

                        if (connectedDevice?.address == device.address || connectedDevice == null) {
                            connectedDevice = null
                            pendingConnectAddress = null
                            currentButtons = 0
                            currentConsumerKeys = 0
                            isBootProtocol = false
                            accumulator.reset()

                            if (wasConnectingThisHost) {
                                publishState(
                                    ConnectionState.Error(
                                        message = "Could not open HID link with ${safeDeviceName(device)}. On Windows 11, set Bluetooth discovery to Advanced, forget on both PC & Phone, open Bluetooth settings below, then pair & click Connect from Windows.",
                                        bondedHosts = loadBondedHosts()
                                    )
                                )
                            } else {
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

        val initiated = try {
            deviceProxy.registerApp(sdpSettings, null, null, hidExecutor, callback)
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
        val adapter = bluetoothAdapter ?: return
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
                    message = "${safeDeviceName(target)} is paired over Bluetooth LE only. Forget it on both PC & Phone, set Windows 11 discovery to Advanced, open Bluetooth settings below, and pair from Windows.",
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
            connectedDevice = target
            pendingConnectAddress = null
            isBootProtocol = false
            currentButtons = 0
            currentConsumerKeys = 0
            accumulator.reset()
            onHostConnectedCallback(target.address)
            publishState(ConnectionState.Connected(safeDeviceName(target), target.address))
            return
        }
        if (existingState == BluetoothProfile.STATE_CONNECTING) {
            pendingConnectAddress = target.address
            publishState(ConnectionState.Connecting(safeDeviceName(target), target.address))
            return
        }

        userRequestedDisconnect = false
        pendingConnectAddress = target.address
        publishState(ConnectionState.Connecting(safeDeviceName(target), target.address))
        val started = try {
            deviceProxy.connect(target)
        } catch (_: SecurityException) {
            publishState(ConnectionState.PermissionRequired)
            false
        }
        if (!started) {
            pendingConnectAddress = null
            publishState(
                ConnectionState.Error(
                    message = "Unable to connect to ${safeDeviceName(target)}. Forget & re-pair from Windows while Bluetooth settings are open, or click Connect on Windows.",
                    bondedHosts = loadBondedHosts()
                )
            )
        }
    }

    @SuppressLint("MissingPermission")
    fun disconnect() {
        val deviceProxy = hidDevice ?: return
        val activeOrPending = connectedDevice ?: pendingConnectAddress?.let { addr ->
            try {
                bluetoothAdapter?.getRemoteDevice(addr)
            } catch (_: Exception) {
                null
            }
        } ?: run {
            publishReadyState()
            return
        }
        if (!hasConnectPermission()) return

        userRequestedDisconnect = true
        if (currentButtons != 0) {
            currentButtons = 0
            sendMouseRawReport(0, 0, 0, 0)
        }
        if (currentConsumerKeys != 0) {
            currentConsumerKeys = 0
            sendConsumerRawReport()
        }
        try {
            deviceProxy.disconnect(activeOrPending)
        } catch (_: SecurityException) {
            // Ignored
        }
    }

    fun resetMotionAccumulator() {
        accumulator.reset()
    }

    fun movePointer(dx: Float, dy: Float) {
        val (ix, iy) = accumulator.consumeMove(dx, dy)
        if (ix == 0 && iy == 0) return
        sendMouseMotion(ix, iy, 0, 0)
    }

    fun scroll(dWheel: Float, dPan: Float) {
        val (iw, ip) = accumulator.consumeScroll(dWheel, dPan)
        if (iw == 0 && ip == 0) return
        sendMouseMotion(0, 0, iw, ip)
    }

    fun setButtonPressed(buttonMask: Int, pressed: Boolean) {
        val nextButtons = if (pressed) {
            currentButtons or buttonMask
        } else {
            currentButtons and buttonMask.inv()
        }
        if (nextButtons == currentButtons) return
        currentButtons = nextButtons
        sendMouseRawReport(0, 0, 0, 0)
    }

    fun clickButton(buttonMask: Int) {
        val prev = currentButtons
        currentButtons = prev or buttonMask
        sendMouseRawReport(0, 0, 0, 0)
        currentButtons = prev and buttonMask.inv()
        sendMouseRawReport(0, 0, 0, 0)
    }

    fun setConsumerKeyPressed(keyMask: Int, pressed: Boolean) {
        val nextMask = if (pressed) {
            currentConsumerKeys or keyMask
        } else {
            currentConsumerKeys and keyMask.inv()
        }
        if (nextMask == currentConsumerKeys) return
        currentConsumerKeys = nextMask
        sendConsumerRawReport()
    }

    fun clickConsumerKey(keyMask: Int) {
        val prev = currentConsumerKeys
        currentConsumerKeys = prev or keyMask
        sendConsumerRawReport()
        currentConsumerKeys = prev and keyMask.inv()
        sendConsumerRawReport()
    }

    fun releaseAllHeldInputs() {
        if (currentButtons != 0) {
            currentButtons = 0
            sendMouseRawReport(0, 0, 0, 0)
        }
        if (currentConsumerKeys != 0) {
            currentConsumerKeys = 0
            sendConsumerRawReport()
        }
    }

    @SuppressLint("MissingPermission")
    private fun sendMouseMotion(dx: Int, dy: Int, wheel: Int, pan: Int) {
        val deviceProxy = hidDevice ?: return
        val host = connectedDevice ?: return
        if (!hasConnectPermission()) return

        val reportId = if (isBootProtocol) {
            HidMouseDescriptor.REPORT_ID_BOOT
        } else {
            HidMouseDescriptor.REPORT_ID_MOUSE
        }
        val reports = HidReportAccumulator.buildChunkedMouseReports(
            buttons = currentButtons,
            dx = dx,
            dy = dy,
            wheel = wheel,
            pan = pan,
            bootMode = isBootProtocol
        )
        for (report in reports) {
            try {
                deviceProxy.sendReport(host, reportId, report)
            } catch (_: SecurityException) {
                break
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun sendMouseRawReport(dx: Int, dy: Int, wheel: Int, pan: Int) {
        val deviceProxy = hidDevice ?: return
        val host = connectedDevice ?: return
        if (!hasConnectPermission()) return

        val reportId = if (isBootProtocol) {
            HidMouseDescriptor.REPORT_ID_BOOT
        } else {
            HidMouseDescriptor.REPORT_ID_MOUSE
        }
        val payload = HidReportAccumulator.encodeMouseReport(
            buttons = currentButtons,
            dx = dx,
            dy = dy,
            wheel = wheel,
            pan = pan,
            bootMode = isBootProtocol
        )
        try {
            deviceProxy.sendReport(host, reportId, payload)
        } catch (_: SecurityException) {
            // Ignored
        }
    }

    @SuppressLint("MissingPermission")
    private fun sendConsumerRawReport() {
        val deviceProxy = hidDevice ?: return
        val host = connectedDevice ?: return
        if (!hasConnectPermission()) return
        if (isBootProtocol) return

        val payload = HidReportAccumulator.encodeConsumerReport(currentConsumerKeys)
        try {
            deviceProxy.sendReport(host, HidMouseDescriptor.REPORT_ID_CONSUMER, payload)
        } catch (_: SecurityException) {
            // Ignored
        }
    }

    @SuppressLint("MissingPermission")
    fun loadBondedHosts(): List<BondedHost> {
        val adapter = bluetoothAdapter ?: return emptyList()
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

    @SuppressLint("MissingPermission")
    private fun teardownHidProxy() {
        try {
            if (hasConnectPermission()) {
                connectedDevice?.let { hidDevice?.disconnect(it) }
                if (isAppRegistered) {
                    hidDevice?.unregisterApp()
                }
            }
            hidDevice?.let {
                bluetoothAdapter?.closeProfileProxy(BluetoothProfile.HID_DEVICE, it)
            }
        } catch (_: SecurityException) {
            // Ignored
        }
        hidDevice = null
        connectedDevice = null
        pendingConnectAddress = null
        isAppRegistered = false
        isBootProtocol = false
        currentButtons = 0
        currentConsumerKeys = 0
        accumulator.reset()
    }

    fun release() {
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
}
