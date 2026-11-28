package ru.ts18.player

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Автозапуск при включении магнитолы.
 *
 * Android 10+ может запретить старт активности из receiver — тогда остаётся
 * добавить приложение в список автозапуска самой прошивки TS18.
 */
class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return

        val launch = Intent(context, DashboardActivity::class.java)
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        try {
            context.startActivity(launch)
        } catch (_: Exception) {
            // Система запретила фоновый старт — ничего не делаем.
        }
    }
}
