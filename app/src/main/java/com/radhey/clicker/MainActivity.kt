package com.radhey.clicker

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.text.InputType
import android.view.View
import android.widget.EditText
import android.provider.Settings
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {

    private lateinit var statusTv: TextView

    private var shownExpired: Boolean? = null
    private var secretTaps = 0
    private var lastTapAt = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        CrashLog.install(applicationContext)
    }

    override fun onResume() {
        super.onResume()
        render(false)
    }

    /** License valid = normal screen, expired = message screen. */
    private fun render(force: Boolean) {
        val expired = !License.isValid(this)
        if (force || shownExpired != expired) {
            shownExpired = expired
            if (expired) buildExpiredUi() else buildUi()
        }
        if (!expired) updateStatus()
    }

    // ---- hidden admin: chhoti grey line ("Real tap clicker...") par 10 tap
    private fun secretLabel(): TextView {
        val t = label("Real tap clicker + floating panel", "#8B949E", 12f)
        t.setPadding(0, dp(8), 0, dp(8))
        t.setOnClickListener {
            val now = SystemClock.elapsedRealtime()
            secretTaps = if (now - lastTapAt > 1500L) 1 else secretTaps + 1
            lastTapAt = now
            if (secretTaps >= 10) {
                secretTaps = 0
                askPassword()
            }
        }
        return t
    }

    private fun askPassword() {
        val et = EditText(this)
        et.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        et.hint = "Admin password"
        val box = LinearLayout(this)
        box.setPadding(dp(20), dp(8), dp(20), 0)
        box.addView(et, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        AlertDialog.Builder(this)
            .setTitle("Admin")
            .setView(box)
            .setPositiveButton("OK") { _, _ ->
                if (License.checkPassword(et.text.toString())) buildAdminUi() else toast("Wrong password")
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun buildExpiredUi() {
        val scroll = ScrollView(this)
        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        col.setPadding(dp(20), dp(24), dp(20), dp(24))
        col.setBackgroundColor(Color.parseColor("#0D1117"))
        scroll.addView(col)
        col.addView(label("RADHEY", "#FFD700", 30f, true))
        col.addView(secretLabel())
        val msg = label(License.EXPIRED_MSG, "#FF6B6B", 16f, true)
        msg.setPadding(dp(8), dp(40), dp(8), dp(8))
        col.addView(msg)
        setContentView(scroll)
    }

    private fun buildAdminUi() {
        val scroll = ScrollView(this)
        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        col.setPadding(dp(20), dp(24), dp(20), dp(24))
        col.setBackgroundColor(Color.parseColor("#0D1117"))
        scroll.addView(col)

        col.addView(label("ADMIN", "#FFD700", 28f, true))
        col.addView(label("Set life time for this APK", "#C9D1D9", 14f, true))

        val num = EditText(this)
        num.inputType = InputType.TYPE_CLASS_NUMBER
        num.hint = "Number (e.g. 10)"
        num.setHintTextColor(Color.parseColor("#6E7681"))
        num.setTextColor(Color.WHITE)
        num.textSize = 22f
        num.gravity = Gravity.CENTER
        val nlp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        nlp.setMargins(dp(8), dp(16), dp(8), dp(8))
        col.addView(num, nlp)

        val names = listOf("Minutes", "Hours", "Days", "Years")
        val mult = longArrayOf(60_000L, 3_600_000L, 86_400_000L, 365L * 86_400_000L)
        var sel = 2
        val btns = ArrayList<Button>()
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL

        fun paint() {
            for (i in btns.indices) {
                val d = GradientDrawable()
                d.setColor(Color.parseColor(if (i == sel) "#FF9500" else "#30363D"))
                d.cornerRadius = dp(10).toFloat()
                btns[i].background = d
            }
        }

        for (i in names.indices) {
            val b = Button(this)
            b.text = names[i]
            b.setTextColor(Color.WHITE)
            b.textSize = 12f
            b.isAllCaps = false
            val lp = LinearLayout.LayoutParams(0, dp(46), 1f)
            lp.setMargins(dp(3), dp(3), dp(3), dp(3))
            b.layoutParams = lp
            b.setOnClickListener {
                sel = i
                paint()
            }
            btns.add(b)
            row.addView(b)
        }
        paint()
        col.addView(row)

        col.addView(button("SET LIFE TIME", "#34C759") {
            val n = num.text.toString().trim().toLongOrNull()
            if (n == null || n <= 0L || n > 1_000_000L) {
                toast("Valid number daalo")
            } else {
                License.activate(this, n * mult[sel])
                ClickService.instance?.licenseRenewed()
                toast("Saved")
                render(true)
            }
        })
        col.addView(button("BACK", "#555555") { render(true) })
        setContentView(scroll)
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun label(text: String, color: String, size: Float, bold: Boolean = false): TextView {
        val t = TextView(this)
        t.text = text
        t.setTextColor(Color.parseColor(color))
        t.textSize = size
        t.gravity = Gravity.CENTER
        t.setPadding(0, dp(4), 0, dp(4))
        if (bold) t.setTypeface(null, Typeface.BOLD)
        return t
    }

    private fun button(text: String, color: String, click: () -> Unit): Button {
        val b = Button(this)
        b.text = text
        b.setTextColor(Color.WHITE)
        b.textSize = 14f
        val d = GradientDrawable()
        d.setColor(Color.parseColor(color))
        d.cornerRadius = dp(12).toFloat()
        b.background = d
        val lp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, dp(52)
        )
        lp.setMargins(dp(8), dp(5), dp(8), dp(5))
        b.layoutParams = lp
        b.setOnClickListener { click() }
        return b
    }

    private fun buildUi() {
        val scroll = ScrollView(this)
        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        col.setPadding(dp(20), dp(24), dp(20), dp(24))
        col.setBackgroundColor(Color.parseColor("#0D1117"))
        scroll.addView(col)

        col.addView(label("RADHEY", "#FFD700", 30f, true))
        col.addView(secretLabel())

        statusTv = label("", "#58A6FF", 14f, true)
        statusTv.setPadding(0, dp(14), 0, dp(10))
        col.addView(statusTv)

        col.addView(label("STEP 1 - Sirf ek permission chahiye", "#C9D1D9", 13f, true))

        col.addView(button("1) ACCESSIBILITY SETTINGS KHOLO", "#FF9500") {
            try {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            } catch (_: Exception) {
                toast("Settings > Accessibility manually kholo")
            }
        })

        col.addView(button("Toggle grey hai? APP INFO kholo", "#6E4B00") {
            try {
                val i = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                i.data = Uri.parse("package:$packageName")
                startActivity(i)
            } catch (_: Exception) {
                toast("Settings > Apps > Radhey kholo")
            }
        })

        col.addView(label("STEP 2 - Panel", "#C9D1D9", 13f, true))

        col.addView(button("SHOW PANEL", "#34C759") {
            val s = ClickService.instance
            if (s == null) {
                toast("Pehle Accessibility me Radhey ko ON karo")
            } else {
                s.showPanel()
                toast("Panel screen par aa gaya - home/kisi bhi app me jao")
            }
        })

        col.addView(button("HIDE PANEL", "#5D4E37") {
            ClickService.instance?.hidePanel()
        })

        val help = label(
            "Kaise use kare:\n\n" +
                    "1. Accessibility me 'Radhey Clicker' ON karo.\n" +
                    "   (Android 13+: toggle grey ho to APP INFO > 3 dot menu > 'Allow restricted settings', phir dubara try karo.)\n\n" +
                    "2. Panel me group chip (A ya B) chuno.\n" +
                    "3. '+ MAIN' dabao -> screen par jahan click chahiye wahan TAP karo.\n" +
                    "   Aur jagah chahiye to '+ SUB' se add karo.\n" +
                    "4. Panel ke upar 'OFF' pe tap karo -> 'ON'.\n" +
                    "5. Ab chip (A, B, C...) dabao -> us group ke saare click real tap ke saath chalenge.\n\n" +
                    "Dot hilana ho: 'MOVE: ON' karo, dot drag karo, phir 'MOVE: OFF'.\n" +
                    "Bluetooth keyboard ho to A, B keys bhi chalengi. 'VOL KEYS' ON karo to Volume Up = fire.\n\n" +
                    "Tips:\n" +
                    "- Panel ko upar title 'Radhey' pakad ke khiskao, '-' se chhota karo.\n" +
                    "- Panel ke neeche koi target ho to panel hata ke rakho.\n" +
                    "- Xiaomi/Oppo/Vivo/Samsung: Battery > Radhey > 'No restrictions' aur Autostart ON rakho, warna service band ho jati hai.\n" +
                    "- Positions screen coordinates hain; phone rotate karne par dobara set karo.",
            "#8B949E", 12f
        )
        help.gravity = Gravity.START
        help.setPadding(dp(8), dp(14), dp(8), dp(8))
        col.addView(help)

        // pichla error/crash (agar hua ho) - developer ko bhejne ke liye
        val err = CrashLog.last(this)
        if (err.isNotEmpty()) {
            col.addView(label("LAST ERROR (developer ko bhejo)", "#FF9500", 12f, true))
            val et = label(err, "#FF6B6B", 11f)
            et.gravity = Gravity.START
            et.setPadding(dp(8), dp(4), dp(8), dp(8))
            et.setTextIsSelectable(true)
            col.addView(et)
            col.addView(button("CLEAR ERROR", "#555555") {
                CrashLog.clear(this)
                render(true)
            })
        }

        setContentView(scroll)
    }

    private fun updateStatus() {
        if (ClickService.isRunning()) {
            statusTv.text = "SERVICE ON - panel use karo"
            statusTv.setTextColor(Color.parseColor("#34C759"))
        } else {
            statusTv.text = "SERVICE OFF - Accessibility me ON karo"
            statusTv.setTextColor(Color.parseColor("#FF6B6B"))
        }
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
    }
}
