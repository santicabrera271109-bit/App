package com.teclacut

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.graphics.Color
import android.text.SpannableString
import android.text.style.AbsoluteSizeSpan
import android.text.style.ForegroundColorSpan
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.SonicAudioProcessor
import androidx.media3.effect.*
import com.google.common.collect.ImmutableList
import android.provider.MediaStore
import androidx.media3.common.*
import androidx.media3.transformer.*
import kotlinx.coroutines.*
import java.io.File

fun Clip.toMediaItem(): MediaItem = MediaItem.Builder().setUri(uri)
    .setClippingConfiguration(
        MediaItem.ClippingConfiguration.Builder()
            .setStartPositionMs(startMs).setEndPositionMs(endMs).build()
    ).build()

suspend fun export(context: Context, project: Project, onProgress: (Int) -> Unit) {
    val common = buildList<Effect> {
        add(Presentation.createForWidthAndHeight(
            project.format.width, project.format.height, Presentation.LAYOUT_SCALE_TO_FIT))
        when (project.look) {
            Look.NORMAL -> Unit
            Look.BW -> add(RgbFilter.createGrayscaleFilter())
            Look.BRIGHT -> add(Brightness(0.15f))
            Look.CONTRAST -> add(Contrast(0.3f))
            Look.NEGATIVE -> add(RgbFilter.createInvertedFilter())
        }
        if (project.title.isNotBlank()) {
            val text = SpannableString(project.title)
            text.setSpan(ForegroundColorSpan(Color.WHITE), 0, text.length, 0)
            text.setSpan(AbsoluteSizeSpan(64), 0, text.length, 0)
            add(OverlayEffect(ImmutableList.of<TextureOverlay>(TextOverlay.createStaticTextOverlay(text))))
        }
    }
    val video = project.clips.map { clip ->
        val audio = mutableListOf<AudioProcessor>()
        val visual = mutableListOf<Effect>()
        if (clip.speed != 1f) {
            audio.add(SonicAudioProcessor().apply { setSpeed(clip.speed) })
            visual.add(SpeedChangeEffect(clip.speed))
        }
        visual.addAll(common)
        EditedMediaItem.Builder(clip.toMediaItem()).setRemoveAudio(project.mute)
            .setEffects(Effects(audio, visual)).build()
    }
    val sequences = mutableListOf(EditedMediaItemSequence(video))
    project.music?.let {
        val music = EditedMediaItem.Builder(MediaItem.fromUri(it)).setRemoveVideo(true).build()
        sequences.add(EditedMediaItemSequence(listOf(music), true))
    }
    val composition = Composition.Builder(sequences).experimentalSetForceAudioTrack(true).build()
    val file = File(context.cacheDir, "export.mp4")
    val done = CompletableDeferred<Unit>()
    val transformer = Transformer.Builder(context)
        .setVideoMimeType(MimeTypes.VIDEO_H264)
        .setAudioMimeType(MimeTypes.AUDIO_AAC)
        .addListener(object : Transformer.Listener {
            override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                done.complete(Unit)
            }
            override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                done.completeExceptionally(exportException)
            }
        }).build()
    transformer.start(composition, file.absolutePath)
    try {
        val holder = ProgressHolder()
        while (!done.isCompleted) {
            if (transformer.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) onProgress(holder.progress)
            delay(300)
        }
        done.await()
        withContext(Dispatchers.IO) { saveToGallery(context, file) }
    } finally {
        if (!done.isCompleted) transformer.cancel()
        file.delete()
    }
}

private fun saveToGallery(context: Context, file: File): Uri {
    val values = ContentValues().apply {
        put(MediaStore.Video.Media.DISPLAY_NAME, "TeclaCut_${System.currentTimeMillis()}.mp4")
        put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
        put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/TeclaCut")
    }
    val resolver = context.contentResolver
    val uri = checkNotNull(resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values))
    resolver.openOutputStream(uri)!!.use { out -> file.inputStream().use { it.copyTo(out) } }
    return uri
}
