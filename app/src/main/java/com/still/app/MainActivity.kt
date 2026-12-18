package com.still.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.still.app.data.StillPrefs
import com.still.app.util.PermissionChecker
import kotlinx.coroutines.delay

private const val APP_VERSION = "v1.0"

private val BgDark = Color(0xFF0B0D10)
private val CardDark = Color(0xFF14171D)
private val BorderDark = Color(0xFF232833)
private val GreenAccent = Color(0xFF10B981)
private val AmberAccent = Color(0xFFF59E0B)
private val TextMuted = Color(0xFF8E95A2)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(background = BgDark, surface = CardDark)) {
                StillAppRoot()
            }
        }
    }
}

@Composable
fun StillAppRoot() {
    var showSplash by remember { mutableStateOf(true) }
    var selectedTab by remember { mutableIntStateOf(0) }

    LaunchedEffect(Unit) {
        delay(1100)
        showSplash = false
    }

    if (showSplash) {
        SplashScreen()
        return
    }

    Scaffold(
        containerColor = BgDark,
        bottomBar = {
            NavigationBar(containerColor = CardDark, tonalElevation = 0.dp) {
                NavigationBarItem(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    icon = { Icon(Icons.Default.VideoLibrary, contentDescription = "YouTube") },
                    label = { Text("Smart YT") }
                )
                NavigationBarItem(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    icon = { Icon(Icons.Default.Timer, contentDescription = "Focus") },
                    label = { Text("Focus") }
                )
                NavigationBarItem(
                    selected = selectedTab == 2,
                    onClick = { selectedTab = 2 },
                    icon = { Icon(Icons.Default.Settings, contentDescription = "Settings") },
                    label = { Text("Settings") }
                )
            }
        }
    ) { padding ->
        Box(modifier = Modifier.fillMaxSize().padding(padding)) {
            when (selectedTab) {
                0 -> SmartYouTubeScreen()
                1 -> FocusTimerScreen()
                2 -> SettingsAndPermissionsScreen()
            }
        }
    }
}

@Composable
fun SplashScreen() {
    Box(
        modifier = Modifier.fillMaxSize().background(BgDark),
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = "STILL",
                color = Color.White,
                fontSize = 36.sp,
                fontWeight = FontWeight.Light,
                letterSpacing = 10.sp
            )
            Spacer(modifier = Modifier.height(10.dp))
            Text(
                text = "RAGHAVENDRA",
                color = TextMuted,
                fontSize = 12.sp,
                letterSpacing = 5.sp
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = APP_VERSION,
                color = GreenAccent,
                fontSize = 11.sp,
                letterSpacing = 2.sp
            )
        }
    }
}

@Composable
fun SmartYouTubeScreen() {
    val context = LocalContext.current
    val prefs = remember { StillPrefs(context) }

    var smartYtEnabled by remember { mutableStateOf(prefs.smartYouTubeEnabled) }
    var quietStudyMode by remember { mutableStateOf(prefs.quietStudyMode) }
    var blockShorts by remember { mutableStateOf(prefs.blockShortsReels) }
    var whitelist by remember { mutableStateOf(prefs.getWhitelistedChannels().toList().sorted()) }
    var newChannel by remember { mutableStateOf("") }

    val prodMin = prefs.productiveYouTubeSeconds / 60
    val unprodMin = prefs.unproductiveYouTubeSeconds / 60
    val totalMin = (prodMin + unprodMin).coerceAtLeast(1)
    val prodPercent = ((prodMin * 100) / totalMin).toInt()

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        contentPadding = PaddingValues(vertical = 18.dp)
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Smart YouTube Filter", color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
                Text(APP_VERSION, color = GreenAccent, fontSize = 12.sp, fontWeight = FontWeight.Medium)
            }
            Text(
                "Automatically detects educational channels and keeps distractions quiet.",
                color = TextMuted,
                fontSize = 13.sp
            )
        }

        item {
            StillCard {
                Text("YOUTUBE PRODUCTIVITY SPLIT", color = TextMuted, fontSize = 11.sp, letterSpacing = 1.2.sp)
                Spacer(modifier = Modifier.height(10.dp))
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Column {
                        Text("${prodMin}m", color = GreenAccent, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                        Text("Productive Study", color = TextMuted, fontSize = 12.sp)
                    }
                    Column(horizontalAlignment = Alignment.End) {
                        Text("${unprodMin}m", color = AmberAccent, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                        Text("Unproductive", color = TextMuted, fontSize = 12.sp)
                    }
                }
                Spacer(modifier = Modifier.height(10.dp))
                LinearProgressIndicator(
                    progress = { (prodPercent / 100f).coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(4.dp)),
                    color = GreenAccent,
                    trackColor = BorderDark
                )
            }
        }

        item {
            StillCard {
                ToggleRow(
                    title = "Auto-Classify YouTube Channels",
                    subtitle = "Allows study channels; quietly pauses distracting ones",
                    checked = smartYtEnabled,
                    onCheckedChange = {
                        smartYtEnabled = it
                        prefs.smartYouTubeEnabled = it
                    }
                )
                HorizontalDivider(color = BorderDark, modifier = Modifier.padding(vertical = 10.dp))
                ToggleRow(
                    title = "Quiet Study Mode",
                    subtitle = "Also pauses unclassified/neutral videos while studying",
                    checked = quietStudyMode,
                    onCheckedChange = {
                        quietStudyMode = it
                        prefs.quietStudyMode = it
                    }
                )
                HorizontalDivider(color = BorderDark, modifier = Modifier.padding(vertical = 10.dp))
                ToggleRow(
                    title = "Block Shorts, Reels & Spotlight",
                    subtitle = "Instantly exits short-form video feeds",
                    checked = blockShorts,
                    onCheckedChange = {
                        blockShorts = it
                        prefs.blockShortsReels = it
                    }
                )
            }
        }

        item {
            StillCard {
                Text("PRODUCTIVE CHANNELS WHITELIST", color = TextMuted, fontSize = 11.sp, letterSpacing = 1.2.sp)
                Spacer(modifier = Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = newChannel,
                        onValueChange = { newChannel = it },
                        placeholder = { Text("Add channel name (e.g. Physics Wallah)", fontSize = 13.sp) },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Button(
                        onClick = {
                            if (newChannel.isNotBlank()) {
                                prefs.addWhitelistedChannel(newChannel)
                                whitelist = prefs.getWhitelistedChannels().toList().sorted()
                                newChannel = ""
                            }
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = BgDark)
                    ) {
                        Text("Add")
                    }
                }
            }
        }

        items(whitelist) { channel ->
            StillCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.CheckCircle, contentDescription = null, tint = GreenAccent, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(10.dp))
                        Text(channel, color = Color.White, fontSize = 14.sp)
                    }
                    Icon(
                        Icons.Default.Close,
                        contentDescription = "Remove",
                        tint = TextMuted,
                        modifier = Modifier.size(18.dp).clickable {
                            prefs.removeWhitelistedChannel(channel)
                            whitelist = prefs.getWhitelistedChannels().toList().sorted()
                        }
                    )
                }
            }
        }
    }
}

@Composable
fun FocusTimerScreen() {
    val context = LocalContext.current
    val prefs = remember { StillPrefs(context) }

    var isRunning by remember { mutableStateOf(false) }
    var remainingSeconds by remember { mutableIntStateOf(25 * 60) }
    var selectedPreset by remember { mutableIntStateOf(25) }

    LaunchedEffect(isRunning) {
        prefs.focusSessionActive = isRunning
        while (isRunning && remainingSeconds > 0) {
            delay(1000L)
            remainingSeconds--
        }
        if (remainingSeconds == 0) {
            isRunning = false
            prefs.focusSessionActive = false
        }
    }

    val mins = remainingSeconds / 60
    val secs = remainingSeconds % 60

    Column(
        modifier = Modifier.fillMaxSize().padding(20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text("POMODORO & FOCUS", color = TextMuted, fontSize = 12.sp, letterSpacing = 2.sp)
        Spacer(modifier = Modifier.height(16.dp))
        Text(
            text = "%02d:%02d".format(mins, secs),
            color = Color.White,
            fontSize = 64.sp,
            fontWeight = FontWeight.Thin
        )
        Spacer(modifier = Modifier.height(20.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            listOf(25, 45, 60).forEach { preset ->
                FilterChip(
                    selected = selectedPreset == preset,
                    onClick = {
                        if (!isRunning) {
                            selectedPreset = preset
                            remainingSeconds = preset * 60
                        }
                    },
                    label = { Text("${preset}m") }
                )
            }
        }
        Spacer(modifier = Modifier.height(28.dp))
        Button(
            onClick = { isRunning = !isRunning },
            modifier = Modifier.fillMaxWidth().height(52.dp),
            shape = RoundedCornerShape(14.dp),
            colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = BgDark)
        ) {
            Icon(Icons.Default.PlayArrow, contentDescription = null)
            Spacer(modifier = Modifier.width(6.dp))
            Text(if (isRunning) "Pause Session" else "Start Focus Session", fontWeight = FontWeight.Medium)
        }
        Spacer(modifier = Modifier.height(12.dp))
        Text(
            "Productive YouTube channels remain accessible during focus sessions.",
            color = TextMuted,
            fontSize = 12.sp
        )
    }
}

@Composable
fun SettingsAndPermissionsScreen() {
    val context = LocalContext.current
    var refreshTick by remember { mutableIntStateOf(0) }

    val usageGranted = remember(refreshTick) { PermissionChecker.hasUsageAccess(context) }
    val overlayGranted = remember(refreshTick) { PermissionChecker.hasOverlayPermission(context) }
    val batteryGranted = remember(refreshTick) { PermissionChecker.hasUnrestrictedBattery(context) }
    val accessibilityGranted = remember(refreshTick) { PermissionChecker.hasAccessibilityService(context) }

    Column(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Text("Settings & Permissions", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)

        StillCard {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("PERMISSION HEALTH DIAGNOSTICS", color = TextMuted, fontSize = 11.sp, letterSpacing = 1.2.sp)
                Text(
                    "Refresh",
                    color = GreenAccent,
                    fontSize = 13.sp,
                    modifier = Modifier.clickable { refreshTick++ }
                )
            }
            Spacer(modifier = Modifier.height(14.dp))

            PermissionRow(
                title = "Usage Access",
                subtitle = "Tracks real screen time & app limits",
                granted = usageGranted,
                onClick = { PermissionChecker.openUsageAccessSettings(context) }
            )
            HorizontalDivider(color = BorderDark, modifier = Modifier.padding(vertical = 12.dp))

            PermissionRow(
                title = "Display Over Other Apps",
                subtitle = "Shows quiet YouTube pause & limit overlays",
                granted = overlayGranted,
                onClick = { PermissionChecker.openOverlaySettings(context) }
            )
            HorizontalDivider(color = BorderDark, modifier = Modifier.padding(vertical = 12.dp))

            PermissionRow(
                title = "Unrestricted Battery",
                subtitle = "Keeps focus timers & YouTube filter alive",
                granted = batteryGranted,
                onClick = { PermissionChecker.openBatterySettings(context) }
            )
            HorizontalDivider(color = BorderDark, modifier = Modifier.padding(vertical = 12.dp))

            PermissionRow(
                title = "Accessibility Service",
                subtitle = "Blocks Shorts/Reels & filters YouTube channels",
                granted = accessibilityGranted,
                onClick = { PermissionChecker.openAccessibilitySettings(context) }
            )
        }

        StillCard {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Still $APP_VERSION", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                Text("Clean Build", color = GreenAccent, fontSize = 12.sp)
            }
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                "Uninstall lock & Device Admin completely removed. Smart YouTube channel filtering active.",
                color = TextMuted,
                fontSize = 12.sp
            )
        }
    }
}

@Composable
fun StillCard(content: @Composable ColumnScope.() -> Unit) {
    Surface(
        color = CardDark,
        shape = RoundedCornerShape(18.dp),
        border = BorderStroke(1.dp, BorderDark),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(16.dp), content = content)
    }
}

@Composable
fun ToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            Text(subtitle, color = TextMuted, fontSize = 12.sp)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
fun PermissionRow(
    title: String,
    subtitle: String,
    granted: Boolean,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(if (granted) GreenAccent else AmberAccent)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(title, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            }
            Spacer(modifier = Modifier.height(2.dp))
            Text(subtitle, color = TextMuted, fontSize = 12.sp)
        }

        val pillColor = if (granted) GreenAccent else AmberAccent
        Surface(
            color = pillColor.copy(alpha = 0.12f),
            shape = RoundedCornerShape(10.dp),
            border = BorderStroke(1.dp, pillColor.copy(alpha = 0.45f)),
            modifier = Modifier.clickable { onClick() }
        ) {
            Text(
                text = if (granted) "Granted" else "Open",
                color = pillColor,
                fontSize = 12.sp,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp)
            )
        }
    }
}
