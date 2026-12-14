package com.sujal.livevoicemail.audio

import android.content.Context
import android.media.*
import android.net.Uri
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File

/** Decode only the first audio track, stopping once the greeting is full. */
internal object GreetingDecoder {
    suspend fun fromUri(context: Context, uri: Uri): ByteArray {
        val resolver = context.contentResolver
        resolver.openAssetFileDescriptor(uri, "r")?.use { descriptor ->
            if (descriptor.length in 44..16_000_000) {
                descriptor.createInputStream().buffered().use { stream ->
                    stream.mark(4)
                    if (stream.readNBytes(4).contentEquals("RIFF".toByteArray())) {
                        stream.reset()
                        val bytes = stream.readNBytes(descriptor.length.toInt())
                        runCatching { GreetingPcm.normalize(bytes, GreetingPcm.MAX_BODY_SECONDS) }
                            .getOrNull()?.let { return it }
                    }
                }
            }
        }
        return extract(GreetingPcm.MAX_BODY_SECONDS) { setDataSource(context, uri, null) }
    }

    suspend fun speech(file: File) = extract(45) { setDataSource(file.path) }

    private suspend fun extract(seconds: Int, source: MediaExtractor.() -> Unit): ByteArray {
        val extractor = MediaExtractor()
        try {
            extractor.source()
            val index = (0 until extractor.trackCount).first {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            }
            extractor.selectTrack(index)
            val format = extractor.getTrackFormat(index)
            val codec = MediaCodec.createDecoderByType(requireNotNull(format.getString(MediaFormat.KEY_MIME)))
            try {
                codec.configure(format, null, null, 0)
                codec.start()
                return decode(extractor, codec, seconds)
            } finally {
                codec.release()
            }
        } finally {
            extractor.release()
        }
    }

    private suspend fun decode(extractor: MediaExtractor, codec: MediaCodec, seconds: Int): ByteArray {
        val info = MediaCodec.BufferInfo()
        var pcm: PcmConverter? = null
        var ended = false
        var stalls = 0
        while (pcm?.full != true) {
            currentCoroutineContext().ensureActive()
            val input = if (ended) -1 else codec.dequeueInputBuffer(5_000)
            if (input >= 0) {
                val size = extractor.readSampleData(requireNotNull(codec.getInputBuffer(input)), 0)
                ended = size < 0
                if (ended) codec.queueInputBuffer(input, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                else {
                    codec.queueInputBuffer(input, 0, size, extractor.sampleTime, 0)
                    extractor.advance()
                }
            }
            val output = codec.dequeueOutputBuffer(info, 5_000)
            if (output < 0) {
                check(++stalls < 1000) { "Audio decoder stalled" }
                continue
            }
            stalls = 0
            if (info.size > 0) {
                if (pcm == null) {
                    val format = codec.getOutputFormat(output)
                    val bits = when (format.getInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT)) {
                        AudioFormat.ENCODING_PCM_8BIT -> 8
                        AudioFormat.ENCODING_PCM_16BIT -> 16
                        AudioFormat.ENCODING_PCM_FLOAT -> 32
                        else -> error("Unsupported PCM encoding")
                    }
                    pcm = PcmConverter(format.getInteger(MediaFormat.KEY_SAMPLE_RATE),
                        format.getInteger(MediaFormat.KEY_CHANNEL_COUNT), bits, seconds)
                }
                pcm.append(requireNotNull(codec.getOutputBuffer(output)))
            }
            codec.releaseOutputBuffer(output, false)
            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
        }
        return requireNotNull(pcm).finish()
    }
}
