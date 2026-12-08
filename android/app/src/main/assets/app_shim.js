/* VCR app Android: puentes nativos (descargas, carpeta de fotos, voz). Solo actúa dentro de la app. */
(function () {
  if (window.__appShim || !window.AndroidApp) return;
  window.__appShim = true;
  var A = window.AndroidApp, top = window;

  /* ---------- descargas (blob:/data:) → Descargas/VCR ---------- */
  var nDl = 0;
  function enviarBlob(b, nombre) {
    var id = 'd' + Date.now() + '_' + (++nDl), CH = 393216; // múltiplo de 3 → base64 sin relleno intermedio
    A.dlInicio(id, String(nombre || 'archivo'), b.type || 'application/octet-stream');
    var pos = 0;
    function sig() {
      if (pos >= b.size) { A.dlFin(id); return; }
      var fr = new FileReader();
      fr.onload = function () { var s = String(fr.result); A.dlParte(id, s.slice(s.indexOf(',') + 1)); pos += CH; setTimeout(sig, 0); };
      fr.onerror = function () { A.dlError(id); };
      fr.readAsDataURL(b.slice(pos, pos + CH));
    }
    sig();
  }
  function bajarAncla(a) {
    var href = a.href || '';
    if (!/^(blob:|data:)/i.test(href)) return false;
    var nombre = a.getAttribute('download') || a.download || 'archivo';
    fetch(href).then(function (r) { return r.blob(); }).then(function (b) { enviarBlob(b, nombre); })
      .catch(function (e) { A.aviso('No pude guardar ' + nombre + ': ' + (e && e.message || e)); });
    return true;
  }
  function parchar(w) {
    try {
      if (!w || w.__appDl) return;
      w.__appDl = true;
      var P = w.HTMLAnchorElement.prototype, orig = P.click;
      P.click = function () { if (this.hasAttribute('download') && bajarAncla(this)) return; return orig.apply(this, arguments); };
      w.document.addEventListener('click', function (e) {
        var a = e.target && e.target.closest ? e.target.closest('a[download]') : null;
        if (a && bajarAncla(a)) { e.preventDefault(); e.stopPropagation(); }
      }, true);
      // iframes del mismo origen (georreferenciación)
      w.document.addEventListener('load', function (e) {
        if (e.target && e.target.tagName === 'IFRAME') try { parchar(e.target.contentWindow); } catch (er) { }
      }, true);
    } catch (e) { }
  }
  parchar(window);
  window.__appBajarBlob = enviarBlob;

  /* ---------- archivo descargado de levantamientos → se carga en el revisor ---------- */
  window.__appCargar = function (url, nombre, tipo, que) {
    fetch(url).then(function (r) { return r.blob(); }).then(function (b) {
      var f = new File([b], nombre, { type: tipo || b.type });
      if (que === 'amarre' && typeof cargarAmarreSeguro === 'function') cargarAmarreSeguro(f);
      else if (que === 'zip' && typeof cargarZipSeguro === 'function') cargarZipSeguro(f);
      else if (que === 'ctl' && typeof leerCtlSup === 'function') leerCtlSup(f);
    }).catch(function (e) { A.aviso('No pude abrir ' + nombre + ' en el revisor: ' + (e && e.message || e)); });
  };

  /* ---------- carpeta de fotos (reemplaza showDirectoryPicker) ---------- */
  var cbs = {}, nCb = 0;
  function dirHandle(nombre) {
    var hijos = new Map();
    var h = {
      kind: 'directory', name: nombre, _hijos: hijos,
      entries: async function* () { for (var p of hijos) yield [p[0], p[1]]; },
      values: async function* () { for (var v of hijos.values()) yield v; },
      keys: async function* () { for (var k of hijos.keys()) yield k; },
      getFileHandle: async function (n) { var x = hijos.get(n); if (!x || x.kind !== 'file') { var e = new Error(n); e.name = 'NotFoundError'; throw e; } return x; },
      getDirectoryHandle: async function (n) { var x = hijos.get(n); if (!x || x.kind !== 'directory') { var e = new Error(n); e.name = 'NotFoundError'; throw e; } return x; },
      queryPermission: async function () { return 'granted'; },
      requestPermission: async function () { return 'granted'; }
    };
    h[Symbol.asyncIterator] = h.entries;
    return h;
  }
  function fileHandle(it) {
    return {
      kind: 'file', name: it.n,
      getFile: async function () {
        var r = await fetch('/f/' + it.i);
        if (!r.ok) throw new Error('No pude leer ' + it.n);
        var b = await r.blob();
        return new File([b], it.n, { type: it.t || b.type, lastModified: it.m || Date.now() });
      }
    };
  }
  window.showDirectoryPicker = function () {
    return new Promise(function (ok, ko) {
      var cb = 'c' + (++nCb); cbs[cb] = { ok: ok, ko: ko };
      A.elegirCarpeta(cb);
    });
  };
  window.__appCarpetaRes = function (cb, nombre, error) {
    var p = cbs[cb]; delete cbs[cb]; if (!p) return;
    if (!nombre) { var e = new Error(error || 'Cancelado'); e.name = error ? 'NotReadableError' : 'AbortError'; p.ko(e); return; }
    fetch('/f/lista?' + cb).then(function (r) { return r.json(); }).then(function (lista) {
      var raiz = dirHandle(nombre);
      lista.forEach(function (it) {
        var partes = it.p.split('/'), d = raiz;
        for (var k = 0; k < partes.length - 1; k++) {
          var x = d._hijos.get(partes[k]);
          if (!x) { x = dirHandle(partes[k]); d._hijos.set(partes[k], x); }
          d = x;
        }
        d._hijos.set(it.n, fileHandle(it));
      });
      p.ok(raiz);
    }).catch(function (e) { p.ko(e); });
  };

  /* ---------- micrófono: el reconocimiento nativo lo maneja Android ---------- */
  if (navigator.mediaDevices) {
    var gum = navigator.mediaDevices.getUserMedia ? navigator.mediaDevices.getUserMedia.bind(navigator.mediaDevices) : null;
    navigator.mediaDevices.getUserMedia = function (c) {
      if (c && c.audio && !c.video) {
        return A.micPermiso() ? Promise.resolve({ getTracks: function () { return [{ stop: function () { } }]; }, getAudioTracks: function () { return []; } })
          : Promise.reject(Object.assign(new Error('Permiso de micrófono denegado'), { name: 'NotAllowedError' }));
      }
      return gum ? gum(c) : Promise.reject(new Error('No disponible'));
    };
  }

  /* ---------- reconocimiento de voz (SpeechRecognizer de Android, es-CO) ---------- */
  var actual = null;
  function AppSR() {
    this.lang = 'es-CO'; this.continuous = false; this.interimResults = false; this.maxAlternatives = 1;
    this.onresult = null; this.onerror = null; this.onend = null; this.onstart = null; this._vivo = false;
  }
  AppSR.prototype.start = function () {
    if (actual && actual !== this) actual._fin(true);
    actual = this; this._vivo = true;
    A.vozIniciar(this.lang || 'es-CO', !!this.interimResults, this.maxAlternatives || 1);
  };
  AppSR.prototype.stop = function () { if (actual === this) A.vozParar(); };
  AppSR.prototype.abort = function () {
    if (actual !== this || !this._vivo) return;
    A.vozCancelar(); var me = this; setTimeout(function () { me._fin(); }, 0);
  };
  AppSR.prototype.addEventListener = function (t, f) { this['on' + t] = f; };
  AppSR.prototype._fin = function (silencio) {
    if (!this._vivo) return; this._vivo = false;
    if (actual === this) actual = null;
    if (!silencio && this.onend) try { this.onend({ type: 'end' }); } catch (e) { }
  };
  window.SpeechRecognition = window.webkitSpeechRecognition = AppSR;
  window.__appVoz = function (m) {
    var r = actual; if (!r) return;
    try {
      if (m.tipo === 'res' || m.tipo === 'parcial') {
        if (m.tipo === 'parcial' && !r.interimResults) return;
        var res = (m.textos || []).map(function (t, i) { return { transcript: t, confidence: (m.conf && m.conf[i]) || 0 }; });
        if (!res.length) return;
        res.isFinal = m.tipo === 'res';
        res.item = function (i) { return res[i]; };
        var lista = [res]; lista.item = function (i) { return lista[i]; };
        r.onresult && r.onresult({ type: 'result', resultIndex: 0, results: lista });
      } else if (m.tipo === 'inicio') { r.onstart && r.onstart({ type: 'start' }); }
      else if (m.tipo === 'error') { r.onerror && r.onerror({ type: 'error', error: m.error }); }
      else if (m.tipo === 'fin') { r._fin(); }
    } catch (e) { }
  };
})();
