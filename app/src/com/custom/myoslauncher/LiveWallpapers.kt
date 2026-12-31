// SPDX-License-Identifier: GPL-3.0-or-later

package com.custom.myoslauncher

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas as AndroidCanvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path as AndroidPath
import android.graphics.RadialGradient
import android.graphics.Shader
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import android.graphics.BitmapFactory
import java.io.File
import java.io.FileOutputStream
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Original procedural 60 FPS live wallpapers for PortalOS (sports cars + atmospheric fun themes)
 * plus optional user-picked custom photo. Stored in SharedPreferences("portal_wallpaper").
 */
enum class LiveWallpaper(
    val id: String,
    val title: String,
    val subtitle: String,
    val category: String,
    val accent: Color,
) {
    NONE("none", "Minimal Glass", "Clean default theme surface", "Classic", Color(0xFF3B82F6)),
    MIDNIGHT_GT("midnight_gt", "Midnight GT", "Neon sports coupe & cyber highway", "Cars", Color(0xFFEF4444)),
    SUNSET_DRIFT("sunset_drift", "Sunset Drift", "Retrowave horizon & drifting coupe", "Cars", Color(0xFFF97316)),
    HYPERTRACK("hypertrack", "Hypertrack", "Carbon aero supercar & rev arc", "Cars", Color(0xFF06B6D4)),
    AURORA_FLOW("aurora_flow", "Aurora Flow", "Northern lights & twinkling stars", "Live", Color(0xFF10B981)),
    PORTAL_PULSE("portal_pulse", "Portal Pulse", "Glowing orbital rings & sparks", "Live", Color(0xFF7C3AED)),
    NEON_RAIN("neon_rain", "Neon Rain", "City night bokeh & sliding rain", "Live", Color(0xFF38BDF8)),
    SOLAR_LAVA("solar_lava", "Solar Lava", "Warm glossy molten lava blobs", "Live", Color(0xFFEC4899)),
    CUSTOM_PHOTO("custom_photo", "Custom Photo", "Your chosen image from Photos", "Custom", Color(0xFF94A3B8));

    companion object {
        const val PREFS = "portal_wallpaper"
        private const val KEY_ID = "id"

        fun fromId(id: String?): LiveWallpaper = values().firstOrNull { it.id == id } ?: MIDNIGHT_GT

        fun current(c: Context): LiveWallpaper =
            fromId(c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_ID, MIDNIGHT_GT.id))

        fun save(c: Context, w: LiveWallpaper) {
            c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_ID, w.id).apply()
        }

        fun customFile(c: Context): File = File(c.filesDir, "portalos_custom_wallpaper.jpg")

        /** Exports a crisp 1080×2340 PNG snapshot into iOS Files → On My iPhone (when installed). */
        internal fun exportToIosFiles(c: Context, w: LiveWallpaper, targetDevice: Device = Device.current(c)): File? {
            val storage = IosFiles.localStorage(c, targetDevice) ?: return null
            if (!storage.isDirectory && !storage.mkdirs()) return null
            val out = File(storage, "PortalOS_${w.id}.png")
            val bmp = renderSnapshot(c, w, 1080, 2340)
            FileOutputStream(out).use { bmp.compress(Bitmap.CompressFormat.PNG, 95, it) }
            bmp.recycle()
            return out
        }

        /** Static high-res snapshot for exporting or Android-View backgrounds. */
        fun renderSnapshot(c: Context, w: LiveWallpaper, width: Int, height: Int): Bitmap {
            if (w == CUSTOM_PHOTO) {
                val f = customFile(c)
                if (f.isFile) {
                    BitmapFactory.decodeFile(f.absolutePath)?.let { src ->
                        return Bitmap.createScaledBitmap(src, width, height, true)
                    }
                }
            }
            val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val canvas = AndroidCanvas(bmp)
            val p = Paint(Paint.ANTI_ALIAS_FLAG)
            val colors = when (w) {
                MIDNIGHT_GT -> intArrayOf(0xFF050814.toInt(), 0xFF1A1033.toInt(), 0xFF450A0A.toInt())
                SUNSET_DRIFT -> intArrayOf(0xFF14072B.toInt(), 0xFF7C2D12.toInt(), 0xFFFB923C.toInt())
                HYPERTRACK -> intArrayOf(0xFF020617.toInt(), 0xFF0F172A.toInt(), 0xFF0E7490.toInt())
                AURORA_FLOW -> intArrayOf(0xFF02111B.toInt(), 0xFF065F46.toInt(), 0xFF4C1D95.toInt())
                PORTAL_PULSE -> intArrayOf(0xFF0B0A1A.toInt(), 0xFF312E81.toInt(), 0xFF0891B2.toInt())
                NEON_RAIN -> intArrayOf(0xFF07111F.toInt(), 0xFF172554.toInt(), 0xFF1E1B4B.toInt())
                SOLAR_LAVA -> intArrayOf(0xFF1A0510.toInt(), 0xFF831843.toInt(), 0xFFEA580C.toInt())
                else -> intArrayOf(0xFF0F172A.toInt(), 0xFF1E293B.toInt(), 0xFF0F172A.toInt())
            }
            p.shader = LinearGradient(0f, 0f, 0f, height.toFloat(), colors, null, Shader.TileMode.CLAMP)
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), p)

            if (w == MIDNIGHT_GT || w == SUNSET_DRIFT || w == HYPERTRACK) {
                val glowColor = when (w) {
                    MIDNIGHT_GT -> 0x66EF4444
                    SUNSET_DRIFT -> 0x77FDBA74
                    else -> 0x6622D3EE
                }
                p.shader = RadialGradient(
                    width * 0.5f, height * 0.56f, width * 0.65f,
                    glowColor, 0x00000000, Shader.TileMode.CLAMP,
                )
                canvas.drawCircle(width * 0.5f, height * 0.56f, width * 0.65f, p)
                p.shader = null
                // Minimal horizon road lines
                p.color = 0x55FFFFFF
                p.strokeWidth = 3f
                val hy = height * 0.56f
                for (i in -4..4) {
                    canvas.drawLine(width * 0.5f + i * 24f, hy, width * 0.5f + i * 220f, height.toFloat(), p)
                }
                // Stylized coupe silhouette
                val cx = width * 0.5f
                val cy = height * 0.60f
                val car = AndroidPath().apply {
                    moveTo(cx - 260f, cy + 40f)
                    lineTo(cx - 220f, cy - 25f)
                    quadTo(cx - 120f, cy - 95f, cx - 20f, cy - 95f)
                    quadTo(cx + 95f, cy - 95f, cx + 175f, cy - 25f)
                    lineTo(cx + 260f, cy - 5f)
                    lineTo(cx + 270f, cy + 45f)
                    close()
                }
                p.color = 0xFF0B0F1A.toInt()
                p.style = Paint.Style.FILL
                canvas.drawPath(car, p)
                p.color = if (w == HYPERTRACK) 0xFF22D3EE.toInt() else 0xFFFF4D4D.toInt()
                p.style = Paint.Style.STROKE
                p.strokeWidth = 6f
                canvas.drawPath(car, p)
                p.style = Paint.Style.FILL
                canvas.drawRoundRect(cx - 245f, cy - 5f, cx - 175f, cy + 12f, 8f, 8f, p)
                canvas.drawRoundRect(cx + 185f, cy + 2f, cx + 255f, cy + 18f, 8f, 8f, p)
            }
            return bmp
        }
    }
}

@Composable
fun LiveWallpaperSurface(
    wallpaper: LiveWallpaper,
    modifier: Modifier = Modifier,
    dimAlpha: Float = 0f,
) {
    if (wallpaper == LiveWallpaper.NONE) return

    if (wallpaper == LiveWallpaper.CUSTOM_PHOTO) {
        val ctx = androidx.compose.ui.platform.LocalContext.current
        val bmp = remember(wallpaper) {
            val f = LiveWallpaper.customFile(ctx)
            if (f.isFile) BitmapFactory.decodeFile(f.absolutePath)?.asImageBitmap() else null
        }
        if (bmp != null) {
            Image(
                bitmap = bmp,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = modifier.fillMaxSize(),
            )
            if (dimAlpha > 0f) {
                Canvas(Modifier.fillMaxSize()) { drawRect(Color.Black.copy(alpha = dimAlpha)) }
            }
            return
        }
    }

    val inf = rememberInfiniteTransition(label = "portal_wp")
    val t by inf.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(9000, easing = LinearEasing), RepeatMode.Restart),
        label = "wp_phase",
    )

    Canvas(modifier.fillMaxSize()) {
        val p = t * (2f * PI.toFloat())
        when (wallpaper) {
            LiveWallpaper.MIDNIGHT_GT -> drawMidnightGt(t, p)
            LiveWallpaper.SUNSET_DRIFT -> drawSunsetDrift(t, p)
            LiveWallpaper.HYPERTRACK -> drawHypertrack(t, p)
            LiveWallpaper.AURORA_FLOW -> drawAuroraFlow(t, p)
            LiveWallpaper.PORTAL_PULSE -> drawPortalPulse(t, p)
            LiveWallpaper.NEON_RAIN -> drawNeonRain(t)
            LiveWallpaper.SOLAR_LAVA -> drawSolarLava(p)
            else -> {}
        }
        if (dimAlpha > 0f) drawRect(Color.Black.copy(alpha = dimAlpha))
    }
}

private fun DrawScope.drawMidnightGt(t: Float, p: Float) {
    val w = size.width
    val h = size.height
    val horizon = h * 0.56f
    drawRect(Brush.verticalGradient(listOf(Color(0xFF040610), Color(0xFF140D2E), Color(0xFF2B0B1E))))

    // City glow
    drawCircle(
        Brush.radialGradient(listOf(Color(0x66EF4444), Color(0x227C3AED), Color.Transparent), Offset(w * 0.5f, horizon), w * 0.65f),
        radius = w * 0.65f,
        center = Offset(w * 0.5f, horizon),
    )

    // Scrolling highway perspective grid
    for (i in -5..5) {
        drawLine(Color(0x4438BDF8), Offset(w * 0.5f + i * 10f, horizon), Offset(w * 0.5f + i * w * 0.24f, h), strokeWidth = 2f)
    }
    for (j in 0..9) {
        val frac = ((j / 10f + t * 2f) % 1f)
        val y = horizon + (h - horizon) * (frac * frac)
        drawLine(Color(0x40EF4444).copy(alpha = frac * 0.7f), Offset(0f, y), Offset(w, y), strokeWidth = 2f + frac * 3f)
    }

    // Speed lines
    for (k in 0..11) {
        val x = ((k * 0.17f + t * 0.9f) % 1f) * w
        val y = h * (0.14f + (k % 5) * 0.08f)
        drawLine(
            Color(0x4438BDF8),
            Offset(x - 60f, y),
            Offset(x + 40f, y),
            strokeWidth = 2f,
            cap = StrokeCap.Round,
        )
    }

    // Animated sports car rear/profile silhouette bouncing gently
    val bounce = sin(p * 3f) * 3.5f
    drawSportsCar(w * 0.5f, horizon + h * 0.08f + bounce, w * 0.72f, Color(0xFF0A0D18), Color(0xFFFF3B3B), Color(0xFF38BDF8))
}

private fun DrawScope.drawSunsetDrift(t: Float, p: Float) {
    val w = size.width
    val h = size.height
    val horizon = h * 0.55f
    drawRect(Brush.verticalGradient(listOf(Color(0xFF140529), Color(0xFF581C87), Color(0xFFEA580C), Color(0xFF12071F))))

    // Retrowave striped sun
    val sunR = w * 0.27f
    val sunCenter = Offset(w * 0.5f, horizon - sunR * 0.42f)
    drawCircle(Brush.verticalGradient(listOf(Color(0xFFFDE047), Color(0xFFF97316), Color(0xFFDB2777))), sunR, sunCenter)
    for (i in 0..5) {
        val sy = sunCenter.y + sunR * (0.05f + i * 0.15f)
        drawRect(Color(0xFF581C87), Offset(sunCenter.x - sunR, sy), Size(sunR * 2f, 3f + i * 2.2f))
    }

    // Rolling synthwave grid
    drawRect(Color(0xFF130524), Offset(0f, horizon), Size(w, h - horizon))
    for (i in -5..5) {
        drawLine(Color(0x88E879F9), Offset(w * 0.5f + i * 14f, horizon), Offset(w * 0.5f + i * w * 0.28f, h), strokeWidth = 2.2f)
    }
    for (j in 0..9) {
        val frac = ((j / 10f + t * 1.5f) % 1f)
        val y = horizon + (h - horizon) * (frac * frac)
        drawLine(Color(0x99F472B6).copy(alpha = frac), Offset(0f, y), Offset(w, y), strokeWidth = 2f + frac * 3f)
    }

    // Drifting smoke puffs
    for (s in 0..4) {
        val sx = w * 0.30f - ((t * 140f + s * 36f) % 150f)
        val sy = horizon + h * 0.10f + sin(p + s) * 8f
        val r = 18f + ((t * 45f + s * 11f) % 28f)
        drawCircle(Color.White.copy(alpha = 0.16f), r, Offset(sx, sy))
    }

    val bounce = sin(p * 2f) * 3f
    drawSportsCar(w * 0.5f, horizon + h * 0.08f + bounce, w * 0.72f, Color(0xFF160824), Color(0xFFFDBA74), Color(0xFFF43F5E))
}

private fun DrawScope.drawHypertrack(t: Float, p: Float) {
    val w = size.width
    val h = size.height
    drawRect(Brush.verticalGradient(listOf(Color(0xFF020617), Color(0xFF0F172A), Color(0xFF083344))))

    // Diagonal aerodynamic airflow streams
    for (i in 0..10) {
        val y = h * (0.12f + i * 0.08f)
        val shift = ((t * 2f + i * 0.13f) % 1f) * (w + 260f) - 130f
        drawLine(
            Color(0x5522D3EE).copy(alpha = 0.25f + 0.3f * sin(p + i).coerceAtLeast(0f)),
            Offset(shift - 120f, y + 18f),
            Offset(shift + 90f, y - 14f),
            strokeWidth = 3f,
            cap = StrokeCap.Round,
        )
    }

    // Animated telemetry rev arc
    val arcSize = w * 0.76f
    val arcTopLeft = Offset((w - arcSize) * 0.5f, h * 0.22f)
    drawArc(Color(0x2838BDF8), 140f, 260f, false, arcTopLeft, Size(arcSize, arcSize), style = Stroke(14f, cap = StrokeCap.Round))
    val sweep = 110f + 135f * (0.5f + 0.5f * sin(p * 1.4f))
    drawArc(
        Brush.sweepGradient(listOf(Color(0xFF06B6D4), Color(0xFF22D3EE), Color(0xFFEF4444))),
        140f,
        sweep,
        false,
        arcTopLeft,
        Size(arcSize, arcSize),
        style = Stroke(14f, cap = StrokeCap.Round),
    )

    val bounce = sin(p * 3f) * 2.5f
    drawSportsCar(w * 0.5f, h * 0.61f + bounce, w * 0.76f, Color(0xFF030712), Color(0xFF22D3EE), Color(0xFFEF4444))
}

private fun DrawScope.drawSportsCar(
    cx: Float,
    cy: Float,
    width: Float,
    bodyColor: Color,
    trimColor: Color,
    tailGlow: Color,
) {
    val s = width / 320f
    // Ground reflection glow
    drawOval(
        Brush.radialGradient(listOf(tailGlow.copy(alpha = 0.45f), Color.Transparent), Offset(cx, cy + 32f * s), 160f * s),
        topLeft = Offset(cx - 155f * s, cy + 16f * s),
        size = Size(310f * s, 38f * s),
    )
    // Sleek coupe body path
    val body = Path().apply {
        moveTo(cx - 142f * s, cy + 20f * s)
        lineTo(cx - 122f * s, cy - 12f * s)
        quadraticTo(cx - 72f * s, cy - 52f * s, cx - 10f * s, cy - 52f * s)
        quadraticTo(cx + 58f * s, cy - 52f * s, cx + 102f * s, cy - 12f * s)
        lineTo(cx + 145f * s, cy - 2f * s)
        lineTo(cx + 148f * s, cy + 22f * s)
        close()
    }
    drawPath(body, bodyColor)
    drawPath(body, trimColor.copy(alpha = 0.9f), style = Stroke(3.2f * s))

    // Rear wing
    drawRoundRect(trimColor, Offset(cx - 148f * s, cy - 22f * s), Size(28f * s, 5f * s), CornerRadius(3f * s))
    // Cabin glass
    val glass = Path().apply {
        moveTo(cx - 88f * s, cy - 12f * s)
        quadraticTo(cx - 52f * s, cy - 42f * s, cx - 6f * s, cy - 42f * s)
        quadraticTo(cx + 42f * s, cy - 42f * s, cx + 72f * s, cy - 12f * s)
        close()
    }
    drawPath(glass, trimColor.copy(alpha = 0.25f))

    // Tail-light & headlight strips
    drawRoundRect(tailGlow, Offset(cx - 134f * s, cy + 1f * s), Size(32f * s, 6f * s), CornerRadius(3f * s))
    drawRoundRect(Color.White, Offset(cx + 106f * s, cy + 4f * s), Size(34f * s, 6f * s), CornerRadius(3f * s))

    // Glowing wheels
    for (wx in listOf(cx - 78f * s, cx + 82f * s)) {
        drawCircle(Color(0xFF020617), 24f * s, Offset(wx, cy + 22f * s))
        drawCircle(trimColor.copy(alpha = 0.85f), 17f * s, Offset(wx, cy + 22f * s), style = Stroke(3f * s))
        drawCircle(Color.White.copy(alpha = 0.65f), 5f * s, Offset(wx, cy + 22f * s))
    }
}

private fun DrawScope.drawAuroraFlow(t: Float, p: Float) {
    val w = size.width
    val h = size.height
    drawRect(Brush.verticalGradient(listOf(Color(0xFF020617), Color(0xFF042F2E), Color(0xFF1E1B4B))))
    // Twinkling stars
    for (i in 0..28) {
        val sx = ((i * 73 % 100) / 100f) * w
        val sy = ((i * 41 % 60) / 100f) * h
        val a = 0.3f + 0.65f * (0.5f + 0.5f * sin(p * 2f + i))
        drawCircle(Color.White.copy(alpha = a), if (i % 4 == 0) 2.8f else 1.6f, Offset(sx, sy))
    }
    // Ribbons
    val ribbons = listOf(Color(0x6610B981), Color(0x5506B6D4), Color(0x558B5CF6))
    ribbons.forEachIndexed { idx, col ->
        val path = Path()
        val baseY = h * (0.30f + idx * 0.14f)
        path.moveTo(0f, baseY)
        for (step in 0..12) {
            val x = w * (step / 12f)
            val y = baseY + sin(p + step * 0.55f + idx * 1.4f) * (55f + idx * 16f)
            path.lineTo(x, y)
        }
        path.lineTo(w, h)
        path.lineTo(0f, h)
        path.close()
        drawPath(path, Brush.verticalGradient(listOf(col, Color.Transparent), baseY - 80f, baseY + h * 0.35f))
    }
}

private fun DrawScope.drawPortalPulse(t: Float, p: Float) {
    val w = size.width
    val h = size.height
    val c = Offset(w * 0.5f, h * 0.44f)
    drawRect(Brush.verticalGradient(listOf(Color(0xFF09061A), Color(0xFF1E1B4B), Color(0xFF06253A))))
    val rings = listOf(0.18f to Color(0xFF10B981), 0.30f to Color(0xFF06B6D4), 0.44f to Color(0xFF7C3AED))
    rings.forEachIndexed { i, (rf, col) ->
        val r = w * rf * (1f + 0.05f * sin(p * (i + 1)))
        val tl = Offset(c.x - r, c.y - r)
        drawArc(col.copy(alpha = 0.72f), (t * 360f * (if (i % 2 == 0) 1 else -1)) + i * 45f, 150f, false, tl, Size(r * 2f, r * 2f), style = Stroke(12f, cap = StrokeCap.Round))
        drawArc(col.copy(alpha = 0.25f), (t * 360f * (if (i % 2 == 0) 1 else -1)) + i * 45f + 180f, 120f, false, tl, Size(r * 2f, r * 2f), style = Stroke(8f, cap = StrokeCap.Round))
    }
    drawCircle(Brush.radialGradient(listOf(Color(0xFFECFEFF), Color(0x5510B981), Color.Transparent), c, w * 0.14f), w * 0.14f, c)
    for (i in 0..14) {
        val ang = p + i * 0.45f
        val dist = w * (0.22f + (i % 5) * 0.08f)
        drawCircle(Color(0xAA67E8F9), 3f + (i % 3), Offset(c.x + cos(ang) * dist, c.y + sin(ang) * dist))
    }
}

private fun DrawScope.drawNeonRain(t: Float) {
    val w = size.width
    val h = size.height
    drawRect(Brush.verticalGradient(listOf(Color(0xFF030712), Color(0xFF0F172A), Color(0xFF1E1B4B))))
    // Soft city bokeh
    val bokeh = listOf(0.2f to 0.35f, 0.75f to 0.28f, 0.5f to 0.52f, 0.15f to 0.65f, 0.85f to 0.60f)
    val cols = listOf(Color(0x3338BDF8), Color(0x33F43F5E), Color(0x33A855F7), Color(0x3322D3EE), Color(0x33FB923C))
    bokeh.forEachIndexed { i, (bx, by) ->
        drawCircle(cols[i], w * 0.20f, Offset(w * bx, h * by))
    }
    // Falling rain drops
    for (i in 0..26) {
        val rx = ((i * 37 % 100) / 100f) * w
        val speed = 1f + (i % 4) * 0.45f
        val ry = ((t * speed + i * 0.19f) % 1.2f) * h - h * 0.1f
        val len = 34f + (i % 5) * 14f
        drawLine(Color(0x99BAE6FD), Offset(rx, ry), Offset(rx - 4f, ry + len), strokeWidth = 2.4f, cap = StrokeCap.Round)
    }
}

private fun DrawScope.drawSolarLava(p: Float) {
    val w = size.width
    val h = size.height
    drawRect(Brush.verticalGradient(listOf(Color(0xFF1B0312), Color(0xFF4C0519), Color(0xFF7C2D12))))
    val blobs = listOf(
        Triple(0.30f, 0.32f, Color(0xAAEC4899)),
        Triple(0.68f, 0.44f, Color(0xAAF97316)),
        Triple(0.45f, 0.68f, Color(0xAAF43F5E)),
        Triple(0.75f, 0.20f, Color(0x88FBBF24)),
    )
    blobs.forEachIndexed { i, (bx, by, col) ->
        val ox = w * bx + sin(p + i * 1.7f) * w * 0.12f
        val oy = h * by + cos(p * 0.8f + i * 2.1f) * h * 0.08f
        val r = w * (0.28f + 0.05f * sin(p * 1.5f + i))
        drawCircle(Brush.radialGradient(listOf(col, Color.Transparent), Offset(ox, oy), r), r, Offset(ox, oy))
    }
}
