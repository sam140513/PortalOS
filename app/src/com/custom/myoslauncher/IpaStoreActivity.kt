// SPDX-License-Identifier: GPL-3.0-or-later

package com.custom.myoslauncher

import android.content.Context
import android.os.Bundle
import android.text.InputType
import android.widget.EditText
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.custom.myoslauncher.ui.CustomItem
import com.custom.myoslauncher.ui.Hue
import com.custom.myoslauncher.ui.LocalPalette
import com.custom.myoslauncher.ui.Page
import com.custom.myoslauncher.ui.Palette
import com.custom.myoslauncher.ui.Section
import com.custom.myoslauncher.ui.SectionCard
import com.custom.myoslauncher.ui.Text
import com.custom.myoslauncher.ui.Type
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * Built-in open-source IPA App Store for PortalOS.
 *
 * Fetches verified, unencrypted open-source iOS releases directly from official GitHub
 * repositories (with verified fallback URLs), and lets users add custom AltStore/SideStore
 * source.json feeds or direct https://… .ipa URLs. Downloads stream directly to cache
 * and hand off to Installer.installFromStore() for real installation into iOS.
 */
class IpaStoreActivity : ScreenActivity() {
    data class StoreApp(
        val id: String,
        val name: String,
        val developer: String,
        val category: String,
        val description: String,
        val version: String,
        val sizeBytes: Long,
        val downloadUrl: String,
        val githubRepo: String? = null,
        val assetFilter: String? = null,
        val accent: Color = Hue.Blue,
        val custom: Boolean = false,
    )

    private var catalog by mutableStateOf(BUILTIN_APPS)
    private var selectedCategory by mutableStateOf("All")
    private var query by mutableStateOf("")
    private var refreshing by mutableStateOf(false)
    private var activeDownloadId by mutableStateOf<String?>(null)
    private var downloadProgress by mutableFloatStateOf(0f)
    private var downloadStatus by mutableStateOf("")
    private var installingId by mutableStateOf<String?>(null)
    private var customSources by mutableStateOf<List<String>>(emptyList())
    private val cancelFlag = AtomicBoolean(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        customSources = loadSources(this)
        val savedCustomApps = loadDirectApps(this)
        if (savedCustomApps.isNotEmpty()) {
            catalog = BUILTIN_APPS + savedCustomApps
        }
    }

    @Composable
    override fun Content() {
        LaunchedEffect(Unit) {
            refreshCatalog()
        }
        val palette = LocalPalette.current
        val categories = listOf("All", "Games", "Tools", "Reading", "Custom")
        val filtered = catalog.filter { app ->
            val catOk = selectedCategory == "All" || app.category.equals(selectedCategory, ignoreCase = true) ||
                (selectedCategory == "Custom" && app.custom)
            val q = query.trim().lowercase(Locale.ROOT)
            val qOk = q.isEmpty() || app.name.lowercase(Locale.ROOT).contains(q) ||
                app.description.lowercase(Locale.ROOT).contains(q) ||
                app.developer.lowercase(Locale.ROOT).contains(q)
            catOk && qOk
        }

        Page(
            title = getString(R.string.ipa_store_title),
            back = getString(R.string.back),
            onBack = ::finish,
        ) {
            // Controls row: Search + Add URL/Source + Refresh
            SectionCard(
                Section(
                    footer = getString(R.string.ipa_store_disclaimer),
                    items = listOf(
                        CustomItem("store-actions") {
                            Column(
                                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Row(
                                    Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    StoreChip(
                                        label = "+ Add URL / Source",
                                        filled = true,
                                        color = Palette.Action,
                                        onClick = { showAddDialog() },
                                    )
                                    StoreChip(
                                        label = if (query.isEmpty()) "Search" else "Filter: $query",
                                        filled = false,
                                        color = palette.fill,
                                        onClick = { showSearchDialog() },
                                    )
                                    StoreChip(
                                        label = if (refreshing) "Updating…" else "Refresh",
                                        filled = false,
                                        color = palette.fill,
                                        onClick = { if (!refreshing) triggerRefresh() },
                                    )
                                }
                                Row(
                                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    categories.forEach { cat ->
                                        val selected = cat == selectedCategory
                                        StoreChip(
                                            label = cat,
                                            filled = selected,
                                            color = if (selected) Hue.Indigo else palette.fill,
                                            onClick = { selectedCategory = cat },
                                        )
                                    }
                                }
                            }
                        },
                    ),
                ),
            )

            // App list
            if (filtered.isEmpty()) {
                SectionCard(
                    Section(
                        items = listOf(
                            CustomItem("empty") {
                                Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                                    Text("No matching apps in this category.", style = Type.subhead, color = palette.secondary)
                                }
                            },
                        ),
                    ),
                )
            } else {
                SectionCard(
                    Section(
                        header = "${filtered.size} apps available",
                        items = filtered.map { app ->
                            CustomItem(app.name) { AppRow(app) }
                        },
                    ),
                )
            }

            if (customSources.isNotEmpty()) {
                SectionCard(
                    Section(
                        header = "Custom Sources (${customSources.size})",
                        items = customSources.map { src ->
                            CustomItem(src) {
                                Row(
                                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Text(src, Modifier.weight(1f), Type.footnote, palette.secondary)
                                    Text(
                                        "Remove",
                                        Modifier.clickable {
                                            customSources = customSources.filterNot { it == src }
                                            saveSources(this@IpaStoreActivity, customSources)
                                            triggerRefresh()
                                        }.padding(horizontal = 6.dp, vertical = 4.dp),
                                        Type.footnote.copy(fontWeight = FontWeight.SemiBold),
                                        palette.danger,
                                    )
                                }
                            }
                        },
                    ),
                )
            }
        }
    }

    @Composable
    private fun StoreChip(label: String, filled: Boolean, color: Color, onClick: () -> Unit) {
        val palette = LocalPalette.current
        Box(
            Modifier.clip(RoundedCornerShape(10.dp))
                .background(color)
                .clickable(onClick = onClick)
                .padding(horizontal = 12.dp, vertical = 7.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                label,
                style = Type.footnote.copy(fontWeight = FontWeight.SemiBold),
                color = if (filled) Color.White else palette.ink,
            )
        }
    }

    @Composable
    private fun AppRow(app: StoreApp) {
        val palette = LocalPalette.current
        val isDownloading = activeDownloadId == app.id
        val isInstalling = installingId == app.id
        val busyOther = (activeDownloadId != null && !isDownloading) || (installingId != null && !isInstalling)
        val sizeStr = if (app.sizeBytes > 0) Setup.bytes(app.sizeBytes) else "IPA"

        Column(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    Modifier.size(46.dp).clip(RoundedCornerShape(12.dp)).background(app.accent),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        app.name.take(2).uppercase(Locale.ROOT),
                        style = Type.headline.copy(fontSize = 15.sp, fontWeight = FontWeight.Bold),
                        color = Color.White,
                    )
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(app.name, style = Type.headline, color = palette.ink)
                    Text("${app.developer} · v${app.version} · $sizeStr", style = Type.footnote, color = palette.secondary)
                    Text(app.description, style = Type.footnote, color = palette.secondary)
                }
                Box(
                    Modifier.clip(RoundedCornerShape(16.dp))
                        .background(
                            when {
                                isDownloading -> palette.danger
                                isInstalling -> palette.fill
                                busyOther -> palette.fill
                                else -> Palette.Action
                            },
                        )
                        .clickable(enabled = !busyOther && !isInstalling) {
                            if (isDownloading) cancelFlag.set(true)
                            else startDownloadAndInstall(app)
                        }
                        .padding(horizontal = 14.dp, vertical = 7.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        when {
                            isDownloading -> "Cancel"
                            isInstalling -> "Installing"
                            else -> "GET"
                        },
                        style = Type.footnote.copy(fontWeight = FontWeight.Bold),
                        color = if (busyOther || isInstalling) palette.secondary else Color.White,
                    )
                }
            }
            if (isDownloading || isInstalling) {
                Box(Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)).background(palette.fill)) {
                    val frac = if (isInstalling) 1f else downloadProgress.coerceIn(0.03f, 1f)
                    Box(Modifier.fillMaxWidth(frac).fillMaxHeight().background(if (isInstalling) palette.ok else Palette.Action))
                }
                if (downloadStatus.isNotEmpty()) {
                    Text(downloadStatus, style = Type.footnote, color = palette.secondary)
                }
            }
        }
    }

    private fun triggerRefresh() {
        thread(name = "ipa-store-refresh") {
            refreshCatalogSync()
        }
    }

    private suspend fun refreshCatalog() = withContext(Dispatchers.IO) {
        refreshCatalogSync()
    }

    private fun refreshCatalogSync() {
        runOnUiThread { refreshing = true }
        val updated = BUILTIN_APPS.map { app ->
            if (app.githubRepo == null) app
            else fetchLatestGithubRelease(app) ?: app
        }.toMutableList()

        // Append user-added direct IPA links
        updated.addAll(loadDirectApps(this))

        // Fetch AltStore/SideStore-compatible source.json repositories
        for (sourceUrl in loadSources(this)) {
            updated.addAll(fetchAltStoreSource(sourceUrl))
        }

        runOnUiThread {
            catalog = updated
            refreshing = false
        }
    }

    private fun fetchLatestGithubRelease(app: StoreApp): StoreApp? {
        return try {
            val conn = (URL("https://api.github.com/repos/${app.githubRepo}/releases/latest").openConnection() as HttpURLConnection).apply {
                connectTimeout = 7000
                readTimeout = 7000
                setRequestProperty("User-Agent", "PortalOS-AppStore")
                setRequestProperty("Accept", "application/vnd.github+json")
            }
            if (conn.responseCode != 200) return null
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            val json = JSONObject(body)
            val tag = json.optString("tag_name", app.version).removePrefix("v")
            val assets = json.optJSONArray("assets") ?: return null
            var matchUrl: String? = null
            var matchSize = app.sizeBytes
            for (i in 0 until assets.length()) {
                val a = assets.getJSONObject(i)
                val name = a.optString("name", "")
                if (!name.endsWith(".ipa", ignoreCase = true) && !name.endsWith(".tipa", ignoreCase = true)) continue
                val filter = app.assetFilter
                if (filter == null || name.equals(filter, ignoreCase = true) || name.contains(filter, ignoreCase = true)) {
                    matchUrl = a.optString("browser_download_url", null)
                    matchSize = a.optLong("size", app.sizeBytes)
                    if (filter == null || name.equals(filter, ignoreCase = true)) break
                }
            }
            if (matchUrl.isNullOrEmpty()) null
            else app.copy(version = tag, sizeBytes = matchSize, downloadUrl = matchUrl)
        } catch (_: Exception) {
            null
        }
    }

    private fun fetchAltStoreSource(sourceUrl: String): List<StoreApp> {
        val out = mutableListOf<StoreApp>()
        try {
            val conn = (URL(sourceUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = 9000
                readTimeout = 10000
                setRequestProperty("User-Agent", "PortalOS-AppStore")
            }
            if (conn.responseCode != 200) return out
            val json = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
            val apps = json.optJSONArray("apps") ?: return out
            for (i in 0 until minOf(apps.length(), 80)) {
                val a = apps.optJSONObject(i) ?: continue
                val name = a.optString("name", "").ifEmpty { continue }
                val dev = a.optString("developerName", "External Source")
                val desc = a.optString("subtitle", a.optString("localizedDescription", "From custom repository")).take(120)
                var url = a.optString("downloadURL", "")
                var ver = a.optString("version", "latest")
                var size = a.optLong("size", 0L)
                val versions = a.optJSONArray("versions")
                if (versions != null && versions.length() > 0) {
                    val v0 = versions.optJSONObject(0)
                    if (v0 != null) {
                        val vUrl = v0.optString("downloadURL", "")
                        if (vUrl.isNotEmpty()) url = vUrl
                        ver = v0.optString("version", ver)
                        size = v0.optLong("size", size)
                    }
                }
                if (url.startsWith("https://") || url.startsWith("http://")) {
                    out += StoreApp(
                        id = "src:$sourceUrl:$i:$name",
                        name = name,
                        developer = dev,
                        category = "Custom",
                        description = desc,
                        version = ver,
                        sizeBytes = size,
                        downloadUrl = url,
                        accent = Hue.Teal,
                        custom = true,
                    )
                }
            }
        } catch (_: Exception) {
        }
        return out
    }

    private fun startDownloadAndInstall(app: StoreApp) {
        val targets = TargetOsPicker.installedTargets(this, forIpa = true)
        if (targets.isEmpty()) {
            Toast.makeText(this, R.string.ipa_no_ios, Toast.LENGTH_LONG).show()
            return
        }
        TargetOsPicker.pick(
            this,
            "Install ${app.name} into which OS?",
            forIpa = true,
            onPicked = { targetOs ->
                downloadAndInstallTo(app, targetOs)
            },
        )
    }

    private fun downloadAndInstallTo(app: StoreApp, targetOs: Device) {
        cancelFlag.set(false)
        activeDownloadId = app.id
        downloadProgress = 0f
        downloadStatus = "Connecting…"

        thread(name = "ipa-store-dl") {
            val dir = File(cacheDir, "store").apply { mkdirs() }
            val safeName = app.name.replace(Regex("[^A-Za-z0-9._-]"), "_") + ".ipa"
            val target = File(dir, safeName)
            try {
                val url = resolveRedirects(app.downloadUrl)
                val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 15000
                    readTimeout = 30000
                    instanceFollowRedirects = true
                    setRequestProperty("User-Agent", "PortalOS-AppStore")
                }
                if (conn.responseCode !in 200..299) {
                    throw java.io.IOException("HTTP ${conn.responseCode}")
                }
                val total = conn.contentLengthLong.takeIf { it > 0 } ?: app.sizeBytes
                BufferedInputStream(conn.inputStream).use { input ->
                    FileOutputStream(target).use { out ->
                        val buf = ByteArray(64 * 1024)
                        var done = 0L
                        var lastUi = 0L
                        while (true) {
                            if (cancelFlag.get()) {
                                target.delete()
                                runOnUiThread {
                                    activeDownloadId = null
                                    downloadStatus = ""
                                    Toast.makeText(this@IpaStoreActivity, "Download cancelled", Toast.LENGTH_SHORT).show()
                                }
                                return@thread
                            }
                            val n = input.read(buf)
                            if (n <= 0) break
                            out.write(buf, 0, n)
                            done += n
                            val now = System.currentTimeMillis()
                            if (now - lastUi > 120) {
                                lastUi = now
                                val p = if (total > 0) done.toFloat() / total else 0.1f
                                val msg = if (total > 0) {
                                    "Downloading ${Setup.bytes(done)} / ${Setup.bytes(total)} (${(p * 100).toInt()}%)"
                                } else {
                                    "Downloading ${Setup.bytes(done)}…"
                                }
                                runOnUiThread {
                                    downloadProgress = p
                                    downloadStatus = msg
                                }
                            }
                        }
                    }
                }
                // Verify ZIP magic bytes ("PK") before passing to Installer.
                val magic = ByteArray(2)
                FileInputStream(target).use { it.read(magic) }
                if (magic[0] != 'P'.code.toByte() || magic[1] != 'K'.code.toByte()) {
                    target.delete()
                    throw java.io.IOException("Downloaded file is not a valid IPA/ZIP archive")
                }

                runOnUiThread {
                    activeDownloadId = null
                    installingId = app.id
                    downloadStatus = "Unpacking into ${targetOs.system} ${targetOs.version}…"
                }
                Installer.installFromStore(this@IpaStoreActivity, target, safeName, targetOs) {
                    installingId = null
                    downloadStatus = ""
                }
            } catch (e: Exception) {
                target.delete()
                runOnUiThread {
                    activeDownloadId = null
                    installingId = null
                    downloadStatus = ""
                    Toast.makeText(
                        this@IpaStoreActivity,
                        "Download failed: ${e.message ?: "network error"}",
                        Toast.LENGTH_LONG,
                    ).show()
                }
            }
        }
    }

    private fun resolveRedirects(startUrl: String): String {
        var current = startUrl
        repeat(6) {
            val conn = (URL(current).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                requestMethod = "HEAD"
                connectTimeout = 10000
                readTimeout = 10000
                setRequestProperty("User-Agent", "PortalOS-AppStore")
            }
            val code = conn.responseCode
            val loc = conn.getHeaderField("Location")
            conn.disconnect()
            if (code in 301..308 && !loc.isNullOrEmpty()) {
                current = URL(URL(current), loc).toString()
            } else {
                return current
            }
        }
        return current
    }

    private fun showAddDialog() {
        val input = EditText(this).apply {
            hint = "https://example.com/app.ipa or source.json"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setSingleLine(true)
        }
        Dialogs.builder(this)
            .setTitle("Add Direct IPA or Source Repo")
            .setMessage("Paste a direct https://…/*.ipa link OR an AltStore/SideStore source.json URL:")
            .setView(input)
            .setPositiveButton("Add") { _, _ ->
                val url = input.text.toString().trim()
                if (!url.startsWith("https://") && !url.startsWith("http://")) {
                    Toast.makeText(this, "Enter a valid http(s):// URL", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                if (url.substringBefore('?').endsWith(".ipa", ignoreCase = true) ||
                    url.substringBefore('?').endsWith(".tipa", ignoreCase = true)
                ) {
                    val fileName = url.substringBefore('?').substringAfterLast('/')
                        .removeSuffix(".ipa").removeSuffix(".tipa").ifEmpty { "Custom App" }
                    val app = StoreApp(
                        id = "direct:$url",
                        name = fileName,
                        developer = URL(url).host ?: "Direct URL",
                        category = "Custom",
                        description = url,
                        version = "custom",
                        sizeBytes = 0L,
                        downloadUrl = url,
                        accent = Hue.Orange,
                        custom = true,
                    )
                    val list = loadDirectApps(this).toMutableList()
                    list.removeAll { it.id == app.id }
                    list.add(app)
                    saveDirectApps(this, list)
                    catalog = catalog.filterNot { it.id == app.id } + app
                    selectedCategory = "Custom"
                    Toast.makeText(this, "Added $fileName", Toast.LENGTH_SHORT).show()
                } else {
                    val next = (customSources + url).distinct()
                    customSources = next
                    saveSources(this, next)
                    selectedCategory = "Custom"
                    triggerRefresh()
                    Toast.makeText(this, "Fetching source repository…", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showSearchDialog() {
        val input = EditText(this).apply {
            setText(query)
            hint = "App name, developer, or category"
            setSingleLine(true)
        }
        Dialogs.builder(this)
            .setTitle("Search App Store")
            .setView(input)
            .setPositiveButton("Apply") { _, _ -> query = input.text.toString().trim() }
            .setNegativeButton("Clear") { _, _ -> query = "" }
            .show()
    }

    companion object {
        private const val PREFS = "ipa_store"
        private const val KEY_SOURCES = "sources_json"
        private const val KEY_DIRECT = "direct_apps_json"

        private fun loadSources(c: Context): List<String> = try {
            val arr = JSONArray(c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_SOURCES, "[]"))
            (0 until arr.length()).map { arr.getString(it) }
        } catch (_: Exception) {
            emptyList()
        }

        private fun saveSources(c: Context, list: List<String>) {
            val arr = JSONArray()
            list.forEach { arr.put(it) }
            c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_SOURCES, arr.toString()).apply()
        }

        private fun loadDirectApps(c: Context): List<StoreApp> = try {
            val arr = JSONArray(c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_DIRECT, "[]"))
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                StoreApp(
                    id = o.getString("id"),
                    name = o.getString("name"),
                    developer = o.optString("developer", "Direct URL"),
                    category = "Custom",
                    description = o.optString("url", ""),
                    version = "custom",
                    sizeBytes = 0L,
                    downloadUrl = o.getString("url"),
                    accent = Hue.Orange,
                    custom = true,
                )
            }
        } catch (_: Exception) {
            emptyList()
        }

        private fun saveDirectApps(c: Context, list: List<StoreApp>) {
            val arr = JSONArray()
            list.forEach {
                arr.put(
                    JSONObject()
                        .put("id", it.id)
                        .put("name", it.name)
                        .put("developer", it.developer)
                        .put("url", it.downloadUrl),
                )
            }
            c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_DIRECT, arr.toString()).apply()
        }

        // Verified live unencrypted open-source releases (fetched live from GitHub Releases API when online).
        private val BUILTIN_APPS = listOf(
            StoreApp(
                id = "delta",
                name = "Delta",
                developer = "Riley Testut",
                category = "Games",
                description = "All-in-one classic Nintendo emulator (NES, SNES, N64, GB, GBA, DS).",
                version = "1.6",
                sizeBytes = 87_765_811L,
                downloadUrl = "https://github.com/rileytestut/Delta/releases/download/v1.6/Delta_1_6.ipa",
                githubRepo = "rileytestut/Delta",
                accent = Hue.Indigo,
            ),
            StoreApp(
                id = "ppsspp",
                name = "PPSSPP",
                developer = "Henrik Rydgård",
                category = "Games",
                description = "Fast open-source PSP emulator with hardware graphics.",
                version = "2.0.2",
                sizeBytes = 20_552_089L,
                downloadUrl = "https://github.com/hrydgard/ppsspp/releases/download/v2.0.2/PPSSPP-iOS-v2.0.2.ipa",
                githubRepo = "hrydgard/ppsspp",
                assetFilter = "PPSSPP-iOS",
                accent = Hue.Blue,
            ),
            StoreApp(
                id = "pojav",
                name = "PojavLauncher",
                developer = "PojavLauncherTeam",
                category = "Games",
                description = "Open-source Minecraft: Java Edition launcher for iOS.",
                version = "2.2",
                sizeBytes = 108_213_043L,
                downloadUrl = "https://github.com/PojavLauncherTeam/PojavLauncher_iOS/releases/download/v2.2/net.kdt.pojavlauncher-2.2-ios.ipa",
                githubRepo = "PojavLauncherTeam/PojavLauncher_iOS",
                accent = Hue.Green,
            ),
            StoreApp(
                id = "aidoku",
                name = "Aidoku",
                developer = "Aidoku Team",
                category = "Reading",
                description = "Free open-source manga reader with modular source support.",
                version = "0.9.1",
                sizeBytes = 14_994_636L,
                downloadUrl = "https://github.com/Aidoku/Aidoku/releases/download/v0.9.1/Aidoku.ipa",
                githubRepo = "Aidoku/Aidoku",
                accent = Hue.Orange,
            ),
            StoreApp(
                id = "utm-se",
                name = "UTM SE",
                developer = "utmapp",
                category = "Tools",
                description = "Virtual machines on iOS without requiring JIT (slower emulation).",
                version = "5.0.9-2",
                sizeBytes = 237_397_606L,
                downloadUrl = "https://github.com/utmapp/UTM/releases/download/v5.0.9-2/UTM-SE.ipa",
                githubRepo = "utmapp/UTM",
                assetFilter = "UTM-SE.ipa",
                accent = Hue.Slate,
            ),
            StoreApp(
                id = "utm-remote",
                name = "UTM Remote",
                developer = "utmapp",
                category = "Tools",
                description = "Connect to remote UTM virtual machines on your network.",
                version = "5.0.9-2",
                sizeBytes = 37_643_878L,
                downloadUrl = "https://github.com/utmapp/UTM/releases/download/v5.0.9-2/UTM-Remote.ipa",
                githubRepo = "utmapp/UTM",
                assetFilter = "UTM-Remote.ipa",
                accent = Hue.Teal,
            ),
            StoreApp(
                id = "itorrent",
                name = "iTorrent",
                developer = "XITRIX",
                category = "Tools",
                description = "Open-source BitTorrent client for iOS with Files integration.",
                version = "2.3.0-1",
                sizeBytes = 25_060_966L,
                downloadUrl = "https://github.com/XITRIX/iTorrent/releases/download/v2.3.0-1/iTorrent.ipa",
                githubRepo = "XITRIX/iTorrent",
                accent = Hue.Purple,
            ),
            StoreApp(
                id = "livecontainer",
                name = "LiveContainer",
                developer = "LiveContainer",
                category = "Tools",
                description = "App container utility for running unsigned iOS apps.",
                version = "3.8.0",
                sizeBytes = 4_718_592L,
                downloadUrl = "https://github.com/LiveContainer/LiveContainer/releases/download/3.8.0/LiveContainer.ipa",
                githubRepo = "LiveContainer/LiveContainer",
                assetFilter = "LiveContainer.ipa",
                accent = Hue.Blue,
            ),
            StoreApp(
                id = "feather",
                name = "Feather",
                developer = "khcrysalis",
                category = "Tools",
                description = "Modern on-device IPA manager and repository browser.",
                version = "2.10.1",
                sizeBytes = 14_155_776L,
                downloadUrl = "https://github.com/claration/feather/releases/download/v2.10.1/Feather.ipa",
                githubRepo = "khcrysalis/Feather",
                accent = Hue.Indigo,
            ),
            StoreApp(
                id = "sidestore",
                name = "SideStore",
                developer = "SideStore Team",
                category = "Tools",
                description = "Open-source alternative app store / sideloading companion.",
                version = "0.7.0-alpha",
                sizeBytes = 27_770_821L,
                downloadUrl = "https://github.com/SideStore/SideStore/releases/download/0.7.0-alpha/SideStore.ipa",
                githubRepo = "SideStore/SideStore",
                accent = Hue.Teal,
            ),
            StoreApp(
                id = "yattee",
                name = "Yattee",
                developer = "Yattee Team",
                category = "Media",
                description = "Privacy-friendly open-source video & YouTube player (Invidious/Piped).",
                version = "1.5.1",
                sizeBytes = 20_792_685L,
                downloadUrl = "https://github.com/yattee/yattee/releases/download/v1.5.1/Yattee-1.5.1-iOS.ipa",
                githubRepo = "yattee/yattee",
                assetFilter = "iOS.ipa",
                accent = Hue.Red,
            ),
            StoreApp(
                id = "manic-emu",
                name = "Manic EMU",
                developer = "Manic-EMU",
                category = "Games",
                description = "Open-source multi-console retro emulator for iOS.",
                version = "2.1.0",
                sizeBytes = 326_348_407L,
                downloadUrl = "https://github.com/Manic-EMU/ManicEMU/releases/download/v2.1.0/ManicEMU.v2.1.0.SideloadJIT.ipa",
                githubRepo = "Manic-EMU/ManicEMU",
                assetFilter = ".ipa",
                accent = Hue.Orange,
            ),
        )
    }
}
