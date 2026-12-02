// Run: node tools/test-youtube-script.js  (needs Playwright). Offline: serves YouTube-shaped pages locally.
// Offline test: serves YouTube-shaped pages from local fixtures (no network) and checks the script.
const { chromium, devices } = require('playwright');
const fs = require('fs');
const script = fs.readFileSync(require('path').join(__dirname, '../app/src/main/assets/youtube/goosle.js'), 'utf8');
const cfg = 'window.__goosleConfig=' + JSON.stringify({ hideShorts: true, hideRecommendations: true, hideSlop: true, backgroundPlay: true, slopWords: ['ai generated', 'sora'] }) + ';';
const ADS = { adPlacements: [{ adPlacementRenderer: { config: { kind: 'AD_PLACEMENT_KIND_START' } } }], playerAds: [{ playerLegacyDesktopWatchAdsRenderer: {} }], adSlots: [{}], adBreakHeartbeatParams: 'x' };
const playerJson = JSON.stringify({ playabilityStatus: { status: 'OK' }, streamingData: { formats: [] }, videoDetails: { title: 'Test' }, ...ADS });
const nextJson = JSON.stringify({ contents: {}, playerResponse: { streamingData: {}, ...ADS } });
const page = (body) => `<!doctype html><html><head><title>Test - YouTube</title></head><body>${body}</body></html>`;
const watch = page(`
<script>var ytInitialPlayerResponse = ${playerJson};</script>
<div id="movie_player" class="html5-video-player ad-showing"><video></video>
  <button class="ytp-skip-ad-button" onclick="window.__skipped=(window.__skipped||0)+1">Skip</button></div>
<ad-slot-renderer id="adslot">AD</ad-slot-renderer>
<ytm-promoted-sparkles-web-renderer id="promo">Promo</ytm-promoted-sparkles-web-renderer>
<ytm-mealbar-promo-renderer id="mealbar">Get Premium</ytm-mealbar-promo-renderer>
<ytm-item-section-renderer section-identifier="related-items" id="related">Related</ytm-item-section-renderer>
<script>
  fetch('/youtubei/v1/player', {method:'POST'}).then(r => r.json()).then(d => window.__viaJson = d);
  fetch('/youtubei/v1/next', {method:'POST'}).then(r => r.text()).then(t => window.__viaParse = JSON.parse(t));
  var x = new XMLHttpRequest(); x.open('POST', '/youtubei/v1/player'); x.onload = () => window.__viaXhr = JSON.parse(x.responseText); x.send();
</script>`);
const results = page(`
<ytm-video-with-context-renderer id="normal"><h3>How bridges work</h3><span>Practical Engineering</span></ytm-video-with-context-renderer>
<ytm-video-with-context-renderer id="slop"><h3>Epic AI generated music video</h3><span>Some channel</span></ytm-video-with-context-renderer>
<ytm-video-with-context-renderer id="sora"><h3>Soraya's cooking class</h3></ytm-video-with-context-renderer>
<ytm-video-with-context-renderer id="short"><a href="/shorts/abc">A short</a></ytm-video-with-context-renderer>
<ytm-reel-shelf-renderer id="shelf">Shorts shelf</ytm-reel-shelf-renderer>
<ytm-rich-item-renderer id="adtile"><ad-slot-renderer>Ad</ad-slot-renderer></ytm-rich-item-renderer>`);
(async () => {
  const b = await chromium.launch();
  const ctx = await b.newContext({ ...devices['Pixel 7'] });
  await ctx.route('**/*', (route) => {
    const u = new URL(route.request().url());
    if (u.hostname !== 'm.youtube.com') return route.abort();
    if (u.pathname === '/youtubei/v1/player') return route.fulfill({ contentType: 'application/json', body: playerJson });
    if (u.pathname === '/youtubei/v1/next') return route.fulfill({ contentType: 'application/json', body: nextJson });
    if (u.pathname === '/watch') return route.fulfill({ contentType: 'text/html', body: watch });
    if (u.pathname === '/results') return route.fulfill({ contentType: 'text/html', body: results });
    return route.fulfill({ contentType: 'text/html', body: page('<p>' + u.pathname + '</p>') });
  });
  await ctx.addInitScript(cfg + script);
  const p = await ctx.newPage();
  const errs = []; p.on('pageerror', e => errs.push(e.message));

  const pass = []; const fail = [];
  const check = (name, ok) => (ok ? pass : fail).push(name);
  const adKeys = (o) => o ? ['adPlacements', 'playerAds', 'adSlots', 'adBreakHeartbeatParams'].filter(k => k in o) : ['missing'];

  await p.goto('https://m.youtube.com/watch?v=abc'); await p.waitForTimeout(1500);
  const w = await p.evaluate(() => ({
    initial: window.ytInitialPlayerResponse, viaJson: window.__viaJson, viaParse: window.__viaParse, viaXhr: window.__viaXhr,
    vis: ['adslot', 'promo', 'mealbar', 'related'].map(id => [id, document.getElementById(id).offsetHeight]),
    skipped: window.__skipped || 0, hidden: document.hidden, vstate: document.visibilityState,
  }));
  check('page variable: ad schedule removed', adKeys(w.initial).length === 0 && !!w.initial.streamingData);
  check('fetch + res.json(): ad schedule removed', adKeys(w.viaJson).length === 0 && !!w.viaJson.streamingData);
  check('fetch + JSON.parse (next): ad schedule removed', adKeys(w.viaParse && w.viaParse.playerResponse).length === 0);
  check('XHR + JSON.parse: ad schedule removed', adKeys(w.viaXhr).length === 0);
  check('video data otherwise intact', w.viaJson && w.viaJson.videoDetails.title === 'Test');
  for (const [id, h] of w.vis) check(`hidden: ${id}`, h === 0);
  check('backup: Skip pressed on a showing ad', w.skipped > 0);
  check('background play: page stays "visible"', w.hidden === false && w.vstate === 'visible');

  await p.goto('https://m.youtube.com/results?search_query=x'); await p.waitForTimeout(1500);
  const r = await p.evaluate(() => Object.fromEntries(['normal', 'slop', 'sora', 'short', 'shelf', 'adtile'].map(id => [id, document.getElementById(id).offsetHeight > 0])));
  check('normal video shown', r.normal);
  check('AI slop hidden', !r.slop);
  check('"Soraya" not mistaken for Sora', r.sora);
  check('Short hidden', !r.short);
  check('Shorts shelf hidden', !r.shelf);
  check('ad tile hidden', !r.adtile);

  await p.goto('https://m.youtube.com/shorts/abc123'); await p.waitForTimeout(1500);
  check('Shorts link opens as normal video', p.url().endsWith('/watch?v=abc123'));
  await p.goto('https://m.youtube.com/'); await p.waitForTimeout(1500);
  check('home goes to subscriptions', new URL(p.url()).pathname === '/feed/subscriptions');
  check('no script errors', errs.length === 0);

  console.log('PASS', pass.length); pass.forEach(x => console.log('  ✓ ' + x));
  console.log('FAIL', fail.length); fail.forEach(x => console.log('  ✗ ' + x));
  if (errs.length) console.log('errors', errs);
  await b.close();
  process.exit(fail.length ? 1 : 0);
})();
