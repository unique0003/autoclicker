package com.example.autoclicker

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import kotlin.random.Random

/**
 * บริการหลัก: วาดแผงควบคุม/จุดแตะเป็น overlay (ไม่ต้องขอสิทธิ์ overlay เพิ่ม)
 * และสั่งแตะ/ปัดผ่าน dispatchGesture
 *
 * ความปลอดภัยที่ยังคงไว้:
 *  - รันเมื่อผู้ใช้กด ▶ เท่านั้น และหยุดได้ทันทีด้วยปุ่ม ⏹ บนแผง
 *  - หยุดเมื่อปิดหน้าจอ / เข้าหน้า Settings, ขอสิทธิ์, ตัวติดตั้งแอป, Play Store
 *  - ช่วงเวลาขั้นต่ำ 50ms
 *  - ไม่อ่านเนื้อหาหน้าจอ ไม่มีอินเทอร์เน็ต
 */
class ClickService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: ClickService? = null
            private set

        /** หน้าที่ห้ามคลิกอัตโนมัติ เพื่อกันการกดอนุญาตสิทธิ์/ติดตั้งแอปโดยไม่ตั้งใจ */
        private val DENY = setOf(
            "com.android.settings",
            "com.android.packageinstaller",
            "com.google.android.packageinstaller",
            "com.android.permissioncontroller",
            "com.google.android.permissioncontroller",
            "com.samsung.android.permissioncontroller",
            "com.miui.securitycenter",
            "com.android.vending"
        )
        // gesture ถูกยกเลิกได้เป็นครั้งคราว (เช่นผู้ใช้แตะจอ) จึงยอมให้พลาดต่อเนื่องได้มากพอสมควร
        private const val MAX_FAILS = 60

        private val GREEN = Color.rgb(47, 191, 113)
        private val RED = Color.rgb(229, 72, 77)
        private val BTN = Color.rgb(40, 40, 48)
    }

    private class Marker(val view: TextView, val lp: WindowManager.LayoutParams)
    private class Step(val swipe: Boolean, val a: Marker, val b: Marker?)

    private lateinit var wm: WindowManager
    private val handler = Handler(Looper.getMainLooper())
    private val steps = mutableListOf<Step>()
    private var panel: LinearLayout? = null
    private var panelLp: WindowManager.LayoutParams? = null
    private var playBtn: TextView? = null
    private var counter: TextView? = null
    private var hintShown = false

    private var cfg = Prefs.Config()
    private var running = false
    private var gen = 0
    private var idx = 0
    private var count = 0
    private var clicks = 0
    private var fails = 0
    private var startedAt = 0L
    private var currentPkg: String? = null
    private var lockedPkg: String? = null

    private val screenOff = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) = stop("หยุด: ปิดหน้าจอ")
    }

    private val uiTick = object : Runnable {
        override fun run() {
            if (!running) return
            val el = ((SystemClock.elapsedRealtime() - startedAt) / 1000).coerceAtLeast(0)
            counter?.text = "${el / 60}:${(el % 60).toString().padStart(2, '0')} • $clicks"
            handler.postDelayed(this, 500)
        }
    }

    // ---------------------------------------------------------------- lifecycle

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        val f = IntentFilter(Intent.ACTION_SCREEN_OFF)
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(screenOff, f, Context.RECEIVER_NOT_EXPORTED)
        else registerReceiver(screenOff, f)
    }

    override fun onAccessibilityEvent(e: AccessibilityEvent?) {
        if (e == null || e.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = e.packageName?.toString() ?: return
        if (pkg == packageName) return // หน้าต่างของแอปเราเอง (แผง/จุด)
        if (pkg != "com.android.systemui") currentPkg = pkg
        if (!running) return
        if (pkg in DENY) { stop("หยุด: เข้าหน้าที่ห้ามคลิกอัตโนมัติ"); return }
        if (cfg.lockToApp && pkg != "com.android.systemui") {
            val locked = lockedPkg
            if (locked == null) lockedPkg = pkg
            else if (pkg != locked) stop("หยุด: สลับแอป")
        }
    }

    // ระบบอาจเรียกเมธอดนี้ได้เองโดยไม่ได้เกี่ยวกับการคลิก จึงไม่หยุดการทำงานที่นี่
    override fun onInterrupt() {}

    override fun onUnbind(intent: Intent?): Boolean {
        shutdown()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        shutdown()
        super.onDestroy()
    }

    private fun shutdown() {
        stop(null)
        hidePanel()
        try { unregisterReceiver(screenOff) } catch (_: Exception) {}
        instance = null
    }

    // ---------------------------------------------------------------- engine

    fun start() {
        if (running) return
        if (steps.isEmpty()) { toast("กด ＋ เพื่อเพิ่มจุดแตะก่อน"); return }
        cfg = Prefs.load(this)
        if (currentPkg in DENY) { toast("หน้านี้ห้ามคลิกอัตโนมัติเพื่อความปลอดภัย"); return }
        running = true
        gen++
        idx = 0; count = 0; clicks = 0; fails = 0
        lockedPkg = if (cfg.lockToApp) currentPkg else null
        val delayMs = cfg.startDelaySec * 1000L
        startedAt = SystemClock.elapsedRealtime() + delayMs
        setMarkersTouchable(false)
        setRunningUi(true)
        toast(
            if (cfg.unlimited) "เริ่มใน ${cfg.startDelaySec} วินาที • กด ⏹ เพื่อหยุด"
            else "เริ่มใน ${cfg.startDelaySec} วินาที • หยุดเองเมื่อครบ ${cfg.maxRuntimeSec} วินาที"
        )
        val g = gen
        handler.post(uiTick)
        handler.postDelayed({ tick(g) }, delayMs)
    }

    fun stop(reason: String?) {
        if (!running) return
        running = false
        gen++
        handler.removeCallbacksAndMessages(null)
        setMarkersTouchable(true)
        setRunningUi(false)
        saveSteps()
        reason?.let { toast(it) }
    }

    private fun tick(g: Int) {
        if (!running || g != gen) return
        if (!cfg.unlimited && SystemClock.elapsedRealtime() - startedAt >= cfg.maxRuntimeSec * 1000L) {
            stop("หยุด: ครบเวลาที่ตั้งไว้"); return
        }
        if (cfg.repeat > 0 && count >= cfg.repeat) { stop("เสร็จ: ครบจำนวนรอบ"); return }
        if (steps.isEmpty()) { stop(null); return }

        val gesture = try { gestureFor(steps[idx]) } catch (e: Exception) { stop("หยุด: สร้างคำสั่งไม่ได้"); return }
        val sent = dispatchGesture(gesture, object : GestureResultCallback() {
            override fun onCompleted(d: GestureDescription?) { fails = 0; clicks++; next(g) }
            override fun onCancelled(d: GestureDescription?) {
                if (++fails >= MAX_FAILS) stop("หยุด: คลิกไม่สำเร็จต่อเนื่อง") else next(g)
            }
        }, null)
        if (!sent) {
            if (++fails >= MAX_FAILS) stop("หยุด: ระบบไม่รับคำสั่ง") else next(g)
        }
    }

    private fun next(g: Int) {
        if (!running || g != gen) return
        idx = (idx + 1) % steps.size
        if (idx == 0) count++
        val j = cfg.jitterMs
        val wait = (cfg.intervalMs + if (j > 0) Random.nextLong(-j, j + 1) else 0L)
            .coerceAtLeast(Prefs.MIN_INTERVAL_MS)
        handler.postDelayed({ tick(g) }, wait)
    }

    private fun gestureFor(s: Step): GestureDescription {
        val dm = resources.displayMetrics
        val j = cfg.posJitterPx
        fun jit() = if (j > 0) Random.nextInt(-j, j + 1) else 0
        fun cx(v: Float) = (v + jit()).coerceIn(1f, dm.widthPixels - 1f)
        fun cy(v: Float) = (v + jit()).coerceIn(1f, dm.heightPixels - 1f)

        val (ax, ay) = center(s.a)
        val b = s.b
        val p = Path()
        val dur: Long
        if (s.swipe && b != null) {
            val (bx, by) = center(b)
            p.moveTo(cx(ax), cy(ay))
            p.lineTo(cx(bx), cy(by))
            dur = cfg.swipeMs
        } else {
            p.moveTo(cx(ax), cy(ay))
            dur = cfg.holdMs
        }
        return GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(p, 0, dur.coerceAtLeast(1)))
            .build()
    }

    private fun center(m: Marker): Pair<Float, Float> {
        val l = IntArray(2)
        m.view.getLocationOnScreen(l)
        return Pair(l[0] + m.view.width / 2f, l[1] + m.view.height / 2f)
    }

    // ---------------------------------------------------------------- overlay UI

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    private fun overlayParams(w: Int, h: Int, touchable: Boolean): WindowManager.LayoutParams {
        var flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        if (!touchable) flags = flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        return WindowManager.LayoutParams(
            w, h, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, flags, PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.START }
    }

    private fun circle(color: Int) = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(color) }

    /** สลับหน้าตาปุ่มเล่น/หยุด + กันหน้าจอดับตอนทำงาน + รีเซ็ตตัวนับ */
    private fun setRunningUi(on: Boolean) {
        playBtn?.apply {
            text = if (on) "⏹" else "▶"
            background = circle(if (on) RED else GREEN)
        }
        if (!on) counter?.text = "พร้อม"
        val lp = panelLp
        val p = panel
        if (lp != null && p != null) {
            lp.flags = if (on && cfg.keepAwake) lp.flags or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
            else lp.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON.inv()
            try { wm.updateViewLayout(p, lp) } catch (_: Exception) {}
        }
    }

    fun showPanel() {
        if (panel != null) return
        cfg = Prefs.load(this)

        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(6), dp(8), dp(6))
            background = GradientDrawable().apply {
                setColor(Color.argb(238, 12, 12, 16)); cornerRadius = dp(30).toFloat()
                setStroke(dp(1), Color.argb(110, 255, 255, 255))
            }
        }
        val lp = overlayParams(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT, true)
        lp.x = dp(8); lp.y = dp(80)

        fun btn(t: String, size: Int = 38, bg: Int = BTN, onClick: () -> Unit) = TextView(this).apply {
            text = t; setTextColor(Color.WHITE); textSize = 18f; gravity = Gravity.CENTER
            typeface = Typeface.DEFAULT_BOLD
            background = circle(bg)
            layoutParams = LinearLayout.LayoutParams(dp(size), dp(size)).apply { marginStart = dp(4) }
            setOnClickListener { onClick() }
        }

        // โลโก้ = ที่จับลากแผง
        val logo = ImageView(this).apply {
            setImageResource(R.drawable.logo)
            scaleType = ImageView.ScaleType.CENTER_CROP
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(v: View, o: Outline) { o.setOval(0, 0, v.width, v.height) }
            }
            clipToOutline = true
            layoutParams = LinearLayout.LayoutParams(dp(40), dp(40))
            setOnTouchListener(dragListener(lp) { bar })
        }
        bar.addView(logo)

        val play = btn("▶", 46, GREEN) { if (running) stop("หยุดแล้ว") else start() }
        playBtn = play
        bar.addView(play)

        val c = TextView(this).apply {
            text = "พร้อม"; setTextColor(Color.rgb(225, 225, 235)); textSize = 12f
            typeface = Typeface.MONOSPACE; gravity = Gravity.CENTER
            minWidth = dp(58)
            setPadding(dp(4), 0, dp(4), 0)
        }
        counter = c
        bar.addView(c)

        bar.addView(btn("＋") {
            if (running) return@btn
            addStep(false)
            if (!hintShown) { hintShown = true; toast("ลากวงกลมไปวางบนจุดที่ต้องการแตะ") }
        })
        bar.addView(btn("⇄") {
            if (running) return@btn
            addStep(true)
            toast("A = จุดเริ่มปัด, B = จุดสิ้นสุด")
        })
        bar.addView(btn("－") { if (!running) removeLastStep() })
        bar.addView(btn("⚙") {
            stop(null)
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        })
        bar.addView(btn("✕") { hidePanel() })

        wm.addView(bar, lp)
        panel = bar
        panelLp = lp
        restoreSteps()
    }

    fun hidePanel() {
        stop(null)
        saveSteps()
        steps.forEach { removeMarker(it.a); it.b?.let(::removeMarker) }
        steps.clear()
        panel?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        panel = null; panelLp = null; playBtn = null; counter = null
    }

    fun isPanelShown() = panel != null

    private fun dragListener(lp: WindowManager.LayoutParams, target: () -> View) = object : View.OnTouchListener {
        var sx = 0f; var sy = 0f; var ox = 0; var oy = 0
        override fun onTouch(v: View, e: MotionEvent): Boolean {
            when (e.action) {
                MotionEvent.ACTION_DOWN -> { sx = e.rawX; sy = e.rawY; ox = lp.x; oy = lp.y }
                MotionEvent.ACTION_MOVE -> {
                    lp.x = ox + (e.rawX - sx).toInt(); lp.y = oy + (e.rawY - sy).toInt()
                    try { wm.updateViewLayout(target(), lp) } catch (_: Exception) {}
                }
                MotionEvent.ACTION_UP -> saveSteps()
            }
            return true
        }
    }

    private fun makeMarker(label: String, fill: Int, x: Int, y: Int): Marker {
        val size = dp(52)
        val tv = TextView(this).apply {
            text = label; setTextColor(Color.WHITE); textSize = 15f
            typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(fill)
                setStroke(dp(2), Color.WHITE)
            }
        }
        val lp = overlayParams(size, size, true).apply { this.x = x; this.y = y }
        tv.setOnTouchListener(dragListener(lp) { tv })
        wm.addView(tv, lp)
        return Marker(tv, lp)
    }

    private fun removeMarker(m: Marker) {
        try { wm.removeView(m.view) } catch (_: Exception) {}
    }

    private fun setMarkersTouchable(t: Boolean) {
        val all = steps.flatMap { listOfNotNull(it.a, it.b) }
        for (m in all) {
            m.lp.flags = if (t) m.lp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
            else m.lp.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            m.view.alpha = if (t) 1f else 0.4f
            try { wm.updateViewLayout(m.view, m.lp) } catch (_: Exception) {}
        }
    }

    private fun addStep(swipe: Boolean, ax: Int? = null, ay: Int? = null, bx: Int? = null, by: Int? = null) {
        if (steps.size >= 20) { toast("เพิ่มได้สูงสุด 20 จุด"); return }
        val dm = resources.displayMetrics
        val off = (steps.size % 8) * dp(14)
        val x = ax ?: (dm.widthPixels / 2 - dp(26) + off)
        val y = ay ?: (dm.heightPixels / 2 - dp(26) + off)
        val a = makeMarker("", if (swipe) Color.argb(215, 30, 140, 80) else Color.argb(215, 18, 18, 26), x, y)
        val b = if (swipe) makeMarker("", Color.argb(215, 200, 100, 20), bx ?: x, by ?: (y + dp(160))) else null
        steps.add(Step(swipe, a, b))
        refreshLabels(); saveSteps()
    }

    private fun removeLastStep() {
        if (steps.isEmpty()) return
        val s = steps.removeAt(steps.lastIndex)
        removeMarker(s.a); s.b?.let(::removeMarker)
        refreshLabels(); saveSteps()
    }

    private fun refreshLabels() {
        steps.forEachIndexed { i, s ->
            val n = i + 1
            if (s.swipe) { s.a.view.text = "${n}A"; s.b?.view?.text = "${n}B" } else s.a.view.text = "$n"
        }
    }

    private fun saveSteps() {
        val sb = StringBuilder()
        for (s in steps) {
            val b = s.b
            sb.append(if (s.swipe) "S" else "T").append(',')
                .append(s.a.lp.x).append(',').append(s.a.lp.y).append(',')
                .append(b?.lp?.x ?: 0).append(',').append(b?.lp?.y ?: 0).append(';')
        }
        Prefs.saveSteps(this, sb.toString())
    }

    private fun restoreSteps() {
        val raw = Prefs.loadSteps(this)
        for (part in raw.split(';')) {
            val f = part.split(',')
            if (f.size < 5) continue
            val x = f[1].toIntOrNull() ?: continue
            val y = f[2].toIntOrNull() ?: continue
            addStep(f[0] == "S", x, y, f[3].toIntOrNull(), f[4].toIntOrNull())
        }
    }
}
