package com.example.zincdrop.p2p

import android.annotation.SuppressLint
import android.content.Context
import android.net.wifi.p2p.WifiP2pConfig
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
 * Manages Wi-Fi Direct group creation (5 GHz preferred with automatic band fallback)
 * and joining from a scanned QR PairingPayload.
 */
class WifiDirectController(private val context: Context) {
    private val manager: WifiP2pManager? =
        context.getSystemService(Context.WIFI_P2P_SERVICE) as? WifiP2pManager
    private val channel: WifiP2pManager.Channel? =
        manager?.initialize(context, Looper.getMainLooper(), null)

    private val _state = MutableStateFlow<P2pState>(P2pState.Idle)
    val state: StateFlow<P2pState> = _state.asStateFlow()

    @SuppressLint("MissingPermission")
    fun createReceiverGroup(payload: PairingPayload) {
        val mgr = manager
        val ch = channel
        if (mgr == null || ch == null) {
            _state.value = P2pState.Error("Wi-Fi Direct is not supported on this device.")
            return
        }

        // Remove any stale group first, then attempt 5 GHz with fallback to automatic band.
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
            _state.value = P2pState.Error("Invalid Wi-Fi Direct config: ${e.message}")
            return
        }

        mgr.createGroup(ch, config, object : WifiP2pManager.ActionListener {
            override fun onSuccess() {
                requestConnectionInfo(payload, bandLabel)
            }

            override fun onFailure(reason: Int) {
                if (prefer5Ghz) {
                    // Fallback to automatic band selection when 5 GHz is unsupported or busy.
                    attemptCreateGroup(mgr, ch, payload, prefer5Ghz = false)
                } else {
                    _state.value = P2pState.Error("Could not create Wi-Fi Direct group (code $reason).")
                }
            }
        })
    }

    @SuppressLint("MissingPermission")
    fun joinGroup(payload: PairingPayload) {
        val mgr = manager
        val ch = channel
        if (mgr == null || ch == null) {
            _state.value = P2pState.Error("Wi-Fi Direct is not supported on this device.")
            return
        }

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
                requestConnectionInfo(payload, "Joined")
            }

            override fun onFailure(reason: Int) {
                _state.value = P2pState.Error("Failed to join ${payload.networkName} (code $reason).")
            }
        })
    }

    @SuppressLint("MissingPermission")
    fun requestConnectionInfo(payload: PairingPayload? = null, bandLabel: String = "Auto") {
        val mgr = manager ?: return
        val ch = channel ?: return
        mgr.requestConnectionInfo(ch) { info: WifiP2pInfo? ->
            val ownerIp = info?.groupOwnerAddress?.hostAddress ?: "192.168.49.1"
            if (payload != null && info?.isGroupOwner != false) {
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
        val mgr = manager ?: return
        val ch = channel ?: return
        mgr.removeGroup(ch, object : WifiP2pManager.ActionListener {
            override fun onSuccess() {
                _state.value = P2pState.Idle
            }

            override fun onFailure(reason: Int) {
                _state.value = P2pState.Idle
            }
        })
    }
}
