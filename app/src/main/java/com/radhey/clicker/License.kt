package com.radhey.clicker

import android.content.Context
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * License:
 *  - Expiry date APK ke andar baked hai (LicenseConfig.EXPIRY_DATE). Install/reinstall/data clear se koi farak nahi.
 *  - Hidden admin se set kiya hua time SIRF us phone par baked date ki jagah leta hai (jis phone me admin ne set kiya).
 *  - Phone ki clock peeche karne par bhi lock (last seen time se check).
 *  - Expiry time app me kahin dikhta nahi.
 */
object License {
    const val EXPIRED_MSG =
        "This version has expired due to Android updates. " +
        "Please renew your APK - contact your IT admin or developer to renew your codes.\n\n" +
        "Gotam Kumar\n" +
        "Sortcore Technology IT Company\n" +
        "www.sortcore.in\n" +
        "+91 9478903677"

    private const val PREFS = "radhey_lic"
    private const val K_EXP = "e"
    private const val K_SEEN = "s"
    private const val ROLLBACK_TOLERANCE_MS = 10 * 60 * 1000L
    private const val MAX_MS = 100L * 365L * 86_400_000L

    // password plain text me nahi, salted SHA-256 hash me
    private const val SALT = "radhey|lic|v1|"
    private const val PASS_SHA256 = "ee08ac744b02acf4b604241470e731cf2aecd834d5d1f0bd3b608b08358cd800"

    fun checkPassword(input: String): Boolean {
        return try {
            val h = MessageDigest.getInstance("SHA-256").digest((SALT + input).toByteArray(Charsets.UTF_8))
            h.joinToString("") { "%02x".format(it) } == PASS_SHA256
        } catch (_: Exception) {
            false
        }
    }

    /** APK me baked date ka aakhri pal (us din ki raat 11:59:59). Date galat likhi ho to 0 = expired. */
    private fun bakedExpiryMs(): Long {
        return try {
            val f = SimpleDateFormat("yyyy-MM-dd", Locale.US)
            f.isLenient = false
            val d = f.parse(LicenseConfig.EXPIRY_DATE)
            if (d == null) 0L else d.time + 86_400_000L - 1L
        } catch (_: Exception) {
            0L
        }
    }

    @Synchronized
    fun isValid(ctx: Context): Boolean {
        val sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val adminExp = sp.getLong(K_EXP, 0L)                       // sirf jis phone me admin ne set kiya
        val exp = if (adminExp > 0L) adminExp else bakedExpiryMs() // warna APK ki baked date
        val seen = sp.getLong(K_SEEN, 0L)
        val now = System.currentTimeMillis()
        if (exp <= 0L) return false
        if (now < seen - ROLLBACK_TOLERANCE_MS) return false      // clock peeche ki gayi
        if (now > seen) sp.edit().putLong(K_SEEN, now).apply()
        return now < exp
    }

    /** Admin: abhi se durationMs ke liye license. */
    @Synchronized
    fun activate(ctx: Context, durationMs: Long) {
        val now = System.currentTimeMillis()
        val d = durationMs.coerceIn(60_000L, MAX_MS)
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putLong(K_EXP, now + d)
            .putLong(K_SEEN, now)
            .commit()
    }
}
