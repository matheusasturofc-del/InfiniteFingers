package app.infinitefingers.engine

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.sin

/** BLUE e RED: uma esfera só, no indicador. BOTH: as duas, prontas para fundir. */
enum class Phase { IDLE, BLUE, RED, BOTH, FUSING, CHARGED, SHOT, BOOM }

/** O que foi disparado: azul atrai (implosão), vermelho repele, roxo apaga. */
enum class Tech(val travel: Float, val blast: Float) { PURPLE(.4f, 1.8f), BLUE(.55f, 1.9f), RED(.22f, 1.3f) }

enum class Sfx { BLUE, RED, FUSE, FIRE, BOOM, BLUE_BOOM, RED_BOOM, INFINITY, FLASH, DOMAIN }

/** Tudo que o shader precisa para desenhar um quadro. Posições no espaço da tela (ver [Hand]). */
class FxFrame {
    /** x, y, raio, intensidade */
    val blue = FloatArray(4)
    val red = FloatArray(4)
    val purple = FloatArray(4)
    val infinity = FloatArray(4)
    /** x, y, tempo desde o início (s), ligado */
    val boom = FloatArray(4)
    val flash = FloatArray(4)
    /** x, y, abertura 0..1, tempo (s) */
    val domain = FloatArray(4)
    val trailBlue = FloatArray(TRAIL * 2)
    val trailRed = FloatArray(TRAIL * 2)
    var charge = 0f
    var tech = Tech.PURPLE
    /** Energia negra acumulando no punho fechado, 0..1 */
    var fistCharge = 0f
    val fist = FloatArray(2)

    companion object { const val TRAIL = 6 }
}

/**
 * Máquina de estados das técnicas. Kotlin puro (sem Android) para rodar em teste.
 *
 * [onHand] chega no ritmo da detecção (~15-30/s); [step] roda a cada quadro desenhado (~60/s).
 * As duas devem ser chamadas na mesma thread.
 */
class TechniqueEngine(private val onSfx: (Sfx) -> Unit = {}) {
    var aspect = 16f / 9f
    var phase = Phase.IDLE; private set
    val frame = FxFrame()
    val domainActive get() = domainT >= 0f

    private var now = 0f
    private var phaseAt = 0f
    private var hand: Hand? = null
    private var handAt = -9f
    private var speed = 0f
    private var prevTip: V2? = null
    private var indexWasOut = false
    private var prevPalm: V2? = null

    private var pose = Pose.NONE
    private var poseAt = 0f
    private var poseSeenAt = 0f
    /** Tempo acumulado de dedos cruzados; tolera quadros em que o rastreio se confunde. */
    private var crossed = 0f
    private var tech = Tech.PURPLE
    /** Cor do indicador; o médio fica com a outra. Alterna a cada vez que a mão invoca. */
    private var redFirst = true
    /** Até quando a mesma cor volta: o detector perdeu a mão, a pessoa não a baixou. */
    private var keepColorUntil = 0f
    private val single get() = if (redFirst) Phase.RED else Phase.BLUE

    private val blue = Orb()
    private val red = Orb()
    private var purple = V2(.5f, .5f)
    private var charge = 0f
    private var unit = .25f
    private var shotFrom = V2(0f, 0f)
    private var shotTo = V2(0f, 0f)
    private var cooldownUntil = 0f

    private var infinity = 0f
    private var infinityPos = V2(.5f, .5f)
    private var infinityOn = false

    private var fistCharge = 0f
    private var flashAt = -9f
    private var flashPos = V2(.5f, .5f)

    private var domainT = -1f
    private var domainClosing = false
    private var domainOpen = 0f
    private var domainPos = V2(.5f, .5f)

    private class Orb {
        var pos = V2(.5f, .5f)
        var power = 0f
        val trail = Array(FxFrame.TRAIL) { V2(.5f, .5f) }
        fun follow(target: V2, dt: Float) {
            if (power < .02f) { pos = target; trail.fill(target) }
            pos = pos.lerp(target, ease(dt, 20f))
        }
        fun fade(on: Boolean, dt: Float) { power += ((if (on) 1f else 0f) - power) * ease(dt, if (on) 9f else 7f) }
        fun drag(dt: Float) {
            var lead = pos
            for (i in trail.indices) { trail[i] = trail[i].lerp(lead, ease(dt, 26f)); lead = trail[i] }
        }
    }

    /** Resultado de uma detecção; null quando não há mão na imagem. */
    fun onHand(h: Hand?) {
        if (h == null) {
            // Numa sacudida rápida o borrão faz a mão sumir: isso também conta como disparo.
            val armed = phase == Phase.CHARGED && now - phaseAt > MIN_CHARGE ||
                (phase == Phase.BLUE || phase == Phase.RED) && now - phaseAt > MIN_SINGLE
            if (armed && speed > LOST_FLICK && lostInside()) fire()
            speed = 0f; prevTip = null; prevPalm = null
            return
        }
        val dt = now - handAt
        val pt = prevTip; val pp = prevPalm
        speed = if (pt != null && pp != null && dt in .005f.. .3f) {
            // A ponta só conta com o dedo esticado: dobrado, ela "salta" sem a mão ter se mexido.
            val tip = if (h.curl(5) < 80f && indexWasOut) (h.indexTip - pt).len() else 0f
            val inst = maxOf(tip, (h.palm - pp).len()) / h.scale / dt
            speed * .35f + min(inst, 12f) * .65f
        } else 0f
        val palmSpeed = if (pp != null && dt in .005f.. .3f) (h.palm - pp).len() / h.scale / dt else 0f
        indexWasOut = h.curl(5) < 80f
        prevTip = h.indexTip; prevPalm = h.palm
        hand = h; handAt = now
        unit += (h.scale - unit) * .3f

        if (h.pose != pose) {
            // Tolera falhas curtas de classificação antes de trocar de pose.
            if (h.pose != Pose.NONE || now - poseSeenAt > .15f) {
                pose = h.pose; poseAt = now; poseSeenAt = now
            }
        } else poseSeenAt = now

        if (phase == Phase.CHARGED && now - phaseAt > MIN_CHARGE && speed > FLICK) fire()
        if ((phase == Phase.BLUE || phase == Phase.RED) && now - phaseAt > MIN_SINGLE && held() > MIN_SINGLE &&
            h.pose == pose && speed > FLICK_SINGLE
        ) fire()
        val step = dt.coerceIn(0f, .15f)
        crossed = if (h.crossing > 0f) crossed + step * h.crossing else (crossed - step * .5f).coerceAtLeast(0f)
        if (phase == Phase.IDLE && fistCharge >= 1f && palmSpeed > PUNCH) {
            fistCharge = 0f; flashAt = now; flashPos = h.palm
            cooldownUntil = now + .8f
            onSfx(Sfx.FLASH)
        }
    }

    /** Dispara manualmente a esfera que estiver pronta (toque na tela). */
    fun tapFire(): Boolean =
        (phase == Phase.CHARGED || phase == Phase.BLUE || phase == Phase.RED).also { if (it) fire() }

    fun toggleDomain() {
        if (domainT < 0f) openDomain(hand?.takeIf { present() }?.middleTip ?: V2(.5f, aspect * .45f))
        else domainClosing = true
    }

    private fun openDomain(at: V2) {
        domainPos = at; domainT = 0f; domainOpen = 0f; domainClosing = false
        go(Phase.IDLE); cooldownUntil = now + 1.2f
        onSfx(Sfx.DOMAIN)
    }

    private fun present() = now - handAt < .35f
    private fun lostInside() = hand?.indexTip?.let { it.x in .06f.. .94f && it.y in .06f..aspect * .9f } ?: false
    private fun held() = now - poseAt
    private fun nextColor() { if (now > keepColorUntil) redFirst = !redFirst; keepColorUntil = 0f }
    private fun go(p: Phase) { phase = p; phaseAt = now }

    private fun fire() {
        tech = when (phase) { Phase.BLUE -> Tech.BLUE; Phase.RED -> Tech.RED; else -> Tech.PURPLE }
        val h = hand
        val aim = (if (tech == Tech.PURPLE) h?.aim else h?.indexDir) ?: V2(0f, -1f)
        shotFrom = when (tech) { Tech.BLUE -> blue.pos; Tech.RED -> red.pos; Tech.PURPLE -> purple }
        // Para na borda da tela para a explosão ficar sempre visível.
        val to = shotFrom + aim * (aspect * .75f)
        shotTo = V2(to.x.coerceIn(.08f, .92f), to.y.coerceIn(aspect * .08f, aspect * .85f))
        go(Phase.SHOT)
        onSfx(Sfx.FIRE)
    }

    fun step(dt: Float): FxFrame {
        now += dt
        val h = hand.takeIf { present() }
        if (h == null) { pose = Pose.NONE; poseAt = now; crossed = 0f }

        // Ao fundir o roxo os dedos se sobrepõem por instantes: ali só um cruzamento demorado vale.
        val need = if (phase == Phase.FUSING || phase == Phase.CHARGED) .75f else .22f
        if (h != null && crossed > need && domainT < 0f &&
            phase != Phase.SHOT && phase != Phase.BOOM
        ) {
            crossed = 0f
            openDomain((h.indexTip + h.middleTip) * .5f)
        }

        advance(h)
        moveOrbs(h, dt)
        updateInfinity(h, dt)
        updateFist(h, dt)
        updateDomain(dt)
        return write()
    }

    private fun advance(h: Hand?) {
        val t = now - phaseAt
        when (phase) {
            Phase.IDLE -> if (h != null && now > cooldownUntil && held() > .12f) when (pose) {
                Pose.ONE -> { nextColor(); go(single); onSfx(if (redFirst) Sfx.RED else Sfx.BLUE) }
                Pose.TWO_APART -> { nextColor(); go(Phase.BOTH); onSfx(Sfx.BLUE); onSfx(Sfx.RED) }
                else -> {}
            }
            Phase.BLUE, Phase.RED, Phase.BOTH -> when {
                now - handAt > .5f -> { if (lostInside()) keepColorUntil = now + .6f; go(Phase.IDLE) }
                h == null || held() < .1f -> {}
                pose == Pose.TWO_APART && phase != Phase.BOTH -> {
                    onSfx(if (redFirst) Sfx.BLUE else Sfx.RED); go(Phase.BOTH)
                }
                pose == Pose.ONE && phase == Phase.BOTH -> go(single)
                pose == Pose.TWO_JOINED && phase == Phase.BOTH && held() > .16f -> { go(Phase.FUSING); onSfx(Sfx.FUSE) }
                (pose == Pose.FIST || pose == Pose.OPEN) && held() > .3f -> go(Phase.IDLE)
            }
            Phase.FUSING -> if (t > FUSE) { charge = 0f; go(Phase.CHARGED) }
            Phase.CHARGED -> when {
                // Mão que some no meio da imagem foi borrada pela sacudida; pela borda, só foi abaixada.
                t > MIN_CHARGE && now - handAt > .4f && lostInside() -> fire()
                now - handAt > 1.5f -> go(Phase.IDLE)
                h != null && pose == Pose.TWO_APART && held() > .35f -> { go(Phase.BOTH) }
            }
            Phase.SHOT -> if (t > tech.travel) {
                go(Phase.BOOM)
                onSfx(when (tech) { Tech.BLUE -> Sfx.BLUE_BOOM; Tech.RED -> Sfx.RED_BOOM; Tech.PURPLE -> Sfx.BOOM })
            }
            Phase.BOOM -> if (t > tech.blast) { go(Phase.IDLE); cooldownUntil = now + .3f }
        }
    }

    private fun moveOrbs(h: Hand?, dt: Float) {
        val t = now - phaseAt
        val lift = unit * .32f
        if (h != null) {
            val center = (h.indexTip + h.middleTip) * .5f + h.aim * lift
            val follow = ease(dt, 18f)
            if (phase == Phase.FUSING || phase == Phase.CHARGED) purple = purple.lerp(center, follow)
            else if (phase == Phase.BLUE || phase == Phase.RED || phase == Phase.BOTH) purple = center
            if (phase != Phase.FUSING && phase != Phase.SHOT && phase != Phase.BOOM) {
                (if (redFirst) red else blue).follow(h.indexTip + h.indexDir * lift, dt)
                (if (redFirst) blue else red).follow(h.middleTip + h.middleDir * lift, dt)
            }
        }
        if (phase == Phase.FUSING) {
            // As duas esferas espiralam até colidirem no centro.
            val k = (t / FUSE).coerceIn(0f, 1f)
            val r = unit * (if (redFirst) -.5f else .5f) * (1f - k * k)
            val a = (k * k * 3.2f * PI).toFloat()
            blue.follow(purple + V2(-cos(a), -sin(a)) * r, dt)
            red.follow(purple + V2(cos(a), sin(a)) * r, dt)
        }
        val flying = phase == Phase.SHOT && tech != Tech.PURPLE
        if (flying) (if (tech == Tech.BLUE) blue else red).pos = shotPos()
        if (phase == Phase.CHARGED) charge = min(1f, charge + dt / CHARGE)
        blue.fade(phase == Phase.BLUE || phase == Phase.BOTH || phase == Phase.FUSING || flying && tech == Tech.BLUE, dt)
        red.fade(phase == Phase.RED || phase == Phase.BOTH || flying && tech == Tech.RED || phase == Phase.FUSING, dt)
        blue.drag(dt); red.drag(dt)
    }

    private fun shotPos(): V2 {
        val k = ((now - phaseAt) / tech.travel).coerceIn(0f, 1f)
        // O azul flutua até o alvo; vermelho e roxo arrancam.
        return shotFrom.lerp(shotTo, if (tech == Tech.BLUE) k * k * (3 - 2 * k) else k * k)
    }

    private fun updateInfinity(h: Hand?, dt: Float) {
        val on = h != null && phase == Phase.IDLE && pose == Pose.OPEN && held() > .35f && now > cooldownUntil
        if (on && !infinityOn) onSfx(Sfx.INFINITY)
        infinityOn = on
        if (h != null) {
            val c = h.p(9)
            infinityPos = if (infinity < .02f) c else infinityPos.lerp(c, ease(dt, 16f))
        }
        infinity += ((if (on) 1f else 0f) - infinity) * ease(dt, if (on) 5f else 8f)
    }

    private fun updateFist(h: Hand?, dt: Float) {
        val on = h != null && phase == Phase.IDLE && pose == Pose.FIST && now > cooldownUntil && domainT < 0f
        // Espera um pouco para a passagem natural por "punho fechado" não acender nada.
        fistCharge = if (on && held() > .5f) min(1f, fistCharge + dt / .7f)
        else (fistCharge - dt * 3f).coerceAtLeast(0f)
        if (h != null) { frame.fist[0] = h.palm.x; frame.fist[1] = h.palm.y }
    }

    private fun updateDomain(dt: Float) {
        if (domainT < 0f) return
        domainT += dt
        if (domainT > DOMAIN) domainClosing = true
        domainOpen = (domainOpen + dt / (if (domainClosing) -.7f else 1.1f)).coerceIn(0f, 1f)
        if (domainClosing && domainOpen <= 0f) domainT = -1f
    }

    private fun write(): FxFrame {
        val f = frame; val t = now - phaseAt
        // Sozinhas (e em voo) as esferas são maiores do que quando dividem a mão.
        f.blue.set4(blue.pos, unit * (if (phase == Phase.BLUE) .28f else if (phase == Phase.SHOT) .42f else .24f), blue.power)
        f.red.set4(red.pos, unit * (if (phase == Phase.RED) .3f else if (phase == Phase.SHOT) .36f else .24f), red.power)
        f.tech = tech
        blue.trail.forEachIndexed { i, v -> f.trailBlue[i * 2] = v.x; f.trailBlue[i * 2 + 1] = v.y }
        red.trail.forEachIndexed { i, v -> f.trailRed[i * 2] = v.x; f.trailRed[i * 2 + 1] = v.y }
        f.charge = charge
        when (phase) {
            Phase.CHARGED -> f.purple.set4(purple, unit * (.55f + .75f * charge), min(1f, t / .15f))
            Phase.SHOT -> if (tech != Tech.PURPLE) f.purple[3] = 0f else {
                val k = t / tech.travel
                f.purple.set4(shotPos(), unit * 1.3f * (1f - .75f * k), 1f)
            }
            else -> f.purple[3] = 0f
        }
        f.boom.set4(shotTo, if (phase == Phase.BOOM) t else 0f, if (phase == Phase.BOOM) 1f else 0f)
        f.infinity.set4(infinityPos, unit * 1.9f, if (infinity < .01f) 0f else infinity)
        val ft = now - flashAt
        f.flash.set4(flashPos, ft, if (ft < FLASH) 1f else 0f)
        f.fistCharge = fistCharge
        f.domain.set4(domainPos, domainOpen, domainT.coerceAtLeast(0f))
        return f
    }

    private fun FloatArray.set4(p: V2, c: Float, d: Float) { this[0] = p.x; this[1] = p.y; this[2] = c; this[3] = d }

    companion object {
        const val FUSE = .75f
        const val CHARGE = 2.2f
        const val FLASH = .7f
        const val DOMAIN = 12f
        private const val MIN_CHARGE = .85f
        // Velocidades em "tamanhos de mão" por segundo.
        private const val FLICK = 4.2f
        private const val MIN_SINGLE = .4f
        // Mais alto que o do roxo: erguer o segundo dedo também mexe a mão.
        private const val FLICK_SINGLE = 5f
        private const val LOST_FLICK = 2.8f
        private const val PUNCH = 3.5f

        /** Suavização exponencial independente da taxa de quadros. */
        private fun ease(dt: Float, rate: Float) = 1f - exp(-dt * rate)
    }
}
