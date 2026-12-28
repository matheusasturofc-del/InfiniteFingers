package app.infinitefingers.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class HandFilterTest {
    private val filter = HandFilter()

    /** Mão com 0,2 de tamanho e pulso em ([x], [y]). */
    private fun hand(x: Float, y: Float = 1f) = Hand(
        FloatArray(42) { if (it % 2 == 0) x + (it / 2 % 4) * .01f else y - (it / 2) * .2f / 9 }, FloatArray(63) { it * .001f }
    )

    @Test fun steadyHandStopsShaking() {
        var worst = 0f
        for (i in 0 until 60) {
            val h = filter.next(i / 20f, hand(.5f + if (i % 2 == 0) .004f else -.004f))!!
            if (i > 20) worst = maxOf(worst, abs(h.p(0).x - .5f))
        }
        assertTrue("tremor $worst", worst < .0025f)
    }

    @Test fun fastHandHasLittleLag() {
        var x = .1f; var out = 0f
        for (i in 0 until 12) { x = .1f + i * .06f; out = filter.next(i / 15f, hand(x))!!.p(0).x }
        assertTrue("atraso ${x - out}", x - out < .02f)
    }

    @Test fun impossibleJumpNeedsConfirmation() {
        filter.next(0f, hand(.2f))
        assertNull(filter.next(.07f, hand(.8f)))
        assertEquals(.2f, filter.next(.14f, hand(.2f))!!.p(0).x, .001f)
        assertNull(filter.next(.21f, hand(.8f)))
        assertEquals(.8f, filter.next(.28f, hand(.8f))!!.p(0).x, .001f)
    }

    @Test fun handReturningAfterGapIsAcceptedAtOnce() {
        filter.next(0f, hand(.2f))
        assertNotNull(filter.next(1f, hand(.8f)))
    }
}
