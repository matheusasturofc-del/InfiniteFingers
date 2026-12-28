package app.infinitefingers.engine

import kotlin.math.PI
import kotlin.math.hypot
import kotlin.math.max

/**
 * Limpa a saída do detector antes de virar gesto:
 * - um salto impossível (o detector confundiu o rosto com a mão) só vale se o quadro seguinte confirmar;
 * - cada ponto passa por um filtro One-Euro: firme com a mão parada, sem atraso quando ela se move.
 */
class HandFilter {
    private var last: Hand? = null
    private var lastAt = 0f
    private var suspect: V2? = null
    private val speed = FloatArray(21)

    /** Mão filtrada no instante [t] (s), ou null se este quadro deve ser ignorado. */
    fun next(t: Float, h: Hand): Hand? {
        val old = last; val dt = t - lastAt
        if (old == null || dt <= 0f || dt > GAP) return accept(t, h, fresh = true)
        if ((h.palm - old.palm).len() > JUMP * max(h.scale, old.scale)) {
            val s = suspect
            if (s != null && (h.palm - s).len() < h.scale) return accept(t, h, fresh = true)
            suspect = h.palm
            return null
        }
        val screen = FloatArray(42); val world = FloatArray(63)
        for (i in 0 until 21) {
            val dx = h.screen[i * 2] - old.screen[i * 2]; val dy = h.screen[i * 2 + 1] - old.screen[i * 2 + 1]
            speed[i] += (hypot(dx, dy) / h.scale / dt - speed[i]) * alpha(3f, dt)
            val a = alpha(CUTOFF + BETA * speed[i], dt)
            screen[i * 2] = old.screen[i * 2] + dx * a
            screen[i * 2 + 1] = old.screen[i * 2 + 1] + dy * a
            for (k in i * 3..i * 3 + 2) world[k] = old.world[k] + (h.world[k] - old.world[k]) * a
        }
        return accept(t, Hand(screen, world), fresh = false)
    }

    private fun accept(t: Float, h: Hand, fresh: Boolean): Hand {
        if (fresh) speed.fill(0f)
        last = h; lastAt = t; suspect = null
        return h
    }

    private fun alpha(cutoff: Float, dt: Float): Float { val r = 2 * PI.toFloat() * cutoff * dt; return r / (r + 1) }

    private companion object {
        const val GAP = .3f
        /** Em "tamanhos de mão" entre dois quadros; uma sacudida forte fica abaixo de 1. */
        const val JUMP = 1.6f
        const val CUTOFF = 2.5f
        const val BETA = 5f
    }
}
