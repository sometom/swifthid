package com.example.hid

enum class HostCategory {
    COMPUTER,
    PHONE_OR_TABLET,
    OTHER
}

data class BondedHost(
    val name: String,
    val address: String,
    val category: HostCategory,
    val isLastConnected: Boolean = false
)

sealed interface ConnectionState {
    data class Unsupported(val reason: String) : ConnectionState
    data object PermissionRequired : ConnectionState
    data object BluetoothDisabled : ConnectionState
    data class ReadyDisconnected(
        val bondedHosts: List<BondedHost>,
        val preferredHost: BondedHost?
    ) : ConnectionState
    data class Connecting(
        val hostName: String,
        val hostAddress: String
    ) : ConnectionState
    data class Connected(
        val hostName: String,
        val hostAddress: String
    ) : ConnectionState
    data class Error(
        val message: String,
        val bondedHosts: List<BondedHost> = emptyList()
    ) : ConnectionState
}
