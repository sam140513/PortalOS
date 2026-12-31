// SPDX-License-Identifier: GPL-3.0-or-later

package com.custom.myoslauncher

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.util.Locale
import java.util.UUID
import java.util.zip.ZipInputStream

/**
 * Installs real animated `.tendies` wallpaper packages directly into iOS's own PosterBoard
 * data store (`PRBPosterExtensionDataStore/61`) and selects them in
 * `PBFPosterExtensionDataStoreSQLiteDatabase.sqlite3` so they run natively INSIDE iOS's
 * Lock Screen and Home Screen.
 *
 * Also fetches the open-source catalog from `SerStars/nugget-wallpapers` (custom + Apple).
 */
object PosterTendiesInstaller {
    private const val TAG = "PortalWallpapers"
    private const val REPO_RAW = "https://raw.githubusercontent.com/SerStars/nugget-wallpapers/main/"
    private const val STORE_REL = "private/var/mobile/Library/Application Support/PRBPosterExtensionDataStore/61"
    private const val DB_NAME = "PBFPosterExtensionDataStoreSQLiteDatabase.sqlite3"
    private const val ROLE_LOCK = "PRPosterRoleLockScreen"
    private const val MAX_BYTES = 500L * 1024L * 1024L
    private const val PENDING_FILE = "pending_wallpaper.tendies"

    data class CatalogItem(
        val id: String,
        val name: String,
        val author: String,
        val description: String,
        val url: String,
        val previewUrl: String,
        val category: String,
    )

    data class InstallResult(
        val ok: Boolean,
        val appliedNow: Boolean,
        val message: String,
    )

    internal fun database(c: Context, d: Device = Device.current(c)): File? {
        if (!d.ios()) return null
        val f = File(d.home(c), "root/$STORE_REL/$DB_NAME")
        return if (f.isFile) f else null
    }

    internal fun pendingFile(c: Context, d: Device = Device.current(c)): File =
        File(d.home(c), PENDING_FILE)

    /** Fetch both custom & Apple `.tendies` wallpaper catalogs (cached offline after first fetch). */
    fun fetchCatalog(c: Context): List<CatalogItem> {
        val out = mutableListOf<CatalogItem>()
        val cacheDir = File(c.filesDir, "wallpaper-cache").apply { mkdirs() }
        for ((file, cat) in listOf("wallpapers-custom.json" to "Custom", "wallpapers-apple.json" to "Apple")) {
            val cache = File(cacheDir, file)
            val json = try {
                val raw = httpGetBytes("$REPO_RAW$file")
                val text = String(raw, StandardCharsets.UTF_8)
                cache.writeText(text, StandardCharsets.UTF_8)
                text
            } catch (e: Exception) {
                Log.w(TAG, "catalog fetch failed for $file: $e")
                if (cache.isFile) cache.readText(StandardCharsets.UTF_8) else ""
            }
            if (json.isNotEmpty()) out.addAll(parseCatalog(json, cat))
        }
        return out
    }

    private fun parseCatalog(json: String, category: String): List<CatalogItem> {
        val list = mutableListOf<CatalogItem>()
        val arr = try {
            JSONArray(json)
        } catch (e: Exception) {
            return list
        }
        for (i in 0 until arr.length()) {
            val o: JSONObject = arr.optJSONObject(i) ?: continue
            val rawUrl = o.optString("url", "")
            val rawPreview = o.optString("preview", "")
            if (!rawUrl.startsWith("wallpapers/") || rawUrl.contains("..")) continue
            val id = "${category}_${o.optString("id", i.toString())}"
            val name = o.optString("name", "").trim()
            if (name.isEmpty()) continue
            list.add(
                CatalogItem(
                    id = id,
                    name = name,
                    author = o.optString("authors", "").ifEmpty { category },
                    description = o.optString("description", "").trim(),
                    url = encodeRepoPath(rawUrl),
                    previewUrl = if (rawPreview.startsWith("previews/") && !rawPreview.contains(".."))
                        encodeRepoPath(rawPreview) else "",
                    category = category,
                ),
            )
        }
        return list
    }

    private fun encodeRepoPath(path: String): String {
        val sb = StringBuilder(REPO_RAW)
        for (b in path.toByteArray(StandardCharsets.UTF_8)) {
            val ch = b.toInt() and 0xFF
            val c = ch.toChar()
            if (c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c == '/' || c == '-' || c == '_' || c == '.' || c == '~') {
                sb.append(c)
            } else {
                sb.append(String.format(Locale.ROOT, "%%%02X", ch))
            }
        }
        return sb.toString()
    }

    private fun httpGetBytes(urlStr: String): ByteArray {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            connectTimeout = 12_000
            readTimeout = 20_000
            setRequestProperty("User-Agent", "PortalOS/1.0")
        }
        return try {
            if (conn.responseCode !in 200..299) throw IllegalStateException("HTTP ${conn.responseCode}")
            conn.inputStream.use { it.readBytes() }
        } finally {
            conn.disconnect()
        }
    }

    /** Downloads a `.tendies` package from the catalog and installs it into the chosen iOS PosterBoard. */
    internal fun downloadAndInstall(
        c: Context,
        item: CatalogItem,
        targetDevice: Device = Device.current(c),
        onProgress: (Long, Long) -> Unit = { _, _ -> },
    ): InstallResult {
        if (!targetDevice.ios() || !targetDevice.installed(c)) {
            return InstallResult(false, false, "Install ${targetDevice.system} first before applying Lock Screen wallpapers.")
        }
        val tmp = File(c.cacheDir, "dl_${item.id.hashCode()}.tendies")
        return try {
            val conn = (URL(item.url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000
                readTimeout = 60_000
                setRequestProperty("User-Agent", "PortalOS/1.0")
            }
            try {
                if (conn.responseCode !in 200..299) {
                    return InstallResult(false, false, "Download failed (HTTP ${conn.responseCode})")
                }
                val total = conn.contentLengthLong
                var read = 0L
                conn.inputStream.use { input ->
                    BufferedOutputStream(FileOutputStream(tmp)).use { out ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            val n = input.read(buf)
                            if (n <= 0) break
                            out.write(buf, 0, n)
                            read += n
                            onProgress(read, total)
                            if (read > MAX_BYTES) throw IllegalStateException("Wallpaper file too large")
                        }
                    }
                }
            } finally {
                conn.disconnect()
            }
            installFromFile(c, tmp, targetDevice)
        } catch (e: Exception) {
            Log.w(TAG, "downloadAndInstall failed", e)
            InstallResult(false, false, "Failed: ${e.message ?: "error"}")
        } finally {
            tmp.delete()
        }
    }

    /** Installs a user-provided `.tendies` InputStream (e.g. from Android file picker) into the chosen iOS. */
    internal fun installFromStream(
        c: Context,
        input: InputStream,
        targetDevice: Device = Device.current(c),
    ): InstallResult {
        if (!targetDevice.ios() || !targetDevice.installed(c)) {
            return InstallResult(false, false, "Install ${targetDevice.system} first before importing a .tendies wallpaper.")
        }
        val tmp = File(c.cacheDir, "import_${System.currentTimeMillis()}.tendies")
        return try {
            input.use { src ->
                FileOutputStream(tmp).use { dst -> src.copyTo(dst) }
            }
            installFromFile(c, tmp, targetDevice)
        } catch (e: Exception) {
            InstallResult(false, false, "Import failed: ${e.message ?: "error"}")
        } finally {
            tmp.delete()
        }
    }

    /**
     * Installs a `.tendies` ZIP into PosterBoard. If the target iOS is currently running,
     * queues it as pending so it applies cleanly on the next restart.
     */
    internal fun installFromFile(c: Context, tendiesFile: File, device: Device = Device.current(c)): InstallResult {
        val root = File(device.home(c), "root")
        val dbFile = database(c, device)
            ?: return InstallResult(false, false, "Open ${device.system} ${device.version} once first so PosterBoard creates its database.")
        if (device == Device.current(c) && Kernel.panelAnswers(c)) {
            // Copy to pending and let user tap Restart to apply safely while PosterBoard is stopped.
            tendiesFile.copyTo(pendingFile(c, device), overwrite = true)
            return InstallResult(true, false, "Saved for ${device.system} ${device.version}! Restart iOS to apply on the Lock Screen.")
        }
        return applyToRoot(tendiesFile, root, dbFile)
    }

    /** Called right before booting iOS (or after shutting iOS down) to apply any queued `.tendies`. */
    /** Public Java-callable hook to apply any queued `.tendies` wallpaper before launchd starts. */
    @JvmStatic
    fun applyPendingForCurrentDevice(c: Context): Boolean = applyPendingIfAny(c, Device.current(c))

    internal fun applyPendingIfAny(c: Context, device: Device = Device.current(c)): Boolean {
        val pending = pendingFile(c, device)
        if (!pending.isFile) return false
        val root = File(device.home(c), "root")
        val dbFile = database(c, device) ?: return false
        val res = applyToRoot(pending, root, dbFile)
        pending.delete()
        Log.i(TAG, "applyPendingIfAny: ${res.message}")
        return res.ok
    }

    private fun placeEntry(entryName: String): Triple<String, String, String>? {
        val parts = entryName.split('/')
        if (parts.any { it == "__MACOSX" || it == ".DS_Store" || it.startsWith("._") }) return null
        if (parts.any { it == ".." || it == "." || it.isEmpty() }) return null
        val i = parts.indexOfFirst { it.lowercase(Locale.ROOT).contains("descriptor") }
        if (i < 0 || i + 2 >= parts.size) return null
        val kind = parts[i].lowercase(Locale.ROOT)
        val ext = when {
            i >= 2 && parts[i - 2] == "Extensions" -> parts[i - 1]
            kind.contains("video") || kind.contains("photos") -> "com.apple.PhotosUIPrivate.PhotosPosterProvider"
            kind.contains("mercury") -> "com.apple.MercuryPoster"
            else -> "com.apple.WallpaperKit.CollectionsPoster"
        }
        if (!ext.all { it.isLetterOrDigit() || it == '-' || it == '.' || it == '_' }) return null
        val folder = parts.subList(0, i + 2).joinToString("/")
        val rest = parts.subList(i + 2, parts.size).joinToString("/")
        if (rest.isEmpty()) return null
        return Triple(ext, folder, rest)
    }

    private fun applyToRoot(tendiesFile: File, root: File, dbFile: File): InstallResult {
        val storeDir = File(root, STORE_REL)
        val extRoot = File(storeDir, "Extensions")
        val rng = SecureRandom()
        val idBase = 10_000 + rng.nextInt(40_000)

        // Group unpacked files by (extensionId, zipFolder)
        val map = LinkedHashMap<Pair<String, String>, File>()
        val createdDirs = mutableListOf<File>()
        var totalUnpacked = 0L

        return try {
            ZipInputStream(BufferedInputStream(FileInputStream(tendiesFile))).use { zis ->
                while (true) {
                    val entry = zis.nextEntry ?: break
                    if (entry.isDirectory) continue
                    val placed = placeEntry(entry.name) ?: continue
                    val (ext, folder, rest) = placed
                    val key = ext to folder
                    val targetBase = map.getOrPut(key) {
                        val uuid = UUID.randomUUID().toString().uppercase(Locale.ROOT)
                        val d = File(extRoot, "$ext/configurations/$uuid")
                        d.mkdirs()
                        createdDirs.add(d)
                        d
                    }
                    val outFile = File(targetBase, rest)
                    outFile.parentFile?.mkdirs()
                    FileOutputStream(outFile).use { fos ->
                        val buf = ByteArray(32 * 1024)
                        while (true) {
                            val n = zis.read(buf)
                            if (n <= 0) break
                            totalUnpacked += n
                            if (totalUnpacked > MAX_BYTES) throw IllegalStateException("Archive exceeds 500 MB limit")
                            fos.write(buf, 0, n)
                        }
                    }
                    // Give each descriptor a unique numeric ID so iOS doesn't hide duplicates.
                    if (outFile.name == "com.apple.posterkit.provider.descriptor.identifier") {
                        outFile.writeText((idBase + map.size).toString(), StandardCharsets.UTF_8)
                    }
                }
            }

            // Require at least one valid configuration containing versions/
            val valid = map.filterValues { dir -> File(dir, "versions").isDirectory }
            if (valid.isEmpty()) {
                createdDirs.forEach { it.deleteRecursively() }
                return InstallResult(false, false, "This .tendies package does not contain a valid iOS wallpaper.")
            }

            // Select the installed poster inside PosterBoard's SQLite database.
            val nowSec = System.currentTimeMillis() / 1000.0
            val db = SQLiteDatabase.openDatabase(dbFile.absolutePath, null, SQLiteDatabase.OPEN_READWRITE)
            try {
                db.beginTransaction()
                try {
                    db.execSQL(
                        "DELETE FROM posterAttributes WHERE roleId = ? AND attributeIdentifier = 'SELECTED'",
                        arrayOf(ROLE_LOCK),
                    )
                    valid.forEach { (key, dir) ->
                        val uuid = dir.name
                        val ext = key.first
                        val usage = """{"creationDate":$nowSec,"extensionAvailable":true,"attributeType":"PRPosterRoleAttributeTypeUsageMetadata","lastActivatedDate":$nowSec,"lastSelectedDate":$nowSec}"""
                        db.execSQL("INSERT OR REPLACE INTO poster (UUID, providerId) VALUES (?, ?)", arrayOf(uuid, ext))
                        db.execSQL(
                            "INSERT OR REPLACE INTO posterAttributes (posterUUID, roleId, attributeIdentifier, attributePayload) VALUES (?, ?, 'SELECTED', '1')",
                            arrayOf(uuid, ROLE_LOCK),
                        )
                        db.execSQL(
                            "INSERT OR REPLACE INTO posterAttributes (posterUUID, roleId, attributeIdentifier, attributePayload) VALUES (?, ?, 'PRPosterRoleAttributeTypeUsageMetadata', ?)",
                            arrayOf(uuid, ROLE_LOCK, usage),
                        )
                        db.execSQL(
                            "INSERT INTO posterRoleMembership (posterUUID, roleId, roleSortKey) " +
                                "SELECT ?, ?, COALESCE(MAX(roleSortKey), 0) + 1 FROM posterRoleMembership WHERE roleId = ?",
                            arrayOf(uuid, ROLE_LOCK, ROLE_LOCK),
                        )
                    }
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }
                // Flush WAL changes straight into the main SQLite file so iOS PosterBoard sees them cleanly.
                try {
                    db.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { it.moveToFirst() }
                } catch (_: Exception) { }
            } finally {
                db.close()
            }
            // Clear PosterBoard's cached switcher index so iOS loads the newly selected poster on boot.
            File(storeDir, "PRPosterRoleLockScreen-switcher-index.json").delete()
            File(storeDir, "$DB_NAME-wal").delete()
            File(storeDir, "$DB_NAME-shm").delete()
            InstallResult(true, true, "Applied to iOS Lock Screen! Open iOS to see it.")
        } catch (e: Exception) {
            Log.e(TAG, "applyToRoot failed", e)
            createdDirs.forEach { it.deleteRecursively() }
            InstallResult(false, false, "Could not apply wallpaper: ${e.message ?: "error"}")
        }
    }
}
