package com.boostimise.enhancer

import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.roundToInt

// Small formatting helpers shared by the screens (the same wording as the Windows app).

fun formatBytes(n: Long): String = when {
    n < 1024 -> "$n B"
    n < 1024L * 1024 -> "${(n / 1024.0).roundToInt()} KB"
    else -> String.format(Locale.US, "%.1f MB", n / 1048576.0)
}

fun fmt1(v: Double): String = String.format(Locale.US, "%.1f", v)
fun fmt2(v: Double): String = String.format(Locale.US, "%.2f", v)

/** Milliseconds since 1970 of an ISO time as the database writes it ("2026-12-17T00:00:00+00:00", "... 00:00:00+00"). */
fun parseIso(iso: String?): Long? {
    if (iso.isNullOrBlank()) return null
    var s = iso.trim().replace(' ', 'T')
    if (Regex("[+-]\\d\\d$").containsMatchIn(s)) s += ":00"          // "+00" -> "+00:00"
    return try {
        OffsetDateTime.parse(s).toInstant().toEpochMilli()
    } catch (_: Exception) {
        try {
            Instant.parse(s).toEpochMilli()
        } catch (_: Exception) {
            try {
                LocalDateTime.parse(s).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
            } catch (_: Exception) {
                null
            }
        }
    }
}

/** "soon", "12m", "3h 20m": how long until an ISO time. */
fun formatResetIn(iso: String?): String {
    val at = parseIso(iso) ?: return "soon"
    val ms = at - System.currentTimeMillis()
    if (ms <= 0) return "soon"
    val h = (ms / 3_600_000).toInt()
    val m = (ms % 3_600_000 / 60_000).toInt()
    return if (h > 0) "${h}h ${m}m" else "${m}m"
}

private fun localDateTime(iso: String?): LocalDateTime? =
    parseIso(iso)?.let { LocalDateTime.ofInstant(Instant.ofEpochMilli(it), ZoneId.systemDefault()) }

/** "Dec 16, 3:45 PM" */
fun formatShortDateTime(iso: String?): String {
    val d = localDateTime(iso) ?: return "-"
    val mon = d.month.getDisplayName(TextStyle.SHORT, Locale.ENGLISH)
    val h12 = if (d.hour % 12 == 0) 12 else d.hour % 12
    return "$mon ${d.dayOfMonth}, $h12:${"%02d".format(d.minute)} ${if (d.hour < 12) "AM" else "PM"}"
}

/** "December 2026" */
fun formatMonthYear(iso: String?): String {
    val d = localDateTime(iso) ?: return ""
    return "${d.month.getDisplayName(TextStyle.FULL, Locale.ENGLISH)} ${d.year}"
}

/** "12/31/2026" */
fun formatDate(iso: String?): String {
    val d = localDateTime(iso) ?: return ""
    return "%02d/%02d/%d".format(d.monthValue, d.dayOfMonth, d.year)
}

fun currentMonthName(): String = LocalDate.now().month.getDisplayName(TextStyle.FULL, Locale.ENGLISH)

/** "Dec 5" for a "yyyy-mm-dd" day. */
fun formatDay(day: String): String = try {
    val d = LocalDate.parse(day.take(10))
    "${d.month.getDisplayName(TextStyle.SHORT, Locale.ENGLISH)} ${d.dayOfMonth}"
} catch (_: Exception) {
    day
}

private val SYMBOLS = mapOf("USD" to "$", "EUR" to "€", "GBP" to "£", "BDT" to "৳", "INR" to "₹", "JPY" to "¥", "AUD" to "A$", "CAD" to "CA$")

fun formatPrice(cents: Int, currency: String?): String {
    val amount = cents / 100.0
    val text = if (cents % 100 != 0) String.format(Locale.US, "%,.2f", amount) else String.format(Locale.US, "%,.0f", amount)
    val sym = SYMBOLS[(currency ?: "").uppercase()]
    return if (sym != null) "$sym$text" else String.format(Locale.US, "%.2f %s", amount, currency ?: "")
}

fun plural(n: Int, one: String, many: String = one + "s"): String = if (n == 1) one else many

/** A flag as two regional-indicator characters ("BD" -> the flag of Bangladesh). */
fun flagEmoji(region: String): String {
    if (region.length != 2) return "🏳"
    val a = Character.toChars(0x1F1E6 + (region[0].uppercaseChar() - 'A'))
    val b = Character.toChars(0x1F1E6 + (region[1].uppercaseChar() - 'A'))
    return String(a) + String(b)
}
