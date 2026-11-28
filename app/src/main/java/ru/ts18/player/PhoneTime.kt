package ru.ts18.player

/**
 * Время, присланное телефоном. Живёт отдельно от экранов:
 * страницу в браузере могли закрыть, а значение осталось.
 */
object PhoneTime {

    @Volatile
    var milliseconds: Long? = null
        private set

    @Volatile
    var timeZoneMinutes: Int = 0
        private set

    fun set(ms: Long, minutes: Int) {
        milliseconds = ms
        timeZoneMinutes = minutes
    }
}
