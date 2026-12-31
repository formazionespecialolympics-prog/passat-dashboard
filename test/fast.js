// Prova veloce (circa 20 s, senza emulatore): apre index.html in Chromium e controlla la decodifica CAN e che la pagina parta senza errori.
// Uso: node test/fast.js   (serve il pacchetto playwright, già presente in CI e in locale)
const path = require('path');
const { chromium } = require('playwright');
let fails = 0;
const ok = (n, c, extra) => { if (!c) fails++; console.log((c ? 'OK     ' : 'FALLITO') + ' ' + n + (c ? '' : ' → ' + extra)); };
(async () => {
  const b = await chromium.launch();
  const p = await (await b.newContext({ viewport: { width: 1024, height: 600 } })).newPage();
  const errs = [];
  p.on('pageerror', e => errs.push(String(e.message || e)));
  await p.goto('file://' + path.resolve(__dirname, '..', 'index.html'));
  await p.waitForTimeout(2500);
  ok('pagina senza errori all\'avvio', errs.length === 0, errs.join(' | '));
  const reg = await p.evaluate(() => (window.__errList ? window.__errList() : []).filter(x => x.m !== 'avvio pagina').map(x => x.m));
  ok('registro errori vuoto', reg.length === 0, reg.join(' | '));
  const d = (t, h) => p.evaluate(([t, h]) => window.__canDecode(t, h), [t, h]);
  ok('pacchetto 0x41/02 riconosciuto', await d(0x41, '02 03 3d 00 00 05 64 00 0a 03 63 88 37') === true);
  ok('pacchetto non numerico rifiutato', await d(0x41, 'zz') === false);
  ok('valore non stringa rifiutato', await p.evaluate(() => window.__canDecode(0x41, 5)) === false);
  await d(0x7d, '01 d8');
  ok('quattro frecce', await p.evaluate(() => window.__blink()) === 'quattro');
  await p.waitForTimeout(1400);
  await d(0x7d, '01 d0');
  const lato = await p.evaluate(() => window.__blink());
  ok('freccia singola (sx o dx)', lato === 'sx' || lato === 'dx', lato);
  await p.waitForTimeout(1400);
  ok('frecce spente dopo 1,4 s', await p.evaluate(() => window.__blink()) === '');
  const t = await p.evaluate(() => window.__timers());
  ok('timer attivi sotto 80', t < 80, t);
  await b.close();
  console.log(fails ? fails + ' prove fallite' : 'tutte le prove passate');
  process.exit(fails ? 1 : 0);
})();
