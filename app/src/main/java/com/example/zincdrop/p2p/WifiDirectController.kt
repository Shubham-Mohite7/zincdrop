package com.example.zincdrop.p2p

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.wifi.WifiManager
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pGroup
import android.net.wifi.p2p.WifiP2pInfo
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import android.os.Looper
import com.example.zincdrop.model.PairingPayload
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

sealed interface P2pState {
    data object Idle : P2pState
    data class CreatingGroup(val bandLabel: String) : P2pState
    data class GroupReady(
        val payload: PairingPayload,
        val bandLabel: String,
        val groupOwnerIp: String,
    ) : P2pState
    data class Connecting(val networkName: String) : P2pState
    data class Connected(
        val groupOwnerIp: String,
        val isGroupOwner: Boolean,
        val networkName: String,
    ) : P2pState
    data class Error(val message: String) : P2pState
}

/**
 * Manages Wi-Fi Direct group creation (5 GHz preferred -> Auto band -> OS-managed fallback),
 * joining from a scanned QR PairingPayload, and system P2P broadcast updates.
 */
class WifiDirectController(private val context: Context) {
    private val appContext = context.applicationContext
    private val manager: WifiP2pManager? =
        appContext.getSystemService(Context.WIFI_P2P_SERVICE) as? WifiP2pManager
    private val channel: WifiP2pManager.Channel? =
        manager?.initialize(appContext, Looper.getMainLooper(), null)
    private val wifiManager: WifiManager? =
        appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager

    private val _state = MutableStateFlow<P2pState>(P2pState.Idle)
    val state: StateFlow<P2pState> = _state.asStateFlow()

    private var activePayload: PairingPayload? = null
    private var activeBandLabel: String = "5 GHz"
    private var isReceiverRole: Boolean = false
    private var receiverRegistered: Boolean = false

    private val p2pReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            when (intent?.action) {
                WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION -> {
                    val p2pState = intent.getIntExtra(
                        WifiP2pManager.EXTRA_WIFI_STATE,
                        WifiP2pManager.WIFI_P2P_STATE_DISABLED,
                    )
                    if (p2pState != WifiP2pManager.WIFI_P2P_STATE_ENABLED &&
                        _state.value !is P2pState.Idle
                    ) {
                        _state.value = P2pState.Error("Turn on Wi-Fi to use Wi-Fi Direct.")
                    }
                }

                WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION -> {
                    val payload = activePayload
                    if (payload != null) {
                        requestConnectionInfo(payload, activeBandLabel)
                    }
                }
            }
        }
    }

    init {
        registerReceiver()
    }

    private fun registerReceiver() {
        if (receiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION)
            addAction(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION)
        }
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                appContext.registerReceiver(p2pReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                appContext.registerReceiver(p2pReceiver, filter)
            }
            receiverRegistered = true
        }
    }

    fun close() {
        if (receiverRegistered) {
            runCatching { appContext.unregisterReceiver(p2pReceiver) }
            receiverRegistered = false
        }
    }

    private fun isWifiEnabled(): Boolean {
        return wifiManager?.isWifiEnabled != false
    }

    @SuppressLint("MissingPermission")
    fun createReceiverGroup(payload: PairingPayload) {
        val mgr = manager
        val ch = channel
        if (mgr == null || ch == null) {
            _state.value = P2pState.Error("Wi-Fi Direct is not supported on this device.")
            return
        }
        if (!isWifiEnabled()) {
            _state.value = P2pState.Error("Turn on Wi-Fi first, then tap Retry.")
            return
        }

        isReceiverRole = true
        activePayload = payload
        _state.value = P2pState.CreatingGroup("5 GHz")

        mgr.removeGroup(ch, object : WifiP2pManager.ActionListener {
            override fun onSuccess() = attemptCreateGroup(mgr, ch, payload, prefer5Ghz = true)
            override fun onFailure(reason: Int) = attemptCreateGroup(mgr, ch, payload, prefer5Ghz = true)
        })
    }

    @SuppressLint("MissingPermission")
    private fun attemptCreateGroup(
        mgr: WifiP2pManager,
        ch: WifiP2pManager.Channel,
        payload: PairingPayload,
        prefer5Ghz: Boolean,
    ) {
        val bandLabel = if (prefer5Ghz) "5 GHz" else "Auto"
        activeBandLabel = bandLabel
        _state.value = P2pState.CreatingGroup(bandLabel)

        val configBuilder = WifiP2pConfig.Builder()
            .setNetworkName(payload.networkName)
            .setPassphrase(payload.passphrase)

        if (prefer5Ghz && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            configBuilder.setGroupOperatingBand(WifiP2pConfig.GROUP_OWNER_BAND_5GHZ)
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            configBuilder.setGroupOperatingBand(WifiP2pConfig.GROUP_OWNER_BAND_AUTO)
        }

        val config = try {
            configBuilder.build()
        } catch (e: Exception) {
            fallbackOsManagedGroup(mgr, ch, payload)
            return
        }

        mgr.createGroup(ch, config, object : WifiP2pManager.ActionListener {
            override fun onSuccess() {
                requestGroupAndConnection(mgr, ch, payload, bandLabel)
            }

            override fun onFailure(reason: Int) {
                if (prefer5Ghz) {
                    attemptCreateGroup(mgr, ch, payload, prefer5Ghz = false)
                } else {
                    // Fallback to OS-managed group creation when OEM ROM rejects custom SSIDs.
                    fallbackOsManagedGroup(mgr, ch, payload)
                }
            }
        })
    }

    @SuppressLint("MissingPermission")
    private fun fallbackOsManagedGroup(
        mgr: WifiP2pManager,
        ch: WifiP2pManager.Channel,
        payload: PairingPayload,
    ) {
        activeBandLabel = "Auto"
        mgr.createGroup(ch, object : WifiP2pManager.ActionListener {
            override fun onSuccess() {
                requestGroupAndConnection(mgr, ch, payload, "Auto")
            }

            override fun onFailure(reason: Int) {
                _state.value = P2pState.Error(describeP2pFailure("Could not start Wi-Fi Direct group", reason))
            }
        })
    }

    @SuppressLint("MissingPermission")
    private fun requestGroupAndConnection(
        mgr: WifiP2pManager,
        ch: WifiP2pManager.Channel,
        fallbackPayload: PairingPayload,
        bandLabel: String,
    ) {
        mgr.requestGroupInfo(ch) { group: WifiP2pGroup? ->
            val updated = if (group != null &&
                !group.networkName.isNullOrBlank() &&
                !group.passphrase.isNullOrBlank()
            ) {
                fallbackPayload.copy(
                    networkName = group.networkName,
                    passphrase = group.passphrase,
                )
            } else {
                fallbackPayload
            }
            activePayload = updated
            requestConnectionInfo(updated, bandLabel)
        }
    }

    @SuppressLint("MissingPermission")
    fun joinGroup(payload: PairingPayload) {
        val mgr = manager
        val ch = channel
        if (mgr == null || ch == null) {
            _state.value = P2pState.Error("Wi-Fi Direct is not supported on this device.")
            return
        }
        if (!isWifiEnabled()) {
            _state.value = P2pState.Error("Turn on Wi-Fi to connect.")
            return
        }

        isReceiverRole = false
        activePayload = payload
        activeBandLabel = "Direct"
        _state.value = P2pState.Connecting(payload.networkName)

        val config = try {
            WifiP2pConfig.Builder()
                .setNetworkName(payload.networkName)
                .setPassphrase(payload.passphrase)
                .build()
        } catch (e: Exception) {
            _state.value = P2pState.Error("Invalid QR pairing details: ${e.message}")
            return
        }

        mgr.connect(ch, config, object : WifiP2pManager.ActionListener {
            override fun onSuccess() {
                requestConnectionInfo(payload, "Direct")
            }

            override fun onFailure(reason: Int) {
                _state.value = P2pState.Error(describeP2pFailure("Failed to join ${payload.networkName}", reason))
            }
        })
    }

    @SuppressLint("MissingPermission")
    fun requestConnectionInfo(payload: PairingPayload? = activePayload, bandLabel: String = activeBandLabel) {
        val mgr = manager ?: return
        val ch = channel ?: return
        mgr.requestConnectionInfo(ch) { info: WifiP2pInfo? ->
            val ownerIp = info?.groupOwnerAddress?.hostAddress ?: "192.168.49.1"
            if (isReceiverRole && payload != null) {
                _state.value = P2pState.GroupReady(
                    payload = payload,
                    bandLabel = bandLabel,
                    groupOwnerIp = ownerIp,
                )
            } else if (info?.groupFormed == true) {
                _state.value = P2pState.Connected(
                    groupOwnerIp = ownerIp,
                    isGroupOwner = info.isGroupOwner,
                    networkName = payload?.networkName ?: "Wi-Fi Direct",
                )
            }
        }
    }

    @SuppressLint("MissingPermission")
    fun disconnect() {
        activePayload = null
        isReceiverRole = false
        val mgr = manager
        val ch = channel
        if (mgr == null || ch == null) {
            _state.value = P2pState.Idle
            return
        }
        mgr.cancelConnect(ch, null)
        mgr.removeGroup(ch, object : WifiP2pManager.ActionListener {
            override fun onSuccess() {
                _state.value = P2pState.Idle
            }

            override fun onFailure(reason: Int) {
                _state.value = P2pState.Idle
            }
        })
    }

    private fun describeP2pFailure(prefix: String, reason: Int): String = when (reason) {
        WifiP2pManager.P2P_UNSUPPORTED -> "$prefix: Wi-Fi Direct unsupported on this hardware."
        WifiP2pManager.BUSY -> "$prefix: Wi-Fi Direct radio is busy. Wait a moment and retry."
        else -> "$prefix (code $reason). Ensure Wi-Fi and Nearby Devices are enabled."
    }
}
