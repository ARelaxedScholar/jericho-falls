package com.jerichofalls.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.jerichofalls.app.ui.CalibrationQuizScreen
import com.jerichofalls.app.ui.DashboardScreen
import com.jerichofalls.app.ui.JerichoTheme
import com.jerichofalls.app.ui.PeqEditorScreen
import com.jerichofalls.app.ui.ProtocolLabScreen
import com.jerichofalls.core.DeviceSession
import com.jerichofalls.core.FfiDeviceProfile
import com.jerichofalls.core.FfiListenerCalibrationProfile

/**
 * Thin Compose host (`SPEC.md` §3.1, §5.1).
 *
 * Adheres to the Lightspeed Principle: zero blocking I/O on startup; each tab
 * lazy-initializes its view state only when opened.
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

@Composable
private fun JerichoAppShell() {
    val session = remember { DeviceSession(FfiDeviceProfile.SPACE_TRAVEL1, 2u) }
    var selectedTabIndex by remember { mutableIntStateOf(0) }
    var activeListener by remember { mutableStateOf<FfiListenerCalibrationProfile?>(null) }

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
                activeListener = activeListener,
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
