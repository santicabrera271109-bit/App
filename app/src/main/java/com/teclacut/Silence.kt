package com.teclacut

import android.content.Context
import android.media.*
import android.net.Uri
import java.nio.ByteOrder
import kotlin.math.sqrt

/** Returns the time ranges (ms) that contain audible sound. */
fun detectSound(context: Context, uri: Uri, threshold: Double = 0.02): List<LongRange> {
    val extractor = MediaExtractor()
    var codec: MediaCodec? = null
    try {
        extractor.setDataSource(context, uri, null)
        val track = (0 until extractor.trackCount).firstOrNull {
            extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)!!.startsWith("audio/")
        } ?: return emptyList()
        val format = extractor.getTrackFormat(track)
        extractor.selectTrack(track)
        val decoder = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
        codec = decoder
        decoder.configure(format, null, null, 0)
        decoder.start()
        val info = MediaCodec.BufferInfo()
        val ranges = mutableListOf<LongRange>()
        var inputDone = false
        while (true) {
            if (!inputDone) {
                val i = decoder.dequeueInputBuffer(10_000)
                if (i >= 0) {
                    val size = extractor.readSampleData(decoder.getInputBuffer(i)!!, 0)
                    if (size < 0) {
                        decoder.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputDone = true
                    } else {
                        decoder.queueInputBuffer(i, 0, size, extractor.sampleTime, 0)
                        extractor.advance()
                    }
                }
            }
            val o = decoder.dequeueOutputBuffer(info, 10_000)
            if (o < 0) continue
            val pcm = decoder.getOutputBuffer(o)!!.order(ByteOrder.nativeOrder()).asShortBuffer()
            val count = pcm.remaining()
            if (count > 0) {
                var sum = 0.0
                while (pcm.hasRemaining()) { val s = pcm.get() / 32768.0; sum += s * s }
                if (sqrt(sum / count) > threshold) {
                    val out = decoder.outputFormat
                    val length = count * 1000L / (out.getInteger(MediaFormat.KEY_SAMPLE_RATE) *
                        out.getInteger(MediaFormat.KEY_CHANNEL_COUNT))
                    val t = info.presentationTimeUs / 1000
                    val start = maxOf(0, t - 150)
                    val end = t + length + 150
                    val last = ranges.lastOrNull()
                    if (last != null && start - last.last < 300) ranges[ranges.lastIndex] = last.first..end
                    else ranges.add(start..end)
                }
            }
            decoder.releaseOutputBuffer(o, false)
            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
        }
        return ranges
    } finally {
        codec?.release()
        extractor.release()
    }
}
