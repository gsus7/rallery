package com.winegrower.rallery.ui.screens

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.winegrower.rallery.core.MediaItem
import com.winegrower.rallery.docs.DocumentReader
import com.winegrower.rallery.ui.AppViewModel
import com.winegrower.rallery.ui.MediaActions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

@Composable
fun DocumentScreen(vm: AppViewModel, item: MediaItem) {
    val context = LocalContext.current
    val file = remember(item.path) { File(item.path) }
    val isPdf = item.name.endsWith(".pdf", true)
    var pages by remember { mutableIntStateOf(0) }
    var text by remember { mutableStateOf("Загрузка…") }
    var menu by remember { mutableStateOf(false) }
    LaunchedEffect(item.path) {
        withContext(Dispatchers.IO) {
            if (isPdf) pages = runCatching { DocumentReader.pdfPageCount(file) }.getOrDefault(0)
            else text = DocumentReader.readText(file)
        }
    }
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        androidx.compose.foundation.layout.Row(Modifier.fillMaxWidth().padding(4.dp)) {
            TextButton(onClick = { vm.back() }) { Text("Назад") }
            Text(item.name, modifier = Modifier.weight(1f).padding(top = 12.dp), maxLines = 1)
            IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, null) }
            DropdownMenu(menu, { menu = false }) {
                DropdownMenuItem({ Text("Поделиться") }, { menu = false; MediaActions.share(context, listOf(item)) })
                DropdownMenuItem({ Text("Открыть через…") }, { menu = false; MediaActions.openWith(context, item) })
                DropdownMenuItem({ Text("В корзину") }, { menu = false; vm.trash(listOf(item.id)); vm.back() })
                if (!isPdf) DropdownMenuItem({ Text("Печать") }, { menu = false; MediaActions.printText(context, item.name, text) })
            }
        }
        if (isPdf) {
            LazyColumn(Modifier.fillMaxSize()) {
                items(pages) { index ->
                    var bmp by remember(index) { mutableStateOf<Bitmap?>(null) }
                    LaunchedEffect(index, pages) {
                        bmp = withContext(Dispatchers.IO) { DocumentReader.renderPdfPage(file, index, 1080) }
                    }
                    bmp?.let { Image(it.asImageBitmap(), "стр. ${index + 1}", Modifier.fillMaxWidth().padding(8.dp)) }
                }
            }
        } else {
            Text(text, Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp))
        }
    }
}
