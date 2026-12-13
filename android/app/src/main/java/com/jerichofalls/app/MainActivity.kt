package com.jerichofalls.app

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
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
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import com.jerichofalls.app.bluetooth.RfcommTransport
import com.jerichofalls.app.bluetooth.TransportEvent
import com.jerichofalls.app.ui.BondedDeviceItem
import com.jerichofalls.app.ui.CalibrationQuizScreen
import com.jerichofalls.app.ui.DashboardScreen
import com.jerichofalls.app.ui.JerichoTheme
import com.jerichofalls.app.ui.PeqEditorScreen
import com.jerichofalls.app.ui.ProtocolLabScreen
import com.jerichofalls.core.DeviceSession
import com.jerichofalls.core.FfiAncMode
import com.jerichofalls.core.FfiDeviceProfile
import com.jerichofalls.core.FfiGainLevel
import com.jerichofalls.core.FfiListenerCalibrationProfile
import com.jerichofalls.core.FfiSessionInput
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Thin Compose host (`SPEC.md` §3.1, §5.1).
 *
 * Adheres to the Lightspeed Principle: zero blocking I/O on startup; all
 * Bluetooth RFCOMM traffic executes off the main thread on `Dispatchers.IO`.
 */
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            JerichoTheme {
                JerichoAppShell()
            }
        }
    }
}

private enum class AppTab(val label: String) {
    Dashboard("Home"),
    Eq("PEQ"),
    Calibration("Ear Quiz"),
    ProtocolLab("Lab"),
}

@SuppressLint("MissingPermission")
@Composable
private fun JerichoAppShell() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val session = remember { DeviceSession(FfiDeviceProfile.SPACE_TRAVEL2_RFCOMM, 1u) }
    var sessionState by remember { mutableStateOf(session.currentState()) }
    var connectionStatus by remember { mutableStateOf("Tap a paired Space Travel device to connect") }
    var bondedDevices by remember { mutableStateOf<List<BondedDeviceItem>>(emptyList()) }
    var hasBtPermission by remember { mutableStateOf(checkBluetoothPermissions(context)) }
    var selectedTabIndex by remember { mutableIntStateOf(0) }
    var activeListener by remember { mutableStateOf<FfiListenerCalibrationProfile?>(null) }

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

    fun refreshBondedDevices() {
        val adapter = btAdapter
        if (!hasBtPermission || adapter == null) {
            bondedDevices = emptyList()
            return
        }
        val items = runCatching {
            adapter.bondedDevices.orEmpty()
                .map { dev ->
                    BondedDeviceItem(
                        name = dev.name ?: "Unnamed Device",
                        address = dev.address,
                    )
                }
                .sortedByDescending { item ->
                    item.name.contains("space travel", ignoreCase = true) ||
                        item.name.contains("moondrop", ignoreCase = true) ||
                        item.name.contains("golden ages", ignoreCase = true)
                }
        }.getOrDefault(emptyList())
        bondedDevices = items
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions(),
    ) { results ->
        hasBtPermission = results.values.all { it } || checkBluetoothPermissions(context)
        refreshBondedDevices()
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
            refreshBondedDevices()
        }
    }

    // Collect live RFCOMM events and feed them into the verified Rust DeviceSession.
    LaunchedEffect(rfcommTransport) {
        val transport = rfcommTransport ?: return@LaunchedEffect
        transport.events.collect { event ->
            when (event) {
                is TransportEvent.Connecting -> {
                    session.step(FfiSessionInput.TransportConnecting(event.transport))
                    connectionStatus = "Connecting over RFCOMM..."
                }
                is TransportEvent.Connected -> {
                    session.step(FfiSessionInput.TransportConnected(event.transport))
                    connectionStatus = "Connected, querying battery..."
                }
                is TransportEvent.HandshakeReady -> {
                    session.step(FfiSessionInput.HandshakeVerified(event.transport))
                    connectionStatus = "Connected (Space Travel 2 RFCOMM)"
                    runCatching { session.encodeQueryBattery() }
                        .onSuccess { query ->
                            scope.launch(Dispatchers.IO) { transport.send(query) }
                        }
                }
                is TransportEvent.FrameReceived -> {
                    runCatching { session.onFrameReceived(event.payload) }
                        .onFailure { err ->
                            connectionStatus = "Frame decode: ${err.message}"
                        }
                }
                is TransportEvent.Disconnected -> {
                    val status = event.status.coerceIn(0, 255).toUByte()
                    session.step(FfiSessionInput.TransportDisconnected(event.transport, status))
                    connectionStatus = "Disconnected (status=${event.status})"
                }
            }
            sessionState = session.currentState()
        }
    }

    DisposableEffect(rfcommTransport) {
        onDispose {
            scope.launch(Dispatchers.IO) { rfcommTransport?.disconnect() }
        }
    }

    val tabs = AppTab.entries
    val currentTab = tabs[selectedTabIndex]

    Scaffold(
        bottomBar = {
            NavigationBar {
                tabs.forEachIndexed { index, tab ->
                    NavigationBarItem(
                        selected = selectedTabIndex == index,
                        onClick = { selectedTabIndex = index },
                        icon = { Text(tab.label.take(2).uppercase()) },
                        label = { Text(tab.label) },
                    )
                }
            }
        },
    ) { innerPadding ->
        val modifier = Modifier.padding(innerPadding)
        when (currentTab) {
            AppTab.Dashboard -> DashboardScreen(
                session = session,
                sessionState = sessionState,
                connectionStatus = connectionStatus,
                hasBtPermission = hasBtPermission,
                bondedDevices = bondedDevices,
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
                onRefreshDevices = { refreshBondedDevices() },
                onConnectDevice = { address ->
                    val transport = rfcommTransport
                    if (transport == null) {
                        connectionStatus = "Bluetooth adapter unavailable"
                    } else {
                        scope.launch(Dispatchers.IO) { transport.connect(address) }
                    }
                },
                onQueryBattery = {
                    val transport = rfcommTransport ?: return@DashboardScreen
                    runCatching { session.encodeQueryBattery() }
                        .onSuccess { frame ->
                            scope.launch(Dispatchers.IO) {
                                transport.send(frame).onFailure { err ->
                                    connectionStatus = "Send failed: ${err.message}"
                                }
                            }
                        }
                        .onFailure { err -> connectionStatus = "Encode failed: ${err.message}" }
                },
                onSetAnc = { mode: FfiAncMode ->
                    val transport = rfcommTransport ?: return@DashboardScreen
                    runCatching { session.encodeSetAncMode(mode) }
                        .onSuccess { frame ->
                            scope.launch(Dispatchers.IO) {
                                transport.send(frame)
                                    .onSuccess { connectionStatus = "ANC set to ${mode.name}" }
                                    .onFailure { err -> connectionStatus = "Send failed: ${err.message}" }
                            }
                        }
                        .onFailure { err -> connectionStatus = "Fail-closed: ${err.message}" }
                },
                onSetGain = { level: FfiGainLevel ->
                    val transport = rfcommTransport ?: return@DashboardScreen
                    runCatching { session.encodeSetGain(level) }
                        .onSuccess { frame ->
                            scope.launch(Dispatchers.IO) {
                                transport.send(frame)
                                    .onSuccess { connectionStatus = "Gain set to ${level.name}" }
                                    .onFailure { err -> connectionStatus = "Send failed: ${err.message}" }
                            }
                        }
                        .onFailure { err -> connectionStatus = "Fail-closed: ${err.message}" }
                },
                onStateChanged = { sessionState = session.currentState() },
                onOpenCalibration = { selectedTabIndex = AppTab.Calibration.ordinal },
                modifier = modifier,
            )
            AppTab.Eq -> PeqEditorScreen(
                session = session,
                activeListener = activeListener,
                modifier = modifier,
            )
            AppTab.Calibration -> CalibrationQuizScreen(
                session = session,
                activeListener = activeListener,
                onCalibrationSaved = { profile ->
                    activeListener = profile
                    selectedTabIndex = AppTab.Dashboard.ordinal
                },
                onCalibrationCleared = {
                    activeListener = null
                },
                modifier = modifier,
            )
            AppTab.ProtocolLab -> ProtocolLabScreen(
                session = session,
                modifier = modifier,
            )
        }
    }
}

private fun checkBluetoothPermissions(context: android.content.Context): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
    return ContextCompat.checkSelfPermission(
        context,
        Manifest.permission.BLUETOOTH_CONNECT,
    ) == PackageManager.PERMISSION_GRANTED
}
