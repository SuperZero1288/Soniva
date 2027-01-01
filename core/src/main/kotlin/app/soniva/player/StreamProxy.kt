package app.soniva.player

import app.soniva.SonivaRuntime
import app.soniva.model.Stream
import app.soniva.net.Http
import okhttp3.Call
import okhttp3.Request
import okhttp3.Response
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class StreamGoneException(msg: String) : IOException(msg)

/** Sequential reader over googlevideo using chunked `&range=` requests with optional async next-chunk read-ahead. */
class RangeStream(
    private val url: String,
    start: Long,
    private val end: Long,
    private val chunk: Long = 1L shl 20,
    private val ua: String = "Mozilla/5.0",
    private val readAhead: Boolean = false,
) : InputStream() {
    private class Chunk(val call: Call, val resp: Response, val expected: Long)

    private var pos = start
    private var cur: InputStream? = null
    private var curResp: Response? = null
    private var curLeft = 0L
    @Volatile private var curCall: Call? = null
    @Volatile private var aheadCall: Call? = null
    private val nextFuture = AtomicReference<java.util.concurrent.Future<Chunk>?>()
    @Volatile var closed = false

    private fun fetchChunk(from: Long, to: Long, isAhead: Boolean): Chunk {
        val sep = if (url.contains('?')) '&' else '?'
        val req = Request.Builder().url("$url${sep}range=$from-$to")
            .header("User-Agent", ua)
            .build()
        var lastErr: IOException? = null
        for (attempt in 0 until 3) {
            if (closed) throw IOException("closed")
            val call = Http.streamClient.newCall(req)
            if (isAhead) aheadCall = call else curCall = call
            if (closed) { call.cancel(); throw IOException("closed") }
            try {
                val r = call.execute()
                if (closed) { try { r.close() } catch (_: Throwable) { }; throw IOException("closed") }
                if (r.code() == 403 || r.code() == 410) { r.close(); throw StreamGoneException("HTTP ${r.code()}") }
                if (!r.isSuccessful) { r.close(); throw IOException("HTTP ${r.code()}") }
                return Chunk(call, r, to - from + 1)
            } catch (e: StreamGoneException) { throw e } catch (e: IOException) {
                if (closed) throw e
                lastErr = e
                try { Thread.sleep(400L * (attempt + 1)) } catch (_: InterruptedException) { throw IOException("interrupted") }
            }
        }
        throw lastErr ?: IOException("range failed")
    }

    private fun scheduleAhead(from: Long) {
        if (!readAhead || closed || from > end) return
        val to = minOf(from + chunk - 1, end)
        val fut = aheadPool.submit(Callable {
            val ch = fetchChunk(from, to, isAhead = true)
            if (closed) { try { ch.resp.close() } catch (_: Throwable) { }; throw IOException("closed") }
            ch
        })
        nextFuture.getAndSet(fut)?.let { old -> cancelFuture(old) }
        if (closed) nextFuture.getAndSet(null)?.let { cancelFuture(it) }
    }

    private fun open() {
        try { curResp?.close() } catch (_: Throwable) { }
        curResp = null; cur = null; curCall = null
        if (closed || pos > end) return
        val f = nextFuture.getAndSet(null)
        val ch = if (f != null) {
            try { f.get() } catch (e: java.util.concurrent.ExecutionException) { throw (e.cause ?: e) }
        } else {
            val to = minOf(pos + chunk - 1, end)
            fetchChunk(pos, to, isAhead = false)
        }
        if (closed) { try { ch.resp.close() } catch (_: Throwable) { }; return }
        curCall = ch.call; curResp = ch.resp; cur = ch.resp.body()!!.byteStream(); curLeft = ch.expected
        scheduleAhead(pos + ch.expected)
    }

    override fun read(): Int {
        val b = ByteArray(1)
        val n = read(b, 0, 1)
        return if (n <= 0) -1 else (b[0].toInt() and 0xFF)
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (closed) return -1
        if (pos > end) return -1
        if (cur == null || curLeft <= 0) open()
        if (closed) return -1
        val c = cur ?: return -1
        val n = c.read(b, off, minOf(len.toLong(), curLeft).toInt())
        if (n < 0) { curLeft = 0; return if (closed || pos > end) -1 else read(b, off, len) }
        pos += n; curLeft -= n
        return n
    }

    override fun skip(n: Long): Long {
        var left = n
        val buf = ByteArray(8192)
        while (left > 0) { val r = read(buf, 0, minOf(left, buf.size.toLong()).toInt()); if (r < 0) break; left -= r }
        return n - left
    }

    /** Thread-safe cancellation from any thread (including UI): cancels OkHttp calls without touching Okio's single-threaded source. */
    fun abort() {
        closed = true
        val c1 = curCall
        val c2 = aheadCall
        val f = nextFuture.getAndSet(null)
        aheadPool.execute {
            try { c1?.cancel() } catch (_: Throwable) { }
            try { c2?.cancel() } catch (_: Throwable) { }
            if (f != null) cancelFuture(f)
        }
    }

    /** Must be called only on the thread that reads from this stream (e.g. via .use {}). */
    override fun close() {
        closed = true
        try { curCall?.cancel() } catch (_: Throwable) { }
        try { aheadCall?.cancel() } catch (_: Throwable) { }
        curCall = null; aheadCall = null
        val r = curResp; curResp = null; cur = null
        try { r?.close() } catch (_: Throwable) { }
        nextFuture.getAndSet(null)?.let { cancelFuture(it) }
    }

    private fun cancelFuture(f: java.util.concurrent.Future<Chunk>) {
        if (!f.cancel(true) && f.isDone && !f.isCancelled) {
            try { f.get().resp.close() } catch (_: Throwable) { }
        }
    }

    companion object {
        private val aheadPool = Executors.newCachedThreadPool { r ->
            Thread(r, "range-ahead").apply { isDaemon = true; priority = Thread.NORM_PRIORITY - 1 }
        }
    }
}

/**
 * Progressive block-cached downloader + local HTTP fallback feeding MediaPlayer.
 * - Downloads the first 256 KB (init + sidx + ~15s audio) immediately so playback starts in ~0.3s even on mobile.
 * - Remaining blocks stream in parallel into the same local cache file with on-demand seek prioritization.
 * - Android 6+ uses [MediaDataSource] directly over [ProgressiveTrack] (zero NuPlayer HTTP stall pauses).
 * - Android 5 uses loopback /p/<key>.m4a backed by the same [ProgressiveTrack].
 * - Android 4.x uses [AdtsCache] local .aac FileDescriptor.
 */
object StreamProxy {
    private const val TAG = "StreamProxy"
    const val BLOCK_SIZE = 256 * 1024
    private const val MAX_TRACK_BYTES = 256L * 1024 * 1024
    private const val MAX_CACHE_BYTES = 128L * 1024 * 1024
    private var server: ServerSocket? = null
    var port = 0
        private set
    private val streams = ConcurrentHashMap<String, Stream>()
    private val tracks = ConcurrentHashMap<String, ProgressiveTrack>()
    private val hlsTracks = ConcurrentHashMap<String, HlsTrack>()
    private val active = ConcurrentHashMap<Socket, RangeStream>()
    private val activeSocks = ConcurrentHashMap<Socket, Boolean>()
    private val generation = AtomicInteger(0)
    @Volatile var lastError: Throwable? = null

    data class HlsSegment(val url: String, val startMs: Long, val durationMs: Long)

    /** Pure-Kotlin HLS segment timing locator, ADTS/MP3 intra-segment frame skipper, and contiguous buffer math (JVM unit-tested). */
    object HlsMath {
        fun findSegmentIndex(segments: List<HlsSegment>, posMs: Long): Int {
            if (segments.isEmpty()) return 0
            val t = posMs.coerceAtLeast(0L)
            if (t <= segments[0].startMs) return 0
            var lo = 0
            var hi = segments.lastIndex
            var ans = 0
            while (lo <= hi) {
                val mid = (lo + hi) ushr 1
                if (segments[mid].startMs <= t) {
                    ans = mid
                    lo = mid + 1
                } else {
                    hi = mid - 1
                }
            }
            return ans
        }

        /** Walks 7-byte ADTS headers to find the exact frame boundary byte offset at or after [skipMs]. */
        fun skipAdtsOffset(data: ByteArray, sampleRate: Int, skipMs: Long): Int {
            if (skipMs <= 0L || data.size < 14) return 0
            val sr = sampleRate.coerceIn(8000, 96000).toDouble()
            val frameMs = (1024.0 * 1000.0) / sr
            var elapsed = 0.0
            var off = 0
            while (off + 7 <= data.size && elapsed + frameMs * 0.5 < skipMs) {
                val b0 = data[off].toInt() and 0xFF
                val b1 = data[off + 1].toInt() and 0xFF
                if (b0 != 0xFF || (b1 and 0xF0) != 0xF0) {
                    off++
                    continue
                }
                val frameLen = (((data[off + 3].toInt() and 0x03) shl 11) or
                    ((data[off + 4].toInt() and 0xFF) shl 3) or
                    ((data[off + 5].toInt() and 0xE0) ushr 5))
                if (frameLen < 7 || off + frameLen > data.size) break
                off += frameLen
                elapsed += frameMs
            }
            return if (off + 7 <= data.size) off else 0
        }

        /** Proportional intra-segment MP3 jump snapped cleanly to the next valid MPEG audio frame sync header. */
        fun skipMp3Offset(data: ByteArray, segDurMs: Long, skipMs: Long): Int {
            if (skipMs <= 0L || segDurMs <= 0L || data.size < 256) return 0
            val frac = (skipMs.toFloat() / segDurMs.toFloat()).coerceIn(0f, 0.96f)
            var off = (data.size * frac).toInt().coerceIn(0, data.size - 4)
            while (off + 4 <= data.size) {
                val b0 = data[off].toInt() and 0xFF
                val b1 = data[off + 1].toInt() and 0xFF
                val b2 = data[off + 2].toInt() and 0xFF
                val validVer = (b1 and 0x18) != 0x08
                val validLayer = (b1 and 0x06) != 0x00
                val validBr = (b2 and 0xF0) != 0xF0 && (b2 and 0xF0) != 0x00
                val validSr = (b2 and 0x0C) != 0x0C
                if (b0 == 0xFF && (b1 and 0xE0) == 0xE0 && validVer && validLayer && validBr && validSr) {
                    return off
                }
                off++
            }
            return 0
        }

        /** Fraction [0..1] of contiguous downloaded segments reaching forward from [fromIdx]. */
        fun contiguousEndFraction(done: BooleanArray, fromIdx: Int): Float {
            if (done.isEmpty()) return 0f
            val start = fromIdx.coerceIn(0, done.lastIndex)
            var end = start
            if (!done[start]) return start.toFloat() / done.size.toFloat()
            while (end + 1 < done.size && done[end + 1]) end++
            return ((end + 1).toFloat() / done.size.toFloat()).coerceIn(0f, 1f)
        }
    }

    /**
     * Demand-driven SoundCloud HLS segment cache with instant playback after segment 0,
     * seek-reprioritized downloads (cancelling distant in-flight downloads immediately),
     * zero heap bloat (per-segment disk cache), and automatic full-file cache commit.
     */
    class HlsTrack(
        val videoId: String,
        val target: File,
        val isAdts: Boolean,
        val mp4Info: Mp4.Info?,
        private val initBytes: ByteArray?,
        val segments: List<HlsSegment>,
        val totalDurationMs: Long,
        private val ua: String,
    ) {
        private val lock = Object()
        private val segDir = File(target.parentFile, "hls_${target.nameWithoutExtension}_${System.nanoTime()}").apply { mkdirs() }
        private val done = BooleanArray(segments.size)
        private val claimed = BooleanArray(segments.size)
        private val activeCalls = ConcurrentHashMap<Int, Call>()
        private var doneCount = 0
        @Volatile private var prioritySeg = 0
        private var workersStarted = false
        private var activeWorkers = 0
        private var meteredHint = false
        private var transientErrors = 0

        @Volatile var finished = false
            private set
        @Volatile var cancelled = false
            private set
        @Volatile var error: Throwable? = null
            private set
        @Volatile var onProgress: ((Float) -> Unit)? = null
        @Volatile var onCommitted: ((File) -> Unit)? = null

        private fun segFile(idx: Int): File = File(segDir, "s_$idx.bin")

        fun bufferedFractionFrom(fromSeg: Int = prioritySeg): Float = synchronized(lock) {
            if (finished) 1f else HlsMath.contiguousEndFraction(done, fromSeg)
        }

        fun wakeReaders() {
            synchronized(lock) { lock.notifyAll() }
        }

        /** Moves download focus immediately to [posMs], cancelling any far-away segment requests so seek playback starts right away. */
        fun reprioritizeMs(posMs: Long): Int {
            val targetIdx = HlsMath.findSegmentIndex(segments, posMs)
            val toCancel = ArrayList<Pair<Int, Call>>()
            var revive = false
            var reviveMetered = false
            synchronized(lock) {
                prioritySeg = targetIdx
                if (error != null && transientErrors < 6) error = null
                for ((idx, call) in activeCalls.entries) {
                    if (idx !in targetIdx..(targetIdx + 2)) {
                        toCancel.add(idx to call)
                    }
                }
                for ((idx, _) in toCancel) {
                    activeCalls.remove(idx)
                    if (!done[idx]) claimed[idx] = false
                }
                if (workersStarted && activeWorkers == 0 && !finished && !cancelled) {
                    revive = true
                    reviveMetered = meteredHint
                }
                lock.notifyAll()
            }
            if (toCancel.isNotEmpty()) {
                dlPool.execute { toCancel.forEach { try { it.second.cancel() } catch (_: Throwable) { } } }
            }
            if (revive) ensureWorkers(reviveMetered)
            return targetIdx
        }

        fun updatePlayCursor(segIdx: Int) {
            var revive = false
            var reviveMetered = false
            synchronized(lock) {
                if (segIdx > prioritySeg) {
                    prioritySeg = segIdx.coerceIn(0, segments.lastIndex)
                    if (workersStarted && activeWorkers == 0 && !finished && !cancelled) {
                        revive = true
                        reviveMetered = meteredHint
                    }
                    lock.notifyAll()
                }
            }
            if (revive) ensureWorkers(reviveMetered)
        }

        /** Prepares playback at [startMs]: starts background workers and returns as soon as the single target segment is ready (~0.25s). */
        fun prepareFrom(
            startMs: Long,
            metered: Boolean,
            progress: ((Float) -> Unit)? = null,
            isCancelled: () -> Boolean = { false },
        ): Boolean {
            if (progress != null) onProgress = progress
            val startSeg = reprioritizeMs(startMs)
            ensureWorkers(metered)
            val ok = ensureSegmentReady(startSeg, isCancelled)
            if (ok) onProgress?.invoke(bufferedFractionFrom(startSeg))
            return ok
        }

        fun ensureWorkers(metered: Boolean) {
            val spawn: Int
            synchronized(lock) {
                meteredHint = metered
                if (finished || cancelled || segments.size <= 1) return
                val want = if (SonivaRuntime.platform.lowMemoryDevice) 2 else 2
                if (workersStarted && activeWorkers >= want) {
                    lock.notifyAll()
                    return
                }
                workersStarted = true
                spawn = (want - activeWorkers).coerceAtLeast(0)
                activeWorkers += spawn
            }
            for (w in 0 until spawn) {
                dlPool.execute { workerLoop() }
            }
        }

        private fun workerLoop() {
            try {
                while (!cancelled && !finished) {
                    val idx = claimNextSeg()
                    if (idx < 0) {
                        // On metered mobile data, park cleanly until playback advances or user seeks
                        synchronized(lock) {
                            if (cancelled || finished || !meteredHint) return
                            try { lock.wait(1200L) } catch (_: InterruptedException) { return }
                        }
                        continue
                    }
                    try {
                        fetchSegment(idx)
                    } catch (t: Throwable) {
                        handleSegError(idx, t)
                        if (cancelled) break
                    }
                }
            } finally {
                synchronized(lock) {
                    activeWorkers = (activeWorkers - 1).coerceAtLeast(0)
                    lock.notifyAll()
                }
            }
        }

        private fun claimNextSeg(): Int = synchronized(lock) {
            if (cancelled || finished || segments.isEmpty()) return@synchronized -1
            val start = prioritySeg.coerceIn(0, segments.lastIndex)
            val end = if (meteredHint) minOf(segments.lastIndex, start + 12) else segments.lastIndex
            for (i in start..end) if (!done[i] && !claimed[i]) { claimed[i] = true; return@synchronized i }
            if (!meteredHint) {
                for (i in 0 until start) if (!done[i] && !claimed[i]) { claimed[i] = true; return@synchronized i }
            }
            -1
        }

        fun ensureSegmentReady(segIdx: Int, isAborted: () -> Boolean): Boolean {
            if (segIdx !in segments.indices) return false
            var needDirect = false
            synchronized(lock) {
                if (done[segIdx]) return true
                if (!claimed[segIdx] && !cancelled && !isAborted()) {
                    claimed[segIdx] = true
                    needDirect = true
                }
            }
            if (needDirect) {
                try { fetchSegment(segIdx) } catch (t: Throwable) { handleSegError(segIdx, t) }
            }
            var racedStall = needDirect
            val waitStart = System.currentTimeMillis()
            while (true) {
                var doRace = false
                synchronized(lock) {
                    while (!done[segIdx] && !cancelled && !isAborted()) {
                        val waited = System.currentTimeMillis() - waitStart
                        if (!racedStall && waited >= 3_200L) {
                            racedStall = true
                            doRace = true
                            break
                        }
                        if (waited >= 14_000L) return false
                        try { lock.wait(80L) } catch (_: InterruptedException) { return false }
                    }
                    if (done[segIdx]) return true
                    if (cancelled || isAborted()) return false
                }
                if (doRace) {
                    try { fetchSegment(segIdx) } catch (t: Throwable) { handleSegError(segIdx, t) }
                }
            }
        }

        private fun fetchSegment(segIdx: Int) {
            val url = segments[segIdx].url
            val req = Request.Builder().url(url).header("User-Agent", ua).build()
            var lastErr: IOException? = null
            for (attempt in 0 until 3) {
                if (cancelled) return
                val call = Http.streamClient.newCall(req)
                activeCalls[segIdx] = call
                if (cancelled) { activeCalls.remove(segIdx, call); call.cancel(); return }
                try {
                    val raw = call.execute().use { r ->
                        if (r.code() == 401 || r.code() == 403 || r.code() == 410) throw StreamGoneException("HTTP ${r.code()}")
                        if (!r.isSuccessful) throw IOException("SC seg HTTP ${r.code()}")
                        r.body()!!.bytes()
                    }
                    if (cancelled) return
                    val payload: ByteArray = if (isAdts && mp4Info != null) {
                        val bos = java.io.ByteArrayOutputStream(raw.size)
                        Mp4.remuxToAdts(DataInputStream(java.io.ByteArrayInputStream(raw)), bos, mp4Info, 0L)
                        bos.toByteArray()
                    } else if (isAdts && mp4Info == null && segIdx == 0 && initBytes != null) {
                        initBytes + raw
                    } else {
                        raw
                    }
                    val sf = segFile(segIdx)
                    val tmp = File(segDir, "s_${segIdx}_${System.nanoTime()}.tmp")
                    FileOutputStream(tmp).use { it.write(payload) }
                    if (sf.exists()) sf.delete()
                    if (!tmp.renameTo(sf)) {
                        FileOutputStream(sf).use { it.write(payload) }
                        tmp.delete()
                    }
                    var frac = 0f
                    var allDone = false
                    synchronized(lock) {
                        if (!done[segIdx]) {
                            done[segIdx] = true
                            doneCount++
                        }
                        frac = HlsMath.contiguousEndFraction(done, prioritySeg)
                        allDone = doneCount >= segments.size
                        lock.notifyAll()
                    }
                    onProgress?.invoke(frac)
                    if (allDone) commitIfComplete()
                    return
                } catch (e: StreamGoneException) {
                    throw e
                } catch (e: IOException) {
                    if (cancelled) return
                    // If reprioritizeMs cancelled this far-away call intentionally, exit quietly without penalizing error count
                    if (call.isCanceled) {
                        synchronized(lock) { if (!done[segIdx]) claimed[segIdx] = false; lock.notifyAll() }
                        return
                    }
                    lastErr = e
                    try { Thread.sleep(200L * (attempt + 1)) } catch (_: InterruptedException) { throw IOException("interrupted") }
                } finally {
                    activeCalls.remove(segIdx, call)
                }
            }
            throw (lastErr ?: IOException("SC segment fetch failed"))
        }

        private fun handleSegError(segIdx: Int, t: Throwable) {
            synchronized(lock) {
                if (!done[segIdx]) claimed[segIdx] = false
                if (!cancelled) {
                    if (t is StreamGoneException || ++transientErrors >= 6) {
                        if (error == null) error = t
                    }
                }
                lock.notifyAll()
            }
        }

        private fun commitIfComplete() {
            synchronized(lock) {
                if (finished || cancelled || doneCount < segments.size) return
            }
            try {
                val part = File(target.parentFile, "${target.name}.${System.nanoTime()}.part")
                BufferedOutputStream(FileOutputStream(part), 64 * 1024).use { bos ->
                    val buf = ByteArray(32 * 1024)
                    for (i in segments.indices) {
                        val sf = segFile(i)
                        if (!sf.exists()) { part.delete(); return }
                        FileInputStream(sf).use { fis ->
                            while (true) {
                                val n = fis.read(buf)
                                if (n < 0) break
                                bos.write(buf, 0, n)
                            }
                        }
                    }
                    bos.flush()
                }
                if (cancelled) { part.delete(); return }
                if (target.exists()) target.delete()
                val committed = if (part.renameTo(target)) target else part
                var justDone = false
                synchronized(lock) {
                    if (!finished && !cancelled) {
                        finished = true
                        justDone = true
                        lock.notifyAll()
                    }
                }
                if (justDone) {
                    onProgress?.invoke(1f)
                    onCommitted?.invoke(committed)
                    trimCache(target.parentFile)
                }
            } catch (_: Throwable) { }
        }

        /** Streams frame-aligned audio starting at exact [startMs] sequentially through the end of the track. */
        fun streamFrom(startMs: Long, out: OutputStream, isAborted: () -> Boolean) {
            if (segments.isEmpty()) return
            val startSeg = reprioritizeMs(startMs)
            val skipMs = (startMs - segments[startSeg].startMs).coerceAtLeast(0L)
            for (idx in startSeg until segments.size) {
                if (cancelled || isAborted()) return
                updatePlayCursor(idx)
                if (!ensureSegmentReady(idx, isAborted)) return
                val bytes = try { segFile(idx).readBytes() } catch (_: Throwable) { return }
                if (bytes.isEmpty()) continue
                val off = if (idx == startSeg && skipMs > 40L) {
                    if (isAdts && mp4Info != null) HlsMath.skipAdtsOffset(bytes, mp4Info.sampleRate, skipMs)
                    else HlsMath.skipMp3Offset(bytes, segments[idx].durationMs, skipMs)
                } else 0
                if (off < bytes.size) {
                    out.write(bytes, off, bytes.size - off)
                    out.flush()
                }
            }
        }

        fun cancel() {
            cancelled = true
            onProgress = null
            onCommitted = null
            val calls = activeCalls.values.toList()
            activeCalls.clear()
            synchronized(lock) { lock.notifyAll() }
            dlPool.execute {
                calls.forEach { try { it.cancel() } catch (_: Throwable) { } }
                try { segDir.listFiles()?.forEach { it.delete() }; segDir.delete() } catch (_: Throwable) { }
            }
        }
    }

    private val dlPool = Executors.newCachedThreadPool { r ->
        Thread(r, "stream-buf").apply { isDaemon = true; priority = Thread.NORM_PRIORITY }
    }

    /** Block-indexed progressive track cache with instant 256 KB head start, parallel tail workers, and seek priority. */
    class ProgressiveTrack(
        val cacheKey: String,
        val videoId: String,
        val target: File,
        val total: Long,
        val indexEnd: Long,
        private val url: String,
        private val ua: String,
        private val useHttpRangeHeader: Boolean = false,
    ) {
        private val lock = Object()
        private val readLock = Object()
        val blockCount = ((total + BLOCK_SIZE - 1) / BLOCK_SIZE).toInt().coerceAtLeast(1)
        val headBlocks = ((((maxOf(indexEnd + 192L * 1024, BLOCK_SIZE.toLong())) + BLOCK_SIZE - 1) / BLOCK_SIZE).toInt()).coerceIn(1, blockCount)
        private val done = BooleanArray(blockCount)
        private val claimed = BooleanArray(blockCount)
        private val activeCalls = java.util.Collections.synchronizedList(ArrayList<Call>())
        private val part = File(target.parentFile, "${target.name}.${System.nanoTime()}.part")
        @Volatile private var backingFile: File = target
        private var readRaf: RandomAccessFile? = null

        @Volatile var finished = false
            private set
        @Volatile var cancelled = false
            private set
        @Volatile var error: Throwable? = null
            private set
        @Volatile var onProgress: ((Float) -> Unit)? = null
        @Volatile var onCommitted: ((File) -> Unit)? = null
        private var doneBlocks = 0
        private var doneBytes = 0L
        private var priorityBlock = 0
        private var headStarted = false
        private var fullWorkersStarted = false
        private var activeWorkers = 0
        private var meteredHint = false
        private var transientErrors = 0

        init {
            if (target.exists() && target.length() == total) {
                target.setLastModified(System.currentTimeMillis())
                for (i in 0 until blockCount) { done[i] = true; claimed[i] = true }
                doneBlocks = blockCount
                doneBytes = total
                finished = true
                backingFile = target
            } else {
                RandomAccessFile(part, "rw").use { it.setLength(total) }
                backingFile = part
            }
        }

        val bufferedFraction: Float
            get() = if (total <= 0L) 0f else (doneBytes.toFloat() / total.toFloat()).coerceIn(0f, 1f)

        fun startHeadOnly() {
            synchronized(lock) {
                if (finished || cancelled || headStarted) return
                headStarted = true
                for (b in 0 until headBlocks) claimed[b] = true
            }
            dlPool.execute {
                try {
                    fetchBlockRange(0, headBlocks - 1)
                } catch (t: Throwable) {
                    handleWorkerError(0, headBlocks - 1, t)
                }
            }
        }

        fun ensureFullDownload(metered: Boolean, progress: ((Float) -> Unit)? = null) {
            if (progress != null) onProgress = progress
            if (finished) { onProgress?.invoke(1f); return }
            startHeadOnly()
            val workersToSpawn: Int
            synchronized(lock) {
                meteredHint = metered
                if (finished || cancelled) return
                val targetWorkers = when {
                    blockCount <= headBlocks -> 0
                    metered || SonivaRuntime.platform.lowMemoryDevice -> 2
                    else -> 3
                }
                if (fullWorkersStarted && activeWorkers > 0) return
                fullWorkersStarted = true
                workersToSpawn = (targetWorkers - activeWorkers).coerceAtLeast(0)
                activeWorkers += workersToSpawn
            }
            for (w in 0 until workersToSpawn) {
                dlPool.execute { workerLoop(metered) }
            }
        }

        fun wakeReaders() {
            synchronized(lock) { lock.notifyAll() }
        }

        fun waitForHead(isCancelled: () -> Boolean): Boolean {
            val deadlineMs = System.currentTimeMillis() + 12_000L
            synchronized(lock) {
                while (!cancelled && error == null) {
                    var ready = true
                    for (b in 0 until headBlocks) if (!done[b]) { ready = false; break }
                    if (ready) return true
                    if (isCancelled() || System.currentTimeMillis() >= deadlineMs) return false
                    try { lock.wait(80) } catch (_: InterruptedException) { return false }
                }
                error?.let { throw it }
                return false
            }
        }

        fun readAt(pos: Long, buf: ByteArray, off: Int, len: Int, isAborted: () -> Boolean = { false }): Int {
            if (pos < 0L || pos >= total || len <= 0) return if (pos >= total) -1 else 0
            if (isAborted()) return -1
            val want = minOf(len.toLong(), total - pos).toInt()
            val b = (pos / BLOCK_SIZE).toInt()
            if (b >= blockCount) return -1

            // Wait or urgently fetch on-demand if user sought into an undownloaded region (and revive background workers if all exited!)
            var needUrgent = false
            var needRevive = false
            var reviveMetered = false
            synchronized(lock) {
                if (!done[b]) {
                    priorityBlock = b
                    if (error != null && error !is StreamGoneException && transientErrors < 5) error = null
                    if (!claimed[b] && !cancelled && error == null) {
                        claimed[b] = true
                        needUrgent = true
                    }
                    if (fullWorkersStarted && activeWorkers == 0 && !finished && !cancelled && blockCount > headBlocks) {
                        needRevive = true
                        reviveMetered = meteredHint
                    }
                }
            }
            if (needRevive) ensureFullDownload(reviveMetered)
            if (needUrgent) {
                try { fetchBlockRange(b, b) } catch (t: Throwable) { handleWorkerError(b, b, t) }
            }
            var racedStalledWorker = needUrgent
            val waitStartMs = System.currentTimeMillis()
            val contiguousEnd: Long
            while (true) {
                var doStallRace = false
                synchronized(lock) {
                    while (!done[b] && !cancelled && error == null && !isAborted()) {
                        val waited = System.currentTimeMillis() - waitStartMs
                        if (!racedStalledWorker && waited >= 3_200L) {
                            racedStalledWorker = true
                            doStallRace = true
                            break
                        }
                        if (waited >= 12_000L) {
                            throw IOException("stream block $b read timeout")
                        }
                        try { lock.wait(80) } catch (_: InterruptedException) { return -1 }
                    }
                }
                if (doStallRace) {
                    // Background worker holding claimed[b] stalled on a slow socket -> race a fresh direct fetch for block b right now!
                    try { fetchBlockRange(b, b) } catch (t: Throwable) { handleWorkerError(b, b, t) }
                    continue
                }
                synchronized(lock) {
                    if (cancelled || isAborted()) return -1
                    if (!done[b]) {
                        error?.let { if (it is IOException) throw it else throw IOException(it.message ?: "stream read error", it) }
                        throw IOException("stream block $b unavailable")
                    }
                    var endB = b
                    while (endB + 1 < blockCount && done[endB + 1]) endB++
                    contiguousEnd = minOf(total, (endB.toLong() + 1L) * BLOCK_SIZE)
                }
                break
            }
            val toRead = minOf(want.toLong(), contiguousEnd - pos).toInt()
            if (toRead <= 0) return -1
            synchronized(readLock) {
                if (cancelled || isAborted()) return -1
                var r = readRaf
                if (r == null) {
                    r = try { RandomAccessFile(backingFile, "r") } catch (_: IOException) {
                        if (target.exists()) RandomAccessFile(target, "r") else return -1
                    }
                    readRaf = r
                }
                r.seek(pos)
                return r.read(buf, off, toRead)
            }
        }

        private fun workerLoop(metered: Boolean) {
            val runBlocks = if (metered) 3 else 4 // 768 KB on mobile / 1 MB on Wi-Fi per Range request
            try {
                while (!cancelled && !finished) {
                    val range = claimNext(runBlocks) ?: break
                    try {
                        fetchBlockRange(range.first, range.second)
                    } catch (t: Throwable) {
                        handleWorkerError(range.first, range.second, t)
                        if (t is StreamGoneException || cancelled) break
                    }
                }
            } finally {
                synchronized(lock) {
                    activeWorkers = (activeWorkers - 1).coerceAtLeast(0)
                    lock.notifyAll()
                }
            }
        }

        private fun claimNext(maxRun: Int): Pair<Int, Int>? {
            synchronized(lock) {
                if (cancelled || finished) return null
                val startHint = priorityBlock.coerceIn(0, blockCount - 1)
                var first = -1
                for (i in startHint until blockCount) if (!done[i] && !claimed[i]) { first = i; break }
                if (first < 0) for (i in 0 until startHint) if (!done[i] && !claimed[i]) { first = i; break }
                if (first < 0) return null
                var last = first
                while (last + 1 < blockCount && (last - first + 1) < maxRun && !done[last + 1] && !claimed[last + 1]) last++
                for (i in first..last) claimed[i] = true
                return first to last
            }
        }

        private fun fetchBlockRange(firstBlock: Int, lastBlock: Int) {
            val rangeStart = firstBlock.toLong() * BLOCK_SIZE
            val rangeEnd = minOf(total - 1, (lastBlock.toLong() + 1L) * BLOCK_SIZE - 1)
            val req = if (useHttpRangeHeader) {
                Request.Builder().url(url)
                    .header("User-Agent", ua)
                    .header("Range", "bytes=$rangeStart-$rangeEnd")
                    .build()
            } else {
                val sep = if (url.contains('?')) '&' else '?'
                Request.Builder().url("$url${sep}range=$rangeStart-$rangeEnd")
                    .header("User-Agent", ua).build()
            }
            var lastErr: IOException? = null
            for (attempt in 0 until 5) {
                if (cancelled) return
                val call = Http.streamClient.newCall(req)
                activeCalls.add(call)
                if (cancelled) { call.cancel(); return }
                try {
                    call.execute().use { r ->
                        if (r.code() == 401 || r.code() == 403 || r.code() == 410) throw StreamGoneException("HTTP ${r.code()}")
                        if (!r.isSuccessful) throw IOException("HTTP ${r.code()}")
                        val inp = r.body()!!.byteStream()
                        val buf = ByteArray(64 * 1024)
                        var pos = rangeStart
                        var left = rangeEnd - rangeStart + 1
                        var curBlock = firstBlock
                        var curBlockEnd = minOf(total, (curBlock.toLong() + 1L) * BLOCK_SIZE)
                        RandomAccessFile(part, "rw").use { raf ->
                            raf.seek(rangeStart)
                            while (left > 0 && !cancelled) {
                                val n = inp.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                                if (n < 0) break
                                raf.write(buf, 0, n)
                                pos += n
                                left -= n
                                var newlyCompleted = false
                                synchronized(lock) {
                                    doneBytes = minOf(total, doneBytes + n)
                                    while (curBlock <= lastBlock && pos >= curBlockEnd) {
                                        if (!done[curBlock]) {
                                            done[curBlock] = true
                                            doneBlocks++
                                            newlyCompleted = true
                                        }
                                        curBlock++
                                        curBlockEnd = minOf(total, (curBlock.toLong() + 1L) * BLOCK_SIZE)
                                    }
                                    if (newlyCompleted) lock.notifyAll()
                                }
                                onProgress?.invoke(bufferedFraction)
                            }
                        }
                        if (left > 0 && !cancelled) throw IOException("short read ($left left)")
                        commitIfComplete()
                        return
                    }
                } catch (e: StreamGoneException) {
                    throw e
                } catch (e: IOException) {
                    if (cancelled) return
                    lastErr = e
                    try { Thread.sleep(250L * (attempt + 1) * (attempt + 1).coerceAtMost(3)) } catch (_: InterruptedException) { throw IOException("interrupted") }
                } finally {
                    activeCalls.remove(call)
                }
            }
            throw (lastErr ?: IOException("block fetch failed"))
        }

        private fun commitIfComplete() {
            synchronized(lock) {
                if (finished || cancelled || doneBlocks < blockCount) return
            }
            synchronized(readLock) {
                try { readRaf?.close() } catch (_: Throwable) { }
                readRaf = null
                if (target.exists()) target.delete()
                if (part.renameTo(target)) {
                    backingFile = target
                } else if (part.exists()) {
                    backingFile = part
                }
            }
            var justDone = false
            synchronized(lock) {
                if (!finished && !cancelled) {
                    finished = true
                    doneBytes = total
                    justDone = true
                    lock.notifyAll()
                }
            }
            if (justDone) {
                onProgress?.invoke(1f)
                val committed = backingFile
                onCommitted?.invoke(committed)
                trimCache(target.parentFile)
            }
        }

        private fun handleWorkerError(firstBlock: Int, lastBlock: Int, t: Throwable) {
            synchronized(lock) {
                for (b in firstBlock..lastBlock) if (!done[b]) claimed[b] = false
                if (!cancelled) {
                    if (t is StreamGoneException || ++transientErrors >= 4) {
                        if (error == null) error = t
                    }
                }
                lock.notifyAll()
            }
            if (t is StreamGoneException) cancel()
        }

        fun closeReader() {
            synchronized(readLock) {
                try { readRaf?.close() } catch (_: Throwable) { }
                readRaf = null
            }
        }

        fun cancel() {
            if (finished && error == null) { closeReader(); return }
            cancelled = true
            onProgress = null
            onCommitted = null
            val list = synchronized(activeCalls) { activeCalls.toList() }
            synchronized(lock) { lock.notifyAll() }
            closeReader()
            dlPool.execute {
                list.forEach { try { it.cancel() } catch (_: Throwable) { } }
                if (!finished) part.delete()
            }
        }
    }

    private fun cacheDir(): File = File(SonivaRuntime.cacheDir, "stream").apply { mkdirs() }

    private fun isProgressiveMime(mime: String): Boolean = mime.contains("mp4") || mime.contains("webm") || mime.contains("mpeg")
    private fun extFor(mime: String): String = when {
        mime.contains("webm") -> "webm"
        mime.contains("mpeg") -> "mp3"
        else -> "m4a"
    }

    private fun trimCache(dir: File?) {
        val files = dir?.listFiles()?.filter {
            it.isFile && (it.name.endsWith(".m4a") || it.name.endsWith(".webm") || it.name.endsWith(".mp3") || it.name.endsWith(".aac"))
        }?.sortedByDescending { it.lastModified() } ?: return
        var sum = 0L
        for (f in files) {
            sum += f.length()
            if (sum > MAX_CACHE_BYTES) f.delete()
        }
        // Clean up stale orphaned .part files and abandoned hls_* segment directories from prior killed runs
        val staleCutoff = System.currentTimeMillis() - 600_000L
        dir.listFiles()?.forEach { f ->
            if (f.isFile && f.name.endsWith(".part") && f.lastModified() < staleCutoff) f.delete()
            else if (f.isDirectory && f.name.startsWith("hls_") && f.lastModified() < staleCutoff) {
                f.listFiles()?.forEach { it.delete() }
                f.delete()
            }
        }
    }

    private fun trackKey(videoId: String, itag: Int): String = "${videoId.replace(Regex("[^A-Za-z0-9_-]"), "_")}_$itag"

    private fun getOrCreateTrack(videoId: String, s: Stream): ProgressiveTrack? {
        if (s.contentLength !in 1..MAX_TRACK_BYTES) return null
        val key = trackKey(videoId, s.itag)
        val existing = tracks[key]
        if (existing != null && !existing.cancelled && existing.error == null && existing.total == s.contentLength) {
            return existing
        }
        val target = File(cacheDir(), "$key.${extFor(s.mime)}")
        val pt = ProgressiveTrack(key, videoId, target, s.contentLength, s.indexEnd, s.url, s.userAgent, useHttpRangeHeader = (s.client == "SC_PROG"))
        tracks[key] = pt
        return pt
    }

    /**
     * Starts progressive streaming into local cache and returns as soon as the first 256 KB head block is ready
     * (typically ~0.3s even on mobile) while parallel workers finish the rest in the background.
     */
    fun prepareProgressive(
        videoId: String,
        s: Stream,
        metered: Boolean,
        onProgress: (Float) -> Unit = {},
        isCancelled: () -> Boolean = { false },
    ): ProgressiveTrack? {
        val pt = getOrCreateTrack(videoId, s) ?: return null
        pt.ensureFullDownload(metered, onProgress)
        if (!pt.waitForHead(isCancelled)) return null
        onProgress(pt.bufferedFraction)
        return pt
    }

    /** Prefetches next track: full download on Wi-Fi, lightweight 256 KB head-only warm-up on mobile data. */
    fun prefetch(videoId: String, s: Stream, headOnly: Boolean) {
        if (!isProgressiveMime(s.mime)) return
        dlPool.execute {
            try {
                val pt = getOrCreateTrack(videoId, s) ?: return@execute
                if (headOnly) pt.startHeadOnly() else pt.ensureFullDownload(metered = false)
            } catch (_: Throwable) { }
        }
    }

    @Synchronized
    fun start() {
        if (server != null) return
        val s = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        server = s
        port = s.localPort
        Thread({
            while (true) {
                val c = try { s.accept() } catch (e: IOException) { break }
                Thread({ handle(c) }, "proxy-conn").start()
            }
        }, "proxy-accept").apply { isDaemon = true }.start()
    }

    fun register(key: String, s: Stream, cacheKey: String = key.substringBeforeLast("_")) {
        streams[key] = s
        if (isProgressiveMime(s.mime)) getOrCreateTrack(cacheKey, s)?.ensureFullDownload(metered = false)
    }

    fun url(key: String, adts: Boolean, startMs: Long): String {
        start()
        val ext = streams[key]?.let { extFor(it.mime) } ?: "m4a"
        return if (adts) "http://127.0.0.1:$port/a/$key.aac?t=$startMs" else "http://127.0.0.1:$port/p/$key.$ext"
    }

    fun registerHls(key: String, track: HlsTrack) {
        // Rebind key cleanly without cancelling the live track during seeks
        for ((k, existing) in hlsTracks.entries.toList()) {
            if (existing === track && k != key) hlsTracks.remove(k)
        }
        hlsTracks[key] = track
    }

    fun hlsUrl(key: String, startMs: Long): String {
        start()
        val ext = if (hlsTracks[key]?.isAdts != false) "aac" else "mp3"
        return "http://127.0.0.1:$port/h/$key.$ext?t=${startMs.coerceAtLeast(0L)}"
    }

    fun stopAll(keepVideoId: String? = null) {
        generation.incrementAndGet()
        for (sock in active.keys.toList()) {
            active.remove(sock)?.abort()
            SonivaRuntime.playIo.execute { try { sock.close() } catch (_: Throwable) { } }
        }
        for (sock in activeSocks.keys.toList()) {
            activeSocks.remove(sock)
            SonivaRuntime.playIo.execute { try { sock.close() } catch (_: Throwable) { } }
        }
        for ((k, pt) in tracks.entries.toList()) {
            if (keepVideoId != null && pt.videoId == keepVideoId && !pt.cancelled && pt.error == null) continue
            if (!pt.finished) { pt.cancel(); tracks.remove(k) } else { pt.closeReader(); tracks.remove(k) }
        }
        for ((k, ht) in hlsTracks.entries.toList()) {
            if (keepVideoId != null && ht.videoId == keepVideoId && !ht.cancelled && ht.error == null) {
                ht.wakeReaders()
                continue
            }
            ht.cancel()
            hlsTracks.remove(k)
        }
    }

    fun trimMemory(activeId: String? = null, nextId: String? = null, outgoingId: String? = null) {
        for ((k, pt) in tracks.entries.toList()) {
            if (pt.videoId == activeId || pt.videoId == nextId || pt.videoId == outgoingId) continue
            if (pt.finished) {
                pt.closeReader()
                tracks.remove(k)
            }
        }
    }

    private fun handle(sock: Socket) {
        val gen = generation.get()
        try {
            sock.tcpNoDelay = true
            val input = sock.getInputStream()
            val head = StringBuilder()
            var last4 = 0
            while (true) {
                val b = input.read()
                if (b < 0) break
                head.append(b.toChar())
                last4 = (last4 shl 8) or b
                if (last4 == 0x0D0A0D0A || head.length > 16384) break
            }
            val lines = head.toString().split("\r\n")
            val reqLine = lines.firstOrNull()?.split(" ") ?: return
            if (reqLine.size < 2) return
            val path = reqLine[1]
            val headers = lines.drop(1).filter { it.contains(':') }.associate { it.substringBefore(':').trim().lowercase() to it.substringAfter(':').trim() }
            val isHead = reqLine[0] == "HEAD"
            val out = BufferedOutputStream(sock.getOutputStream(), 32 * 1024)
            val key = path.substringAfter("/").substringAfter("/").substringBefore(".")
            if (path.startsWith("/h/")) {
                val hls = hlsTracks[key]
                if (hls == null) { out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray()); out.flush(); return }
                val t = Regex("[?&]t=(\\d+)").find(path)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
                serveHls(sock, out, hls, t, isHead, gen)
                return
            }
            val stream = streams[key]
            if (stream == null) { out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray()); out.flush(); return }
            if (path.startsWith("/a/")) {
                val t = Regex("[?&]t=(\\d+)").find(path)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
                serveAdts(sock, out, stream, t, isHead, gen)
            } else servePass(sock, out, key, stream, headers["range"], isHead, gen)
        } catch (e: Throwable) {
            if (e is StreamGoneException) lastError = e
            SonivaRuntime.logD(TAG, "conn ended: ${e.message}")
        } finally {
            active.remove(sock)
            activeSocks.remove(sock)
            try { sock.close() } catch (_: IOException) { }
        }
    }

    private fun servePass(sock: Socket, out: OutputStream, key: String, s: Stream, range: String?, head: Boolean, gen: Int) {
        val total = s.contentLength
        var start = 0L; var end = total - 1
        if (range != null && range.startsWith("bytes=")) {
            val r = range.removePrefix("bytes=").split("-")
            start = r.getOrNull(0)?.toLongOrNull() ?: 0L
            r.getOrNull(1)?.toLongOrNull()?.let { end = minOf(it, total - 1) }
        }
        val len = end - start + 1
        val sb = StringBuilder()
        sb.append(if (range != null) "HTTP/1.1 206 Partial Content\r\n" else "HTTP/1.1 200 OK\r\n")
        val ct = s.mime.substringBefore(";").trim().ifEmpty { "audio/mp4" }
        sb.append("Content-Type: $ct\r\nAccept-Ranges: bytes\r\nContent-Length: $len\r\nConnection: close\r\n")
        if (range != null) sb.append("Content-Range: bytes $start-$end/$total\r\n")
        sb.append("\r\n")
        out.write(sb.toString().toByteArray()); out.flush()
        if (head || len <= 0 || generation.get() != gen) return
        val cacheKey = key.substringBeforeLast("_")
        val pt = getOrCreateTrack(cacheKey, s)
        if (pt != null) {
            pt.ensureFullDownload(metered = false)
            activeSocks[sock] = true
            try {
                var pos = start
                val buf = ByteArray(32 * 1024)
                while (pos <= end && generation.get() == gen && !pt.cancelled) {
                    val want = minOf(buf.size.toLong(), end - pos + 1).toInt()
                    val n = pt.readAt(pos, buf, 0, want)
                    if (n <= 0) break
                    out.write(buf, 0, n)
                    pos += n
                    if (pos > end) out.flush()
                }
                out.flush()
            } finally {
                activeSocks.remove(sock)
            }
            return
        }
        RangeStream(s.url, start, end, 2L * 1024 * 1024, s.userAgent, readAhead = false).use { rs ->
            active[sock] = rs
            if (generation.get() != gen) { rs.abort(); return }
            try {
                val buf = ByteArray(32 * 1024)
                while (!rs.closed) {
                    val n = rs.read(buf, 0, buf.size)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    out.flush()
                }
            } finally {
                active.remove(sock)
            }
        }
    }

    private fun serveHls(sock: Socket, out: OutputStream, hls: HlsTrack, startMs: Long, head: Boolean, gen: Int) {
        val ct = if (hls.isAdts) "audio/aac" else "audio/mpeg"
        out.write("HTTP/1.0 200 OK\r\nContent-Type: $ct\r\nConnection: close\r\nCache-Control: no-cache\r\n\r\n".toByteArray())
        out.flush()
        if (head || generation.get() != gen) return
        activeSocks[sock] = true
        try {
            hls.streamFrom(startMs, out) { generation.get() != gen || hls.cancelled }
            out.flush()
        } finally {
            activeSocks.remove(sock)
        }
    }

    private fun serveAdts(sock: Socket, out: OutputStream, s: Stream, startMs: Long, head: Boolean, gen: Int) {
        out.write("HTTP/1.0 200 OK\r\nContent-Type: audio/aac\r\nConnection: close\r\nCache-Control: no-cache\r\n\r\n".toByteArray())
        out.flush()
        if (head || generation.get() != gen) return
        // 1) init + index
        val headerEnd = if (s.indexEnd > 0) s.indexEnd else 65535L
        val headBytes = RangeStream(s.url, 0, headerEnd, ua = s.userAgent).use { it.readBytes() }
        val info = Mp4.parseHeader(headBytes) ?: throw IOException("unsupported mp4")
        // 2) choose segment
        var segOffset = info.firstSegmentOffset
        var segTimeMs = 0L
        for (seg in info.segments) {
            val segEndMs = segTimeMs + seg.durationMs
            if (startMs < segEndMs) break
            segOffset += seg.size; segTimeMs = segEndMs
        }
        if (info.segments.isEmpty()) segOffset = headBytes.size.toLong()
        if (generation.get() != gen) return
        RangeStream(s.url, segOffset, s.contentLength - 1, ua = s.userAgent).use { rs ->
            active[sock] = rs
            if (generation.get() != gen) { rs.abort(); return }
            try {
                Mp4.remuxToAdts(DataInputStream(rs.buffered(64 * 1024)), out, info, skipUntilMs = startMs - segTimeMs)
                out.flush()
            } finally {
                active.remove(sock)
            }
        }
    }

    private fun InputStream.readBytes(): ByteArray {
        val bos = java.io.ByteArrayOutputStream()
        val b = ByteArray(16384)
        while (true) { val n = read(b); if (n < 0) break; bos.write(b, 0, n) }
        return bos.toByteArray()
    }
}

object Mp4 {
    class Segment(val size: Long, val durationMs: Long)
    class Info(
        val aot: Int, val freqIndex: Int, val channels: Int, val sampleRate: Int,
        val timescale: Long, val segments: List<Segment>, val firstSegmentOffset: Long,
        val defaultSampleDuration: Int = 1024, val defaultSampleSize: Int = 0,
    )

    private val rates = intArrayOf(96000, 88200, 64000, 48000, 44100, 32000, 24000, 22050, 16000, 12000, 11025, 8000, 7350)

    private fun u32(b: ByteArray, o: Int): Long = ((b[o].toLong() and 0xFF) shl 24) or ((b[o + 1].toLong() and 0xFF) shl 16) or ((b[o + 2].toLong() and 0xFF) shl 8) or (b[o + 3].toLong() and 0xFF)
    private fun u16(b: ByteArray, o: Int): Int = ((b[o].toInt() and 0xFF) shl 8) or (b[o + 1].toInt() and 0xFF)
    private fun fourcc(b: ByteArray, o: Int) = String(b, o, 4, Charsets.ISO_8859_1)

    private fun find(b: ByteArray, name: String, from: Int = 0, to: Int = b.size): Int {
        val n = name.toByteArray(Charsets.ISO_8859_1)
        var i = from
        while (i <= to - 4) {
            if (b[i] == n[0] && b[i + 1] == n[1] && b[i + 2] == n[2] && b[i + 3] == n[3]) return i - 4 // box start (size precedes)
            i++
        }
        return -1
    }

    fun parseHeader(b: ByteArray): Info? {
        // AudioSpecificConfig from esds
        val esds = find(b, "esds")
        if (esds < 0) return null
        var p = esds + 12 // size(4) type(4) version/flags(4)
        fun descLen(): Int { var len = 0; for (k in 0 until 4) { val c = b[p++].toInt() and 0xFF; len = (len shl 7) or (c and 0x7F); if (c and 0x80 == 0) break }; return len }
        var aot = 2; var freq = 4; var ch = 2
        if ((b[p].toInt() and 0xFF) == 0x03) {
            p++; descLen(); p += 2
            val flags = b[p++].toInt() and 0xFF
            if (flags and 0x80 != 0) p += 2
            if (flags and 0x40 != 0) p += 1 + (b[p].toInt() and 0xFF)
            if (flags and 0x20 != 0) p += 2
        }
        if ((b[p].toInt() and 0xFF) == 0x04) {
            p++; descLen(); p += 13
            if ((b[p].toInt() and 0xFF) == 0x05) {
                p++; descLen()
                val a0 = b[p].toInt() and 0xFF; val a1 = b[p + 1].toInt() and 0xFF
                aot = a0 shr 3
                freq = ((a0 and 0x07) shl 1) or (a1 shr 7)
                ch = (a1 shr 3) and 0x0F
            }
        }
        if (aot == 5 || aot == 29) aot = 2 // HE-AAC → signal LC core, decoder applies implicit SBR
        // timescale
        val mdhd = find(b, "mdhd")
        var timescale = 44100L
        if (mdhd >= 0) {
            val v = b[mdhd + 8].toInt()
            timescale = if (v == 1) u32(b, mdhd + 8 + 4 + 16) else u32(b, mdhd + 8 + 4 + 8)
        }
        // sidx
        val segs = ArrayList<Segment>()
        var first = 0L
        val sidx = find(b, "sidx")
        if (sidx >= 0) {
            val size = u32(b, sidx)
            val v = b[sidx + 8].toInt()
            var q = sidx + 12 + 4 // ref id
            val ts = u32(b, q); q += 4
            val firstOffset: Long
            if (v == 0) { q += 4; firstOffset = u32(b, q); q += 4 } else { q += 8; firstOffset = (u32(b, q) shl 32) or u32(b, q + 4); q += 8 }
            q += 2
            val count = u16(b, q); q += 2
            for (k in 0 until count) {
                if (q + 12 > b.size) break
                val refSize = u32(b, q) and 0x7FFFFFFF
                val dur = u32(b, q + 4)
                segs.add(Segment(refSize, dur * 1000 / maxOf(ts, 1)))
                q += 12
            }
            first = sidx + size + firstOffset
        }
        val rate = rates.getOrElse(freq) { 44100 }
        var defDur = 1024; var defSize = 0
        val trex = find(b, "trex")
        if (trex >= 0 && trex + 28 <= b.size) {
            val td = u32(b, trex + 20).toInt(); val ts2 = u32(b, trex + 24).toInt()
            if (td > 0) defDur = td
            if (ts2 > 0) defSize = ts2
        }
        return Info(aot, freq, ch, rate, timescale, segs, first, defDur, defSize)
    }

    private fun adtsHeader(info: Info, size: Int, h: ByteArray) {
        val len = size + 7
        val profile = (info.aot - 1).coerceIn(0, 3)
        h[0] = 0xFF.toByte()
        h[1] = 0xF1.toByte()
        h[2] = ((profile shl 6) or (info.freqIndex shl 2) or (info.channels shr 2)).toByte()
        h[3] = (((info.channels and 3) shl 6) or (len shr 11)).toByte()
        h[4] = ((len shr 3) and 0xFF).toByte()
        h[5] = (((len and 7) shl 5) or 0x1F).toByte()
        h[6] = 0xFC.toByte()
    }

    /** Reads moof/mdat pairs sequentially and writes every AAC access unit as an ADTS frame. */
    fun remuxToAdts(input: DataInputStream, out: OutputStream, info: Info, skipUntilMs: Long) {
        val hdr = ByteArray(7)
        var buf = ByteArray(8192)
        var elapsedTicks = 0L
        val skipTicks = maxOf(0L, skipUntilMs) * info.timescale / 1000
        var sampleSizes = IntArray(0)
        var sampleDurs = IntArray(0)
        var pendingSkip = 0L
        while (true) {
            val size: Long
            val type: String
            try {
                size = input.readInt().toLong() and 0xFFFFFFFFL
                val t = ByteArray(4); input.readFully(t); type = String(t, Charsets.ISO_8859_1)
            } catch (e: EOFException) { return }
            var bodyLen = size - 8
            if (size == 1L) { bodyLen = input.readLong() - 16 }
            when (type) {
                "moof" -> {
                    val body = ByteArray(bodyLen.toInt()); input.readFully(body)
                    val parsed = parseMoof(body, size.toInt(), info.defaultSampleDuration, info.defaultSampleSize)
                    sampleSizes = parsed.first; sampleDurs = parsed.second
                    pendingSkip = parsed.third
                }
                "mdat" -> {
                    var left = bodyLen
                    if (pendingSkip > 0) { input.skipFully(pendingSkip); left -= pendingSkip; pendingSkip = 0 }
                    for (k in sampleSizes.indices) {
                        val sz = sampleSizes[k]
                        if (sz > left) break
                        if (buf.size < sz) buf = ByteArray(sz)
                        input.readFully(buf, 0, sz)
                        left -= sz
                        val d = sampleDurs[k]
                        if (elapsedTicks + d > skipTicks) {
                            adtsHeader(info, sz, hdr)
                            out.write(hdr); out.write(buf, 0, sz)
                        }
                        elapsedTicks += d
                    }
                    if (left > 0) input.skipFully(left)
                    sampleSizes = IntArray(0)
                    out.flush()
                }
                else -> input.skipFully(bodyLen)
            }
        }
    }

    private fun DataInputStream.skipFully(n: Long) {
        var left = n
        val b = ByteArray(8192)
        while (left > 0) { val r = read(b, 0, minOf(left, 8192L).toInt()); if (r < 0) throw EOFException(); left -= r }
    }

    /** returns sample sizes, durations and bytes to skip at mdat start (data_offset beyond mdat header). */
    private fun parseMoof(b: ByteArray, moofSize: Int, initDefDur: Int = 1024, initDefSize: Int = 0): Triple<IntArray, IntArray, Long> {
        var defDur = initDefDur; var defSize = initDefSize
        val sizes = ArrayList<Int>(); val durs = ArrayList<Int>()
        var dataOffset = -1L
        var p = 0
        fun walk(start: Int, end: Int) {
            var q = start
            while (q + 8 <= end) {
                val sz = u32(b, q).toInt(); val t = fourcc(b, q + 4)
                if (sz < 8) return
                when (t) {
                    "traf" -> walk(q + 8, q + sz)
                    "tfhd" -> {
                        val flags = (u32(b, q + 8) and 0xFFFFFF).toInt()
                        var r = q + 16
                        if (flags and 0x01 != 0) r += 8
                        if (flags and 0x02 != 0) r += 4
                        if (flags and 0x08 != 0) { defDur = u32(b, r).toInt(); r += 4 }
                        if (flags and 0x10 != 0) { defSize = u32(b, r).toInt(); r += 4 }
                    }
                    "trun" -> {
                        val flags = (u32(b, q + 8) and 0xFFFFFF).toInt()
                        val count = u32(b, q + 12).toInt()
                        var r = q + 16
                        if (flags and 0x01 != 0) { if (dataOffset < 0) dataOffset = u32(b, r); r += 4 }
                        if (flags and 0x04 != 0) r += 4
                        for (k in 0 until count) {
                            var d = defDur; var s = defSize
                            if (flags and 0x100 != 0) { d = u32(b, r).toInt(); r += 4 }
                            if (flags and 0x200 != 0) { s = u32(b, r).toInt(); r += 4 }
                            if (flags and 0x400 != 0) r += 4
                            if (flags and 0x800 != 0) r += 4
                            sizes.add(s); durs.add(d)
                        }
                    }
                }
                q += sz
            }
        }
        walk(p, b.size)
        // data_offset is relative to moof start; mdat payload begins at moofSize + 8
        val skip = if (dataOffset > 0) maxOf(0L, dataOffset - (moofSize + 8)) else 0L
        return Triple(sizes.toIntArray(), durs.toIntArray(), skip)
    }
}

/**
 * Parallel range downloader + local ADTS AAC file cache.
 * Required on Android 4.x (where Stagefright's HTTPBase may lack libchromium_net and abort on http:// URLs),
 * and enables instant native FileDescriptor seeking without restarting MediaPlayer.
 */
object AdtsCache {
    data class LocalAdts(val file: File, val baseOffsetMs: Long, val isFullTrack: Boolean, val nextWindowMs: Long)

    private val dlPool = Executors.newFixedThreadPool(4) { r ->
        Thread(r, "adts-dl").apply { isDaemon = true; priority = Thread.MIN_PRIORITY + 1 }
    }
    private const val FULL_TRACK_LIMIT = 12L * 1024 * 1024
    private const val WINDOW_BYTES = 1536L * 1024
    private const val MAX_CACHE_BYTES = 48L * 1024 * 1024

    fun prepare(cacheDir: File, videoId: String, s: Stream, startMs: Long): LocalAdts {
        val dir = File(cacheDir, "adts").apply { mkdirs() }
        val safeId = videoId.replace(Regex("[^A-Za-z0-9_-]"), "_")
        val fullFile = File(dir, "${safeId}_${s.itag}.aac")
        if (fullFile.exists() && fullFile.length() > 256) {
            fullFile.setLastModified(System.currentTimeMillis())
            return LocalAdts(fullFile, 0L, true, -1L)
        }
        val total = if (s.contentLength > 0L) s.contentLength else probeContentLength(s.url, s.userAgent)
        if (total in 1..FULL_TRACK_LIMIT) {
            val stamp = System.nanoTime()
            val mp4Tmp = File(dir, "${safeId}_$stamp.mp4.tmp")
            val aacTmp = File(dir, "${safeId}_$stamp.aac.tmp")
            try {
                downloadParallel(s.url, 0L, total - 1, mp4Tmp, s.userAgent)
                val headLen = minOf(total, if (s.indexEnd > 0) s.indexEnd + 1 else 65536L).toInt()
                val head = ByteArray(headLen)
                FileInputStream(mp4Tmp).use { it.readFullyBytes(head) }
                val info = Mp4.parseHeader(head) ?: throw IOException("MP4 ヘッダーを解析できません")
                val segStart = if (info.firstSegmentOffset > 0) info.firstSegmentOffset else headLen.toLong()
                FileInputStream(mp4Tmp).use { fis ->
                    fis.skipFullyBytes(segStart)
                    BufferedOutputStream(FileOutputStream(aacTmp), 64 * 1024).use { out ->
                        Mp4.remuxToAdts(DataInputStream(BufferedInputStream(fis, 64 * 1024)), out, info, 0L)
                    }
                }
                if (aacTmp.length() <= 0L) throw IOException("AAC 変換結果が空です")
                if (fullFile.exists()) fullFile.delete()
                if (!aacTmp.renameTo(fullFile)) aacTmp.copyTo(fullFile, overwrite = true)
                trimCache(dir)
                return LocalAdts(fullFile, 0L, true, -1L)
            } finally {
                mp4Tmp.delete(); aacTmp.delete()
            }
        }
        // Long mix / podcast (> 12 MB): download & remux a ~3 MB segment window around startMs
        val headerEnd = if (s.indexEnd > 0) s.indexEnd else 65535L
        val head = ByteArray((headerEnd + 1).toInt())
        RangeStream(s.url, 0, headerEnd, ua = s.userAgent).use { it.readFullyBytes(head) }
        val info = Mp4.parseHeader(head) ?: throw IOException("MP4 ヘッダーを解析できません")
        var segOffset = info.firstSegmentOffset
        var segTimeMs = 0L
        var idx = 0
        while (idx < info.segments.size) {
            val seg = info.segments[idx]
            if (startMs < segTimeMs + seg.durationMs) break
            segOffset += seg.size; segTimeMs += seg.durationMs; idx++
        }
        var winBytes = 0L
        var endTimeMs = segTimeMs
        var j = idx
        while (j < info.segments.size && (winBytes < WINDOW_BYTES || j == idx)) {
            winBytes += info.segments[j].size
            endTimeMs += info.segments[j].durationMs
            j++
        }
        val endOffset = if (winBytes > 0) minOf(segOffset + winBytes - 1, total - 1) else total - 1
        val stamp = System.nanoTime()
        val mp4Tmp = File(dir, "win_${safeId}_$stamp.mp4.tmp")
        val winFile = File(dir, "win_${safeId}_${startMs}.aac")
        try {
            downloadParallel(s.url, segOffset, endOffset, mp4Tmp, s.userAgent)
            FileInputStream(mp4Tmp).use { fis ->
                BufferedOutputStream(FileOutputStream(winFile), 64 * 1024).use { out ->
                    Mp4.remuxToAdts(DataInputStream(BufferedInputStream(fis, 64 * 1024)), out, info, startMs - segTimeMs)
                }
            }
            trimCache(dir)
            val nextMs = if (j < info.segments.size && endOffset < total - 1) endTimeMs else -1L
            return LocalAdts(winFile, startMs, false, nextMs)
        } finally {
            mp4Tmp.delete()
        }
    }

    private fun probeContentLength(url: String, ua: String): Long {
        val req = Request.Builder().url(url).header("User-Agent", ua).header("Range", "bytes=0-0").build()
        return try {
            Http.streamClient.newCall(req).execute().use { r ->
                if (r.code() == 206) {
                    r.header("Content-Range")?.substringAfter('/', "")?.trim()?.toLongOrNull() ?: -1L
                } else {
                    r.header("Content-Length")?.trim()?.toLongOrNull() ?: -1L
                }
            }
        } catch (_: Throwable) {
            -1L
        }
    }

    private fun downloadParallel(url: String, from: Long, to: Long, target: File, ua: String) {
        val len = to - from + 1
        RandomAccessFile(target, "rw").use { it.setLength(len) }
        val parts = when {
            len < 512 * 1024 -> 1
            len < 1536 * 1024 -> 2
            else -> 4
        }
        val slice = (len + parts - 1) / parts
        val tasks = ArrayList<Callable<Unit>>(parts)
        for (i in 0 until parts) {
            val sStart = from + i * slice
            if (sStart > to) break
            val sEnd = minOf(sStart + slice - 1, to)
            val fileOff = sStart - from
            tasks.add(Callable {
                RandomAccessFile(target, "rw").use { raf ->
                    raf.seek(fileOff)
                    RangeStream(url, sStart, sEnd, 1L shl 20, ua).use { rs ->
                        val buf = ByteArray(32 * 1024)
                        while (true) {
                            val n = rs.read(buf)
                            if (n < 0) break
                            raf.write(buf, 0, n)
                        }
                    }
                }
            })
        }
        val futures = tasks.map { dlPool.submit(it) }
        for (f in futures) {
            try { f.get() } catch (e: java.util.concurrent.ExecutionException) {
                futures.forEach { it.cancel(true) }
                throw (e.cause ?: e)
            }
        }
    }

    private fun InputStream.readFullyBytes(dst: ByteArray) {
        var off = 0
        while (off < dst.size) {
            val n = read(dst, off, dst.size - off)
            if (n < 0) break
            off += n
        }
    }

    private fun InputStream.skipFullyBytes(count: Long) {
        var left = count
        val buf = ByteArray(8192)
        while (left > 0) {
            val n = read(buf, 0, minOf(left, buf.size.toLong()).toInt())
            if (n < 0) break
            left -= n
        }
    }

    private fun trimCache(dir: File) {
        val files = dir.listFiles()?.filter { it.isFile && it.name.endsWith(".aac") }?.sortedByDescending { it.lastModified() } ?: return
        var sum = 0L
        for (f in files) {
            sum += f.length()
            if (sum > MAX_CACHE_BYTES) f.delete()
        }
    }
}
