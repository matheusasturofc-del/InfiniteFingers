package app.infinitefingers.engine

import kotlin.math.acos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sqrt

data class V2(val x: Float, val y: Float) {
    operator fun plus(o: V2) = V2(x + o.x, y + o.y)
    operator fun minus(o: V2) = V2(x - o.x, y - o.y)
    operator fun times(k: Float) = V2(x * k, y * k)
    fun len() = hypot(x, y)
    fun norm(): V2 = len().let { if (it < 1e-6f) V2(0f, -1f) else V2(x / it, y / it) }
    fun lerp(o: V2, k: Float) = V2(x + (o.x - x) * k, y + (o.y - y) * k)
}

enum class Pose { NONE, ONE, TWO_APART, TWO_JOINED, CROSSED, OPEN, FIST }

/**
 * Uma mão detectada, com os 21 pontos do MediaPipe.
 *
 * [screen]: x,y intercalados no espaço da tela: x em 0..1, y em 0..altura/largura, para baixo.
 * [world]: x,y,z intercalados em metros. As dobras dos dedos são medidas aqui, em 3D,
 * porque em 2D um dedo apontado para a câmera parece dobrado.
 */
class Hand(private val screen: FloatArray, private val world: FloatArray) {
    fun p(i: Int) = V2(screen[i * 2], screen[i * 2 + 1])

    val scale: Float = max((p(0) - p(9)).len(), (p(5) - p(17)).len() * 1.3f).coerceAtLeast(1e-3f)
    val indexTip get() = p(8)
    val middleTip get() = p(12)
    val palm: V2 get() = (p(0) + p(5) + p(17)) * (1f / 3f)
    val indexDir: V2 get() = (p(8) - p(6)).norm()
    val middleDir: V2 get() = (p(12) - p(10)).norm()

    /** Direção para onde a mão aponta (base dos dedos -> pontas). */
    val aim: V2 get() = ((p(8) + p(12)) * .5f - (p(5) + p(9)) * .5f).norm()

    /** Distância entre as pontas do indicador e do médio, em "tamanhos de mão". */
    val gap: Float = (p(12) - p(8)).len() / scale

    private fun w(i: Int, k: Int) = world[i * 3 + k]

    /** Ângulo de dobra (graus) do dedo cuja base é [mcp]: 0 = esticado. */
    fun curl(mcp: Int): Float {
        var dot = 0f; var a = 0f; var b = 0f
        for (k in 0..2) {
            val u = w(mcp + 1, k) - w(mcp, k)
            val v = w(mcp + 3, k) - w(mcp + 2, k)
            dot += u * v; a += u * u; b += v * v
        }
        val d = sqrt(a * b)
        return if (d < 1e-9f) 180f else Math.toDegrees(acos((dot / d).coerceIn(-1f, 1f)).toDouble()).toFloat()
    }

    /** Ordem das pontas em relação às bases, em 3D: negativo = médio cruzado por cima do indicador. */
    val cross: Float = run {
        var dot = 0f; var n = 0f
        for (k in 0..2) {
            val u = w(9, k) - w(5, k)
            dot += (w(12, k) - w(8, k)) * u; n += u * u
        }
        if (n < 1e-9f) 1f else dot / n
    }

    val pose: Pose = run {
        val i = curl(5); val m = curl(9); val r = curl(13); val l = curl(17)
        val spread = (p(8) - p(20)).len() / scale
        when {
            i < EXT && m < EXT && r < EXT && l < EXT && spread > .55f -> Pose.OPEN
            i < EXT && m < EXT && r > EXT && l > EXT ->
                if (cross < -.3f) Pose.CROSSED else if (gap > .4f) Pose.TWO_APART else Pose.TWO_JOINED
            i < EXT && m > FOLD -> Pose.ONE
            i > FOLD && m > FOLD && r > FOLD && l > FOLD -> Pose.FIST
            else -> Pose.NONE
        }
    }

    private companion object {
        const val EXT = 60f
        const val FOLD = 80f
    }
}
