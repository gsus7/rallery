package com.winegrower.rallery

import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import com.winegrower.rallery.ui.screens.ExternalViewScreen
import com.winegrower.rallery.ui.theme.RalleryTheme

/**
 * Shows one file handed over by another app. It lives in the caller's task, so Back returns there,
 * and it relies only on the access granted with the file, not on the library.
 */
class ExternalViewActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        setContent {
            RalleryTheme {
                Surface(color = MaterialTheme.colorScheme.background) {
                    ExternalViewScreen(intent.data, intent.type, onClose = ::finish)
                }
            }
        }
    }
}
