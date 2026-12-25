package com.benny.dustfiles

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.Icon
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.widget.Toast
import java.util.concurrent.CopyOnWriteArrayList
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory

/**
 * Um item tocável: música local (content://, file:// ou caminho) ou
 * estação de rádio (http/https). [artUri] é a capa (content:// ou file://);
 * URL http de capa não é baixada aqui, cai no ícone do app.
 */
data class PlayItem(
    val uri: String,
    val title: String,
    val subtitle: String,
    val artUri: String? = null,
    val isRadio: Boolean = false,
    val id: String = uri,
    val album: String = "",
    val path: String = ""

)

/**
 * Motor de reprodução do DustMusic e da DustRadio.
 *
 * Serviço em primeiro plano com ExoPlayer (Media3: HLS, MP3/AAC, local), notificação
 * estilo player, MediaSession, foco de áudio, pausa ao tirar o fone e
 * travas de CPU/Wi-Fi para rádio. A API pública fica no companion object;
 * as telas leem o estado por ele, registram listener para mudanças e
 * fazem polling de [positionMs] quando precisam da posição.
 */
class PlayerService : Service() {

    companion object {
        private const val CHANNEL_ID = "dustfiles_player"
        private const val NOTIF_ID = 7001

        private const val ACTION_PLAY_QUEUE = "com.benny.dustfiles.player.PLAY_QUEUE"
        private const val ACTION_TOGGLE = "com.benny.dustfiles.player.TOGGLE"
        private const val ACTION_NEXT = "com.benny.dustfiles.player.NEXT"
        private const val ACTION_PREV = "com.benny.dustfiles.player.PREV"
        private const val ACTION_STOP = "com.benny.dustfiles.player.STOP"
        private const val ACTION_SEEK = "com.benny.dustfiles.player.SEEK"
        private const val ACTION_SHUFFLE = "com.benny.dustfiles.player.SHUFFLE"
        private const val ACTION_REPEAT = "com.benny.dustfiles.player.REPEAT"
        private const val EXTRA_SEEK_MS = "seek_ms"

        private val mainHandler = Handler(Looper.getMainLooper())
        private val listeners = CopyOnWriteArrayList<() -> Unit>()

        @Volatile
        private var serviceRef: PlayerService? = null

        // Estado público (escrito só pelo serviço, na thread principal).
        @Volatile
        private var stateItem: PlayItem? = null

        @Volatile
        private var statePlaying: Boolean = false

        @Volatile
        private var stateBuffering: Boolean = false

        @Volatile
        private var stateShuffle: Boolean = false

        @Volatile
        private var stateRepeat: Int = 0

        // Velocidade escolhida para música (rádio sempre toca a 1x,
        // sem apagar esta escolha). Carregada do MusicStore ao subir
        // o serviço e a cada playQueue.
        @Volatile
        private var stateSpeed: Float = 1f

        // Timer para dormir: minutos > 0, -1 = fim da música, 0 = desligado.
        @Volatile
        private var stateSleepMinutes: Int = 0

        private var sleepRunnable: Runnable? = null
        private var sleepAppContext: Context? = null

        // Fila pendente entregue pelo playQueue e consumida no onStartCommand.
        @Volatile
        private var pendingItems: List<PlayItem>? = null

        @Volatile
        private var pendingIndex: Int = 0

        /** Item atual, ou null quando nada está carregado. */
        val currentItem: PlayItem?
            get() = stateItem

        /** true quando deve estar tocando (inclusive carregando o stream). */
        val isPlaying: Boolean
            get() = statePlaying

        /** true enquanto o stream/arquivo está carregando. */
        val isBuffering: Boolean
            get() = stateBuffering

        /** Modo aleatório ligado ou não. */
        val shuffle: Boolean
            get() = stateShuffle

        /** 0 = desligado, 1 = repetir a fila, 2 = repetir a atual. */
        val repeatMode: Int
            get() = stateRepeat

        /** Velocidade escolhida para música (rádio toca a 1x mesmo assim). */
        val playbackSpeed: Float
            get() = stateSpeed

        /** Timer: minutos restantes programados, -1 = fim da música, 0 = desligado. */
        val sleepTimerMinutes: Int
            get() = stateSleepMinutes

        /** Rótulo do timer para a tela, ou null se desligado. */
        val sleepTimerLabel: String?
            get() = when {
                stateSleepMinutes > 0 ->
                    "Timer: " + stateSleepMinutes + " min"
                stateSleepMinutes < 0 -> "Timer: fim da música"
                else -> null
            }

        /** Fila atual (para a tela de fila do DustMusic). */
        val queueItems: List<PlayItem>
            get() = serviceRef?.queueSnapshot() ?: emptyList()

        /** Índice do item atual na fila, ou -1. */
        val currentIndex: Int
            get() = serviceRef?.indexSnapshot() ?: -1

        /** Sessão de áudio do player (equalizador do sistema), ou 0. */
        val audioSessionId: Int
            get() = serviceRef?.sessionIdSnapshot() ?: 0

        /** Posição atual em ms (0 se nada carregado). Telas fazem polling. */
        fun positionMs(): Int = serviceRef?.playerPosition() ?: 0

        /** Duração em ms; -1 para rádio ou quando ainda não se sabe. */
        fun durationMs(): Int = serviceRef?.playerDuration() ?: -1

        /**
         * Troca a fila inteira e começa a tocar a partir de [index].
         * Para rádio, a fila é a lista de estações (next/prev troca de estação).
         */
        fun playQueue(context: Context, items: List<PlayItem>, index: Int) {
            if (items.isEmpty()) {
                Toast.makeText(
                    context,
                    "Nada para tocar aqui.",
                    Toast.LENGTH_SHORT
                ).show()
                return
            }
            try {
                stateSpeed = MusicStore.speed(context)
            } catch (e: Exception) {
            }
            pendingItems = items
            pendingIndex = index.coerceIn(0, items.lastIndex)
            // Feedback imediato: a tela já mostra "Carregando..." e o
            // mini-player aparece antes mesmo do serviço subir.
            stateItem = items[pendingIndex]
            statePlaying = true
            stateBuffering = true
            notifyListeners()
            val intent = Intent(context, PlayerService::class.java)
                .setAction(ACTION_PLAY_QUEUE)
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            } catch (e: Exception) {
                pendingItems = null
                stateItem = null
                statePlaying = false
                stateBuffering = false
                notifyListeners()
                Toast.makeText(
                    context,
                    "Não consegui iniciar a reprodução.",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }

        /** Alterna tocar/pausar. Sem item carregado, não faz nada. */
        fun toggle(context: Context) {
            if (currentItem == null) return
            if (serviceRef == null) {
                Toast.makeText(context, "Carregando...", Toast.LENGTH_SHORT).show()
                return
            }
            send(context, ACTION_TOGGLE)
        }

        /** Próxima da fila (com volta ao começo no fim). */
        fun next(context: Context) {
            if (currentItem == null) return
            if (serviceRef == null) {
                Toast.makeText(context, "Carregando...", Toast.LENGTH_SHORT).show()
                return
            }
            send(context, ACTION_NEXT)
        }

        /** Anterior da fila; música com mais de 3s tocados recomeça. */
        fun prev(context: Context) {
            if (currentItem == null) return
            if (serviceRef == null) {
                Toast.makeText(context, "Carregando...", Toast.LENGTH_SHORT).show()
                return
            }
            send(context, ACTION_PREV)
        }

        /** Para tudo: some a notificação, o mini-player e o serviço. */
        fun stop(context: Context) {
            if (serviceRef != null) {
                send(context, ACTION_STOP)
            } else {
                stateItem = null
                statePlaying = false
                stateBuffering = false
                notifyListeners()
            }
        }

        /** Pula para [ms] na música atual. Rádio ignora. */
        fun seekTo(context: Context, ms: Int) {
            if (currentItem == null) return
            if (serviceRef == null) {
                Toast.makeText(context, "Carregando...", Toast.LENGTH_SHORT).show()
                return
            }
            send(context, ACTION_SEEK, ms.coerceAtLeast(0))
        }

        /** Liga/desliga o aleatório (vale já para a próxima troca). */
        fun toggleShuffle(context: Context) {
            if (serviceRef != null) {
                send(context, ACTION_SHUFFLE)
            } else {
                stateShuffle = !stateShuffle
                notifyListeners()
            }
        }

        /** Gira o repetir: desligado, fila toda, só a atual, desligado... */
        fun cycleRepeat(context: Context) {
            if (serviceRef != null) {
                send(context, ACTION_REPEAT)
            } else {
                stateRepeat = (stateRepeat + 1) % 3
                notifyListeners()
            }
        }

        /**
         * Velocidade da música (0.5x a 2x na tela). Persiste no
         * MusicStore e aplica já no ExoPlayer; rádio continua a 1x
         * sem apagar a escolha.
         */
        fun setSpeed(context: Context, speed: Float) {
            val clean = if (speed.isNaN() || speed <= 0f) 1f
            else speed.coerceIn(0.25f, 4f)
            stateSpeed = clean
            try {
                MusicStore.saveSpeed(context, clean)
            } catch (e: Exception) {
            }
            serviceRef?.applySpeedInternal()
            notifyListeners()
        }

        /**
         * Timer para dormir. [minutes] > 0 agenda a parada; com
         * [endOfTrack] para quando a música atual acabar (transição
         * automática ou fim da fila); minutes = 0 e endOfTrack = false
         * cancela. Ao vencer: toast e stopEverything (some notificação
         * e mini-player, como o X).
         */
        fun setSleepTimer(context: Context, minutes: Int, endOfTrack: Boolean) {
            sleepAppContext = context.applicationContext
            sleepRunnable?.let { mainHandler.removeCallbacks(it) }
            sleepRunnable = null
            when {
                endOfTrack -> stateSleepMinutes = -1
                minutes > 0 -> {
                    stateSleepMinutes = minutes
                    val runnable = Runnable { fireSleepTimer(false) }
                    sleepRunnable = runnable
                    mainHandler.postDelayed(runnable, minutes.toLong() * 60_000L)
                }
                else -> stateSleepMinutes = 0
            }
            notifyListeners()
        }

        private fun fireSleepTimer(endOfTrack: Boolean) {
            sleepRunnable?.let { mainHandler.removeCallbacks(it) }
            sleepRunnable = null
            stateSleepMinutes = 0
            val service = serviceRef
            if (service != null) {
                service.sleepTimerFired(endOfTrack)
            } else {
                stateItem = null
                statePlaying = false
                stateBuffering = false
                sleepAppContext?.let { ctx ->
                    Toast.makeText(
                        ctx,
                        "Timer encerrado. Reprodução parada.",
                        Toast.LENGTH_LONG
                    ).show()
                }
                notifyListeners()
            }
        }

        private fun clearSleepTimer() {
            sleepRunnable?.let { mainHandler.removeCallbacks(it) }
            sleepRunnable = null
            stateSleepMinutes = 0
        }

        /**
         * Tira a música [id] da fila (ExoPlayer e lista). Se era a
         * atual, avança para a próxima (mantendo tocar/pausado);
         * se a fila esvaziar, para tudo.
         */
        fun removeFromQueue(context: Context, id: String) {
            val service = serviceRef
            if (service != null) {
                service.removeFromQueueInternal(id)
                return
            }
            pendingItems = pendingItems?.filter { it.id != id }
            if (stateItem?.id == id) {
                stateItem = null
                statePlaying = false
                stateBuffering = false
                notifyListeners()
            }
        }

        /**
         * Atualiza título/artista/álbum da música atual na fila, no
         * estado público, na notificação e na sessão de mídia.
         */
        fun updateCurrentMeta(
            context: Context,
            title: String,
            artist: String,
            album: String
        ) {
            val service = serviceRef
            if (service != null) {
                service.updateMetaInternal(title, artist, album)
            } else {
                stateItem = stateItem?.copy(
                    title = title, subtitle = artist, album = album
                )
                notifyListeners()
            }
        }

        /** Listener chamado na thread principal a cada mudança de estado. */
        fun addListener(l: () -> Unit) {
            if (!listeners.contains(l)) listeners.add(l)
        }

        fun removeListener(l: () -> Unit) {
            listeners.remove(l)
        }

        private fun send(context: Context, action: String, seekMs: Int? = null) {
            val intent = Intent(context, PlayerService::class.java).setAction(action)
            if (seekMs != null) intent.putExtra(EXTRA_SEEK_MS, seekMs)
            try {
                context.startService(intent)
            } catch (e: Exception) {
                // Nunca silêncio: se o comando não chegou ao serviço, avisa.
                Toast.makeText(
                    context,
                    "Não consegui falar com o player. Toque de novo.",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }

        private fun notifyListeners() {
            val copy = listeners.toList()
            if (copy.isEmpty()) return
            mainHandler.post {
                for (l in copy) {
                    try {
                        l()
                    } catch (e: Exception) {
                        // Listener quebrado não pode derrubar o player.
                    }
                }
            }
        }
    }

    private var player: ExoPlayer? = null
    private var wantPlay: Boolean = false
    private var completed: Boolean = false
    private var queue: List<PlayItem> = emptyList()
    private var index: Int = -1
    private var consecutiveErrors: Int = 0
    private var lastRecentId: String? = null
    private var lastRecentAtMs: Long = 0L

    private lateinit var session: MediaSession
    private var resumeOnGain: Boolean = false

    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    private var artCacheKey: String? = null
    private var artCache: Bitmap? = null
    private var foregroundErrorShown: Boolean = false

    private val noisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) {
                pausePlayback()
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        serviceRef = this
        try {
            stateSpeed = MusicStore.speed(this)
        } catch (e: Exception) {
        }
        createChannel()

        session = MediaSession(this, "DustFilesPlayer")
        session.setCallback(object : MediaSession.Callback() {
            override fun onPlay() = resumePlayback()
            override fun onPause() = pausePlayback()
            override fun onSkipToNext() = doNext()
            override fun onSkipToPrevious() = doPrev()
            override fun onStop() = stopEverything()
            override fun onSeekTo(pos: Long) = seekInternal(pos.toInt())
        })
        @Suppress("DEPRECATION")
        session.setFlags(
            MediaSession.FLAG_HANDLES_MEDIA_BUTTONS or
                MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS
        )
        session.isActive = true

        val filter = IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(noisyReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(noisyReceiver, filter)
        }

        try {
            val power = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = power.newWakeLock(
                PowerManager.PARTIAL_WAKE_LOCK, "DustFiles:Player"
            ).apply { setReferenceCounted(false) }
        } catch (e: Exception) {
            wakeLock = null
        }
        try {
            val wifi = applicationContext
                .getSystemService(Context.WIFI_SERVICE) as WifiManager
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                WifiManager.WIFI_MODE_FULL_LOW_LATENCY
            } else {
                @Suppress("DEPRECATION")
                WifiManager.WIFI_MODE_FULL
            }
            wifiLock = wifi.createWifiLock(mode, "DustFiles:Player")
                .apply { setReferenceCounted(false) }
        } catch (e: Exception) {
            wifiLock = null
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_PLAY_QUEUE -> {
                val items = pendingItems
                val startIndex = pendingIndex
                pendingItems = null
                if (!items.isNullOrEmpty()) {
                    queue = items
                    consecutiveErrors = 0
                    playAt(startIndex.coerceIn(0, items.lastIndex))
                } else if (stateItem != null && queue.isNotEmpty()) {
                    // Já estava tocando algo: só garante o primeiro plano.
                    updateNotification()
                } else if (stateItem != null) {
                    // Estado otimista sem fila (fila pendente se perdeu):
                    // avisa e limpa, em vez de ficar "Carregando..." eterno.
                    Toast.makeText(
                        this,
                        "Não consegui iniciar a reprodução. Toque de novo.",
                        Toast.LENGTH_LONG
                    ).show()
                    startForegroundWith(buildNotification())
                    stopEverything()
                } else {
                    // startForegroundService exige startForeground rápido,
                    // mesmo quando não há nada para tocar.
                    startForegroundWith(buildNotification())
                    stopEverything()
                }
            }
            ACTION_TOGGLE -> toggleInternal()
            ACTION_NEXT -> doNext()
            ACTION_PREV -> doPrev()
            ACTION_SEEK -> seekInternal(intent.getIntExtra(EXTRA_SEEK_MS, 0))
            ACTION_SHUFFLE -> {
                stateShuffle = !stateShuffle
                try { player?.shuffleModeEnabled = stateShuffle } catch (e: Exception) {}
                notifyListeners()
            }
            ACTION_REPEAT -> {
                stateRepeat = (stateRepeat + 1) % 3
                try {
                    player?.repeatMode = when (stateRepeat) {
                        1 -> Player.REPEAT_MODE_ALL
                        2 -> Player.REPEAT_MODE_ONE
                        else -> Player.REPEAT_MODE_OFF
                    }
                } catch (e: Exception) {}
                notifyListeners()
            }
            ACTION_STOP -> stopEverything()
            else -> {
                if (stateItem == null) stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        clearSleepTimer()
        try {
            unregisterReceiver(noisyReceiver)
        } catch (e: Exception) {
        }
        releasePlayer()
        releaseLocks()
        try {
            session.isActive = false
            session.release()
        } catch (e: Exception) {
        }
        if (serviceRef === this) serviceRef = null
        if (stateItem != null) {
            stateItem = null
            statePlaying = false
            stateBuffering = false
            notifyListeners()
        }
        super.onDestroy()
    }

    // ---------- Reprodução ----------

    private fun ensurePlayer(): ExoPlayer {
        player?.let { return it }
        val httpFactory = DefaultHttpDataSource.Factory()
            .setUserAgent("DustFiles/3.2 (Android)")
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(15000)
            .setReadTimeoutMs(15000)
        val exo = ExoPlayer.Builder(this)
            .setMediaSourceFactory(
                DefaultMediaSourceFactory(
                    DefaultDataSource.Factory(this, httpFactory)
                )
            )
            .build()
        exo.setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                .build(),
            true // ExoPlayer cuida do foco de áudio (pausa/abaixa/retoma)
        )
        exo.setWakeMode(C.WAKE_MODE_NETWORK)
        exo.addListener(playerListener)
        player = exo
        applySpeedInternal()
        return exo
    }

    private val playerListener = object : Player.Listener {
        override fun onPlaybackStateChanged(playbackState: Int) {
            when (playbackState) {
                Player.STATE_BUFFERING -> stateBuffering = true
                Player.STATE_READY -> {
                    stateBuffering = false
                    consecutiveErrors = 0
                }
                Player.STATE_ENDED -> onEnded()
                Player.STATE_IDLE -> stateBuffering = false
            }
            syncPlayingState()
            refreshUi()
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            syncPlayingState()
            if (isPlaying && stateItem?.isRadio == true) acquireLocks()
            if (!isPlaying && !wantPlay) releaseLocks()
            refreshUi()
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            wantPlay = playWhenReady
            syncPlayingState()
            refreshUi()
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            val exo = player ?: return
            val newIndex = exo.currentMediaItemIndex
            if (newIndex in queue.indices) {
                index = newIndex
                stateItem = queue[newIndex]
                completed = false
            }
            applySpeedInternal()
            // Timer "fim da música": a troca automática significa que a
            // música anterior acabou; para em vez de seguir a fila.
            if (stateSleepMinutes < 0 &&
                reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO &&
                stateItem?.isRadio != true
            ) {
                fireSleepTimer(true)
                return
            }
            stateItem?.let { markRecent(it) }
            refreshUi()
        }

        override fun onPlayerError(error: PlaybackException) {
            onPlayerError()
        }
    }

    private fun syncPlayingState() {
        val exo = player
        statePlaying = wantPlay && exo != null &&
            exo.playbackState != Player.STATE_ENDED &&
            exo.playbackState != Player.STATE_IDLE
        if (exo?.playbackState == Player.STATE_BUFFERING) stateBuffering = true
        if (exo?.playbackState == Player.STATE_READY) stateBuffering = false
    }

    internal fun queueSnapshot(): List<PlayItem> = queue
    internal fun indexSnapshot(): Int = index
    internal fun sessionIdSnapshot(): Int = try {
        player?.audioSessionId ?: 0
    } catch (e: Exception) {
        0
    }

    private fun playAt(newIndex: Int, autoplay: Boolean = true) {
        if (queue.isEmpty()) return
        index = newIndex.coerceIn(0, queue.lastIndex)
        val item = queue[index]
        stateItem = item
        wantPlay = autoplay
        completed = false
        statePlaying = autoplay
        stateBuffering = true
        markRecent(item)
        // Notificação/mini-player na hora, antes de o stream responder.
        refreshUi()

        try {
            val exo = ensurePlayer()
            val mediaItems = queue.map { playItem ->
                MediaItem.Builder()
                    .setMediaId(playItem.id)
                    .setUri(playItem.uri)
                    .build()
            }
            exo.repeatMode = when (stateRepeat) {
                1 -> Player.REPEAT_MODE_ALL
                2 -> Player.REPEAT_MODE_ONE
                else -> Player.REPEAT_MODE_OFF
            }
            exo.shuffleModeEnabled = stateShuffle
            exo.setMediaItems(mediaItems, index, 0L)
            applySpeedInternal()
            exo.prepare()
            exo.playWhenReady = autoplay
            if (item.isRadio) acquireLocks()
        } catch (e: Exception) {
            // Falha ao montar o player: avisa e fica pausado na tela,
            // nunca "clicou e nada aconteceu".
            completed = true
            wantPlay = false
            statePlaying = false
            stateBuffering = false
            releaseLocks()
            Toast.makeText(
                this,
                if (item.isRadio) "Não consegui tocar esta estação, tente outra."
                else "Não consegui tocar esta música.",
                Toast.LENGTH_LONG
            ).show()
        }
        refreshUi()
    }

    private fun onEnded() {
        val item = stateItem ?: return
        if (stateSleepMinutes < 0 && !item.isRadio) {
            fireSleepTimer(true)
            return
        }
        completed = true
        wantPlay = false
        statePlaying = false
        stateBuffering = false
        releaseLocks()
        if (item.isRadio) {
            Toast.makeText(
                this,
                "A transmissão da rádio foi interrompida. Toque em tocar para reconectar.",
                Toast.LENGTH_LONG
            ).show()
        }
        refreshUi()
    }

    private fun onPlayerError() {
        val item = stateItem
        stateBuffering = false
        if (item == null) {
            stopEverything()
            return
        }
        if (item.isRadio) {
            // Nunca silêncio: avisa, mantém a estação pausada na tela e
            // no mini-player para tentar de novo ou trocar de estação.
            completed = true
            wantPlay = false
            statePlaying = false
            try { player?.playWhenReady = false } catch (e: Exception) {}
            releaseLocks()
            Toast.makeText(
                this,
                "Não consegui tocar esta estação, tente outra.",
                Toast.LENGTH_LONG
            ).show()
            refreshUi()
            return
        }
        consecutiveErrors++
        Toast.makeText(
            this,
            "Não consegui tocar esta música.",
            Toast.LENGTH_SHORT
        ).show()
        if (queue.size > 1 && consecutiveErrors < queue.size) {
            playAt(if (index < queue.lastIndex) index + 1 else 0)
        } else {
            completed = true
            wantPlay = false
            statePlaying = false
            try { player?.playWhenReady = false } catch (e: Exception) {}
            refreshUi()
        }
    }

    private fun toggleInternal() {
        if (stateItem == null) return
        if (wantPlay) pausePlayback() else resumePlayback()
    }

    private fun pausePlayback() {
        wantPlay = false
        statePlaying = false
        try { player?.pause() } catch (e: Exception) {}
        releaseLocks()
        refreshUi()
    }

    private fun resumePlayback() {
        val item = stateItem ?: return
        if (player == null || completed) {
            // Rádio que caiu/deu erro e música que terminou: recarrega.
            if (queue.isNotEmpty()) playAt(index.coerceAtLeast(0))
            return
        }
        wantPlay = true
        statePlaying = true
        try { player?.play() } catch (e: Exception) {}
        if (item.isRadio) acquireLocks()
        refreshUi()
    }

    private fun doNext() {
        if (queue.isEmpty() || stateItem == null) return
        val exo = player
        if (exo == null || completed) {
            playAt(if (index < queue.lastIndex) index + 1 else 0)
            return
        }
        if (exo.hasNextMediaItem()) {
            exo.seekToNextMediaItem()
            exo.playWhenReady = true
            wantPlay = true
        } else {
            playAt(0)
        }
        refreshUi()
    }

    private fun doPrev() {
        if (queue.isEmpty() || stateItem == null) return
        val item = stateItem
        if (item != null && !item.isRadio && playerPosition() > 3000) {
            seekInternal(0)
            if (!wantPlay) resumePlayback()
            return
        }
        val exo = player
        if (exo == null || completed) {
            playAt(if (index > 0) index - 1 else queue.lastIndex)
            return
        }
        if (exo.hasPreviousMediaItem()) {
            exo.seekToPreviousMediaItem()
            exo.playWhenReady = true
            wantPlay = true
        } else {
            playAt(queue.lastIndex)
        }
        refreshUi()
    }

    private fun seekInternal(ms: Int) {
        val item = stateItem ?: return
        if (item.isRadio) return
        try {
            player?.seekTo(ms.coerceAtLeast(0).toLong())
            completed = false
        } catch (e: Exception) {}
        updateSessionState()
        notifyListeners()
    }

    // ---------- velocidade / timer / fila / metadados ----------

    /** Rádio sempre a 1x; música usa a velocidade escolhida. */
    private fun effectiveSpeed(): Float =
        if (stateItem?.isRadio == true) 1f else stateSpeed

    internal fun applySpeedInternal() {
        try {
            player?.playbackParameters =
                PlaybackParameters(effectiveSpeed(), 1f)
        } catch (e: Exception) {
        }
        updateSessionState()
    }

    internal fun sleepTimerFired(endOfTrack: Boolean) {
        Toast.makeText(
            this,
            if (endOfTrack) "Timer: fim da música. Reprodução parada."
            else "Timer encerrado. Reprodução parada.",
            Toast.LENGTH_LONG
        ).show()
        stopEverything()
    }

    internal fun removeFromQueueInternal(id: String) {
        if (queue.none { it.id == id }) {
            if (stateItem?.id == id) stopEverything()
            return
        }
        val wasCurrent = stateItem?.id == id
        val wasPlaying = wantPlay
        val oldIndex = index
        val survivors = queue.filter { it.id != id }
        if (survivors.isEmpty()) {
            stopEverything()
            return
        }
        if (wasCurrent) {
            // Próxima sobrevivente depois da atual; se não houver,
            // a última da fila. Mantém tocar/pausado como estava.
            val nextPos = queue.take(oldIndex.coerceAtLeast(0))
                .count { it.id != id }
            queue = survivors
            playAt(nextPos.coerceIn(0, survivors.lastIndex), wasPlaying)
            return
        }
        // Não era a atual: tira só os itens do ExoPlayer, sem
        // interromper o que está tocando.
        val exo = player
        if (exo != null) {
            try {
                val positions = queue.indices
                    .filter { queue[it].id == id }
                    .sortedDescending()
                for (pos in positions) {
                    if (pos < exo.mediaItemCount) exo.removeMediaItem(pos)
                }
            } catch (e: Exception) {
            }
        }
        val removedBefore = queue.take(oldIndex.coerceAtLeast(0))
            .count { it.id == id }
        queue = survivors
        index = (oldIndex - removedBefore).coerceIn(0, survivors.lastIndex)
        stateItem = survivors[index]
        refreshUi()
    }

    internal fun updateMetaInternal(title: String, artist: String, album: String) {
        val current = stateItem ?: return
        queue = queue.map { item ->
            if (item.id == current.id) {
                item.copy(title = title, subtitle = artist, album = album)
            } else {
                item
            }
        }
        stateItem = current.copy(title = title, subtitle = artist, album = album)
        artCacheKey = null
        refreshUi()
    }

    /** Registra a música nos recentes (nunca rádio, sem duplicar o início). */
    private fun markRecent(item: PlayItem) {
        if (item.isRadio || item.id.isBlank()) return
        val now = System.currentTimeMillis()
        if (item.id == lastRecentId && now - lastRecentAtMs < 2000L) return
        lastRecentId = item.id
        lastRecentAtMs = now
        try {
            MusicStore.addRecent(this, item.id)
        } catch (e: Exception) {
        }
    }

    private fun stopEverything() {
        clearSleepTimer()
        foregroundErrorShown = false
        wantPlay = false
        resumeOnGain = false
        releasePlayer()
        releaseLocks()
        queue = emptyList()
        index = -1
        stateItem = null
        statePlaying = false
        stateBuffering = false
        try {
            session.isActive = false
        } catch (e: Exception) {}
        try {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } catch (e: Exception) {}
        try {
            val manager = getSystemService(Context.NOTIFICATION_SERVICE)
                as NotificationManager
            manager.cancel(NOTIF_ID)
        } catch (e: Exception) {}
        notifyListeners()
        stopSelf()
    }

    private fun releasePlayer() {
        try { player?.removeListener(playerListener) } catch (e: Exception) {}
        try { player?.release() } catch (e: Exception) {}
        player = null
    }

    internal fun playerPosition(): Int {
        val exo = player ?: return 0
        return try {
            exo.currentPosition.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
        } catch (e: Exception) {
            0
        }
    }

    internal fun playerDuration(): Int {
        if (stateItem?.isRadio == true) return -1
        val exo = player ?: return -1
        return try {
            val duration = exo.duration
            if (duration == C.TIME_UNSET || duration < 0) -1
            else duration.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        } catch (e: Exception) {
            -1
        }
    }

    // ---------- Travas (rádio com tela desligada) ----------

    private fun acquireLocks() {
        try {
            if (wakeLock?.isHeld != true) wakeLock?.acquire()
        } catch (e: Exception) {
        }
        try {
            if (wifiLock?.isHeld != true) wifiLock?.acquire()
        } catch (e: Exception) {
        }
    }

    private fun releaseLocks() {
        try {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        } catch (e: Exception) {
        }
        try {
            if (wifiLock?.isHeld == true) wifiLock?.release()
        } catch (e: Exception) {
        }
    }

    // ---------- Notificação e sessão ----------

    private fun refreshUi() {
        updateSessionMetadata()
        updateSessionState()
        updateNotification()
        notifyListeners()
    }

    private fun appName(item: PlayItem?): String =
        if (item?.isRadio == true) "DustRadio" else "DustMusic"

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(Context.NOTIFICATION_SERVICE)
            as NotificationManager
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "DustMusic e DustRadio",
            NotificationManager.IMPORTANCE_LOW
        )
        channel.description =
            "Controles de reprodução do DustMusic e da DustRadio"
        channel.setShowBadge(false)
        channel.lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        manager.createNotificationChannel(channel)
    }

    private fun updateNotification() {
        if (stateItem == null) return
        startForegroundWith(buildNotification())
    }

    private fun startForegroundWith(notification: Notification) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(
                    NOTIF_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
                )
            } else {
                startForeground(NOTIF_ID, notification)
            }
        } catch (e: Exception) {
            // A notificação pode falhar (permissão/sistema); o áudio
            // continua, mas avisa uma vez em vez de falhar em silêncio.
            if (!foregroundErrorShown) {
                foregroundErrorShown = true
                Toast.makeText(
                    this,
                    "Tocando, mas não consegui mostrar a notificação do player.",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private fun servicePendingIntent(action: String, requestCode: Int): PendingIntent {
        val intent = Intent(this, PlayerService::class.java).setAction(action)
        return PendingIntent.getService(
            this,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun buildNotification(): Notification {
        val item = stateItem
        val openIntent = Intent(
            this,
            if (item?.isRadio == true) RadioActivity::class.java
            else NowPlayingActivity::class.java
        ).addFlags(
            Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        )
        val contentIntent = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }

        val playing = statePlaying
        builder
            .setSmallIcon(R.drawable.ic_music)
            .setContentTitle(item?.title ?: "DustFiles")
            .setContentText(item?.subtitle ?: "")
            .setSubText(appName(item))
            .setContentIntent(contentIntent)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setOngoing(playing)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(this, R.drawable.ic_prev),
                    "Anterior",
                    servicePendingIntent(ACTION_PREV, 1)
                ).build()
            )
            .addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(
                        this,
                        if (playing) R.drawable.ic_pause else R.drawable.ic_play
                    ),
                    if (playing) "Pausar" else "Tocar",
                    servicePendingIntent(ACTION_TOGGLE, 2)
                ).build()
            )
            .addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(this, R.drawable.ic_next),
                    "Próxima",
                    servicePendingIntent(ACTION_NEXT, 3)
                ).build()
            )
            .addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(this, R.drawable.ic_close),
                    "Fechar",
                    servicePendingIntent(ACTION_STOP, 4)
                ).build()
            )
            .setStyle(
                Notification.MediaStyle()
                    .setMediaSession(session.sessionToken)
                    .setShowActionsInCompactView(0, 1, 2)
            )

        loadArt(item)?.let { builder.setLargeIcon(it) }
        return builder.build()
    }

    /**
     * Capa do item para notificação/sessão, pelo mesmo caminho da tela
     * cheia (ArtLoader: albumart via openInputStream, capa embutida,
     * loadThumbnail da música). Cache de um item só por cima do cache
     * do ArtLoader, porque a notificação é remontada a cada atualização.
     * Sem capa utilizável, usa o ícone do app.
     */
    private fun loadArt(item: PlayItem?): Bitmap? {
        val key = if (item == null) "" else
            item.id + "|" + item.uri + "|" + (item.artUri ?: "")
        if (key == artCacheKey) return artCache
        var bitmap: Bitmap? = if (item != null) ArtLoader.decode(this, item, 512) else null
        if (bitmap == null) {
            bitmap = try {
                BitmapFactory.decodeResource(resources, R.mipmap.ic_launcher)
            } catch (e: Exception) {
                null
            }
        }
        if (bitmap != null && (bitmap.width > 512 || bitmap.height > 512)) {
            val scale = 512f / maxOf(bitmap.width, bitmap.height)
            bitmap = try {
                Bitmap.createScaledBitmap(
                    bitmap,
                    (bitmap.width * scale).toInt().coerceAtLeast(1),
                    (bitmap.height * scale).toInt().coerceAtLeast(1),
                    true
                )
            } catch (e: Exception) {
                bitmap
            }
        }
        artCacheKey = key
        artCache = bitmap
        return bitmap
    }

    private fun updateSessionMetadata() {
        val item = stateItem ?: return
        val builder = MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, item.title)
            .putString(MediaMetadata.METADATA_KEY_ARTIST, item.subtitle)
            .putString(
                MediaMetadata.METADATA_KEY_ALBUM,
                if (item.album.isNotBlank()) item.album else appName(item)
            )
            .putString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE, item.title)
            .putString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE, item.subtitle)
            .putLong(
                MediaMetadata.METADATA_KEY_DURATION,
                if (item.isRadio) -1L else playerDuration().toLong()
            )
        loadArt(item)?.let { art ->
            builder.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, art)
            builder.putBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON, art)
        }
        try {
            session.setMetadata(builder.build())
        } catch (e: Exception) {
        }
    }

    private fun updateSessionState() {
        val state = when {
            stateBuffering && wantPlay -> PlaybackState.STATE_BUFFERING
            statePlaying && player?.isPlaying == true -> PlaybackState.STATE_PLAYING
            stateItem != null -> PlaybackState.STATE_PAUSED
            else -> PlaybackState.STATE_STOPPED
        }
        val position = if (stateItem?.isRadio == true) {
            PlaybackState.PLAYBACK_POSITION_UNKNOWN
        } else {
            playerPosition().toLong()
        }
        val playbackState = PlaybackState.Builder()
            .setActions(
                PlaybackState.ACTION_PLAY or
                    PlaybackState.ACTION_PAUSE or
                    PlaybackState.ACTION_PLAY_PAUSE or
                    PlaybackState.ACTION_SKIP_TO_NEXT or
                    PlaybackState.ACTION_SKIP_TO_PREVIOUS or
                    PlaybackState.ACTION_STOP or
                    PlaybackState.ACTION_SEEK_TO
            )
            .setState(
                state,
                position,
                if (state == PlaybackState.STATE_PLAYING) effectiveSpeed() else 0f
            )
            .build()
        try {
            session.setPlaybackState(playbackState)
        } catch (e: Exception) {
        }
    }
}
