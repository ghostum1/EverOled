package com.example.oledguard

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Settings
import com.example.oledguard.overlay.ForegroundAppDetector
import com.example.oledguard.overlay.OverlayService

/**
 * Возвращает оверлей после перезагрузки устройства или обновления приложения.
 * OEM-прошивки часто убивают foreground-сервисы, поэтому без этого приёмника
 * защита молча переставала работать до ручного запуска приложения.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        when (intent?.action) {
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            "android.intent.action.QUICKBOOT_POWERON" -> Unit
            else -> return
        }

        val app = context.applicationContext as? OledGuardApp ?: return
        if (!app.repository.state.value.globalEnabled) return
        if (!Settings.canDrawOverlays(context)) return
        if (!ForegroundAppDetector.isEnabled(context)) return

        runCatching { OverlayService.start(context) }
    }
}
