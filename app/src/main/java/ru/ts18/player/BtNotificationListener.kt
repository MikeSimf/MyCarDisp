package ru.ts18.player

import android.service.notification.NotificationListenerService

/**
 * Пустая служба-«уши».
 *
 * Сама по себе она ничего не делает. Она нужна только для того, чтобы система
 * разрешила приложению видеть MediaSession других приложений — в том числе
 * Bluetooth-плеера магнитолы, через который играет музыка с телефона.
 *
 * Пользователь один раз включает доступ в настройках:
 * «Приложения → Специальный доступ → Доступ к уведомлениям → TS18 Player».
 */
class BtNotificationListener : NotificationListenerService()
