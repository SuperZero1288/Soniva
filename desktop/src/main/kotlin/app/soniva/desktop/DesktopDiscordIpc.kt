package app.soniva.desktop

import app.soniva.Prefs
import app.soniva.SonivaRuntime
import app.soniva.discord.DiscordRpc
import app.soniva.model.Song
import app.soniva.player.PState
import app.soniva.player.Player
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.io.RandomAccessFile
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.SelectionKey
import java.nio.channels.Selector
import java.nio.channels.SocketChannel
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * Zero-dependency Desktop Discord Local IPC client (Windows named pipe \\.\pipe\discord-ipc-N,
 * macOS/Linux Unix domain socket via JDK StandardProtocolFamily.UNIX).
 * Uses bounded timeouts so a hung/restarting Discord client never blocks `soniva-discord-ipc`,
 * and requires zero `java.management` dependency (`ProcessHandle.current().pid()`).
 */
object DesktopDiscordIpc {
    private const val OP_HANDSHAKE = 0
    private const val OP_FRAME = 1
    private const val OP_CLOSE = 2
    private const val OP_PING = 3
    private const val OP_PONG = 4
    private const val IO_TIMEOUT_MS = 2500L

    private interface IpcPipe : AutoCloseable {
        fun writeFully(data: ByteArray)
        fun readFully(dst: ByteArray): Boolean
    }

    private class WinNamedPipe(private val raf: RandomAccessFile) : IpcPipe {
        override fun writeFully(data: ByteArray) = raf.write(data)
        override fun readFully(dst: ByteArray): Boolean {
            // Poll available length briefly so a wedged Discord pipe never blocks forever!
            val deadline = System.nanoTime() + IO_TIMEOUT_MS * 1_000_000L
            var off = 0
            while (off < dst.size) {
                while (raf.length() <= 0L && System.nanoTime() < deadline) {
                    Thread.sleep(15)
                }
                if (raf.length() <= 0L && System.nanoTime() >= deadline) return false
                val n = raf.read(dst, off, dst.size - off)
                if (n < 0) return false
                off += n
            }
            return true
        }
        override fun close() { try { raf.close() } catch (_: Throwable) { } }
    }

    private class UnixSocketPipe(private val ch: SocketChannel) : IpcPipe {
        init {
            ch.configureBlocking(false)
        }

        private fun waitReady(ops: Int, deadlineNs: Long): Boolean {
            val remMs = ((deadlineNs - System.nanoTime()) / 1_000_000L).coerceAtLeast(1L)
            Selector.open().use { sel ->
                ch.register(sel, ops)
                return sel.select(remMs) > 0
            }
        }

        override fun writeFully(data: ByteArray) {
            val bb = ByteBuffer.wrap(data)
            val deadline = System.nanoTime() + IO_TIMEOUT_MS * 1_000_000L
            while (bb.hasRemaining()) {
                val n = ch.write(bb)
                if (n == 0) {
                    if (System.nanoTime() >= deadline || !waitReady(SelectionKey.OP_WRITE, deadline)) {
                        throw IOException("Discord IPC write timeout")
                    }
                }
            }
        }

        override fun readFully(dst: ByteArray): Boolean {
            val bb = ByteBuffer.wrap(dst)
            val deadline = System.nanoTime() + IO_TIMEOUT_MS * 1_000_000L
            while (bb.hasRemaining()) {
                val n = ch.read(bb)
                if (n < 0) return false
                if (n == 0) {
                    if (System.nanoTime() >= deadline || !waitReady(SelectionKey.OP_READ, deadline)) {
                        return false
                    }
                }
            }
            return true
        }

        override fun close() { try { ch.close() } catch (_: Throwable) { } }
    }

    private val sched = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "soniva-discord-ipc").apply { isDaemon = true }
    }
    private var pipe: IpcPipe? = null
    private var connectedAppId: String = ""
    private var lastPayload: String? = null
    private var debounceTask: ScheduledFuture<*>? = null
    private var retryBlockedUntilMs = 0L

    @Volatile var status: String = "未接続"
        private set

    val isActive: Boolean get() = pipe != null

    /** Always uses native Desktop Discord Rich Presence (local IPC) with zero user token required. */
    fun onPlayback(forceRefresh: Boolean = false) {
        if (!Prefs.discordRpc) {
            disconnect()
            return
        }
        val delayMs = if (forceRefresh) 120L else 450L
        sched.execute {
            debounceTask?.cancel(false)
            debounceTask = sched.schedule({
                if (forceRefresh) lastPayload = null
                // Sample live playback snapshot AFTER debounce so timestamps are never shifted stale!
                pushActivity(Player.current, Player.state, Player.position, Player.duration)
            }, delayMs, TimeUnit.MILLISECONDS)
        }
    }

    fun disconnect() {
        sched.execute {
            debounceTask?.cancel(false)
            debounceTask = null
            lastPayload = null
            closePipe()
            status = "未接続"
        }
    }

    private fun closePipe() {
        val p = pipe
        pipe = null
        connectedAppId = ""
        if (p != null) {
            try { sendFrame(p, OP_CLOSE, "{}") } catch (_: Throwable) { }
            try { p.close() } catch (_: Throwable) { }
        }
    }

    private fun ensureConnected(appId: String): IpcPipe? {
        val existing = pipe
        if (existing != null && connectedAppId == appId) return existing
        if (existing != null) closePipe()
        val now = SonivaRuntime.uptimeMs()
        if (now < retryBlockedUntilMs) return null

        val opened = openAnyIpcSocket()
        if (opened == null) {
            status = "Discord 未起動"
            retryBlockedUntilMs = now + 8_000L
            return null
        }
        return try {
            val hs = JSONObject().put("v", 1).put("client_id", appId).toString()
            sendFrame(opened, OP_HANDSHAKE, hs)
            val resp = readFrame(opened)
            if (resp == null || resp.first == OP_CLOSE) {
                opened.close()
                status = "IPC ハンドシェイク失敗"
                retryBlockedUntilMs = now + 10_000L
                null
            } else {
                pipe = opened
                connectedAppId = appId
                status = "接続済み (Discord Rich Presence)"
                opened
            }
        } catch (_: Throwable) {
            try { opened.close() } catch (_: Throwable) { }
            status = "Discord 未起動"
            retryBlockedUntilMs = now + 8_000L
            null
        }
    }

    private fun pushActivity(song: Song?, st: PState, pos: Long, dur: Long) {
        val appId = DiscordRpc.effectiveAppId()
        if (song == null || st == PState.IDLE || st == PState.ERROR) {
            val p = pipe ?: return
            sendSetActivity(p, null)
            return
        }
        val p = ensureConnected(appId) ?: return
        val act = JSONObject()
        act.put("type", 2) // LISTENING
        act.put("name", DiscordRpc.resolveActivityName(song))
        if (Prefs.discordShowTitle && song.title.isNotBlank()) {
            act.put("details", song.title.take(127).padEnd(2, ' '))
        }
        if (Prefs.discordShowArtist) {
            act.put("state", song.artistText.ifEmpty { "Soniva" }.take(127).padEnd(2, ' '))
        }
        if (Prefs.discordShowTimestamps && st == PState.PLAYING && dur > 0L) {
            val start = System.currentTimeMillis() - pos
            act.put("timestamps", JSONObject().put("start", start).put("end", start + dur))
        }
        val assets = JSONObject()
        if (Prefs.discordShowArt) {
            DiscordRpc.artworkUrls(song).firstOrNull()?.let { assets.put("large_image", it) }
        }
        if (Prefs.discordShowAlbum) {
            val alb = (song.album?.name ?: song.title).trim()
            if (alb.isNotEmpty()) assets.put("large_text", alb.take(127).padEnd(2, ' '))
        }
        if (st != PState.PLAYING) assets.put("small_text", "一時停止中")
        if (assets.length() > 0) act.put("assets", assets)

        val buttons = DiscordRpc.resolveButtons(song)
        if (buttons.isNotEmpty()) {
            val arr = JSONArray()
            for ((label, url) in buttons) {
                val safeUrl = if (url.startsWith("https://", ignoreCase = true) || url.startsWith("http://", ignoreCase = true)) {
                    url
                } else {
                    "https://soundcloud.com"
                }
                arr.put(JSONObject().put("label", label.take(32)).put("url", safeUrl))
            }
            act.put("buttons", arr)
        }
        sendSetActivity(p, act)
    }

    private fun sendSetActivity(p: IpcPipe, activity: JSONObject?) {
        val args = JSONObject().put("pid", currentPid())
        if (activity != null) args.put("activity", activity) else args.put("activity", JSONObject.NULL)
        val cmd = JSONObject()
            .put("cmd", "SET_ACTIVITY")
            .put("args", args)
            .put("nonce", UUID.randomUUID().toString())
        val dedup = args.toString()
        if (dedup == lastPayload) return
        try {
            sendFrame(p, OP_FRAME, cmd.toString())
            val resp = readFrame(p)
            if (resp != null && resp.first == OP_PING) {
                sendFrame(p, OP_PONG, resp.second)
            }
            lastPayload = dedup
        } catch (_: Throwable) {
            closePipe()
            status = "再接続待ち"
            retryBlockedUntilMs = SonivaRuntime.uptimeMs() + 5_000L
        }
    }

    private fun sendFrame(p: IpcPipe, op: Int, json: String) {
        val body = json.toByteArray(Charsets.UTF_8)
        val bb = ByteBuffer.allocate(8 + body.size).order(ByteOrder.LITTLE_ENDIAN)
        bb.putInt(op)
        bb.putInt(body.size)
        bb.put(body)
        p.writeFully(bb.array())
    }

    private fun readFrame(p: IpcPipe): Pair<Int, String>? {
        val hdr = ByteArray(8)
        if (!p.readFully(hdr)) return null
        val bb = ByteBuffer.wrap(hdr).order(ByteOrder.LITTLE_ENDIAN)
        val op = bb.int
        val len = bb.int
        if (len !in 0..(2 * 1024 * 1024)) return null
        val body = ByteArray(len)
        if (len > 0 && !p.readFully(body)) return null
        return op to String(body, Charsets.UTF_8)
    }

    private fun openAnyIpcSocket(): IpcPipe? {
        val os = System.getProperty("os.name", "").lowercase()
        if ("win" in os) {
            for (i in 0..9) {
                try {
                    return WinNamedPipe(RandomAccessFile("\\\\.\\pipe\\discord-ipc-$i", "rw"))
                } catch (_: IOException) { }
            }
            return null
        }
        val dirs = listOfNotNull(
            System.getenv("XDG_RUNTIME_DIR"),
            System.getenv("TMPDIR"),
            System.getenv("TMP"),
            System.getenv("TEMP"),
            "/tmp",
        ).flatMap { base ->
            listOf(base, "$base/app/com.discordapp.Discord", "$base/snap.discord")
        }.distinct()
        for (dir in dirs) {
            for (i in 0..9) {
                val path = Path.of(dir, "discord-ipc-$i")
                if (!Files.exists(path)) continue
                try {
                    val ch = SocketChannel.open(StandardProtocolFamily.UNIX)
                    ch.connect(UnixDomainSocketAddress.of(path))
                    return UnixSocketPipe(ch)
                } catch (_: Throwable) { }
            }
        }
        return null
    }

    private fun currentPid(): Long = try {
        ProcessHandle.current().pid()
    } catch (_: Throwable) {
        1L
    }
}
