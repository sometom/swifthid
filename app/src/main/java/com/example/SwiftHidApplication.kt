package com.example

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import com.example.hid.BluetoothHidMouseController
import com.example.hid.BondedHost
import com.example.hid.ConnectionState
import com.example.hid.HidKeepAliveService
import com.example.hid.HidMouseDescriptor

class SwiftHidApplication : Application() {

    private val prefs: SharedPreferences by lazy {
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    private var uiStateListener: ((ConnectionState) -> Unit)? = null
    private var keepAliveActive = false
    private var keepAliveHost: String? = null

    val hidController: BluetoothHidMouseController by lazy {
        BluetoothHidMouseController(
            context = this,
            getLastConnectedAddress = { prefs.getString(KEY_LAST_HOST_ADDRESS, null) },
            onHostConnectedCallback = { address ->
                prefs.edit().putString(KEY_LAST_HOST_ADDRESS, address).apply()
            }
        ).apply {
            onStateChanged = { state ->
                syncKeepAliveService(state)
                uiStateListener?.invoke(state)
            }
            start()
        }
    }

    val connectionState: ConnectionState
        get() = hidController.currentState

    fun setStateListener(listener: ((ConnectionState) -> Unit)?) {
        uiStateListener = listener
        listener?.invoke(hidController.currentState)
    }

    private fun syncKeepAliveService(state: ConnectionState) {
        if (state is ConnectionState.Connected) {
            if (!keepAliveActive || keepAliveHost != state.hostName) {
                keepAliveActive = true
                keepAliveHost = state.hostName
                HidKeepAliveService.start(this, state.hostName)
            }
        } else if (keepAliveActive) {
            keepAliveActive = false
            keepAliveHost = null
            HidKeepAliveService.stop(this)
        }
    }

    fun refreshBluetoothState() = hidController.refreshAndEnsureInitialized()

    fun retryFromError() = hidController.refreshAndEnsureInitialized(clearError = true)

    fun pauseHidIfIdle(): Boolean = hidController.pauseIfDisconnected()

    fun hasConnectPermission(): Boolean = hidController.hasConnectPermission()

    fun getBondedHosts(): List<BondedHost> = hidController.loadBondedHosts()

    fun connectToHost(address: String) {
        prefs.edit().putString(KEY_LAST_HOST_ADDRESS, address).apply()
        hidController.connect(address)
    }

    fun disconnect() {
        hidController.disconnect()
        if (hidController.currentState !is ConnectionState.Connected && keepAliveActive) {
            keepAliveActive = false
            keepAliveHost = null
            HidKeepAliveService.stop(this)
        }
    }

    fun onTrackpadGestureReset() = hidController.resetMotionAccumulator()

    fun onTrackpadMove(dx: Float, dy: Float) = hidController.movePointer(dx, dy)

    fun onTrackpadScroll(dWheel: Float, dPan: Float = 0f) = hidController.scroll(dWheel, dPan)

    fun onPrimaryTap() = hidController.clickButton(HidMouseDescriptor.BUTTON_LEFT)

    fun onSecondaryTap() = hidController.clickButton(HidMouseDescriptor.BUTTON_RIGHT)

    fun onLeftButtonChanged(pressed: Boolean) =
        hidController.setButtonPressed(HidMouseDescriptor.BUTTON_LEFT, pressed)

    fun onRightButtonChanged(pressed: Boolean) =
        hidController.setButtonPressed(HidMouseDescriptor.BUTTON_RIGHT, pressed)

    fun onVolumeUpChanged(pressed: Boolean) =
        hidController.setConsumerKeyPressed(HidMouseDescriptor.CONSUMER_VOLUME_UP, pressed)

    fun onVolumeDownChanged(pressed: Boolean) =
        hidController.setConsumerKeyPressed(HidMouseDescriptor.CONSUMER_VOLUME_DOWN, pressed)

    fun onMediaPlayPause() =
        hidController.clickConsumerKey(HidMouseDescriptor.CONSUMER_PLAY_PAUSE)

    fun releaseHeldInputs() = hidController.releaseAllHeldInputs()

    private companion object {
        const val PREFS_NAME = "swifthid_prefs"
        const val KEY_LAST_HOST_ADDRESS = "last_host_address"
    }
}
