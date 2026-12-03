// Drives the app's WebView over the Chrome DevTools protocol (adb-forwarded
// to localhost:9222): plays a song, then reports playback state on demand.
//   node drive.js play | state | check (exit 2 unless playing) | download | offline | fullscreen
const mode = process.argv[2] || 'state';
(async () => {
  // The WebView's debugging target can take a while to appear after launch.
  let page, pages = [];
  for (let i = 0; i < 45 && !page; i++) {
    try { pages = await (await fetch('http://127.0.0.1:9222/json')).json(); } catch { pages = []; }
    page = pages.find(p => p.url.startsWith('http://10.0.2.2'));
    if (!page) await new Promise(r => setTimeout(r, 2000));
  }
  if (!page) throw new Error('no WebView page found; targets: ' + JSON.stringify(pages.map(p => p.url)));
  const ws = new WebSocket(page.webSocketDebuggerUrl);
  let n = 0;
  const pending = new Map();
  ws.onmessage = e => { const m = JSON.parse(e.data); if (pending.has(m.id)) { pending.get(m.id)(m); pending.delete(m.id); } };
  await new Promise((ok, fail) => { ws.onopen = ok; ws.onerror = fail; });
  // A page that goes away mid-test would otherwise end node silently with exit 0.
  ws.onclose = () => { console.error('drive failed: the page closed the connection (' + mode + ')'); process.exit(3); };
  const ev = expr => new Promise(ok => {
    const id = ++n;
    pending.set(id, m => ok(m.result && m.result.result ? m.result.result.value : m));
    ws.send(JSON.stringify({ id, method: 'Runtime.evaluate', params: { expression: expr, awaitPromise: true, returnByValue: true } }));
  });
  const state = () => ev(`JSON.stringify({ title: (current() || {}).title, t: Math.round(audio.currentTime * 10) / 10, paused: audio.paused, index: S.index, queue: S.queue.length, visible: document.visibilityState, error: audio.error && audio.error.code })`);
  if (mode === 'play') {
    for (let i = 0; i < 30; i++) {
      if (await ev(`!!document.querySelector('.qp-grid .row')`)) break;
      await new Promise(r => setTimeout(r, 1000));
    }
    console.log('page:', page.url);
    await ev(`document.querySelector('.qp-grid .row').click(); true`);
    await new Promise(r => setTimeout(r, 8000));
  }
  const wait = async (expr, secs) => {
    for (let i = 0; i < secs * 2; i++) {
      try { if (await ev(expr) === true) return true; } catch { /* page reloading */ }
      await new Promise(r => setTimeout(r, 500));
    }
    return false;
  };
  if (mode === 'download') {
    // Download the song that's playing, inside the app's WebView.
    console.log('storage:', await ev(`JSON.stringify({ indexedDB: !!window.indexedDB, secure: window.isSecureContext })`));
    await ev(`download([current()]); true`);
    const ok = await wait(`Object.keys(dl.list).includes(current().videoId) && !dl.running`, 60);
    console.log('download', ok ? 'done' : 'did not finish', await ev(`JSON.stringify({ songs: Object.keys(dl.list).length, size: dlBytes() })`));
    ws.onclose = null; ws.close();
    process.exit(ok ? 0 : 2);
  }
  if (mode === 'offline') {
    // The server is off: reload; the app must open its Downloads and play one.
    await ev(`location.reload(); true`);
    await new Promise(r => setTimeout(r, 3000));
    const off = await wait(`typeof S !== 'undefined' && S.offline === true && !!document.querySelector('.dl-actions [data-act=list-play]')`, 40);
    if (!off) { console.error('offline mode did not start:', await ev(`document.body.innerText.slice(0, 200)`)); ws.onclose = null; ws.close(); process.exit(2); }
    await ev(`document.querySelector('.dl-actions [data-act=list-play]').click(); true`);
    const playing = await wait(`!audio.paused && audio.currentTime > 1 && audio.src.startsWith('blob:')`, 20);
    console.log('offline', playing ? 'playing a download' : 'NOT playing', await state());
    ws.onclose = null; ws.close();
    process.exit(playing ? 0 : 2);
  }
  if (mode === 'fullscreen') {
    // The phone is sideways: show the player's video full screen, and check
    // its controls fit what's visible (the bottom row was cut off on phones).
    await ev(`openPlayer(); document.querySelector('#pp-art').classList.add('show-video'); setFullscreen(true); true`);
    await new Promise(r => setTimeout(r, 2500));
    const m = JSON.parse(await ev(`(() => {
      const vv = window.visualViewport, b = document.querySelector('.fs-bottom').getBoundingClientRect(), a = document.querySelector('#pp-art').getBoundingClientRect();
      return JSON.stringify({ fs: document.querySelector('#pp-art').classList.contains('fs'), page: [innerWidth, innerHeight], visible: [vv.width, vv.height, vv.offsetTop, vv.scale], screen: [screen.width, screen.height, devicePixelRatio], box: [a.left, a.top, a.width, a.height], bottomRow: [b.top, b.bottom] });
    })()`));
    const fits = m.fs && m.bottomRow[1] <= m.visible[1] + m.visible[2] + 2 && m.bottomRow[1] > 0;
    console.log('full screen', fits ? 'fits' : 'DOES NOT FIT', JSON.stringify(m));
    ws.onclose = null; ws.close();
    process.exit(fits ? 0 : 2);
  }
  if (mode === 'check') {
    // Is music still playing? The position moves on (or the next song started).
    const a = JSON.parse(await state());
    await new Promise(r => setTimeout(r, 5000));
    const b = JSON.parse(await state());
    console.log('check', JSON.stringify(a), '->', JSON.stringify(b));
    ws.onclose = null; ws.close();
    if (b.paused || !(b.t > a.t || b.index !== a.index)) { console.error('not playing'); process.exit(2); }
    return;
  }
  console.log(mode, await state());
  ws.onclose = null; ws.close();
})().catch(e => { console.error('drive failed:', e.message); process.exit(1); });
