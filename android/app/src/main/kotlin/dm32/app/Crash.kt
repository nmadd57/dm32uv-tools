package dm32.app

import android.app.Application
import java.io.File

/** Saves the stack trace of an uncaught exception so the next launch can show what went wrong. */
object Crash {
    private fun file(app: Application) = File(app.filesDir, "crash.txt")

    fun install(app: Application, extra: () -> String) {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            runCatching {
                file(app).writeText("thread ${t.name}\n" + e.stackTraceToString().take(3500) + "\n" + runCatching(extra).getOrDefault(""))
            }
            previous?.uncaughtException(t, e)
        }
    }

    /** The report left by the previous run, if any (and forget it). */
    fun take(app: Application): String? = file(app).takeIf { it.exists() }?.let { f -> f.readText().also { f.delete() } }
}
