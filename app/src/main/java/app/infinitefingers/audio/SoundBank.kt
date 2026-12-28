package app.infinitefingers.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import app.infinitefingers.engine.Sfx
import kotlin.concurrent.thread
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.tanh
import kotlin.random.Random

/** Efeitos sonoros sintetizados na hora: nenhum arquivo de áudio de terceiros. */
class SoundBank {
    @Volatile var enabled = true
    @Volatile private var closed = false
    private val tracks = java.util.concurrent.ConcurrentHashMap<Sfx, AudioTrack>()

    init {
        thread(name = "synth", priority = Thread.MIN_PRIORITY) {
            for (s in Sfx.entries) {
                val t = runCatching { track(synth(s)) }.getOrNull() ?: continue
                if (closed) t.release() else tracks[s] = t
            }
        }
    }

    fun play(s: Sfx) {
        if (!enabled) return
        val t = tracks[s] ?: return
        runCatching { t.stop(); t.reloadStaticData(); t.play() }
    }

    fun release() { closed = true; tracks.values.forEach { it.release() }; tracks.clear() }

    private fun track(pcm: ShortArray) = AudioTrack.Builder()
        .setAudioAttributes(
            AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
        )
        .setAudioFormat(
            AudioFormat.Builder().setSampleRate(RATE).setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build()
        )
        .setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(pcm.size * 2).build()
        .also { it.write(pcm, 0, pcm.size) }

    /** Gera [secs] segundos; [f] recebe o tempo e devolve a amostra. Suaviza as pontas contra estalos. */
    private fun render(secs: Float, f: (Float) -> Float): ShortArray {
        val n = (secs * RATE).toInt()
        return ShortArray(n) { i ->
            val edge = min(1f, min(i / 200f, (n - i) / 2000f))
            (tanh(f(i / RATE.toFloat())) * edge * 30000).toInt().toShort()
        }
    }

    private class Osc { var ph = 0f; fun next(hz: Float): Float { ph = (ph + hz / RATE) % 1f; return sin(ph * 2 * PI.toFloat()) } }
    private class Low { var y = 0f; fun next(x: Float, k: Float): Float { y += (x - y) * k; return y } }

    private fun synth(s: Sfx): ShortArray {
        val rnd = Random(s.ordinal); val a = Osc(); val b = Osc(); val c = Osc(); val lp = Low(); val lp2 = Low()
        fun white() = rnd.nextFloat() * 2 - 1
        return when (s) {
            Sfx.BLUE -> render(.7f) { t -> val e = exp(-t * 5); (a.next(320f + 500 * t) * .5f + b.next(640f + 1010 * t) * .3f) * e + lp.next(white(), .15f) * e * .5f }
            Sfx.RED -> render(.7f) { t -> val e = exp(-t * 5); (a.next(420f - 260 * t) * .5f + b.next(212f - 120 * t) * .5f) * e + lp.next(white(), .3f) * e * .6f }
            Sfx.FUSE -> render(1f) { t ->
                val up = min(1f, t / .75f).pow(2); val hit = if (t > .75f) exp(-(t - .75f) * 9) else 0f
                (a.next(90f + 900 * up) * .4f + lp.next(white(), .03f + .3f * up) * 1.2f) * up * (if (t > .75f) hit else 1f) + b.next(55f) * hit * 1.4f
            }
            Sfx.FIRE -> render(.8f) { t -> val e = exp(-t * 4); a.next(900f * exp(-t * 5) + 60) * e * .8f + lp.next(white(), .5f * e + .02f) * e }
            Sfx.BOOM -> render(2.6f) { t ->
                val e = exp(-t * 1.7f)
                a.next(38f + 90 * exp(-t * 7)) * e * 1.6f + lp2.next(lp.next(white(), .25f * exp(-t * 2.2f) + .015f), .4f) * e * 3f + b.next(1400f) * exp(-t * 14) * .25f
            }
            // Azul: som "sugado", que cresce até a implosão. Vermelho: estalo seco e grave.
            Sfx.BLUE_BOOM -> render(2.1f) { t ->
                val up = min(1f, t / 1.45f); val end = if (t > 1.45f) exp(-(t - 1.45f) * 8) else 1f
                a.next(70f + 260 * up * up) * .5f * up * end + lp2.next(lp.next(white(), .02f + .16f * up), .5f) * (0.5f + 2 * up) * end +
                    b.next(48f) * (if (t > 1.45f) end * 1.5f else .4f)
            }
            Sfx.RED_BOOM -> render(1.7f) { t ->
                a.next(50f + 220 * exp(-t * 16)) * exp(-t * 3) * 1.8f + lp.next(white(), .7f * exp(-t * 6) + .03f) * exp(-t * 3.2f) * 1.7f
            }
            Sfx.INFINITY -> render(1.2f) { t -> val e = min(1f, t * 8) * exp(-t * 3); (a.next(523f) + b.next(784f + 3 * a.ph) + c.next(1177f)) * .28f * e * (1 + .4f * sin(t * 40)) }
            Sfx.FLASH -> render(1.1f) { t ->
                val crack = if (rnd.nextFloat() < .02f * exp(-t * 3)) white() * 2.5f else 0f
                a.next(45f + 160 * exp(-t * 18)) * exp(-t * 4) * 1.7f + lp.next(white(), .6f) * exp(-t * 11) * 1.4f + crack
            }
            Sfx.DOMAIN -> render(5f) { t ->
                val e = min(1f, t * 1.2f) * exp(-(t - 1).coerceAtLeast(0f) * .75f); val hit = exp(-t * 3)
                a.next(36f + 60 * exp(-t * 5)) * hit * 1.6f + (b.next(55f) * .5f + c.next(82.6f) * .35f + lp.next(white(), .012f) * 3f) * e
            }
        }
    }

    private companion object { const val RATE = 44_100 }
}
