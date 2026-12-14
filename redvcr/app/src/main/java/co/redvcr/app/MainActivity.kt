package co.redvcr.app

import android.Manifest
import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.Base64
import android.webkit.GeolocationPermissions
import android.webkit.JavascriptInterface
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.webkit.WebViewAssetLoader
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.zip.ZipInputStream

/**
 * Red VCR: la app web (assets/index.html) dentro de un WebView, con:
 *  - "Compartir → Red VCR" y "Abrir con → Red VCR": los puntos del Garmin (GPX/KML/KMZ o texto) entran directo a la app
 *  - descargas (PDF, Excel, GPX, KML) que quedan en Descargas/Red VCR
 *  - GPS del celular, selector de archivos y botón Atrás
 * Todo se guarda en el equipo (localStorage / IndexedDB de la app): funciona sin internet.
 */
class MainActivity : ComponentActivity() {
    private lateinit var web: WebView
    private var listo = false
    private val pendientes = ArrayList<Pair<String, String>>()
    private var subirArchivos: ValueCallback<Array<Uri>>? = null
    private var gpsCallback: GeolocationPermissions.Callback? = null
    private var gpsOrigen: String? = null

    private val elegirArchivos = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val cb = subirArchivos; subirArchivos = null
        if (cb == null) return@registerForActivityResult
        val d = r.data
        val uris = ArrayList<Uri>()
        if (r.resultCode == RESULT_OK && d != null) {
            val clip = d.clipData
            if (clip != null) for (i in 0 until clip.itemCount) uris.add(clip.getItemAt(i).uri)
            else d.data?.let { uris.add(it) }
        }
        cb.onReceiveValue(uris.toTypedArray())
    }
    private val pedirGps = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { m ->
        val ok = m.values.any { it }
        gpsCallback?.invoke(gpsOrigen, ok, false)
        gpsCallback = null
        if (!ok) Toast.makeText(this, "Sin permiso de ubicación: el GPS del celular no funciona", Toast.LENGTH_LONG).show()
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        web = WebView(this)
        setContentView(web)
        val cargador = WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(this))
            .build()
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            setGeolocationEnabled(true)
            allowFileAccess = false
            allowContentAccess = true
            mediaPlaybackRequiresUserGesture = false
            cacheMode = WebSettings.LOAD_DEFAULT
            builtInZoomControls = false
            displayZoomControls = false
            textZoom = 100
            offscreenPreRaster = true
        }
        val noche = (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) == android.content.res.Configuration.UI_MODE_NIGHT_YES
        web.setBackgroundColor(if (noche) 0xFF000000.toInt() else 0xFFF2F2F7.toInt())
        web.addJavascriptInterface(Puente(), "AndroidRV")
        web.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                cargador.shouldInterceptRequest(request.url)

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val u = request.url
                if (u.host == "appassets.androidplatform.net") return false
                if (!request.isForMainFrame) return false
                // enlaces de afuera (Google Maps, etc.) se abren en su app
                try { startActivity(Intent(Intent.ACTION_VIEW, u)) } catch (_: Exception) { }
                return true
            }
        }
        web.webChromeClient = object : WebChromeClient() {
            override fun onGeolocationPermissionsShowPrompt(origin: String, callback: GeolocationPermissions.Callback) {
                val ya = ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
                if (ya) callback.invoke(origin, true, false)
                else { gpsCallback = callback; gpsOrigen = origin; pedirGps.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)) }
            }

            override fun onShowFileChooser(view: WebView, cb: ValueCallback<Array<Uri>>, p: FileChooserParams): Boolean {
                subirArchivos?.onReceiveValue(null)
                subirArchivos = cb
                val i = Intent(Intent.ACTION_GET_CONTENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "*/*"   // los GPX no tienen un tipo fijo en Android: se muestran todos los archivos
                    putExtra(Intent.EXTRA_ALLOW_MULTIPLE, p.mode == FileChooserParams.MODE_OPEN_MULTIPLE)
                }
                return try { elegirArchivos.launch(Intent.createChooser(i, "Escoge el archivo")); true } catch (e: Exception) { subirArchivos = null; false }
            }
        }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                web.evaluateJavascript("(window.RV_atras && RV_atras()) ? '1' : '0'") { r ->
                    if (r?.contains("1") != true) { isEnabled = false; onBackPressedDispatcher.onBackPressed(); isEnabled = true }
                }
            }
        })
        if (savedInstanceState != null) web.restoreState(savedInstanceState)
        else web.loadUrl("https://appassets.androidplatform.net/assets/index.html")
        recibir(intent)
    }

    override fun onSaveInstanceState(outState: Bundle) { super.onSaveInstanceState(outState); web.saveState(outState) }

    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); setIntent(intent); recibir(intent) }

    // ---------- lo que llega de otras apps
    @Suppress("DEPRECATION")
    private fun recibir(i: Intent?) {
        if (i == null) return
        val uris = ArrayList<Uri>()
        when (i.action) {
            Intent.ACTION_SEND -> {
                i.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)?.let { uris.add(it) }
                if (uris.isEmpty()) {
                    val t = (i.getStringExtra(Intent.EXTRA_TEXT) ?: "") + "\n" + (i.getStringExtra(Intent.EXTRA_SUBJECT) ?: "")
                    if (t.isNotBlank()) entregar("Texto compartido", t)
                }
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                i.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)?.let { uris.addAll(it) }
            }
            Intent.ACTION_VIEW -> i.data?.let { uris.add(it) }
        }
        i.clipData?.let { c -> for (k in 0 until c.itemCount) c.getItemAt(k).uri?.let { if (!uris.contains(it)) uris.add(it) } }
        for (u in uris) {
            try {
                val nombre = nombreDe(u)
                val bytes = contentResolver.openInputStream(u)?.use { it.readBytes() } ?: continue
                entregar(nombre, textoDe(bytes))
            } catch (e: Exception) {
                Toast.makeText(this, "No pude leer lo compartido: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }
        // que al volver a la app no se reciba otra vez lo mismo
        i.action = Intent.ACTION_MAIN; i.data = null
        i.removeExtra(Intent.EXTRA_STREAM); i.removeExtra(Intent.EXTRA_TEXT)
    }

    // KMZ (zip): se saca el KML de adentro; lo demás se pasa como texto
    private fun textoDe(b: ByteArray): String {
        if (b.size > 4 && b[0] == 'P'.code.toByte() && b[1] == 'K'.code.toByte()) {
            ZipInputStream(b.inputStream()).use { z ->
                var e = z.nextEntry
                while (e != null) {
                    val n = e.name.lowercase()
                    if (n.endsWith(".kml") || n.endsWith(".gpx")) { val o = ByteArrayOutputStream(); z.copyTo(o); return o.toString("UTF-8") }
                    e = z.nextEntry
                }
            }
        }
        return String(b, Charsets.UTF_8)
    }

    private fun nombreDe(u: Uri): String {
        try {
            contentResolver.query(u, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) { val s = c.getString(0); if (!s.isNullOrBlank()) return s }
            }
        } catch (_: Exception) { }
        return u.lastPathSegment ?: "compartido"
    }

    private fun entregar(nombre: String, texto: String) {
        synchronized(pendientes) { pendientes.add(nombre to texto) }
        if (listo) vaciar()
    }

    private fun vaciar() {
        val l: List<Pair<String, String>>
        synchronized(pendientes) { l = ArrayList(pendientes); pendientes.clear() }
        for ((n, t) in l) web.post { web.evaluateJavascript("window.RV_recibir && RV_recibir(${JSONObject.quote(n)}, ${JSONObject.quote(t)})", null) }
    }

    // ---------- lo que la página le pide al celular
    inner class Puente {
        @JavascriptInterface
        fun listo() { listo = true; runOnUiThread { vaciar() } }

        // descargas: quedan en Descargas/Red VCR y se puede compartir de una vez
        @JavascriptInterface
        fun guardar(nombre: String, tipo: String, b64: String) {
            try {
                val datos = Base64.decode(b64, Base64.DEFAULT)
                val v = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, nombre)
                    put(MediaStore.Downloads.MIME_TYPE, tipo.ifBlank { "application/octet-stream" })
                    put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Deteccion VCR")
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v) ?: throw Exception("sin espacio")
                contentResolver.openOutputStream(uri)?.use { it.write(datos) }
                v.clear(); v.put(MediaStore.Downloads.IS_PENDING, 0); contentResolver.update(uri, v, null, null)
                runOnUiThread {
                    Toast.makeText(this@MainActivity, "Guardado en Descargas/Deteccion VCR: $nombre", Toast.LENGTH_LONG).show()
                    try {
                        val s = Intent(Intent.ACTION_SEND).apply { type = tipo; putExtra(Intent.EXTRA_STREAM, uri); addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION) }
                        startActivity(Intent.createChooser(s, "Compartir $nombre"))
                    } catch (_: Exception) { }
                }
            } catch (e: Exception) {
                runOnUiThread { Toast.makeText(this@MainActivity, "No pude guardar $nombre: ${e.message}", Toast.LENGTH_LONG).show() }
            }
        }
    }
}
