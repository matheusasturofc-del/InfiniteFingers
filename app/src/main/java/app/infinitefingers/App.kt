package app.infinitefingers

import android.app.ActivityManager
import android.app.Application
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import java.io.File

/** Guarda o motivo de um fechamento inesperado, para a próxima abertura mostrar na tela. Nada sai do aparelho. */
class App : Application() {
    override fun onCreate() {
        super.onCreate()
        val system = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            runCatching { file(this).writeText(e.stackTraceToString().take(3000)) }
            system?.uncaughtException(t, e)
        }
    }

    companion object {
        private fun file(c: Context) = File(c.filesDir, "falha.txt")

        /** Texto da última falha (uma única vez), ou null se o app fechou normalmente. */
        fun takeCrash(c: Context): String? {
            val java = file(c).takeIf { it.exists() }?.let { f -> f.readText().also { f.delete() } }
            val detail = java ?: nativeCrash(c) ?: return null
            return "Infinite Fingers ${BuildConfig.VERSION_NAME}\n" +
                "${Build.MODEL}, Android ${Build.VERSION.RELEASE}, ${Build.SUPPORTED_ABIS.joinToString()}\n\n$detail"
        }

        /** Falhas dentro de bibliotecas nativas não passam pelo tratador acima; o Android 11+ as registra. */
        private fun nativeCrash(c: Context): String? {
            if (Build.VERSION.SDK_INT < 30) return null
            val last = c.getSystemService(ActivityManager::class.java)
                .getHistoricalProcessExitReasons(null, 0, 1).firstOrNull() ?: return null
            val prefs = c.getSharedPreferences("falhas", Context.MODE_PRIVATE)
            if (prefs.getLong("visto", 0) == last.timestamp) return null
            prefs.edit().putLong("visto", last.timestamp).apply()
            return if (last.reason == ApplicationExitInfo.REASON_CRASH_NATIVE) "Falha nativa: ${last.description}, sinal ${last.status}" else null
        }
    }
}
