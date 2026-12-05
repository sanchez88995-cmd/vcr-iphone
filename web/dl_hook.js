(function () {
  if (window.__appDlHook || !window.AndroidDl) return;
  window.__appDlHook = true;
  var A = window.AndroidDl;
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

})();
