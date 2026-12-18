package top.niunaijun.blackboxa.nexus

/*
 * NEXUS SESSIONS - futuristic multi-session manager for the NewBlackbox engine.
 *
 *  - Engine clones:  BlackBoxCore.installPackageAsUser(pkg, userId) / launchApk(pkg, userId)
 *  - Real packages:  any installed app or clone APK, started with Shizuku (am start --display N)
 *  - Live view:      every "real package" session runs on its own VirtualDisplay and its
 *                    picture is drawn in the card (low refresh is fine, it is the real screen)
 *  - Shizuku:        official API, detected automatically (binder listeners)
 *
 * Put this file in: app/src/main/java/top/niunaijun/blackboxa/nexus/Nexus.kt
 */

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.SurfaceTexture
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.view.animation.AlphaAnimation
import android.view.animation.Animation
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import rikka.shizuku.Shizuku
import top.niunaijun.blackbox.BlackBoxCore
import java.util.concurrent.Executors

// =====================================================================================
// THEMES
// =====================================================================================
class NTheme(
    val name: String, val light: Boolean,
    val bg1: String, val bg2: String, val card: String, val stroke: String,
    val accent: String, val accent2: String, val text: String, val sub: String,
    val ok: String, val warn: String
)

val THEMES = listOf(
    NTheme("Neon Cyan", false, "#05070F", "#0B1226", "#141B2E", "#1D5E78", "#00E5FF", "#7C4DFF", "#EAF2FF", "#8A97B5", "#00FF9C", "#FFC400"),
    NTheme("Nebula", false, "#0D0517", "#1C0B33", "#251239", "#5E2BB8", "#C77DFF", "#FF4FD8", "#F6EEFF", "#A895C7", "#5CFFB0", "#FFD166"),
    NTheme("Matrix", false, "#030A05", "#08150C", "#0D1F13", "#14803D", "#39FF14", "#00C2A8", "#E6FFEA", "#7FB08A", "#39FF14", "#E6FF00"),
    NTheme("Sunset", false, "#140806", "#2A0F12", "#35161A", "#A9422F", "#FF7A45", "#FF3D81", "#FFF1EA", "#C99A8E", "#7CFFB2", "#FFC857"),
    NTheme("Frost", true, "#F1F5FF", "#DCE6FF", "#FFFFFF", "#C9D6F7", "#3B6EFF", "#8A5CFF", "#0E1530", "#5C6B8F", "#00A86B", "#D98A00")
)

// =====================================================================================
// UI HELPERS
// =====================================================================================
var density = 1f
fun dp(v: Int): Int = (v * density + 0.5f).toInt()
fun clr(hex: String): Int = Color.parseColor(hex)
fun alphaHex(hex: String, aa: String): String = "#" + aa + hex.substring(1)

fun rect(fill: String, r: Int, stroke: String? = null, sw: Int = 1): GradientDrawable =
    GradientDrawable().apply {
        setColor(clr(fill)); cornerRadius = dp(r).toFloat()
        if (stroke != null) setStroke(dp(sw), clr(stroke))
    }

fun grad(c1: String, c2: String, r: Int): GradientDrawable =
    GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(clr(c1), clr(c2))).apply {
        cornerRadius = dp(r).toFloat()
    }

fun tview(ctx: Context, text: String, size: Float, color: String, bold: Boolean = false): TextView =
    TextView(ctx).apply {
        this.text = text; textSize = size; setTextColor(clr(color))
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

fun lp(w: Int, h: Int, l: Int = 0, t: Int = 0, r: Int = 0, b: Int = 0, wt: Float = 0f): LinearLayout.LayoutParams =
    LinearLayout.LayoutParams(w, h, wt).apply { setMargins(dp(l), dp(t), dp(r), dp(b)) }

fun pressable(v: View, fn: (View) -> Unit) {
    v.setOnTouchListener { view, e ->
        when (e.action) {
            MotionEvent.ACTION_DOWN -> view.animate().scaleX(0.95f).scaleY(0.95f).setDuration(90).start()
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> view.animate().scaleX(1f).scaleY(1f).setDuration(140).start()
        }
        false
    }
    v.setOnClickListener { fn(it) }
}

fun enter(v: View, k: Int) {
    v.alpha = 0f; v.translationY = dp(26).toFloat()
    v.animate().alpha(1f).translationY(0f).setDuration(420).setStartDelay(k * 70L)
        .setInterpolator(DecelerateInterpolator()).start()
}

fun pulse(v: View, ms: Long) {
    val a = AlphaAnimation(1f, 0.2f)
    a.duration = ms; a.repeatCount = Animation.INFINITE; a.repeatMode = Animation.REVERSE
    v.startAnimation(a)
}

fun nowSec(): Long = System.currentTimeMillis() / 1000

fun fmtTime(t: Long): String {
    val h = t / 3600; val m = (t % 3600) / 60; val s = t % 60
    return if (h > 0) String.format("%d:%02d:%02d", h, m, s) else String.format("%02d:%02d", m, s)
}

// =====================================================================================
// MODEL + STORAGE
// =====================================================================================
enum class St { IDLE, CONNECTING, ONLINE }

class CardUi(val status: TextView, val dot: View, val preview: FrameLayout, val badge: TextView) {
    var shown: St? = null
}

class Session(var name: String, var pkg: String, var userId: Int, var box: Boolean) {
    var st = St.IDLE
    var since = 0L
    var t0 = 0L
    var vd: VirtualDisplay? = null
    var dummy: ImageReader? = null
    var displayId = -1
    var ui: CardUi? = null
}

object Store {
    private lateinit var sp: SharedPreferences
    var theme = 0
    var live = false
    val sessions = ArrayList<Session>()

    fun init(ctx: Context) {
        if (::sp.isInitialized) return
        sp = ctx.getSharedPreferences("nexus", 0)
        theme = sp.getInt("theme", 0).coerceIn(0, THEMES.size - 1)
        live = sp.getBoolean("live", false)
        (sp.getString("list", "") ?: "").split(";").filter { it.isNotBlank() }.forEach {
            val p = it.split("|")
            if (p.size >= 4) sessions.add(Session(p[0], p[1], p[2].toIntOrNull() ?: 0, p[3] == "1"))
        }
    }

    fun save() {
        val list = sessions.joinToString(";") {
            it.name.replace(";", "").replace("|", "") + "|" + it.pkg + "|" + it.userId + "|" + (if (it.box) "1" else "0")
        }
        sp.edit().putInt("theme", theme).putBoolean("live", live).putString("list", list).apply()
    }
}

// =====================================================================================
// SHIZUKU (official API, detected automatically through binder listeners)
// =====================================================================================
object Shell {
    var running = false      // Shizuku service is alive
    var ready = false        // alive AND this app has permission
    var onChange: (() -> Unit)? = null
    val log = ArrayList<String>()
    private var started = false
    private var asked = false
    private val REQ = 4711
    private val exec = Executors.newCachedThreadPool()
    private val main = Handler(Looper.getMainLooper())

    fun init() {
        if (started) return
        started = true
        try {
            Shizuku.addBinderReceivedListenerSticky(Shizuku.OnBinderReceivedListener { refresh(true) })
            Shizuku.addBinderDeadListener(Shizuku.OnBinderDeadListener {
                running = false; ready = false; asked = false; notifyChange()
            })
            Shizuku.addRequestPermissionResultListener(Shizuku.OnRequestPermissionResultListener { _, result ->
                ready = result == PackageManager.PERMISSION_GRANTED
                notifyChange()
            })
        } catch (t: Throwable) {
            addLog("Shizuku init failed: " + t)
        }
        refresh(true)
    }

    fun refresh(askPermission: Boolean) {
        try {
            running = Shizuku.pingBinder()
            if (!running) { ready = false; notifyChange(); return }
            ready = Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
            if (!ready && askPermission && !asked) {
                asked = true
                Shizuku.requestPermission(REQ)
            }
        } catch (t: Throwable) {
            running = false; ready = false
            addLog("refresh failed: " + t)
        }
        notifyChange()
    }

    fun askAgain() { asked = false; refresh(true) }

    private fun notifyChange() { main.post { onChange?.invoke() } }

    fun addLog(s: String) {
        synchronized(log) { log.add(s); if (log.size > 14) log.removeAt(0) }
    }

    /** Runs a command with shell rights. cb is called on the main thread. */
    fun run(cmd: String, cb: (Boolean, String) -> Unit) {
        if (!ready) { cb(false, "Shizuku not ready"); return }
        exec.execute {
            var ok = false
            var out: String
            try {
                val m = Shizuku::class.java.getDeclaredMethod(
                    "newProcess", Array<String>::class.java, Array<String>::class.java, String::class.java
                )
                m.isAccessible = true
                val p = m.invoke(null, arrayOf("sh", "-c", cmd), null, null) as Process
                val o = p.inputStream.bufferedReader().readText()
                val e = p.errorStream.bufferedReader().readText()
                val code = p.waitFor()
                out = (o + e).trim()
                ok = code == 0
            } catch (t: Throwable) {
                out = "exec failed: " + (t.cause ?: t)
            }
            addLog("> " + cmd.take(160) + "\n" + out.take(300))
            val res = out
            val good = ok
            main.post { cb(good, res) }
        }
    }
}

// =====================================================================================
// ENGINE (NewBlackbox). Only the calls that exist in the engine's documented API.
// =====================================================================================
object Engine {
    private fun ensureUser(userId: Int) {
        try {
            val core = BlackBoxCore.get()
            val um = core.javaClass.getMethod("getBUserManager").invoke(core) ?: return
            for (n in listOf("createUserIfNotExist", "createUser")) {
                try {
                    um.javaClass.getMethod(n, Int::class.javaPrimitiveType).invoke(um, userId)
                    return
                } catch (_: Throwable) {
                }
            }
        } catch (_: Throwable) {
        }
    }

    fun install(pkg: String, userId: Int): String = try {
        ensureUser(userId)
        val r = BlackBoxCore.get().installPackageAsUser(pkg, userId)
        "Clone install: " + r
    } catch (t: Throwable) {
        "Clone install failed: " + t
    }

    fun launch(pkg: String, userId: Int): Boolean = try {
        BlackBoxCore.get().launchApk(pkg, userId)
        true
    } catch (t: Throwable) {
        Shell.addLog("launchApk failed: " + t)
        false
    }
}

// =====================================================================================
// ACTIVITY
// =====================================================================================
class NexusActivity : Activity() {

    private val VW = 800
    private val VH = 576
    private val VDPI = 240

    private val handler = Handler(Looper.getMainLooper())
    private var alive = true
    private var tab = 1               // 0 Dashboard, 1 Sessions, 2 About
    private var query = ""
    private var gridBox: LinearLayout? = null
    private var batchTv: TextView? = null
    private var polling = false
    private var failedPolls = 0
    private var ticks = 0

    private fun theme(): NTheme = THEMES[Store.theme]
    private fun toast(m: String) = Toast.makeText(this, m, Toast.LENGTH_SHORT).show()
    private fun postMs(ms: Long, fn: () -> Unit) {
        handler.postDelayed({ if (alive && !isFinishing) fn() }, ms)
    }

    // ---------------------------------------------------------------- lifecycle
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        density = resources.displayMetrics.density
        Store.init(this)
        Shell.onChange = { if (alive && tab == 0) render(false) }
        Shell.init()
        render(true)
        postMs(1000) { tick() }
    }

    override fun onResume() {
        super.onResume()
        Shell.refresh(false)
    }

    override fun onDestroy() {
        alive = false
        Shell.onChange = null
        Store.sessions.forEach { releaseDisplay(it) }
        super.onDestroy()
    }

    private fun tick() {
        ticks++
        Store.sessions.forEach { refreshStatus(it) }
        if (ticks % 3 == 0) poll()
        postMs(1000) { tick() }
    }

    // ---------------------------------------------------------------- virtual displays (live view)
    private fun ensureDisplay(s: Session) {
        if (s.vd != null) return
        val dm = getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
        val reader = ImageReader.newInstance(VW, VH, PixelFormat.RGBA_8888, 2)
        // flags: PUBLIC (1) + OWN_CONTENT_ONLY (8)
        val vd = dm.createVirtualDisplay("nexus-" + s.pkg, VW, VH, VDPI, reader.surface, 9)
        s.dummy = reader; s.vd = vd; s.displayId = vd.display.displayId
    }

    private fun releaseDisplay(s: Session) {
        try { s.vd?.release() } catch (_: Throwable) {}
        try { s.dummy?.close() } catch (_: Throwable) {}
        s.vd = null; s.dummy = null; s.displayId = -1
    }

    // ---------------------------------------------------------------- session logic
    private fun counts(): Triple<Int, Int, Int> {
        val l = Store.sessions
        return Triple(l.size, l.count { it.st == St.ONLINE }, l.count { it.st == St.CONNECTING })
    }

    private fun batchText(): String {
        val (n, _, cn) = counts()
        return if (cn > 0) "Processing · ${n - cn} / $n processed" else "Batch complete · $n / $n processed"
    }

    private fun changed() {
        Store.save()
        if (tab == 0) render(false)
        else {
            Store.sessions.forEach { refreshStatus(it) }
            batchTv?.text = batchText()
        }
    }

    private fun start(s: Session) {
        if (s.st != St.IDLE) return
        if (!s.box && !Shell.ready) { toast("Allow Shizuku first (Dashboard)"); return }
        s.st = St.CONNECTING; s.t0 = nowSec(); changed()
        if (s.box) {
            if (!Engine.launch(s.pkg, s.userId)) {
                s.st = St.IDLE; toast("Launch failed. Is the clone installed? See About > log"); changed(); return
            }
            postMs(2500) {
                if (s.st == St.CONNECTING) { s.st = St.ONLINE; s.since = nowSec(); changed() }
            }
        } else {
            var disp = ""
            if (Store.live) {
                try { ensureDisplay(s); disp = " --display " + s.displayId }
                catch (t: Throwable) { toast("Live view failed: " + t.message) }
            }
            val cmd = "C=\$(cmd package resolve-activity --brief -c android.intent.category.LAUNCHER " + s.pkg +
                " | tail -n 1); am start" + disp + " -f 0x10000000 -n \$C"
            Shell.run(cmd) { ok, out ->
                if (!ok || out.contains("Error")) {
                    s.st = St.IDLE
                    toast("Start failed: " + (out.lines().firstOrNull() ?: "?"))
                    changed()
                }
            }
        }
    }

    private fun stop(s: Session) {
        s.st = St.IDLE
        if (s.box) {
            if (Shell.ready) {
                Shell.run("pkill -f '" + packageName + ":p'") { _, _ -> }
                Store.sessions.filter { it.box }.forEach { it.st = St.IDLE }
                toast("Engine clones stop together")
            } else toast("Stopping engine clones needs Shizuku")
        } else if (Shell.ready) {
            Shell.run("am force-stop " + s.pkg) { _, _ -> }
        }
        changed()
    }

    private fun startAll() {
        var k = 0
        Store.sessions.filter { it.st == St.IDLE }.forEach { s ->
            postMs(k * 1500L) { start(s) }
            k++
        }
    }

    private fun stopAll() {
        val real = Store.sessions.filter { !it.box }.map { it.pkg }.distinct()
        Store.sessions.forEach { it.st = St.IDLE }
        if (Shell.ready) {
            if (real.isNotEmpty()) Shell.run("for p in " + real.joinToString(" ") + "; do am force-stop \$p; done") { _, _ -> }
            if (Store.sessions.any { it.box }) Shell.run("pkill -f '" + packageName + ":p'") { _, _ -> }
        }
        changed()
    }

    /** Real status: ask the system which processes are running. */
    private fun poll() {
        if (!Shell.ready || polling || Store.sessions.isEmpty()) return
        val pk = Store.sessions.filter { !it.box }.map { it.pkg }.distinct()
        val sb = StringBuilder()
        if (pk.isNotEmpty())
            sb.append("for p in " + pk.joinToString(" ") + "; do echo \"R:\$p:\$(pidof \$p)\"; done; ")
        sb.append("echo \"B:\$(ps -A | grep -c '" + packageName + ":p')\"")
        polling = true
        Shell.run(sb.toString()) { ok, out ->
            polling = false
            if (!ok && !out.contains("R:") && !out.contains("B:")) {
                failedPolls++
                return@run
            }
            failedPolls = 0
            val running = HashSet<String>()
            var boxCount = 0
            val rx = Regex("^R:([\\w.]+):(\\d+)")
            out.lines().forEach { l ->
                val m = rx.find(l.trim())
                if (m != null) running.add(m.groupValues[1])
                else if (l.trim().startsWith("B:")) boxCount = l.trim().substring(2).trim().toIntOrNull() ?: 0
            }
            var any = false
            Store.sessions.forEach { s ->
                if (s.box) {
                    if (s.st == St.ONLINE && boxCount == 0) { s.st = St.IDLE; any = true }
                } else {
                    val r = running.contains(s.pkg)
                    if (r && s.st != St.ONLINE) { s.st = St.ONLINE; s.since = nowSec(); any = true }
                    else if (!r && s.st == St.ONLINE) { s.st = St.IDLE; any = true }
                    else if (!r && s.st == St.CONNECTING && nowSec() - s.t0 > 60) {
                        s.st = St.IDLE; any = true; toast("Could not start " + s.name)
                    }
                }
            }
            if (any) changed()
        }
    }

    // ---------------------------------------------------------------- adding sessions
    private fun installedApps(): List<Pair<String, String>> {
        val pm = packageManager
        return pm.getInstalledApplications(0)
            .filter { it.packageName != packageName && pm.getLaunchIntentForPackage(it.packageName) != null }
            .map { Pair(it.loadLabel(pm).toString(), it.packageName) }
            .sortedBy { it.first.lowercase() }
    }

    private fun addSession(label: String, pkg: String, box: Boolean, rerender: Boolean = true) {
        val uid = if (box) (Store.sessions.filter { it.box && it.pkg == pkg }.maxOfOrNull { it.userId }?.plus(1) ?: 0) else 0
        Store.sessions.add(Session(label + " " + (Store.sessions.size + 1), pkg, uid, box))
        Store.save()
        if (rerender) render(false)
        if (box) Thread {
            val msg = Engine.install(pkg, uid)
            Shell.addLog(msg)
            runOnUiThread { toast(msg.take(120)) }
        }.start()
    }

    private fun pickApp(box: Boolean) {
        val list = installedApps()
        val labels = list.map { it.first + "\n" + it.second }.toTypedArray()
        AlertDialog.Builder(this).setTitle("Choose app").setItems(labels) { _, i ->
            addSession(list[i].first, list[i].second, box)
        }.show()
    }

    private fun detectRoblox() {
        val known = listOf("free.noka9", "com.asahi.clienb")
        var n = 0
        installedApps().filter {
            it.first.lowercase().contains("roblox") || it.second.lowercase().contains("roblox") || it.second in known
        }.forEach { a ->
            if (Store.sessions.none { !it.box && it.pkg == a.second }) {
                addSession(a.first, a.second, false, false); n++
            }
        }
        toast("$n Roblox app(s) added")
        render(false)
    }

    private fun addDialog() {
        val opts = arrayOf("Engine clone of an installed app", "Installed app / clone APK (live view)", "Auto-detect Roblox apps")
        AlertDialog.Builder(this).setTitle("Add session").setItems(opts) { _, i ->
            when (i) { 0 -> pickApp(true); 1 -> pickApp(false); else -> detectRoblox() }
        }.show()
    }

    private fun renameDialog(s: Session) {
        val e = EditText(this); e.setText(s.name); e.setSingleLine(true)
        val box = LinearLayout(this); box.setPadding(dp(22), dp(10), dp(22), 0); box.addView(e, MATCH, WRAP)
        AlertDialog.Builder(this).setTitle("Rename").setView(box)
            .setPositiveButton("Save") { _, _ ->
                val n = e.text.toString().trim()
                if (n.isNotEmpty()) { s.name = n; Store.save(); render(false) }
            }.setNegativeButton("Cancel", null).show()
    }

    private fun menu(anchor: View, s: Session) {
        val pm = PopupMenu(this, anchor)
        pm.menu.add(if (s.st == St.IDLE) "Start" else "Stop")
        pm.menu.add("Restart"); pm.menu.add("Rename"); pm.menu.add("Remove")
        pm.setOnMenuItemClickListener { item ->
            when (item.title.toString()) {
                "Start" -> start(s)
                "Stop" -> stop(s)
                "Restart" -> { stop(s); postMs(1500) { start(s) } }
                "Rename" -> renameDialog(s)
                "Remove" -> {
                    if (s.st != St.IDLE) stop(s)
                    releaseDisplay(s); Store.sessions.remove(s); Store.save(); render(false)
                }
            }
            true
        }
        pm.show()
    }

    // ---------------------------------------------------------------- status refresh
    private fun refreshStatus(s: Session) {
        val u = s.ui ?: return
        val T = theme()
        val color: String
        val txt: String
        when (s.st) {
            St.ONLINE -> {
                color = T.ok
                txt = if (s.box && !Shell.ready) "Launched" else "Online · " + fmtTime(nowSec() - s.since)
            }
            St.CONNECTING -> { color = T.warn; txt = "Connecting…" }
            else -> { color = T.sub; txt = "Idle" }
        }
        u.status.text = txt; u.status.setTextColor(clr(color))
        if (u.shown != s.st) {
            u.shown = s.st
            u.dot.background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(clr(color)) }
            u.dot.clearAnimation()
            if (s.st == St.CONNECTING) pulse(u.dot, 450) else if (s.st == St.ONLINE) pulse(u.dot, 1400)
            u.preview.animate().alpha(if (s.st == St.IDLE) 0.55f else 1f).setDuration(300).start()
            u.badge.visibility = if (s.st == St.ONLINE && !s.box) View.VISIBLE else View.GONE
        }
    }

    // ---------------------------------------------------------------- card
    private fun card(s: Session, T: NTheme, k: Int, animate: Boolean): View {
        val c = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rect(T.card, 18, T.stroke, 1)
            setPadding(dp(12), dp(8), dp(12), dp(12))
        }
        val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        head.addView(tview(this, s.name, 13f, T.sub).apply { setSingleLine(true) }, lp(0, WRAP, wt = 1f))
        val dots = tview(this, "⋮", 22f, T.sub).apply { setPadding(dp(10), 0, dp(2), 0) }
        dots.setOnClickListener { menu(it, s) }
        head.addView(dots)
        c.addView(head)
        c.addView(tview(this, if (s.box) "Engine clone #" + s.userId else "Roblox", 19f, T.text, true), lp(WRAP, WRAP, b = 8))

        val preview = FrameLayout(this)
        preview.background = grad(alphaHex(T.accent2, "CC"), alphaHex(T.accent, "CC"), 12)
        preview.clipToOutline = true

        if (Store.live && Shell.ready && !s.box) {
            val tex = TextureView(this)
            tex.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                    try {
                        ensureDisplay(s)
                        st.setDefaultBufferSize(VW, VH)
                        s.vd?.surface = Surface(st)
                    } catch (t: Throwable) { toast("Live view: " + t.message) }
                }
                override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {}
                override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                    try { s.dummy?.let { s.vd?.surface = it.surface } } catch (_: Throwable) {}
                    return true
                }
                override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
            }
            preview.addView(tex, FrameLayout.LayoutParams(MATCH, MATCH))
        } else {
            preview.addView(tview(this, "🎮", 34f, "#FFFFFF").apply { gravity = Gravity.CENTER }, FrameLayout.LayoutParams(MATCH, MATCH))
        }
        preview.addView(
            tview(this, s.pkg, 9f, "#FFFFFF").apply { setPadding(dp(8), 0, dp(8), dp(6)); setSingleLine(true) },
            FrameLayout.LayoutParams(MATCH, WRAP, Gravity.BOTTOM)
        )
        val badge = tview(this, " LIVE ", 9f, "#FFFFFF", true).apply { background = rect("#E5173F", 6); visibility = View.GONE }
        preview.addView(badge, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.TOP or Gravity.END).apply { setMargins(0, dp(8), dp(8), 0) })
        c.addView(preview, lp(MATCH, dp(112)))

        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val dot = View(this)
        row.addView(dot, lp(dp(8), dp(8), r = 8))
        val st = tview(this, "Idle", 13f, T.sub)
        row.addView(st)
        c.addView(row, lp(MATCH, WRAP, t = 10))

        s.ui = CardUi(st, dot, preview, badge)
        refreshStatus(s)
        pressable(c) {
            when (s.st) {
                St.IDLE -> start(s)
                St.CONNECTING -> toast("Connecting…")
                St.ONLINE -> toast("Tap ⋮ for options")
            }
        }
        if (animate) enter(c, k)
        return c
    }

    // ---------------------------------------------------------------- pages
    private fun visible(): List<Session> {
        val q = query.lowercase()
        return Store.sessions.filter { q.isEmpty() || it.name.lowercase().contains(q) || it.pkg.lowercase().contains(q) }
    }

    private fun renderGrid(animate: Boolean) {
        val box = gridBox ?: return
        val T = theme()
        box.removeAllViews()
        Store.sessions.forEach { it.ui = null }
        val list = visible()
        if (list.isEmpty()) box.addView(tview(this, "No sessions yet. Tap + to add one.", 14f, T.sub))
        var k = 0
        var i = 0
        while (i < list.size) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            for (j in 0..1) {
                val s = list.getOrNull(i + j)
                val lpar = lp(0, WRAP, if (j == 0) 0 else 6, 0, if (j == 0) 6 else 0, 12, 1f)
                if (s != null) { k++; row.addView(card(s, T, k, animate), lpar) } else row.addView(View(this), lpar)
            }
            box.addView(row)
            i += 2
        }
    }

    private fun pageSessions(T: NTheme, animate: Boolean): View {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(14), dp(16), 0) }
        col.addView(tview(this, "Sessions", 30f, T.text, true))
        col.addView(tview(this, Store.sessions.size.toString() + " sessions", 13f, T.sub), lp(WRAP, WRAP, b = 10))

        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            background = rect(T.card, 26, T.accent, 1); setPadding(dp(16), dp(2), dp(16), dp(2))
        }
        bar.addView(tview(this, "🔍", 15f, T.text))
        val et = EditText(this).apply {
            hint = "Search sessions"; setHintTextColor(clr(T.sub)); setTextColor(clr(T.text))
            textSize = 15f; setSingleLine(true); setBackgroundColor(0); setText(query)
            addTextChangedListener(object : android.text.TextWatcher {
                override fun afterTextChanged(e: android.text.Editable?) { query = e?.toString() ?: ""; renderGrid(false) }
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            })
        }
        bar.addView(et, lp(0, WRAP, l = 8, wt = 1f))
        col.addView(bar, lp(MATCH, WRAP, b = 12))

        batchTv = tview(this, batchText(), 14f, T.sub)
        col.addView(batchTv, lp(WRAP, WRAP, l = 2, b = 10))

        val sv = ScrollView(this).apply { isVerticalScrollBarEnabled = false }
        gridBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(2), 0, dp(100)) }
        sv.addView(gridBox)
        col.addView(sv, lp(MATCH, 0, wt = 1f))
        renderGrid(animate)
        return col
    }

    private fun statCard(label: String, value: Int, color: String, T: NTheme): View =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rect(T.card, 18, T.stroke, 1); setPadding(dp(16), dp(14), dp(16), dp(14))
            addView(tview(context, label, 12f, T.sub))
            addView(tview(context, value.toString(), 30f, color, true))
        }

    private fun pill(text: String, T: NTheme, filled: Boolean, fn: () -> Unit): TextView =
        tview(this, text, 14f, if (filled) "#FFFFFF" else T.accent, true).apply {
            gravity = Gravity.CENTER; setPadding(dp(12), dp(14), dp(12), dp(14))
            background = if (filled) grad(T.accent, T.accent2, 16) else rect(T.card, 16, T.accent, 1)
            pressable(this) { fn() }
        }

    private fun pageDash(T: NTheme, animate: Boolean): View {
        val sv = ScrollView(this).apply { isVerticalScrollBarEnabled = false }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(14), dp(16), dp(20)) }
        sv.addView(col)
        val (n, on, cn) = counts()
        col.addView(tview(this, "Dashboard", 30f, T.text, true))
        col.addView(tview(this, "Control center", 13f, T.sub), lp(WRAP, WRAP, b = 12))

        // Shizuku status (auto-detected)
        val good = Shell.ready
        val msg = when {
            Shell.ready -> "Shizuku detected · permission granted"
            Shell.running -> "Shizuku running · allow this app"
            else -> "Waiting for Shizuku… (start it, detected automatically)"
        }
        val sc = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            background = rect(T.card, 18, if (good) T.ok else T.warn, 1); setPadding(dp(16), dp(10), dp(10), dp(10))
        }
        val sd = View(this).apply { background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(clr(if (good) T.ok else T.warn)) } }
        sc.addView(sd, lp(dp(10), dp(10), r = 10))
        sc.addView(tview(this, msg, 13f, T.text, true), lp(0, WRAP, wt = 1f))
        if (!good) {
            val b = tview(this, "Allow", 13f, T.accent, true).apply { setPadding(dp(14), dp(8), dp(14), dp(8)) }
            pressable(b) { Shell.askAgain() }
            sc.addView(b)
        }
        col.addView(sc, lp(MATCH, WRAP, b = 12))

        val hero = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; background = grad(T.accent, T.accent2, 24); setPadding(dp(22), dp(20), dp(22), dp(20))
        }
        hero.addView(tview(this, "ONLINE NOW", 11f, "#CCFFFFFF", true))
        hero.addView(tview(this, "$on / $n", 46f, "#FFFFFF", true))
        hero.addView(tview(this, "$cn connecting · ${n - on - cn} idle", 13f, "#E6FFFFFF"))
        col.addView(hero, lp(MATCH, WRAP, b = 12))
        if (animate) enter(hero, 0)

        val r1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        r1.addView(statCard("Total", n, T.text, T), lp(0, WRAP, r = 6, b = 12, wt = 1f))
        r1.addView(statCard("Online", on, T.ok, T), lp(0, WRAP, l = 6, b = 12, wt = 1f))
        val r2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        r2.addView(statCard("Connecting", cn, T.warn, T), lp(0, WRAP, r = 6, b = 12, wt = 1f))
        r2.addView(statCard("Idle", n - on - cn, T.sub, T), lp(0, WRAP, l = 6, b = 12, wt = 1f))
        col.addView(r1); col.addView(r2)
        if (animate) { enter(r1, 1); enter(r2, 2) }

        val b1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        b1.addView(pill("▶  Start all", T, true) { startAll() }, lp(0, WRAP, r = 6, wt = 1f))
        b1.addView(pill("■  Stop all", T, false) { stopAll() }, lp(0, WRAP, l = 6, wt = 1f))
        col.addView(b1, lp(MATCH, WRAP, t = 4, b = 10))
        val b2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        b2.addView(pill("＋  Add session", T, false) { addDialog() }, lp(0, WRAP, r = 6, wt = 1f))
        b2.addView(pill(if (Store.live) "◉  Live view: ON" else "○  Live view: OFF", T, Store.live) {
            if (!Shell.ready) toast("Live view needs Shizuku")
            else { Store.live = !Store.live; Store.save(); render(false) }
        }, lp(0, WRAP, l = 6, wt = 1f))
        col.addView(b2, lp(MATCH, WRAP, b = 18))
        if (animate) { enter(b1, 3); enter(b2, 3) }

        col.addView(tview(this, "Theme", 16f, T.text, true), lp(WRAP, WRAP, b = 8))
        val hs = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        val chips = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        hs.addView(chips)
        THEMES.forEachIndexed { i, th ->
            val chip = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
                setPadding(dp(14), dp(12), dp(14), dp(10))
                background = if (i == Store.theme) rect(T.card, 16, T.accent, 2) else rect(T.card, 16, T.stroke, 1)
            }
            chip.addView(View(this).apply { background = grad(th.accent, th.accent2, 20) }, lp(dp(40), dp(40)))
            chip.addView(tview(this, th.name, 11f, T.sub), lp(WRAP, WRAP, t = 6))
            pressable(chip) { Store.theme = i; Store.save(); render(true) }
            chips.addView(chip, lp(WRAP, WRAP, r = 10))
        }
        col.addView(hs)
        if (animate) enter(hs, 4)
        return sv
    }

    private fun pageAbout(T: NTheme, animate: Boolean): View {
        val sv = ScrollView(this).apply { isVerticalScrollBarEnabled = false }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(14), dp(16), dp(20)) }
        sv.addView(col)
        col.addView(tview(this, "About", 30f, T.text, true), lp(WRAP, WRAP, b = 14))
        fun block(title: String, body: String, k: Int, mono: Boolean = false) {
            val b = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; background = rect(T.card, 18, T.stroke, 1); setPadding(dp(18), dp(16), dp(18), dp(16))
            }
            b.addView(tview(this, title, 16f, T.accent, true), lp(WRAP, WRAP, b = 6))
            b.addView(tview(this, body, if (mono) 10f else 13f, T.text).apply { if (mono) typeface = Typeface.MONOSPACE })
            col.addView(b, lp(MATCH, WRAP, b = 12))
            if (animate) enter(b, k)
        }
        block("NEXUS SESSIONS", "Multi-session manager for the NewBlackbox engine, with Shizuku.", 0)
        block(
            "Two kinds of sessions",
            "• Engine clone: made with the engine (own data per clone). Opens full screen. Status is best-effort, and Stop ends all engine clones together.\n• Installed app / clone APK: real package started with Shizuku. With Live view ON it runs on its own virtual display and the card shows its screen.",
            1
        )
        val lg = synchronized(Shell.log) { if (Shell.log.isEmpty()) "(nothing yet)" else Shell.log.joinToString("\n\n") }
        block("Log (send me this if something fails)", lg, 2, true)
        return sv
    }

    private fun nav(T: NTheme): View {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
            background = rect(alphaHex(T.card, "F2"), 28, T.stroke, 1); setPadding(dp(8), dp(8), dp(8), dp(8))
        }
        val items = listOf("▦" to "Dashboard", "▣" to "Sessions", "ⓘ" to "About")
        items.forEachIndexed { i, it ->
            val on = tab == i
            val t = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setPadding(dp(8), dp(8), dp(8), dp(8))
                if (on) background = rect(alphaHex(T.accent, "33"), 20)
            }
            val c = if (on) T.accent else T.sub
            t.addView(tview(this, it.first, 20f, c))
            t.addView(tview(this, it.second, 11f, c, on))
            pressable(t) { if (tab != i) { tab = i; render(true) } }
            bar.addView(t, lp(0, WRAP, 2, 0, 2, 0, 1f))
        }
        return bar
    }

    // ---------------------------------------------------------------- render
    private fun render(animate: Boolean) {
        val T = theme()
        Store.sessions.forEach { it.ui = null }
        batchTv = null; gridBox = null
        window.statusBarColor = clr(T.bg1); window.navigationBarColor = clr(T.bg2)
        window.decorView.systemUiVisibility = if (T.light) (View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or 16) else 0

        val root = FrameLayout(this).apply { background = grad(T.bg1, T.bg2, 0); fitsSystemWindows = true }
        val main = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val page = when (tab) { 0 -> pageDash(T, animate); 1 -> pageSessions(T, animate); else -> pageAbout(T, animate) }
        main.addView(page, lp(MATCH, 0, wt = 1f))
        main.addView(nav(T), lp(MATCH, WRAP, 14, 4, 14, 12))
        root.addView(main, FrameLayout.LayoutParams(MATCH, MATCH))

        if (tab == 1) {
            val fab = tview(this, "+", 30f, "#FFFFFF", true).apply { gravity = Gravity.CENTER; background = grad(T.accent, T.accent2, 30) }
            pressable(fab) { addDialog() }
            root.addView(fab, FrameLayout.LayoutParams(dp(58), dp(58), Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, dp(22), dp(100)) })
            if (animate) {
                fab.scaleX = 0f; fab.scaleY = 0f
                fab.animate().scaleX(1f).scaleY(1f).setDuration(450).setStartDelay(300).setInterpolator(OvershootInterpolator()).start()
            }
        }
        setContentView(root)
        if (animate) { root.alpha = 0f; root.animate().alpha(1f).setDuration(260).start() }
    }
}
