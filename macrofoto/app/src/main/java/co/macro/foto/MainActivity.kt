package co.macro.foto

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.media.MediaActionSound
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.util.Size
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.OrientationEventListener
import android.view.ScaleGestureDetector
import android.view.Surface
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors

class MainActivity : ComponentActivity() {

    private lateinit var prefs: SharedPreferences
    private val guardador = Executors.newSingleThreadExecutor()   // una foto a la vez, en orden
    private val geo = Executors.newSingleThreadExecutor()
    private val ui = Handler(Looper.getMainLooper())

    private lateinit var visor: PreviewView
    private lateinit var marco: FrameLayout
    private lateinit var selloVivo: TextView
    private lateinit var tCarpeta: TextView
    private lateinit var tInfo: TextView
    private lateinit var miniatura: ImageView
    private lateinit var disparo: View
    private lateinit var destello: View
    private lateinit var bFlash: Button

    private var captura: ImageCapture? = null
    private var camara: Camera? = null
    private var lm: LocationManager? = null
    private var ubic: Location? = null
    private var dirUbic: Location? = null
    private var dirLineas: List<String> = emptyList()
    private var ultimoNombre = ""
    private var ocupado = false
    private val sonido = MediaActionSound()

    private val carpeta get() = prefs.getString("carpeta", "") ?: ""
    private val dia get() = prefs.getString("dia", "") ?: ""
    private val logoFile get() = File(filesDir, "logo.png")
    private val logoActivo get() = prefs.getBoolean("logo", false) && logoFile.exists()

    private val pedirPermisos = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { r ->
        if (r[Manifest.permission.CAMERA] == true || tiene(Manifest.permission.CAMERA)) iniciarCamara()
        else aviso("Sin permiso de cámara la app no puede tomar fotos. Dáselo en Ajustes → Apps → Macro Foto → Permisos.")
        iniciarGps()
        refrescar()
    }
    private val elegirLogo = registerForActivityResult(ActivityResultContracts.GetContent()) { u: Uri? ->
        if (u == null) return@registerForActivityResult
        try {
            contentResolver.openInputStream(u)?.use { i -> logoFile.outputStream().use { i.copyTo(it) } }
            prefs.edit().putBoolean("logo", true).apply()
            Toast.makeText(this, "Logo guardado: sale abajo a la izquierda de cada foto", Toast.LENGTH_LONG).show()
        } catch (e: Exception) { aviso("No pude leer esa imagen.") }
        actualizarSelloVivo()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = getSharedPreferences("macro", Context.MODE_PRIVATE)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.statusBarColor = Color.BLACK
        construirPantalla()
        sonido.load(MediaActionSound.SHUTTER_CLICK)
        val p = arrayListOf(Manifest.permission.CAMERA, Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        p.add(if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES else Manifest.permission.READ_EXTERNAL_STORAGE)
        pedirPermisos.launch(p.toTypedArray())
        orientacion.enable()
        ui.postDelayed(relojSello, 1000)
    }

    override fun onResume() {
        super.onResume()
        procesarPendientes()
        refrescar()
    }

    override fun onDestroy() {
        orientacion.disable()
        ui.removeCallbacks(relojSello)
        try { lm?.removeUpdates(escuchaGps) } catch (_: Exception) { }
        sonido.release()
        super.onDestroy()
    }

    // ---------------------------------------------------------------- pantalla
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun redondo(color: Int, radio: Int) = GradientDrawable().apply { setColor(color); cornerRadius = dp(radio).toFloat() }
    private fun boton(t: String, fondo: Int, letra: Int = Color.WHITE, alClic: () -> Unit) = Button(this).apply {
        text = t; setTextColor(letra); isAllCaps = false; textSize = 15f; typeface = Typeface.DEFAULT_BOLD
        background = redondo(fondo, 10); setPadding(dp(14), dp(8), dp(14), dp(8)); minHeight = dp(46)
        setOnClickListener { alClic() }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun construirPantalla() {
        val raiz = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }

        marco = FrameLayout(this)
        visor = PreviewView(this).apply { scaleType = PreviewView.ScaleType.FIT_CENTER; implementationMode = PreviewView.ImplementationMode.COMPATIBLE }
        marco.addView(visor, FrameLayout.LayoutParams(-1, -1))
        selloVivo = TextView(this).apply {
            setTextColor(Color.WHITE); gravity = Gravity.END; textSize = 13f; typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setShadowLayer(4f, 1.5f, 1.5f, Color.BLACK); setLineSpacing(0f, 1.0f)
        }
        marco.addView(selloVivo, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, dp(6), dp(6)) })
        raiz.addView(marco, FrameLayout.LayoutParams(-1, -1))
        // el marco ocupa exactamente el área de la foto (4:3 vertical)
        raiz.addOnLayoutChangeListener { _, l, t, r, b, _, _, _, _ ->
            val w = r - l; val h = b - t
            val fh = Math.min(h, w * 4 / 3); val fw = fh * 3 / 4
            val lp = marco.layoutParams as FrameLayout.LayoutParams
            if (lp.width != fw || lp.height != fh) { lp.width = fw; lp.height = fh; lp.gravity = Gravity.CENTER; marco.post { marco.layoutParams = lp } }
        }

        destello = View(this).apply { setBackgroundColor(Color.WHITE); alpha = 0f }
        raiz.addView(destello, FrameLayout.LayoutParams(-1, -1))

        // barra de arriba: carpeta del trafo
        val arriba = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.argb(170, 0, 0, 0)); setPadding(dp(12), dp(8), dp(12), dp(8)) }
        tCarpeta = TextView(this).apply { setTextColor(Color.WHITE); textSize = 17f; typeface = Typeface.DEFAULT_BOLD; maxLines = 2 }
        tInfo = TextView(this).apply { setTextColor(Color.parseColor("#FBBF24")); textSize = 13f }
        val filaB = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(6), 0, 0) }
        filaB.addView(boton("＋ NUEVO TRAFO", Color.parseColor("#16A34A")) { nuevoTrafo() }, LinearLayout.LayoutParams(0, -2, 1.4f).apply { marginEnd = dp(6) })
        filaB.addView(boton("📁 Carpetas", Color.parseColor("#334155")) { elegirCarpeta() }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(6) })
        filaB.addView(boton("⋮", Color.parseColor("#334155")) { menu() }, LinearLayout.LayoutParams(dp(48), -2))
        arriba.addView(tCarpeta); arriba.addView(tInfo); arriba.addView(filaB)
        raiz.addView(arriba, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))

        // barra de abajo: galería · disparador · compartir
        val abajo = FrameLayout(this).apply { setBackgroundColor(Color.argb(150, 0, 0, 0)); setPadding(dp(16), dp(10), dp(16), dp(14)) }
        miniatura = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP; background = redondo(Color.DKGRAY, 8); clipToOutline = true; setOnClickListener { galeria() } }
        abajo.addView(miniatura, FrameLayout.LayoutParams(dp(58), dp(58), Gravity.START or Gravity.CENTER_VERTICAL))
        disparo = View(this).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.WHITE); setStroke(dp(5), Color.parseColor("#0E7490")) }
            setOnClickListener { tomarFoto() }
        }
        abajo.addView(disparo, FrameLayout.LayoutParams(dp(78), dp(78), Gravity.CENTER))
        val der = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.END }
        bFlash = boton("⚡ Auto", Color.parseColor("#334155")) { cambiarFlash() }.apply { textSize = 12f; minHeight = dp(36) }
        der.addView(bFlash, LinearLayout.LayoutParams(-2, -2).apply { bottomMargin = dp(6) })
        der.addView(boton("Compartir", Color.parseColor("#0E7490")) { compartir() }.apply { textSize = 13f; minHeight = dp(40) }, LinearLayout.LayoutParams(-2, -2))
        abajo.addView(der, FrameLayout.LayoutParams(-2, -2, Gravity.END or Gravity.CENTER_VERTICAL))
        raiz.addView(abajo, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))

        // tocar para enfocar, pellizcar para zoom
        val zoom = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(d: ScaleGestureDetector): Boolean {
                val c = camara ?: return false
                val z = c.cameraInfo.zoomState.value?.zoomRatio ?: 1f
                c.cameraControl.setZoomRatio(z * d.scaleFactor); return true
            }
        })
        visor.setOnTouchListener { _, e ->
            zoom.onTouchEvent(e)
            if (e.action == MotionEvent.ACTION_UP && !zoom.isInProgress) {
                camara?.cameraControl?.startFocusAndMetering(FocusMeteringAction.Builder(visor.meteringPointFactory.createPoint(e.x, e.y)).build())
            }
            true
        }
        setContentView(raiz)
        pintarFlash()
    }

    // ---------------------------------------------------------------- cámara
    private fun tiene(p: String) = checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    private fun iniciarCamara() {
        val fut = ProcessCameraProvider.getInstance(this)
        fut.addListener({
            try {
                val prov = fut.get()
                val sel = ResolutionSelector.Builder()
                    .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                    .setResolutionStrategy(ResolutionStrategy(Size(3264, 2448), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER))
                    .build()
                val prev = Preview.Builder().setResolutionSelector(ResolutionSelector.Builder().setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY).build()).build()
                prev.setSurfaceProvider(visor.surfaceProvider)
                val cap = ImageCapture.Builder()
                    .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                    .setResolutionSelector(sel)
                    .setFlashMode(modoFlash())
                    .setJpegQuality(95)
                    .build()
                prov.unbindAll()
                camara = prov.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, prev, cap)
                captura = cap
            } catch (e: Exception) {
                aviso("No pude abrir la cámara: ${e.message}")
            }
        }, mainExecutor)
    }

    private val orientacion by lazy {
        object : OrientationEventListener(this) {
            override fun onOrientationChanged(o: Int) {
                if (o == ORIENTATION_UNKNOWN) return
                val r = when (o) { in 45..134 -> Surface.ROTATION_270; in 135..224 -> Surface.ROTATION_180; in 225..314 -> Surface.ROTATION_90; else -> Surface.ROTATION_0 }
                captura?.targetRotation = r
            }
        }
    }

    private fun modoFlash() = when (prefs.getInt("flash", 0)) { 1 -> ImageCapture.FLASH_MODE_ON; 2 -> ImageCapture.FLASH_MODE_OFF; else -> ImageCapture.FLASH_MODE_AUTO }
    private fun pintarFlash() { bFlash.text = when (prefs.getInt("flash", 0)) { 1 -> "⚡ Sí"; 2 -> "⚡ No"; else -> "⚡ Auto" } }
    private fun cambiarFlash() {
        prefs.edit().putInt("flash", (prefs.getInt("flash", 0) + 1) % 3).apply()
        captura?.flashMode = modoFlash(); pintarFlash()
    }

    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        if (e.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN || e.keyCode == KeyEvent.KEYCODE_VOLUME_UP) {
            if (e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0) tomarFoto()
            return true
        }
        return super.dispatchKeyEvent(e)
    }

    private fun tomarFoto() {
        val cap = captura ?: return aviso("La cámara no está lista todavía.")
        if (carpeta.isBlank()) { nuevoTrafo(); return }
        if (ocupado) return
        ocupado = true
        val ms = System.currentTimeMillis()
        var nombre = Sello.nombreArchivo(ms)
        if (nombre == ultimoNombre || nombre.removeSuffix(".jpg") == ultimoNombre.substringBeforeLast("_").removeSuffix(".jpg")) {
            nombre = nombre.removeSuffix(".jpg") + "_" + (ms % 1000) + ".jpg"
        }
        ultimoNombre = nombre
        val id = ms.toString()
        val dirP = Guardado.dirPend(this)
        val jpg = File(dirP, "$id.jpg"); val js = File(dirP, "$id.json")
        val l = ubic
        val meta = JSONObject().apply {
            put("ms", ms); put("dia", dia); put("carpeta", carpeta); put("nombre", nombre); put("listo", false)
            if (l != null) {
                put("lat", l.latitude); put("lon", l.longitude); put("acc", l.accuracy.toDouble())
                if (l.hasAltitude()) put("alt", l.altitude)
                val d = dirUbic
                if (d != null && d.distanceTo(l) < 80 && dirLineas.isNotEmpty()) put("dir", JSONArray(dirLineas))
            }
        }
        try { js.writeText(meta.toString()) } catch (e: Exception) { ocupado = false; return aviso("No hay espacio para guardar la foto. Libera memoria del celular.") }
        val opts = ImageCapture.OutputFileOptions.Builder(jpg).setMetadata(ImageCapture.Metadata().apply { location = l }).build()
        try { sonido.play(MediaActionSound.SHUTTER_CLICK) } catch (_: Exception) { }
        destello.alpha = 0.8f; destello.animate().alpha(0f).setDuration(220).start()
        cap.takePicture(opts, mainExecutor, object : ImageCapture.OnImageSavedCallback {
            override fun onImageSaved(r: ImageCapture.OutputFileResults) {
                ocupado = false
                try { meta.put("listo", true); js.writeText(meta.toString()) } catch (_: Exception) { }
                procesarPendientes()
            }
            override fun onError(e: ImageCaptureException) {
                ocupado = false
                if (!jpg.exists() || jpg.length() == 0L) { jpg.delete(); js.delete() }
                aviso("No se tomó la foto (${e.message}). Tómala otra vez.")
            }
        })
        refrescar()
    }

    private fun procesarPendientes() {
        guardador.execute {
            val logo = if (logoActivo) logoFile else null
            Guardado.procesar(this, logo) { _, _, conSello ->
                if (!conSello) ui.post { aviso("Una foto se guardó SIN sello porque el celular se quedó sin memoria. La foto no se perdió.") }
            }
            ui.post { refrescar() }
        }
    }

    // ---------------------------------------------------------------- GPS y dirección
    @SuppressLint("MissingPermission")
    private fun iniciarGps() {
        if (!tiene(Manifest.permission.ACCESS_FINE_LOCATION) && !tiene(Manifest.permission.ACCESS_COARSE_LOCATION)) return
        val m = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        lm = m
        for (p in listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)) {
            try { if (m.isProviderEnabled(p)) { m.getLastKnownLocation(p)?.let { nuevaUbic(it) }; m.requestLocationUpdates(p, 2000L, 0f, escuchaGps, Looper.getMainLooper()) } } catch (_: Exception) { }
        }
        if (!m.isProviderEnabled(LocationManager.GPS_PROVIDER)) aviso("El GPS está apagado. Préndelo para que las fotos lleven la ubicación.")
    }

    private val escuchaGps = object : LocationListener {
        override fun onLocationChanged(l: Location) = nuevaUbic(l)
        override fun onProviderEnabled(p: String) {}
        override fun onProviderDisabled(p: String) {}
        @Deprecated("") override fun onStatusChanged(p: String?, s: Int, b: Bundle?) {}
    }

    private fun nuevaUbic(l: Location) {
        val a = ubic
        // se prefiere el GPS; la de red solo si no hay GPS reciente o es más precisa
        if (a != null && a.provider == LocationManager.GPS_PROVIDER && l.provider != LocationManager.GPS_PROVIDER &&
            l.time - a.time < 30_000 && a.accuracy <= l.accuracy) return
        ubic = l
        val d = dirUbic
        if (d == null || d.distanceTo(l) > 25) {
            dirUbic = l
            geo.execute {
                val lineas = Guardado.direccion(this, l.latitude, l.longitude)
                ui.post { if (lineas.isNotEmpty()) dirLineas = lineas; actualizarSelloVivo() }
            }
        }
        actualizarSelloVivo(); refrescarInfo()
    }

    private val relojSello = object : Runnable { override fun run() { actualizarSelloVivo(); ui.postDelayed(this, 15_000) } }

    private fun actualizarSelloVivo() {
        val l = ubic
        val dir = if (l != null && dirUbic != null && dirUbic!!.distanceTo(l) < 80) dirLineas else emptyList()
        selloVivo.text = Sello.lineas(System.currentTimeMillis(), l?.latitude, l?.longitude, dir).joinToString("\n")
    }

    // ---------------------------------------------------------------- carpetas
    private fun limpiar(s: String) = s.replace(Regex("[\\\\/:*?\"<>|\\n\\r\\t]"), "").trim()

    private fun nuevoTrafo() {
        val caja = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), 0) }
        fun campo(hint: String, tipo: Int, valor: String = ""): EditText = EditText(this).apply {
            this.hint = hint; inputType = tipo; setText(valor); textSize = 18f; setSingleLine()
        }
        val eC = campo("Contrato (ej. 48127367)", InputType.TYPE_CLASS_NUMBER)
        val eA = campo("Acta (ej. MI18101)", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS, "MI")
        val eT = campo("Trafo (ej. E19109)", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS)
        val eL = campo("…o nombre libre (ej. ENERGIZACION_MI10650_PP15344)", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS)
        val vista = TextView(this).apply { textSize = 15f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.parseColor("#0E7490")); setPadding(0, dp(10), 0, dp(4)) }
        fun nombre(): String {
            val libre = limpiar(eL.text.toString())
            if (libre.isNotEmpty()) return libre
            val a = limpiar(eA.text.toString()).let { if (it.equals("MI", true)) "" else it }
            return listOf(limpiar(eC.text.toString()), a, limpiar(eT.text.toString())).filter { it.isNotEmpty() }.joinToString("_")
        }
        val w = object : TextWatcher {
            override fun afterTextChanged(s: Editable?) { val n = nombre(); vista.text = if (n.isEmpty()) "Carpeta: —" else "Carpeta: $n" }
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        }
        listOf(eC, eA, eT, eL).forEach { it.addTextChangedListener(w); caja.addView(it) }
        caja.addView(vista); w.afterTextChanged(null)
        val dlg = AlertDialog.Builder(this).setTitle("Nuevo trafo").setView(ScrollView(this).apply { addView(caja) })
            .setPositiveButton("Empezar", null).setNegativeButton("Cancelar", null).create()
        dlg.setOnShowListener {
            dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val n = nombre()
                if (n.isEmpty() || (eL.text.isBlank() && eT.text.isBlank())) { eT.error = "Escribe el trafo"; return@setOnClickListener }
                usarCarpeta(Sello.carpetaDia(System.currentTimeMillis()), n)
                dlg.dismiss()
                Toast.makeText(this, "Las fotos van a la carpeta $n", Toast.LENGTH_LONG).show()
            }
        }
        dlg.show()
        eC.requestFocus()
    }

    private fun usarCarpeta(d: String, c: String) {
        val rec = recientes().filter { it != "$d|$c" }.toMutableList()
        rec.add(0, "$d|$c")
        prefs.edit().putString("dia", d).putString("carpeta", c).putString("recientes", JSONArray(rec.take(30)).toString()).apply()
        refrescar()
    }

    private fun recientes(): List<String> = try {
        val a = JSONArray(prefs.getString("recientes", "[]")); (0 until a.length()).map { a.getString(it) }
    } catch (e: Exception) { emptyList() }

    private fun elegirCarpeta() {
        val r = recientes()
        if (r.isEmpty()) { aviso("Todavía no hay carpetas. Toca ＋ NUEVO TRAFO."); return }
        val etiquetas = r.map { val (d, c) = it.split("|", limit = 2).let { p -> p[0] to p.getOrElse(1) { "" } }; "$c\n$d · ${Guardado.fotosDe(this, d, c).size} fotos" }.toTypedArray()
        AlertDialog.Builder(this).setTitle("Seguir en otra carpeta")
            .setItems(etiquetas) { _, i -> val p = r[i].split("|", limit = 2); usarCarpeta(p[0], p.getOrElse(1) { "" }) }
            .setNegativeButton("Cerrar", null).show()
    }

    // ---------------------------------------------------------------- galería y compartir (sin borrar nunca)
    private fun galeria() {
        if (carpeta.isBlank()) return
        val fotos = Guardado.fotosDe(this, dia, carpeta)
        if (fotos.isEmpty()) { aviso("Esta carpeta todavía no tiene fotos."); return }
        val grid = GridView(this).apply { numColumns = 3; horizontalSpacing = dp(4); verticalSpacing = dp(4); setPadding(dp(6), dp(6), dp(6), dp(6)) }
        val cache = HashMap<Int, Bitmap?>()
        grid.adapter = object : BaseAdapter() {
            override fun getCount() = fotos.size
            override fun getItem(i: Int) = fotos[i]
            override fun getItemId(i: Int) = i.toLong()
            override fun getView(i: Int, v: View?, p: ViewGroup?): View {
                val iv = (v as? ImageView) ?: ImageView(this@MainActivity).apply { scaleType = ImageView.ScaleType.CENTER_CROP; layoutParams = ViewGroup.LayoutParams(-1, dp(120)) }
                iv.tag = i; iv.setImageBitmap(cache[i])
                if (!cache.containsKey(i)) geo.execute {
                    val b = try { contentResolver.loadThumbnail(fotos[i], Size(300, 300), null) } catch (e: Exception) { null }
                    ui.post { cache[i] = b; if (iv.tag == i) iv.setImageBitmap(b) }
                }
                return iv
            }
        }
        grid.setOnItemClickListener { _, _, i, _ ->
            try { startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(fotos[i], "image/jpeg").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) } catch (e: Exception) { aviso("No hay app para ver fotos.") }
        }
        AlertDialog.Builder(this).setTitle("$carpeta · ${fotos.size} fotos").setView(grid).setPositiveButton("Cerrar", null).show()
    }

    private fun compartir() {
        if (carpeta.isBlank()) return
        val fotos = Guardado.fotosDe(this, dia, carpeta)
        if (fotos.isEmpty()) { aviso("Esta carpeta todavía no tiene fotos."); return }
        val i = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = "image/jpeg"; putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(fotos))
            putExtra(Intent.EXTRA_SUBJECT, carpeta); putExtra(Intent.EXTRA_TEXT, carpeta)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(i, "Enviar las ${fotos.size} fotos de $carpeta"))
    }

    private fun menu() {
        val ops = arrayOf(if (logoActivo) "Quitar el logo de las fotos" else "Poner logo (abajo a la izquierda)", "Dónde quedan las fotos", "Fotos pendientes por guardar: ${Guardado.pendientes(this)}")
        AlertDialog.Builder(this).setTitle("Macro Foto").setItems(ops) { _, i ->
            when (i) {
                0 -> if (logoActivo) { prefs.edit().putBoolean("logo", false).apply(); actualizarSelloVivo() } else elegirLogo.launch("image/*")
                1 -> aviso("Las fotos quedan en la galería del celular, en la carpeta:\n\nImágenes / MACRO / ${dia.ifBlank { "DÍA" }} / ${carpeta.ifBlank { "CARPETA DEL TRAFO" }}\n\nLa app nunca borra fotos. Si se cierra o se apaga el celular mientras guarda, termina de guardarlas al abrirla otra vez.")
                2 -> { procesarPendientes(); Toast.makeText(this, "Revisando pendientes…", Toast.LENGTH_SHORT).show() }
            }
        }.show()
    }

    // ---------------------------------------------------------------- estado
    private fun refrescar() {
        tCarpeta.text = if (carpeta.isBlank()) "Sin carpeta: toca ＋ NUEVO TRAFO" else "📁 $carpeta"
        refrescarInfo()
        if (carpeta.isNotBlank()) geo.execute {
            val f = Guardado.fotosDe(this, dia, carpeta)
            val b = f.lastOrNull()?.let { try { contentResolver.loadThumbnail(it, Size(200, 200), null) } catch (e: Exception) { null } }
            ui.post { nFotos = f.size; miniatura.setImageBitmap(b); refrescarInfo() }
        } else miniatura.setImageBitmap(null)
    }
    private var nFotos = 0
    private fun refrescarInfo() {
        val l = ubic
        val gps = if (l == null) "📡 Buscando GPS…" else "📍 GPS ±${l.accuracy.toInt()} m"
        val pend = Guardado.pendientes(this)
        tInfo.text = (if (carpeta.isBlank()) "" else "${dia} · $nFotos fotos   ") + gps + (if (pend > 0) "   ⏳ guardando $pend" else "")
    }

    private fun aviso(t: String) {
        if (isFinishing) return
        AlertDialog.Builder(this).setMessage(t).setPositiveButton("Entendido", null).show()
    }
}
