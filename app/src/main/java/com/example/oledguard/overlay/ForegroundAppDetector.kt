package com.example.oledguard.overlay

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityWindowInfo
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.lang.ref.WeakReference

/** Системные пакеты, чьи окна не считаются «активным приложением». */
internal val SYSTEM_PACKAGES = setOf(
    "android",
    "com.android.systemui",
    "com.google.android.permissioncontroller",
    "com.android.permissioncontroller",
    "com.google.android.packageinstaller",
    "com.android.packageinstaller",
    "com.android.intentresolver"
)

internal fun isSystemPackage(pkg: String): Boolean =
    pkg in SYSTEM_PACKAGES ||
        pkg.contains("permissioncontroller", ignoreCase = true) ||
        pkg.contains("packageinstaller", ignoreCase = true)

/**
 * Единая точка правды о том, какое приложение сейчас на экране и видна ли
 * экранная клавиатура. Обновляется [ForegroundAppDetector] (быстрый путь)
 * либо периодическим опросом UsageStatsManager в режиме совместимости.
 */
object ForegroundAppTracker {
    private const val TAG = "EverOledTrace"

    private val _currentPackage = MutableStateFlow<String?>(null)
    val currentPackage: StateFlow<String?> = _currentPackage.asStateFlow()

    private val _connected = MutableStateFlow(false)
    val connected: StateFlow<Boolean> = _connected.asStateFlow()

    private val _imeVisible = MutableStateFlow(false)
    val imeVisible: StateFlow<Boolean> = _imeVisible.asStateFlow()

    @Volatile
    private var usageMode = false

    fun update(pkg: String?) {
        val previous = _currentPackage.value
        if (previous != pkg) {
            Log.d(TAG, "tracker: ${previous ?: "null"} -> ${pkg ?: "null"}")
            _currentPackage.value = pkg
        }
    }

    /** Обновление от AccessibilityService; в режиме совместимости игнорируется. */
    fun updateFromAccessibility(pkg: String?) {
        if (usageMode) return
        update(pkg)
    }

    /** Обновление от периодического опроса UsageStatsManager. */
    fun updateFromUsage(pkg: String?) {
        update(pkg)
    }

    fun setConnected(value: Boolean) {
        if (_connected.value != value) {
            Log.d(TAG, "accessibility connected=$value")
            _connected.value = value
        }
        if (!value) update(null)
    }

    fun setImeVisible(value: Boolean) {
        if (_imeVisible.value != value) {
            Log.d(TAG, "ime visible=$value")
            _imeVisible.value = value
        }
    }

    fun setUsageMode(enabled: Boolean) {
        if (usageMode != enabled) {
            Log.d(TAG, "usage mode=$enabled")
            usageMode = enabled
        }
    }

    fun isUsageMode(): Boolean = usageMode
}

/**
 * Отслеживает активное приложение по событиям смены окон и видимость
 * экранной клавиатуры по окнам TYPE_INPUT_METHOD.
 *
 * События собственного пакета (наши окна TYPE_APPLICATION_OVERLAY)
 * игнорируются, а не превращаются в null — иначе показ/скрытие оверлея
 * само по себе меняет «активное приложение» и получается цикл мигания.
 */
class ForegroundAppDetector : AccessibilityService() {

    private val handler = Handler(Looper.getMainLooper())
    private val resyncRunnable = Runnable { syncFromWindows() }

    private var imePackages: Set<String> = emptySet()
    private var imeCacheAt = 0L
    private var lastIgnoredKey: String? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        instanceRef = WeakReference(this)
        ForegroundAppTracker.setConnected(true)
        refreshImePackages(force = true)
        refreshImeVisibility()
        scheduleResync()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val type = event?.eventType ?: return
        if (type != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
            type != AccessibilityEvent.TYPE_WINDOWS_CHANGED
        ) return

        refreshImeVisibility()

        val pkg = when (type) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ->
                event.packageName?.toString()?.takeIf { it.isNotBlank() } ?: rootPackage()
            else ->
                rootPackage() ?: topWindowPackage()
        }
        if (pkg != null) {
            val source = if (type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) "state" else "windows"
            applyPackage(pkg, source)
        }

        // Стек окон обновляется не мгновенно (анимация перехода на рабочий
        // стол) — через короткую паузу перепроверяем верхнее окно.
        scheduleResync()
    }

    private fun scheduleResync() {
        handler.removeCallbacks(resyncRunnable)
        handler.postDelayed(resyncRunnable, RESYNC_DELAY_MS)
    }

    private fun syncFromWindows() {
        refreshImeVisibility()
        val pkg = rootPackage() ?: topWindowPackage() ?: return
        applyPackage(pkg, "resync")
    }

    private fun applyPackage(pkg: String, source: String) {
        when {
            // Свои окна (оверлей) не должны влиять на трекер вообще: ни показом,
            // ни скрытием. Когда открыт сам OledGuard, MainActivity явно сбросит
            // трекер в null.
            pkg == packageName -> ignore(pkg, "own package", source)
            isSystemPackage(pkg) -> ignore(pkg, "system overlay", source)
            isIme(pkg) -> {
                // На случай, если windows не отдаёт IME-окно, но событие от
                // клавиатуры пришло — считаем клавиатуру открытой.
                ForegroundAppTracker.setImeVisible(true)
                ignore(pkg, "ime", source)
            }
            else -> ForegroundAppTracker.updateFromAccessibility(pkg)
        }
    }

    private fun refreshImeVisibility() {
        val list = runCatching { windows }.getOrNull() ?: return
        // Пустой список бывает в момент перехода — не трогаем прошлое значение.
        if (list.isEmpty()) return
        val bounds = Rect()
        val visible = list.any { window ->
            if (window.type != AccessibilityWindowInfo.TYPE_INPUT_METHOD) return@any false
            // isVisible() скрыт в публичном SDK, поэтому считаем клавиатуру
            // открытой, если у её окна ненулевая высота на экране.
            runCatching {
                window.getBoundsInScreen(bounds)
                bounds.height() > 0
            }.getOrDefault(true)
        }
        ForegroundAppTracker.setImeVisible(visible)
    }

    private fun ignore(pkg: String, reason: String, source: String) {
        val key = "$pkg|$reason"
        if (lastIgnoredKey != key) {
            lastIgnoredKey = key
            Log.d(TAG, "ignored $pkg ($reason, source=$source)")
        }
    }

    private fun rootPackage(): String? {
        val root = runCatching { rootInActiveWindow }.getOrNull() ?: return null
        // Активным считаем только настоящее окно приложения: системные окна
        // (шторка, громкость) не должны менять текущий пакет.
        val windowType = runCatching { root.window?.type }.getOrNull()
        if (windowType != null && windowType != AccessibilityWindowInfo.TYPE_APPLICATION) return null
        return root.packageName?.toString()?.takeIf { it.isNotBlank() }
    }

    private fun topWindowPackage(): String? {
        val list = runCatching { windows }.getOrNull() ?: return null
        val top = list
            .filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
            .maxByOrNull { it.layer }
            ?: return null
        return runCatching { top.root?.packageName?.toString() }
            .getOrNull()
            ?.takeIf { it.isNotBlank() }
    }

    override fun onUnbind(intent: Intent?): Boolean {
        handler.removeCallbacks(resyncRunnable)
        clearInstance()
        ForegroundAppTracker.setConnected(false)
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        handler.removeCallbacks(resyncRunnable)
        clearInstance()
        ForegroundAppTracker.setConnected(false)
        super.onDestroy()
    }

    private fun clearInstance() {
        if (instanceRef?.get() === this) instanceRef = null
    }

    override fun onInterrupt() {
        // Служба остаётся подключённой, но данные могли устареть.
        Log.d(TAG, "service interrupted")
        ForegroundAppTracker.update(null)
        ForegroundAppTracker.setImeVisible(false)
    }

    private fun isIme(pkg: String): Boolean {
        refreshImePackages(force = false)
        return pkg in imePackages
    }

    private fun refreshImePackages(force: Boolean) {
        val now = SystemClock.elapsedRealtime()
        if (!force && now - imeCacheAt < IME_CACHE_TTL_MS) return
        imeCacheAt = now
        imePackages = runCatching {
            val imm = getSystemService(InputMethodManager::class.java) ?: return@runCatching emptySet()
            (imm.inputMethodList + imm.enabledInputMethodList)
                .map { it.packageName }
                .toSet()
        }.getOrDefault(emptySet())
    }

    companion object {
        private const val TAG = "EverOledTrace"
        private const val IME_CACHE_TTL_MS = 10_000L
        private const val RESYNC_DELAY_MS = 120L

        /**
         * Ссылка на подключённую службу. Окна TYPE_ACCESSIBILITY_OVERLAY можно
         * добавлять только через WindowManager самой службы — это единственный
         * тип окна, на который не действует системное ограничение
         * непрозрачности 0.8f (InputManager.maximumObscuringOpacityForTouch)
         * на Android 12+.
         */
        @Volatile
        private var instanceRef: WeakReference<ForegroundAppDetector>? = null

        /** WindowManager активной службы доступности либо null, если её нет. */
        fun windowManagerOrNull(): WindowManager? {
            val service = instanceRef?.get() ?: return null
            return runCatching {
                service.getSystemService(WINDOW_SERVICE) as? WindowManager
            }.getOrNull()
        }

        /**
         * Проверяет, что служба действительно включена пользователем:
         * и мастер-переключатель доступности, и сам компонент в списке.
         */
        fun isEnabled(context: Context): Boolean {
            val resolver = context.contentResolver
            val masterEnabled = Settings.Secure.getInt(
                resolver,
                Settings.Secure.ACCESSIBILITY_ENABLED,
                0
            ) == 1
            if (!masterEnabled) return false

            val enabled = Settings.Secure.getString(
                resolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ) ?: return false

            val expected = "${context.packageName}/${ForegroundAppDetector::class.java.name}"
            return enabled.split(':').any { it.equals(expected, ignoreCase = true) }
        }
    }
}
