package app.soniva

import app.soniva.auth.Accounts
import app.soniva.auth.SavedAccount
import app.soniva.discord.DiscordRpc
import app.soniva.model.Artist
import app.soniva.model.Playlist
import app.soniva.model.Shelf
import app.soniva.model.Song
import app.soniva.net.Http
import app.soniva.net.LrcParser
import app.soniva.net.LyricLine
import app.soniva.net.LyricsResult
import app.soniva.net.LyricsSource
import app.soniva.net.SoundCloud
import app.soniva.net.YTM
import app.soniva.player.AudioNorm
import app.soniva.player.Mp4
import app.soniva.player.OutroTrim
import app.soniva.player.PosSanitizer
import app.soniva.player.RangeStream
import app.soniva.player.StreamProxy
import app.soniva.screens.ArtSeekEdge
import app.soniva.screens.AudioRoute
import app.soniva.screens.SpeedDialData
import app.soniva.screens.TitleScrollMath
import app.soniva.ui.Blur
import app.soniva.ui.Ic
import app.soniva.ui.SubeanaTypography
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class CoreCheckTest {
    @Test
    fun mp4HeaderAndAdtsRemuxAcrossFragments() {
        // Minimal valid esds (AAC-LC, 44100 Hz idx=4, 2ch -> 0x12 0x10)
        val header = byteArrayOf(
            0, 0, 0, 0x25, 'e'.code.toByte(), 's'.code.toByte(), 'd'.code.toByte(), 's'.code.toByte(),
            0, 0, 0, 0, 0x03, 0x19, 0, 1, 0, 0x04, 0x11, 0x40, 0x15, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0x05, 0x02, 0x12, 0x10, 0
        )
        val info = Mp4.parseHeader(header)
        assertNotNull(info)
        assertEquals(2, info!!.aot)
        assertEquals(4, info.freqIndex)
        assertEquals(2, info.channels)

        // Two consecutive moof+mdat fragments (2 frames each) to verify zero gaps at fragment boundaries
        val bos = ByteArrayOutputStream()
        val dos = DataOutputStream(bos)
        repeat(2) { frag ->
            val payloadA = ByteArray(10) { (0x10 + frag).toByte() }
            val payloadB = ByteArray(12) { (0x20 + frag).toByte() }
            val trunBody = ByteArrayOutputStream().apply {
                DataOutputStream(this).apply {
                    writeInt(0x000201) // flags: data_offset + sample_size
                    writeInt(2)        // sample_count
                    writeInt(0)        // placeholder data_offset (filled below -> moofSize + 8)
                    writeInt(payloadA.size)
                    writeInt(payloadB.size)
                }
            }.toByteArray()
            val trunSize = 8 + trunBody.size
            val trafSize = 8 + trunSize
            val moofSize = 8 + trafSize
            // Write data_offset = moofSize + 8 at offset 8 of trunBody
            val off = moofSize + 8
            trunBody[8] = (off ushr 24).toByte(); trunBody[9] = (off ushr 16).toByte()
            trunBody[10] = (off ushr 8).toByte(); trunBody[11] = off.toByte()

            dos.writeInt(moofSize); dos.writeBytes("moof")
            dos.writeInt(trafSize); dos.writeBytes("traf")
            dos.writeInt(trunSize); dos.writeBytes("trun"); dos.write(trunBody)
            dos.writeInt(8 + payloadA.size + payloadB.size); dos.writeBytes("mdat")
            dos.write(payloadA); dos.write(payloadB)
        }
        val adtsOut = ByteArrayOutputStream()
        Mp4.remuxToAdts(DataInputStream(ByteArrayInputStream(bos.toByteArray())), adtsOut, info, 0L)
        val out = adtsOut.toByteArray()
        // Expected 4 ADTS frames: (7+10) + (7+12) + (7+10) + (7+12) = 72 bytes
        assertEquals(72, out.size)
        // Verify ADTS syncword (0xFF 0xF1) and length on every frame
        var pos = 0; var frames = 0
        while (pos < out.size) {
            assertEquals(0xFF, out[pos].toInt() and 0xFF)
            assertEquals(0xF1, out[pos + 1].toInt() and 0xFF)
            val len = ((out[pos + 3].toInt() and 0x03) shl 11) or ((out[pos + 4].toInt() and 0xFF) shl 3) or ((out[pos + 5].toInt() and 0xE0) ushr 5)
            pos += len; frames++
        }
        assertEquals(4, frames)
    }

    @Test
    fun bannerBottomFadeIsMonotonicAndZeroAtBottom() {
        val h = 16
        assertEquals(1f, Blur.bottomFadeFactor(0, h), 0.0001f)
        assertEquals(0f, Blur.bottomFadeFactor(h - 1, h), 0.0001f)
        var prev = 1f
        for (y in 0 until h) {
            val cur = Blur.bottomFadeFactor(y, h)
            assertTrue("fade should decrease at y=$y", cur <= prev + 1e-5f)
            assertTrue("fade in [0,1] at y=$y", cur in 0f..1f)
            prev = cur
        }
        // Bottom nav top-fade gradient: 0 at top edge -> 1 at bottom edge
        assertEquals(0f, Blur.edgeFadeFactor(0, h, fadeTop = true), 0.0001f)
        assertEquals(1f, Blur.edgeFadeFactor(h - 1, h, fadeTop = true), 0.0001f)
        var prevTop = 0f
        for (y in 0 until h) {
            val cur = Blur.edgeFadeFactor(y, h, fadeTop = true)
            assertTrue("top fade should increase at y=$y", cur >= prevTop - 1e-5f)
            prevTop = cur
        }
    }

    @Test
    fun rangeStreamConcurrentAbortNeverThrowsIllegalState() {
        Http.streamClient = OkHttpClient.Builder().readTimeout(5, TimeUnit.SECONDS).build()
        val srv = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        val port = srv.localPort
        val serverThread = Thread {
            val chunk = ByteArray(4096) { 0x42 }
            while (!srv.isClosed) {
                val sock = try { srv.accept() } catch (_: Throwable) { break }
                Thread {
                    try {
                        val inp = sock.getInputStream()
                        var last4 = 0
                        while (true) {
                            val b = inp.read(); if (b < 0) break
                            last4 = (last4 shl 8) or b
                            if (last4 == 0x0D0A0D0A) break
                        }
                        val out = sock.getOutputStream()
                        out.write("HTTP/1.1 200 OK\r\nContent-Length: 262144\r\nConnection: close\r\n\r\n".toByteArray())
                        repeat(64) {
                            out.write(chunk); out.flush()
                            Thread.sleep(5)
                        }
                    } catch (_: Throwable) { } finally { try { sock.close() } catch (_: Throwable) { } }
                }.start()
            }
        }.apply { isDaemon = true; start() }

        try {
            val fatal = AtomicReference<Throwable?>(null)
            repeat(15) {
                val rs = RangeStream("http://127.0.0.1:$port/audio", 0, 524287, chunk = 262144, readAhead = true)
                val started = CountDownLatch(1)
                val done = CountDownLatch(1)
                val reader = Thread {
                    try {
                        rs.use { s ->
                            val buf = ByteArray(1024)
                            started.countDown()
                            while (!s.closed) {
                                if (s.read(buf) < 0) break
                            }
                        }
                    } catch (_: java.io.IOException) {
                        // expected when aborted mid-read
                    } catch (t: Throwable) {
                        fatal.compareAndSet(null, t)
                    } finally {
                        done.countDown()
                    }
                }
                reader.start()
                started.await(2, TimeUnit.SECONDS)
                Thread.sleep(15)
                // Abort from another thread (simulating UI thread skipping tracks mid-stream)
                try { rs.abort() } catch (t: Throwable) { fatal.compareAndSet(null, t) }
                assertTrue("reader should finish promptly after abort", done.await(3, TimeUnit.SECONDS))
            }
            assertNull("concurrent abort threw non-IO exception: ${fatal.get()}", fatal.get())
        } finally {
            try { srv.close() } catch (_: Throwable) { }
            serverThread.interrupt()
        }
    }

    @Test
    fun speedDialCollectPagesAndDicePick() {
        fun sg(id: String) = Song(id, "Title $id", emptyList(), null, 180, "")
        val art = Artist("UC1", "Camellia", "", "")
        val sdShelf = Shelf("スピードダイヤル", listOf(art, sg("s1")))
        val mixShelf = Shelf("曲のミックス", (1..12).map { sg("m$it") } + sg("s1"))
        val otherShelf = Shelf("おすすめ", (1..15).map { sg("o$it") })
        val history = listOf(sg("h1"), sg("s1"), sg("h2"))

        val pool = SpeedDialData.collect(listOf(otherShelf, mixShelf, sdShelf), history, maxItems = 24)
        assertEquals(24, pool.size)
        // Speed dial shelf first, then deduplicated history, then mix shelf
        assertEquals(art, pool[0])
        assertEquals("s1", (pool[1] as Song).videoId)
        assertEquals("h1", (pool[2] as Song).videoId)
        assertEquals("h2", (pool[3] as Song).videoId)
        assertEquals("m1", (pool[4] as Song).videoId)

        val pages = SpeedDialData.pages(pool, maxPages = 3)
        assertEquals(3, pages.size)
        assertTrue(pages.all { it.size == 8 })

        // Dice pick avoids currently playing track when multiple songs exist
        val rng = java.util.Random(42L)
        repeat(10) {
            val (q, chosen) = SpeedDialData.pickRandom(pool, currentVideoId = "s1", rng = rng)
            assertNotNull(chosen)
            assertTrue(q.isNotEmpty())
            assertEquals(chosen, q.first())
            assertTrue("should skip current videoId when alternatives exist", q.first().videoId != "s1")
        }
    }

    @Test
    fun lrcParserTimestampsOffsetCleanTitleAndBinarySearch() {
        val raw = """
            [ti:Test Song]
            [offset:200]
            [00:05.50]First line
            [00:12.00][01:02.345]Chorus line
            [00:20.0]Second line
        """.trimIndent()
        val lines = LrcParser.parse(raw)
        assertEquals(4, lines.size)
        // offset 200ms subtracted: 5500-200=5300, 12000-200=11800, 20000-200=19800, 62345-200=62145
        assertEquals(5300L, lines[0].startMs)
        assertEquals("First line", lines[0].text)
        assertEquals(11800L, lines[1].startMs)
        assertEquals("Chorus line", lines[1].text)
        assertEquals(19800L, lines[2].startMs)
        assertEquals(62145L, lines[3].startMs)
        assertEquals("Chorus line", lines[3].text)

        assertEquals(-1, LrcParser.activeIndex(lines, 1000L, lookaheadMs = 0L))
        assertEquals(0, LrcParser.activeIndex(lines, 5300L, lookaheadMs = 0L))
        assertEquals(1, LrcParser.activeIndex(lines, 15000L, lookaheadMs = 0L))
        assertEquals(3, LrcParser.activeIndex(lines, 99000L, lookaheadMs = 0L))
        assertEquals("Anima", LrcParser.cleanTitle("Anima (Official Music Video)"))
        assertEquals("夜に駆ける", LrcParser.cleanTitle("夜に駆ける [Official MV]"))

        // Same-timestamp bilingual lines merge into one block; identical duplicates collapse
        val dual = LrcParser.parse("[00:10.00]だけど燦々と\n[00:10.00]dakedo sansan to\n[00:15.00]Hello\n[00:15.00]Hello")
        assertEquals(2, dual.size)
        assertEquals("だけど燦々と\ndakedo sansan to", dual[0].text)
        assertEquals("Hello", dual[1].text)

        // Title/artist extraction + YouTube XML caption parsing
        val (t1, a1) = LrcParser.extractTitleArtist("DJ Raisei - Fractured Heaven (Official Audio)", "DJ Raisei - Topic")
        assertEquals("Fractured Heaven", t1)
        assertEquals("DJ Raisei", a1)
        val xmlCaps = LrcParser.parseXmlCaptions("""<transcript><text start="1.5" dur="2.0">Line &amp; 1</text><text start="4.0" dur="2.5">[Music]</text><text start="7.0" dur="2.0">Line 2</text></transcript>""")
        assertEquals(2, xmlCaps.size)
        assertEquals(1500L, xmlCaps[0].startMs)
        assertEquals("Line & 1", xmlCaps[0].text)
        assertEquals("Line 2", xmlCaps[1].text)
    }

    @Test
    fun progressiveTrackInstantHeadStartAndUrgentSeek() {
        Http.streamClient = OkHttpClient.Builder().readTimeout(5, TimeUnit.SECONDS).build()
        val totalSize = StreamProxy.BLOCK_SIZE * 4 // 1 MB (4 blocks)
        val payload = ByteArray(totalSize) { i -> ((i * 31 + (i ushr 8)) and 0xFF).toByte() }
        val srv = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        val port = srv.localPort
        val serverThread = Thread {
            while (!srv.isClosed) {
                val sock = try { srv.accept() } catch (_: Throwable) { break }
                Thread {
                    try {
                        val inp = sock.getInputStream()
                        val sb = StringBuilder()
                        var last4 = 0
                        while (true) {
                            val b = inp.read(); if (b < 0) break
                            sb.append(b.toChar())
                            last4 = (last4 shl 8) or b
                            if (last4 == 0x0D0A0D0A) break
                        }
                        val reqLine = sb.toString().lineSequence().firstOrNull() ?: ""
                        val m = Regex("range=(\\d+)-(\\d+)").find(reqLine)
                        val from = m?.groupValues?.get(1)?.toInt() ?: 0
                        val to = m?.groupValues?.get(2)?.toInt() ?: (totalSize - 1)
                        val len = to - from + 1
                        val out = sock.getOutputStream()
                        out.write("HTTP/1.1 200 OK\r\nContent-Length: $len\r\nConnection: close\r\n\r\n".toByteArray())
                        out.write(payload, from, len)
                        out.flush()
                    } catch (_: Throwable) { } finally { try { sock.close() } catch (_: Throwable) { } }
                }.start()
            }
        }.apply { isDaemon = true; start() }

        val dir = java.io.File(System.getProperty("java.io.tmpdir"), "soniva_pt_${System.nanoTime()}").apply { mkdirs() }
        val target = java.io.File(dir, "vid1_140.m4a")
        try {
            val pt = StreamProxy.ProgressiveTrack("vid1_140", "vid1", target, totalSize.toLong(), 1024L, "http://127.0.0.1:$port/audio", "TestUA")
            // 1) Head-only prefetch (mobile next-track warm-up): finishes Block 0 without full download
            pt.startHeadOnly()
            assertTrue("head block should become ready promptly", pt.waitForHead { false })
            val headBuf = ByteArray(1024)
            assertEquals(1024, pt.readAt(0L, headBuf, 0, 1024))
            for (k in 0 until 1024) assertEquals(payload[k], headBuf[k])

            // 2) Urgent on-demand seek to Block 3 (offset 800 KB) succeeds immediately even before background workers finish
            val seekOff = StreamProxy.BLOCK_SIZE * 3 + 4096
            val seekBuf = ByteArray(512)
            assertEquals(512, pt.readAt(seekOff.toLong(), seekBuf, 0, 512))
            for (k in 0 until 512) assertEquals(payload[seekOff + k], seekBuf[k])

            // 2b) Aborted reader unblocks immediately (<50ms) without hanging MediaExtractor on release/skip
            assertEquals(-1, pt.readAt(StreamProxy.BLOCK_SIZE * 2L, ByteArray(64), 0, 64) { true })

            // 3) Full download completes & atomically commits permanent cache file
            pt.ensureFullDownload(metered = true)
            val deadline = System.currentTimeMillis() + 5000L
            while (!pt.finished && System.currentTimeMillis() < deadline) Thread.sleep(25)
            assertTrue("progressive track should finish", pt.finished)
            assertTrue("permanent cache file should exist", target.exists())
            assertEquals(totalSize.toLong(), target.length())
            pt.closeReader()
        } finally {
            try { srv.close() } catch (_: Throwable) { }
            serverThread.interrupt()
            dir.deleteRecursively()
        }
    }

    @Test
    fun audioNormOutroTrimAndOutputRouteClassification() {
        // 1) Volume normalization
        val (loudGain, loudBoost) = AudioNorm.compute(6.0, enabled = true)
        assertEquals(0.501f, loudGain, 0.01f)
        assertEquals(0, loudBoost)
        val (quietGain, quietBoost) = AudioNorm.compute(-10.0, enabled = true)
        assertEquals(1f, quietGain, 0.001f)
        assertEquals(600, quietBoost) // capped at +6 dB
        assertEquals(1f to 0, AudioNorm.compute(8.0, enabled = false))

        // 2) Outro silence trimming
        val dur = 180_000L
        val win = FloatArray(150) { i -> if (i < 70) -14f else -70f } // 7s audible, 8s dead silence at end of 15s scan
        val trim = OutroTrim.findTrimEndMs(win, startMs = 165_000L, windowMs = 100L, totalDurationMs = dur)
        assertNotNull(trim)
        assertEquals(165_000L + 7_000L + OutroTrim.TAIL_MARGIN_MS, trim!!)
        // Short <2.5s silence should NOT trigger trim
        val shortTail = FloatArray(100) { i -> if (i < 90) -14f else -70f }
        assertNull(OutroTrim.findTrimEndMs(shortTail, startMs = 170_000L, windowMs = 100L, totalDurationMs = dur))

        // 3) Audio output device classification
        assertEquals(AudioRoute.OutputDevice(Ic.PHONE, "本体スピーカー"), AudioRoute.pickBest(listOf(2 to "Pixel 9a"), "Pixel 9a"))
        assertEquals(AudioRoute.OutputDevice(Ic.HEADPHONES, "Pixel Buds Pro"), AudioRoute.pickBest(listOf(2 to "Pixel 9a", 8 to "Pixel Buds Pro"), "Pixel 9a"))
        assertEquals(AudioRoute.OutputDevice(Ic.SPEAKER, "JBL Flip 6"), AudioRoute.pickBest(listOf(2 to "Pixel 9a", 8 to "JBL Flip 6"), "Pixel 9a"))
        assertEquals(AudioRoute.OutputDevice(Ic.HEADPHONES, "有線イヤホン"), AudioRoute.pickBest(listOf(2 to "Pixel 9a", 4 to "Pixel 9a"), "Pixel 9a"))
        assertEquals(AudioRoute.OutputDevice(Ic.HOME_SPEAKER, "リビング TV"), AudioRoute.pickBest(listOf(2 to "Pixel 9a", 9 to "リビング TV"), "Pixel 9a"))
    }

    @Test
    fun tvOAuthRoutingPosSanitizerAndDiscordArtworkDefaults() {
        // 1) TV OAuth must NEVER route public WEB_REMIX endpoints through TV Bearer
        assertEquals(false, YTM.resolveTvRoute("browse", "FEmusic_home").useTv)
        assertEquals(false, YTM.resolveTvRoute("search", "").useTv)
        assertEquals(false, YTM.resolveTvRoute("next", "").useTv)
        assertEquals(false, YTM.resolveTvRoute("browse", "MPREb_12345").useTv)
        assertEquals(false, YTM.resolveTvRoute("browse", "FEmusic_moods_and_genres").useTv)
        // Authenticated personal endpoints route cleanly to TVHTML5 with mapped browseIds
        assertEquals(true, YTM.resolveTvRoute("account/account_menu", "").useTv)
        assertEquals(true, YTM.resolveTvRoute("like/like", "").useTv)
        val liked = YTM.resolveTvRoute("browse", "FEmusic_liked_videos")
        assertEquals(true, liked.useTv)
        assertEquals("VLLM", liked.mappedBrowseId)
        val hist = YTM.resolveTvRoute("browse", "FEmusic_history")
        assertEquals(true, hist.useTv)
        assertEquals("FEhistory", hist.mappedBrowseId)
        val pls = YTM.resolveTvRoute("browse", "FEmusic_liked_playlists")
        assertEquals(true, pls.useTv)
        assertEquals("FElibrary", pls.mappedBrowseId)

        // 2) PosSanitizer rejects ~2.5h NuPlayer clock spikes while allowing normal progress & seeks
        val dur = 210_000L
        assertEquals(0L, PosSanitizer.sanitize(rawMs = 9_000_000L, lastValidMs = 0L, durationMs = dur, elapsedSinceReadMs = 300L, afterSeek = false))
        assertEquals(12_000L, PosSanitizer.sanitize(rawMs = 9_000_000L, lastValidMs = 12_000L, durationMs = 0L, elapsedSinceReadMs = 500L, afterSeek = false))
        assertEquals(15_400L, PosSanitizer.sanitize(rawMs = 15_400L, lastValidMs = 15_000L, durationMs = dur, elapsedSinceReadMs = 400L, afterSeek = false))
        assertEquals(140_000L, PosSanitizer.sanitize(rawMs = 140_000L, lastValidMs = 10_000L, durationMs = dur, elapsedSinceReadMs = 200L, afterSeek = true))
        // Even during seek grace, past-duration 2.5h spike is still rejected
        assertEquals(10_000L, PosSanitizer.sanitize(rawMs = 9_000_000L, lastValidMs = 10_000L, durationMs = dur, elapsedSinceReadMs = 200L, afterSeek = true))

        // 3) Discord RPC uses verified default App ID and always supplies album art + fallback URL
        assertEquals(DiscordRpc.DEFAULT_APP_ID, DiscordRpc.effectiveAppId(""))
        assertEquals("999999", DiscordRpc.effectiveAppId(" 999999 "))
        val song = Song("abc12345678", "Test", emptyList(), null, 180, "https://lh3.googleusercontent.com/xyz=w120-h120")
        val urls = DiscordRpc.artworkUrls(song)
        assertTrue(urls.first().contains("w512"))
        assertTrue(urls.last() == "https://i.ytimg.com/vi/abc12345678/hqdefault.jpg")
        val noThumb = Song("abc12345678", "Test", emptyList(), null, 180, null)
        assertEquals(listOf("https://i.ytimg.com/vi/abc12345678/hqdefault.jpg"), DiscordRpc.artworkUrls(noThumb))
    }

    @Test
    fun soundCloudM3u8ParserAndYouTubeHistoryAndPlaylistRouting() {
        // 1) SoundCloud HLS v7 fMP4 manifest parsing (#EXT-X-MAP + ordered .m4s segments)
        val m3u8 = """
            #EXTM3U
            #EXT-X-VERSION:7
            #EXT-X-MAP:URI="https://playback.soundcloud.cloud/abc/init.mp4?sig=1"
            #EXTINF:10.0,
            https://playback.soundcloud.cloud/abc/data000.m4s?sig=1
            #EXTINF:9.5,
            https://playback.soundcloud.cloud/abc/data001.m4s?sig=1
            #EXT-X-ENDLIST
        """.trimIndent()
        val (initUri, segs) = SoundCloud.parseM3u8(m3u8)
        assertEquals("https://playback.soundcloud.cloud/abc/init.mp4?sig=1", initUri)
        assertEquals(2, segs.size)
        assertEquals("https://playback.soundcloud.cloud/abc/data000.m4s?sig=1", segs[0])
        assertEquals("https://playback.soundcloud.cloud/abc/data001.m4s?sig=1", segs[1])
        assertEquals("https://i1.sndcdn.com/artworks-abc-t500x500.jpg", SoundCloud.highResArt("https://i1.sndcdn.com/artworks-abc-large.jpg"))
        assertTrue(SoundCloud.isTrack("sc:123456"))
        assertEquals("123456", SoundCloud.trackId("sc:123456"))
        assertTrue(SoundCloud.isPlaylist("sc_pl:987"))
        assertEquals("987", SoundCloud.playlistId("sc_pl:987"))

        // 2) YouTube playback tracking URL builder (Cookie -> music.youtube.com, TV OAuth -> www.youtube.com)
        val pbUrl = YTM.buildTrackingUrl(
            baseUrl = "https://s.youtube.com/api/stats/playback?ns=yt&plid=AA11",
            videoId = "dQw4w9WgXcQ",
            cpn = "1234567890abcdef",
            clientName = "WEB_REMIX",
            clientVersion = YTM.WEB_REMIX_VERSION,
            useMusicHost = true,
            elapsedSec = null
        )
        assertTrue(pbUrl.startsWith("https://music.youtube.com/api/stats/playback?"))
        assertTrue(pbUrl.contains("cpn=1234567890abcdef"))
        assertTrue(pbUrl.contains("c=WEB_REMIX"))
        assertTrue(pbUrl.contains("docid=dQw4w9WgXcQ"))

        val wtUrl = YTM.buildTrackingUrl(
            baseUrl = "https://s.youtube.com/api/stats/watchtime?ns=yt",
            videoId = "dQw4w9WgXcQ",
            cpn = "1234567890abcdef",
            clientName = "TVHTML5",
            clientVersion = "7.20251201.00.00",
            useMusicHost = false,
            elapsedSec = 15
        )
        assertTrue(wtUrl.startsWith("https://www.youtube.com/api/stats/watchtime?"))
        assertTrue(wtUrl.contains("et=15"))
        assertTrue(wtUrl.contains("cmt=15"))
        assertTrue(wtUrl.contains("state=playing"))

        // 3) Playlist create/edit endpoints route cleanly through TV OAuth when signed in with TV code
        assertEquals(true, YTM.resolveTvRoute("playlist/create", "").useTv)
        assertEquals(true, YTM.resolveTvRoute("browse/edit_playlist", "").useTv)
    }

    @Test
    fun servicePolicyModesAndSourceChipAutoHide() {
        // MODE_SWITCH (default): both enabled, source chip follows pref, effectiveBrowse follows activeService
        assertEquals(true, ServicePolicy.ytmEnabled(ServicePolicy.MODE_SWITCH, ServicePolicy.SVC_YTM))
        assertEquals(true, ServicePolicy.scEnabled(ServicePolicy.MODE_SWITCH, ServicePolicy.SVC_YTM))
        assertEquals(true, ServicePolicy.shouldShowSourceChip(ServicePolicy.MODE_SWITCH, prefEnabled = true))
        assertEquals(false, ServicePolicy.shouldShowSourceChip(ServicePolicy.MODE_SWITCH, prefEnabled = false))
        assertEquals(ServicePolicy.SVC_YTM, ServicePolicy.effectiveBrowseService(ServicePolicy.MODE_SWITCH, ServicePolicy.SVC_SC, ServicePolicy.SVC_YTM))
        assertEquals(ServicePolicy.SVC_SC, ServicePolicy.effectiveBrowseService(ServicePolicy.MODE_SWITCH, ServicePolicy.SVC_YTM, ServicePolicy.SVC_SC))
        assertEquals("モード切替", ServicePolicy.modeLabel(ServicePolicy.MODE_SWITCH, ServicePolicy.SVC_YTM))

        // MODE_MIX: both enabled, source chip follows pref, effectiveBrowse is -1 (blended)
        assertEquals(true, ServicePolicy.ytmEnabled(ServicePolicy.MODE_MIX, ServicePolicy.SVC_YTM))
        assertEquals(true, ServicePolicy.scEnabled(ServicePolicy.MODE_MIX, ServicePolicy.SVC_YTM))
        assertEquals(true, ServicePolicy.shouldShowSourceChip(ServicePolicy.MODE_MIX, prefEnabled = true))
        assertEquals(-1, ServicePolicy.effectiveBrowseService(ServicePolicy.MODE_MIX, ServicePolicy.SVC_YTM, ServicePolicy.SVC_SC))
        assertEquals("すべて混ぜる", ServicePolicy.modeLabel(ServicePolicy.MODE_MIX, ServicePolicy.SVC_YTM))

        // MODE_SINGLE: only chosen service enabled, source chip ALWAYS hidden even when prefEnabled=true
        assertEquals(true, ServicePolicy.ytmEnabled(ServicePolicy.MODE_SINGLE, ServicePolicy.SVC_YTM))
        assertEquals(false, ServicePolicy.scEnabled(ServicePolicy.MODE_SINGLE, ServicePolicy.SVC_YTM))
        assertEquals(false, ServicePolicy.ytmEnabled(ServicePolicy.MODE_SINGLE, ServicePolicy.SVC_SC))
        assertEquals(true, ServicePolicy.scEnabled(ServicePolicy.MODE_SINGLE, ServicePolicy.SVC_SC))
        assertEquals(false, ServicePolicy.shouldShowSourceChip(ServicePolicy.MODE_SINGLE, prefEnabled = true))
        assertEquals(ServicePolicy.SVC_YTM, ServicePolicy.effectiveBrowseService(ServicePolicy.MODE_SINGLE, ServicePolicy.SVC_YTM, ServicePolicy.SVC_SC))
        assertEquals(ServicePolicy.SVC_SC, ServicePolicy.effectiveBrowseService(ServicePolicy.MODE_SINGLE, ServicePolicy.SVC_SC, ServicePolicy.SVC_YTM))
        assertEquals("YouTube Music のみ", ServicePolicy.modeLabel(ServicePolicy.MODE_SINGLE, ServicePolicy.SVC_YTM))
        assertEquals("SoundCloud のみ", ServicePolicy.modeLabel(ServicePolicy.MODE_SINGLE, ServicePolicy.SVC_SC))
    }

    @Test
    fun highQualityAudioSelectionAndActiveAccountFirst() {
        // 1) YTM pickBestAudioIndex: prefers 251 Opus over 140 AAC on Android 5+, 141/774 if present, avoids DRC & 48k 139
        val stdFormats = listOf(
            YTM.AudioFormatMeta(139, "audio/mp4; codecs=\"mp4a.40.5\"", 48_000, isDrc = false, isDefaultTrack = true),
            YTM.AudioFormatMeta(140, "audio/mp4; codecs=\"mp4a.40.2\"", 129_000, isDrc = false, isDefaultTrack = true),
            YTM.AudioFormatMeta(251, "audio/webm; codecs=\"opus\"", 145_000, isDrc = true, isDefaultTrack = true),
            YTM.AudioFormatMeta(251, "audio/webm; codecs=\"opus\"", 138_000, isDrc = false, isDefaultTrack = true),
            YTM.AudioFormatMeta(251, "audio/webm; codecs=\"opus\"", 150_000, isDrc = false, isDefaultTrack = false), // dubbed ignored
        )
        // Android 5+ (allowWebm=true, normal): picks non-DRC default Opus 251 (index 3) over AAC 140
        assertEquals(3, YTM.pickBestAudioIndex(stdFormats, allowWebm = true, lowQuality = false))
        // Android 4.x (allowWebm=false, normal): picks 128k AAC 140 (index 1, never 48k 139)
        assertEquals(1, YTM.pickBestAudioIndex(stdFormats, allowWebm = false, lowQuality = false))
        // When 256k AAC (141) is present, it wins on both API tiers
        val premFormats = stdFormats + YTM.AudioFormatMeta(141, "audio/mp4; codecs=\"mp4a.40.2\"", 256_000, isDrc = false, isDefaultTrack = true)
        assertEquals(5, YTM.pickBestAudioIndex(premFormats, allowWebm = true, lowQuality = false))
        assertEquals(5, YTM.pickBestAudioIndex(premFormats, allowWebm = false, lowQuality = false))
        // Low quality picks 139 on Android 4.x
        assertEquals(0, YTM.pickBestAudioIndex(stdFormats, allowWebm = false, lowQuality = true))

        // 2) SoundCloud orderTranscodingIndices: HQ AAC > SQ AAC > progressive MP3, avoiding snipped previews
        val tcs = listOf(
            SoundCloud.TranscodingMeta("progressive", "audio/mpeg", "sq", snipped = false),
            SoundCloud.TranscodingMeta("hls", "audio/mp4; codecs=\"mp4a.40.2\"", "sq", snipped = false),
            SoundCloud.TranscodingMeta("hls", "audio/mp4; codecs=\"mp4a.40.2\"", "hq", snipped = false),
            SoundCloud.TranscodingMeta("hls", "audio/mp4; codecs=\"mp4a.40.2\"", "hq", snipped = true),
        )
        assertEquals(listOf(2, 1, 0), SoundCloud.orderTranscodingIndices(tcs, lowQuality = false))

        // 3) Accounts.orderActiveFirst always moves the active account to index 0
        fun acc(id: String) = SavedAccount(id, "Name $id", "@$id", "", "SAPISID=x", "", "", 0L)
        val list = listOf(acc("a"), acc("b"), acc("c"))
        val reordered = Accounts.orderActiveFirst(list, "c")
        assertEquals(listOf("c", "a", "b"), reordered.map { it.id })
        assertEquals(listOf("a", "b", "c"), Accounts.orderActiveFirst(list, "a").map { it.id })
    }

    @Test
    fun createdPlaylistImmediateOverlayAndTvPrivateRoute() {
        // 1) Newly created playlists appear at the top immediately before server indexing catches up
        val server = listOf(
            Playlist("VLPL_OLD", "Old Playlist", "公開", null, "PL_OLD"),
            Playlist("VLPL_SYNCED", "Synced Server", "非公開 • 3曲", "https://img/s", "PL_SYNCED"),
        )
        val locals = listOf(
            YTM.LocalPlaylist("PL_BRAND_NEW", "ドライブ", "PRIVATE", "https://img/new", 1, "u1", 2000L),
            YTM.LocalPlaylist("PL_SYNCED", "Synced Local", "PRIVATE", null, 0, "u1", 1000L),
        )
        val merged = YTM.mergeLocalPlaylists(server, locals).filterIsInstance<Playlist>()
        assertEquals(3, merged.size)
        assertEquals("VLPL_BRAND_NEW", merged[0].browseId)
        assertEquals("ドライブ", merged[0].title)
        assertEquals("非公開 • 1曲", merged[0].subtitle)
        assertEquals("https://img/new", merged[0].thumb)
        // Already-indexed playlist uses server item without duplication
        assertEquals("VLPL_OLD", merged[1].browseId)
        assertEquals("Synced Server", merged[2].title)

        // 2) TV OAuth routes user-created VLPL* playlists authenticated so private playlists open cleanly
        assertEquals(true, YTM.resolveTvRoute("browse", "VLPL_BRAND_NEW").useTv)
        assertEquals(false, YTM.resolveTvRoute("browse", "MPREb_12345").useTv)
    }

    @Test
    fun discordRpcActivityModesButtonsPriorityAndUpdateNotice() {
        val ytmSong = Song(
            "abc12345678",
            "Feathered Dreams",
            listOf(app.soniva.model.Ref("Morfonica", null)),
            app.soniva.model.Ref("Feathered Dreams", null),
            226,
            "https://img/a"
        )
        val scSong = Song(
            "sc:987654",
            "Night Drive",
            listOf(app.soniva.model.Ref("DJ Test", null)),
            null,
            195,
            "https://img/b",
            extra = "https://soundcloud.com/djtest/night-drive"
        )

        // 1) Activity name modes
        assertEquals("Soniva・YTM", DiscordRpc.resolveActivityName(ytmSong, DiscordRpc.ACT_MODE_SONIVA_SRC, ""))
        assertEquals("Soniva・SC", DiscordRpc.resolveActivityName(scSong, DiscordRpc.ACT_MODE_SONIVA_SRC, ""))
        assertEquals("Morfonica・Feathered Dreams", DiscordRpc.resolveActivityName(ytmSong, DiscordRpc.ACT_MODE_ARTIST_TITLE, ""))
        assertEquals("My Music App", DiscordRpc.resolveActivityName(ytmSong, DiscordRpc.ACT_MODE_CUSTOM, "  My Music App  "))
        assertEquals("Soniva・SC", DiscordRpc.resolveActivityName(scSong, DiscordRpc.ACT_MODE_CUSTOM, "   "))

        // 2) Buttons: independent YTM/SC toggles + future Soniva button (live requires URL, preview shows without URL)
        val ytmBtns = DiscordRpc.resolveButtons(ytmSong, btnYtm = true, btnSc = true, btnSoniva = false, sonivaMode = 0, sonivaUrl = "")
        assertEquals(listOf("YouTube Musicで聴く" to "https://music.youtube.com/watch?v=abc12345678"), ytmBtns)
        assertEquals(emptyList<Pair<String, String>>(), DiscordRpc.resolveButtons(ytmSong, btnYtm = false, btnSc = true, btnSoniva = false, sonivaMode = 0, sonivaUrl = ""))

        val scBtns = DiscordRpc.resolveButtons(scSong, btnYtm = true, btnSc = true, btnSoniva = true, sonivaMode = 1, sonivaUrl = "https://soniva.example/dl")
        assertEquals(2, scBtns.size)
        assertEquals("SoundCloudで聴く" to "https://soundcloud.com/djtest/night-drive", scBtns[0])
        assertEquals("Sonivaをインストール" to "https://soniva.example/dl", scBtns[1])

        // Blank Soniva URL: hidden in live payload, shown in Settings preview
        val liveNoUrl = DiscordRpc.resolveButtons(ytmSong, btnYtm = true, btnSc = true, btnSoniva = true, sonivaMode = 0, sonivaUrl = "", forPreview = false)
        assertEquals(1, liveNoUrl.size)
        val prevNoUrl = DiscordRpc.resolveButtons(ytmSong, btnYtm = true, btnSc = true, btnSoniva = true, sonivaMode = 0, sonivaUrl = "", forPreview = true)
        assertEquals(2, prevNoUrl.size)
        assertEquals("Sonivaで聴く", prevNoUrl[1].first)

        // 3) Priority detection ignores own session and Custom Status (type 4), detects other Rich Presences (type 0/2)
        assertEquals(false, DiscordRpc.hasOtherRichPresence(listOf("me" to listOf(2), "pc" to listOf(4)), "me"))
        assertEquals(true, DiscordRpc.hasOtherRichPresence(listOf("me" to listOf(2), "pc" to listOf(0)), "me"))
        assertEquals(true, DiscordRpc.hasOtherRichPresence(listOf("me" to listOf(2), "spotify" to listOf(2)), "me"))

        // 4) Post-update version notice text (compact stylish transition)
        assertEquals("1.0.0 → 1.1.0", UpdateNotice.format("1.0.0", "1.1.0"))
        assertEquals("1.0.0 → 1.1.0", UpdateNotice.format("", "1.1.0"))
        assertEquals("FORM 01.03.082 → 01.03.083", UpdateNotice.format("FORM 01.03.082", "FORM 01.03.083"))
    }

    @Test
    fun expandedLyricsSourcesSoundCloudParsingSubekashiRuleAndSubeanaTypography() {
        // 1) Rich-sync inline word timestamps (<mm:ss.xx>) strip cleanly in LrcParser
        val rich = "[offset:-0.0001]\n[00:00.36] <00:00.36> 無敵の笑顔で荒らすメディア <00:02.45>\n[00:03.20] <00:03.20> 知りたいその秘密 <00:05.00>"
        val richLines = LrcParser.parse(rich)
        assertEquals(2, richLines.size)
        assertEquals(360L, richLines[0].startMs)
        assertEquals("無敵の笑顔で荒らすメディア", richLines[0].text)
        assertEquals("知りたいその秘密", richLines[1].text)

        // 2) SoundCloud title/artist split handles label/reposter uploader usernames + Prod./Free DL tags
        val (scTitle, scArtist) = LrcParser.extractTitleArtist(
            "Camellia - Ghost (Prod. Someone) [Free DL]",
            "EDM Repost Channel",
            isSoundCloud = true
        )
        assertEquals("Ghost", scTitle)
        assertEquals("Camellia", scArtist)

        // 3) Subekashi URL query & VocaDB SoundCloud pvId + lyric preference
        assertEquals("BYJEXJlHz4U", LrcParser.subekashiUrlQuery("BYJEXJlHz4U", ""))
        assertEquals("soundcloud.com/brvpsmqbvc5u/40a", LrcParser.subekashiUrlQuery("sc:1234", "https://soundcloud.com/brvpsmqbvc5u/40a?in=foo"))
        assertEquals("891483493 user-759971573/ti3vs9mfrodu", LrcParser.vocaDbSoundCloudPvId("891483493", "https://soundcloud.com/user-759971573/ti3vs9mfrodu"))
        assertEquals(
            "日本語オリジナル歌詞",
            LrcParser.pickVocaDbLyric(listOf(
                Triple("Translation", "en", "English"),
                Triple("Original", "ja", "日本語オリジナル歌詞"),
                Triple("Romanized", "", "romaji"),
            ))
        )

        // 4) SoundCloud track description lyrics extraction
        val scDesc = """
            New single out now!
            【歌詞】
            夜空を見上げて歩いていた
            遠くの光が揺れている
            忘れないように声を重ねて
            明日へ向かって走り出す
            https://twitter.com/example
            #indie
        """.trimIndent()
        val extracted = LrcParser.extractSoundCloudDescLyrics(scDesc)
        assertNotNull(extracted)
        assertTrue(extracted!!.startsWith("夜空を見上げて歩いていた"))
        assertTrue(!extracted.contains("twitter.com"))
        assertNull(LrcParser.extractSoundCloudDescLyrics("Just a bio with links https://example.com\nFollow me!"))

        // 5) 全て歌詞の所為です。 priority, cross-verification & Subeana Easter-egg rule
        val subText = "携帯ゲームの裏、\nフタを開けてみて、\n空っぽだったはずなのに、\n淡い光が漏れていたので、"
        val matchingSynced = LyricsResult(
            LyricsSource.SIMPMUSIC_SYNCED,
            listOf(
                LyricLine(0, 3000, "携帯ゲームの裏、"),
                LyricLine(3000, 6000, "フタを開けてみて、"),
                LyricLine(6000, 9000, "空っぽだったはずなのに、"),
                LyricLine(9000, 12000, "淡い光が漏れていたので、"),
            ),
            "",
            "SimpMusic"
        )
        val wrongSongSynced = LyricsResult(
            LyricsSource.LRCLIB_SYNCED,
            listOf(
                LyricLine(0, 3000, "硝子の向こうで羽ばたいていた"),
                LyricLine(3000, 6000, "目癪の虫が火の中に"),
                LyricLine(6000, 9000, "自ら飛び込むのを見た"),
            ),
            "",
            "LRCLIB"
        )
        val garbageSynced = LyricsResult(
            LyricsSource.SIMPMUSIC_SYNCED,
            listOf(LyricLine(0, 3000, "[Music]"), LyricLine(3000, 6000, "♪"), LyricLine(6000, 9000, "[音楽]")),
            "",
            "SimpMusic"
        )
        val ytmPlain = LyricsResult(LyricsSource.YTM_PLAIN, emptyList(), "YTM plain", "YTM")

        // Synced exists + matches Subekashi -> keep synced source, activate Subeana Easter egg
        val rSyncedSub = LrcParser.resolveSubekashiRule(matchingSynced, subText, ytmPlain)!!
        assertEquals(LyricsSource.SIMPMUSIC_SYNCED, rSyncedSub.source)
        assertEquals(true, rSyncedSub.subeanaStyle)

        // Synced exists for WRONG song (".." vs another song) -> rejected, uses Subekashi instead!
        val rWrongRejected = LrcParser.resolveSubekashiRule(wrongSongSynced, subText, ytmPlain)!!
        assertEquals(LyricsSource.SUBEKASHI_PLAIN, rWrongRejected.source)
        assertEquals(subText, rWrongRejected.plainText)
        assertEquals(true, rWrongRejected.subeanaStyle)

        // Synced is broken [Music] ASR garbage ("見舞い" bug) -> rejected, uses Subekashi instead!
        val rGarbageRejected = LrcParser.resolveSubekashiRule(garbageSynced, subText, ytmPlain)!!
        assertEquals(LyricsSource.SUBEKASHI_PLAIN, rGarbageRejected.source)
        assertEquals(true, rGarbageRejected.subeanaStyle)

        // Synced exists + no Subekashi -> normal font
        val rSyncedNormal = LrcParser.resolveSubekashiRule(matchingSynced, null, ytmPlain)!!
        assertEquals(LyricsSource.SIMPMUSIC_SYNCED, rSyncedNormal.source)
        assertEquals(false, rSyncedNormal.subeanaStyle)

        // No synced + Subekashi exists -> prioritize Subekashi over YTM plain & activate Easter egg
        val rPlainSub = LrcParser.resolveSubekashiRule(null, subText, ytmPlain)!!
        assertEquals(LyricsSource.SUBEKASHI_PLAIN, rPlainSub.source)
        assertEquals(subText, rPlainSub.plainText)
        assertEquals(true, rPlainSub.subeanaStyle)

        // No synced + no Subekashi -> fall back to other plain with normal font
        val rPlainNormal = LrcParser.resolveSubekashiRule(null, null, ytmPlain)!!
        assertEquals(LyricsSource.YTM_PLAIN, rPlainNormal.source)
        assertEquals(false, rPlainNormal.subeanaStyle)

        // Punctuation-only title strict matching (".." must never match "." or unrelated titles)
        assertEquals(true, LrcParser.fuzzyMatch("..", ".."))
        assertEquals(false, LrcParser.fuzzyMatch("..", "."))
        assertEquals(false, LrcParser.fuzzyMatch("..", "名の無い星が空に堕ちたら。"))
        assertEquals(false, LrcParser.fuzzyMatch("見舞い", "お見舞い申し上げますの歌長文"))

        // 6) Subeana fallback kana range detection ("全てあなたの所為です。" -> "てあなたの" [1..5], "です" [8..9])
        assertEquals(listOf(1..5, 8..9), SubeanaTypography.kanaRanges("全てあなたの所為です。"))
        assertEquals(listOf(1..3), SubeanaTypography.kanaRanges("音カタカ鳴"))
    }

    @Test
    fun jacketEdgeDoubleTapSeekZonesAndClamping() {
        // Left edge (< 35%) -> rewind (-1), center (35%..65%) -> none (0), right edge (> 65%) -> forward (+1)
        assertEquals(-1, ArtSeekEdge.edgeZone(0.05f))
        assertEquals(-1, ArtSeekEdge.edgeZone(0.34f))
        assertEquals(0, ArtSeekEdge.edgeZone(0.35f))
        assertEquals(0, ArtSeekEdge.edgeZone(0.50f))
        assertEquals(0, ArtSeekEdge.edgeZone(0.65f))
        assertEquals(1, ArtSeekEdge.edgeZone(0.66f))
        assertEquals(1, ArtSeekEdge.edgeZone(0.95f))

        // ±N sec target calculation with 0..duration clamping and configurable step counter bounds (1..60s)
        assertEquals(25_000L, ArtSeekEdge.computeTarget(20_000L, 180_000L, +1))
        assertEquals(15_000L, ArtSeekEdge.computeTarget(20_000L, 180_000L, -1))
        assertEquals(0L, ArtSeekEdge.computeTarget(2_000L, 180_000L, -1))
        assertEquals(180_000L, ArtSeekEdge.computeTarget(178_000L, 180_000L, +1))
        assertEquals(5_000L, ArtSeekEdge.computeTarget(0L, 0L, +1))
        assertEquals(1, ArtSeekEdge.clampStepSec(0))
        assertEquals(60, ArtSeekEdge.clampStepSec(99))
        assertEquals(10, ArtSeekEdge.adjustStepSec(5, +5))
        assertEquals(1, ArtSeekEdge.adjustStepSec(3, -5))
        assertEquals(30_000L, ArtSeekEdge.computeTarget(20_000L, 180_000L, +1, ArtSeekEdge.stepMs(10)))
        assertEquals(10_000L, ArtSeekEdge.computeTarget(20_000L, 180_000L, -1, ArtSeekEdge.stepMs(10)))
    }

    @Test
    fun keepScreenOnPolicyTitleWrapAndYtmTrackingUrlRewrite() {
        // 1) ScreenWakePolicy
        assertEquals(false, ScreenWakePolicy.shouldKeepOn(ScreenWakePolicy.OFF, onlyPlaying = false, isCharging = true, isPlaying = true))
        assertEquals(false, ScreenWakePolicy.shouldKeepOn(ScreenWakePolicy.CHARGING, onlyPlaying = false, isCharging = false, isPlaying = true))
        assertEquals(true, ScreenWakePolicy.shouldKeepOn(ScreenWakePolicy.CHARGING, onlyPlaying = false, isCharging = true, isPlaying = false))
        assertEquals(false, ScreenWakePolicy.shouldKeepOn(ScreenWakePolicy.CHARGING, onlyPlaying = true, isCharging = true, isPlaying = false))
        assertEquals(true, ScreenWakePolicy.shouldKeepOn(ScreenWakePolicy.CHARGING, onlyPlaying = true, isCharging = true, isPlaying = true))
        assertEquals(true, ScreenWakePolicy.shouldKeepOn(ScreenWakePolicy.ALWAYS, onlyPlaying = false, isCharging = false, isPlaying = false))
        assertEquals(false, ScreenWakePolicy.shouldKeepOn(ScreenWakePolicy.ALWAYS, onlyPlaying = true, isCharging = false, isPlaying = false))
        assertEquals(true, ScreenWakePolicy.shouldKeepOn(ScreenWakePolicy.ALWAYS, onlyPlaying = true, isCharging = false, isPlaying = true))

        // 2) TitleScrollMath looping offset wrap (both forward & reverse finger drag)
        assertEquals(20f, TitleScrollMath.wrapOffset(220f, 200f), 0.001f)
        assertEquals(180f, TitleScrollMath.wrapOffset(-20f, 200f), 0.001f)
        assertEquals(0f, TitleScrollMath.wrapOffset(10f, 0f), 0.001f)

        // 3) YTM tracking URL cleanly overwrites stale client params & includes len/rt/final
        val rewritten = YTM.buildTrackingUrl(
            baseUrl = "https://s.youtube.com/api/stats/watchtime?ns=yt&c=VISIONOS&cver=0.1&docid=abc",
            videoId = "abc",
            cpn = "1234567890abcdef",
            clientName = "WEB_REMIX",
            clientVersion = YTM.WEB_REMIX_VERSION,
            useMusicHost = true,
            elapsedSec = 42,
            durationSec = 200,
            isFinal = true
        )
        assertTrue(rewritten.startsWith("https://music.youtube.com/api/stats/watchtime?"))
        assertTrue(rewritten.contains("c=WEB_REMIX"))
        assertTrue(!rewritten.contains("c=VISIONOS"))
        assertTrue(rewritten.contains("len=200"))
        assertTrue(rewritten.contains("rt=42"))
        assertTrue(rewritten.contains("final=1"))
        assertTrue(rewritten.contains("state=paused"))
        assertEquals(true, YTM.resolveTvRoute("player", "").useTv)
    }

    @Test
    fun rhythmGameTitleNormalizationYtDescAndLocalLrcStore() {
        // 1) Rhythm-game leading/trailing noise stripping & fallback candidates
        assertEquals("Destr0yer", LrcParser.cleanTitle("【CHUNITHM】Destr0yer (Long ver.)"))
        assertEquals("Tempestissimo", LrcParser.cleanTitle("[Arcaea] Tempestissimo (Game Size)"))
        assertEquals("Titania", LrcParser.cleanTitle("【オンゲキ】Titania【Full】"))
        assertEquals("..", LrcParser.cleanTitle(".."))
        assertEquals("(Official)", LrcParser.cleanTitle("(Official)"))

        val cands1 = LrcParser.titleCandidates("[SDVX ∇] qfeileadh - ΛVYXXI", "plushie fan")
        assertTrue(cands1.any { it.first == "ΛVYXXI" && it.second == "qfeileadh" })

        val cands2 = LrcParser.titleCandidates("DJ Raisei - Fractured Heaven 【TWC2024】", "DJ Raisei")
        assertEquals("Fractured Heaven" to "DJ Raisei", cands2.first())

        val cands3 = LrcParser.titleCandidates("Garakuta Doll Play 〜ガラクタ・ドール・プレイ〜", "t+pazolite")
        assertTrue(cands3.any { it.first == "Garakuta Doll Play" && it.second == "t+pazolite" })

        // 2) YouTube official description lyrics extraction (rejects Topic boilerplate & chapters)
        val ytDesc = """
            Arcaea 収録楽曲「Test Anthem」公式動画

            ▼歌詞
            夜明け前の静寂に響く声
            光の欠片を拾い集めて
            終わらないリズムに身を委ね
            遠くの星まで届けるよ

            ---
            作詞・作曲: Sample Artist
            https://example.com
        """.trimIndent()
        val extracted = LrcParser.extractDescLyrics(ytDesc)
        assertNotNull(extracted)
        assertTrue(extracted!!.contains("夜明け前の静寂に響く声"))
        assertTrue(extracted.contains("遠くの星まで届けるよ"))
        assertTrue(!extracted.contains("https://example.com"))
        assertTrue(!extracted.contains("作詞・作曲"))

        val topicDesc = """
            Provided to YouTube by TuneCore Japan

            Lyrics
            Track · Artist
            Album
            ℗ 2025 Label

            Auto-generated by YouTube.
        """.trimIndent()
        assertEquals(null, LrcParser.extractDescLyrics(topicDesc))

        val chapterDesc = """
            【歌詞】
            0:00 Intro
            0:45 Verse
            1:30 Chorus
            2:15 Outro
        """.trimIndent()
        assertEquals(null, LrcParser.extractDescLyrics(chapterDesc))

        // 3) LocalLyricsStore: UTF-8, Shift_JIS, UTF-16LE, binary rejection, CRUD
        val tmpDir = java.io.File(System.getProperty("java.io.tmpdir"), "soniva_lrc_${System.nanoTime()}")
        try {
            app.soniva.net.LocalLyricsStore.initDir(tmpDir)
            val sjisLrc = "[00:05.00]音ゲーの同期歌詞テスト\n[00:10.50]二行目の歌詞です".toByteArray(java.nio.charset.Charset.forName("Shift_JIS"))
            val savedSynced = app.soniva.net.LocalLyricsStore.save("abc12345", sjisLrc)
            assertNotNull(savedSynced)
            assertEquals(app.soniva.net.LyricsSource.LOCAL_LRC_SYNCED, savedSynced!!.source)
            assertEquals(2, savedSynced.lines.size)
            assertEquals("音ゲーの同期歌詞テスト", savedSynced.lines[0].text)
            assertEquals(true, app.soniva.net.LocalLyricsStore.has("abc12345"))
            assertEquals(1, app.soniva.net.LocalLyricsStore.count())

            val reloaded = app.soniva.net.LocalLyricsStore.load("abc12345")
            assertNotNull(reloaded)
            assertEquals("二行目の歌詞です", reloaded!!.lines[1].text)

            // Plain text (.txt) without timestamps + UTF-16LE BOM
            val plainText = "タイムタグなしのローカル歌詞\n二行目"
            val utf16Bytes = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + plainText.toByteArray(Charsets.UTF_16LE)
            val savedPlain = app.soniva.net.LocalLyricsStore.save("sc:999", utf16Bytes)
            assertNotNull(savedPlain)
            assertEquals(app.soniva.net.LyricsSource.LOCAL_LRC_PLAIN, savedPlain!!.source)
            assertEquals(plainText, savedPlain.plainText)
            assertEquals(2, app.soniva.net.LocalLyricsStore.count())

            // Reject binary / NUL-containing payload
            assertEquals(null, app.soniva.net.LocalLyricsStore.save("bad", byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x00, 0x01)))

            assertEquals(true, app.soniva.net.LocalLyricsStore.delete("abc12345"))
            assertEquals(false, app.soniva.net.LocalLyricsStore.has("abc12345"))
            assertEquals(1, app.soniva.net.LocalLyricsStore.clearAll())
            assertEquals(0, app.soniva.net.LocalLyricsStore.count())
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun bpmMatchingEnvelopeAutocorrelationAndCrossfadeCurves() {
        // 1) osu! candidate picker prefers ranked/loved vetted maps and requires title match
        val osuCands = listOf(
            app.soniva.net.BpmMath.OsuCandidate("Kry.exe's J-Core Set", "", "Various Artists", "", 95f, isVetted = false),
            app.soniva.net.BpmMath.OsuCandidate("Tempestissimo", "Tempestissimo", "t+pazolite", "t+pazolite", 231f, isVetted = true),
            app.soniva.net.BpmMath.OsuCandidate("Tempestissimo", "", "Nightcore Uploader", "", 275f, isVetted = false),
        )
        assertEquals(231f, app.soniva.net.BpmMath.pickOsuCandidate("Tempestissimo", "t+pazolite", osuCands))
        assertEquals(null, app.soniva.net.BpmMath.pickOsuCandidate("Unrelated Song", "Someone", osuCands))

        // 2) Synthetic 128 BPM periodic onset pulse envelope -> estimates ~128 BPM accurately
        val hopSec = 0.02f // 50 Hz
        val periodFrames = 60.0 / 128.0 / hopSec // 23.4375 frames
        val env = FloatArray(700) { i ->
            val phase = (i % periodFrames)
            if (phase < 1.5 || phase > periodFrames - 0.5) 1.0f else 0.05f
        }
        val est = app.soniva.net.BpmMath.estimateBpmFromEnvelope(env, hopSec = hopSec)
        assertNotNull(est)
        assertTrue("expected ~128 BPM, got $est", kotlin.math.abs(est!! - 128f) <= 2.5f)

        // 3) Crossfade curves: equal-power maintains constant total power (out^2 + in^2 ~= 1)
        val (o0, i0) = app.soniva.net.BpmMath.computeCrossfadeGains(0f, app.soniva.net.BpmMath.CURVE_SMOOTH)
        val (om, im) = app.soniva.net.BpmMath.computeCrossfadeGains(0.5f, app.soniva.net.BpmMath.CURVE_SMOOTH)
        val (o1, i1) = app.soniva.net.BpmMath.computeCrossfadeGains(1f, app.soniva.net.BpmMath.CURVE_SMOOTH)
        assertEquals(1f, o0, 0.001f); assertEquals(0f, i0, 0.001f)
        assertEquals(1f, om * om + im * im, 0.01f)
        assertEquals(0f, o1, 0.001f); assertEquals(1f, i1, 0.001f)

        val (djOut, djIn) = app.soniva.net.BpmMath.computeCrossfadeGains(0.5f, app.soniva.net.BpmMath.CURVE_DJ)
        assertTrue("DJ curve brings incoming track up faster than linear 0.5", djIn > 0.75f)
        assertTrue("DJ curve holds outgoing track longer", djOut > 0.7f)

        // 4) Smart BPM crossfade duration: matching or 2x harmonic BPM keeps full length; clashing BPMs shorten cleanly
        assertEquals(8000L, app.soniva.net.BpmMath.computeSmartFadeMs(8, 128f, 130f, smartEnabled = true))
        assertEquals(8000L, app.soniva.net.BpmMath.computeSmartFadeMs(8, 90f, 180f, smartEnabled = true)) // 2x harmonic
        assertEquals(4000L, app.soniva.net.BpmMath.computeSmartFadeMs(8, 100f, 145f, smartEnabled = true)) // large clash
        assertEquals(8000L, app.soniva.net.BpmMath.computeSmartFadeMs(8, 100f, 145f, smartEnabled = false))
        assertEquals(0L, app.soniva.net.BpmMath.computeSmartFadeMs(0, 128f, 128f, smartEnabled = true))

        // 5) Crossfade dual-jacket geometry & plain BPM chip formatter (no Mix fallback, no star)
        assertEquals("175 BPM", app.soniva.screens.CrossfadeStageMath.formatBpmChip(175.2f))
        assertEquals("", app.soniva.screens.CrossfadeStageMath.formatBpmChip(null))
        assertEquals("", app.soniva.screens.CrossfadeStageMath.formatBpmChip(0f))

        val st = app.soniva.screens.CrossfadeStageMath.computeStage(
            stageCX = 360f, stageTop = 100f, stageBot = 700f, stageW = 640f,
            dualGap = 24f, topChipReserve = 76f, labelReserve = 96f, minSide = 120f
        )
        assertTrue("left jacket strictly left of center", st.leftCX < 360f)
        assertTrue("right jacket strictly right of center", st.rightCX > 360f)
        assertTrue("BPM chip floats above jackets", st.chipTop < st.artCY - st.dualSide * 0.5f)
        assertTrue("labels sit directly below jackets", st.labelTop >= st.artCY + st.dualSide * 0.5f)
        assertEquals(false, app.soniva.screens.CrossfadeStageMath.shouldTriggerTitleHandoff(0.5f))
        assertEquals(true, app.soniva.screens.CrossfadeStageMath.shouldTriggerTitleHandoff(0.85f))

        // 6) Automix tempo matching: within +/-8% (including 2x harmonic), ramps smoothly to native 1.0x
        val plan = app.soniva.net.BpmMath.computeTempoMatch(175f, 180f)
        assertNotNull(plan)
        assertTrue("incoming starts slowed to match 175/180", plan!!.inStartSpeed in 0.96f..0.98f)
        val (sOut0, sIn0) = app.soniva.net.BpmMath.speedsAtProgress(plan, 0f)
        val (sOut1, sIn1) = app.soniva.net.BpmMath.speedsAtProgress(plan, 1f)
        assertEquals(1f, sOut0, 0.001f)
        assertEquals(plan.inStartSpeed, sIn0, 0.001f)
        assertEquals(1f, sIn1, 0.001f)
        assertTrue("outgoing stays gently within +/-5%", sOut1 in 0.95f..1.05f)
        assertNotNull(app.soniva.net.BpmMath.computeTempoMatch(90f, 176f))
        assertEquals(null, app.soniva.net.BpmMath.computeTempoMatch(100f, 140f))

        // 7) User-crafted Setlist MixTransition math, Setlist transformations, SetlistStore & PinnedItem helpers
        val trCustom = app.soniva.model.MixTransition(outStartMs = 80_000L, inStartMs = 23_000L, durationMs = 6_000L, curve = app.soniva.model.MixStyle.RISE)
        assertEquals(80_000L, app.soniva.model.MixStyle.computeTriggerMs(trCustom, 100_000L))
        val trAutoEnd = app.soniva.model.MixTransition(outStartMs = -1L, inStartMs = 0L, durationMs = 6_000L, curve = app.soniva.model.MixStyle.FADE)
        assertEquals(94_000L, app.soniva.model.MixStyle.computeTriggerMs(trAutoEnd, 100_000L))
        val trCut = app.soniva.model.MixTransition(outStartMs = 50_000L, inStartMs = 10_000L, durationMs = 8_000L, curve = app.soniva.model.MixStyle.CUT)
        assertEquals(300L, app.soniva.model.MixStyle.effectiveDurationMs(trCut))

        val s1 = Song("v1", "IRIS OUT", listOf(app.soniva.model.Ref("米津玄師", null)), null, 100, null)
        val s2 = Song("v2", "ヒビカセ", listOf(app.soniva.model.Ref("Reol", null)), null, 230, null)
        val s3 = Song("sc:3", "Night Mix", listOf(app.soniva.model.Ref("DJ", null)), null, 180, null)
        val tmpSl = java.io.File(System.getProperty("java.io.tmpdir"), "soniva_sl_${System.nanoTime()}.json")
        try {
            app.soniva.model.SetlistStore.initFile(tmpSl)
            var sl = app.soniva.model.SetlistStore.create("My DJ Set", listOf(s1, s2, s3))
            sl = app.soniva.model.SetlistStore.save(sl.withTransition(0, trCustom))
            val got = app.soniva.model.SetlistStore.get(sl.id)
            assertNotNull(got)
            assertEquals(3, got!!.songs.size)
            assertEquals(80_000L, got.transitions[0]?.outStartMs)
            assertEquals(23_000L, got.transitions[0]?.inStartMs)
            // Removing track 0 drops transition 0 cleanly; moving tracks keeps matching consecutive pairs
            val afterRem = got.withSongRemoved(0)
            assertEquals(2, afterRem.songs.size)
            assertEquals(null, afterRem.transitions[0])
            val afterMove = got.withSongMoved(2, 0) // [s3, s1, s2] -> (s1, s2) shifted to index 1!
            assertEquals(23_000L, afterMove.transitions[1]?.inStartMs)
            assertEquals(true, app.soniva.model.SetlistStore.delete(sl.id))
            assertEquals(0, app.soniva.model.SetlistStore.list().size)
        } finally {
            tmpSl.delete()
        }

        val pinSl = app.soniva.model.PinnedItem.fromSetlist(app.soniva.model.Setlist("sl_1", "My DJ Set", listOf(s1, s2)))
        val pinPl = app.soniva.model.PinnedItem.fromPlaylist(Playlist("VLPL_99", "Favorites", "公開", "https://img/p", "PL_99"))
        assertEquals(true, pinSl.isSetlist)
        assertEquals("sl:sl_1", pinSl.id)
        assertEquals("セットリスト • 2曲", pinSl.subtitle)
        assertEquals(false, pinPl.isSetlist)
        assertEquals("pl:PL_99", pinPl.id)
    }

    @Test
    fun outputDevicePickerListAndSpotifyMixPresets() {
        // 1) Output device list prioritizes BT > Wired > Home > Built-in speaker, deduplicates names, marks first as system default
        val opts = app.soniva.screens.AudioRoute.classifyAll(
            listOf(
                Triple(10, 2, "SO-53C"),               // built-in speaker
                Triple(20, 3, "SO-53C"),               // wired headset with phone model name -> falls back to 有線イヤホン
                Triple(30, 8, "WF-1000XM5"),           // Bluetooth earbuds
                Triple(31, 8, "WF-1000XM5"),           // duplicate BT entry should be deduplicated
                Triple(40, 27, "JBL Flip 6"),          // Bluetooth speaker
                Triple(50, 9, "Living HDMI"),          // HDMI / home device
            ),
            phoneModel = "SO-53C",
        )
        assertEquals(5, opts.size)
        assertEquals("WF-1000XM5", opts[0].label)
        assertEquals(true, opts[0].isSystemDefault)
        assertEquals("JBL Flip 6", opts[1].label)
        assertEquals(false, opts[1].isSystemDefault)
        assertEquals("有線イヤホン", opts[2].label)
        assertEquals("Living HDMI", opts[3].label)
        assertEquals("本体スピーカー", opts[4].label)

        // 2) Spotify-style MixPreset presets (Auto/Fade/Rise/Blend/Wave/Melt/Slam), 12-bar math & beat-grid snap
        assertEquals(8_000L, app.soniva.model.MixStyle.barsToMs(4, 120f))
        assertEquals(4_000L, app.soniva.model.MixStyle.barsToMs(2, 120f))
        assertEquals(16_000L, app.soniva.model.MixStyle.barsToMs(8, 120f))
        assertEquals(24_000L, app.soniva.model.MixStyle.barsToMs(12, 120f))
        assertEquals(6_000L, app.soniva.model.MixStyle.barsToMs(4, null, fallbackMs = 6_000L))
        assertEquals(1_000L, app.soniva.model.MixStyle.snapToBeatMs(1_180L, 120f)) // 500ms/beat -> snaps to 1000ms
        assertEquals(1_500L, app.soniva.model.MixStyle.snapToBeatMs(1_320L, 120f)) // 500ms/beat -> snaps to 1500ms

        val rise = app.soniva.model.MixPreset.applyTo(app.soniva.model.MixPreset.RISE, app.soniva.model.MixTransition(), 130f)
        assertEquals(app.soniva.model.MixStyle.RISE, rise.curve)
        assertEquals("Overlap", app.soniva.model.MixStyle.volumeLabel(rise.curve))
        assertEquals(app.soniva.model.MixEq.BASS_SWAP, rise.eqMode)
        assertEquals("End bass swap", app.soniva.model.MixEq.label(rise.eqMode))
        assertEquals(app.soniva.model.MixFx.LOW_PASS, rise.fxMode)
        assertEquals("Low pass", app.soniva.model.MixFx.label(rise.fxMode))
        assertEquals(4, rise.bars)
        assertTrue("4 bars at 130 BPM ~= 7385ms", rise.durationMs in 7_300L..7_500L)

        val wave = app.soniva.model.MixPreset.applyTo(app.soniva.model.MixPreset.WAVE, app.soniva.model.MixTransition(), 128f)
        assertEquals(app.soniva.model.MixEq.MID_SWAP, wave.eqMode)
        assertEquals("Center bass swap", app.soniva.model.MixEq.label(wave.eqMode))
        assertEquals(app.soniva.model.MixFx.LOW_PASS, wave.fxMode)
        assertEquals(8, wave.bars)

        val melt = app.soniva.model.MixPreset.applyTo(app.soniva.model.MixPreset.MELT, app.soniva.model.MixTransition(), 128f)
        assertEquals(app.soniva.model.MixFx.HIGH_PASS, melt.fxMode)
        assertEquals(app.soniva.model.MixStyle.BLEND, melt.curve)

        val slam = app.soniva.model.MixPreset.applyTo(app.soniva.model.MixPreset.SLAM, app.soniva.model.MixTransition(), 130f)
        assertEquals(300L, slam.durationMs)
        assertEquals(app.soniva.model.MixEq.START_SWAP, slam.eqMode)
        assertEquals(app.soniva.model.MixFx.OFF, slam.fxMode)

        // 3) EQ & FX contour endpoints stay valid in [0..1] and invert cleanly from start -> end
        val (eqOut0, eqIn0) = app.soniva.model.MixEq.levelsAt(0f, app.soniva.model.MixEq.BASS_SWAP)
        val (eqOut1, eqIn1) = app.soniva.model.MixEq.levelsAt(1f, app.soniva.model.MixEq.BASS_SWAP)
        assertTrue("bass swap holds outgoing bass at start", eqOut0 > 0.9f && eqIn0 < 0.2f)
        assertTrue("bass swap flips to incoming bass at end", eqOut1 < 0.2f && eqIn1 > 0.9f)
        val (stOutMid, stInMid) = app.soniva.model.MixEq.levelsAt(0.35f, app.soniva.model.MixEq.START_SWAP)
        assertTrue("start bass swap swaps early", stOutMid < 0.2f && stInMid > 0.9f)

        val (fxOut0, fxIn0) = app.soniva.model.MixFx.levelsAt(0f, app.soniva.model.MixFx.LOW_PASS)
        val (fxOut1, fxIn1) = app.soniva.model.MixFx.levelsAt(1f, app.soniva.model.MixFx.LOW_PASS)
        assertTrue("low pass opens incoming and closes outgoing", fxOut0 > 0.9f && fxOut1 < 0.25f && fxIn0 < 0.25f && fxIn1 > 0.9f)

        // 4) Camelot Wheel conversion, harmonic compatibility (including 12 <-> 1 wrap), DJ sort & Auto Mix
        assertEquals("5A", app.soniva.model.CamelotKey.toCamelot("C minor"))
        assertEquals("3A", app.soniva.model.CamelotKey.toCamelot("Bbm"))
        assertEquals("8B", app.soniva.model.CamelotKey.toCamelot("C major"))
        assertEquals("2B", app.soniva.model.CamelotKey.toCamelot("F# major"))
        assertEquals("11A", app.soniva.model.CamelotKey.toCamelot("11a"))
        assertEquals(3, app.soniva.model.CamelotKey.compatibility("5A", "C minor")?.level)
        assertEquals(2, app.soniva.model.CamelotKey.compatibility("12A", "1A")?.level)
        assertEquals(2, app.soniva.model.CamelotKey.compatibility("5A", "5B")?.level)
        assertEquals(1, app.soniva.model.CamelotKey.compatibility("5A", "7A")?.level)
        assertEquals(0, app.soniva.model.CamelotKey.compatibility("5A", "10B")?.level)

        val tA = Song("a", "Fast", listOf(app.soniva.model.Ref("X", null)), null, 180, null)
        val tB = Song("b", "Slow", listOf(app.soniva.model.Ref("Y", null)), null, 180, null)
        val tC = Song("c", "Mid", listOf(app.soniva.model.Ref("Z", null)), null, 180, null)
        val sl0 = app.soniva.model.Setlist("s", "DJ", listOf(tA, tB, tC))
        val bpmMap = mapOf("a" to 140f, "b" to 120f, "c" to 128f)
        val sorted = sl0.sortedForMix(bpmMap)
        assertEquals(listOf("b", "c", "a"), sorted.songs.map { it.videoId })
        val autoMixed = sorted.withAutoMixAll(bpmMap)
        assertEquals(2, autoMixed.transitions.size)
        assertEquals(true, autoMixed.transitions[0]?.enabled)
        assertEquals(app.soniva.model.MixPreset.AUTO, autoMixed.transitions[0]?.preset)

        // 5) Launcher mode opt-in helpers, BPM source licenses, and single-device output check
        assertEquals(true, LauncherMode.isPackageDefaultHome("app.soniva", "app.soniva"))
        assertEquals(false, LauncherMode.isPackageDefaultHome("android", "app.soniva"))
        assertEquals(false, LauncherMode.isPackageDefaultHome("com.google.android.apps.nexuslauncher", "app.soniva"))
        assertEquals(false, LauncherMode.isPackageDefaultHome(null, "app.soniva"))
        assertEquals(android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_ENABLED, LauncherMode.desiredComponentState(true))
        assertEquals(android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED, LauncherMode.desiredComponentState(false))

        assertTrue("AcousticBrainz carries CC0 license", app.soniva.net.BpmSource.ACOUSTIC_BRAINZ.license.contains("CC0"))
        assertTrue("Arcade DB carries MIT license", app.soniva.net.BpmSource.ARCADE_INDEX.license.contains("MIT"))
        assertEquals("", app.soniva.net.BpmSource.LOCAL_ANALYSIS.license)
        assertEquals("", app.soniva.net.BpmSource.OSU.license)
        assertEquals("", app.soniva.net.BpmSource.SOUNDCLOUD.license)

        val speakerOnly = app.soniva.screens.AudioRoute.classifyAll(listOf(Triple(1, 2, "SO-53C")), "SO-53C")
        assertEquals(1, speakerOnly.size)

        // 6) Home dual account avatars when both YTM & SoundCloud are logged in + 4-square APPS_4 icon path
        val both = app.soniva.screens.HomeAccountBadges.resolve(true, "https://yt/a.jpg", true, "https://sc/b.jpg")
        assertEquals(2, both.size)
        assertEquals(false, both[0].isSoundCloud)
        assertEquals("https://yt/a.jpg", both[0].photo)
        assertEquals(true, both[1].isSoundCloud)
        assertEquals("https://sc/b.jpg", both[1].photo)

        val ytmOnly = app.soniva.screens.HomeAccountBadges.resolve(true, "https://yt/a.jpg", false, "")
        assertEquals(1, ytmOnly.size)
        assertEquals(false, ytmOnly[0].isSoundCloud)

        val scOnly = app.soniva.screens.HomeAccountBadges.resolve(false, "", true, "https://sc/b.jpg")
        assertEquals(1, scOnly.size)
        assertEquals(true, scOnly[0].isSoundCloud)

        val guest = app.soniva.screens.HomeAccountBadges.resolve(false, "", false, "")
        assertEquals(1, guest.size)
        assertEquals("", guest[0].photo)

        // Verify Ic.APPS_4 defines exactly 4 closed rounded-square subpaths (Z count == 4)
        assertEquals(4, app.soniva.ui.Ic.APPS_4.count { it == 'Z' })

        // 7) Modular Now Playing theme ("Material" vs "Solid", independently split between Artwork and Controls)
        assertEquals("Material", PlayerTheme.label(PlayerTheme.MATERIAL))
        assertEquals("Solid", PlayerTheme.label(PlayerTheme.SOLID))
        assertEquals("Material", PlayerTheme.label(99))
        assertEquals(false, PlayerTheme.isSolidArt(PlayerTheme.MATERIAL))
        assertEquals(true, PlayerTheme.isSolidArt(PlayerTheme.SOLID))
        assertEquals(false, PlayerTheme.isSolidCtrl(PlayerTheme.MATERIAL))
        assertEquals(true, PlayerTheme.isSolidCtrl(PlayerTheme.SOLID))
        assertEquals("Material", PlayerTheme.summary(PlayerTheme.MATERIAL, PlayerTheme.MATERIAL))
        assertEquals("Solid", PlayerTheme.summary(PlayerTheme.SOLID, PlayerTheme.SOLID))
        assertEquals("ジャケット: Solid / コントロール: Material", PlayerTheme.summary(PlayerTheme.SOLID, PlayerTheme.MATERIAL))
        assertEquals("ジャケット: Material / コントロール: Solid", PlayerTheme.summary(PlayerTheme.MATERIAL, PlayerTheme.SOLID))

        // 8) Smart preview camera focus (FULL = 1x centered, ARTWORK = zoom + pan down to show top half, CONTROLS = zoom + pan up to show bottom half)
        val fullCam = app.soniva.ui.PreviewCameraMath.target(app.soniva.ui.PreviewFocus.FULL, 125f, 252f, 360f, 260f)
        assertEquals(1f, fullCam.zoom, 0.001f)
        assertEquals(0f, fullCam.panY, 0.001f)
        val artCam = app.soniva.ui.PreviewCameraMath.target(app.soniva.ui.PreviewFocus.ARTWORK, 125f, 252f, 360f, 260f)
        assertTrue("Artwork focus zooms in", artCam.zoom > 1.25f)
        assertTrue("Artwork focus pans phone downward to frame top half", artCam.panY > 30f)
        val ctrlCam = app.soniva.ui.PreviewCameraMath.target(app.soniva.ui.PreviewFocus.CONTROLS, 125f, 252f, 360f, 260f)
        assertEquals(artCam.zoom, ctrlCam.zoom, 0.001f)
        assertTrue("Controls focus pans phone upward to frame bottom half", ctrlCam.panY < -30f)
        // Narrow viewport caps zoom so phone never clips horizontally
        val narrowCam = app.soniva.ui.PreviewCameraMath.target(app.soniva.ui.PreviewFocus.ARTWORK, 180f, 360f, 220f, 380f)
        assertTrue("Zoom capped to viewport width", 180f * narrowCam.zoom <= 220f * 0.95f)

        // Landscape preview camera pans horizontally (ARTWORK = left half -> panX > 0; CONTROLS = right half -> panX < 0)
        val landArt = app.soniva.ui.PreviewCameraMath.target(app.soniva.ui.PreviewFocus.ARTWORK, 330f, 170f, 360f, 260f, landscape = true)
        assertTrue("Landscape artwork zooms in", landArt.zoom > 1.25f)
        assertTrue("Landscape artwork pans right to show left jacket", landArt.panX > 30f)
        assertEquals(0f, landArt.panY, 0.001f)
        val landCtrl = app.soniva.ui.PreviewCameraMath.target(app.soniva.ui.PreviewFocus.CONTROLS, 330f, 170f, 360f, 260f, landscape = true)
        assertEquals(landArt.zoom, landCtrl.zoom, 0.001f)
        assertTrue("Landscape controls pan left to show right panel", landCtrl.panX < -30f)
        assertEquals(0f, landCtrl.panY, 0.001f)

        // Continuous focus camera across Portrait <-> Landscape rotation (mid-flight stays smooth & monotonic)
        val midArt = app.soniva.ui.PreviewCameraMath.targetContinuous(app.soniva.ui.PreviewFocus.ARTWORK, 125f, 252f, 330f, 170f, 360f, 260f, 0.5f)
        assertEquals((artCam.zoom + landArt.zoom) * 0.5f, midArt.zoom, 0.001f)
        assertEquals(landArt.panX * 0.5f, midArt.panX, 0.001f)
        assertEquals(artCam.panY * 0.5f, midArt.panY, 0.001f)

        // 8b) Dual-phone preview layout (Home LEFT, Player RIGHT) + SPEED_DIAL focus camera
        val portPair = app.soniva.ui.PreviewCameraMath.pairLayout(320f, 228f, 0.495f, gapFrac = 0.085f)
        val landPair = app.soniva.ui.PreviewCameraMath.pairLayout(320f, 228f, 1.94f, gapFrac = 0.055f)
        assertTrue("Home sits strictly to the LEFT of Player (portrait)", portPair.homeL + portPair.phoneW < portPair.playerL)
        assertTrue("Home sits strictly to the LEFT of Player (landscape)", landPair.homeL + landPair.phoneW < landPair.playerL)
        assertTrue("Portrait dual pair fits within available width", portPair.playerL + portPair.phoneW <= 320.01f)
        assertTrue("Landscape dual pair fits within available width", landPair.playerL + landPair.phoneW <= 320.01f)
        assertEquals("Symmetric center offsets", -portPair.homeRelX, portPair.playerRelX, 0.01f)

        val dualFull = app.soniva.ui.PreviewCameraMath.targetDual(app.soniva.ui.PreviewFocus.FULL, portPair, 320f, 228f)
        assertEquals(1f, dualFull.zoom, 0.001f)
        assertEquals(0f, dualFull.panX, 0.001f)
        assertEquals(0f, dualFull.panY, 0.001f)

        val dualSd = app.soniva.ui.PreviewCameraMath.targetDual(app.soniva.ui.PreviewFocus.SPEED_DIAL, portPair, 320f, 228f)
        assertTrue("Speed Dial focus zooms in", dualSd.zoom > 1.3f)
        assertTrue("Speed Dial pans RIGHT to center LEFT Home phone", dualSd.panX > 40f)

        val dualArt = app.soniva.ui.PreviewCameraMath.targetDual(app.soniva.ui.PreviewFocus.ARTWORK, portPair, 320f, 228f)
        assertTrue("Artwork focus zooms in", dualArt.zoom > 1.3f)
        assertTrue("Artwork pans LEFT to center RIGHT Player phone", dualArt.panX < -40f)
        assertTrue("Artwork pans DOWN to show jacket top half", dualArt.panY > 20f)

        val dualCtrl = app.soniva.ui.PreviewCameraMath.targetDual(app.soniva.ui.PreviewFocus.CONTROLS, portPair, 320f, 228f)
        assertTrue("Controls pans LEFT to center RIGHT Player phone", dualCtrl.panX < -40f)
        assertTrue("Controls pans UP to show bottom controls", dualCtrl.panY < -20f)

        val dualSdLand = app.soniva.ui.PreviewCameraMath.targetDual(app.soniva.ui.PreviewFocus.SPEED_DIAL, landPair, 320f, 228f, landscape = true)
        assertTrue("Landscape Speed Dial zooms into LEFT Home phone", dualSdLand.zoom > 1.5f && dualSdLand.panX > 80f)
        val dualSdMid = app.soniva.ui.PreviewCameraMath.targetDualContinuous(app.soniva.ui.PreviewFocus.SPEED_DIAL, portPair, landPair, 320f, 228f, 0.5f)
        assertEquals((dualSd.zoom + dualSdLand.zoom) * 0.5f, dualSdMid.zoom, 0.001f)
        assertEquals((dualSd.panX + dualSdLand.panX) * 0.5f, dualSdMid.panX, 0.001f)

        val dualTab = app.soniva.ui.PreviewCameraMath.targetDual(app.soniva.ui.PreviewFocus.TAB_BAR, portPair, 320f, 228f)
        assertTrue("Tab bar focus zooms into LEFT Home phone bottom", dualTab.zoom > 1.45f && dualTab.panX > 40f && dualTab.panY < -20f)
        val dualTabLand = app.soniva.ui.PreviewCameraMath.targetDual(app.soniva.ui.PreviewFocus.TAB_BAR, landPair, 320f, 228f, landscape = true)
        assertTrue("Landscape tab bar focus zooms into LEFT Home phone", dualTabLand.zoom > 1.5f && dualTabLand.panX > 80f && dualTabLand.panY <= 0f)
        val tightLandPair = app.soniva.ui.PreviewCameraMath.pairLayout(420f, 160f, 1.94f, gapFrac = 0.055f)
        val dualTabTightLand = app.soniva.ui.PreviewCameraMath.targetDual(app.soniva.ui.PreviewFocus.TAB_BAR, tightLandPair, 420f, 160f, landscape = true)
        assertTrue("Short landscape viewport zooms to fit height while biasing upward to tab bar (zoom=${dualTabTightLand.zoom}, panY=${dualTabTightLand.panY})", dualTabTightLand.zoom > 1.35f && dualTabTightLand.panX > 80f && dualTabTightLand.panY < 0f)

        // 9) SolidBleed edge-stretch C0 seam continuity & expand-linked pause brightness
        val topStrip = app.soniva.ui.SolidBleed.stripFrac(marginPx = 160f, coverSide = 720f, stretch = 2.3f, minFrac = 0.06f, maxFrac = 0.16f)
        assertTrue("Top strip stays compact (6..16%)", topStrip in 0.06f..0.16f)
        val topMap = app.soniva.ui.SolidBleed.axisMap(srcStart = 0f, srcEnd = 100f, dstStart = 0f, dstEnd = 160f, mirrored = true)
        assertEquals("Top seam maps src=0 -> dst=artT (160) with zero jump", 160f, 0f * topMap.scale + topMap.translate, 0.01f)
        assertEquals("Top screen edge maps src=100 -> dst=0", 0f, 100f * topMap.scale + topMap.translate, 0.01f)
        val botMap = app.soniva.ui.SolidBleed.axisMap(srcStart = 720f, srcEnd = 1000f, dstStart = 880f, dstEnd = 1600f, mirrored = true)
        assertEquals("Bottom seam maps src=1000 -> dst=artB (880) with zero jump", 880f, 1000f * botMap.scale + botMap.translate, 0.01f)
        assertEquals("Bottom screen edge maps src=720 -> dst=1600", 1600f, 720f * botMap.scale + botMap.translate, 0.01f)
        assertEquals(0f, app.soniva.ui.SolidBleed.pauseDimForExpand(1f, 0f), 0.001f)
        assertEquals(0.5f, app.soniva.ui.SolidBleed.pauseDimForExpand(1f, 0.5f), 0.001f)
        assertEquals(1f, app.soniva.ui.SolidBleed.pauseDimForExpand(1f, 1f), 0.001f)
        assertEquals(0f, app.soniva.ui.SolidBleed.pauseDimForExpand(0f, 1f), 0.001f)

        // Progressive 4-sided Solid expand/collapse morph: ALL 4 edges dissolve early, L/R ease from 14% -> 7% bezel bleed
        val m0 = app.soniva.ui.SolidBleed.expandMorph(0f)
        assertEquals(0f, m0.artEdgeFeatherPrimary, 0.001f)
        assertEquals(0f, m0.artEdgeFeatherSecondary, 0.001f)
        assertEquals(0f, m0.bleedAlpha, 0.001f)
        assertEquals(0f, m0.artHide, 0.001f)
        val mMid = app.soniva.ui.SolidBleed.expandMorph(0.50f)
        assertTrue("Top/bottom edges already softening mid-flight", mMid.artEdgeFeatherPrimary > 0.5f)
        assertTrue("Left/right edges ALSO softening mid-flight", mMid.artEdgeFeatherSecondary > 0.5f)
        assertEquals(0.14f, mMid.artSecondarySpan, 0.001f)
        assertTrue("Blurred bleed rising mid-flight", mMid.bleedAlpha > 0.5f)
        assertEquals("FullBleed stays blurred-only mid-flight (zero double image)", 1f, mMid.bleedBlurMix, 0.001f)
        assertEquals(0f, mMid.artHide, 0.001f)
        val mPre = app.soniva.ui.SolidBleed.expandMorph(0.80f)
        assertEquals("Primary edges fully dissolved before final handoff", 1f, mPre.artEdgeFeatherPrimary, 0.001f)
        assertEquals("Secondary edges fully dissolved before final handoff", 1f, mPre.artEdgeFeatherSecondary, 0.001f)
        assertEquals(1f, mPre.bleedBlurMix, 0.001f)
        val m1 = app.soniva.ui.SolidBleed.expandMorph(1f)
        assertEquals(1f, m1.artEdgeFeatherPrimary, 0.001f)
        assertEquals(1f, m1.artEdgeFeatherSecondary, 0.001f)
        assertEquals(0.07f, m1.artSecondarySpan, 0.001f)
        assertEquals(1f, m1.bleedAlpha, 0.001f)
        assertEquals(0f, m1.bleedBlurMix, 0.001f)
        assertEquals(1f, m1.artHide, 0.001f)

        // 10) Local BPM caution flag, note text, and warning triangle SVG icon path (outer triangle + ! bar + ! dot = 3 closed paths)
        assertEquals(true, app.soniva.net.BpmSource.LOCAL_ANALYSIS.isLocal)
        assertEquals(false, app.soniva.net.BpmSource.OSU.isLocal)
        assertEquals(false, app.soniva.net.BpmSource.SOUNDCLOUD.isLocal)
        assertTrue(app.soniva.net.BpmSource.LOCAL_CAUTION_NOTE.isNotEmpty())
        assertEquals(3, app.soniva.ui.Ic.WARNING.count { it == 'z' || it == 'Z' })

        // 11) Lean theme, WaveformPos, SeekWaveformRenderer baseline, and WaveformMath (resample / normalize / SC JSON / hex)
        assertEquals("Lean", PlayerTheme.label(PlayerTheme.LEAN))
        assertEquals("Lean", PlayerTheme.summary(PlayerTheme.LEAN, PlayerTheme.LEAN))
        assertEquals("ジャケット: Lean / コントロール: Material", PlayerTheme.summary(PlayerTheme.LEAN, PlayerTheme.MATERIAL))
        assertEquals(true, PlayerTheme.isLeanArt(PlayerTheme.LEAN))
        assertEquals(false, PlayerTheme.isLeanArt(PlayerTheme.SOLID))
        assertEquals(true, PlayerTheme.isLeanCtrl(PlayerTheme.LEAN))
        assertEquals("上側のみ", WaveformPos.label(WaveformPos.UPPER))
        assertEquals("下側のみ", WaveformPos.label(WaveformPos.LOWER))
        assertEquals("両方", WaveformPos.label(WaveformPos.BOTH))
        assertTrue(app.soniva.ui.SeekWaveformRenderer.targetBaselineFrac(WaveformPos.UPPER) > 0.7f)
        assertTrue(app.soniva.ui.SeekWaveformRenderer.targetBaselineFrac(WaveformPos.LOWER) < 0.3f)
        assertTrue(app.soniva.ui.SeekWaveformRenderer.targetBaselineFrac(WaveformPos.BOTH) in 0.50f..0.65f)

        val scJson = """{"width":1800,"height":140,"samples":[0,12,45,98,140,120,60,30,15,85,130,110,40,20,10,5]}"""
        val scParsed = app.soniva.player.WaveformMath.parseSoundCloudJson(scJson, bins = 32)
        assertNotNull(scParsed)
        assertEquals(32, scParsed!!.size)
        assertTrue("Normalized peaks stay within [0.08..1.0]", scParsed.all { it in 0.08f..1.0f })
        assertTrue("Loud peak rises above quiet floor", scParsed.max() > 0.85f && scParsed.min() < 0.45f)

        val fb1 = app.soniva.player.WaveformMath.fallbackEnvelope("track_a", bins = 48)
        val fb2 = app.soniva.player.WaveformMath.fallbackEnvelope("track_a", bins = 48)
        assertTrue("Fallback envelope is deterministic", fb1.contentEquals(fb2))
        val encoded = app.soniva.player.WaveformMath.encodeHex(fb1)
        val decoded = app.soniva.player.WaveformMath.decodeHex(encoded)
        assertNotNull(decoded)
        assertEquals(fb1.size, decoded!!.size)
        for (i in fb1.indices) assertEquals(fb1[i], decoded[i], 0.01f)

        assertTrue(Ic.SQUARE.isNotEmpty() && Ic.CIRCLE_PLAY.isNotEmpty() && Ic.WAVEFORM.isNotEmpty())

        // 12) AppTheme (Material / Solid) labels & Apple HIG Solid palette (systemGroupedBackground & Liquid Glass materials)
        assertEquals("Material", AppTheme.label(AppTheme.MATERIAL))
        assertEquals("Solid", AppTheme.label(AppTheme.SOLID))
        assertEquals(true, AppTheme.isSolid(AppTheme.SOLID))
        assertEquals(false, AppTheme.isSolid(AppTheme.MATERIAL))
        val solidLight = app.soniva.ui.Scheme.solid(0xFF007AFF.toInt(), dark = false)
        assertEquals(0xFFF2F2F7.toInt(), solidLight.surface)              // systemGroupedBackground
        assertEquals(0xFF000000.toInt(), solidLight.onSurface)
        assertEquals(0xFFFFFFFF.toInt(), solidLight.surfaceContainer)     // secondarySystemGroupedBackground
        assertEquals(0xFFF9F9FB.toInt(), solidLight.surfaceContainerLow)  // Liquid Glass translucent base
        val solidDark = app.soniva.ui.Scheme.solid(0xFF007AFF.toInt(), dark = true)
        assertEquals(0xFF000000.toInt(), solidDark.surface)
        assertEquals(0xFFFFFFFF.toInt(), solidDark.onSurface)
        assertEquals(0xFF1C1C1E.toInt(), solidDark.surfaceContainer)
        assertEquals(0xFF161618.toInt(), solidDark.surfaceContainerLow)

        // Material player scheme stays distinct from Framework7 Solid scheme (isolates Now Playing from AppTheme)
        val playerMatDark = app.soniva.ui.Scheme(0xFF007AFF.toInt(), dark = true)
        assertTrue(solidDark.surface != playerMatDark.surface)

        // 13) YouTube captions quality fallback: >= 2 artifacts ([音楽]/[歌声]/etc.) prefer stable unsynced lyrics
        val cleanXml = """<transcript>
            <text start="1.0" dur="2.0">[音楽]</text>
            <text start="4.0" dur="3.0">夜空に浮かぶ星を見て</text>
            <text start="8.0" dur="3.0">静かに息を吸い込む</text>
            <text start="12.0" dur="3.0">まだ見ぬ明日を探してる</text>
            <text start="16.0" dur="3.0">君の声だけが響いてる</text>
        </transcript>"""
        val cleanParsed = LrcParser.parseXmlCaptionsWithQuality(cleanXml)
        assertEquals(1, cleanParsed.artifactCount)
        assertEquals(4, cleanParsed.lines.size)

        val noisyXml = """<transcript>
            <text start="1.0" dur="2.0">[音楽]</text>
            <text start="4.0" dur="3.0">夜空に浮かぶ星を見て</text>
            <text start="8.0" dur="2.0">[歌声]</text>
            <text start="11.0" dur="3.0">静かに息を吸い込む</text>
            <text start="15.0" dur="3.0">まだ見ぬ明日を探してる</text>
            <text start="19.0" dur="3.0">君の声だけが響いてる</text>
        </transcript>"""
        val noisyParsed = LrcParser.parseXmlCaptionsWithQuality(noisyXml)
        assertEquals(2, noisyParsed.artifactCount)
        assertEquals(4, noisyParsed.lines.size)

        // Inline [歌声], standalone [音楽], fullwidth 【拍手】, and lone ♪ cues are all counted
        assertEquals(3, LrcParser.countCaptionArtifacts(listOf("[音楽]", "一歩踏み出す [歌声]", "♪", "光が差す方へ")))
        assertEquals(2, LrcParser.countCaptionArtifacts(listOf("【拍手】", "［無音］", "普通の歌詞")))

        // 13) YouTube captions / subtitles removed from LyricsSource per accuracy requirement
        assertTrue(
            "YouTube captions must not be registered in LyricsSource",
            LyricsSource.values().none { it.name.contains("CAPTION") || it.sourceName.contains("字幕") }
        )

        // 14) Everything (Nothing-inspired) theme: AppTheme + PlayerTheme, fixed monochrome+red palette (accent disabled), 9-dot icon & bundled fonts
        assertEquals("Everything", AppTheme.label(AppTheme.EVERYTHING))
        assertEquals(true, AppTheme.isEverything(AppTheme.EVERYTHING))
        assertEquals(false, AppTheme.isEverything(AppTheme.MATERIAL))
        assertEquals("Everything", PlayerTheme.label(PlayerTheme.EVERYTHING))
        assertEquals(true, PlayerTheme.isEverythingArt(PlayerTheme.EVERYTHING))
        assertEquals(true, PlayerTheme.isEverythingCtrl(PlayerTheme.EVERYTHING))
        assertEquals("Everything", PlayerTheme.summary(PlayerTheme.EVERYTHING, PlayerTheme.EVERYTHING))
        assertEquals("ジャケット: Everything / コントロール: Lean", PlayerTheme.summary(PlayerTheme.EVERYTHING, PlayerTheme.LEAN))

        val evDark = app.soniva.ui.Scheme.everything(dark = true)
        assertEquals(0xFF000000.toInt(), evDark.surface)
        assertEquals(0xFF0E0E0E.toInt(), evDark.surfaceContainer)
        assertEquals(0xFF171717.toInt(), evDark.surfaceContainerHigh)
        assertEquals(0xFFFFFFFF.toInt(), evDark.primary)
        assertEquals(0xFF000000.toInt(), evDark.onPrimary)
        assertEquals(0xFFFFFFFF.toInt(), evDark.inverseSurface)
        assertEquals(0xFF000000.toInt(), evDark.inverseOnSurface)
        assertEquals(0xFFD71921.toInt(), evDark.error)
        assertEquals(0xFFEDEDED.toInt(), evDark.onSurface)

        val evLight = app.soniva.ui.Scheme.everything(dark = false)
        assertEquals(0xFFF2F2F2.toInt(), evLight.surface)
        assertEquals(0xFFFFFFFF.toInt(), evLight.surfaceContainer)
        assertEquals(0xFFEDEDED.toInt(), evLight.surfaceContainerHigh)
        assertEquals(0xFF000000.toInt(), evLight.primary)
        assertEquals(0xFFFFFFFF.toInt(), evLight.onPrimary)
        assertEquals(0xFF000000.toInt(), evLight.inverseSurface)
        assertEquals(0xFFFFFFFF.toInt(), evLight.inverseOnSurface)
        assertEquals(0xFFD71921.toInt(), evLight.error)
        assertEquals(0xFF1C1C1C.toInt(), evLight.onSurface)

        assertEquals(9, app.soniva.ui.Ic.DOT_GRID.count { it == 'z' || it == 'Z' })

        // 15) Unified wider NothingDotField (60dp), dark/light normal blur + 1px subtle micro-grain ("暗め / ライトは明るめ / 普通にぼかして若干粒子化"), & slide-only non-Material jacket swipes
        assertEquals(60f, app.soniva.ui.NothingDotField.STEP_DP, 0.01f)
        val grain = app.soniva.ui.NothingAtmosphere.generateGrainPixels(64)
        assertEquals(64 * 64, grain.size)
        val lightGrains = grain.count { (it and 0x00FFFFFF) == 0x00FFFFFF && (it ushr 24) > 0 }
        val darkGrains = grain.count { (it and 0x00FFFFFF) == 0x000000 && (it ushr 24) > 0 }
        val maxGrainAlpha = grain.maxOf { it ushr 24 }
        assertTrue("1px micro-grain should contain subtle light glints", lightGrains > 800)
        assertTrue("1px micro-grain should contain subtle dark pits", darkGrains > 800)
        assertTrue("1px micro-grain max alpha must stay subtle (<=15)", maxGrainAlpha <= 15)

        // Pure normal blur + dark/light tone grading: zero baked low-res noise (<0.8/255 neighbor delta)
        val fw = 96; val fh = 96
        val synthCover = IntArray(fw * fh) { idx ->
            val x = idx % fw; val y = idx / fw
            when {
                y < 36 -> 0xFF020203.toInt() // deep black shadow top
                x > 48 -> 0xFFF4F4F8.toInt() // bright white bottom-right
                else -> 0xFFD82836.toInt()   // vivid red bottom-left
            }
        }
        val frostedDark = app.soniva.ui.NothingAtmosphere.frostedGlassPixels(synthCover, fw, fh, dark = true)
        val frostedLight = app.soniva.ui.NothingAtmosphere.frostedGlassPixels(synthCover, fw, fh, dark = false)
        assertEquals(fw * fh, frostedDark.size)
        assertEquals(fw * fh, frostedLight.size)
        fun pxLum(c: Int): Float = 0.299f * ((c ushr 16) and 0xFF) + 0.587f * ((c ushr 8) and 0xFF) + 0.114f * (c and 0xFF)
        var shadowDeltaSum = 0f; var shadowCnt = 0
        for (y in 4..16) for (x in 8 until fw - 9) {
            shadowDeltaSum += kotlin.math.abs(pxLum(frostedDark[y * fw + x]) - pxLum(frostedDark[y * fw + x + 1]))
            shadowCnt++
        }
        val shadowAdjDelta = shadowDeltaSum / shadowCnt
        assertTrue("blurred dark region must have zero baked blotch noise ($shadowAdjDelta)", shadowAdjDelta < 0.8f)

        val shadowCenterLum = pxLum(frostedDark[8 * fw + 48])
        val whiteCenterLum = pxLum(frostedDark[76 * fw + 76])
        assertTrue("Everything dark-mode shadow must stay deep dark ($shadowCenterLum)", shadowCenterLum < 12f)
        assertTrue("Everything dark-mode highlight must stay moody dark ($whiteCenterLum)", whiteCenterLum in 55f..110f)
        assertTrue("Everything dark-mode tonal separation must remain clear (${whiteCenterLum - shadowCenterLum})", whiteCenterLum - shadowCenterLum > 55f)

        val lightShadowLum = pxLum(frostedLight[8 * fw + 48])
        val lightWhiteLum = pxLum(frostedLight[76 * fw + 76])
        assertTrue("Everything light-mode shadow must be bright airy pastel ($lightShadowLum)", lightShadowLum in 170f..215f)
        assertTrue("Everything light-mode highlight must be crisp bright ($lightWhiteLum)", lightWhiteLum in 225f..248f)
        assertTrue("Everything light-mode must be much brighter than dark-mode", lightShadowLum > whiteCenterLum + 70f)

        val matSwipe = app.soniva.screens.JacketSwipeMath.dragPose(dx = -144f, viewWidth = 1080f, isMaterial = true)
        assertTrue(matSwipe.rot < -2.5f)
        assertTrue(matSwipe.alpha < 0.95f)
        assertEquals(0.92f, app.soniva.screens.JacketSwipeMath.downScale(isMaterial = true), 0.001f)
        assertEquals(0.88f, app.soniva.screens.JacketSwipeMath.flingOutScale(isMaterial = true), 0.001f)

        val nonMatSwipe = app.soniva.screens.JacketSwipeMath.dragPose(dx = -144f, viewWidth = 1080f, isMaterial = false)
        assertEquals(0f, nonMatSwipe.rot, 0.0001f)
        assertEquals(1f, nonMatSwipe.alpha, 0.0001f)
        assertTrue(nonMatSwipe.tx < -120f)
        assertEquals(1f, app.soniva.screens.JacketSwipeMath.downScale(isMaterial = false), 0.0001f)
        assertEquals(1f, app.soniva.screens.JacketSwipeMath.flingOutScale(isMaterial = false), 0.0001f)
        assertEquals(1080f, app.soniva.screens.JacketSwipeMath.incomingStartTx(dir = -1, viewWidth = 1080f, isMaterial = false), 0.01f)

        // 16) Real-time adaptive PCM DSEE high-frequency harmonic & transient restoration engine (distortion-free, deficit-adaptive)
        assertEquals("ナチュラル", app.soniva.player.DseeMode.label(app.soniva.player.DseeMode.NATURAL))
        assertEquals("クリア", app.soniva.player.DseeMode.label(app.soniva.player.DseeMode.CLEAR))
        assertEquals("ダイナミック", app.soniva.player.DseeMode.label(app.soniva.player.DseeMode.DYNAMIC))

        val sr = 48000
        val frames = 4800 // 100 ms stereo @ 48 kHz
        val seedFreq = 6500.0 // inside 4.2-8.1 kHz anti-aliased seed band -> octave 2nd harmonic at 13.0 kHz
        val baseStereo = ShortArray(frames * 2) { idx ->
            val f = idx / 2
            val s = kotlin.math.sin(2.0 * Math.PI * seedFreq * f / sr) * 12000.0
            s.toInt().toShort()
        }

        // Disabled passthrough must be bit-identical
        val dsee = app.soniva.player.DseeProcessor(sr)
        val passthrough = baseStereo.copyOf()
        dsee.processInPlace(passthrough, passthrough.size, channels = 2, enabled = false, mode = app.soniva.player.DseeMode.CLEAR)
        assertTrue("DSEE disabled passthrough must remain bit-identical", baseStereo.contentEquals(passthrough))

        fun dftMagAt(stereo: ShortArray, targetHz: Double): Double {
            var re = 0.0; var im = 0.0
            val startF = 2400
            val count = frames - startF
            for (f in startF until frames) {
                val x = stereo[f * 2].toDouble()
                val ang = 2.0 * Math.PI * targetHz * f / sr
                re += x * kotlin.math.cos(ang)
                im -= x * kotlin.math.sin(ang)
            }
            return (2.0 * kotlin.math.hypot(re, im)) / count
        }

        val dryHarm13k = dftMagAt(baseStereo, 13000.0)
        assertTrue("dry 6.5 kHz sine should have near-zero 13 kHz energy ($dryHarm13k)", dryHarm13k < 5.0)

        val natBuf = baseStereo.copyOf()
        dsee.reset()
        dsee.processInPlace(natBuf, natBuf.size, channels = 2, enabled = true, mode = app.soniva.player.DseeMode.NATURAL)
        val natHarm13k = dftMagAt(natBuf, 13000.0)

        val clearBuf = baseStereo.copyOf()
        dsee.reset()
        dsee.processInPlace(clearBuf, clearBuf.size, channels = 2, enabled = true, mode = app.soniva.player.DseeMode.CLEAR)
        val clearHarm13k = dftMagAt(clearBuf, 13000.0)

        val dynBuf = baseStereo.copyOf()
        dsee.reset()
        dsee.processInPlace(dynBuf, dynBuf.size, channels = 2, enabled = true, mode = app.soniva.player.DseeMode.DYNAMIC)
        val dynHarm13k = dftMagAt(dynBuf, 13000.0)

        assertTrue("DSEE Natural must synthesize rich 13 kHz octave harmonics ($natHarm13k)", natHarm13k > 120.0)
        assertTrue("DSEE Clear must synthesize stronger 13 kHz harmonics than Natural ($clearHarm13k vs $natHarm13k)", clearHarm13k > natHarm13k * 1.25)
        assertTrue("DSEE Dynamic must synthesize vivid 13 kHz sparkle above Clear ($dynHarm13k vs $clearHarm13k)", dynHarm13k > clearHarm13k * 1.20)

        // Verify distinct 3-mode tonal personalities: Clear lifts 5.2 kHz clarity & cuts 240 Hz veil; Dynamic adds <82 Hz elastic sub punch
        val voiceProbe = ShortArray(frames * 2) { idx ->
            val f = idx / 2
            val s = kotlin.math.sin(2.0 * Math.PI * 65.0 * f / sr) * 6000.0 +
                kotlin.math.sin(2.0 * Math.PI * 240.0 * f / sr) * 6000.0 +
                kotlin.math.sin(2.0 * Math.PI * 5200.0 * f / sr) * 6000.0
            s.toInt().toShort()
        }
        val probeNat = voiceProbe.copyOf().also { dsee.reset(); dsee.processInPlace(it, it.size, 2, true, app.soniva.player.DseeMode.NATURAL) }
        val probeClr = voiceProbe.copyOf().also { dsee.reset(); dsee.processInPlace(it, it.size, 2, true, app.soniva.player.DseeMode.CLEAR) }
        val probeDyn = voiceProbe.copyOf().also { dsee.reset(); dsee.processInPlace(it, it.size, 2, true, app.soniva.player.DseeMode.DYNAMIC) }
        assertTrue("Clear mode must boost 5.2 kHz vocal/air clarity vs Natural", dftMagAt(probeClr, 5200.0) > dftMagAt(probeNat, 5200.0) * 1.08)
        assertTrue("Clear mode must reduce 240 Hz boxy haze vs Natural", dftMagAt(probeClr, 240.0) < dftMagAt(probeNat, 240.0) * 0.94)
        assertTrue("Dynamic mode must add <82 Hz sub-bass punch vs Clear", dftMagAt(probeDyn, 65.0) > dftMagAt(probeClr, 65.0) * 1.08)

        // Adaptive Spectral Deficit test: when >11.4 kHz highs (e.g. 14.5 kHz hi-hats) are ALREADY abundant,
        // DSEE must automatically back off harmonic amplification instead of blindly multiplying at fixed gain!
        val alreadyBrightStereo = ShortArray(frames * 2) { idx ->
            val f = idx / 2
            val s = kotlin.math.sin(2.0 * Math.PI * seedFreq * f / sr) * 12000.0 +
                kotlin.math.sin(2.0 * Math.PI * 14500.0 * f / sr) * 10500.0
            s.toInt().coerceIn(-32767, 32767).toShort()
        }
        dsee.reset()
        dsee.processInPlace(alreadyBrightStereo, alreadyBrightStereo.size, channels = 2, enabled = true, mode = app.soniva.player.DseeMode.DYNAMIC)
        val brightHarm13k = dftMagAt(alreadyBrightStereo, 13000.0)
        assertTrue(
            "DSEE Dynamic must automatically attenuate harmonic injection when highs already exist ($brightHarm13k vs dull $dynHarm13k)",
            brightHarm13k < dynHarm13k * 0.45
        )

        // Anti-aliasing + 0 dBFS hot-master stress test in DYNAMIC mode: zero digital clipping & suppressed Nyquist foldback
        val hotBuf = ShortArray(frames * 2) { idx ->
            val f = idx / 2
            val v = 0.58 * kotlin.math.sin(2.0 * Math.PI * 75.0 * f / sr) +
                0.24 * kotlin.math.sin(2.0 * Math.PI * 1000.0 * f / sr) +
                0.22 * kotlin.math.sin(2.0 * Math.PI * 9600.0 * f / sr)
            (v * 32767.0).toInt().coerceIn(-32767, 32767).toShort()
        }
        dsee.reset()
        dsee.processInPlace(hotBuf, hotBuf.size, channels = 2, enabled = true, mode = app.soniva.player.DseeMode.DYNAMIC)
        val maxAbsOut = hotBuf.maxOf { kotlin.math.abs(it.toInt()) }
        val hardClippedSamples = hotBuf.count { kotlin.math.abs(it.toInt()) >= 32766 }
        val aliasedFoldback19k2 = dftMagAt(hotBuf, 19200.0) // 48000 - 3 * 9600 = 19200 Hz foldback bin
        assertTrue("linear mastering limiter must keep hot 0 dBFS output unclipped ($maxAbsOut)", maxAbsOut in 18000..32650)
        assertEquals("zero samples may slam digital full-scale rail in Dynamic mode", 0, hardClippedSamples)
        assertTrue("steep 8.1 kHz seed LP must suppress 3rd-harmonic Nyquist aliasing ($aliasedFoldback19k2)", aliasedFoldback19k2 < 45.0)

        // Live mid-song toggle (OFF -> ON mid-buffer on 5ms slices): immediate harmonic synthesis + click-free boundary
        val midToggleBuf = baseStereo.copyOf()
        dsee.reset()
        val halfSamples = frames // first 50ms stereo (2400 frames = 4800 shorts) OFF, second 50ms ON
        dsee.processRange(midToggleBuf, 0, halfSamples, channels = 2, enabled = false, mode = app.soniva.player.DseeMode.CLEAR)
        dsee.processRange(midToggleBuf, halfSamples, halfSamples, channels = 2, enabled = true, mode = app.soniva.player.DseeMode.CLEAR)
        val boundaryStep = kotlin.math.abs(midToggleBuf[halfSamples].toInt() - baseStereo[halfSamples].toInt())
        assertTrue("mid-song toggle sample boundary must be click-free ($boundaryStep)", boundaryStep <= 64)
        val liveHarm13k = dftMagAt(midToggleBuf, 13000.0)
        assertTrue("mid-song live toggle must immediately synthesize 13 kHz harmonics ($liveHarm13k)", liveHarm13k > 45.0)

        // 17) AudioRoute hardware/OS lock gray-out rules (3.5mm wired locks built-in speaker; Bluetooth<->Speaker & Bluetooth<->Wired remain selectable)
        val wiredAndSpk = AudioRoute.classifyAll(
            listOf(Triple(2, 2, "SO-53C"), Triple(5, 4, "SO-53C")),
            phoneModel = "SO-53C",
            canAppSwitch = true,
        )
        assertEquals(2, wiredAndSpk.size)
        assertEquals("有線イヤホン", wiredAndSpk[0].label)
        assertEquals(true, wiredAndSpk[0].selectable)
        assertEquals("本体スピーカー", wiredAndSpk[1].label)
        assertEquals(false, wiredAndSpk[1].selectable)
        assertEquals(AudioRoute.WIRED_SPEAKER_LOCK_REASON, wiredAndSpk[1].lockReason)
        // Even if preferredId was pointing to locked speaker (2), resolveActiveOption never lies — keeps wired earphones (5)
        assertEquals("有線イヤホン", AudioRoute.resolveActiveOption(wiredAndSpk, preferredId = 2, actualRoutedId = 0)?.label)

        val btWiredAndSpk = AudioRoute.classifyAll(
            listOf(Triple(2, 2, "SO-53C"), Triple(5, 3, "SO-53C"), Triple(12, 8, "WH-1000XM5")),
            phoneModel = "SO-53C",
            canAppSwitch = true,
        )
        assertEquals(3, btWiredAndSpk.size)
        assertEquals(true, btWiredAndSpk[0].selectable) // Bluetooth selectable
        assertEquals(true, btWiredAndSpk[1].selectable) // Wired selectable
        assertEquals(false, btWiredAndSpk[2].selectable) // Speaker locked by 3.5mm jack

        val btAndSpk = AudioRoute.classifyAll(
            listOf(Triple(2, 2, "SO-53C"), Triple(12, 8, "WH-1000XM5")),
            phoneModel = "SO-53C",
            canAppSwitch = true,
        )
        assertEquals(2, btAndSpk.size)
        assertEquals(true, btAndSpk[0].selectable)
        assertEquals(true, btAndSpk[1].selectable)
        assertEquals("本体スピーカー", AudioRoute.resolveActiveOption(btAndSpk, preferredId = 2, actualRoutedId = 0)?.label)
        // Actual AudioFlinger hardware routedDeviceId always wins over stale preferredId
        assertEquals("WH-1000XM5", AudioRoute.resolveActiveOption(btAndSpk, preferredId = 2, actualRoutedId = 12)?.label)

        // 18) 10-Band Graphic Equalizer presets, custom band serialization, tonal response & zero-clipping protection
        val eqPresets = app.soniva.player.EqPresets
        assertEquals(10, eqPresets.BAND_COUNT)
        assertTrue("Expected at least 10 curated EQ presets", eqPresets.ALL.size >= 10)
        for (p in eqPresets.ALL) {
            assertEquals(10, p.bands.size)
            assertTrue("Preset ${p.name} bands must be within [-12, +12] dB", p.bands.all { it in -12f..12f })
        }
        val customCurve = floatArrayOf(4.5f, 3f, -1.5f, -2f, 0f, 1.5f, 3.5f, 5f, 6f, 14f) // 14f clamps to +12f
        val serialized = eqPresets.serializeBands(customCurve)
        val parsed = eqPresets.parseBands(serialized)
        assertEquals(4.5f, parsed[0], 0.01f)
        assertEquals(-1.5f, parsed[2], 0.01f)
        assertEquals(12f, parsed[9], 0.01f)
        assertEquals("オフ", eqPresets.statusSummary(false, 2))
        assertEquals("オン • バスブースト", eqPresets.statusSummary(true, 2))
        assertEquals("オン • カスタム", eqPresets.statusSummary(true, eqPresets.CUSTOM))

        val eq = app.soniva.player.EqualizerProcessor(sr)
        val eqProbe = ShortArray(frames * 2) { idx ->
            val f = idx / 2
            val s = kotlin.math.sin(2.0 * Math.PI * 62.0 * f / sr) * 5500.0 +
                kotlin.math.sin(2.0 * Math.PI * 1000.0 * f / sr) * 5500.0 +
                kotlin.math.sin(2.0 * Math.PI * 12000.0 * f / sr) * 5500.0
            s.toInt().toShort()
        }
        val eqOffBuf = eqProbe.copyOf()
        eq.processInPlace(eqOffBuf, eqOffBuf.size, 2, enabled = false, presetId = 2)
        assertTrue("Disabled Equalizer must remain bit-identical", eqProbe.contentEquals(eqOffBuf))

        val eqBassBuf = eqProbe.copyOf().also { eq.reset(); eq.processInPlace(it, it.size, 2, enabled = true, presetId = 2) } // バスブースト
        val eqBrightBuf = eqProbe.copyOf().also { eq.reset(); eq.processInPlace(it, it.size, 2, enabled = true, presetId = 1) } // ブライト
        assertTrue(
            "Bass Boost preset must emphasize 62 Hz relative to 1 kHz",
            dftMagAt(eqBassBuf, 62.0) / dftMagAt(eqBassBuf, 1000.0) > 1.55
        )
        assertTrue(
            "Bright preset must emphasize 12 kHz relative to 62 Hz",
            dftMagAt(eqBrightBuf, 12000.0) / dftMagAt(eqBrightBuf, 62.0) > 1.55
        )

        // Extreme +12 dB all-band custom boost on a hot 0 dBFS track must NEVER clip
        val eqMaxBoostBuf = hotBuf.copyOf()
        eq.reset()
        eq.processInPlace(eqMaxBoostBuf, eqMaxBoostBuf.size, 2, enabled = true, presetId = eqPresets.CUSTOM, customRaw = "12,12,12,12,12,12,12,12,12,12")
        val eqMaxPeak = eqMaxBoostBuf.maxOf { kotlin.math.abs(it.toInt()) }
        val eqHardClipped = eqMaxBoostBuf.count { kotlin.math.abs(it.toInt()) >= 32766 }
        assertTrue("Equalizer +12 dB boost must remain unclipped ($eqMaxPeak)", eqMaxPeak <= 32650)
        assertEquals("Zero clipped samples allowed under +12 dB custom EQ boost", 0, eqHardClipped)

        // 19) Equalizer 1-slider lock vs curve-draw mode, YT vs YTM source tag, and LocalMusic strict title+composer matching
        assertEquals(3, app.soniva.screens.SettingsScreen.GraphicEqView.resolveDragBand(lockedBand = 3, nearestBand = 7, curveMode = false))
        assertEquals(7, app.soniva.screens.SettingsScreen.GraphicEqView.resolveDragBand(lockedBand = 3, nearestBand = 7, curveMode = true))
        assertEquals("0", app.soniva.screens.SettingsScreen.GraphicEqView.formatBandDb(0f))
        assertEquals("0", app.soniva.screens.SettingsScreen.GraphicEqView.formatBandDb(-0.0f))
        assertEquals("+4", app.soniva.screens.SettingsScreen.GraphicEqView.formatBandDb(4f))
        assertEquals("-2", app.soniva.screens.SettingsScreen.GraphicEqView.formatBandDb(-2f))
        assertEquals("+3.5", app.soniva.screens.SettingsScreen.GraphicEqView.formatBandDb(3.5f))
        assertEquals("-11.5", app.soniva.screens.SettingsScreen.GraphicEqView.formatBandDb(-11.5f))
        assertEquals("+12", app.soniva.screens.SettingsScreen.GraphicEqView.formatBandDb(15f))
        assertEquals("0", app.soniva.screens.SettingsScreen.GraphicEqView.formatBandDb(Float.NaN))

        val ytmAtv = Song("vid_atv", "Song A", listOf(app.soniva.model.Ref("Composer A", null)), null, 200, null, isVideo = false)
        val ytOnly = Song("vid_yt", "Upload B", listOf(app.soniva.model.Ref("Uploader B", null)), null, 210, null, isVideo = true)
        val scTrk = Song("sc:991", "SC C", listOf(app.soniva.model.Ref("Producer C", null)), null, 190, null)
        val locTrk = Song("local:ms:42", "Local D", listOf(app.soniva.model.Ref("Composer D", null)), null, 240, null)

        assertEquals("YTM", app.soniva.model.TrackSource.playerChipLabel(ytmAtv))
        assertEquals("YT", app.soniva.model.TrackSource.playerChipLabel(ytOnly))
        assertEquals("SoundCloud", app.soniva.model.TrackSource.playerChipLabel(scTrk))
        assertEquals("ローカル", app.soniva.model.TrackSource.playerChipLabel(locTrk))
        assertEquals("YT", app.soniva.model.TrackSource.listChipLabel(ytOnly, compactMono = true))
        assertEquals("LOCAL", app.soniva.model.TrackSource.listChipLabel(locTrk, compactMono = true))
        assertEquals("ローカル", app.soniva.model.TrackSource.listChipLabel(locTrk, compactMono = false))
        // Even in single-service YTM mode, YT (YouTube-only upload) & Local still display their distinguishing badge
        assertEquals(false, app.soniva.model.TrackSource.shouldShowChip(ytmAtv, showChip = true, serviceMode = ServicePolicy.MODE_SINGLE, singleService = ServicePolicy.SVC_YTM))
        assertEquals(true, app.soniva.model.TrackSource.shouldShowChip(ytOnly, showChip = true, serviceMode = ServicePolicy.MODE_SINGLE, singleService = ServicePolicy.SVC_YTM))
        assertEquals(true, app.soniva.model.TrackSource.shouldShowChip(locTrk, showChip = true, serviceMode = ServicePolicy.MODE_SINGLE, singleService = ServicePolicy.SVC_YTM))
        assertEquals(false, app.soniva.model.TrackSource.shouldShowChip(ytOnly, showChip = false, serviceMode = ServicePolicy.MODE_MIX, singleService = ServicePolicy.SVC_YTM))
        assertEquals("Soniva・YT", DiscordRpc.resolveActivityName(ytOnly, DiscordRpc.ACT_MODE_SONIVA_SRC, ""))
        assertEquals("Soniva・ローカル", DiscordRpc.resolveActivityName(locTrk, DiscordRpc.ACT_MODE_SONIVA_SRC, ""))

        // LocalMusic filename/tag parsing & strict BOTH title + composer/artist match rule
        val pm1 = app.soniva.player.LocalMusic.parseMetadata(null, "<unknown>", "Unknown album", "01 - かめりあ - GHOST.flac")
        assertEquals("GHOST", pm1.title)
        assertEquals("かめりあ", pm1.artist)
        assertEquals("", pm1.album)

        assertEquals(true, app.soniva.player.LocalMusic.isTitleArtistMatch("GHOST (Official Audio)", "かめりあ - Topic", "GHOST", "かめりあ"))
        assertEquals(true, app.soniva.player.LocalMusic.isTitleArtistMatch(" crystallized ", "Camellia, Nanahira", "crystallized", "Camellia"))
        // Must NEVER match when composer/artist differs or is missing
        assertEquals(false, app.soniva.player.LocalMusic.isTitleArtistMatch("GHOST", "星街すいせい", "GHOST", "かめりあ"))
        assertEquals(false, app.soniva.player.LocalMusic.isTitleArtistMatch("GHOST", "かめりあ", "GHOST", ""))
        assertEquals(false, app.soniva.player.LocalMusic.isTitleArtistMatch("GHOST", "<unknown>", "GHOST", "かめりあ"))

        // 20) EQ Custom curve visibility (multi-saved custom IDs <= -100, preset gray-out abolished) & About connected device summary
        assertEquals(false, app.soniva.player.EqPresets.isCustomCurveVisible(0))
        assertEquals(false, app.soniva.player.EqPresets.isCustomCurveVisible(2))
        assertEquals(true, app.soniva.player.EqPresets.isCustomCurveVisible(app.soniva.player.EqPresets.CUSTOM))
        assertEquals(true, app.soniva.player.EqPresets.isCustomCurveVisible(-100))
        assertEquals(true, app.soniva.player.EqPresets.isCustomId(-105))
        assertEquals(false, app.soniva.player.EqPresets.isPresetDimmed(tilePresetId = 2, selectedPresetId = 2))
        assertEquals(false, app.soniva.player.EqPresets.isPresetDimmed(tilePresetId = 0, selectedPresetId = 2))
        assertEquals(false, app.soniva.player.EqPresets.isPresetDimmed(tilePresetId = 2, selectedPresetId = app.soniva.player.EqPresets.CUSTOM))
        assertEquals(false, app.soniva.player.EqPresets.isPresetDimmed(tilePresetId = app.soniva.player.EqPresets.CUSTOM, selectedPresetId = app.soniva.player.EqPresets.CUSTOM))

        assertEquals("本体スピーカー", AudioRoute.formatConnectedSummary(wiredAndSpk.takeLast(1), wiredAndSpk.last()))
        assertEquals("WH-1000XM5", AudioRoute.formatConnectedSummary(btAndSpk, btAndSpk[0]))
        assertEquals("本体スピーカー（接続中: WH-1000XM5）", AudioRoute.formatConnectedSummary(btAndSpk, btAndSpk[1]))
        assertEquals("WH-1000XM5（接続中: 有線イヤホン）", AudioRoute.formatConnectedSummary(btWiredAndSpk, btWiredAndSpk[0]))

        // 21) Speed Dial multi-select toggle buttons (YT(M) / SC / ローカル) & Local Media master visibility policy
        assertEquals(ServicePolicy.SVC_LOCAL, ServicePolicy.effectiveBrowseService(ServicePolicy.MODE_SWITCH, ServicePolicy.SVC_YTM, ServicePolicy.SVC_LOCAL, localPref = true))
        assertEquals(ServicePolicy.SVC_SC, ServicePolicy.effectiveBrowseService(ServicePolicy.MODE_SWITCH, ServicePolicy.SVC_YTM, ServicePolicy.SVC_LOCAL, localPref = false))
        assertEquals(ServicePolicy.SVC_YTM, ServicePolicy.effectiveBrowseService(ServicePolicy.MODE_SINGLE, ServicePolicy.SVC_LOCAL, ServicePolicy.SVC_YTM, localPref = false))
        assertEquals(ServicePolicy.SVC_LOCAL, ServicePolicy.effectiveBrowseService(ServicePolicy.MODE_SWITCH, ServicePolicy.SVC_YTM, 99, localPref = true))
        assertEquals("ローカルのみ", ServicePolicy.modeLabel(ServicePolicy.MODE_SINGLE, ServicePolicy.SVC_LOCAL))

        val sdYtmShelves = listOf(
            app.soniva.model.Shelf(
                "スピードダイヤル",
                (1..24).map { idx ->
                    Song("ytm_$idx", "YTM $idx", listOf(app.soniva.model.Ref("Artist", null)), null, 180, null, isVideo = idx % 2 == 0)
                }
            ),
            app.soniva.model.Shelf(
                "SoundCloud おすすめ",
                listOf(scTrk, app.soniva.model.Playlist("sc_pl:77", "SC Set", "SoundCloud", null))
            )
        )
        val sdHist = listOf(ytmAtv, ytOnly, scTrk)
        val sdLocals = listOf(
            locTrk,
            Song("local:ms:43", "Local E", listOf(app.soniva.model.Ref("Composer E", null)), null, 205, null)
        )

        // YT(M) toggle includes both YTM Art Tracks (isVideo=false) and YT-only video uploads (isVideo=true), excluding SC and Local
        val onlyYtm = app.soniva.screens.SpeedDialData.collect(sdYtmShelves, sdHist, sdLocals, app.soniva.screens.SpeedDialData.MASK_YTM, maxItems = 24)
        assertEquals(24, onlyYtm.size)
        assertTrue(onlyYtm.any { it is Song && !it.isVideo })
        assertTrue(onlyYtm.any { it is Song && it.isVideo })
        assertTrue(onlyYtm.none { it is Song && (it.videoId.startsWith("sc:") || it.videoId.startsWith("local:")) })

        // SC toggle is NOT starved by 24 preceding YTM Speed Dial items
        val onlySc = app.soniva.screens.SpeedDialData.collect(sdYtmShelves, sdHist, sdLocals, app.soniva.screens.SpeedDialData.MASK_SC, maxItems = 24)
        assertEquals(2, onlySc.size)
        assertEquals("sc:991", (onlySc[0] as Song).videoId)
        assertEquals("sc_pl:77", (onlySc[1] as app.soniva.model.Playlist).browseId)

        // Local toggle is NOT starved by 24 preceding YTM Speed Dial items
        val onlyLocal = app.soniva.screens.SpeedDialData.collect(sdYtmShelves, sdHist, sdLocals, app.soniva.screens.SpeedDialData.MASK_LOCAL, maxItems = 24)
        assertEquals(2, onlyLocal.size)
        assertTrue(onlyLocal.all { it is Song && it.videoId.startsWith("local:") })

        // Multi-toggle combination (SC + Local ON, YTM OFF) & all-OFF (mask=0) & availableToggleMasks hiding Local when disabled
        val scAndLocal = app.soniva.screens.SpeedDialData.collect(
            sdYtmShelves,
            sdHist,
            sdLocals,
            app.soniva.screens.SpeedDialData.MASK_SC or app.soniva.screens.SpeedDialData.MASK_LOCAL,
            maxItems = 24,
        )
        assertEquals(4, scAndLocal.size)
        assertEquals(0, app.soniva.screens.SpeedDialData.collect(sdYtmShelves, sdHist, sdLocals, 0, maxItems = 24).size)
        assertEquals(
            listOf(app.soniva.screens.SpeedDialData.MASK_YTM, app.soniva.screens.SpeedDialData.MASK_SC),
            app.soniva.screens.SpeedDialData.availableToggleMasks(ytmEnabled = true, scEnabled = true, localEnabled = false).toList(),
        )
        assertEquals(
            listOf(app.soniva.screens.SpeedDialData.MASK_YTM, app.soniva.screens.SpeedDialData.MASK_SC, app.soniva.screens.SpeedDialData.MASK_LOCAL),
            app.soniva.screens.SpeedDialData.availableToggleMasks(ytmEnabled = true, scEnabled = true, localEnabled = true).toList(),
        )
        val toggledOffYtm = app.soniva.screens.SpeedDialData.toggleBit(app.soniva.screens.SpeedDialData.MASK_ALL, app.soniva.screens.SpeedDialData.MASK_YTM)
        assertEquals(app.soniva.screens.SpeedDialData.MASK_SC or app.soniva.screens.SpeedDialData.MASK_LOCAL, toggledOffYtm)

        // 22) Stationary Dice button jacket-like pause pose during Speed Dial grip & scroll
        assertEquals(false, app.soniva.screens.SpeedDialData.diceShouldPause(gripping = false, scrolling = false))
        assertEquals(true, app.soniva.screens.SpeedDialData.diceShouldPause(gripping = true, scrolling = false))
        assertEquals(true, app.soniva.screens.SpeedDialData.diceShouldPause(gripping = false, scrolling = true))
        assertEquals(1f, app.soniva.screens.SpeedDialData.dicePauseScale(0f), 0.0001f)
        assertEquals(0.915f, app.soniva.screens.SpeedDialData.dicePauseScale(1f), 0.0001f)
        assertEquals(false, app.soniva.screens.SpeedDialData.isMidPageSnap(scrollX = 0, pageW = 900, pageCount = 3))
        assertEquals(true, app.soniva.screens.SpeedDialData.isMidPageSnap(scrollX = 450, pageW = 900, pageCount = 3))
        assertEquals(false, app.soniva.screens.SpeedDialData.isMidPageSnap(scrollX = 900, pageW = 900, pageCount = 3))
        assertEquals(false, app.soniva.screens.SpeedDialData.isMidPageSnap(scrollX = 1800, pageW = 900, pageCount = 3))
        assertEquals(false, app.soniva.screens.SpeedDialData.isMidPageSnap(scrollX = 120, pageW = 900, pageCount = 1))

        // 23) Under-pager Dice touch routing: tappable through slot-8 window at rest, yields to song jackets mid-swipe
        assertEquals(true, app.soniva.screens.SpeedDialData.shouldRouteTouchToDice(x = 650f, y = 650f, diceLeft = 600, diceTop = 600, tilePx = 260, scrollX = 900, pageW = 900, pageCount = 3))
        assertEquals(false, app.soniva.screens.SpeedDialData.shouldRouteTouchToDice(x = 300f, y = 650f, diceLeft = 600, diceTop = 600, tilePx = 260, scrollX = 900, pageW = 900, pageCount = 3))
        assertEquals(false, app.soniva.screens.SpeedDialData.shouldRouteTouchToDice(x = 650f, y = 650f, diceLeft = 600, diceTop = 600, tilePx = 260, scrollX = 450, pageW = 900, pageCount = 3))

        // 24) Wide-BPM & transition-only speed Mix (0.50x..2.00x), multi-saved Custom EQ store, Snack chip icons, and 9 AppIconStyle variants
        val widePlan = app.soniva.net.BpmMath.resolveMixTempoPlan(100f, 159f, app.soniva.model.MixTempo.AUTO_WIDE)
        assertNotNull(widePlan)
        // Nearest harmonic candidate to 100 BPM for 159 BPM is 159 * 0.5 = 79.5 BPM -> beats stay locked across t in [0..1]
        for (tSample in floatArrayOf(0f, 0.25f, 0.5f, 0.75f, 1f)) {
            val (oSpd, iSpd) = app.soniva.net.BpmMath.speedsAtProgress(widePlan!!, tSample)
            assertEquals(100f * oSpd, 79.5f * iSpd, 0.05f)
        }
        assertEquals(1.0f, app.soniva.net.BpmMath.speedsAtProgress(widePlan!!, 1f).second, 0.0001f)

        val directPlan = app.soniva.net.BpmMath.resolveMixTempoPlan(180f, 90f, app.soniva.model.MixTempo.DIRECT_BPM)
        assertNotNull(directPlan)
        assertEquals(0.50f, directPlan!!.outTargetSpeed, 0.001f)
        assertEquals(2.00f, directPlan.inStartSpeed, 0.001f)
        assertEquals(1.0f, app.soniva.net.BpmMath.speedsAtProgress(directPlan, 1f).second, 0.0001f)

        val halfTimePlan = app.soniva.net.BpmMath.resolveMixTempoPlan(
            159f, 128f, app.soniva.model.MixTempo.CUSTOM_SPEED, outCustomSpeed = 0.50f, inCustomSpeed = 0.50f
        )
        assertNotNull(halfTimePlan)
        assertEquals(0.50f, halfTimePlan!!.outTargetSpeed, 0.001f)
        assertEquals(0.50f, halfTimePlan.inStartSpeed, 0.001f)
        assertEquals(0.50f, app.soniva.net.BpmMath.speedsAtProgress(halfTimePlan, 0f).second, 0.001f)
        assertEquals(1.00f, app.soniva.net.BpmMath.speedsAtProgress(halfTimePlan, 1f).second, 0.001f)

        val trSpeed = app.soniva.model.MixTransition(
            tempoMatch = false,
            tempoMode = app.soniva.model.MixTempo.CUSTOM_SPEED,
            outSpeed = 0.50f,
            inSpeed = 0.75f,
        )
        assertEquals(app.soniva.model.MixTempo.CUSTOM_SPEED, trSpeed.effectiveTempoMode())
        assertEquals("0.5x→0.75x", app.soniva.model.MixTempo.shortLabel(trSpeed.effectiveTempoMode(), trSpeed.outSpeed, trSpeed.inSpeed))
        assertEquals("0.5x", app.soniva.model.MixTempo.shortLabel(app.soniva.model.MixTempo.CUSTOM_SPEED, 0.50f, 0.50f))

        // Multi-saved CustomEqStore JSON round-trip & EqualizerProcessor processing with custom ID <= -100
        val e1 = app.soniva.player.CustomEqStore.Entry(
            id = app.soniva.player.CustomEqStore.nextId(emptyList()),
            name = "重低音V字",
            colorIdx = 3,
            bandsRaw = "6.0,4.5,1.5,-1.0,-2.0,-1.5,1.0,3.0,4.5,5.5",
        )
        assertEquals(-100, e1.id)
        val e2 = app.soniva.player.CustomEqStore.Entry(
            id = app.soniva.player.CustomEqStore.nextId(listOf(e1)),
            name = "深夜ボーカル",
            colorIdx = 6,
            bandsRaw = "-2.0,-1.0,0.5,2.5,4.0,3.5,2.0,1.0,0.0,-0.5",
        )
        assertEquals(-101, e2.id)
        val parsedCustoms = app.soniva.player.CustomEqStore.parseJson(app.soniva.player.CustomEqStore.encodeJson(listOf(e1, e2)))
        assertEquals(2, parsedCustoms.size)
        assertEquals("深夜ボーカル", parsedCustoms[1].name)
        assertEquals(6, parsedCustoms[1].colorIdx)
        val eqProc = app.soniva.player.EqualizerProcessor(48000)
        val pcmBuf = ShortArray(2048) { idx -> (kotlin.math.sin(idx * 0.11) * 14000.0).toInt().toShort() }
        eqProc.processInPlace(pcmBuf, pcmBuf.size, 2, enabled = true, presetId = e2.id, customRaw = e2.bandsRaw)
        assertTrue(pcmBuf.any { it.toInt() != 0 })

        // Bottom floating chip contextual icons
        assertEquals(Ic.FAV, app.soniva.ui.Snack.inferIcon("高く評価しました"))
        assertEquals(Ic.FAV_O, app.soniva.ui.Snack.inferIcon("高評価を取り消しました"))
        assertEquals(Ic.WARNING, app.soniva.ui.Snack.inferIcon("削除に失敗しました"))

        // 9 AppIconStyle home launcher colorways
        assertEquals(9, AppIconStyle.ALL.size)
        assertEquals(9, AppIconStyle.ALL.map { it.id }.toSet().size)
        assertEquals(9, AppIconStyle.ALL.map { it.aliasClass }.toSet().size)
        assertEquals(android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_ENABLED, AppIconStyle.desiredAliasState(aliasId = 4, selectedId = 4))
        assertEquals(android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED, AppIconStyle.desiredAliasState(aliasId = 0, selectedId = 4))

        // 25) Slide-only Snack off-screen clearance & osu! [TimingPoints] real-time BPM change parser
        val slideOff = app.soniva.ui.Snack.computeOffscreenSlidePx(bottomMarginPx = 66, chipHeightPx = 126, minHeightPx = 136, extraClearancePx = 40)
        assertTrue("Slide-only chip clears bottom screen edge without fade", slideOff >= 66f + 126f + 40f)

        val sampleOsu = """
            osu file format v14
            [General]
            AudioFilename: audio.mp3
            [TimingPoints]
            1127,638.297872340426,4,1,0,60,1,0
            1766,-100,4,1,0,60,0,0
            24485,336.134453781513,4,1,0,70,1,0
            25000,133.333333333333,4,1,0,70,1,0
            25050,336.134453781513,4,1,0,70,1,0
            36585,300,4,1,0,80,1,1
            55785,300,4,1,0,80,1,0
            95701,270,4,1,0,80,1,1
            [HitObjects]
            256,192,1127,1,0,0:0:0:0:
        """.trimIndent()
        val tp = app.soniva.net.BpmMath.parseOsuTimingPoints(sampleOsu)
        assertEquals(4, tp.size) // 50ms 450 BPM gimmick flash suppressed & duplicate 200 BPM coalesced!
        assertEquals(94.0f, tp[0].bpm, 0.15f)
        assertEquals(178.5f, tp[1].bpm, 0.15f)
        assertEquals(200.0f, tp[2].bpm, 0.15f)
        assertEquals(222.2f, tp[3].bpm, 0.15f)

        val dynRes = app.soniva.net.BpmResult(200f, app.soniva.net.BpmSource.OSU, timeline = tp)
        assertEquals(true, dynRes.hasDynamicTimeline)
        assertEquals(94.0f, dynRes.bpmAt(0L), 0.15f)
        assertEquals(94.0f, dynRes.bpmAt(1_500L), 0.15f)
        assertEquals(178.5f, dynRes.bpmAt(30_000L), 0.15f)
        assertEquals(200.0f, dynRes.bpmAt(60_000L), 0.15f)
        assertEquals(222.2f, dynRes.bpmAt(120_000L), 0.15f)
        assertEquals("94 – 222.2 BPM", dynRes.rangeSummary())

        val encTp = app.soniva.net.BpmMath.encodeTimeline(tp)
        val decTp = app.soniva.net.BpmMath.decodeTimeline(encTp)
        assertEquals(4, decTp.size)
        assertEquals(222.2f, decTp[3].bpm, 0.15f)

        // Constant-BPM osu! chart returns empty timeline (zero dynamic overhead)
        val constOsu = "[TimingPoints]\n1980,352.941176470588,4,1,0,50,1,0\n2332,-133.33,4,2,1,30,0,0\n[HitObjects]\n"
        assertEquals(0, app.soniva.net.BpmMath.parseOsuTimingPoints(constOsu).size)

        // 26) Apple Human Interface Guidelines (Layout) engine & Solid scheme verification
        // All 4 Size-Class combinations driven strictly by available space (Compact/Regular in horizontal & vertical)
        val phonePortrait = app.soniva.ui.HigLayout.resolveTraits(availWidthPx = 390 * 3, availHeightPx = 844 * 3, density = 3f)
        assertEquals(app.soniva.ui.HigLayout.SizeClass.COMPACT, phonePortrait.hClass)
        assertEquals(app.soniva.ui.HigLayout.SizeClass.REGULAR, phonePortrait.vClass)
        assertEquals(16, phonePortrait.marginDp)
        assertEquals(false, phonePortrait.tabBarSideBySide)

        val phoneLandscapeWide = app.soniva.ui.HigLayout.resolveTraits(availWidthPx = 844 * 3, availHeightPx = 390 * 3, density = 3f)
        assertEquals(app.soniva.ui.HigLayout.SizeClass.REGULAR, phoneLandscapeWide.hClass)
        assertEquals(app.soniva.ui.HigLayout.SizeClass.COMPACT, phoneLandscapeWide.vClass)
        assertEquals(20, phoneLandscapeWide.marginDp)
        assertEquals(true, phoneLandscapeWide.tabBarSideBySide)

        val splitCompactBoth = app.soniva.ui.HigLayout.resolveTraits(availWidthPx = 520 * 2, availHeightPx = 360 * 2, density = 2f)
        assertEquals(app.soniva.ui.HigLayout.SizeClass.COMPACT, splitCompactBoth.hClass)
        assertEquals(app.soniva.ui.HigLayout.SizeClass.COMPACT, splitCompactBoth.vClass)
        assertEquals(false, splitCompactBoth.tabBarSideBySide)

        val tabletRegularBoth = app.soniva.ui.HigLayout.resolveTraits(availWidthPx = 1024 * 2, availHeightPx = 768 * 2, density = 2f)
        assertEquals(app.soniva.ui.HigLayout.SizeClass.REGULAR, tabletRegularBoth.hClass)
        assertEquals(app.soniva.ui.HigLayout.SizeClass.REGULAR, tabletRegularBoth.vClass)
        assertEquals(20, tabletRegularBoth.marginDp)
        assertEquals(true, tabletRegularBoth.tabBarSideBySide)

        // Dynamic Type scaling threshold
        assertEquals(false, app.soniva.ui.HigLayout.resolveTraits(1170, 2532, 3f, fontScale = 1.0f).isLargeDynamicType)
        assertEquals(true, app.soniva.ui.HigLayout.resolveTraits(1170, 2532, 3f, fontScale = 1.30f).isLargeDynamicType)

        // Centered Readable & Wide layout guides on large Regular-width displays (0 inset on Compact)
        assertEquals(0, app.soniva.ui.HigLayout.centeredGuideInsetPx(390 * 3, 3f, app.soniva.ui.HigLayout.READABLE_MAX_WIDTH_DP))
        assertEquals(((1024 - 672) * 2) / 2, app.soniva.ui.HigLayout.centeredGuideInsetPx(1024 * 2, 2f, app.soniva.ui.HigLayout.READABLE_MAX_WIDTH_DP))

        // Symmetrical carousel grid spacing, aspect-ratio preservation, and deliberate partial-card peek
        val albumGrid = app.soniva.ui.HigLayout.computeCarouselMetrics(availWidthPx = 390 * 3, density = 3f, isVideoCard = false)
        assertEquals(16 * 3, albumGrid.marginPx)
        assertEquals(12 * 3, albumGrid.gutterPx)
        assertEquals(albumGrid.cardWidthPx, albumGrid.cardHeightPx) // 1:1 square artwork preserved
        val twoCardsRight = albumGrid.marginPx + albumGrid.cardWidthPx * 2 + albumGrid.gutterPx
        val thirdCardRight = twoCardsRight + albumGrid.gutterPx + albumGrid.cardWidthPx
        assertTrue("2 full cards + partial 3rd peek indicates scrollability", twoCardsRight < 390 * 3 && thirdCardRight > 390 * 3)

        val videoGrid = app.soniva.ui.HigLayout.computeCarouselMetrics(availWidthPx = 844 * 3, density = 3f, isVideoCard = true)
        assertEquals(20 * 3, videoGrid.marginPx)
        assertEquals((videoGrid.cardWidthPx * 9f / 16f + 0.5f).toInt(), videoGrid.cardHeightPx) // 16:9 video aspect preserved

        // Verify subordinate hairline separator contrast & preservation of other themes
        assertEquals(0xFFC6C6C8.toInt(), solidLight.outlineVariant)
        assertEquals(0xFF38383A.toInt(), solidDark.outlineVariant)
        assertEquals(0xFF000000.toInt(), evDark.surface)
        assertEquals(0xFFFFFFFF.toInt(), evDark.primary)

        // 27) BPM chip vertical counter reel & pause-style dim-shrink math
        val reelsUp = app.soniva.screens.BpmCounterMath.buildReels(158, 180)
        assertEquals(3, reelsUp.size)
        assertEquals("1", String(reelsUp[0]))      // unchanged hundreds digit stays stationary
        assertEquals("5678", String(reelsUp[1]))   // tens wheel rolls forward 5 -> 6 -> 7 -> 8
        assertEquals("890", String(reelsUp[2]))    // ones wheel rolls forward 8 -> 9 -> 0

        val reelsDown = app.soniva.screens.BpmCounterMath.buildReels(180, 158)
        assertEquals("1", String(reelsDown[0]))
        assertEquals("8765", String(reelsDown[1])) // tens wheel rolls backward 8 -> 7 -> 6 -> 5
        assertEquals("098", String(reelsDown[2]))  // ones wheel rolls backward 0 -> 9 -> 8

        val reelsCarry = app.soniva.screens.BpmCounterMath.buildReels(150, 180)
        assertEquals("1", String(reelsCarry[0]))
        assertEquals("5678", String(reelsCarry[1]))
        assertTrue("Lower '0' wheel spins and lands on '9' -> '0'", reelsCarry[2].size > 2 && reelsCarry[2].first() == '0' && reelsCarry[2].last() == '0')

        val reels2to3 = app.soniva.screens.BpmCounterMath.buildReels(94, 178)
        assertEquals(3, reels2to3.size)
        assertEquals(" 1", String(reels2to3[0]))
        assertEquals('8', reels2to3[2].last())

        assertEquals(1.0f, app.soniva.screens.BpmCounterMath.chipRollScale(0f), 0.0001f)
        assertEquals(0.915f, app.soniva.screens.BpmCounterMath.chipRollScale(1f), 0.0001f)
        assertEquals(0.978f, app.soniva.screens.BpmCounterMath.popupCardRollScale(1f), 0.0001f)

        // Popup 1-decimal string reels ("178.5" -> "222.2" keeps '.' fixed & rolls decimal wheel; "178.5" -> "200" collapses '.5')
        val decReels = app.soniva.screens.BpmCounterMath.buildStringReels("178.5", "222.2", increasing = true)
        assertEquals(5, decReels.size)
        assertEquals(".", String(decReels[3].chars))
        assertEquals('5', decReels[4].chars.first())
        assertEquals('2', decReels[4].chars.last())

        val collapseDec = app.soniva.screens.BpmCounterMath.buildStringReels("178.5", "200", increasing = true)
        assertEquals(5, collapseDec.size)
        assertEquals(". ", String(collapseDec[3].chars))
        assertEquals(3, collapseDec[4].toPrefixLen)

        // Text-only darkening on dark & light surfaces
        val dimmedWhite = app.soniva.screens.BpmCounterMath.dimTextColor(0xFFFFFFFF.toInt(), darkSurface = true, dimP = 1f)
        assertEquals(0xFF, (dimmedWhite ushr 24) and 0xFF)
        assertTrue("White text darkens in luminance on dark surface", ((dimmedWhite ushr 16) and 0xFF) in 110..150)
        val dimmedBlackOnLight = app.soniva.screens.BpmCounterMath.dimTextColor(0xFF000000.toInt(), darkSurface = false, dimP = 1f)
        assertTrue("Black text softens alpha on light Everything surface", ((dimmedBlackOnLight ushr 24) and 0xFF) in 120..155)

        // 28) Unified 64-bit/32-bit float MasterAudioChain (EQ + clean-seed DSEE + linear ReplayGain), Android <= 9 Blur policy & Chip Popup color match
        // 28a) Linear ReplayGain volume normalization (no destructive LoudnessEnhancer DRC)
        val normOff = AudioNorm.computeLinearGain(-5.0, enabled = false, allowLinearBoost = true)
        assertEquals(1.0f, normOff, 0.0001f)
        val normLoud = AudioNorm.computeLinearGain(6.0, enabled = true, allowLinearBoost = true)
        assertEquals(0.5012f, normLoud, 0.005f) // -6.0 dB exact linear attenuation
        val normQuietPcm = AudioNorm.computeLinearGain(-6.0, enabled = true, allowLinearBoost = true)
        assertTrue("Quiet track gets gentle pure-linear makeup capped at +3.5 dB ($normQuietPcm)", normQuietPcm in 1.45f..1.52f)
        val normQuietLegacy = AudioNorm.computeLinearGain(-6.0, enabled = true, allowLinearBoost = false)
        assertEquals(1.0f, normQuietLegacy, 0.0001f) // MediaPlayer legacy fallback never boosts past 1.0f

        // 28b) Unified single-pass float MasterAudioChain: simultaneous EQ + DSEE Dynamic + ReplayGain makeup -> zero digital clipping & zero inter-stage quantization
        val masterChain = app.soniva.player.MasterAudioChain(sr)
        val comboPcmIn = ShortArray(frames * 2) { idx ->
            val f = idx / 2
            val v = 0.52 * kotlin.math.sin(2.0 * Math.PI * 62.0 * f / sr) +
                0.28 * kotlin.math.sin(2.0 * Math.PI * 1000.0 * f / sr) +
                0.22 * kotlin.math.sin(2.0 * Math.PI * 6500.0 * f / sr)
            (v * 32767.0).toInt().coerceIn(-32767, 32767).toShort()
        }
        // Passthrough when all off & gain = 1.0 must remain bit-exact after the 64-frame (128-sample stereo) phase-locked lookahead ring
        val passOutFloat = FloatArray(comboPcmIn.size)
        masterChain.processToFloat(
            inPcm = comboPcmIn,
            offset = 0,
            sampleCount = comboPcmIn.size,
            outFloat = passOutFloat,
            channels = 2,
            eqEnabled = false,
            eqPresetId = 0,
            eqCustomRaw = "",
            dseeEnabled = false,
            dseeMode = app.soniva.player.DseeMode.DYNAMIC,
            gainL = 1.0f,
            gainR = 1.0f,
        )
        val lookOffset = 64 * 2
        for (idx in lookOffset until comboPcmIn.size) {
            assertEquals(comboPcmIn[idx - lookOffset] / 32768f, passOutFloat[idx], 1e-7f)
        }

        // Stress test: +10 dB custom EQ boost + DSEE DYNAMIC + +3.5 dB ReplayGain makeup on a hot multi-tone signal
        val comboActiveFloat = FloatArray(comboPcmIn.size)
        masterChain.reset()
        masterChain.processToFloat(
            inPcm = comboPcmIn,
            offset = 0,
            sampleCount = comboPcmIn.size,
            outFloat = comboActiveFloat,
            channels = 2,
            eqEnabled = true,
            eqPresetId = eqPresets.CUSTOM,
            eqCustomRaw = "10,8,3,0,1,2,5,7,9,10",
            dseeEnabled = true,
            dseeMode = app.soniva.player.DseeMode.DYNAMIC,
            gainL = normQuietPcm,
            gainR = normQuietPcm,
        )
        val maxComboFloat = comboActiveFloat.maxOf { kotlin.math.abs(it) }
        val overRailSamples = comboActiveFloat.count { !it.isFinite() || kotlin.math.abs(it) > 0.998f }
        assertEquals("Unified MasterAudioChain must produce zero clipped float samples under EQ + DSEE + Normalization", 0, overRailSamples)
        assertTrue("MasterAudioChain lookahead limiter must hold healthy headroom ($maxComboFloat)", maxComboFloat in 0.45f..0.998f)

        // Verify 16-bit TPDF fallback path also never clips under combined EQ (Bass Boost) + DSEE (Clear) + ReplayGain
        val comboShort = hotBuf.copyOf()
        masterChain.reset()
        masterChain.processInPlace16(
            pcm = comboShort,
            sampleCount = comboShort.size,
            channels = 2,
            eqEnabled = true,
            eqPresetId = 2,
            eqCustomRaw = "",
            dseeEnabled = true,
            dseeMode = app.soniva.player.DseeMode.CLEAR,
            gainL = 1.35f,
            gainR = 1.35f,
        )
        assertEquals(0, comboShort.count { kotlin.math.abs(it.toInt()) >= 32766 })

        // 28c) Material Blur default OFF on Android 9 (SDK 28) and below (incl. Xperia Z5C SDK 24), ON on Android 10+ (SDK 29+)
        assertEquals(false, Prefs.defaultBlurForSdk(19))
        assertEquals(false, Prefs.defaultBlurForSdk(24)) // Xperia Z5 Compact (Android 7.0)
        assertEquals(false, Prefs.defaultBlurForSdk(28)) // Android 9 Pie
        assertEquals(true, Prefs.defaultBlurForSdk(29))  // Android 10 Q
        assertEquals(true, Prefs.defaultBlurForSdk(35))
        assertEquals(true, app.soniva.ui.Blur.shouldRenderOpaqueMaterial(materialAppWeight = 1f, blurEnabled = false, blurMix = 0f))
        assertEquals(false, app.soniva.ui.Blur.shouldRenderOpaqueMaterial(materialAppWeight = 1f, blurEnabled = true, blurMix = 1f))
        assertEquals(false, app.soniva.ui.Blur.shouldRenderOpaqueMaterial(materialAppWeight = 0f, blurEnabled = false, blurMix = 0f)) // Solid / Everything untouched

        // 28d) Chip Popup background color: opaque chips stay opaque; semi-transparent chips stay genuinely semi-transparent (v1.3.45)
        val opaqueEvChip = 0xFF0E0E0E.toInt()
        assertEquals(false, app.soniva.screens.ChipPopupColorMath.isTranslucentChip(opaqueEvChip))
        assertEquals(opaqueEvChip, app.soniva.screens.ChipPopupColorMath.resolvePopupBgColor(opaqueEvChip, 0xFF1A1822.toInt()))
        val opaqueMatNoBlurChip = 0xFF2D2938.toInt()
        assertEquals(false, app.soniva.screens.ChipPopupColorMath.isTranslucentChip(opaqueMatNoBlurChip))
        assertEquals(opaqueMatNoBlurChip, app.soniva.screens.ChipPopupColorMath.resolvePopupBgColor(opaqueMatNoBlurChip, 0xFF1A1822.toInt()))

        val translucentChip = app.soniva.ui.ColorMath.withAlpha(0xFFE6E1E5.toInt(), 0.11f)
        val underSurf = 0xFF1B1922.toInt()
        assertEquals(true, app.soniva.screens.ChipPopupColorMath.isTranslucentChip(translucentChip))
        val resolvedPopup = app.soniva.screens.ChipPopupColorMath.resolvePopupBgColor(translucentChip, underSurf, darkSurface = true)
        val popupAlpha = (resolvedPopup ushr 24) and 0xFF
        assertTrue("Semi-transparent chip popup must stay genuinely semi-transparent (alpha=$popupAlpha < 250)", popupAlpha in 135..215)
        // Premultiplied composite over underSurf must match the exact on-screen RGB of the chip
        val chipAlphaFrac = ((translucentChip ushr 24) and 0xFF) / 255f
        val expectedChipRgb = app.soniva.ui.ColorMath.blend(underSurf, 0xFFE6E1E5.toInt(), chipAlphaFrac)
        val compositedPopupRgb = app.soniva.ui.ColorMath.blend(underSurf, resolvedPopup or (0xFF shl 24), popupAlpha / 255f)
        assertTrue(kotlin.math.abs(((expectedChipRgb ushr 16) and 0xFF) - ((compositedPopupRgb ushr 16) and 0xFF)) <= 2)
        assertTrue(kotlin.math.abs(((expectedChipRgb ushr 8) and 0xFF) - ((compositedPopupRgb ushr 8) and 0xFF)) <= 2)
        assertTrue(kotlin.math.abs((expectedChipRgb and 0xFF) - (compositedPopupRgb and 0xFF)) <= 2)
        // Mid-morph (t=0.5) premultiplied interpolation keeps alpha smoothly monotonically rising without dipping
        val midMorphCol = app.soniva.screens.ChipPopupColorMath.interpolateMorphBgColor(translucentChip, resolvedPopup, 0.5f)
        val midAlpha = (midMorphCol ushr 24) and 0xFF
        assertTrue("Mid-morph alpha must sit strictly between chip alpha and popup alpha ($midAlpha)", midAlpha in (((translucentChip ushr 24) and 0xFF) + 1) until popupAlpha)

        // 29) v1.3.45 Predictive BPM shortening + continuous odometer, Landscape->Portrait viewport coherence & Portrait bottom-half controls
        // 29a) Predictive consecutive BPM window shortening & lookahead
        val rampPts = listOf(
            app.soniva.net.BpmTimingPoint(0L, 150f),
            app.soniva.net.BpmTimingPoint(240L, 160f),
            app.soniva.net.BpmTimingPoint(420L, 172f),
            app.soniva.net.BpmTimingPoint(540L, 185f),
        )
        assertEquals(190L, app.soniva.net.BpmMath.msUntilNextBpmChange(150f, rampPts, 50L))
        assertEquals(180L, app.soniva.net.BpmMath.msUntilNextBpmChange(150f, rampPts, 240L))
        assertEquals(120L, app.soniva.net.BpmMath.msUntilNextBpmChange(150f, rampPts, 420L))
        assertEquals(null, app.soniva.net.BpmMath.msUntilNextBpmChange(150f, rampPts, 540L))

        val winIsolated = app.soniva.screens.BpmCounterMath.predictiveWindowMs(nextTimelineDeltaMs = null, measuredGapMs = 1800L)
        val winMed = app.soniva.screens.BpmCounterMath.predictiveWindowMs(nextTimelineDeltaMs = 240L, measuredGapMs = 1800L)
        val winFast = app.soniva.screens.BpmCounterMath.predictiveWindowMs(nextTimelineDeltaMs = 120L, measuredGapMs = 140L)
        assertTrue("Consecutive BPM changes must shorten settle window ($winIsolated -> $winMed -> $winFast)", winIsolated > winMed && winMed > winFast)
        val specIsolated = app.soniva.screens.BpmCounterMath.predictiveRollSpec(winIsolated)
        val specMed = app.soniva.screens.BpmCounterMath.predictiveRollSpec(winMed)
        val specFast = app.soniva.screens.BpmCounterMath.predictiveRollSpec(winFast)
        assertTrue("Shorter windows must use stiffer critically-damped springs", specFast.stiffness > specMed.stiffness && specMed.stiffness > specIsolated.stiffness)

        // Velocity-continuous odometer column continuity across stationary, tens carry, 2->3 digit carry, and 1-decimal tenths
        val colsRest = app.soniva.screens.BpmCounterMath.sampleOdometerColumns(158.0f, showTenths = false)
        assertEquals(3, colsRest.size)
        assertEquals('1', colsRest[0].primary); assertEquals(0f, colsRest[0].frac, 0.0001f)
        assertEquals('5', colsRest[1].primary); assertEquals(0f, colsRest[1].frac, 0.0001f)
        assertEquals('8', colsRest[2].primary); assertEquals(0f, colsRest[2].frac, 0.0001f)

        val colsCarry = app.soniva.screens.BpmCounterMath.sampleOdometerColumns(159.6f, showTenths = false)
        assertEquals('5', colsCarry[1].primary); assertEquals('6', colsCarry[1].next); assertEquals(0.6f, colsCarry[1].frac, 0.001f)
        assertEquals('9', colsCarry[2].primary); assertEquals('0', colsCarry[2].next); assertEquals(0.6f, colsCarry[2].frac, 0.001f)

        val cols2to3 = app.soniva.screens.BpmCounterMath.sampleOdometerColumns(99.5f, showTenths = false)
        assertEquals(3, cols2to3.size)
        assertEquals(' ', cols2to3[0].primary); assertEquals('1', cols2to3[0].next); assertEquals(0.5f, cols2to3[0].widthWeight, 0.001f)

        val colsTenths = app.soniva.screens.BpmCounterMath.sampleOdometerColumns(179.95f, showTenths = true)
        assertEquals(5, colsTenths.size) // '1', '7'->'8', '9'->'0', '.', '9'->'0'
        assertEquals('.', colsTenths[3].primary)
        assertEquals(0.5f, colsTenths[1].frac, 0.01f)
        assertEquals(0.5f, colsTenths[2].frac, 0.01f)
        assertEquals(0.5f, colsTenths[4].frac, 0.01f)

        // 29b) Landscape -> Portrait coherent viewport: rejects stale pre-layout Landscape rootView bounds (1280x720) during Portrait rotation
        val (cohW, cohH) = app.soniva.ui.HigLayout.coherentViewportPx(
            viewWidthPx = 1280,
            viewHeightPx = 720,
            dmWidthPx = 720,
            dmHeightPx = 1280,
            isLandscapeConfig = false,
        )
        assertEquals(720, cohW)
        assertEquals(1280, cohH)
        val portTraitsAfterRot = app.soniva.ui.HigLayout.resolveTraits(cohW, cohH - 48 - 96, density = 2.0f)
        assertEquals(false, portTraitsAfterRot.isRegularWidth)
        assertEquals(false, portTraitsAfterRot.tabBarSideBySide)
        assertEquals(true, portTraitsAfterRot.isRegularHeight)

        // Also swaps if displayMetrics itself hasn't flipped yet on legacy ROMs
        val (swappedW, swappedH) = app.soniva.ui.HigLayout.coherentViewportPx(
            viewWidthPx = 1280,
            viewHeightPx = 720,
            dmWidthPx = 1280,
            dmHeightPx = 720,
            isLandscapeConfig = false,
        )
        assertEquals(720, swappedW)
        assertEquals(1280, swappedH)

        // 29c) Portrait Now Playing controls strictly inside bottom half (titleTop >= screenH / 2) on Xperia Z5 Compact & ultra-short screens
        for (waveOn in listOf(false, true)) {
            val z5c = app.soniva.screens.PortraitControlsLayoutMath.compute(
                screenH = 1280,
                insetBottom = 96, // 48dp 3-button nav bar on Xperia Z5 Compact (720x1280 @ 2.0x)
                density = 2.0f,
                ctrlScale = 1.0f,
                compact = false,
                waveformEnabled = waveOn,
            )
            assertTrue("Xperia Z5C titleTop (${z5c.titleTop}) must be >= screenH/2 (640) [wave=$waveOn]", z5c.titleTop >= 640)
            assertTrue(z5c.chipTop > z5c.titleTop)
            assertTrue(z5c.seekTop > z5c.chipTop)
            assertTrue(z5c.timeTop >= z5c.seekTop + z5c.seekH)
            assertTrue(z5c.ctrlTop > z5c.timeTop)
            assertTrue("Xperia Z5C controls + tab space must fit above nav bar", z5c.ctrlTop + z5c.playSize + z5c.tabSpaceH <= 1280 - 96)
        }
        val tiny4Inch = app.soniva.screens.PortraitControlsLayoutMath.compute(
            screenH = 800,
            insetBottom = 72,
            density = 1.5f,
            ctrlScale = 0.90f,
            compact = true,
            waveformEnabled = true,
        )
        assertTrue("4-inch 800px screen titleTop (${tiny4Inch.titleTop}) must stay >= 400", tiny4Inch.titleTop >= 400)

        val tallModern = app.soniva.screens.PortraitControlsLayoutMath.compute(
            screenH = 2400,
            insetBottom = 44,
            density = 2.75f,
            ctrlScale = 1.08f,
            compact = false,
            waveformEnabled = true,
        )
        assertTrue(tallModern.titleTop >= 1200)
        assertEquals(1.0f, tallModern.fontScale, 0.001f)
    }

    @Test
    fun `30 landscape controls bound, mini player snug title, and fixed orientation speed dial metrics`() {
        // 30a) Landscape Now Playing controls strictly inside right half (State 1 closed) & bottom-left quadrant (State 2 open tab)
        for (waveOn in listOf(false, true)) {
            val z5cLand = app.soniva.screens.LandscapeControlsLayoutMath.compute(
                screenW = 1280,
                screenH = 720,
                insetLeft = 0,
                insetTop = 48,
                insetRight = 96, // 48dp right nav bar on Xperia Z5 Compact in landscape
                insetBottom = 0,
                density = 2.0f,
                ctrlScale = 1.0f,
                waveformEnabled = waveOn,
            )
            assertTrue("Landscape closed controls rightL (${z5cLand.rightL}) must be >= screenW/2 (640)", z5cLand.rightL >= 640)
            assertTrue("Landscape artwork leftR (${z5cLand.leftR}) must stay <= screenW/2 (640)", z5cLand.leftR <= 640)
            assertTrue("Landscape controls must start below top bar", z5cLand.titleTop >= z5cLand.contentTop)
            assertTrue(
                "Landscape controls + tab strip must fit above botBound",
                z5cLand.ctrlTop + z5cLand.playSize + z5cLand.tabBarH <= z5cLand.botBound,
            )
            assertTrue("Landscape open-tab compact controls loColR (${z5cLand.loColR}) <= 640", z5cLand.loColR <= 640)
            assertTrue("Landscape open-tab compact controls loTitleTop (${z5cLand.loTitleTop}) >= 360", z5cLand.loTitleTop >= 360)
            assertTrue("Landscape open-tab compact controls fit above botBound", z5cLand.loCtrlTop + z5cLand.loPlaySize <= z5cLand.botBound)
        }

        val tinyLand = app.soniva.screens.LandscapeControlsLayoutMath.compute(
            screenW = 640,
            screenH = 360,
            insetLeft = 0,
            insetTop = 36,
            insetRight = 64,
            insetBottom = 0,
            density = 1.5f,
            ctrlScale = 1.0f,
            waveformEnabled = true,
        )
        assertTrue(tinyLand.rightL >= 320)
        assertTrue(tinyLand.leftR <= 320)
        assertTrue(tinyLand.titleTop >= tinyLand.contentTop)
        assertTrue(tinyLand.ctrlTop + tinyLand.playSize + tinyLand.tabBarH <= tinyLand.botBound)
        assertTrue(tinyLand.loColR <= 320)
        assertTrue(tinyLand.loTitleTop >= 180)
        assertTrue(tinyLand.loCtrlTop + tinyLand.loPlaySize <= tinyLand.botBound)

        // 30b) MiniPlayer title snugly hugs the mini jacket (6dp gap) in BOTH Portrait and Landscape without center-jumping
        val miniShellL = 24f
        val artPadPx = 16f // 8dp @ 2.0x
        val miniArtPx = 88f // 44dp @ 2.0x
        val gapPx = 12f // 6dp @ 2.0x
        val mTitleL = app.soniva.screens.MiniPlayerTitleMath.miniTitleLeft(miniShellL, artPadPx, miniArtPx, gapPx, swipeTx = 0f)
        assertEquals(140f, mTitleL, 0.01f)
        val artRightAtMini = miniShellL + artPadPx + miniArtPx // 128f

        // Portrait collapsed (expandP=0, landP=0)
        val portMiniL = app.soniva.screens.MiniPlayerTitleMath.resolveTitleLeft(
            miniTitleL = mTitleL,
            fullTitleL = 40f,
            artRightEdge = artRightAtMini,
            clearGapPx = gapPx,
            expandP = 0f,
            landP = 0f,
        )
        assertEquals(140f, portMiniL, 0.01f)

        // Landscape collapsed (expandP=0, landP=1): fullTitleL is 650f (right half), must NOT pull mini title away from jacket!
        val landMiniL = app.soniva.screens.MiniPlayerTitleMath.resolveTitleLeft(
            miniTitleL = mTitleL,
            fullTitleL = 650f,
            artRightEdge = artRightAtMini,
            clearGapPx = gapPx,
            expandP = 0f,
            landP = 1f,
        )
        assertEquals(140f, landMiniL, 0.01f)

        // Landscape expanded (expandP=1, landP=1): lands cleanly at right-half fullTitleL
        val landFullL = app.soniva.screens.MiniPlayerTitleMath.resolveTitleLeft(
            miniTitleL = mTitleL,
            fullTitleL = 650f,
            artRightEdge = 580f,
            clearGapPx = gapPx,
            expandP = 1f,
            landP = 1f,
        )
        assertEquals(650f, landFullL, 0.01f)

        // 30c) SpeedDial fixed-orientation metrics stay 100% identical whether computed during Portrait (720x1280) or Landscape (1280x720)
        val fromPort = app.soniva.screens.SpeedDialData.computeFixedMetrics(
            dmWidthPx = 720,
            dmHeightPx = 1280,
            density = 2.0f,
            padPx = 32,
            gapPx = 8,
            landscapeTilePx = 184,
            solidCenteredGuideMaxDp = 0,
        )
        val fromLand = app.soniva.screens.SpeedDialData.computeFixedMetrics(
            dmWidthPx = 1280,
            dmHeightPx = 720,
            density = 2.0f,
            padPx = 32,
            gapPx = 8,
            landscapeTilePx = 184,
            solidCenteredGuideMaxDp = 0,
        )
        assertEquals(fromPort, fromLand)
        assertTrue("Portrait SpeedDial pageW (${fromPort.portraitPageW}) must fit inside 720px portrait screen", fromPort.portraitPageW <= 720)
        assertEquals(184, fromPort.landscapeTilePx)

        // 30d) TabBarStyle Default vs Floating policy
        assertEquals(false, TabBarStyle.isFloating(TabBarStyle.DEFAULT))
        assertEquals(true, TabBarStyle.isFloating(TabBarStyle.FLOATING))
        assertEquals("デフォルト", TabBarStyle.label(TabBarStyle.DEFAULT))
        assertEquals("フローティング", TabBarStyle.label(TabBarStyle.FLOATING))

        // 31) Dynamic Lyrics: inline <mm:ss.xx> word parsing, syllable coalescing, Japanese bunsetsu fallback, and 60fps emphasis curve
        val richLrc = "[00:10.00]<00:10.00>It's <00:10.40>only <00:10.85>you <00:11.50>that\n[00:13.00]今日が来てしまう前に"
        val parsedRich = app.soniva.net.LrcParser.parse(richLrc)
        assertEquals(2, parsedRich.size)
        assertEquals("It's only you that", parsedRich[0].text)
        assertEquals(4, parsedRich[0].words.size)
        assertEquals("you ", parsedRich[0].words[2].text)
        assertEquals(10_850L, parsedRich[0].words[2].startMs)
        assertEquals(11_500L, parsedRich[0].words[2].endMs)

        val coalesced = app.soniva.net.LrcParser.coalesceSyllables(
            listOf(
                Triple("occ", 1000L, 1180L),
                Triple("u", 1180L, 1300L),
                Triple("pied ", 1300L, 1650L),
                Triple("my ", 1650L, 1900L),
                Triple("heart", 1900L, 2400L),
            )
        )
        assertEquals(listOf("occupied ", "my ", "heart"), coalesced.map { it.text })
        assertEquals(1000L, coalesced[0].startMs)
        assertEquals(1650L, coalesced[0].endMs)

        // Leading-space syllabus tokens (common in Apple Music / KPOE Korean & English word arrays) preserve inter-word spaces
        val leadSpaced = app.soniva.net.LrcParser.coalesceSyllables(
            listOf(
                Triple("책", 2000L, 2250L),
                Triple(" 속에서나", 2250L, 2700L),
                Triple(" 드라마", 2700L, 3150L),
                Triple(" 속에서", 3150L, 3600L),
            )
        )
        assertEquals(listOf("책 ", "속에서나 ", "드라마 ", "속에서"), leadSpaced.map { it.text })

        val jpWords = app.soniva.net.LrcParser.resolveWords(parsedRich[1])
        assertTrue("Japanese line splits into natural singing phrases", jpWords.size in 3..6)
        assertEquals("今日が来てしまう前に", jpWords.joinToString("") { it.text })
        assertEquals(13_000L, jpWords.first().startMs)
        assertTrue(jpWords.last().endMs > jpWords.first().startMs)

        val empBefore = app.soniva.net.LrcParser.evaluateWordEmphasis(10_700L, 10_850L, 11_500L)
        assertEquals(0f, empBefore.sung, 0.001f)
        assertEquals(0f, empBefore.pop, 0.001f)
        val empMid = app.soniva.net.LrcParser.evaluateWordEmphasis(11_200L, 10_850L, 11_500L)
        assertEquals(1f, empMid.sung, 0.01f)
        assertEquals(1f, empMid.pop, 0.01f)
        val empTail = app.soniva.net.LrcParser.evaluateWordEmphasis(11_580L, 10_850L, 11_500L)
        assertEquals(1f, empTail.sung, 0.001f)
        assertTrue("Pop decays smoothly during overlap tail", empTail.pop in 0.1f..0.9f)
        val empAfter = app.soniva.net.LrcParser.evaluateWordEmphasis(11_800L, 10_850L, 11_500L)
        assertEquals(1f, empAfter.sung, 0.001f)
        assertEquals(0f, empAfter.pop, 0.001f)

        // 32) Floating Tab Bar active chip equal top/bottom/left/right dock whitespace geometry
        val fg = app.soniva.ui.NavBar.computeFloatingGeometry(
            barWidth = 720f,
            barHeight = 108f,
            itemCount = 3,
            dockMxPx = 32f,
            dockMyPx = 4f,
            maxPillHPx = 76f,
            minVertGapTotalPx = 20f,
            minPillHPx = 56f,
            minInsetPx = 8f,
        )
        val topGap = fg.pillTop - fg.dockTop
        val bottomGap = fg.dockBottom - fg.pillBottom
        val leftGap = fg.slotLeft(0) - fg.dockLeft
        val rightGap = fg.dockRight - fg.slotRight(2)
        assertEquals(12f, topGap, 0.001f)
        assertEquals(topGap, bottomGap, 0.001f)
        assertEquals(topGap, leftGap, 0.001f)
        assertEquals(topGap, rightGap, 0.001f)

        // Material Blur OFF preserves top (fadeEdge=1) & bottom (fadeEdge=2) edge gradients while keeping non-gradient surfaces (fadeEdge=0) opaque
        assertEquals(true, app.soniva.ui.Blur.shouldRenderOpaqueMaterial(1f, blurEnabled = false, blurMix = 0f, fadeEdge = 0))
        assertEquals(false, app.soniva.ui.Blur.shouldRenderOpaqueMaterial(1f, blurEnabled = false, blurMix = 0f, fadeEdge = 1))
        assertEquals(false, app.soniva.ui.Blur.shouldRenderOpaqueMaterial(1f, blurEnabled = false, blurMix = 0f, fadeEdge = 2))
    }

    @Test
    fun externalBrowserActivationUrlAndIsoQrCodeRoundTrip() {
        // 1) Activation URL upgrades http->https and appends URL-encoded user_code
        assertEquals(
            "https://www.google.com/device?user_code=ABCD-EFGH",
            app.soniva.net.TvAuth.buildActivationUrl("http://www.google.com/device", "ABCD-EFGH"),
        )
        assertEquals(
            "https://www.google.com/device?hl=ja&user_code=XYZW-1234",
            app.soniva.net.TvAuth.buildActivationUrl("https://www.google.com/device?hl=ja", " XYZW-1234 "),
        )

        // 2) ISO/IEC 18004 Level-L Mask-0 BCH format info matches standard vector 0x77C4
        assertEquals(0x77C4, app.soniva.ui.QrCode.formatBitsForLevelL(0))

        // 3) Full QR matrix round-trip decode for activation URL (49 bytes -> Version 3: 29x29, and 66 bytes -> Version 4: 33x33)
        fun decodeQrPayload(grid: Array<BooleanArray>): String {
            val n = grid.size
            // Verify 3 corner 7x7 finders + dark module
            assertTrue(grid[0][0] && grid[3][3] && grid[6][6] && !grid[1][1] && !grid[7][7])
            assertTrue(grid[0][n - 1] && grid[3][n - 4] && !grid[7][n - 8])
            assertTrue(grid[n - 1][0] && grid[n - 4][3] && !grid[n - 8][7])
            assertTrue("Dark module must be set", grid[n - 8][8])

            // Read 15-bit format info from Copy 1 (top-left) and Copy 2 (top-right + bottom-left)
            fun b2i(v: Boolean) = if (v) 1 else 0
            var fmt1 = 0
            for (i in 0..5) fmt1 = fmt1 or (b2i(grid[i][8]) shl i)
            fmt1 = fmt1 or (b2i(grid[7][8]) shl 6)
            fmt1 = fmt1 or (b2i(grid[8][8]) shl 7)
            fmt1 = fmt1 or (b2i(grid[8][7]) shl 8)
            for (i in 9..14) fmt1 = fmt1 or (b2i(grid[8][14 - i]) shl i)

            var fmt2 = 0
            for (i in 0..7) fmt2 = fmt2 or (b2i(grid[8][n - 1 - i]) shl i)
            for (i in 8..14) fmt2 = fmt2 or (b2i(grid[n - 15 + i][8]) shl i)
            assertEquals("Both 15-bit format copies must match", fmt1, fmt2)

            val unmaskedFmt = fmt1 xor 0x5412
            val ecBits = (unmaskedFmt ushr 13) and 0b11
            val mask = (unmaskedFmt ushr 10) and 0b111
            assertEquals(0b01, ecBits) // Level L
            assertEquals(fmt1, app.soniva.ui.QrCode.formatBitsForLevelL(mask))

            // Rebuild function-module mask to read zigzag data bits
            val isFunc = Array(n) { BooleanArray(n) }
            fun markRect(x0: Int, y0: Int, w: Int, h: Int) {
                for (yy in y0 until y0 + h) for (xx in x0 until x0 + w) if (xx in 0 until n && yy in 0 until n) isFunc[yy][xx] = true
            }
            markRect(0, 0, 9, 9) // top-left finder + separator + format
            markRect(n - 8, 0, 8, 9) // top-right finder + separator + format
            markRect(0, n - 8, 9, 8) // bottom-left finder + separator + format + dark module
            for (i in 0 until n) { isFunc[6][i] = true; isFunc[i][6] = true }
            if (n >= 25) markRect(n - 9, n - 9, 5, 5) // alignment pattern

            val bits = ArrayList<Int>()
            var right = n - 1
            while (right >= 1) {
                if (right == 6) right = 5
                val upward = ((right + 1) and 2) == 0
                for (vert in 0 until n) {
                    val y = if (upward) n - 1 - vert else vert
                    for (j in 0..1) {
                        val x = right - j
                        if (!isFunc[y][x]) {
                            val bit = grid[y][x] xor app.soniva.ui.QrCode.maskBit(mask, x, y)
                            bits.add(if (bit) 1 else 0)
                        }
                    }
                }
                right -= 2
            }
            fun readBits(offset: Int, len: Int): Int {
                var v = 0
                for (i in 0 until len) v = (v shl 1) or bits[offset + i]
                return v
            }
            assertEquals(0b0100, readBits(0, 4)) // Byte mode
            val byteLen = readBits(4, 8)
            val out = ByteArray(byteLen) { idx -> readBits(12 + idx * 8, 8).toByte() }
            return String(out, Charsets.UTF_8)
        }

        val payloadV3 = "https://www.google.com/device?user_code=ABCD-EFGH"
        val gridV3 = app.soniva.ui.QrCode.encode(payloadV3)
        assertEquals(29, gridV3.size)
        assertEquals(payloadV3, decodeQrPayload(gridV3))

        val payloadV4 = "https://www.google.com/device?hl=ja&gl=JP&user_code=ABCD-EFGH-1234"
        val gridV4 = app.soniva.ui.QrCode.encode(payloadV4)
        assertEquals(33, gridV4.size)
        assertEquals(payloadV4, decodeQrPayload(gridV4))

        // 4) Graphite app-wide theme: positioned between Solid and Everything in picker, backward-compatible IDs,
        //    strictly neutral surfaces/cards/secondary containers, and muted understated mineral accent on primary
        assertEquals(listOf("Material", "Solid", "Graphite", "Everything"), AppTheme.PICKER_ORDER.map { AppTheme.label(it) })
        assertEquals(2, AppTheme.pickerIndex(AppTheme.GRAPHITE))
        assertEquals(AppTheme.GRAPHITE, AppTheme.fromPickerIndex(2))
        assertEquals(AppTheme.EVERYTHING, AppTheme.fromPickerIndex(3))

        val grDark = app.soniva.ui.Scheme.graphite(0xFF6750A4.toInt(), dark = true)
        val grLight = app.soniva.ui.Scheme.graphite(0xFF007AFF.toInt(), dark = false)
        assertTrue("Graphite dark surface stays pure achromatic neutral", app.soniva.ui.ColorMath.toLch(grDark.surface)[1] < 0.5)
        assertTrue("Graphite dark card stays pure achromatic neutral", app.soniva.ui.ColorMath.toLch(grDark.surfaceContainer)[1] < 0.5)
        assertTrue("Graphite dark secondaryContainer stays pure achromatic neutral", app.soniva.ui.ColorMath.toLch(grDark.secondaryContainer)[1] < 0.5)
        assertTrue("Graphite light surface stays pure achromatic neutral", app.soniva.ui.ColorMath.toLch(grLight.surface)[1] < 0.5)
        assertTrue("Graphite light secondaryContainer stays pure achromatic neutral", app.soniva.ui.ColorMath.toLch(grLight.secondaryContainer)[1] < 0.5)
        assertTrue("Graphite dark primary uses muted understated accent chroma", app.soniva.ui.ColorMath.toLch(grDark.primary)[1] in 10.0..23.0)
        assertTrue("Graphite light card is pure white", grLight.surfaceContainer == 0xFFFFFFFF.toInt())
        assertTrue("Graphite light primary uses muted understated accent chroma", app.soniva.ui.ColorMath.toLch(grLight.primary)[1] in 10.0..23.0)
    }

    @Test
    fun v1355ChipBlurOffSolidDecimalBpmMorphSpeedDialAndPagedListShelves() {
        // 1) Chip popup background: blur ON stays translucent; blur OFF resolves to 100% opaque single color even for translucent chips
        val semiChip = app.soniva.ui.ColorMath.withAlpha(0xFFE6E1E5.toInt(), 0.11f)
        val under = 0xFF1B1922.toInt()
        val blurOnBg = app.soniva.screens.ChipPopupColorMath.resolvePopupBgColor(semiChip, under, darkSurface = true, blurEnabled = true)
        val blurOffBg = app.soniva.screens.ChipPopupColorMath.resolvePopupBgColor(semiChip, under, darkSurface = true, blurEnabled = false)
        assertTrue("Blur ON keeps semi-transparent popup fill", ((blurOnBg ushr 24) and 0xFF) < 245)
        assertEquals("Blur OFF forces 100% opaque solid single-color popup", 255, (blurOffBg ushr 24) and 0xFF)

        // 2) Decimal BPM popup <-> chip odometer morph: smooth rounding & .X reveal without snap
        assertEquals(0f, app.soniva.screens.BpmCounterMath.decimalRevealWeight(0f, 1f), 0.0001f)
        assertEquals(1f, app.soniva.screens.BpmCounterMath.decimalRevealWeight(1f, 1f), 0.0001f)
        val colsAtChip = app.soniva.screens.BpmCounterMath.sampleMorphOdometerColumns(chipBpm = 176f, popupBpm = 175.6f, decReveal = 0f)
        assertEquals("176", colsAtChip.map { it.primary }.joinToString(""))
        val colsAtMid = app.soniva.screens.BpmCounterMath.sampleMorphOdometerColumns(chipBpm = 176f, popupBpm = 175.6f, decReveal = 0.5f)
        assertTrue("Mid-morph includes expanding decimal dot and tenths", colsAtMid.size == 5 && colsAtMid[3].primary == '.' && colsAtMid[3].widthWeight in 0.49f..0.51f)
        val colsAtPopup = app.soniva.screens.BpmCounterMath.sampleMorphOdometerColumns(chipBpm = 176f, popupBpm = 175.6f, decReveal = 1f)
        assertEquals("175.6", colsAtPopup.map { it.primary }.joinToString(""))
        assertEquals(1f, colsAtPopup[3].alphaWeight, 0.0001f)
        assertEquals(1f, colsAtPopup[4].alphaWeight, 0.0001f)

        // 3) Speed Dial free horizontal scroll (default 2 rows, trailing dice) & paged square / non-square grids
        assertEquals(12, SpeedDialData.freeScrollColumnCount(itemCount = 23, rows = 2))
        assertEquals(8, SpeedDialData.freeScrollColumnCount(itemCount = 23, rows = 3))
        assertEquals(6, SpeedDialData.freeScrollColumnCount(itemCount = 23, rows = 4))
        assertEquals(2, SpeedDialData.pageCols(rows = 2, squarePage = true))
        assertEquals(3, SpeedDialData.pageCols(rows = 2, squarePage = false))
        assertEquals(3, SpeedDialData.pagedItemsPerPage(rows = 2, cols = 2))
        assertEquals(5, SpeedDialData.pagedItemsPerPage(rows = 2, cols = 3))
        assertEquals(false, SpeedDialData.pagedHasStationaryDice(rows = 1, cols = 1))
        assertEquals(true, SpeedDialData.pagedHasStationaryDice(rows = 2, cols = 2))
        val freePort = SpeedDialData.computeFixedMetrics(720, 1496, 2f, 32, 16, 184, rows = 2, paged = false, squarePage = true)
        val freeLand = SpeedDialData.computeFixedMetrics(1496, 720, 2f, 32, 16, 184, rows = 2, paged = false, squarePage = true)
        assertEquals(freePort, freeLand)
        assertEquals(2, freePort.rows)

        // 4) Paged list shelves (e.g. 曲のミックス / Quick Picks) snap math
        assertEquals(1, app.soniva.ui.Rows.resolvePagedSnapTarget(scrollX = 120, stepW = 640, pageCount = 4, startPage = 0, flingVelocityX = 600))
        assertEquals(0, app.soniva.ui.Rows.resolvePagedSnapTarget(scrollX = 500, stepW = 640, pageCount = 4, startPage = 1, flingVelocityX = -600))
        assertEquals(2, app.soniva.ui.Rows.resolvePagedSnapTarget(scrollX = 1100, stepW = 640, pageCount = 4, startPage = 1, flingVelocityX = 0))
        assertEquals(3, app.soniva.ui.Rows.resolvePagedSnapTarget(scrollX = 1900, stepW = 640, pageCount = 4, startPage = 3, flingVelocityX = 900))

        // 5) Canonical artwork key bridges cached thumbnails to full-res Now Playing jacket on frame 0
        val u120 = "https://lh3.googleusercontent.com/abc123=w120-h120-l90-rj"
        val u720 = "https://lh3.googleusercontent.com/abc123=w720-h720-l90-rj"
        assertEquals(app.soniva.ui.ImageLoader.canonicalKey(u120), app.soniva.ui.ImageLoader.canonicalKey(u720))

        // 6) v1.3.56 Lyrics font size scaling, tab retention across track changes, and Cookie rotation / 401 auth hardening
        assertEquals(0.84f, app.soniva.screens.LyricsStyleMath.fontScale(0), 0.001f)
        assertEquals(1.00f, app.soniva.screens.LyricsStyleMath.fontScale(1), 0.001f)
        assertEquals(1.16f, app.soniva.screens.LyricsStyleMath.fontScale(2), 0.001f)
        assertEquals(1.32f, app.soniva.screens.LyricsStyleMath.fontScale(3), 0.001f)
        assertTrue(app.soniva.screens.LyricsStyleMath.activeSp(false, 3) > app.soniva.screens.LyricsStyleMath.activeSp(false, 1))
        assertTrue(app.soniva.screens.LyricsStyleMath.plainSp(false, 2) > app.soniva.screens.LyricsStyleMath.plainSp(false, 0))
        // Stay on Lyrics tab while open even if next track has no lyrics (displays Close button), and stay visible while loading
        assertEquals(true, app.soniva.screens.LyricsStyleMath.shouldKeepLyricsTabVisible(lyricsTabOpen = true, hasLyrics = false, lyricsResolved = true, hasSong = true))
        assertEquals(true, app.soniva.screens.LyricsStyleMath.shouldKeepLyricsTabVisible(lyricsTabOpen = false, hasLyrics = false, lyricsResolved = false, hasSong = true))
        assertEquals(false, app.soniva.screens.LyricsStyleMath.shouldKeepLyricsTabVisible(lyricsTabOpen = false, hasLyrics = false, lyricsResolved = true, hasSong = true))

        // Cookie rotation persistence & dual-host cookie merging for 401 resilience
        val mergedSet = app.soniva.net.YTM.mergeCookies(
            "SAPISID=abc; __Secure-1PSIDTS=old1; SID=xyz",
            listOf(
                "__Secure-1PSIDTS=fresh2; Path=/; Domain=.youtube.com; Secure; HttpOnly",
                "__Secure-3PSIDCC=newcc; Path=/; Secure",
                "SID=EXPIRED; Path=/",
            ),
        )
        assertTrue(mergedSet.contains("SAPISID=abc"))
        assertTrue(mergedSet.contains("__Secure-1PSIDTS=fresh2"))
        assertTrue(mergedSet.contains("__Secure-3PSIDCC=newcc"))
        assertTrue(mergedSet.contains("SID=xyz"))

        val mergedHosts = app.soniva.net.YTM.mergeCookieStrings("SAPISID=m1; YSC=ym", "SAPISID=w1; SID=wwwsid")
        assertTrue(mergedHosts.contains("SAPISID=m1"))
        assertTrue(mergedHosts.contains("SID=wwwsid"))
        assertEquals(true, app.soniva.net.YTM.isWriteAuthEndpoint("like/like"))
        assertEquals(true, app.soniva.net.YTM.isWriteAuthEndpoint("like/removelike"))
        assertEquals(false, app.soniva.net.YTM.isWriteAuthEndpoint("browse"))
    }

    @Test
    fun audioSpectrumAndHomePreviewAnimationCheck() {
        val sr = 44100
        val n = app.soniva.player.SpectrumMath.FFT_SIZE
        val bandsN = SpectrumParams.DEFAULT_BARS
        val re = FloatArray(n)
        val im = FloatArray(n)
        val lowPcm = FloatArray(n) { i -> kotlin.math.sin(2.0 * Math.PI * 120.0 * i / sr).toFloat() * 0.6f }
        val highPcm = FloatArray(n) { i -> kotlin.math.sin(2.0 * Math.PI * 6000.0 * i / sr).toFloat() * 0.6f }
        val lowBands = FloatArray(app.soniva.player.SpectrumMath.MAX_BANDS)
        val highBands = FloatArray(app.soniva.player.SpectrumMath.MAX_BANDS)
        app.soniva.player.SpectrumMath.fftLogBands(lowPcm, sr, re, im, lowBands, bandsN)
        app.soniva.player.SpectrumMath.fftLogBands(highPcm, sr, re, im, highBands, bandsN)

        val lowPeakBass = (0 until 14).maxOf { lowBands[it] }
        val lowPeakTreble = (30 until bandsN).maxOf { lowBands[it] }
        assertTrue("120Hz sine excites low bands > treble bands ($lowPeakBass vs $lowPeakTreble)", lowPeakBass > lowPeakTreble + 0.45f)

        val highPeakBass = (0 until 14).maxOf { highBands[it] }
        val highPeakTreble = (30 until bandsN).maxOf { highBands[it] }
        assertTrue("6000Hz sine excites treble bands > bass bands ($highPeakTreble vs $highPeakBass)", highPeakTreble > highPeakBass + 0.45f)

        // Spectrum slider params: legacy 0/1/2 migration + slider bounds + gap/height mappings
        assertEquals(28, SpectrumParams.resolveBarCount(0))
        assertEquals(48, SpectrumParams.resolveBarCount(1))
        assertEquals(76, SpectrumParams.resolveBarCount(2))
        assertEquals(16, SpectrumParams.resolveBarCount(4))
        assertEquals(64, SpectrumParams.resolveBarCount(64))
        assertEquals(96, SpectrumParams.resolveBarCount(140))
        assertTrue("Larger gap % produces narrower bars", SpectrumParams.barWidthRatio(80) < SpectrumParams.barWidthRatio(20))
        assertEquals(0.25f, SpectrumParams.heightScale(10), 0.001f)
        assertEquals(1.00f, SpectrumParams.heightScale(120), 0.001f)
        for (cnt in intArrayOf(16, 48, 96)) {
            val ramp = FloatArray(app.soniva.player.SpectrumMath.MAX_BANDS) { i ->
                if (i < cnt) 1f - (i.toFloat() / (cnt - 1)) else 0f
            }
            val lin = FloatArray(app.soniva.player.SpectrumMath.MAX_BANDS)
            val ctr = FloatArray(app.soniva.player.SpectrumMath.MAX_BANDS)
            val mir = FloatArray(app.soniva.player.SpectrumMath.MAX_BANDS)
            app.soniva.player.SpectrumMath.arrangeLayout(ramp, SpectrumLayout.LINEAR, lin, cnt)
            app.soniva.player.SpectrumMath.arrangeLayout(ramp, SpectrumLayout.CENTER_ENERGY, ctr, cnt)
            app.soniva.player.SpectrumMath.arrangeLayout(ramp, SpectrumLayout.MIRROR, mir, cnt)
            assertTrue("Linear (n=$cnt) keeps Bass on left > Treble on right", lin[0] > lin[cnt - 1] + 0.5f)
            assertTrue("Center Pressure (n=$cnt) peaks in center > outer edges", ctr[cnt / 2] > ctr[0] + 0.25f && ctr[cnt / 2] > ctr[cnt - 1] + 0.25f)
            for (i in 0 until cnt / 2) {
                assertEquals("Mirror (n=$cnt) is strictly line-symmetric at index $i", mir[i], mir[cnt - 1 - i], 0.0001f)
            }
            assertTrue("Mirror (n=$cnt) places Bass on outer edges -> Treble at center", mir[0] > mir[cnt / 2 - 1] + 0.5f)
        }

        // Continuous smoothness slider (0% snappy vs 90% smooth) + 3-stage motion blur trails + preset snapping
        val curSnappy = FloatArray(app.soniva.player.SpectrumMath.MAX_BANDS) { 0f }
        val curSmooth = FloatArray(app.soniva.player.SpectrumMath.MAX_BANDS) { 0f }
        val tgt = FloatArray(app.soniva.player.SpectrumMath.MAX_BANDS) { 1f }
        app.soniva.player.SpectrumMath.smoothStep(curSnappy, tgt, 0.016f, smoothPct = 10, count = bandsN)
        app.soniva.player.SpectrumMath.smoothStep(curSmooth, tgt, 0.016f, smoothPct = 90, count = bandsN)
        assertTrue("Low smoothPct rises much faster per 16ms frame than high smoothPct", curSnappy[bandsN / 2] > curSmooth[bandsN / 2] * 2.5f)

        val t1 = FloatArray(bandsN); val t2 = FloatArray(bandsN); val t3 = FloatArray(bandsN)
        app.soniva.player.SpectrumMath.stepMotionTrails(tgt, t1, t2, t3, 0.016f, bandsN)
        assertTrue("Motion blur echoes cascade t1 > t2 > t3 > 0", t1[0] > t2[0] && t2[0] > t3[0] && t3[0] > 0f)

        assertEquals(0.075f, SpectrumParams.opacityScale(5), 0.001f)
        assertEquals(0.500f, SpectrumParams.opacityScale(120), 0.001f)
        assertEquals(0, SpectrumParams.nearestPresetIndex(24, SpectrumParams.DENSITY_PRESETS))
        assertEquals(1, SpectrumParams.nearestPresetIndex(50, SpectrumParams.DENSITY_PRESETS))
        assertEquals(2, SpectrumParams.nearestPresetIndex(88, SpectrumParams.DENSITY_PRESETS))

        // Mini -> Full center-out blooming bar reveal math
        assertEquals(0f, app.soniva.player.SpectrumMath.barRevealScale(0, 48, 0f), 0.001f)
        assertEquals(1f, app.soniva.player.SpectrumMath.barRevealScale(0, 48, 1f), 0.001f)
        val midCenter = app.soniva.player.SpectrumMath.barRevealScale(24, 48, 0.35f)
        val midEdge = app.soniva.player.SpectrumMath.barRevealScale(0, 48, 0.35f)
        assertTrue("Center bars bloom earlier than outer edge bars ($midCenter vs $midEdge)", midCenter > midEdge + 0.15f)

        // Persistent-tile Home preview morph: existing jackets + Dice glide smoothly, new/removed tiles fade cleanly
        val g2 = app.soniva.ui.HomePreviewGridMath.compute(210f, 1f, 0f, 11f, 90f, 180f, rows = 2, paged = false, square = true)
        val g3 = app.soniva.ui.HomePreviewGridMath.compute(210f, 1f, 0f, 11f, 90f, 180f, rows = 3, paged = true, square = true)
        val mid = app.soniva.ui.HomePreviewGridMath.interpolate(g2.tiles, g3.tiles, 0.5f)
        val src0 = g2.tiles.first { it.id == 0 }
        val dst0 = g3.tiles.first { it.id == 0 }
        val mid0 = mid.first { it.id == 0 }
        assertEquals("Persistent tile #0 glides smoothly midpoint", (src0.size + dst0.size) * 0.5f, mid0.size, 0.01f)
        assertEquals("Persistent tile #0 stays full alpha while gliding", 1f, mid0.alpha, 0.01f)
        val midDice = mid.firstOrNull { it.id == app.soniva.ui.HomePreviewGridMath.DICE_ID }
        assertNotNull("Persistent Dice tile survives transition smoothly", midDice)
        assertEquals(1f, midDice!!.alpha, 0.01f)
        // New tile in 3x3 (e.g. id=7 if absent in g2) fades in smoothly with 0 < alpha < 1
        val newIds = g3.tiles.map { it.id }.toSet() - g2.tiles.map { it.id }.toSet()
        if (newIds.isNotEmpty()) {
            val entering = mid.first { it.id == newIds.first() }
            assertTrue("Entering tile fades smoothly (0 < alpha < 1)", entering.alpha in 0.1f..0.9f)
        }

        // Dual camera SPECTRUM focus targets RIGHT (Player) phone
        val portPair = app.soniva.ui.PreviewCameraMath.pairLayout(320f, 228f, 0.495f, 0.085f)
        val specCam = app.soniva.ui.PreviewCameraMath.targetDual(app.soniva.ui.PreviewFocus.SPECTRUM, portPair, 320f, 228f)
        assertTrue("SPECTRUM focus zooms in and pans LEFT to center RIGHT Player phone", specCam.zoom > 1.3f && specCam.panX < -40f)

        // Premultiplied-alpha Gaussian bokeh feathers shape boundary smoothly into transparent margin with zero dark halo
        val w = 64; val h = 64; val pad = 18
        val px = IntArray(w * h)
        val tmp = IntArray(w * h)
        for (y in pad until h - pad) {
            for (x in pad until w - pad) {
                px[y * w + x] = 0xFFFFFFFF.toInt()
            }
        }
        app.soniva.ui.Blur.blurPremultipliedPixels(px, tmp, w, h, radius = 5, passes = 3)
        // Outermost border stays strictly transparent (zero hard rectangular edge clip)
        assertEquals("Outer margin stays transparent", 0, px[0] ushr 24)
        assertEquals("Outer bottom-right margin stays transparent", 0, px[w * h - 1] ushr 24)
        // Boundary pixels soften to partial alpha while staying pure white (no dark premultiply halo)
        val edgePx = px[(h / 2) * w + pad]
        val edgeA = edgePx ushr 24
        val edgeR = (edgePx shr 16) and 0xFF
        val edgeG = (edgePx shr 8) and 0xFF
        val edgeB = edgePx and 0xFF
        assertTrue("Boundary pixel feathers alpha smoothly ($edgeA)", edgeA in 60..200)
        assertTrue("Boundary pixel preserves pure white RGB without dark halo ($edgeR,$edgeG,$edgeB)", edgeR >= 250 && edgeG >= 250 && edgeB >= 250)
        // Pixels slightly outside the original edge receive soft feathered bleed
        val outsideA = px[(h / 2) * w + (pad - 3)] ushr 24
        assertTrue("Blur bleeds softly outside original boundary ($outsideA)", outsideA in 10..140)
    }

    @Test
    fun unifiedAccountsAndSoundCloudHlsStreamingCheck() {
        // 1) Service-grouped unified accounts: YT accounts grouped first (active first), then SC accounts (active first) with YT/SC chips
        val yts = listOf(
            app.soniva.auth.SavedAccount("yt1", "MainYT", "@main", "", "SAPISID=1", "", "", 0L),
            app.soniva.auth.SavedAccount("yt2", "SubYT", "@sub", "", "SAPISID=2", "", "", 0L),
        )
        val scs = listOf(
            app.soniva.auth.SavedScAccount("sc1", 10L, "ScOne", "@sc1", "", "tok1"),
            app.soniva.auth.SavedScAccount("sc2", 20L, "ScTwo", "@sc2", "", "tok2"),
        )
        val grouped = app.soniva.auth.Accounts.groupUnifiedEntries(yts, "yt2", scs, "sc2")
        assertEquals(4, grouped.size)
        assertEquals(app.soniva.auth.AccountService.YT, grouped[0].service)
        assertEquals("YT", grouped[0].service.chip)
        assertEquals("yt2", grouped[0].id)
        assertTrue(grouped[0].active)
        assertEquals(app.soniva.auth.AccountService.YT, grouped[1].service)
        assertEquals("yt1", grouped[1].id)
        assertEquals(false, grouped[1].active)
        assertEquals(app.soniva.auth.AccountService.SC, grouped[2].service)
        assertEquals("SC", grouped[2].service.chip)
        assertEquals("sc2", grouped[2].id)
        assertTrue(grouped[2].active)
        assertEquals(app.soniva.auth.AccountService.SC, grouped[3].service)
        assertEquals("sc1", grouped[3].id)
        assertEquals(false, grouped[3].active)

        // 2) SoundCloud timed HLS .m3u8 parser + binary-search segment seek locator + contiguous buffer math
        val m3u8 = """
            #EXTM3U
            #EXT-X-VERSION:7
            #EXT-X-MAP:URI="https://cf.sndcdn.com/init.mp4"
            #EXTINF:10.0,
            https://cf.sndcdn.com/seg0.m4s
            #EXTINF:9.5,
            https://cf.sndcdn.com/seg1.m4s
            #EXTINF:10.5,
            https://cf.sndcdn.com/seg2.m4s
            #EXT-X-ENDLIST
        """.trimIndent()
        val (initUri, segs) = app.soniva.net.SoundCloud.parseM3u8Timed(m3u8, 30_000L)
        assertEquals("https://cf.sndcdn.com/init.mp4", initUri)
        assertEquals(3, segs.size)
        assertEquals(0L, segs[0].startMs)
        assertEquals(10_000L, segs[1].startMs)
        assertEquals(19_500L, segs[2].startMs)
        assertEquals(0, app.soniva.player.StreamProxy.HlsMath.findSegmentIndex(segs, 0L))
        assertEquals(0, app.soniva.player.StreamProxy.HlsMath.findSegmentIndex(segs, 9_999L))
        assertEquals(1, app.soniva.player.StreamProxy.HlsMath.findSegmentIndex(segs, 10_000L))
        assertEquals(2, app.soniva.player.StreamProxy.HlsMath.findSegmentIndex(segs, 24_000L))

        // Contiguous buffer progress after seeking to segment 2 (even when segment 1 isn't downloaded yet)
        val done = booleanArrayOf(true, false, true, true, false)
        assertEquals(0.8f, app.soniva.player.StreamProxy.HlsMath.contiguousEndFraction(done, 2), 0.001f)

        // 3) ADTS intra-segment frame skipper jumps cleanly to exact frame boundary
        val frameLen = 20
        val frames = 100 // ~2.32 seconds at 44100 Hz (23.22 ms/frame)
        val adtsBuf = ByteArray(frameLen * frames)
        for (f in 0 until frames) {
            val o = f * frameLen
            adtsBuf[o] = 0xFF.toByte()
            adtsBuf[o + 1] = 0xF1.toByte()
            adtsBuf[o + 3] = ((frameLen shr 11) and 0x03).toByte()
            adtsBuf[o + 4] = ((frameLen shr 3) and 0xFF).toByte()
            adtsBuf[o + 5] = (((frameLen and 0x07) shl 5) or 0x1F).toByte()
        }
        val off1s = app.soniva.player.StreamProxy.HlsMath.skipAdtsOffset(adtsBuf, 44100, 1000L)
        assertTrue("ADTS skip lands on exact frame boundary near 1000ms ($off1s)", off1s % frameLen == 0 && off1s in (41 * frameLen)..(45 * frameLen))
    }

    @Test
    fun spectrumOrientationInvarianceGraphiteMutedAccentAndLandscapeLyricsScrim() {
        // 1) SpectrumParams keeps identical physical bar pitch between Portrait (720px) and Landscape (1496px)
        val portBars = SpectrumParams.effectiveBarCount(720f, 720f, 48)
        val landBars = SpectrumParams.effectiveBarCount(1496f, 720f, 48)
        assertEquals(48, portBars)
        assertEquals(100, landBars)
        val portPitch = 720f / portBars
        val landPitch = 1496f / landBars
        assertTrue("Bar pitch stays within 1% across rotation ($portPitch vs $landPitch)", kotlin.math.abs(portPitch - landPitch) / portPitch < 0.01f)
        // Clamps safely to MAX_RENDER_BARS on ultra-wide canvases
        assertEquals(SpectrumParams.MAX_RENDER_BARS, SpectrumParams.effectiveBarCount(4000f, 720f, 96))

        // Resampling preserves endpoints and smooth midpoint when rotating Portrait <-> Landscape
        val src = FloatArray(SpectrumParams.MAX_RENDER_BARS)
        for (i in 0 until 48) src[i] = i / 47f
        val dst = FloatArray(SpectrumParams.MAX_RENDER_BARS)
        val scratch = FloatArray(SpectrumParams.MAX_RENDER_BARS)
        SpectrumParams.resampleBands(src, 48, dst, 100, scratch)
        assertEquals(0f, dst[0], 0.001f)
        assertEquals(1f, dst[99], 0.001f)
        assertEquals(0.5f, dst[50], 0.02f)

        // 2) Graphite theme produces strictly muted, understated chroma across every seed in both dark & light
        for (seed in app.soniva.ui.Theme.seeds) {
            for (dark in listOf(true, false)) {
                val g = app.soniva.ui.Scheme.graphite(seed, dark)
                val m = app.soniva.ui.Scheme(seed, dark)
                val s = app.soniva.ui.Scheme.solid(seed, dark)
                val gChroma = app.soniva.ui.ColorMath.toLch(g.primary)[1]
                val mChroma = app.soniva.ui.ColorMath.toLch(m.primary)[1]
                val sChroma = app.soniva.ui.ColorMath.toLch(s.primary)[1]
                assertTrue("Graphite dark=$dark primary chroma muted <= 23.0 (got $gChroma)", gChroma <= 23.0)
                assertTrue("Graphite dark=$dark chroma ($gChroma) is strictly lower than Material ($mChroma)", gChroma < mChroma)
                assertTrue("Graphite dark=$dark chroma ($gChroma) is strictly lower than Solid ($sChroma)", gChroma < sChroma)
            }
        }

        // 3) Landscape lyrics scale, compact horizontal padding, and top-center offset prevent clipping
        assertEquals(1f, app.soniva.screens.LyricsStyleMath.landscapeScale(false), 0.001f)
        assertTrue("Landscape scales lyric typography down slightly", app.soniva.screens.LyricsStyleMath.landscapeScale(true) in 0.78f..0.90f)
        assertTrue("Landscape uses tighter horizontal padding", app.soniva.screens.LyricsStyleMath.horizontalPaddingDp(true) < app.soniva.screens.LyricsStyleMath.horizontalPaddingDp(false))
        assertTrue("Landscape top center offset leaves room below active line", app.soniva.screens.LyricsStyleMath.topCenterPaddingPx(400, 2f, true) < app.soniva.screens.LyricsStyleMath.topCenterPaddingPx(400, 2f, false))

        // 4) Landscape bottom-to-top dark scrim appears only when both Landscape & drawer are open
        assertEquals(0f, app.soniva.screens.LandscapeControlsScrimMath.scrimAlpha(0f, 1f), 0.001f)
        assertEquals(0f, app.soniva.screens.LandscapeControlsScrimMath.scrimAlpha(1f, 0f), 0.001f)
        assertTrue("Halfway transition is strictly partial", app.soniva.screens.LandscapeControlsScrimMath.scrimAlpha(1f, 0.5f) in 0.25f..0.75f)
        assertEquals(1f, app.soniva.screens.LandscapeControlsScrimMath.scrimAlpha(1f, 1f), 0.001f)
    }

    @Test
    fun soundCloud401RecoveryClientIdExtractionAndSecretTokenParsing() {
        // 1) extractScriptUrls handles >6 bundles & protocol-relative URLs without dropping early chunks
        val html = (0..8).joinToString("\n") { i ->
            if (i == 0) """<script src="//a-v2.sndcdn.com/assets/0-early.js"></script>"""
            else """<script src="https://a-v2.sndcdn.com/assets/$i-chunk.js"></script>"""
        }
        val urls = SoundCloud.extractScriptUrls(html)
        assertEquals(9, urls.size)
        assertEquals("https://a-v2.sndcdn.com/assets/0-early.js", urls.first())
        assertEquals("https://a-v2.sndcdn.com/assets/8-chunk.js", urls.last())

        // 2) extractClientIds extracts double-quoted, single-quoted, JSON, query-param, and prioritizes 32-char mixed-case IDs
        val js = """
            var a = { "client_id": "nonstandard_id_1234567890" };
            var u = "https://api-v2.soundcloud.com/me?client_id=QueryCid98765432109876543210abcd";
            var b = { client_id:'wWpjnJprPZHR7iMxKjkXiVEcOEGPrC6t' };
        """.trimIndent()
        val cids = SoundCloud.extractClientIds(js)
        assertTrue(cids.contains("wWpjnJprPZHR7iMxKjkXiVEcOEGPrC6t"))
        assertTrue(cids.contains("QueryCid98765432109876543210abcd"))
        assertTrue(cids.contains("nonstandard_id_1234567890"))
        assertEquals("32-char alphanumeric ID prioritized first", 32, cids.first().length)

        // 3) secretTokenFromPermalink extracts /s-XXXX private link tokens and ignores public tracks
        assertEquals("s-AbCdEf12345", SoundCloud.secretTokenFromPermalink("https://soundcloud.com/dj/20260424_booth2boo/s-AbCdEf12345?si=abc"))
        assertNull(SoundCloud.secretTokenFromPermalink("https://soundcloud.com/dj/20260424_booth2boo"))

        // 4) Public endpoint with VALID client_id + EXPIRED OAuth token recovers anonymously without scraping client_id!
        var deadTok: String? = null
        var refreshCount = 0
        var calls = 0
        val okExpiredOauth = SoundCloud.executeApiWithRecovery(
            rawToken = "2-expired-oauth-token",
            requireAuth = false,
            isTokenKnownDead = { it == deadTok },
            onTokenDead = { deadTok = it },
            onTokenAlive = { if (deadTok == it) deadTok = null },
            getClientId = { force, _, _ -> if (force) refreshCount++; "VALID_CID_1234567890123456789012" },
            perform = { cid, tok ->
                calls++
                if (tok != null) SoundCloud.ApiHttpResult(401, "Unauthorized")
                else if (cid == "VALID_CID_1234567890123456789012") SoundCloud.ApiHttpResult(200, """{"ok":true}""")
                else SoundCloud.ApiHttpResult(401, "Bad cid")
            }
        )
        assertEquals("""{"ok":true}""", okExpiredOauth)
        assertEquals("Dead OAuth token remembered", "2-expired-oauth-token", deadTok)
        assertEquals("Zero unnecessary client_id scrapes", 0, refreshCount)
        assertEquals(2, calls)

        // 5) Subsequent public request bypasses dead OAuth token immediately in 1 single HTTP call!
        calls = 0
        val okSecond = SoundCloud.executeApiWithRecovery(
            rawToken = "2-expired-oauth-token",
            requireAuth = false,
            isTokenKnownDead = { it == deadTok },
            onTokenDead = { deadTok = it },
            onTokenAlive = { if (deadTok == it) deadTok = null },
            getClientId = { _, _, _ -> "VALID_CID_1234567890123456789012" },
            perform = { _, tok ->
                calls++
                assertNull("Dead token must be skipped on subsequent public requests", tok)
                SoundCloud.ApiHttpResult(200, """{"cachedSkip":true}""")
            }
        )
        assertEquals("""{"cachedSkip":true}""", okSecond)
        assertEquals(1, calls)

        // 6) Double expiry: BOTH client_id AND OAuth token expired simultaneously -> recovers cleanly via fresh cid + anonymous!
        deadTok = null
        val cidPool = listOf("OLD_CID_123456789012345678901234", "BAD_EXTRA_CID_123456789012345678", "FRESH_CID_1234567890123456789012")
        val okDoubleExpiry = SoundCloud.executeApiWithRecovery(
            rawToken = "2-dead-oauth-too",
            requireAuth = false,
            isTokenKnownDead = { it == deadTok },
            onTokenDead = { deadTok = it },
            onTokenAlive = { if (deadTok == it) deadTok = null },
            getClientId = { force, _, exclude ->
                if (!force) cidPool[0] else cidPool.first { it !in exclude }
            },
            perform = { cid, tok ->
                if (cid == "FRESH_CID_1234567890123456789012" && tok == null) SoundCloud.ApiHttpResult(200, """{"double":true}""")
                else SoundCloud.ApiHttpResult(401, "Unauthorized")
            }
        )
        assertEquals("""{"double":true}""", okDoubleExpiry)
        assertEquals("2-dead-oauth-too", deadTok)

        // 7) Auth-required endpoint (/me, likes) with expired OAuth refreshes client_id once and throws clear re-login message
        var authErr: Throwable? = null
        var authRefreshes = 0
        try {
            SoundCloud.executeApiWithRecovery(
                rawToken = "2-dead-oauth-auth",
                requireAuth = true,
                isTokenKnownDead = { false },
                onTokenDead = { deadTok = it },
                onTokenAlive = { },
                getClientId = { force, _, exclude ->
                    if (!force) "CID_A_12345678901234567890123456"
                    else {
                        authRefreshes++
                        if ("CID_B_12345678901234567890123456" !in exclude) "CID_B_12345678901234567890123456"
                        else "CID_B_12345678901234567890123456"
                    }
                },
                perform = { _, tok ->
                    assertNotNull("Auth-required endpoint must never drop OAuth silently", tok)
                    SoundCloud.ApiHttpResult(401, "Unauthorized")
                }
            )
        } catch (e: Throwable) {
            authErr = e
        }
        assertNotNull(authErr)
        assertTrue("Clear Japanese re-login message on expired SoundCloud session (${authErr?.message})", authErr!!.message!!.contains("再ログイン"))
        assertTrue(authRefreshes >= 1)
    }

    @Test
    fun homeLayoutOrderHideCategoryBgSeasonalPaletteAndWidgetMath() {
        // 1) HomeLayoutStore: merge preserves user order, hidden flag, and per-category bg override, while appending new categories
        val saved = listOf(
            app.soniva.ui.HomeLayoutStore.Entry(app.soniva.ui.HomeLayoutStore.ID_SPEED_DIAL, "スピードダイヤル", "機能", hidden = false, bgOverride = app.soniva.ui.HomeCategoryBg.GRAY),
            app.soniva.ui.HomeLayoutStore.Entry("shelf:冬", "冬", "季節", hidden = true, bgOverride = app.soniva.ui.HomeCategoryBg.INHERIT),
            app.soniva.ui.HomeLayoutStore.Entry("shelf:曲のミックス", "曲のミックス", "YTM", hidden = false, bgOverride = app.soniva.ui.HomeCategoryBg.ACCENT),
        )
        val discovered = listOf(
            app.soniva.ui.HomeLayoutStore.Entry("shelf:曲のミックス", "曲のミックス", "YTM"),
            app.soniva.ui.HomeLayoutStore.Entry(app.soniva.ui.HomeLayoutStore.ID_SPEED_DIAL, "スピードダイヤル", "機能"),
            app.soniva.ui.HomeLayoutStore.Entry("shelf:冬", "冬", "季節"),
            app.soniva.ui.HomeLayoutStore.Entry("shelf:アニソン", "アニソン", "YTM"),
        )
        val merged = app.soniva.ui.HomeLayoutStore.mergeDiscovered(saved, discovered)
        assertEquals(listOf(app.soniva.ui.HomeLayoutStore.ID_SPEED_DIAL, "shelf:冬", "shelf:曲のミックス", "shelf:アニソン"), merged.map { it.id })
        assertEquals(true, merged[1].hidden)
        assertEquals(app.soniva.ui.HomeCategoryBg.GRAY, merged[0].bgOverride)

        // Move & applyOrder filter hidden sections and sort strictly by user order
        val moved = app.soniva.ui.HomeLayoutStore.moveEntry(merged, "shelf:アニソン", -1)
        assertEquals("shelf:アニソン", moved[2].id)
        val liveItems = listOf("shelf:曲のミックス" to "MIX", "shelf:冬" to "WINTER", app.soniva.ui.HomeLayoutStore.ID_SPEED_DIAL to "SD", "shelf:アニソン" to "ANIME")
        val rendered = app.soniva.ui.HomeLayoutStore.applyOrder(liveItems, moved)
        assertEquals(listOf("SD", "ANIME", "MIX"), rendered.map { it.second })

        // JSON round-trip preserves order, hidden flag, and per-category bgOverride
        val roundTrip = app.soniva.ui.HomeLayoutStore.parseJson(app.soniva.ui.HomeLayoutStore.toJson(moved))
        assertEquals(moved, roundTrip)

        // 2) HomeCategoryBg: accent vs gray card colors are distinct, NONE returns 0, override cycling wraps cleanly
        val darkSch = app.soniva.ui.Scheme(0xFF6750A4.toInt(), dark = true)
        assertEquals(0, app.soniva.ui.HomeCategoryBg.cardFillColor(app.soniva.ui.HomeCategoryBg.NONE, darkSch, isEverything = false, isGraphite = false))
        val accentFill = app.soniva.ui.HomeCategoryBg.cardFillColor(app.soniva.ui.HomeCategoryBg.ACCENT, darkSch, isEverything = false, isGraphite = false)
        val grayFill = app.soniva.ui.HomeCategoryBg.cardFillColor(app.soniva.ui.HomeCategoryBg.GRAY, darkSch, isEverything = false, isGraphite = false)
        assertTrue("Accent and gray card fills are distinct", accentFill != 0 && grayFill != 0 && accentFill != grayFill)
        assertEquals(app.soniva.ui.HomeCategoryBg.ACCENT, app.soniva.ui.HomeCategoryBg.nextOverride(app.soniva.ui.HomeCategoryBg.INHERIT))
        assertEquals(app.soniva.ui.HomeCategoryBg.GRAY, app.soniva.ui.HomeCategoryBg.nextOverride(app.soniva.ui.HomeCategoryBg.ACCENT))
        assertEquals(app.soniva.ui.HomeCategoryBg.NONE, app.soniva.ui.HomeCategoryBg.nextOverride(app.soniva.ui.HomeCategoryBg.GRAY))
        assertEquals(app.soniva.ui.HomeCategoryBg.INHERIT, app.soniva.ui.HomeCategoryBg.nextOverride(app.soniva.ui.HomeCategoryBg.NONE))

        // 3) SeasonStyle: detects Japanese & English seasonal sections and resolves generic seasonal titles via month
        assertEquals(app.soniva.ui.SeasonStyle.Season.WINTER, app.soniva.ui.SeasonStyle.detectSeason("Winter Essential", 7))
        assertEquals(app.soniva.ui.SeasonStyle.Season.WINTER, app.soniva.ui.SeasonStyle.detectSeason("冬", 7))
        assertEquals(app.soniva.ui.SeasonStyle.Season.SPRING, app.soniva.ui.SeasonStyle.detectSeason("桜ソング特集", 12))
        assertEquals(app.soniva.ui.SeasonStyle.Season.SUMMER, app.soniva.ui.SeasonStyle.detectSeason("サマーヒッツ", 12))
        assertEquals(app.soniva.ui.SeasonStyle.Season.AUTUMN, app.soniva.ui.SeasonStyle.detectSeason("秋の夜長に", 12))
        assertEquals(app.soniva.ui.SeasonStyle.Season.WINTER, app.soniva.ui.SeasonStyle.detectSeason("季節", 12))
        assertEquals(app.soniva.ui.SeasonStyle.Season.SUMMER, app.soniva.ui.SeasonStyle.detectSeason("季節", 8))
        assertNull(app.soniva.ui.SeasonStyle.detectSeason("アニソン", 12))
        // Seasonal palette is independent of app accent color (distinct palettes across all 4 seasons)
        val winterDark = app.soniva.ui.SeasonStyle.palette(app.soniva.ui.SeasonStyle.Season.WINTER, dark = true)
        val springDark = app.soniva.ui.SeasonStyle.palette(app.soniva.ui.SeasonStyle.Season.SPRING, dark = true)
        assertTrue(winterDark.accent != springDark.accent && winterDark.bgStart != springDark.bgStart)

        // 4) Widgets: control looks follow the in-app control theme
        val wm = app.soniva.widget.JacketWidgetMath
        val mat = wm.controlLook(PlayerTheme.MATERIAL, 1, 2, 3, 4)
        assertEquals(listOf(1, 2, 3, 4, 0), listOf(mat.playFill, mat.playIcon, mat.skipFill, mat.skipIcon, mat.ring))
        val solid = wm.controlLook(PlayerTheme.SOLID, 1, 2, 3, 4)
        assertEquals(listOf(0, -1, 0, -1, 0), listOf(solid.playFill, solid.playIcon, solid.skipFill, solid.skipIcon, solid.ring))
        val lean = wm.controlLook(PlayerTheme.LEAN, 1, 2, 3, 4)
        assertTrue(lean.ring != 0 && lean.playFill == 0 && lean.skipFill == 0)
        val ev = wm.controlLook(PlayerTheme.EVERYTHING, 1, 2, 3, 4)
        assertEquals(app.soniva.ui.Scheme.NOTHING_RED, ev.playFill)
        // Every size lines up with the 2x2 square (197 dp on a Pixel 6a): two rows as tall, one row half as tall
        assertEquals(listOf(196, 98, 98, 98), listOf(wm.surfaceHeight(393, 229), wm.surfaceHeight(295, 115), wm.surfaceHeight(393, 115), wm.surfaceHeight(197, 98)))
        assertEquals(app.soniva.widget.WidgetKind.JACKET.h, app.soniva.widget.WidgetKind.PLAYER.let { wm.surfaceHeight(it.w, it.h) })
        assertEquals(0, wm.surfaceHeight(0, 0))
        val cfg = app.soniva.widget.WidgetConfig(bg = false, chip = true, slides = true, art = 2, ctrl = -1, bgTheme = PlayerTheme.SOLID, needle = false)
        assertEquals(cfg, app.soniva.widget.WidgetConfig.decode(cfg.encode()))
        // Backward-compatible 5-field & 6-field config decode default bgTheme = -1 and needle = true
        assertEquals(app.soniva.widget.WidgetConfig(bg = true, chip = false, slides = true, art = 2, ctrl = 3, bgTheme = -1, needle = true), app.soniva.widget.WidgetConfig.decode("1,0,1,2,3"))
        assertEquals(app.soniva.widget.WidgetConfig(bg = true, chip = false, slides = false, art = -1, ctrl = -1, bgTheme = PlayerTheme.SOLID, needle = true), app.soniva.widget.WidgetConfig.decode("1,0,0,-1,-1,1"))
        assertTrue(app.soniva.widget.WidgetConfig(bg = true, needle = true).summary(app.soniva.widget.WidgetKind.RECORD).contains("針あり"))
        assertTrue(!app.soniva.widget.WidgetConfig(bg = true, needle = false).summary(app.soniva.widget.WidgetKind.RECORD).contains("針あり"))
        assertTrue(!app.soniva.widget.WidgetConfig(bg = false, needle = true).summary(app.soniva.widget.WidgetKind.RECORD).contains("針あり"))
        assertNull(app.soniva.widget.WidgetConfig.decode("broken"))
        assertNull(app.soniva.widget.WidgetConfig.decode(null))
        // Allowed art themes & background themes per widget kind
        assertEquals(listOf(PlayerTheme.MATERIAL, PlayerTheme.LEAN), wm.allowedArtThemes(app.soniva.widget.WidgetKind.JACKET))
        assertEquals(listOf(PlayerTheme.MATERIAL, PlayerTheme.SOLID, PlayerTheme.LEAN), wm.allowedArtThemes(app.soniva.widget.WidgetKind.PLAYER))
        assertEquals(emptyList<Int>(), wm.allowedArtThemes(app.soniva.widget.WidgetKind.CONTROLS))
        assertEquals(PlayerTheme.MATERIAL, wm.effectiveArtTheme(app.soniva.widget.WidgetKind.JACKET, PlayerTheme.SOLID, PlayerTheme.MATERIAL))
        assertEquals(PlayerTheme.MATERIAL, wm.effectiveArtTheme(app.soniva.widget.WidgetKind.JACKET, PlayerTheme.EVERYTHING, PlayerTheme.MATERIAL))
        assertEquals(PlayerTheme.MATERIAL, wm.effectiveArtTheme(app.soniva.widget.WidgetKind.PLAYER, PlayerTheme.EVERYTHING, PlayerTheme.MATERIAL))
        assertEquals(PlayerTheme.SOLID, wm.effectiveArtTheme(app.soniva.widget.WidgetKind.PLAYER, PlayerTheme.SOLID, PlayerTheme.MATERIAL))
        assertEquals(PlayerTheme.SOLID, wm.effectiveBgTheme(app.soniva.widget.WidgetKind.PLAYER, PlayerTheme.SOLID, PlayerTheme.MATERIAL))
        assertEquals(PlayerTheme.EVERYTHING, wm.effectiveBgTheme(app.soniva.widget.WidgetKind.CONTROLS, -1, PlayerTheme.EVERYTHING))
        assertEquals(PlayerTheme.MATERIAL, wm.effectiveBgTheme(app.soniva.widget.WidgetKind.JACKET, PlayerTheme.SOLID, PlayerTheme.EVERYTHING))

        // 5) WidgetPreviewMath: animated bounds, card<->chip morph, Material/Solid/Lean jacket geometry & per-theme spring physics
        val pm = app.soniva.ui.WidgetPreviewMath
        val bJ = pm.targetBounds(app.soniva.widget.WidgetKind.JACKET, false)
        val bP2 = pm.targetBounds(app.soniva.widget.WidgetKind.PLAYER, false)
        val bP1 = pm.targetBounds(app.soniva.widget.WidgetKind.PLAYER, true)
        val bC = pm.targetBounds(app.soniva.widget.WidgetKind.CONTROLS, false)
        assertEquals(160f, bJ.wDp, 0.01f); assertEquals(160f, bJ.hDp, 0.01f)
        assertEquals(320f, bP2.wDp, 0.01f); assertTrue(bP1.hDp < bP2.hDp)
        assertTrue(bC.wDp < bP2.wDp)
        // Surface corner radius morphs smoothly from card/square to full circle/stadium pill
        val rCard = pm.surfaceCornerRadius(320f, 160f, chipP = 0f, jacketW = 0f, unit = 1f)
        val rChip = pm.surfaceCornerRadius(320f, 160f, chipP = 1f, jacketW = 0f, unit = 1f)
        assertEquals(24f, rCard, 0.01f)
        assertEquals(80f, rChip, 0.01f)
        // Jacket geometry across Material / Solid / Lean
        assertEquals(0f, pm.jacketCornerFrac(0f, 1f, 0f), 0.001f) // Lean = sharp 0
        assertEquals(0.125f, pm.jacketCornerFrac(0f, 0f, 0f), 0.001f) // Material card = 12.5%
        assertEquals(0.50f, pm.jacketCornerFrac(0f, 0f, 1f), 0.001f) // Material + chip = circle
        assertTrue(pm.jacketInsetFrac(0f, 1f, chipP = 1f, bgP = 1f, jacketW = 0f) > 0.10f)
        assertEquals(0f, pm.jacketInsetFrac(1f, 0f, chipP = 0f, bgP = 1f, jacketW = 1f), 0.001f) // Solid bleed = flush
        // Theme-matched spring physics match PlayerThemePreviewView (Material ctrl bouncy, Solid silky)
        assertTrue(pm.ctrlSpringSpec(PlayerTheme.MATERIAL).damping < 0.7f)
        assertTrue(pm.artSpringSpec(PlayerTheme.SOLID).stiffness < pm.artSpringSpec(PlayerTheme.EVERYTHING).stiffness)
        // SolidBleed widget backdrop anchor aligns 1:1 square with Player left jacket & centers symmetrically for Controls
        val p4x2 = app.soniva.ui.SolidBleed.widgetBackdropBox(320f, 160f, anchorLeft = true)
        assertEquals(70.4f, (p4x2.artL + p4x2.artR) * 0.5f, 0.1f)
        assertEquals(160f, p4x2.artR - p4x2.artL, 0.1f)
        val p4x1 = app.soniva.ui.SolidBleed.widgetBackdropBox(320f, 92f, anchorLeft = true)
        assertEquals(0f, p4x1.artL, 0.01f)
        assertEquals(92f, p4x1.artR, 0.01f)
        val ctrlBox = app.soniva.ui.SolidBleed.widgetBackdropBox(200f, 100f, anchorLeft = false)
        assertEquals(100f, (ctrlBox.artL + ctrlBox.artR) * 0.5f, 0.01f)
        assertEquals(100f, ctrlBox.artR - ctrlBox.artL, 0.01f)
        // Smoothstep S-curve feather starts at 255, ends at 0, strictly decreases with C1-flat endpoints
        val ss = app.soniva.ui.SolidBleed.smoothstepFadeAlphas(6, 0f)
        assertEquals(255, ss.first())
        assertEquals(0, ss.last())
        for (i in 1 until ss.size) assertTrue(ss[i] <= ss[i - 1])
        assertTrue(ss[0] - ss[1] < ss[2] - ss[3]) // gentler slope at start than middle (true S-curve)

        // 6) YouTube multi-channel separation & empty/phantom account sanitizer
        assertTrue(app.soniva.net.YTM.isPlaceholderChannelName("YouTube チャンネル"))
        assertTrue(app.soniva.net.YTM.isPlaceholderChannelName("YouTubeチャンネル"))
        assertTrue(app.soniva.net.YTM.isPlaceholderChannelName("YouTube アカウント"))
        assertTrue(app.soniva.net.YTM.isPlaceholderChannelName("Taro", "チャンネルを作成"))
        assertTrue(!app.soniva.net.YTM.isPlaceholderChannelName("Taro", "チャンネルなし")) // Real named account without videos is still selectable
        assertTrue(!app.soniva.net.YTM.isPlaceholderChannelName("My Music Channel", "@mymusic"))
        assertEquals("{\"ok\":1}", app.soniva.net.YTM.stripXssiPrefix(")]}'\n{\"ok\":1}"))
        assertEquals("112233445566778899", app.soniva.net.YTM.extractPageIdFromDatasync("112233445566778899||109876543210987654"))
        assertEquals("", app.soniva.net.YTM.extractPageIdFromDatasync("109876543210987654||"))
        assertEquals("", app.soniva.net.YTM.extractPageIdFromDatasync("109876543210987654||109876543210987654"))
        assertEquals("109876543210987654321", app.soniva.net.YTM.extractPageIdFromSigninUrl("/signin?action_handle_signin=true&pageid=109876543210987654321&next=%2F"))
        assertEquals("", app.soniva.net.YTM.extractPageIdFromSigninUrl("/signin?action_handle_signin=true&next=%2F"))
        assertTrue(app.soniva.net.YTM.resolveTvRoute("account/accounts_list", "").useTv)
        assertEquals("page:112233", app.soniva.auth.Accounts.channelAccountId("112233", "@brand", "Brand", "u@gmail.com"))
        assertEquals("@main", app.soniva.auth.Accounts.channelAccountId("", "@main", "Main", "u@gmail.com"))
        val phantom = app.soniva.auth.SavedAccount("default", "YouTube チャンネル", "", "", "SAPISID=abc", "", "", 0L)
        val mainCh = app.soniva.auth.SavedAccount("@main", "Main Channel", "@main", "https://p/1", "SAPISID=abc", "", "", 0L, pageId = "", email = "u@gmail.com")
        val brandCh = app.soniva.auth.SavedAccount("page:999", "Sub Channel", "@sub", "https://p/2", "SAPISID=abc", "", "", 0L, pageId = "999", email = "u@gmail.com")
        val dupMain = mainCh.copy(photo = "")
        val cleaned = app.soniva.auth.Accounts.sanitizeSavedAccounts(listOf(phantom, dupMain, mainCh, brandCh))
        assertEquals(listOf("@main", "page:999"), cleaned.map { it.id })
        assertEquals("https://p/1", cleaned.first().photo)
    }

    @Test
    fun v1380SupernovaEasterEggPhysicsMotionAndHomeReturn() {
        // 1) Left-edge entry seeds spawn off-left with rightward launchX and balanced counter-rotating spins
        val sizes = List(12) { i -> (48f + (i % 3) * 10f) to (48f + (i % 2) * 8f) }
        val seeds = app.soniva.ui.SupernovaMath.buildLeftOrbitSeeds(sizes, 1080f, 2400f, seed = 42L)
        assertEquals(12, seeds.size)
        assertTrue("All seeds spawn off the left edge", seeds.all { it.spawnNormX < 0f && it.launchX > 0f })
        assertTrue("Spins include both CW and CCW counter-rotation", seeds.any { it.launchSpin > 0f } && seeds.any { it.launchSpin < 0f })
        assertTrue("Detach charges span FIRST_LIFT..LAST_LIFT", seeds.minOf { it.detachCharge } >= app.soniva.ui.SupernovaMath.FIRST_LIFT - 0.001f)
        assertTrue(seeds.maxOf { it.detachCharge } <= app.soniva.ui.SupernovaMath.LAST_LIFT + 0.001f)

        // 1b) Exact-slot Mini-Player / Bottom Tab Bar seeds spawn in-place, launch upward, and dock back at alpha=1 on early release
        val exactSpecs = listOf(
            app.soniva.ui.SupernovaMath.SpawnSpec(44f, 44f, exactX = 240f, exactY = 2050f, fromMiniPlayer = true),
            app.soniva.ui.SupernovaMath.SpawnSpec(52f, 52f, exactX = 540f, exactY = 2260f, fromMiniPlayer = true),
        )
        val exactSeeds = app.soniva.ui.SupernovaMath.buildOrbitSeedsFromSpecs(exactSpecs, 1080f, 2400f, seed = 99L)
        assertTrue("Docked seeds keep exact normalized position and upward kick", exactSeeds.all { it.fromMiniPlayer && it.launchY < 0f })
        val dockedMotion = app.soniva.ui.SupernovaMotion()
        val dockedItem = app.soniva.ui.SupernovaMotion.Item(exactSeeds.first())
        val dx0 = exactSeeds.first().spawnNormX * 1080f
        val dy0 = exactSeeds.first().spawnNormY * 2400f
        repeat(150) {
            dockedMotion.advance(1f / 60f)
            dockedItem.step(dockedMotion, dx0, dy0, 540f, 1200f, 1f / 60f, 3f)
        }
        assertTrue("Mini-player/tab item detaches already inside viewport", dockedItem.detached && dockedItem.entered)
        dockedMotion.release()
        repeat(300) {
            dockedMotion.advance(1f / 60f)
            dockedItem.step(dockedMotion, dx0, dy0, 540f, 1200f, 1f / 60f, 3f)
        }
        assertTrue("Early release docks mini-player/tab item back at full opacity", !dockedItem.detached && dockedItem.state.alpha > 0.99f && dockedItem.state.scale > 0.99f)

        // 2) Reversible hold & left-edge orbit item: entering from left, orbiting center, then reversing cleanly on early release
        val earlyMotion = app.soniva.ui.SupernovaMotion()
        val sampleItem = app.soniva.ui.SupernovaMotion.Item(seeds.first())
        val spawnX = seeds.first().spawnNormX * 1080f
        val spawnY = seeds.first().spawnNormY * 2400f
        repeat(180) {
            earlyMotion.advance(1f / 60f)
            sampleItem.step(earlyMotion, spawnX, spawnY, 540f, 1200f, 1f / 60f, 3f)
            if (sampleItem.detached) {
                sampleItem.state.setFootprint(seeds.first().widthPx, seeds.first().heightPx)
                sampleItem.markEnteredIfInside(0f)
            }
        }
        assertTrue("Item detaches and enters viewport from left", sampleItem.detached && sampleItem.state.x > 0f)
        assertTrue("Hold not yet born at 3s", !earlyMotion.born)
        earlyMotion.release()
        repeat(300) {
            earlyMotion.advance(1f / 60f)
            sampleItem.step(earlyMotion, spawnX, spawnY, 540f, 1200f, 1f / 60f, 3f)
        }
        assertTrue("Early release finishes cleanly back at charge 0", earlyMotion.finished)
        assertTrue("Released item returns and re-docks cleanly", !sampleItem.detached)

        // 3) Pre-contact repulsion pushes nearby bodies apart before overlap, and OBB collision transfers momentum + spin
        val nearA = app.soniva.ui.SupernovaMath.OrbitState(500f, 500f, 0f, 0f, 0f, 1f, 1f)
        val nearB = app.soniva.ui.SupernovaMath.OrbitState(595f, 500f, 0f, 0f, 0f, 1f, 1f)
        nearA.setFootprint(96f, 96f); nearB.setFootprint(96f, 96f)
        assertTrue(!app.soniva.ui.SupernovaMath.collide(nearA, nearB, gap = 14f, dt = 1f / 120f, contactScale = 0.96f))
        assertTrue("Pre-contact spring repels nearby jackets symmetrically", nearA.vx < 0f && nearB.vx > 0f)
        val a = app.soniva.ui.SupernovaMath.OrbitState(500f, 500f, 0f, 0f, 0f, 1f, 1f, vx = 120f, vy = 0f)
        val b = app.soniva.ui.SupernovaMath.OrbitState(550f, 500f, 0f, 0f, 0f, 1f, 1f, vx = -120f, vy = 0f)
        a.setFootprint(96f, 96f); b.setFootprint(96f, 96f)
        assertTrue("Overlapping bodies collide", app.soniva.ui.SupernovaMath.collide(a, b, gap = 12f, dt = 1f / 120f, contactScale = 0.96f))
        assertTrue("Collision reverses closing velocity", a.vx < 0f && b.vx > 0f)

        // 4) Full Act 1 -> Act 2 (born) -> Act 3 (core compression -> supernova -> CRT collapse -> Big Bang -> Home return)
        val m = app.soniva.ui.SupernovaMotion()
        val orbitSt = app.soniva.ui.SupernovaMath.OrbitState(-40f, 800f, 0f, 0f, 0f, 1f, 1f, vx = 500f, vy = 40f)
        repeat(320) {
            m.advance(1f / 60f)
            if (!m.born && m.charge >= app.soniva.ui.SupernovaMath.FIRST_LIFT) {
                app.soniva.ui.SupernovaMath.stepOrbit(orbitSt, 540f, 1200f, m.charge, 1f, 1f, 1f / 60f, 3f)
            }
        }
        assertTrue("Full hold reaches born black hole state", m.born)
        assertTrue("Orbiting body is absorbed into singularity by birth", orbitSt.absorbed)

        m.pressCore()
        repeat(160) { m.advance(1f / 60f) }
        assertTrue("Holding core triggers supernova explosion", m.exploding)
        assertEquals(0f, app.soniva.ui.SupernovaMotion.foldToBar(app.soniva.ui.SupernovaMotion.COLLAPSE), 0.001f)
        assertEquals(1f, app.soniva.ui.SupernovaMotion.foldToBar(app.soniva.ui.SupernovaMotion.LINE), 0.001f)
        assertEquals(1f, app.soniva.ui.SupernovaMotion.foldToDot(app.soniva.ui.SupernovaMotion.PIN), 0.001f)
        assertEquals(0f, app.soniva.ui.SupernovaMotion.dotScale(app.soniva.ui.SupernovaMotion.NOVA_END), 0.001f)

        repeat(240) { m.advance(1f / 60f) }
        assertEquals("Home return progress completes at 1.0 after HOME_END", 1f, m.homeProgress, 0.001f)

        // 5) HomeReturnFlight bursts from center and lands pixel-exact at target with zero rotation & scale 1
        val flight = app.soniva.ui.HomeReturnFlight(0.25f, 0.72f, index = 4, paper = false)
        flight.sample(0f)
        assertEquals(0f, flight.size, 0.001f)
        flight.sample(0.45f)
        assertTrue("Mid-flight fragment expands and spins", flight.size > 0.2f)
        flight.sample(1f)
        assertEquals(0.25f, flight.x, 0.0001f)
        assertEquals(0.72f, flight.y, 0.0001f)
        assertEquals(1f, flight.size, 0.0001f)
        assertEquals(0f, flight.rotation, 0.0001f)
        assertEquals(1f, flight.settled, 0.0001f)
    }

    @Test
    fun v1382GitHubUpdaterVersionComparisonAndAssetSelection() {
        val gu = app.soniva.net.GitHubUpdater
        // 1) FORM 1.0 display format & canonical SemVer parsing + ordering
        val form82 = gu.parseVersion("FORM 01.03.082")!!
        val sem82 = gu.parseVersion("v1.3.82")!!
        val formBeta1 = gu.parseVersion("FORM 00.01.000-beta.1")!!
        val semBeta2 = gu.parseVersion("0.1.0-beta.2")!!
        val semRc1 = gu.parseVersion("0.1.0-rc.1")!!
        val semStable = gu.parseVersion("0.1.0")!!
        assertEquals(0, form82.compareTo(sem82))
        assertEquals("FORM 01.03.082", form82.displayForm())
        assertEquals("1.3.82", form82.displayCanonical())
        assertEquals("FORM 00.01.000-beta.1", formBeta1.displayForm())
        assertEquals("BETA", formBeta1.channelLabel)
        assertEquals("STABLE", form82.channelLabel)
        assertTrue("beta.1 < beta.2 < rc.1 < stable", formBeta1 < semBeta2 && semBeta2 < semRc1 && semRc1 < semStable)
        assertEquals(null, gu.parseVersion("01.03.082")) // leading zeros forbidden in canonical SemVer without FORM prefix
        assertEquals(null, gu.parseVersion("FORM 1.3.82")) // FORM requires 2/2/3 minimum widths
        assertEquals(null, gu.parseVersion("FORM 00.01.000-beta.0")) // N starts at 1
        assertEquals("FORM 01.03.082", gu.formatDisplay("FORM 01.03.082"))
        assertEquals("01.03.082", gu.formatCompact("FORM 01.03.082"))

        val trustedUrl = "https://github.com/SuperZero1288/Soniva/releases/download/v1.3.83/Soniva-v1.3.83-release.apk"
        val debugUrl = "https://github.com/SuperZero1288/Soniva/releases/download/v1.3.83/app-debug.apk"
        val evilUrl = "https://evil.example.com/Soniva-v1.3.83-release.apk"
        assertTrue(gu.isTrustedDownloadUrl(trustedUrl))
        assertTrue(!gu.isTrustedDownloadUrl(evilUrl))

        val picked = gu.pickBestApkAsset(
            listOf(
                app.soniva.net.GitHubUpdater.AssetInfo("app-debug.apk", debugUrl, 5_000_000L),
                app.soniva.net.GitHubUpdater.AssetInfo("Soniva-v1.3.83-release.apk", trustedUrl, 8_500_000L),
                app.soniva.net.GitHubUpdater.AssetInfo("evil.apk", evilUrl, 8_500_000L),
            ),
        )
        assertEquals("Soniva-v1.3.83-release.apk", picked?.name)

        // 2) Channel maturity filtering: stable ignores prereleases; beta sees beta/rc/stable and returns FORM display string
        val rels = listOf(
            app.soniva.net.GitHubUpdater.ReleaseInfo("v1.3.83", "FORM 01.03.083", "Fixes", prerelease = false, draft = false, assets = listOf(app.soniva.net.GitHubUpdater.AssetInfo("Soniva-v1.3.83-release.apk", trustedUrl, 8_500_000L))),
            app.soniva.net.GitHubUpdater.ReleaseInfo("v1.4.0-beta.1", "Beta", "Preview", prerelease = true, draft = false, assets = emptyList()),
            app.soniva.net.GitHubUpdater.ReleaseInfo("v2.0.0", "Draft", "", prerelease = false, draft = true, assets = emptyList()),
        )
        val avail = gu.evaluateReleases("FORM 01.03.082", rels) as app.soniva.net.GitHubUpdater.UpdateResult.Available
        assertEquals("FORM 01.03.083", avail.version)
        assertEquals(trustedUrl, avail.apkUrl)
        val betaAvail = gu.evaluateReleases("FORM 01.04.000-dev.1", rels) as app.soniva.net.GitHubUpdater.UpdateResult.Available
        assertEquals("FORM 01.04.000-beta.1", betaAvail.version)
        // 3) Padded FORM- GitHub tags (matching FORM-00.01.000-beta.1 ecosystem convention)
        val formTagUrl = "https://github.com/SuperZero1288/Soniva/releases/download/FORM-00.01.000-beta.2/Soniva-FORM-00.01.000-beta.2.apk"
        val formRels = listOf(
            app.soniva.net.GitHubUpdater.ReleaseInfo("FORM-00.01.000-beta.1", "Soniva — FORM 00.01.000-beta.1", "", prerelease = true, draft = false, assets = emptyList()),
            app.soniva.net.GitHubUpdater.ReleaseInfo("FORM-00.01.000-beta.2", "Soniva — FORM 00.01.000-beta.2", "Beta 2", prerelease = true, draft = false, assets = listOf(app.soniva.net.GitHubUpdater.AssetInfo("Soniva-FORM-00.01.000-beta.2.apk", formTagUrl, 8_600_000L))),
        )
        val formBetaUp = gu.evaluateReleases("FORM 00.01.000-beta.1", formRels) as app.soniva.net.GitHubUpdater.UpdateResult.Available
        assertEquals("FORM 00.01.000-beta.2", formBetaUp.version)
        assertEquals("FORM-00.01.000-beta.2", formBetaUp.tag)
        assertEquals(formTagUrl, formBetaUp.apkUrl)
        assertTrue(gu.evaluateReleases("FORM 00.01.000-beta.2", formRels) is app.soniva.net.GitHubUpdater.UpdateResult.UpToDate)
        // 4) New FORM specification (FORM MAJOR.CHANNEL.REVISION[-PATCH]) & upgrade from legacy FORM 1.0
        val newFormUrl = "https://github.com/SuperZero1288/Soniva/releases/download/FORM-00.beta.6/Soniva-FORM-00.beta.6.apk"
        val newRlUrl = "https://github.com/SuperZero1288/Soniva/releases/download/FORM-01.rl.0/Soniva-FORM-01.rl.0.apk"
        val newFormRels = listOf(
            app.soniva.net.GitHubUpdater.ReleaseInfo("FORM-00.04.000-beta.2", "Soniva — FORM 00.04.000-beta.2", "", prerelease = true, draft = false, assets = emptyList()),
            app.soniva.net.GitHubUpdater.ReleaseInfo("FORM-00.beta.6", "Soniva — FORM 00.beta.6", "Beta 6", prerelease = true, draft = false, assets = listOf(app.soniva.net.GitHubUpdater.AssetInfo("Soniva-FORM-00.beta.6.apk", newFormUrl, 8_700_000L))),
        )
        val legacyToNew = gu.evaluateReleases("FORM 00.04.000-beta.2", newFormRels) as app.soniva.net.GitHubUpdater.UpdateResult.Available
        assertEquals("FORM 00.beta.6", legacyToNew.version)
        assertEquals("FORM-00.beta.6", legacyToNew.tag)
        assertEquals(newFormUrl, legacyToNew.apkUrl)
        assertTrue(gu.evaluateReleases("FORM 00.beta.6", newFormRels) is app.soniva.net.GitHubUpdater.UpdateResult.UpToDate)
        val betaToRl = gu.evaluateReleases(
            "FORM 00.beta.6",
            newFormRels + app.soniva.net.GitHubUpdater.ReleaseInfo("FORM-01.rl.0", "Soniva — FORM 01.rl.0", "", prerelease = false, draft = false, assets = listOf(app.soniva.net.GitHubUpdater.AssetInfo("Soniva-FORM-01.rl.0.apk", newRlUrl, 8_700_000L))),
        ) as app.soniva.net.GitHubUpdater.UpdateResult.Available
        assertEquals("FORM 01.rl.0", betaToRl.version)
        assertTrue(
            gu.evaluateReleases(
                "FORM 01.rl.0",
                listOf(app.soniva.net.GitHubUpdater.ReleaseInfo("FORM-01.beta.1", "Beta", "", prerelease = true, draft = false, assets = emptyList())),
            ) is app.soniva.net.GitHubUpdater.UpdateResult.NoReleases,
        )
        assertEquals(null, gu.parseVersion("FORM 00.rl.0"))
        assertEquals(null, gu.parseVersion("FORM 01.beta.0"))
        assertEquals(null, gu.parseVersion("FORM 00.beta.06"))
        assertEquals(null, gu.parseVersion("FORM 00.beta.6-0"))
        assertTrue(gu.evaluateReleases("FORM 01.03.083", rels) is app.soniva.net.GitHubUpdater.UpdateResult.UpToDate)
        assertTrue(gu.evaluateReleases("FORM 01.03.082", emptyList()) is app.soniva.net.GitHubUpdater.UpdateResult.NoReleases)
        assertTrue(gu.mapHttpFailure(404, null, null) is app.soniva.net.GitHubUpdater.UpdateResult.NoReleases)
        assertTrue(gu.mapHttpFailure(403, "0", null) is app.soniva.net.GitHubUpdater.UpdateResult.RateLimited)
    }

    @Test
    fun versionBadgeChipsAndSpinningRecordWidgetMath() {
        // 1) UpdateNotice.splitBadges strips duplicate FORM prefix while keeping simple channel tags
        val (fromBeta, toBeta) = UpdateNotice.splitBadges("FORM 00.01.000-alpha.2", "FORM 00.01.000-beta.1")
        assertEquals("FORM 00.01.000", fromBeta.base)
        assertEquals("ALPHA", fromBeta.chip)
        assertEquals("00.01.000", toBeta.base)
        assertEquals("BETA", toBeta.chip)

        val (fromLegacy, toForm6) = UpdateNotice.splitBadges("FORM 00.04.000-beta.2", "FORM 00.beta.6")
        assertEquals("FORM 00.04.000", fromLegacy.base)
        assertEquals("BETA", fromLegacy.chip)
        assertEquals("00.beta.6", toForm6.base)
        assertEquals("BETA", toForm6.chip)

        val (fromBetaToStable, toStable) = UpdateNotice.splitBadges("FORM 00.beta.6", "FORM 01.rl.0")
        assertEquals("FORM 00.beta.6", fromBetaToStable.base)
        assertEquals("BETA", fromBetaToStable.chip)
        assertEquals("01.rl.0", toStable.base)
        assertNull(toStable.chip)

        // 1b) Premium block detection & scrolling artist hit-testing following live marquee offset
        assertTrue(app.soniva.player.Player.isPremiumErrorMessage("この動画を視聴できるのは、Music Premium のメンバーのみです。"))
        assertTrue(app.soniva.player.Player.isPremiumErrorMessage("This video is available to Music Premium members"))
        assertTrue(app.soniva.player.Player.isPremiumErrorMessage("SoundCloud Go+ only"))
        assertEquals(false, app.soniva.player.Player.isPremiumErrorMessage("ネットワーク接続エラー"))

        val segs = listOf(
            app.soniva.screens.TitleScrollMath.TextSegment(0f, 180f, 0),
            app.soniva.screens.TitleScrollMath.TextSegment(200f, 380f, 1),
            app.soniva.screens.TitleScrollMath.TextSegment(400f, 600f, 2),
        )
        val cx1 = app.soniva.screens.TitleScrollMath.resolveContentX(200f, 280f, 600f, 250f, 648f, canScroll = true)
        assertEquals(450f, cx1, 0.01f)
        assertEquals(2, app.soniva.screens.TitleScrollMath.hitSegmentIndex(cx1, segs))
        assertEquals(-1f, app.soniva.screens.TitleScrollMath.resolveContentX(44f, 280f, 600f, 580f, 648f, canScroll = true), 0.01f)
        val cx2 = app.soniva.screens.TitleScrollMath.resolveContentX(120f, 280f, 600f, 580f, 648f, canScroll = true)
        assertEquals(52f, cx2, 0.01f)
        assertEquals(0, app.soniva.screens.TitleScrollMath.hitSegmentIndex(cx2, segs))

        // 2) Record widget rules: 2x2 bounds, no jacket-shape overrides, Material/Solid/Everything backdrop support, safe spin frames
        val wm = app.soniva.widget.JacketWidgetMath
        assertEquals(emptyList<Int>(), wm.allowedArtThemes(app.soniva.widget.WidgetKind.RECORD))
        assertEquals(PlayerTheme.SOLID, wm.effectiveBgTheme(app.soniva.widget.WidgetKind.RECORD, PlayerTheme.SOLID, PlayerTheme.MATERIAL))
        assertEquals(PlayerTheme.EVERYTHING, wm.effectiveBgTheme(app.soniva.widget.WidgetKind.RECORD, -1, PlayerTheme.EVERYTHING))

        val angles = wm.recordSpinAngles()
        assertEquals(wm.RECORD_SPIN_FRAMES, angles.size)
        assertEquals(0f, angles.first(), 0.001f)
        assertEquals(315f, angles.last(), 0.001f)

        // Spin frame resolution keeps total 8 frames + sheen + needle safely below Android's 6 bytes/screen-pixel budget
        for ((sw, sh) in listOf(320 to 480, 480 to 800, 1080 to 2400)) {
            val px = wm.recordSpinPx(sw, sh)
            assertTrue("spinPx=$px in 112..280", px in 112..280)
            val totalBytes = (wm.RECORD_SPIN_FRAMES + 2).toLong() * px * px * 4L
            val limitBytes = 6L * sw * sh
            assertTrue("record widget bitmaps ($totalBytes) < RemoteViews limit ($limitBytes) on ${sw}x${sh}", totalBytes < limitBytes)
        }

        val recBounds = app.soniva.ui.WidgetPreviewMath.targetBounds(app.soniva.widget.WidgetKind.RECORD, false)
        assertEquals(160f, recBounds.wDp, 0.01f)
        assertEquals(160f, recBounds.hDp, 0.01f)

        // 3) GitHubUpdater prerelease badge splitting & auto-update policy
        val gu = app.soniva.net.GitHubUpdater
        assertEquals(app.soniva.net.GitHubUpdater.VersionBadge("FORM 00.01.000", "BETA", "beta"), gu.splitDisplay("FORM 00.01.000-beta.1", compact = false))
        assertEquals(app.soniva.net.GitHubUpdater.VersionBadge("00.02.000", "BETA", "beta"), gu.splitDisplay("FORM 00.02.000-beta.1", compact = true))
        assertEquals(app.soniva.net.GitHubUpdater.VersionBadge("FORM 00.beta.6", "BETA", "beta"), gu.splitDisplay("FORM 00.beta.6", compact = false))
        assertEquals(app.soniva.net.GitHubUpdater.VersionBadge("00.beta.6", "BETA", "beta"), gu.splitDisplay("FORM 00.beta.6", compact = true))
        assertEquals(app.soniva.net.GitHubUpdater.VersionBadge("FORM 01.rl.0", null, ""), gu.splitDisplay("FORM 01.rl.0", compact = false))
        assertEquals(app.soniva.net.GitHubUpdater.VersionBadge("FORM 01.00.000", null, ""), gu.splitDisplay("FORM 01.00.000", compact = false))

        val interval = gu.AUTO_CHECK_INTERVAL_MS
        val t0 = 1_700_000_000_000L
        assertEquals(false, gu.shouldAutoCheck(enabled = false, lastCheckedMs = 0L, nowMs = t0))
        assertEquals(true, gu.shouldAutoCheck(enabled = true, lastCheckedMs = 0L, nowMs = t0))
        assertEquals(false, gu.shouldAutoCheck(enabled = true, lastCheckedMs = t0, nowMs = t0 + interval - 1L))
        assertEquals(true, gu.shouldAutoCheck(enabled = true, lastCheckedMs = t0, nowMs = t0 + interval))
        assertEquals(true, gu.shouldAutoCheck(enabled = true, lastCheckedMs = t0 + 60_000L, nowMs = t0))

        val avail2 = app.soniva.net.GitHubUpdater.UpdateResult.Available(
            version = "FORM 00.02.000-beta.1",
            tag = "FORM-00.02.000-beta.1",
            title = "Soniva — FORM 00.02.000-beta.1",
            notes = "Release",
            htmlUrl = "https://github.com/SuperZero1288/Soniva/releases/tag/FORM-00.02.000-beta.1",
            apkUrl = "https://github.com/SuperZero1288/Soniva/releases/download/FORM-00.02.000-beta.1/Soniva-FORM-00.02.000-beta.1.apk",
            apkName = "Soniva-FORM-00.02.000-beta.1.apk",
            apkSizeBytes = 8_600_000L,
        )
        assertEquals(avail2, gu.shouldNotifyAutoUpdate(avail2, skippedTag = ""))
        assertNull(gu.shouldNotifyAutoUpdate(avail2, skippedTag = "FORM-00.02.000-beta.1"))
        assertEquals(true, gu.shouldRecordCheckTimestamp(avail2))
        assertEquals(false, gu.shouldRecordCheckTimestamp(app.soniva.net.GitHubUpdater.UpdateResult.Failed("offline")))

        // 4) WatchtimeSession segmented playback tracking & music.youtube.com watchtime URL
        val sess = app.soniva.net.WatchtimeSession(
            videoId = "dQw4w9WgXcQ",
            cpn = "1234567890abcdef",
            playbackUrl = "https://s.youtube.com/api/stats/playback?ns=yt",
            watchtimeUrl = "https://s.youtube.com/api/stats/watchtime?ns=yt",
            durationSec = 180,
            startUptimeMs = 1_000L,
            initialPosMs = 0L,
        )
        assertTrue(sess.initialPing().isInitial)
        val p1 = sess.flush(posMs = 10_000L, nowMs = 11_000L, nextState = "playing", isFinal = false)!!
        assertEquals(0.0, p1.startSec, 0.01); assertEquals(10.0, p1.endSec, 0.01)
        val pPause = sess.flush(posMs = 15_000L, nowMs = 16_000L, nextState = "paused", isFinal = false)!!
        assertEquals("paused", pPause.state); assertTrue(!pPause.isFinal && !sess.finished)
        sess.onResume(posMs = 15_000L, nowMs = 76_000L)
        val pSeek = sess.onSeek(fromPosMs = 45_000L, toPosMs = 120_000L, nowMs = 106_000L)!!
        assertEquals(15.0, pSeek.startSec, 0.01); assertEquals(45.0, pSeek.endSec, 0.01)
        val pFinal = sess.flush(posMs = 150_000L, nowMs = 136_000L, nextState = "paused", isFinal = true)!!
        assertTrue(pFinal.isFinal && sess.finished)
        val wtUrl = YTM.buildTrackingUrl(
            baseUrl = "https://s.youtube.com/api/stats/watchtime?ns=yt",
            videoId = "dQw4w9WgXcQ",
            cpn = "1234567890abcdef",
            clientName = "WEB_REMIX",
            clientVersion = YTM.WEB_REMIX_VERSION,
            useMusicHost = true,
            durationSec = 180,
            isFinal = pFinal.isFinal,
            startSec = pFinal.startSec,
            endSec = pFinal.endSec,
            cmtSec = pFinal.cmtSec,
            rtSec = pFinal.rtSec,
            stateOverride = pFinal.state,
        )
        assertTrue(wtUrl.contains("st=120.000") && wtUrl.contains("et=150.000") && wtUrl.contains("final=1"))
    }

    @Test
    fun flipCoverDisplayDetectionAndCompactNowPlayingLayout() {
        val hl = app.soniva.ui.HigLayout
        // 1) Flip-phone cover displays are NEVER wide-landscape and ARE cover-compact
        assertEquals(false, hl.isWideLandscape(748, 720, 2.0f)) // Galaxy Z Flip5 Cover (374x360dp)
        assertEquals(true, hl.isCoverCompact(748, 720, 2.0f))
        assertEquals(false, hl.isWideLandscape(1066, 1056, 3.0f)) // Motorola Razr Cover (355x352dp)
        assertEquals(true, hl.isCoverCompact(1066, 1056, 3.0f))
        assertEquals(748 to 720, hl.coherentViewportPx(748, 720, 748, 720, isLandscapeConfig = false))

        // Main displays & true landscape phones stay unchanged
        assertEquals(false, hl.isWideLandscape(1080, 2640, 3.0f))
        assertEquals(false, hl.isCoverCompact(1080, 2640, 3.0f))
        assertEquals(true, hl.isWideLandscape(2640, 1080, 3.0f))
        assertEquals(false, hl.isCoverCompact(2640, 1080, 3.0f))

        // 2) Cover-Display Now Playing layout: single bottom row, full-size 54:10:74:10:54 ratio inside <=156dp, non-overlapping timestamps
        for (insetBot in listOf(0, 44, 66, 96)) {
            for (wave in listOf(false, true)) {
                val cm = app.soniva.screens.CoverCompactControlsLayoutMath.compute(
                    screenW = 748, screenH = 720, insetLeft = 0, insetTop = 8, insetRight = 0, insetBottom = insetBot,
                    density = 2.0f, ctrlScale = 1.0f, waveformEnabled = wave, canLike = true, canPl = true,
                )
                assertTrue("cover artwork fills full display edge-to-edge", cm.artSide >= 748)
                assertTrue("top bar clears rounded top edge", cm.topY >= 8 + 24)
                assertTrue("open header clears rounded top edge", cm.openHeaderTop >= 8 + 20)
                assertEquals("title is left-aligned to safeL", cm.safeL, cm.titleL)
                assertEquals("share button aligns flush to safeR", cm.safeR - cm.actBtnSize, cm.shareL)
                assertTrue("timestamps clear seekbar bottom by >= 4dp (8px)", cm.timeTop >= cm.seekTop + cm.seekH + 8)
                assertTrue("timestamps have full height >= 17dp (34px)", cm.timeH >= 34)
                assertTrue("combined bottom row clears timestamps by >= 8dp (16px)", cm.ctrlTop >= cm.timeTop + cm.timeH + 16)
                assertEquals("controls pack flush to botY", cm.botY, cm.ctrlTop + cm.playSize)
                val skipRatio = cm.skipSize.toFloat() / cm.playSize.toFloat()
                val gapRatio = cm.btnGap.toFloat() / cm.playSize.toFloat()
                assertTrue("skip/play matches full-size 54/74", kotlin.math.abs(skipRatio - 54f / 74f) < 0.03f)
                assertTrue("gap/play matches full-size 10/74", kotlin.math.abs(gapRatio - 10f / 74f) < 0.03f)
                val nextR = cm.nextL + cm.skipSize
                assertTrue("transport stays strictly within <= 156dp (312px) slot", nextR - cm.prevL <= 312)
                assertTrue("next clears right-aligned tabs", nextR + 28 <= cm.tabL)
                assertTrue("stage fits between header & seek", cm.stageTop >= cm.openHeaderTop + cm.openArtSize && cm.stageBot <= cm.seekTop)
                if (insetBot <= 66) assertTrue("stage has >= 135dp height on Z Flip5", cm.stageBot - cm.stageTop >= 270)
            }
        }

        // 2a) Cover-display full-bleed swipe-to-skip physics & cue thresholds
        val csRest = app.soniva.screens.CoverSwipeMath.dragPose(0f, 748f)
        assertEquals(0f, csRest.tx, 0.001f); assertEquals(0f, csRest.cornerDp, 0.001f); assertEquals(false, csRest.committed)
        val csMid = app.soniva.screens.CoverSwipeMath.dragPose(-100f, 748f)
        assertTrue(csMid.tx < 0f && csMid.cornerDp > 0f && !csMid.committed)
        assertEquals(true, app.soniva.screens.CoverSwipeMath.dragPose(-200f, 748f).committed)
        assertEquals(true, app.soniva.screens.CoverSwipeMath.shouldCommit(-80f, -1500f, 748f))
        assertEquals(false, app.soniva.screens.CoverSwipeMath.shouldCommit(-80f, 1500f, 748f))

        // 2b) Cover-display lyrics preferences default to centered (normal default left)
        assertEquals(false, Prefs.lyricsCenterAlignFor(cover = false))
        assertEquals(true, Prefs.lyricsCenterAlignFor(cover = true))

        // 2c) Cover-display unified bottom dock: left Mini Player + right compact 3-icon Floating Tab share identical height & Y
        val dockPlay = app.soniva.ui.CoverBottomDockMath.compute(748, 720, 0, 0, 66, 2.0f, itemCount = 3, hasPlayer = true)
        assertEquals(dockPlay.dockBottom - dockPlay.dockTop, dockPlay.dockH)
        assertTrue(dockPlay.dockBottom <= 720 - 66 && dockPlay.tabW <= 340)
        assertTrue(dockPlay.miniR + dockPlay.gap == dockPlay.tabL && dockPlay.miniR - dockPlay.miniL >= 380)

        // 2d) Cover-display Appearance vertical preview stack: Player TOP, Home BOTTOM
        val vStack = app.soniva.ui.PreviewCameraMath.coverVerticalStack(availW = 240f, availH = 480f, gapFrac = 0.045f)
        assertEquals(vStack.playerL, vStack.homeL, 0.01f)
        assertTrue(vStack.playerT + vStack.phoneH < vStack.homeT)
        val fp = app.soniva.ui.PreviewCameraMath.targetCoverVertical(app.soniva.ui.PreviewFocus.CONTROLS, vStack, 240f, 480f)
        val fh = app.soniva.ui.PreviewCameraMath.targetCoverVertical(app.soniva.ui.PreviewFocus.SPEED_DIAL, vStack, 240f, 480f)
        assertTrue(fp.panY > 0f && fp.zoom >= 1f && fh.panY < 0f && fh.zoom >= 1f)
        val vStackWide = app.soniva.ui.PreviewCameraMath.coverVerticalStack(availW = 300f, availH = 440f, gapFrac = 0.045f)
        val fpWide = app.soniva.ui.PreviewCameraMath.targetCoverVertical(app.soniva.ui.PreviewFocus.CONTROLS, vStackWide, 300f, 440f)
        assertTrue(fpWide.panY > 0f && fpWide.zoom > 1f)

        // 3) Defensive horizontal transport guard in LandscapeControlsLayoutMath
        val narrowLand = app.soniva.screens.LandscapeControlsLayoutMath.compute(1000, 720, 0, 36, 0, 0, 2.0f, 1.15f, true)
        assertTrue(narrowLand.playSize + 2 * narrowLand.skipSize + 2 * narrowLand.sideBtnSize + 16 <= narrowLand.rightW)
    }

    @Test
    fun supernovaFLauncherHorizontalTiltAndReleaseNotesMarkdown() {
        val m = app.soniva.ui.SupernovaMotion()
        repeat(420) { m.advance(1f / 60f) }
        assertTrue(m.born)
        m.steer(horizontalFraction = 0.9f)
        repeat(60) { m.advance(1f / 60f) }
        assertTrue(m.tilt > 0.25f)
        m.steer(horizontalFraction = 0.1f)
        repeat(60) { m.advance(1f / 60f) }
        assertTrue(m.tilt < -0.25f)
        m.pressCore()
        repeat(40) { m.advance(1f / 60f) }
        assertTrue(kotlin.math.abs(m.tilt) < 0.12f && m.compression > 0.2f && m.travel > 0f)
        m.release()
        repeat(40) { m.advance(1f / 60f) }
        assertEquals(0f, m.compression, 0.001f)

        val md = app.soniva.net.ReleaseNotesMarkdown.parse("## 新機能\n- **サブディスプレイ対応** と `FORM 00.03.000-beta.1`\n<details><summary>SHA</summary>abc</details>")
        assertEquals(2, md.blocks.size)
        assertTrue(md.blocks[0] is app.soniva.net.ReleaseNotesMarkdown.Block.Heading)
        val b = md.blocks[1] as app.soniva.net.ReleaseNotesMarkdown.Block.Bullet
        assertTrue(b.spans.any { it.bold && it.text == "サブディスプレイ対応" })
        assertTrue(b.spans.any { it.code && it.text == "FORM 00.03.000-beta.1" })
    }

    @Test
    fun mixEqFilterSolidMixMorphAndSoundCloudSyncInvariants() {
        // 1) Pure-Kotlin software DeckMixEqFilter attenuates bass / highs cleanly without native AudioEffect or NaN
        val sr = 48000
        val chunkFrames = 512
        fun rmsTone(freqHz: Double, lowLvl: Float, highLvl: Float): Double {
            val eq = app.soniva.player.DeckMixEqFilter(sr)
            eq.setLevels(lowLvl, highLvl)
            val buf = FloatArray(chunkFrames * 2)
            var frameCursor = 0
            repeat(14) {
                for (f in 0 until chunkFrames) {
                    val t = (frameCursor + f).toDouble() / sr
                    val s = (kotlin.math.sin(2.0 * kotlin.math.PI * freqHz * t) * 0.5).toFloat()
                    buf[f * 2] = s
                    buf[f * 2 + 1] = s
                }
                frameCursor += chunkFrames
                eq.processInPlace(buf, buf.size, channels = 2)
            }
            var sumSq = 0.0
            for (v in buf) {
                assertTrue("Mix EQ output must stay finite", v.isFinite())
                sumSq += v * v
            }
            return kotlin.math.sqrt(sumSq / buf.size)
        }
        val flatBass = rmsTone(65.0, 1f, 1f)
        val cutBass = rmsTone(65.0, 0f, 1f)
        val highsDuringBassCut = rmsTone(5000.0, 0f, 1f)
        assertTrue(cutBass < flatBass * 0.18 && highsDuringBassCut > 0.30)
        val flatHigh = rmsTone(6500.0, 1f, 1f)
        val cutHigh = rmsTone(6500.0, 1f, 0f)
        assertTrue(cutHigh < flatHigh * 0.22)

        // 2) SolidMixMorphMath: Solid -> Material dual-jacket ONLY during transition, smooth return on exit
        val entryMid = app.soniva.screens.SolidMixMorphMath.compute(
            expandP = 1f, xfVis = 0.30f, xfActive = true, xfProg = 0.1f,
            solidArtP = 1f, portDrawerP = 0f, isCoverCompact = false,
            matArtSide = 300f, solidFullSide = 412f, dualSide = 160f,
        )
        assertEquals(0f, entryMid.incomingArtSolidWeight, 0.0001f)
        assertEquals(412f, entryMid.outgoingStartSide, 0.01f)
        assertEquals(false, entryMid.shouldFlushDeferredBleed)

        val exitMid = app.soniva.screens.SolidMixMorphMath.compute(
            expandP = 1f, xfVis = 0.40f, xfActive = false, xfProg = 1f,
            solidArtP = 1f, portDrawerP = 0f, isCoverCompact = false,
            matArtSide = 300f, solidFullSide = 412f, dualSide = 160f,
        )
        assertEquals(app.soniva.ui.Shape.L, exitMid.outgoingRadiusDp, 0.001f)
        assertEquals(0f, exitMid.outgoingFeatherWeight, 0.0001f)
        assertEquals(0.60f, exitMid.incomingArtSolidWeight, 0.001f)

        // 3) SoundCloud liked IDs, play-history payload, and per-service synced likes merge
        val ids = app.soniva.net.SoundCloud.parseLikedIdsJson("""{"collection":[101, 202, 0, -9]}""")
        assertEquals(setOf("sc:101", "sc:202"), ids)
        val pPlain = app.soniva.net.SoundCloud.buildPlayHistoryPayload("555123", "sc_radio")
        assertEquals("""{"track_urn":"soundcloud:tracks:555123"}""", pPlain)
        val pCtx = app.soniva.net.SoundCloud.buildPlayHistoryPayload("555123", "sc_pl:998877")
        assertEquals("""{"track_urn":"soundcloud:tracks:555123","context_urn":"soundcloud:playlists:998877"}""", pCtx)
        val merged = app.soniva.player.Player.mergeSyncedLikes(
            existing = setOf("yt_old_1", "sc:101"),
            ytLogged = true, ytFetched = null,
            scLogged = true, scFetched = emptySet(),
        )
        assertEquals(setOf("yt_old_1"), merged)
    }
}
