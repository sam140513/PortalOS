// SPDX-License-Identifier: GPL-3.0-or-later

package com.custom.myoslauncher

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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.custom.myoslauncher.ui.LocalPalette
import com.custom.myoslauncher.ui.Page
import com.custom.myoslauncher.ui.Palette
import com.custom.myoslauncher.ui.Section
import com.custom.myoslauncher.ui.SectionCard
import com.custom.myoslauncher.ui.Sign
import com.custom.myoslauncher.ui.Signs
import com.custom.myoslauncher.ui.Text
import com.custom.myoslauncher.ui.Type
import com.custom.myoslauncher.ui.CustomItem
import java.io.FileOutputStream
import kotlin.concurrent.thread

/**
 * PortalOS Live Wallpaper Studio:
 * - Animated sports car wallpapers (Midnight GT, Sunset Drift, Hypertrack)
 * - Fun atmospheric live wallpapers (Aurora Flow, Portal Pulse, Neon Rain, Solar Lava)
 * - Pick your own photo from device storage
 * - 1-tap Export to iOS Files ("On My iPhone") so you can also set it inside iOS Settings
 */
class WallpapersActivity : ScreenActivity() {
    private var selected by mutableStateOf(LiveWallpaper.MIDNIGHT_GT)

    private val pickPhoto = registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri == null) return@registerForActivityResult
        try {
            contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(LiveWallpaper.customFile(this)).use { out ->
                    input.copyTo(out)
                }
            }
            selected = LiveWallpaper.CUSTOM_PHOTO
            LiveWallpaper.save(this, LiveWallpaper.CUSTOM_PHOTO)
            changed()
            Toast.makeText(this, "Custom wallpaper applied", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Toast.makeText(this, "Could not load photo", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        selected = LiveWallpaper.current(this)
    }

    @Composable
    override fun Content() {
        val preview = remember(revision, selected) { selected }
        val installedIos = remember(revision) { Device.current(this).ios() && Device.current(this).installed(this) }

        Page("Live Wallpapers", getString(R.string.back), ::finish) {
            // Big live animated preview card
            Box(
                Modifier.fillMaxWidth()
                    .height(250.dp)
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

            // Action row
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                ActionPill("Pick Photo", false, Modifier.weight(1f)) {
                    pickPhoto.launch("image/*")
                }
                ActionPill("Send to iOS Files", true, Modifier.weight(1f)) {
                    if (!installedIos) {
                        Toast.makeText(this@WallpapersActivity, "Install iOS first to export into Files", Toast.LENGTH_SHORT).show()
                    } else {
                        val app = applicationContext
                        val wp = preview
                        thread(name = "export-wp") {
                            val file = try { LiveWallpaper.exportToIosFiles(app, wp) } catch (e: Exception) { null }
                            runOnUiThread {
                                Toast.makeText(
                                    this@WallpapersActivity,
                                    if (file != null) "Saved to On My iPhone → ${file.name}" else "Open iOS Files once first, then retry",
                                    Toast.LENGTH_LONG,
                                ).show()
                            }
                        }
                    }
                }
            }

            WallpaperGroup("Sports Cars", listOf(LiveWallpaper.MIDNIGHT_GT, LiveWallpaper.SUNSET_DRIFT, LiveWallpaper.HYPERTRACK))
            WallpaperGroup("Fun & Atmospheric", listOf(LiveWallpaper.AURORA_FLOW, LiveWallpaper.PORTAL_PULSE, LiveWallpaper.NEON_RAIN, LiveWallpaper.SOLAR_LAVA))
            WallpaperGroup("Classic & Custom", listOf(LiveWallpaper.NONE, LiveWallpaper.CUSTOM_PHOTO))

            SectionCard(
                Section(
                    header = "Where it shows",
                    items = listOf(
                        com.custom.myoslauncher.ui.NoteItem(
                            "Live wallpapers animate at 60 FPS inside PortalOS Hub and behind dialogs. To use one inside iOS's own Home/Lock Screen, tap \"Send to iOS Files\" and pick it in iOS Photos / Settings → Wallpaper.",
                            icon = com.custom.myoslauncher.ui.Tile(Signs.Eye, com.custom.myoslauncher.ui.Hue.Blue),
                        ),
                    ),
                ),
            )
        }
    }

    @Composable
    private fun ActionPill(label: String, primary: Boolean, modifier: Modifier, onClick: () -> Unit) {
        val palette = LocalPalette.current
        Box(
            modifier.height(46.dp)
                .clip(RoundedCornerShape(15.dp))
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
                                        if (w != LiveWallpaper.NONE) {
                                            LiveWallpaperSurface(w)
                                        }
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
