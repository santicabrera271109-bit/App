package com.teclacut

import android.app.Application
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.*

data class Clip(val uri: Uri, val durationMs: Long, val startMs: Long = 0, val endMs: Long = durationMs, val speed: Float = 1f)

enum class Format(val label: String, val width: Int, val height: Int) {
    VERTICAL("9:16", 720, 1280), WIDE("16:9", 1280, 720), SQUARE("1:1", 720, 720)
}

enum class Look(val label: String) {
    NORMAL("Normal"), BW("B/N"), BRIGHT("Brillo"), CONTRAST("Contraste"), NEGATIVE("Negativo")
}

data class Project(
    val clips: List<Clip> = emptyList(),
    val music: Uri? = null,
    val mute: Boolean = false,
    val look: Look = Look.NORMAL,
    val title: String = "",
    val format: Format = Format.VERTICAL
)

class EditorViewModel(app: Application) : AndroidViewModel(app) {
    var project by mutableStateOf(Project()); private set
    var selected by mutableIntStateOf(0)
    var status by mutableStateOf(""); private set
    var busy by mutableStateOf(false); private set
    private val history = ArrayDeque<Project>()

    private val future = ArrayDeque<Project>()

    fun edit(next: Project) {
        history.addLast(project)
        future.clear()
        show(next)
    }

    private fun show(next: Project) {
        project = next
        selected = selected.coerceIn(0, maxOf(0, next.clips.lastIndex))
    }

    fun undo() { history.removeLastOrNull()?.let { future.addLast(project); show(it) } }
    fun redo() { future.removeLastOrNull()?.let { history.addLast(project); show(it) } }
    fun setTitle(title: String) { project = project.copy(title = title) }
    fun setSpeed(speed: Float) = editClips { this[selected] = this[selected].copy(speed = speed) }
    fun duplicate() = editClips { add(selected + 1, this[selected]) }

    private fun editClips(change: MutableList<Clip>.() -> Unit) =
        edit(project.copy(clips = project.clips.toMutableList().apply(change)))

    fun trim(start: Long, end: Long) {
        if (end - start >= 200) editClips { this[selected] = this[selected].copy(startMs = start, endMs = end) }
    }

    fun remove() = editClips { removeAt(selected) }

    fun move(delta: Int) {
        val target = selected + delta
        if (target !in project.clips.indices) return
        editClips { add(target, removeAt(selected)) }
        selected = target
    }

    fun split(index: Int, positionMs: Long) {
        val clip = project.clips.getOrNull(index) ?: return
        val cut = clip.startMs + positionMs
        if (cut - clip.startMs < 200 || clip.endMs - cut < 200) return
        editClips { this[index] = clip.copy(endMs = cut); add(index + 1, clip.copy(startMs = cut)) }
    }

    fun add(uris: List<Uri>) = work("Importando…") {
        val added = withContext(Dispatchers.IO) {
            uris.mapNotNull { uri ->
                MediaMetadataRetriever().use { r ->
                    r.setDataSource(getApplication<Application>(), uri)
                    r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLong()
                }?.let { Clip(uri, it) }
            }
        }
        editClips { addAll(added) }
        "${added.size} clips añadidos"
    }

    fun removeSilences() = work("Analizando audio…") {
        val result = withContext(Dispatchers.Default) {
            project.clips.flatMap { clip ->
                detectSound(getApplication(), clip.uri).mapNotNull {
                    val start = maxOf(it.first, clip.startMs)
                    val end = minOf(it.last, clip.endMs)
                    if (end - start >= 200) clip.copy(startMs = start, endMs = end) else null
                }.ifEmpty { listOf(clip) }
            }
        }
        edit(project.copy(clips = result))
        "Silencios eliminados"
    }

    fun exportVideo() = work("Exportando…") {
        export(getApplication(), project) { status = "Exportando $it %" }
        "Guardado en Movies/TeclaCut"
    }

    private fun work(label: String, block: suspend () -> String) {
        if (busy) return
        busy = true
        status = label
        viewModelScope.launch {
            status = try { block() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { "Error: ${e.message}" }
            busy = false
        }
    }
}
