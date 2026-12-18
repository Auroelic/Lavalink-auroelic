package lavalink.server.source.soundcloud

import com.sedmelluq.discord.lavaplayer.source.soundcloud.DefaultSoundCloudFormatHandler
import com.sedmelluq.discord.lavaplayer.source.soundcloud.SoundCloudFormatHandler
import com.sedmelluq.discord.lavaplayer.source.soundcloud.SoundCloudM3uInfo
import com.sedmelluq.discord.lavaplayer.source.soundcloud.SoundCloudTrackFormat
import com.sedmelluq.discord.lavaplayer.tools.io.HttpInterface

/**
 * SoundCloud format handler that adds support for HLS AAC streams (fragmented MP4).
 *
 * SoundCloud stopped serving the Opus and MP3 transcodings that lavaplayer's [DefaultSoundCloudFormatHandler]
 * understands. Most tracks now only offer `hls` + `audio/mp4; codecs="mp4a.40.2"`, which made every track fail with
 * "Did not detect any supported formats". The legacy formats are still preferred when they are available, AAC is used
 * as the fallback.
 *
 * @param httpInterfaceProvider Provides an HTTP interface of the SoundCloud source manager (with client_id handling).
 *                              Used by the AAC decoder to fetch the HLS initialization segment.
 */
class SoundCloudAacFormatHandler(
    private val httpInterfaceProvider: () -> HttpInterface
) : SoundCloudFormatHandler {

    private val delegate = DefaultSoundCloudFormatHandler()

    override fun chooseBestFormat(formats: List<SoundCloudTrackFormat>): SoundCloudTrackFormat {
        val legacy = try {
            delegate.chooseBestFormat(formats)
        } catch (e: RuntimeException) {
            null
        }

        return legacy
            ?: formats.firstOrNull { isHlsAac(it) }
            ?: throw RuntimeException("Did not detect any supported formats")
    }

    override fun buildFormatIdentifier(format: SoundCloudTrackFormat): String {
        if (isHlsAac(format)) {
            return AAC_PREFIX + format.lookupUrl
        }

        return delegate.buildFormatIdentifier(format)
    }

    override fun getM3uInfo(identifier: String): SoundCloudM3uInfo? {
        if (identifier.startsWith(AAC_PREFIX)) {
            val lookupUrl = identifier.substring(AAC_PREFIX.length)

            return SoundCloudM3uInfo(lookupUrl) { nextStreamProvider ->
                SoundCloudAacSegmentDecoder(nextStreamProvider, lookupUrl, httpInterfaceProvider)
            }
        }

        return delegate.getM3uInfo(identifier)
    }

    override fun getMp3LookupUrl(identifier: String): String? = delegate.getMp3LookupUrl(identifier)

    companion object {
        const val AAC_PREFIX = "A:"

        fun isHlsAac(format: SoundCloudTrackFormat): Boolean =
            format.protocol == "hls" && format.mimeType.startsWith("audio/mp4")
    }
}
