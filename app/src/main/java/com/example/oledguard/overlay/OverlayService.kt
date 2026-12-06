package com.example.oledguard.overlay

import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.IBinder
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import androidx.core.app.NotificationCompat
import com.example.oledguard.MainActivity
import com.example.oledguard.OledGuardApp
import com.example.oledguard.R
import com.example.oledguard.data.AppConfig
import com.example.oledguard.data.AppState
import com.example.oledguard.data.ConfigRepository
import com.example.oledguard.data.OverlayElement
import com.example.oledguard.data.UsageAccess
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.min
import kotlin.math.roundToInt

class OverlayService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var repo: ConfigRepository
    private lateinit var wm: WindowManager

    private var overlayView: OverlayView? = null
    private var overlayParams: WindowManager.LayoutParams? = null

    // WindowManager, через который реально добавлен оверлей: либо службы
    // доступности (TYPE_ACCESSIBILITY_OVERLAY), либо свой (резервный).
    private var overlayWm: WindowManager? = null

    // WindowManager службы, который уже отказал в TYPE_ACCESSIBILITY_OVERLAY.
    private var failedA11yWm: WindowManager? = null

    private var editorPanel: View? = null

    private var currentPkg: String? = null
    private var currentConfig: AppConfig? = null
    private var isEditMode = false
    private var hideJob: Job? = null
    private var usageJob: Job? = null
    private var usageInitialized = false

    // Что реально нарисовано сейчас — нужно для идемпотентности.
    private var shownPkg: String? = null
    private var shownCfg: AppConfig? = null

    private var countLabelRef: TextView? = null
    private var widthLabelRef: TextView? = null
    private var widthSeekRef: SeekBar? = null
    private var heightLabelRef: TextView? = null
    private var heightSeekRef: SeekBar? = null
    private var radiusLabelRef: TextView? = null
    private var radiusSeekRef: SeekBar? = null
    private var opacityLabelRef: TextView? = null
    private var opacitySeekRef: SeekBar? = null
    private var suppressSeek = false

    override fun onCreate() {
        super.onCreate()
        repo = (application as OledGuardApp).repository
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        createChannel()
        startForeground(NOTIFICATION_ID, buildNotification())
        scope.launch {
            combine(
                repo.state,
                ForegroundAppTracker.currentPackage,
                ForegroundAppTracker.imeVisible,
                // Подключение/отключение службы доступности меняет тип окна
                // оверлея, поэтому оно тоже должно пересобирать состояние.
                ForegroundAppTracker.connected
            ) { s, p, ime, _ -> Triple(s, p, ime) }
                .collect { (state, pkg, ime) -> apply(state, pkg, ime) }
        }
        scope.launch {
            repo.state.map { it.compatibilityMode }.distinctUntilChanged().collect { enabled ->
                ForegroundAppTracker.setUsageMode(enabled)
                if (enabled) startUsagePolling() else stopUsagePolling()
            }
        }
    }

    private fun apply(state: AppState, trackedPkg: String?, imeVisible: Boolean) {
        val pkg = trackedPkg
        val cfg = pkg?.let { state.apps[it] }
        val isAppActive = state.globalEnabled && cfg != null && cfg.enabled

        // Клавиатура открыта поверх защищённого приложения — прячем элементы,
        // чтобы не закрывать буквы и поле ввода. Состояние приложения и
        // редактора при этом не сбрасывается.
        if (isAppActive && pkg != null && state.hideOnKeyboard && imeVisible) {
            if (overlayView != null) Log.d(TAG, "hide for ime: pkg=$pkg")
            hideOverlayOnly()
            return
        }

        if (!isAppActive || pkg == null) {
            // Пока идёт редактирование, сброс трекера в null не должен
            // закрывать редактор: так выглядит запуск редактора из OledGuard
            // до того, как целевое приложение вышло на передний план.
            if (isEditMode && pkg == null && state.globalEnabled) return

            if (isEditMode) exitEditMode(save = false, recreate = false)

            // Показ оверлея — мгновенный, скрытие — с короткой задержкой:
            // случайная системная всплывашка не должна вызывать мигание.
            when {
                pkg == null -> hideNow("tracker=null")
                !state.globalEnabled -> hideNow("global disabled")
                else -> scheduleHide("unprotected package $pkg")
            }
            return
        }

        cancelScheduledHide()

        if (currentPkg != pkg && isEditMode) exitEditMode(save = false, recreate = false)

        currentPkg = pkg
        if (!isEditMode) currentConfig = cfg
        showOrUpdate(pkg, currentConfig ?: cfg!!)
    }

    private fun scheduleHide(reason: String) {
        if (overlayView == null) {
            currentPkg = null
            currentConfig = null
            return
        }
        if (hideJob?.isActive == true) return
        // В режиме совместимости данные и так приходят с задержкой опроса,
        // поэтому debounce короче.
        val debounce = if (ForegroundAppTracker.isUsageMode()) {
            USAGE_HIDE_DEBOUNCE_MS
        } else {
            HIDE_DEBOUNCE_MS
        }
        Log.d(TAG, "schedule hide ($reason), current=${currentPkg ?: "null"}, delay=${debounce}ms")
        hideJob = scope.launch {
            delay(debounce)
            hideNow("debounce elapsed ($reason)")
        }
    }

    private fun cancelScheduledHide() {
        if (hideJob?.isActive == true) Log.d(TAG, "cancel scheduled hide")
        hideJob?.cancel()
        hideJob = null
    }

    private fun hideNow(reason: String) {
        cancelScheduledHide()
        if (overlayView != null) Log.d(TAG, "hide overlay ($reason)")
        hideAll()
        currentPkg = null
        currentConfig = null
    }

    /** Резервный режим: активное приложение из UsageStatsManager каждые ~600 мс. */
    private fun startUsagePolling() {
        if (usageJob?.isActive == true) return
        Log.d(TAG, "start usage polling")
        usageInitialized = false
        usageJob = scope.launch {
            while (isActive) {
                val pkg = withContext(Dispatchers.IO) { queryForegroundPackage() }
                if (pkg != null && pkg != packageName && !isSystemPackage(pkg)) {
                    ForegroundAppTracker.updateFromUsage(pkg)
                }
                delay(USAGE_POLL_MS)
            }
        }
    }

    private fun stopUsagePolling() {
        if (usageJob?.isActive == true) Log.d(TAG, "stop usage polling")
        usageJob?.cancel()
        usageJob = null
    }

    private fun queryForegroundPackage(): String? {
        if (!UsageAccess.isGranted(this)) return null
        val usm = getSystemService(UsageStatsManager::class.java) ?: return null
        val now = System.currentTimeMillis()
        // Первый запрос — за сутки, чтобы подхватить уже открытое приложение.
        val lookback = if (usageInitialized) USAGE_LOOKBACK_MS else USAGE_INITIAL_LOOKBACK_MS
        val events = runCatching { usm.queryEvents(now - lookback, now) }.getOrNull() ?: return null
        usageInitialized = true
        val event = UsageEvents.Event()
        var lastPkg: String? = null
        var lastTs = 0L
        @Suppress("DEPRECATION")
        while (events.hasNextEvent()) {
            events.getNextEvent(event)
            if (event.eventType == UsageEvents.Event.MOVE_TO_FOREGROUND && event.timeStamp >= lastTs) {
                lastTs = event.timeStamp
                lastPkg = event.packageName
            }
        }
        return lastPkg
    }

    private fun showOrUpdate(pkg: String, cfg: AppConfig) {
        // Окно, добавленное через WindowManager службы доступности
        // (TYPE_ACCESSIBILITY_OVERLAY), не попадает под системное ограничение
        // непрозрачности 0.8f на Android 12+. Если тип окна изменился
        // (служба подключилась или отключилась) — пересоздаём его.
        val desiredType = overlayWindowType()
        if (overlayView != null && overlayParams?.type != desiredType) {
            Log.d(TAG, "overlay type ${overlayParams?.type} -> $desiredType, recreate")
            hideOverlayOnly()
        }

        val existing = overlayView
        // Идемпотентность: ничего не трогаем, если для этого пакета уже
        // нарисован ровно этот конфиг и мы не в редакторе.
        if (existing != null && !isEditMode && shownPkg == pkg && shownCfg == cfg) {
            return
        }
        if (existing == null) {
            if (!addOverlayView(pkg)) return
        } else if (shownPkg != pkg) {
            Log.d(TAG, "switch overlay: ${shownPkg ?: "null"} -> $pkg")
        }
        overlayView?.render(cfg)
        shownPkg = pkg
        shownCfg = cfg
    }

    /**
     * Тип окна зависит от режима.
     *
     * В редакторе нужны касания (панель, слайдеры, перетаскивание), а окна
     * TYPE_ACCESSIBILITY_OVERLAY интерактивный ввод не принимают — поэтому
     * редактор всегда идёт через обычное окно сервиса
     * TYPE_APPLICATION_OVERLAY без FLAG_NOT_TOUCHABLE.
     *
     * В обычном режиме используется TYPE_ACCESSIBILITY_OVERLAY: только его
     * не касается системное ограничение непрозрачности 0.8f на Android 12+.
     * Оно доступно лишь через WindowManager подключённой службы доступности;
     * если её нет — резервный TYPE_APPLICATION_OVERLAY.
     */
    private fun overlayWindowType(): Int {
        if (isEditMode) return WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        val a11yWm = ForegroundAppDetector.windowManagerOrNull()
        return if (a11yWm != null && a11yWm !== failedA11yWm) {
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
        } else {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        }
    }

    private fun addOverlayView(pkg: String): Boolean {
        val a11yWm = ForegroundAppDetector.windowManagerOrNull()
        if (!isEditMode && a11yWm != null && a11yWm !== failedA11yWm) {
            if (tryAddOverlay(a11yWm, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY)) {
                Log.d(TAG, "add overlay (accessibility): pkg=$pkg elements=${currentConfig?.elements?.size ?: 0}")
                return true
            }
            // Служба есть, но окно она не отдала — больше не пробуем этот
            // WindowManager, иначе каждый apply будет пересоздавать окно.
            failedA11yWm = a11yWm
            Log.w(TAG, "accessibility overlay rejected, falling back to application overlay")
        }
        if (tryAddOverlay(wm, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)) {
            Log.d(TAG, "add overlay (application): pkg=$pkg edit=$isEditMode")
            return true
        }
        Log.d(TAG, "add overlay failed for $pkg")
        return false
    }

    /**
     * Пересоздаёт окно оверлея под текущий режим: старое окно удаляется из
     * своего WindowManager, новое добавляется с нужным типом и флагами.
     */
    private fun recreateOverlayForMode() {
        val pkg = currentPkg
        val cfg = currentConfig
        // Старое окно в любом случае уходит из своего WindowManager.
        hideOverlayOnly()
        if (pkg == null || cfg == null) return
        showOrUpdate(pkg, cfg)
    }

    private fun tryAddOverlay(target: WindowManager, type: Int): Boolean {
        val params = buildOverlayParams(type)
        val v = OverlayView(this).apply {
            editMode = isEditMode
            onSelectElement = { syncPanelFromSelection() }
            onUpdateElement = { updated ->
                val c = currentConfig
                if (c != null) {
                    currentConfig = c.copy(
                        elements = c.elements.map { if (it.id == updated.id) updated else it }
                    )
                    syncPanelFromSelection()
                }
            }
        }
        return try {
            target.addView(v, params)
            overlayView = v
            overlayParams = params
            overlayWm = target
            true
        } catch (e: Exception) {
            Log.d(TAG, "addView(type=$type) failed: ${e.message}")
            runCatching { target.removeViewImmediate(v) }
            false
        }
    }

    private fun buildOverlayParams(type: Int): WindowManager.LayoutParams =
        WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            type,
            // Пока оверлей не в редакторе, окно обязано пропускать все
            // касания и свайпы в приложение под ним.
            // baseFlags() уже содержит FLAG_LAYOUT_IN_SCREEN и
            // FLAG_LAYOUT_NO_LIMITS — они действуют для обоих типов окна.
            baseFlags(touchable = isEditMode),
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            // Альфа окна всегда 1.0f: прозрачность задают только пиксели,
            // которые рисует OverlayView, а не само окно.
            alpha = 1.0f
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                // LayoutParams по умолчанию подгоняет окно под системные бары
                // (mFitInsetsTypes = systemBars, mFitInsetsSides = all). Для
                // TYPE_ACCESSIBILITY_OVERLAY эта подгонка сдвигает окно вниз
                // на высоту строки состояния, хотя FLAG_LAYOUT_IN_SCREEN стоит.
                // Отключаем её, чтобы окно начиналось от y = 0 — так же, как
                // окно редактора (TYPE_APPLICATION_OVERLAY).
                setFitInsetsTypes(0)
                setFitInsetsSides(0)
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

    private fun baseFlags(touchable: Boolean): Int {
        var f = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
        if (!touchable) f = f or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        return f
    }

    private fun enterEditMode() {
        val cfg = currentConfig ?: return
        if (isEditMode) return
        isEditMode = true
        // Окно редактора обязано быть TYPE_APPLICATION_OVERLAY и без
        // FLAG_NOT_TOUCHABLE — окна службы доступности касаний не принимают.
        // Старое окно удаляется из своего WindowManager и создаётся заново.
        recreateOverlayForMode()
        overlayView?.let { ov ->
            ov.editMode = true
            if (ov.selectedId == null && cfg.elements.isNotEmpty()) {
                ov.selectedId = cfg.elements.last().id
            }
        }
        showEditorPanel()
        syncPanelFromSelection()
    }

    private fun exitEditMode(save: Boolean = false, recreate: Boolean = true) {
        val pkg = currentPkg
        if (save) {
            val cfg = currentConfig
            if (pkg != null && cfg != null) {
                currentConfig = cfg
                val s = repo.load()
                repo.save(s.copy(globalEnabled = true, apps = s.apps + (pkg to cfg)))
                overlayView?.render(cfg)
            }
        } else if (pkg != null) {
            val saved = repo.load().apps[pkg]
            currentConfig = saved
            if (saved != null) overlayView?.render(saved)
        }
        isEditMode = false
        val ov = overlayView
        if (recreate) {
            // Возвращаемся к «глухому» окну службы доступности.
            recreateOverlayForMode()
        } else if (ov != null) {
            // Окно всё равно будет скрыто сразу после — просто снимаем
            // интерактивность, не тратя время на пересоздание.
            ov.editMode = false
            overlayParams?.let { p ->
                p.flags = baseFlags(touchable = false)
                runCatching { (overlayWm ?: wm).updateViewLayout(ov, p) }
            }
        }
        hideEditorPanel()
    }

    @SuppressLint("ClickableViewAccessibility", "SetTextI18n")
    private fun showEditorPanel() {
        if (editorPanel != null) return
        val d = resources.displayMetrics.density
        val pad = (14 * d).roundToInt()
        val screen = screenSize()
        val panelWidth = min(screen.x - (24 * d).roundToInt(), (520 * d).roundToInt())

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, (10 * d).roundToInt(), pad, pad)
            background = GradientDrawable().apply {
                setColor(Color.argb(246, 14, 17, 22))
                cornerRadius = 22 * d
                setStroke((1.5f * d).roundToInt(), Color.argb(120, 34, 211, 238))
            }
        }

        val params = WindowManager.LayoutParams(
            panelWidth,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.CENTER_HORIZONTAL or Gravity.BOTTOM
            y = (56 * d).roundToInt()
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((10 * d).roundToInt(), (6 * d).roundToInt(), (4 * d).roundToInt(), (8 * d).roundToInt())
            background = GradientDrawable().apply {
                setColor(Color.argb(36, 255, 255, 255))
                cornerRadius = 12 * d
            }
        }
        val titleTv = TextView(this).apply {
            text = "⋮⋮  " + getString(R.string.editor_panel_title)
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(ACCENT)
        }
        val countTv = TextView(this).apply {
            text = getString(R.string.elements_count, 0)
            textSize = 12f
            setTextColor(Color.LTGRAY)
            setPadding((8 * d).roundToInt(), 0, (8 * d).roundToInt(), 0)
        }
        countLabelRef = countTv

        val closeTv = TextView(this).apply {
            text = "✕"
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding((12 * d).roundToInt(), (2 * d).roundToInt(), (12 * d).roundToInt(), (2 * d).roundToInt())
            contentDescription = getString(R.string.close)
            setOnClickListener { exitEditMode(save = false) }
        }
        header.addView(titleTv, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(countTv)
        header.addView(closeTv)

        var downY = 0f
        var startY = 0
        header.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downY = ev.rawY
                    startY = params.y
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val maxH = (resources.displayMetrics.heightPixels * 0.65f).roundToInt()
                    params.y = (startY - (ev.rawY - downY)).roundToInt().coerceIn(0, maxH)
                    runCatching { wm.updateViewLayout(root, params) }
                    true
                }
                else -> false
            }
        }
        root.addView(header)

        fun makeCell(
            initialLabel: String,
            maxVal: Int,
            onProgress: (Int) -> Unit
        ): Triple<LinearLayout, TextView, SeekBar> {
            val cell = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, (8 * d).roundToInt(), 0, 0)
            }
            val tv = TextView(this).apply {
                text = initialLabel
                textSize = 12f
                setTextColor(Color.rgb(222, 228, 234))
            }
            val sb = SeekBar(this).apply {
                max = maxVal
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                        if (fromUser && !suppressSeek) onProgress(progress)
                    }
                    override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                    override fun onStopTrackingTouch(seekBar: SeekBar?) {}
                })
            }
            cell.addView(tv)
            cell.addView(sb)
            return Triple(cell, tv, sb)
        }

        val row1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val (wCell, wTv, wSb) = makeCell(getString(R.string.width_label, 14), 98) { p ->
            updateSelected { el ->
                val w = ((p + 2) / 100f).coerceAtMost(1f - el.xPercent)
                el.copy(widthPercent = w)
            }
        }
        val (hCell, hTv, hSb) = makeCell(getString(R.string.height_label, 6), 98) { p ->
            updateSelected { el ->
                val h = ((p + 2) / 100f).coerceAtMost(1f - el.yPercent)
                el.copy(heightPercent = h)
            }
        }
        widthLabelRef = wTv; widthSeekRef = wSb
        heightLabelRef = hTv; heightSeekRef = hSb
        row1.addView(wCell, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        row1.addView(hCell, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(row1)

        val row2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val (rCell, rTv, rSb) = makeCell(getString(R.string.radius_label, 12), 60) { p ->
            updateSelected { el -> el.copy(cornerRadiusDp = p.toFloat()) }
        }
        val (oCell, oTv, oSb) = makeCell(getString(R.string.dim_label, 100), 100) { p ->
            updateSelected { el -> el.copy(opacity = p / 100f) }
        }
        radiusLabelRef = rTv; radiusSeekRef = rSb
        opacityLabelRef = oTv; opacitySeekRef = oSb
        row2.addView(rCell, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        row2.addView(oCell, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(row2)

        fun makeBtn(label: String, bgColor: Int, textColor: Int = Color.WHITE): TextView =
            TextView(this).apply {
                text = label
                textSize = 13f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(textColor)
                gravity = Gravity.CENTER
                setPadding((10 * d).roundToInt(), (10 * d).roundToInt(), (10 * d).roundToInt(), (10 * d).roundToInt())
                background = GradientDrawable().apply {
                    setColor(bgColor)
                    cornerRadius = 13 * d
                }
            }

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, (10 * d).roundToInt(), 0, 0)
        }
        val addBtn = makeBtn(getString(R.string.add_element), Color.rgb(34, 39, 48)).apply {
            setOnClickListener {
                val cfg = currentConfig ?: return@setOnClickListener
                if (cfg.elements.size >= MAX_ELEMENTS) return@setOnClickListener
                val newEl = OverlayElement(
                    name = getString(R.string.element_default_name, cfg.elements.size + 1),
                    xPercent = 0.42f,
                    yPercent = 0.42f,
                    widthPercent = 0.14f,
                    heightPercent = 0.06f,
                    opacity = 1.0f
                )
                val updated = cfg.copy(elements = cfg.elements + newEl)
                currentConfig = updated
                overlayView?.selectedId = newEl.id
                overlayView?.render(updated)
                syncPanelFromSelection()
            }
        }
        val delBtn = makeBtn("🗑", Color.rgb(158, 46, 50)).apply {
            contentDescription = getString(R.string.delete_element)
            setOnClickListener {
                val cfg = currentConfig ?: return@setOnClickListener
                val selId = overlayView?.selectedId ?: return@setOnClickListener
                val updated = cfg.copy(elements = cfg.elements.filterNot { it.id == selId })
                currentConfig = updated
                overlayView?.selectedId = updated.elements.lastOrNull()?.id
                overlayView?.render(updated)
                syncPanelFromSelection()
            }
        }
        val saveBtn = makeBtn(getString(R.string.done), ACCENT, Color.BLACK).apply {
            setOnClickListener { exitEditMode(save = true) }
        }

        btnRow.addView(addBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        btnRow.addView(
            delBtn,
            LinearLayout.LayoutParams((48 * d).roundToInt(), LinearLayout.LayoutParams.WRAP_CONTENT)
                .apply { marginStart = (8 * d).roundToInt() }
        )
        btnRow.addView(
            saveBtn,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                .apply { marginStart = (8 * d).roundToInt() }
        )
        root.addView(btnRow)

        runCatching {
            wm.addView(root, params)
            editorPanel = root
        }
    }

    private fun updateSelected(transform: (OverlayElement) -> OverlayElement) {
        val cfg = currentConfig ?: return
        val selId = overlayView?.selectedId ?: return
        val updated = cfg.copy(elements = cfg.elements.map { if (it.id == selId) transform(it) else it })
        currentConfig = updated
        overlayView?.render(updated)
        syncPanelFromSelection()
    }

    @SuppressLint("SetTextI18n")
    private fun syncPanelFromSelection() {
        val cfg = currentConfig ?: return
        countLabelRef?.text = getString(R.string.elements_count, cfg.elements.size)
        val sel = cfg.elements.firstOrNull { it.id == overlayView?.selectedId }
        val enabled = sel != null
        listOf(widthSeekRef, heightSeekRef, radiusSeekRef, opacitySeekRef).forEach { it?.isEnabled = enabled }
        if (sel == null) return

        suppressSeek = true
        val wPct = (sel.widthPercent * 100).roundToInt()
        val hPct = (sel.heightPercent * 100).roundToInt()
        val rDp = sel.cornerRadiusDp.roundToInt()
        val oPct = (sel.opacity * 100).roundToInt()

        widthLabelRef?.text = getString(R.string.width_label, wPct)
        widthSeekRef?.progress = (wPct - 2).coerceIn(0, 98)

        heightLabelRef?.text = getString(R.string.height_label, hPct)
        heightSeekRef?.progress = (hPct - 2).coerceIn(0, 98)

        radiusLabelRef?.text = getString(R.string.radius_label, rDp)
        radiusSeekRef?.progress = rDp.coerceIn(0, 60)

        opacityLabelRef?.text = getString(R.string.dim_label, oPct)
        opacitySeekRef?.progress = oPct.coerceIn(0, 100)
        suppressSeek = false
    }

    private fun hideEditorPanel() {
        editorPanel?.let { runCatching { wm.removeView(it) } }
        editorPanel = null
    }

    private fun hideOverlayOnly() {
        overlayView?.let { ov -> runCatching { (overlayWm ?: wm).removeView(ov) } }
        overlayView = null
        overlayParams = null
        overlayWm = null
        shownPkg = null
        shownCfg = null
    }

    private fun hideAll() {
        hideEditorPanel()
        hideOverlayOnly()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // Поворот / фолд / смена размера окна: панель считалась под старые
        // размеры экрана — пересоздаём её под новые.
        if (isEditMode) {
            hideEditorPanel()
            showEditorPanel()
            syncPanelFromSelection()
        }
    }

    private fun screenSize(): Point {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val fromMetrics = runCatching {
                val bounds = wm.currentWindowMetrics.bounds
                Point(bounds.width(), bounds.height())
            }.getOrNull()
            if (fromMetrics != null && fromMetrics.x > 0 && fromMetrics.y > 0) return fromMetrics
        }
        val dm = resources.displayMetrics
        return Point(dm.widthPixels, dm.heightPixels)
    }

    override fun onDestroy() {
        hideAll()
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createChannel() {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notification_channel),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                setShowBadge(false)
                description = getString(R.string.notification_text)
            }
        )
    }

    private fun buildNotification(): android.app.Notification {
        val openApp = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.notification_title))
            .setContentText(getString(R.string.notification_text))
            .setSmallIcon(R.drawable.ic_notification)
            .setContentIntent(openApp)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        intent?.getStringExtra(EXTRA_EDIT_PKG)?.let { pkg ->
            val cfg = repo.load().apps[pkg]
            if (cfg != null) {
                currentPkg = pkg
                currentConfig = cfg
                showOrUpdate(pkg, cfg)
                if (!isEditMode) enterEditMode()
            }
        }
        return START_STICKY
    }

    companion object {
        const val EXTRA_EDIT_PKG = "edit_pkg"
        private const val CHANNEL_ID = "oledguard_overlay"
        private const val NOTIFICATION_ID = 7
        private const val MAX_ELEMENTS = 40
        private const val HIDE_DEBOUNCE_MS = 300L
        private const val USAGE_HIDE_DEBOUNCE_MS = 100L
        private const val USAGE_POLL_MS = 600L
        private const val USAGE_LOOKBACK_MS = 10_000L
        private const val USAGE_INITIAL_LOOKBACK_MS = 24L * 60L * 60L * 1000L
        private const val TAG = "EverOledTrace"
        private val ACCENT = Color.rgb(34, 211, 238)

        fun start(ctx: Context) {
            ctx.startForegroundService(Intent(ctx, OverlayService::class.java))
        }

        fun startAndEdit(ctx: Context, pkg: String) {
            val intent = Intent(ctx, OverlayService::class.java).putExtra(EXTRA_EDIT_PKG, pkg)
            ctx.startForegroundService(intent)
        }

        fun stop(ctx: Context) {
            ctx.stopService(Intent(ctx, OverlayService::class.java))
        }
    }
}
