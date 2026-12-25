package com.benny.dustfiles

import android.app.Activity
import android.content.Intent
import android.graphics.Outline
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewOutlineProvider
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import kotlin.math.abs

/**
 * Mini-player que aparece no rodapé das telas enquanto algo toca
 * (DustMusic ou DustRadio). A tela inclui o layout mini_player.xml e
 * chama [bind] uma vez, no onCreate. Se o layout não estiver na tela,
 * [bind] não faz nada.
 *
 * Gestos (só na área da capa/texto; os botões recebem o toque deles
 * antes e nunca são engolidos pelo gesto):
 * - toque: abre a tela cheia (NowPlaying ou DustRadio) subindo;
 * - arrastar para cima: expande, mesma animação de subida;
 * - arrastar para baixo: fecha o player, igual ao X.
 */
object MiniPlayer {

    private const val BOUND_TAG = "mini_player_bound"

    fun bind(activity: Activity) {
        val root = activity.findViewById<View>(R.id.miniPlayer) ?: return
        if (root.tag == BOUND_TAG) return
        root.tag = BOUND_TAG

        val art: ImageView? = activity.findViewById(R.id.miniArt)
        val title: TextView? = activity.findViewById(R.id.miniTitle)
        val subtitle: TextView? = activity.findViewById(R.id.miniSubtitle)
        val repeat: ImageButton? = activity.findViewById(R.id.miniRepeat)
        val playPause: ImageButton? = activity.findViewById(R.id.miniPlayPause)
        val next: ImageButton? = activity.findViewById(R.id.miniNext)
        val close: ImageButton? = activity.findViewById(R.id.miniClose)
        val density = activity.resources.displayMetrics.density

        // Capa com cantos arredondados de verdade (recorte, não só fundo).
        if (art != null) {
            val radius = 10f * density
            art.outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, radius)
                }
            }
            art.clipToOutline = true
        }

        var loadedArtKey: String? = null

        fun refresh() {
            val item = PlayerService.currentItem
            if (item == null) {
                root.visibility = View.GONE
                root.translationY = 0f
                loadedArtKey = null
                return
            }
            root.visibility = View.VISIBLE
            title?.text = item.title
            val subtitleText = when {
                PlayerService.isBuffering -> "Carregando..."
                item.subtitle.isNotBlank() -> item.subtitle
                item.isRadio -> "DustRadio"
                else -> "DustMusic"
            }
            subtitle?.text = subtitleText
            subtitle?.visibility =
                if (subtitleText.isBlank()) View.GONE else View.VISIBLE

            val playing = PlayerService.isPlaying
            playPause?.setImageResource(
                if (playing) R.drawable.ic_pause else R.drawable.ic_play
            )
            playPause?.contentDescription = if (playing) "Pausar" else "Tocar"

            repeat?.alpha = if (PlayerService.repeatMode == 0) 0.45f else 1f
            repeat?.contentDescription = when (PlayerService.repeatMode) {
                1 -> "Repetir a fila"
                2 -> "Repetir esta música"
                else -> "Repetir desligado"
            }

            // Capa só recarrega quando o item muda, não a cada aviso.
            // Mesmo caminho da tela cheia (ArtLoader, em background).
            val artKey = item.id + "|" + item.uri + "|" + (item.artUri ?: "")
            if (art != null && artKey != loadedArtKey) {
                loadedArtKey = artKey
                root.translationY = 0f
                fun showPlaceholder() {
                    art.setImageResource(
                        if (item.isRadio) R.drawable.ic_radio
                        else R.drawable.ic_music
                    )
                    art.scaleType = ImageView.ScaleType.FIT_CENTER
                    val pad = (10 * density).toInt()
                    art.setPadding(pad, pad, pad, pad)
                }
                fun showBitmap(bitmap: android.graphics.Bitmap) {
                    art.setImageBitmap(bitmap)
                    art.scaleType = ImageView.ScaleType.CENTER_CROP
                    art.setPadding(0, 0, 0, 0)
                }
                val cached = ArtLoader.cached(item, 256)
                if (cached != null) {
                    showBitmap(cached)
                } else {
                    showPlaceholder()
                    Thread {
                        val bitmap = ArtLoader.decode(activity, item, 256)
                        if (bitmap != null) {
                            activity.runOnUiThread {
                                if (!activity.isFinishing && !activity.isDestroyed &&
                                    loadedArtKey == artKey &&
                                    PlayerService.currentItem?.id == item.id
                                ) showBitmap(bitmap)
                            }
                        }
                    }.start()
                }
            }
        }

        lateinit var listener: () -> Unit
        listener = {
            if (activity.isFinishing || activity.isDestroyed) {
                PlayerService.removeListener(listener)
            } else {
                refresh()
            }
        }

        fun expand() {
            val item = PlayerService.currentItem ?: return
            root.animate().translationY(0f).setDuration(120).start()
            activity.startActivity(
                Intent(
                    activity,
                    if (item.isRadio) RadioActivity::class.java
                    else NowPlayingActivity::class.java
                )
            )
            activity.overridePendingTransition(R.anim.slide_up_in, R.anim.stay)
        }

        fun dismissBySwipe() {
            // Desce saindo da tela e para o player, igual ao X.
            root.animate()
                .translationY(root.height.toFloat() + 24f * density)
                .alpha(0f)
                .setDuration(180)
                .withEndAction {
                    root.alpha = 1f
                    root.translationY = 0f
                    PlayerService.stop(activity)
                }
                .start()
        }

        playPause?.setOnClickListener { PlayerService.toggle(activity) }
        next?.setOnClickListener { PlayerService.next(activity) }
        repeat?.setOnClickListener {
            PlayerService.cycleRepeat(activity)
            refresh()
        }
        close?.setOnClickListener { PlayerService.stop(activity) }

        // Gesto vertical na raiz. Toque nos botões nem chega aqui
        // (o botão consome o evento), então clique neles nunca vira
        // arrasto. Toque curto sem arrasto continua sendo clique.
        val touchSlop = ViewConfiguration.get(activity).scaledTouchSlop
        var downX = 0f
        var downY = 0f
        var dragging = false
        var suppressClickUntil = 0L
        root.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    dragging = false
                    root.animate().cancel()
                    false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downX
                    val dy = event.rawY - downY
                    if (!dragging && abs(dy) > touchSlop &&
                        abs(dy) > abs(dx) * 1.2f
                    ) {
                        dragging = true
                    }
                    if (dragging) {
                        // Segue o dedo com resistência para cima e
                        // livre para baixo (rumo a fechar).
                        root.translationY = if (dy < 0) {
                            (dy * 0.45f).coerceAtLeast(-56f * density)
                        } else {
                            dy.coerceAtMost(96f * density)
                        }
                        true
                    } else {
                        false
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (dragging) {
                        dragging = false
                        suppressClickUntil =
                            System.currentTimeMillis() + 350L
                        val dy = event.rawY - downY
                        when {
                            event.actionMasked == MotionEvent.ACTION_UP &&
                                dy < -44f * density -> expand()
                            event.actionMasked == MotionEvent.ACTION_UP &&
                                dy > 52f * density -> dismissBySwipe()
                            else -> root.animate()
                                .translationY(0f)
                                .setDuration(160)
                                .start()
                        }
                        true
                    } else {
                        false
                    }
                }
                else -> false
            }
        }
        root.setOnClickListener {
            if (System.currentTimeMillis() < suppressClickUntil) {
                return@setOnClickListener
            }
            expand()
        }

        PlayerService.addListener(listener)
        refresh()
    }
}
