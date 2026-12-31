package com.example.zincdrop.p2p

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.Network
import android.net.wifi.WifiManager
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pGroup
import android.net.wifi.p2p.WifiP2pInfo
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import com.example.zincdrop.model.PairingPayload
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.net.Inet4Address
import java.net.NetworkInterface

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
 * Manages Wi-Fi Direct group creation (5 GHz -> Auto -> OS-managed fallback),
 * clean pre-connect reset, DHCP IP readiness checks, ConnectivityManager binding,
 * and OS P2P interface discovery so cellular/regular Wi-Fi never hijack 192.168.49.x.
 */
class WifiDirectController(context: Context) {
    private val appContext = context.applicationContext
    private val manager: WifiP2pManager? =
        appContext.getSystemService(Context.WIFI_P2P_SERVICE) as? WifiP2pManager
    private val channel: WifiP2pManager.Channel? =
        manager?.initialize(appContext, Looper.getMainLooper(), null)
    private val wifiManager: WifiManager? =
        appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
    private val connectivityManager: ConnectivityManager? =
        appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
    private val mainHandler = Handler(Looper.getMainLooper())

    private val _state = MutableStateFlow<P2pState>(P2pState.Idle)
    val state: StateFlow<P2pState> = _state.asStateFlow()

    private var activePayload: PairingPayload? = null
    private var activeBandLabel: String = "5 GHz"
    private var isReceiverRole: Boolean = false
    private var groupConfirmedOnce: Boolean = false
    private var receiverRegistered: Boolean = false
    private var pollAttempts: Int = 0
    private var sessionToken: Int = 0

    private val connectPollRunnable = object : Runnable {
        override fun run() {
            val current = _state.value
            val pollingClient = current is P2pState.Connecting
            val pollingGroup = current is P2pState.CreatingGroup
            if (!pollingClient && !pollingGroup) return

            val limit = if (pollingClient) 45 else 24
            if (pollAttempts < limit) {
                pollAttempts++
                if (isReceiverRole) {
                    val mgr = manager
                    val ch = channel
                    val payload = activePayload
                    if (mgr != null && ch != null && payload != null) {
                        requestGroupAndConnection(mgr, ch, payload, activeBandLabel)
                    }
                } else {
                    requestConnectionInfo(activePayload, activeBandLabel)
                }
                mainHandler.postDelayed(this, 350L)
            } else if (pollingClient) {
                _state.value = P2pState.Error("Timed out joining receiver. Keep phones close and retry.")
            } else {
                _state.value = P2pState.Error("Wi-Fi Direct group did not start in time. Retry.")
            }
        }
    }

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
                        stopPolling()
                        unbindProcessNetwork()
                        _state.value = P2pState.Error("Turn on Wi-Fi to use ZincDrop.")
                    }
                }

                WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION -> {
                    val payload = activePayload ?: return
                    if (isReceiverRole) {
                        val mgr = manager ?: return
                        val ch = channel ?: return
                        requestGroupAndConnection(mgr, ch, payload, activeBandLabel)
                    } else {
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
        sessionToken++
        stopPolling()
        unbindProcessNetwork()
        if (receiverRegistered) {
            runCatching { appContext.unregisterReceiver(p2pReceiver) }
            receiverRegistered = false
        }
    }

    private fun stopPolling() {
        mainHandler.removeCallbacks(connectPollRunnable)
        pollAttempts = 0
    }

    private fun isWifiEnabled(): Boolean = wifiManager?.isWifiEnabled != false

    /**
     * Inspects OS network interfaces for an active Wi-Fi Direct interface (`p2p*` or `192.168.49.*`)
     * returning `(interfaceName, ipv4Address)` or null if DHCP/addressing is not up yet.
     */
    fun findLocalP2pInterface(): Pair<String, String>? {
        return runCatching {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return null
            for (iface in interfaces) {
                if (!iface.isUp || iface.isLoopback) continue
                val name = iface.name.orEmpty()
                val addrs = iface.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        val ip = addr.hostAddress.orEmpty()
                        if (ip.startsWith("192.168.49.") || name.startsWith("p2p")) {
                            return name to ip
                        }
                    }
                }
            }
            null
        }.getOrNull()
    }

    fun localP2pBinding(): Pair<String?, String?> {
        val found = findLocalP2pInterface()
        return found?.second to found?.first
    }

    @SuppressLint("MissingPermission")
    private fun bindP2pProcessNetwork() {
        val cm = connectivityManager ?: return
        runCatching {
            @Suppress("DEPRECATION")
            val networks: Array<Network> = cm.allNetworks
            val p2pNet = networks.firstOrNull { net ->
                val lp = cm.getLinkProperties(net) ?: return@firstOrNull false
                val iface = lp.interfaceName.orEmpty()
                val hasP2pIp = lp.linkAddresses.any {
                    it.address?.hostAddress?.startsWith("192.168.49.") == true
                }
                iface.startsWith("p2p") || hasP2pIp
            }
            if (p2pNet != null) {
                cm.bindProcessToNetwork(p2pNet)
            }
        }
    }

    private fun unbindProcessNetwork() {
        runCatching { connectivityManager?.bindProcessToNetwork(null) }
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

        val token = ++sessionToken
        stopPolling()
        isReceiverRole = true
        groupConfirmedOnce = false
        activePayload = payload
        _state.value = P2pState.CreatingGroup("5 GHz")

        mgr.cancelConnect(ch, null)
        mgr.removeGroup(ch, object : WifiP2pManager.ActionListener {
            override fun onSuccess() {
                mainHandler.postDelayed({
                    if (token == sessionToken) {
                        attemptCreateGroup(mgr, ch, payload, prefer5Ghz = true, busyRetries = 0, token = token)
                    }
                }, 350L)
            }

            override fun onFailure(reason: Int) {
                mainHandler.postDelayed({
                    if (token == sessionToken) {
                        attemptCreateGroup(mgr, ch, payload, prefer5Ghz = true, busyRetries = 0, token = token)
                    }
                }, 200L)
            }
        })
    }

    @SuppressLint("MissingPermission")
    private fun attemptCreateGroup(
        mgr: WifiP2pManager,
        ch: WifiP2pManager.Channel,
        payload: PairingPayload,
        prefer5Ghz: Boolean,
        busyRetries: Int,
        token: Int,
    ) {
        if (token != sessionToken) return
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
        } catch (_: Exception) {
            fallbackOsManagedGroup(mgr, ch, payload, token)
            return
        }

        mgr.createGroup(ch, config, object : WifiP2pManager.ActionListener {
            override fun onSuccess() {
                if (token != sessionToken) return
                pollAttempts = 0
                mainHandler.postDelayed(connectPollRunnable, 350L)
                requestGroupAndConnection(mgr, ch, payload, bandLabel)
            }

            override fun onFailure(reason: Int) {
                if (token != sessionToken) return
                if (reason == WifiP2pManager.BUSY && busyRetries < 3) {
                    mainHandler.postDelayed({
                        attemptCreateGroup(mgr, ch, payload, prefer5Ghz, busyRetries + 1, token)
                    }, 600L)
                } else if (prefer5Ghz) {
                    attemptCreateGroup(mgr, ch, payload, prefer5Ghz = false, busyRetries = 0, token = token)
                } else {
                    fallbackOsManagedGroup(mgr, ch, payload, token)
                }
            }
        })
    }

    @SuppressLint("MissingPermission")
    private fun fallbackOsManagedGroup(
        mgr: WifiP2pManager,
        ch: WifiP2pManager.Channel,
        payload: PairingPayload,
        token: Int,
    ) {
        if (token != sessionToken) return
        activeBandLabel = "Auto"
        mgr.createGroup(ch, object : WifiP2pManager.ActionListener {
            override fun onSuccess() {
                if (token != sessionToken) return
                pollAttempts = 0
                mainHandler.postDelayed(connectPollRunnable, 350L)
                requestGroupAndConnection(mgr, ch, payload, "Auto")
            }

            override fun onFailure(reason: Int) {
                if (token != sessionToken) return
                _state.value = P2pState.Error(describeP2pFailure("Could not start Wi-Fi Direct", reason))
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

        val token = ++sessionToken
        stopPolling()
        isReceiverRole = false
        groupConfirmedOnce = false
        activePayload = payload
        activeBandLabel = "Direct"
        _state.value = P2pState.Connecting(payload.networkName)

        // Reset any lingering P2P group/attempt so connect() never attaches to a stale session.
        mgr.cancelConnect(ch, null)
        mgr.removeGroup(ch, object : WifiP2pManager.ActionListener {
            override fun onSuccess() {
                mainHandler.postDelayed({
                    if (token == sessionToken) {
                        attemptConnect(mgr, ch, payload, busyRetries = 0, token = token)
                    }
                }, 350L)
            }

            override fun onFailure(reason: Int) {
                mainHandler.postDelayed({
                    if (token == sessionToken) {
                        attemptConnect(mgr, ch, payload, busyRetries = 0, token = token)
                    }
                }, 200L)
            }
        })
    }

    @SuppressLint("MissingPermission")
    private fun attemptConnect(
        mgr: WifiP2pManager,
        ch: WifiP2pManager.Channel,
        payload: PairingPayload,
        busyRetries: Int,
        token: Int,
    ) {
        if (token != sessionToken) return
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
                if (token != sessionToken) return
                pollAttempts = 0
                mainHandler.postDelayed(connectPollRunnable, 400L)
                requestConnectionInfo(payload, "Direct")
            }

            override fun onFailure(reason: Int) {
                if (token != sessionToken) return
                if (reason == WifiP2pManager.BUSY && busyRetries < 3) {
                    mainHandler.postDelayed({
                        attemptConnect(mgr, ch, payload, busyRetries + 1, token)
                    }, 600L)
                } else {
                    _state.value = P2pState.Error(describeP2pFailure("Failed to join ${payload.networkName}", reason))
                }
            }
        })
    }

    @SuppressLint("MissingPermission")
    fun requestConnectionInfo(
        payload: PairingPayload? = activePayload,
        bandLabel: String = activeBandLabel,
    ) {
        val mgr = manager ?: return
        val ch = channel ?: return
        mgr.requestConnectionInfo(ch) { info: WifiP2pInfo? ->
            val formed = info?.groupFormed == true
            val ownerIp = info?.groupOwnerAddress?.hostAddress
            val localP2p = findLocalP2pInterface()

            if (isReceiverRole && payload != null) {
                if (formed && !ownerIp.isNullOrBlank()) {
                    groupConfirmedOnce = true
                    stopPolling()
                    bindP2pProcessNetwork()
                    _state.value = P2pState.GroupReady(
                        payload = payload,
                        bandLabel = bandLabel,
                        groupOwnerIp = ownerIp,
                    )
                } else if (groupConfirmedOnce && !formed) {
                    stopPolling()
                    unbindProcessNetwork()
                    _state.value = P2pState.Error("Hosting stopped unexpectedly. Tap Receive to restart.")
                }
            } else {
                if (formed && !ownerIp.isNullOrBlank() && (info.isGroupOwner || localP2p != null)) {
                    groupConfirmedOnce = true
                    stopPolling()
                    bindP2pProcessNetwork()
                    _state.value = P2pState.Connected(
                        groupOwnerIp = ownerIp,
                        isGroupOwner = info.isGroupOwner,
                        networkName = payload?.networkName ?: "Wi-Fi Direct",
                    )
                } else if (groupConfirmedOnce && !formed) {
                    stopPolling()
                    unbindProcessNetwork()
                    _state.value = P2pState.Error("Peer disconnected. Scan QR to reconnect.")
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    fun disconnect() {
        sessionToken++
        stopPolling()
        unbindProcessNetwork()
        activePayload = null
        isReceiverRole = false
        groupConfirmedOnce = false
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
        WifiP2pManager.P2P_UNSUPPORTED -> "$prefix: Wi-Fi Direct unsupported on this device."
        WifiP2pManager.BUSY -> "$prefix: Wi-Fi radio is busy. Wait a second and retry."
        else -> "$prefix (code $reason). Ensure Wi-Fi and Nearby Devices are enabled."
    }
}
