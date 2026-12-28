package app.infinitefingers.gl

import android.content.ContentValues
import android.content.Context
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.view.Surface

/** Grava em Filmes/InfiniteFingers o que for desenhado em [surface]. */
class VideoRecorder(private val context: Context, w: Int, h: Int, mic: Boolean, bitrate: Int) {
    private val uri: Uri = checkNotNull(
        context.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, "IF_${System.currentTimeMillis()}.mp4")
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/InfiniteFingers")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        })
    ) { "Não foi possível criar o arquivo de vídeo" }

    @Suppress("DEPRECATION")
    private val rec = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(context) else MediaRecorder()
    val surface: Surface

    init {
        try {
            context.contentResolver.openFileDescriptor(uri, "rw")!!.use { fd ->
                if (mic) rec.setAudioSource(MediaRecorder.AudioSource.CAMCORDER)
                rec.setVideoSource(MediaRecorder.VideoSource.SURFACE)
                rec.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                rec.setVideoEncoder(MediaRecorder.VideoEncoder.H264)
                rec.setVideoSize(w, h)
                rec.setVideoFrameRate(30)
                rec.setVideoEncodingBitRate(bitrate)
                if (mic) {
                    rec.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                    rec.setAudioSamplingRate(44_100)
                    rec.setAudioEncodingBitRate(128_000)
                }
                rec.setOutputFile(fd.fileDescriptor)
                rec.prepare()
            }
            surface = rec.surface
            rec.start()
        } catch (e: Exception) {
            rec.release(); discard(); throw e
        }
    }

    /** Devolve o vídeo salvo, ou null se nada chegou a ser gravado. */
    fun stop(): Uri? {
        val ok = runCatching { rec.stop() }.isSuccess
        rec.release()
        if (!ok) { discard(); return null }
        context.contentResolver.update(uri, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null)
        return uri
    }

    private fun discard() { context.contentResolver.delete(uri, null, null) }
}
