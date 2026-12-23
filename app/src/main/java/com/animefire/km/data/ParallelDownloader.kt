package com.animefire.km.data

// Ported from aenima's ParallelDownloader (GPL-3.0). Fixes: parts survive network errors, a changed file size
// discards stale parts, HTML error pages are rejected, a stale 416 no longer blocks retries.
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/** Downloads one file over several HTTP Range connections; a killed download resumes from the part files. */
class ParallelDownloader(private val client: OkHttpClient, private val onCall: (Call) -> Unit = {}) {

    sealed interface Outcome {
        class Done(val bytes: Long) : Outcome
        class Failed(val reason: String, val retryable: Boolean) : Outcome
    }

    private class Probe(val total: Long, val ranges: Boolean)
    private class HttpError(val code: Int) : IOException("HTTP $code")

    private fun open(url: String, headers: Map<String, String>, range: String?): Response {
        val b = Request.Builder().url(url)
        headers.forEach { (k, v) -> b.header(k, v) }
        if (range != null) b.header("Range", range)
        val call = client.newCall(b.build())
        onCall(call)
        val r = call.execute()
        if (r.isSuccessful && r.header("Content-Type").orEmpty().lowercase().startsWith("text/html")) {
            r.close(); throw IOException("html page instead of media")
        }
        return r
    }

    suspend fun download(
        url: String, headers: Map<String, String>, target: File, connections: Int = 4,
        onProgress: (done: Long, total: Long) -> Unit,
    ): Outcome = withContext(Dispatchers.IO) {
        try {
            target.parentFile?.mkdirs()
            val probe = open(url, headers, "bytes=0-0").use { r ->
                when (r.code) {
                    206 -> Probe(r.header("Content-Range").orEmpty().substringAfter('/', "").trim().toLongOrNull() ?: -1L, true)
                    200 -> Probe(r.body?.contentLength() ?: -1L, false)
                    else -> throw HttpError(r.code)
                }
            }
            val single = singlePart(target)
            val n = connections.coerceIn(1, 8)
            // an existing single ".part" (also from earlier app versions) is continued as one stream
            if (!probe.ranges || probe.total < MIN_RANGED_BYTES || n == 1 || single.length() > 0) {
                partFiles(target).forEach { it.delete() }
                single(url, headers, target, probe.total, onProgress)
            } else ranged(url, headers, target, probe.total, n, onProgress)
        } catch (e: CancellationException) {
            throw e
        } catch (e: HttpError) {
            Outcome.Failed(e.message!!, retryable = e.code != 404 && e.code != 410)
        } catch (e: IOException) {
            Outcome.Failed(e.message ?: "network error", retryable = true)
        }
    }

    private suspend fun single(
        url: String, headers: Map<String, String>, target: File, expected: Long, onProgress: (Long, Long) -> Unit,
    ): Outcome {
        val part = singlePart(target)
        val have = part.length()
        if (expected > 0 && have == expected) return finish(part, target, expected, onProgress)
        if (expected > 0 && have > expected) part.delete()
        val from = part.length()
        open(url, headers, if (from > 0) "bytes=$from-" else null).use { r ->
            if (r.code == 416) { part.delete(); return Outcome.Failed("HTTP 416", retryable = true) }
            if (!r.isSuccessful) throw HttpError(r.code)
            val append = from > 0 && r.code == 206
            var done = if (append) from else 0L
            val len = r.body?.contentLength() ?: -1L
            val total = if (len > 0) done + len else expected
            onProgress(done, total)
            val body = r.body ?: return Outcome.Failed("empty body", retryable = true)
            FileOutputStream(part, append).use { out ->
                val input = body.byteStream()
                val buf = ByteArray(64 * 1024)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val c = input.read(buf)
                    if (c < 0) break
                    out.write(buf, 0, c)
                    done += c
                    onProgress(done, total)
                }
            }
            if (done == 0L || (total > 0 && done != total)) return Outcome.Failed("short download ($done/$total)", retryable = true)
            return finish(part, target, done, onProgress)
        }
    }

    private fun finish(part: File, target: File, bytes: Long, onProgress: (Long, Long) -> Unit): Outcome {
        target.delete()
        if (!part.renameTo(target)) return Outcome.Failed("rename failed", retryable = false)
        onProgress(bytes, bytes)
        return Outcome.Done(bytes)
    }

    private suspend fun ranged(
        url: String, headers: Map<String, String>, target: File, total: Long, connections: Int, onProgress: (Long, Long) -> Unit,
    ): Outcome {
        val meta = File(target.parentFile, target.name + ".meta")
        val layout = "$total:$connections"
        if (!meta.exists() || meta.readText() != layout) {
            partFiles(target).forEach { it.delete() }
            meta.writeText(layout)
        }
        val chunk = (total + connections - 1) / connections
        val parts = (0 until connections).map { File(target.parentFile, "${target.name}.part$it") }
        fun size(i: Int) = (total - i * chunk).coerceIn(0, chunk)
        val done = AtomicLong(parts.indices.sumOf { parts[it].length().coerceAtMost(size(it)) })
        val ignored = AtomicBoolean(false)
        onProgress(done.get(), total)
        val results = coroutineScope {
            (0 until connections).map { i ->
                async(Dispatchers.IO) {
                    val part = parts[i]
                    val have = part.length()
                    if (have >= size(i)) return@async true
                    try {
                        open(url, headers, "bytes=${i * chunk + have}-${i * chunk + size(i) - 1}").use { r ->
                            if (r.code == 200) { ignored.set(true); return@async false }
                            if (r.code != 206) return@async false
                            val input = r.body?.byteStream() ?: return@async false
                            FileOutputStream(part, true).use { out ->
                                val buf = ByteArray(64 * 1024)
                                while (true) {
                                    currentCoroutineContext().ensureActive()
                                    val c = input.read(buf)
                                    if (c < 0) break
                                    out.write(buf, 0, c)
                                    onProgress(done.addAndGet(c.toLong()), total)
                                }
                            }
                        }
                        part.length() == size(i)
                    } catch (e: IOException) {
                        false
                    }
                }
            }.awaitAll()
        }
        if (ignored.get()) {
            parts.forEach { it.delete() }; meta.delete()
            return single(url, headers, target, total, onProgress)
        }
        // keep the parts: the next attempt continues from them
        if (results.any { !it }) return Outcome.Failed("connection lost", retryable = true)
        val tmp = File(target.parentFile, target.name + ".merge")
        FileOutputStream(tmp).use { out ->
            parts.forEach { p -> p.inputStream().use { it.copyTo(out) }; }
        }
        if (tmp.length() != total) { tmp.delete(); parts.forEach { it.delete() }; return Outcome.Failed("merge mismatch", retryable = true) }
        parts.forEach { it.delete() }; meta.delete()
        return finish(tmp, target, total, onProgress)
    }

    private companion object { const val MIN_RANGED_BYTES = 4L * 1024 * 1024 }
}

internal fun singlePart(target: File) = File(target.parentFile, target.name + ".part")

internal fun partFiles(target: File): List<File> {
    val prefix = target.name + ".part"
    return target.parentFile?.listFiles { f -> f.name.startsWith(prefix) && f.name.removePrefix(prefix).toIntOrNull() != null }
        ?.toList().orEmpty()
}

/** Bytes already on disk for an unfinished download. */
internal fun partialBytes(target: File): Long = singlePart(target).length() + partFiles(target).sumOf { it.length() }

internal fun deleteDownloadFiles(target: File) {
    partFiles(target).forEach { it.delete() }
    listOf(singlePart(target), File(target.parentFile, target.name + ".meta"), File(target.parentFile, target.name + ".merge"), target)
        .forEach { it.delete() }
}
