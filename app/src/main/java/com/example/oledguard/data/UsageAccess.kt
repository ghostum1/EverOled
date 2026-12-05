package com.example.oledguard.data

import android.app.AppOpsManager
import android.content.Context
import android.os.Build
import android.os.Process

/**
 * Проверка разрешения PACKAGE_USAGE_STATS (Usage Access).
 * Оно выдаётся только вручную через Settings.ACTION_USAGE_ACCESS_SETTINGS,
 * поэтому обычный checkSelfPermission здесь не работает.
 */
object UsageAccess {
    fun isGranted(context: Context): Boolean {
        val appOps = context.getSystemService(AppOpsManager::class.java) ?: return false
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            appOps.unsafeCheckOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS,
                Process.myUid(),
                context.packageName
            )
        } else {
            @Suppress("DEPRECATION")
            appOps.checkOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS,
                Process.myUid(),
                context.packageName
            )
        }
        return mode == AppOpsManager.MODE_ALLOWED
    }
}
