package com.radhey.clicker

import android.content.Context
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Crash / gesture error ka chhota record. Home screen par "LAST ERROR" me dikhta hai (developer ko bhejne ke liye). */
object CrashLog {
    private const val PREFS = "radhey_crash"
    private var installed = false

    @Synchronized
    fun install(ctx: Context) {
        if (installed) return
        installed = true
        val app = ctx.applicationContext
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            try {
                record(app, "CRASH on " + t.name, e)
            } catch (_: Throwable) {
            }
            if (prev != null) prev.uncaughtException(t, e)
        }
    }

    fun record(ctx: Context, where: String, e: Throwable) {
        val sb = StringBuilder()
        sb.append(where).append("\n").append(e.javaClass.simpleName).append(": ").append(e.message ?: "")
        for (el in e.stackTrace.take(8)) sb.append("\n  at ").append(el.toString())
        save(ctx, sb.toString())
    }

    fun note(ctx: Context, text: String) {
        save(ctx, text)
    }

    private fun save(ctx: Context, body: String) {
        try {
            val time = SimpleDateFormat("dd/MM HH:mm:ss", Locale.US).format(Date())
            ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString("last", "[" + time + "] " + body).commit()
        } catch (_: Throwable) {
        }
    }

    fun last(ctx: Context): String {
        return try {
            ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("last", "") ?: ""
        } catch (_: Throwable) {
            ""
        }
    }

    fun clear(ctx: Context) {
        try {
            ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove("last").commit()
        } catch (_: Throwable) {
        }
    }
}
