package pl.ekim.fm1_flasher

import android.content.Context
import android.os.Build
import java.time.Instant

internal object ErrorLog {
    fun latest(context: Context): String? =
        context.getSharedPreferences("diagnostics", 0).getString("lastFailure", null)

    fun record(context: Context, category: String, stage: String, error: Throwable, detail: String? = null) {
        val report = buildString {
            appendLine("jukebox ${BuildConfig.VERSION_NAME} · ${Instant.now()}")
            appendLine("Android ${Build.VERSION.SDK_INT} · ${Build.MANUFACTURER} ${Build.MODEL}")
            appendLine("$category · $stage")
            detail?.let { appendLine(it) }
            generateSequence(error) { it.cause }.take(5).forEach {
                appendLine("${it.javaClass.simpleName}: ${it.message.orEmpty()}")
                it.suppressed.take(2).forEach { cause -> appendLine("  also: ${cause.message}") }
                it.stackTrace.firstOrNull()?.let { frame -> appendLine("  at $frame") }
            }
        }
        context.getSharedPreferences("diagnostics", 0).edit().putString("lastFailure", report).apply()
    }
}
