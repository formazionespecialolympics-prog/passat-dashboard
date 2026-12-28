// Copia locale della dashboard: si apre anche senza rete; quando c'è rete prende sempre la versione nuova.
// v4.22.10: «no-cache» = si chiede sempre al sito se la pagina è cambiata. Prima GitHub Pages la faceva tenere in memoria 10 minuti: dopo una pubblicazione lo stereo mostrava ancora la versione vecchia.
// v3.3: anche TensorFlow.js e il modello dei veicoli restano salvati sullo stereo dopo il primo uso (funzionano senza internet).
const C='passat-v4-22-10',M='passat-modelli-1',FILES=['./','./index.html','./manifest.webmanifest','./icon-192.png','./icon-512.png'];
const MOD=/^https:\/\/(cdn\.jsdelivr\.net\/npm\/@tensorflow|storage\.googleapis\.com\/tfjs-models|tfhub\.dev|www\.kaggle\.com\/models)/;
self.addEventListener('install',e=>{self.skipWaiting();e.waitUntil(caches.open(C).then(c=>c.addAll(FILES)))});
self.addEventListener('activate',e=>e.waitUntil(caches.keys().then(k=>Promise.all(k.filter(n=>n!==C&&n!==M).map(n=>caches.delete(n)))).then(()=>self.clients.claim())));
self.addEventListener('fetch',e=>{
  const u=new URL(e.request.url);
  if(e.request.method!=='GET')return;
  if(MOD.test(e.request.url)){ // file che non cambiano mai: prima dalla copia salvata
    e.respondWith(caches.open(M).then(c=>c.match(e.request).then(r=>r||fetch(e.request).then(n=>{if(n.ok)c.put(e.request,n.clone());return n}))));return}
  if(u.origin!==location.origin||u.pathname.indexOf('__dvr')>=0)return; // le immagini della webcam vengono dall'app, mai dalla cache
  e.respondWith(fetch(e.request,{cache:'no-cache'}).then(r=>{if(r.ok){const cp=r.clone();caches.open(C).then(c=>c.put(e.request,cp))}return r}).catch(()=>caches.match(e.request).then(r=>r||caches.match('./index.html'))));
});
