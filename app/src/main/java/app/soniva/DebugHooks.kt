package app.soniva

import android.app.Activity
import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.os.Bundle
import android.util.Log
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.ScrollView
import android.widget.TextView
import app.soniva.player.Player

/**
 * Debug-only UI automation (disabled automatically in release builds where FLAG_DEBUGGABLE == 0).
 */
object DebugHooks {
    private var current: Activity? = null

    fun install(application: Application) {
        if (application.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE == 0) return
        application.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(a: Activity) { current = a }
            override fun onActivityPaused(a: Activity) { if (current === a) current = null }
            override fun onActivityCreated(a: Activity, b: Bundle?) {}
            override fun onActivityStarted(a: Activity) {}
            override fun onActivityStopped(a: Activity) {}
            override fun onActivitySaveInstanceState(a: Activity, b: Bundle) {}
            override fun onActivityDestroyed(a: Activity) {}
        })
        val r = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                val a = current ?: return
                val root = a.window.decorView
                if (i.hasExtra("state")) {
                    Log.i("SonivaDebug", "player state=${Player.state} pos=${Player.position} dur=${Player.duration} idx=${Player.index}/${Player.queue.size} title=${Player.current?.title} err=${Player.error}")
                }
                if (i.getBooleanExtra("probe_badges", false)) {
                    App.io.execute {
                        val out = app.soniva.net.YTM.probeBadgesDebug()
                        out.lineSequence().filter { it.isNotBlank() }.forEach { line ->
                            Log.i("SonivaDebug", "BADGE_PROBE: $line")
                        }
                    }
                }
                if (i.hasExtra("expand") && a is MainActivity) {
                    if (i.getBooleanExtra("expand", true)) a.expandPlayer() else a.collapsePlayer()
                }
                if (i.hasExtra("seek")) {
                    Player.seekTo(i.getIntExtra("seek", 0).toLong())
                }
                i.getStringExtra("search")?.let { q ->
                    val ed = findEdit(root)
                    if (ed != null) {
                        ed.setText(q)
                        ed.onEditorAction(EditorInfo.IME_ACTION_SEARCH)
                    }
                }
                i.getStringExtra("more")?.let { t ->
                    val v = find(root, t)
                    val target = generateSequence(v) { it.parent as? View }.firstOrNull { it.isLongClickable }
                    Log.i("SonivaDebug", "more '$t' -> ${target?.javaClass?.simpleName}")
                    target?.performLongClick()
                }
                i.getStringExtra("click")?.let { t ->
                    val v = find(root, t)
                    val target = generateSequence(v) { it.parent as? View }.firstOrNull { it.isClickable }
                    Log.i("SonivaDebug", "click '$t' -> ${target?.javaClass?.simpleName}")
                    target?.performClick()
                }
                if (i.hasExtra("scroll")) {
                    val dy = i.getIntExtra("scroll", 0)
                    visibleScrolls(root).forEach { it.smoothScrollBy(0, dy) }
                }
            }
        }
        if (App.sdk >= 33) application.registerReceiver(r, IntentFilter("app.soniva.DEBUG"), Context.RECEIVER_EXPORTED)
        else application.registerReceiver(r, IntentFilter("app.soniva.DEBUG"))
    }

    private fun findEdit(v: View): EditText? {
        if (!v.isShown) return null
        if (v is EditText) return v
        if (v is ViewGroup) for (k in 0 until v.childCount) findEdit(v.getChildAt(k))?.let { return it }
        return null
    }

    private fun find(v: View, t: String): View? {
        if (!v.isShown) return null
        if (v is ViewGroup) for (k in v.childCount - 1 downTo 0) find(v.getChildAt(k), t)?.let { return it }
        if (v is TextView && v.text?.toString()?.contains(t) == true) return v
        return null
    }

    private fun visibleScrolls(v: View): List<ScrollView> {
        val out = ArrayList<ScrollView>()
        fun walk(x: View) {
            if (!x.isShown) return
            if (x is ScrollView) out.add(x)
            if (x is ViewGroup) for (k in 0 until x.childCount) walk(x.getChildAt(k))
        }
        walk(v)
        return out
    }
}
