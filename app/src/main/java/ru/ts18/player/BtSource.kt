package ru.ts18.player

import android.content.ComponentName
import android.content.Context
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.provider.Settings

/**
 * Источник «Bluetooth».
 *
 * Важно понимать: воспроизводить чужой Bluetooth-звук приложение не может —
 * телефон стримит по A2DP, а декодирует его системный BT-плеер магнитолы.
 * Зато через MediaSession можно:
 *  - читать название трека, исполнителя и обложку;
 *  - ставить паузу, переключать треки;
 *  - видеть позицию воспроизведения.
 *
 * То есть этот класс — «пульт» к системному плееру, а не свой проигрыватель.
 */
class BtSource(
    private val context: Context,
    private val onChange: () -> Unit
) {

    private val manager =
        context.getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager

    private val listenerComponent =
        ComponentName(context, BtNotificationListener::class.java)

    private var started = false

    /** Текущая выбранная внешняя сессия (то, чем управляем). */
    var controller: MediaController? = null
        private set

    private val controllerCallback = object : MediaController.Callback() {
        override fun onMetadataChanged(metadata: MediaMetadata?) = onChange()
        override fun onPlaybackStateChanged(state: PlaybackState?) = onChange()
    }

    private val sessionsCallback =
        MediaSessionManager.OnActiveSessionsChangedListener { refresh() }

    /** Выдан ли доступ к уведомлениям (без него система не покажет чужие сессии). */
    fun hasAccess(): Boolean {
        val enabled = Settings.Secure.getString(
            context.contentResolver,
            "enabled_notification_listeners"
        ) ?: return false

        return enabled.split(":").any { entry ->
            ComponentName.unflattenFromString(entry)?.packageName == context.packageName
        }
    }

    fun start() {
        if (!hasAccess()) return
        if (started) {
            refresh()
            return
        }
        started = true
        try {
            manager.addOnActiveSessionsChangedListener(sessionsCallback, listenerComponent)
        } catch (_: Exception) {
            // Некоторые прошивки запрещают подписку — тогда работаем по refresh().
        }
        refresh()
    }

    fun stop() {
        if (started) {
            try {
                manager.removeOnActiveSessionsChangedListener(sessionsCallback)
            } catch (_: Exception) {
            }
            started = false
        }
        controller?.unregisterCallback(controllerCallback)
        controller = null
    }

    /** Перечитывает активные сессии и выбирает ту, что сейчас играет. */
    fun refresh() {
        val sessions = try {
            manager.getActiveSessions(listenerComponent)
        } catch (_: Exception) {
            emptyList()
        }

        // Свою сессию не берём: нам нужен именно внешний источник.
        val external = sessions.filter { it.packageName != context.packageName }

        val next = external.firstOrNull {
            it.playbackState?.state == PlaybackState.STATE_PLAYING
        } ?: external.firstOrNull()

        if (next?.sessionToken != controller?.sessionToken) {
            controller?.unregisterCallback(controllerCallback)
            controller = next
            next?.registerCallback(controllerCallback)
            Logs.add(
                "bt",
                "active=${next?.packageName ?: "none"} " +
                    "sessions=${external.joinToString { it.packageName }}"
            )
        }

        onChange()
    }
}
