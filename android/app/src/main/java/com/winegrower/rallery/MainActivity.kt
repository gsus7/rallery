package com.winegrower.rallery

import android.graphics.Color
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import com.winegrower.rallery.notice.StoryNotices
import com.winegrower.rallery.ui.AppRoot
import com.winegrower.rallery.ui.AppViewModel
import com.winegrower.rallery.ui.theme.RalleryTheme

class MainActivity : ComponentActivity() {
    private val vm: AppViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        setContent {
            RalleryTheme {
                Surface(color = MaterialTheme.colorScheme.background) { AppRoot(vm) }
            }
        }
        // Not again after a turn of the phone or from the list of recent apps.
        if (savedInstanceState == null && intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0) openStory(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        openStory(intent)
    }

    private fun openStory(intent: Intent) {
        intent.getStringExtra(StoryNotices.EXTRA_STORY)?.let(vm::openNotifiedStory)
    }
}
