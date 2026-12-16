const { _android } = require('playwright');
const { execSync } = require('child_process');
const fs = require('fs');
const sleep = ms => new Promise(r => setTimeout(r, ms));
const res = { passi: [] };
const ok = (nome, esito, dett) => { res.passi.push({ nome, esito: esito ? 'OK' : 'FALLITO', dett }); console.log(esito ? 'OK ' : 'NO ', nome, dett || ''); };
(async () => {
  fs.mkdirSync('shots', { recursive: true });
  console.log('cerco il dispositivo');
  const devs = await _android.devices();
  console.log('dispositivi', devs.length);
  const dev = devs[0];
  const shot = async n => { try { await dev.screenshot({ path: `shots/${n}.png` }); } catch (e) { console.log('screenshot', n, e.message); } };
  await dev.shell('am force-stop it.passat.dashboard');
  await dev.shell('am start -n it.passat.dashboard/.MainActivity');
  console.log('app avviata');
  await sleep(8000);
  try { await dev.screenshot({ path: 'shots/00-subito.png' }); } catch (e) { console.log('shot0', e.message); }
  console.log('socket', (await dev.shell('cat /proc/net/unix | grep -a devtools')).toString());
  const wv = await dev.webView({ pkg: 'it.passat.dashboard' }, { timeout: 90000 });
  console.log('webview trovata');
  const pg = await wv.page();
  console.log('pagina', pg.url());
  pg.on('pageerror', e => ok('errore JavaScript', false, e.message));
  await pg.waitForSelector('#dspd', { timeout: 90000 });
  await sleep(4000);
  await shot('01-avvio');
  res.info = await pg.evaluate(() => { try { return JSON.parse(PassatApp.info()); } catch (e) { return String(e); } });
  ok('app collegata alla pagina (ponte PassatApp)', typeof res.info === 'object', JSON.stringify(res.info));
  ok('testo non ingrandito (larghezza pagina)', await pg.evaluate(() => innerWidth >= 1000), await pg.evaluate(() => innerWidth + 'x' + innerHeight));
  // guida simulata: 25 m al secondo verso est, circa 90 km/h
  let lat = 45.4642, lon = 9.1900, maxV = 0;
  for (let i = 0; i < 25; i++) {
    lon += 0.000318;
    execSync(`adb emu geo fix ${lon.toFixed(6)} ${lat.toFixed(6)}`);
    await sleep(1000);
    const v = +(await pg.textContent('#dspd')); if (v > maxV) maxV = v;
  }
  await shot('02-guida-gps');
  ok('velocità dal GPS', maxV >= 40, 'massima letta ' + maxV + ' km/h');
  await sleep(4000);
  const wx = await pg.evaluate(() => [document.getElementById('temp').textContent, document.getElementById('wxd').textContent]);
  ok('meteo scaricato', /\d/.test(wx[0]), wx.join(' · '));
  const overlaps = async () => pg.evaluate(() => {
    const els = [...document.querySelectorAll('button,a,select,#dspd,.dlim,#eco,.drng,.hud span,#time,#wxnow')].filter(e => { const r = e.getBoundingClientRect(); const st = getComputedStyle(e); return r.width > 0 && r.height > 0 && st.visibility !== 'hidden' && !e.closest('dialog:not([open])') && !e.closest('#adas:not(.on)') && !e.closest('[hidden]') && !e.closest('.pane'); });
    const out = []; for (let i = 0; i < els.length; i++) for (let j = i + 1; j < els.length; j++) { const a = els[i], c = els[j]; if (a.contains(c) || c.contains(a)) continue; const r = a.getBoundingClientRect(), s = c.getBoundingClientRect(); const x = Math.min(r.right, s.right) - Math.max(r.left, s.left), y = Math.min(r.bottom, s.bottom) - Math.max(r.top, s.top); if (x > 2 && y > 2) out.push((a.id || a.textContent.trim().slice(0, 15)) + ' × ' + (c.id || c.textContent.trim().slice(0, 15))); }
    document.querySelectorAll('button,a').forEach(e => { if (e.offsetParent && e.scrollWidth > e.clientWidth + 2) out.push('testo tagliato: ' + (e.id || e.textContent.trim().slice(0, 20))); });
    return out; });
  let ov = await overlaps(); ok('schermata principale senza sovrapposizioni', !ov.length, ov.join('; '));
  for (const t of ['guida', 'meteo', 'viaggio', 'auto', 'luoghi', 'tagliandi']) {
    await pg.click('#t-' + t); await sleep(700);
    ov = await overlaps(); ok('scheda ' + t + ' senza sovrapposizioni', !ov.length, ov.join('; '));
    await shot('03-scheda-' + t);
  }
  await pg.click('#mcuBtn'); await sleep(2500); await shot('04-dati-mcu');
  ok('schermata Dati MCU', await pg.evaluate(() => document.getElementById('mcuDlg').open && document.getElementById('mcuScan').textContent.length > 50));
  await pg.click('#mcuDlg .close'); await sleep(500);
  await pg.click('#tabClose'); await sleep(500);
  await pg.click('.gear'); await sleep(1500); await shot('05-scelta-radio');
  const napps = await pg.evaluate(() => document.querySelectorAll('#pk button').length);
  ok('elenco app per la radio', napps > 5, napps + ' app elencate');
  await pg.click('#cancel'); await sleep(500);
  await pg.click('#cameraBtn'); await sleep(9000); await shot('06-telecamera');
  const cam = await pg.evaluate(() => ({ msg: document.getElementById('camMsg').hidden ? '' : document.getElementById('camMsg').textContent }));
  await pg.click('#tDiag'); await sleep(1500); await shot('07-diagnosi-telecamera');
  const diag = await pg.textContent('#diagTxt');
  ok('telecamera accesa con immagini', /✓/.test(diag), (cam.msg ? cam.msg + ' | ' : '') + diag.split('\n').slice(-4).join(' | '));
  await pg.click('#diagClose'); await pg.click('#camClose'); await sleep(800);
  await pg.click('#viewBtn'); await sleep(7000); await shot('08-vista-reale');
  await pg.click('#viewBtn'); await sleep(1500); await shot('09-vista-virtuale');
  await pg.evaluate(() => window.sendReport()); await sleep(3500); await shot('10-invia-rapporto');
  const top = (await dev.shell('dumpsys window windows | grep -E "mCurrentFocus|mFocusedApp"')).toString();
  ok('finestra di condivisione del rapporto', /chooser|Resolver|ChooserActivity/i.test(top), top.trim().split('\n')[0]);
  await dev.shell('input keyevent 4'); await sleep(1000);
  fs.writeFileSync('shots/risultati.json', JSON.stringify(res, null, 1));
  await dev.close();
  process.exit(0);
})().catch(e => { console.log('ERRORE', e); res.errore = String(e); fs.mkdirSync('shots', { recursive: true }); fs.writeFileSync('shots/risultati.json', JSON.stringify(res, null, 1)); process.exit(1); });
