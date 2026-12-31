package com.winegrower.rallery.ui.screens

import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.winegrower.rallery.core.MediaItem
import com.winegrower.rallery.core.MediaRepository
import com.winegrower.rallery.core.resolveExternal
import com.winegrower.rallery.ui.MediaActions
import com.winegrower.rallery.ui.ZoomableImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun ExternalViewScreen(uri: Uri?, type: String?, onClose: () -> Unit) {
    val context = LocalContext.current
    val loaded by produceState<Result<MediaItem>?>(null, uri, type) {
        value = withContext(Dispatchers.IO) {
            runCatching { resolveExternal(context, requireNotNull(uri), type) }
        }
    }
    val result = loaded
    val item = result?.getOrNull()
    if (item?.kind == "document") {
        DocumentScreen(item, remember { MediaRepository(context.applicationContext) }, onBack = onClose)
        return
    }
    var chrome by remember { mutableStateOf(true) }
    Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
        when {
            result == null -> CircularProgressIndicator()
            item == null -> Text("Не удалось открыть файл", color = Color.White)
            item.kind == "image" -> ZoomableImage(item, active = true) { chrome = !chrome }
            else -> VideoPane(item.path.ifEmpty { item.uri })
        }
        if (chrome) {
            Row(
                Modifier.align(Alignment.TopCenter).fillMaxWidth().background(Color(0x88000000)).statusBarsPadding().padding(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = onClose) { Text("Назад", color = Color.White) }
                Text(item?.name.orEmpty(), color = Color.White, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (item != null) {
                    IconButton(onClick = { MediaActions.share(context, listOf(item)) }) {
                        Icon(Icons.Filled.Share, "Поделиться", tint = Color.White)
                    }
                }
            }
        }
    }
}
