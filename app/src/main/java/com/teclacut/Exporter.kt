package com.teclacut

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.text.SpannableString
import android.text.style.*
import android.graphics.Typeface
import androidx.media3.common.audio.ChannelMixingAudioProcessor
import androidx.media3.common.audio.ChannelMixingMatrix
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
    val scale = project.resolution / 720f
    val look = buildList<Effect> {
        if (project.fps30) add(FrameDropEffect.createDefaultFrameDropEffect(30f))
        add(ScaleAndRotateTransformation.Builder()
            .setScale(if (project.flipH) -1f else 1f, if (project.flipV) -1f else 1f)
            .setRotationDegrees(project.rotation.toFloat()).build())
        if (project.zoom > 1f) { val z = 1f / project.zoom; add(Crop(-z, z, -z, z)) }
        add(Presentation.createForWidthAndHeight(
            (project.format.width * scale).toInt(), (project.format.height * scale).toInt(),
            if (project.fill) Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP else Presentation.LAYOUT_SCALE_TO_FIT))
        when (project.look) {
            Look.NORMAL -> Unit
            Look.BW -> add(RgbFilter.createGrayscaleFilter())
            Look.BRIGHT -> add(Brightness(0.15f))
            Look.CONTRAST -> add(Contrast(0.3f))
            Look.NEGATIVE -> add(RgbFilter.createInvertedFilter())
        }
        add(Brightness(project.brightness))
        add(Contrast(project.contrast))
        add(HslAdjustment.Builder().adjustSaturation(project.saturation).adjustHue(project.hue).build())
        val light = 1f + project.exposure
        add(RgbAdjustment.Builder()
            .setRedScale(light * (1f + project.warmth))
            .setGreenScale(light * (1f + project.tint))
            .setBlueScale(light * (1f - project.warmth)).build())
    }
    val video = project.clips.mapIndexed { index, clip ->
        val audio = mutableListOf<AudioProcessor>()
        val visual = mutableListOf<Effect>()
        if (clip.speed != 1f) {
            audio.add(SonicAudioProcessor().apply { setSpeed(clip.speed) })
            visual.add(SpeedChangeEffect(clip.speed))
        }
        if (project.volume != 1f) audio.add(gain(project.volume))
        visual.addAll(look)
        if (project.fade && index == 0) visual.add(RgbMatrix { time, _ ->
            val v = (time / 1_000_000f).coerceIn(0f, 1f)
            floatArrayOf(v, 0f, 0f, 0f, 0f, v, 0f, 0f, 0f, 0f, v, 0f, 0f, 0f, 0f, 1f)
        })
        val text = when {
            !project.autoTitle -> project.title
            index == 0 && project.title.isNotBlank() -> project.title
            else -> "Parte ${index + 1}"
        }
        if (text.isNotBlank()) visual.add(title(text, titleStyles[project.style], scale))
        EditedMediaItem.Builder(clip.toMediaItem()).setRemoveAudio(project.mute)
            .setEffects(Effects(audio, visual)).build()
    }
    val sequences = mutableListOf(EditedMediaItemSequence(video))
    project.music?.let {
        val music = EditedMediaItem.Builder(MediaItem.fromUri(it)).setRemoveVideo(true)
            .setEffects(Effects(listOf(gain(project.musicVolume)), emptyList())).build()
        sequences.add(EditedMediaItemSequence(listOf(music), true))
    }
    val composition = Composition.Builder(sequences).experimentalSetForceAudioTrack(true).build()
    val encoder = DefaultEncoderFactory.Builder(context)
    if (project.highQuality) encoder.setRequestedVideoEncoderSettings(
        VideoEncoderSettings.Builder().setBitrate((10_000_000 * scale * scale).toInt()).build())
    val file = File(context.cacheDir, "export.mp4")
    val done = CompletableDeferred<Unit>()
    val transformer = Transformer.Builder(context)
        .setVideoMimeType(if (project.hevc) MimeTypes.VIDEO_H265 else MimeTypes.VIDEO_H264)
        .setEncoderFactory(encoder.build())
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

private fun gain(v: Float) = ChannelMixingAudioProcessor().apply {
    putChannelMixingMatrix(ChannelMixingMatrix(1, 1, floatArrayOf(v)))
    putChannelMixingMatrix(ChannelMixingMatrix(2, 2, floatArrayOf(v, 0f, 0f, v)))
}

private fun title(value: String, style: TitleStyle, scale: Float): OverlayEffect {
    val text = SpannableString(value)
    fun span(what: Any) = text.setSpan(what, 0, text.length, 0)
    span(ForegroundColorSpan(style.color.toInt()))
    if (style.back != 0L) span(BackgroundColorSpan(style.back.toInt()))
    span(AbsoluteSizeSpan((style.size * scale).toInt()))
    span(TypefaceSpan(style.font))
    if (style.bold) span(StyleSpan(Typeface.BOLD))
    val place = OverlaySettings.Builder().setBackgroundFrameAnchor(0f, style.y).build()
    return OverlayEffect(ImmutableList.of<TextureOverlay>(TextOverlay.createStaticTextOverlay(text, place)))
}
