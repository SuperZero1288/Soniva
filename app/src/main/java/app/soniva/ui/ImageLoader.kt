package app.soniva.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import app.soniva.App
import app.soniva.R
import app.soniva.net.Http
import okhttp3.Request
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.Executors

/** Small image pipeline: memory LRU + disk cache + down-sampled decode. No AndroidX needed. */
object ImageLoader {
    private lateinit var dir: File
    private lateinit var mem: LruCache<String, Bitmap>
    /** Tracks the latest decoded bitmap per canonical artwork URL (any size) so Now Playing can display instantly on frame 0 while upgrading to full resolution. */
    private val baseIndex = object : LinkedHashMap<String, String>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean = size > 128
    }
    private val pool = Executors.newFixedThreadPool(if (android.os.Build.VERSION.SDK_INT <= 28) 2 else 3)
    private val inflight = HashMap<String, MutableList<(Bitmap?) -> Unit>>()
    private val HEX_DIGITS = "0123456789abcdef".toCharArray()

    fun init(ctx: Context) {
        dir = File(ctx.cacheDir, "img").apply { mkdirs() }
        val maxMem = Runtime.getRuntime().maxMemory()
        val cap = if (android.os.Build.VERSION.SDK_INT <= 28 || maxMem <= 200L * 1024 * 1024) 8 * 1024 * 1024 else 14 * 1024 * 1024
        val max = minOf((maxMem / 10).toInt(), cap).coerceAtLeast(2 * 1024 * 1024)
        mem = object : LruCache<String, Bitmap>(max) {
            override fun sizeOf(key: String, value: Bitmap) = value.rowBytes * value.height
        }
    }

    fun trimMemory(level: Int) {
        if (!::mem.isInitialized) return
        if (level >= 15) {
            mem.evictAll()
        } else if (level >= 10) {
            mem.trimToSize(mem.maxSize() / 2)
        }
    }

    /** Re-size googleusercontent / ytimg thumbnails to the size we need. */
    fun sized(url: String, px: Int): String {
        val s = px.coerceIn(60, 1200)
        return when {
            url.contains("googleusercontent.com") || url.contains("ggpht.com") -> {
                val i = url.lastIndexOf('=')
                if (i > url.indexOf("googleusercontent.com").coerceAtLeast(url.indexOf("ggpht.com"))) url.substring(0, i) + "=w$s-h$s-l90-rj" else "$url=w$s-h$s-l90-rj"
            }
            else -> url
        }
    }

    /** Canonical base key stripping googleusercontent / ggpht size suffix so any cached size can bridge frame 0 immediately. */
    fun canonicalKey(url: String): String {
        val gIdx = url.indexOf("googleusercontent.com").coerceAtLeast(url.indexOf("ggpht.com"))
        if (gIdx >= 0) {
            val eq = url.lastIndexOf('=')
            if (eq > gIdx) return url.substring(0, eq)
        }
        return url
    }

    private fun recordCached(sizedKey: String, bmp: Bitmap) {
        mem.put(sizedKey, bmp)
        val base = canonicalKey(sizedKey)
        synchronized(baseIndex) {
            val prevKey = baseIndex[base]
            val prevBmp = if (prevKey != null) mem.get(prevKey) else null
            // Prefer keeping the highest-resolution cached key for this artwork URL
            if (prevBmp == null || prevBmp.isRecycled || bmp.width >= prevBmp.width) {
                baseIndex[base] = sizedKey
            }
        }
    }

    /** Returns any live in-memory cached bitmap for [url] regardless of requested pixel size. */
    fun anyCached(url: String?): Bitmap? {
        if (url.isNullOrEmpty() || !::mem.isInitialized) return null
        val key = synchronized(baseIndex) { baseIndex[canonicalKey(url)] } ?: return null
        return mem.get(key)?.takeIf { !it.isRecycled }
    }

    fun load(view: ArtView, url: String?, px: Int) {
        view.setTag(R.id.tag_image, url)
        if (url.isNullOrEmpty()) { view.setBitmap(null, false); return }
        val key = sized(url, px)
        val hit = mem.get(key)?.takeIf { !it.isRecycled }
        if (hit != null) { view.setBitmap(hit, false); return }
        view.setBitmap(null, false)
        get(key, px) { b -> if (view.getTag(R.id.tag_image) == url) view.setBitmap(b) }
    }

    /**
     * Frame-0 synchronized artwork loader for Now Playing:
     * 1) If exact [px] resolution is already in RAM (e.g. prefetched queue neighbor), sets it synchronously on frame 0.
     * 2) Otherwise, if any smaller thumbnail for the same URL is already in RAM (from Home/Search/Queue), sets THAT
     *    synchronously on frame 0 (matching title update timing with zero blank flash) and silently upgrades to [px] without re-fading.
     */
    fun loadImmediate(view: ArtView, url: String?, px: Int, onUpgrade: ((Bitmap) -> Unit)? = null) {
        val prevUrl = view.getTag(R.id.tag_image) as? String
        val urlChanged = prevUrl != null && prevUrl != url
        view.setTag(R.id.tag_image, url)
        if (url.isNullOrEmpty()) { view.setBitmap(null, false); return }
        val key = sized(url, px)
        val exact = mem.get(key)?.takeIf { !it.isRecycled }
        if (exact != null) {
            view.setBitmap(exact, animate = urlChanged)
            return
        }
        val bridge = anyCached(url)
        val hadBridge = bridge != null
        if (bridge != null) {
            view.setBitmap(bridge, animate = urlChanged)
        } else if (!urlChanged || view.currentBitmap == null) {
            view.setBitmap(null, animate = false)
        }
        get(key, px) { b ->
            if (view.getTag(R.id.tag_image) == url && b != null && !b.isRecycled) {
                view.setBitmap(b, animate = !hadBridge)
                if (hadBridge) onUpgrade?.invoke(b)
            }
        }
    }

    /** Warms the in-memory artwork cache at [px] so Next/Previous/Swipe renders full-res artwork on frame 0. */
    fun prefetch(url: String?, px: Int) {
        if (url.isNullOrEmpty() || !::mem.isInitialized) return
        val key = sized(url, px)
        if (mem.get(key)?.takeIf { !it.isRecycled } != null) return
        get(key, px) { }
    }

    fun get(url: String, px: Int, cb: (Bitmap?) -> Unit) {
        mem.get(url)?.takeIf { !it.isRecycled }?.let { cb(it); return }
        synchronized(inflight) {
            val l = inflight[url]
            if (l != null) { l.add(cb); return }
            inflight[url] = mutableListOf(cb)
        }
        pool.execute {
            val b = try { fetch(url, px) } catch (t: Throwable) { null }
            if (b != null) recordCached(url, b)
            val cbs = synchronized(inflight) { inflight.remove(url) } ?: return@execute
            App.main.post { cbs.forEach { it(b) }; if (b != null) GlassLayout.markAllDirty() }
        }
    }

    private fun md5(s: String): String {
        val d = MessageDigest.getInstance("MD5").digest(s.toByteArray())
        val out = CharArray(d.size * 2)
        for (i in d.indices) {
            val v = d[i].toInt() and 0xFF
            out[i * 2] = HEX_DIGITS[v ushr 4]
            out[i * 2 + 1] = HEX_DIGITS[v and 0x0F]
        }
        return String(out)
    }

    private fun fetch(url: String, px: Int): Bitmap? {
        val f = File(dir, md5(url))
        if (!f.exists() || f.length() == 0L) {
            if (url.startsWith(app.soniva.player.LocalMusic.ART_SCHEME)) {
                val bytes = app.soniva.player.LocalMusic.loadArtworkBytes(App.instance, url) ?: return null
                val tmp = File(dir, f.name + ".tmp")
                tmp.outputStream().use { it.write(bytes) }
                tmp.renameTo(f)
            } else {
                val req = Request.Builder().url(url).header("User-Agent", Http.desktopUA).build()
                Http.client.newCall(req).execute().use { r ->
                    if (!r.isSuccessful) return null
                    val tmp = File(dir, f.name + ".tmp")
                    r.body()!!.byteStream().use { input -> tmp.outputStream().use { input.copyTo(it) } }
                    tmp.renameTo(f)
                }
            }
        }
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.path, o)
        var sample = 1
        while (o.outWidth / (sample * 2) >= px && o.outHeight / (sample * 2) >= px) sample *= 2
        val o2 = BitmapFactory.Options().apply { inSampleSize = sample; inPreferredConfig = Bitmap.Config.RGB_565 }
        return BitmapFactory.decodeFile(f.path, o2)
    }

    fun clear() {
        mem.evictAll()
        synchronized(baseIndex) { baseIndex.clear() }
        dir.listFiles()?.forEach { it.delete() }
        dir.parentFile?.let { File(it, "adts").listFiles()?.forEach { f -> f.delete() } }
    }
}
