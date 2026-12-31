package com.example.zincdrop.p2p

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.Network
import android.net.wifi.WifiManager
import android.net.wifi.WpsInfo
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pDevice
import android.net.wifi.p2p.WifiP2pGroup
import android.net.wifi.p2p.WifiP2pInfo
import android.net.wifi.p2p.WifiP2pManager
import android.net.wifi.p2p.nsd.WifiP2pDnsSdServiceInfo
import android.net.wifi.p2p.nsd.WifiP2pDnsSdServiceRequest
import android.os.Build
import android.os.Handler
import android.os.Looper
import com.example.zincdrop.model.PairingPayload
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.net.Inet4Address
import java.net.NetworkInterface

data class NearbyPeer(
    val deviceAddress: String,
    val deviceName: String,
    val pinRequired: Boolean,
    val isZincDropService: Boolean,
)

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
 * Manages Wi-Fi Direct group creation, DNS-SD local service broadcasting (`_zincdrop._tcp`)
 * for QR-less nearby device discovery, clean pre-connect reset, DHCP IP readiness checks,
 * and OS P2P interface binding so cellular/home Wi-Fi never hijack 192.168.49.x.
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

    private val _nearbyPeers = MutableStateFlow<List<NearbyPeer>>(emptyList())
    val nearbyPeers: StateFlow<List<NearbyPeer>> = _nearbyPeers.asStateFlow()

    private val _isDiscovering = MutableStateFlow(false)
    val isDiscovering: StateFlow<Boolean> = _isDiscovering.asStateFlow()

    private var activePayload: PairingPayload? = null
    private var activeBandLabel: String = "5 GHz"
    private var activePeerLabel: String = "Wi-Fi Direct"
    private var advertisingDeviceName: String = "Android Phone"
    private var advertisingPinRequired: Boolean = false
    private var serviceRegistered: Boolean = false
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

            val limit = if (pollingClient) 50 else 24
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
        @SuppressLint("MissingPermission")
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

                WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION -> {
                    if (_isDiscovering.value) {
                        val mgr = manager ?: return
                        val ch = channel ?: return
                        mgr.requestPeers(ch) { peers ->
                            val directCandidates = peers.deviceList.filter { dev ->
                                dev.deviceName.startsWith("DIRECT-ZD-", ignoreCase = true) ||
                                    dev.deviceName.contains("ZincDrop", ignoreCase = true)
                            }
                            if (directCandidates.isNotEmpty()) {
                                val current = _nearbyPeers.value.associateBy { it.deviceAddress }.toMutableMap()
                                for (dev in directCandidates) {
                                    if (!current.containsKey(dev.deviceAddress)) {
                                        current[dev.deviceAddress] = NearbyPeer(
                                            deviceAddress = dev.deviceAddress,
                                            deviceName = dev.deviceName.ifBlank { "ZincDrop Receiver" },
                                            pinRequired = false,
                                            isZincDropService = false,
                                        )
                                    }
                                }
                                _nearbyPeers.value = current.values.toList()
                            }
                        }
                    }
                }

                WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION -> {
                    val payload = activePayload
                    if (isReceiverRole && payload != null) {
                        val mgr = manager ?: return
                        val ch = channel ?: return
                        requestGroupAndConnection(mgr, ch, payload, activeBandLabel)
                    } else if (!isReceiverRole && _state.value !is P2pState.Idle) {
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
            addAction(WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION)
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
        stopNearbyDiscovery()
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
     * Inspects OS network interfaces for an active Wi-Fi Direct interface (`p2p*` or `192.168.49.*`).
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
    fun createReceiverGroup(
        payload: PairingPayload,
        deviceName: String,
        pinRequired: Boolean,
    ) {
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
        stopNearbyDiscovery()
        isReceiverRole = true
        groupConfirmedOnce = false
        serviceRegistered = false
        advertisingDeviceName = deviceName.trim().ifBlank { Build.MODEL.orEmpty().ifBlank { "Android" } }.take(24)
        advertisingPinRequired = pinRequired
        activePayload = payload
        _state.value = P2pState.CreatingGroup("5 GHz")

        mgr.clearLocalServices(ch, null)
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
    private fun registerLocalService(mgr: WifiP2pManager, ch: WifiP2pManager.Channel) {
        if (serviceRegistered) return
        serviceRegistered = true
        val txt = mapOf(
            "n" to advertisingDeviceName,
            "p" to if (advertisingPinRequired) "1" else "0",
            "v" to PairingPayload.PROTOCOL_VERSION.toString(),
        )
        val serviceInfo = WifiP2pDnsSdServiceInfo.newInstance("ZincDrop", SERVICE_TYPE, txt)
        mgr.clearLocalServices(ch, object : WifiP2pManager.ActionListener {
            override fun onSuccess() {
                mgr.addLocalService(ch, serviceInfo, null)
            }

            override fun onFailure(reason: Int) {
                mgr.addLocalService(ch, serviceInfo, null)
            }
        })
    }

    @SuppressLint("MissingPermission")
    fun updateAdvertisingMetadata(deviceName: String, pinRequired: Boolean) {
        advertisingDeviceName = deviceName.trim().ifBlank { "Android" }.take(24)
        advertisingPinRequired = pinRequired
        if (isReceiverRole && _state.value is P2pState.GroupReady) {
            val mgr = manager ?: return
            val ch = channel ?: return
            serviceRegistered = false
            registerLocalService(mgr, ch)
        }
    }

    @SuppressLint("MissingPermission")
    fun startNearbyDiscovery() {
        val mgr = manager ?: return
        val ch = channel ?: return
        if (!isWifiEnabled()) {
            _state.value = P2pState.Error("Turn on Wi-Fi to search nearby devices.")
            return
        }

        _nearbyPeers.value = emptyList()
        _isDiscovering.value = true

        val txtListener = WifiP2pManager.DnsSdTxtRecordListener { fullDomain, txtRecord, srcDevice ->
            if (fullDomain.contains("_zincdrop", ignoreCase = true) || txtRecord.containsKey("n")) {
                val peerName = txtRecord["n"]?.takeIf { it.isNotBlank() }
                    ?: srcDevice.deviceName.ifBlank { "ZincDrop Receiver" }
                val pinReq = txtRecord["p"] == "1"
                upsertNearbyPeer(
                    NearbyPeer(
                        deviceAddress = srcDevice.deviceAddress,
                        deviceName = peerName,
                        pinRequired = pinReq,
                        isZincDropService = true,
                    )
                )
            }
        }

        val servListener = WifiP2pManager.DnsSdServiceResponseListener { _, regType, srcDevice ->
            if (regType.contains("_zincdrop", ignoreCase = true)) {
                val existing = _nearbyPeers.value.firstOrNull { it.deviceAddress == srcDevice.deviceAddress }
                upsertNearbyPeer(
                    NearbyPeer(
                        deviceAddress = srcDevice.deviceAddress,
                        deviceName = existing?.deviceName ?: srcDevice.deviceName.ifBlank { "ZincDrop Receiver" },
                        pinRequired = existing?.pinRequired ?: false,
                        isZincDropService = true,
                    )
                )
            }
        }

        mgr.setDnsSdResponseListeners(ch, servListener, txtListener)
        mgr.clearServiceRequests(ch, object : WifiP2pManager.ActionListener {
            override fun onSuccess() = startServiceQueries(mgr, ch)
            override fun onFailure(reason: Int) = startServiceQueries(mgr, ch)
        })
    }

    @SuppressLint("MissingPermission")
    private fun startServiceQueries(mgr: WifiP2pManager, ch: WifiP2pManager.Channel) {
        val req = WifiP2pDnsSdServiceRequest.newInstance()
        mgr.addServiceRequest(ch, req, object : WifiP2pManager.ActionListener {
            override fun onSuccess() {
                mgr.discoverServices(ch, object : WifiP2pManager.ActionListener {
                    override fun onSuccess() {
                        mgr.discoverPeers(ch, null)
                    }

                    override fun onFailure(reason: Int) {
                        mgr.discoverPeers(ch, null)
                    }
                })
            }

            override fun onFailure(reason: Int) {
                mgr.discoverPeers(ch, null)
            }
        })
    }

    private fun upsertNearbyPeer(peer: NearbyPeer) {
        val list = _nearbyPeers.value.toMutableList()
        val idx = list.indexOfFirst { it.deviceAddress == peer.deviceAddress }
        if (idx >= 0) {
            list[idx] = peer
        } else {
            list.add(peer)
        }
        _nearbyPeers.value = list.sortedByDescending { it.isZincDropService }
    }

    @SuppressLint("MissingPermission")
    fun stopNearbyDiscovery() {
        _isDiscovering.value = false
        val mgr = manager ?: return
        val ch = channel ?: return
        mgr.clearServiceRequests(ch, null)
        mgr.stopPeerDiscovery(ch, null)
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
                registerLocalService(mgr, ch)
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
        stopNearbyDiscovery()
        isReceiverRole = false
        groupConfirmedOnce = false
        activePayload = payload
        activePeerLabel = payload.networkName
        activeBandLabel = "Direct"
        _state.value = P2pState.Connecting(payload.networkName)

        mgr.cancelConnect(ch, null)
        mgr.removeGroup(ch, object : WifiP2pManager.ActionListener {
            override fun onSuccess() {
                mainHandler.postDelayed({
                    if (token == sessionToken) {
                        val cfg = try {
                            WifiP2pConfig.Builder()
                                .setNetworkName(payload.networkName)
                                .setPassphrase(payload.passphrase)
                                .build()
                        } catch (e: Exception) {
                            _state.value = P2pState.Error("Invalid QR pairing details: ${e.message}")
                            return@postDelayed
                        }
                        attemptConnect(mgr, ch, cfg, payload.networkName, busyRetries = 0, token = token)
                    }
                }, 350L)
            }

            override fun onFailure(reason: Int) {
                mainHandler.postDelayed({
                    if (token == sessionToken) {
                        val cfg = try {
                            WifiP2pConfig.Builder()
                                .setNetworkName(payload.networkName)
                                .setPassphrase(payload.passphrase)
                                .build()
                        } catch (e: Exception) {
                            _state.value = P2pState.Error("Invalid QR pairing details: ${e.message}")
                            return@postDelayed
                        }
                        attemptConnect(mgr, ch, cfg, payload.networkName, busyRetries = 0, token = token)
                    }
                }, 200L)
            }
        })
    }

    /**
     * Connects to a discovered nearby receiver using Wi-Fi Direct Push-Button (no QR code needed).
     * Encryption uses X25519 ephemeral ECDH + optional PIN inside the Rust engine.
     */
    @SuppressLint("MissingPermission")
    fun connectToNearbyPeer(peer: NearbyPeer) {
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
        stopNearbyDiscovery()
        isReceiverRole = false
        groupConfirmedOnce = false
        activePayload = null
        activePeerLabel = peer.deviceName
        activeBandLabel = "Nearby"
        _state.value = P2pState.Connecting(peer.deviceName)

        mgr.cancelConnect(ch, null)
        mgr.removeGroup(ch, object : WifiP2pManager.ActionListener {
            override fun onSuccess() {
                mainHandler.postDelayed({
                    if (token == sessionToken) {
                        val cfg = WifiP2pConfig().apply {
                            deviceAddress = peer.deviceAddress
                            wps.setup = WpsInfo.PBC
                            groupOwnerIntent = 0
                        }
                        attemptConnect(mgr, ch, cfg, peer.deviceName, busyRetries = 0, token = token)
                    }
                }, 350L)
            }

            override fun onFailure(reason: Int) {
                mainHandler.postDelayed({
                    if (token == sessionToken) {
                        val cfg = WifiP2pConfig().apply {
                            deviceAddress = peer.deviceAddress
                            wps.setup = WpsInfo.PBC
                            groupOwnerIntent = 0
                        }
                        attemptConnect(mgr, ch, cfg, peer.deviceName, busyRetries = 0, token = token)
                    }
                }, 200L)
            }
        })
    }

    @SuppressLint("MissingPermission")
    private fun attemptConnect(
        mgr: WifiP2pManager,
        ch: WifiP2pManager.Channel,
        config: WifiP2pConfig,
        label: String,
        busyRetries: Int,
        token: Int,
    ) {
        if (token != sessionToken) return
        mgr.connect(ch, config, object : WifiP2pManager.ActionListener {
            override fun onSuccess() {
                if (token != sessionToken) return
                pollAttempts = 0
                mainHandler.postDelayed(connectPollRunnable, 400L)
                requestConnectionInfo(activePayload, activeBandLabel)
            }

            override fun onFailure(reason: Int) {
                if (token != sessionToken) return
                if (reason == WifiP2pManager.BUSY && busyRetries < 3) {
                    mainHandler.postDelayed({
                        attemptConnect(mgr, ch, config, label, busyRetries + 1, token)
                    }, 600L)
                } else {
                    _state.value = P2pState.Error(describeP2pFailure("Failed to join $label", reason))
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
                    registerLocalService(mgr, ch)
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
                        networkName = payload?.networkName ?: activePeerLabel,
                    )
                } else if (groupConfirmedOnce && !formed) {
                    stopPolling()
                    unbindProcessNetwork()
                    _state.value = P2pState.Error("Peer disconnected. Pair again to reconnect.")
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    fun disconnect() {
        sessionToken++
        stopPolling()
        stopNearbyDiscovery()
        unbindProcessNetwork()
        activePayload = null
        serviceRegistered = false
        isReceiverRole = false
        groupConfirmedOnce = false
        val mgr = manager
        val ch = channel
        if (mgr == null || ch == null) {
            _state.value = P2pState.Idle
            return
        }
        mgr.clearLocalServices(ch, null)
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

    companion object {
        const val SERVICE_TYPE = "_zincdrop._tcp"
    }
}
