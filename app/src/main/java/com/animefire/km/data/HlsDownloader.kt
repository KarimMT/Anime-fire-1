package com.animefire.km.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException

/**
 * Real offline HLS: saves every segment, init section and AES-128 key, then writes a local "index.m3u8".
 * Finished segments are skipped on resume. Live streams, byte ranges and DRM are refused.
 */
class HlsDownloader(private val client: OkHttpClient, private val onCall: (Call) -> Unit = {}) {

    private class Item(val url: String, val file: String)
    private class Playlist(val lines: List<String>, val items: List<Item>)

    private val uriAttr = Regex("""URI="([^"]+)"""")

    private fun <T> fetch(url: String, headers: Map<String, String>, use: (okhttp3.Response) -> T): T {
        val b = Request.Builder().url(url)
        headers.forEach { (k, v) -> b.header(k, v) }
        val call = client.newCall(b.build())
        onCall(call)
        return call.execute().use { r ->
            if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
            if (r.header("Content-Type").orEmpty().lowercase().startsWith("text/html")) throw IOException("html page instead of media")
            use(r)
        }
    }

    private fun text(url: String, headers: Map<String, String>): Pair<String, List<String>> = fetch(url, headers) { r ->
        val lines = r.body!!.string().lines().map { it.trim() }.filter { it.isNotEmpty() }
        if (lines.firstOrNull()?.startsWith("#EXTM3U") != true) throw IOException("invalid playlist")
        r.request.url.toString() to lines
    }

    private fun abs(base: String, ref: String) = java.net.URI(base).resolve(ref).toString()

    private fun attr(line: String, name: String) = Regex("""[:,]$name=("[^"]*"|[^,]*)""").find(line)?.groupValues?.get(1)?.trim('"')

    private fun parse(base: String, lines: List<String>, prefix: String): Playlist {
        if (lines.none { it == "#EXT-X-ENDLIST" }) throw IOException("live stream")
        if (lines.any { it.startsWith("#EXT-X-BYTERANGE") || (it.startsWith("#EXT-X-MAP") && it.contains("BYTERANGE=")) })
            throw IOException("unsupported: byte ranges")
        val items = ArrayList<Item>()
        val names = HashMap<String, String>()
        fun local(ref: String, kind: String): String {
            val url = abs(base, ref)
            return names.getOrPut(url) {
                val ext = url.substringBefore('?').substringAfterLast('/').substringAfterLast('.', "").takeIf { it.length in 2..4 } ?: "ts"
                "$prefix$kind${names.size}.$ext".also { items += Item(url, it) }
            }
        }
        val out = lines.map { line ->
            when {
                line.startsWith("#EXT-X-KEY") -> {
                    val method = attr(line, "METHOD")
                    if (method == "NONE") line
                    else if (method != "AES-128" || (attr(line, "KEYFORMAT") ?: "identity") != "identity") throw IOException("unsupported: protected stream")
                    else line.replace(uriAttr) { "URI=\"${local(it.groupValues[1], "k")}\"" }
                }
                line.startsWith("#EXT-X-MAP") -> line.replace(uriAttr) { "URI=\"${local(it.groupValues[1], "i")}\"" }
                line.startsWith("#") -> line
                else -> local(line, "s")
            }
        }
        if (items.isEmpty()) throw IOException("empty playlist")
        return Playlist(out, items)
    }

    /** Returns the local index.m3u8. [height] 0 means the best variant. */
    suspend fun download(
        url: String, headers: Map<String, String>, dir: File, height: Int = 0,
        onProgress: (bytes: Long, estimatedTotal: Long) -> Unit,
    ): File = withContext(Dispatchers.IO) {
        dir.mkdirs()
        val index = File(dir, "index.m3u8")
        index.delete()
        var (base, lines) = text(url, headers)
        val playlists = LinkedHashMap<String, Playlist>()
        var master: List<String>? = null
        if (lines.any { it.startsWith("#EXT-X-STREAM-INF") }) {
            val variants = lines.indices.filter { lines[it].startsWith("#EXT-X-STREAM-INF") && it + 1 < lines.size }
                .map { lines[it] to abs(base, lines[it + 1]) }
            fun h(info: String) = attr(info, "RESOLUTION")?.substringAfter('x')?.toIntOrNull() ?: 0
            fun bw(info: String) = attr(info, "BANDWIDTH")?.toLongOrNull() ?: 0L
            val pick = (if (height > 0) variants.filter { h(it.first) <= height } else variants).ifEmpty { variants }
                .maxByOrNull { bw(it.first) } ?: throw IOException("no variants")
            val group = attr(pick.first, "AUDIO")
            val audios = lines.filter { it.startsWith("#EXT-X-MEDIA") && attr(it, "TYPE") == "AUDIO" && attr(it, "GROUP-ID") == group && attr(it, "URI") != null }
            val audio = audios.firstOrNull { attr(it, "DEFAULT") == "YES" } ?: audios.firstOrNull()
            // subtitle renditions are not stored offline
            val info = pick.first.replace(Regex(""",SUBTITLES="[^"]*""""), "")
            master = listOfNotNull("#EXTM3U", audio?.replace(uriAttr, "URI=\"audio.m3u8\""), info, "video.m3u8")
            if (audio != null) {
                val (ab, al) = text(abs(base, attr(audio, "URI")!!), headers)
                playlists["audio.m3u8"] = parse(ab, al, "a_")
            }
            val (vb, vl) = text(pick.second, headers)
            playlists["video.m3u8"] = parse(vb, vl, "v_")
        } else {
            playlists["index.m3u8"] = parse(base, lines, "v_")
        }

        val items = playlists.values.flatMap { it.items }
        var bytes = 0L
        items.forEachIndexed { n, item ->
            currentCoroutineContext().ensureActive()
            val f = File(dir, item.file)
            if (f.length() == 0L) {
                val tmp = File(dir, item.file + ".tmp")
                fetch(item.url, headers) { r ->
                    val expected = r.body!!.contentLength()
                    tmp.outputStream().use { out -> r.body!!.byteStream().copyTo(out) }
                    if (tmp.length() == 0L || (expected > 0 && tmp.length() != expected)) throw IOException("incomplete segment")
                }
                if (!tmp.renameTo(f)) throw IOException("rename failed")
            }
            bytes += f.length()
            onProgress(bytes, bytes * items.size / (n + 1))
        }
        playlists.forEach { (name, p) -> if (name != "index.m3u8") File(dir, name).writeText(p.lines.joinToString("\n", postfix = "\n")) }
        // index.m3u8 is written last: its presence means the episode is complete
        index.writeText((master ?: playlists.getValue("index.m3u8").lines).joinToString("\n", postfix = "\n"))
        index
    }
}
