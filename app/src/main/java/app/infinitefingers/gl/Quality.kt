package app.infinitefingers.gl

import android.app.ActivityManager
import android.content.Context
import android.os.Build

/** Ajustes de desempenho por classe de aparelho. */
class Quality(
    /** Usa a versão enxuta do shader (#define LITE). */
    val lite: Boolean,
    val renderWidth: Int,
    val minWidth: Int,
    /** Intervalo mínimo entre quadros desenhados. */
    val frameNanos: Long,
    /** Acima disto o quadro conta como lento e a resolução cai. */
    val slowSeconds: Float,
    /** Múltiplo de 16, exigência de alguns codificadores. */
    val videoWidth: Int,
    val videoBitrate: Int,
) {
    companion object {
        fun of(context: Context): Quality {
            val mem = ActivityManager.MemoryInfo()
            context.getSystemService(ActivityManager::class.java).getMemoryInfo(mem)
            // Galaxy A31 tem GPU fraca mesmo nas versões com mais memória.
            val light = Build.MODEL.startsWith("SM-A315") || mem.totalMem < 5_000_000_000L
            // No modo leve, 30 quadros firmes deixam processador livre para achar a mão.
            return if (light) Quality(true, 480, 320, 28_000_000L, 1 / 22f, 544, 7_000_000)
            else Quality(false, 720, 360, 12_000_000L, 1 / 35f, 720, 12_000_000)
        }
    }
}
