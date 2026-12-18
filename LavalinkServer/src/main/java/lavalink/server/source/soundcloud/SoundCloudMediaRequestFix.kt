package lavalink.server.source.soundcloud

import com.sedmelluq.discord.lavaplayer.source.soundcloud.SoundCloudAudioSourceManager
import org.apache.http.HttpRequestInterceptor
import org.apache.http.client.methods.HttpRequestWrapper
import org.apache.http.client.protocol.HttpClientContext
import java.net.URI

/**
 * lavaplayer's SoundCloud HTTP filter appends `client_id` to every request except `*.sndcdn.com`. SoundCloud now serves
 * playlists and segments from signed CDN URLs (e.g. `playback.media-streaming.soundcloud.cloud`) which reject any extra
 * query parameter with HTTP 403. This interceptor removes `client_id` again for every host outside `soundcloud.com`.
 */
fun SoundCloudAudioSourceManager.stripClientIdFromMediaRequests() {
    configureBuilder { builder ->
        builder.addInterceptorLast(HttpRequestInterceptor { request, context ->
            if (request !is HttpRequestWrapper) return@HttpRequestInterceptor

            val host = request.target?.hostName
                ?: HttpClientContext.adapt(context).targetHost?.hostName
                ?: request.uri.host
                ?: return@HttpRequestInterceptor

            if (!needsClientId(host)) {
                val uri = request.uri
                val rawQuery = uri.rawQuery
                if (rawQuery != null && rawQuery.contains("client_id=")) {
                    // Work on the raw string so the signed parameters are not re-encoded.
                    val query = rawQuery.split('&').filterNot { it.startsWith("client_id=") }.joinToString("&")
                    val text = uri.toString()
                    val base = text.substring(0, text.indexOf('?'))
                    val fragment = uri.rawFragment?.let { "#$it" } ?: ""
                    request.uri = URI(if (query.isEmpty()) base + fragment else "$base?$query$fragment")
                }
            }
        })
    }
}

private fun needsClientId(host: String): Boolean {
    val lower = host.lowercase()
    return lower == "soundcloud.com" || lower.endsWith(".soundcloud.com")
}
