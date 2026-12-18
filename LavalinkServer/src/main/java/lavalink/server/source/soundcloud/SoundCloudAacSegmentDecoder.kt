package lavalink.server.source.soundcloud

import com.sedmelluq.discord.lavaplayer.container.mpeg.MpegAacTrackConsumer
import com.sedmelluq.discord.lavaplayer.container.mpeg.MpegFileLoader
import com.sedmelluq.discord.lavaplayer.source.soundcloud.SoundCloudHelper
import com.sedmelluq.discord.lavaplayer.source.soundcloud.SoundCloudSegmentDecoder
import com.sedmelluq.discord.lavaplayer.tools.FriendlyException
import com.sedmelluq.discord.lavaplayer.tools.io.HttpClientTools
import com.sedmelluq.discord.lavaplayer.tools.io.HttpInterface
import com.sedmelluq.discord.lavaplayer.tools.io.NonSeekableInputStream
import com.sedmelluq.discord.lavaplayer.tools.io.SeekableInputStream
import com.sedmelluq.discord.lavaplayer.track.playback.AudioProcessingContext
import org.apache.http.client.methods.HttpGet
import org.apache.http.util.EntityUtils
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.SequenceInputStream
import java.util.function.Supplier

/**
 * Decodes SoundCloud HLS AAC streams. The segments are fragmented MP4 (moof + mdat) and need the initialization
 * segment (`#EXT-X-MAP`, ftyp + moov) in front of them to be parsed, which lavaplayer's HLS parser does not keep.
 *
 * For every (re)start of playback the stream handed to the MP4 reader is:
 * `init segment` + `empty free box` + `remaining media segments`.
 * The free box makes the MP4 header parser stop right before the first media segment, so no audio is skipped.
 */
class SoundCloudAacSegmentDecoder(
    private val nextStreamProvider: Supplier<SeekableInputStream>,
    private val lookupUrl: String,
    private val httpInterfaceProvider: () -> HttpInterface
) : SoundCloudSegmentDecoder {

    private var initSegment: ByteArray? = null

    override fun prepareStream(beginning: Boolean) {
        if (initSegment == null) {
            initSegment = loadInitSegment()
        }
    }

    override fun resetStream() {
        // Nothing to do, a new stream is created for every playStream call.
    }

    override fun playStream(context: AudioProcessingContext, startPosition: Long, desiredPosition: Long) {
        val init = initSegment ?: loadInitSegment().also { initSegment = it }

        nextStreamProvider.get().use { segments ->
            val header = SequenceInputStream(ByteArrayInputStream(init), ByteArrayInputStream(EMPTY_FREE_BOX))
            val combined = NonSeekableInputStream(SequenceInputStream(header, segments))

            combined.use {
                val file = MpegFileLoader(combined)
                file.parseHeaders()

                val track = file.trackList.firstOrNull { it.handler == "soun" && it.codecName == "mp4a" }
                    ?: throw FriendlyException(
                        "SoundCloud AAC stream did not contain an AAC audio track.",
                        FriendlyException.Severity.SUSPICIOUS,
                        null
                    )

                val consumer = MpegAacTrackConsumer(context, track)

                try {
                    consumer.initialise()

                    val reader = file.loadReader(consumer)
                        ?: throw FriendlyException(
                            "SoundCloud AAC stream is not a fragmented MP4 stream.",
                            FriendlyException.Severity.SUSPICIOUS,
                            null
                        )

                    // The stream starts at the beginning of a segment, skip decoded audio up to the requested position.
                    consumer.seekPerformed(desiredPosition, startPosition)
                    reader.provideFrames()
                    // No consumer.flush(): flushing the native AAC decoder keeps emitting concealment frames forever.
                } finally {
                    consumer.close()
                }
            }
        }
    }

    override fun close() {
        // Nothing to do.
    }

    private fun loadInitSegment(): ByteArray {
        httpInterfaceProvider().use { httpInterface ->
            val playbackUrl = SoundCloudHelper.loadPlaybackUrl(httpInterface, lookupUrl)
            val lines = HttpClientTools.fetchResponseLines(httpInterface, HttpGet(playbackUrl), "SoundCloud AAC playlist")

            val initUrl = lines.asSequence()
                .filter { it.startsWith("#EXT-X-MAP:") }
                .mapNotNull { MAP_URI_REGEX.find(it)?.groupValues?.get(1) }
                .firstOrNull()
                ?: throw IOException("SoundCloud AAC playlist has no initialization segment (EXT-X-MAP).")

            httpInterface.execute(HttpGet(initUrl)).use { response ->
                HttpClientTools.assertSuccessWithContent(response, "SoundCloud AAC initialization segment")
                return EntityUtils.toByteArray(response.entity)
            }
        }
    }

    companion object {
        private val MAP_URI_REGEX = Regex("URI=\"([^\"]+)\"")

        /** An empty MP4 `free` box (size 8, type "free"). */
        private val EMPTY_FREE_BOX = byteArrayOf(0, 0, 0, 8, 'f'.code.toByte(), 'r'.code.toByte(), 'e'.code.toByte(), 'e'.code.toByte())
    }
}
