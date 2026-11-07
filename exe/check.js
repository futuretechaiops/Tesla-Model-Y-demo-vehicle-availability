// Tesla Model Y pickup check: opens Edge/Chrome, lists new Model Y, opens each car, TYPES the postcode into the
// order page's "Registration Postcode" form, and reports pickup. (Tesla ignores a postcode in the URL.)
// Files next to the exe: tesla-log.txt (every run), tesla-error.png (on failure), tesla-debug.png (first unclear car),
// tesla-results.json, tesla-db.json (car database).
const puppeteer = require('puppeteer-core');
const fs = require('fs');
const os = require('os');
const path = require('path');
const readline = require('readline');

const DIR = process.pkg ? path.dirname(process.execPath) : __dirname;
const LOG = path.join(DIR, 'tesla-log.txt');
const SHOT = path.join(DIR, 'tesla-error.png');
const DEBUG_SHOT = path.join(DIR, 'tesla-debug.png');
const DBF = path.join(DIR, 'tesla-db.json');
const PROFILE = path.join(os.tmpdir(), 'tesla-check-' + Date.now()); // fresh profile each run: a stuck Edge from an earlier run cannot block this one
const RECHECK_MS = 24 * 3600 * 1000; // an "unavailable" answer is trusted for 24h, then re-checked
const DB_VERSION = 2; // entries written by older versions (postcode never entered) are ignored
const stamp = () => new Date().toISOString();
const write = (s) => { try { fs.appendFileSync(LOG, s + '\n'); } catch (e) { /* log folder not writable: keep going */ } };
try { fs.writeFileSync(LOG, ''); } catch (e) { /* ignore */ }
const out = console.log, err = console.error;
console.log = (...a) => { write(`[${stamp()}] ${a.join(' ')}`); out(...a); };
console.error = (...a) => { write(`[${stamp()}] ERROR ${a.join(' ')}`); err(...a); };
write(`Run started ${stamp()}\nOS: ${os.type()} ${os.release()} ${os.arch()} | Node: ${process.version} | Folder: ${DIR}\nArgs: ${process.argv.slice(2).join(' ')}\n`);

// Car database: key = postcode|VIN (Tesla's unique vehicle id) -> { v, status, price, url, firstSeen, lastChecked }
let db = {};
try { db = JSON.parse(fs.readFileSync(DBF, 'utf8')); } catch (e) {
  if (e.code !== 'ENOENT') { try { fs.renameSync(DBF, DBF + '.bak'); } catch (x) { /* ignore */ } console.log('tesla-db.json was unreadable, moved to tesla-db.json.bak and starting fresh'); }
}
const saveDb = () => fs.writeFileSync(DBF, JSON.stringify(db, null, 2));

const BROWSERS = [
  process.env.BROWSER_PATH,
  'C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe',
  'C:\\Program Files\\Microsoft\\Edge\\Application\\msedge.exe',
  'C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe',
  'C:\\Program Files (x86)\\Google\\Chrome\\Application\\chrome.exe',
  '/usr/bin/google-chrome', '/usr/bin/chromium',
].filter(Boolean);
const NO_PICKUP = /not available for your registration postal code/i;
const ask = (q) => new Promise((r) => { const i = readline.createInterface({ input: process.stdin, output: process.stdout }); i.question(q, (a) => { i.close(); r(a); }); });
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
let page, browser, debugShotTaken = false;

// UK postcodes always end in a 3-character inward code; Tesla's form wants the space ("BR6 9JF"), so add it if missing.
const formatPostcode = (p) => { const c = p.replace(/\s/g, '').toUpperCase(); return c.length > 3 ? c.slice(0, -3) + ' ' + c.slice(-3) : c; };

// An answer is only trusted when the page echoes OUR postcode ("Showing options for CV3 4HD") and the entry form is gone.
// Otherwise (blank postcode, form still showing, page still loading) the result is 'unknown' and gets retried.
function classify(text, pc) {
  const echoed = text.replace(/\s/g, '').toUpperCase().includes('SHOWINGOPTIONSFOR' + pc) && !/Required\s*Submit/i.test(text);
  if (!echoed) return 'unknown';
  return NO_PICKUP.test(text) ? 'unavailable' : 'available';
}

// runs inside the page: true once the Pickup Location section shows our postcode and no entry form
function settled(pc) {
  const t = document.body.innerText, s = t.slice(t.indexOf('Pickup Location'));
  return s.replace(/\s/g, '').toUpperCase().includes('SHOWINGOPTIONSFOR' + pc) && !/Required\s*Submit/i.test(s);
}

// Fill in the postcode form if the page is showing it. Tesla remembers the postcode after the first car, so later cars skip this.
async function enterPostcode(postcode, pc) {
  const box = await page.waitForSelector('::-p-aria(Registration Postcode)', { timeout: 5000 }).catch(() => null);
  if (!box) { write('  postcode box not shown (already remembered or page differs)'); return; }
  await box.click({ clickCount: 3 });
  await page.keyboard.press('Backspace');
  await box.type(postcode, { delay: 60 });
  write(`  typed postcode, box now contains: "${await box.evaluate((el) => el.value)}"`);
  await page.keyboard.press('Enter');
  if (await page.waitForFunction(settled, { timeout: 6000 }, pc).then(() => true).catch(() => false)) return;
  // Enter did nothing: click the Submit button that sits next to the postcode box (not just the first Submit on the page)
  const btn = (await box.evaluateHandle((el) => {
    for (let a = el, i = 0; a && i < 8; a = a.parentElement, i++) {
      const b = [...a.querySelectorAll('button')].find((x) => /submit/i.test((x.innerText || '') + (x.getAttribute('aria-label') || '')));
      if (b) return b;
    }
    return null;
  })).asElement();
  if (btn) { write('  Enter did not submit, clicking Submit button'); await btn.click(); } else write('  no Submit button found next to the box');
}

async function readPickup(url, pc, postcode) {
  await page.goto(url, { waitUntil: 'domcontentloaded', timeout: 60000 });
  await page.waitForFunction(() => document.body.innerText.includes('Pickup Location'), { timeout: 30000 });
  await enterPostcode(postcode, pc);
  await page.waitForFunction(settled, { timeout: 15000 }, pc).catch(() => {});
  return page.evaluate(() => {
    const t = document.body.innerText, i = t.indexOf('Pickup Location'), j = t.indexOf('Continue', i);
    return t.slice(i + 15, j > i ? j : i + 600).trim().replace(/\s+/g, ' ');
  });
}

async function main() {
  const def = 'RG24 9RE';
  const postcode = formatPostcode(process.argv[2] || (await ask(`Registration postcode [${def}]: `)) || def);
  const pc = postcode.replace(/\s/g, '');
  console.log('Postcode:', postcode);
  const exe = BROWSERS.find((p) => fs.existsSync(p));
  if (!exe) throw new Error('No Edge/Chrome found. Set BROWSER_PATH to its .exe');
  console.log('Browser:', exe);

  browser = await puppeteer.launch({ executablePath: exe, headless: false, defaultViewport: null, userDataDir: PROFILE, args: ['--window-size=1200,900', '--no-first-run', '--no-default-browser-check'] });
  page = (await browser.pages())[0] || (await browser.newPage());
  await page.goto(`https://www.tesla.com/en_GB/inventory/new/my?arrangeby=plh&zip=${encodeURIComponent(postcode)}&PaymentType=cash`, { waitUntil: 'domcontentloaded', timeout: 60000 });
  await sleep(5000);

  const query = { query: { model: 'my', condition: 'new', options: {}, arrangeby: 'Price', order: 'asc', market: 'GB', language: 'en', super_region: 'europe', lng: -1.1, lat: 51.26, zip: postcode, range: 0, region: 'GB' }, offset: 0, count: 50, outsideOffset: 0, outsideSearch: false, isFalconDeliverySelectionEnabled: true, version: 'v2' };
  const api = await page.evaluate(async (q) => {
    const r = await fetch('/inventory/api/v4/inventory-results?query=' + encodeURIComponent(JSON.stringify(q)));
    return { status: r.status, body: r.ok ? await r.json() : await r.text().then((t) => t.slice(0, 300)) };
  }, query);
  if (api.status !== 200) throw new Error(`Tesla inventory API returned ${api.status}: ${JSON.stringify(api.body)}`);

  const cars = api.body.results || [];
  console.log(`\nFound ${cars.length} Model Y listings. Checking pickup for ${postcode}...\n`);
  const rows = [];
  for (const [n, c] of cars.entries()) {
    const key = `${pc}|${c.VIN}`;
    const url = `https://www.tesla.com/en_GB/my/order/${c.VIN}?titleStatus=new&redirect=no#overview`;
    const known = db[key];
    const fresh = known && known.v === DB_VERSION;
    let status, pickup = '', cached = false;
    if (fresh && known.status === 'unavailable' && Date.now() - Date.parse(known.lastChecked) < RECHECK_MS) {
      status = 'unavailable'; cached = true; // already checked recently: skip the page visit
    } else {
      for (let attempt = 1; attempt <= 3 && status !== 'available' && status !== 'unavailable'; attempt++) {
        try { pickup = await readPickup(url, pc, postcode); status = classify(pickup, pc); }
        catch (e) { status = 'unknown'; pickup = 'ERROR: ' + e.message.split('\n')[0]; write(`  attempt ${attempt} failed for ${url}\n  ${e.stack}`); }
        if (status === 'unknown') {
          write(`  attempt ${attempt} unclear (${c.VIN}): ${pickup}`);
          if (!debugShotTaken) { debugShotTaken = true; try { await page.screenshot({ path: DEBUG_SHOT }); write('  saved tesla-debug.png'); } catch (x) { /* ignore */ } }
        }
      }
      if (status !== 'unknown') db[key] = { v: DB_VERSION, status, price: c.TotalPrice, url, firstSeen: fresh ? known.firstSeen : stamp(), lastChecked: stamp() };
      saveDb(); // unknown answers are never stored, so they are retried next run
    }
    rows.push({ vin: c.VIN, trim: c.TrimName, price: c.TotalPrice, demo: !!c.IsDemo, miles: c.Odometer, url, status, cached, pickup });
    const label = { available: 'AVAILABLE', unavailable: 'no       ', unknown: 'UNSURE   ' }[status];
    console.log(`[${n + 1}/${cars.length}] ${label}  ${c.TrimName}  £${c.TotalPrice}${c.IsDemo ? ' (demo ' + c.Odometer + ' mi)' : ''}${cached ? '  (checked earlier)' : ''}`);
  }
  await browser.close();

  const good = rows.filter((r) => r.status === 'available');
  const unsure = rows.filter((r) => r.status === 'unknown');
  console.log(`\n=== ${good.length} of ${rows.length} can be registered to ${postcode}${unsure.length ? ' (' + unsure.length + ' unsure - see tesla-log.txt)' : ''} ===`);
  good.forEach((r) => console.log(`- ${r.trim} £${r.price}\n  ${r.url}\n  ${r.pickup}`));
  fs.writeFileSync(path.join(DIR, 'tesla-results.json'), JSON.stringify(rows, null, 2));
  console.log('\nFull results saved to tesla-results.json');
}

main()
  .catch(async (e) => {
    console.error('FAILED:', e.stack || e.message);
    try { if (page) { await page.screenshot({ path: SHOT }); console.log('Saved screenshot:', SHOT); } } catch (x) { /* ignore */ }
    console.log('\nSomething went wrong. Please send the file tesla-log.txt (and tesla-error.png if present) from the exe folder.');
  })
  .finally(async () => {
    try { if (browser) await browser.close(); } catch (x) { /* already closed */ }
    try { fs.rmSync(PROFILE, { recursive: true, force: true }); } catch (x) { /* ignore */ }
    await ask('\nPress Enter to close...'); process.exit(0);
  });
