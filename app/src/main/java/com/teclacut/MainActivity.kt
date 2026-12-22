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

@Composable
fun Chip(text: String, on: Boolean, click: () -> Unit) = FilterChip(on, click, { Text(text) })

@Composable
fun Adjust(label: String, value: Float, range: ClosedFloatingPointRange<Float>, done: (Float) -> Unit) {
    var current by remember(value) { mutableFloatStateOf(value) }
    Text("$label  ${"%.2f".format(current)}")
    Slider(current, { current = it }, valueRange = range, onValueChangeFinished = { done(current) })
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
    val free = !vm.busy
    var tab by remember { mutableIntStateOf(0) }
    LaunchedEffect(p.clips) { player.setMediaItems(p.clips.map { it.toMediaItem() }); player.prepare() }
    LaunchedEffect(p.mute, p.volume, clip?.speed) {
        player.volume = if (p.mute) 0f else p.volume.coerceAtMost(1f)
        player.setPlaybackSpeed(clip?.speed ?: 1f)
    }
    val videos = rememberLauncherForActivityResult(PickMultipleVisualMedia()) { if (it.isNotEmpty()) vm.add(it) }
    val music = rememberLauncherForActivityResult(GetContent()) { it?.let { u -> vm.edit(vm.project.copy(music = u)) } }
    val pick = { videos.launch(PickVisualMediaRequest(PickVisualMedia.VideoOnly)) }
    val tabs = listOf("✂" to "Clip", "🎨" to "Color", "T" to "Títulos", "♫" to "Audio", "⚙" to "Calidad")

    val stage: @Composable (Modifier) -> Unit = { modifier ->
        Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.fillMaxWidth().weight(1f).background(Color.Black), Alignment.Center) {
                AndroidView({ PlayerView(it).apply { this.player = player } }, Modifier.fillMaxSize())
                if (p.clips.isEmpty()) Button({ pick() }, enabled = free) { Text("Importar videos") }
            }
            if (vm.status.isNotEmpty()) Text(vm.status)
            if (vm.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            Scroller {
                p.clips.forEachIndexed { i, c ->
                    Box(Modifier.size(96.dp, 60.dp)
                        .border(2.dp, if (i == vm.selected) colors.primary else Color.Transparent)
                        .clickable { vm.selected = i; player.seekTo(i, 0) }) { Thumbnail(c) }
                }
                FilledTonalButton({ pick() }, enabled = free) { Text("＋") }
            }
        }
    }
    val tools: @Composable (Modifier) -> Unit = { modifier ->
        Column(modifier.verticalScroll(rememberScrollState())) {
            if (free) when (tab) {
                0 -> {
                    if (clip != null) {
                        var range by remember(clip) { mutableStateOf(clip.startMs.toFloat()..clip.endMs.toFloat()) }
                        RangeSlider(range, { range = it }, valueRange = 0f..clip.durationMs.toFloat(),
                            onValueChangeFinished = { vm.trim(range.start.toLong(), range.endInclusive.toLong()) })
                        Scroller {
                            Chip("Dividir", false) { vm.split(player.currentMediaItemIndex, player.currentPosition) }
                            Chip("Duplicar", false) { vm.duplicate() }
                            Chip("◀", false) { vm.move(-1) }
                            Chip("▶", false) { vm.move(1) }
                            Chip("Eliminar", false) { vm.remove() }
                        }
                        Scroller { listOf(0.25f, 0.5f, 1f, 1.5f, 2f, 4f).forEach { Chip("${it}x", clip.speed == it) { vm.setSpeed(it) } } }
                    }
                    Scroller { Format.entries.forEach { Chip(it.label, p.format == it) { vm.edit(p.copy(format = it)) } } }
                    Scroller {
                        Chip("Rotar 90°", p.rotation != 0) { vm.edit(p.copy(rotation = (p.rotation + 90) % 360)) }
                        Chip("Espejo", p.flipH) { vm.edit(p.copy(flipH = !p.flipH)) }
                        Chip("Voltear", p.flipV) { vm.edit(p.copy(flipV = !p.flipV)) }
                        Chip("Rellenar", p.fill) { vm.edit(p.copy(fill = !p.fill)) }
                        Chip("Fundido inicial", p.fade) { vm.edit(p.copy(fade = !p.fade)) }
                    }
                    Adjust("Zoom", p.zoom, 1f..3f) { vm.edit(p.copy(zoom = it)) }
                }
                1 -> {
                    Scroller {
                        Chip("✨ Mejora automática", false) { vm.edit(p.copy(contrast = 0.12f, saturation = 15f, exposure = 0.05f)) }
                        Chip("Restablecer", false) { vm.edit(p.copy(brightness = 0f, contrast = 0f, saturation = 0f,
                            hue = 0f, warmth = 0f, tint = 0f, exposure = 0f, look = Look.NORMAL)) }
                    }
                    Scroller { Look.entries.forEach { Chip(it.label, p.look == it) { vm.edit(p.copy(look = it)) } } }
                    Adjust("Brillo", p.brightness, -0.5f..0.5f) { vm.edit(p.copy(brightness = it)) }
                    Adjust("Contraste", p.contrast, -0.5f..0.5f) { vm.edit(p.copy(contrast = it)) }
                    Adjust("Saturación", p.saturation, -100f..100f) { vm.edit(p.copy(saturation = it)) }
                    Adjust("Tono", p.hue, -180f..180f) { vm.edit(p.copy(hue = it)) }
                    Adjust("Temperatura", p.warmth, -0.3f..0.3f) { vm.edit(p.copy(warmth = it)) }
                    Adjust("Tinte", p.tint, -0.3f..0.3f) { vm.edit(p.copy(tint = it)) }
                    Adjust("Exposición", p.exposure, -0.5f..0.5f) { vm.edit(p.copy(exposure = it)) }
                }
                2 -> {
                    OutlinedTextField(p.title, vm::setTitle, Modifier.fillMaxWidth(), singleLine = true,
                        placeholder = { Text("Escribe tu título") })
                    Chip("Títulos automáticos por clip", p.autoTitle) { vm.edit(p.copy(autoTitle = !p.autoTitle)) }
                    titleStyles.forEachIndexed { i, style ->
                        Box(Modifier.fillMaxWidth().padding(vertical = 3.dp).background(Color(0xFF333644))
                            .border(2.dp, if (p.style == i) colors.primary else Color.Transparent)
                            .clickable { vm.edit(p.copy(style = i)) }.padding(10.dp), Alignment.Center) {
                            Text(style.name, Modifier.background(Color(style.back.toInt())), color = Color(style.color.toInt()))
                        }
                    }
                }
                3 -> {
                    Scroller {
                        Chip("Quitar silencios", false) { vm.removeSilences() }
                        Chip("Música", p.music != null) {
                            if (p.music == null) music.launch("audio/*") else vm.edit(p.copy(music = null))
                        }
                        Chip("Silenciar video", p.mute) { vm.edit(p.copy(mute = !p.mute)) }
                    }
                    Adjust("Volumen del video", p.volume, 0f..2f) { vm.edit(p.copy(volume = it)) }
                    Adjust("Volumen de la música", p.musicVolume, 0f..1f) { vm.edit(p.copy(musicVolume = it)) }
                }
                else -> {
                    Scroller { listOf(720, 1080, 2160).forEach { Chip("${it}p", p.resolution == it) { vm.edit(p.copy(resolution = it)) } } }
                    Chip("Alta tasa de bits", p.highQuality) { vm.edit(p.copy(highQuality = !p.highQuality)) }
                    Chip("H.265 (archivo más ligero)", p.hevc) { vm.edit(p.copy(hevc = !p.hevc)) }
                    Chip("Limitar a 30 fps", p.fps30) { vm.edit(p.copy(fps30 = !p.fps30)) }
                }
            }
        }
    }
    val header: @Composable () -> Unit = {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Tecla Cut", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
            TextButton(vm::undo, enabled = free) { Text("↶") }
            TextButton(vm::redo, enabled = free) { Text("↷") }
            Button({ player.pause(); vm.exportVideo() }, enabled = free && clip != null) { Text("Exportar") }
        }
    }
    BoxWithConstraints(Modifier.safeDrawingPadding().padding(8.dp)) {
        if (maxWidth >= 600.dp) Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            NavigationRail {
                tabs.forEachIndexed { i, (icon, name) -> NavigationRailItem(tab == i, { tab = i }, { Text(icon) }, label = { Text(name) }) }
            }
            Column(Modifier.weight(1f)) { header(); stage(Modifier.weight(1f)) }
            tools(Modifier.width(300.dp).fillMaxHeight())
        } else Column {
            header()
            stage(Modifier.weight(1f))
            tools(Modifier.height(210.dp).fillMaxWidth())
            NavigationBar {
                tabs.forEachIndexed { i, (icon, name) -> NavigationBarItem(tab == i, { tab = i }, { Text(icon) }, label = { Text(name) }) }
            }
        }
    }
}
