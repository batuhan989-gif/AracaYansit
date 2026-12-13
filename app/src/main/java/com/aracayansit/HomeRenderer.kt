package com.aracayansit

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.TextPaint
import android.text.TextUtils
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * Araç ekranında Ayna'nın kendi arayüzünü çizer (Android Auto yüzeyine, Canvas ile).
 * Yalnızca çizim iş parçacığından çağrılır.
 */
object HomeRenderer {

    enum class TileKind { PHONE, APP, MORE }

    data class Tile(val id: String, val kind: TileKind, val rect: RectF, val packageName: String?)

    data class HomeState(
        val apps: List<AppCatalog.AppEntry>,
        val isProjecting: Boolean,
        val advanced: Boolean,
        val stageApp: String?,
        val pressedTile: String?,
    )

    // Renk paleti (ikonla aynı)
    private val BG_TOP = Color.rgb(11, 16, 38)
    private val BG_BOTTOM = Color.rgb(23, 10, 53)
    private val CYAN = Color.rgb(103, 232, 249)
    private val SKY = Color.rgb(103, 200, 255)
    private val INDIGO = Color.rgb(99, 102, 241)
    private val VIOLET = Color.rgb(124, 58, 237)
    private val LAVENDER = Color.rgb(196, 181, 253)
    private val PINK = Color.rgb(244, 114, 182)
    private val GREEN = Color.rgb(52, 211, 153)

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val fontMedium: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    private val fontLight: Typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
    private val fontRegular: Typeface = Typeface.create("sans-serif", Typeface.NORMAL)

    private val clockFormat = SimpleDateFormat("HH:mm", Locale("tr", "TR"))
    private val dateFormat = SimpleDateFormat("d MMMM EEEE", Locale("tr", "TR"))

    private var bgBitmap: Bitmap? = null

    // ==================================================================
    // Ana ekran
    // ==================================================================

    fun drawHome(canvas: Canvas, w: Int, h: Int, area: Rect, state: HomeState): List<Tile> {
        drawBackground(canvas, w, h)

        val aw = area.width().toFloat()
        val ah = area.height().toFloat()
        val pad = min(aw, ah) * 0.05f
        val headerH = ah * 0.17f

        // --- Başlık: logo, "Ayna", tarih ve saat ---
        val logoR = headerH * 0.30f
        val logoCx = area.left + pad + logoR
        val logoCy = area.top + pad + headerH / 2f
        drawLogo(canvas, logoCx, logoCy, logoR)

        // Saat (sağ üstte Android Auto'nun düğmeleri olduğu için solda)
        val now = Date()
        textPaint.reset()
        textPaint.isAntiAlias = true
        textPaint.typeface = fontLight
        textPaint.color = Color.WHITE
        textPaint.textSize = headerH * 0.46f
        textPaint.textAlign = Paint.Align.LEFT
        val clockX = logoCx + logoR + pad * 0.6f
        val clock = clockFormat.format(now)
        canvas.drawText(clock, clockX, logoCy + textPaint.textSize * 0.36f, textPaint)
        val clockW = textPaint.measureText(clock)

        // İnce ayraç
        val divX = clockX + clockW + pad * 0.55f
        paint.reset()
        paint.color = withAlpha(Color.WHITE, 46)
        canvas.drawRect(divX, logoCy - headerH * 0.22f, divX + max(1f, headerH * 0.012f), logoCy + headerH * 0.22f, paint)

        // "Ayna" ve tarih
        val titleX = divX + pad * 0.55f
        textPaint.typeface = fontMedium
        textPaint.textSize = headerH * 0.24f
        textPaint.letterSpacing = 0.02f
        canvas.drawText("Ayna", titleX, logoCy - headerH * 0.02f, textPaint)
        textPaint.typeface = fontRegular
        textPaint.letterSpacing = 0f
        textPaint.textSize = headerH * 0.17f
        textPaint.color = withAlpha(Color.WHITE, 150)
        canvas.drawText(dateFormat.format(now), titleX, logoCy + headerH * 0.24f, textPaint)

        // --- Kutucuklar ---
        data class Item(val id: String, val kind: TileKind, val pkg: String?, val label: String)

        val all = ArrayList<Item>()
        all += Item("phone", TileKind.PHONE, null, "Telefon Ekranı")
        state.apps.forEach { all += Item("app:${it.packageName}", TileKind.APP, it.packageName, it.label) }

        val footerH = ah * 0.10f
        val gridLeft = area.left + pad
        val gridRight = area.right - pad
        val gridTop = area.top + pad + headerH + pad * 0.4f
        val gridBottom = area.bottom - footerH
        val gridW = gridRight - gridLeft
        val gridH = gridBottom - gridTop
        val gap = pad * 0.6f

        val rows = if (all.size <= 4) 1 else 2
        val cellH = (gridH - (rows - 1) * gap) / rows
        val idealTileW = (if (rows == 1) min(cellH, gridH * 0.8f) else cellH) * 0.78f
        val maxCols = max(3, floor((gridW + gap) / (idealTileW + gap)).toInt())
        val capacity = rows * maxCols

        val shown: List<Item> = if (all.size > capacity) {
            all.take(capacity - 1) + Item("more", TileKind.MORE, null, "Tümü")
        } else all

        val cols = min(maxCols, ceil(shown.size / rows.toFloat()).toInt()).coerceAtLeast(1)
        val tileW = min((gridW - (cols - 1) * gap) / cols, idealTileW)
        val tileH = if (rows == 1) min(cellH, tileW * 1.1f) else cellH
        val totalW = cols * tileW + (cols - 1) * gap
        val totalH = rows * tileH + (rows - 1) * gap
        val startX = gridLeft + (gridW - totalW) / 2f
        val startY = gridTop + (gridH - totalH) / 2f

        val tiles = ArrayList<Tile>()
        shown.forEachIndexed { index, item ->
            val row = index / cols
            val col = index % cols
            if (row >= rows) return@forEachIndexed
            val left = startX + col * (tileW + gap)
            val top = startY + row * (tileH + gap)
            val rect = RectF(left, top, left + tileW, top + tileH)
            val pressed = state.pressedTile == item.id
            val running = item.kind == TileKind.APP && item.pkg == state.stageApp
            drawTile(canvas, rect, item.kind, item.pkg, item.label, pressed, running, state.isProjecting)
            tiles += Tile(item.id, item.kind, rect, item.pkg)
        }

        // --- Alt bilgi ---
        textPaint.typeface = fontRegular
        textPaint.textAlign = Paint.Align.CENTER
        textPaint.textSize = max(12f, ah * 0.036f)
        textPaint.color = withAlpha(Color.WHITE, 130)
        val footer = when {
            state.apps.isEmpty() -> "Telefondaki Ayna uygulamasından \"Uygulamalarım\" listesine uygulama ekleyin"
            state.advanced -> "Gelişmiş mod  •  Uygulamalar doğrudan araç ekranında açılır"
            state.isProjecting -> "Uygulamalar telefonda açılıp araca yansıtılır"
            else -> "Uygulamaları açmak için telefonda Ayna'yı açıp \"Ekranı paylaş\"a dokunun"
        }
        val footerText = TextUtils.ellipsize(footer, textPaint, aw - pad * 2, TextUtils.TruncateAt.END)
        canvas.drawText(footerText, 0, footerText.length, area.centerX().toFloat(), area.bottom - footerH * 0.38f, textPaint)

        return tiles
    }

    private fun drawTile(
        canvas: Canvas, r: RectF, kind: TileKind, pkg: String?, label: String,
        pressed: Boolean, running: Boolean, projecting: Boolean
    ) {
        val corner = r.width() * 0.16f

        // Cam kart
        paint.reset()
        paint.isAntiAlias = true
        paint.shader = LinearGradient(
            0f, r.top, 0f, r.bottom,
            withAlpha(Color.WHITE, if (pressed) 52 else 26),
            withAlpha(Color.WHITE, if (pressed) 30 else 9),
            Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(r, corner, corner, paint)
        paint.shader = null

        paint.style = Paint.Style.STROKE
        if (running) {
            paint.strokeWidth = max(2f, r.width() * 0.018f)
            paint.shader = LinearGradient(r.left, r.top, r.right, r.bottom, CYAN, PINK, Shader.TileMode.CLAMP)
        } else {
            paint.strokeWidth = max(1f, r.width() * 0.008f)
            paint.color = withAlpha(Color.WHITE, 34)
        }
        val inset = paint.strokeWidth / 2f
        canvas.drawRoundRect(RectF(r.left + inset, r.top + inset, r.right - inset, r.bottom - inset), corner, corner, paint)
        paint.shader = null
        paint.style = Paint.Style.FILL

        // Simge
        val iconSize = min(r.width(), r.height()) * 0.46f
        val iconLeft = r.centerX() - iconSize / 2f
        val iconTop = r.top + r.height() * 0.16f
        val iconRect = RectF(iconLeft, iconTop, iconLeft + iconSize, iconTop + iconSize)
        when (kind) {
            TileKind.APP -> {
                val bmp = pkg?.let { AppCatalog.icon(it, iconSize.toInt().coerceAtLeast(32)) }
                if (bmp != null) {
                    canvas.drawBitmap(bmp, null, iconRect, paint)
                } else {
                    paint.color = withAlpha(Color.WHITE, 40)
                    canvas.drawRoundRect(iconRect, iconSize * 0.25f, iconSize * 0.25f, paint)
                }
            }
            TileKind.PHONE -> drawPhoneGlyph(canvas, iconRect)
            TileKind.MORE -> drawMoreGlyph(canvas, iconRect)
        }

        // Durum noktası
        if (kind == TileKind.PHONE || running) {
            val dotR = r.width() * 0.035f
            paint.color = if (kind == TileKind.PHONE && !projecting) withAlpha(Color.WHITE, 90) else GREEN
            canvas.drawCircle(r.right - r.width() * 0.12f, r.top + r.width() * 0.12f, dotR, paint)
        }

        // Etiket
        textPaint.reset()
        textPaint.isAntiAlias = true
        textPaint.typeface = fontMedium
        textPaint.textAlign = Paint.Align.CENTER
        textPaint.textSize = min(r.height() * 0.095f, r.width() * 0.105f)
        textPaint.color = withAlpha(Color.WHITE, 235)
        val text = TextUtils.ellipsize(label, textPaint, r.width() * 0.86f, TextUtils.TruncateAt.END)
        canvas.drawText(text, 0, text.length, r.centerX(), r.bottom - r.height() * 0.15f, textPaint)
    }

    /** "Telefon Ekranı" simgesi: degrade telefon + ekranında yansıma. */
    private fun drawPhoneGlyph(canvas: Canvas, box: RectF) {
        val pw = box.width() * 0.56f
        val ph = box.height() * 0.96f
        val body = RectF(box.centerX() - pw / 2f, box.centerY() - ph / 2f, box.centerX() + pw / 2f, box.centerY() + ph / 2f)
        paint.reset()
        paint.isAntiAlias = true
        paint.shader = LinearGradient(body.left, body.top, body.right, body.bottom, SKY, VIOLET, Shader.TileMode.CLAMP)
        canvas.drawRoundRect(body, pw * 0.22f, pw * 0.22f, paint)
        paint.shader = null
        val inset = pw * 0.09f
        val screen = RectF(body.left + inset, body.top + inset * 1.4f, body.right - inset, body.bottom - inset * 1.4f)
        paint.color = Color.rgb(14, 18, 42)
        canvas.drawRoundRect(screen, pw * 0.12f, pw * 0.12f, paint)
        paint.color = withAlpha(Color.WHITE, 200)
        paint.strokeWidth = pw * 0.07f
        paint.strokeCap = Paint.Cap.ROUND
        canvas.drawLine(
            screen.left + screen.width() * 0.28f, screen.bottom - screen.height() * 0.25f,
            screen.left + screen.width() * 0.68f, screen.top + screen.height() * 0.25f, paint
        )
        paint.color = withAlpha(Color.WHITE, 110)
        canvas.drawLine(
            screen.left + screen.width() * 0.52f, screen.bottom - screen.height() * 0.2f,
            screen.left + screen.width() * 0.74f, screen.top + screen.height() * 0.55f, paint
        )
    }

    private fun drawMoreGlyph(canvas: Canvas, box: RectF) {
        paint.reset()
        paint.isAntiAlias = true
        val cell = box.width() / 3.4f
        val gap = (box.width() - cell * 3) / 2f
        for (i in 0 until 3) for (j in 0 until 3) {
            val l = box.left + i * (cell + gap)
            val t = box.top + j * (cell + gap)
            paint.shader = LinearGradient(l, t, l + cell, t + cell, SKY, VIOLET, Shader.TileMode.CLAMP)
            canvas.drawRoundRect(RectF(l, t, l + cell, t + cell), cell * 0.3f, cell * 0.3f, paint)
        }
        paint.shader = null
    }

    // ==================================================================
    // Bilgi ve yükleniyor ekranları
    // ==================================================================

    fun drawMessage(canvas: Canvas, w: Int, h: Int, title: String, subtitle: String) {
        drawBackground(canvas, w, h)
        val r = h * 0.11f
        drawLogo(canvas, w / 2f, h * 0.36f, r)
        textPaint.reset()
        textPaint.isAntiAlias = true
        textPaint.textAlign = Paint.Align.CENTER
        textPaint.typeface = fontMedium
        textPaint.color = Color.WHITE
        textPaint.textSize = h * 0.058f
        canvas.drawText(title, w / 2f, h * 0.62f, textPaint)
        textPaint.typeface = fontRegular
        textPaint.color = withAlpha(Color.WHITE, 160)
        textPaint.textSize = h * 0.038f
        val sub = TextUtils.ellipsize(subtitle, textPaint, w * 0.9f, TextUtils.TruncateAt.END)
        canvas.drawText(sub, 0, sub.length, w / 2f, h * 0.70f, textPaint)
    }

    fun drawLoading(canvas: Canvas, w: Int, h: Int, app: AppCatalog.AppEntry?) {
        drawBackground(canvas, w, h)
        val size = h * 0.22f
        val cx = w / 2f
        val cy = h * 0.42f
        // Işıltılı halka
        paint.reset()
        paint.isAntiAlias = true
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = size * 0.05f
        paint.shader = LinearGradient(cx - size, cy - size, cx + size, cy + size, CYAN, PINK, Shader.TileMode.CLAMP)
        canvas.drawCircle(cx, cy, size * 0.78f, paint)
        paint.shader = null
        paint.style = Paint.Style.FILL
        val bmp = app?.let { AppCatalog.icon(it.packageName, size.toInt().coerceAtLeast(32)) }
        if (bmp != null) {
            canvas.drawBitmap(bmp, null, RectF(cx - size / 2f, cy - size / 2f, cx + size / 2f, cy + size / 2f), paint)
        } else {
            drawLogo(canvas, cx, cy, size * 0.45f)
        }
        textPaint.reset()
        textPaint.isAntiAlias = true
        textPaint.textAlign = Paint.Align.CENTER
        textPaint.typeface = fontMedium
        textPaint.color = Color.WHITE
        textPaint.textSize = h * 0.052f
        canvas.drawText("${app?.label ?: "Uygulama"} açılıyor…", cx, h * 0.74f, textPaint)
    }

    // ==================================================================
    // Ortak öğeler
    // ==================================================================

    private fun drawBackground(canvas: Canvas, w: Int, h: Int) {
        var bg = bgBitmap
        if (bg == null || bg.width != w || bg.height != h) {
            bg?.recycle()
            bg = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val c = Canvas(bg)
            val p = Paint(Paint.ANTI_ALIAS_FLAG)
            p.shader = LinearGradient(0f, 0f, w * 0.35f, h.toFloat(), BG_TOP, BG_BOTTOM, Shader.TileMode.CLAMP)
            c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
            p.shader = RadialGradient(
                w * 0.18f, h * 0.15f, max(w, h) * 0.55f,
                withAlpha(Color.rgb(109, 91, 255), 95), Color.TRANSPARENT, Shader.TileMode.CLAMP
            )
            c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
            p.shader = RadialGradient(
                w * 0.88f, h * 0.95f, max(w, h) * 0.45f,
                withAlpha(PINK, 60), Color.TRANSPARENT, Shader.TileMode.CLAMP
            )
            c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
            bgBitmap = bg
        }
        canvas.drawBitmap(bg, 0f, 0f, null)
    }

    /** İkondaki motif: yarısı dolu küre, ayna ekseni, cam yansıma. */
    fun drawLogo(canvas: Canvas, cx: Float, cy: Float, r: Float) {
        val oval = RectF(cx - r, cy - r, cx + r, cy + r)
        paint.reset()
        paint.isAntiAlias = true

        // Sol yarı: dolu küre
        val left = Path().apply { arcTo(oval, 90f, 180f, false); close() }
        paint.shader = RadialGradient(
            cx - r * 0.45f, cy - r * 0.5f, r * 1.35f,
            intArrayOf(Color.rgb(207, 250, 254), SKY, INDIGO, VIOLET),
            floatArrayOf(0f, 0.35f, 0.75f, 1f), Shader.TileMode.CLAMP
        )
        canvas.drawPath(left, paint)

        // Sağ yarı: cam
        val right = Path().apply { arcTo(oval, -90f, 180f, false); close() }
        paint.shader = LinearGradient(cx, cy - r, cx + r, cy + r, withAlpha(LAVENDER, 72), withAlpha(PINK, 20), Shader.TileMode.CLAMP)
        canvas.drawPath(right, paint)
        paint.shader = LinearGradient(cx, cy - r, cx + r, cy + r, LAVENDER, PINK, Shader.TileMode.CLAMP)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = r * 0.075f
        paint.strokeCap = Paint.Cap.ROUND
        canvas.drawArc(oval, -90f, 180f, false, paint)
        paint.shader = null

        // Parlama
        paint.style = Paint.Style.FILL
        paint.color = withAlpha(Color.WHITE, 150)
        canvas.save()
        canvas.rotate(32f, cx - r * 0.42f, cy - r * 0.5f)
        canvas.drawOval(RectF(cx - r * 0.6f, cy - r * 0.79f, cx - r * 0.24f, cy - r * 0.21f), paint)
        canvas.restore()

        // Ayna ekseni
        paint.shader = LinearGradient(0f, cy - r * 1.35f, 0f, cy + r * 1.35f,
            intArrayOf(Color.TRANSPARENT, Color.WHITE, Color.TRANSPARENT), null, Shader.TileMode.CLAMP)
        val aw = max(1.5f, r * 0.07f)
        canvas.drawRoundRect(RectF(cx - aw / 2f, cy - r * 1.35f, cx + aw / 2f, cy + r * 1.35f), aw, aw, paint)
        paint.shader = null
    }

    private fun withAlpha(color: Int, alpha: Int) = Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color))
}
