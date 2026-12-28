package app.infinitefingers

import android.Manifest.permission.CAMERA
import android.Manifest.permission.RECORD_AUDIO
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.LinearGradient
import android.graphics.Shader
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.provider.MediaStore
import android.provider.Settings
import android.view.Gravity
import android.view.SurfaceHolder
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.AspectRatio
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import app.infinitefingers.audio.SoundBank
import app.infinitefingers.databinding.ActivityMainBinding
import app.infinitefingers.engine.Phase
import app.infinitefingers.engine.Sfx
import app.infinitefingers.gl.FxRenderer
import app.infinitefingers.vision.HandTracker
import java.util.concurrent.Executors
import android.util.Size

class MainActivity : ComponentActivity() {

    private lateinit var ui: ActivityMainBinding
    private lateinit var renderer: FxRenderer
    private lateinit var tracker: HandTracker
    private val sounds = SoundBank()
    private val analysis = Executors.newSingleThreadExecutor()

    private var camera: Camera? = null
    private var front = true
    private var micOn = true
    private var torchOn = false
    private var photoMode = false
    private var recording = false
    private var inMenu = true
    private var provider: ProcessCameraProvider? = null
    private val back = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = showMenu()
    }
    private var recordStart = 0L
    private var lastCapture: Pair<Uri, String>? = null

    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (granted(CAMERA)) startCamera() else askInSettings()
        refreshTools()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        ui = ActivityMainBinding.inflate(layoutInflater)
        setContentView(ui.root)
        ViewCompat.setOnApplyWindowInsetsListener(ui.root) { _, insets ->
            val b = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            for (v in listOf(ui.hud, ui.menu)) v.updatePadding(top = b.top, bottom = b.bottom)
            insets
        }

        renderer = FxRenderer(this, ::onSfx, ::showPhase, { ui.domain.isSelected = it }, ::showError)
        tracker = HandTracker(
            applicationContext, { renderer.viewAspect }, { renderer.wantsMask },
            renderer::onHand, renderer::onMask, { runOnUiThread { showError(it) } },
        )
        ui.surface.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(h: SurfaceHolder) {}
            override fun surfaceChanged(h: SurfaceHolder, f: Int, w: Int, ht: Int) = renderer.setScreen(h.surface, w, ht)
            override fun surfaceDestroyed(h: SurfaceHolder) = renderer.clearScreen()
        })

        ui.surface.setOnClickListener { if (!inMenu) renderer.tap() }
        ui.start.setOnClickListener { leaveMenu() }
        ui.menuHelp.setOnClickListener { showHelp() }
        ui.home.setOnClickListener { showMenu() }
        onBackPressedDispatcher.addCallback(this, back)
        ui.domain.setOnClickListener { renderer.toggleDomain() }
        ui.help.setOnClickListener { showHelp() }
        ui.sound.setOnClickListener { sounds.enabled = !sounds.enabled; refreshTools() }
        ui.mic.setOnClickListener {
            if (!granted(RECORD_AUDIO)) permissions.launch(arrayOf(RECORD_AUDIO)) else { micOn = !micOn; refreshTools() }
        }
        ui.torch.setOnClickListener { torchOn = !torchOn; camera?.cameraControl?.enableTorch(torchOn); refreshTools() }
        ui.flip.setOnClickListener { if (!recording) { front = !front; torchOn = false; startCamera() } }
        ui.gallery.setOnClickListener { openLast() }
        ui.modeVideo.setOnClickListener { setMode(false) }
        ui.modePhoto.setOnClickListener { setMode(true) }
        ui.shutter.setOnClickListener { if (photoMode) takePhoto() else if (recording) stopRecording() else startRecording() }

        paintTitle()
        buildStyles(ui.menuStyles)
        buildStyles(ui.styles)
        selectStyle(getPreferences(MODE_PRIVATE).getInt("estilo", 0))
        setMode(false)
        showPhase(Phase.IDLE)
        refreshTools()

        // Depois de uma falha, mostra o erro antes de tentar de novo, para não fechar em ciclo.
        App.takeCrash(this)?.let(::showCrash)
    }

    // --- Menu -----------------------------------------------------------------------------------

    private fun leaveMenu() {
        inMenu = false; back.isEnabled = true
        renderer.setMenu(false)
        sounds.play(Sfx.FUSE)
        ui.menu.animate().alpha(0f).setDuration(220).withEndAction { ui.menu.isVisible = inMenu }.start()
        ui.hud.isVisible = true; ui.hud.alpha = 0f; ui.hud.animate().alpha(1f).setDuration(300).start()
        if (granted(CAMERA)) startCamera() else permissions.launch(arrayOf(CAMERA, RECORD_AUDIO))
        val prefs = getPreferences(MODE_PRIVATE)
        if (!prefs.getBoolean("viu_ajuda", false)) { prefs.edit().putBoolean("viu_ajuda", true).apply(); showHelp() }
    }

    private fun showMenu() {
        if (recording) stopRecording()
        inMenu = true; back.isEnabled = false; torchOn = false
        provider?.unbindAll(); camera = null
        renderer.setMenu(true)
        ui.hud.animate().cancel(); ui.hud.isVisible = false
        ui.menu.animate().cancel(); ui.menu.isVisible = true; ui.menu.alpha = 0f
        ui.menu.animate().alpha(1f).setDuration(300).start()
    }

    /** Título com o degradê azul, roxo e vermelho das técnicas. */
    private fun paintTitle() = ui.title.addOnLayoutChangeListener { v, l, _, r, _, _, _, _, _ ->
        (v as TextView).paint.shader = LinearGradient(
            0f, 0f, (r - l).toFloat(), 0f,
            intArrayOf(0xFF5B8CFF.toInt(), 0xFFE3B8FF.toInt(), 0xFFFF5A72.toInt()), null, Shader.TileMode.CLAMP
        )
        v.invalidate()
    }

    override fun onResume() {
        super.onResume()
        // Volta das configurações com a permissão recém-concedida.
        if (camera == null && !inMenu && granted(CAMERA)) startCamera()
    }

    override fun onPause() {
        if (recording) stopRecording()
        super.onPause()
    }

    override fun onDestroy() {
        analysis.execute { tracker.close() }
        analysis.shutdown()
        renderer.release()
        sounds.release()
        super.onDestroy()
    }

    private fun granted(p: String) = ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED

    // --- Câmera ---------------------------------------------------------------------------------

    private fun startCamera() {
        ui.message.isVisible = false
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            // A pessoa pode ter voltado ao menu enquanto a câmera carregava.
            if (isDestroyed || inMenu) return@addListener
            try {
                val provider = future.get().also { this.provider = it }
                val wanted = if (front) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
                if (!provider.hasCamera(wanted)) front = !front
                val selector = if (front) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
                // Mesma proporção nas duas saídas, para os pontos da mão casarem com a imagem.
                val preview = Preview.Builder().setResolutionSelector(wide(Size(1280, 720))).build()
                preview.setSurfaceProvider(renderer)
                val frames = ImageAnalysis.Builder().setResolutionSelector(wide(Size(640, 360)))
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888).build()
                tracker.mirror = front
                frames.setAnalyzer(analysis, tracker)
                provider.unbindAll()
                camera = provider.bindToLifecycle(this, selector, preview, frames)
            } catch (e: Exception) {
                showError("Não consegui abrir a câmera: ${e.message}")
            }
            refreshTools()
        }, ContextCompat.getMainExecutor(this))
    }

    private fun wide(size: Size) = ResolutionSelector.Builder()
        .setAspectRatioStrategy(AspectRatioStrategy(AspectRatio.RATIO_16_9, AspectRatioStrategy.FALLBACK_RULE_AUTO))
        .setResolutionStrategy(ResolutionStrategy(size, ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER))
        .build()

    // --- Captura --------------------------------------------------------------------------------

    private fun setMode(photo: Boolean) {
        if (recording) return
        photoMode = photo
        ui.modePhoto.isSelected = photo; ui.modeVideo.isSelected = !photo
        ui.shutterCore.isSelected = photo
        ui.shutter.contentDescription = if (photo) "Tirar foto" else "Gravar"
    }

    private fun takePhoto() = renderer.takePhoto { bmp ->
        val uri = bmp?.let(::savePhoto)
        if (uri == null) toast("Não consegui salvar a foto") else { lastCapture = uri to "image/jpeg"; toast("Foto salva na galeria") }
        ui.hud.alpha = 0f; ui.hud.animate().alpha(1f).setDuration(220).start()
    }

    private fun savePhoto(b: Bitmap): Uri? = runCatching {
        val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "IF_${System.currentTimeMillis()}.jpg")
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/InfiniteFingers")
        })!!
        contentResolver.openOutputStream(uri)!!.use { check(b.compress(Bitmap.CompressFormat.JPEG, 95, it)) }
        uri
    }.getOrNull()

    private fun startRecording() {
        ui.shutter.isEnabled = false
        renderer.startRecording(micOn && granted(RECORD_AUDIO)) { ok ->
            ui.shutter.isEnabled = true
            if (!ok) { toast("Não consegui iniciar a gravação"); return@startRecording }
            recording = true; recordStart = SystemClock.elapsedRealtime()
            showRecording(true); tick()
        }
    }

    private fun stopRecording() {
        recording = false; showRecording(false)
        renderer.stopRecording { uri ->
            if (uri == null) toast("Gravação curta demais") else { lastCapture = uri to "video/mp4"; toast("Vídeo salvo na galeria") }
        }
    }

    private fun showRecording(on: Boolean) {
        ui.shutterCore.isActivated = on
        ui.shutterCore.animate().scaleX(if (on) .5f else 1f).scaleY(if (on) .5f else 1f).setDuration(150).start()
        ui.shutter.contentDescription = if (on) "Parar gravação" else "Gravar"
        ui.timer.isVisible = on
        for (v in listOf(ui.steps, ui.tools, ui.styles, ui.modes, ui.gallery, ui.flip)) v.isVisible = !on
    }

    private fun tick() {
        if (!recording) return
        val s = (SystemClock.elapsedRealtime() - recordStart) / 1000
        ui.timer.text = "● %02d:%02d".format(s / 60, s % 60)
        ui.timer.postDelayed(::tick, 250)
    }

    private fun openLast() {
        val (uri, type) = lastCapture ?: return toast("Grave algo primeiro")
        try {
            startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, type).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        } catch (_: ActivityNotFoundException) { toast("Nenhum app para abrir este arquivo") }
    }

    // --- Interface ------------------------------------------------------------------------------

    private fun buildStyles(row: LinearLayout) {
        val dp = resources.displayMetrics.density
        val items = listOf(
            "Cinemático" to R.drawable.style_cinematico, "Relâmpago" to R.drawable.style_relampago,
            "Vazio" to R.drawable.style_vazio, "Galáxia" to R.drawable.style_galaxia,
        )
        items.forEachIndexed { i, (name, image) ->
            val ring = ImageView(this).apply {
                setImageResource(image); clipToOutline = true
                setBackgroundResource(R.drawable.bg_style); foreground = getDrawable(R.drawable.bg_style)
            }
            val label = TextView(this).apply { text = name; textSize = 12f; setTextColor(getColor(R.color.text_dim)); gravity = Gravity.CENTER }
            val cell = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; contentDescription = "Estilo $name"
                addView(ring, LinearLayout.LayoutParams((54 * dp).toInt(), (54 * dp).toInt()))
                addView(label, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                setOnClickListener { selectStyle(i); if (inMenu) renderer.previewStyle() }
            }
            row.addView(cell, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
    }

    private fun selectStyle(i: Int) {
        renderer.style = i
        getPreferences(MODE_PRIVATE).edit().putInt("estilo", i).apply()
        for (row in listOf(ui.styles, ui.menuStyles)) for (k in 0 until row.childCount) row.getChildAt(k).isSelected = k == i
    }

    private fun refreshTools() {
        ui.sound.setImageResource(if (sounds.enabled) R.drawable.ic_sound else R.drawable.ic_sound_off)
        ui.mic.setImageResource(if (micOn && granted(RECORD_AUDIO)) R.drawable.ic_mic else R.drawable.ic_mic_off)
        ui.torch.setImageResource(if (torchOn) R.drawable.ic_flash else R.drawable.ic_flash_off)
        ui.torch.isVisible = camera?.cameraInfo?.hasFlashUnit() == true
    }

    /** Destaca os próximos gestos possíveis. */
    private fun showPhase(p: Phase) {
        val next = when (p) {
            Phase.IDLE -> setOf(0)
            Phase.BLUE, Phase.RED -> setOf(1, 3)
            Phase.BOTH -> setOf(2)
            Phase.FUSING, Phase.CHARGED -> setOf(3)
            else -> emptySet()
        }
        listOf(ui.step1, ui.step2, ui.step3, ui.step4).forEachIndexed { i, v ->
            v.isSelected = i in next
            v.alpha = if (i in next) 1f else .6f
        }
    }

    private fun onSfx(s: Sfx) {
        sounds.play(s)
        val (ms, force) = when (s) {
            Sfx.BOOM, Sfx.RED_BOOM, Sfx.FLASH -> 350L to 255
            Sfx.BLUE_BOOM -> 500L to 130
            Sfx.DOMAIN -> 600L to 200
            Sfx.FIRE -> 90L to 220
            Sfx.FUSE -> 60L to 140
            else -> 25L to 90
        }
        @Suppress("DEPRECATION")
        val v = getSystemService(VIBRATOR_SERVICE) as Vibrator
        if (v.hasVibrator()) v.vibrate(VibrationEffect.createOneShot(ms, if (v.hasAmplitudeControl()) force else VibrationEffect.DEFAULT_AMPLITUDE))
    }

    private fun showHelp() {
        AlertDialog.Builder(this).setTitle("Técnicas").setMessage(
            """
            🔵 AZUL (atrai)
            Puxa tudo para o centro e implode.

            🔴 VERMELHO (repele)
            Explosão que empurra tudo para fora.

            Levante só o indicador e sacuda para lançar. A cor alterna a cada vez: azul, vermelho, azul... Para trocar sem lançar, feche a mão e levante o dedo de novo.

            🟣 VAZIO ROXO
            Com a primeira esfera no indicador, levante o médio separado para criar a outra. Junte os dedos e sacuda.

            Tocar na tela também dispara. O tiro vai para onde os dedos apontam.

            🌌 EXPANSÃO DE DOMÍNIO
            Com os outros dedos fechados, cruze o médio sobre o indicador e segure um instante. O botão também abre.

            🛡️ INFINITO
            Mão aberta, dedos separados: ergue a barreira.

            ⚫ RAIO NEGRO
            Feche o punho até faiscar e dê um soco.

            Dica: boa luz e a mão inteira aparecendo ajudam muito.
            """.trimIndent()
        ).setPositiveButton("Bora", null).show()
    }

    private fun showCrash(text: String) {
        AlertDialog.Builder(this).setTitle("O app fechou da última vez").setMessage(text).setCancelable(false)
            .setPositiveButton("Continuar", null)
            .setNeutralButton("Compartilhar") { _, _ ->
                startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), null))
            }.show()
    }

    private fun askInSettings() = showMessage("O app precisa da câmera para enxergar sua mão.", "Abrir configurações") {
        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
    }

    private fun showError(text: String) = showMessage(text, "Tentar de novo") { recreate() }

    private fun showMessage(text: String, button: String, action: () -> Unit) {
        ui.messageText.text = text; ui.messageButton.text = button
        ui.messageButton.setOnClickListener { action() }
        ui.message.visibility = View.VISIBLE
    }

    private fun toast(t: String) = Toast.makeText(this, t, Toast.LENGTH_SHORT).show()
}
