// SPDX-License-Identifier: GPL-3.0-or-later

package com.custom.myoslauncher

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.custom.myoslauncher.ui.ActionBar
import com.custom.myoslauncher.ui.AlertButton
import com.custom.myoslauncher.ui.CustomItem
import com.custom.myoslauncher.ui.Hue
import com.custom.myoslauncher.ui.LocalOverlay
import com.custom.myoslauncher.ui.LocalPalette
import com.custom.myoslauncher.ui.Mark
import com.custom.myoslauncher.ui.NoteItem
import com.custom.myoslauncher.ui.Overlay
import com.custom.myoslauncher.ui.Page
import com.custom.myoslauncher.ui.Palette
import com.custom.myoslauncher.ui.RowItem
import com.custom.myoslauncher.ui.Section
import com.custom.myoslauncher.ui.SectionCard
import com.custom.myoslauncher.ui.Sign
import com.custom.myoslauncher.ui.Signs
import com.custom.myoslauncher.ui.SwitchItem
import com.custom.myoslauncher.ui.Text
import com.custom.myoslauncher.ui.Tile
import com.custom.myoslauncher.ui.Type
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import kotlin.concurrent.thread

/**
 * PortalOS revamped Compose hub & settings screen:
 * - Hero card with live wallpaper backdrop, PortalOS orbital emblem, live GPU/Vulkan status badge,
 *   Start/Resume, App Store, Wallpapers, Restart, and Stop buttons
 * - Side-by-side multi-OS switcher (all 7 native ikernel devices installed independently)
 * - Honest iOS 18.7.2 compatibility tab
 * - 1-tap Smoothness presets tuned from live SM6475 / Adreno 710 logs
 * - Inline Quick Controls (lock on exit, resume menu, screen pin, Dynamic Island)
 * - Organized settings cards, live search, Remove iOS, and Reset iOS Software Passcode
 */
class PortalHubActivity : ScreenActivity() {
    private var selectedOsTab by mutableIntStateOf(0)
    private var query by mutableStateOf("")
    private var deleting by mutableStateOf(false)
    private var stopping by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Device.values().none { it.installed(this) }) {
            startActivity(Intent(this, SetupActivity::class.java))
            finish()
            return
        }
        WindowBrightness.apply(this)
    }

    override fun onResume() {
        super.onResume()
        WindowBrightness.apply(this)
        changed()
    }

    @Composable
    override fun Content() {
        val c = this@PortalHubActivity
        val active = remember(revision) { Device.current(c) }
        val installed = remember(revision) { active.installed(c) }
        val freeBytes = remember(revision) { Setup.freeStorage(c) }
        val preset = remember(revision) { Gpu.SmoothnessPreset.current(c) }
        val gpuSummary = remember(revision) { Gpu.socTuningSummary(c) }
        val gpuBadge = remember(revision) { liveGpuBadge(active) }
        val wallpaper = remember(revision) { LiveWallpaper.current(c) }
        var running by remember { mutableStateOf(false) }
        var waiting by remember { mutableIntStateOf(0) }
        LaunchedEffect(revision) {
            running = withContext(Dispatchers.IO) { Kernel.panelAnswers(applicationContext) }
            waiting = withContext(Dispatchers.IO) { BootedSettings.waiting(applicationContext) }
        }

        val bar: (@Composable () -> Unit)? = if (waiting > 0 && running) {
            {
                val overlay = LocalOverlay.current
                ActionBar(
                    resources.getQuantityString(R.plurals.settings_waiting, waiting, waiting),
                    getString(R.string.settings_waiting_detail),
                    getString(R.string.settings_waiting_restart),
                ) {
                    if (DownloadService.running() || Installer.busy()) {
                        overlay.alert(
                            getString(R.string.settings_serial_restart, active.system),
                            getString(R.string.settings_device_busy),
                            AlertButton(getString(android.R.string.ok)),
                        )
                    } else {
                        overlay.alert(
                            getString(R.string.settings_serial_restart, active.system),
                            getString(R.string.settings_waiting_restart_detail, active.system),
                            AlertButton(getString(R.string.update_later)),
                            AlertButton(
                                getString(R.string.settings_waiting_restart),
                                danger = true,
                                onClick = ::restartGuest,
                            ),
                        )
                    }
                }
            }
        } else null

        Page("PortalOS", if (isTaskRoot) "Exit" else getString(R.string.back), ::finish, bar) {
            val overlay = LocalOverlay.current
            HeroCard(active, installed, running, freeBytes, gpuBadge, wallpaper, overlay)
            SearchField(query) { query = it }

            val q = query.trim().lowercase(Locale.ROOT)
            if (q.isEmpty()) {
                WallpaperCard(wallpaper)
                OsVersionTabs(selectedOsTab) { selectedOsTab = it }
                if (selectedOsTab == 0) {
                    NativeDevicesSection(active, overlay)
                } else {
                    Ios18StatusSection()
                }
                SmoothnessSection(preset, gpuSummary, running)
                QuickControlsSection(active)
            }

            settingsSections(active, q, overlay).forEach { SectionCard(it) }
        }
    }

    private fun liveGpuBadge(device: Device): String {
        val home = device.home(this)
        if (Gpu.cpuChosen(this) || File(home, "no-gpu").exists()) return "CPU rendering (manual)"
        val saved = Kernel.lines(File(home, Gpu.DRIVER))
        val drv = if (saved.isNotEmpty()) saved[0] else ""
        val turnipMode = Gpu.TurnipMode.current(this)
        return when (drv) {
            "turnip" -> "GPU: Turnip ${if (turnipMode == Gpu.TurnipMode.SYSMEM) "Sysmem" else "Safe"} (Vulkan)"
            "panvk" -> "GPU: PanVK (Vulkan)"
            "system" -> "GPU: System Vulkan"
            else -> if (Gpu.prefersTurnipSoc()) "GPU: Turnip Sysmem (Vulkan)" else "GPU: Vulkan Auto"
        }
    }

    @Composable
    private fun HeroCard(
        active: Device,
        installed: Boolean,
        running: Boolean,
        freeBytes: Long,
        gpuBadge: String,
        wallpaper: LiveWallpaper,
        overlay: Overlay,
    ) {
        val statusText = when {
            running -> "Running"
            installed -> "Ready"
            else -> "Setup needed"
        }
        val statusColor = when {
            running -> Color(0xFF34D399)
            installed -> Color(0xFF60A5FA)
            else -> Color(0xFFFBBF24)
        }
        val gradient = Brush.linearGradient(
            listOf(Color(0xFF0F172A), Color(0xFF1E1B4B), Color(0xFF0E7490)),
        )
        Box(
            Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(28.dp))
                .background(gradient)
                .border(1.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(28.dp)),
        ) {
            if (wallpaper != LiveWallpaper.NONE) {
                LiveWallpaperSurface(wallpaper, Modifier.matchParentSize(), dimAlpha = 0.44f)
            }
            Column(
                Modifier.fillMaxWidth().padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.size(8.dp).clip(CircleShape).background(statusColor))
                    Text(statusText, style = Type.footnote, color = Color.White.copy(alpha = 0.94f))
                }
                Box(
                    Modifier.clip(RoundedCornerShape(999.dp))
                        .background(Color.White.copy(alpha = 0.15f))
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                ) {
                    Text("${formatBytes(freeBytes)} free", style = Type.footnote, color = Color.White)
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Box(
                    Modifier.size(54.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(Color.Black.copy(alpha = 0.45f))
                        .border(1.dp, Color.White.copy(alpha = 0.16f), RoundedCornerShape(16.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    Image(
                        painter = painterResource(R.drawable.ic_launcher_foreground),
                        contentDescription = "PortalOS",
                        modifier = Modifier.size(48.dp),
                    )
                }
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        "${active.system} ${active.version}",
                        style = Type.title,
                        color = Color.White,
                    )
                    Text(
                        "${active.name} · Build ${active.build}",
                        style = Type.subhead,
                        color = Color.White.copy(alpha = 0.80f),
                    )
                }
            }

            Box(
                Modifier.clip(RoundedCornerShape(999.dp))
                    .background(Color(0xFF06B6D4).copy(alpha = 0.22f))
                    .border(1.dp, Color(0xFF22D3EE).copy(alpha = 0.35f), RoundedCornerShape(999.dp))
                    .padding(horizontal = 10.dp, vertical = 5.dp),
            ) {
                Text(gpuBadge, style = Type.footnote, color = Color(0xFFCFFAFE))
            }

            val installedIos = remember(revision) {
                Device.values().filter { it.ios() && it.installed(this@PortalHubActivity) }
            }
            if (installedIos.size >= 2) {
                Text(
                    "Choose OS to Launch",
                    style = Type.footnote.copy(fontWeight = FontWeight.SemiBold),
                    color = Color.White.copy(alpha = 0.78f),
                )
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    installedIos.take(2).forEach { target ->
                        val isActiveAndRunning = running && target == active
                        val isSelected = target == active
                        HeroButton(
                            label = if (isActiveAndRunning) "Return ${target.version}" else "Start ${target.system} ${target.version}",
                            bg = if (isSelected) Color.White else Color.White.copy(alpha = 0.18f),
                            fg = if (isSelected) Color(0xFF0F172A) else Color.White,
                            modifier = Modifier.weight(1f),
                        ) {
                            launchTarget(target, active, running, overlay)
                        }
                    }
                }
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    HeroButton(
                        label = "App Store",
                        bg = Color.White.copy(alpha = 0.16f),
                        fg = Color.White,
                        modifier = Modifier.weight(1f),
                    ) {
                        startActivity(Intent(this@PortalHubActivity, IpaStoreActivity::class.java))
                    }
                    HeroButton(
                        label = "Wallpapers",
                        bg = Color.White.copy(alpha = 0.16f),
                        fg = Color.White,
                        modifier = Modifier.weight(1f),
                    ) {
                        startActivity(Intent(this@PortalHubActivity, WallpapersActivity::class.java))
                    }
                }
            } else {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    HeroButton(
                        label = when {
                            running -> "Return to iOS"
                            installed -> "Start iOS"
                            else -> "Set up"
                        },
                        bg = Color.White,
                        fg = Color(0xFF0F172A),
                        modifier = Modifier.weight(1f),
                    ) {
                        if (installed) openMain()
                        else startActivity(Intent(this@PortalHubActivity, SetupActivity::class.java))
                    }
                    HeroButton(
                        label = "App Store",
                        bg = Color.White.copy(alpha = 0.16f),
                        fg = Color.White,
                        modifier = Modifier.weight(1f),
                    ) {
                        startActivity(Intent(this@PortalHubActivity, IpaStoreActivity::class.java))
                    }
                }
            }

            if (running) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    HeroButton(
                        label = "Restart iOS",
                        bg = Color.White.copy(alpha = 0.14f),
                        fg = Color.White,
                        modifier = Modifier.weight(1f),
                    ) {
                        restartGuest()
                    }
                    HeroButton(
                        label = if (stopping) "Stopping…" else "Stop iOS",
                        bg = Color(0xFFDC2626).copy(alpha = 0.85f),
                        fg = Color.White,
                        modifier = Modifier.weight(1f),
                    ) {
                        if (stopping) return@HeroButton
                        overlay.alert(
                            "Stop ${active.system}?",
                            "This cleanly powers down ${active.system} and frees its memory.",
                            AlertButton(getString(android.R.string.cancel)),
                            AlertButton("Stop", danger = true) { stopGuest() },
                        )
                    }
                }
            }
            }
        }
    }

    @Composable
    private fun WallpaperCard(current: LiveWallpaper) {
        val palette = LocalPalette.current
        Row(
            Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(22.dp))
                .background(palette.card)
                .clickable { startActivity(Intent(this@PortalHubActivity, WallpapersActivity::class.java)) }
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Box(
                Modifier.size(width = 52.dp, height = 70.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color(0xFF090D16)),
            ) {
                LiveWallpaperSurface(if (current == LiveWallpaper.NONE) LiveWallpaper.MIDNIGHT_GT else current)
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("Live & Car Wallpapers", style = Type.callout.copy(fontWeight = FontWeight.SemiBold))
                Text(
                    "Active: ${current.title} · Midnight GT, Sunset Drift & more",
                    style = Type.footnote,
                    color = palette.secondary,
                )
            }
            Sign(Signs.Next, 18.dp, palette.secondary)
        }
    }

    @Composable
    private fun HeroButton(
        label: String,
        bg: Color,
        fg: Color,
        modifier: Modifier = Modifier,
        onClick: () -> Unit,
    ) {
        Box(
            modifier.height(44.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(bg)
                .clickable(onClick = onClick)
                .padding(horizontal = 12.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(label, style = Type.button, color = fg, maxLines = 1)
        }
    }

    @Composable
    private fun SearchField(value: String, onChange: (String) -> Unit) {
        val palette = LocalPalette.current
        Row(
            Modifier.fillMaxWidth()
                .height(46.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(palette.card)
                .padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Sign(Signs.Eye, 18.dp, palette.secondary)
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                if (value.isEmpty()) {
                    Text("Search settings, devices, performance…", style = Type.subhead, color = palette.secondary)
                }
                BasicTextField(
                    value = value,
                    onValueChange = onChange,
                    singleLine = true,
                    textStyle = TextStyle(color = palette.ink, fontSize = 15.sp),
                    cursorBrush = SolidColor(palette.tint),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (value.isNotEmpty()) {
                Text(
                    "Clear",
                    style = Type.footnote,
                    color = palette.tint,
                    modifier = Modifier.clickable { onChange("") }.padding(4.dp),
                )
            }
        }
    }

    @Composable
    private fun OsVersionTabs(selected: Int, onPick: (Int) -> Unit) {
        val palette = LocalPalette.current
        val tabs = listOf("iOS 27 (Native)", "iOS 18.7.2")
        Row(
            Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(18.dp))
                .background(palette.fill)
                .padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            tabs.forEachIndexed { idx, title ->
                val active = selected == idx
                Box(
                    Modifier.weight(1f)
                        .height(40.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(if (active) palette.card else Color.Transparent)
                        .clickable { onPick(idx) },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        title,
                        style = Type.subhead.copy(fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal),
                        color = if (active) palette.ink else palette.secondary,
                        maxLines = 1,
                    )
                }
            }
        }
    }

    @Composable
    private fun NativeDevicesSection(active: Device, overlay: Overlay) {
        val allDevices = Device.listed()
        val installedCount = allDevices.count { it.installed(this) }
        val items = allDevices.map { d ->
            val installed = d.installed(this)
            val isCurrent = d == active
            val status = when {
                isCurrent && installed -> "Active · ${d.build} · side-by-side"
                installed -> "Installed side-by-side · tap to switch"
                else -> "${formatBytes(d.downloadTotal())} · tap to install alongside"
            }
            RowItem(
                title = "${d.kind} (${d.system} ${d.version})",
                detail = status,
                icon = Tile(deviceSign(d), deviceColor(d)),
                selected = isCurrent,
                mark = if (isCurrent) Mark.OK else if (installed) Mark.OK else Mark.NEXT,
                onClick = {
                    if (isCurrent) {
                        if (installed) openMain()
                        else startActivity(Intent(this, SetupActivity::class.java))
                    } else if (DownloadService.running() || Installer.busy()) {
                        overlay.alert(
                            "Busy",
                            getString(R.string.settings_device_busy),
                            AlertButton(getString(android.R.string.ok)),
                        )
                    } else {
                        overlay.alert(
                            if (installed) "Switch to ${d.name}?" else "Install ${d.name} side by side?",
                            if (installed) "${d.system} ${d.version} is already installed alongside your other systems. PortalOS will keep every installed system safe and switch to ${d.name}."
                            else "${d.system} ${d.version} (${d.build}) installs into its own isolated folder (~${formatBytes(d.downloadTotal())} from Apple's servers). Your existing systems stay installed.",
                            AlertButton(getString(android.R.string.cancel)),
                            AlertButton(if (installed) "Switch" else "Install Alongside") {
                                Device.select(applicationContext, d)
                                changed()
                                val intent = if (installed) {
                                    Intent(this, MainActivity::class.java)
                                } else {
                                    Intent(this, SetupActivity::class.java).putExtra(SetupActivity.FIRMWARE_STEP, true)
                                }
                                startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
                                finish()
                            },
                        )
                    }
                },
            )
        }
        SectionCard(
            Section(
                header = "Side-by-Side Systems ($installedCount of ${allDevices.size} installed)",
                footer = "Every system runs natively on arm64 in its own isolated storage folder, so you can install iPhone, iPad, Mac, Watch, TV, HomeView, and Vision Pro side by side without wiping apps or data.",
                items = items,
            ),
        )
    }

    @Composable
    private fun Ios18StatusSection() {
        val active = Device.current(this)
        val d = Device.PHONE_18
        val installed = d.installed(this)
        val isCurrent = active == d
        val sha256 = "5c0d2aed5451fa1871a1b2822eeedcbc323a082d616b8453dfebb99edf5caecb"
        val status = when {
            isCurrent && installed -> "Active · 22H124 · tap to launch iOS 18.7.2"
            installed -> "Installed side-by-side · tap to switch & boot"
            else -> "${formatBytes(d.downloadTotal())} · tap to download & install alongside"
        }
        SectionCard(
            Section(
                header = "iOS 18.7.2 · iPhone XR (22H124)",
                footer = "Runs natively inside PortalOS alongside iOS 27.2.1 in its own isolated folder (files/ios18/) with hardware Vulkan/Turnip rendering via the iOS 18 Metal bundle. Your iOS 27.2.1 apps and data stay untouched.",
                items = listOf(
                    RowItem(
                        title = "${d.kind} (${d.system} ${d.version})",
                        detail = status,
                        icon = Tile(Signs.Phone, Hue.Indigo),
                        selected = isCurrent,
                        mark = if (installed) Mark.OK else Mark.NEXT,
                        onClick = {
                            if (isCurrent) {
                                if (installed) openMain()
                                else startActivity(Intent(this, SetupActivity::class.java).putExtra(SetupActivity.FIRMWARE_STEP, true))
                            } else if (DownloadService.running() || Installer.busy()) {
                                Toast.makeText(this, getString(R.string.settings_device_busy), Toast.LENGTH_SHORT).show()
                            } else {
                                Device.select(applicationContext, d)
                                changed()
                                val intent = if (installed) {
                                    Intent(this, MainActivity::class.java)
                                } else {
                                    Intent(this, SetupActivity::class.java).putExtra(SetupActivity.FIRMWARE_STEP, true)
                                }
                                startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
                                finish()
                            }
                        },
                    ),
                    NoteItem(
                        "Hardware GPU enabled (Turnip / Vulkan via iOS 18 Metal bundle, wire v3).",
                        icon = Tile(Signs.Processor, Hue.Teal),
                        mark = Mark.OK,
                    ),
                    RowItem(
                        title = "Copy iOS 18.7.2 IPSW SHA-256",
                        detail = "${sha256.take(18)}…${sha256.takeLast(12)}",
                        icon = Tile(Signs.Copy, Hue.Blue),
                        action = true,
                        onClick = {
                            val cm = getSystemService(ClipboardManager::class.java)
                            cm?.setPrimaryClip(ClipData.newPlainText("iOS 18.7.2 SHA-256", sha256))
                            Toast.makeText(this, "SHA-256 copied", Toast.LENGTH_SHORT).show()
                        },
                    ),
                ),
            ),
        )
        SectionCard(
            Section(
                header = "Other Devices (iOS 18 Era)",
                footer = "Only iPhone XR (iOS 18.7.2) is ported right now. Use the iOS 27 (Native) tab to install and run all 7 iOS 27.x systems side by side.",
                items = listOf(
                    RowItem("iPad (iPadOS 18)", "Not ported yet — use iPadOS 27.2.1", Tile(Signs.Tablet, Hue.Grey)),
                    RowItem("MacBook (macOS 15)", "Not ported yet — use macOS 27.2.1", Tile(Signs.Laptop, Hue.Grey)),
                    RowItem("Apple Watch (watchOS 11)", "Not ported yet — use watchOS 27.2", Tile(Signs.Watch, Hue.Grey)),
                    RowItem("Apple TV / HomeView / Vision", "Not ported yet — use 27.x", Tile(Signs.Tv, Hue.Grey)),
                ),
            ),
        )
    }

    @Composable
    private fun SmoothnessSection(
        current: Gpu.SmoothnessPreset?,
        gpuSummary: String,
        running: Boolean,
    ) {
        val palette = LocalPalette.current
        SectionCard(
            Section(
                header = "Performance & Smoothness",
                footer = gpuSummary + if (running) "\nRestart iOS to apply refresh-rate changes." else "",
                items = listOf(
                    CustomItem("Smoothness Presets") {
                        Column(
                            Modifier.fillMaxWidth().padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Gpu.SmoothnessPreset.values().forEach { p ->
                                val active = current == p
                                Row(
                                    Modifier.fillMaxWidth()
                                        .clip(RoundedCornerShape(16.dp))
                                        .background(if (active) Palette.Action.copy(alpha = 0.12f) else palette.fill.copy(alpha = 0.55f))
                                        .border(
                                            if (active) 1.5.dp else 0.dp,
                                            if (active) Palette.Action else Color.Transparent,
                                            RoundedCornerShape(16.dp),
                                        )
                                        .clickable {
                                            p.apply(this@PortalHubActivity)
                                            changed()
                                            Toast.makeText(
                                                this@PortalHubActivity,
                                                if (running) "${p.label} saved — restart iOS to apply" else "${p.label} applied",
                                                Toast.LENGTH_SHORT,
                                            ).show()
                                        }
                                        .padding(horizontal = 14.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Text(
                                            p.label,
                                            style = Type.callout.copy(fontWeight = FontWeight.SemiBold),
                                            color = if (active) palette.tint else palette.ink,
                                        )
                                        Text(p.detail, style = Type.footnote, color = palette.secondary)
                                    }
                                    if (active) {
                                        Sign(Signs.Check, 20.dp, palette.tint)
                                    }
                                }
                            }
                        }
                    },
                ),
            ),
        )
    }

    @Composable
    private fun QuickControlsSection(active: Device) {
        val prefs = getSharedPreferences("panel", MODE_PRIVATE)
        val lockOnExit = prefs.getBoolean(LockScreen.LOCK_PREF, true)
        val resumeMenu = prefs.getBoolean(MainActivity.RESUME_MENU_PREF, true)
        val pinScreen = prefs.getBoolean("pin-screen", true)
        val dynamicIsland = prefs.getString(Kernel.DYNAMIC_ISLAND, "off") != "off"

        SectionCard(
            Section(
                header = "Quick Controls",
                footer = "Lock on exit automatically locks iOS whenever you leave PortalOS. Resume menu shows Return to iOS, Settings, and Stop when reopening.",
                items = buildList {
                    add(SwitchItem("Lock iOS when exiting app", lockOnExit) {
                        prefs.edit().putBoolean(LockScreen.LOCK_PREF, it).apply()
                        changed()
                    })
                    add(SwitchItem("Show Resume menu on reopen", resumeMenu) {
                        prefs.edit().putBoolean(MainActivity.RESUME_MENU_PREF, it).apply()
                        changed()
                    })
                    add(SwitchItem("Pin screen & block Android gestures", pinScreen) {
                        prefs.edit().putBoolean("pin-screen", it).apply()
                        changed()
                    })
                    if (active == Device.PHONE) {
                        add(SwitchItem("Dynamic Island (extra GPU cost)", dynamicIsland) {
                            prefs.edit().putString(Kernel.DYNAMIC_ISLAND, if (it) "activities" else "off").apply()
                            changed()
                        })
                    }
                },
            ),
        )
    }

    @Composable
    private fun settingsSections(active: Device, q: String, overlay: Overlay): List<Section> {
        val aksFile = File(Kernel.home(this), "aks.passcode")

        val all = listOf(
            Section(
                header = "Device & Firmware",
                items = buildList {
                    add(RowItem(
                        getString(R.string.settings_device),
                        "${active.name} · ${active.system} ${active.version}",
                        Tile(Signs.Processor, Hue.Blue),
                        mark = Mark.NEXT,
                        onClick = { openSettingsPage("DEVICE") },
                    ))
                    add(RowItem(
                        "Remove iOS / Free Storage",
                        "Delete an installed system, its apps, and data",
                        Tile(Signs.Trash, Hue.Red),
                        danger = true,
                        mark = Mark.NEXT,
                        onClick = { confirmRemovePicker(overlay) },
                    ))
                    if (aksFile.exists()) {
                        add(RowItem(
                            "Reset iOS Software Passcode",
                            "Clears stored PIN back to unlocked on next boot",
                            Tile(Signs.Shield, Hue.Orange),
                            action = true,
                            onClick = {
                                overlay.alert(
                                    "Reset iOS Software Passcode?",
                                    "This deletes aks.passcode outside the iOS Data volume so iOS boots unlocked without a passcode.",
                                    AlertButton(getString(android.R.string.cancel)),
                                    AlertButton("Reset", danger = true) {
                                        aksFile.delete()
                                        changed()
                                        Toast.makeText(this@PortalHubActivity, "Passcode cleared", Toast.LENGTH_SHORT).show()
                                    },
                                )
                            },
                        ))
                    }
                },
            ),
            Section(
                header = "Display & Controls",
                items = buildList {
                    add(RowItem(
                        getString(R.string.settings_cat_display),
                        "Theme, scale, refresh rate, Turnip mode, lock overlay",
                        Tile(Signs.Graphics, Hue.Purple),
                        mark = Mark.NEXT,
                        onClick = { startActivity(Intent(this@PortalHubActivity, DisplayActivity::class.java)) },
                    ))
                    if (active.ios() || active == Device.MAC) {
                        add(RowItem(
                            getString(R.string.settings_cat_controls),
                            "Screen pinning, gestures, keyboard & trackpad",
                            Tile(Signs.Hand, Hue.Indigo),
                            mark = Mark.NEXT,
                            onClick = { openSettingsPage("CONTROLS") },
                        ))
                    }
                    if (active == Device.MAC) {
                        add(RowItem(
                            "Mac Desktop & External Display",
                            "Resolution cap & external monitor output",
                            Tile(Signs.Computer, Hue.Slate),
                            mark = Mark.NEXT,
                            onClick = { openSettingsPage("MAC_DESKTOP") },
                        ))
                    }
                },
            ),
            Section(
                header = "Apps & Hardware",
                items = buildList {
                    add(RowItem(
                        "PortalOS App Store",
                        "Browse & install verified open-source IPAs & AltStore feeds",
                        Tile(Signs.Download, Hue.Green),
                        mark = Mark.NEXT,
                        onClick = { startActivity(Intent(this@PortalHubActivity, IpaStoreActivity::class.java)) },
                    ))
                    if (active.supportsIpa() || active == Device.MAC) {
                        add(RowItem(
                            getString(R.string.settings_cat_apps),
                            "Packages, sideloading, tweaks & safe mode",
                            Tile(Signs.Processes, Hue.Teal),
                            mark = Mark.NEXT,
                            onClick = { openSettingsPage("APPS") },
                        ))
                    }
                    add(RowItem(
                        getString(R.string.settings_cat_hardware),
                        "Camera, microphone, cellular, location & Bluetooth",
                        Tile(Signs.Plug, Hue.Orange),
                        mark = Mark.NEXT,
                        onClick = { openSettingsPage("HARDWARE") },
                    ))
                },
            ),
            Section(
                header = "System & Support",
                items = listOf(
                    RowItem(
                        getString(R.string.settings_language),
                        "Choose PortalOS app language",
                        Tile(Signs.Keyboard, Hue.Blue),
                        mark = Mark.NEXT,
                        onClick = { openSettingsPage("LANGUAGE") },
                    ),
                    RowItem(
                        getString(R.string.settings_cat_support),
                        "Share logs ZIP, diagnostics & safe mode",
                        Tile(Signs.File, Hue.Grey),
                        mark = Mark.NEXT,
                        onClick = { openSettingsPage("SUPPORT") },
                    ),
                    RowItem(
                        getString(R.string.settings_cat_about),
                        "Updates · Licenses · Diagnostics",
                        Tile(Signs.Shield, Hue.Slate),
                        mark = Mark.NEXT,
                        onClick = { openSettingsPage("ABOUT") },
                    ),
                ),
            ),
        )

        if (q.isEmpty()) return all
        return all.mapNotNull { section ->
            val filtered = section.items.filter { item ->
                val detail = (item as? RowItem)?.detail?.toString().orEmpty()
                item.title.lowercase(Locale.ROOT).contains(q) ||
                    detail.lowercase(Locale.ROOT).contains(q)
            }
            if (filtered.isEmpty()) null else Section(filtered, header = section.header)
        }
    }

    private fun confirmRemovePicker(overlay: Overlay) {
        if (deleting) return
        if (DownloadService.running() || Installer.busy()) {
            overlay.alert("Busy", getString(R.string.settings_device_busy), AlertButton(getString(android.R.string.ok)))
            return
        }
        val installed = Device.values().filter { it.installed(this) }
        if (installed.isEmpty()) {
            Toast.makeText(this, "No installed systems to remove", Toast.LENGTH_SHORT).show()
            return
        }
        val target = installed.firstOrNull { it == Device.current(this) } ?: installed.first()
        overlay.alert(
            "Remove ${target.system} (${target.name})?",
            "This permanently deletes the installed ${target.system} system, apps, and user data to free storage.",
            AlertButton(getString(android.R.string.cancel)),
            AlertButton("Delete", danger = true) {
                deleting = true
                val app = applicationContext
                val wasCurrent = target == Device.current(app)
                thread(name = "remove-system") {
                    val ok = try {
                        Installer.between { Kernel.deleteSystem(app, target) }
                    } catch (e: Exception) {
                        false
                    }
                    runOnUiThread {
                        deleting = false
                        Toast.makeText(
                            this,
                            if (ok) "${target.system} removed" else "Could not remove all files",
                            Toast.LENGTH_LONG,
                        ).show()
                        if (wasCurrent && !target.installed(app)) {
                            startActivity(
                                Intent(app, SetupActivity::class.java)
                                    .putExtra(SetupActivity.FIRMWARE_STEP, true)
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
                            )
                            finish()
                        } else {
                            changed()
                        }
                    }
                }
            },
        )
    }

    private fun stopGuest() {
        if (stopping) return
        stopping = true
        val app = applicationContext
        LocationLink.stop(app)
        thread(name = "hub-stop") {
            Kernel.shutdownAll(app)
            runOnUiThread {
                MainActivity.closeTask()
                stopping = false
                changed()
                Toast.makeText(app, "Stopped", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun launchTarget(target: Device, active: Device, running: Boolean, overlay: Overlay) {
        if (target == active) {
            openMain()
            return
        }
        if (DownloadService.running() || Installer.busy()) {
            overlay.alert(
                "Busy",
                getString(R.string.settings_device_busy),
                AlertButton(getString(android.R.string.ok)),
            )
            return
        }
        if (running) {
            overlay.alert(
                "Switch to ${target.system} ${target.version}?",
                "${active.system} ${active.version} is currently running. PortalOS will cleanly stop it and launch ${target.system} ${target.version}.",
                AlertButton(getString(android.R.string.cancel)),
                AlertButton("Stop & Launch") {
                    if (stopping) return@AlertButton
                    stopping = true
                    val app = applicationContext
                    LocationLink.stop(app)
                    thread(name = "hub-switch-launch") {
                        Kernel.shutdownAll(app)
                        Device.select(app, target)
                        runOnUiThread {
                            stopping = false
                            changed()
                            openMain()
                        }
                    }
                },
            )
            return
        }
        Device.select(applicationContext, target)
        changed()
        openMain()
    }

    private fun openMain() {
        startActivity(
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT),
        )
    }

    private fun openSettingsPage(page: String) {
        startActivity(Intent(this, SettingsActivity::class.java).putExtra(SettingsActivity.EXTRA_PAGE, page))
    }

    private fun restartGuest() {
        val app = applicationContext
        thread(name = "hub-restart") {
            Kernel.restart(app)
            runOnUiThread {
                startActivity(
                    Intent(app, MainActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
                )
                finish()
            }
        }
    }

    private fun openUrl(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (e: Exception) {
            Toast.makeText(this, url, Toast.LENGTH_SHORT).show()
        }
    }

    private fun deviceSign(d: Device) = when (d) {
        Device.PHONE, Device.PHONE_18 -> Signs.Phone
        Device.PAD -> Signs.Tablet
        Device.MAC -> Signs.Laptop
        Device.WATCH -> Signs.Watch
        Device.TV -> Signs.Tv
        Device.HOMEVIEW -> Signs.Square
        Device.VISION -> Signs.Goggles
    }

    private fun deviceColor(d: Device) = when (d) {
        Device.PHONE -> Hue.Blue
        Device.PHONE_18 -> Hue.Indigo
        Device.PAD -> Hue.Indigo
        Device.MAC -> Hue.Slate
        Device.WATCH -> Hue.Orange
        Device.TV -> Hue.Purple
        Device.HOMEVIEW -> Hue.Teal
        Device.VISION -> Hue.Green
    }

    private fun formatBytes(n: Long): String = when {
        n >= 1_000_000_000L -> String.format(Locale.ROOT, "%.1f GB", n / 1e9)
        n >= 1_000_000L -> String.format(Locale.ROOT, "%.0f MB", n / 1e6)
        else -> String.format(Locale.ROOT, "%.0f KB", n / 1e3)
    }
}
