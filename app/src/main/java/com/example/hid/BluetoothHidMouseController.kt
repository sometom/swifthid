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
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.Executors

/**
 * Manages the Android BluetoothHidDevice profile lifecycle, SDP registration,
 * protocol callbacks, and low-latency mouse report transmission.
 */
class BluetoothHidMouseController(
    private val context: Context,
    private val getLastConnectedAddress: () -> String?,
    private val onHostConnectedCallback: (String) -> Unit
) {
    private val appContext = context.applicationContext
    private val bluetoothManager =
        appContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    private val bluetoothAdapter: BluetoothAdapter? = bluetoothManager?.adapter

    private val _state = MutableStateFlow<ConnectionState>(ConnectionState.BluetoothDisabled)
    val state: StateFlow<ConnectionState> = _state.asStateFlow()

    private val hidExecutor = Executors.newSingleThreadExecutor()
    private val accumulator = HidReportAccumulator()

    private var hidDevice: BluetoothHidDevice? = null
    private var connectedDevice: BluetoothDevice? = null
    private var isAppRegistered = false
    private var isBootProtocol = false
    private var currentButtons = 0
    private var receiverRegistered = false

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
                        _state.value = ConnectionState.BluetoothDisabled
                    } else if (btState == BluetoothAdapter.STATE_ON) {
                        refreshAndEnsureInitialized()
                    }
                }
                BluetoothDevice.ACTION_BOND_STATE_CHANGED -> {
                    if (_state.value is ConnectionState.ReadyDisconnected) {
                        publishReadyState()
                    }
                }
            }
        }
    }

    fun start() {
        if (!receiverRegistered) {
            val filter = IntentFilter().apply {
                addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
                addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
            }
            ContextCompat.registerReceiver(
                appContext,
                bluetoothReceiver,
                filter,
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
            receiverRegistered = true
        }
        refreshAndEnsureInitialized()
    }

    fun refreshAndEnsureInitialized() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            _state.value = ConnectionState.Unsupported(
                "Bluetooth HID device mode requires Android 9 (API 28) or higher."
            )
            return
        }
        val adapter = bluetoothAdapter
        if (adapter == null ||
            !appContext.packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH)
        ) {
            _state.value = ConnectionState.Unsupported(
                "This device does not support Bluetooth hardware."
            )
            return
        }
        if (!hasConnectPermission()) {
            _state.value = ConnectionState.PermissionRequired
            return
        }
        if (!isBluetoothEnabled(adapter)) {
            _state.value = ConnectionState.BluetoothDisabled
            return
        }

        if (hidDevice == null) {
            acquireHidProfileProxy(adapter)
        } else if (!isAppRegistered) {
            registerHidApp()
        } else if (connectedDevice == null) {
            publishReadyState()
        }
    }

    fun hasConnectPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.BLUETOOTH_CONNECT
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    fun hasAdvertisePermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.BLUETOOTH_ADVERTISE
            ) == PackageManager.PERMISSION_GRANTED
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

    @RequiresApi(Build.VERSION_CODES.P)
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
                    currentButtons = 0
                    isBootProtocol = false
                    refreshAndEnsureInitialized()
                }
            }
        }
        adapter.getProfileProxy(appContext, listener, BluetoothProfile.HID_DEVICE)
    }

    @RequiresApi(Build.VERSION_CODES.P)
    @SuppressLint("MissingPermission")
    private fun registerHidApp() {
        val deviceProxy = hidDevice ?: return
        if (!hasConnectPermission()) {
            _state.value = ConnectionState.PermissionRequired
            return
        }

        val sdpSettings = BluetoothHidDeviceAppSdpSettings(
            "SwiftHID Mouse",
            "Wireless Bluetooth Trackpad",
            "SwiftHID",
            BluetoothHidDevice.SUBCLASS1_MOUSE,
            HidMouseDescriptor.REPORT_DESCRIPTOR
        )

        val callback = object : BluetoothHidDevice.Callback() {
            override fun onAppStatusChanged(pluggedDevice: BluetoothDevice?, registered: Boolean) {
                isAppRegistered = registered
                if (!registered) {
                    connectedDevice = null
                    currentButtons = 0
                    isBootProtocol = false
                    if (bluetoothAdapter?.isEnabled == true && hasConnectPermission()) {
                        _state.value = ConnectionState.Error(
                            message = "Could not register Bluetooth HID service.",
                            bondedHosts = loadBondedHosts()
                        )
                    }
                    return
                }

                // Check if system already holds an active HID connection or plugged host
                val activeDevice = deviceProxy.connectedDevices.firstOrNull()
                if (activeDevice != null) {
                    connectedDevice = activeDevice
                    val hostName = safeDeviceName(activeDevice)
                    onHostConnectedCallback(activeDevice.address)
                    _state.value = ConnectionState.Connected(hostName, activeDevice.address)
                } else {
                    publishReadyState()
                }
            }

            override fun onConnectionStateChanged(device: BluetoothDevice?, state: Int) {
                if (device == null) return
                when (state) {
                    BluetoothProfile.STATE_CONNECTING -> {
                        _state.value = ConnectionState.Connecting(
                            hostName = safeDeviceName(device),
                            hostAddress = device.address
                        )
                    }
                    BluetoothProfile.STATE_CONNECTED -> {
                        connectedDevice = device
                        currentButtons = 0
                        accumulator.reset()
                        val hostName = safeDeviceName(device)
                        onHostConnectedCallback(device.address)
                        _state.value = ConnectionState.Connected(hostName, device.address)
                    }
                    BluetoothProfile.STATE_DISCONNECTED -> {
                        if (connectedDevice?.address == device.address || connectedDevice == null) {
                            connectedDevice = null
                            currentButtons = 0
                            isBootProtocol = false
                            accumulator.reset()
                            publishReadyState()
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
                val payload = HidReportAccumulator.encodeReport(
                    buttons = currentButtons,
                    dx = 0,
                    dy = 0,
                    wheel = 0,
                    bootMode = isBootProtocol
                )
                deviceProxy.replyReport(device, type, id, payload)
            }

            override fun onSetReport(device: BluetoothDevice?, type: Byte, id: Byte, data: ByteArray?) {
                if (device == null || !hasConnectPermission()) return
                deviceProxy.reportError(device, BluetoothHidDevice.ERROR_RSP_SUCCESS)
            }

            override fun onSetProtocol(device: BluetoothDevice?, protocol: Byte) {
                isBootProtocol = (protocol.toInt() == HidMouseDescriptor.PROTOCOL_BOOT_MODE)
            }
        }

        val initiated = try {
            deviceProxy.registerApp(sdpSettings, null, null, hidExecutor, callback)
        } catch (_: SecurityException) {
            _state.value = ConnectionState.PermissionRequired
            return
        }

        if (!initiated) {
            _state.value = ConnectionState.Error(
                message = "Bluetooth HID profile is busy. Toggle Bluetooth or try again.",
                bondedHosts = loadBondedHosts()
            )
        }
    }

    @SuppressLint("MissingPermission")
    fun connect(hostAddress: String) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return
        val adapter = bluetoothAdapter ?: return
        val deviceProxy = hidDevice ?: run {
            refreshAndEnsureInitialized()
            return
        }
        if (!hasConnectPermission()) {
            _state.value = ConnectionState.PermissionRequired
            return
        }
        if (!isAppRegistered) {
            registerHidApp()
            return
        }

        val target = try {
            adapter.bondedDevices?.firstOrNull { it.address == hostAddress }
                ?: adapter.getRemoteDevice(hostAddress)
        } catch (_: IllegalArgumentException) {
            null
        } catch (_: SecurityException) {
            _state.value = ConnectionState.PermissionRequired
            return
        } ?: return

        _state.value = ConnectionState.Connecting(safeDeviceName(target), target.address)
        val started = try {
            deviceProxy.connect(target)
        } catch (_: SecurityException) {
            _state.value = ConnectionState.PermissionRequired
            false
        }
        if (!started) {
            _state.value = ConnectionState.Error(
                message = "Unable to connect to ${safeDeviceName(target)}. Make sure Bluetooth is open on the host.",
                bondedHosts = loadBondedHosts()
            )
        }
    }

    @SuppressLint("MissingPermission")
    fun disconnect() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return
        val deviceProxy = hidDevice ?: return
        val device = connectedDevice ?: return
        if (!hasConnectPermission()) return

        // Release any held mouse buttons before disconnecting
        if (currentButtons != 0) {
            currentButtons = 0
            sendRawReport(0, 0, 0)
        }
        try {
            deviceProxy.disconnect(device)
        } catch (_: SecurityException) {
            // Ignored
        }
    }

    fun movePointer(dx: Float, dy: Float) {
        val (ix, iy) = accumulator.consumeMove(dx, dy)
        if (ix == 0 && iy == 0) return
        sendMouseMotion(ix, iy, 0)
    }

    fun scrollVertical(dWheel: Float) {
        val iw = accumulator.consumeScroll(dWheel)
        if (iw == 0) return
        sendMouseMotion(0, 0, iw)
    }

    fun setButtonPressed(buttonMask: Int, pressed: Boolean) {
        val nextButtons = if (pressed) {
            currentButtons or buttonMask
        } else {
            currentButtons and buttonMask.inv()
        }
        if (nextButtons == currentButtons) return
        currentButtons = nextButtons
        sendRawReport(0, 0, 0)
    }

    fun clickButton(buttonMask: Int) {
        val prev = currentButtons
        currentButtons = prev or buttonMask
        sendRawReport(0, 0, 0)
        currentButtons = prev and buttonMask.inv()
        sendRawReport(0, 0, 0)
    }

    private fun sendMouseMotion(dx: Int, dy: Int, wheel: Int) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return
        val deviceProxy = hidDevice ?: return
        val host = connectedDevice ?: return
        if (!hasConnectPermission()) return

        val reports = HidReportAccumulator.buildChunkedReports(
            buttons = currentButtons,
            dx = dx,
            dy = dy,
            wheel = wheel,
            bootMode = isBootProtocol
        )
        for (report in reports) {
            try {
                deviceProxy.sendReport(host, 0, report)
            } catch (_: SecurityException) {
                break
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun sendRawReport(dx: Int, dy: Int, wheel: Int) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return
        val deviceProxy = hidDevice ?: return
        val host = connectedDevice ?: return
        if (!hasConnectPermission()) return

        val payload = HidReportAccumulator.encodeReport(
            buttons = currentButtons,
            dx = dx,
            dy = dy,
            wheel = wheel,
            bootMode = isBootProtocol
        )
        try {
            deviceProxy.sendReport(host, 0, payload)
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

        return devices.map { device ->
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
        _state.value = ConnectionState.ReadyDisconnected(
            bondedHosts = hosts,
            preferredHost = preferred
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
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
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
        }
        hidDevice = null
        connectedDevice = null
        isAppRegistered = false
        isBootProtocol = false
        currentButtons = 0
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
