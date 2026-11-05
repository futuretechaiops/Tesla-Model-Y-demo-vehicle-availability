# TeslaMY26 - Tesla Model Y pickup checker

Checks which new Tesla Model Y listings in the UK can be registered to a given postcode (default **RG24 9RE**). It opens every listing and reads the "Pickup Location" section, so you see only cars that are actually deliverable to you.

## Run it on a Windows PC (on demand)

**Needs:** Windows 10/11 (64-bit), Microsoft Edge or Google Chrome installed, a normal home or office internet connection.

1. Download `tesla-check.exe` from the [latest release](../../releases/latest).
2. Create a folder for it, for example `C:\TeslaCheck`, and put the exe inside. Avoid `C:\Program Files` and OneDrive-synced folders such as Desktop or Documents, because the log and results files are written next to the exe and those places can block writing.
3. Double-click `tesla-check.exe`. If Windows SmartScreen warns about an unknown app, click **More info**, then **Run anyway** (the exe is not code-signed).
4. Press **Enter** to accept the default postcode, or type another one first.
5. An Edge/Chrome window opens and steps through each listing. Leave it alone until it finishes (a few minutes).
6. Read the result in the console window: it lists each car as `AVAILABLE` or `no`, then a summary with links for the deliverable ones. Press **Enter** to close.

To skip the postcode prompt, open Command Prompt in the folder and run:

```
tesla-check.exe "RG24 9RE"
```

## Files it creates (next to the exe)

| File | What it is |
|---|---|
| `tesla-results.json` | Full results of the last successful run |
| `tesla-log.txt` | Everything the console showed, plus system info and full error details. Overwritten each run |
| `tesla-error.png` | Screenshot of the browser at the moment of a failure (only created on failure) |

## If something goes wrong

The exe records errors automatically. Send these for debugging, both from the same folder as the exe:

1. `tesla-log.txt` (always)
2. `tesla-error.png` (if it exists)

Common problems:

- **No Edge/Chrome found** - install Edge or Chrome, or set the environment variable `BROWSER_PATH` to the browser's `.exe`.
- **Tesla inventory API returned 403** - Tesla blocked the connection. Do not run it from a cloud server or VPN; use your normal home connection.
- **Listings show "ERROR: Waiting failed"** - the page loaded slowly. Run it again.

## Rebuilding the exe

Edit `exe/check.js`, then in GitHub go to **Actions -> Build Windows exe -> Run workflow**. A new release with the updated exe is published automatically.

## GitHub Action (cloud scheduler)

`.github/workflows/tesla-model-y.yml` can run the same check on a schedule, but Tesla blocks GitHub's cloud runners (403), so it only works on a self-hosted runner on a home machine. For most use, the exe above is simpler.
