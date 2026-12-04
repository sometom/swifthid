package com.example

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.content.Intent
import android.content.res.ColorStateList
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.example.databinding.ActivityMainBinding
import com.example.hid.ConnectionState
import com.example.ui.HostPickerBottomSheet
import com.google.android.material.R as MaterialR
import com.google.android.material.color.MaterialColors
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private val viewModel: MouseViewModel by viewModels()

    private val bluetoothPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { _ ->
        viewModel.refreshBluetoothState()
    }

    private val enableBluetoothLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        viewModel.refreshBluetoothState()
    }

    private val discoverableLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        viewModel.refreshBluetoothState()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        applyEdgeToEdgeInsets()
        setupTrackpad()
        setupButtons()
        observeState()

        if (!viewModel.hasConnectPermission() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            requestBluetoothPermissions()
        }
    }

    override fun onResume() {
        super.onResume()
        viewModel.refreshBluetoothState()
    }

    private fun applyEdgeToEdgeInsets() {
        val baseStart = binding.rootContainer.paddingStart
        val baseTop = binding.rootContainer.paddingTop
        val baseEnd = binding.rootContainer.paddingEnd
        val baseBottom = binding.rootContainer.paddingBottom

        ViewCompat.setOnApplyWindowInsetsListener(binding.rootContainer) { view, insets ->
            val sysBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.updatePadding(
                left = baseStart + sysBars.left,
                top = baseTop + sysBars.top,
                right = baseEnd + sysBars.right,
                bottom = baseBottom + sysBars.bottom
            )
            insets
        }
    }

    private fun setupTrackpad() {
        binding.trackpadView.apply {
            onMove = { dx, dy -> viewModel.onTrackpadMove(dx, dy) }
            onScroll = { dWheel -> viewModel.onTrackpadScroll(dWheel) }
            onPrimaryTap = { viewModel.onPrimaryTap() }
            onSecondaryTap = { viewModel.onSecondaryTap() }
            onDragStateChanged = { dragging ->
                viewModel.onLeftButtonChanged(dragging)
                binding.dragIndicatorChip.visibility = if (dragging) View.VISIBLE else View.GONE
            }
            onDisconnectedTap = { handlePrimaryConnectAction() }
        }
    }

    private fun setupButtons() {
        binding.btnConnectToggle.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            handlePrimaryConnectAction()
        }

        binding.statusTitle.setOnClickListener {
            val state = viewModel.connectionState.value
            if (state is ConnectionState.ReadyDisconnected || state is ConnectionState.Error) {
                showHostPicker()
            }
        }

        binding.btnBluetoothSettings.setOnClickListener {
            openSystemBluetoothSettings()
        }

        setupMouseHoldButton(binding.btnLeftClick) { pressed ->
            viewModel.onLeftButtonChanged(pressed)
        }
        setupMouseHoldButton(binding.btnRightClick) { pressed ->
            viewModel.onRightButtonChanged(pressed)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupMouseHoldButton(button: View, onStateChanged: (Boolean) -> Unit) {
        button.setOnTouchListener { view, event ->
            if (!view.isEnabled) return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    view.isPressed = true
                    view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    onStateChanged(true)
                    true
                }
                MotionEvent.ACTION_UP -> {
                    view.isPressed = false
                    onStateChanged(false)
                    view.performClick()
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    view.isPressed = false
                    onStateChanged(false)
                    true
                }
                else -> false
            }
        }
    }

    private fun observeState() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.connectionState.collect { renderState(it) }
            }
        }
    }

    private fun renderState(state: ConnectionState) {
        val activeColor = MaterialColors.getColor(
            binding.root,
            MaterialR.attr.colorPrimary,
            0xFF67D4F5.toInt()
        )
        val idleDotColor = MaterialColors.getColor(
            binding.root,
            MaterialR.attr.colorOutline,
            0xFF88919C.toInt()
        )
        val errorDotColor = MaterialColors.getColor(
            binding.root,
            MaterialR.attr.colorError,
            0xFFCF6679.toInt()
        )

        val isConnected = state is ConnectionState.Connected
        binding.trackpadView.isInputActive = isConnected
        binding.trackpadView.keepScreenOn = isConnected
        binding.btnLeftClick.isEnabled = isConnected
        binding.btnRightClick.isEnabled = isConnected
        binding.btnLeftClick.alpha = if (isConnected) 1f else 0.52f
        binding.btnRightClick.alpha = if (isConnected) 1f else 0.52f

        binding.trackpadOverlayHint.animate()
            .alpha(if (isConnected) 0f else 1f)
            .setDuration(180L)
            .withEndAction {
                binding.trackpadOverlayHint.visibility = if (isConnected) View.GONE else View.VISIBLE
            }
            .start()

        when (state) {
            is ConnectionState.Unsupported -> {
                binding.statusDot.imageTintList = ColorStateList.valueOf(errorDotColor)
                binding.statusTitle.text = getString(R.string.status_unsupported)
                binding.statusSubtitle.text = state.reason
                binding.btnConnectToggle.isEnabled = false
                binding.btnConnectToggle.text = getString(R.string.action_connect)
            }

            ConnectionState.PermissionRequired -> {
                binding.statusDot.imageTintList = ColorStateList.valueOf(idleDotColor)
                binding.statusTitle.text = getString(R.string.status_permission_needed)
                binding.statusSubtitle.text = getString(R.string.subtitle_permission_needed)
                binding.btnConnectToggle.isEnabled = true
                binding.btnConnectToggle.text = getString(R.string.action_grant_permission)
            }

            ConnectionState.BluetoothDisabled -> {
                binding.statusDot.imageTintList = ColorStateList.valueOf(idleDotColor)
                binding.statusTitle.text = getString(R.string.status_bt_off)
                binding.statusSubtitle.text = getString(R.string.subtitle_bt_off)
                binding.btnConnectToggle.isEnabled = true
                binding.btnConnectToggle.text = getString(R.string.action_enable_bt)
            }

            is ConnectionState.ReadyDisconnected -> {
                binding.statusDot.imageTintList = ColorStateList.valueOf(idleDotColor)
                val preferred = state.preferredHost
                if (preferred != null) {
                    binding.statusTitle.text = getString(R.string.status_ready_with_host, preferred.name)
                    binding.statusSubtitle.text = getString(R.string.subtitle_ready_single, preferred.name)
                } else {
                    binding.statusTitle.text = getString(R.string.status_ready)
                    binding.statusSubtitle.text = if (state.bondedHosts.isEmpty()) {
                        getString(R.string.subtitle_ready_no_hosts)
                    } else {
                        getString(R.string.subtitle_ready_multi)
                    }
                }
                binding.btnConnectToggle.isEnabled = true
                binding.btnConnectToggle.text = getString(R.string.action_connect)
            }

            is ConnectionState.Connecting -> {
                binding.statusDot.imageTintList = ColorStateList.valueOf(activeColor)
                binding.statusTitle.text = getString(R.string.status_connecting, state.hostName)
                binding.statusSubtitle.text = getString(R.string.subtitle_connecting)
                binding.btnConnectToggle.isEnabled = true
                binding.btnConnectToggle.text = getString(R.string.action_cancel)
            }

            is ConnectionState.Connected -> {
                binding.statusDot.imageTintList = ColorStateList.valueOf(activeColor)
                binding.statusTitle.text = getString(R.string.status_connected, state.hostName)
                binding.statusSubtitle.text = getString(R.string.subtitle_connected)
                binding.btnConnectToggle.isEnabled = true
                binding.btnConnectToggle.text = getString(R.string.action_disconnect)
            }

            is ConnectionState.Error -> {
                binding.statusDot.imageTintList = ColorStateList.valueOf(errorDotColor)
                binding.statusTitle.text = getString(R.string.status_error)
                binding.statusSubtitle.text = state.message
                binding.btnConnectToggle.isEnabled = true
                binding.btnConnectToggle.text = getString(R.string.action_connect)
            }
        }
    }

    private fun handlePrimaryConnectAction() {
        when (val state = viewModel.connectionState.value) {
            is ConnectionState.Unsupported -> {
                Snackbar.make(binding.root, state.reason, Snackbar.LENGTH_SHORT).show()
            }
            ConnectionState.PermissionRequired -> requestBluetoothPermissions()
            ConnectionState.BluetoothDisabled -> promptEnableBluetooth()
            is ConnectionState.ReadyDisconnected -> {
                val preferred = state.preferredHost
                if (preferred != null && state.bondedHosts.size == 1) {
                    viewModel.connectToHost(preferred.address)
                } else {
                    showHostPicker()
                }
            }
            is ConnectionState.Error -> showHostPicker()
            is ConnectionState.Connecting,
            is ConnectionState.Connected -> viewModel.disconnect()
        }
    }

    private fun showHostPicker() {
        if (supportFragmentManager.findFragmentByTag(HostPickerBottomSheet.TAG) != null) return
        val sheet = HostPickerBottomSheet().apply {
            hosts = viewModel.getBondedHosts()
            onHostSelected = { host -> viewModel.connectToHost(host.address) }
            onOpenBluetoothSettings = { openSystemBluetoothSettings() }
            onMakeDiscoverable = { requestDiscoverable() }
        }
        sheet.show(supportFragmentManager, HostPickerBottomSheet.TAG)
    }

    private fun requestBluetoothPermissions() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            bluetoothPermissionLauncher.launch(
                arrayOf(
                    Manifest.permission.BLUETOOTH_CONNECT,
                    Manifest.permission.BLUETOOTH_ADVERTISE
                )
            )
        }
    }

    private fun promptEnableBluetooth() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !viewModel.hasConnectPermission()) {
            requestBluetoothPermissions()
            return
        }
        enableBluetoothLauncher.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
    }

    private fun requestDiscoverable() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !viewModel.hasAdvertisePermission()) {
            requestBluetoothPermissions()
            return
        }
        val intent = Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE).apply {
            putExtra(BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, 120)
        }
        discoverableLauncher.launch(intent)
    }

    private fun openSystemBluetoothSettings() {
        startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
    }
}
