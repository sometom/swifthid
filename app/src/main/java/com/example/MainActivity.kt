package com.example

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.bluetooth.BluetoothAdapter
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.Button
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import android.widget.ViewFlipper
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import com.example.hid.BondedHost
import com.example.hid.ConnectionState
import com.example.hid.HostCategory
import com.example.ui.ThemeColors
import com.example.ui.TrackpadView

class MainActivity : Activity() {

    private val appSession: SwiftHidApplication
        get() = application as SwiftHidApplication

    private val mainHandler = Handler(Looper.getMainLooper())
    private var scrollRepeatRunnable: Runnable? = null
    private var rightHoldRunnable: Runnable? = null
    private var rightSingleTapRunnable: Runnable? = null
    private var rightButtonHeld = false
    private var rightPendingSingleTap = false
    private var rightHandledDoubleTap = false

    private lateinit var screenFlipper: ViewFlipper
    private lateinit var connectScreenRoot: View
    private lateinit var mouseScreenRoot: View
    private lateinit var connectStatusDot: ImageView
    private lateinit var connectStatusTitle: TextView
    private lateinit var connectStatusSubtitle: TextView
    private lateinit var btnConnectAction: Button
    private lateinit var connectHostsContainer: LinearLayout
    private lateinit var connectEmptyContainer: View
    private lateinit var btnDiscoverable: Button
    private lateinit var btnBluetoothSettings: Button

    private lateinit var mouseStatusDot: ImageView
    private lateinit var mouseConnectedHostTitle: TextView
    private lateinit var trackpadView: TrackpadView
    private lateinit var dragIndicatorChip: TextView
    private lateinit var btnScrollUp: Button
    private lateinit var btnScrollDown: Button
    private lateinit var btnScrollLeft: ImageButton
    private lateinit var btnScrollRight: ImageButton
    private lateinit var btnRightClick: Button

    private var backInvokedRegistered = false
    private val backInvokedCallback: Any? by lazy {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            OnBackInvokedCallback {
                handleBackWhileActive()
            }
        } else {
            null
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        setupEdgeToEdge()

        bindViews()
        applyEdgeToEdgeInsets()
        setupConnectScreen()
        setupMouseScreen()
        syncLockScreenVisibility(appSession.connectionState is ConnectionState.Connected)

        if (!appSession.hasConnectPermission() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            requestBluetoothPermissions()
        }
    }

    override fun onStart() {
        super.onStart()
        syncLockScreenVisibility(appSession.connectionState is ConnectionState.Connected)
        appSession.setStateListener { renderState(it) }
    }

    override fun onResume() {
        super.onResume()
        appSession.refreshBluetoothState()
        syncLockScreenVisibility(appSession.connectionState is ConnectionState.Connected)
    }

    override fun onPause() {
        super.onPause()
        stopScrollRepeat()
        resetRightClickGestureState()
        appSession.releaseHeldInputs()
    }

    override fun onStop() {
        appSession.setStateListener(null)
        super.onStop()
    }

    override fun onDestroy() {
        unregisterPredictiveBackIfNeeded()
        if (isFinishing && !isChangingConfigurations) {
            syncLockScreenVisibility(false)
            appSession.disconnect()
        }
        super.onDestroy()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (!handleBackWhileActive()) {
            @Suppress("DEPRECATION")
            super.onBackPressed()
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_BLUETOOTH_PERMS) {
            appSession.refreshBluetoothState()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_ENABLE_BT || requestCode == REQ_DISCOVERABLE) {
            appSession.refreshBluetoothState()
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (appSession.connectionState is ConnectionState.Connected) {
            when (keyCode) {
                KeyEvent.KEYCODE_VOLUME_UP -> {
                    if (event?.repeatCount == 0) {
                        appSession.onVolumeUpChanged(true)
                    }
                    return true
                }
                KeyEvent.KEYCODE_VOLUME_DOWN -> {
                    if (event?.repeatCount == 0) {
                        appSession.onVolumeDownChanged(true)
                    }
                    return true
                }
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent?): Boolean {
        if (appSession.connectionState is ConnectionState.Connected) {
            when (keyCode) {
                KeyEvent.KEYCODE_VOLUME_UP -> {
                    appSession.onVolumeUpChanged(false)
                    return true
                }
                KeyEvent.KEYCODE_VOLUME_DOWN -> {
                    appSession.onVolumeDownChanged(false)
                    return true
                }
            }
        }
        return super.onKeyUp(keyCode, event)
    }

    private fun bindViews() {
        screenFlipper = findViewById(R.id.screenFlipper)
        connectScreenRoot = findViewById(R.id.connectScreenRoot)
        mouseScreenRoot = findViewById(R.id.mouseScreenRoot)
        connectStatusDot = findViewById(R.id.connectStatusDot)
        connectStatusTitle = findViewById(R.id.connectStatusTitle)
        connectStatusSubtitle = findViewById(R.id.connectStatusSubtitle)
        btnConnectAction = findViewById(R.id.btnConnectAction)
        connectHostsContainer = findViewById(R.id.connectHostsContainer)
        connectEmptyContainer = findViewById(R.id.connectEmptyContainer)
        btnDiscoverable = findViewById(R.id.btnDiscoverable)
        btnBluetoothSettings = findViewById(R.id.btnBluetoothSettings)

        mouseStatusDot = findViewById(R.id.mouseStatusDot)
        mouseConnectedHostTitle = findViewById(R.id.mouseConnectedHostTitle)
        trackpadView = findViewById(R.id.trackpadView)
        dragIndicatorChip = findViewById(R.id.dragIndicatorChip)
        btnScrollUp = findViewById(R.id.btnScrollUp)
        btnScrollDown = findViewById(R.id.btnScrollDown)
        btnScrollLeft = findViewById(R.id.btnScrollLeft)
        btnScrollRight = findViewById(R.id.btnScrollRight)
        btnRightClick = findViewById(R.id.btnRightClick)
    }

    private fun setupEdgeToEdge() {
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        val isNight = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.setDecorFitsSystemWindows(false)
            window.insetsController?.let { controller ->
                val lightMask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                    WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
                controller.setSystemBarsAppearance(if (isNight) 0 else lightMask, lightMask)
            }
        } else {
            @Suppress("DEPRECATION")
            var flags = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            if (!isNight) {
                @Suppress("DEPRECATION")
                flags = flags or View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or
                    View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
            }
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = flags
        }
    }

    private fun applyEdgeToEdgeInsets() {
        applyPaddingInsets(connectScreenRoot)
        applyPaddingInsets(mouseScreenRoot)
    }

    private fun applyPaddingInsets(target: View) {
        val baseLeft = target.paddingLeft
        val baseTop = target.paddingTop
        val baseRight = target.paddingRight
        val baseBottom = target.paddingBottom

        target.setOnApplyWindowInsetsListener { view, insets ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val sysBars = insets.getInsets(WindowInsets.Type.systemBars())
                view.setPadding(
                    baseLeft + sysBars.left,
                    baseTop + sysBars.top,
                    baseRight + sysBars.right,
                    baseBottom + sysBars.bottom
                )
            } else {
                @Suppress("DEPRECATION")
                view.setPadding(
                    baseLeft + insets.systemWindowInsetLeft,
                    baseTop + insets.systemWindowInsetTop,
                    baseRight + insets.systemWindowInsetRight,
                    baseBottom + insets.systemWindowInsetBottom
                )
            }
            insets
        }
    }

    private fun handleBackWhileActive(): Boolean {
        val state = appSession.connectionState
        return if (state is ConnectionState.Connected || state is ConnectionState.Connecting) {
            appSession.disconnect()
            true
        } else {
            false
        }
    }

    private fun syncPredictiveBackCallback(shouldIntercept: Boolean) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val cb = backInvokedCallback as? OnBackInvokedCallback ?: return
        if (shouldIntercept && !backInvokedRegistered) {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(
                OnBackInvokedDispatcher.PRIORITY_DEFAULT,
                cb
            )
            backInvokedRegistered = true
        } else if (!shouldIntercept && backInvokedRegistered) {
            onBackInvokedDispatcher.unregisterOnBackInvokedCallback(cb)
            backInvokedRegistered = false
        }
    }

    private fun unregisterPredictiveBackIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && backInvokedRegistered) {
            (backInvokedCallback as? OnBackInvokedCallback)?.let {
                onBackInvokedDispatcher.unregisterOnBackInvokedCallback(it)
            }
            backInvokedRegistered = false
        }
    }

    private fun setupConnectScreen() {
        btnConnectAction.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            handleConnectScreenAction()
        }
        btnDiscoverable.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            requestDiscoverable()
        }
        btnBluetoothSettings.setOnClickListener {
            openSystemBluetoothSettings()
        }
    }

    private fun setupMouseScreen() {
        trackpadView.apply {
            onMove = { dx, dy -> appSession.onTrackpadMove(dx, dy) }
            onScroll = { dWheel -> appSession.onTrackpadScroll(dWheel, 0f) }
            onPrimaryTap = { appSession.onPrimaryTap() }
            onSecondaryTap = { appSession.onSecondaryTap() }
            onDragStateChanged = { dragging ->
                appSession.onLeftButtonChanged(dragging)
                dragIndicatorChip.visibility = if (dragging) View.VISIBLE else View.GONE
            }
        }

        setupRightClickButton(btnRightClick)

        setupScrollButton(btnScrollUp, dWheel = 1f, dPan = 0f)
        setupScrollButton(btnScrollDown, dWheel = -1f, dPan = 0f)
        setupScrollButton(btnScrollLeft, dWheel = 0f, dPan = -1f)
        setupScrollButton(btnScrollRight, dWheel = 0f, dPan = 1f)
    }

    private fun syncLockScreenVisibility(showWhenLocked: Boolean) {
        setShowWhenLocked(showWhenLocked)
        @Suppress("DEPRECATION")
        if (showWhenLocked) {
            window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupRightClickButton(button: View) {
        button.setOnTouchListener { view, event ->
            if (!view.isEnabled) return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    view.isPressed = true
                    view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    rightHoldRunnable?.let { mainHandler.removeCallbacks(it) }
                    rightHoldRunnable = null

                    if (rightPendingSingleTap) {
                        rightSingleTapRunnable?.let { mainHandler.removeCallbacks(it) }
                        rightSingleTapRunnable = null
                        rightPendingSingleTap = false
                        rightHandledDoubleTap = true
                        rightButtonHeld = false
                        view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                        appSession.onMediaPlayPause()
                        return@setOnTouchListener true
                    }

                    rightHandledDoubleTap = false
                    rightButtonHeld = false
                    val holdRunnable = Runnable {
                        rightHoldRunnable = null
                        if (!rightHandledDoubleTap && !rightButtonHeld) {
                            rightButtonHeld = true
                            view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                            appSession.onRightButtonChanged(true)
                        }
                    }
                    rightHoldRunnable = holdRunnable
                    mainHandler.postDelayed(holdRunnable, RIGHT_HOLD_DELAY_MS)
                    true
                }
                MotionEvent.ACTION_UP -> {
                    view.isPressed = false
                    rightHoldRunnable?.let { mainHandler.removeCallbacks(it) }
                    rightHoldRunnable = null

                    when {
                        rightHandledDoubleTap -> {
                            rightHandledDoubleTap = false
                        }
                        rightButtonHeld -> {
                            rightButtonHeld = false
                            appSession.onRightButtonChanged(false)
                        }
                        else -> {
                            rightPendingSingleTap = true
                            rightSingleTapRunnable?.let { mainHandler.removeCallbacks(it) }
                            val singleTapRunnable = Runnable {
                                rightSingleTapRunnable = null
                                rightPendingSingleTap = false
                                appSession.onSecondaryTap()
                            }
                            rightSingleTapRunnable = singleTapRunnable
                            mainHandler.postDelayed(singleTapRunnable, RIGHT_DOUBLE_TAP_WINDOW_MS)
                        }
                    }
                    view.performClick()
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    resetRightClickGestureState()
                    true
                }
                else -> false
            }
        }
    }

    private fun resetRightClickGestureState() {
        btnRightClick.isPressed = false
        rightHoldRunnable?.let { mainHandler.removeCallbacks(it) }
        rightHoldRunnable = null
        rightSingleTapRunnable?.let { mainHandler.removeCallbacks(it) }
        rightSingleTapRunnable = null
        rightPendingSingleTap = false
        rightHandledDoubleTap = false
        if (rightButtonHeld) {
            rightButtonHeld = false
            appSession.onRightButtonChanged(false)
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
                    appSession.onTrackpadScroll(dWheel, dPan)
                    startScrollRepeat(dWheel, dPan)
                    true
                }
                MotionEvent.ACTION_UP -> {
                    view.isPressed = false
                    stopScrollRepeat()
                    view.performClick()
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    view.isPressed = false
                    stopScrollRepeat()
                    true
                }
                else -> false
            }
        }
    }

    private fun startScrollRepeat(dWheel: Float, dPan: Float) {
        stopScrollRepeat()
        val runnable = object : Runnable {
            override fun run() {
                appSession.onTrackpadScroll(dWheel, dPan)
                mainHandler.postDelayed(this, SCROLL_REPEAT_INTERVAL_MS)
            }
        }
        scrollRepeatRunnable = runnable
        mainHandler.postDelayed(runnable, SCROLL_REPEAT_DELAY_MS)
    }

    private fun stopScrollRepeat() {
        scrollRepeatRunnable?.let { mainHandler.removeCallbacks(it) }
        scrollRepeatRunnable = null
    }

    private fun renderState(state: ConnectionState) {
        val activeColor = ThemeColors.resolveColor(this, R.attr.colorPrimary, 0xFF67D4F5.toInt())
        val idleDotColor = ThemeColors.resolveColor(this, R.attr.colorOutline, 0xFF88919C.toInt())
        val errorDotColor = ThemeColors.resolveColor(this, R.attr.colorError, 0xFFCF6679.toInt())

        val isConnected = state is ConnectionState.Connected
        val isActiveOrConnecting = isConnected || state is ConnectionState.Connecting
        val targetScreen = if (isConnected) SCREEN_MOUSE else SCREEN_CONNECT
        if (screenFlipper.displayedChild != targetScreen) {
            screenFlipper.displayedChild = targetScreen
        }

        if (!isConnected) {
            stopScrollRepeat()
            resetRightClickGestureState()
            dragIndicatorChip.visibility = View.GONE
        }

        trackpadView.isInputActive = isConnected
        syncLockScreenVisibility(isConnected)
        syncPredictiveBackCallback(isActiveOrConnecting)

        when (state) {
            is ConnectionState.Unsupported -> {
                connectStatusDot.imageTintList = ColorStateList.valueOf(errorDotColor)
                connectStatusTitle.text = getString(R.string.status_unsupported)
                connectStatusSubtitle.text = state.reason
                btnConnectAction.visibility = View.GONE
                btnDiscoverable.isEnabled = false
                renderBondedHosts(emptyList(), enabled = false)
            }

            ConnectionState.PermissionRequired -> {
                connectStatusDot.imageTintList = ColorStateList.valueOf(idleDotColor)
                connectStatusTitle.text = getString(R.string.status_permission_needed)
                connectStatusSubtitle.text = getString(R.string.subtitle_permission_needed)
                btnConnectAction.visibility = View.VISIBLE
                btnConnectAction.text = getString(R.string.action_grant_permission)
                btnDiscoverable.isEnabled = false
                renderBondedHosts(emptyList(), enabled = false)
            }

            ConnectionState.BluetoothDisabled -> {
                connectStatusDot.imageTintList = ColorStateList.valueOf(idleDotColor)
                connectStatusTitle.text = getString(R.string.status_bt_off)
                connectStatusSubtitle.text = getString(R.string.subtitle_bt_off)
                btnConnectAction.visibility = View.VISIBLE
                btnConnectAction.text = getString(R.string.action_enable_bt)
                btnDiscoverable.isEnabled = false
                renderBondedHosts(emptyList(), enabled = false)
            }

            is ConnectionState.ReadyDisconnected -> {
                connectStatusDot.imageTintList = ColorStateList.valueOf(idleDotColor)
                connectStatusTitle.text = getString(R.string.status_ready)
                connectStatusSubtitle.text = if (state.bondedHosts.isEmpty()) {
                    getString(R.string.subtitle_ready_no_hosts)
                } else {
                    getString(R.string.subtitle_ready_hosts)
                }
                btnConnectAction.visibility = View.GONE
                btnDiscoverable.isEnabled = true
                renderBondedHosts(state.bondedHosts, enabled = true)
            }

            is ConnectionState.Connecting -> {
                connectStatusDot.imageTintList = ColorStateList.valueOf(activeColor)
                connectStatusTitle.text = getString(R.string.status_connecting, state.hostName)
                connectStatusSubtitle.text = getString(R.string.subtitle_connecting)
                btnConnectAction.visibility = View.VISIBLE
                btnConnectAction.text = getString(R.string.action_cancel)
                btnDiscoverable.isEnabled = false
                renderBondedHosts(appSession.getBondedHosts(), enabled = false)
            }

            is ConnectionState.Connected -> {
                mouseStatusDot.imageTintList = ColorStateList.valueOf(activeColor)
                mouseConnectedHostTitle.text = getString(R.string.status_connected, state.hostName)
            }

            is ConnectionState.Error -> {
                connectStatusDot.imageTintList = ColorStateList.valueOf(errorDotColor)
                connectStatusTitle.text = getString(R.string.status_error)
                connectStatusSubtitle.text = state.message
                btnConnectAction.visibility = View.GONE
                btnDiscoverable.isEnabled = true
                renderBondedHosts(state.bondedHosts, enabled = true)
            }
        }
    }

    private fun renderBondedHosts(hosts: List<BondedHost>, enabled: Boolean) {
        connectHostsContainer.removeAllViews()
        if (hosts.isEmpty()) {
            connectEmptyContainer.visibility = View.VISIBLE
            connectHostsContainer.visibility = View.GONE
            return
        }

        connectEmptyContainer.visibility = View.GONE
        connectHostsContainer.visibility = View.VISIBLE
        val inflater = LayoutInflater.from(this)
        hosts.forEach { host ->
            val row = inflater.inflate(R.layout.item_bonded_host, connectHostsContainer, false)
            row.findViewById<TextView>(R.id.hostName).text = host.name
            row.findViewById<TextView>(R.id.hostAddress).text = host.address
            row.findViewById<View>(R.id.hostLastUsedBadge).visibility =
                if (host.isLastConnected) View.VISIBLE else View.GONE
            row.findViewById<ImageView>(R.id.hostIcon).setImageResource(
                when (host.category) {
                    HostCategory.COMPUTER -> R.drawable.ic_computer
                    HostCategory.PHONE_OR_TABLET -> R.drawable.ic_smartphone
                    HostCategory.OTHER -> R.drawable.ic_bluetooth
                }
            )
            row.isEnabled = enabled
            row.alpha = if (enabled) 1f else 0.55f
            row.setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                appSession.connectToHost(host.address)
            }
            connectHostsContainer.addView(row)
        }
    }

    private fun handleConnectScreenAction() {
        when (val state = appSession.connectionState) {
            is ConnectionState.Unsupported -> {
                Toast.makeText(this, state.reason, Toast.LENGTH_SHORT).show()
            }
            ConnectionState.PermissionRequired -> requestBluetoothPermissions()
            ConnectionState.BluetoothDisabled -> promptEnableBluetooth()
            is ConnectionState.Connecting -> appSession.disconnect()
            else -> appSession.refreshBluetoothState()
        }
    }

    private fun requestBluetoothPermissions() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            requestPermissions(
                arrayOf(
                    Manifest.permission.BLUETOOTH_CONNECT,
                    Manifest.permission.BLUETOOTH_ADVERTISE
                ),
                REQ_BLUETOOTH_PERMS
            )
        }
    }

    private fun promptEnableBluetooth() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !appSession.hasConnectPermission()) {
            requestBluetoothPermissions()
            return
        }
        @Suppress("DEPRECATION")
        startActivityForResult(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE), REQ_ENABLE_BT)
    }

    private fun requestDiscoverable() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !appSession.hasAdvertisePermission()) {
            requestBluetoothPermissions()
            return
        }
        val intent = Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE).apply {
            putExtra(BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, 120)
        }
        @Suppress("DEPRECATION")
        startActivityForResult(intent, REQ_DISCOVERABLE)
    }

    private fun openSystemBluetoothSettings() {
        startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
    }

    private companion object {
        const val SCREEN_CONNECT = 0
        const val SCREEN_MOUSE = 1
        const val REQ_BLUETOOTH_PERMS = 101
        const val REQ_ENABLE_BT = 102
        const val REQ_DISCOVERABLE = 103
        const val SCROLL_REPEAT_DELAY_MS = 210L
        const val SCROLL_REPEAT_INTERVAL_MS = 55L
        const val RIGHT_HOLD_DELAY_MS = 220L
        const val RIGHT_DOUBLE_TAP_WINDOW_MS = 240L
    }
}
