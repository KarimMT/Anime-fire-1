package com.animefire.km.data

import android.net.Uri
import android.util.Base64
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * MEGA file links (mega.nz/file/ID#KEY, mega.nz/embed/ID#KEY and the old mega.nz/#!ID!KEY).
 *
 * MEGA files are encrypted end to end (AES-128-CTR) and the key only exists in the link, so the download URL
 * cannot be given to a player directly. [MegaDataSource] asks the MEGA API for the temporary storage URL, downloads
 * byte ranges and decrypts them on the fly, which keeps seeking working. The player receives a private
 * `mega://file/ID?k=KEY` URL that only [MegaDataSource] understands.
 */
object Mega {
    // mega.nz/file/ID#KEY, mega.nz/embed/ID#KEY, mega.nz/embed/ID!KEY (some sites use "!" instead of "#")
    private val NEW = Regex("""(?i:mega\.(?:nz|co\.nz))/(?:embed/|file/)([A-Za-z0-9_-]{8})[#!]([A-Za-z0-9_-]{43})""")
    // old formats: mega.nz/#!ID!KEY and mega.nz/embed#!ID!KEY
    private val OLD = Regex("""(?i:mega\.(?:nz|co\.nz))/(?:embed)?/?#!([A-Za-z0-9_-]{8})!([A-Za-z0-9_-]{43})""")

    const val UA = "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36"

    class FileInfo(val url: String, val size: Long)

    val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).followRedirects(true).build()

    private val infoCache = ConcurrentHashMap<String, Pair<Long, FileInfo>>()
    private const val INFO_TTL_MS = 20 * 60_000L
    private val seq = AtomicInteger((System.currentTimeMillis() % 1_000_000).toInt())

    private fun match(url: String) = NEW.find(url) ?: OLD.find(url)

    fun isLink(url: String) = match(url.trim()) != null

    /** `mega://file/ID?k=KEY` for a MEGA link, or null for anything else (folders are not supported). */
    fun playerUrl(url: String): String? {
        val m = match(url.trim()) ?: return null
        return "mega://file/${m.groupValues[1]}?k=${m.groupValues[2]}"
    }

    fun decodeKey(k: String): ByteArray? = try {
        Base64.decode(k, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP).takeIf { it.size == 32 }
    } catch (_: Exception) { null }

    /** AES-CTR cipher positioned at [offset] (must be a multiple of 16). */
    fun cipher(key: ByteArray, offset: Long): Cipher {
        val k = IntArray(8) { ByteBuffer.wrap(key, it * 4, 4).int }
        val aes = ByteBuffer.allocate(16)
            .putInt(k[0] xor k[4]).putInt(k[1] xor k[5]).putInt(k[2] xor k[6]).putInt(k[3] xor k[7]).array()
        val iv = ByteBuffer.allocate(16).putInt(k[4]).putInt(k[5]).putLong(offset / 16).array()
        return Cipher.getInstance("AES/CTR/NoPadding").apply {
            init(Cipher.DECRYPT_MODE, SecretKeySpec(aes, "AES"), IvParameterSpec(iv))
        }
    }

    /** Temporary storage URL + size from the MEGA API (cached: the URL stays valid for hours). */
    fun fileInfo(handle: String, force: Boolean = false): FileInfo {
        val hit = infoCache[handle]
        if (!force && hit != null && System.currentTimeMillis() - hit.first < INFO_TTL_MS) return hit.second
        var last = "unknown"
        for (attempt in 1..3) {
            val body = """[{"a":"g","g":1,"ssl":1,"p":"$handle"}]""".toRequestBody("application/json".toMediaType())
            val req = Request.Builder().url("https://g.api.mega.co.nz/cs?id=${seq.incrementAndGet()}")
                .header("User-Agent", UA).post(body).build()
            val txt = client.newCall(req).execute().use { it.body?.string().orEmpty().trim() }
            if (txt.startsWith("[")) {
                val first = JSONArray(txt).get(0)
                if (first is JSONObject) {
                    val g = first.optString("g")
                    val s = first.optLong("s", -1)
                    if (g.isNotEmpty() && s > 0) {
                        val info = FileInfo(g, s)
                        infoCache[handle] = System.currentTimeMillis() to info
                        return info
                    }
                    last = "no link (tl=${first.optInt("tl")})"
                } else {
                    last = "error $first"   // -9 = not found / deleted, -16 = blocked, -17 = quota exceeded, -3 = try again
                    if (first != -3) break
                }
            } else last = "error $txt"
            Thread.sleep(800L * attempt)
        }
        throw IOException("MEGA: $last")
    }

    fun invalidate(handle: String) { infoCache.remove(handle) }

    /** Forget the cached storage URL of a MEGA link so the next play asks the API for a fresh one. */
    fun invalidateLink(url: String) { match(url.trim())?.let { infoCache.remove(it.groupValues[1]) } }
}

/** Reads `mega://` URLs (decrypting on the fly) and hands every other URL to [http]. */
@UnstableApi
class MegaRoutingDataSource(private val http: DataSource, private val mega: MegaDataSource = MegaDataSource()) : DataSource {
    private var active: DataSource = http

    override fun addTransferListener(transferListener: TransferListener) {
        http.addTransferListener(transferListener); mega.addTransferListener(transferListener)
    }
    override fun open(dataSpec: DataSpec): Long {
        active = if (dataSpec.uri.scheme == "mega") mega else http
        return active.open(dataSpec)
    }
    override fun read(buffer: ByteArray, offset: Int, length: Int): Int = active.read(buffer, offset, length)
    override fun getUri(): Uri? = active.uri
    override fun getResponseHeaders(): Map<String, List<String>> = active.responseHeaders
    override fun close() = active.close()
}

@UnstableApi
class MegaDataSource : BaseDataSource(true) {
    private companion object { const val CHUNK = 4L * 1024 * 1024 }   // each HTTP request covers at most 4 MB

    private var openUri: Uri? = null
    private var response: Response? = null
    private var stream: InputStream? = null
    private var cipher: Cipher? = null
    private var fileUrl = ""
    private var handle = ""
    private var pos = 0L          // absolute offset of the next plaintext byte
    private var end = 0L          // exclusive end of the requested range
    private var chunkEnd = 0L     // exclusive end of the HTTP response currently open
    private var opened = false

    private fun openChunk(from: Long) {
        closeChunk()
        val to = minOf(end, from + CHUNK)                       // exclusive
        val req = Request.Builder().url("$fileUrl/$from-${to - 1}").header("User-Agent", Mega.UA).build()
        val r = try { Mega.client.newCall(req).execute() } catch (e: IOException) { Mega.invalidate(handle); throw e }
        if (!r.isSuccessful) { val code = r.code; r.close(); Mega.invalidate(handle); throw IOException("MEGA: HTTP $code") }
        response = r
        stream = r.body!!.byteStream()
        chunkEnd = to
    }

    private fun closeChunk() {
        try { stream?.close() } catch (_: Exception) {}
        try { response?.close() } catch (_: Exception) {}
        stream = null; response = null
    }

    override fun open(dataSpec: DataSpec): Long {
        openUri = dataSpec.uri
        transferInitializing(dataSpec)
        handle = dataSpec.uri.lastPathSegment ?: throw IOException("MEGA: missing file id")
        val key = Mega.decodeKey(dataSpec.uri.getQueryParameter("k").orEmpty()) ?: throw IOException("MEGA: invalid key")
        val info = Mega.fileInfo(handle)
        fileUrl = info.url
        val start = dataSpec.position
        if (start > info.size) throw IOException("MEGA: position out of range")
        end = if (dataSpec.length != C.LENGTH_UNSET.toLong()) minOf(info.size, start + dataSpec.length) else info.size
        pos = start
        if (end > start) {
            val aligned = start - start % 16                    // CTR works on 16-byte blocks: start at the block boundary
            val skip = (start - aligned).toInt()
            openChunk(aligned)
            val c = Mega.cipher(key, aligned)
            cipher = c
            if (skip > 0) {                                     // discard the bytes before the requested position (still decrypted to advance the counter)
                val tmp = ByteArray(skip)
                var got = 0
                while (got < skip) {
                    val n = stream!!.read(tmp, got, skip - got)
                    if (n < 0) throw EOFException()
                    got += n
                }
                c.update(tmp)
            }
        }
        opened = true
        transferStarted(dataSpec)
        return end - start
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (pos >= end) return C.RESULT_END_OF_INPUT
        if (pos >= chunkEnd) openChunk(pos)                     // next chunk: the cipher state simply continues
        val want = minOf(length.toLong(), end - pos, chunkEnd - pos).toInt()
        val n = stream!!.read(buffer, offset, want)
        if (n < 0) throw EOFException()
        cipher!!.update(buffer, offset, n, buffer, offset)      // in place: CTR output length == input length
        pos += n
        bytesTransferred(n)
        return n
    }

    override fun getUri(): Uri? = openUri

    override fun close() {
        closeChunk()
        cipher = null; openUri = null
        if (opened) { opened = false; transferEnded() }
    }
}
