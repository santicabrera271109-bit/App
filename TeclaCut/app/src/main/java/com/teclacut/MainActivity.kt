package com.teclacut

import android.media.MediaMetadataRetriever
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.GetContent
import androidx.activity.result.contract.ActivityResultContracts.PickMultipleVisualMedia
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val colors = darkColorScheme(
    primary = Color(0xFF8B7CFF), background = Color(0xFF0E0F14), surface = Color(0xFF171922))

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { MaterialTheme(colors) { Surface(Modifier.fillMaxSize(), color = colors.background) { Editor() } } }
    }
}

@Composable
fun Scroller(content: @Composable RowScope.() -> Unit) = Row(
    Modifier.horizontalScroll(rememberScrollState()),
    horizontalArrangement = Arrangement.spacedBy(8.dp),
    verticalAlignment = Alignment.CenterVertically,
    content = content
)

@Composable
fun Thumbnail(clip: Clip) {
    val context = LocalContext.current
    val image by produceState<ImageBitmap?>(null, clip.uri, clip.startMs) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                MediaMetadataRetriever().use {
                    it.setDataSource(context, clip.uri)
                    it.getScaledFrameAtTime(clip.startMs * 1000,
                        MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 160, 160)?.asImageBitmap()
                }
            }.getOrNull()
        }
    }
    image?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Editor(vm: EditorViewModel = viewModel()) {
    val context = LocalContext.current
    val player = remember { ExoPlayer.Builder(context).build() }
    DisposableEffect(Unit) { onDispose { player.release() } }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { player.pause() }
    val p = vm.project
    val clip = p.clips.getOrNull(vm.selected)
    var tab by remember { mutableIntStateOf(0) }
    LaunchedEffect(p.clips) {
        player.setMediaItems(p.clips.map { it.toMediaItem() })
        player.prepare()
    }
    LaunchedEffect(p.mute, clip?.speed) {
        player.volume = if (p.mute) 0f else 1f
        player.setPlaybackSpeed(clip?.speed ?: 1f)
    }
    val videos = rememberLauncherForActivityResult(PickMultipleVisualMedia()) { if (it.isNotEmpty()) vm.add(it) }
    val music = rememberLauncherForActivityResult(GetContent()) { it?.let { uri -> vm.edit(vm.project.copy(music = uri)) } }
    val pick = { videos.launch(PickVisualMediaRequest(PickVisualMedia.VideoOnly)) }
    val free = !vm.busy

    Column(Modifier.safeDrawingPadding().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Tecla Cut", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
            TextButton(vm::undo, enabled = free) { Text("↶") }
            TextButton(vm::redo, enabled = free) { Text("↷") }
            Button({ player.pause(); vm.exportVideo() }, enabled = free && clip != null) { Text("Exportar") }
        }
        Box(Modifier.fillMaxWidth().weight(1f).background(Color.Black), Alignment.Center) {
            AndroidView({ PlayerView(it).apply { this.player = player } }, Modifier.fillMaxSize())
            if (p.clips.isEmpty()) Button({ pick() }, enabled = free) { Text("Importar videos") }
        }
        if (vm.status.isNotEmpty()) Text(vm.status)
        if (vm.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        Scroller {
            p.clips.forEachIndexed { i, c ->
                val seconds = (c.endMs - c.startMs) / c.speed / 1000f
                Box(Modifier.width((seconds * 12).coerceIn(72f, 220f).dp).height(64.dp)
                    .border(2.dp, if (i == vm.selected) colors.primary else Color.Transparent)
                    .clickable { vm.selected = i; player.seekTo(i, 0) }, Alignment.BottomStart) {
                    Thumbnail(c)
                    Text("%.1f s".format(seconds), Modifier.background(Color(0xAA000000)).padding(3.dp), color = Color.White)
                }
            }
            FilledTonalButton({ pick() }, enabled = free) { Text("＋") }
        }
        TabRow(tab) {
            listOf("Editar", "Audio", "Estilo").forEachIndexed { i, name ->
                Tab(tab == i, { tab = i }, text = { Text(name) })
            }
        }
        Column(Modifier.height(150.dp)) {
            if (free) when (tab) {
                0 -> if (clip != null) {
                    var range by remember(clip) { mutableStateOf(clip.startMs.toFloat()..clip.endMs.toFloat()) }
                    RangeSlider(range, { range = it }, valueRange = 0f..clip.durationMs.toFloat(),
                        onValueChangeFinished = { vm.trim(range.start.toLong(), range.endInclusive.toLong()) })
                    Scroller {
                        OutlinedButton({ vm.split(player.currentMediaItemIndex, player.currentPosition) }) { Text("Dividir") }
                        OutlinedButton({ vm.duplicate() }) { Text("Duplicar") }
                        OutlinedButton({ vm.move(-1) }) { Text("◀ Mover") }
                        OutlinedButton({ vm.move(1) }) { Text("Mover ▶") }
                        OutlinedButton({ vm.remove() }) { Text("Eliminar") }
                    }
                    Scroller {
                        listOf(0.5f, 1f, 1.5f, 2f).forEach { s ->
                            FilterChip(clip.speed == s, { vm.setSpeed(s) }, { Text("${s}x") })
                        }
                    }
                }
                1 -> Scroller {
                    Button({ vm.removeSilences() }, enabled = clip != null) { Text("Quitar silencios") }
                    FilterChip(p.music != null, {
                        if (p.music == null) music.launch("audio/*") else vm.edit(p.copy(music = null))
                    }, { Text("Música") })
                    FilterChip(p.mute, { vm.edit(p.copy(mute = !p.mute)) }, { Text("Silenciar video") })
                }
                else -> {
                    Scroller {
                        Look.entries.forEach { l -> FilterChip(p.look == l, { vm.edit(p.copy(look = l)) }, { Text(l.label) }) }
                    }
                    Scroller {
                        Format.entries.forEach { f -> FilterChip(p.format == f, { vm.edit(p.copy(format = f)) }, { Text(f.label) }) }
                    }
                    OutlinedTextField(p.title, vm::setTitle, Modifier.fillMaxWidth(), singleLine = true,
                        placeholder = { Text("Título sobre el video") })
                }
            }
        }
    }
}
