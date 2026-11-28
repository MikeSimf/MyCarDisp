package ru.ts18.player

import java.util.concurrent.LinkedBlockingQueue

/**
 * Мост между плеером (Activity) и HTTP-сервером (фон).
 *
 * Плеер живёт в Activity, сервер — в Application. Чтобы телефон мог
 * спросить «что играет» и прислать «пауза», нужен общий объект:
 * состояние кладём сюда, команды забираем отсюда.
 */
object Bridge {

    /** Открыт ли сейчас экран плеера — если нет, управлять нечем. */
    @Volatile
    var alive: Boolean = false

    @Volatile
    var mode: String = "local"

    @Volatile
    var title: String = ""

    @Volatile
    var artist: String = ""

    @Volatile
    var isPlaying: Boolean = false

    @Volatile
    var positionMs: Long = 0L

    @Volatile
    var durationMs: Long = 0L

    private val queue = LinkedBlockingQueue<String>()

    /** Команда от телефона: playpause, next, prev, local, bt. */
    fun command(action: String) {
        // Держим очередь короткой: старые нажатия уже не актуальны.
        if (queue.size > 8) queue.clear()
        queue.offer(action)
    }

    fun poll(): String? = queue.poll()
}
