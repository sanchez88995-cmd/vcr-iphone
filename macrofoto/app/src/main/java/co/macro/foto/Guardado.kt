package co.macro.foto

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.location.Geocoder
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.exifinterface.media.ExifInterface
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Guardado a prueba de fallas:
 * 1) la cámara escribe la foto original en la memoria interna de la app (carpeta «pendientes») junto con sus datos;
 * 2) se le pone el sello y se guarda en Imágenes/MACRO/<DÍA>/<CARPETA DEL TRAFO>/ (galería del celular);
 * 3) solo cuando la foto final quedó escrita y verificada se borra la copia pendiente.
 * Si el celular se apaga o la app se cierra a mitad, la foto sigue en «pendientes» y se termina al abrir otra vez.
 * La app NUNCA borra fotos de la galería.
 */
object Guardado {
    const val RAIZ = "Pictures/MACRO"

    fun dirPend(ctx: Context): File = File(ctx.filesDir, "pendientes").apply { mkdirs() }

    fun rutaRelativa(dia: String, carpeta: String) = "$RAIZ/$dia/$carpeta/"

    fun pendientes(ctx: Context): Int = dirPend(ctx).listFiles { f -> f.name.endsWith(".json") }?.size ?: 0

    /** Procesa todas las fotos pendientes, en orden. Devuelve cuántas quedaron guardadas. */
    @Synchronized
    fun procesar(ctx: Context, logo: File?, alGuardar: (String, String, Boolean) -> Unit): Int {
        var ok = 0
        val lista = dirPend(ctx).listFiles { f -> f.name.endsWith(".json") }?.sortedBy { it.name } ?: return 0
        for (js in lista) {
            val jpg = File(js.parentFile, js.name.removeSuffix(".json") + ".jpg")
            if (!jpg.exists() || jpg.length() == 0L) {
                // la cámara no alcanzó a escribir la foto: se guarda el registro por si acaso, pero no hay nada que salvar
                if (System.currentTimeMillis() - js.lastModified() > 60_000) js.renameTo(File(js.parentFile, js.name + ".vacio"))
                continue
            }
            val m = try { JSONObject(js.readText()) } catch (e: Exception) { JSONObject() }
            // la cámara todavía puede estar escribiendo la foto: se espera a que avise que terminó (o 20 s)
            if (!m.optBoolean("listo") && System.currentTimeMillis() - jpg.lastModified() < 20_000) continue
            val intentos = m.optInt("intentos", 0)
            m.put("intentos", intentos + 1); js.writeText(m.toString())
            val r = try { guardarUna(ctx, jpg, m, logo, conSello = intentos < 3) } catch (e: Throwable) { false }
            if (r) {
                jpg.delete(); js.delete(); ok++
                alGuardar(m.optString("dia"), m.optString("carpeta"), intentos < 3)
            }
        }
        return ok
    }

    private fun guardarUna(ctx: Context, jpg: File, m: JSONObject, logo: File?, conSello: Boolean): Boolean {
        val ms = m.optLong("ms", jpg.lastModified())
        val dia = m.optString("dia").ifBlank { Sello.carpetaDia(ms) }
        val carpeta = m.optString("carpeta").ifBlank { "SIN_CARPETA" }
        val nombre0 = m.optString("nombre").ifBlank { Sello.nombreArchivo(ms) }
        val lat = if (m.has("lat")) m.getDouble("lat") else null
        val lon = if (m.has("lon")) m.getDouble("lon") else null
        val rel = rutaRelativa(dia, carpeta)
        val cr = ctx.contentResolver
        val col = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)

        // ¿ya quedó guardada antes (la app se cerró justo después de guardar)? Solo cuenta si es ESTA misma foto
        // (misma hora exacta); si hay otra con el mismo nombre, esta se guarda con otro nombre (nunca se pisa ni se pierde).
        var nombre = nombre0
        var n = 1
        while (true) {
            var otra = false
            cr.query(col, arrayOf(MediaStore.Images.Media._ID, MediaStore.Images.Media.SIZE, MediaStore.Images.Media.IS_PENDING, MediaStore.Images.Media.DATE_TAKEN),
                "${MediaStore.Images.Media.RELATIVE_PATH}=? AND ${MediaStore.Images.Media.DISPLAY_NAME}=?", arrayOf(rel, nombre), null)?.use { c ->
                while (c.moveToNext()) {
                    val id = c.getLong(0); val size = c.getLong(1); val pend = c.getInt(2); val tomada = c.getLong(3)
                    val u = ContentUris.withAppendedId(col, id)
                    if (tomada == ms) {
                        if (pend == 0 && size > 1000) return true
                        try { cr.delete(u, null, null) } catch (_: Exception) { }   // registro a medio escribir por esta misma app
                    } else otra = true
                }
            }
            if (!otra) break
            nombre = nombre0.removeSuffix(".jpg") + "_" + (n++) + ".jpg"
        }

        // dirección: la que se tenía al tomar la foto; si no había, se intenta ahora
        val dir = ArrayList<String>()
        m.optJSONArray("dir")?.let { a -> for (i in 0 until a.length()) dir.add(a.getString(i)) }
        if (dir.isEmpty() && lat != null && lon != null) {
            val d = direccion(ctx, lat, lon)
            if (d.isNotEmpty()) { dir.addAll(d); m.put("dir", JSONArray(d)) }
        }

        val cv = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, nombre)
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, rel)
            put(MediaStore.Images.Media.DATE_TAKEN, ms)
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val uri = cr.insert(col, cv) ?: return false
        try {
            var escrito = false
            if (conSello) {
                val bmp = abrirDerecha(jpg)
                if (bmp != null) {
                    try {
                        Sello.dibujar(bmp, Sello.lineas(ms, lat, lon, dir), logo)
                        cr.openOutputStream(uri, "w")?.use { o -> escrito = bmp.compress(Bitmap.CompressFormat.JPEG, 93, o) }
                    } finally { bmp.recycle() }
                }
            }
            if (!escrito) {
                // último recurso: la foto original sin sello (nunca se pierde la foto)
                cr.openOutputStream(uri, "w")?.use { o -> jpg.inputStream().use { it.copyTo(o) } }
            }
            ponerExif(ctx, uri, ms, lat, lon, m, if (escrito) ExifInterface.ORIENTATION_NORMAL else null)
            cr.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
            // verificación: que exista y tenga tamaño
            var bien = false
            cr.query(uri, arrayOf(MediaStore.Images.Media.SIZE), null, null, null)?.use { c -> if (c.moveToFirst()) bien = c.getLong(0) > 1000 }
            if (!bien) { try { cr.delete(uri, null, null) } catch (_: Exception) { }; return false }
            return true
        } catch (e: Throwable) {
            try { cr.delete(uri, null, null) } catch (_: Exception) { }
            return false
        }
    }

    /** Abre la foto original ya derecha (según la orientación de la cámara). Si falta memoria, la abre a la mitad. */
    private fun abrirDerecha(jpg: File): Bitmap? {
        val ori = try { ExifInterface(jpg.absolutePath).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL) } catch (e: Exception) { ExifInterface.ORIENTATION_NORMAL }
        for (s in intArrayOf(1, 2, 3)) {
            try {
                val o = BitmapFactory.Options().apply { inSampleSize = s; inMutable = true; inPreferredConfig = Bitmap.Config.ARGB_8888 }
                val b = BitmapFactory.decodeFile(jpg.absolutePath, o) ?: return null
                val mx = Matrix()
                when (ori) {
                    ExifInterface.ORIENTATION_ROTATE_90 -> mx.postRotate(90f)
                    ExifInterface.ORIENTATION_ROTATE_180 -> mx.postRotate(180f)
                    ExifInterface.ORIENTATION_ROTATE_270 -> mx.postRotate(270f)
                    ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> mx.postScale(-1f, 1f)
                    ExifInterface.ORIENTATION_TRANSPOSE -> { mx.postRotate(90f); mx.postScale(-1f, 1f) }
                    ExifInterface.ORIENTATION_TRANSVERSE -> { mx.postRotate(270f); mx.postScale(-1f, 1f) }
                }
                if (mx.isIdentity) return b
                val r = Bitmap.createBitmap(b, 0, 0, b.width, b.height, mx, true)
                if (r != b) b.recycle()
                return if (r.isMutable) r else r.copy(Bitmap.Config.ARGB_8888, true).also { r.recycle() }
            } catch (e: OutOfMemoryError) {
                System.gc()
            }
        }
        return null
    }

    private fun ponerExif(ctx: Context, uri: Uri, ms: Long, lat: Double?, lon: Double?, m: JSONObject, orientacion: Int?) {
        try {
            ctx.contentResolver.openFileDescriptor(uri, "rw")?.use { pfd ->
                val ex = ExifInterface(pfd.fileDescriptor)
                val f = SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US).format(Date(ms))
                ex.setAttribute(ExifInterface.TAG_DATETIME, f)
                ex.setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, f)
                ex.setAttribute(ExifInterface.TAG_DATETIME_DIGITIZED, f)
                ex.setAttribute(ExifInterface.TAG_MAKE, Build.MANUFACTURER)
                ex.setAttribute(ExifInterface.TAG_MODEL, Build.MODEL)
                ex.setAttribute(ExifInterface.TAG_SOFTWARE, "Macro Foto")
                if (orientacion != null) ex.setAttribute(ExifInterface.TAG_ORIENTATION, orientacion.toString())
                if (lat != null && lon != null) {
                    ex.setLatLong(lat, lon)
                    if (m.has("alt")) ex.setAltitude(m.getDouble("alt"))
                }
                ex.saveAttributes()
            }
        } catch (_: Throwable) { }
    }

    /** Dirección como la escribe Timestamp Camera: «54-60 Carrera 85d», barrio, ciudad, departamento. */
    @Suppress("DEPRECATION")
    fun direccion(ctx: Context, lat: Double, lon: Double): List<String> {
        if (!Geocoder.isPresent()) return emptyList()
        return try {
            val a = Geocoder(ctx, Locale("es", "CO")).getFromLocation(lat, lon, 1)?.firstOrNull() ?: return emptyList()
            val l = ArrayList<String>()
            val calle = listOfNotNull(a.subThoroughfare, a.thoroughfare).joinToString(" ").trim()
            if (calle.isNotBlank()) l.add(calle) else a.featureName?.let { if (!it.matches(Regex("^[0-9+ -]+$"))) l.add(it) }
            a.subLocality?.let { if (it.isNotBlank()) l.add(it) }
            a.locality?.let { if (it.isNotBlank()) l.add(it) }
            a.adminArea?.let { if (it.isNotBlank()) l.add(it) }
            l.distinct()
        } catch (e: Exception) { emptyList() }
    }

    /** Fotos ya guardadas en la carpeta del trafo (para el contador y la galería). */
    fun fotosDe(ctx: Context, dia: String, carpeta: String): List<Uri> {
        val col = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val l = ArrayList<Uri>()
        try {
            ctx.contentResolver.query(col, arrayOf(MediaStore.Images.Media._ID), "${MediaStore.Images.Media.RELATIVE_PATH}=?", arrayOf(rutaRelativa(dia, carpeta)),
                "${MediaStore.Images.Media.DATE_TAKEN} ASC")?.use { c -> while (c.moveToNext()) l.add(ContentUris.withAppendedId(col, c.getLong(0))) }
        } catch (_: Exception) { }
        return l
    }
}
