// SPDX-License-Identifier: GPL-3.0-or-later

package com.custom.myoslauncher

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
import com.custom.myoslauncher.ui.Text
import com.custom.myoslauncher.ui.Tile
import com.custom.myoslauncher.ui.Type
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.FileOutputStream
import java.util.Locale
import kotlin.concurrent.thread

/**
 * PortalOS Wallpaper Studio:
 * - Tab 0 ("iOS Lock Screen"): 140+ real premade animated `.tendies` wallpapers (Custom + Apple)
 *   that install directly INSIDE iOS's PosterBoard database + local `.tendies` importer!
 * - Tab 1 ("Hub & Cars"): 60 FPS animated sports car & atmospheric live wallpapers for PortalOS
 *   Hub + custom photo picker + export PNG to iOS Files ("On My iPhone").
 */
class WallpapersActivity : ScreenActivity() {
    private var tab by mutableIntStateOf(0)
    private var filter by mutableStateOf("All")
    private var search by mutableStateOf("")
    private var selected by mutableStateOf(LiveWallpaper.MIDNIGHT_GT)
    private var catalog by mutableStateOf<List<PosterTendiesInstaller.CatalogItem>>(emptyList())
    private var loadingCatalog by mutableStateOf(false)
    private var busyId by mutableStateOf<String?>(null)
    private var progressText by mutableStateOf("")

    private val pickPhoto = registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri == null) return@registerForActivityResult
        try {
            contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(LiveWallpaper.customFile(this)).use { out -> input.copyTo(out) }
            }
            selected = LiveWallpaper.CUSTOM_PHOTO
            LiveWallpaper.save(this, LiveWallpaper.CUSTOM_PHOTO)
            changed()
            Toast.makeText(this, "Custom wallpaper applied", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Toast.makeText(this, "Could not load photo", Toast.LENGTH_SHORT).show()
        }
    }

    private val pickTendies = registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri == null) return@registerForActivityResult
        TargetOsPicker.pick(this, "Import .tendies wallpaper into which iOS?", forIpa = false, onPicked = { target ->
            busyId = "import"
            val app = applicationContext
            thread(name = "import-tendies") {
                val res = try {
                    contentResolver.openInputStream(uri)?.use { input ->
                        PosterTendiesInstaller.installFromStream(app, input, target)
                    } ?: PosterTendiesInstaller.InstallResult(false, false, "Could not open file")
                } catch (e: Exception) {
                    PosterTendiesInstaller.InstallResult(false, false, "Import failed: ${e.message}")
                }
                runOnUiThread {
                    busyId = null
                    Toast.makeText(this, res.message, Toast.LENGTH_LONG).show()
                    if (res.ok && !res.appliedNow) promptRestart()
                }
            }
        })
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        selected = LiveWallpaper.current(this)
    }

    @Composable
    override fun Content() {
        LaunchedEffect(tab) {
            if (tab == 0 && catalog.isEmpty() && !loadingCatalog) {
                loadingCatalog = true
                val loaded = withContext(Dispatchers.IO) { PosterTendiesInstaller.fetchCatalog(applicationContext) }
                catalog = loaded
                loadingCatalog = false
            }
        }

        Page("Wallpapers", getString(R.string.back), ::finish) {
            val overlay = LocalOverlay.current
            Tabs(tab) { tab = it }

            if (tab == 0) {
                IosGalleryContent(overlay)
            } else {
                HubWallpapersContent()
            }
        }
    }

    @Composable
    private fun Tabs(current: Int, onPick: (Int) -> Unit) {
        val palette = LocalPalette.current
        val labels = listOf("iOS Lock Screen", "Hub & Cars")
        Row(
            Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(18.dp))
                .background(palette.fill)
                .padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            labels.forEachIndexed { idx, title ->
                val active = current == idx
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
    private fun IosGalleryContent(overlay: Overlay) {
        val palette = LocalPalette.current
        val hasDb = remember(revision) {
            TargetOsPicker.installedTargets(this, forIpa = false).any { PosterTendiesInstaller.database(this, it) != null }
        }

        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            ActionPill("Import .tendies", true, Modifier.weight(1f)) {
                if (busyId != null) return@ActionPill
                pickTendies.launch("*/*")
            }
            ActionPill("Refresh List", false, Modifier.weight(1f)) {
                if (loadingCatalog) return@ActionPill
                loadingCatalog = true
                thread(name = "wp-refresh") {
                    val loaded = PosterTendiesInstaller.fetchCatalog(applicationContext)
                    runOnUiThread {
                        catalog = loaded
                        loadingCatalog = false
                    }
                }
            }
        }

        // Search input
        Row(
            Modifier.fillMaxWidth()
                .height(44.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(palette.card)
                .padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Sign(Signs.Eye, 18.dp, palette.secondary)
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                if (search.isEmpty()) Text("Search iOS wallpapers (e.g. iPhone 18, Cipher)…", style = Type.footnote, color = palette.secondary)
                BasicTextField(
                    value = search,
                    onValueChange = { search = it },
                    singleLine = true,
                    textStyle = TextStyle(color = palette.ink, fontSize = 15.sp),
                    cursorBrush = SolidColor(palette.tint),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (search.isNotEmpty()) {
                Text("Clear", style = Type.footnote, color = palette.tint, modifier = Modifier.clickable { search = "" })
            }
        }

        // Category pills
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("All", "Custom", "Apple").forEach { cat ->
                val active = filter == cat
                Box(
                    Modifier.clip(RoundedCornerShape(999.dp))
                        .background(if (active) Palette.Action else palette.card)
                        .clickable { filter = cat }
                        .padding(horizontal = 14.dp, vertical = 7.dp),
                ) {
                    Text(cat, style = Type.footnote.copy(fontWeight = FontWeight.SemiBold), color = if (active) Color.White else palette.ink)
                }
            }
        }

        if (!hasDb) {
            SectionCard(
                Section(
                    items = listOf(
                        NoteItem(
                            "Open iOS at least once so PosterBoard creates its database, then apply any wallpaper below right into iOS's Lock Screen.",
                            icon = Tile(Signs.Phone, Hue.Orange),
                            mark = Mark.WARNING,
                        ),
                    ),
                ),
            )
        }

        val q = search.trim().lowercase(Locale.ROOT)
        val filtered = catalog.filter { item ->
            (filter == "All" || item.category == filter) &&
                (q.isEmpty() || item.name.lowercase(Locale.ROOT).contains(q) ||
                    item.author.lowercase(Locale.ROOT).contains(q) ||
                    item.description.lowercase(Locale.ROOT).contains(q))
        }

        if (loadingCatalog) {
            SectionCard(
                Section(items = listOf(NoteItem("Loading premade animated iOS wallpapers…", icon = Tile(Signs.Download, Hue.Blue), mark = Mark.BUSY))),
            )
        } else if (filtered.isEmpty()) {
            SectionCard(
                Section(items = listOf(NoteItem("No matching wallpapers found. Check your connection or tap Refresh List.", icon = Tile(Signs.Warning, Hue.Orange)))),
            )
        } else {
            SectionCard(
                Section(
                    header = "Premade iOS Wallpapers (${filtered.size})",
                    footer = "Installs real animated .tendies packages directly into iOS PosterBoard (Lock Screen & Home Screen).",
                    items = filtered.take(60).map { item ->
                        val isBusy = busyId == item.id
                        val detail = when {
                            isBusy && progressText.isNotEmpty() -> progressText
                            isBusy -> "Downloading…"
                            item.description.isNotEmpty() -> "${item.category} · ${item.author} — ${item.description}"
                            else -> "${item.category} · ${item.author}"
                        }
                        RowItem(
                            title = item.name,
                            detail = detail,
                            icon = Tile(if (item.category == "Apple") Signs.Phone else Signs.Download, if (item.category == "Apple") Hue.Blue else Hue.Purple),
                            mark = if (isBusy) Mark.BUSY else Mark.NEXT,
                            onClick = {
                                if (busyId != null) return@RowItem
                                TargetOsPicker.pick(
                                    this@WallpapersActivity,
                                    "Add \"${item.name}\" to which iOS?",
                                    forIpa = false,
                                    onPicked = { target ->
                                        overlay.alert(
                                            "Install \"${item.name}\" into ${target.system} ${target.version}?",
                                            "This downloads the animated .tendies wallpaper and installs it directly onto ${target.system} ${target.version}'s Lock Screen & Home Screen.",
                                            AlertButton(getString(android.R.string.cancel)),
                                            AlertButton("Install") { startDownloadInstall(item, target, overlay) },
                                        )
                                    },
                                )
                            },
                        )
                    },
                ),
            )
        }
    }

    private fun startDownloadInstall(item: PosterTendiesInstaller.CatalogItem, target: Device, overlay: Overlay) {
        busyId = item.id
        progressText = "Starting download…"
        val app = applicationContext
        thread(name = "dl-tendies") {
            val res = PosterTendiesInstaller.downloadAndInstall(app, item, target) { got, total ->
                val txt = if (total > 0) "Downloading ${got * 100 / total}%…" else "Downloading ${got / 1024} KB…"
                runOnUiThread { progressText = txt }
            }
            runOnUiThread {
                busyId = null
                progressText = ""
                if (res.ok && !res.appliedNow) {
                    overlay.alert(
                        "Wallpaper Ready",
                        "\"${item.name}\" is saved for ${target.system} ${target.version} and will apply directly onto its Lock Screen when restarted.",
                        AlertButton("Later"),
                        AlertButton("Restart iOS") { restartGuest() },
                    )
                } else {
                    Toast.makeText(this, res.message, Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun promptRestart() {
        Toast.makeText(this, "Wallpaper saved — restart iOS to see it on the Lock Screen", Toast.LENGTH_LONG).show()
    }

    private fun restartGuest() {
        val app = applicationContext
        thread(name = "wp-restart") {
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

    @Composable
    private fun HubWallpapersContent() {
        val preview = remember(revision, selected) { selected }
        val hasAnyIos = remember(revision) { TargetOsPicker.installedTargets(this, forIpa = false).isNotEmpty() }

        Box(
            Modifier.fillMaxWidth()
                .height(220.dp)
                .clip(RoundedCornerShape(28.dp))
                .background(Color(0xFF090D16))
                .border(1.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(28.dp)),
        ) {
            LiveWallpaperSurface(preview)
            Column(
                Modifier.align(Alignment.BottomStart)
                    .fillMaxWidth()
                    .background(Color.Black.copy(alpha = 0.42f))
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(preview.title, style = Type.headline, color = Color.White)
                Text(preview.subtitle, style = Type.footnote, color = Color.White.copy(alpha = 0.85f))
            }
        }

        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            ActionPill("Pick Photo", false, Modifier.weight(1f)) { pickPhoto.launch("image/*") }
            ActionPill("Send to iOS Files", true, Modifier.weight(1f)) {
                if (!hasAnyIos) {
                    Toast.makeText(this@WallpapersActivity, "Install iOS first to export into Files", Toast.LENGTH_SHORT).show()
                } else {
                    TargetOsPicker.pick(
                        this@WallpapersActivity,
                        "Send wallpaper to which iOS?",
                        forIpa = false,
                        onPicked = { target ->
                            val app = applicationContext
                            val wp = preview
                            thread(name = "export-wp") {
                                val file = try { LiveWallpaper.exportToIosFiles(app, wp, target) } catch (e: Exception) { null }
                                runOnUiThread {
                                    Toast.makeText(
                                        this@WallpapersActivity,
                                        if (file != null) "Saved to ${target.system} ${target.version} Files → ${file.name}"
                                        else "Open ${target.system} ${target.version} Files once first, then retry",
                                        Toast.LENGTH_LONG,
                                    ).show()
                                }
                            }
                        },
                    )
                }
            }
        }

        WallpaperGroup("Sports Cars", listOf(LiveWallpaper.MIDNIGHT_GT, LiveWallpaper.SUNSET_DRIFT, LiveWallpaper.HYPERTRACK))
        WallpaperGroup("Fun & Atmospheric", listOf(LiveWallpaper.AURORA_FLOW, LiveWallpaper.PORTAL_PULSE, LiveWallpaper.NEON_RAIN, LiveWallpaper.SOLAR_LAVA))
        WallpaperGroup("Classic & Custom", listOf(LiveWallpaper.NONE, LiveWallpaper.CUSTOM_PHOTO))
    }

    @Composable
    private fun ActionPill(label: String, primary: Boolean, modifier: Modifier, onClick: () -> Unit) {
        val palette = LocalPalette.current
        Box(
            modifier.height(44.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(if (primary) Palette.Action else palette.card)
                .clickable(onClick = onClick)
                .padding(horizontal = 12.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(label, style = Type.button, color = if (primary) Color.White else palette.ink, maxLines = 1)
        }
    }

    @Composable
    private fun WallpaperGroup(header: String, items: List<LiveWallpaper>) {
        val palette = LocalPalette.current
        SectionCard(
            Section(
                header = header,
                items = listOf(
                    CustomItem(header) {
                        Column(
                            Modifier.fillMaxWidth().padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            items.forEach { w ->
                                val active = selected == w
                                Row(
                                    Modifier.fillMaxWidth()
                                        .clip(RoundedCornerShape(18.dp))
                                        .background(if (active) Palette.Action.copy(alpha = 0.14f) else palette.fill.copy(alpha = 0.45f))
                                        .border(
                                            if (active) 1.5.dp else 0.dp,
                                            if (active) Palette.Action else Color.Transparent,
                                            RoundedCornerShape(18.dp),
                                        )
                                        .clickable {
                                            if (w == LiveWallpaper.CUSTOM_PHOTO && !LiveWallpaper.customFile(this@WallpapersActivity).isFile) {
                                                pickPhoto.launch("image/*")
                                                return@clickable
                                            }
                                            selected = w
                                            LiveWallpaper.save(this@WallpapersActivity, w)
                                            changed()
                                            Toast.makeText(this@WallpapersActivity, "${w.title} applied", Toast.LENGTH_SHORT).show()
                                        }
                                        .padding(10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    Box(
                                        Modifier.size(width = 56.dp, height = 84.dp)
                                            .clip(RoundedCornerShape(12.dp))
                                            .background(Color(0xFF090D16)),
                                    ) {
                                        if (w != LiveWallpaper.NONE) LiveWallpaperSurface(w)
                                    }
                                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Text(
                                            w.title,
                                            style = Type.callout.copy(fontWeight = FontWeight.SemiBold),
                                            color = if (active) palette.tint else palette.ink,
                                        )
                                        Text(w.subtitle, style = Type.footnote, color = palette.secondary)
                                    }
                                    if (active) Sign(Signs.Check, 20.dp, palette.tint)
                                }
                            }
                        }
                    },
                ),
            ),
        )
    }
}
