package com.tripreel.app.ui.booking

import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.tripreel.core.data.repo.Booking
import com.tripreel.core.data.repo.BookingKind
import com.tripreel.core.domain.checkup.RoadbookNumbers.clock
import com.tripreel.core.media.MediaBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 一张订单：到店到站直接给工作人员看。[day] 非空时住宿会标出今天是入住还是退房。 */
@Composable
fun BookingCard(b: Booking, day: String? = null, onClick: (() -> Unit)? = null) {
    var viewing by remember { mutableStateOf<String?>(null) }
    Card(Modifier.fillMaxWidth().let { m -> onClick?.let { m.clickable(onClick = it) } ?: m }) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            val status = if (b.kind != BookingKind.Hotel || day == null) null else when (day) {
                b.date -> "今天入住"
                b.endDate -> "今天退房"
                else -> "住宿中"
            }
            Text(listOfNotNull(b.kind.label, status).joinToString(" · "), style = MaterialTheme.typography.labelMedium)
            Text(b.title, style = MaterialTheme.typography.titleMedium)
            val time = listOf(if (day == null) listOf(b.date, b.endDate).filter { it.isNotEmpty() }.joinToString(" 至 ") else "", b.startMinutes?.let(::clock).orEmpty())
                .filter { it.isNotEmpty() }.joinToString(" ")
            if (time.isNotEmpty()) Text(time, style = MaterialTheme.typography.bodyMedium)
            if (b.code.isNotEmpty()) SelectionContainer { Text(b.code, style = MaterialTheme.typography.headlineSmall) }
            if (b.note.isNotEmpty()) Text(b.note, style = MaterialTheme.typography.bodyMedium)
            BookingImages(b.images, onOpen = { viewing = it })
        }
    }
    viewing?.let { BookingViewer(it, onDismiss = { viewing = null }) }
}

@Composable
fun BookingImages(names: List<String>, onOpen: (String) -> Unit) {
    if (names.isEmpty()) return
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        names.forEach { n ->
            Box(Modifier.size(84.dp).background(MaterialTheme.colorScheme.surfaceVariant).clickable { onOpen(n) }, Alignment.Center) {
                bookingBitmap(n, 256).first?.let { Image(it, "订单截图，点开看大图", Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
            }
        }
    }
}

/** 图片 to 是否读完；读完还是 null = 文件不在了。 */
@Composable
private fun bookingBitmap(name: String, maxEdge: Int): Pair<ImageBitmap?, Boolean> {
    val context = LocalContext.current
    val state by produceState<Pair<ImageBitmap?, Boolean>>(null to false, name, maxEdge) {
        val bmp = withContext(Dispatchers.IO) { MediaBitmap.decodeScaled(context, Uri.fromFile(BookingFiles.file(context, name)), maxEdge) }
        value = bmp?.asImageBitmap() to true
    }
    return state
}

/** 全屏看图，双指放大（二维码要够清楚，按大尺寸解码）。 */
@Composable
fun BookingViewer(name: String, onDismiss: () -> Unit) {
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    val (bmp, loaded) = bookingBitmap(name, 4096)
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(
            Modifier.fillMaxSize().background(Color.Black).pointerInput(Unit) {
                detectTransformGestures { _, pan, zoom, _ ->
                    scale = (scale * zoom).coerceIn(1f, 8f)
                    offset = if (scale == 1f) Offset.Zero else offset + pan
                }
            },
            Alignment.Center,
        ) {
            if (bmp != null) {
                Image(
                    bmp, "订单截图",
                    Modifier.fillMaxSize().graphicsLayer { scaleX = scale; scaleY = scale; translationX = offset.x; translationY = offset.y },
                    contentScale = ContentScale.Fit,
                )
            } else if (loaded) {
                Text("图片打不开了", color = Color.White)
            }
            TextButton(onClick = onDismiss, modifier = Modifier.align(Alignment.TopEnd).padding(24.dp)) { Text("关闭", color = Color.White) }
        }
    }
}
