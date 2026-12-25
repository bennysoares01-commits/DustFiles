package com.benny.dustfiles

import android.app.Activity
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.Button
import android.widget.ImageButton
import android.widget.MediaController
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import android.widget.VideoView

/**
 * Tela de vídeo do DustMusic (aba Vídeos).
 *
 * Recebe os extras [EXTRA_URI] ("uri", content:// do MediaStore) e
 * [EXTRA_TITLE] ("title"). Reproduz com VideoView + MediaController
 * (play/pause/seek do próprio controller, ancorado no container).
 *
 * Música tocando: ao abrir o vídeo, se o PlayerService estiver tocando
 * uma música (não rádio), ele é pausado com PlayerService.toggle para
 * não misturar os áudios. Rádio NÃO é pausada aqui (decisão da v3.3:
 * só música local pausa). Ao voltar, a música continua pausada de
 * propósito: quem retoma é o usuário, pelo painel/mini-player, sem
 * som surpresa ao fechar o vídeo. O PlayerService não é parado nem
 * tem a fila mexida, então voltar não quebra o player de música.
 *
 * Tela cheia simples: esconde a barra do topo e as barras do sistema;
 * voltar uma vez sai da tela cheia, voltar de novo fecha a tela.
 */
class VideoActivity : Activity() {

    private lateinit var videoView: VideoView
    private lateinit var barTop: View
    private lateinit var loading: ProgressBar
    private lateinit var tvError: TextView
    private lateinit var btnFullscreen: Button

    private var fullscreen = false
    private var prepared = false
    private var resumePositionMs = 0
    private var wasPlayingBeforePause = false
    private var failed = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_video)

        videoView = findViewById(R.id.videoView)
        barTop = findViewById(R.id.barVideoTop)
        loading = findViewById(R.id.videoLoading)
        tvError = findViewById(R.id.tvVideoError)
        btnFullscreen = findViewById(R.id.btnVideoFullscreen)

        val title = intent.getStringExtra(EXTRA_TITLE)?.takeIf { it.isNotBlank() }
            ?: "Vídeo"
        findViewById<TextView>(R.id.tvVideoTitle).text = title
        findViewById<ImageButton>(R.id.btnVideoBack).setOnClickListener { onBackPressed() }
        btnFullscreen.setOnClickListener { setFullscreen(!fullscreen) }

        val uriText = intent.getStringExtra(EXTRA_URI)
        if (uriText.isNullOrBlank()) {
            showError("Não recebi o vídeo para tocar.\nVolte e toque no vídeo de novo.")
            return
        }

        // Pausa a música local que estiver tocando (rádio fica como está).
        val current = PlayerService.currentItem
        if (PlayerService.isPlaying && current != null && !current.isRadio) {
            PlayerService.toggle(this)
        }

        resumePositionMs = savedInstanceState?.getInt(KEY_POSITION, 0) ?: 0

        val controller = MediaController(this)
        controller.setAnchorView(findViewById(R.id.videoContainer))
        videoView.setMediaController(controller)

        videoView.setOnPreparedListener { player ->
            prepared = true
            loading.visibility = View.GONE
            player.setOnInfoListener { _, what, _ ->
                // Buffering no meio do vídeo: mostra/esconde o spinner.
                when (what) {
                    android.media.MediaPlayer.MEDIA_INFO_BUFFERING_START ->
                        loading.visibility = View.VISIBLE
                    android.media.MediaPlayer.MEDIA_INFO_BUFFERING_END ->
                        loading.visibility = View.GONE
                }
                true
            }
            if (resumePositionMs > 0) {
                videoView.seekTo(resumePositionMs)
                resumePositionMs = 0
            }
            videoView.start()
            controller.show(3000)
        }
        videoView.setOnCompletionListener {
            loading.visibility = View.GONE
            controller.show(0)
        }
        videoView.setOnErrorListener { _, _, _ ->
            showError(
                "Não consegui tocar este vídeo.\n" +
                    "O formato pode não ser suportado pelo aparelho."
            )
            true
        }

        try {
            videoView.setVideoURI(Uri.parse(uriText))
            videoView.requestFocus()
        } catch (e: Exception) {
            showError("Não consegui abrir este vídeo.\nVolte e tente outro.")
        }
    }

    override fun onPause() {
        super.onPause()
        if (prepared && !failed) {
            wasPlayingBeforePause = videoView.isPlaying
            resumePositionMs = videoView.currentPosition
            if (videoView.isPlaying) videoView.pause()
        }
    }

    override fun onResume() {
        super.onResume()
        if (prepared && !failed && wasPlayingBeforePause) {
            if (resumePositionMs > 0) videoView.seekTo(resumePositionMs)
            videoView.start()
        }
        wasPlayingBeforePause = false
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        val position = if (prepared && !failed) videoView.currentPosition
        else resumePositionMs
        outState.putInt(KEY_POSITION, position)
    }

    override fun onDestroy() {
        try {
            videoView.stopPlayback()
        } catch (e: Exception) {
            // Já parado: nada a fazer.
        }
        super.onDestroy()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (fullscreen) {
            setFullscreen(false)
        } else {
            super.onBackPressed()
        }
    }

    private fun showError(message: String) {
        failed = true
        loading.visibility = View.GONE
        tvError.text = message
        tvError.visibility = View.VISIBLE
        Toast.makeText(this, "Não consegui tocar este vídeo.", Toast.LENGTH_SHORT).show()
    }

    /** Tela cheia simples: some a barra do topo e as barras do sistema. */
    private fun setFullscreen(on: Boolean) {
        fullscreen = on
        barTop.visibility = if (on) View.GONE else View.VISIBLE
        btnFullscreen.text = if (on) "Sair da tela cheia" else "Tela cheia"
        if (Build.VERSION.SDK_INT >= 30) {
            val controller = window.insetsController
            if (on) {
                controller?.hide(
                    WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars()
                )
                controller?.systemBarsBehavior =
                    WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            } else {
                controller?.show(
                    WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars()
                )
            }
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = if (on) {
                View.SYSTEM_UI_FLAG_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            } else {
                View.SYSTEM_UI_FLAG_VISIBLE
            }
        }
    }

    companion object {
        const val EXTRA_URI = "uri"
        const val EXTRA_TITLE = "title"
        private const val KEY_POSITION = "video_position_ms"
    }
}
