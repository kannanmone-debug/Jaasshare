package com.example.data

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.ln
import kotlin.math.pow

object FormatUtils {

    fun formatBytes(bytes: Long): String {
        if (bytes < 1024L) return "$bytes B"
        val unit = 1024.0
        val exp = (ln(bytes.toDouble()) / ln(unit)).toInt().coerceAtMost(4)
        val suffix = "KMGT"[exp - 1]
        val value = bytes / unit.pow(exp.toDouble())
        return String.format(Locale.US, "%.1f %sB", value, suffix)
    }

    fun formatSpeed(bytesPerSec: Long): String {
        if (bytesPerSec <= 0L) return "0 B/s"
        return "${formatBytes(bytesPerSec)}/s"
    }

    fun formatEta(seconds: Long): String {
        if (seconds <= 0L) return "--"
        val hrs = seconds / 3600
        val mins = (seconds % 3600) / 60
        val secs = seconds % 60
        return when {
            hrs > 0 -> "${hrs}h ${mins}m"
            mins > 0 -> "${mins}m ${secs}s"
            else -> "${secs}s"
        }
    }

    /**
     * Formats completed transfer duration into readable units:
     * - Under 1 min: "12 sec" (or "< 1 sec" if > 0 ms and < 1000 ms)
     * - 1 min to 59 min: "1 min 25 sec" / "4 min 32 sec"
     * - 1 hr or more: "1 hr 12 min 08 sec"
     */
    fun formatDuration(durationMillis: Long): String {
        if (durationMillis <= 0L) return "0 sec"
        val totalSeconds = durationMillis / 1000L
        if (totalSeconds <= 0L) return "< 1 sec"
        val hrs = totalSeconds / 3600L
        val mins = (totalSeconds % 3600L) / 60L
        val secs = totalSeconds % 60L
        return when {
            hrs > 0L -> String.format(Locale.US, "%d hr %02d min %02d sec", hrs, mins, secs)
            mins > 0L -> String.format(Locale.US, "%d min %02d sec", mins, secs)
            else -> "$secs sec"
        }
    }

    fun formatTimestamp(millis: Long): String {
        val fmt = SimpleDateFormat("MMM d, HH:mm", Locale.getDefault())
        return fmt.format(Date(millis))
    }

    fun shortChecksum(hex: String): String {
        if (hex.length <= 16) return hex
        return "${hex.take(8)}…${hex.takeLast(8)}"
    }
}
