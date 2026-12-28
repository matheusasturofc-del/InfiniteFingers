package app.infinitefingers.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

class TechniqueEngineTest {
    private val sounds = mutableListOf<Sfx>()
    private val engine = TechniqueEngine { sounds += it }

    /** Mão sintética de frente para a câmera; tilt inclina indicador e médio (radianos, + = direita). */
    private fun hand(
        index: Boolean = false, middle: Boolean = false, ring: Boolean = false, pinky: Boolean = false,
        tilt: Pair<Float, Float> = -.25f to .25f, cx: Float = .5f, cy: Float = 1.2f,
    ): Hand {
        val s = FloatArray(42); val w = FloatArray(63)
        fun put(i: Int, x: Float, y: Float) {
            s[i * 2] = cx + x; s[i * 2 + 1] = cy + y
            w[i * 3] = x * .4f; w[i * 3 + 1] = y * .4f
        }
        put(0, 0f, 0f)
        for (i in 1..4) put(i, -.05f - .02f * i, -.04f * i)
        val angles = floatArrayOf(tilt.first, tilt.second, .1f, .3f)
        val ext = booleanArrayOf(index, middle, ring, pinky)
        for (f in 0..3) {
            val bx = -.075f + .05f * f; val by = -.25f
            val b = 5 + f * 4
            put(b, bx, by)
            val dx = sin(angles[f]); val dy = -cos(angles[f])
            if (ext[f]) for (j in 1..3) put(b + j, bx + dx * .07f * j, by + dy * .07f * j)
            else { put(b + 1, bx, by - .06f); put(b + 2, bx, by - .04f); put(b + 3, bx, by + .02f) }
        }
        return Hand(s, w)
    }

    private val one = { hand(index = true) }
    private val apart = { hand(index = true, middle = true) }
    private val joined = { hand(index = true, middle = true, tilt = .1f to -.02f) }

    /** Simula desenho a 60 qps com detecção a 30 qps. */
    private fun run(seconds: Float, h: (Float) -> Hand?) {
        val n = (seconds * 60).toInt()
        for (i in 0 until n) {
            if (i % 2 == 0) engine.onHand(h(i / 60f))
            engine.step(1 / 60f)
        }
    }

    private fun chargePurple() { run(.5f) { one() }; run(.5f) { apart() }; run(1.8f) { joined() } }

    @Test fun poses() {
        assertEquals(Pose.ONE, one().pose)
        assertEquals(Pose.TWO_APART, apart().pose)
        assertEquals(Pose.TWO_JOINED, joined().pose)
        assertEquals(Pose.CROSSED, hand(index = true, middle = true, tilt = .35f to -.35f).pose)
        assertEquals(Pose.OPEN, hand(true, true, true, true).pose)
        assertEquals(Pose.FIST, hand().pose)
    }

    @Test fun fullPurpleSequence() {
        run(.5f) { one() }; assertEquals(Phase.BLUE, engine.phase)
        run(.5f) { apart() }; assertEquals(Phase.BOTH, engine.phase)
        run(.5f) { joined() }; assertEquals(Phase.FUSING, engine.phase)
        run(1.3f) { joined() }; assertEquals(Phase.CHARGED, engine.phase)
        run(.2f) { t -> hand(true, true, tilt = .1f to -.02f, cy = 1.2f - t * 2.5f) }
        assertEquals(Phase.SHOT, engine.phase)
        run(.5f) { null }; assertEquals(Phase.BOOM, engine.phase)
        run(2f) { null }; assertEquals(Phase.IDLE, engine.phase)
        assertEquals(listOf(Sfx.BLUE, Sfx.RED, Sfx.FUSE, Sfx.FIRE, Sfx.BOOM), sounds)
    }

    /** Sacode a mão mantendo a pose. */
    private fun flick(index: Boolean, middle: Boolean, tilt: Pair<Float, Float>) =
        run(.2f) { t -> hand(index, middle, tilt = tilt, cy = 1.2f - t * 3f) }

    @Test fun blueAlone() {
        run(.8f) { one() }; flick(true, false, -.25f to .25f)
        run(.7f) { null }
        assertEquals(Phase.BOOM, engine.phase)
        assertEquals(Tech.BLUE, engine.frame.tech)
        assertEquals(listOf(Sfx.BLUE, Sfx.FIRE, Sfx.BLUE_BOOM), sounds)
    }

    @Test fun indexColorAlternatesEachTime() {
        run(.8f) { one() }; flick(true, false, -.25f to .25f); run(4f) { null }
        run(.8f) { one() }
        assertEquals(Phase.RED, engine.phase)
        flick(true, false, -.25f to .25f); run(.4f) { null }
        assertEquals(Tech.RED, engine.frame.tech)
        assertTrue(Sfx.RED_BOOM in sounds)
        run(4f) { null }; run(.5f) { one() }
        assertEquals(Phase.BLUE, engine.phase)
    }

    @Test fun closingHandSwapsColorWithoutFiring() {
        run(.5f) { one() }; run(.6f) { hand() }; run(.5f) { one() }
        assertEquals(Phase.RED, engine.phase)
        assertFalse(Sfx.FIRE in sounds)
    }

    @Test fun detectorDropoutKeepsColor() {
        run(.3f) { one() }; run(.7f) { null }; run(.3f) { one() }
        assertEquals(Phase.BLUE, engine.phase)
    }

    @Test fun purpleWorksStartingFromRed() {
        run(.5f) { one() }; run(.6f) { hand() }
        chargePurple()
        assertEquals(Phase.CHARGED, engine.phase)
    }

    @Test fun crossingAfterRaisingTwoFingersOpensDomain() {
        run(.4f) { apart() }; run(.4f) { joined() }
        run(1f) { hand(index = true, middle = true, tilt = .35f to -.35f) }
        assertTrue(engine.domainActive)
    }

    @Test fun joinedFingersDoNotOpenDomain() {
        run(3f) { joined() }
        assertFalse(engine.domainActive)
    }

    @Test fun raisingSecondFingerDoesNotFireBlue() {
        run(.8f) { one() }
        run(.6f) { t -> hand(true, true, cx = .5f + minOf(t, .1f) * 1.2f) }
        assertEquals(Phase.BOTH, engine.phase)
    }

    @Test fun domainOpensWithFlickeryDetection() {
        var n = 0
        run(1.2f) { if (n++ % 3 == 0) joined() else hand(true, true, tilt = .35f to -.35f) }
        assertTrue(engine.domainActive)
    }

    @Test fun briefOverlapWhileFusingKeepsPurple() {
        run(.5f) { one() }; run(.5f) { apart() }; run(.4f) { joined() }
        run(.6f) { hand(true, true, tilt = .35f to -.35f) }
        run(1f) { joined() }
        assertFalse(engine.domainActive)
        assertEquals(Phase.CHARGED, engine.phase)
    }

    @Test fun steadyHandDoesNotFire() {
        chargePurple()
        run(4f) { t -> hand(true, true, tilt = .1f to -.02f, cx = .5f + .03f * sin(t * 6)) }
        assertEquals(Phase.CHARGED, engine.phase)
    }

    @Test fun handLeavingCancelsPurple() {
        chargePurple()
        run(1.5f) { t -> hand(true, true, tilt = .1f to -.02f, cy = 1.2f + t * .8f) }
        run(2f) { null }
        assertEquals(Phase.IDLE, engine.phase)
        assertFalse(Sfx.FIRE in sounds)
    }

    @Test fun handBlurredAwayMidFrameFires() {
        chargePurple(); run(.6f) { null }
        assertTrue(Sfx.FIRE in sounds)
    }

    @Test fun tapFiresOnlyWhenCharged() {
        assertFalse(engine.tapFire())
        chargePurple()
        assertTrue(engine.tapFire())
    }

    @Test fun crossedFingersOpenDomainThenItCloses() {
        run(.7f) { hand(index = true, middle = true, tilt = .35f to -.35f) }
        assertTrue(engine.domainActive)
        run(14f) { null }
        assertFalse(engine.domainActive)
        assertEquals(1, sounds.count { it == Sfx.DOMAIN })
    }

    @Test fun openPalmRaisesInfinity() {
        run(1f) { hand(true, true, true, true) }
        assertTrue(engine.frame.infinity[3] > .8f)
        run(1f) { null }
        assertEquals(0f, engine.frame.infinity[3], .02f)
    }

    @Test fun punchNeedsChargedFist() {
        run(.4f) { hand() }; run(.2f) { t -> hand(cx = .5f + t * 2f) }
        assertFalse(Sfx.FLASH in sounds)
        run(1.6f) { hand() }; run(.2f) { t -> hand(cx = .5f + t * 2f) }
        assertTrue(Sfx.FLASH in sounds)
    }
}
