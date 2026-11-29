package ru.ts18.player

import android.app.Application

/**
 * Точка входа приложения: поднимаем журнал, файловый сервер и обнаружение
 * в сети сразу при старте процесса, а не при открытии экрана «Файлы».
 * Так телефон может подключиться в любой момент.
 */
class App : Application() {

    override fun onCreate() {
        super.onCreate()

        Logs.init(this)
        Logs.add("app", "onCreate")

        AppServer.start(this)
    }
}
