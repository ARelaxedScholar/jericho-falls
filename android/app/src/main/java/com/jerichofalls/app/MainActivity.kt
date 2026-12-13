package com.jerichofalls.app

import android.Manifest
import android.annotation.SuppressLint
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.jerichofalls.app.audio.AndroidSoftwareDspEngine
import com.jerichofalls.app.bluetooth.BleGattTransport
import com.jerichofalls.app.bluetooth.BluetoothTransport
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
import com.jerichofalls.app.ui.BondedDeviceItem
import com.jerichofalls.app.ui.CalibrationQuizScreen
import com.jerichofalls.app.ui.DashboardScreen
import com.jerichofalls.app.ui.JerichoTheme
import com.jerichofalls.app.ui.JerichoThemeSpec
import com.jerichofalls.app.ui.PeqEditorScreen
import com.jerichofalls.app.ui.ProtocolLabScreen
import com.jerichofalls.app.ui.SettingsBottomSheet
import com.jerichofalls.core.DeviceSession
import com.jerichofalls.core.FfiAncMode
import com.jerichofalls.core.FfiDeviceProfile
import com.jerichofalls.core.FfiGainLevel
import com.jerichofalls.core.FfiListenerCalibrationProfile
import com.jerichofalls.core.FfiProtocolEvent
import com.jerichofalls.core.FfiSessionInput
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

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
            var activeTheme by remember { mutableStateOf(store.loadTheme()) }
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
                    activeTheme = activeTheme,
                    onUpdateTheme = { next ->
                        activeTheme = next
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

private val MOONDROP_NAME_MARKERS = listOf(
    "space travel",
    "moondrop",
    "golden ages",
    "robin",
    "ultrasonic",
    "pudding",
    "neko",
    "moca",
    "sparks",
    "alice",
)

private fun isLikelyMoondrop(name: String): Boolean =
    MOONDROP_NAME_MARKERS.any { marker -> name.contains(marker, ignoreCase = true) }

@SuppressLint("MissingPermission")
@Composable
private fun JerichoAppShell(
    store: LocalProfileStore,
    activeTheme: JerichoThemeSpec,
    onUpdateTheme: (JerichoThemeSpec) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var activeProfile by remember { mutableStateOf(FfiDeviceProfile.SPACE_TRAVEL2_RFCOMM) }
    val session = remember(activeProfile) { DeviceSession(activeProfile, 1u) }
    var sessionState by remember(session) { mutableStateOf(session.currentState()) }
    var activeDeviceName by remember { mutableStateOf("Space Travel 2") }
    var lastConnectedAddress by remember { mutableStateOf<String?>(null) }
    var isConnected by remember { mutableStateOf(false) }
    var isConnecting by remember { mutableStateOf(false) }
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
    var multipointEnabled by remember { mutableStateOf<Boolean?>(null) }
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
    val bleTransport = remember(btAdapter) {
        btAdapter?.let {
            BleGattTransport(
                context = context,
                adapter = it,
                scope = scope,
            )
        }
    }
    val softwareDspEngine = remember { AndroidSoftwareDspEngine() }
    val activeTransport: BluetoothTransport? =
        if (activeProfile == FfiDeviceProfile.GOLDEN_AGES2) bleTransport else rfcommTransport

    LaunchedEffect(session) {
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

    fun connectTo(device: BondedDeviceItem) {
        val targetProfile = inferProfileFromDeviceName(device.name)
        val transport: BluetoothTransport = (
            if (targetProfile == FfiDeviceProfile.GOLDEN_AGES2) bleTransport else rfcommTransport
            ) ?: return
        if (isConnecting) return
        if (activeProfile != targetProfile) {
            activeProfile = targetProfile
        }
        isConnecting = true
        activeDeviceName = device.name
        lastConnectedAddress = device.address
        connectionStatus = "Connecting to ${device.name}..."
        discoveredUuids = runCatching {
            btAdapter?.getRemoteDevice(device.address)?.uuids?.map { it.uuid.toString().uppercase() }.orEmpty()
        }.getOrDefault(emptyList())
        scope.launch(Dispatchers.IO) { transport.connect(device.address) }
    }

    fun sendPeqFrames(frames: List<ByteArray>) {
        val transport = activeTransport ?: return
        scope.launch(Dispatchers.IO) {
            for (frame in frames) {
                transport.send(frame)
                delay(100L)
            }
        }
    }

    fun pushCompositeIfConnected() {
        if (!isConnected) return
        runCatching { session.encodeApplyCompositeEq() }
            .onSuccess { res -> sendPeqFrames(res.frames) }
    }

    fun refreshBondedDevices(allowAutoConnect: Boolean) {
        val adapter = btAdapter
        if (!hasBtPermission || adapter == null) {
            allBondedDevices = emptyList()
            connectionStatus = "Bluetooth permission required"
            return
        }
        val items = runCatching {
            adapter.bondedDevices.orEmpty()
                .map { dev ->
                    val name = dev.name ?: "Unnamed Device"
                    BondedDeviceItem(
                        name = name,
                        address = dev.address,
                        isMoondrop = isLikelyMoondrop(name),
                    )
                }
                .sortedWith(compareByDescending<BondedDeviceItem> { it.isMoondrop }.thenBy { it.name })
        }.getOrDefault(emptyList())
        allBondedDevices = items

        val firstMoondrop = items.firstOrNull { it.isMoondrop }
        if (allowAutoConnect && !autoConnectAttempted && firstMoondrop != null) {
            autoConnectAttempted = true
            connectTo(firstMoondrop)
        } else if (firstMoondrop == null && !isConnected) {
            connectionStatus = "No paired Moondrop earbuds found"
        }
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

    // Collect live RFCOMM / BLE GATT events and feed them into the verified Rust DeviceSession.
    LaunchedEffect(activeTransport, session) {
        val transport = activeTransport ?: return@LaunchedEffect
        transport.events.collect { event ->
            when (event) {
                is TransportEvent.Connecting -> {
                    session.step(FfiSessionInput.TransportConnecting(event.transport))
                    isConnected = false
                    isConnecting = true
                    connectionStatus = "Connecting..."
                }
                is TransportEvent.Connected -> {
                    session.step(FfiSessionInput.TransportConnected(event.transport))
                    connectionStatus = "Handshaking..."
                }
                is TransportEvent.HandshakeReady -> {
                    session.step(FfiSessionInput.HandshakeVerified(event.transport))
                    isConnected = true
                    isConnecting = false
                    connectionStatus = "Connected"
                    // Sync real hardware state on connect (capabilities, battery, gain, multipoint, LED, firmware).
                    scope.launch(Dispatchers.IO) {
                        val initFrames = listOfNotNull(
                            runCatching { session.encodeQuerySupportedFeatures() }.getOrNull(),
                            runCatching { session.encodeQueryBattery() }.getOrNull(),
                            runCatching { session.encodeQueryGain() }.getOrNull(),
                            runCatching { session.encodeQueryMultipoint() }.getOrNull(),
                            runCatching { session.encodeQueryLed() }.getOrNull(),
                            runCatching { session.encodeQueryFirmware() }.getOrNull(),
                        )
                        for (frame in initFrames) {
                            transport.send(frame)
                            delay(90L)
                        }
                    }
                }
                is TransportEvent.FrameReceived -> {
                    runCatching { session.decodeAndApplyFrame(event.payload) }
                        .onSuccess { outcome ->
                            when (val ev = outcome.event) {
                                is FfiProtocolEvent.AncMode -> currentAncMode = ev.mode
                                is FfiProtocolEvent.GainLevel -> currentGain = ev.level
                                is FfiProtocolEvent.Multipoint -> multipointEnabled = ev.enabled
                                is FfiProtocolEvent.FirmwareVersion -> {
                                    if (ev.version.isNotBlank()) firmwareVersion = ev.version
                                }
                                else -> Unit
                            }
                        }
                }
                is TransportEvent.Disconnected -> {
                    val status = event.status.coerceIn(0, 255).toUByte()
                    session.step(FfiSessionInput.TransportDisconnected(event.transport, status))
                    isConnected = false
                    isConnecting = false
                    connectionStatus = "Disconnected"
                }
            }
            sessionState = session.currentState()
        }
    }

    // Auto-reconnect when returning to the app if earbuds dropped while backgrounded.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, hasBtPermission, rfcommTransport) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME && hasBtPermission && !isConnected && !isConnecting) {
                refreshBondedDevices(allowAutoConnect = false)
                val target = allBondedDevices.firstOrNull { it.address == lastConnectedAddress }
                    ?: allBondedDevices.firstOrNull { it.isMoondrop }
                if (target != null) {
                    connectTo(target)
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Auto-reconnect the moment paired Moondrop earbuds come out of the case (ACL_CONNECTED).
    DisposableEffect(context, hasBtPermission, rfcommTransport) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                if (intent?.action != BluetoothDevice.ACTION_ACL_CONNECTED) return
                if (!hasBtPermission || isConnected || isConnecting) return
                @Suppress("DEPRECATION")
                val dev = intent.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE)
                    ?: return
                val name = runCatching { dev.name }.getOrNull().orEmpty()
                if (isLikelyMoondrop(name) || dev.address == lastConnectedAddress) {
                    scope.launch {
                        delay(600L)
                        if (!isConnected && !isConnecting) {
                            connectTo(
                                BondedDeviceItem(
                                    name = name.ifBlank { activeDeviceName },
                                    address = dev.address,
                                    isMoondrop = true,
                                ),
                            )
                        }
                    }
                }
            }
        }
        val filter = IntentFilter(BluetoothDevice.ACTION_ACL_CONNECTED)
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_EXPORTED)
        onDispose {
            runCatching { context.unregisterReceiver(receiver) }
        }
    }

    DisposableEffect(rfcommTransport, bleTransport, softwareDspEngine) {
        onDispose {
            softwareDspEngine.release()
            scope.launch(Dispatchers.IO) {
                rfcommTransport?.disconnect()
                bleTransport?.disconnect()
            }
        }
    }

    val tabs = AppTab.entries
    val pagerState = rememberPagerState(initialPage = selectedTabIndex, pageCount = { tabs.size })
    LaunchedEffect(pagerState.currentPage) {
        selectedTabIndex = pagerState.currentPage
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
                    connectionStatus = connectionStatus,
                    hasBtPermission = hasBtPermission,
                    bondedDevices = allBondedDevices,
                    currentGain = currentGain,
                    currentPeqProfile = lastPeqProfile,
                    multipointEnabled = multipointEnabled,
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
                    onConnectDevice = { device -> connectTo(device) },
                    onQueryBattery = {
                        val transport = activeTransport ?: return@DashboardScreen
                        scope.launch(Dispatchers.IO) {
                            listOfNotNull(
                                runCatching { session.encodeQueryBattery() }.getOrNull(),
                                runCatching { session.encodeQueryGain() }.getOrNull(),
                                runCatching { session.encodeQueryMultipoint() }.getOrNull(),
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
                        pushCompositeIfConnected()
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
                        if (enabled && profile != null) {
                            val balance = activeListener?.leftRightBalanceTrimDb ?: 0f
                            val leftTrim = if (balance > 0f) -balance else 0f
                            val rightTrim = if (balance < 0f) balance else 0f
                            softwareDspEngine.apply(profile, leftTrim, rightTrim)
                        } else {
                            softwareDspEngine.disable()
                        }
                    },
                    onReconnect = {
                        refreshBondedDevices(allowAutoConnect = false)
                        val target = allBondedDevices.firstOrNull { it.isMoondrop }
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
                        } else {
                            session.revertListenerCalibration()
                        }
                        pushCompositeIfConnected()
                    },
                    onCalibrationSaved = { profile ->
                        savedListeners = store.saveListener(profile)
                        activeListenerId = profile.profileId
                        session.setActiveListenerCalibration(profile)
                        pushCompositeIfConnected()
                    },
                    onDeleteListener = { profileId ->
                        savedListeners = store.deleteListener(profileId)
                        if (activeListenerId == profileId) {
                            activeListenerId = null
                            session.revertListenerCalibration()
                            pushCompositeIfConnected()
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
            activeTheme = activeTheme,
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
                    scope = scope,
                ).toMarkdownSection()
            },
            onDismiss = { showSettingsSheet = false },
        )
    }
}

private fun inferProfileFromDeviceName(name: String): FfiDeviceProfile {
    val lower = name.lowercase()
    return when {
        "pudding" in lower || "md-tws-056" in lower -> FfiDeviceProfile.PUDDING
        "golden ages 2" in lower || "ga2" in lower || "梦回2" in lower -> FfiDeviceProfile.GOLDEN_AGES2
        else -> FfiDeviceProfile.SPACE_TRAVEL2_RFCOMM
    }
}

private fun checkBluetoothPermissions(context: android.content.Context): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
    return ContextCompat.checkSelfPermission(
        context,
        Manifest.permission.BLUETOOTH_CONNECT,
    ) == PackageManager.PERMISSION_GRANTED
}
