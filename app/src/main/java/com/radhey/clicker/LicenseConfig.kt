package com.radhey.clicker

/**
 * APK BUILD KARNE SE PEHLE SIRF YE DATE BADLO.   Format: yyyy-MM-dd
 * Is date ke din ke aakhir tak (raat 11:59 baje tak) APK chalega, uske baad sab band + expire message.
 * Ye date APK ke andar pakki hoti hai: kisi bhi phone par install karo, wahi date lagegi.
 * Example: 6 mahine ke liye  ->  aaj se 6 mahine baad ki date.
 */
object LicenseConfig {
    const val EXPIRY_DATE = "2027-05-24"
}
