package com.benny.dustfiles

import android.app.Activity
import android.content.Intent
import android.view.View
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView

/**
 * Mini-player que aparece no rodapé das telas enquanto algo toca
 * (DustMusic ou DustRadio). A tela inclui o layout mini_player.xml e
 * chama [bind] uma vez, no onCreate. Se o layout não estiver na tela,
 * [bind] não faz nada.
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
        val playPause: ImageButton? = activity.findViewById(R.id.miniPlayPause)
        val next: ImageButton? = activity.findViewById(R.id.miniNext)
        val close: ImageButton? = activity.findViewById(R.id.miniClose)

        var loadedArtKey: String? = null

        fun refresh() {
            val item = PlayerService.currentItem
            if (item == null) {
                root.visibility = View.GONE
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

            // Capa só recarrega quando o item muda, não a cada aviso.
            // Mesmo caminho da tela cheia (ArtLoader, em background):
            // albumart via openInputStream, capa embutida e
            // loadThumbnail da música como fallbacks.
            val artKey = item.id + "|" + item.uri + "|" + (item.artUri ?: "")
            if (art != null && artKey != loadedArtKey) {
                loadedArtKey = artKey
                fun showPlaceholder() {
                    art.setImageResource(
                        if (item.isRadio) R.drawable.ic_radio
                        else R.drawable.ic_music
                    )
                    art.scaleType = ImageView.ScaleType.FIT_CENTER
                    val pad = (10 * activity.resources.displayMetrics.density)
                        .toInt()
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

        playPause?.setOnClickListener { PlayerService.toggle(activity) }
        next?.setOnClickListener { PlayerService.next(activity) }
        close?.setOnClickListener { PlayerService.stop(activity) }
        root.setOnClickListener {
            val item = PlayerService.currentItem ?: return@setOnClickListener
            activity.startActivity(
                Intent(
                    activity,
                    if (item.isRadio) RadioActivity::class.java
                    else NowPlayingActivity::class.java
                )
            )
        }

        PlayerService.addListener(listener)
        refresh()
    }
}
