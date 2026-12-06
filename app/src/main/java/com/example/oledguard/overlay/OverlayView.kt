package com.example.oledguard.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.RectF
import android.util.Log
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import com.example.oledguard.data.AppConfig
import com.example.oledguard.data.OverlayElement
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Оверлей рисуется не в обычное окно View, а в собственную поверхность
 * (SurfaceView, Z-order on top, PixelFormat.TRANSLUCENT).
 *
 * Причина: на Android 12+ (API 31+) окно TYPE_APPLICATION_OVERLAY с
 * FLAG_NOT_TOUCHABLE считается системой «затеняющим» и его вклад в
 * композицию ограничивается InputManager.maximumObscuringOpacityForTouch
 * (~0.8f). Обычный View поэтому при 100 % всё равно выглядит слегка
 * просвечивающим. Отдельный surface-слой композитится SurfaceFlinger'ом
 * попиксельно (per-pixel alpha): прозрачные пиксели пропускают фон,
 * а нарисованный #FF000000 остаётся полностью непрозрачным.
 */
@SuppressLint("ViewConstructor")
class OverlayView(context: Context) : SurfaceView(context), SurfaceHolder.Callback {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }
    private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.rgb(0, 229, 255)
    }
    private val rect = RectF()
    private var config: AppConfig? = null

    private var surfaceReady = false
    private var drawing = false

    var editMode: Boolean = false
        set(value) {
            field = value
            redraw()
        }

    var selectedId: String? = null
        set(value) {
            field = value
            redraw()
        }

    var onSelectElement: ((String?) -> Unit)? = null
    var onUpdateElement: ((OverlayElement) -> Unit)? = null

    private var dragMode = 0
    private var lastTouchX = 0f
    private var lastTouchY = 0f

    init {
        // Слой поверх окна: содержимое окна (пустое) больше не участвует
        // в отрисовке, всё рисуется в surface. TRANSLUCENT даёт буферу
        // альфа-канал, поэтому фон под оверлеем виден только там, где
        // пиксели действительно прозрачные.
        setZOrderMediaOverlay(false)
        setZOrderOnTop(true)
        holder.setFormat(PixelFormat.TRANSLUCENT)
        holder.addCallback(this)
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        surfaceReady = true
        redraw()
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        surfaceReady = true
        redraw()
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        surfaceReady = false
    }

    fun render(cfg: AppConfig) {
        config = cfg
        if (selectedId != null && cfg.elements.none { it.id == selectedId }) {
            selectedId = null
        }
        redraw()
    }

    /**
     * Перерисовка поверхности. Для SurfaceView invalidate() бесполезен:
     * содержимое окна не выводится, кадр нужно отдать в SurfaceHolder.
     */
    fun redraw() {
        if (!surfaceReady || drawing) return
        val h = holder
        if (!h.surface.isValid) return
        drawing = true
        var canvas: Canvas? = null
        try {
            canvas = h.lockCanvas() ?: return
            // Буфер переиспользуется между кадрами — чистим его полностью,
            // иначе на месте удалённых элементов останется «призрак».
            canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
            drawOverlay(canvas)
        } catch (t: Throwable) {
            Log.w(TAG, "redraw failed: ${t.message}")
        } finally {
            if (canvas != null) runCatching { h.unlockCanvasAndPost(canvas) }
            drawing = false
        }
    }

    private fun drawOverlay(canvas: Canvas) {
        val cfg = config ?: return
        val w = canvas.width.toFloat()
        val h = canvas.height.toFloat()
        if (w <= 0f || h <= 0f) return
        val density = resources.displayMetrics.density

        for (el in cfg.elements) {
            val left = el.xPercent * w
            val top = el.yPercent * h
            val right = left + el.widthPercent * w
            val bottom = top + el.heightPercent * h
            rect.set(left, top, right, bottom)
            val r = (el.cornerRadiusDp * density).coerceAtMost(min(rect.width(), rect.height()) / 2f)

            val alpha = elementAlpha(el, cfg)
            if (alpha > 0) {
                // 100 % — это ровно #FF000000 (Color.BLACK), без промежуточных
                // значений: alpha 255 не проходит через дополнительное
                // масштабирование ни на Paint, ни на Color.
                paint.color = if (alpha >= 255) Color.BLACK else Color.argb(alpha, 0, 0, 0)
                canvas.drawRoundRect(rect, r, r, paint)
            }

            if (editMode) {
                val isSelected = el.id == selectedId
                borderPaint.strokeWidth = (if (isSelected) 2.5f else 1f) * density
                borderPaint.color = if (isSelected) Color.rgb(0, 229, 255) else Color.argb(130, 255, 255, 255)
                canvas.drawRoundRect(rect, r, r, borderPaint)

                if (isSelected) {
                    canvas.drawCircle(right, bottom, 9f * density, handlePaint)
                }
            }
        }
    }

    /**
     * Итоговая непрозрачность элемента в 0..255. Единственное место, где
     * 100 % может стать меньше 100 % — это перемножение с
     * cfg.globalOpacity (общий ползунок прозрачности приложения).
     */
    private fun elementAlpha(el: OverlayElement, cfg: AppConfig): Int {
        val effective = if (editMode) el.opacity else (el.opacity * cfg.globalOpacity)
        return (effective.coerceIn(0f, 1f) * 255f).roundToInt().coerceIn(0, 255)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!editMode) return false
        val cfg = config ?: return false
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return false
        val density = resources.displayMetrics.density
        val x = event.x
        val y = event.y

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                dragMode = 0
                lastTouchX = x
                lastTouchY = y

                val sel = cfg.elements.firstOrNull { it.id == selectedId }
                if (sel != null) {
                    val rx = (sel.xPercent + sel.widthPercent) * w
                    val ry = (sel.yPercent + sel.heightPercent) * h
                    if (hypot(x - rx, y - ry) <= 30f * density) {
                        dragMode = 2
                        return true
                    }
                }

                val hit = cfg.elements.asReversed().firstOrNull { el ->
                    val l = el.xPercent * w
                    val t = el.yPercent * h
                    val r = l + el.widthPercent * w
                    val b = t + el.heightPercent * h
                    val pad = 10f * density
                    x in (l - pad)..(r + pad) && y in (t - pad)..(b + pad)
                }

                if (hit != null) {
                    selectedId = hit.id
                    onSelectElement?.invoke(hit.id)
                    dragMode = 1
                    return true
                } else {
                    selectedId = null
                    onSelectElement?.invoke(null)
                    return true
                }
            }

            MotionEvent.ACTION_MOVE -> {
                val sel = cfg.elements.firstOrNull { it.id == selectedId } ?: return true
                val dx = (x - lastTouchX) / w
                val dy = (y - lastTouchY) / h
                lastTouchX = x
                lastTouchY = y

                if (dragMode == 1) {
                    val updated = sel.copy(
                        xPercent = (sel.xPercent + dx).coerceIn(0f, 1f - sel.widthPercent),
                        yPercent = (sel.yPercent + dy).coerceIn(0f, 1f - sel.heightPercent)
                    )
                    config = cfg.copy(elements = cfg.elements.map { if (it.id == sel.id) updated else it })
                    redraw()
                    onUpdateElement?.invoke(updated)
                } else if (dragMode == 2) {
                    val updated = sel.copy(
                        widthPercent = (sel.widthPercent + dx).coerceIn(0.02f, 1f - sel.xPercent),
                        heightPercent = (sel.heightPercent + dy).coerceIn(0.02f, 1f - sel.yPercent)
                    )
                    config = cfg.copy(elements = cfg.elements.map { if (it.id == sel.id) updated else it })
                    redraw()
                    onUpdateElement?.invoke(updated)
                }
                return true
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                dragMode = 0
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private companion object {
        const val TAG = "OledGuardTrace"
    }
}
