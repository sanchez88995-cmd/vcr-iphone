import UIKit
import WebKit

@main
final class AppDelegate: UIResponder, UIApplicationDelegate {
    var window: UIWindow?
    let servidor = Servidor(puerto: 47822)
    var principal: PrincipalVC!

    func application(_ application: UIApplication, didFinishLaunchingWithOptions launchOptions: [UIApplication.LaunchOptionsKey: Any]?) -> Bool {
        servidor.iniciar()
        principal = PrincipalVC(servidor: servidor)
        window = UIWindow(frame: UIScreen.main.bounds)
        window?.rootViewController = principal
        window?.makeKeyAndVisible()
        if let u = launchOptions?[.url] as? URL { principal.recibir(u) }
        return true
    }
    func applicationWillEnterForeground(_ application: UIApplication) { servidor.iniciar() }

    // GPX/KML compartido desde el Garmin (Garmin Explore → Compartir / Abrir en «Detección VCR»)
    func application(_ app: UIApplication, open url: URL, options: [UIApplication.OpenURLOptionsKey: Any] = [:]) -> Bool {
        principal.recibir(url); return true
    }
}

final class MsgDebil: NSObject, WKScriptMessageHandler {
    weak var destino: WKScriptMessageHandler?
    init(_ d: WKScriptMessageHandler) { destino = d }
    func userContentController(_ u: WKUserContentController, didReceive m: WKScriptMessage) { destino?.userContentController(u, didReceive: m) }
}

final class PrincipalVC: UIViewController, WKScriptMessageHandler, WKUIDelegate, WKNavigationDelegate {
    private let servidor: Servidor
    private var web: WKWebView!
    private var cargada = false
    private var pendientes: [(String, String)] = []

    // la página usa el mismo puente que en Android: AndroidRV.guardar(nombre, tipo, base64)
    private let puente = """
    window.AndroidRV={listo:function(){try{webkit.messageHandlers.rv.postMessage({f:'listo'})}catch(e){}},
      guardar:function(n,m,b){try{webkit.messageHandlers.rv.postMessage({f:'guardar',n:String(n),m:String(m||''),b:String(b||'')})}catch(e){}}};
    """

    init(servidor: Servidor) { self.servidor = servidor; super.init(nibName: nil, bundle: nil) }
    required init?(coder: NSCoder) { fatalError() }
    override var preferredStatusBarStyle: UIStatusBarStyle { .lightContent }

    override func viewDidLoad() {
        super.viewDidLoad()
        view.backgroundColor = UIColor(red: 0.11, green: 0.12, blue: 0.14, alpha: 1)
        let cfg = WKWebViewConfiguration()
        let ucc = WKUserContentController()
        ucc.add(MsgDebil(self), name: "rv")
        ucc.addUserScript(WKUserScript(source: puente, injectionTime: .atDocumentStart, forMainFrameOnly: false))
        cfg.userContentController = ucc
        cfg.websiteDataStore = .default()
        cfg.allowsInlineMediaPlayback = true
        web = WKWebView(frame: view.bounds, configuration: cfg)
        web.autoresizingMask = [.flexibleWidth, .flexibleHeight]
        web.uiDelegate = self
        web.navigationDelegate = self
        web.allowsBackForwardNavigationGestures = false
        if #available(iOS 16.4, *) { web.isInspectable = true }
        view.addSubview(web)
        cargar()
    }

    private func cargar() {
        cargada = false
        servidor.iniciar()
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.15) { self.web.load(URLRequest(url: self.servidor.url)) }
    }
    func webView(_ webView: WKWebView, didFailProvisionalNavigation navigation: WKNavigation!, withError error: Error) {
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.6) { self.cargar() }
    }
    func webViewWebContentProcessDidTerminate(_ webView: WKWebView) { cargar() }
    func webView(_ webView: WKWebView, didFinish navigation: WKNavigation!) {
        cargada = true
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.8) { self.vaciarPendientes() }
    }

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
    func webView(_ webView: WKWebView, runJavaScriptTextInputPanelWithPrompt prompt: String, defaultText: String?, initiatedByFrame frame: WKFrameInfo, completionHandler: @escaping (String?) -> Void) {
        let a = UIAlertController(title: nil, message: prompt, preferredStyle: .alert)
        a.addTextField { $0.text = defaultText }
        a.addAction(UIAlertAction(title: "Cancelar", style: .cancel) { _ in completionHandler(nil) })
        a.addAction(UIAlertAction(title: "Aceptar", style: .default) { _ in completionHandler(a.textFields?.first?.text) })
        present(a, animated: true)
    }
    // enlaces externos (Google Maps, etc.) → Safari
    func webView(_ webView: WKWebView, createWebViewWith configuration: WKWebViewConfiguration, for navigationAction: WKNavigationAction, windowFeatures: WKWindowFeatures) -> WKWebView? {
        if let u = navigationAction.request.url, u.scheme?.hasPrefix("http") == true { UIApplication.shared.open(u) }
        return nil
    }

    // ---------------- mensajes
    func userContentController(_ u: WKUserContentController, didReceive m: WKScriptMessage) {
        guard let o = m.body as? [String: Any], let f = o["f"] as? String else { return }
        if f == "guardar", let n = o["n"] as? String, let b = o["b"] as? String, let d = Data(base64Encoded: b) { guardar(n, d) }
    }

    /// Guarda en Archivos › En mi iPhone › Detección VCR y abre la hoja de compartir (WhatsApp, Drive, imprimir…).
    private func guardar(_ nombre: String, _ d: Data) {
        let docs = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0]
        let limpio = nombre.replacingOccurrences(of: "/", with: "_")
        var dest = docs.appendingPathComponent(limpio)
        var n = 2
        while FileManager.default.fileExists(atPath: dest.path) {
            let base = (limpio as NSString).deletingPathExtension, ext = (limpio as NSString).pathExtension
            dest = docs.appendingPathComponent(ext.isEmpty ? "\(base) (\(n))" : "\(base) (\(n)).\(ext)"); n += 1
        }
        do { try d.write(to: dest) } catch { return }
        let a = UIActivityViewController(activityItems: [dest], applicationActivities: nil)
        if let p = a.popoverPresentationController { p.sourceView = view; p.sourceRect = CGRect(x: view.bounds.midX, y: view.bounds.midY, width: 1, height: 1) }
        present(a, animated: true)
    }

    // ---------------- archivos que llegan desde otra app
    func recibir(_ url: URL) {
        let acceso = url.startAccessingSecurityScopedResource()
        defer { if acceso { url.stopAccessingSecurityScopedResource() } }
        var texto: String? = nil
        var err: NSError?
        NSFileCoordinator().coordinate(readingItemAt: url, options: [.withoutChanges], error: &err) { u in
            if let d = try? Data(contentsOf: u) { texto = String(data: d, encoding: .utf8) ?? String(data: d, encoding: .isoLatin1) }
        }
        guard let t = texto else { return }
        pendientes.append((url.lastPathComponent, t))
        if cargada { vaciarPendientes() }
    }
    private func vaciarPendientes() {
        guard cargada, !pendientes.isEmpty else { return }
        let l = pendientes; pendientes = []
        for (n, t) in l {
            guard let jn = try? JSONSerialization.data(withJSONObject: [n, t]), let s = String(data: jn, encoding: .utf8) else { continue }
            web.evaluateJavaScript("(function(a){if(window.RV_recibir)RV_recibir(a[0],a[1]);})(\(s))", completionHandler: nil)
        }
    }
}
