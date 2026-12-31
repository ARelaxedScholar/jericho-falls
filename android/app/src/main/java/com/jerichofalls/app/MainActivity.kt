package com.jerichofalls.app

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.jerichofalls.app.audio.AndroidSoftwareDspEngine
import com.jerichofalls.app.bluetooth.BleGattTransport
import com.jerichofalls.app.bluetooth.BluetoothTransport
import com.jerichofalls.app.bluetooth.DeviceMatcher
import com.jerichofalls.app.bluetooth.LightspeedAutoMapper
import com.jerichofalls.app.bluetooth.RfcommTransport
import com.jerichofalls.app.bluetooth.TransportEvent
import com.jerichofalls.app.data.ListeningInsightsStore
import com.jerichofalls.app.data.LocalProfileStore
import com.jerichofalls.app.data.SavedPeqPreset
import com.jerichofalls.app.system.AvailableUpdate
import com.jerichofalls.app.system.SystemControlBridge
import com.jerichofalls.app.system.SystemStatusSnapshot
import com.jerichofalls.app.system.UpdateChecker
import com.jerichofalls.app.system.toShortLabel
import com.jerichofalls.app.ui.AncCycleUiState
import com.jerichofalls.app.ui.BondedDeviceItem
import com.jerichofalls.app.ui.CalibrationQuizScreen
import com.jerichofalls.app.ui.DashboardScreen
import com.jerichofalls.app.ui.JerichoTheme
import com.jerichofalls.app.ui.JerichoThemeSpec
import com.jerichofalls.app.ui.PeqEditorScreen
import com.jerichofalls.app.ui.ProtocolLabScreen
import com.jerichofalls.app.ui.SettingsBottomSheet
import com.jerichofalls.app.ui.resolveTheme
import com.jerichofalls.core.DeviceSession
import com.jerichofalls.core.FfiAncMode
import com.jerichofalls.core.FfiDeviceProfile
import com.jerichofalls.core.FfiGainLevel
import com.jerichofalls.core.FfiListenerCalibrationProfile
import com.jerichofalls.core.FfiPeqProfile
import com.jerichofalls.core.FfiProtocolEvent
import com.jerichofalls.core.FfiSessionInput
import com.jerichofalls.core.FfiTransport
import com.jerichofalls.core.fitCompositeToHardwareBands
import com.jerichofalls.core.unpackPeqReadback
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicInteger

/**
 * Thin Compose host (`SPEC.md` §3.1, §5.1).
 *
 * Lightspeed Principle: edge-to-edge Material 3 UI, zero blocking I/O on startup,
 * smart Moondrop-only filtering with automatic RFCOMM connect on launch.
 */
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val context = LocalContext.current
            val store = remember { LocalProfileStore(context) }
            var savedTheme by remember { mutableStateOf(store.loadTheme()) }
            val activeTheme = resolveTheme(savedTheme, isSystemInDarkTheme())
            LaunchedEffect(activeTheme.base.isDark) {
                val style = if (activeTheme.base.isDark) {
                    SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
                } else {
                    SystemBarStyle.light(
                        android.graphics.Color.TRANSPARENT,
                        android.graphics.Color.TRANSPARENT,
                    )
                }
                enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
            }
            JerichoTheme(spec = activeTheme) {
                JerichoAppShell(
                    store = store,
                    followsSystemTheme = savedTheme == null,
                    onUpdateTheme = { next ->
                        savedTheme = next
                        store.saveTheme(next)
                    },
                )
            }
        }
    }
}

private enum class AppTab(val label: String, val icon: ImageVector) {
    Dashboard("Home", Icons.Rounded.Home),
    Eq("PEQ", Icons.Rounded.Edit),
    Calibration("Ear Profiles", Icons.Rounded.Person),
}

@SuppressLint("MissingPermission")
@Composable
private fun JerichoAppShell(
    store: LocalProfileStore,
    followsSystemTheme: Boolean,
    onUpdateTheme: (JerichoThemeSpec?) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var activeProfile by remember { mutableStateOf(FfiDeviceProfile.SPACE_TRAVEL2_RFCOMM) }
    // Change the session synchronously with the profile. A fast SPP reply can
    // arrive before Compose runs the next recomposition.
    var session by remember { mutableStateOf(DeviceSession(activeProfile, 1u)) }
    // Keep a single MutableState holder across profile switches so the long-lived
    // `LaunchedEffect(activeTransport)` collector never writes to an orphaned delegate.
    var sessionState by remember { mutableStateOf(session.currentState()) }
    var activeDeviceName by remember { mutableStateOf("Space Travel 2") }
    var lastConnectedAddress by remember { mutableStateOf(store.loadLastDeviceAddress()) }
    var pendingConnectAddress by remember { mutableStateOf<String?>(null) }
    var isConnected by remember { mutableStateOf(false) }
    var isConnecting by remember { mutableStateOf(false) }
    var isAudioOnlyDevice by remember { mutableStateOf(false) }
    var softwareDspEnabled by remember { mutableStateOf(false) }
    var handshakeTimeoutJob by remember { mutableStateOf<Job?>(null) }
    var btRecoveryJob by remember { mutableStateOf<Job?>(null) }
    var connectionStatus by remember { mutableStateOf("Searching for Moondrop earbuds...") }
    var allBondedDevices by remember { mutableStateOf<List<BondedDeviceItem>>(emptyList()) }
    var hasBtPermission by remember { mutableStateOf(checkBluetoothPermissions(context)) }
    var autoConnectAttempted by remember { mutableStateOf(false) }
    var selectedTabIndex by remember { mutableIntStateOf(0) }
    var showSettingsSheet by remember { mutableStateOf(false) }
    var devLabEnabled by remember { mutableStateOf(false) }
    var showDevLabScreen by remember { mutableStateOf(false) }
    var discoveredUuids by remember { mutableStateOf<List<String>>(emptyList()) }

    var savedListeners by remember { mutableStateOf(store.loadListeners()) }
    var activeListenerId by remember { mutableStateOf(store.loadActiveListenerId()) }
    val activeListener = remember(savedListeners, activeListenerId) {
        savedListeners.firstOrNull { it.profileId == activeListenerId }
    }
    var customPresets by remember { mutableStateOf(store.loadCustomPresets()) }
    var lastPeqProfile by remember { mutableStateOf(store.loadLastPeq()) }
    var activePresetId by remember { mutableStateOf<String?>(null) }
    var currentGain by remember { mutableStateOf(FfiGainLevel.MEDIUM) }
    var currentAncMode by remember { mutableStateOf(FfiAncMode.OFF) }
    var ancCycleMask by remember { mutableStateOf<AncCycleUiState?>(null) }
    var multipointEnabled by remember { mutableStateOf<Boolean?>(null) }
    var promptTonesEnabled by remember { mutableStateOf<Boolean?>(null) }
    var promptTonesLevel by remember { mutableStateOf<UByte>(0u) }
    var pendingHardwarePeqSync by remember { mutableStateOf(false) }
    var lastPeqWriteSentAtMs by remember { mutableStateOf(0L) }
    var ledEnabled by remember { mutableStateOf(true) }
    var firmwareVersion by remember { mutableStateOf<String?>(null) }
    var availableUpdate by remember { mutableStateOf<AvailableUpdate?>(null) }

    LaunchedEffect(Unit) {
        availableUpdate = UpdateChecker.checkForUpdate(context)
    }

    // Track connected listening minutes by ANC mode (zero wakeups when disconnected).
    val insightsStore = remember { ListeningInsightsStore(context) }
    LaunchedEffect(isConnected, currentAncMode) {
        if (!isConnected) return@LaunchedEffect
        while (true) {
            delay(60_000L)
            insightsStore.recordMinute(currentAncMode)
        }
    }

    val btAdapter = remember {
        context.getSystemService(BluetoothManager::class.java)?.adapter
    }
    val rfcommTransport = remember(btAdapter) {
        btAdapter?.let {
            RfcommTransport(
                adapter = it,
                scope = scope,
                explicitChannel = RfcommTransport.ST2_RFCOMM_CHANNEL_1,
            )
        }
    }
    val appContext = remember(context) { context.applicationContext }
    val bleTransport = remember(btAdapter, appContext) {
        btAdapter?.let {
            BleGattTransport(
                context = appContext,
                adapter = it,
                scope = scope,
            )
        }
    }
    val softwareDspEngine = remember { AndroidSoftwareDspEngine() }
    val activeTransport: BluetoothTransport? =
        if (activeProfile == FfiDeviceProfile.GOLDEN_AGES2) bleTransport else rfcommTransport

    LaunchedEffect(session) {
        sessionState = session.currentState()
        activeListener?.let { session.setActiveListenerCalibration(it) }
        lastPeqProfile?.let { session.setLayer1Profile(it) }
    }

    // Keep Home Screen Widget and Quick Settings Tile synced with live session state.
    LaunchedEffect(sessionState, isConnected, activeDeviceName, currentAncMode) {
        SystemControlBridge.publishStatus(
            context,
            SystemStatusSnapshot(
                deviceName = activeDeviceName,
                connected = isConnected,
                leftBatteryLabel = sessionState.leftBattery.toShortLabel(),
                rightBatteryLabel = sessionState.rightBattery.toShortLabel(),
                ancMode = currentAncMode,
            ),
        )
    }

    // Handle one-tap ANC requests from the Quick Settings Tile or Home Screen Widget.
    LaunchedEffect(activeTransport, session) {
        SystemControlBridge.ancRequests.collect { mode ->
            currentAncMode = mode
            val transport = activeTransport ?: return@collect
            runCatching { session.encodeSetAncMode(mode) }
                .onSuccess { frame ->
                    scope.launch(Dispatchers.IO) { transport.send(frame) }
                }
        }
    }

    fun applySoftwareDsp(
        profileOverride: FfiPeqProfile? = null,
        listenerOverride: FfiListenerCalibrationProfile? = activeListener,
        enabled: Boolean = softwareDspEnabled,
    ) {
        if (!enabled) {
            softwareDspEngine.disable()
            return
        }
        val baseProfile = profileOverride ?: lastPeqProfile
        val layers = buildList {
            if (baseProfile != null && baseProfile.bands.isNotEmpty()) add(baseProfile)
            val listenerBands = listenerOverride?.bands.orEmpty()
            if (listenerBands.isNotEmpty()) {
                add(FfiPeqProfile(preampDb = 0f, bands = listenerBands))
            }
        }
        val effectiveProfile = when {
            layers.isEmpty() -> AndroidSoftwareDspEngine.expandTo10Bands(
                FfiPeqProfile(preampDb = 0f, bands = emptyList()),
            )
            layers.size == 1 && layers[0].bands.size <= AndroidSoftwareDspEngine.MAX_SOFTWARE_BANDS ->
                layers[0]
            else -> runCatching {
                fitCompositeToHardwareBands(
                    layers,
                    AndroidSoftwareDspEngine.MAX_SOFTWARE_BANDS.toUByte(),
                )
            }.getOrElse { layers.first() }
        }
        val balance = listenerOverride?.leftRightBalanceTrimDb ?: 0f
        val leftTrim = if (balance > 0f) -balance else 0f
        val rightTrim = if (balance < 0f) balance else 0f
        softwareDspEngine.apply(effectiveProfile, leftTrim, rightTrim)
    }

    // ON_RESUME can run even earlier than the first LaunchedEffect. Gate all
    // callers, including the permission callback, on actual subscription.
    val transportReady = remember(rfcommTransport, bleTransport) { CompletableDeferred<Unit>() }

    fun connectTo(device: BondedDeviceItem, rememberSelection: Boolean = false) {
        val targetProfile = inferProfileFromDeviceName(device.name)
        val transport: BluetoothTransport = (
            if (targetProfile == FfiDeviceProfile.GOLDEN_AGES2) bleTransport else rfcommTransport
            ) ?: return
        if (isConnecting) return
        handshakeTimeoutJob?.cancel()
        handshakeTimeoutJob = null
        if (activeProfile != targetProfile) {
            activeProfile = targetProfile
            session = DeviceSession(targetProfile, 1u)
            sessionState = session.currentState()
        }
        isConnected = false
        ancCycleMask = null
        promptTonesEnabled = null
        promptTonesLevel = 0u
        pendingHardwarePeqSync = false
        activeDeviceName = device.name
        pendingConnectAddress = device.address
        discoveredUuids = runCatching {
            btAdapter?.getRemoteDevice(device.address)?.uuids?.map { it.uuid.toString().uppercase() }.orEmpty()
        }.getOrDefault(emptyList())

        if (isKnownAudioOnlyModel(device.name)) {
            if (rememberSelection && device.matchScore >= DeviceMatcher.SCORE_NONE) {
                lastConnectedAddress = device.address
                store.saveLastDeviceAddress(device.address)
            }
            pendingConnectAddress = null
            isConnected = false
            isConnecting = false
            isAudioOnlyDevice = true
            firmwareVersion = null
            connectionStatus = "Audio-only · Phone DSP ready"
            if (!softwareDspEnabled && (lastPeqProfile != null || activeListener != null)) {
                softwareDspEnabled = true
            }
            if (softwareDspEnabled) {
                applySoftwareDsp(enabled = true)
            }
            scope.launch(Dispatchers.IO) { transport.disconnect() }
            return
        }

        isAudioOnlyDevice = false
        isConnecting = true
        firmwareVersion = null
        connectionStatus = "Connecting to ${device.name}..."
        scope.launch(Dispatchers.IO) {
            transportReady.await()
            transport.connect(device.address)
        }
    }

    fun sendPeqFrames(frames: List<ByteArray>) {
        val transport = activeTransport ?: return
        pendingHardwarePeqSync = false
        lastPeqWriteSentAtMs = System.currentTimeMillis()
        scope.launch(Dispatchers.IO) {
            for (frame in frames) {
                transport.send(frame)
                delay(100L)
            }
        }
    }

    fun pushCompositeIfConnected(
        profileOverride: FfiPeqProfile? = null,
        listenerOverride: FfiListenerCalibrationProfile? = activeListener,
    ) {
        if (softwareDspEnabled) {
            applySoftwareDsp(
                profileOverride = profileOverride,
                listenerOverride = listenerOverride,
                enabled = true,
            )
        }
        if (!isConnected) return
        runCatching { session.encodeApplyCompositeEq() }
            .onSuccess { res -> sendPeqFrames(res.frames) }
    }

    fun refreshBondedDevices(allowAutoConnect: Boolean): List<BondedDeviceItem> {
        val adapter = btAdapter
        if (!hasBtPermission || adapter == null) {
            allBondedDevices = emptyList()
            connectionStatus = "Bluetooth permission required"
            return emptyList()
        }
        val preferredAddress = lastConnectedAddress ?: store.loadLastDeviceAddress()
        val items = runCatching {
            val raw = adapter.bondedDevices.orEmpty().map { dev ->
                val name = dev.name ?: "Unnamed Device"
                val btClass = runCatching { dev.bluetoothClass }.getOrNull()
                val uuids = runCatching {
                    dev.uuids?.map { it.uuid.toString().uppercase() }.orEmpty()
                }.getOrDefault(emptyList())
                val score = DeviceMatcher.scoreDevice(
                    name = name,
                    majorDeviceClass = btClass?.majorDeviceClass,
                    deviceClass = btClass?.deviceClass,
                    serviceUuids = uuids,
                )
                BondedDeviceItem(
                    name = name,
                    address = dev.address,
                    isMoondrop = score > DeviceMatcher.SCORE_NONE,
                    matchScore = score,
                )
            }
            DeviceMatcher.sortBondedDevices(raw, preferredAddress)
        }.getOrDefault(emptyList())
        allBondedDevices = items

        val defaultTarget = DeviceMatcher.selectDefaultTarget(items, preferredAddress)
        if (allowAutoConnect && !autoConnectAttempted && defaultTarget != null) {
            autoConnectAttempted = true
            connectTo(defaultTarget)
        } else if (defaultTarget == null && !isConnected) {
            connectionStatus = "No paired Moondrop earbuds found"
        }
        return items
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions(),
    ) { results ->
        hasBtPermission = results.values.all { it } || checkBluetoothPermissions(context)
        refreshBondedDevices(allowAutoConnect = true)
    }

    LaunchedEffect(Unit) {
        if (!hasBtPermission && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            permissionLauncher.launch(
                arrayOf(
                    Manifest.permission.BLUETOOTH_CONNECT,
                    Manifest.permission.BLUETOOTH_SCAN,
                ),
            )
        } else {
            refreshBondedDevices(allowAutoConnect = true)
        }
    }

    // Collect BOTH RFCOMM and BLE transports from first frame so switching
    // profiles (e.g. default ST2 RFCOMM -> Golden Ages 2 BLE) never drops
    // early Connecting/Disconnected/HandshakeReady events during recomposition.
    LaunchedEffect(rfcommTransport, bleTransport) {
        val transports = listOfNotNull(rfcommTransport, bleTransport)
        if (transports.isEmpty()) return@LaunchedEffect
        val pendingSubscriptions = AtomicInteger(transports.size)
        kotlinx.coroutines.flow.merge(
            *transports.map { transport ->
                transport.events.onSubscription {
                    if (pendingSubscriptions.decrementAndGet() == 0) {
                        transportReady.complete(Unit)
                    }
                }
            }.toTypedArray(),
        ).collect { event ->
            val expectedKind = if (activeProfile == FfiDeviceProfile.GOLDEN_AGES2) {
                FfiTransport.BLE_GATT
            } else {
                FfiTransport.CLASSIC_RFCOMM
            }
            if (event.transport != expectedKind) return@collect
            val transport = (if (expectedKind == FfiTransport.BLE_GATT) bleTransport else rfcommTransport)
                ?: return@collect
            val liveSession = session
            when (event) {
                is TransportEvent.Connecting -> {
                    handshakeTimeoutJob?.cancel()
                    handshakeTimeoutJob = null
                    liveSession.step(FfiSessionInput.TransportConnecting(event.transport))
                    isConnected = false
                    isConnecting = true
                    isAudioOnlyDevice = false
                    connectionStatus = "Connecting..."
                    if (event.transport == FfiTransport.BLE_GATT) {
                        handshakeTimeoutJob = scope.launch {
                            delay(10_000L)
                            if (isConnecting && !isConnected) {
                                isConnecting = false
                                connectionStatus = "BLE connection timed out"
                                scope.launch(Dispatchers.IO) { transport.disconnect() }
                            }
                        }
                    }
                }
                is TransportEvent.Connected -> {
                    liveSession.step(FfiSessionInput.TransportConnected(event.transport))
                    if (event.transport == FfiTransport.CLASSIC_RFCOMM) {
                        connectionStatus = "Verifying protocol..."
                        // Send strictly read-only queries to verify the earbuds actually
                        // speak a supported vendor protocol before promoting to Verified.
                        scope.launch(Dispatchers.IO) {
                            val handshakeProbes = listOfNotNull(
                                runCatching { liveSession.encodeQueryFirmware() }.getOrNull(),
                                runCatching { liveSession.encodeQueryBattery() }.getOrNull(),
                                runCatching { liveSession.encodeQueryAnc() }.getOrNull(),
                                runCatching { liveSession.encodeQueryGain() }.getOrNull(),
                            )
                            for (frame in handshakeProbes) {
                                transport.send(frame)
                                delay(90L)
                            }
                        }
                        handshakeTimeoutJob?.cancel()
                        handshakeTimeoutJob = scope.launch {
                            delay(2_200L)
                            if (!isConnected) {
                                isConnecting = false
                                isAudioOnlyDevice = true
                                connectionStatus = "Audio-only · No vendor protocol"
                                if (!softwareDspEnabled && (lastPeqProfile != null || activeListener != null)) {
                                    softwareDspEnabled = true
                                }
                                if (softwareDspEnabled) {
                                    applySoftwareDsp(enabled = true)
                                }
                            }
                        }
                    } else {
                        connectionStatus = "Handshaking..."
                    }
                }
                is TransportEvent.HandshakeReady -> {
                    handshakeTimeoutJob?.cancel()
                    handshakeTimeoutJob = null
                    liveSession.step(FfiSessionInput.HandshakeVerified(event.transport))
                    isConnected = true
                    isConnecting = false
                    isAudioOnlyDevice = false
                    connectionStatus = "Connected"
                    val verifiedAddress = pendingConnectAddress ?: lastConnectedAddress
                    if (verifiedAddress != null) {
                        lastConnectedAddress = verifiedAddress
                        store.saveLastDeviceAddress(verifiedAddress)
                    }
                    pendingConnectAddress = null
                    // Sync real hardware state on connect (capabilities, firmware, battery, ANC, gain, multipoint, LED, PEQ).
                    pendingHardwarePeqSync = true
                    scope.launch(Dispatchers.IO) {
                        val initFrames = listOfNotNull(
                            runCatching { liveSession.encodeQuerySupportedFeatures() }.getOrNull(),
                            runCatching { liveSession.encodeQueryFirmware() }.getOrNull(),
                            runCatching { liveSession.encodeQueryBattery() }.getOrNull(),
                            runCatching { liveSession.encodeQueryAncMode() }.getOrNull(),
                            runCatching { liveSession.encodeQueryAncCycle() }.getOrNull(),
                            runCatching { liveSession.encodeQueryGain() }.getOrNull(),
                            runCatching { liveSession.encodeQueryMultipoint() }.getOrNull(),
                            runCatching { liveSession.encodeQueryPromptTones() }.getOrNull(),
                            runCatching { liveSession.encodeQueryLed() }.getOrNull(),
                            runCatching { liveSession.encodeQueryPeq() }.getOrNull(),
                        )
                        for (frame in initFrames) {
                            transport.send(frame)
                            delay(90L)
                        }
                    }
                }
                is TransportEvent.FrameReceived -> {
                    runCatching { liveSession.decodeAndApplyFrame(event.payload) }
                        .onSuccess { outcome ->
                            if (!isConnected && event.transport == FfiTransport.CLASSIC_RFCOMM) {
                                handshakeTimeoutJob?.cancel()
                                handshakeTimeoutJob = null
                                liveSession.step(FfiSessionInput.HandshakeVerified(event.transport))
                                isConnected = true
                                isConnecting = false
                                isAudioOnlyDevice = false
                                connectionStatus = "Connected"
                                val verifiedAddress = pendingConnectAddress ?: lastConnectedAddress
                                if (verifiedAddress != null) {
                                    lastConnectedAddress = verifiedAddress
                                    store.saveLastDeviceAddress(verifiedAddress)
                                }
                                pendingConnectAddress = null
                                // Fetch remaining state after the first verified reply (including battery,
                                // ANC cycle mask, prompt tones, hardware PEQ readback, and push subscriptions).
                                pendingHardwarePeqSync = true
                                val subscribeFeatures = subscriptionFeaturesForProfile(activeProfile)
                                scope.launch(Dispatchers.IO) {
                                    delay(120L)
                                    val followUp = buildList {
                                        runCatching { liveSession.encodeQueryBattery() }.getOrNull()?.let(::add)
                                        runCatching { liveSession.encodeQueryAncMode() }.getOrNull()?.let(::add)
                                        runCatching { liveSession.encodeQueryAncCycle() }.getOrNull()?.let(::add)
                                        runCatching { liveSession.encodeQuerySupportedFeatures() }.getOrNull()?.let(::add)
                                        runCatching { liveSession.encodeQueryMultipoint() }.getOrNull()?.let(::add)
                                        runCatching { liveSession.encodeQueryPromptTones() }.getOrNull()?.let(::add)
                                        runCatching { liveSession.encodeQueryLed() }.getOrNull()?.let(::add)
                                        runCatching { liveSession.encodeQueryPeq() }.getOrNull()?.let(::add)
                                        for (featureId in subscribeFeatures) {
                                            runCatching {
                                                liveSession.encodeSubscribeNotification(featureId)
                                            }.getOrNull()?.let(::add)
                                        }
                                    }
                                    for (frame in followUp) {
                                        transport.send(frame)
                                        delay(110L)
                                    }
                                }
                            }
                            when (val ev = outcome.event) {
                                is FfiProtocolEvent.AncMode -> currentAncMode = ev.mode
                                is FfiProtocolEvent.AncCycleMask -> {
                                    ancCycleMask = AncCycleUiState(
                                        ancOn = ev.ancOn,
                                        ancOff = ev.ancOff,
                                        transparency = ev.transparency,
                                    )
                                }
                                is FfiProtocolEvent.GainLevel -> currentGain = ev.level
                                is FfiProtocolEvent.Multipoint -> multipointEnabled = ev.enabled
                                is FfiProtocolEvent.PromptTones -> {
                                    promptTonesEnabled = ev.enabled
                                    promptTonesLevel = ev.level
                                }
                                is FfiProtocolEvent.PeqReadBack -> {
                                    val elapsedMs = System.currentTimeMillis() - lastPeqWriteSentAtMs
                                    if (shouldApplyHardwarePeqReadback(
                                            pendingConnectSync = pendingHardwarePeqSync,
                                            hasExistingProfile = lastPeqProfile != null,
                                            msSinceLastLocalWrite = elapsedMs,
                                            softwareDspEnabled = softwareDspEnabled,
                                        )
                                    ) {
                                        pendingHardwarePeqSync = false
                                        runCatching { unpackPeqReadback(ev.bytes) }
                                            .onSuccess { hwProfile ->
                                                lastPeqProfile = hwProfile
                                                store.saveLastPeq(hwProfile)
                                                liveSession.setLayer1Profile(hwProfile)
                                            }
                                    }
                                }
                                is FfiProtocolEvent.FirmwareVersion -> {
                                    if (ev.version.isNotBlank()) firmwareVersion = ev.version
                                }
                                else -> Unit
                            }
                        }
                }
                is TransportEvent.Disconnected -> {
                    handshakeTimeoutJob?.cancel()
                    handshakeTimeoutJob = null
                    val status = event.status.coerceIn(0, 255).toUByte()
                    liveSession.step(FfiSessionInput.TransportDisconnected(event.transport, status))
                    isConnected = false
                    isConnecting = false
                    pendingConnectAddress = null
                    if (!isAudioOnlyDevice) {
                        connectionStatus = (transport as? RfcommTransport)?.disconnectMessage ?: "Disconnected"
                    }
                }
            }
            sessionState = liveSession.currentState()
        }
    }

    // Auto-reconnect when returning to the app if earbuds dropped while backgrounded.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, hasBtPermission, rfcommTransport) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME && hasBtPermission && !isConnected && !isConnecting) {
                refreshBondedDevices(allowAutoConnect = false)
                val target = DeviceMatcher.selectDefaultTarget(
                    allBondedDevices,
                    lastConnectedAddress ?: store.loadLastDeviceAddress(),
                )
                if (target != null) {
                    connectTo(target)
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Auto-reconnect the moment paired Moondrop earbuds come out of the case (ACL_CONNECTED)
    // or when Bluetooth is turned back ON while the app is open (ACTION_STATE_CHANGED).
    DisposableEffect(context, hasBtPermission, rfcommTransport, bleTransport) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                when (intent?.action) {
                    BluetoothAdapter.ACTION_STATE_CHANGED -> {
                        val btState = intent.getIntExtra(
                            BluetoothAdapter.EXTRA_STATE,
                            BluetoothAdapter.ERROR,
                        )
                        if (btState == BluetoothAdapter.STATE_TURNING_OFF || btState == BluetoothAdapter.STATE_OFF) {
                            btRecoveryJob?.cancel()
                            btRecoveryJob = null
                            handshakeTimeoutJob?.cancel()
                            handshakeTimeoutJob = null
                            isConnected = false
                            isConnecting = false
                            pendingConnectAddress = null
                            if (!isAudioOnlyDevice) {
                                connectionStatus = "Turn on Bluetooth and retry."
                            }
                            teardownTransportsAsync(rfcommTransport, bleTransport)
                            return
                        }
                        if (btState == BluetoothAdapter.STATE_ON && hasBtPermission) {
                            btRecoveryJob?.cancel()
                            btRecoveryJob = scope.launch {
                                refreshBondedDevices(allowAutoConnect = false)
                                delay(1_200L)
                                val refreshed = refreshBondedDevices(allowAutoConnect = false)
                                val target = selectBluetoothRecoveryTarget(
                                    bluetoothState = btState,
                                    hasBtPermission = hasBtPermission,
                                    isConnected = isConnected,
                                    isConnecting = isConnecting,
                                    bondedDevices = refreshed,
                                    preferredAddress = lastConnectedAddress ?: store.loadLastDeviceAddress(),
                                )
                                if (target != null) {
                                    connectTo(target)
                                }
                            }
                        }
                    }
                    BluetoothDevice.ACTION_ACL_CONNECTED -> {
                        if (!hasBtPermission || isConnected || isConnecting) return
                        @Suppress("DEPRECATION")
                        val dev = intent.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE)
                            ?: return
                        val name = runCatching { dev.name }.getOrNull().orEmpty()
                        val btClass = runCatching { dev.bluetoothClass }.getOrNull()
                        val uuids = runCatching {
                            dev.uuids?.map { it.uuid.toString().uppercase() }.orEmpty()
                        }.getOrDefault(emptyList())
                        val score = DeviceMatcher.scoreDevice(
                            name = name,
                            majorDeviceClass = btClass?.majorDeviceClass,
                            deviceClass = btClass?.deviceClass,
                            serviceUuids = uuids,
                        )
                        val preferredAddress = lastConnectedAddress ?: store.loadLastDeviceAddress()
                        val isPreferred = preferredAddress != null &&
                            dev.address.equals(preferredAddress, ignoreCase = true)
                        if (score > DeviceMatcher.SCORE_NONE || (isPreferred && score >= DeviceMatcher.SCORE_NONE)) {
                            scope.launch {
                                delay(600L)
                                if (!isConnected && !isConnecting) {
                                    connectTo(
                                        BondedDeviceItem(
                                            name = name.ifBlank { activeDeviceName },
                                            address = dev.address,
                                            isMoondrop = score > DeviceMatcher.SCORE_NONE,
                                            matchScore = score,
                                        ),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
        }
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_EXPORTED)
        onDispose {
            btRecoveryJob?.cancel()
            btRecoveryJob = null
            runCatching { context.unregisterReceiver(receiver) }
        }
    }

    DisposableEffect(rfcommTransport, bleTransport, softwareDspEngine) {
        onDispose {
            handshakeTimeoutJob?.cancel()
            handshakeTimeoutJob = null
            btRecoveryJob?.cancel()
            btRecoveryJob = null
            softwareDspEngine.release()
            teardownTransportsAsync(rfcommTransport, bleTransport)
        }
    }

    val tabs = AppTab.entries
    val pagerState = rememberPagerState(initialPage = selectedTabIndex, pageCount = { tabs.size })
    val configuration = LocalConfiguration.current
    LaunchedEffect(pagerState.currentPage) {
        selectedTabIndex = pagerState.currentPage
    }
    LaunchedEffect(
        pagerState,
        configuration.orientation,
        configuration.screenWidthDp,
        configuration.screenHeightDp,
    ) {
        if (shouldSettlePager(pagerState.isScrollInProgress, pagerState.currentPageOffsetFraction)) {
            pagerState.scrollToPage(pagerState.currentPage)
        }
        snapshotFlow {
            pagerState.isScrollInProgress to pagerState.currentPageOffsetFraction
        }.collect { (inProgress, offsetFraction) ->
            if (shouldSettlePager(inProgress, offsetFraction)) {
                pagerState.scrollToPage(pagerState.currentPage)
            }
        }
    }
    fun selectTab(index: Int) {
        selectedTabIndex = index
        scope.launch { pagerState.animateScrollToPage(index) }
    }

    Scaffold(
        bottomBar = {
            if (!showDevLabScreen) {
                Surface(
                    color = MaterialTheme.colorScheme.surface,
                    tonalElevation = 0.dp,
                ) {
                    Column(modifier = Modifier.navigationBarsPadding()) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(56.dp),
                        ) {
                            tabs.forEachIndexed { index, tab ->
                                val selected = pagerState.currentPage == index
                                val tabLabel = when (tab) {
                                    AppTab.Dashboard -> "HOME"
                                    AppTab.Eq -> "SOUND"
                                    AppTab.Calibration -> "PROFILES"
                                }
                                Column(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clickable { selectTab(index) },
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .width(42.dp)
                                            .height(2.dp)
                                            .background(
                                                if (selected) MaterialTheme.colorScheme.primary
                                                else Color.Transparent,
                                            ),
                                    )
                                    Box(
                                        modifier = Modifier.weight(1f),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text(
                                            text = tabLabel,
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                            letterSpacing = 1.2.sp,
                                            color = if (selected) {
                                                MaterialTheme.colorScheme.primary
                                            } else {
                                                MaterialTheme.colorScheme.onSurfaceVariant
                                            },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
    ) { innerPadding ->
        val modifier = Modifier.padding(innerPadding)
        if (showDevLabScreen) {
            androidx.compose.foundation.layout.Column(modifier = modifier) {
                OutlinedButton(
                    onClick = { showDevLabScreen = false },
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                ) {
                    Text("← Back to Jericho Falls")
                }
                ProtocolLabScreen(session = session)
            }
        } else {
            HorizontalPager(
                state = pagerState,
                modifier = modifier,
            ) { page ->
                when (tabs[page]) {
                AppTab.Dashboard -> DashboardScreen(
                    session = session,
                    sessionState = sessionState,
                    activeProfile = activeProfile,
                    deviceName = activeDeviceName,
                    firmwareVersion = firmwareVersion,
                    isConnected = isConnected,
                    isConnecting = isConnecting,
                    isAudioOnly = isAudioOnlyDevice,
                    softwareDspEnabled = softwareDspEnabled,
                    onToggleSoftwareDsp = { enabled ->
                        softwareDspEnabled = enabled
                        applySoftwareDsp(enabled = enabled)
                    },
                    connectionStatus = connectionStatus,
                    hasBtPermission = hasBtPermission,
                    bondedDevices = allBondedDevices,
                    preferredDeviceAddress = lastConnectedAddress,
                    currentAncMode = currentAncMode,
                    showAncCycle = activeProfile == FfiDeviceProfile.SPACE_TRAVEL2_RFCOMM ||
                        activeProfile == FfiDeviceProfile.EDGE,
                    ancCycleMask = ancCycleMask,
                    onSetAncCycle = { next ->
                        ancCycleMask = next
                        val transport = activeTransport ?: return@DashboardScreen
                        runCatching {
                            session.encodeSetAncCycle(
                                ancOn = next.ancOn,
                                ancOff = next.ancOff,
                                transparency = next.transparency,
                            )
                        }.onSuccess { frame ->
                            scope.launch(Dispatchers.IO) { transport.send(frame) }
                        }
                    },
                    currentGain = currentGain,
                    currentPeqProfile = lastPeqProfile,
                    multipointEnabled = multipointEnabled,
                    showPromptTonesToggle = activeProfile == FfiDeviceProfile.SPACE_TRAVEL2_RFCOMM ||
                        activeProfile == FfiDeviceProfile.EDGE ||
                        activeProfile == FfiDeviceProfile.PUDDING ||
                        activeProfile == FfiDeviceProfile.EVO2,
                    promptTonesEnabled = promptTonesEnabled,
                    onSetPromptTones = { enabled ->
                        promptTonesEnabled = enabled
                        val transport = activeTransport ?: return@DashboardScreen
                        runCatching { session.encodeSetPromptTones(enabled, promptTonesLevel) }
                            .onSuccess { frame ->
                                scope.launch(Dispatchers.IO) {
                                    transport.send(frame)
                                    delay(120L)
                                    runCatching { session.encodeQueryPromptTones() }
                                        .onSuccess { query -> transport.send(query) }
                                }
                            }
                    },
                    customPresets = customPresets,
                    activePresetId = activePresetId,
                    activeListener = activeListener,
                    onRequestPermissions = {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                            permissionLauncher.launch(
                                arrayOf(
                                    Manifest.permission.BLUETOOTH_CONNECT,
                                    Manifest.permission.BLUETOOTH_SCAN,
                                ),
                            )
                        }
                    },
                    onRefreshDevices = { refreshBondedDevices(allowAutoConnect = false) },
                    onConnectDevice = { device -> connectTo(device, rememberSelection = true) },
                    onQueryBattery = {
                        val transport = activeTransport ?: return@DashboardScreen
                        pendingHardwarePeqSync = true
                        scope.launch(Dispatchers.IO) {
                            listOfNotNull(
                                runCatching { session.encodeQueryBattery() }.getOrNull(),
                                runCatching { session.encodeQueryAncMode() }.getOrNull(),
                                runCatching { session.encodeQueryAncCycle() }.getOrNull(),
                                runCatching { session.encodeQueryGain() }.getOrNull(),
                                runCatching { session.encodeQueryMultipoint() }.getOrNull(),
                                runCatching { session.encodeQueryPromptTones() }.getOrNull(),
                                runCatching { session.encodeQueryPeq() }.getOrNull(),
                            ).forEach { frame ->
                                transport.send(frame)
                                delay(80L)
                            }
                        }
                    },
                    onSetAnc = { mode: FfiAncMode ->
                        currentAncMode = mode
                        val transport = activeTransport ?: return@DashboardScreen
                        runCatching { session.encodeSetAncMode(mode) }
                            .onSuccess { frame ->
                                scope.launch(Dispatchers.IO) { transport.send(frame) }
                            }
                    },
                    onSetGain = { level: FfiGainLevel ->
                        currentGain = level
                        val transport = activeTransport ?: return@DashboardScreen
                        runCatching { session.encodeSetGain(level) }
                            .onSuccess { frame ->
                                scope.launch(Dispatchers.IO) { transport.send(frame) }
                            }
                    },
                    onSetMultipoint = { enabled: Boolean ->
                        multipointEnabled = enabled
                        val transport = activeTransport ?: return@DashboardScreen
                        runCatching { session.encodeSetMultipoint(enabled) }
                            .onSuccess { frame ->
                                scope.launch(Dispatchers.IO) {
                                    transport.send(frame)
                                    delay(120L)
                                    runCatching { session.encodeQueryMultipoint() }
                                        .onSuccess { query -> transport.send(query) }
                                }
                            }
                    },
                    showLedToggle = activeProfile == FfiDeviceProfile.PUDDING,
                    ledEnabled = ledEnabled,
                    onSetLed = { enabled: Boolean ->
                        ledEnabled = enabled
                        val transport = activeTransport ?: return@DashboardScreen
                        runCatching { session.encodeSetLed(enabled) }
                            .onSuccess { frame ->
                                scope.launch(Dispatchers.IO) { transport.send(frame) }
                            }
                    },
                    availableUpdate = availableUpdate,
                    onDownloadUpdate = { upd -> UpdateChecker.openReleasePage(context, upd) },
                    onDismissUpdate = { availableUpdate = null },
                    onQuickSelectPreset = { preset ->
                        activePresetId = preset.id
                        lastPeqProfile = preset.profile
                        store.saveLastPeq(preset.profile)
                        session.setLayer1Profile(preset.profile)
                        if (isAudioOnlyDevice && !softwareDspEnabled) {
                            softwareDspEnabled = true
                        }
                        pushCompositeIfConnected(profileOverride = preset.profile)
                    },
                    onOpenPeqTab = { selectTab(AppTab.Eq.ordinal) },
                    onOpenCalibration = { selectTab(AppTab.Calibration.ordinal) },
                    onOpenSettings = { showSettingsSheet = true },
                )
                AppTab.Eq -> PeqEditorScreen(
                    session = session,
                    activeListener = activeListener,
                    initialProfile = lastPeqProfile,
                    customPresets = customPresets,
                    isConnected = isConnected,
                    isAudioOnly = isAudioOnlyDevice,
                    softwareDspEnabled = softwareDspEnabled,
                    hardwareBandCount = sessionState.peqBandCap.toInt().coerceAtLeast(5),
                    onPersistPeq = { profile ->
                        lastPeqProfile = profile
                        store.saveLastPeq(profile)
                    },
                    onSaveCustomPreset = { preset: SavedPeqPreset ->
                        customPresets = store.saveCustomPreset(preset)
                    },
                    onDeleteCustomPreset = { id ->
                        customPresets = store.deleteCustomPreset(id)
                    },
                    onSendPeqFrames = { frames -> sendPeqFrames(frames) },
                    onApplySoftwareDsp = { profile, enabled ->
                        softwareDspEnabled = enabled
                        applySoftwareDsp(profileOverride = profile, enabled = enabled)
                    },
                    onReconnect = {
                        refreshBondedDevices(allowAutoConnect = false)
                        val target = DeviceMatcher.selectDefaultTarget(
                            allBondedDevices,
                            lastConnectedAddress ?: store.loadLastDeviceAddress(),
                        )
                        if (target != null) connectTo(target)
                    },
                )
                AppTab.Calibration -> CalibrationQuizScreen(
                    session = session,
                    savedListeners = savedListeners,
                    activeListener = activeListener,
                    onSelectListener = { profile ->
                        activeListenerId = profile?.profileId
                        store.setActiveListenerId(profile?.profileId)
                        if (profile != null) {
                            session.setActiveListenerCalibration(profile)
                            if (isAudioOnlyDevice && !softwareDspEnabled) {
                                softwareDspEnabled = true
                            }
                        } else {
                            session.revertListenerCalibration()
                        }
                        pushCompositeIfConnected(listenerOverride = profile)
                    },
                    onCalibrationSaved = { profile ->
                        savedListeners = store.saveListener(profile)
                        activeListenerId = profile.profileId
                        session.setActiveListenerCalibration(profile)
                        if (isAudioOnlyDevice && !softwareDspEnabled) {
                            softwareDspEnabled = true
                        }
                        pushCompositeIfConnected(listenerOverride = profile)
                    },
                    onDeleteListener = { profileId ->
                        savedListeners = store.deleteListener(profileId)
                        if (activeListenerId == profileId) {
                            activeListenerId = null
                            session.revertListenerCalibration()
                            pushCompositeIfConnected(listenerOverride = null)
                        }
                    },
                )
                }
            }
        }
    }

    if (showSettingsSheet) {
        SettingsBottomSheet(
            session = session,
            deviceName = activeDeviceName,
            isConnected = isConnected,
            discoveredUuids = discoveredUuids,
            followsSystemTheme = followsSystemTheme,
            onUpdateTheme = onUpdateTheme,
            devLabEnabled = devLabEnabled,
            onToggleDevLab = { devLabEnabled = it },
            onOpenDevLab = { showDevLabScreen = true },
            onRunAutoProbe = {
                LightspeedAutoMapper.run(
                    profile = activeProfile,
                    transport = activeTransport,
                    isConnected = isConnected,
                    adapter = btAdapter,
                    deviceName = activeDeviceName,
                    deviceAddress = pendingConnectAddress ?: lastConnectedAddress,
                    discoveredSdpUuids = discoveredUuids,
                    scope = scope,
                ).toMarkdownSection()
            },
            onDismiss = { showSettingsSheet = false },
        )
    }
}

internal fun teardownTransportsAsync(
    rfcommTransport: BluetoothTransport?,
    bleTransport: BluetoothTransport?,
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
): Job {
    val cleanupScope = CoroutineScope(SupervisorJob() + dispatcher)
    return cleanupScope.launch {
        runCatching { rfcommTransport?.disconnect() }
        runCatching { bleTransport?.disconnect() }
    }.also { job ->
        job.invokeOnCompletion { cleanupScope.cancel() }
    }
}

internal fun selectBluetoothRecoveryTarget(
    bluetoothState: Int,
    hasBtPermission: Boolean,
    isConnected: Boolean,
    isConnecting: Boolean,
    bondedDevices: List<BondedDeviceItem>,
    preferredAddress: String?,
): BondedDeviceItem? {
    if (bluetoothState != BluetoothAdapter.STATE_ON) return null
    if (!hasBtPermission || isConnected || isConnecting) return null
    return DeviceMatcher.selectDefaultTarget(bondedDevices, preferredAddress)
}

internal fun shouldSettlePager(
    isScrollInProgress: Boolean,
    currentPageOffsetFraction: Float,
): Boolean = !isScrollInProgress && currentPageOffsetFraction != 0f

internal fun subscriptionFeaturesForProfile(profile: FfiDeviceProfile): List<UByte> = when (profile) {
    FfiDeviceProfile.SPACE_TRAVEL2_RFCOMM,
    FfiDeviceProfile.EDGE,
    FfiDeviceProfile.PUDDING,
    -> listOf(0x08u, 0x0Du, 0x0Eu, 0x0Fu, 0x14u)
    FfiDeviceProfile.EVO2 -> listOf(0x0Du, 0x0Eu, 0x0Fu, 0x14u)
    else -> emptyList()
}

internal fun shouldApplyHardwarePeqReadback(
    pendingConnectSync: Boolean,
    hasExistingProfile: Boolean,
    msSinceLastLocalWrite: Long,
    softwareDspEnabled: Boolean,
): Boolean {
    if (softwareDspEnabled) return false
    return pendingConnectSync || !hasExistingProfile || msSinceLastLocalWrite >= 1_500L
}

private fun isKnownAudioOnlyModel(name: String): Boolean {
    val lower = name.lowercase()
    return "moondrop block" in lower || "md-tws-030" in lower
}

internal fun inferProfileFromDeviceName(name: String): FfiDeviceProfile {
    val lower = name.lowercase()
    return when {
        "pudding" in lower || "md-tws-056" in lower -> FfiDeviceProfile.PUDDING
        // MIRAGE (#16) shares Pudding's ANC V2 and 10-band PEQ. Avoid matching cars named Mirage.
        Regex("""\b(?:moondrop\s+mirage|md-tws-063)\b""").containsMatchIn(lower) -> FfiDeviceProfile.PUDDING
        Regex("""(?i)\bevo\s*2\b""").containsMatchIn(name) -> FfiDeviceProfile.EVO2
        Regex("""(?i)\bedge\b""").containsMatchIn(name) -> FfiDeviceProfile.EDGE
        "golden ages 2" in lower || "ga2" in lower || "梦回2" in lower -> FfiDeviceProfile.GOLDEN_AGES2
        else -> FfiDeviceProfile.SPACE_TRAVEL2_RFCOMM
    }
}

private fun checkBluetoothPermissions(context: android.content.Context): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
    val hasConnect = ContextCompat.checkSelfPermission(
        context,
        Manifest.permission.BLUETOOTH_CONNECT,
    ) == PackageManager.PERMISSION_GRANTED
    val hasScan = ContextCompat.checkSelfPermission(
        context,
        Manifest.permission.BLUETOOTH_SCAN,
    ) == PackageManager.PERMISSION_GRANTED
    return hasConnect && hasScan
}
