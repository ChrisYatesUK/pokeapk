# Card Lens — Pokémon scanner for Android

This project captures/imports a card photo, crops and OCRs it on-device, offers visual matches, confirms the card and printing, then displays the PriceCharting full price guide. This update adds Chromium to the existing Python backend. Android code and API contracts are unchanged.

## Apply this update

Extract the update ZIP into your existing **PokemonScanner project root**, keeping the `backend/` paths and overwriting the matching files. The archive contains changed/new files only. You do not need to rebuild the Android app for this backend change.

### Run locally — no Docker required

From the existing project root, activate your Python environment and run:

```sh
pip install -r backend/requirements.txt
python -m playwright install --with-deps chromium
python backend/server.py
```

If you need a new environment, first run `python -m venv .venv`, then activate it with `. .venv/bin/activate` on Linux/macOS or `.\.venv\Scripts\Activate.ps1` in Windows PowerShell. Use Python 3.10 or newer. cURL must also be installed. Linux system-dependency installation may require administrator access; normal server/browser execution should use a non-root account.

The backend listens on `127.0.0.1:8080`. In the Android emulator, use `http://10.0.2.2:8080` in Backend settings. For a USB-connected phone, run `adb reverse tcp:8080 tcp:8080` and use `http://127.0.0.1:8080`. Debug HTTP is restricted to localhost, 127.0.0.1 and the emulator host 10.0.2.2. Other backend addresses require HTTPS. Release builds need an HTTPS backend.

To bind beyond loopback, set `HOST=0.0.0.0` and a private `API_TOKEN`, and enter that token in the app. Public deployment needs HTTPS, appropriate per-user authentication/rate limiting and a production HTTP deployment; the supplied standard-library HTTP service is for private development use.

### Optional Docker deployment

The existing Dockerfile is updated to install Chromium and run it as a non-root user. From the project root:

```sh
docker build -t card-lens-backend backend
# Set CARD_LENS_TOKEN to a non-empty private value before running this.
docker run --rm --init --shm-size=1g \
  --security-opt seccomp=backend/chromium-seccomp.json \
  -p 127.0.0.1:8080:8080 \
  -e HOST=0.0.0.0 -e API_TOKEN="$CARD_LENS_TOKEN" card-lens-backend
```

The profile is from Playwright v1.56.0: https://github.com/microsoft/playwright/blob/v1.56.0/utils/docker/seccomp_profile.json. Its Apache 2.0 license is included in `backend/PLAYWRIGHT-LICENSE.txt`. Some container hosts prohibit Chromium's required user namespaces; use a host/runtime that supports sandboxed Chromium. The code does not disable the sandbox.

## How Chromium retrieval works

- Pokémon search/detail HTML now uses Playwright Chromium. JavaScript executes, and the backend waits for actual card-result images or `.stats-footer h3 a` before returning rendered HTML to the existing parser.
- One dedicated worker thread owns the Playwright objects. The browser/context is reused between requests, preserving its own public-site cookies in memory. Each request's page is closed. No personal browser profile or login credentials are imported.
- Navigation is limited to 20 seconds, followed by up to 25 seconds waiting for expected content. Startup and the outer request are bounded too. Overlapping uncached Pokémon requests receive a retry message instead of entering a long queue.
- Successful HTML uses the existing five-minute cache. Failed/challenged responses are not cached.
- PriceCharting and reference images continue to use cURL with the browser headers previously requested. Chromium uses its own genuine browser user-agent and headers.
- Main-frame navigation stays restricted to the UK Pokémon card paths. Browser resources are restricted to HTTPS on `pokemon.com`, `www.pokemon.com`, `assets.pokemon.com` and `images.pokemon.com`.
- If a verified legitimate resource host is required, add its exact hostname to `CHROMIUM_EXTRA_HOSTS` (comma-separated). Inspect the real page dependencies before changing this configuration.
- An explicit empty-search message can be supported with `POKEMON_EMPTY_SELECTOR`. Set it only to a verified empty-results selector. Without one, a page with no card results times out rather than being mistaken for a successful result. Pagination continues to recognise `rel=next` links.

Chromium can still receive a challenge. This update does not guarantee challenge resolution, solve CAPTCHAs or provide interactive verification handoff to the Android user. Missing resources, changed HTML and genuine empty searches can also trigger the content timeout. The app receives a descriptive error.

## Existing Android build

Open the existing project root in Android Studio. Install SDK Platform 35/Build Tools 35.0.0 and select JDK 17. The project pins Gradle 8.11.1, AGP 8.9.2 and Kotlin 2.1.20. The app supports Android API 26+.

```sh
./gradlew testDebugUnitTest lintDebug assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

On Windows use `gradlew.bat`. The APK path is `app/build/outputs/apk/debug/app-debug.apk`. The original project includes the wrapper and a GitHub Actions APK workflow. No APK is included in this update.

## API compatibility

All existing routes remain available. Supply `Authorization: Bearer <token>` when configured.

| Endpoint | Query parameters | Result |
|---|---|---|
| `/health` | none | status/version |
| `/pokemon/search` | `name`, or `page` | cards and next-page URL |
| `/pokemon/card` | `url` | name, set, set link, number HTML/text and numerator |
| `/prices/search` | `name`, `number` | product candidates |
| `/prices/card` | `url` | title, complete grade/price rows, source and retrieval time |
| `/image` | `url` | approved Pokémon raster image bytes |

Errors use non-2xx HTTP status and a JSON `error` field. cURL arguments are arrays, without shell interpolation. Redirects and browser navigations are validated.

## Tests and limitations

```sh
python -m unittest discover -s backend/tests -v
```

**25 backend tests pass**, covering parsers, cURL behaviour, Chromium dispatch/cache, mocked DOM waits, timeouts, busy-worker handling, resource/navigation restrictions and page cleanup. See `BUILD_STATUS.md` for live-verification limits.

Playwright is pinned to 1.56.0 with its matching Chromium. Upgrade the package pin and install its matching browser together during maintenance. The browser installation attempted in the authoring environment failed, so live Chromium execution and Pokémon challenge resolution remain unverified. Real Pokémon detail selectors also remain unverified against accessible live HTML. The earlier PriceCharting cURL check extracted 19 price rows.

The original Android build has not been compiled or tested on a device in the authoring environment. Camera capture uses the installed device camera app, crop corners are user-adjusted, OCR is Latin-script and image ranking is dHash rather than a trained card classifier. Users must confirm exact set/number and printing before prices are shown. Price symbols are preserved as the source presents them; no currency conversion or automatic card grading occurs. Photos remain on-device. History is local and deletable.
