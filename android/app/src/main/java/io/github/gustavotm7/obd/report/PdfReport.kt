package io.github.gustavotm7.obd.report

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.core.content.ContextCompat
import io.github.gustavotm7.obd.R
import io.github.gustavotm7.obd.workflows.Severity
import java.io.File

/**
 * Writes an [InspectionReport] as an A4 PDF for printing or sending: a header with the logo,
 * then the sections, with page breaks and a footer on every page. Light background, dark text.
 */
object PdfReport {
    private const val W = 595 // A4 in points
    private const val H = 842
    private const val M = 40f
    private val CONTENT = W - 2 * M

    private val INK = Color.rgb(0x1A, 0x1F, 0x2B)
    private val MUTED = Color.rgb(0x5F, 0x67, 0x7A)
    private val ACCENT = Color.rgb(0x2F, 0x55, 0xE0)
    private val RULE = Color.rgb(0xDD, 0xE1, 0xEA)

    fun color(s: Severity?): Int = when (s) {
        Severity.BAD -> Color.rgb(0xC6, 0x28, 0x28)
        Severity.WARN -> Color.rgb(0xB2, 0x6A, 0x00)
        Severity.OK -> Color.rgb(0x2E, 0x7D, 0x32)
        Severity.INFO, null -> MUTED
    }

    private fun label(s: Severity) = when (s) {
        Severity.BAD -> "FAIL"; Severity.WARN -> "CHECK"; Severity.OK -> "OK"; Severity.INFO -> "INFO"
    }

    private fun paint(size: Float, color: Int = INK, bold: Boolean = false, mono: Boolean = false) = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = size
        this.color = color
        typeface = Typeface.create(if (mono) Typeface.MONOSPACE else Typeface.SANS_SERIF, if (bold) Typeface.BOLD else Typeface.NORMAL)
    }

    private fun layout(text: String, p: TextPaint, width: Float): StaticLayout =
        StaticLayout.Builder.obtain(text, 0, text.length, p, width.toInt()).setAlignment(Layout.Alignment.ALIGN_NORMAL).setIncludePad(false).build()

    /** Where pages go: a PDF document on the phone, bitmaps in tests. */
    interface Pages {
        fun begin(number: Int, width: Int, height: Int): Canvas
        fun end()
    }

    private class PdfPages(val doc: PdfDocument) : Pages {
        private var page: PdfDocument.Page? = null
        override fun begin(number: Int, width: Int, height: Int): Canvas =
            doc.startPage(PdfDocument.PageInfo.Builder(width, height, number).create()).also { page = it }.canvas
        override fun end() { page?.let { doc.finishPage(it) }; page = null }
    }

    private class Writer(val pages: Pages, val footer: String) {
        var canvas: Canvas? = null
        var y = 0f
        var n = 0

        fun newPage() {
            finish()
            n++
            canvas = pages.begin(n, W, H)
            y = M
        }

        fun finish() {
            val c = canvas ?: return
            val fp = paint(7.5f, MUTED)
            c.drawLine(M, H - 30f, W - M, H - 30f, Paint().apply { color = RULE; strokeWidth = 0.6f })
            c.drawText(footer, M, H - 18f, fp)
            val pn = "Page $n"
            c.drawText(pn, W - M - fp.measureText(pn), H - 18f, fp)
            pages.end()
            canvas = null
        }

        /** Room for [h] points, else a new page. */
        fun need(h: Float) { if (y + h > H - 42f) newPage() }

        fun text(t: String, p: TextPaint, x: Float = M, width: Float = CONTENT, gapAfter: Float = 2f) {
            val l = layout(t, p, width)
            need(l.height.toFloat())
            val c = canvas!!
            c.save(); c.translate(x, y); l.draw(c); c.restore()
            y += l.height + gapAfter
        }
    }

    /** Draws the launcher icon (vector background and foreground), cropped like the launcher does. */
    private fun logo(ctx: Context, c: Canvas, x: Float, y: Float, size: Float) {
        val bg = ContextCompat.getDrawable(ctx, R.drawable.ic_launcher_background) ?: return
        val fg = ContextCompat.getDrawable(ctx, R.drawable.ic_launcher_foreground) ?: return
        c.save()
        val r = RectF(x, y, x + size, y + size)
        c.clipPath(Path().apply { addRoundRect(r, size * 0.22f, size * 0.22f, Path.Direction.CW) })
        val s = size * 1.5f
        val ox = (x - (s - size) / 2).toInt()
        val oy = (y - (s - size) / 2).toInt()
        bg.setBounds(ox, oy, ox + s.toInt(), oy + s.toInt()); bg.draw(c)
        fg.setBounds(ox, oy, ox + s.toInt(), oy + s.toInt()); fg.draw(c)
        c.restore()
    }

    fun write(ctx: Context, r: ReportInput, out: File): File {
        out.parentFile?.mkdirs()
        val doc = PdfDocument()
        draw(ctx, r, PdfPages(doc))
        out.outputStream().use { doc.writeTo(it) }
        doc.close()
        return out
    }

    /** Lays the report out onto [pages] (A4, points). */
    fun draw(ctx: Context, r: ReportInput, pages: Pages) {
        val footer = "OBD Bench ${r.appVersion} · ${r.data.vinEcu ?: r.profileName} · ${InspectionReport.dateText(r.createdMs)}".replace("  ", " ")
        val w = Writer(pages, footer)
        w.newPage()
        val c = w.canvas!!

        // Header
        logo(ctx, c, M, M, 34f)
        c.drawText("OBD BENCH", M + 44f, M + 12f, paint(8f, MUTED, bold = true).apply { letterSpacing = 0.12f })
        c.drawText(r.title, M + 44f, M + 30f, paint(17f, INK, bold = true))
        val date = InspectionReport.dateText(r.createdMs)
        val dp = paint(9f, MUTED)
        c.drawText(date, W - M - dp.measureText(date), M + 12f, dp)
        w.y = M + 46f
        c.drawLine(M, w.y, W - M, w.y, Paint().apply { color = RULE; strokeWidth = 0.8f })
        w.y += 12f

        val body = paint(9.5f)
        val small = paint(8f, MUTED)
        val keyP = paint(9.5f, MUTED)
        for (s in InspectionReport.sections(r)) {
            w.need(40f)
            w.text(s.title.uppercase(), paint(9f, ACCENT, bold = true).apply { letterSpacing = 0.08f }, gapAfter = 5f)
            for (l in s.lines) when (l) {
                is Line.Kv -> {
                    val kl = layout(l.key, keyP, 130f)
                    val vl = layout(l.value, paint(9.5f, if (l.severity != null && l.severity != Severity.INFO) color(l.severity) else INK), CONTENT - 140f)
                    val h = maxOf(kl.height, vl.height).toFloat()
                    w.need(h)
                    val cc = w.canvas!!
                    cc.save(); cc.translate(M, w.y); kl.draw(cc); cc.restore()
                    cc.save(); cc.translate(M + 140f, w.y); vl.draw(cc); cc.restore()
                    w.y += h + 3f
                }
                is Line.Para -> w.text(l.text, if (l.small) small else paint(9.5f, if (l.severity != null) color(l.severity) else INK, bold = !l.small && l.severity == null), gapAfter = 3f)
                is Line.Item -> {
                    val tl = layout(l.title, paint(9.5f, INK, bold = true), CONTENT - 52f)
                    val dl = if (l.detail.isNotEmpty()) layout(l.detail, small, CONTENT - 52f) else null
                    val h = tl.height + (dl?.height ?: 0) + 2f
                    w.need(h)
                    val cc = w.canvas!!
                    val pill = label(l.severity)
                    val pp = paint(7f, Color.WHITE, bold = true)
                    val pw = pp.measureText(pill) + 8f
                    cc.drawRoundRect(RectF(M, w.y + 1f, M + pw, w.y + 11f), 3f, 3f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = color(l.severity) })
                    cc.drawText(pill, M + 4f, w.y + 8.5f, pp)
                    cc.save(); cc.translate(M + 52f, w.y); tl.draw(cc); cc.restore()
                    dl?.let { cc.save(); cc.translate(M + 52f, w.y + tl.height + 1f); it.draw(cc); cc.restore() }
                    w.y += h + 4f
                }
                is Line.Code -> {
                    val codeP = paint(10f, color(l.severity), bold = true, mono = true)
                    val dl = layout(l.description + if (l.tags.isNotEmpty()) "  [" + l.tags.joinToString(", ") + "]" else "", body, CONTENT - 90f)
                    w.need(dl.height.toFloat())
                    val cc = w.canvas!!
                    cc.drawText(l.code, M + 8f, w.y + 9f, codeP)
                    cc.save(); cc.translate(M + 90f, w.y); dl.draw(cc); cc.restore()
                    w.y += dl.height + 3f
                }
            }
            w.y += 8f
        }
        w.need(30f)
        w.text(InspectionReport.DISCLAIMER, small)
        w.finish()
    }
}
