import UIKit
import WebKit
import Speech
import AVFoundation
import UniformTypeIdentifiers

// =====================================================================
// VCR para iPhone: el mismo revisor / digitador de la app Android, con la pestaña de
// Levantamientos, los botones (Amarre, Puente, kWh, Control), carpeta de fotos y voz.
// =====================================================================

@main
final class AppDelegate: UIResponder, UIApplicationDelegate {
    var window: UIWindow?
    func application(_ application: UIApplication, didFinishLaunchingWithOptions launchOptions: [UIApplication.LaunchOptionsKey: Any]?) -> Bool {
        let w = UIWindow(frame: UIScreen.main.bounds)
        w.rootViewController = MainVC()
        w.makeKeyAndVisible()
        window = w
        return true
    }
}

// ---------------------------------------------------------------------
func color(_ hex: UInt32) -> UIColor {
    UIColor(red: CGFloat((hex >> 16) & 0xFF) / 255, green: CGFloat((hex >> 8) & 0xFF) / 255, blue: CGFloat(hex & 0xFF) / 255, alpha: 1)
}

func jsq(_ s: String) -> String {
    if let d = try? JSONSerialization.data(withJSONObject: [s]), let t = String(data: d, encoding: .utf8) {
        return String(t.dropFirst().dropLast())
    }
    return "\"\""
}

func mimeDe(_ nombre: String) -> String {
    switch (nombre as NSString).pathExtension.lowercased() {
    case "html", "htm": return "text/html; charset=utf-8"
    case "js": return "application/javascript; charset=utf-8"
    case "json": return "application/json; charset=utf-8"
    case "css": return "text/css; charset=utf-8"
    case "txt": return "text/plain; charset=utf-8"
    case "csv": return "text/csv; charset=utf-8"
    case "jpg", "jpeg", "jfif": return "image/jpeg"
    case "png": return "image/png"
    case "webp": return "image/webp"
    case "gif": return "image/gif"
    case "bmp": return "image/bmp"
    case "heic", "heif": return "image/heic"
    case "tif", "tiff": return "image/tiff"
    case "zip": return "application/zip"
    case "xlsx": return "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
    default: return "application/octet-stream"
    }
}

let RX_FOTO = try! NSRegularExpression(pattern: "\\.(jpe?g|png|webp|gif|bmp|jfif|heic|heif|tiff?|txt|json|csv)$", options: .caseInsensitive)
func esFoto(_ n: String) -> Bool { RX_FOTO.firstMatch(in: n, range: NSRange(n.startIndex..., in: n)) != nil }

// evita que el controlador de mensajes quede retenido para siempre
final class MsgDebil: NSObject, WKScriptMessageHandler {
    weak var destino: WKScriptMessageHandler?
    init(_ d: WKScriptMessageHandler) { destino = d }
    func userContentController(_ u: WKUserContentController, didReceive m: WKScriptMessage) { destino?.userContentController(u, didReceive: m) }
}

// =====================================================================
// Servidor interno: vcr://localhost/assets/… (la app), /f/… (fotos de la carpeta), /d/… (descargas)
// =====================================================================
final class Esquema: NSObject, WKURLSchemeHandler {
    private let lock = NSLock()
    private var vivas = Set<ObjectIdentifier>()
    private var dirs: [Int: URL] = [:]
    private var dirPorRuta: [String: Int] = [:]
    private var fotos: [Int: URL] = [:]
    private var fotoPorRuta: [String: Int] = [:]
    private var n = 0
    private let cola = DispatchQueue(label: "vcr.esquema", qos: .userInitiated, attributes: .concurrent)

    func registrarDir(_ u: URL) -> Int {
        lock.lock(); defer { lock.unlock() }
        if let k = dirPorRuta[u.path] { return k }
        n += 1; dirs[n] = u; dirPorRuta[u.path] = n; return n
    }
    private func registrarFoto(_ u: URL) -> Int {
        lock.lock(); defer { lock.unlock() }
        if let k = fotoPorRuta[u.path] { return k }
        n += 1; fotos[n] = u; fotoPorRuta[u.path] = n; return n
    }
    private func dir(_ k: Int) -> URL? { lock.lock(); defer { lock.unlock() }; return dirs[k] }
    private func foto(_ k: Int) -> URL? { lock.lock(); defer { lock.unlock() }; return fotos[k] }

    func webView(_ webView: WKWebView, start task: WKURLSchemeTask) {
        let id = ObjectIdentifier(task)
        lock.lock(); vivas.insert(id); lock.unlock()
        let req = task.request
        cola.async {
            let r = self.responder(req)
            DispatchQueue.main.async {
                self.lock.lock(); let viva = self.vivas.remove(id) != nil; self.lock.unlock()
                guard viva, let url = req.url else { return }
                guard let res = r else {
                    task.didFailWithError(NSError(domain: NSURLErrorDomain, code: NSURLErrorFileDoesNotExist))
                    return
                }
                let (st, hdr, data) = res
                var h = hdr
                h["Access-Control-Allow-Origin"] = "*"
                h["Access-Control-Allow-Headers"] = "Range"
                h["Content-Length"] = String(data.count)
                let resp = HTTPURLResponse(url: url, statusCode: st, httpVersion: "HTTP/1.1", headerFields: h)!
                task.didReceive(resp)
                if !data.isEmpty { task.didReceive(data) }
                task.didFinish()
            }
        }
    }

    func webView(_ webView: WKWebView, stop task: WKURLSchemeTask) {
        lock.lock(); vivas.remove(ObjectIdentifier(task)); lock.unlock()
    }

    private func responder(_ req: URLRequest) -> (Int, [String: String], Data)? {
        guard let url = req.url else { return nil }
        let ruta = url.path
        if req.httpMethod == "OPTIONS" { return (204, [:], Data()) }
        if ruta.hasPrefix("/assets/") {
            let nom = String(ruta.dropFirst("/assets/".count))
            guard let f = Bundle.main.url(forResource: nom, withExtension: nil, subdirectory: "web"),
                  let d = try? Data(contentsOf: f) else { return nil }
            return (200, ["Content-Type": mimeDe(nom), "Cache-Control": "no-cache"], d)
        }
        if ruta.hasPrefix("/f/h/") {
            guard let k = Int(ruta.dropFirst("/f/h/".count)) else { return nil }
            return (200, ["Content-Type": "application/json; charset=utf-8"], listar(k))
        }
        if ruta.hasPrefix("/f/") {
            guard let k = Int(ruta.dropFirst("/f/".count)), let u = foto(k) else { return nil }
            var rango: (UInt64, Int)? = nil
            if let r = req.value(forHTTPHeaderField: "Range"),
               let m = try? NSRegularExpression(pattern: "bytes=(\\d+)-(\\d*)").firstMatch(in: r, range: NSRange(r.startIndex..., in: r)),
               let a = Range(m.range(at: 1), in: r) {
                let ini = UInt64(r[a]) ?? 0
                var largo = Int.max
                if let b = Range(m.range(at: 2), in: r), let fin = UInt64(r[b]), fin >= ini { largo = Int(fin - ini + 1) }
                rango = (ini, largo)
            }
            guard let d = leer(u, rango) else { return nil }
            if let rg = rango {
                let ini = rg.0
                let fin = d.isEmpty ? ini : ini + UInt64(d.count) - 1
                return (206, ["Content-Type": mimeDe(u.lastPathComponent), "Content-Range": "bytes \(ini)-\(fin)/*", "Accept-Ranges": "bytes"], d)
            }
            return (200, ["Content-Type": mimeDe(u.lastPathComponent)], d)
        }
        if ruta.hasPrefix("/d/") {
            let nom = String(ruta.dropFirst("/d/".count))
            let f = MainVC.carpetaDescargas().appendingPathComponent(nom)
            guard let d = try? Data(contentsOf: f) else { return nil }
            return (200, ["Content-Type": mimeDe(nom)], d)
        }
        return nil
    }

    // lectura coordinada: si la foto está en Drive/iCloud y no se ha bajado, iOS la baja primero
    private func leer(_ u: URL, _ rango: (UInt64, Int)?) -> Data? {
        var out: Data? = nil
        var err: NSError? = nil
        NSFileCoordinator().coordinate(readingItemAt: u, options: [.withoutChanges], error: &err) { v in
            if let rg = rango {
                let ini = rg.0, largo = rg.1
                if let h = try? FileHandle(forReadingFrom: v) {
                    try? h.seek(toOffset: ini)
                    out = largo == Int.max ? h.readDataToEndOfFile() : h.readData(ofLength: largo)
                    try? h.close()
                }
            } else {
                out = try? Data(contentsOf: v, options: .mappedIfSafe)
            }
        }
        return out
    }

    // una carpeta (un nivel): subcarpetas + fotos; Drive a veces tarda en mostrar lo de adentro
    private func listar(_ k: Int) -> Data {
        guard let d = dir(k) else { return Data("[]".utf8) }
        let claves: [URLResourceKey] = [.isDirectoryKey, .fileSizeKey, .contentModificationDateKey]
        var items: [URL] = []
        for intento in 0..<6 {
            items = (try? FileManager.default.contentsOfDirectory(at: d, includingPropertiesForKeys: claves, options: [])) ?? []
            if !items.isEmpty || intento == 5 { break }
            Thread.sleep(forTimeInterval: 0.8)
        }
        var lista: [[String: Any]] = []
        for u in items {
            var nom = u.lastPathComponent
            var real = u
            // iCloud: los archivos sin bajar aparecen como ".nombre.icloud"
            if nom.hasPrefix(".") && nom.hasSuffix(".icloud") {
                nom = String(nom.dropFirst().dropLast(".icloud".count))
                real = d.appendingPathComponent(nom)
            } else if nom.hasPrefix(".") { continue }
            let v = try? u.resourceValues(forKeys: Set(claves))
            if v?.isDirectory == true {
                lista.append(["k": "d", "n": nom, "d": registrarDir(real)])
            } else if esFoto(nom) {
                let ms = Int((v?.contentModificationDate ?? Date()).timeIntervalSince1970 * 1000)
                lista.append(["k": "f", "n": nom, "i": registrarFoto(real), "t": mimeDe(nom).components(separatedBy: ";")[0], "m": ms, "s": v?.fileSize ?? 0])
            }
        }
        return (try? JSONSerialization.data(withJSONObject: lista)) ?? Data("[]".utf8)
    }
}

// =====================================================================
// Voz: reconocimiento de Apple en español (Colombia)
// =====================================================================
final class Voz: NSObject {
    weak var web: WKWebView?
    private let motor = AVAudioEngine()
    private var req: SFSpeechAudioBufferRecognitionRequest?
    private var tarea: SFSpeechRecognitionTask?
    private var sesion = 0
    private var reloj: Timer?
    private var ultimo: [String] = []
    private var cerrada = true

    private func enviar(_ o: [String: Any]) {
        guard let d = try? JSONSerialization.data(withJSONObject: o), let s = String(data: d, encoding: .utf8) else { return }
        web?.evaluateJavaScript("window.__appVoz&&__appVoz(\(s));void 0", completionHandler: nil)
    }
    private func falla(_ e: String) { enviar(["tipo": "error", "error": e]); enviar(["tipo": "fin"]) }

    func iniciar(lang: String, parciales: Bool) {
        SFSpeechRecognizer.requestAuthorization { st in
            DispatchQueue.main.async {
                guard st == .authorized else { self.falla("not-allowed"); return }
                AVAudioSession.sharedInstance().requestRecordPermission { ok in
                    DispatchQueue.main.async {
                        if ok { self.arrancar(lang: lang, parciales: parciales) } else { self.falla("not-allowed") }
                    }
                }
            }
        }
    }

    private func arrancar(lang: String, parciales: Bool) {
        detenerAudio()
        tarea?.cancel(); tarea = nil
        sesion += 1
        let s = sesion
        ultimo = []
        cerrada = false
        guard let rec = SFSpeechRecognizer(locale: Locale(identifier: lang)) ?? SFSpeechRecognizer(), rec.isAvailable else {
            cerrada = true; falla("network"); return
        }
        let r = SFSpeechAudioBufferRecognitionRequest()
        r.shouldReportPartialResults = true
        if #available(iOS 16.0, *) { r.addsPunctuation = false }
        req = r
        do {
            let ses = AVAudioSession.sharedInstance()
            try ses.setCategory(.playAndRecord, mode: .measurement, options: [.defaultToSpeaker, .allowBluetooth, .duckOthers])
            try ses.setActive(true, options: .notifyOthersOnDeactivation)
            let entrada = motor.inputNode
            let fmt = entrada.outputFormat(forBus: 0)
            entrada.removeTap(onBus: 0)
            entrada.installTap(onBus: 0, bufferSize: 1024, format: fmt) { [weak self] b, _ in self?.req?.append(b) }
            motor.prepare()
            try motor.start()
        } catch {
            cerrada = true; detenerAudio(); falla("audio-capture"); return
        }
        enviar(["tipo": "inicio"])
        programar(s, 8)
        tarea = rec.recognitionTask(with: r) { [weak self] res, err in
            DispatchQueue.main.async {
                guard let self = self, s == self.sesion, !self.cerrada else { return }
                if let res = res {
                    let alts = res.transcriptions.prefix(4).map { $0.formattedString }.filter { !$0.isEmpty }
                    if res.isFinal { self.cerrar(s, alts.isEmpty ? self.ultimo : alts); return }
                    if !alts.isEmpty {
                        self.ultimo = alts
                        if parciales { self.enviar(["tipo": "parcial", "textos": [alts[0]]]) }
                        self.programar(s, 1.5)   // al dejar de hablar ~1,5 s se toma lo dicho
                    }
                }
                if err != nil { self.cerrar(s, self.ultimo) }
            }
        }
    }

    private func programar(_ s: Int, _ seg: Double) {
        reloj?.invalidate()
        reloj = Timer.scheduledTimer(withTimeInterval: seg, repeats: false) { [weak self] _ in
            guard let self = self, s == self.sesion, !self.cerrada else { return }
            self.cerrar(s, self.ultimo)
        }
    }

    private func cerrar(_ s: Int, _ textos: [String]) {
        guard s == sesion, !cerrada else { return }
        cerrada = true
        reloj?.invalidate()
        tarea?.cancel(); tarea = nil
        req?.endAudio(); req = nil
        detenerAudio()
        if textos.isEmpty { enviar(["tipo": "error", "error": "no-speech"]) } else { enviar(["tipo": "res", "textos": textos]) }
        enviar(["tipo": "fin"])
    }

    func parar() { if !cerrada { cerrar(sesion, ultimo) } }

    func cancelar() {
        sesion += 1
        cerrada = true
        reloj?.invalidate()
        tarea?.cancel(); tarea = nil
        req = nil
        detenerAudio()
    }

    private func detenerAudio() {
        if motor.isRunning { motor.stop() }
        motor.inputNode.removeTap(onBus: 0)
    }
}

// =====================================================================
// Pantalla principal
// =====================================================================
final class MainVC: UIViewController, WKScriptMessageHandler, WKUIDelegate, WKNavigationDelegate, UIDocumentPickerDelegate {

    static func carpetaDescargas() -> URL {
        let d = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0]
        try? FileManager.default.createDirectory(at: d, withIntermediateDirectories: true)
        return d
    }

    private var revisor: WKWebView!
    private var hijos: [WKWebView] = []
    private let contenedor = UIView()
    private let barraPlat = UIStackView()
    private let scrollPlat = UIScrollView()
    private let tabRev = UIButton(type: .system)
    private let tabPlat = UIButton(type: .system)
    private let botonMenu = UIButton(type: .system)
    private var enPlat = false
    private var modo = UserDefaults.standard.string(forKey: "modo") ?? ""
    private let esquema = Esquema()
    private let voz = Voz()
    private var hook = ""
    private var cbCarpeta: String?
    private let colaDl = DispatchQueue(label: "vcr.descargas")
    private var dls: [String: (URL, String, String, Bool)] = [:]   // solo en colaDl

    override var preferredStatusBarStyle: UIStatusBarStyle { .lightContent }

    // puentes JS: en el revisor "AndroidApp" (mismos nombres que en Android); en levantamientos solo descargas
    private let adaptador = """
    (function(){
      var P=function(f,a){try{window.webkit.messageHandlers.vcr.postMessage({f:f,a:a});}catch(e){}};
      var dl={dlInicio:function(i,n,m){P('dlInicio',[i,n,m])},dlParte:function(i,b){P('dlParte',[i,b])},dlFin:function(i){P('dlFin',[i])},dlError:function(i){P('dlError',[i])},aviso:function(t){P('aviso',[String(t)])}};
      if(location.protocol==='vcr:'){
        window.AndroidApp=Object.assign({},dl,{elegirCarpeta:function(cb){P('elegirCarpeta',[cb])},micPermiso:function(){return true},
          vozIniciar:function(l,p,n){P('vozIniciar',[l,!!p,n])},vozParar:function(){P('vozParar',[])},vozCancelar:function(){P('vozCancelar',[])}});
      } else { window.AndroidDl=dl; }
    })();
    """

    override func viewDidLoad() {
        super.viewDidLoad()
        view.backgroundColor = color(0x0F2A3D)
        if let u = Bundle.main.url(forResource: "dl_hook", withExtension: "js", subdirectory: "web"), let t = try? String(contentsOf: u) { hook = t }

        // ---- barra de arriba
        let arriba = UIStackView(arrangedSubviews: [tabRev, tabPlat, botonMenu])
        arriba.axis = .horizontal; arriba.spacing = 6; arriba.distribution = .fill
        arriba.isLayoutMarginsRelativeArrangement = true
        arriba.layoutMargins = UIEdgeInsets(top: 4, left: 6, bottom: 4, right: 6)
        estilo(tabRev, "Revisor", 0xF2C230, 0x0F2A3D)
        estilo(tabPlat, "Levantamientos", 0x1E3A52, 0xFFFFFF)
        estilo(botonMenu, "⋮", 0x1E3A52, 0xFFFFFF)
        tabRev.addTarget(self, action: #selector(tocarRevisor), for: .touchUpInside)
        tabPlat.addTarget(self, action: #selector(tocarPlat), for: .touchUpInside)
        botonMenu.addTarget(self, action: #selector(abrirMenu), for: .touchUpInside)
        tabRev.widthAnchor.constraint(equalTo: tabPlat.widthAnchor).isActive = true
        botonMenu.widthAnchor.constraint(equalToConstant: 46).isActive = true
        arriba.heightAnchor.constraint(equalToConstant: 50).isActive = true

        // ---- botones de levantamientos
        barraPlat.axis = .horizontal; barraPlat.spacing = 6
        barraPlat.isLayoutMarginsRelativeArrangement = true
        barraPlat.layoutMargins = UIEdgeInsets(top: 4, left: 6, bottom: 4, right: 6)
        let favs: [(String, String, UInt32, UInt32)] = [
            ("⬇ Amarre VCR", "BOOKMARKLET", 0x16A34A, 0xFFFFFF), ("🔗 Puente VCR", "BOOKMARKLET_PUENTE", 0x2563EB, 0xFFFFFF),
            ("⚡ kWh VCR", "BOOKMARKLET_KWH", 0xF2C230, 0x0F2A3D), ("📋 Control", "BOOKMARKLET_CTRL", 0x7C3AED, 0xFFFFFF), ("📊 Mi trabajo", "BOOKMARKLET_TRAB", 0x0E7490, 0xFFFFFF), ("⟳", "", 0x334155, 0xFFFFFF)]
        for (i, f) in favs.enumerated() {
            let b = UIButton(type: .system)
            estilo(b, f.0, f.2, f.3)
            b.tag = i
            b.addTarget(self, action: #selector(tocarFavorito(_:)), for: .touchUpInside)
            barraPlat.addArrangedSubview(b)
        }
        scrollPlat.showsHorizontalScrollIndicator = false
        scrollPlat.backgroundColor = color(0x10233F)
        scrollPlat.addSubview(barraPlat)
        barraPlat.translatesAutoresizingMaskIntoConstraints = false
        NSLayoutConstraint.activate([
            barraPlat.leadingAnchor.constraint(equalTo: scrollPlat.contentLayoutGuide.leadingAnchor),
            barraPlat.trailingAnchor.constraint(equalTo: scrollPlat.contentLayoutGuide.trailingAnchor),
            barraPlat.topAnchor.constraint(equalTo: scrollPlat.contentLayoutGuide.topAnchor),
            barraPlat.bottomAnchor.constraint(equalTo: scrollPlat.contentLayoutGuide.bottomAnchor),
            barraPlat.heightAnchor.constraint(equalTo: scrollPlat.frameLayoutGuide.heightAnchor),
            scrollPlat.heightAnchor.constraint(equalToConstant: 54)
        ])
        scrollPlat.isHidden = true

        contenedor.backgroundColor = .white
        let raiz = UIStackView(arrangedSubviews: [arriba, contenedor, scrollPlat])
        raiz.axis = .vertical
        raiz.translatesAutoresizingMaskIntoConstraints = false
        view.addSubview(raiz)
        NSLayoutConstraint.activate([
            raiz.leadingAnchor.constraint(equalTo: view.safeAreaLayoutGuide.leadingAnchor),
            raiz.trailingAnchor.constraint(equalTo: view.safeAreaLayoutGuide.trailingAnchor),
            raiz.topAnchor.constraint(equalTo: view.safeAreaLayoutGuide.topAnchor),
            raiz.bottomAnchor.constraint(equalTo: view.safeAreaLayoutGuide.bottomAnchor)
        ])

        // ---- revisor
        let cfg = WKWebViewConfiguration()
        cfg.setURLSchemeHandler(esquema, forURLScheme: "vcr")
        let ucc = WKUserContentController()
        ucc.add(MsgDebil(self), name: "vcr")
        ucc.addUserScript(WKUserScript(source: adaptador, injectionTime: .atDocumentStart, forMainFrameOnly: true))
        cfg.userContentController = ucc
        cfg.preferences.javaScriptCanOpenWindowsAutomatically = true
        cfg.allowsInlineMediaPlayback = true
        cfg.mediaTypesRequiringUserActionForPlayback = []
        cfg.websiteDataStore = .default()
        revisor = WKWebView(frame: .zero, configuration: cfg)
        configurar(revisor)
        revisor.frame = contenedor.bounds
        contenedor.addSubview(revisor)
        voz.web = revisor

        if modo.isEmpty { elegirModo(primera: true) } else { cargarRevisor() }
    }

    private func estilo(_ b: UIButton, _ t: String, _ fondo: UInt32, _ letra: UInt32) {
        b.setTitle(t, for: .normal)
        b.titleLabel?.font = .boldSystemFont(ofSize: 15)
        b.setTitleColor(color(letra), for: .normal)
        b.backgroundColor = color(fondo)
        b.layer.cornerRadius = 8
        b.contentEdgeInsets = UIEdgeInsets(top: 0, left: 12, bottom: 0, right: 12)
    }

    private func configurar(_ w: WKWebView) {
        w.uiDelegate = self
        w.navigationDelegate = self
        w.autoresizingMask = [.flexibleWidth, .flexibleHeight]
        w.allowsBackForwardNavigationGestures = true
        if #available(iOS 16.4, *) { w.isInspectable = true }
    }

    // ---------------- modo supervisor / técnico
    private func elegirModo(primera: Bool) {
        let a = UIAlertController(title: "¿Cómo vas a usar la app?", message: nil, preferredStyle: .alert)
        a.addAction(UIAlertAction(title: "Supervisor / Calidad (Revisor VCR)", style: .default) { _ in self.ponerModo("revisor") })
        a.addAction(UIAlertAction(title: "Técnico (Digitador VCR)", style: .default) { _ in self.ponerModo("tecnico") })
        if !primera { a.addAction(UIAlertAction(title: "Cancelar", style: .cancel)) }
        DispatchQueue.main.async { self.presentar(a) }
    }
    private func ponerModo(_ m: String) {
        modo = m
        UserDefaults.standard.set(m, forKey: "modo")
        cargarRevisor()
    }
    private func cargarRevisor() {
        tabRev.setTitle(modo == "tecnico" ? "Digitador" : "Revisor", for: .normal)
        revisor.load(URLRequest(url: URL(string: "vcr://localhost/assets/" + (modo == "tecnico" ? "tecnico.html" : "revisor.html"))!))
        mostrarRevisor()
    }

    @objc private func abrirMenu() {
        let a = UIAlertController(title: nil, message: nil, preferredStyle: .actionSheet)
        a.addAction(UIAlertAction(title: modo == "tecnico" ? "Cambiar a Supervisor" : "Cambiar a Técnico", style: .default) { _ in
            self.ponerModo(self.modo == "tecnico" ? "revisor" : "tecnico")
        })
        a.addAction(UIAlertAction(title: "Recargar revisor", style: .default) { _ in self.revisor.reload() })
        a.addAction(UIAlertAction(title: "Cerrar pestaña de levantamientos", style: .destructive) { _ in
            if let h = self.hijos.last { self.cerrarHijo(h) }
        })
        a.addAction(UIAlertAction(title: "Cancelar", style: .cancel))
        a.popoverPresentationController?.sourceView = botonMenu
        a.popoverPresentationController?.sourceRect = botonMenu.bounds
        presentar(a)
    }

    // ---------------- pestañas
    private func pintarTabs() {
        tabRev.backgroundColor = color(enPlat ? 0x1E3A52 : 0xF2C230)
        tabRev.setTitleColor(color(enPlat ? 0xFFFFFF : 0x0F2A3D), for: .normal)
        tabPlat.backgroundColor = color(enPlat ? 0xF2C230 : 0x1E3A52)
        tabPlat.setTitleColor(color(enPlat ? 0x0F2A3D : 0xFFFFFF), for: .normal)
        scrollPlat.isHidden = !enPlat
    }
    @objc private func tocarRevisor() { mostrarRevisor() }
    @objc private func tocarPlat() { mostrarPlat() }

    private func mostrarRevisor() {
        enPlat = false
        revisor.isHidden = false
        hijos.forEach { $0.isHidden = true }
        pintarTabs()
    }

    private func mostrarPlat() {
        if hijos.isEmpty {
            // la pestaña la abre el revisor (window.open) para que el puente quede enlazado
            revisor.evaluateJavaScript("typeof plConectar==='function'?(plConectar(),'ok'):'no'") { r, _ in
                if (r as? String) != "ok" { self.aviso("El revisor aún no ha cargado, espera un segundo y vuelve a tocar.") }
            }
            return
        }
        enPlat = true
        revisor.isHidden = true
        for (i, w) in hijos.enumerated() { w.isHidden = i != hijos.count - 1 }
        pintarTabs()
    }

    private func cerrarHijo(_ w: WKWebView) {
        hijos.removeAll { $0 === w }
        w.stopLoading()
        w.removeFromSuperview()
        if hijos.isEmpty { mostrarRevisor() } else if enPlat { mostrarPlat() }
    }

    // ---------------- botones (favoritos)
    @objc private func tocarFavorito(_ b: UIButton) {
        let nombres = ["BOOKMARKLET", "BOOKMARKLET_PUENTE", "BOOKMARKLET_KWH", "BOOKMARKLET_CTRL", "BOOKMARKLET_TRAB", ""]
        let n = nombres[b.tag]
        if n.isEmpty { hijos.last?.reload(); return }
        guard let hijo = hijos.last else { mostrarPlat(); return }
        revisor.evaluateJavaScript("(typeof \(n)==='string')?decodeURIComponent(\(n).slice(11)):''") { r, _ in
            guard let codigo = r as? String, !codigo.isEmpty else { self.aviso("No encontré ese botón en el revisor (recárgalo)."); return }
            hijo.evaluateJavaScript(self.hook + "\n;" + codigo + "\n;void 0", completionHandler: nil)
        }
    }

    // ---------------- mensajes desde la página
    func userContentController(_ u: WKUserContentController, didReceive message: WKScriptMessage) {
        guard let body = message.body as? [String: Any], let f = body["f"] as? String else { return }
        let a = body["a"] as? [Any] ?? []
        let deRevisor = message.webView === revisor
        func s(_ i: Int) -> String { i < a.count ? "\(a[i])" : "" }
        switch f {
        case "dlInicio": dlInicio(s(0), s(1), s(2), deRevisor)
        case "dlParte": dlParte(s(0), s(1))
        case "dlFin": dlFin(s(0))
        case "dlError": let id = s(0); colaDl.async { self.dls.removeValue(forKey: id) }; aviso("No se pudo guardar el archivo")
        case "aviso": aviso(s(0))
        case "elegirCarpeta": if deRevisor { elegirCarpeta(s(0)) }
        case "vozIniciar": if deRevisor { voz.iniciar(lang: s(0).isEmpty ? "es-CO" : s(0), parciales: (a.count > 1 ? (a[1] as? Bool) : nil) ?? true) }
        case "vozParar": if deRevisor { voz.parar() }
        case "vozCancelar": if deRevisor { voz.cancelar() }
        default: break
        }
    }

    // ---------------- descargas → Archivos › En mi iPhone › VCR
    private func dlInicio(_ id: String, _ nombre: String, _ mime: String, _ deRevisor: Bool) {
        var limpio = nombre.replacingOccurrences(of: "[\\\\/:*?\"<>|]", with: "_", options: .regularExpression)
        if limpio.isEmpty { limpio = "archivo" }
        colaDl.async {
            let tmp = FileManager.default.temporaryDirectory.appendingPathComponent(id)
            try? FileManager.default.removeItem(at: tmp)
            FileManager.default.createFile(atPath: tmp.path, contents: nil)
            self.dls[id] = (tmp, limpio, mime, deRevisor)
        }
    }
    private func dlParte(_ id: String, _ b64: String) {
        colaDl.async {
            guard let d = self.dls[id], let datos = Data(base64Encoded: b64), let h = try? FileHandle(forWritingTo: d.0) else { return }
            h.seekToEndOfFile(); h.write(datos); try? h.close()
        }
    }
    private func dlFin(_ id: String) {
        colaDl.async {
            guard let d = self.dls.removeValue(forKey: id) else { return }
            let destino = MainVC.carpetaDescargas().appendingPathComponent(d.1)
            try? FileManager.default.removeItem(at: destino)
            try? FileManager.default.moveItem(at: d.0, to: destino)
            let que = d.3 ? "" : self.queEs(d.1)
            DispatchQueue.main.async {
                self.aviso("Guardado en Archivos › VCR: " + d.1)
                if !que.isEmpty {
                    let url = "/d/" + (d.1.addingPercentEncoding(withAllowedCharacters: .urlPathAllowed) ?? d.1)
                    self.revisor.evaluateJavaScript("window.__appCargar&&__appCargar(\(jsq(url)),\(jsq(d.1)),\(jsq(d.2)),'\(que)');void 0", completionHandler: nil)
                    self.mostrarRevisor()
                }
            }
        }
    }
    private func queEs(_ n: String) -> String {
        let l = n.lowercased()
        if l.range(of: "^amarre_.*\\.(csv|xlsx?|txt)$", options: .regularExpression) != nil { return "amarre" }
        if l.hasSuffix(".zip") { return "zip" }
        if l.range(of: "^control_supervision_.*\\.json$", options: .regularExpression) != nil { return "ctl" }
        return ""
    }

    // ---------------- carpeta de fotos (solo lectura)
    private func elegirCarpeta(_ cb: String) {
        cbCarpeta = cb
        let p = UIDocumentPickerViewController(forOpeningContentTypes: [UTType.folder], asCopy: false)
        p.delegate = self
        p.allowsMultipleSelection = false
        presentar(p)
    }
    func documentPicker(_ controller: UIDocumentPickerViewController, didPickDocumentsAt urls: [URL]) {
        guard let cb = cbCarpeta else { return }
        cbCarpeta = nil
        guard let u = urls.first else { responderCarpeta(cb, nil, nil, -1); return }
        _ = u.startAccessingSecurityScopedResource()   // se mantiene abierto mientras la app esté abierta
        responderCarpeta(cb, u.lastPathComponent, nil, esquema.registrarDir(u))
    }
    func documentPickerWasCancelled(_ controller: UIDocumentPickerViewController) {
        if let cb = cbCarpeta { cbCarpeta = nil; responderCarpeta(cb, nil, nil, -1) }
    }
    private func responderCarpeta(_ cb: String, _ nombre: String?, _ error: String?, _ clave: Int) {
        let js = "window.__appCarpetaRes&&__appCarpetaRes(\(jsq(cb)),\(nombre.map(jsq) ?? "null"),\(error.map(jsq) ?? "null"),\(clave));void 0"
        revisor.evaluateJavaScript(js, completionHandler: nil)
    }

    // ---------------- ventanas nuevas (pestaña de levantamientos con el puente enlazado)
    func webView(_ webView: WKWebView, createWebViewWith configuration: WKWebViewConfiguration, for navigationAction: WKNavigationAction, windowFeatures: WKWindowFeatures) -> WKWebView? {
        if webView === revisor, let u = navigationAction.request.url, let esq = u.scheme?.lowercased(), esq.hasPrefix("http"),
           let h = u.host, !h.contains("levantamientos") {
            UIApplication.shared.open(u)   // mapas y otros enlaces: Safari
            return nil
        }
        let hijo = WKWebView(frame: contenedor.bounds, configuration: configuration)
        configurar(hijo)
        contenedor.addSubview(hijo)
        hijos.append(hijo)
        mostrarPlat()
        return hijo
    }
    func webViewDidClose(_ webView: WKWebView) { cerrarHijo(webView) }

    func webView(_ webView: WKWebView, decidePolicyFor navigationAction: WKNavigationAction, decisionHandler: @escaping (WKNavigationActionPolicy) -> Void) {
        guard let u = navigationAction.request.url, let esq = u.scheme?.lowercased() else { decisionHandler(.allow); return }
        let internas = ["vcr", "about", "blob", "data"]
        if webView === revisor {
            if internas.contains(esq) || navigationAction.targetFrame?.isMainFrame == false { decisionHandler(.allow) }
            else { UIApplication.shared.open(u); decisionHandler(.cancel) }
            return
        }
        if internas.contains(esq) || esq == "http" || esq == "https" { decisionHandler(.allow) }
        else { UIApplication.shared.open(u); decisionHandler(.cancel) }
    }

    func webViewWebContentProcessDidTerminate(_ webView: WKWebView) {
        if webView === revisor { cargarRevisor() } else { webView.reload() }
    }

    // ---------------- alert / confirm / prompt de las páginas
    func webView(_ webView: WKWebView, runJavaScriptAlertPanelWithMessage message: String, initiatedByFrame frame: WKFrameInfo, completionHandler: @escaping () -> Void) {
        let a = UIAlertController(title: nil, message: message, preferredStyle: .alert)
        a.addAction(UIAlertAction(title: "Aceptar", style: .default) { _ in completionHandler() })
        if !presentar(a) { completionHandler() }
    }
    func webView(_ webView: WKWebView, runJavaScriptConfirmPanelWithMessage message: String, initiatedByFrame frame: WKFrameInfo, completionHandler: @escaping (Bool) -> Void) {
        let a = UIAlertController(title: nil, message: message, preferredStyle: .alert)
        a.addAction(UIAlertAction(title: "Cancelar", style: .cancel) { _ in completionHandler(false) })
        a.addAction(UIAlertAction(title: "Aceptar", style: .default) { _ in completionHandler(true) })
        if !presentar(a) { completionHandler(false) }
    }
    func webView(_ webView: WKWebView, runJavaScriptTextInputPanelWithPrompt prompt: String, defaultText: String?, initiatedByFrame frame: WKFrameInfo, completionHandler: @escaping (String?) -> Void) {
        let a = UIAlertController(title: nil, message: prompt, preferredStyle: .alert)
        a.addTextField { $0.text = defaultText }
        a.addAction(UIAlertAction(title: "Cancelar", style: .cancel) { _ in completionHandler(nil) })
        a.addAction(UIAlertAction(title: "Aceptar", style: .default) { _ in completionHandler(a.textFields?.first?.text) })
        if !presentar(a) { completionHandler(nil) }
    }

    @discardableResult
    private func presentar(_ vc: UIViewController) -> Bool {
        var t: UIViewController = self
        while let p = t.presentedViewController { t = p }
        if t.isBeingDismissed || t.isBeingPresented { return false }
        t.present(vc, animated: true)
        return true
    }

    // ---------------- avisos cortos
    private func aviso(_ t: String) {
        let l = UILabel()
        l.text = t
        l.numberOfLines = 0
        l.textAlignment = .center
        l.font = .boldSystemFont(ofSize: 14)
        l.textColor = .white
        l.backgroundColor = UIColor(white: 0.1, alpha: 0.9)
        l.layer.cornerRadius = 10
        l.clipsToBounds = true
        l.translatesAutoresizingMaskIntoConstraints = false
        view.addSubview(l)
        NSLayoutConstraint.activate([
            l.centerXAnchor.constraint(equalTo: view.centerXAnchor),
            l.widthAnchor.constraint(lessThanOrEqualTo: view.widthAnchor, constant: -40),
            l.bottomAnchor.constraint(equalTo: view.safeAreaLayoutGuide.bottomAnchor, constant: -80),
            l.heightAnchor.constraint(greaterThanOrEqualToConstant: 40)
        ])
        UIView.animate(withDuration: 0.3, delay: 3.2, options: []) { l.alpha = 0 } completion: { _ in l.removeFromSuperview() }
    }
}
