package com.boom.harmix.diagnostics

import android.os.Build
import android.util.Log
import com.boom.harmix.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList

data class AppLogEntry(
    val timestampMs: Long,
    val level: String,
    val tag: String,
    val message: String
) {
    fun formatLine(): String {
        val time = SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(Date(timestampMs))
        return "$time [$level/$tag] $message"
    }
}

/**
 * Lightweight thread-safe in-app diagnostic log ring buffer plus process logcat reader.
 * Powers the hidden 7-tap Log Report screen on the Home header logo.
 */
object AppLogger {
    private const val MAX_ENTRIES = 600
    private val entries = CopyOnWriteArrayList<AppLogEntry>()

    fun d(tag: String, message: String) {
        Log.d(tag, message)
        record("D", tag, message)
    }

    fun i(tag: String, message: String) {
        Log.i(tag, message)
        record("I", tag, message)
    }

    fun w(tag: String, message: String, error: Throwable? = null) {
        if (error != null) Log.w(tag, message, error) else Log.w(tag, message)
        val suffix = error?.let { " | ${it::class.java.simpleName}: ${it.message}" }.orEmpty()
        record("W", tag, "$message$suffix")
    }

    fun e(tag: String, message: String, error: Throwable? = null) {
        if (error != null) Log.e(tag, message, error) else Log.e(tag, message)
        val suffix = error?.let { " | ${it::class.java.simpleName}: ${it.message}" }.orEmpty()
        record("E", tag, "$message$suffix")
    }

    private fun record(level: String, tag: String, message: String) {
        entries.add(AppLogEntry(System.currentTimeMillis(), level, tag, message))
        while (entries.size > MAX_ENTRIES) {
            runCatching { entries.removeAt(0) }
        }
    }

    fun snapshot(): List<AppLogEntry> = entries.toList()

    fun clear() {
        entries.clear()
    }

    suspend fun readCombinedReport(): String = withContext(Dispatchers.IO) {
        val header = buildString {
            appendLine("=== Harmix Diagnostic Log Report ===")
            appendLine("App: v${BuildConfig.VERSION_NAME} (build ${BuildConfig.VERSION_CODE})")
            appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE}, SDK ${Build.VERSION.SDK_INT})")
            appendLine("Generated: ${SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())}")
            appendLine()
            appendLine("--- App Event Buffer (${entries.size} entries) ---")
            if (entries.isEmpty()) {
                appendLine("(No recorded events yet)")
            } else {
                entries.forEach { appendLine(it.formatLine()) }
            }
        }

        val logcat = runCatching {
            val pid = android.os.Process.myPid()
            val proc = Runtime.getRuntime().exec(arrayOf("logcat", "-d", "-t", "250", "--pid=$pid", "-v", "time"))
            val text = proc.inputStream.bufferedReader().use { it.readText() }.trim()
            proc.destroy()
            text
        }.getOrElse {
            // Fallback without --pid flag on older Android builds
            runCatching {
                val proc = Runtime.getRuntime().exec(arrayOf("logcat", "-d", "-t", "200", "-v", "time"))
                val text = proc.inputStream.bufferedReader().use { it.readText() }.trim()
                proc.destroy()
                text
            }.getOrDefault("")
        }

        buildString {
            append(header)
            if (logcat.isNotBlank()) {
                appendLine()
                appendLine("--- Process Logcat ---")
                appendLine(logcat)
            }
        }
    }
}
