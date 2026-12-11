import Foundation
import Network

/// Servidor web mínimo dentro de la app (solo 127.0.0.1): sirve la carpeta "web" del paquete.
/// Así la página corre como en Safari (trabajadores, WebAssembly, IndexedDB) y sin internet.
final class Servidor {
    let puerto: UInt16
    private var oyente: NWListener?
    private let cola = DispatchQueue(label: "servidor.local", qos: .userInitiated, attributes: .concurrent)
    private let raiz: URL

    init(puerto: UInt16) {
        self.puerto = puerto
        raiz = Bundle.main.resourceURL!.appendingPathComponent("web", isDirectory: true)
    }

    var url: URL { URL(string: "http://127.0.0.1:\(puerto)/index.html")! }

    func iniciar() {
        if let o = oyente, o.state == .ready || o.state == .setup { return }
        oyente?.cancel()
        do {
            let p = NWParameters.tcp
            p.allowLocalEndpointReuse = true
            p.requiredLocalEndpoint = NWEndpoint.hostPort(host: "127.0.0.1", port: NWEndpoint.Port(rawValue: puerto)!)
            let o = try NWListener(using: p)
            o.newConnectionHandler = { [weak self] c in self?.atender(c) }
            o.stateUpdateHandler = { [weak self] s in
                if case .failed = s { self?.oyente = nil; DispatchQueue.main.asyncAfter(deadline: .now() + 0.5) { self?.iniciar() } }
            }
            o.start(queue: cola)
            oyente = o
        } catch {
            DispatchQueue.main.asyncAfter(deadline: .now() + 0.5) { [weak self] in self?.iniciar() }
        }
    }

    private func atender(_ c: NWConnection) {
        c.start(queue: cola)
        leer(c, Data())
    }

    private func leer(_ c: NWConnection, _ acum: Data) {
        c.receive(minimumIncompleteLength: 1, maximumLength: 65536) { [weak self] d, _, fin, err in
            guard let self = self else { c.cancel(); return }
            var buf = acum
            if let d = d { buf.append(d) }
            if let r = buf.range(of: Data("\r\n\r\n".utf8)) {
                let cab = String(decoding: buf[..<r.lowerBound], as: UTF8.self)
                self.responder(c, cab)
            } else if fin || err != nil || buf.count > 65536 {
                c.cancel()
            } else {
                self.leer(c, buf)
            }
        }
    }

    static func mime(_ n: String) -> String {
        switch (n as NSString).pathExtension.lowercased() {
        case "html", "htm": return "text/html; charset=utf-8"
        case "js", "mjs": return "text/javascript; charset=utf-8"
        case "css": return "text/css; charset=utf-8"
        case "json", "webmanifest": return "application/json; charset=utf-8"
        case "wasm": return "application/wasm"
        case "png": return "image/png"
        case "jpg", "jpeg": return "image/jpeg"
        case "svg": return "image/svg+xml"
        case "gz": return "application/gzip"
        default: return "application/octet-stream"
        }
    }

    private func responder(_ c: NWConnection, _ cab: String) {
        let lineas = cab.components(separatedBy: "\r\n")
        let partes = (lineas.first ?? "").split(separator: " ")
        guard partes.count >= 2 else { c.cancel(); return }
        var ruta = String(partes[1])
        if let q = ruta.firstIndex(where: { $0 == "?" || $0 == "#" }) { ruta = String(ruta[..<q]) }
        ruta = ruta.removingPercentEncoding ?? ruta
        if ruta == "/" { ruta = "/index.html" }
        if ruta.hasPrefix("/assets/") && !FileManager.default.fileExists(atPath: raiz.appendingPathComponent(String(ruta.dropFirst())).path) {
            ruta = "/" + String(ruta.dropFirst("/assets/".count))   // /assets/x → x (catastro)
        }
        let rel = String(ruta.dropFirst())
        let f = raiz.appendingPathComponent(rel)
        var st = 200
        var cuerpo = Data()
        var tipo = Servidor.mime(rel)
        if rel.contains("..") || !f.path.hasPrefix(raiz.path) {
            st = 403
        } else if let d = try? Data(contentsOf: f, options: .mappedIfSafe) {
            cuerpo = d
        } else {
            st = 404; tipo = "text/plain"; cuerpo = Data("no existe".utf8)
        }
        let esHead = partes[0] == "HEAD"
        var h = "HTTP/1.1 \(st) \(st == 200 ? "OK" : "ERR")\r\n"
        h += "Content-Type: \(tipo)\r\nContent-Length: \(cuerpo.count)\r\nCache-Control: no-cache\r\n"
        h += "Access-Control-Allow-Origin: *\r\nCross-Origin-Resource-Policy: cross-origin\r\nConnection: close\r\n\r\n"
        var salida = Data(h.utf8)
        if !esHead { salida.append(cuerpo) }
        c.send(content: salida, completion: .contentProcessed { _ in c.cancel() })
    }
}

/// Une los trozos base64 que manda la página y los escribe como archivo temporal.
final class Recibidos {
    private var abiertos: [String: (URL, FileHandle)] = [:]
    private(set) var listos: [String: [URL]] = [:]
    func inicio(_ id: String, _ nombre: String) {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent(id, isDirectory: true)
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        let limpio = nombre.replacingOccurrences(of: "/", with: "_")
        let u = dir.appendingPathComponent(limpio.isEmpty ? "archivo" : limpio)
        FileManager.default.createFile(atPath: u.path, contents: nil)
        if let h = try? FileHandle(forWritingTo: u) { abiertos[id] = (u, h) }
    }
    func parte(_ id: String, _ b64: String) {
        guard let (_, h) = abiertos[id], let d = Data(base64Encoded: b64) else { return }
        h.write(d)
    }
    func fin(_ id: String) {
        guard let (u, h) = abiertos.removeValue(forKey: id) else { return }
        try? h.close()
        listos[id, default: []].append(u)
    }
    func sacar(_ id: String) -> [URL] { listos.removeValue(forKey: id) ?? [] }
}
