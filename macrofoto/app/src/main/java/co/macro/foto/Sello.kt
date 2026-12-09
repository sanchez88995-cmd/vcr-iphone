package co.macro.foto

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import java.io.File
import java.util.Calendar
import java.util.Locale

/** Texto del sello, igual al de Timestamp Camera:
 *  4 de diciembre de 2026 13:48
 *  3,378949N 76,509536W
 *  54-60 Carrera 85d
 *  (barrio)
 *  Cali
 *  Valle del Cauca
 */
object Sello {
    private val MESES = arrayOf("enero", "febrero", "marzo", "abril", "mayo", "junio", "julio", "agosto", "septiembre", "octubre", "noviembre", "diciembre")
    private val MES_CORTO = arrayOf("ENE", "FEB", "MAR", "ABR", "MAY", "JUN", "JUL", "AGO", "SEP", "OCT", "NOV", "DIC")

    fun fechaTexto(ms: Long): String {
        val c = Calendar.getInstance().apply { timeInMillis = ms }
        return String.format(Locale.US, "%d de %s de %d %02d:%02d", c.get(Calendar.DAY_OF_MONTH), MESES[c.get(Calendar.MONTH)], c.get(Calendar.YEAR), c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE))
    }

    /** carpeta del día, como la usan hoy: DIC_04_2026 */
    fun carpetaDia(ms: Long): String {
        val c = Calendar.getInstance().apply { timeInMillis = ms }
        return String.format(Locale.US, "%s_%02d_%04d", MES_CORTO[c.get(Calendar.MONTH)], c.get(Calendar.DAY_OF_MONTH), c.get(Calendar.YEAR))
    }

    fun nombreArchivo(ms: Long): String {
        val c = Calendar.getInstance().apply { timeInMillis = ms }
        return String.format(Locale.US, "TimePhoto_%04d%02d%02d_%02d%02d%02d.jpg", c.get(Calendar.YEAR), c.get(Calendar.MONTH) + 1, c.get(Calendar.DAY_OF_MONTH), c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE), c.get(Calendar.SECOND))
    }

    fun coordTexto(lat: Double, lon: Double): String {
        val la = String.format(Locale.US, "%.6f", Math.abs(lat)).replace('.', ',') + (if (lat >= 0) "N" else "S")
        val lo = String.format(Locale.US, "%.6f", Math.abs(lon)).replace('.', ',') + (if (lon >= 0) "E" else "W")
        return "$la $lo"
    }

    fun lineas(ms: Long, lat: Double?, lon: Double?, direccion: List<String>): List<String> {
        val l = ArrayList<String>()
        l.add(fechaTexto(ms))
        if (lat != null && lon != null) l.add(coordTexto(lat, lon)) else l.add("Sin señal GPS")
        l.addAll(direccion.filter { it.isNotBlank() })
        return l
    }

    /** Dibuja el sello abajo a la derecha (y el logo, si hay, abajo a la izquierda). */
    fun dibujar(bmp: Bitmap, lineas: List<String>, logo: File?) {
        val c = Canvas(bmp)
        val base = Math.min(bmp.width, bmp.height).toFloat()
        val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            color = Color.WHITE
            textSize = base * 0.040f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            textAlign = Paint.Align.RIGHT
            setShadowLayer(base * 0.004f, base * 0.0012f, base * 0.0012f, Color.argb(200, 0, 0, 0))
        }
        val margen = base * 0.012f
        val alto = p.textSize * 1.12f
        var y = bmp.height - margen - p.descent()
        for (t in lineas.reversed()) {
            c.drawText(t, bmp.width - margen, y, p)
            y -= alto
        }
        if (logo != null && logo.exists()) {
            try {
                val lb = BitmapFactory.decodeFile(logo.absolutePath)
                if (lb != null) {
                    val h = base * 0.16f
                    val w = h * lb.width / lb.height
                    c.drawBitmap(lb, null, RectF(margen, bmp.height - margen - h, margen + w, bmp.height - margen), Paint(Paint.FILTER_BITMAP_FLAG))
                    lb.recycle()
                }
            } catch (_: Throwable) { }
        }
    }
}
