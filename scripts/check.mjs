// Lists new Model Y inventory for a postcode, opens every vehicle's order page,
// and reports which ones show a valid "Pickup Location" for that registration postcode.
import { chromium } from 'playwright';
import { writeFileSync, appendFileSync } from 'node:fs';

const POSTCODE = process.env.POSTCODE || 'RG24 9YR';
const MODEL = process.env.MODEL || 'my';
const NO_PICKUP = /not available for your registration postal code/i;

const browser = await chromium.launch({ args: ['--disable-blink-features=AutomationControlled'] });
const ctx = await browser.newContext({
  locale: 'en-GB',
  timezoneId: 'Europe/London',
  viewport: { width: 1366, height: 900 },
  userAgent:
    'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Safari/537.36',
});
const page = await ctx.newPage();

// 1. Load the inventory page (sets Tesla's cookies), then call the same JSON endpoint the page uses.
await page.goto(
  `https://www.tesla.com/en_GB/inventory/new/${MODEL}?arrangeby=plh&zip=${encodeURIComponent(POSTCODE)}&PaymentType=cash`,
  { waitUntil: 'domcontentloaded', timeout: 60000 },
);
await page.waitForTimeout(5000);

const query = {
  query: { model: MODEL, condition: 'new', options: {}, arrangeby: 'Price', order: 'asc', market: 'GB',
    language: 'en', super_region: 'europe', lng: -1.1, lat: 51.26, zip: POSTCODE, range: 0, region: 'GB' },
  offset: 0, count: 50, outsideOffset: 0, outsideSearch: false,
  isFalconDeliverySelectionEnabled: true, version: 'v2',
};
const api = await page.evaluate(async (q) => {
  const r = await fetch('/inventory/api/v4/inventory-results?query=' + encodeURIComponent(JSON.stringify(q)));
  return { status: r.status, body: r.ok ? await r.json() : await r.text().then((t) => t.slice(0, 200)) };
}, query);

if (api.status !== 200) {
  // Most likely Tesla's bot protection blocking the GitHub runner IP. Fail loudly, don't stay silent.
  console.error(`Inventory API returned ${api.status}: ${JSON.stringify(api.body)}`);
  process.exit(2);
}

const cars = api.body.results || [];
console.log(`Found ${cars.length} listings`);

// 2. Open each vehicle and read the Pickup Location block.
const rows = [];
for (const c of cars) {
  const url = `https://www.tesla.com/en_GB/${MODEL}/order/${c.VIN}?titleStatus=new&redirect=no&postal=${encodeURIComponent(POSTCODE)}#overview`;
  let pickup = '';
  try {
    await page.goto(url, { waitUntil: 'domcontentloaded', timeout: 60000 });
    await page.waitForFunction(() => document.body.innerText.includes('Pickup Location'), null, { timeout: 30000 });
    pickup = await page.evaluate(() => {
      const t = document.body.innerText;
      const i = t.indexOf('Pickup Location');
      const j = t.indexOf('Continue', i);
      return t.slice(i + 'Pickup Location'.length, j > i ? j : i + 400).trim();
    });
  } catch (e) {
    pickup = `ERROR: ${e.message.split('\n')[0]}`;
  }
  const ok = pickup && !pickup.startsWith('ERROR') && !NO_PICKUP.test(pickup);
  rows.push({
    vin: c.VIN, hash: c.Hash, trim: c.TrimName, price: c.TotalPrice, demo: !!c.IsDemo,
    miles: c.Odometer, plate: c.LicensePlate || '', url, deliverable: ok, pickup,
  });
  console.log(`${ok ? 'YES' : 'no '}  ${c.TrimName}  £${c.TotalPrice}  ${c.VIN.slice(-8)}`);
}
await browser.close();

// 3. Write results for the workflow.
const good = rows.filter((r) => r.deliverable);
const errors = rows.filter((r) => r.pickup.startsWith('ERROR')).length;
const key = good.map((r) => r.hash).sort().join(',');
const md = [
  `**Tesla Model Y – pickup available for ${POSTCODE}** (${good.length} of ${rows.length} listings)`, '',
  ...good.map((r) => `- [${r.trim} – £${r.price}${r.demo ? ' (demo, ' + r.miles + ' mi)' : ''}](${r.url})\n  > ${r.pickup.replace(/\n+/g, ' ')}`),
  '', `_${errors} listing(s) could not be checked. Checked ${new Date().toISOString()}_`,
].join('\n');
writeFileSync('report.md', md);
writeFileSync('results.json', JSON.stringify(rows, null, 2));
appendFileSync(process.env.GITHUB_OUTPUT || '/dev/null', `count=${good.length}\nkey=${key}\n`);
