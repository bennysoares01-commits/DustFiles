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
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.MediaPlayer
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.widget.Toast
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.random.Random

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
    val id: String = uri
)

/**
 * Motor de reprodução do DustMusic e da DustRadio.
 *
 * Serviço em primeiro plano com MediaPlayer do framework, notificação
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

        /** Posição atual em ms (0 se nada carregado). Telas fazem polling. */
        fun positionMs(): Int = serviceRef?.playerPosition() ?: 0

        /** Duração em ms; -1 para rádio ou quando ainda não se sabe. */
        fun durationMs(): Int = serviceRef?.playerDuration() ?: -1

        /**
         * Troca a fila inteira e começa a tocar a partir de [index].
         * Para rádio, a fila é a lista de estações (next/prev troca de estação).
         */
        fun playQueue(context: Context, items: List<PlayItem>, index: Int) {
            if (items.isEmpty()) return
            pendingItems = items
            pendingIndex = index.coerceIn(0, items.lastIndex)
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
                Toast.makeText(
                    context,
                    "Não consegui iniciar a reprodução.",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }

        /** Alterna tocar/pausar. Sem item carregado, não faz nada. */
        fun toggle(context: Context) {
            if (serviceRef == null || currentItem == null) return
            send(context, ACTION_TOGGLE)
        }

        /** Próxima da fila (com volta ao começo no fim). */
        fun next(context: Context) {
            if (serviceRef == null || currentItem == null) return
            send(context, ACTION_NEXT)
        }

        /** Anterior da fila; música com mais de 3s tocados recomeça. */
        fun prev(context: Context) {
            if (serviceRef == null || currentItem == null) return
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
            if (serviceRef == null || currentItem == null) return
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
                // Serviço já parado ou app em segundo plano: comando ignorado.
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

    private var player: MediaPlayer? = null
    private var prepared: Boolean = false
    private var wantPlay: Boolean = false
    private var completed: Boolean = false
    private var queue: List<PlayItem> = emptyList()
    private var index: Int = -1
    private var consecutiveErrors: Int = 0

    private lateinit var audioManager: AudioManager
    private lateinit var session: MediaSession
    private var focusRequest: AudioFocusRequest? = null
    private var hasFocus: Boolean = false
    private var resumeOnGain: Boolean = false

    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    private var artCacheKey: String? = null
    private var artCache: Bitmap? = null

    private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
        when (change) {
            AudioManager.AUDIOFOCUS_GAIN -> {
                hasFocus = true
                try {
                    player?.setVolume(1f, 1f)
                } catch (e: Exception) {
                }
                if (resumeOnGain) {
                    resumeOnGain = false
                    resumePlayback()
                }
            }
            AudioManager.AUDIOFOCUS_LOSS -> {
                hasFocus = false
                resumeOnGain = false
                pausePlayback()
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                hasFocus = false
                resumeOnGain = wantPlay
                pausePlayback()
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                try {
                    player?.setVolume(0.2f, 0.2f)
                } catch (e: Exception) {
                }
            }
        }
    }

    private val noisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) {
                resumeOnGain = false
                pausePlayback()
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        serviceRef = this
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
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
                } else if (stateItem != null) {
                    // Já estava tocando algo: só garante o primeiro plano.
                    updateNotification()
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
                notifyListeners()
            }
            ACTION_REPEAT -> {
                stateRepeat = (stateRepeat + 1) % 3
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
        try {
            unregisterReceiver(noisyReceiver)
        } catch (e: Exception) {
        }
        releasePlayer()
        abandonFocus()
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

    private fun playAt(newIndex: Int) {
        if (queue.isEmpty()) return
        index = newIndex.coerceIn(0, queue.lastIndex)
        val item = queue[index]
        stateItem = item
        wantPlay = true
        completed = false
        prepared = false
        statePlaying = true
        stateBuffering = true

        releasePlayer()
        val mp = MediaPlayer()
        player = mp
        mp.setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .build()
        )
        try {
            mp.setWakeMode(applicationContext, PowerManager.PARTIAL_WAKE_LOCK)
        } catch (e: Exception) {
            // Sem WAKE_LOCK no manifest o player ainda toca com a tela ligada.
        }
        mp.setOnPreparedListener { onPrepared() }
        mp.setOnCompletionListener { onCompletion() }
        mp.setOnErrorListener { _, _, _ -> onPlayerError(); true }
        mp.setOnInfoListener { _, what, _ ->
            when (what) {
                MediaPlayer.MEDIA_INFO_BUFFERING_START -> {
                    stateBuffering = true
                    refreshUi()
                }
                MediaPlayer.MEDIA_INFO_BUFFERING_END -> {
                    stateBuffering = false
                    refreshUi()
                }
            }
            false
        }

        requestFocus()
        try {
            val uri = item.uri
            when {
                uri.startsWith("http://") || uri.startsWith("https://") ->
                    mp.setDataSource(
                        this,
                        Uri.parse(uri),
                        mapOf("User-Agent" to "DustFiles/3.0 (Android)")
                    )
                uri.startsWith("/") -> mp.setDataSource(uri)
                else -> mp.setDataSource(this, Uri.parse(uri))
            }
            mp.prepareAsync()
        } catch (e: Exception) {
            onPlayerError()
            return
        }
        refreshUi()
    }

    private fun onPrepared() {
        prepared = true
        stateBuffering = false
        consecutiveErrors = 0
        if (wantPlay && hasFocus) {
            try {
                player?.start()
            } catch (e: Exception) {
            }
            statePlaying = true
            if (stateItem?.isRadio == true) acquireLocks()
        } else {
            statePlaying = wantPlay
        }
        refreshUi()
    }

    private fun onCompletion() {
        val item = stateItem ?: return
        if (item.isRadio) {
            // Stream caiu/terminou: fica pausado para o usuário tentar de novo.
            completed = true
            wantPlay = false
            statePlaying = false
            stateBuffering = false
            releaseLocks()
            Toast.makeText(
                this,
                "A transmissão da rádio foi interrompida.",
                Toast.LENGTH_LONG
            ).show()
            refreshUi()
            return
        }
        when {
            stateRepeat == 2 -> {
                try {
                    player?.seekTo(0)
                    player?.start()
                } catch (e: Exception) {
                }
                statePlaying = true
                refreshUi()
            }
            stateShuffle && queue.size > 1 -> playAt(randomOtherIndex())
            index < queue.lastIndex -> playAt(index + 1)
            stateRepeat == 1 && queue.isNotEmpty() -> playAt(0)
            else -> {
                // Fim da fila sem repetir: pausa mantendo o item e a notificação.
                completed = true
                wantPlay = false
                statePlaying = false
                stateBuffering = false
                releaseLocks()
                refreshUi()
            }
        }
    }

    private fun onPlayerError() {
        val item = stateItem
        stateBuffering = false
        if (item == null) {
            stopEverything()
            return
        }
        if (item.isRadio) {
            Toast.makeText(
                this,
                "Não consegui tocar esta rádio. Verifique sua conexão e tente outra estação.",
                Toast.LENGTH_LONG
            ).show()
            stopEverything()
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
            stopEverything()
        }
    }

    private fun toggleInternal() {
        if (stateItem == null) return
        if (wantPlay) pausePlayback() else resumePlayback()
    }

    private fun pausePlayback() {
        wantPlay = false
        statePlaying = false
        try {
            if (prepared && player?.isPlaying == true) player?.pause()
        } catch (e: Exception) {
        }
        releaseLocks()
        refreshUi()
    }

    private fun resumePlayback() {
        val item = stateItem ?: return
        if (player == null) {
            if (queue.isNotEmpty()) playAt(index.coerceAtLeast(0))
            return
        }
        if (completed && item.isRadio) {
            // Rádio que caiu: reconecta do zero.
            playAt(index)
            return
        }
        requestFocus()
        wantPlay = true
        if (prepared && hasFocus) {
            try {
                if (completed) player?.seekTo(0)
                player?.start()
            } catch (e: Exception) {
            }
            completed = false
            if (item.isRadio) acquireLocks()
        }
        statePlaying = true
        refreshUi()
    }

    private fun doNext() {
        if (queue.isEmpty() || stateItem == null) return
        val target = when {
            stateShuffle && queue.size > 1 -> randomOtherIndex()
            index < queue.lastIndex -> index + 1
            else -> 0
        }
        playAt(target)
    }

    private fun doPrev() {
        if (queue.isEmpty() || stateItem == null) return
        val item = stateItem
        if (item != null && !item.isRadio && prepared && playerPosition() > 3000) {
            seekInternal(0)
            if (!wantPlay) resumePlayback()
            return
        }
        playAt(if (index > 0) index - 1 else queue.lastIndex)
    }

    private fun seekInternal(ms: Int) {
        val item = stateItem ?: return
        if (item.isRadio || !prepared) return
        try {
            player?.seekTo(ms.coerceAtLeast(0))
            completed = false
        } catch (e: Exception) {
        }
        updateSessionState()
        notifyListeners()
    }

    private fun randomOtherIndex(): Int {
        if (queue.size <= 1) return index.coerceAtLeast(0)
        var next = index
        while (next == index) {
            next = Random.nextInt(queue.size)
        }
        return next
    }

    private fun stopEverything() {
        wantPlay = false
        resumeOnGain = false
        releasePlayer()
        abandonFocus()
        releaseLocks()
        queue = emptyList()
        index = -1
        stateItem = null
        statePlaying = false
        stateBuffering = false
        try {
            session.isActive = false
        } catch (e: Exception) {
        }
        try {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } catch (e: Exception) {
        }
        try {
            val manager = getSystemService(Context.NOTIFICATION_SERVICE)
                as NotificationManager
            manager.cancel(NOTIF_ID)
        } catch (e: Exception) {
        }
        notifyListeners()
        stopSelf()
    }

    private fun releasePlayer() {
        try {
            player?.reset()
        } catch (e: Exception) {
        }
        try {
            player?.release()
        } catch (e: Exception) {
        }
        player = null
        prepared = false
    }

    internal fun playerPosition(): Int {
        if (!prepared) return 0
        return try {
            player?.currentPosition ?: 0
        } catch (e: Exception) {
            0
        }
    }

    internal fun playerDuration(): Int {
        if (!prepared || stateItem?.isRadio == true) return -1
        return try {
            player?.duration ?: -1
        } catch (e: Exception) {
            -1
        }
    }

    // ---------- Foco de áudio e travas ----------

    private fun requestFocus() {
        val result = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            // Reusa o mesmo pedido: criar um novo a cada play empilha pedidos.
            val request = focusRequest ?: AudioFocusRequest
                .Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build()
                )
                .setOnAudioFocusChangeListener(focusListener)
                .build()
                .also { focusRequest = it }
            audioManager.requestAudioFocus(request)
        } else {
            @Suppress("DEPRECATION")
            audioManager.requestAudioFocus(
                focusListener,
                AudioManager.STREAM_MUSIC,
                AudioManager.AUDIOFOCUS_GAIN
            )
        }
        when (result) {
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED -> hasFocus = true
            AudioManager.AUDIOFOCUS_REQUEST_DELAYED -> {
                hasFocus = false
                resumeOnGain = true
            }
            else -> {
                hasFocus = false
                wantPlay = false
                statePlaying = false
                Toast.makeText(
                    this,
                    "Outro app está usando o áudio agora.",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    private fun abandonFocus() {
        hasFocus = false
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                focusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
                focusRequest = null
            } else {
                @Suppress("DEPRECATION")
                audioManager.abandonAudioFocus(focusListener)
            }
        } catch (e: Exception) {
        }
    }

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
            // Sem permissão de foreground no manifest a notificação pode
            // falhar; o áudio continua e o erro não derruba o app.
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
            else MusicActivity::class.java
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
     * Capa do item (content:// ou file://), com cache de um item só.
     * Sem capa utilizável, usa o ícone do app; se nem isso, sem large icon.
     */
    private fun loadArt(item: PlayItem?): Bitmap? {
        val key = item?.artUri ?: ""
        if (key == artCacheKey) return artCache
        var bitmap: Bitmap? = null
        val artUri = item?.artUri
        if (!artUri.isNullOrEmpty() &&
            (artUri.startsWith("content://") || artUri.startsWith("file://"))
        ) {
            bitmap = try {
                contentResolver.openInputStream(Uri.parse(artUri))?.use { input ->
                    BitmapFactory.decodeStream(input)
                }
            } catch (e: Exception) {
                null
            }
        }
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
            .putString(MediaMetadata.METADATA_KEY_ALBUM, appName(item))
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
            statePlaying && prepared -> PlaybackState.STATE_PLAYING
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
                if (state == PlaybackState.STATE_PLAYING) 1f else 0f
            )
            .build()
        try {
            session.setPlaybackState(playbackState)
        } catch (e: Exception) {
        }
    }
}
