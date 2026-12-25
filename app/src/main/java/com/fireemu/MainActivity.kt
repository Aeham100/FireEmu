package com.fireemu

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.ViewModelProvider
import com.fireemu.data.FireEmuViewModel
import com.fireemu.ui.FireEmuRoot
import com.fireemu.ui.theme.FireEmuTheme

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        val viewModel: FireEmuViewModel =
            ViewModelProvider(this)[FireEmuViewModel::class.java]

        setContent {
            val settings by viewModel.settings.collectAsState()
            FireEmuTheme(themeMode = settings.themeMode) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    FireEmuRoot(viewModel = viewModel)
                }
            }
        }
    }
}
