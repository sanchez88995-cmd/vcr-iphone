package co.vcr.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Base64
import android.view.View
import android.webkit.CookieManager
import android.webkit.GeolocationPermissions
import android.webkit.JavascriptInterface
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.PermissionRequest
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.Toast
import androidx.webkit.WebViewAssetLoader
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

class MainActivity : Activity() {

    companion object {
        const val HOST = "appassets.androidplatform.net"
        const val REQ_ARCHIVO = 41
        const val REQ_CARPETA = 42
        const val REQ_MIC = 43
        const val REQ_GPS = 44
        val RX_FOTO = Regex("""\.(jpe?g|png|webp|gif|bmp|jfif|heic|heif|tiff?|txt|json|csv)$""", RegexOption.IGNORE_CASE)
    }

    private val ui = Handler(Looper.getMainLooper())
    private val hilos = Executors.newFixedThreadPool(2)

    private lateinit var prefs: android.content.SharedPreferences
    private lateinit var contenedor: FrameLayout
    private lateinit var revisor: WebView
    private lateinit var barraPlat: LinearLayout
    private lateinit var tabRev: Button
    private lateinit var tabPlat: Button
    private val hijos = ArrayList<WebView>()
    private var enPlat = false
    private var modo = "revisor"

    private var hookDescargas = ""

    // selector de archivos (<input type=file>)
    private var cbArchivos: ValueCallback<Array<Uri>>? = null
    // carpeta de fotos
    private var cbCarpeta: String? = null
    private val docs = ConcurrentHashMap<Int, Pair<Uri, String>>()          // fotos: id -> (uri, mime)
    private val docsPorUri = ConcurrentHashMap<String, Int>()
    private val dirs = ConcurrentHashMap<Int, Pair<Uri, String>>()          // carpetas: clave -> (árbol, docId)
    private val dirsPorId = ConcurrentHashMap<String, Int>()
    private val contador = java.util.concurrent.atomic.AtomicInteger(0)
    // descargas en curso
    private val dls = ConcurrentHashMap<String, Triple<File, String, String>>() // id -> (tmp, nombre, mime)
    // voz
    private var reconocedor: SpeechRecognizer? = null
    private var sesionVoz = 0
    // ubicación (botón 📍 del dibujo de red)
    private var gpsPend: Pair<String, GeolocationPermissions.Callback>? = null

    // =====================================================================
    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = getSharedPreferences("vcr", MODE_PRIVATE)
        window.statusBarColor = Color.parseColor("#0F2A3D")
        hookDescargas = assets.open("dl_hook.js").bufferedReader().use { it.readText() }
        WebView.setWebContentsDebuggingEnabled(true)
        CookieManager.getInstance().setAcceptCookie(true)

        val raiz = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.parseColor("#0F2A3D")) }

        // ---- pestañas de arriba
        val barraTop = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(Color.parseColor("#0F2A3D"))
            setPadding(dp(6), dp(4), dp(6), dp(4))
        }
        tabRev = boton("Revisor", "#F2C230", "#0F2A3D") { mostrarRevisor() }
        tabPlat = boton("Levantamientos", "#1E3A52", "#FFFFFF") { mostrarPlat() }
        val menu = boton("⋮", "#1E3A52", "#FFFFFF") { v -> abrirMenu(v) }
        barraTop.addView(tabRev, LinearLayout.LayoutParams(0, dp(42), 1f).apply { rightMargin = dp(4) })
        barraTop.addView(tabPlat, LinearLayout.LayoutParams(0, dp(42), 1f).apply { rightMargin = dp(4) })
        barraTop.addView(menu, LinearLayout.LayoutParams(dp(46), dp(42)))
        raiz.addView(barraTop, LinearLayout.LayoutParams(-1, -2))

        // ---- contenido
        contenedor = FrameLayout(this)
        raiz.addView(contenedor, LinearLayout.LayoutParams(-1, 0, 1f))

        // ---- botones de levantamientos (reemplazan los favoritos que se arrastraban)
        barraPlat = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(4), dp(4), dp(4), dp(4))
            setBackgroundColor(Color.parseColor("#10233F"))
        }
        barraPlat.addView(boton("⬇ Amarre VCR", "#16A34A", "#FFFFFF") { correrFavorito("BOOKMARKLET") }, lpBarra())
        barraPlat.addView(boton("🔗 Puente VCR", "#2563EB", "#FFFFFF") { correrFavorito("BOOKMARKLET_PUENTE") }, lpBarra())
        barraPlat.addView(boton("⚡ kWh VCR", "#F2C230", "#0F2A3D") { correrFavorito("BOOKMARKLET_KWH") }, lpBarra())
        barraPlat.addView(boton("📋 Control", "#7C3AED", "#FFFFFF") { correrFavorito("BOOKMARKLET_CTRL") }, lpBarra())
        barraPlat.addView(boton("📊 Mi trabajo", "#0E7490", "#FFFFFF") { correrFavorito("BOOKMARKLET_TRAB") }, lpBarra())
        barraPlat.addView(boton("⟳", "#334155", "#FFFFFF") { hijos.lastOrNull()?.reload() }, lpBarra())
        val scroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(barraPlat) }
        scroll.visibility = View.GONE
        raiz.addView(scroll, LinearLayout.LayoutParams(-1, -2))
        barraPlat.tag = scroll

        setContentView(raiz)

        revisor = WebView(this)
        configurar(revisor, true)
        contenedor.addView(revisor, FrameLayout.LayoutParams(-1, -1))

        val m = prefs.getString("modo", null)
        if (m == null) elegirModo(true) else { modo = m; cargarRevisor() }
        pedirMic()
    }

    private fun lpBarra() = LinearLayout.LayoutParams(-2, dp(44)).apply { rightMargin = dp(4) }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun boton(txt: String, fondo: String, color: String, click: (View) -> Unit): Button =
        Button(this).apply {
            text = txt
            isAllCaps = false
            textSize = 14f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor(color))
            setBackgroundColor(Color.parseColor(fondo))
            setPadding(dp(12), 0, dp(12), 0)
            minWidth = 0; minimumWidth = 0
            stateListAnimator = null
            setOnClickListener { click(it) }
        }

    // =====================================================================
    // modo supervisor / técnico
    private fun elegirModo(primeraVez: Boolean) {
        AlertDialog.Builder(this)
            .setTitle("¿Cómo vas a usar la app?")
            .setItems(arrayOf("Supervisor / Calidad (Revisor VCR)", "Técnico (Digitador VCR)")) { _, i ->
                modo = if (i == 0) "revisor" else "tecnico"
                prefs.edit().putString("modo", modo).apply()
                cargarRevisor()
            }
            .setCancelable(!primeraVez)
            .show()
    }

    private fun cargarRevisor() {
        tabRev.text = if (modo == "tecnico") "Digitador" else "Revisor"
        revisor.loadUrl("https://$HOST/assets/" + (if (modo == "tecnico") "tecnico.html" else "revisor.html"))
        mostrarRevisor()
    }

    private fun abrirMenu(v: View) {
        val p = PopupMenu(this, v)
        p.menu.add(0, 1, 0, if (modo == "tecnico") "Cambiar a Supervisor" else "Cambiar a Técnico")
        p.menu.add(0, 2, 1, "Recargar revisor")
        p.menu.add(0, 3, 2, "Cerrar pestaña de levantamientos")
        p.setOnMenuItemClickListener {
            when (it.itemId) {
                1 -> { modo = if (modo == "tecnico") "revisor" else "tecnico"; prefs.edit().putString("modo", modo).apply(); cargarRevisor() }
                2 -> revisor.reload()
                3 -> hijos.lastOrNull()?.let { w -> cerrarHijo(w) }
            }
            true
        }
        p.show()
    }

    // =====================================================================
    // pestañas
    private fun pintarTabs() {
        tabRev.setBackgroundColor(Color.parseColor(if (enPlat) "#1E3A52" else "#F2C230"))
        tabRev.setTextColor(Color.parseColor(if (enPlat) "#FFFFFF" else "#0F2A3D"))
        tabPlat.setBackgroundColor(Color.parseColor(if (enPlat) "#F2C230" else "#1E3A52"))
        tabPlat.setTextColor(Color.parseColor(if (enPlat) "#0F2A3D" else "#FFFFFF"))
        (barraPlat.tag as View).visibility = if (enPlat) View.VISIBLE else View.GONE
    }

    private fun mostrarRevisor() {
        enPlat = false
        revisor.visibility = View.VISIBLE
        hijos.forEach { it.visibility = View.GONE }
        pintarTabs()
    }

    private fun mostrarPlat() {
        if (hijos.isEmpty()) {
            // la pestaña la abre el revisor (window.open) para que el puente quede enlazado
            revisor.evaluateJavascript("typeof plConectar==='function'?(plConectar(),'ok'):'no'") { r ->
                if (r?.contains("ok") != true) aviso("El revisor aún no ha cargado, espera un segundo y vuelve a tocar.")
            }
            return
        }
        enPlat = true
        revisor.visibility = View.GONE
        hijos.forEachIndexed { i, w -> w.visibility = if (i == hijos.size - 1) View.VISIBLE else View.GONE }
        pintarTabs()
    }

    // =====================================================================
    // WebViews
    @SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
    private fun configurar(w: WebView, esRevisor: Boolean) {
        val s = w.settings
        s.javaScriptEnabled = true
        s.domStorageEnabled = true
        s.databaseEnabled = true
        s.allowFileAccess = false
        s.allowContentAccess = true
        s.setSupportMultipleWindows(true)
        s.javaScriptCanOpenWindowsAutomatically = true
        s.mediaPlaybackRequiresUserGesture = false
        s.loadWithOverviewMode = true
        s.useWideViewPort = true
        s.builtInZoomControls = true
        s.displayZoomControls = false
        s.setSupportZoom(true)
        s.cacheMode = WebSettings.LOAD_DEFAULT
        s.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
        @Suppress("DEPRECATION")
        s.setGeolocationEnabled(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(w, true)
        w.setBackgroundColor(Color.WHITE)

        if (esRevisor) {
            w.addJavascriptInterface(PuenteApp(), "AndroidApp")
            val cargador = WebViewAssetLoader.Builder()
                .setDomain(HOST)
                .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(this))
                .addPathHandler("/f/", WebViewAssetLoader.PathHandler { ruta -> servirFoto(ruta) })
                .addPathHandler("/d/", WebViewAssetLoader.PathHandler { ruta -> servirDescarga(ruta) })
                .build()
            w.webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                    val u = request.url
                    val ruta = u.path ?: ""
                    if (u.host == HOST && ruta.startsWith("/f/")) {
                        val rango = request.requestHeaders?.entries?.firstOrNull { it.key.equals("Range", true) }?.value
                        if (rango != null) servirRango(ruta.removePrefix("/f/"), rango)?.let { return it }
                    }
                    return cargador.shouldInterceptRequest(u)
                }

                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    val u = request.url
                    if (u.host == HOST || !request.isForMainFrame) return false
                    val esq = u.scheme ?: ""
                    if (esq == "about" || esq == "blob" || esq == "data" || esq == "javascript") return false
                    // enlaces externos del revisor (Google Maps, etc.) → navegador del teléfono
                    try { startActivity(Intent(Intent.ACTION_VIEW, u)) } catch (e: Exception) { }
                    return true
                }
            }
        } else {
            w.addJavascriptInterface(PuenteDescargas(), "AndroidDl")
            w.webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    val esq = request.url.scheme ?: ""
                    if (esq == "http" || esq == "https" || esq == "about" || esq == "blob" || esq == "data") return false
                    try { startActivity(Intent(Intent.ACTION_VIEW, request.url)) } catch (e: Exception) { }
                    return true
                }

                override fun onPageFinished(view: WebView, url: String?) {
                    view.evaluateJavascript(hookDescargas, null)
                }
            }
            // descargas normales (enlaces http) de levantamientos → navegador del teléfono
            w.setDownloadListener { url, _, _, _, _ ->
                if (url.startsWith("http")) try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } catch (e: Exception) { }
            }
        }
        w.webChromeClient = Cromo()
    }

    private inner class Cromo : WebChromeClient() {
        override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message): Boolean {
            val hijo = WebView(this@MainActivity)
            configurar(hijo, false)
            contenedor.addView(hijo, FrameLayout.LayoutParams(-1, -1))
            hijos.add(hijo)
            val t = resultMsg.obj as WebView.WebViewTransport
            t.webView = hijo
            resultMsg.sendToTarget()
            mostrarPlat()
            return true
        }

        override fun onCloseWindow(window: WebView) { cerrarHijo(window) }

        override fun onPermissionRequest(request: PermissionRequest) {
            ui.post {
                val ok = request.resources.filter {
                    it == PermissionRequest.RESOURCE_AUDIO_CAPTURE && micOk()
                }.toTypedArray()
                if (ok.isNotEmpty()) request.grant(ok) else request.deny()
            }
        }

        override fun onGeolocationPermissionsShowPrompt(origin: String, callback: GeolocationPermissions.Callback) {
            if (gpsOk()) { callback.invoke(origin, true, false); return }
            gpsPend = origin to callback
            requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION), REQ_GPS)
        }

        override fun onShowFileChooser(view: WebView, cb: ValueCallback<Array<Uri>>, params: WebChromeClient.FileChooserParams): Boolean {
            cbArchivos?.onReceiveValue(null)
            cbArchivos = cb
            val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
                putExtra(Intent.EXTRA_ALLOW_MULTIPLE, params.mode == WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE)
            }
            return try { startActivityForResult(i, REQ_ARCHIVO); true }
            catch (e: Exception) { cbArchivos = null; false }
        }

        override fun onJsAlert(view: WebView, url: String?, message: String?, result: JsResult): Boolean {
            AlertDialog.Builder(this@MainActivity).setMessage(message)
                .setPositiveButton("Aceptar") { _, _ -> result.confirm() }
                .setOnCancelListener { result.cancel() }.show()
            return true
        }

        override fun onJsConfirm(view: WebView, url: String?, message: String?, result: JsResult): Boolean {
            AlertDialog.Builder(this@MainActivity).setMessage(message)
                .setPositiveButton("Aceptar") { _, _ -> result.confirm() }
                .setNegativeButton("Cancelar") { _, _ -> result.cancel() }
                .setOnCancelListener { result.cancel() }.show()
            return true
        }

        override fun onJsPrompt(view: WebView, url: String?, message: String?, defaultValue: String?, result: JsPromptResult): Boolean {
            val campo = EditText(this@MainActivity).apply { setText(defaultValue ?: "") }
            AlertDialog.Builder(this@MainActivity).setMessage(message).setView(campo)
                .setPositiveButton("Aceptar") { _, _ -> result.confirm(campo.text.toString()) }
                .setNegativeButton("Cancelar") { _, _ -> result.cancel() }
                .setOnCancelListener { result.cancel() }.show()
            return true
        }
    }

    private fun cerrarHijo(w: WebView) {
        hijos.remove(w)
        contenedor.removeView(w)
        try { w.stopLoading(); w.destroy() } catch (e: Exception) { }
        if (hijos.isEmpty()) mostrarRevisor() else if (enPlat) mostrarPlat()
    }

    // =====================================================================
    // favoritos (bookmarklets) como botones
    private fun correrFavorito(nombre: String) {
        val hijo = hijos.lastOrNull()
        if (hijo == null) { mostrarPlat(); return }
        revisor.evaluateJavascript("(typeof $nombre==='string')?decodeURIComponent($nombre.slice(11)):''") { r ->
            val codigo = if (r == null || r == "null") "" else try { JSONArray("[$r]").getString(0) } catch (e: Exception) { "" }
            if (codigo.isBlank()) { aviso("No encontré ese botón en el revisor (recárgalo)."); return@evaluateJavascript }
            hijo.evaluateJavascript(hookDescargas + "\n;" + codigo, null)
        }
    }

    // =====================================================================
    // puente JS ↔ Android para el revisor
    open inner class PuenteDescargas {
        @JavascriptInterface fun dlInicio(id: String, nombre: String, mime: String) {
            val limpio = nombre.replace(Regex("""[\\/:*?"<>|]"""), "_").ifBlank { "archivo" }
            val tmp = File(File(cacheDir, "tmp").apply { mkdirs() }, id)
            tmp.delete()
            dls[id] = Triple(tmp, limpio, mime.ifBlank { "application/octet-stream" })
        }

        @JavascriptInterface fun dlParte(id: String, b64: String) {
            val d = dls[id] ?: return
            FileOutputStream(d.first, true).use { it.write(Base64.decode(b64, Base64.DEFAULT)) }
        }

        @JavascriptInterface fun dlError(id: String) { dls.remove(id)?.first?.delete(); aviso("No se pudo guardar el archivo") }

        @JavascriptInterface fun dlFin(id: String) {
            val d = dls.remove(id) ?: return
            val (tmp, nombre, mime) = d
            val destino = File(File(cacheDir, "d").apply { mkdirs() }, nombre)
            destino.delete(); tmp.renameTo(destino)
            val guardado = guardarEnDescargas(destino, nombre, mime)
            val que = when {
                this !is PuenteApp && Regex("""^AMARRE_.*\.(csv|xlsx?|txt)$""", RegexOption.IGNORE_CASE).matches(nombre) -> "amarre"
                this !is PuenteApp && nombre.lowercase().endsWith(".zip") -> "zip"
                this !is PuenteApp && Regex("""^CONTROL_SUPERVISION_.*\.json$""", RegexOption.IGNORE_CASE).matches(nombre) -> "ctl"
                else -> ""
            }
            ui.post {
                aviso(if (guardado) "Guardado en Descargas/VCR: $nombre" else "Listo: $nombre")
                if (que.isNotEmpty()) {
                    val url = "/d/" + URLEncoder.encode(nombre, "UTF-8").replace("+", "%20")
                    revisor.evaluateJavascript("window.__appCargar&&__appCargar(${JSONObject.quote(url)},${JSONObject.quote(nombre)},${JSONObject.quote(mime)},'$que')", null)
                    mostrarRevisor()
                }
            }
        }

        @JavascriptInterface fun aviso(txt: String) { ui.post { this@MainActivity.aviso(txt) } }
    }

    inner class PuenteApp : PuenteDescargas() {
        @JavascriptInterface fun elegirCarpeta(cb: String) {
            ui.post {
                cbCarpeta = cb
                try { startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), REQ_CARPETA) }
                catch (e: Exception) { responderCarpeta(cb, null, "No hay selector de carpetas en este teléfono") }
            }
        }

        @JavascriptInterface fun micPermiso(): Boolean {
            if (!micOk()) ui.post { pedirMic() }
            return micOk()
        }

        @JavascriptInterface fun vozIniciar(lang: String, parciales: Boolean, alternativas: Int) {
            ui.post { iniciarVoz(lang, parciales, alternativas) }
        }

        @JavascriptInterface fun vozParar() { ui.post { reconocedor?.stopListening() } }

        @JavascriptInterface fun vozCancelar() { ui.post { sesionVoz++; reconocedor?.cancel() } }
    }

    // =====================================================================
    // descargas → carpeta pública Descargas/VCR
    private fun guardarEnDescargas(f: File, nombre: String, mime: String): Boolean = try {
        val cv = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, nombre)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/VCR")
        }
        val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv)
        if (uri != null) {
            contentResolver.openOutputStream(uri)?.use { out -> FileInputStream(f).use { it.copyTo(out) } }
            true
        } else false
    } catch (e: Exception) { false }

    private fun servirDescarga(ruta: String): WebResourceResponse? {
        val nombre = ruta
        val f = File(File(cacheDir, "d"), nombre)
        if (!f.exists() || f.parentFile?.canonicalPath != File(cacheDir, "d").canonicalPath) return null
        return WebResourceResponse("application/octet-stream", null, FileInputStream(f))
    }

    // =====================================================================
    // carpeta de fotos (sin copiar ni modificar nada: solo lectura)
    private fun responderCarpeta(cb: String, nombre: String?, error: String?, clave: Int = -1) {
        val js = "window.__appCarpetaRes&&__appCarpetaRes(${JSONObject.quote(cb)},${if (nombre == null) "null" else JSONObject.quote(nombre)},${if (error == null) "null" else JSONObject.quote(error)},$clave)"
        ui.post { revisor.evaluateJavascript(js, null) }
    }

    private fun claveDir(arbol: Uri, docId: String): Int =
        dirsPorId.getOrPut("$arbol|$docId") { val k = contador.incrementAndGet(); dirs[k] = arbol to docId; k }

    private fun claveFoto(uri: Uri, mime: String): Int =
        docsPorUri.getOrPut(uri.toString()) { val k = contador.incrementAndGet(); docs[k] = uri to mime; k }

    // la carpeta elegida: solo se lee su nombre; lo de adentro se lista carpeta por carpeta cuando el revisor lo pide
    private fun abrirArbol(cb: String, arbol: Uri) {
        hilos.execute {
            try {
                try { contentResolver.takePersistableUriPermission(arbol, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (e: Exception) { }
                val raizId = DocumentsContract.getTreeDocumentId(arbol)
                var nombreRaiz = "carpeta"
                contentResolver.query(
                    DocumentsContract.buildDocumentUriUsingTree(arbol, raizId),
                    arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null
                )?.use { c -> if (c.moveToFirst()) nombreRaiz = c.getString(0) ?: nombreRaiz }
                responderCarpeta(cb, nombreRaiz, null, claveDir(arbol, raizId))
            } catch (e: Exception) {
                responderCarpeta(cb, null, "No pude abrir la carpeta: " + (e.message ?: e.toString()))
            }
        }
    }

    // contenido de una carpeta (un solo nivel): subcarpetas + fotos/archivos de texto
    private fun listarCarpeta(clave: Int): String {
        val (arbol, docId) = dirs[clave] ?: return "[]"
        val lista = JSONArray()
        for (fila in hijosDe(arbol, docId)) {
            val did = fila.id ?: continue
            val nom = fila.nombre ?: continue
            if (fila.mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                lista.put(JSONObject().put("k", "d").put("n", nom).put("d", claveDir(arbol, did)))
            } else if (RX_FOTO.containsMatchIn(nom)) {
                val id = claveFoto(DocumentsContract.buildDocumentUriUsingTree(arbol, did), fila.mime)
                lista.put(JSONObject().put("k", "f").put("n", nom).put("i", id).put("t", fila.mime).put("m", fila.mod).put("s", fila.tam))
            }
        }
        return lista.toString()
    }

    private fun servirRango(ruta: String, rango: String): WebResourceResponse? {
        val id = ruta.substringBefore('?').toIntOrNull() ?: return null
        val (uri, mime) = docs[id] ?: return null
        val m = Regex("""bytes=(\d+)-(\d*)""").find(rango) ?: return null
        val ini = m.groupValues[1].toLong()
        val fin = m.groupValues[2].toLongOrNull()
        return try {
            val datos = contentResolver.openInputStream(uri)?.use { ins ->
                var saltar = ini
                while (saltar > 0) { val k = ins.skip(saltar); if (k <= 0) break; saltar -= k }
                var falta = if (fin != null) (fin - ini + 1).coerceAtMost(64L * 1024 * 1024).toInt() else Int.MAX_VALUE
                val out = ByteArrayOutputStream()
                val b = ByteArray(65536)
                while (falta > 0) { val r = ins.read(b, 0, minOf(b.size, falta)); if (r < 0) break; out.write(b, 0, r); falta -= r }
                out.toByteArray()
            } ?: return null
            WebResourceResponse(
                mime.ifBlank { "application/octet-stream" }, null, 206, "Partial Content",
                mapOf("Content-Range" to "bytes $ini-${ini + datos.size - 1}/*", "Accept-Ranges" to "bytes", "Content-Length" to datos.size.toString()),
                ByteArrayInputStream(datos)
            )
        } catch (e: Exception) { null }
    }

    private class Fila(val id: String?, val nombre: String?, val mime: String, val mod: Long, val tam: Long)

    // Google Drive a veces responde "cargando" la primera vez: se espera y se vuelve a pedir
    private fun hijosDe(arbol: Uri, id: String): List<Fila> {
        val u = DocumentsContract.buildChildDocumentsUriUsingTree(arbol, id)
        val cols = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
            DocumentsContract.Document.COLUMN_SIZE
        )
        var intento = 0
        while (true) {
            val filas = ArrayList<Fila>()
            var cargando = false
            contentResolver.query(u, cols, null, null, null)?.use { c ->
                cargando = c.extras?.getBoolean(DocumentsContract.EXTRA_LOADING, false) == true
                while (c.moveToNext()) {
                    filas.add(Fila(c.getString(0), c.getString(1), c.getString(2) ?: "", if (c.isNull(3)) 0L else c.getLong(3), if (c.isNull(4)) 0L else c.getLong(4)))
                }
            }
            if (!cargando || intento >= 40) return filas
            intento++
            Thread.sleep(500)
        }
    }

    private fun servirFoto(ruta: String): WebResourceResponse? {
        if (ruta.startsWith("h/")) {
            val clave = ruta.removePrefix("h/").substringBefore('?').toIntOrNull() ?: return null
            return try {
                WebResourceResponse("application/json", "UTF-8", listarCarpeta(clave).byteInputStream(Charsets.UTF_8))
            } catch (e: Exception) { null }
        }
        val id = ruta.substringBefore('?').toIntOrNull() ?: return null
        val (uri, mime) = docs[id] ?: return null
        return try {
            WebResourceResponse(mime.ifBlank { "application/octet-stream" }, null, contentResolver.openInputStream(uri))
        } catch (e: Exception) { null }
    }

    // =====================================================================
    // voz (SpeechRecognizer de Android)
    private fun micOk() = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun gpsOk() = checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
        checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_GPS) {
            val p = gpsPend; gpsPend = null
            p?.second?.invoke(p.first, gpsOk(), false)
        }
    }

    private fun pedirMic() {
        if (!micOk()) requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_MIC)
    }

    private fun vozJs(o: JSONObject) {
        revisor.evaluateJavascript("window.__appVoz&&__appVoz($o)", null)
    }

    private fun iniciarVoz(lang: String, parciales: Boolean, alternativas: Int) {
        val ses = ++sesionVoz
        if (!micOk()) {
            pedirMic()
            vozJs(JSONObject().put("tipo", "error").put("error", "not-allowed"))
            vozJs(JSONObject().put("tipo", "fin"))
            return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            aviso("Este teléfono no tiene reconocimiento de voz (instala o actualiza la app de Google).")
            vozJs(JSONObject().put("tipo", "error").put("error", "service-not-allowed"))
            vozJs(JSONObject().put("tipo", "fin"))
            return
        }
        try { reconocedor?.destroy() } catch (e: Exception) { }
        val r = SpeechRecognizer.createSpeechRecognizer(this)
        reconocedor = r
        r.setRecognitionListener(object : RecognitionListener {
            fun vivo() = ses == sesionVoz
            fun textos(b: Bundle?): Pair<JSONArray, JSONArray> {
                val t = JSONArray(); val c = JSONArray()
                val lt = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION) ?: arrayListOf()
                val lc = b?.getFloatArray(SpeechRecognizer.CONFIDENCE_SCORES)
                lt.forEachIndexed { i, s -> t.put(s); c.put((lc?.getOrNull(i) ?: 0f).toDouble()) }
                return t to c
            }
            override fun onReadyForSpeech(params: Bundle?) { if (vivo()) vozJs(JSONObject().put("tipo", "inicio")) }
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onError(error: Int) {
                if (!vivo()) return
                val e = when (error) {
                    SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "no-speech"
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "not-allowed"
                    SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "network"
                    SpeechRecognizer.ERROR_AUDIO -> "audio-capture"
                    else -> "aborted"
                }
                vozJs(JSONObject().put("tipo", "error").put("error", e))
                vozJs(JSONObject().put("tipo", "fin"))
            }
            override fun onResults(results: Bundle?) {
                if (!vivo()) return
                val (t, c) = textos(results)
                if (t.length() > 0) vozJs(JSONObject().put("tipo", "res").put("textos", t).put("conf", c))
                vozJs(JSONObject().put("tipo", "fin"))
            }
            override fun onPartialResults(partialResults: Bundle?) {
                if (!vivo() || !parciales) return
                val (t, c) = textos(partialResults)
                if (t.length() > 0 && t.optString(0).isNotBlank()) vozJs(JSONObject().put("tipo", "parcial").put("textos", t).put("conf", c))
            }
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, lang)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, lang)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, parciales)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, alternativas.coerceIn(1, 5))
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, packageName)
            // da más tiempo antes de cortar por silencio
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 2500L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 2500L)
        }
        try { r.startListening(i) } catch (e: Exception) {
            vozJs(JSONObject().put("tipo", "error").put("error", "aborted"))
            vozJs(JSONObject().put("tipo", "fin"))
        }
    }

    // =====================================================================
    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        when (requestCode) {
            REQ_ARCHIVO -> {
                val cb = cbArchivos; cbArchivos = null
                if (cb == null) return
                if (resultCode != RESULT_OK || data == null) { cb.onReceiveValue(null); return }
                val uris = ArrayList<Uri>()
                data.clipData?.let { cd -> for (k in 0 until cd.itemCount) uris.add(cd.getItemAt(k).uri) }
                if (uris.isEmpty()) data.data?.let { uris.add(it) }
                cb.onReceiveValue(if (uris.isEmpty()) null else uris.toTypedArray())
            }
            REQ_CARPETA -> {
                val cb = cbCarpeta ?: return
                cbCarpeta = null
                val arbol = data?.data
                if (resultCode != RESULT_OK || arbol == null) responderCarpeta(cb, null, null)
                else abrirArbol(cb, arbol)
            }
        }
    }

    override fun onPause() {
        super.onPause()
        CookieManager.getInstance().flush()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        val hijo = hijos.lastOrNull()
        if (enPlat && hijo != null) {
            if (hijo.canGoBack()) hijo.goBack() else mostrarRevisor()
            return
        }
        if (revisor.canGoBack()) { revisor.goBack(); return }
        AlertDialog.Builder(this).setMessage("¿Salir de la app? Lo revisado queda guardado.")
            .setPositiveButton("Salir") { _, _ -> finish() }
            .setNegativeButton("Seguir", null).show()
    }

    override fun onDestroy() {
        try { reconocedor?.destroy() } catch (e: Exception) { }
        hijos.forEach { try { it.destroy() } catch (e: Exception) { } }
        try { revisor.destroy() } catch (e: Exception) { }
        super.onDestroy()
    }

    private fun aviso(t: String) {
        ui.post { Toast.makeText(this, t, Toast.LENGTH_LONG).show() }
    }
}
