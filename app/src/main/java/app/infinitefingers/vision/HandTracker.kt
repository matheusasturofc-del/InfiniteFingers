package app.infinitefingers.vision

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.util.Log
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import app.infinitefingers.engine.Hand
import app.infinitefingers.gl.coverCrop
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.framework.image.ByteBufferExtractor
import com.google.mediapipe.framework.image.MPImage
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarker
import com.google.mediapipe.tasks.vision.imagesegmenter.ImageSegmenter
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Acha a mão (e, com o domínio aberto, a silhueta da pessoa) em cada quadro.
 * Tudo roda no executor de análise; o CameraX descarta quadros se o aparelho não acompanhar.
 */
class HandTracker(
    private val context: Context,
    private val viewAspect: () -> Float,
    private val wantsMask: () -> Boolean,
    private val onHand: (Hand?) -> Unit,
    private val onMask: (ByteBuffer, Int, Int, FloatArray) -> Unit,
    private val onError: (String) -> Unit,
) : ImageAnalysis.Analyzer, AutoCloseable {

    @Volatile var mirror = true
    private var hands: HandLandmarker? = null
    private var segmenter: ImageSegmenter? = null
    private var lastTs = 0L
    private var previousMask = ByteArray(0)
    private var maskAt = 0L
    private var failed = false

    private fun load() {
        hands = HandLandmarker.createFromOptions(
            context, HandLandmarker.HandLandmarkerOptions.builder()
                .setBaseOptions(BaseOptions.builder().setModelAssetPath("hand_landmarker.task").build())
                .setRunningMode(RunningMode.VIDEO).setNumHands(1)
                .setMinHandDetectionConfidence(.5f).setMinTrackingConfidence(.5f).setMinHandPresenceConfidence(.5f)
                .build()
        )
        segmenter = ImageSegmenter.createFromOptions(
            context, ImageSegmenter.ImageSegmenterOptions.builder()
                .setBaseOptions(BaseOptions.builder().setModelAssetPath("selfie_segmenter.tflite").build())
                .setRunningMode(RunningMode.VIDEO).setOutputConfidenceMasks(true).setOutputCategoryMask(false)
                .build()
        )
    }

    override fun analyze(proxy: ImageProxy) {
        if (failed) { proxy.close(); return }
        try {
            if (hands == null) load()
            val upright = proxy.use { toUpright(it) }
            val img = BitmapImageBuilder(upright).build()
            val ts = maxOf(android.os.SystemClock.uptimeMillis(), lastTs + 1).also { lastTs = it }
            val aspect = viewAspect()
            val crop = coverCrop(upright.height.toFloat() / upright.width, aspect)
            onHand(detect(img, ts, aspect, crop))
            if (wantsMask()) segment(img, ts, crop)
        } catch (e: Throwable) {
            Log.e("HandTracker", "análise", e)
            if (hands == null || segmenter == null) {
                failed = true
                onError("Não consegui carregar o detector de mãos: ${e.message}")
            }
        }
    }

    /** Imagem em pé e espelhada como a prévia. */
    private fun toUpright(p: ImageProxy): Bitmap {
        val b = p.toBitmap()
        val m = Matrix().apply {
            postRotate(p.imageInfo.rotationDegrees.toFloat())
            if (mirror) postScale(-1f, 1f)
        }
        return Bitmap.createBitmap(b, 0, 0, b.width, b.height, m, false)
    }

    private fun detect(img: MPImage, ts: Long, aspect: Float, crop: FloatArray): Hand? {
        val r = hands!!.detectForVideo(img, ts)
        val lm = r.landmarks().firstOrNull() ?: return null
        val wl = r.worldLandmarks().firstOrNull() ?: return null
        val s = FloatArray(42); val w = FloatArray(63)
        for (i in 0 until 21) {
            s[i * 2] = (lm[i].x() - .5f) / crop[0] + .5f
            s[i * 2 + 1] = ((lm[i].y() - .5f) / crop[1] + .5f) * aspect
            w[i * 3] = wl[i].x(); w[i * 3 + 1] = wl[i].y(); w[i * 3 + 2] = wl[i].z()
        }
        return Hand(s, w)
    }

    private fun segment(img: MPImage, ts: Long, crop: FloatArray) {
        val masks = segmenter!!.segmentForVideo(img, ts).confidenceMasks().orElse(null) ?: return
        val mask = masks.last()
        val src = ByteBufferExtractor.extract(mask).order(ByteOrder.nativeOrder()).asFloatBuffer()
        // Metade da resolução basta: a borda é suavizada no shader.
        val w = mask.width / 2; val h = mask.height / 2
        val out = ByteBuffer.allocateDirect(w * h)
        val old = previousMask.takeIf { it.size == w * h && ts - maskAt < 400 }
        val now = ByteArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            val i = y * w + x
            val v = (src.get(y * 2 * mask.width + x * 2) * 255f).toInt().coerceIn(0, 255)
            // Média com o quadro anterior: tira o tremido da borda.
            now[i] = (if (old == null) v else (v + (old[i].toInt() and 255)) / 2).toByte()
        }
        out.put(now); out.rewind()
        previousMask = now; maskAt = ts
        onMask(out, w, h, crop)
    }

    override fun close() { hands?.close(); segmenter?.close(); hands = null; segmenter = null; failed = true }
}
