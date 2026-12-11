const V='dvcr-4.2c-1796952838';
const PRE=['./','./index.html','./manifest.webmanifest','./icon-180.png','./icon-192.png','./icon-512.png','./catastro_cali.vcrt','./catastro_valle.vcrt'];
self.addEventListener('install',e=>{e.waitUntil(caches.open(V).then(c=>c.addAll(PRE)).then(()=>self.skipWaiting()));});
self.addEventListener('activate',e=>{e.waitUntil(caches.keys().then(k=>Promise.all(k.filter(x=>x!==V).map(x=>caches.delete(x)))).then(()=>self.clients.claim()));});
self.addEventListener('fetch',e=>{const r=e.request;if(r.method!=='GET')return;const u=new URL(r.url);
  if(u.origin!==location.origin){ // mapas: red primero y se guardan para usarlos sin internet
    if(/arcgisonline|tile|openstreetmap|google/.test(u.host)) e.respondWith(caches.open(V+'-mapa').then(c=>fetch(r).then(x=>{if(x.ok||x.type==='opaque')c.put(r,x.clone());return x;}).catch(()=>c.match(r))));
    return;}
  if(r.mode==='navigate'){e.respondWith(fetch(r).then(x=>{caches.open(V).then(c=>c.put('./index.html',x.clone()));return x;}).catch(()=>caches.match('./index.html')));return;}
  e.respondWith(caches.match(r,{ignoreSearch:true}).then(m=>m||fetch(r)));});
