import UIKit
import WebKit
import VisionKit

@main
final class AppDelegate: UIResponder, UIApplicationDelegate {
    var window: UIWindow?
    let servidor = Servidor(puerto: 47821)

    func application(_ application: UIApplication, didFinishLaunchingWithOptions launchOptions: [UIApplication.LaunchOptionsKey: Any]?) -> Bool {
        servidor.iniciar()
        window = UIWindow(frame: UIScreen.main.bounds)
        window?.rootViewController = PrincipalVC(servidor: servidor)
        window?.makeKeyAndVisible()
        return true
    }
    func applicationWillEnterForeground(_ application: UIApplication) { servidor.iniciar() }
}

final class MsgDebil: NSObject, WKScriptMessageHandler {
    weak var destino: WKScriptMessageHandler?
    init(_ d: WKScriptMessageHandler) { destino = d }
    func userContentController(_ u: WKUserContentController, didReceive m: WKScriptMessage) { destino?.userContentController(u, didReceive: m) }
}

final class PrincipalVC: UIViewController, WKScriptMessageHandler, WKUIDelegate, WKNavigationDelegate, VNDocumentCameraViewControllerDelegate {
    private let servidor: Servidor
    private var web: WKWebView!
    private let recibidos = Recibidos()

    init(servidor: Servidor) { self.servidor = servidor; super.init(nibName: nil, bundle: nil) }
    required init?(coder: NSCoder) { fatalError() }

    override var preferredStatusBarStyle: UIStatusBarStyle { .darkContent }

    override func viewDidLoad() {
        super.viewDidLoad()
        view.backgroundColor = UIColor(red: 0.95, green: 0.96, blue: 0.96, alpha: 1)
        let cfg = WKWebViewConfiguration()
        let ucc = WKUserContentController()
        ucc.add(MsgDebil(self), name: "actas")
        cfg.userContentController = ucc
        cfg.websiteDataStore = .default()
        cfg.allowsInlineMediaPlayback = true
        web = WKWebView(frame: view.bounds, configuration: cfg)
        web.autoresizingMask = [.flexibleWidth, .flexibleHeight]
        web.uiDelegate = self
        web.navigationDelegate = self
        web.scrollView.contentInsetAdjustmentBehavior = .never
        if #available(iOS 16.4, *) { web.isInspectable = true }
        view.addSubview(web)
        cargar()
    }

    private func cargar() {
        servidor.iniciar()
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.15) { self.web.load(URLRequest(url: self.servidor.url)) }
    }

    // si el servidor se cayó (app en segundo plano mucho tiempo), se vuelve a cargar
    func webView(_ webView: WKWebView, didFailProvisionalNavigation navigation: WKNavigation!, withError error: Error) {
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.6) { self.cargar() }
    }
    func webViewWebContentProcessDidTerminate(_ webView: WKWebView) { cargar() }

    // diálogos de la página (confirmar/avisar)
    func webView(_ webView: WKWebView, runJavaScriptAlertPanelWithMessage message: String, initiatedByFrame frame: WKFrameInfo, completionHandler: @escaping () -> Void) {
        let a = UIAlertController(title: nil, message: message, preferredStyle: .alert)
        a.addAction(UIAlertAction(title: "OK", style: .default) { _ in completionHandler() })
        present(a, animated: true)
    }
    func webView(_ webView: WKWebView, runJavaScriptConfirmPanelWithMessage message: String, initiatedByFrame frame: WKFrameInfo, completionHandler: @escaping (Bool) -> Void) {
        let a = UIAlertController(title: nil, message: message, preferredStyle: .alert)
        a.addAction(UIAlertAction(title: "Cancelar", style: .cancel) { _ in completionHandler(false) })
        a.addAction(UIAlertAction(title: "Aceptar", style: .default) { _ in completionHandler(true) })
        present(a, animated: true)
    }

    // ---------------- mensajes de la página
    func userContentController(_ u: WKUserContentController, didReceive m: WKScriptMessage) {
        guard let o = m.body as? [String: Any], let f = o["f"] as? String else { return }
        let id = o["id"] as? String ?? ""
        switch f {
        case "escanear": abrirCamara()
        case "archivoInicio": recibidos.inicio(id, o["nombre"] as? String ?? "archivo.pdf")
        case "archivoParte": recibidos.parte(id, o["b64"] as? String ?? "")
        case "archivoFin": recibidos.fin(id)
        case "compartir": compartir(id)
        case "guardar": guardar(id)
        default: break
        }
    }

    private func js(_ s: String) { web.evaluateJavaScript(s, completionHandler: nil) }

    // ---------------- cámara de documentos (marco en vivo, captura automática, recorte)
    private func abrirCamara() {
        guard VNDocumentCameraViewController.isSupported else {
            js("window.__actasNat&&__actasNat.fin(0)")
            let a = UIAlertController(title: "Cámara no disponible", message: "Este iPhone no tiene la cámara de documentos. Usa Galería.", preferredStyle: .alert)
            a.addAction(UIAlertAction(title: "OK", style: .default))
            present(a, animated: true)
            return
        }
        let c = VNDocumentCameraViewController()
        c.delegate = self
        c.modalPresentationStyle = .fullScreen
        present(c, animated: true)
    }

    func documentCameraViewController(_ controller: VNDocumentCameraViewController, didFinishWith scan: VNDocumentCameraScan) {
        controller.dismiss(animated: true)
        let n = scan.pageCount
        var imgs: [UIImage] = []
        for i in 0..<n { imgs.append(scan.imageOfPage(at: i)) }
        DispatchQueue.global(qos: .userInitiated).async {
            var datos: [Data] = []
            for im in imgs { if let d = PrincipalVC.jpeg(im) { datos.append(d) } }
            DispatchQueue.main.async { self.enviarFotos(datos) }
        }
    }
    func documentCameraViewControllerDidCancel(_ controller: VNDocumentCameraViewController) {
        controller.dismiss(animated: true); js("__actasNat.fin(0)")
    }
    func documentCameraViewController(_ controller: VNDocumentCameraViewController, didFailWithError error: Error) {
        controller.dismiss(animated: true); js("__actasNat.fin(0)")
    }

    /// Hoja en buena resolución (lado mayor ≤ 3200 px) y JPEG de alta calidad: el filtro se aplica en la app.
    static func jpeg(_ im: UIImage) -> Data? {
        let lado = max(im.size.width * im.scale, im.size.height * im.scale)
        var img = im
        if lado > 3200 {
            let k = 3200 / lado
            let tam = CGSize(width: (im.size.width * im.scale * k).rounded(), height: (im.size.height * im.scale * k).rounded())
            let fmt = UIGraphicsImageRendererFormat(); fmt.scale = 1
            img = UIGraphicsImageRenderer(size: tam, format: fmt).image { _ in im.draw(in: CGRect(origin: .zero, size: tam)) }
        }
        return img.jpegData(compressionQuality: 0.92)
    }

    private func enviarFotos(_ datos: [Data]) {
        let T = 900_000
        for (i, d) in datos.enumerated() {
            let b = d.base64EncodedString()
            var k = b.startIndex
            while k < b.endIndex {
                let e = b.index(k, offsetBy: T, limitedBy: b.endIndex) ?? b.endIndex
                js("__actasNat.parte(\(i),'\(b[k..<e])')")
                k = e
            }
        }
        js("__actasNat.fin(\(datos.count))")
    }

    // ---------------- compartir (Drive, Archivos, WhatsApp…) y guardar en Archivos
    private func compartir(_ id: String) {
        let urls = recibidos.sacar(id)
        guard !urls.isEmpty else { js("__actasNat.listo('\(id)',false)"); return }
        let a = UIActivityViewController(activityItems: urls, applicationActivities: nil)
        a.completionWithItemsHandler = { [weak self] _, ok, _, _ in
            self?.js("__actasNat.listo('\(id)',\(ok ? "true" : "false"))")
            for u in urls { try? FileManager.default.removeItem(at: u.deletingLastPathComponent()) }
        }
        if let p = a.popoverPresentationController { p.sourceView = view; p.sourceRect = CGRect(x: view.bounds.midX, y: view.bounds.maxY - 80, width: 1, height: 1) }
        present(a, animated: true)
    }

    private func guardar(_ id: String) {
        let urls = recibidos.sacar(id)
        let docs = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0]
        var ok = !urls.isEmpty
        for u in urls {
            var dest = docs.appendingPathComponent(u.lastPathComponent)
            var n = 2
            while FileManager.default.fileExists(atPath: dest.path) {   // nunca reemplaza: agrega (2), (3)…
                let base = (u.lastPathComponent as NSString).deletingPathExtension, ext = (u.lastPathComponent as NSString).pathExtension
                dest = docs.appendingPathComponent("\(base) (\(n)).\(ext)"); n += 1
            }
            do { try FileManager.default.copyItem(at: u, to: dest) } catch { ok = false }
            try? FileManager.default.removeItem(at: u.deletingLastPathComponent())
        }
        js("__actasNat.listo('\(id)',\(ok ? "true" : "false"))")
    }
}
