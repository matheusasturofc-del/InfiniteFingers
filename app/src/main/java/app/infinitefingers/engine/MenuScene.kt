package app.infinitefingers.engine

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/** Animação do menu: azul e vermelho orbitam, fundem-se no roxo do estilo escolhido e recomeçam. */
class MenuScene {
    val frame = FxFrame()
    private var t = 0f

    fun restart() { t = 0f }

    fun step(dt: Float, aspect: Float): FxFrame {
        t = (t + dt) % CYCLE
        val f = frame
        val c = V2(.5f, aspect * .43f)
        val k = ((t - ORBIT) / FUSE).coerceIn(0f, 1f)
        val far = .21f * (1f - k * k)
        fun at(time: Float, side: Float): V2 {
            val a = time * 1.5f + k * k * 2f * PI.toFloat()
            return c + V2(cos(a) * side, sin(a) * .55f * side) * far
        }
        val on = min(1f, t / .5f) * (if (t < ORBIT + FUSE) 1f else 0f)
        for ((orb, trail, side) in listOf(Triple(f.blue, f.trailBlue, -1f), Triple(f.red, f.trailRed, 1f))) {
            val p = at(t, side)
            orb[0] = p.x; orb[1] = p.y; orb[2] = .062f; orb[3] = on
            for (i in 0 until FxFrame.TRAIL) { val q = at(t - .05f * i, side); trail[i * 2] = q.x; trail[i * 2 + 1] = q.y }
        }
        val s = t - ORBIT - FUSE
        val grow = (s / 1.4f).coerceIn(0f, 1f)
        f.charge = grow
        f.purple[0] = c.x; f.purple[1] = c.y
        f.purple[2] = .13f + .17f * grow * (2 - grow)
        f.purple[3] = if (s <= 0f) 0f else min(1f, s / .15f) * min(1f, (CYCLE - t) / .6f)
        return f
    }

    private companion object { const val ORBIT = 2.4f; const val FUSE = .9f; const val CYCLE = 8f }
}
