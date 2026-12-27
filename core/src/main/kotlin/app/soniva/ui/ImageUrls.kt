package app.soniva.ui

/** Pure URL sizing & canonical cache key helpers shared by Android ImageLoader, Desktop image cache, and DiscordRpc. */
object ImageUrls {
    /** Re-size googleusercontent / ytimg thumbnails to the size we need. */
    fun sized(url: String, px: Int): String {
        val s = px.coerceIn(60, 1200)
        return when {
            url.contains("googleusercontent.com") || url.contains("ggpht.com") -> {
                val i = url.lastIndexOf('=')
                if (i > url.indexOf("googleusercontent.com").coerceAtLeast(url.indexOf("ggpht.com"))) {
                    url.substring(0, i) + "=w$s-h$s-l90-rj"
                } else {
                    "$url=w$s-h$s-l90-rj"
                }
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
}
