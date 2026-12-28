package app.infinitefingers.gl

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.net.Uri
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES30.*
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.util.Log
import android.view.Choreographer
import android.view.Surface
import androidx.camera.core.Preview
import androidx.camera.core.SurfaceRequest
import app.infinitefingers.engine.Hand
import app.infinitefingers.engine.MenuScene
import app.infinitefingers.engine.Phase
import app.infinitefingers.engine.Sfx
import app.infinitefingers.engine.TechniqueEngine
import java.nio.ByteBuffer
import java.util.concurrent.Executor
import kotlin.math.roundToInt

/** Recorte central (frações visíveis) para uma imagem de proporção [img] (altura/largura) cobrir a tela de proporção [view]. */
fun coverCrop(img: Float, view: Float) = if (img < view) floatArrayOf(img / view, 1f) else floatArrayOf(1f, view / img)

/**
 * Dono da thread de OpenGL: recebe a câmera, roda o [TechniqueEngine], desenha os efeitos
 * e copia o resultado para a tela e para o vídeo. Todo o estado abaixo só é tocado nessa thread.
 */
class FxRenderer(
    private val context: Context,
    private val onSfx: (Sfx) -> Unit,
    private val onPhase: (Phase) -> Unit,
    private val onDomain: (Boolean) -> Unit,
    private val onError: (String) -> Unit,
) : Preview.SurfaceProvider, Choreographer.FrameCallback {

    private val thread = HandlerThread("gl").apply { start() }
    private val handler = Handler(thread.looper)
    private val main = Handler(Looper.getMainLooper())
    private val executor = Executor { handler.post(it) }

    private var engine = newEngine()
    private val menuScene = MenuScene()
    private var menu = true

    private lateinit var egl: Egl
    private lateinit var cameraPass: Program
    private lateinit var effects: Program
    private lateinit var copy: Program
    private var ready = false

    private var screen: EGLSurface? = null
    private var screenW = 0
    private var screenH = 0
    private var camTarget: Target? = null
    private var fxTarget: Target? = null
    private val quality = Quality.of(context)
    private var renderWidth = quality.renderWidth

    private var oesTex = 0
    private var maskTex = 0
    private var maskCrop = floatArrayOf(1f, 1f)
    private var hasMask = false
    private var camera: SurfaceTexture? = null
    private var cameraFresh = false
    private var cameraAspect = 16f / 9f
    private val texMat = FloatArray(16)

    private var recorder: VideoRecorder? = null
    private var recorderSurface: EGLSurface? = null
    private var recW = 0
    private var recH = 0
    private var lastRecorded = 0L
    private var pendingPhoto: ((Bitmap?) -> Unit)? = null

    private var lastFrame = 0L
    private var startedAt = 0L
    private var slowTime = 0f
    private var lastPhase = Phase.IDLE
    private var lastDomain = false

    /** Lido pela análise para só segmentar a pessoa quando o domínio está aberto. */
    @Volatile var wantsMask = false; private set
    /** Proporção altura/largura da tela, para a análise recortar igual. */
    @Volatile var viewAspect = 16f / 9f; private set
    @Volatile var style = 0

    init {
        handler.post {
            try {
                egl = Egl()
                cameraPass = Program(context.assets, "camera.frag")
                effects = Program(context.assets, "effects.frag", if (quality.lite) "LITE" else null)
                copy = Program(context.assets, "copy.frag")
                oesTex = newTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES)
                maskTex = newTexture(GL_TEXTURE_2D)
                startedAt = System.nanoTime()
                ready = true
            } catch (e: Throwable) {
                Log.e(TAG, "init", e)
                main.post { onError("Seu aparelho não conseguiu iniciar os gráficos: ${e.message}") }
            }
        }
    }

    private fun newEngine() = TechniqueEngine { main.post { onSfx(it) } }

    // --- Tela -----------------------------------------------------------------------------------

    fun setScreen(s: Surface, w: Int, h: Int) {
        // Calculado já aqui para a análise nunca usar a proporção antiga.
        viewAspect = h.toFloat() / w
        handler.post {
            if (!ready) return@post
            dropScreen()
            screen = egl.window(s); screenW = w; screenH = h
            allocate()
            lastFrame = 0
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    /** Bloqueia até a thread largar a superfície, como o SurfaceHolder exige. */
    fun clearScreen() {
        val lock = java.util.concurrent.CountDownLatch(1)
        handler.post { dropScreen(); lock.countDown() }
        lock.await(1, java.util.concurrent.TimeUnit.SECONDS)
    }

    private fun dropScreen() {
        Choreographer.getInstance().removeFrameCallback(this)
        screen?.let { egl.destroy(it) }; screen = null
    }

    private fun allocate() {
        camTarget?.release(); fxTarget?.release()
        val h = (renderWidth * viewAspect).roundToInt()
        camTarget = Target(renderWidth, h); glClearColor(0f, 0f, 0f, 1f); glClear(GL_COLOR_BUFFER_BIT)
        fxTarget = Target(renderWidth, h)
        engine.aspect = h.toFloat() / renderWidth
        cameraFresh = camera != null
    }

    // --- Entradas -------------------------------------------------------------------------------

    override fun onSurfaceRequested(request: SurfaceRequest) {
        handler.post {
            if (!ready) { request.willNotProvideSurface(); return@post }
            val size = request.resolution
            // O sensor fica deitado e a tela em pé.
            cameraAspect = maxOf(size.width, size.height).toFloat() / minOf(size.width, size.height)
            glDeleteTextures(1, intArrayOf(oesTex), 0)
            oesTex = newTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES)
            val st = SurfaceTexture(oesTex)
            st.setDefaultBufferSize(size.width, size.height)
            st.setOnFrameAvailableListener({ if (it === camera) cameraFresh = true }, handler)
            camera = st; cameraFresh = false
            val surface = Surface(st)
            request.provideSurface(surface, executor) {
                surface.release()
                if (camera === st) { camera = null; cameraFresh = false }
                st.release()
            }
        }
    }

    fun onHand(hand: Hand?) { handler.post { engine.onHand(hand) } }

    fun onMask(mask: ByteBuffer, w: Int, h: Int, crop: FloatArray) {
        handler.post {
            if (!ready) return@post
            glBindTexture(GL_TEXTURE_2D, maskTex)
            glPixelStorei(GL_UNPACK_ALIGNMENT, 1)
            glTexImage2D(GL_TEXTURE_2D, 0, GL_R8, w, h, 0, GL_RED, GL_UNSIGNED_BYTE, mask)
            maskCrop = crop; hasMask = true
        }
    }

    /** No menu a tela mostra a animação; ao sair, a partida começa do zero e com a qualidade cheia. */
    fun setMenu(on: Boolean) {
        handler.post {
            if (menu == on) return@post
            menu = on; menuScene.restart()
            engine = newEngine(); slowTime = 0f; renderWidth = quality.renderWidth
            if (ready && screen != null) allocate()
        }
    }

    fun previewStyle() { handler.post { menuScene.restart() } }

    fun tap() { handler.post { engine.tapFire() } }
    fun toggleDomain() { handler.post { engine.toggleDomain() } }

    // --- Captura --------------------------------------------------------------------------------

    fun takePhoto(done: (Bitmap?) -> Unit) { handler.post { pendingPhoto = done } }

    fun startRecording(mic: Boolean, started: (Boolean) -> Unit) {
        handler.post {
            val ok = runCatching {
                check(ready && screen != null && recorder == null)
                recW = quality.videoWidth; recH = (recW * viewAspect / 16).roundToInt() * 16
                val r = VideoRecorder(context, recW, recH, mic, quality.videoBitrate)
                recorder = r; recorderSurface = egl.window(r.surface); lastRecorded = 0
            }.onFailure { Log.e(TAG, "gravação", it) }.isSuccess
            main.post { started(ok) }
        }
    }

    fun stopRecording(done: (Uri?) -> Unit) {
        handler.post {
            val r = recorder ?: return@post
            recorder = null
            val uri = r.stop()
            recorderSurface?.let { egl.destroy(it) }; recorderSurface = null
            main.post { done(uri) }
        }
    }

    // --- Quadro ---------------------------------------------------------------------------------

    override fun doFrame(vsync: Long) {
        val out = screen ?: return
        Choreographer.getInstance().postFrameCallback(this)
        // Limita os quadros (60/s, ou 30/s no modo leve), mesmo em telas de 90/120 Hz.
        if (lastFrame != 0L && vsync - lastFrame < quality.frameNanos) return
        val dt = if (lastFrame == 0L) 1 / 60f else ((vsync - lastFrame) / 1e9f).coerceIn(.001f, .1f)
        lastFrame = vsync

        val fx = if (menu) menuScene.step(dt, engine.aspect) else engine.step(dt)
        reportState()
        adaptQuality(dt)

        egl.makeCurrent(out)
        drawCamera()
        drawEffects(fx)

        val now = System.nanoTime()
        recorderSurface?.let { rs ->
            if (now - lastRecorded > 30_000_000L) {
                lastRecorded = now
                egl.makeCurrent(rs); blit(recW, recH); egl.stamp(rs, now); egl.swap(rs)
                egl.makeCurrent(out)
            }
        }
        pendingPhoto?.let { cb -> pendingPhoto = null; val b = readPhoto(); main.post { cb(b) } }
        blit(screenW, screenH)
        egl.swap(out)
    }

    private fun reportState() {
        if (engine.phase != lastPhase) { lastPhase = engine.phase; val p = lastPhase; main.post { onPhase(p) } }
        val d = engine.domainActive
        if (d != lastDomain) {
            lastDomain = d; wantsMask = d; hasMask = false
            main.post { onDomain(d) }
        }
    }

    /** Reduz a resolução dos efeitos se o aparelho passar 1,5 s com quadros lentos demais. */
    private fun adaptQuality(dt: Float) {
        slowTime = if (dt > quality.slowSeconds) slowTime + dt else (slowTime - dt * 2).coerceAtLeast(0f)
        if (slowTime > 1.5f && renderWidth > quality.minWidth) {
            slowTime = 0f; renderWidth = (renderWidth * 3 / 4).coerceAtLeast(quality.minWidth)
            allocate()
            Log.i(TAG, "qualidade -> $renderWidth")
        }
    }

    private fun drawCamera() {
        val cam = camera ?: return
        if (!cameraFresh) return
        cameraFresh = false
        glActiveTexture(GL_TEXTURE0)
        cam.updateTexImage(); cam.getTransformMatrix(texMat)
        camTarget!!.bind()
        cameraPass.use()
        glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTex)
        cameraPass.i("uOes", 0)
        glUniformMatrix4fv(cameraPass.loc("uTexMat"), 1, false, texMat, 0)
        val c = coverCrop(cameraAspect, viewAspect)
        cameraPass.f2("uCrop", c[0], c[1])
        cameraPass.draw()
    }

    private fun drawEffects(fx: app.infinitefingers.engine.FxFrame) {
        fxTarget!!.bind()
        effects.use()
        glActiveTexture(GL_TEXTURE1); glBindTexture(GL_TEXTURE_2D, maskTex)
        glActiveTexture(GL_TEXTURE0); glBindTexture(GL_TEXTURE_2D, camTarget!!.tex)
        with(effects) {
            i("uCam", 0); i("uMask", 1); i("uStyle", style); i("uTech", fx.tech.ordinal)
            f("uAspect", engine.aspect); f("uMenu", if (menu) 1f else 0f)
            // Reinicia a cada 10 min para o tempo não perder precisão no shader.
            f("uTime", ((System.nanoTime() - startedAt) / 1_000_000 % 600_000) / 1000f)
            f("uHasMask", if (hasMask) 1f else 0f); f2("uMaskCrop", maskCrop)
            f("uCharge", fx.charge); f("uFistCharge", fx.fistCharge); f2("uFist", fx.fist)
            f4("uBlue", fx.blue); f4("uRed", fx.red); f4("uPurple", fx.purple); f4("uInfinity", fx.infinity)
            f4("uBoom", fx.boom); f4("uFlash", fx.flash); f4("uDomain", fx.domain)
            f2("uTrailBlue", fx.trailBlue); f2("uTrailRed", fx.trailRed)
            draw()
        }
    }

    private fun blit(w: Int, h: Int) {
        glBindFramebuffer(GL_FRAMEBUFFER, 0); glViewport(0, 0, w, h)
        copy.use(); glActiveTexture(GL_TEXTURE0); glBindTexture(GL_TEXTURE_2D, fxTarget!!.tex)
        copy.i("uTex", 0); copy.draw()
    }

    private fun readPhoto(): Bitmap? = runCatching {
        val t = fxTarget!!; t.bind()
        val buf = ByteBuffer.allocateDirect(t.w * t.h * 4)
        glReadPixels(0, 0, t.w, t.h, GL_RGBA, GL_UNSIGNED_BYTE, buf)
        val raw = Bitmap.createBitmap(t.w, t.h, Bitmap.Config.ARGB_8888).apply { copyPixelsFromBuffer(buf) }
        // OpenGL lê de baixo para cima.
        Bitmap.createBitmap(raw, 0, 0, t.w, t.h, Matrix().apply { postScale(1f, -1f) }, false)
    }.getOrNull()

    fun release() {
        handler.post {
            dropScreen()
            recorder?.stop(); recorder = null
            if (ready) egl.release()
            ready = false
            thread.quitSafely()
        }
    }

    private companion object { const val TAG = "FxRenderer" }
}
