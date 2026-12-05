package com.example.oledguard.ui

import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.example.oledguard.OledGuardApp
import com.example.oledguard.R
import com.example.oledguard.data.AppConfig
import com.example.oledguard.data.OverlayElement
import com.example.oledguard.overlay.ForegroundAppTracker
import com.example.oledguard.ui.theme.OledAccent
import com.example.oledguard.ui.theme.OledBg
import com.example.oledguard.ui.theme.OledDanger
import com.example.oledguard.ui.theme.OledGuardTheme
import com.example.oledguard.ui.theme.OledOutline
import com.example.oledguard.ui.theme.OledSurface
import com.example.oledguard.ui.theme.OledSurfaceHigh
import com.example.oledguard.ui.theme.OledTextDim
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

class EditorActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pkg = intent.getStringExtra(EXTRA_PKG) ?: run { finish(); return }
        val repo = (application as OledGuardApp).repository
        setContent {
            OledGuardTheme {
                val scope = rememberCoroutineScope()
                var cfg by remember { mutableStateOf<AppConfig?>(null) }
                LaunchedEffect(pkg) { cfg = repo.state.first().apps[pkg] }
                val app = cfg
                if (app != null) {
                    EditorScreen(app, { finish() }) { updated ->
                        cfg = updated
                        scope.launch {
                            val s = repo.state.first()
                            repo.save(s.copy(apps = s.apps + (pkg to updated)))
                        }
                    }
                } else {
                    Box(Modifier.fillMaxSize().background(OledBg), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = OledAccent)
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // Оверлей не должен висеть поверх собственного редактора.
        ForegroundAppTracker.update(null)
    }

    companion object {
        const val EXTRA_PKG = "pkg"
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditorScreen(app: AppConfig, onBack: () -> Unit, onChange: (AppConfig) -> Unit) {
    var selectedId by remember { mutableStateOf<String?>(null) }
    val selected = app.elements.firstOrNull { it.id == selectedId }
    val newElementName = stringResource(R.string.new_element)

    Scaffold(
        containerColor = OledBg,
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            stringResource(R.string.editor_title, app.label.ifBlank { app.packageName }),
                            style = MaterialTheme.typography.titleMedium
                        )
                        Text(
                            stringResource(R.string.elements_count, app.elements.size),
                            style = MaterialTheme.typography.labelSmall,
                            color = OledTextDim
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, null)
                    }
                },
                actions = {
                    IconButton(onClick = {
                        val el = OverlayElement(
                            name = newElementName,
                            xPercent = 0.44f,
                            yPercent = 0.45f,
                            widthPercent = 0.12f,
                            heightPercent = 0.06f
                        )
                        onChange(app.copy(elements = app.elements + el))
                        selectedId = el.id
                    }) {
                        Icon(Icons.Default.Add, null)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent)
            )
        },
        bottomBar = {
            selected?.let { el ->
                ElementProperties(
                    element = el,
                    onChange = { updated ->
                        onChange(app.copy(elements = app.elements.map { if (it.id == el.id) updated else it }))
                    },
                    onDelete = {
                        onChange(app.copy(elements = app.elements.filterNot { it.id == el.id }))
                        selectedId = null
                    }
                )
            }
        }
    ) { padding ->
        Column(
            Modifier
                .padding(padding)
                .fillMaxSize()
                .background(OledBg),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Text(
                stringResource(R.string.editor_hint),
                color = OledTextDim,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)
            )
            EditorCanvas(
                elements = app.elements,
                selectedId = selectedId,
                onSelect = { selectedId = it },
                onChange = { onChange(app.copy(elements = it)) }
            )
        }
    }
}

@Composable
fun EditorCanvas(
    elements: List<OverlayElement>,
    selectedId: String?,
    onSelect: (String?) -> Unit,
    onChange: (List<OverlayElement>) -> Unit
) {
    var canvasSize by remember { mutableStateOf(IntSize.Zero) }
    val density = LocalDensity.current
    val configuration = LocalConfiguration.current
    val currentElements by rememberUpdatedState(elements)
    val currentOnChange by rememberUpdatedState(onChange)
    val currentOnSelect by rememberUpdatedState(onSelect)

    // Соотношение сторон берём с текущего экрана, а не хардкодим 9:19.5 —
    // так превью корректно выглядит на планшетах, фолдах и в ландшафте.
    val screenRatio = remember(configuration.screenWidthDp, configuration.screenHeightDp) {
        val w = configuration.screenWidthDp.coerceAtLeast(1)
        val h = configuration.screenHeightDp.coerceAtLeast(1)
        w.toFloat() / h.toFloat()
    }

    BoxWithConstraints(Modifier.fillMaxWidth().fillMaxHeight(0.92f)) {
        val maxW = constraints.maxWidth.toFloat()
        val maxH = constraints.maxHeight.toFloat()
        val w = minOf(maxW, maxH * screenRatio)
        val h = w / screenRatio
        Box(
            Modifier
                .size(with(density) { w.toDp() }, with(density) { h.toDp() })
                .align(Alignment.Center)
                .clip(RoundedCornerShape(18.dp))
                .background(Color(0xFF171B22))
                .border(1.dp, OledOutline, RoundedCornerShape(18.dp))
                .onSizeChanged { canvasSize = it }
                .pointerInput(Unit) { detectTapGestures(onTap = { currentOnSelect(null) }) }
        ) {
            if (canvasSize == IntSize.Zero) return@Box
            val W = canvasSize.width.toFloat()
            val H = canvasSize.height.toFloat()
            val handleHalfPx = with(density) { 22.dp.toPx() }

            elements.forEach { el ->
                val xPx = el.xPercent * W
                val yPx = el.yPercent * H
                val wPx = el.widthPercent * W
                val hPx = el.heightPercent * H
                val isSelected = el.id == selectedId

                Box(
                    Modifier
                        .offset { IntOffset(xPx.roundToInt(), yPx.roundToInt()) }
                        .size(with(density) { wPx.toDp() }, with(density) { hPx.toDp() })
                        .clip(RoundedCornerShape(el.cornerRadiusDp.dp))
                        .background(Color.Black.copy(alpha = el.opacity))
                        .border(
                            if (isSelected) 2.dp else 1.dp,
                            if (isSelected) OledAccent else Color.White.copy(alpha = 0.4f),
                            RoundedCornerShape(el.cornerRadiusDp.dp)
                        )
                        .pointerInput(el.id) {
                            detectTapGestures(onTap = { currentOnSelect(el.id) })
                        }
                        .pointerInput(el.id) {
                            detectDragGestures(onDragStart = { currentOnSelect(el.id) }) { change, drag ->
                                change.consume()
                                currentOnChange(currentElements.map { item ->
                                    if (item.id == el.id) {
                                        item.copy(
                                            xPercent = (item.xPercent + drag.x / W).coerceIn(0f, 1f - item.widthPercent),
                                            yPercent = (item.yPercent + drag.y / H).coerceIn(0f, 1f - item.heightPercent)
                                        )
                                    } else item
                                })
                            }
                        }
                )

                if (isSelected) {
                    Box(
                        Modifier
                            .offset {
                                IntOffset(
                                    (xPx + wPx - handleHalfPx).roundToInt(),
                                    (yPx + hPx - handleHalfPx).roundToInt()
                                )
                            }
                            .size(44.dp)
                            .pointerInput(el.id) {
                                detectDragGestures { change, drag ->
                                    change.consume()
                                    currentOnChange(currentElements.map { item ->
                                        if (item.id == el.id) {
                                            item.copy(
                                                widthPercent = (item.widthPercent + drag.x / W).coerceIn(0.02f, 1f - item.xPercent),
                                                heightPercent = (item.heightPercent + drag.y / H).coerceIn(0.02f, 1f - item.yPercent)
                                            )
                                        } else item
                                    })
                                }
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Box(
                            Modifier
                                .size(18.dp)
                                .clip(CircleShape)
                                .background(OledAccent)
                                .border(2.dp, Color.Black, CircleShape)
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun ElementProperties(element: OverlayElement, onChange: (OverlayElement) -> Unit, onDelete: () -> Unit) {
    Surface(
        color = OledSurface,
        shape = RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp),
        shadowElevation = 12.dp
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .heightIn(max = 280.dp)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        element.name,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        stringResource(R.string.element_selected),
                        style = MaterialTheme.typography.labelSmall,
                        color = OledTextDim
                    )
                }
                IconButton(
                    onClick = onDelete,
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(OledDanger.copy(alpha = 0.12f))
                ) {
                    Icon(Icons.Default.Delete, null, tint = OledDanger)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(Modifier.weight(1f)) {
                    LabeledSlider(
                        stringResource(R.string.width),
                        element.widthPercent,
                        0.02f..1f
                    ) { w ->
                        onChange(element.copy(widthPercent = w.coerceAtMost(1f - element.xPercent)))
                    }
                }
                Box(Modifier.weight(1f)) {
                    LabeledSlider(
                        stringResource(R.string.height),
                        element.heightPercent,
                        0.02f..1f
                    ) { h ->
                        onChange(element.copy(heightPercent = h.coerceAtMost(1f - element.yPercent)))
                    }
                }
            }
            LabeledSlider(stringResource(R.string.opacity), element.opacity) {
                onChange(element.copy(opacity = it))
            }
            LabeledSlider(stringResource(R.string.corner_radius), element.cornerRadiusDp, 0f..60f) {
                onChange(element.copy(cornerRadiusDp = it))
            }
        }
    }
}

@Composable
fun LabeledSlider(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float> = 0f..1f,
    onValue: (Float) -> Unit
) {
    val shown = if (range.endInclusive > 1f) {
        "${value.roundToInt()} dp"
    } else {
        "${(value * 100).roundToInt()}%"
    }
    Column {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(label, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
            Text(
                shown,
                style = MaterialTheme.typography.labelSmall,
                color = OledAccent,
                fontWeight = FontWeight.SemiBold
            )
        }
        Slider(
            value = value,
            onValueChange = onValue,
            valueRange = range,
            modifier = Modifier.height(34.dp),
            colors = SliderDefaults.colors(
                thumbColor = OledAccent,
                activeTrackColor = OledAccent,
                inactiveTrackColor = OledSurfaceHigh
            )
        )
    }
}
