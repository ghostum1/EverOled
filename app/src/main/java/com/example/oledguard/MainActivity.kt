package com.example.oledguard

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.appcompat.content.res.AppCompatResources
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.toBitmap
import androidx.core.os.LocaleListCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.oledguard.data.AppConfig
import com.example.oledguard.data.AppState
import com.example.oledguard.data.ConfigRepository
import com.example.oledguard.data.UsageAccess
import com.example.oledguard.overlay.ForegroundAppDetector
import com.example.oledguard.overlay.ForegroundAppTracker
import com.example.oledguard.overlay.OverlayService
import com.example.oledguard.ui.EditorActivity
import com.example.oledguard.ui.theme.OledAccent
import com.example.oledguard.ui.theme.OledBg
import com.example.oledguard.ui.theme.OledDanger
import com.example.oledguard.ui.theme.OledGuardTheme
import com.example.oledguard.ui.theme.OledOutline
import com.example.oledguard.ui.theme.OledSurface
import com.example.oledguard.ui.theme.OledSurfaceHigh
import com.example.oledguard.ui.theme.OledTextDim
import com.example.oledguard.ui.theme.OledTextPrimary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

const val GITHUB_URL = "https://github.com/ghostum1/EverOled"
private const val ICON_BITMAP_PX = 144

class MainActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val repo = (application as OledGuardApp).repository
        setContent {
            OledGuardTheme {
                OledGuardRoot(repo)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // Оверлей не должен висеть поверх собственного интерфейса приложения.
        ForegroundAppTracker.update(null)
    }
}

@Composable
private fun OledGuardRoot(repo: ConfigRepository) {
    val context = LocalContext.current
    val state by repo.state.collectAsStateWithLifecycle()
    val connected by ForegroundAppTracker.connected.collectAsStateWithLifecycle()

    var overlayGranted by remember { mutableStateOf(Settings.canDrawOverlays(context)) }
    var a11yGranted by remember { mutableStateOf(ForegroundAppDetector.isEnabled(context)) }
    // Пользователь включил режим совместимости, но доступа к статистике ещё
    // не было: после возврата из настроек включаем его автоматически.
    var pendingCompatibility by remember { mutableStateOf(false) }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        overlayGranted = Settings.canDrawOverlays(context)
        a11yGranted = ForegroundAppDetector.isEnabled(context)
        if (pendingCompatibility) {
            pendingCompatibility = false
            if (UsageAccess.isGranted(context)) {
                repo.save(repo.load().copy(compatibilityMode = true))
            }
        }
    }

    val notifLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    fun openOverlaySettings() {
        context.startActivity(
            Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}"))
        )
    }

    fun openAccessibilitySettings() {
        context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
    }

    fun hint(text: Int) {
        scope.launch { snackbar.showSnackbar(context.getString(text)) }
    }

    MainScreen(
        state = state,
        overlayGranted = overlayGranted,
        a11yGranted = a11yGranted,
        trackerConnected = connected,
        snackbar = snackbar,
        onFixOverlay = ::openOverlaySettings,
        onFixAccessibility = ::openAccessibilitySettings,
        onToggleMaster = { enabled ->
            val current = repo.load()
            if (enabled) {
                when {
                    !overlayGranted -> {
                        openOverlaySettings()
                        hint(R.string.permission_hint_overlay)
                    }
                    !a11yGranted -> {
                        openAccessibilitySettings()
                        hint(R.string.permission_hint_accessibility)
                    }
                    else -> {
                        repo.save(current.copy(globalEnabled = true))
                        OverlayService.start(context)
                    }
                }
            } else {
                repo.save(current.copy(globalEnabled = false))
                OverlayService.stop(context)
            }
        },
        onAppEnabledChange = { pkg, enabled ->
            val s = repo.load()
            val app = s.apps[pkg]
            if (app != null) {
                repo.save(s.copy(apps = s.apps + (pkg to app.copy(enabled = enabled))))
            }
        },
        onGlobalOpacityChange = { pkg, v ->
            val s = repo.load()
            val app = s.apps[pkg]
            if (app != null) {
                repo.save(s.copy(apps = s.apps + (pkg to app.copy(globalOpacity = v))))
            }
        },
        onEditElements = { pkg ->
            when {
                !overlayGranted -> {
                    openOverlaySettings()
                    hint(R.string.permission_hint_overlay)
                }
                !a11yGranted -> {
                    openAccessibilitySettings()
                    hint(R.string.permission_hint_accessibility)
                }
                else -> {
                    val s = repo.load()
                    val appCfg = s.apps[pkg]
                    if (appCfg != null) {
                        repo.save(
                            s.copy(
                                globalEnabled = true,
                                apps = s.apps + (pkg to appCfg.copy(enabled = true))
                            )
                        )
                        OverlayService.startAndEdit(context, pkg)
                        val launchIntent = context.packageManager.getLaunchIntentForPackage(pkg)
                        if (launchIntent != null) {
                            launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            context.startActivity(launchIntent)
                        } else {
                            context.startActivity(
                                Intent(context, EditorActivity::class.java)
                                    .putExtra(EditorActivity.EXTRA_PKG, pkg)
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            )
                        }
                    }
                }
            }
        },
        onAddApp = { pkg, label ->
            val s = repo.load()
            if (!s.apps.containsKey(pkg)) {
                // Новое приложение добавляется с пустым списком элементов:
                // пользователь сам решает, что и где закрывать.
                repo.save(
                    s.copy(
                        apps = s.apps + (pkg to AppConfig(packageName = pkg, label = label))
                    )
                )
            }
        },
        onRemoveApp = { pkg ->
            val s = repo.load()
            repo.save(s.copy(apps = s.apps - pkg))
        },
        onHideOnKeyboardChange = { enabled ->
            repo.save(repo.load().copy(hideOnKeyboard = enabled))
        },
        onCompatibilityModeChange = { enabled ->
            if (enabled && !UsageAccess.isGranted(context)) {
                pendingCompatibility = true
                val opened = runCatching {
                    context.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
                }.isSuccess
                if (!opened) {
                    pendingCompatibility = false
                    runCatching { context.startActivity(Intent(Settings.ACTION_SETTINGS)) }
                }
                hint(R.string.compatibility_permission_hint)
            } else {
                repo.save(repo.load().copy(compatibilityMode = enabled))
            }
        }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(
    state: AppState,
    overlayGranted: Boolean,
    a11yGranted: Boolean,
    trackerConnected: Boolean,
    snackbar: SnackbarHostState,
    onFixOverlay: () -> Unit,
    onFixAccessibility: () -> Unit,
    onToggleMaster: (Boolean) -> Unit,
    onAppEnabledChange: (String, Boolean) -> Unit,
    onGlobalOpacityChange: (String, Float) -> Unit,
    onEditElements: (String) -> Unit,
    onAddApp: (String, String) -> Unit,
    onRemoveApp: (String) -> Unit,
    onHideOnKeyboardChange: (Boolean) -> Unit,
    onCompatibilityModeChange: (Boolean) -> Unit
) {
    var showAddDialog by remember { mutableStateOf(false) }
    var showSettingsDialog by remember { mutableStateOf(false) }
    var pendingDelete by remember { mutableStateOf<AppConfig?>(null) }
    val uriHandler = LocalUriHandler.current
    val apps = remember(state.apps) {
        state.apps.values.sortedBy { it.label.ifBlank { it.packageName }.lowercase() }
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    0f to Color(0xFF0E151D),
                    0.42f to OledBg,
                    1f to Color(0xFF05070A)
                )
            )
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(340.dp)
                .background(
                    Brush.radialGradient(
                        colors = listOf(Color(0x3322D3EE), Color.Transparent),
                        radius = 900f
                    )
                )
        )

        Scaffold(
            containerColor = Color.Transparent,
            contentColor = OledTextPrimary,
            snackbarHost = { SnackbarHost(snackbar) },
            topBar = {
                TopAppBar(
                    title = {
                        val context = LocalContext.current
                        // Иконка приложения: R.mipmap.ic_launcher — adaptive-icon
                        // XML, painterResource его не отрисует, поэтому берём
                        // Drawable ресурса и растеризуем.
                        val appIcon = remember(context) {
                            runCatching {
                                AppCompatResources.getDrawable(context, R.mipmap.ic_launcher)
                                    ?.toBitmap(ICON_BITMAP_PX, ICON_BITMAP_PX)
                                    ?.asImageBitmap()
                            }.getOrNull()
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                Modifier
                                    .size(38.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(Color(0xFF0A0E13)),
                                contentAlignment = Alignment.Center
                            ) {
                                if (appIcon != null) {
                                    Image(
                                        bitmap = appIcon,
                                        contentDescription = stringResource(R.string.app_name),
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier.fillMaxSize()
                                    )
                                } else {
                                    // Запасной вариант, если иконку получить не удалось.
                                    Box(
                                        Modifier
                                            .fillMaxSize()
                                            .background(
                                                Brush.linearGradient(
                                                    listOf(OledAccent, Color(0xFF3B82F6))
                                                )
                                            ),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            "E",
                                            fontWeight = FontWeight.Black,
                                            fontSize = 20.sp,
                                            color = Color(0xFF04141A)
                                        )
                                    }
                                }
                                // Стеклянная обводка: тонкий блик сверху, затухающий вниз.
                                Box(
                                    Modifier
                                        .fillMaxSize()
                                        .border(
                                            width = 1.dp,
                                            brush = Brush.verticalGradient(
                                                listOf(
                                                    Color.White.copy(alpha = 0.30f),
                                                    Color.White.copy(alpha = 0.05f)
                                                )
                                            ),
                                            shape = RoundedCornerShape(12.dp)
                                        )
                                )
                            }
                            Spacer(Modifier.width(12.dp))
                            Column {
                                Text(
                                    stringResource(R.string.app_name),
                                    style = MaterialTheme.typography.titleLarge
                                )
                                Text(
                                    stringResource(R.string.app_tagline),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = OledTextDim
                                )
                            }
                        }
                    },
                    actions = {
                        IconButton(onClick = { uriHandler.openUri(GITHUB_URL) }) {
                            Icon(
                                painter = painterResource(R.drawable.ic_github),
                                contentDescription = stringResource(R.string.github_desc),
                                tint = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                        IconButton(onClick = { showSettingsDialog = true }) {
                            Icon(
                                Icons.Default.Settings,
                                contentDescription = stringResource(R.string.settings_section),
                                tint = OledTextDim
                            )
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent)
                )
            },
            floatingActionButton = {
                ExtendedFloatingActionButton(
                    onClick = { showAddDialog = true },
                    containerColor = OledAccent,
                    contentColor = Color(0xFF04141A),
                    icon = { Icon(Icons.Default.Add, null) },
                    text = {
                        Text(
                            stringResource(R.string.add_app),
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                )
            }
        ) { padding ->
            LazyColumn(
                modifier = Modifier
                    .padding(padding)
                    .fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 108.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                item {
                    MasterCard(
                        enabled = state.globalEnabled,
                        overlayGranted = overlayGranted,
                        a11yGranted = a11yGranted,
                        trackerConnected = trackerConnected,
                        onToggle = onToggleMaster,
                        onFixOverlay = onFixOverlay,
                        onFixAccessibility = onFixAccessibility
                    )
                }

                item {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(start = 4.dp, top = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            stringResource(R.string.apps_section),
                            style = MaterialTheme.typography.titleMedium,
                            color = OledTextPrimary,
                            modifier = Modifier.weight(1f)
                        )
                        if (apps.isNotEmpty()) {
                            Text(
                                stringResource(R.string.apps_count, apps.size),
                                style = MaterialTheme.typography.labelSmall,
                                color = OledTextDim
                            )
                        }
                    }
                }

                if (apps.isEmpty()) {
                    item { EmptyState(onAdd = { showAddDialog = true }) }
                } else {
                    items(apps, key = { it.packageName }) { app ->
                        AppRow(
                            app = app,
                            onEnabledChange = { onAppEnabledChange(app.packageName, it) },
                            onOpacityChange = { onGlobalOpacityChange(app.packageName, it) },
                            onEdit = { onEditElements(app.packageName) },
                            onRemove = { pendingDelete = app }
                        )
                    }
                }

                item {
                    GithubStarCard(onClick = { uriHandler.openUri(GITHUB_URL) })
                }
            }
        }
    }

    if (showAddDialog) {
        AddAppDialog(
            existing = state.apps.keys,
            onDismiss = { showAddDialog = false }
        ) { pkg, label ->
            onAddApp(pkg, label)
            showAddDialog = false
        }
    }

    if (showSettingsDialog) {
        SettingsDialog(
            hideOnKeyboard = state.hideOnKeyboard,
            compatibilityMode = state.compatibilityMode,
            onHideOnKeyboardChange = onHideOnKeyboardChange,
            onCompatibilityModeChange = onCompatibilityModeChange,
            onDismiss = { showSettingsDialog = false }
        )
    }

    pendingDelete?.let { app ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text(stringResource(R.string.delete)) },
            text = { Text(app.label.ifBlank { app.packageName }) },
            confirmButton = {
                TextButton(onClick = {
                    onRemoveApp(app.packageName)
                    pendingDelete = null
                }) {
                    Text(stringResource(R.string.delete), color = OledDanger)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) {
                    Text(stringResource(R.string.cancel))
                }
            }
        )
    }
}

@Composable
private fun SettingSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .clickable { onCheckedChange(!checked) }
            .padding(start = 4.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(
                title,
                style = MaterialTheme.typography.titleSmall,
                color = OledTextPrimary
            )
            Spacer(Modifier.height(3.dp))
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = OledTextDim
            )
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun GithubStarCard(onClick: () -> Unit) {
    Card(
        onClick = onClick,
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(
            containerColor = OledSurfaceHigh,
            contentColor = OledTextPrimary
        ),
        border = androidx.compose.foundation.BorderStroke(1.dp, OledAccent.copy(alpha = 0.35f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            Modifier.fillMaxWidth().padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(OledAccent.copy(alpha = 0.14f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Filled.Star,
                    contentDescription = null,
                    tint = OledAccent,
                    modifier = Modifier.size(22.dp)
                )
            }
            Spacer(Modifier.width(14.dp))
            Text(
                text = stringResource(R.string.github_card_text),
                style = MaterialTheme.typography.bodyMedium,
                color = OledTextPrimary,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
private fun MasterCard(
    enabled: Boolean,
    overlayGranted: Boolean,
    a11yGranted: Boolean,
    trackerConnected: Boolean,
    onToggle: (Boolean) -> Unit,
    onFixOverlay: () -> Unit,
    onFixAccessibility: () -> Unit
) {
    Card(
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(
            containerColor = OledSurface.copy(alpha = 0.92f),
            contentColor = OledTextPrimary
        ),
        border = androidx.compose.foundation.BorderStroke(
            1.dp,
            if (enabled) OledAccent.copy(alpha = 0.35f) else OledOutline
        )
    ) {
        Column(Modifier.fillMaxWidth().padding(18.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        stringResource(R.string.burn_protection_title),
                        style = MaterialTheme.typography.titleMedium,
                        color = OledTextPrimary
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        stringResource(if (enabled) R.string.protection_on else R.string.protection_off),
                        style = MaterialTheme.typography.bodySmall,
                        color = if (enabled) OledAccent else OledTextDim
                    )
                }
                Switch(checked = enabled, onCheckedChange = onToggle)
            }
            Spacer(Modifier.height(14.dp))
            // Чипы разрешений стоят друг под другом на всю ширину карточки:
            // в одной строке правый чип сжимался и ломал длинные подписи.
            Column(
                Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                StatusChip(
                    label = stringResource(R.string.status_overlay),
                    granted = overlayGranted,
                    onClick = onFixOverlay
                )
                StatusChip(
                    label = stringResource(R.string.status_accessibility),
                    granted = a11yGranted && trackerConnected,
                    onClick = onFixAccessibility
                )
            }
            if (enabled && (!overlayGranted || !a11yGranted)) {
                Spacer(Modifier.height(10.dp))
                Text(
                    stringResource(R.string.permission_hint_both),
                    style = MaterialTheme.typography.bodySmall,
                    color = OledDanger
                )
            }
        }
    }
}

@Composable
private fun StatusChip(label: String, granted: Boolean, onClick: () -> Unit) {
    Surface(
        shape = CircleShape,
        color = if (granted) OledAccent.copy(alpha = 0.12f) else OledDanger.copy(alpha = 0.14f),
        modifier = Modifier
            .fillMaxWidth()
            .clip(CircleShape)
            .clickable(onClick = onClick)
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                if (granted) Icons.Default.Check else Icons.Default.Close,
                contentDescription = null,
                tint = if (granted) OledAccent else OledDanger,
                modifier = Modifier.size(14.dp)
            )
            Spacer(Modifier.width(6.dp))
            Text(
                "$label · " + stringResource(
                    if (granted) R.string.status_granted else R.string.status_missing
                ),
                style = MaterialTheme.typography.labelSmall,
                color = if (granted) OledAccent else OledDanger,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun EmptyState(onAdd: () -> Unit) {
    Card(
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(
            containerColor = OledSurface.copy(alpha = 0.7f),
            contentColor = OledTextPrimary
        ),
        border = androidx.compose.foundation.BorderStroke(1.dp, OledOutline),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box(
                Modifier
                    .size(56.dp)
                    .clip(CircleShape)
                    .background(OledAccent.copy(alpha = 0.12f))
                    .clickable(onClick = onAdd),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    Icons.Default.Add,
                    contentDescription = stringResource(R.string.add_app),
                    tint = OledAccent,
                    modifier = Modifier.size(26.dp)
                )
            }
            Spacer(Modifier.height(14.dp))
            Text(
                stringResource(R.string.empty_title),
                style = MaterialTheme.typography.titleMedium,
                color = OledTextPrimary
            )
            Spacer(Modifier.height(4.dp))
            Text(
                stringResource(R.string.empty_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = OledTextDim,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center
            )
        }
    }
}

@Composable
fun AppRow(
    app: AppConfig,
    onEnabledChange: (Boolean) -> Unit,
    onOpacityChange: (Float) -> Unit,
    onEdit: () -> Unit,
    onRemove: () -> Unit
) {
    var opacity by remember(app.packageName) { mutableFloatStateOf(app.globalOpacity) }
    LaunchedEffect(app.globalOpacity) { opacity = app.globalOpacity }

    Card(
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(
            containerColor = OledSurface.copy(alpha = 0.92f),
            contentColor = OledTextPrimary
        ),
        border = androidx.compose.foundation.BorderStroke(
            1.dp,
            if (app.enabled) OledAccent.copy(alpha = 0.22f) else OledOutline
        ),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                AppIcon(app.packageName, 44.dp)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        app.label.ifBlank { app.packageName },
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        app.packageName,
                        style = MaterialTheme.typography.bodySmall,
                        color = OledTextDim,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Switch(checked = app.enabled, onCheckedChange = onEnabledChange)
            }

            Spacer(Modifier.height(10.dp))

            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(R.string.opacity_percent, (opacity * 100).roundToInt()),
                    style = MaterialTheme.typography.labelSmall,
                    color = OledTextDim,
                    modifier = Modifier.width(120.dp)
                )
                Slider(
                    value = opacity,
                    onValueChange = { opacity = it.coerceIn(0f, 1f) },
                    onValueChangeFinished = { onOpacityChange(opacity.coerceIn(0f, 1f)) },
                    valueRange = 0f..1f,
                    modifier = Modifier.weight(1f)
                )
            }

            Spacer(Modifier.height(4.dp))

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilledTonalButton(
                    onClick = onEdit,
                    modifier = Modifier.weight(1f),
                    shape = MaterialTheme.shapes.small,
                    colors = ButtonDefaults.filledTonalButtonColors(
                        containerColor = OledSurfaceHigh,
                        contentColor = MaterialTheme.colorScheme.onSurface
                    )
                ) {
                    Icon(Icons.Default.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.elements_count, app.elements.size))
                }
                IconButton(
                    onClick = onRemove,
                    modifier = Modifier
                        .clip(MaterialTheme.shapes.small)
                        .background(OledDanger.copy(alpha = 0.12f))
                ) {
                    Icon(
                        Icons.Default.Delete,
                        contentDescription = stringResource(R.string.delete),
                        tint = OledDanger
                    )
                }
            }
        }
    }
}

@Composable
private fun AppIcon(pkg: String, size: androidx.compose.ui.unit.Dp) {
    val context = LocalContext.current
    val bitmap = remember(pkg) {
        runCatching {
            context.packageManager.getApplicationIcon(pkg)
                .toBitmap(96, 96, android.graphics.Bitmap.Config.ARGB_8888)
                .asImageBitmap()
        }.getOrNull()
    }
    if (bitmap != null) {
        Image(
            bitmap = bitmap,
            contentDescription = null,
            modifier = Modifier
                .size(size)
                .clip(RoundedCornerShape(13.dp))
        )
    } else {
        Box(
            Modifier
                .size(size)
                .clip(RoundedCornerShape(13.dp))
                .background(OledSurfaceHigh),
            contentAlignment = Alignment.Center
        ) {
            Text(
                pkg.take(1).uppercase(),
                style = MaterialTheme.typography.titleMedium,
                color = OledTextDim
            )
        }
    }
}

private data class InstalledApp(val packageName: String, val label: String)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddAppDialog(existing: Set<String>, onDismiss: () -> Unit, onPick: (String, String) -> Unit) {
    val context = LocalContext.current
    var query by remember { mutableStateOf("") }
    val apps by produceState(initialValue = emptyList<InstalledApp>()) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                val pm = context.packageManager
                pm.getInstalledApplications(0)
                    .asSequence()
                    .filter { pm.getLaunchIntentForPackage(it.packageName) != null }
                    .filter { it.packageName !in existing }
                    .map { InstalledApp(it.packageName, pm.getApplicationLabel(it).toString()) }
                    .sortedBy { it.label.lowercase() }
                    .toList()
            }.getOrDefault(emptyList())
        }
    }
    val filtered = remember(apps, query) {
        if (query.isBlank()) apps
        else apps.filter {
            it.label.contains(query, ignoreCase = true) ||
                it.packageName.contains(query, ignoreCase = true)
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.choose_app)) },
        text = {
            Column {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    singleLine = true,
                    leadingIcon = { Icon(Icons.Default.Search, null) },
                    placeholder = { Text(stringResource(R.string.search_apps)) },
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
                if (filtered.isEmpty()) {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(120.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            stringResource(R.string.no_results),
                            color = OledTextDim,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                } else {
                    LazyColumn(Modifier.heightIn(max = 400.dp)) {
                        items(filtered, key = { it.packageName }) { app ->
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .clip(MaterialTheme.shapes.small)
                                    .clickable { onPick(app.packageName, app.label) }
                                    .padding(horizontal = 6.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                AppIcon(app.packageName, 38.dp)
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        app.label,
                                        style = MaterialTheme.typography.titleSmall,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        app.packageName,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = OledTextDim,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        }
    )
}

@Composable
private fun SettingsDialog(
    hideOnKeyboard: Boolean,
    compatibilityMode: Boolean,
    onHideOnKeyboardChange: (Boolean) -> Unit,
    onCompatibilityModeChange: (Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    val options = listOf(
        stringResource(R.string.language_system) to LocaleListCompat.getEmptyLocaleList(),
        stringResource(R.string.language_en) to LocaleListCompat.forLanguageTags("en"),
        stringResource(R.string.language_ru) to LocaleListCompat.forLanguageTags("ru")
    )
    val current = AppCompatDelegate.getApplicationLocales()

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                stringResource(R.string.settings_section),
                style = MaterialTheme.typography.titleLarge,
                color = OledTextPrimary
            )
        },
        text = {
            Column(
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
            ) {
                Text(
                    stringResource(R.string.language),
                    style = MaterialTheme.typography.labelMedium,
                    color = OledTextDim,
                    modifier = Modifier.padding(start = 4.dp, bottom = 4.dp)
                )
                options.forEach { (label, locales) ->
                    val selected = current == locales
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(MaterialTheme.shapes.small)
                            .clickable { AppCompatDelegate.setApplicationLocales(locales) }
                            .padding(horizontal = 4.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(selected = selected, onClick = null)
                        Spacer(Modifier.width(8.dp))
                        Text(
                            label,
                            style = MaterialTheme.typography.bodyMedium,
                            color = OledTextPrimary
                        )
                    }
                }

                Spacer(Modifier.height(12.dp))
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(1.dp)
                        .background(OledOutline.copy(alpha = 0.6f))
                )
                Spacer(Modifier.height(10.dp))

                SettingSwitchRow(
                    title = stringResource(R.string.hide_on_keyboard_title),
                    subtitle = stringResource(R.string.hide_on_keyboard_subtitle),
                    checked = hideOnKeyboard,
                    onCheckedChange = onHideOnKeyboardChange
                )
                SettingSwitchRow(
                    title = stringResource(R.string.compatibility_title),
                    subtitle = stringResource(R.string.compatibility_subtitle),
                    checked = compatibilityMode,
                    onCheckedChange = onCompatibilityModeChange
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.done), color = OledAccent)
            }
        }
    )
}
