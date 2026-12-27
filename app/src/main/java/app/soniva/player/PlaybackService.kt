package app.soniva.player

import android.annotation.SuppressLint
import android.annotation.TargetApi
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.MediaMetadataRetriever
import android.media.RemoteControlClient
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.IBinder
import android.view.KeyEvent
import android.widget.RemoteViews
import app.soniva.MainActivity
import app.soniva.Prefs
import app.soniva.R
import app.soniva.discord.DiscordRpc
import app.soniva.model.Song
import app.soniva.ui.ImageLoader
import app.soniva.widget.JacketWidget

/** Foreground media service: notification, lock-screen / headset controls (MediaSession or RemoteControlClient), Discord presence. */
class PlaybackService : Service() {
    private var session: Any? = null       // MediaSession on 21+
    private var rcc: Any? = null           // RemoteControlClient on 14–20
    private var art: Bitmap? = null
    private var artFor: String? = null
    private var foreground = false
    private var noisyRegistered = false

    private val noisy = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) { if (i?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) Player.pause() }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        if (Build.VERSION.SDK_INT >= 26) Api26Notif.createChannel(nm())
        setupSession()
        startFg(build())
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!foreground && Player.isActive) startFg(build())
        intent?.action?.let { Player.handleCommand(it) }
        refresh()
        return START_NOT_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        if (Prefs.stopOnTaskKill || !Player.isPlaying) {
            Player.stop()
            stopSelfSafely()
        }
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        instance = null
        if (noisyRegistered) try { unregisterReceiver(noisy) } catch (_: Throwable) { }
        releaseSession()
        DiscordRpc.clear()
        JacketWidget.refresh(this)
        super.onDestroy()
    }

    private fun stopSelfSafely() {
        stopFg(true)
        stopSelf()
    }

    private fun startFg(n: Notification) {
        try {
            if (Build.VERSION.SDK_INT >= 29) Api29Service.startFg(this, NOTIF_ID, n)
            else startForeground(NOTIF_ID, n)
            foreground = true
        } catch (_: Throwable) {
            nm().notify(NOTIF_ID, n)
        }
    }

    @Suppress("DEPRECATION")
    private fun stopFg(remove: Boolean) {
        if (Build.VERSION.SDK_INT >= 24) Api24Service.stopFg(this, remove)
        else stopForeground(remove)
        foreground = false
    }

    private fun nm() = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    private fun pi(action: String, code: Int): PendingIntent {
        val i = Intent(this, MediaButtonReceiver::class.java).setAction(action)
        return PendingIntent.getBroadcast(this, code, i, piFlags())
    }

    private fun piFlags() = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0)

    @Suppress("DEPRECATION")
    private fun build(): Notification {
        val song = Player.current
        val title = song?.title ?: "Soniva"
        val text = song?.artistText ?: ""
        val playing = Player.isActive
        val content = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), piFlags())
        val b = if (Build.VERSION.SDK_INT >= 26) Api26Notif.builder(this, CHANNEL) else Notification.Builder(this)
        b.setSmallIcon(R.drawable.ic_stat_note)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(content)
            .setOngoing(playing)
            .setDeleteIntent(pi(Player.ACTION_STOP, 9))
        art?.let { b.setLargeIcon(it) }
        if (Build.VERSION.SDK_INT >= 16) {
            return Api16Notif.finish(b, playing, session,
                pi(Player.ACTION_PREV, 1), pi(Player.ACTION_TOGGLE, 2), pi(Player.ACTION_NEXT, 3))
        }
        val rv = RemoteViews(packageName, R.layout.notif_compact)
        rv.setTextViewText(R.id.n_title, title)
        rv.setTextViewText(R.id.n_text, text)
        if (art != null) rv.setImageViewBitmap(R.id.n_art, art) else rv.setImageViewResource(R.id.n_art, R.drawable.ic_launcher)
        rv.setImageViewResource(R.id.n_play, if (playing) R.drawable.ic_n_pause else R.drawable.ic_n_play)
        rv.setOnClickPendingIntent(R.id.n_prev, pi(Player.ACTION_PREV, 1))
        rv.setOnClickPendingIntent(R.id.n_play, pi(Player.ACTION_TOGGLE, 2))
        rv.setOnClickPendingIntent(R.id.n_next, pi(Player.ACTION_NEXT, 3))
        rv.setOnClickPendingIntent(R.id.n_close, pi(Player.ACTION_STOP, 4))
        b.setContent(rv)
        return b.notification
    }

    @Suppress("DEPRECATION")
    private fun setupSession() {
        if (Build.VERSION.SDK_INT >= 21) {
            val actPi = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), piFlags())
            session = Api21Media.create(this, actPi)
        } else {
            val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val cn = ComponentName(this, MediaButtonReceiver::class.java)
            am.registerMediaButtonEventReceiver(cn)
            val mbi = Intent(Intent.ACTION_MEDIA_BUTTON).setComponent(cn)
            val r = RemoteControlClient(PendingIntent.getBroadcast(this, 0, mbi, 0))
            r.setTransportControlFlags(
                RemoteControlClient.FLAG_KEY_MEDIA_PLAY or RemoteControlClient.FLAG_KEY_MEDIA_PAUSE or RemoteControlClient.FLAG_KEY_MEDIA_PLAY_PAUSE or
                    RemoteControlClient.FLAG_KEY_MEDIA_NEXT or RemoteControlClient.FLAG_KEY_MEDIA_PREVIOUS
            )
            am.registerRemoteControlClient(r)
            rcc = r
        }
    }

    @Suppress("DEPRECATION")
    private fun releaseSession() {
        if (Build.VERSION.SDK_INT >= 21) Api21Media.release(session)
        else {
            val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            (rcc as? RemoteControlClient)?.let { am.unregisterRemoteControlClient(it) }
            am.unregisterMediaButtonEventReceiver(ComponentName(this, MediaButtonReceiver::class.java))
        }
    }

    @Suppress("DEPRECATION")
    private fun updateSession() {
        val song = Player.current
        val st = Player.state
        if (Build.VERSION.SDK_INT >= 21) {
            Api21Media.update(session, song, st, art)
        } else {
            val r = rcc as? RemoteControlClient ?: return
            r.setPlaybackState(when (st) { PState.PLAYING -> RemoteControlClient.PLAYSTATE_PLAYING; PState.LOADING -> RemoteControlClient.PLAYSTATE_BUFFERING; PState.ERROR -> RemoteControlClient.PLAYSTATE_ERROR; else -> RemoteControlClient.PLAYSTATE_PAUSED })
            val ed = r.editMetadata(true)
            ed.putString(MediaMetadataRetriever.METADATA_KEY_TITLE, song?.title ?: "")
            ed.putString(MediaMetadataRetriever.METADATA_KEY_ARTIST, song?.artistText ?: "")
            ed.putString(MediaMetadataRetriever.METADATA_KEY_ALBUM, song?.album?.name ?: "")
            ed.putLong(MediaMetadataRetriever.METADATA_KEY_DURATION, Player.duration)
            art?.let { ed.putBitmap(RemoteControlClient.MetadataEditor.BITMAP_KEY_ARTWORK, it.copy(it.config ?: Bitmap.Config.ARGB_8888, false)) }
            ed.apply()
        }
    }

    private fun refresh() {
        val song = Player.current
        val url = song?.thumb
        if (url != null && url != artFor) {
            artFor = url; art = null
            ImageLoader.get(ImageLoader.sized(url, 512), 512) { b -> if (artFor == url) { art = b; refresh() } }
        }
        updateSession()
        val st = Player.state
        if (Player.isActive) {
            if (!noisyRegistered) {
                val f = IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
                if (Build.VERSION.SDK_INT >= 33) Api33Receiver.registerNotExported(this, noisy, f) else registerReceiver(noisy, f)
                noisyRegistered = true
            }
            startFg(build())
        } else {
            if (noisyRegistered) { try { unregisterReceiver(noisy) } catch (_: Throwable) { }; noisyRegistered = false }
            if (st == PState.IDLE || song == null) { stopSelfSafely(); return }
            if (foreground) stopFg(false)
            nm().notify(NOTIF_ID, build())
        }
        DiscordRpc.onPlayback()
        JacketWidget.refresh(this)
    }

    companion object {
        const val CHANNEL = "playback"
        const val NOTIF_ID = 42
        var instance: PlaybackService? = null
            private set

        fun ensureStarted(ctx: Context) {
            if (instance != null) { update(); return }
            val i = Intent(ctx, PlaybackService::class.java)
            try {
                if (Build.VERSION.SDK_INT >= 26) Api26Notif.startFgService(ctx, i) else ctx.startService(i)
            } catch (t: Throwable) { android.util.Log.w("Soniva", "service start failed", t) }
        }

        fun update() { instance?.refresh() ?: DiscordRpc.onPlayback() }

        fun stop(ctx: Context) {
            instance?.stopSelfSafely()
            (ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(NOTIF_ID)
            DiscordRpc.clear()
        }
    }
}

@TargetApi(16)
private object Api16Notif {
    @Suppress("DEPRECATION")
    fun finish(b: Notification.Builder, playing: Boolean, session: Any?, prev: PendingIntent, toggle: PendingIntent, next: PendingIntent): Notification {
        b.addAction(R.drawable.ic_n_prev, "前へ", prev)
        b.addAction(if (playing) R.drawable.ic_n_pause else R.drawable.ic_n_play, if (playing) "一時停止" else "再生", toggle)
        b.addAction(R.drawable.ic_n_next, "次へ", next)
        b.setPriority(Notification.PRIORITY_LOW)
        if (Build.VERSION.SDK_INT >= 17) Api17Notif.noWhen(b)
        if (Build.VERSION.SDK_INT >= 21) Api21Media.applyMediaStyle(b, session)
        return b.build()
    }
}

@TargetApi(17)
private object Api17Notif {
    fun noWhen(b: Notification.Builder) { b.setShowWhen(false) }
}

@TargetApi(21)
private object Api21Media {
    @Suppress("DEPRECATION")
    fun create(ctx: Context, activityPi: PendingIntent): MediaSession {
        val s = MediaSession(ctx, "Soniva")
        s.setCallback(object : MediaSession.Callback() {
            override fun onPlay() = Player.play()
            override fun onPause() = Player.pause()
            override fun onSkipToNext() = Player.next()
            override fun onSkipToPrevious() = Player.previous()
            override fun onSeekTo(pos: Long) = Player.seekTo(pos)
            override fun onStop() = Player.pause()
        })
        s.setFlags(MediaSession.FLAG_HANDLES_MEDIA_BUTTONS or MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS)
        s.setSessionActivity(activityPi)
        s.isActive = true
        return s
    }

    fun release(session: Any?) { (session as? MediaSession)?.release() }

    fun update(session: Any?, song: Song?, st: PState, art: Bitmap?) {
        val s = session as? MediaSession ?: return
        val md = MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, song?.title ?: "")
            .putString(MediaMetadata.METADATA_KEY_ARTIST, song?.artistText ?: "")
            .putString(MediaMetadata.METADATA_KEY_ALBUM, song?.album?.name ?: "")
            .putLong(MediaMetadata.METADATA_KEY_DURATION, Player.duration)
        art?.let { md.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, it) }
        s.setMetadata(md.build())
        val ps = when (st) { PState.PLAYING -> PlaybackState.STATE_PLAYING; PState.LOADING -> PlaybackState.STATE_BUFFERING; PState.PAUSED -> PlaybackState.STATE_PAUSED; PState.ERROR -> PlaybackState.STATE_ERROR; else -> PlaybackState.STATE_NONE }
        s.setPlaybackState(PlaybackState.Builder()
            .setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS or PlaybackState.ACTION_SEEK_TO or PlaybackState.ACTION_STOP)
            .setState(ps, Player.position, if (st == PState.PLAYING) 1f else 0f)
            .build())
    }

    @Suppress("DEPRECATION")
    fun applyMediaStyle(b: Notification.Builder, session: Any?) {
        b.setVisibility(Notification.VISIBILITY_PUBLIC)
        b.setCategory(Notification.CATEGORY_TRANSPORT)
        val style = Notification.MediaStyle().setShowActionsInCompactView(0, 1, 2)
        (session as? MediaSession)?.let { style.setMediaSession(it.sessionToken) }
        b.setStyle(style)
        b.setColor(0xFF6750A4.toInt())
    }
}

@TargetApi(24)
private object Api24Service {
    fun stopFg(s: Service, remove: Boolean) {
        s.stopForeground(if (remove) Service.STOP_FOREGROUND_REMOVE else Service.STOP_FOREGROUND_DETACH)
    }
}

@TargetApi(26)
private object Api26Notif {
    fun createChannel(nm: NotificationManager) {
        val ch = NotificationChannel(PlaybackService.CHANNEL, "再生中", NotificationManager.IMPORTANCE_LOW)
        ch.setShowBadge(false)
        nm.createNotificationChannel(ch)
    }
    fun builder(ctx: Context, ch: String) = Notification.Builder(ctx, ch)
    fun startFgService(ctx: Context, i: Intent) { ctx.startForegroundService(i) }
}

@TargetApi(29)
private object Api29Service {
    fun startFg(s: Service, id: Int, n: Notification) {
        s.startForeground(id, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
    }
}

@TargetApi(33)
private object Api33Receiver {
    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    fun registerNotExported(ctx: Context, r: BroadcastReceiver, f: IntentFilter) {
        ctx.registerReceiver(r, f, Context.RECEIVER_NOT_EXPORTED)
    }
}

/** Headset / lock-screen media buttons and notification actions. */
class MediaButtonReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_MEDIA_BUTTON) {
            @Suppress("DEPRECATION")
            val ev = intent.getParcelableExtra<KeyEvent>(Intent.EXTRA_KEY_EVENT) ?: return
            if (ev.action != KeyEvent.ACTION_DOWN) return
            when (ev.keyCode) {
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_HEADSETHOOK -> Player.toggle()
                KeyEvent.KEYCODE_MEDIA_PLAY -> Player.play()
                KeyEvent.KEYCODE_MEDIA_PAUSE -> Player.pause()
                KeyEvent.KEYCODE_MEDIA_NEXT -> Player.next()
                KeyEvent.KEYCODE_MEDIA_PREVIOUS -> Player.previous()
                KeyEvent.KEYCODE_MEDIA_STOP -> Player.pause()
            }
            return
        }
        if (Player.queue.isEmpty()) Player.restore()
        if (intent.action == Player.ACTION_TOGGLE && Player.current == null) {
            try {
                context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
            } catch (_: Throwable) { }
            return
        }
        Player.handleCommand(intent.action)
    }
}
