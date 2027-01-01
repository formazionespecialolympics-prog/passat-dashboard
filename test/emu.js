// Prova dell'app su emulatore: comandi alla pagina tramite il protocollo di debug del WebView, screenshot con adb.
const { execSync } = require('child_process');
const fs = require('fs');
const WebSocket = require('ws');
const sleep = ms => new Promise(r => setTimeout(r, ms));
const sh = c => execSync(c, { timeout: 60000 }).toString();
const res = { passi: [] };
const ok = (nome, esito, dett) => { res.passi.push({ nome, esito: esito ? 'OK' : 'FALLITO', dett: dett || '' }); console.log(esito ? 'OK ' : 'NO ', nome, '|', dett || ''); };
const shot = n => { try { fs.writeFileSync(`shots/${n}.png`, execSync('adb exec-out screencap -p', { timeout: 30000 })); } catch (e) { console.log('screenshot', n, e.message); } };
let ws, id = 0; const wait = {};
function cdp(method, params) { return new Promise((res, rej) => { const i = ++id; wait[i] = { res, rej }; ws.send(JSON.stringify({ id: i, method, params: params || {} })); setTimeout(() => { if (wait[i]) { delete wait[i]; rej(new Error('timeout ' + method)); } }, 30000); }); }
async function js(expr) { const r = await cdp('Runtime.evaluate', { expression: `(async()=>{${expr}})()`, awaitPromise: true, returnByValue: true }); if (r.exceptionDetails) throw new Error(JSON.stringify(r.exceptionDetails).slice(0, 300)); return r.result.value; }
const click = sel => js(`const e=document.querySelector(${JSON.stringify(sel)});if(!e)throw new Error('manca ${sel}');e.click();return true`);
const text = sel => js(`const e=document.querySelector(${JSON.stringify(sel)});return e?e.textContent:null`);
(async () => {
  fs.mkdirSync('shots', { recursive: true });
  sh('adb shell am force-stop it.passat.dashboard');
  sh('adb shell am start -n it.passat.dashboard/.MainActivity');
  await sleep(8000);
  // primo avvio: come sullo stereo, i permessi vanno concessi dalla finestra di Android
  let asked = 0, miss = 0;
  for (let i = 0; i < 12; i++) {
    let x = ''; try { sh('adb shell uiautomator dump /sdcard/ui.xml'); x = sh('adb shell cat /sdcard/ui.xml'); } catch (e) { }
    const m = x.match(/resource-id="com\.android\.permissioncontroller:id\/(permission_allow_foreground_only_button|permission_allow_button)"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"/);
    if (!m) { if (asked && ++miss >= 3) break; await sleep(2000); continue; }
    miss = 0;
    if (!asked) shot('00-permessi');
    asked++; sh(`adb shell input tap ${(+m[2] + +m[4]) >> 1} ${(+m[3] + +m[5]) >> 1}`); await sleep(2500);
  }
  const perms = sh('adb shell dumpsys package it.passat.dashboard');
  const gCam = /android\.permission\.CAMERA: granted=true/.test(perms), gLoc = /ACCESS_FINE_LOCATION: granted=true/.test(perms);
  ok('primo avvio: richiesta permessi e concessione', asked > 0 && gCam && gLoc, `finestre ${asked}, camera ${gCam}, posizione ${gLoc}`);
  await sleep(3000);
  shot('00-avvio');
  const sock = sh("adb shell cat /proc/net/unix").split('\n').map(l => (l.match(/@(webview_devtools_remote_\d+)/) || [])[1]).filter(Boolean)[0];
  console.log('socket', sock);
  sh(`adb forward tcp:9333 localabstract:${sock}`);
  let pages = [];
  for (let i = 0; i < 20 && !pages.length; i++) { try { pages = JSON.parse(sh('curl -s http://127.0.0.1:9333/json')).filter(p => p.type === 'page'); } catch (e) { } await sleep(1500); }
  console.log('pagine', pages.map(p => p.url));
  ws = new WebSocket(pages[0].webSocketDebuggerUrl);
  await new Promise(r => ws.on('open', r));
  const errs = [];
  ws.on('message', m => { const d = JSON.parse(m); if (d.id && wait[d.id]) { wait[d.id].res(d.result || {}); delete wait[d.id]; } if (d.method === 'Runtime.exceptionThrown') errs.push(JSON.stringify(d.params.exceptionDetails).slice(0, 300)); });
  await cdp('Runtime.enable');
  for (let i = 0; i < 30; i++) { if (await js("return !!document.getElementById('dspd')")) break; await sleep(1000); }
  await sleep(3000);
  res.info = await js("try{return JSON.parse(PassatApp.info())}catch(e){return String(e)}");
  ok('app collegata alla pagina', typeof res.info === 'object', JSON.stringify(res.info));
  const size = await js("return innerWidth+'x'+innerHeight");
  ok('pagina a misura dello schermo', parseInt(size) >= 1000, size);
  // guida simulata verso est: circa 25 m al secondo (90 km/h)
  let lat = 45.4642, lon = 9.19, maxV = 0;
  for (let i = 0; i < 25; i++) {
    lon += 0.000318; sh(`adb emu geo fix ${lon.toFixed(6)} ${lat.toFixed(6)}`); await sleep(1000);
    const v = +(await text('#dspd')); if (v > maxV) maxV = v;
    if (i === 20) shot('02-guida-gps');
  }
  ok('velocità dal GPS (attesa circa 90 km/h)', maxV >= 70 && maxV <= 110, 'massima ' + maxV + ' km/h · ' + await text('#gpsmsg'));
  ok('avviso freno a mano tirato in movimento (cartello dal finto CANBUS)', /Freno a mano|FRENO A MANO/.test(await js("return (window.__sign&&window.__sign())+' '+document.getElementById('alertT').textContent")), await js("return 'cartello: '+(window.__sign&&window.__sign()||'-')+', testo: '+document.getElementById('alertT').textContent"));
  ok('tasto Telefono al posto di YouTube Music', await js("return !!document.getElementById('phoneBtn')&&!document.querySelector('#apps a[href*=youtube]')"), await js("return [...document.querySelectorAll('#apps a')].map(a=>a.textContent).join(' | ')"));
  ok('cartello pericolo ghiaccio sotto 3 gradi', await js("window.wxCur={code:71,temp:1};const iv=setInterval(()=>window.__canDecode(0x41,'02 03 3d 00 00 05 64 00 0a 03 63 88 37'),100);return new Promise(r=>setTimeout(()=>{clearInterval(iv);r(/GHIACCIO/.test(window.__sign())||window.__ice()===1)},1600))"), await js("return 'temp '+window.__ice()+', cartello '+window.__sign()"));
  await sleep(5000);
  ok('meteo scaricato', /\d/.test(await text('#temp')), (await text('#temp')) + ' ' + (await text('#wxd')));
  ok('meteo: 12 ore, prossimi giorni e avvisi', await js("return document.querySelectorAll('#wHours #hours > div').length===12&&document.querySelectorAll('#wDays .wday').length===5&&document.querySelectorAll('#wAlerts .walert').length>0&&!!document.querySelector('#wIco svg')"), await js("return document.querySelectorAll('#wHours #hours > div').length+' ore, '+document.querySelectorAll('#wDays .wday').length+' giorni · '+document.getElementById('wAlerts').textContent"));
  const OV = `const els=[...document.querySelectorAll('button,a,select,#dspd,.dlim,#eco,.drng,.hud span,#time,#wxnow')].filter(e=>{const r=e.getBoundingClientRect(),st=getComputedStyle(e);return r.width>0&&r.height>0&&st.visibility!=='hidden'&&!e.closest('dialog:not([open])')&&!e.closest('#adas:not(.on)')&&!e.closest('[hidden]')&&!e.closest('.pane')&&!e.closest('#alert')});
    const out=[];for(let i=0;i<els.length;i++)for(let j=i+1;j<els.length;j++){const a=els[i],c=els[j];if(a.contains(c)||c.contains(a))continue;const r=a.getBoundingClientRect(),s=c.getBoundingClientRect();const x=Math.min(r.right,s.right)-Math.max(r.left,s.left),y=Math.min(r.bottom,s.bottom)-Math.max(r.top,s.top);if(x>2&&y>2)out.push((a.id||a.textContent.trim().slice(0,15))+' × '+(c.id||c.textContent.trim().slice(0,15)))}
    document.querySelectorAll('button,a').forEach(e=>{if(e.offsetParent&&e.scrollWidth>e.clientWidth+2)out.push('testo tagliato: '+(e.id||e.textContent.trim().slice(0,20)))});return out`;
  let ov = await js(OV); ok('schermata principale senza sovrapposizioni', !ov.length, ov.join('; '));
  shot('01-principale');
  for (const t of ['guida', 'meteo', 'viaggio', 'auto', 'luoghi', 'tagliandi']) {
    await click('#t-' + t); await sleep(900);
    ov = await js(OV); ok('scheda ' + t + ' senza sovrapposizioni', !ov.length, ov.join('; '));
    shot('03-scheda-' + t);
  }
  await click('#mcuBtn'); await sleep(3000); shot('04-dati-mcu');
  ok('schermata Dati MCU', await js("return document.getElementById('mcuDlg').open&&document.getElementById('mcuScan').textContent.length>50"));
  await sleep(4000);
  ok('finestra Dati MCU dentro lo schermo', await js("const r=document.getElementById('mcuDlg').getBoundingClientRect();return r.left>=0&&r.right<=innerWidth+1"), await js("const r=document.getElementById('mcuDlg').getBoundingClientRect();return Math.round(r.left)+'…'+Math.round(r.right)"));
  const mv = await text('#mcuVals'), chips = await text('#canChips');
  ok('CANBUS: valori letti dal servizio (finto CANBUS di prova)', /getOutsideTemp/.test(mv) && /Esterna -?\d/.test(chips) && /Carburante \d+/.test(chips) && /Freno a mano tirato/.test(chips), chips);
  ok('CANBUS: messaggi ricevuti con la callback', /onCarData/.test(mv) && /acqua 8\d/.test(mv), (mv.match(/ICarCallback[^\n]{0,60}/g) || []).slice(0, 3).join(' | ') || mv.slice(0, 150));
  shot('04b-dati-mcu-canbus');
  // v3.5: l'ascolto MCU parte da solo (dopo una reinstallazione non partiva e mancavano carburante, luci, freno, frecce)
  const autoOn = await js("return document.getElementById('mcuDeep').getAttribute('aria-pressed')");
  ok('ascolto MCU Topway partito da solo all\'apertura', autoOn === 'true', 'tasto: ' + autoOn);
  if (autoOn !== 'true') await click('#mcuDeep');
  await sleep(8000);
  const ev = await text('#mcuEv'), mv2 = await text('#mcuVals'), ch2 = await text('#canChips');
  const alive = await js("return document.getElementById('mcuDlg').open");
  ok('ascolto MCU Topway: l\'app resta aperta (finta MCU che si chiude con troppi codici)', alive && (/codici aperti/.test(ev) || /Giri \d/.test(ch2)), (ev.match(/[^\n]*(Topway|codici)[^\n]*/g) || []).slice(0, 2).join(' | '));
  ok('MCU Topway: luci e temperatura ricevute', /0x204 \(luci\) a1\s*1/.test(mv2) && /0x508/.test(mv2), (mv2.match(/MCU 0x[^\n]{0,40}/g) || []).slice(0, 4).join(' | ') || mv2.slice(0, 200));
  ok('box CAN decodificato (giri, batteria, temperatura, km, carburante, freno a mano)', /Giri 8\d\d/.test(ch2) && /Batteria 13/.test(ch2) && /Carburante 55/.test(ch2) && /Freno a mano tirato/.test(ch2) && /CAN contachilometri\s*222088/.test(mv2), ch2);
  shot('04c-mcu-topway');
  ok('chiusura app DVR disponibile', typeof (await js("return PassatApp.freeCamera()")) === 'string', await js("return PassatApp.freeCamera()"));
  await click('#mcuDlg .close'); await sleep(500); await click('#tabClose'); await sleep(600);
  await click('.gear'); await sleep(1500); shot('05-scelta-radio');
  const napps = await js("return document.querySelectorAll('#pk button').length");
  ok('elenco app per la radio', napps > 5, napps + ' app');
  const pick = await js("const b=[...document.querySelectorAll('#pk button')];const t=b.find(x=>/clock|calendar|calcul|orolog/i.test(x.textContent+' '+(x.dataset.p||'')))||b[0];t.click();return t.textContent+' '+(t.dataset.p||'')");
  await sleep(4000); shot('05b-app-aperta');
  const topA = sh('adb shell dumpsys activity activities').match(/mResumedActivity:.*?\{[^}]*?\s(\S+)\//) || [];
  ok('la radio scelta si apre davvero', topA[1] && topA[1] !== 'it.passat.dashboard', pick.trim() + ' → ' + (topA[1] || '?'));
  sh('adb shell am start -n it.passat.dashboard/.MainActivity'); await sleep(4000);
  ok('ritorno alla dashboard dopo la radio', await js("return !!document.getElementById('dspd')"));
  await js("const d=document.querySelector('dialog[open]');if(d)d.close();return 1");
  await click('#cameraBtn'); await sleep(10000); shot('06-telecamera');
  const camMsg = await js("const m=document.getElementById('camMsg');return m.hidden?'':m.textContent");
  await click('#tDiag'); await sleep(1500); shot('07-diagnosi-telecamera');
  const diag = await text('#diagTxt');
  ok('telecamera accesa con immagini', /✓/.test(diag), (camMsg ? camMsg + ' | ' : '') + diag.split('\n').slice(-4).join(' | '));
  ok('webcam USB F-Vision letta dal file VSFILE (finto)', /✓ webcam USB \(file VSFILE/.test(diag), (diag.match(/[^\n]*(VSFILE|F-Vision)[^\n]*/g) || []).slice(-2).join(' | '));
  const dvi = JSON.parse(await js("return PassatApp.dvrInfo()"));
  ok('webcam USB: immagini che cambiano (non ferme)', dvi.immagini_lette > 10 && dvi.uguali_di_fila < 300 && (dvi.immagini_al_secondo || 0) >= 1, 'lette ' + dvi.immagini_lette + ', uguali di fila ' + dvi.uguali_di_fila + ', lettura ' + dvi.lettura + (dvi.errore ? ', ' + dvi.errore : ''));
  await click('#diagClose'); await sleep(1500);
  // app 12: riconoscimento veicoli fatto dall'app (TensorFlow Lite) sulle immagini della webcam F-Vision
  await js("const b=document.getElementById('tCar');if(b.getAttribute('aria-pressed')!=='true')b.click();return 1"); await sleep(7000);
  const nat = await js("return JSON.stringify(window.__nat&&window.__nat())");
  ok('veicoli riconosciuti dall\'app (TensorFlow Lite, non nella pagina)', /"ok":true/.test(nat) && /"runs":[1-9]/.test(nat), String(nat).slice(0, 200));
  shot('06b-telecamera-senza-diagnosi'); await click('#camClose'); await sleep(800);
  await click('#viewBtn'); await sleep(8000); shot('08-vista-reale');
  const arPix = await js("const c=document.getElementById('roadC'),x=c.getContext('2d'),d=x.getImageData(c.width*.2|0,c.height*.3|0,c.width*.6|0,c.height*.4|0).data;let m=0,m2=0,n=0;for(let i=0;i<d.length;i+=16){const l=(d[i]+d[i+1]+d[i+2])/3;m+=l;m2+=l*l;n++}m/=n;return {media:Math.round(m),var:Math.round(m2/n-m*m),disegnato:Date.now()-window.__arDrawn()}");
  ok('vista reale: immagine della webcam disegnata nella scena (non nera)', arPix.media > 15 && arPix.var > 40 && arPix.disegnato < 2000, JSON.stringify(arPix));
  await click('#viewBtn'); await sleep(1500); shot('09-vista-virtuale');
  ok('Passat visibile nella vista virtuale', await js("const h=document.getElementById('scene').getBoundingClientRect();const e=document.elementFromPoint(h.left+h.width/2,h.top+h.height*.75);return !!(e&&e.closest('#scene'))"), await js("const h=document.getElementById('scene').getBoundingClientRect();const e=document.elementFromPoint(h.left+h.width/2,h.top+h.height*.75);return e?(e.id||e.tagName):'niente'"));
  // v3.2: suoni di avviso suonati dall'app (AudioTrack nativo), uno diverso per ogni avviso
  const snd0 = await js("return PassatApp.toneState()");
  await js("window.__beep('coll',true);return 1"); await sleep(1500);
  const snd1 = await js("return PassatApp.toneState()"), sl = await js("return window.__snd()");
  ok('suono avviso collisione suonato dall\'app', sl.via === 'app' && snd1 !== snd0 && /suonati [1-9]\d*\//.test(snd1), JSON.stringify(sl) + ' · ' + snd1);
  await js("window.__beep('lane',true);return 1"); await sleep(1200);
  const snd2 = await js("return PassatApp.toneState()");
  ok('suono uscita di corsia diverso e suonato', snd2 !== snd1 && /740:120/.test(snd2), snd2);
  // v3.2: frecce dal box CAN (tipo 0x7D sub 1)
  const bl = await js("const r=[];window.__canDecode(0x7d,'01 d8');r.push(window.__blink());window.__canDecode(0x7d,'01 c0');await new Promise(z=>setTimeout(z,1400));window.__canDecode(0x7d,'01 d0');r.push(window.__blink());await new Promise(z=>setTimeout(z,1400));window.__canDecode(0x7d,'01 c8');r.push(window.__blink());await new Promise(z=>setTimeout(z,1900));r.push(window.__blink()+'|'+document.body.className);return r.join(', ')");
  ok('frecce e quattro frecce dal CAN (0x7D)', /^quattro, sx, dx, /.test(bl) && !/blk-/.test(bl.split('|')[1]), bl);
  const pb = await js("window.__canDecode(0x24,'04 00');await new Promise(z=>setTimeout(z,500));return !document.getElementById('pbrake').hidden");
  ok('freno a mano dal CAN (0x24 bit 2) mostrato con (P)', pb === true, String(pb) + ' (il finto CANBUS lo tiene tirato: lo spegnimento è provato sul PC)');
  ok('carburante dal CAN con la fonte indicata', /auto/.test(await text('#dfuelS')) && /^\d+ l$/.test((await text('#dfuel')).trim()), (await text('#dfuelS')) + ' ' + (await text('#dfuel')));
  await click('#viewBtn'); await sleep(5000);
  const fps = await js("return window.__dvrFps()");
  ok('webcam: immagini nuove arrivano alla pagina (file finto cambia 2 volte al secondo)', fps >= 1.5, 'immagini al secondo ' + fps + ' · ' + JSON.stringify(JSON.parse(await js("return PassatApp.dvrInfo()"))).slice(0, 200));
  await click('#viewBtn'); await sleep(1000);
 // OBD2: finto ELM327 dentro l'app di prova (l'emulatore non ha il Bluetooth)
  await click('#obdBtn'); await sleep(1500); shot('11a-obd-scelta');
  const devs = await js("return [...document.querySelectorAll('.obdev')].map(b=>b.textContent).join(' | ')");
  ok('OBD: elenco adattatori associati', /OBDII \(finto\)/.test(devs), devs + ' · ' + await text('#obPkTxt'));
  await js("[...document.querySelectorAll('.obdev')].find(b=>/finto/.test(b.textContent)).click();return 1");
  await sleep(10000); shot('11b-obd-motore');
  const og = await js("return ['cool','rpm','load','boost','iat','volt'].map(k=>k+' '+document.querySelector('#og-'+k+' b').textContent).join(', ')");
  ok('OBD: collegato e dati motore letti (acqua, giri, carico, turbo, aria, batteria)', /collegato/.test(await text('#obStT')) && /cool \d+/.test(og) && /rpm \d{4}/.test(og) && /boost \d/.test(og) && /volt 14/.test(og), (await text('#obStT')) + ' · ' + og + ' · ' + await text('#obWarn'));
  await click('[data-o=cons]'); await sleep(5000); shot('11c-obd-consumo');
  ok('OBD: consumo reale', /^\d+,\d$/.test((await text('#ocI')).trim()) && parseFloat((await text('#ocL')).replace(',', '.')) >= 0, (await text('#ocI')) + ' ' + (await text('#ocIU')) + ' · litri ' + (await text('#ocL')) + ' · ' + (await text('#ocE')));
  ok('consumo sotto il tachimetro preso dall\'OBD (etichetta OBD, non stima)', /OBD/.test(await text('#eco em')), (await text('#eco em')) + ' · ' + (await js("return document.getElementById('ecoV')?document.getElementById('ecoV').textContent:''")));
  await click('[data-o=diag]'); await sleep(300); await click('#odRead'); await sleep(5000); shot('11d-obd-diagnosi');
  const dl = await text('#odList');
  ok('OBD: errori letti e spiegati in italiano', /P0401/.test(dl) && /EGR/.test(dl) && /P0234/.test(dl) && /Spia motore ACCESA/.test(await text('#odMil')), (await text('#odMil')) + ' · ' + dl.slice(0, 200));
  await click('#odClear'); await sleep(300); await click('#odClear'); await sleep(6000);
  ok('OBD: cancellazione errori', /Nessun errore/.test(await text('#odList')) && /spenta/.test(await text('#odMil')), (await text('#odMil')) + ' · ' + (await text('#odList')).slice(0, 120));
  shot('11e-obd-errori-cancellati');
  await click('#obClose'); await sleep(2500); shot('11f-guida-con-obd');
  { const ss = await js("return JSON.stringify(window.__sens&&window.__sens())");
    ok('v3.7: saluto all\'avvio mostrato al primo avvio', !!(await js("return window.__greetShown||''")), await js("return window.__greetShown||'(nessuno)'"));
    { const vs = await js("try{return PassatApp.voiceState()+' | voci: '+PassatApp.voices()+' | parla: '+PassatApp.speak('Prova voce',0.5)}catch(e){return 'errore '+e}");
      ok('v3.7: voce (sintesi vocale Android) collegata alla pagina', /stato/.test(vs) && !/errore /.test(vs), vs); }
    { // app 30: voce neurale di Nova (nell'APK, offline)
      let ns = {}; for (let i = 0; i < 60; i++) { ns = JSON.parse(await js("return PassatApp.neuralState()")); if (ns.stato === 'pronta' || /errore/.test(ns.stato)) break; await sleep(3000); }
      ok('app 30: voce neurale pronta', ns.stato === 'pronta', JSON.stringify(ns));
      if (ns.stato === 'pronta') {
        await js("return PassatApp.speak2('Ciao, sono Nova, la tua compagna di viaggio.',0.3,false)"); await sleep(10000);
        ns = JSON.parse(await js("return PassatApp.neuralState()"));
        ok('app 30: la voce neurale genera la frase', ns.frasi >= 1 && ns.audio_ms > 1000, JSON.stringify(ns));
        { // app 33: seconda voce «Sara» (Kokoro)
          await js("PassatApp.setNeuralVoice('sara');return 1"); await sleep(1500);
          let sn = {}; for (let i = 0; i < 80; i++) { sn = JSON.parse(await js("return PassatApp.neuralState()")); if ((sn.stato === 'pronta' && sn.voce === 'sara') || /errore/.test(sn.stato)) break; await sleep(3000); }
          ok('app 33: voce Sara pronta', sn.stato === 'pronta' && sn.voce === 'sara', JSON.stringify(sn));
          if (sn.stato === 'pronta') {
            const n0 = sn.frasi; await js("return PassatApp.speak2('Ciao, sono Nova, la tua compagna di viaggio, e oggi ti accompagno io.',0.3,false)"); await sleep(25000);
            sn = JSON.parse(await js("return PassatApp.neuralState()"));
            ok('app 33: Sara genera la frase', sn.frasi > n0 && sn.audio_ms > 1000, JSON.stringify(sn)); }
          await js("PassatApp.setNeuralVoice('paola');return 1"); await sleep(1000); }
      } }
    await js("window.__hud(true);return 1"); await sleep(1200); shot('13a-vista-head-up');
    ok('v3.7: vista head-up si apre e si chiude', await js("return window.__hud()") && (await js("document.getElementById('hud').click();return window.__hud()")) === false, '');
    await js("window.__showScore({t:Date.now(),km:12.3,min:21,cons:5.8,s:{acc:88,brk:91,rpm:64,cons:80},tot:81,tip:'Cambia marcia prima.'});return 1"); await sleep(800); shot('13b-stile-di-guida');
    ok('v3.7: scheda stile di guida', /81/.test(await text('#scoreC')) && /Viaggio finito/.test(await text('#scoreC')), (await text('#scoreC')).slice(0,120));
    await js("document.getElementById('scoreC').click();return 1");
    ok('v3.6: indicatore cambio marcia caricato', await js("return !!document.getElementById('gearH')&&!!window.__gear"), await js("return JSON.stringify(window.__gear&&window.__gear())"));
    ok('v3.6: striscia sensori OBD visibile, acqua solo nella striscia (non sotto il tachimetro)', /"on":true/.test(ss) && /acqua\d+°/.test(ss) && /batteria/.test(ss) && /"dwat":false/.test(ss), ss); }
  // modalità Sole
  for (let i = 0; i < 4 && !/Sole/.test(await text('#night')); i++) { await click('#night'); await sleep(300); }
  await sleep(1500); shot('12-modalita-sole');
  ov = await js(OV); ok('modalità Sole attiva e senza sovrapposizioni', await js("return document.body.classList.contains('sun')") && !ov.length, (await text('#night')) + ' ' + ov.join('; '));
  await click('#t-meteo'); await sleep(900); shot('12b-sole-meteo'); await click('#tabClose'); await sleep(500);
  for (let i = 0; i < 4 && !/auto/.test(await text('#night')); i++) { await click('#night'); await sleep(300); }
  ok('tasto schermo intero tolto nell\'app (parte già a schermo intero)', await js("return document.getElementById('fs').hidden&&!document.getElementById('fs').offsetWidth"), '');
  const hdr = await js("const ids=['.brand>b','#hodo','#ver','#time','#wx','#snd','#night'];const B=ids.map(q=>{const e=document.querySelector(q);if(!e||!e.offsetWidth)return null;const r=e.getBoundingClientRect();return [q,r.left,r.right,r.top,r.bottom,e.scrollWidth>e.clientWidth+1]}).filter(Boolean);const bad=[];for(let i=0;i<B.length;i++){if(B[i][5])bad.push(B[i][0]+' tagliato');for(let j=i+1;j<B.length;j++){const a=B[i],b=B[j];if(a[1]<b[2]-1&&b[1]<a[2]-1&&a[3]<b[4]-1&&b[3]<a[4]-1)bad.push(a[0]+' sopra '+b[0])}}return document.getElementById('hodo').textContent+' · '+(bad.join(', ')||'nessuna sovrapposizione')");
  ok('barra in alto: km totali (6 cifre) leggibili e senza sovrapposizioni', /^\d{3}\.\d{3} · nessuna/.test(hdr), hdr);
  { // il numero dell'app mostrato deve essere il versionCode vero di build.gradle (prima era scritto a mano e restava fermo)
    const vc = (fs.readFileSync('../android/app/build.gradle', 'utf8').match(/versionCode (\d+)/) || [])[1];
    ok('versione mostrata', new RegExp('v\\d.*app ' + vc + '\\b').test(await text('#ver')), (await text('#ver')) + ' · atteso app ' + vc);
    let upd = ''; try { upd = fs.readFileSync('shots/aggiornamento.txt', 'utf8').trim(); } catch (e) { upd = 'file mancante'; }
    ok('aggiornamento sopra app 20 senza disinstallare', /^OK/.test(upd), upd);
  }
  // app 12: impostazione avvio automatico presente
  await click('#openSet'); await sleep(800); shot('13-impostazioni-avvio');
  ok('impostazione avvio automatico', await js("return !document.getElementById('autoBox').hidden&&document.getElementById('sAuto').checked"), await text('#autoNote'));
  await js("document.getElementById('setDlg').close();return 1");
  await js("window.sendReport();return 1"); await sleep(4000); shot('10-invia-rapporto');
  const top = sh('adb shell dumpsys activity activities | grep -iE "mResumedActivity|ResumedActivity" || true');
  ok('finestra di condivisione del rapporto', /chooser|Resolver/i.test(top), top.trim().split('\n')[0]);
  sh('adb shell input keyevent 4'); await sleep(800);
  ok('nessun errore JavaScript', !errs.length, errs.join(' || '));
  // app 12: senza internet la pagina si apre lo stesso (copia salvata)
  try {
    sh('adb shell svc wifi disable'); sh('adb shell svc data disable'); await sleep(3000);
    await cdp('Page.reload', {}); await sleep(9000);
    const off = await js("return !!document.getElementById('dspd')+' · '+(document.getElementById('ver')||{}).textContent+' · online '+navigator.onLine");
    shot('14-senza-internet');
    ok('senza internet: la dashboard si apre lo stesso', /^true/.test(off), off);
  } catch (e) { ok('senza internet: la dashboard si apre lo stesso', false, String(e).slice(0, 200)); }
  finally { try { sh('adb shell svc wifi enable'); sh('adb shell svc data enable'); } catch (e) { } }
  // app 12: avvio automatico (permesso "mostra sopra le altre app" concesso come farebbe Alfonso)
  try {
    sh('adb shell appops set it.passat.dashboard SYSTEM_ALERT_WINDOW allow');
    sh('adb shell input keyevent 3'); await sleep(3000);
    const away = sh('adb shell dumpsys activity activities | grep -E "mResumedActivity" || true');
    sh('adb shell am broadcast -a android.intent.action.QUICKBOOT_POWERON -n it.passat.dashboard/.AutoStart'); await sleep(5000);
    const back = sh('adb shell dumpsys activity activities | grep -E "mResumedActivity" || true');
    shot('15-avvio-automatico');
    ok('avvio automatico all\'accensione', !/passat/.test(away) && /it\.passat\.dashboard/.test(back), 'prima: ' + away.trim().slice(0, 90) + ' | dopo: ' + back.trim().slice(0, 90));
  } catch (e) { ok('avvio automatico all\'accensione', false, String(e).slice(0, 200)); }
  fs.writeFileSync('shots/risultati.json', JSON.stringify(res, null, 1));
  process.exit(0);
})().catch(e => { console.log('ERRORE', e); res.errore = String(e); fs.writeFileSync('shots/risultati.json', JSON.stringify(res, null, 1)); process.exit(1); });
