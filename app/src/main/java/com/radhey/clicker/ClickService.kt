package com.radhey.clicker

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.LockSupport

/**
 * Sab kuch is Accessibility service ke andar:
 *  - real tap  : dispatchGesture (canPerformGestures="true" XML me hai)
 *  - panel/dots: TYPE_ACCESSIBILITY_OVERLAY  -> "Display over other apps" permission ki zarurat nahi
 */
class ClickService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: ClickService? = null

        fun isRunning(): Boolean = instance != null
    }

    private val main = Handler(Looper.getMainLooper())

    // license watcher: har 5 sec check; expire hote hi sab band
    private val licenseWatch = object : Runnable {
        override fun run() {
            if (!License.isValid(applicationContext)) enforceExpired(true)
            main.postDelayed(this, 5000L)
        }
    }
    private lateinit var wm: WindowManager

    private var panel: LinearLayout? = null
    private var panelBody: LinearLayout? = null
    private var panelParams: WindowManager.LayoutParams? = null
    private var statusTv: TextView? = null
    private var toggleBtn: TextView? = null
    private var editBtn: TextView? = null
    private var dotsBtn: TextView? = null
    private var modeBtn: TextView? = null
    private var volBtn: TextView? = null
    private val chips = HashMap<String, TextView>()
    private var titleView: TextView? = null
    private var quickRow: LinearLayout? = null
    private val quickChips = HashMap<String, TextView>()
    private val quickPick = HashMap<String, TextView>()
    private var headerView: LinearLayout? = null
    private var slotView: FrameLayout? = null
    private var minView: TextView? = null
    private var closeView: TextView? = null
    private var barBtn: TextView? = null

    private var captureView: View? = null
    private val dotViews = ArrayList<View>()
    private val firing = AtomicBoolean(false)
    private val consumedKeys = HashSet<Int>()

    // ---------------------------------------------------------------- lifecycle

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        CrashLog.install(applicationContext)
        wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        Store.load(applicationContext)
        Store.active = false
        Store.editMode = false
        main.removeCallbacks(licenseWatch)
        main.postDelayed(licenseWatch, 5000L)
        showPanel()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}

    override fun onInterrupt() {}

    override fun onUnbind(intent: Intent?): Boolean {
        cleanup()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        cleanup()
        super.onDestroy()
    }

    private fun cleanup() {
        instance = null
        Store.active = false
        main.removeCallbacks(licenseWatch)
        main.removeCallbacks(dotRefresh)
        try {
            stopCapture()
            clearDots()
            removePanel()
        } catch (_: Exception) {
        }
    }

    // ---------------------------------------------------------------- hardware keyboard / volume keys

    override fun onKeyEvent(event: KeyEvent?): Boolean {
        if (event == null) return false
        val code = event.keyCode
        if (event.action == KeyEvent.ACTION_UP) return consumedKeys.remove(code)
        if (event.action != KeyEvent.ACTION_DOWN) return false
        if (!Store.active || Store.editMode) return false

        var target: String? = null
        if (code >= KeyEvent.KEYCODE_A && code <= KeyEvent.KEYCODE_Z) {
            val letter = ('A' + (code - KeyEvent.KEYCODE_A)).toString()
            if (Store.GROUPS.contains(letter)) target = letter
        } else if (Store.volKeys && code == KeyEvent.KEYCODE_VOLUME_UP) {
            target = Store.current
        } else if (Store.volKeys && code == KeyEvent.KEYCODE_VOLUME_DOWN) {
            val i = Store.GROUPS.indexOf(Store.current)
            Store.current = Store.GROUPS[(i + 1) % Store.GROUPS.size]
            consumedKeys.add(code)
            main.post { styleChips(); updateStatus("Group ${Store.current}") }
            return true
        }
        if (target == null) return false

        consumedKeys.add(code)
        if (event.repeatCount == 0) {
            val g: String = target
            main.post {
                Store.current = g
                styleChips()
                fire(g)
            }
        }
        return true
    }

    // ---------------------------------------------------------------- REAL TAP (V4: single-gesture engine)

    private val TAP_MS = 50L                // ek tap ki press-length
    private val MIN_TAP_GAP = 20L           // do taps ke start me kam se kam itna fark (ek ungli, multi-touch nahi)
    private val CHUNK_SPAN_MS = 3000.0      // itne time ke andar ke saare taps EK gesture me (system khud exact timing deta hai)
    @Volatile private var fireStartedAt = 0L

    private class Tally {
        val done = AtomicInteger(0)
        val cancelled = AtomicInteger(0)
        val rejected = AtomicInteger(0)
    }

    private fun elapsedMs(startNs: Long): Double = (System.nanoTime() - startNs) / 1_000_000.0

    /** tMs (start se) tak ruko. OFF dabane par turant nikal jao. Lambe wait me sleep, aakhri 30ms me tight wait. */
    private fun waitUntil(startNs: Long, tMs: Double) {
        while (Store.active) {
            val rem = tMs - elapsedMs(startNs)
            if (rem <= 0.0) return
            if (rem > 30.0) Thread.sleep(Math.min((rem - 25.0).toLong(), 100L))
            else LockSupport.parkNanos((rem * 500_000.0).toLong())
        }
    }

    /**
     * Kai taps EK gesture me (multi-stroke). offs = har tap ka start-time (ms) is gesture ke start se.
     * Gesture dispatch ke baad turant return (completion ka wait nahi) - isse deri jama nahi hoti.
     * null = phone ne gesture accept nahi kiya.
     */
    private fun sendTaps(pts: List<IntArray>, offs: List<Long>, tally: Tally): CountDownLatch? {
        return try {
            var minGap = Long.MAX_VALUE
            for (k in 1 until offs.size) {
                val d = offs[k] - offs[k - 1]
                if (d > 0 && d < minGap) minGap = d
            }
            // taps ek-doosre par chadhe nahi (single finger) jab tak gap bahut chhota na ho
            val dur = if (minGap == Long.MAX_VALUE) TAP_MS else (minGap - 2).coerceIn(16L, TAP_MS)
            val builder = GestureDescription.Builder()
            for (k in pts.indices) {
                val path = Path()
                path.moveTo(pts[k][0].toFloat(), pts[k][1].toFloat())
                builder.addStroke(GestureDescription.StrokeDescription(path, offs[k], dur))
            }
            val cnt = pts.size
            val latch = CountDownLatch(1)
            val cb = object : AccessibilityService.GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    tally.done.addAndGet(cnt)
                    latch.countDown()
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    tally.cancelled.addAndGet(cnt)
                    latch.countDown()
                }
            }
            if (!dispatchGesture(builder.build(), cb, main)) {
                CrashLog.note(applicationContext, "dispatchGesture() ne false diya: phone ne gesture accept nahi kiya")
                null
            } else {
                latch
            }
        } catch (e: Exception) {
            CrashLog.record(applicationContext, "gesture banate/bhejte waqt error", e)
            null
        }
    }

    /**
     * Group ke saare targets (main phir subs) Store.speed (TOTAL time) me barabar failakar click.
     * Example 12s, 4 targets: A=0s, a1=4s, a2=8s, a3=12s.   30ms, 3 targets: 0 / 15 / 30 ms.
     * Chhote time (3s ke andar) ke taps ek hi gesture me jate hain, isliye phone ki callback-deri se timing nahi bigadti.
     */
    private fun fire(g: String) {
        if (!Store.active || Store.editMode) return
        if (!License.isValid(applicationContext)) {
            enforceExpired(true)
            return
        }
        // kisi wajah se atka hua run: speed + 8 sec ke baad apne aap free
        if (firing.get() && System.currentTimeMillis() - fireStartedAt > Store.speed.toLong() + 8000L) firing.set(false)
        if (!firing.compareAndSet(false, true)) return
        fireStartedAt = System.currentTimeMillis()
        val grp = Store.group(g)
        val list = ArrayList<IntArray>()
        grp.main?.let { list.add(it) }
        list.addAll(ArrayList(grp.subs))
        val n = list.size
        val totalMs = Store.speed
        val gap = if (n > 1) totalMs / (n - 1) else 0.0
        val maxStrokes = Math.max(1, Math.min(GestureDescription.getMaxStrokeCount(), 20))
        Thread {
            val tally = Tally()
            var spent = 0.0
            try {
                val startNs = System.nanoTime()
                var prev: CountDownLatch? = null
                var seenCancel = 0
                var prevSpan = 0L
                var i = 0
                while (i < n && Store.active) {
                    val tFirst = i * gap
                    waitUntil(startNs, tFirst)
                    if (!Store.active) break
                    // pichla gesture khatam ho chuka ho (warna naya gesture usse cancel kar deta hai)
                    prev?.await(prevSpan + 2000L, TimeUnit.MILLISECONDS)
                    if (tally.cancelled.get() > seenCancel) {      // pichla gesture cancel hua tha -> system ko thoda settle hone do
                        seenCancel = tally.cancelled.get()
                        Thread.sleep(150L)
                    }
                    val base = Math.max(tFirst, elapsedMs(startNs))
                    val pts = ArrayList<IntArray>()
                    val offs = ArrayList<Long>()
                    var lastOff = 0L
                    var j = i
                    while (j < n && pts.size < maxStrokes) {
                        val tj = j * gap
                        if (j > i && tj - tFirst > CHUNK_SPAN_MS) break
                        var off = Math.round(Math.max(0.0, tj - base))
                        // EK ungli: do taps kabhi ek saath nahi (late hone par bhi) - kam se kam MIN_TAP_GAP ka fark
                        if (pts.isNotEmpty() && off < lastOff + MIN_TAP_GAP) off = lastOff + MIN_TAP_GAP
                        pts.add(list[j])
                        offs.add(off)
                        lastOff = off
                        j++
                    }
                    var latch = sendTaps(pts, offs, tally)
                    if (latch == null) {                       // phone ne accept nahi kiya -> ek baar dobara
                        Thread.sleep(40L)
                        latch = sendTaps(pts, offs, tally)
                        if (latch == null) tally.rejected.addAndGet(pts.size)
                    }
                    prev = latch
                    prevSpan = offs[offs.size - 1] + TAP_MS
                    i = j
                }
                prev?.await(prevSpan + 2000L, TimeUnit.MILLISECONDS)
                spent = elapsedMs(startNs)
            } catch (e: Throwable) {
                CrashLog.record(applicationContext, "click run me error", e)
            } finally {
                firing.set(false)
            }
            val msg = "$g: ${tally.done.get()}/$n clicks, ${Store.fmtTime(spent)}" +
                (if (tally.cancelled.get() > 0) " | cancel ${tally.cancelled.get()}" else "") +
                (if (tally.rejected.get() > 0) " | reject ${tally.rejected.get()}" else "")
            main.post { updateStatus(msg) }
        }.start()
    }

    // ---------------------------------------------------------------- license

    /** Expire: clicking band, panel/dots hata do. Service connected rehti hai (renew par accessibility dobara ON nahi karna padta). */
    private fun enforceExpired(showMsg: Boolean) {
        val had = panel != null || Store.active || dotViews.isNotEmpty() || captureView != null
        Store.active = false
        Store.editMode = false
        try {
            stopCapture()
            clearDots()
            removePanel()
        } catch (_: Exception) {
        }
        if (showMsg && had) {
            Toast.makeText(applicationContext, License.EXPIRED_MSG, Toast.LENGTH_LONG).show()
        }
    }

    /** Admin ne naya time set kiya -> panel wapas. */
    fun licenseRenewed() {
        main.post { showPanel() }
    }

    // ---------------------------------------------------------------- helpers

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun rounded(color: String, r: Int): GradientDrawable {
        val d = GradientDrawable()
        d.setColor(Color.parseColor(color))
        d.cornerRadius = dp(r).toFloat()
        return d
    }

    private fun overlayParams(w: Int, h: Int, touchable: Boolean): WindowManager.LayoutParams {
        var flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
        if (!touchable) flags = flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        val p = WindowManager.LayoutParams(
            w, h,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            flags,
            PixelFormat.TRANSLUCENT
        )
        p.gravity = Gravity.TOP or Gravity.START
        if (Build.VERSION.SDK_INT >= 28) {
            p.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        return p
    }

    private fun txtBtn(text: String, color: String, click: () -> Unit): TextView {
        val t = TextView(this)
        t.text = text
        t.setTextColor(Color.WHITE)
        t.textSize = 12f
        t.setTypeface(null, Typeface.BOLD)
        t.gravity = Gravity.CENTER
        t.setPadding(dp(8), dp(8), dp(8), dp(8))
        t.background = rounded(color, 10)
        t.minHeight = dp(38)
        t.setOnClickListener { click() }
        return t
    }

    private fun addRow(parent: LinearLayout, vararg views: View): LinearLayout {
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER
        for (v in views) {
            val lp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            lp.setMargins(dp(3), dp(3), dp(3), dp(3))
            v.layoutParams = lp
            row.addView(v)
        }
        parent.addView(row)
        return row
    }

    private fun makeDraggable(handle: View, p: WindowManager.LayoutParams, target: View) {
        var sx = 0
        var sy = 0
        var tx = 0f
        var ty = 0f
        handle.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    sx = p.x; sy = p.y; tx = e.rawX; ty = e.rawY
                }
                MotionEvent.ACTION_MOVE -> {
                    p.x = sx + (e.rawX - tx).toInt()
                    p.y = sy + (e.rawY - ty).toInt()
                    try {
                        wm.updateViewLayout(target, p)
                    } catch (_: Exception) {
                    }
                }
            }
            true
        }
    }

    private fun saveAll() = Store.save(applicationContext)

    // ---------------------------------------------------------------- panel

    fun showPanel() {
        main.post {
            if (!License.isValid(applicationContext)) return@post
            if (panel == null) {
                buildPanel()
                refreshDots()
            }
        }
    }

    fun hidePanel() {
        main.post {
            stopCapture()
            clearDots()
            removePanel()
            Store.active = false
            Store.editMode = false
        }
    }

    private fun removePanel() {
        panel?.let {
            try {
                wm.removeView(it)
            } catch (_: Exception) {
            }
        }
        panel = null
        panelBody = null
        panelParams = null
        chips.clear()
        titleView = null
        quickRow = null
        quickChips.clear()
        quickPick.clear()
        headerView = null
        slotView = null
        minView = null
        closeView = null
        barBtn = null
    }

    private fun buildPanel() {
        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.background = rounded("#F01E1E2E", 20)
        root.setPadding(dp(8), dp(6), dp(8), dp(8))

        val p = overlayParams(dp(290), WindowManager.LayoutParams.WRAP_CONTENT, true)
        p.x = dp(12)
        p.y = dp(110)

        // ---- header
        val header = LinearLayout(this)
        header.orientation = LinearLayout.HORIZONTAL
        header.gravity = Gravity.CENTER_VERTICAL

        val tg = txtBtn("OFF", "#555555") { toggleActive() }
        toggleBtn = tg
        tg.layoutParams = LinearLayout.LayoutParams(dp(56), dp(34))

        val title = TextView(this)
        title.text = "Radhey"
        title.setTextColor(Color.parseColor("#FFD700"))
        title.textSize = 20f
        title.setTypeface(null, Typeface.BOLD_ITALIC)
        title.gravity = Gravity.CENTER
        title.layoutParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
        )
        titleView = title

        // moving bar (panel "-") me logo ki jagah A / B (agar chune hon), warna logo hi dikhta hai
        val qr = LinearLayout(this)
        qr.orientation = LinearLayout.HORIZONTAL
        qr.gravity = Gravity.CENTER
        qr.layoutParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
        )
        qr.visibility = View.GONE
        quickRow = qr

        val titleSlot = FrameLayout(this)
        titleSlot.layoutParams = LinearLayout.LayoutParams(0, dp(40), 1f)
        titleSlot.addView(title)
        titleSlot.addView(qr)

        val minBtn = txtBtn("-", "#3A3A4A") { toggleBody() }
        minBtn.layoutParams = LinearLayout.LayoutParams(dp(36), dp(34)).apply { setMargins(dp(4), 0, dp(4), 0) }
        val closeBtn = txtBtn("X", "#7A2222") { hidePanel() }
        closeBtn.layoutParams = LinearLayout.LayoutParams(dp(36), dp(34))

        headerView = header
        slotView = titleSlot
        minView = minBtn
        closeView = closeBtn
        header.addView(tg)
        header.addView(titleSlot)
        header.addView(minBtn)
        header.addView(closeBtn)
        root.addView(header)
        makeDraggable(title, p, root)
        makeDraggable(qr, p, root)

        // ---- body (collapse hota hai)
        val body = LinearLayout(this)
        body.orientation = LinearLayout.VERTICAL
        root.addView(body)
        panelBody = body

        val st = TextView(this)
        st.setTextColor(Color.parseColor("#8B949E"))
        st.textSize = 11f
        st.gravity = Gravity.CENTER
        st.setPadding(0, dp(2), 0, dp(4))
        body.addView(st)
        statusTv = st

        // group chips A-D / E-H  (tap = select, aur ON ho to fire bhi)
        val row1 = LinearLayout(this)
        row1.orientation = LinearLayout.HORIZONTAL
        row1.gravity = Gravity.CENTER
        val row2 = LinearLayout(this)
        row2.orientation = LinearLayout.HORIZONTAL
        row2.gravity = Gravity.CENTER
        Store.GROUPS.forEachIndexed { i, g ->
            val c = TextView(this)
            c.text = g
            c.setTextColor(Color.WHITE)
            c.textSize = 16f
            c.setTypeface(null, Typeface.BOLD)
            c.gravity = Gravity.CENTER
            val lp = LinearLayout.LayoutParams(dp(46), dp(46))
            lp.setMargins(dp(5), dp(3), dp(5), dp(3))
            c.layoutParams = lp
            c.setOnClickListener { onChip(g) }
            chips[g] = c
            if (i < 4) row1.addView(c) else row2.addView(c)
        }
        body.addView(row1)
        body.addView(row2)

        // moving bar par kaun se buttons dikhein: sirf A, B (tap = on/off). Dono off = logo
        val qrow = LinearLayout(this)
        qrow.orientation = LinearLayout.HORIZONTAL
        qrow.gravity = Gravity.CENTER_VERTICAL
        qrow.setPadding(dp(4), dp(2), dp(4), dp(2))
        val qlbl = TextView(this)
        qlbl.text = "Moving bar par"
        qlbl.setTextColor(Color.parseColor("#C9D1D9"))
        qlbl.textSize = 11f
        qlbl.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        qrow.addView(qlbl)
        quickPick.clear()
        for (qg in listOf("A", "B")) {
            val qc = TextView(this)
            qc.text = qg
            qc.textSize = 14f
            qc.setTypeface(null, Typeface.BOLD)
            qc.gravity = Gravity.CENTER
            val qlp = LinearLayout.LayoutParams(dp(38), dp(38))
            qlp.setMargins(dp(4), dp(2), dp(4), dp(2))
            qc.layoutParams = qlp
            qc.setOnClickListener { toggleQuick(qg) }
            quickPick[qg] = qc
            qrow.addView(qc)
        }
        body.addView(qrow)

        // moving bar (jab "-" dabaoge) horizontal ya vertical
        val ob = txtBtn("MOVING BAR: HORIZONTAL", "#444444") { toggleBarOrient() }
        barBtn = ob
        addRow(body, ob)
        refreshBarBtn()

        addRow(
            body,
            txtBtn("+ MAIN", "#CC2222") { startCapture(true) },
            txtBtn("+ SUB", "#2255CC") { startCapture(false) },
            txtBtn("DEL", "#555555") { delLast() },
            txtBtn("CLEAR", "#333333") { clearGroup() }
        )

        val eb = txtBtn("MOVE: OFF", "#444444") { toggleEdit() }
        val db = txtBtn("DOTS: ON", "#1A5276") { toggleDots() }
        val mb = txtBtn("GLASS", "#444488") { toggleMode() }
        editBtn = eb; dotsBtn = db; modeBtn = mb
        addRow(body, eb, db, mb)

        val vb = txtBtn("VOL KEYS: OFF", "#444444") { toggleVol() }
        volBtn = vb
        addRow(body, vb)

        addSlider(body, "Opacity", 10, 100, Store.opacity, "%", true, 5) { Store.opacity = it }
        addSlider(body, "Main dot", 7, 40, Store.mainSize, "px", true, 1) { Store.mainSize = it }
        addSlider(body, "Sub dot", 7, 40, Store.subSize, "px", true, 1) { Store.subSize = it }
        addSpeedControl(body)

        panel = root
        panelParams = p
        try {
            wm.addView(root, p)
        } catch (e: Exception) {
            panel = null
            return
        }
        styleChips()
        refreshQuickPick()
        refreshQuickBar()
        refreshButtons()
        updateStatus(null)
    }

    /** Speed slider: 0.1ms .. 1 min (log scale, ek hi slider). Layout purane slider jaisa hi. */
    private fun addSpeedControl(parent: LinearLayout) {
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        row.setPadding(dp(4), dp(2), dp(4), dp(2))

        val lbl = TextView(this)
        lbl.text = "Speed"
        lbl.setTextColor(Color.parseColor("#C9D1D9"))
        lbl.textSize = 11f
        lbl.layoutParams = LinearLayout.LayoutParams(dp(52), LinearLayout.LayoutParams.WRAP_CONTENT)

        val valTv = TextView(this)
        valTv.text = Store.fmtSpeed(Store.speed)
        valTv.setTextColor(Color.parseColor("#FFD700"))
        valTv.textSize = 11f
        valTv.setTypeface(null, Typeface.BOLD)
        valTv.gravity = Gravity.END
        valTv.layoutParams = LinearLayout.LayoutParams(dp(48), LinearLayout.LayoutParams.WRAP_CONTENT)

        val seek = SeekBar(this)
        seek.max = Store.SLIDER_MAX
        seek.progress = Store.msToPos(Store.speed)
        seek.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                Store.speed = Store.posToMs(progress)
                valTv.text = Store.fmtSpeed(Store.speed)
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {}

            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                saveAll()
            }
        })

        // - / + : har click par exact 5ms
        fun nudge(up: Boolean) {
            Store.speed = Store.stepMs(Store.speed, up)
            valTv.text = Store.fmtSpeed(Store.speed)
            seek.progress = Store.msToPos(Store.speed)
            saveAll()
        }

        val minus = txtBtn("-", "#3A3A4A") { nudge(false) }
        minus.minHeight = 0
        minus.setPadding(0, 0, 0, 0)
        minus.layoutParams = LinearLayout.LayoutParams(dp(30), dp(30)).apply { setMargins(dp(2), 0, dp(2), 0) }
        val plus = txtBtn("+", "#3A3A4A") { nudge(true) }
        plus.minHeight = 0
        plus.setPadding(0, 0, 0, 0)
        plus.layoutParams = LinearLayout.LayoutParams(dp(30), dp(30)).apply { setMargins(dp(2), 0, dp(2), 0) }

        row.addView(lbl)
        row.addView(minus)
        row.addView(seek)
        row.addView(plus)
        row.addView(valTv)
        parent.addView(row)
    }

    private fun addSlider(
        parent: LinearLayout, label: String, min: Int, max: Int, value: Int,
        unit: String, redraw: Boolean, step: Int, onChange: (Int) -> Unit
    ) {
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        row.setPadding(dp(4), dp(2), dp(4), dp(2))

        val lbl = TextView(this)
        lbl.text = label
        lbl.setTextColor(Color.parseColor("#C9D1D9"))
        lbl.textSize = 11f
        lbl.layoutParams = LinearLayout.LayoutParams(dp(52), LinearLayout.LayoutParams.WRAP_CONTENT)

        val valTv = TextView(this)
        valTv.text = "$value$unit"
        valTv.setTextColor(Color.parseColor("#FFD700"))
        valTv.textSize = 11f
        valTv.setTypeface(null, Typeface.BOLD)
        valTv.gravity = Gravity.END
        valTv.layoutParams = LinearLayout.LayoutParams(dp(48), LinearLayout.LayoutParams.WRAP_CONTENT)

        val seek = SeekBar(this)
        seek.max = max - min
        seek.progress = value - min
        seek.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                val v = progress + min
                valTv.text = "$v$unit"
                onChange(v)
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {}

            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                saveAll()
                if (redraw) refreshDotsSoon()
            }
        })

        // - / + : slider haath se na ho to ek step peeche/aage
        fun nudge(delta: Int) {
            val v = (seek.progress + min + delta).coerceIn(min, max)
            seek.progress = v - min
            valTv.text = "$v$unit"
            onChange(v)
            saveAll()
            if (redraw) refreshDotsSoon()
        }

        val minus = txtBtn("-", "#3A3A4A") { nudge(-step) }
        minus.minHeight = 0
        minus.setPadding(0, 0, 0, 0)
        minus.layoutParams = LinearLayout.LayoutParams(dp(30), dp(30)).apply { setMargins(dp(2), 0, dp(2), 0) }
        val plus = txtBtn("+", "#3A3A4A") { nudge(step) }
        plus.minHeight = 0
        plus.setPadding(0, 0, 0, 0)
        plus.layoutParams = LinearLayout.LayoutParams(dp(30), dp(30)).apply { setMargins(dp(2), 0, dp(2), 0) }

        row.addView(lbl)
        row.addView(minus)
        row.addView(seek)
        row.addView(plus)
        row.addView(valTv)
        parent.addView(row)
    }

    private fun toggleBody() {
        val b = panelBody ?: return
        b.visibility = if (b.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        applyBarLayout()
        refreshQuickBar()
        try {
            panel?.let { wm.updateViewLayout(it, panelParams) }
        } catch (_: Exception) {
        }
    }

    private fun styleChips() {
        for ((g, c) in chips) {
            val sel = g == Store.current
            val d = GradientDrawable()
            d.shape = GradientDrawable.OVAL
            d.setColor(Color.parseColor(Store.COLORS[g] ?: "#888888"))
            if (sel) d.setStroke(dp(3), Color.WHITE) else d.setStroke(dp(1), Color.parseColor("#44FFFFFF"))
            c.background = d
            c.alpha = if (sel) 1f else 0.6f
        }
        styleQuick()
    }

    // ---- MOVING BAR (collapsed header) : orientation + logo ki jagah A / B

    /** Vertical sirf tab jab bar collapsed ho aur option vertical ho. */
    private fun isBarVertical(): Boolean = panelBody?.visibility == View.GONE && Store.barVertical

    /**
     * Collapsed bar horizontal ya vertical. Buttons ka size same rehta hai (kuch kat/badal nahi jata),
     * vertical me panel ki width content ke hisaab se (wrap) ho jati hai; expand karne par wapas 290dp.
     */
    private fun applyBarLayout() {
        val h = headerView ?: return
        val slot = slotView ?: return
        val t = titleView ?: return
        val qr = quickRow ?: return
        val mn = minView ?: return
        val cl = closeView ?: return
        val p = panelParams ?: return
        val pv = panel ?: return
        val v = isBarVertical()
        val mp = FrameLayout.LayoutParams.MATCH_PARENT
        h.orientation = if (v) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        h.gravity = if (v) Gravity.CENTER_HORIZONTAL else Gravity.CENTER_VERTICAL
        slot.layoutParams = if (v) LinearLayout.LayoutParams(dp(56), LinearLayout.LayoutParams.WRAP_CONTENT)
        else LinearLayout.LayoutParams(0, dp(40), 1f)
        t.textSize = if (v) 14f else 20f
        t.layoutParams = if (v) FrameLayout.LayoutParams(mp, dp(40)) else FrameLayout.LayoutParams(mp, mp)
        qr.orientation = if (v) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        qr.layoutParams = if (v) FrameLayout.LayoutParams(mp, FrameLayout.LayoutParams.WRAP_CONTENT)
        else FrameLayout.LayoutParams(mp, mp)
        mn.layoutParams = LinearLayout.LayoutParams(dp(36), dp(34)).apply {
            if (v) setMargins(0, dp(4), 0, dp(4)) else setMargins(dp(4), 0, dp(4), 0)
        }
        cl.layoutParams = LinearLayout.LayoutParams(dp(36), dp(34))
        p.width = if (v) WindowManager.LayoutParams.WRAP_CONTENT else dp(290)
        try {
            wm.updateViewLayout(pv, p)
        } catch (_: Exception) {
        }
    }

    private fun toggleBarOrient() {
        Store.barVertical = !Store.barVertical
        saveAll()
        refreshBarBtn()
    }

    private fun refreshBarBtn() {
        barBtn?.text = if (Store.barVertical) "MOVING BAR: VERTICAL" else "MOVING BAR: HORIZONTAL"
        barBtn?.background = rounded(if (Store.barVertical) "#1A5276" else "#444444", 10)
    }

    // ---- MOVING BAR (collapsed header) : logo ki jagah A / B

    private fun refreshQuickBar() {
        val qr = quickRow ?: return
        val t = titleView ?: return
        qr.removeAllViews()
        quickChips.clear()
        val list = listOf("A", "B").filter { Store.quick.contains(it) }
        val collapsed = panelBody?.visibility == View.GONE
        val vert = isBarVertical()
        if (!collapsed || list.isEmpty()) {
            qr.visibility = View.GONE
            t.visibility = View.VISIBLE
            return
        }
        t.visibility = View.GONE
        qr.visibility = View.VISIBLE
        for (g in list) {
            val c = TextView(this)
            c.text = g
            c.setTextColor(Color.parseColor("#1E1E2E"))
            c.textSize = 16f
            c.setTypeface(null, Typeface.BOLD)
            c.gravity = Gravity.CENTER
            val lp = LinearLayout.LayoutParams(dp(38), dp(38))
            if (vert) lp.setMargins(0, dp(6), 0, dp(6)) else lp.setMargins(dp(6), 0, dp(6), 0)
            c.layoutParams = lp
            quickTouch(c, g)
            quickChips[g] = c
            qr.addView(c)
        }
        styleQuick()
    }

    /** Tap = group select/fire (chip jaisa). Ungli khiskao = panel drag. */
    private fun quickTouch(chip: View, g: String) {
        var downX = 0f
        var downY = 0f
        var sx = 0
        var sy = 0
        var moved = false
        chip.setOnTouchListener { _, e ->
            val p = panelParams
            val pv = panel
            if (p != null && pv != null) {
                when (e.action) {
                    MotionEvent.ACTION_DOWN -> {
                        downX = e.rawX; downY = e.rawY; sx = p.x; sy = p.y; moved = false
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = e.rawX - downX
                        val dy = e.rawY - downY
                        if (!moved && (Math.abs(dx) > dp(8) || Math.abs(dy) > dp(8))) moved = true
                        if (moved) {
                            p.x = sx + dx.toInt()
                            p.y = sy + dy.toInt()
                            try {
                                wm.updateViewLayout(pv, p)
                            } catch (_: Exception) {
                            }
                        }
                    }
                    MotionEvent.ACTION_UP -> {
                        if (!moved) onChip(g)
                    }
                }
            }
            true
        }
    }

    private fun styleQuick() {
        for ((g, c) in quickChips) {
            val sel = g == Store.current
            val d = GradientDrawable()
            d.shape = GradientDrawable.OVAL
            d.setColor(Color.parseColor(Store.BAR_COLORS[g] ?: "#888888"))
            if (sel) d.setStroke(dp(3), Color.WHITE) else d.setStroke(dp(1), Color.parseColor("#44FFFFFF"))
            c.background = d
            c.alpha = if (sel) 1f else 0.85f
        }
    }

    private fun toggleQuick(g: String) {
        if (Store.quick.contains(g)) Store.quick.remove(g) else Store.quick.add(g)
        saveAll()
        refreshQuickPick()
        refreshQuickBar()
    }

    private fun refreshQuickPick() {
        for ((g, c) in quickPick) {
            val on = Store.quick.contains(g)
            val d = GradientDrawable()
            d.cornerRadius = dp(10).toFloat()
            if (on) {
                d.setColor(Color.parseColor(Store.BAR_COLORS[g] ?: "#888888"))
                d.setStroke(dp(3), Color.WHITE)
                c.setTextColor(Color.parseColor("#1E1E2E"))
                c.alpha = 1f
            } else {
                d.setColor(Color.parseColor("#3A3A4A"))
                c.setTextColor(Color.WHITE)
                c.alpha = 0.6f
            }
            c.background = d
        }
    }

    private fun refreshButtons() {
        toggleBtn?.text = if (Store.active) "ON" else "OFF"
        toggleBtn?.background = rounded(if (Store.active) "#34C759" else "#555555", 14)
        editBtn?.text = if (Store.editMode) "MOVE: ON" else "MOVE: OFF"
        editBtn?.background = rounded(if (Store.editMode) "#FF9500" else "#444444", 10)
        dotsBtn?.text = if (Store.dotsOn) "DOTS: ON" else "DOTS: OFF"
        modeBtn?.text = if (Store.glass) "GLASS" else "COLOR"
        volBtn?.text = if (Store.volKeys) "VOL KEYS: ON (Up=fire, Down=next)" else "VOL KEYS: OFF"
        volBtn?.background = rounded(if (Store.volKeys) "#34C759" else "#444444", 10)
    }

    private fun updateStatus(msg: String?) {
        val grp = Store.group(Store.current)
        val st = if (Store.active) "ON" else "OFF"
        val base = "$st | ${Store.current}: main ${if (grp.main != null) 1 else 0}, sub ${grp.subs.size}"
        statusTv?.text = if (msg != null) "$base\n$msg" else base
        refreshButtons()
    }

    // ---------------------------------------------------------------- actions

    private fun onChip(g: String) {
        Store.current = g
        styleChips()
        saveAll()
        if (Store.active && !Store.editMode) fire(g) else updateStatus(null)
    }

    private fun toggleActive() {
        Store.active = !Store.active
        if (Store.active && Store.editMode) {
            Store.editMode = false
            refreshDots()
        }
        updateStatus(if (Store.active) "Ready! Chip ya key dabao" else "Stopped")
    }

    private fun toggleEdit() {
        Store.editMode = !Store.editMode
        if (Store.editMode) Store.active = false
        refreshDots()
        updateStatus(if (Store.editMode) "Dots ko drag karo" else "Positions saved")
    }

    private fun toggleDots() {
        Store.dotsOn = !Store.dotsOn
        saveAll()
        refreshDots()
        updateStatus(null)
    }

    private fun toggleMode() {
        Store.glass = !Store.glass
        saveAll()
        refreshDots()
        updateStatus(null)
    }

    private fun toggleVol() {
        Store.volKeys = !Store.volKeys
        saveAll()
        updateStatus(null)
    }

    private fun delLast() {
        val grp = Store.group(Store.current)
        if (grp.subs.isNotEmpty()) grp.subs.removeAt(grp.subs.size - 1) else grp.main = null
        saveAll()
        refreshDots()
        updateStatus("Deleted")
    }

    private fun clearGroup() {
        val grp = Store.group(Store.current)
        grp.main = null
        grp.subs.clear()
        saveAll()
        refreshDots()
        updateStatus("Cleared ${Store.current}")
    }

    // ---------------------------------------------------------------- capture (screen par tap karke target set)

    private fun startCapture(isMain: Boolean) {
        stopCapture()
        if (Store.active) {
            Store.active = false
        }
        val frame = FrameLayout(this)
        frame.setBackgroundColor(Color.parseColor("#66000000"))

        val msg = TextView(this)
        msg.text = if (isMain) "MAIN target par TAP karo" else "SUB target par TAP karo"
        msg.setTextColor(Color.WHITE)
        msg.textSize = 20f
        msg.setTypeface(null, Typeface.BOLD)
        msg.gravity = Gravity.CENTER
        frame.addView(
            msg,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            )
        )

        val cancel = txtBtn("CANCEL", "#CC2222") {
            stopCapture()
            updateStatus("Cancelled")
        }
        val clp = FrameLayout.LayoutParams(dp(150), dp(48), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
        clp.bottomMargin = dp(100)
        frame.addView(cancel, clp)

        var dx = 0f
        var dy = 0f
        frame.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    dx = e.rawX; dy = e.rawY
                }
                MotionEvent.ACTION_UP -> {
                    val x = dx.toInt()
                    val y = dy.toInt()
                    main.post {
                        stopCapture()
                        val grp = Store.group(Store.current)
                        if (isMain) grp.main = intArrayOf(x, y) else grp.subs.add(intArrayOf(x, y))
                        saveAll()
                        refreshDots()
                        updateStatus("Saved ($x, $y)")
                    }
                }
            }
            true
        }

        val p = overlayParams(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT, true)
        try {
            wm.addView(frame, p)
            captureView = frame
        } catch (_: Exception) {
            captureView = null
        }
    }

    private fun stopCapture() {
        captureView?.let {
            try {
                wm.removeView(it)
            } catch (_: Exception) {
            }
        }
        captureView = null
    }

    // ---------------------------------------------------------------- dots

    private fun clearDots() {
        for (v in dotViews) {
            try {
                wm.removeView(v)
            } catch (_: Exception) {
            }
        }
        dotViews.clear()
    }

    private val dotRefresh = Runnable { refreshDots() }

    /** Slider drag ke dauran dots ek hi baar (60ms baad) dobara bante hain - kamzor phone/tab par bojh nahi. */
    private fun refreshDotsSoon() {
        main.removeCallbacks(dotRefresh)
        main.postDelayed(dotRefresh, 60L)
    }

    private fun refreshDots() {
        clearDots()
        if (!Store.dotsOn || panel == null) return
        val mainPx = dp(Store.mainSize)
        val subPx = dp(Store.subSize)
        for (g in Store.GROUPS) {
            val grp = Store.group(g)
            val col = Color.parseColor(Store.COLORS[g] ?: "#FF3B30")
            grp.main?.let { addDot(it[0], it[1], col, g, g, -1, mainPx) }
            grp.subs.forEachIndexed { i, s ->
                addDot(s[0], s[1], Color.parseColor("#007AFF"), "$g${i + 1}", g, i, subPx)
            }
        }
    }

    /**
     * Dot normal mode me NOT_TOUCHABLE hai -> tap seedha neeche wale app tak jata hai.
     * MOVE mode me touchable hota hai taaki drag kar sako.
     */
    private fun addDot(cx: Int, cy: Int, color: Int, label: String, g: String, index: Int, size: Int) {
        val v = DotView(this, label, color, Store.glass, Store.opacity)
        val p = overlayParams(size, size, Store.editMode)
        p.x = cx - size / 2
        p.y = cy - size / 2

        if (Store.editMode) {
            var sx = 0
            var sy = 0
            var tx = 0f
            var ty = 0f
            v.setOnTouchListener { _, e ->
                when (e.action) {
                    MotionEvent.ACTION_DOWN -> {
                        sx = p.x; sy = p.y; tx = e.rawX; ty = e.rawY
                    }
                    MotionEvent.ACTION_MOVE -> {
                        p.x = sx + (e.rawX - tx).toInt()
                        p.y = sy + (e.rawY - ty).toInt()
                        try {
                            wm.updateViewLayout(v, p)
                        } catch (_: Exception) {
                        }
                    }
                    MotionEvent.ACTION_UP -> {
                        val nx = p.x + size / 2
                        val ny = p.y + size / 2
                        val grp = Store.group(g)
                        if (index == -1) {
                            grp.main = intArrayOf(nx, ny)
                        } else if (index in grp.subs.indices) {
                            grp.subs[index] = intArrayOf(nx, ny)
                        }
                        saveAll()
                    }
                }
                true
            }
        }
        try {
            wm.addView(v, p)
            dotViews.add(v)
        } catch (_: Exception) {
        }
    }
}

/** Gol "glass" / color dot. */
class DotView(
    ctx: Context,
    private val label: String,
    private val colorInt: Int,
    private val glass: Boolean,
    private val alphaPct: Int
) : View(ctx) {

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shine = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG)
    private val txt = Paint(Paint.ANTI_ALIAS_FLAG)

    init {
        ring.style = Paint.Style.STROKE
        ring.color = Color.WHITE
        ring.strokeWidth = 3f
        shine.color = Color.WHITE
        txt.color = Color.WHITE
        txt.textAlign = Paint.Align.CENTER
        txt.isFakeBoldText = true
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val r = w / 2f
        val a = alphaPct.coerceIn(10, 100) * 255 / 100
        fill.color = colorInt
        fill.alpha = if (glass) (a * 0.6f).toInt() else a
        canvas.drawCircle(r, r, r - 3f, fill)
        if (glass) {
            shine.alpha = (a * 0.35f).toInt()
            canvas.drawCircle(r * 0.72f, r * 0.72f, r * 0.42f, shine)
        }
        canvas.drawCircle(r, r, r - 3f, ring)
        txt.textSize = w * 0.36f
        canvas.drawText(label, r, r - (txt.descent() + txt.ascent()) / 2f, txt)
    }
}
