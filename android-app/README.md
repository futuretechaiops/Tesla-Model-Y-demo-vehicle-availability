# Model Y Watch (Android app)

Android app that checks Tesla's UK new-inventory listings for Model Y and reads
each car's Pickup Location section for a chosen postcode (default RG24 9RE).
Checking runs on the phone because Tesla's inventory requests failed with
HTTP 403 from cloud environments tried (GitHub Actions runner and a sandbox),
while the same requests succeed from the phone.

## What it does
- Manual "Check now" scan and up to 3 automatic checks per day (WorkManager,
  8h interval, hard cap of 3 starts per rolling 24h enforced in app code).
- Conservative states only: REVIEW PICKUP DETAILS / NOT AVAILABLE (only on
  Tesla's own refusal wording) / COULD NOT CHECK. No "available" verdict.
- Per-car deduplication ("validate first if this was checked already, then
  proceed with new ones"):
  - Cars are keyed by VIN (licence plate fallback, index last resort).
  - A car verified within the last 12 hours for the same postcode is not
    re-fetched; its remembered result is shown with its original check time.
  - Memory expires after 12h and is isolated per postcode, so an old VIN
    never hides a changed listing forever; error results are never cached.
  - A separate long-lived "seen" store powers change-only notifications:
    alerts fire only for cars NEW to review or flipped not-available ->
    review. Unchanged cars stay silent.
- Stop button aborts a running scan at the next safe point; it never touches
  the automatic schedule.
- On HTTP 403 from Tesla, automatic checks pause until the user resumes them
  in the app. No automatic retries after a refusal.
- Editable UK postcode; manual checks cover up to 50 listings, background
  checks up to 20 (Android worker time limit).

## Layout
- `app/src/main/java/com/modelywatch/app/` - Checker (WebView-based reader),
  CheckWorker (background), Prefs (postcode, cache, seen store), Notify.
- `app/src/main/assets/index.html` - the app UI.

## Build
Android Gradle project (Gradle 7.6.4, compileSdk 33). Debug-signed builds
install over earlier debug builds (same package `com.modelywatch.app`).

The legacy GitHub Actions checker (`.github/workflows/`, `scripts/`) predates
the app and is unchanged; its schedule is untouched pending the owner's call.
