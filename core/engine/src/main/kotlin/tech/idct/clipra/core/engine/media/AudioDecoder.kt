package tech.idct.clipra.core.engine.media

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import tech.idct.clipra.core.engine.render.EditLists
import tech.idct.clipra.core.engine.render.MediaSources
import tech.idct.clipra.core.engine.render.selectTimed
import tech.idct.clipra.core.engine.render.soundTrack
import java.nio.ByteOrder

/**
 * Decodes a file's sound track to 16-bit PCM, chunk by chunk: for waveforms (#36) and loudness
 * (#37). Nothing leaves the device.
 */
object AudioDecoder {
    /** The decoded sound's shape. */
    data class Format(val sampleRate: Int, val channels: Int)

    /**
     * Calls [onSamples] with interleaved samples (only the first `count` are valid, the first of
     * them at `timeUs`) from [startUs] to [endUs] of [source]; returns the format, or null when
     * the file has no sound. Nothing comes from before the sound's edit, where the file has
     * silence, even if it has samples with times there.
     */
    fun decode(
        context: Context,
        source: String,
        startUs: Long = 0,
        endUs: Long = Long.MAX_VALUE,
        onSamples: (samples: ShortArray, count: Int, format: Format, timeUs: Long) -> Unit,
    ): Format? {
        val extractor = MediaSources.open(context, source)
        try {
            val track = extractor.soundTrack() ?: return null
            // The decoder is fed the extractor's times; everyone else gets the file's (#437).
            val offset = extractor.selectTimed(context, source, track)
            val trackFormat = extractor.getTrackFormat(track)
            // Android puts what the edit lists cut off here (#441), and the decoder would take that
            // much from whatever it is fed first and last, also after a seek. The times decide what
            // is heard already: what lies before the cut is below 0 for a sound that starts with
            // its media and before [fromUs] for a late one, and what lies after the end is past
            // [endUs]. The last waveform slice passes none, but ignores what is past the media's
            // length.
            trackFormat.setInteger(MediaFormat.KEY_ENCODER_DELAY, 0)
            trackFormat.setInteger(MediaFormat.KEY_ENCODER_PADDING, 0)
            // What was cut off a late sound has times too, in the silence ahead of it (#448). Two
            // roundings of one time to microseconds can differ by one.
            val fromUs = maxOf(startUs, (EditLists.of(context, source)?.soundFromUs ?: 0) - 1)
            if (startUs > 0) {
                extractor.seekTo(offset.toExtractor(startUs), MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            }
            val codec = MediaCodec.createDecoderByType(
                trackFormat.getString(MediaFormat.KEY_MIME)!!,
            )
            var format = Format(
                trackFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE),
                trackFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT),
            )
            try {
                codec.configure(trackFormat, null, null, 0)
                codec.start()
                val info = MediaCodec.BufferInfo()
                var buffer = ShortArray(0)
                var inputDone = false
                var ended = false
                while (!ended) {
                    // Keep the codec full: every free input buffer gets a sample...
                    var fed = false
                    while (!inputDone) {
                        val index = codec.dequeueInputBuffer(0)
                        if (index < 0) break
                        fed = true
                        val input = codec.getInputBuffer(index)!!
                        val size = extractor.readSampleData(input, 0)
                        val time = extractor.sampleTime
                        if (size < 0 || offset.toFile(time) > endUs) {
                            val end = MediaCodec.BUFFER_FLAG_END_OF_STREAM
                            codec.queueInputBuffer(index, 0, 0, 0, end)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(index, 0, size, time, 0)
                            extractor.advance()
                        }
                    }
                    // ...and every ready output is taken; wait only when there was nothing to do.
                    var timeout = if (fed) 0L else TIMEOUT_US
                    while (true) {
                        val index = codec.dequeueOutputBuffer(info, timeout)
                        if (index == MediaCodec.INFO_TRY_AGAIN_LATER) break
                        timeout = 0
                        if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                            val output = codec.outputFormat
                            format = Format(
                                output.getInteger(MediaFormat.KEY_SAMPLE_RATE),
                                output.getInteger(MediaFormat.KEY_CHANNEL_COUNT),
                            )
                        } else if (index >= 0) {
                            val timeUs = offset.toFile(info.presentationTimeUs)
                            if (info.size > 0 && timeUs in fromUs..endUs) {
                                val output = codec.getOutputBuffer(index)!!
                                output.position(info.offset)
                                output.limit(info.offset + info.size)
                                val shorts = output.order(ByteOrder.nativeOrder()).asShortBuffer()
                                val count = shorts.remaining()
                                if (buffer.size < count) buffer = ShortArray(count)
                                shorts.get(buffer, 0, count)
                                onSamples(buffer, count, format, timeUs)
                            }
                            codec.releaseOutputBuffer(index, false)
                            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                                ended = true
                                break
                            }
                        }
                    }
                }
            } finally {
                codec.release()
            }
            return format
        } finally {
            extractor.release()
        }
    }

    private const val TIMEOUT_US = 5_000L
}
