package com.flyboybyte.voicestudio

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import java.io.File
import java.io.IOException
import java.nio.ByteOrder

private const val TIMEOUT_US = 10_000L
private const val BLOCK_FRAMES = 4096

/** Reading other audio files, and writing the mix. Uses the codecs that come with Android. */
object Codec {
    class Decoded(val channels: List<ShortArray>)

    private class Grow {
        var data = ShortArray(RATE)
        var size = 0
        fun add(v: Short) {
            if (size == data.size) data = data.copyOf(size * 2)
            data[size++] = v
        }
    }

    /** Decodes up to two channels and resamples them to the app's rate. */
    fun decode(context: Context, uri: Uri): Decoded {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(context, uri, null)
            val index = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: throw IOException("No audio in that file")
            val input = extractor.getTrackFormat(index)
            extractor.selectTrack(index)
            var rate = input.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channels = input.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            var float = false
            val decoder = MediaCodec.createDecoderByType(input.getString(MediaFormat.KEY_MIME)!!)
            codec = decoder
            decoder.configure(input, null, null, 0)
            decoder.start()
            val out = listOf(Grow(), Grow())
            val info = MediaCodec.BufferInfo()
            var fed = false
            var idle = 0
            while (true) {
                if (!fed) {
                    val i = decoder.dequeueInputBuffer(TIMEOUT_US)
                    if (i >= 0) {
                        val n = extractor.readSampleData(decoder.getInputBuffer(i)!!, 0)
                        if (n < 0) {
                            decoder.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            fed = true
                        } else {
                            decoder.queueInputBuffer(i, 0, n, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val o = decoder.dequeueOutputBuffer(info, TIMEOUT_US)
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val f = decoder.outputFormat
                    rate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    channels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    float = f.containsKey(MediaFormat.KEY_PCM_ENCODING) && f.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                } else if (o >= 0) {
                    idle = 0
                    val buffer = decoder.getOutputBuffer(o)!!.order(ByteOrder.nativeOrder())
                    buffer.position(info.offset)
                    buffer.limit(info.offset + info.size)
                    val samples = info.size / (if (float) 4 else 2)
                    val floats = if (float) buffer.asFloatBuffer() else null
                    val shorts = if (float) null else buffer.asShortBuffer()
                    for (k in 0 until samples) {
                        val value = if (floats != null) Dsp.toShortSample(floats.get(k)) else shorts!!.get(k)
                        val c = k % channels
                        if (c < 2) out[c].add(value)
                    }
                    decoder.releaseOutputBuffer(o, false)
                    if (out[0].size > rate * 600L) throw IOException("Please use audio shorter than 10 minutes")
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                } else if (fed && ++idle > 500) {
                    break
                }
            }
            val used = out.take(minOf(2, channels))
            if (used[0].size == 0) throw IOException("No audio in that file")
            return Decoded(used.map { Dsp.resample(it.data.copyOf(it.size), rate, RATE) })
        } finally {
            codec?.release()
            extractor.release()
        }
    }

    /** Interleaved 16-bit stereo, handed over block by block. */
    class Source(val frames: Int, val produce: (sink: (ShortArray, Int) -> Unit) -> Unit)

    /** A whole mix, including the reverb tail. */
    fun mix(mixer: Mixer): Source {
        val total = mixer.end + if (mixer.reverb > 0) RATE * 12 / 10 else 0
        return Source(total) { sink ->
            val floats = FloatArray(BLOCK_FRAMES * 2)
            val shorts = ShortArray(BLOCK_FRAMES * 2)
            var done = 0
            while (done < total) {
                val frames = minOf(BLOCK_FRAMES, total - done)
                mixer.render(floats, frames)
                for (i in 0 until frames * 2) shorts[i] = Dsp.toShortSample(floats[i])
                sink(shorts, frames)
                done += frames
            }
        }
    }

    /** One voice on its own, untouched by the mix, the same in both ears. */
    fun voice(take: ShortArray) = Source(take.size) { sink ->
        val block = ShortArray(BLOCK_FRAMES * 2)
        var done = 0
        while (done < take.size) {
            val frames = minOf(BLOCK_FRAMES, take.size - done)
            for (i in 0 until frames) {
                block[i * 2] = take[done + i]
                block[i * 2 + 1] = take[done + i]
            }
            sink(block, frames)
            done += frames
        }
    }

    /** Writes [source] to [file] as "mp3", "m4a" or "wav". */
    fun write(source: Source, format: String, file: File) {
        when (format) {
            "m4a" -> writeM4a(source, file)
            "mp3" -> file.outputStream().buffered().use { out ->
                Mp3(out).use { encoder ->
                    source.produce { block, frames -> encoder.write(block, frames) }
                    encoder.finish()
                }
            }
            else -> file.outputStream().buffered().use { out ->
                out.write(Wav.header(source.frames, 2, RATE))
                source.produce { block, frames -> Wav.writeSamples(out, block, frames * 2) }
            }
        }
    }

    private fun writeM4a(source: Source, file: File) {
        val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, RATE, 2)
        format.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
        format.setInteger(MediaFormat.KEY_BIT_RATE, 192_000)
        format.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, BLOCK_FRAMES * 4)
        val encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        var muxer: MediaMuxer? = null
        try {
            encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            encoder.start()
            val output = MediaMuxer(file.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            muxer = output
            val info = MediaCodec.BufferInfo()
            var track = -1
            var ended = false

            fun drain(untilEnd: Boolean) {
                var idle = 0
                while (!ended) {
                    val o = encoder.dequeueOutputBuffer(info, if (untilEnd) TIMEOUT_US else 0)
                    if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        track = output.addTrack(encoder.outputFormat)
                        output.start()
                    } else if (o >= 0) {
                        val data = encoder.getOutputBuffer(o)!!
                        if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) output.writeSampleData(track, data, info)
                        encoder.releaseOutputBuffer(o, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) ended = true
                    } else if (!untilEnd) {
                        return
                    } else if (++idle > 500) {
                        throw IOException("The encoder stopped responding")
                    }
                }
            }

            var frame = 0L
            fun feed(block: ShortArray?, frames: Int) {
                var sent = 0
                var waits = 0
                while (true) {
                    val i = encoder.dequeueInputBuffer(TIMEOUT_US)
                    if (i < 0) {
                        if (++waits > 500) throw IOException("The encoder stopped responding")
                        drain(false)
                        continue
                    }
                    val buffer = encoder.getInputBuffer(i)!!.order(ByteOrder.nativeOrder())
                    buffer.clear()
                    val n = minOf(frames - sent, buffer.capacity() / 4)
                    if (block != null) buffer.asShortBuffer().put(block, sent * 2, n * 2)
                    val flags = if (block == null) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0
                    encoder.queueInputBuffer(i, 0, n * 4, frame * 1_000_000L / RATE, flags)
                    frame += n
                    sent += n
                    drain(false)
                    if (sent >= frames) return
                }
            }

            source.produce { block, frames -> feed(block, frames) }
            feed(null, 0)
            drain(true)
            output.stop()
        } finally {
            muxer?.release()
            encoder.release()
        }
    }
}
