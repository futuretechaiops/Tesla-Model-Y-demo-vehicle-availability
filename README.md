# TeslaMY26 - Tesla Model Y pickup checker

Checks which new Tesla Model Y listings in the UK can be registered to a given postcode (default **RG24 9RE**). It opens every listing and reads the "Pickup Location" section, so you see only cars that are actually deliverable to you.

## Run it on a Windows PC (on demand)

**Needs:** Windows 10/11 (64-bit), Microsoft Edge or Google Chrome installed, a normal home or office internet connection.

1. Download `tesla-check.exe` from the [latest release](../../releases/latest).
2. Create a folder for it, for example `C:\TeslaCheck`, and put the exe inside. Avoid `C:\Program Files` and OneDrive-synced folders such as Desktop or Documents, because the log, results and database files are written next to the exe and those places can block writing.
3. Double-click `tesla-check.exe`. If Windows SmartScreen warns about an unknown app, click **More info**, then **Run anyway** (the exe is not code-signed).
4. Press **Enter** to accept the default postcode, or type another one first.
5. An Edge/Chrome window opens and steps through each listing. Leave it alone until it finishes (a few minutes).
6. Read the result in the console window. Each car is shown as:
   - `AVAILABLE` - Tesla's page confirmed your postcode can take this car.
   - `no` - Tesla says it is not available for your postcode.
   - `UNSURE` - the page never gave a clear answer after 3 tries. Check the link yourself and send `tesla-log.txt`.

   Then a summary lists the deliverable cars with links. Press **Enter** to close.

To skip the postcode prompt, open Command Prompt in the folder and run:

```
tesla-check.exe "RG24 9RE"
```

## Car database (so cars are not re-checked every time)

Each car has a unique id (its VIN-style code in the Tesla link). The tool remembers the answer for each postcode + car in `tesla-db.json`:

- A car that was **not available** is skipped for 24 hours (shown as "checked earlier"), then checked again.
- A car that is **available** is always re-checked, so you never act on stale good news.
- **UNSURE** answers are never saved, so they are retried on the next run.

Delete `tesla-db.json` to force a full re-check.

## Files it creates (next to the exe)

| File | What it is |
|---|---|
| `tesla-results.json` | Full results of the last successful run |
| `tesla-db.json` | The car database described above |
| `tesla-log.txt` | Everything the console showed, plus system info and full error details. Overwritten each run |
| `tesla-error.png` | Screenshot of the browser at the moment of a failure (only created on failure) |
| `browser-profile` (folder) | Separate Edge/Chrome profile the tool uses, so your own browser can stay open |

## If something goes wrong

The exe records errors automatically. Send these for debugging, both from the same folder as the exe:

1. `tesla-log.txt` (always)
2. `tesla-error.png` (if it exists)

Common problems:

- **No Edge/Chrome found** - install Edge or Chrome, or set the environment variable `BROWSER_PATH` to the browser's `.exe`.
- **Tesla inventory API returned 403** - Tesla blocked the connection. Do not run it from a cloud server or VPN; use your normal home connection.
- **Cars show UNSURE** - the page loaded slowly or looks different from what the tool expects. Run it again; if it persists, send `tesla-log.txt`.

## Rebuilding the exe

Edit `exe/check.js`, then in GitHub go to **Actions -> Build Windows exe -> Run workflow**. A new release with the updated exe is published automatically.

## GitHub Action (cloud scheduler)

`.github/workflows/tesla-model-y.yml` can run the older script on a schedule, but Tesla blocks GitHub's cloud runners (403), so it only works on a self-hosted runner on a home machine. For most use, the exe above is simpler.
