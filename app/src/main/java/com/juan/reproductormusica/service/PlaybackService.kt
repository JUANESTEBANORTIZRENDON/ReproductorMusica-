package com.juan.reproductormusica.service

import android.app.PendingIntent
import android.os.Bundle
import android.util.Log
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.juan.reproductormusica.data.Song

/**
 * Servicio centralizado de reproducción que maneja toda la lógica de audio
 * usando ExoPlayer y MediaSession para sincronización completa entre UI y controles del sistema.
 */
class PlaybackService : MediaSessionService() {

    private var mediaSession: MediaSession? = null
    private lateinit var player: ExoPlayer

    // Lista de canciones actual
    private var currentPlaylist: List<Song> = emptyList()
    private var currentSongIndex: Int = 0

    companion object {
        private const val TAG = "PlaybackService"
        // Comandos personalizados para acciones específicas
        private const val CUSTOM_COMMAND_TOGGLE_SHUFFLE = "TOGGLE_SHUFFLE"
        private const val CUSTOM_COMMAND_TOGGLE_REPEAT = "TOGGLE_REPEAT"
    }

    override fun onCreate() {
        super.onCreate()
        initializeSessionAndPlayer()
    }

    /**
     * Inicializa ExoPlayer y MediaSession con configuración optimizada para música
     */
    private fun initializeSessionAndPlayer() {
        // Configurar ExoPlayer con atributos de audio para música
        player = ExoPlayer.Builder(this)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .setUsage(C.USAGE_MEDIA)
                    .build(),
                true // maneja el foco de audio automáticamente
            )
            .setHandleAudioBecomingNoisy(true) // pausa cuando se desconectan auriculares
            .build()

        // Agregar listener para actualizar el índice actual y manejar errores
        player.addListener(object : Player.Listener {

            override fun onPlaybackStateChanged(playbackState: Int) {
                // Si termina la playlist, no hay repeat y el shuffle está activo,
                // saltar a una canción aleatoria distinta de la actual
                if (
                    playbackState == Player.STATE_ENDED &&
                    player.repeatMode == Player.REPEAT_MODE_OFF &&
                    player.shuffleModeEnabled &&
                    currentPlaylist.isNotEmpty()
                ) {
                    val currentIdx = player.currentMediaItemIndex
                    val pool = currentPlaylist.indices.filter { it != currentIdx }
                    val nextIdx = if (pool.isNotEmpty()) pool.random() else currentIdx
                    player.seekToDefaultPosition(nextIdx)
                    player.play()
                }
            }

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                currentSongIndex = player.currentMediaItemIndex
            }

            override fun onPlayerError(error: PlaybackException) {
                Log.e(TAG, "Error en la reproducción: ${error.message}", error)
                // Aquí se podría implementar una lógica de reintento si es un error de red
                if (error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED) {
                    // Opcional: Reintentar después de un delay o esperar a conexión
                }
            }
        })

        // Configurar MediaSession con intent para abrir la app
        val sessionActivityPendingIntent = packageManager
            ?.getLaunchIntentForPackage(packageName)
            ?.let { sessionIntent ->
                PendingIntent.getActivity(this, 0, sessionIntent, PendingIntent.FLAG_IMMUTABLE)
            }

        mediaSession = sessionActivityPendingIntent?.let {
            MediaSession.Builder(this, player)
                .setCallback(MediaSessionCallback())
                .setSessionActivity(it)
                .build()
        }
    }

    /**
     * Callback que maneja las acciones de la MediaSession
     */
    private inner class MediaSessionCallback : MediaSession.Callback {

        override fun onConnect(
            session: MediaSession,
            controller: MediaSession.ControllerInfo
        ): MediaSession.ConnectionResult {
            val connectionResult = super.onConnect(session, controller)
            val availableSessionCommands = connectionResult.availableSessionCommands.buildUpon()

            // Agregar comandos personalizados
            availableSessionCommands.add(SessionCommand(CUSTOM_COMMAND_TOGGLE_SHUFFLE, Bundle.EMPTY))
            availableSessionCommands.add(SessionCommand(CUSTOM_COMMAND_TOGGLE_REPEAT, Bundle.EMPTY))

            return MediaSession.ConnectionResult.accept(
                availableSessionCommands.build(),
                connectionResult.availablePlayerCommands
            )
        }

        override fun onCustomCommand(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            customCommand: SessionCommand,
            args: Bundle
        ): ListenableFuture<SessionResult> {
            when (customCommand.customAction) {
                CUSTOM_COMMAND_TOGGLE_SHUFFLE -> {
                    player.shuffleModeEnabled = !player.shuffleModeEnabled
                    return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                }
                CUSTOM_COMMAND_TOGGLE_REPEAT -> {
                    // Solo alternar entre OFF y ONE (repetir canción actual)
                    player.repeatMode = when (player.repeatMode) {
                        Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ONE
                        else -> Player.REPEAT_MODE_OFF
                    }
                    return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                }
            }
            return super.onCustomCommand(session, controller, customCommand, args)
        }

        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>
        ): ListenableFuture<MutableList<MediaItem>> {
            // Procesar los MediaItems para asegurar que tengan metadatos completos
            val updatedMediaItems = mediaItems.map { mediaItem ->
                mediaItem.buildUpon()
                    .setMediaMetadata(
                        mediaItem.mediaMetadata.buildUpon()
                            .setIsPlayable(true)
                            .build()
                    )
                    .build()
            }.toMutableList()

            return Futures.immediateFuture(updatedMediaItems)
        }
    }

    /**
     * Configura la playlist desde una lista de canciones
     */
    fun setPlaylist(songs: List<Song>, startIndex: Int = 0) {
        currentPlaylist = songs
        currentSongIndex = startIndex

        val mediaItems = songs.map { song ->
            MediaItem.Builder()
                .setUri(song.data)
                .setMediaId(song.id.toString())
                .setMediaMetadata(
                    MediaMetadata.Builder()
                        .setTitle(song.title)
                        .setArtist(song.artist)
                        .setIsPlayable(true)
                        .build()
                )
                .build()
        }

        player.setMediaItems(mediaItems, startIndex, 0)
        player.prepare()
    }

    /**
     * Reproduce una canción específica de la playlist
     */
    fun playSong(songIndex: Int) {
        if (songIndex in currentPlaylist.indices) {
            currentSongIndex = songIndex
            player.seekToDefaultPosition(songIndex)
            player.play()
        }
    }

    /**
     * Obtiene la canción actualmente en reproducción
     */
    fun getCurrentSong(): Song? {
        return if (currentSongIndex in currentPlaylist.indices) {
            currentPlaylist[currentSongIndex]
        } else null
    }

    // Implementación requerida de MediaSessionService
    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? {
        return mediaSession
    }

    override fun onDestroy() {
        // Liberar recursos correctamente
        mediaSession?.run {
            player.release()
            release()
            mediaSession = null
        }
        super.onDestroy()
    }
}
