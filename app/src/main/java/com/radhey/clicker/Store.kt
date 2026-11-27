package com.radhey.clicker

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Saari state + save/load ek jagah. */
object Store {
    val GROUPS = listOf("A", "B")
    val COLORS = mapOf(
        "A" to "#FF3B30", "B" to "#FF9500", "C" to "#34C759", "D" to "#BF5AF2",
        "E" to "#FFD60A", "F" to "#30B0C7", "G" to "#FF2D55", "H" to "#A2845E"
    )

    /** Moving bar (panel ka "-") me logo ki jagah dikhne wale buttons: sirf A aur/ya B. Khali = logo. */
    val quick = ArrayList<String>()
    /** Moving bar ke A / B buttons ke colors (A pehla = light blue, B doosra = pink). */
    val BAR_COLORS = mapOf("A" to "#72BBEF", "B" to "#F9A8B9")

    class Group {
        var main: IntArray? = null
        val subs = ArrayList<IntArray>()
    }

    private val groups = HashMap<String, Group>()

    @Volatile var active = false
    @Volatile var editMode = false
    // V3: speed = TOTAL time (ms) jisme group ke saare targets click hote hain.
    // 1st target 0 par, last target is time par, beech wale barabar gap par. Range 0.1ms .. 60000ms (1 min)
    @Volatile var speed = 60.0

    const val MIN_MS = 0.1
    const val MAX_MS = 60000.0
    const val SLIDER_MAX = 1000

    /** Slider position (0..1000) -> ms, log scale (0.1ms se 1 min tak ek hi slider). */
    fun posToMs(p: Int): Double {
        val v = MIN_MS * Math.pow(MAX_MS / MIN_MS, p.coerceIn(0, SLIDER_MAX) / SLIDER_MAX.toDouble())
        val r = when {
            v < 10.0 -> Math.round(v * 10.0) / 10.0           // 0.1 ms steps
            v < 1000.0 -> Math.round(v).toDouble()            // 1 ms steps
            else -> Math.round(v / 100.0) * 100.0             // 0.1 s steps
        }
        return r.coerceIn(MIN_MS, MAX_MS)
    }

    fun msToPos(ms: Double): Int {
        val v = ms.coerceIn(MIN_MS, MAX_MS)
        return (Math.log(v / MIN_MS) / Math.log(MAX_MS / MIN_MS) * SLIDER_MAX).let { Math.round(it).toInt() }
            .coerceIn(0, SLIDER_MAX)
    }

    /**
     * Speed ke - / + buttons: har click par EXACT 5ms (60 -> 65 -> 70 ... 100 -> 105 ...).
     * 5ms se kam value par '+' seedha 5ms, aur '-' minimum 0.1ms tak.
     */
    fun stepMs(v: Double, up: Boolean): Double {
        val nv = if (up) {
            if (v < 5.0) 5.0 else v + 5.0
        } else {
            v - 5.0
        }
        return (Math.round(nv * 10.0) / 10.0).coerceIn(MIN_MS, MAX_MS)
    }

    /** Speed slider ki value ka text: 5ms ke steps 1s ke upar bhi dikhte hain (jaise 1.005s). */
    fun fmtSpeed(ms: Double): String {
        if (ms >= 60000.0) return "1 min"
        if (ms >= 1000.0 && Math.round(ms) % 100L != 0L) {
            return String.format(java.util.Locale.US, "%.3f", ms / 1000.0).trimEnd('0').trimEnd('.') + "s"
        }
        return fmtTime(ms)
    }

    fun fmtTime(ms: Double): String = when {
        ms >= 60000.0 -> "1 min"
        ms >= 1000.0 -> {
            val s = ms / 1000.0
            if (Math.abs(s - Math.round(s)) < 0.05) "${Math.round(s)}s"
            else String.format(java.util.Locale.US, "%.1fs", s)
        }
        ms == Math.floor(ms) -> "${ms.toLong()}ms"
        else -> String.format(java.util.Locale.US, "%.1fms", ms)
    }
    var dotsOn = true
    var glass = true
    var volKeys = false
    var opacity = 80                   // 10..100
    var mainSize = 40                  // dp (7..40)  - MAIN dot ka size
    var subSize = 32                   // dp (7..40)  - SUB dots ka size
    var barVertical = false            // collapsed moving bar: false=horizontal, true=vertical
    var current = "A"

    fun group(g: String): Group = groups.getOrPut(g) { Group() }

    fun save(ctx: Context) {
        try {
            val gj = JSONObject()
            for (g in GROUPS) {
                val grp = group(g)
                val o = JSONObject()
                val m = grp.main
                if (m != null) o.put("m", JSONArray().put(m[0]).put(m[1]))
                val s = JSONArray()
                for (p in ArrayList(grp.subs)) s.put(JSONArray().put(p[0]).put(p[1]))
                o.put("s", s)
                gj.put(g, o)
            }
            val root = JSONObject()
            root.put("g", gj)
            root.put("total", speed)
            root.put("dots", dotsOn)
            root.put("glass", glass)
            root.put("vol", volKeys)
            root.put("opacity", opacity)
            root.put("msize", mainSize)
            root.put("ssize", subSize)
            root.put("cur", current)
            root.put("quick", ArrayList(quick).joinToString(""))
            root.put("barv", barVertical)
            ctx.getSharedPreferences("radhey", Context.MODE_PRIVATE)
                .edit().putString("d2", root.toString()).apply()
        } catch (_: Exception) {
        }
    }

    fun load(ctx: Context) {
        try {
            val s = ctx.getSharedPreferences("radhey", Context.MODE_PRIVATE)
                .getString("d2", null) ?: return
            val root = JSONObject(s)
            val gj = root.optJSONObject("g")
            if (gj != null) {
                for (g in GROUPS) {
                    val o = gj.optJSONObject(g) ?: continue
                    val grp = Group()
                    val m = o.optJSONArray("m")
                    if (m != null && m.length() == 2) grp.main = intArrayOf(m.getInt(0), m.getInt(1))
                    val sa = o.optJSONArray("s")
                    if (sa != null) {
                        for (i in 0 until sa.length()) {
                            val p = sa.getJSONArray(i)
                            grp.subs.add(intArrayOf(p.getInt(0), p.getInt(1)))
                        }
                    }
                    groups[g] = grp
                }
            }
            speed = root.optDouble("total", 60.0).coerceIn(MIN_MS, MAX_MS)
            dotsOn = root.optBoolean("dots", true)
            glass = root.optBoolean("glass", true)
            volKeys = root.optBoolean("vol", false)
            opacity = root.optInt("opacity", 80).coerceIn(10, 100)
            val oldSize = root.optInt("size", -1)      // purani save me ek hi size tha
            subSize = root.optInt("ssize", if (oldSize > 0) oldSize else 32).coerceIn(7, 40)
            mainSize = root.optInt("msize", if (oldSize > 0) oldSize + 8 else 40).coerceIn(7, 40)
            val c = root.optString("cur", "A")
            current = if (GROUPS.contains(c)) c else "A"
            quick.clear()
            for (ch in root.optString("quick", "")) {
                val qg = ch.toString()
                if ((qg == "A" || qg == "B") && !quick.contains(qg)) quick.add(qg)
            }
            barVertical = root.optBoolean("barv", false)
        } catch (_: Exception) {
        }
    }
}
