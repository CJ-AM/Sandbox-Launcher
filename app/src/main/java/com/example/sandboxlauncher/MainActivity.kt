package com.example.sandboxlauncher

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.text.format.DateFormat
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// ==========================================
// 1. DATA MODELS & THEME PRESETS
// ==========================================

data class AppInfo(
    val label: String,
    val packageName: String,
    val activityName: String,
    val icon: Drawable
) {
    // One package can have several launcher icons, so the package name alone isn't unique
    val key: String get() = "$packageName/$activityName"
}

data class LauncherThemeConfig(
    val name: String,
    val overlayColor: Color,
    val cardColor: Color,
    val accentColor: Color,
    val textColor: Color,
    val iconShape: Shape,
    val iconBorderWidth: Dp,
    val monochromeIcons: Boolean,
    val columns: Int
)

val SandboxThemes = listOf(
    LauncherThemeConfig(
        name = "Glass Dark",
        overlayColor = Color(0x66000000),
        cardColor = Color(0x33FFFFFF),
        accentColor = Color(0xFF80CBC4),
        textColor = Color.White,
        iconShape = RoundedCornerShape(16.dp),
        iconBorderWidth = 1.dp,
        monochromeIcons = false,
        columns = 4
    ),
    LauncherThemeConfig(
        name = "Cyber Mono",
        overlayColor = Color(0xCC0A0F0D),
        cardColor = Color(0x2200FF66),
        accentColor = Color(0xFF00FF66),
        textColor = Color(0xFF00FF66),
        iconShape = CircleShape,
        iconBorderWidth = 1.5.dp,
        monochromeIcons = true,
        columns = 4
    ),
    LauncherThemeConfig(
        name = "Minimal Clean",
        overlayColor = Color(0x33000000),
        cardColor = Color.Transparent,
        accentColor = Color.White,
        textColor = Color.White,
        iconShape = RoundedCornerShape(12.dp),
        iconBorderWidth = 0.dp,
        monochromeIcons = false,
        columns = 5
    )
)

// ==========================================
// 2. PACKAGE MANAGER & SYSTEM HELPERS
// ==========================================

object AppRepository {
    fun getInstalledApps(context: Context): List<AppInfo> {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
        }
        return pm.queryIntentActivities(intent, 0)
            .filter { it.activityInfo.packageName != context.packageName }
            .map { resolveInfo ->
                AppInfo(
                    label = resolveInfo.loadLabel(pm).toString(),
                    packageName = resolveInfo.activityInfo.packageName,
                    activityName = resolveInfo.activityInfo.name,
                    icon = resolveInfo.loadIcon(pm)
                )
            }
            .distinctBy { it.key }
            .sortedBy { it.label.lowercase() }
    }

    fun launchApp(context: Context, app: AppInfo) {
        val intent = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
            component = ComponentName(app.packageName, app.activityName)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        }
        startSafely(context, intent)
    }

    fun openAppSettings(context: Context, packageName: String) {
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.fromParts("package", packageName, null)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        startSafely(context, intent)
    }

    private fun startSafely(context: Context, intent: Intent) {
        // The app may have been removed or disabled since the list was loaded
        runCatching { context.startActivity(intent) }
            .onFailure {
                Toast.makeText(context, "Couldn't open app", Toast.LENGTH_SHORT).show()
            }
    }

    fun registerPackageChangeReceiver(
        context: Context,
        onPackagesChanged: () -> Unit
    ): BroadcastReceiver {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                onPackagesChanged()
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addDataScheme("package")
        }
        context.registerReceiver(receiver, filter)
        return receiver
    }
}

// ==========================================
// 3. MAIN ACTIVITY & COMPOSABLE UI
// ==========================================

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Every theme is dark, so always use light status and navigation bar icons
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
        setContent {
            BackHandler(enabled = true) { }
            LauncherScreen()
        }
    }
}

@Composable
fun LauncherScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var apps by remember { mutableStateOf(emptyList<AppInfo>()) }
    var searchQuery by remember { mutableStateOf("") }
    var themeIndex by remember { mutableIntStateOf(0) }
    val currentTheme = SandboxThemes[themeIndex]

    DisposableEffect(context) {
        var loadJob: Job? = null
        fun reload() {
            loadJob?.cancel()
            loadJob = scope.launch {
                // Loading labels and icons is slow, so keep it off the UI thread
                apps = withContext(Dispatchers.IO) {
                    AppRepository.getInstalledApps(context)
                }
            }
        }
        val receiver = AppRepository.registerPackageChangeReceiver(context) { reload() }
        reload()
        onDispose {
            context.unregisterReceiver(receiver)
        }
    }

    val filteredApps = remember(apps, searchQuery) {
        if (searchQuery.isBlank()) apps
        else apps.filter { it.label.contains(searchQuery.trim(), ignoreCase = true) }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(currentTheme.overlayColor)
            .safeDrawingPadding() // status bar, navigation bar, cutout and keyboard
            .padding(horizontal = 16.dp, vertical = 12.dp)
    ) {
        // Header: Live Clock + Theme Switcher Pill
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            LiveClockWidget(theme = currentTheme)

            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(20.dp))
                    .background(currentTheme.cardColor)
                    .border(1.dp, currentTheme.accentColor, RoundedCornerShape(20.dp))
                    .clickable { themeIndex = (themeIndex + 1) % SandboxThemes.size }
                    .padding(horizontal = 14.dp, vertical = 8.dp)
            ) {
                Text(
                    text = "Theme: ${currentTheme.name}",
                    color = currentTheme.accentColor,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        // Search Bar
        OutlinedTextField(
            value = searchQuery,
            onValueChange = { searchQuery = it },
            placeholder = {
                Text(
                    text = "Search ${apps.size} apps...",
                    color = currentTheme.textColor.copy(alpha = 0.6f)
                )
            },
            singleLine = true,
            colors = OutlinedTextFieldDefaults.colors(
                focusedTextColor = currentTheme.textColor,
                unfocusedTextColor = currentTheme.textColor,
                focusedBorderColor = currentTheme.accentColor,
                unfocusedBorderColor = currentTheme.textColor.copy(alpha = 0.3f),
                cursorColor = currentTheme.accentColor
            ),
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth()
        )

        Spacer(modifier = Modifier.height(16.dp))

        // App Grid
        LazyVerticalGrid(
            columns = GridCells.Fixed(currentTheme.columns),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.weight(1f)
        ) {
            items(filteredApps, key = { it.key }) { app ->
                AppGridItem(
                    app = app,
                    theme = currentTheme,
                    onClick = {
                        searchQuery = ""
                        AppRepository.launchApp(context, app)
                    },
                    onLongClick = { AppRepository.openAppSettings(context, app.packageName) }
                )
            }
        }
    }
}

@Composable
fun LiveClockWidget(theme: LauncherThemeConfig) {
    val context = LocalContext.current
    var currentTime by remember { mutableStateOf(Date()) }

    LaunchedEffect(Unit) {
        while (true) {
            currentTime = Date()
            delay(1000L)
        }
    }

    // Follows the phone's 12/24-hour setting
    val timePattern = if (DateFormat.is24HourFormat(context)) "HH:mm" else "h:mm a"
    val timeFormat = remember(timePattern) { SimpleDateFormat(timePattern, Locale.getDefault()) }
    val dateFormat = remember { SimpleDateFormat("EEE, MMM d", Locale.getDefault()) }

    Column {
        Text(
            text = timeFormat.format(currentTime),
            color = theme.textColor,
            fontSize = 36.sp,
            fontWeight = FontWeight.Bold
        )
        Text(
            text = dateFormat.format(currentTime),
            color = theme.accentColor,
            fontSize = 14.sp
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun AppGridItem(
    app: AppInfo,
    theme: LauncherThemeConfig,
    onClick: () -> Unit,
    onLongClick: () -> Unit
) {
    val iconBitmap = remember(app.icon) {
        app.icon.toBitmap(width = 128, height = 128).asImageBitmap()
    }
    val monochromeFilter = remember {
        ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(0f) })
    }

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .clip(RoundedCornerShape(12.dp))
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick
            )
            .padding(6.dp)
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(56.dp)
                .clip(theme.iconShape)
                .background(theme.cardColor)
                .then(
                    if (theme.iconBorderWidth > 0.dp) {
                        Modifier.border(
                            width = theme.iconBorderWidth,
                            color = theme.accentColor.copy(alpha = 0.5f),
                            shape = theme.iconShape
                        )
                    } else Modifier
                )
        ) {
            Image(
                bitmap = iconBitmap,
                contentDescription = app.label,
                colorFilter = if (theme.monochromeIcons) monochromeFilter else null,
                modifier = Modifier.size(44.dp)
            )
        }
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = app.label,
            color = theme.textColor,
            fontSize = 12.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center
        )
    }
}
