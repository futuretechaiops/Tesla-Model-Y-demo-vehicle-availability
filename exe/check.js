// Tesla Model Y pickup check: opens Edge/Chrome, lists new Model Y, opens each car, reports pickup for a postcode.
// Every run writes tesla-log.txt (all output + any error) next to the exe; a failure also saves tesla-error.png.
const puppeteer = require('puppeteer-core');
const fs = require('fs');
const os = require('os');
const path = require('path');
const readline = require('readline');

const DIR = process.pkg ? path.dirname(process.execPath) : __dirname;
const LOG = path.join(DIR, 'tesla-log.txt');
const SHOT = path.join(DIR, 'tesla-error.png');
const stamp = () => new Date().toISOString();
const write = (s) => { try { fs.appendFileSync(LOG, s + '\n'); } catch (e) { /* log folder not writable: keep going */ } };
try { fs.writeFileSync(LOG, ''); } catch (e) { /* ignore */ }
const out = console.log, err = console.error;
console.log = (...a) => { write(`[${stamp()}] ${a.join(' ')}`); out(...a); };
console.error = (...a) => { write(`[${stamp()}] ERROR ${a.join(' ')}`); err(...a); };
write(`Run started ${stamp()}\nOS: ${os.type()} ${os.release()} ${os.arch()} | Node: ${process.version} | Folder: ${DIR}\nArgs: ${process.argv.slice(2).join(' ')}\n`);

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
let page;

async function main() {
  const def = 'RG24 9RE';
  const postcode = (process.argv[2] || (await ask(`Registration postcode [${def}]: `)) || def).trim().toUpperCase();
  console.log('Postcode:', postcode);
  const exe = BROWSERS.find((p) => fs.existsSync(p));
  if (!exe) throw new Error('No Edge/Chrome found. Set BROWSER_PATH to its .exe');
  console.log('Browser:', exe);

  const browser = await puppeteer.launch({ executablePath: exe, headless: false, defaultViewport: null, userDataDir: path.join(DIR, 'browser-profile'), args: ['--window-size=1200,900', '--no-first-run', '--no-default-browser-check'] });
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
    const url = `https://www.tesla.com/en_GB/my/order/${c.VIN}?titleStatus=new&redirect=no&postal=${encodeURIComponent(postcode)}#overview`;
    let pickup;
    try {
      await page.goto(url, { waitUntil: 'domcontentloaded', timeout: 60000 });
      await page.waitForFunction(() => document.body.innerText.includes('Pickup Location'), { timeout: 30000 });
      pickup = await page.evaluate(() => {
        const t = document.body.innerText, i = t.indexOf('Pickup Location'), j = t.indexOf('Continue', i);
        return t.slice(i + 15, j > i ? j : i + 400).trim().replace(/\s+/g, ' ');
      });
    } catch (e) {
      pickup = 'ERROR: ' + e.message.split('\n')[0];
      write(`  page error for ${url}\n  ${e.stack}`);
    }
    const ok = !pickup.startsWith('ERROR') && !NO_PICKUP.test(pickup);
    rows.push({ trim: c.TrimName, price: c.TotalPrice, demo: !!c.IsDemo, miles: c.Odometer, url, ok, pickup });
    console.log(`[${n + 1}/${cars.length}] ${ok ? 'AVAILABLE' : 'no       '}  ${c.TrimName}  £${c.TotalPrice}${c.IsDemo ? ' (demo ' + c.Odometer + ' mi)' : ''}  ${pickup.startsWith('ERROR') ? pickup : ''}`);
  }
  await browser.close();

  const good = rows.filter((r) => r.ok);
  console.log(`\n=== ${good.length} of ${rows.length} can be registered to ${postcode} ===`);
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
  .finally(async () => { await ask('\nPress Enter to close...'); process.exit(0); });
