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
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.example.databinding.ActivityMainBinding
import com.example.databinding.ItemBondedHostBinding
import com.example.hid.BondedHost
import com.example.hid.ConnectionState
import com.example.hid.HostCategory
import com.example.ui.ThemeColors
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private lateinit var binding: ActivityMainBinding
    private val viewModel: MouseViewModel by viewModels()

    private var scrollRepeatJob: Job? = null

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
        setupConnectScreen()
        setupMouseScreen()
        setupBackNavigation()
        observeState()

        if (!viewModel.hasConnectPermission() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            requestBluetoothPermissions()
        }
    }

    override fun onResume() {
        super.onResume()
        viewModel.refreshBluetoothState()
    }

    override fun onPause() {
        super.onPause()
        scrollRepeatJob?.cancel()
        scrollRepeatJob = null
        viewModel.releaseHeldInputs()
    }

    override fun onDestroy() {
        updateShowWhenLocked(false)
        super.onDestroy()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (viewModel.connectionState.value is ConnectionState.Connected) {
            when (keyCode) {
                KeyEvent.KEYCODE_VOLUME_UP -> {
                    if (event?.repeatCount == 0) {
                        viewModel.onVolumeUpChanged(true)
                    }
                    return true
                }
                KeyEvent.KEYCODE_VOLUME_DOWN -> {
                    if (event?.repeatCount == 0) {
                        viewModel.onVolumeDownChanged(true)
                    }
                    return true
                }
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent?): Boolean {
        if (viewModel.connectionState.value is ConnectionState.Connected) {
            when (keyCode) {
                KeyEvent.KEYCODE_VOLUME_UP -> {
                    viewModel.onVolumeUpChanged(false)
                    return true
                }
                KeyEvent.KEYCODE_VOLUME_DOWN -> {
                    viewModel.onVolumeDownChanged(false)
                    return true
                }
            }
        }
        return super.onKeyUp(keyCode, event)
    }

    private fun applyEdgeToEdgeInsets() {
        applyPaddingInsets(binding.connectScreenRoot)
        applyPaddingInsets(binding.mouseScreenRoot)
    }

    private fun applyPaddingInsets(target: View) {
        val baseLeft = target.paddingLeft
        val baseTop = target.paddingTop
        val baseRight = target.paddingRight
        val baseBottom = target.paddingBottom

        ViewCompat.setOnApplyWindowInsetsListener(target) { view, insets ->
            val sysBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.updatePadding(
                left = baseLeft + sysBars.left,
                top = baseTop + sysBars.top,
                right = baseRight + sysBars.right,
                bottom = baseBottom + sysBars.bottom
            )
            insets
        }
    }

    private fun setupBackNavigation() {
        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    val state = viewModel.connectionState.value
                    if (state is ConnectionState.Connected || state is ConnectionState.Connecting) {
                        viewModel.disconnect()
                    } else {
                        isEnabled = false
                        onBackPressedDispatcher.onBackPressed()
                    }
                }
            }
        )
    }

    private fun setupConnectScreen() {
        binding.btnConnectAction.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            handleConnectScreenAction()
        }
        binding.btnDiscoverable.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            requestDiscoverable()
        }
        binding.btnBluetoothSettings.setOnClickListener {
            openSystemBluetoothSettings()
        }
    }

    private fun setupMouseScreen() {
        binding.trackpadView.apply {
            onMove = { dx, dy -> viewModel.onTrackpadMove(dx, dy) }
            onScroll = { dWheel -> viewModel.onTrackpadScroll(dWheel, 0f) }
            onPrimaryTap = { viewModel.onPrimaryTap() }
            onSecondaryTap = { viewModel.onSecondaryTap() }
            onDragStateChanged = { dragging ->
                viewModel.onLeftButtonChanged(dragging)
                binding.dragIndicatorChip.visibility = if (dragging) View.VISIBLE else View.GONE
            }
        }

        // Middle button = Right mouse click/press
        setupHoldButton(binding.btnRightClick) { pressed ->
            viewModel.onRightButtonChanged(pressed)
        }

        // 4 directional scroll buttons (single tap + continuous hold auto-repeat)
        setupScrollButton(binding.btnScrollUp, dWheel = 1f, dPan = 0f)
        setupScrollButton(binding.btnScrollDown, dWheel = -1f, dPan = 0f)
        setupScrollButton(binding.btnScrollLeft, dWheel = 0f, dPan = -1f)
        setupScrollButton(binding.btnScrollRight, dWheel = 0f, dPan = 1f)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupHoldButton(button: View, onStateChanged: (Boolean) -> Unit) {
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

    @SuppressLint("ClickableViewAccessibility")
    private fun setupScrollButton(button: View, dWheel: Float, dPan: Float) {
        button.setOnTouchListener { view, event ->
            if (!view.isEnabled) return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    view.isPressed = true
                    view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    viewModel.onTrackpadScroll(dWheel, dPan)
                    scrollRepeatJob?.cancel()
                    scrollRepeatJob = lifecycleScope.launch {
                        delay(210L)
                        while (isActive) {
                            viewModel.onTrackpadScroll(dWheel, dPan)
                            delay(55L)
                        }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    view.isPressed = false
                    scrollRepeatJob?.cancel()
                    scrollRepeatJob = null
                    view.performClick()
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    view.isPressed = false
                    scrollRepeatJob?.cancel()
                    scrollRepeatJob = null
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
        val activeColor = ThemeColors.resolveColor(
            this,
            R.attr.colorPrimary,
            0xFF67D4F5.toInt()
        )
        val idleDotColor = ThemeColors.resolveColor(
            this,
            R.attr.colorOutline,
            0xFF88919C.toInt()
        )
        val errorDotColor = ThemeColors.resolveColor(
            this,
            R.attr.colorError,
            0xFFCF6679.toInt()
        )

        val isConnected = state is ConnectionState.Connected
        val targetScreen = if (isConnected) SCREEN_MOUSE else SCREEN_CONNECT
        if (binding.screenFlipper.displayedChild != targetScreen) {
            binding.screenFlipper.displayedChild = targetScreen
        }

        if (!isConnected) {
            scrollRepeatJob?.cancel()
            scrollRepeatJob = null
            binding.dragIndicatorChip.visibility = View.GONE
        }

        binding.trackpadView.isInputActive = isConnected
        updateShowWhenLocked(isConnected)

        when (state) {
            is ConnectionState.Unsupported -> {
                binding.connectStatusDot.imageTintList = ColorStateList.valueOf(errorDotColor)
                binding.connectStatusTitle.text = getString(R.string.status_unsupported)
                binding.connectStatusSubtitle.text = state.reason
                binding.btnConnectAction.visibility = View.GONE
                binding.btnDiscoverable.isEnabled = false
                renderBondedHosts(emptyList(), enabled = false)
            }

            ConnectionState.PermissionRequired -> {
                binding.connectStatusDot.imageTintList = ColorStateList.valueOf(idleDotColor)
                binding.connectStatusTitle.text = getString(R.string.status_permission_needed)
                binding.connectStatusSubtitle.text = getString(R.string.subtitle_permission_needed)
                binding.btnConnectAction.visibility = View.VISIBLE
                binding.btnConnectAction.text = getString(R.string.action_grant_permission)
                binding.btnDiscoverable.isEnabled = false
                renderBondedHosts(emptyList(), enabled = false)
            }

            ConnectionState.BluetoothDisabled -> {
                binding.connectStatusDot.imageTintList = ColorStateList.valueOf(idleDotColor)
                binding.connectStatusTitle.text = getString(R.string.status_bt_off)
                binding.connectStatusSubtitle.text = getString(R.string.subtitle_bt_off)
                binding.btnConnectAction.visibility = View.VISIBLE
                binding.btnConnectAction.text = getString(R.string.action_enable_bt)
                binding.btnDiscoverable.isEnabled = false
                renderBondedHosts(emptyList(), enabled = false)
            }

            is ConnectionState.ReadyDisconnected -> {
                binding.connectStatusDot.imageTintList = ColorStateList.valueOf(idleDotColor)
                binding.connectStatusTitle.text = getString(R.string.status_ready)
                binding.connectStatusSubtitle.text = if (state.bondedHosts.isEmpty()) {
                    getString(R.string.subtitle_ready_no_hosts)
                } else {
                    getString(R.string.subtitle_ready_hosts)
                }
                binding.btnConnectAction.visibility = View.GONE
                binding.btnDiscoverable.isEnabled = true
                renderBondedHosts(state.bondedHosts, enabled = true)
            }

            is ConnectionState.Connecting -> {
                binding.connectStatusDot.imageTintList = ColorStateList.valueOf(activeColor)
                binding.connectStatusTitle.text = getString(R.string.status_connecting, state.hostName)
                binding.connectStatusSubtitle.text = getString(R.string.subtitle_connecting)
                binding.btnConnectAction.visibility = View.VISIBLE
                binding.btnConnectAction.text = getString(R.string.action_cancel)
                binding.btnDiscoverable.isEnabled = false
                renderBondedHosts(viewModel.getBondedHosts(), enabled = false)
            }

            is ConnectionState.Connected -> {
                binding.mouseStatusDot.imageTintList = ColorStateList.valueOf(activeColor)
                binding.mouseConnectedHostTitle.text = getString(R.string.status_connected, state.hostName)
            }

            is ConnectionState.Error -> {
                binding.connectStatusDot.imageTintList = ColorStateList.valueOf(errorDotColor)
                binding.connectStatusTitle.text = getString(R.string.status_error)
                binding.connectStatusSubtitle.text = state.message
                binding.btnConnectAction.visibility = View.GONE
                binding.btnDiscoverable.isEnabled = true
                renderBondedHosts(state.bondedHosts, enabled = true)
            }
        }
    }

    private fun renderBondedHosts(hosts: List<BondedHost>, enabled: Boolean) {
        binding.connectHostsContainer.removeAllViews()
        if (hosts.isEmpty()) {
            binding.connectEmptyContainer.visibility = View.VISIBLE
            binding.connectHostsContainer.visibility = View.GONE
            return
        }

        binding.connectEmptyContainer.visibility = View.GONE
        binding.connectHostsContainer.visibility = View.VISIBLE
        val inflater = LayoutInflater.from(this)
        hosts.forEach { host ->
            val itemBinding = ItemBondedHostBinding.inflate(
                inflater,
                binding.connectHostsContainer,
                false
            )
            itemBinding.hostName.text = host.name
            itemBinding.hostAddress.text = host.address
            itemBinding.hostLastUsedBadge.visibility =
                if (host.isLastConnected) View.VISIBLE else View.GONE
            itemBinding.hostIcon.setImageResource(
                when (host.category) {
                    HostCategory.COMPUTER -> R.drawable.ic_computer
                    HostCategory.PHONE_OR_TABLET -> R.drawable.ic_smartphone
                    HostCategory.OTHER -> R.drawable.ic_bluetooth
                }
            )
            itemBinding.root.isEnabled = enabled
            itemBinding.root.alpha = if (enabled) 1f else 0.55f
            itemBinding.root.setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                viewModel.connectToHost(host.address)
            }
            binding.connectHostsContainer.addView(itemBinding.root)
        }
    }

    private fun handleConnectScreenAction() {
        when (val state = viewModel.connectionState.value) {
            is ConnectionState.Unsupported -> {
                Toast.makeText(this, state.reason, Toast.LENGTH_SHORT).show()
            }
            ConnectionState.PermissionRequired -> requestBluetoothPermissions()
            ConnectionState.BluetoothDisabled -> promptEnableBluetooth()
            is ConnectionState.Connecting -> viewModel.disconnect()
            else -> viewModel.refreshBluetoothState()
        }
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

    @Suppress("DEPRECATION")
    private fun updateShowWhenLocked(showWhenLocked: Boolean) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(showWhenLocked)
        } else {
            if (showWhenLocked) {
                window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED)
            } else {
                window.clearFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED)
            }
        }
    }

    private companion object {
        const val SCREEN_CONNECT = 0
        const val SCREEN_MOUSE = 1
    }
}
