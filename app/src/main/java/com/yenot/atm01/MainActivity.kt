package com.yenot.atm01

import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.yenot.atm01.core.designsystem.theme.AtmTheme
import com.yenot.atm01.core.domain.control.CommandRequest
import com.yenot.atm01.core.domain.control.ControlCommand
import com.yenot.atm01.core.domain.control.InputOrigin
import com.yenot.atm01.ui.main.MainScreen
import com.yenot.atm01.ui.main.MainScreenViewModel
import java.time.Instant
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val viewModel: MainScreenViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT))
        @Suppress("DEPRECATION")
        val versionName = packageManager.getPackageInfo(packageName, 0).versionName
        setContent {
            AtmTheme {
                val state by viewModel.state.collectAsStateWithLifecycle()
                Scaffold(modifier = Modifier.fillMaxSize()) { innerPadding ->
                    MainScreen(
                        state = state,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(innerPadding),
                        versionName = versionName,
                        onZoom = ::requestRadarZoom
                    )
                }
            }
        }
    }

    private fun requestRadarZoom(steps: Int) {
        val request = CommandRequest(
            command = ControlCommand.Radar.ChangeZoom(steps),
            origin = InputOrigin.TOUCHSCREEN,
            requestedAt = Instant.now()
        )
        lifecycleScope.launch { viewModel.dispatch(request) }
    }
}
