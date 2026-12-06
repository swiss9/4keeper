# 4Keeper — Video Player Overhaul: Session Handoff

**Read this file completely before touching code.** It is the only continuity between three
separate AI sessions. Verify every claim here against the repository before relying on it.

| | |
|---|---|
| Part | 1 of 3 — analysis and design only |
| Session date | 2026-12-06 |
| Branch | `main` |
| Last commit at session start | `aa99f43` "Gestures work in the page again: rest the finger, then drag" |
| Working tree at session start | clean (`git status --porcelain` empty) |
| Source changes this session | **none** (Part 1 is analysis-only by instruction) |
| Build run this session | **none — no source changed.** See "Build verification" |
| Files added this session | `VIDEO_PLAYER_HANDOFF.md` only (commit `5bc7ec6`) |
| Push state | not pushed; CI not triggered by this session |

---

## 1. Project objective

Replace 4Keeper's three unrelated video surfaces with one coherent, Quetta-inspired player
split into three independent layers:

- **A. Video detection + shared playback session** (native state, page-side agent)
- **B. InlineVideoToolbar** (compact floating browser-level toolbar over a playing page video)
- **C. FullscreenVideoPlayer** (dedicated native playback UI, the only place custom gestures exist)

Visual system: background `#09090b`, primary `#ffffff`, secondary `#a1a1aa`, surfaces `#18181b`,
minimal and premium, no gratuitous gradients, no oversized pill cards.

### Explicitly out of scope (do not build)

- Offline video library, local media indexing, downloaded-video management, local playback
  database. VLC / MX Player handle offline files. 4Keeper keeps *downloading* (already shipped),
  not *library management*.

---

## 2. Repository facts you need first

- Shell UI: `www/` (`app.js` 6727 lines, `index.html` 742, `styles.css` 4667). Capacitor copies it
  to `android/app/src/main/assets/public/` via `npx cap sync android` — that folder is generated
  and **gitignored**. Edit `www/`, never the copy.
- All native UI in this project is **programmatic** (no XML layouts except
  `res/layout/activity_main.xml` from the Capacitor template). Do not introduce layout XML.
- Colors are literal (`#09090b`, `#fafafa`) inside Java strings — there is no token file yet.
- `minSdk 24`, `compileSdk/targetSdk 36`, Java 17 source level, AGP via `android/gradlew`.
- Media libraries already present: `media3-exoplayer/-hls/-dash/-ui/-session/-transformer 1.4.1`,
  `androidx.media:media 1.7.0`, OkHttp 4.12, youtubedl-android 0.17.2, NewPipeExtractor 0.27.1.
  **No new dependency is needed for this overhaul.**
- Debug entry points available: Settings → Player → "Test Native Player" calls
  `EmbeddedWebViewPlugin.testNativePlayer`.
- Page-side test harness: `.harness/tmp/sniff/index.html` + `4k-sniffer.js` copy, served over
  `python3 -m http.server 8792` (gitignored, not committed). It stubs `window.FourKeeperHost` with a
  Proxy and asserts via DOM log. **Extend this harness in Part 2/3 instead of building a new one.**

---

## 3. Architecture as it exists today (verified)

There are **three independent player surfaces** with no shared state.

### 3.1 In-page overlay (page JS, shadow DOM) — `assets/4k-sniffer.js`

Injected per page load by `TabClient.onPageFinished` (`EmbeddedWebViewPlugin.java:2041-2045`) and
re-injected when the sniffer is switched back on (`:2912`), guarded by `window.__4kSniffer`.
Contains, in one 1083-line file:

- the media **download sheet** (`render()`, `ytdlpBlock()`, rows, FAB) — this part works and stays;
- an **overlay player**: `#4k-overlay` div (`:108-194`) with a black `dim` layer for "brightness",
  a `#4k-pill` bar with Play/Pause + PiP (`:161-167`), a centre HUD (`:169-183`);
- **gestures**: document capture-phase `touchstart/touchmove/touchend` (`:402-507`);
- **automations**: `skipAd()` every 2nd second (`:523-548`), `dropAdSlots()` every 3rd (`:568-593`),
  `recoverStall()` (`:1023`), a 1 s `setInterval` that re-appends the host and re-renders on SPA nav
  (`:1046-1070`);
- state fan-out to native: `videoState`, `mediaProgress`, `videoSize` (`:201-236`).

Video selection heuristics all live in the page: `biggestVideo()` (`:304`), `visibleBox()` (`:283`,
requires ≥50 % viewport width), `fullscreen()` (`:297`, geometric guess), `watching()` (`:320`).

### 3.2 The site's own fullscreen view

`TabChromeClient.onShowCustomView` (`EmbeddedWebViewPlugin.java:2216-2249`) adds the WebView's custom
view straight to the **activity decor view** (`MATCH_PARENT`) and sets
`SYSTEM_UI_FLAG_FULLSCREEN | HIDE_NAVIGATION | IMMERSIVE_STICKY` on that decor view.
`onHideCustomView` (`:2252-2266`) removes it and restores `SYSTEM_UI_FLAG_VISIBLE`.
No orientation is requested, no insets are handled, and nothing else in the app can exit this state.

### 3.3 Native ExoPlayer activity — `VideoPlayerActivity.java` (581 lines)

Opened by `openPlayer()` (`:1352`) with a **direct stream URL** only. Binds `MediaPlaybackService`,
attaches `PlayerView`, draws its own text-glyph controls (play/pause, seek bar, two labels), has its
own brightness (window `screenBrightness`) and volume (`AudioManager.STREAM_MUSIC`) drags
(`:332-385`), auto-hide after 3.5 s, and PiP (`:495-537`).

### 3.4 Shared state that exists today

| Signal | Producer | Consumer |
|---|---|---|
| `MainActivity.webVideoPlaying` (static) | sniffer `videoState()` | PiP on leave |
| `MainActivity.webVideoWidth/Height` | sniffer `videoSize()` | `pipRatio()` |
| `openPlayer()` intent | sniffer Download/Play | `VideoPlayerActivity` |
| `pageGestureActive` (plugin instance field) | sniffer `gestureActive()` | `PullToRefreshListener` |

There is no session object. Playback truth lives in the page; everything else is a one-way push.

---

## 4. Root causes of the reported bugs

### 4.1 Gestures reach the website's own controls

**Cause:** the gestures are *page JavaScript*, not native touch handling. Consequences are structural:

1. `touchstart` is registered `passive: true` (`4k-sniffer.js:502`) and is **never cancelled**, so the
   site receives a real `touchstart` before 4Keeper decides anything.
2. `touchend` is suppressed only when the drag had already fired (`:487-494`). The site therefore sees
   `touchstart` … (nothing) … and no `touchend`, i.e. an **open touch**. YouTube's player arms its tap
   detector on `touchstart`; the next tap on the same element is read as a **double tap** → 2× speed or
   a seek. This is the direct cause of "playback speed selection gets disrupted" and
   "timestamp and seeking interactions get interrupted".
3. `long`/`press` gating is a JS timer (`holdTimer`, `:430`): it races the site's own gesture timers and
   the browser's scroll slop, which is why detection is inconsistent on real devices.

### 4.2 The pill physically covers the site's control bar

`placePlay()` (`:334-354`) positions the pill with
`top = (r.bottom + 56 <= innerHeight) ? h + 8 : h - 56`.
When the video reaches the bottom of the screen — which is the normal case on YouTube, X and most
players in a full-width WebView — the pill is drawn **inside the video's bottom 56 px**, at
`right: 10px`. That is exactly where YouTube puts the **gear (speed) and fullscreen buttons**, and
where most players place the right end of the progress bar. Taps and drags land on our bar instead of
the page's. `onGestureStart` then deliberately ignores touches inside the pill (`:413-415`), so the
drag falls through to the site's seek bar.

This single geometric defect explains a large share of the "gesture" and "seeking" complaints, and it
is unfixable by tuning: a DOM element cannot be kept out of the page's control bar in general.

### 4.3 "Fullscreen" is not controlled by 4Keeper

- Nothing in the app calls `setRequestedOrientation` (verified: no matches in `java/`, manifest, or
  `www/app.js`). `MainActivity` declares no `screenOrientation` and absorbs `orientation|screenSize`
  in `configChanges`, so the shell follows the sensor while Capacitor's WebView keeps its own layout.
  Landscape therefore depends entirely on the site, and orientation changes are never handled
  deliberately.
- Our own pill has **no fullscreen button** (`:161-167` — Play and PiP only), so the user must use the
  site's button, i.e. the very control our gesture layer fights.
- `onShowCustomView` attaches to the decor view with legacy `SYSTEM_UI_FLAG_*`. Deprecated flags are
  not restored after an inset/keyboard change, and `onHideCustomView` fires only when the *page*
  exits. Hardware Back is not intercepted while a custom view is up, so Back can leave the app with
  the custom view still attached (black screen / stuck immersive). *(Code-verified; not reproduced on
  a device in this session.)*

### 4.4 Gesture detection is inconsistent by construction

- Gestures are bound only from `placePlay()` / unbound by `asleep()` (`:351`, `:371`), and `placePlay`
  runs from a **1 s** `setInterval` plus `scroll`/`resize`/`focus`. After a video starts there is up to
  a second where dragging does nothing.
- `biggestVideo()` scans `document.querySelectorAll('video')` of the **top document only**. Players in
  an iframe or a closed shadow root are invisible → no overlay, no gestures. (`dropAdSlots` handles
  open nodes only, too.)
- `onGestureStart` returns early when `overlay.style.display !== 'block'` (`:404`), so any placement
  failure silently disables gestures.
- `pageGestureActive` is one field on the **shared plugin instance** (`:616`), set by whichever tab's
  page claimed a drag — a drag in tab A suppresses pull-to-refresh in tab B.

### 4.5 The three surfaces duplicate the same behaviour

Brightness and volume are implemented **twice with different semantics**: page-side dims the video rect
and sets `video.volume` on one element (correct, done in `7b1063b`); `VideoPlayerActivity` still dims
the whole window and moves `STREAM_MUSIC` (`:369-385`), i.e. it changes other apps' audio. Controls,
auto-hide, HUD and PiP are implemented twice as well (sniffer pill + native activity) and share nothing.

### 4.6 Verified non-cause (do not "fix" these)

- `skipAd()` cannot hit a speed menu: it only clicks nodes whose text/aria-label matches `/skip/i` and
  is ≤30 chars (`:537-539`). It is a secondary risk at 3 fixed player-corner points, not the reported bug.
- `openPlayer` no longer substitutes a demo URL and `guessFileName` no longer produces "unknown".
- `VideoPlayerActivity`'s deprecated `onBackPressed` override is fine (system back, `targetSdk 36`,
  no predictive-back handler registered in that activity).

---

## 5. Proposed architecture

One rule: **native owns touch, layout and lifecycle; the page only reports and obeys.**

### A. Video detection + shared session

`VideoSession` (new, one per tab, held by a static registry) is the *only* shared state:

```
tabId, elementKey, kind (page|native), playing, positionMs, durationMs, rate,
volume, muted, title, videoW/H, rect (l,t,w,h in CSS px), pageFullscreen, locked
```

- Producer: a new page agent `assets/4k-session.js` replacing the overlay half of `4k-sniffer.js`.
  A `MutationObserver` (not a 1 s poll) discovers `<video>` elements including open shadow roots,
  attaches `play/pause/ended/loadedmetadata/timeupdate/ratechange/volumechange/waiting/playing`
  listeners, and reports `rect` on a `requestAnimationFrame`-coalesced `scroll`/`resize`/`fullscreenchange`.
  Commands come back through one entry point (`window.__4KSession.cmd(op, arg)`).
  **The agent registers zero touch listeners.**
- Consumers: `InlineVideoToolbar`, `FullscreenVideoPlayer`, `MediaPlaybackService` (notification),
  `MainActivity` (PiP). Consumers never read the WebView directly and never read each other.
- The registry exposes an observer interface (`onSessionChanged(VideoSession)`) plus
  `command(tabId, op, arg)`. That is the entire coupling surface.

### B. InlineVideoToolbar (independent)

A native `FrameLayout` added to MainActivity's content root, laid out from `VideoSession.rect`
(CSS px × `webView.getWidth()/innerWidth`), clamped to the WebView bounds.

- Own visibility state (`HIDDEN | COMPACT`), own auto-hide (`COMPACT` fades to a 28 px handle after 2.5 s
  of inactivity), own lifecycle — it never knows whether C is open.
- Buttons (44 dp targets): play/pause, −10 s, +10 s, PiP, enter fullscreen (asks the host to open C),
  and nothing else. Download stays where it is today (the sniffer FAB / sheet).
- **Anchored to the video's top-left corner**, inset 12 px. Deliberately *not* bottom-right: no major
  player keeps controls there (that is gear/fullscreen/skip territory). It never spans a recognisable
  control bar and it is never taller than 44 px, so the page under it stays usable.
- No gesture listeners. It is a plain view; taps outside its own bounds go to the WebView untouched.

### C. FullscreenVideoPlayer (independent)

A full-window `FrameLayout` added to **MainActivity's** root, not a new activity.

> **Decisive constraint found in Part 1:** the site's fullscreen `View` handed to `onShowCustomView`
> belongs to the WebView's own window hierarchy and **cannot be reparented into a different Activity**.
> Therefore C must live in MainActivity. This is also why the current decor-view hack "works" at all.

Two modes behind one chrome:

- `MODE_PAGE` — hosts the site's custom view in `videoSlot`, plus our chrome above it.
- `MODE_NATIVE` — hosts a `PlayerView` bound to `MediaPlaybackService`'s ExoPlayer for direct stream
  URLs (the code currently in `VideoPlayerActivity`, extracted into `NativePlayerSurface`).

Behaviour:

- **Gestures are native and only exist here.** The container overrides
  `onInterceptTouchEvent`: it lets `ACTION_DOWN` reach the child, then intercepts once movement exceeds
  touch slop and is predominantly vertical. The site's view then receives a proper `ACTION_CANCEL`, so
  its own tap/double-tap state machine is reset instead of left armed. This is the mechanism page JS
  cannot provide and is the root fix for §4.1.
  Left half = brightness (window `screenBrightness`, restored on exit), right half = media volume via
  `AudioManager` (allowed here — the player owns the screen), horizontal on the bottom strip = seek.
- Controls: play/pause, seekbar with current/duration, ±10 s, speed sheet (0.25×–2×, applied to the
  page element or `player.setPlaybackSpeed`), screen lock (locks all but the lock button), PiP, close.
  Auto-hide 3 s, tap toggles, HUD for brightness/volume.
- Orientation: `setRequestedOrientation` derived from the video aspect (landscape when
  `videoW >= videoH`, `SCREEN_ORIENTATION_SENSOR_LANDSCAPE`; portrait videos stay
  `SCREEN_ORIENTATION_UNSPECIFIED`). MainActivity already absorbs `orientation|screenSize`, so the
  player re-lays out in `onConfigurationChanged` without a recreate. **Landscape alone never opens C
  and never enables gestures — only an explicit enter does.**
- System UI: `WindowInsetsControllerCompat` (`androidx.core` is already a dependency), hide
  system bars + `BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE`, restore on exit.
- Back: register an `OnBackPressedCallback` (`androidx.activity`) that exits C first.
- Own visibility state; B is untouched while C is open (B hides itself only because the session reports
  a fullscreen rect — one-way, no call into B).

### Independence guarantees (mandatory, check in review)

1. B and C never reference each other's classes. Both reference `VideoSession` and a small
   `PlayerHost` callback (open fullscreen / enter PiP) implemented by `MainActivity`.
2. Each has its own `show()/hide()` and its own handler for auto-hide.
3. Removing C entirely must leave B fully functional, and vice versa.

---

## 6. Files

### New

| Path | Purpose |
|---|---|
| `android/app/src/main/java/com/swiss9/fourkeeper/VideoSession.java` | per-tab state + static registry + observers + `command()` |
| `android/app/src/main/java/com/swiss9/fourkeeper/InlineVideoToolbar.java` | layer B |
| `android/app/src/main/java/com/swiss9/fourkeeper/FullscreenVideoPlayer.java` | layer C (container, chrome, gestures, lock, speed) |
| `android/app/src/main/java/com/swiss9/fourkeeper/NativePlayerSurface.java` | `PlayerView` + service binding, extracted from `VideoPlayerActivity` |
| `android/app/src/main/java/com/swiss9/fourkeeper/PlayerTheme.java` | `#09090b / #18181b / #ffffff / #a1a1aa` + dp helper, one place |
| `android/app/src/main/assets/4k-session.js` | page agent: detection, event reporting, command execution, **no touch listeners** |

### Modified

| Path | What changes |
|---|---|
| `EmbeddedWebViewPlugin.java` (5754 lines) | inject `4k-session.js` at document start (`WebViewCompat.addDocumentStartJavaScript`, same pattern as `4k-youtube.js`) instead of on `onPageFinished`; replace `videoState/mediaProgress/videoSize/gestureActive` (`:1287-1310`, `:1266`) with `sessionEvent(json)` / `sessionRect(...)`; `onShowCustomView` (`:2216`) hands the view to layer C instead of the decor view; `onHideCustomView` notifies C; delete `pageGestureActive` and its two readers (`:504`, `:522`) |
| `MainActivity.java` | host both layers in the content root; `PlayerHost` implementation; `OnBackPressedCallback`; keep `webVideoPlaying`/`webVideoWidth/Height` as session-derived mirrors until PiP moves |
| `MediaPlaybackService.java` | drive `startWeb/updateWebProgress/stopWeb` from `VideoSession` observers instead of the three bridge methods |
| `VideoPlayerActivity.java` | becomes a thin wrapper around `NativePlayerSurface` (keeps Settings → "Test Native Player" working), or is deleted once C is verified |
| `assets/4k-sniffer.js` | **delete** `dim`, `#4k-overlay`, `#4k-pill`, HUD, `setVideoVolume`, `onGestureStart/Move/End`, `bindGestures`, `placePlay`'s overlay code, `skipAd`'s fixed-point clicking if it fights C — keep the sheet, FAB, `reportProgress` replacement, `dropAdSlots`, `recoverStall` |
| `www/app.js`, `www/index.html`, `www/styles.css` | new "Player" settings rows (default speed, gesture side swap, auto-fullscreen on rotate = off by default); keep the existing `settingSection('Player', …)` block at `app.js:4779` as the anchor |
| `AndroidManifest.xml` | likely unchanged (no new activity under the chosen design) |

### Explicitly not touched

`FilterEngine.java`, `AdBlockManager.java`, `MultiThreadDownloader.java`, `NewPipeDownloader.java`,
`assets/4k-overlay.js` (ad cleanup), `assets/4k-youtube.js` (ad scrub), `assets/4k-reading.js`.

---

## 7. Implementation plan

### Part 2 — Layer A + Layer B (next session)

1. `VideoSession.java` + registry + observers. Pure Java, no UI. Compiles alone.
2. `assets/4k-session.js`: detection via `MutationObserver` (recursive walk for open shadow roots),
   coalesced rect reporting, command entry point. Extend `.harness/tmp/sniff/index.html` with session
   checks (element discovered, play/pause raises events, rect follows scroll, **no document-level touch
   listener is registered** — assert with a monkey-patched `addEventListener`).
3. Plugin wiring: document-start injection, `sessionEvent`/`sessionRect` bridge methods,
   remove `gestureActive` + `pageGestureActive` (and keep pull-to-refresh working via a session flag).
4. Strip the overlay/gesture half of `4k-sniffer.js`; keep the download sheet intact and re-run the
   existing 13 sniffer checks.
5. `InlineVideoToolbar.java` + `PlayerTheme.java`, hosted by MainActivity, driven by the session.
6. **Build**: `cd android && ./gradlew assembleDebug` (or push and read CI). Do not start Part 3 before
   this is green.

### Part 3 — Layer C (+ migration)

7. `NativePlayerSurface.java` extracted from `VideoPlayerActivity`; `VideoPlayerActivity` reduced to a
   wrapper, still working for Settings → "Test Native Player".
8. `FullscreenVideoPlayer.java`: container, `onInterceptTouchEvent` gesture layer, chrome, auto-hide,
   lock, speed, insets, orientation, back handling, PiP hand-off.
9. `onShowCustomView` → `MODE_PAGE`; `openPlayer()` → `MODE_NATIVE`. Delete the decor-view code and the
   duplicate brightness/volume from `VideoPlayerActivity`.
10. Settings "Player" rows in `www/`, then `npx cap sync android`.
11. **Build + device pass**: YouTube (speed menu, seek, timestamps, fullscreen, rotate), one iframe
    player, one HLS site, one direct-mp4 site. Record each result in this file.

---

## 8. Decisions made (do not re-litigate without a reason)

| # | Decision | Why |
|---|---|---|
| D1 | Gestures become **native**, page JS keeps **zero** touch listeners | §4.1/§4.2: only native `onInterceptTouchEvent` can deliver a correct `ACTION_CANCEL` to the site |
| D2 | Layer C is a **ViewGroup in MainActivity**, not a new Activity | the site's custom view cannot cross activity windows (§5C) |
| D3 | One shared object (`VideoSession`) is the only coupling between B and C | user requirement: independent lifecycles |
| D4 | Toolbar anchors **top-left**, never bottom-right | bottom-right is gear/fullscreen/skip territory (§4.2) |
| D5 | Keep the existing `MediaPlaybackService` + ExoPlayer as `MODE_NATIVE`; do not rewrite | it already works, including the foreground-notification crash fix |
| D6 | Keep downloads exactly as they are; no library/index (user exclusion) | scope |
| D7 | Page-side heuristic fullscreen detection (`fullscreen()` geometric test) is deleted | unreliable; use `document.fullscreenElement` / the native custom-view signal instead |

---

## 9. Task ledger

### Completed (Part 1)

- [x] Read `VIDEO_PLAYER_HANDOFF.md` — did not exist; created it.
- [x] Verified repository state: `main` @ `aa99f43`, clean tree, HEAD == local `origin/main`.
- [x] Read: `EmbeddedWebViewPlugin.java` (relevant regions), `MainActivity.java`,
      `VideoPlayerActivity.java`, `MediaPlaybackService.java` (API surface), `assets/4k-sniffer.js`,
      `assets/4k-overlay.js`, manifest, both `build.gradle` files, CI workflow.
- [x] Root-caused all six reported symptoms with file:line evidence (§4).
- [x] Designed the three layers, the coupling contract and the independence guarantees (§5).
- [x] File-level change list and a two-part implementation plan (§6-7).

### Remaining (Part 2/3) — in order

- [ ] `VideoSession.java` + registry
- [ ] `assets/4k-session.js` + harness checks
- [ ] Plugin bridge rewrite (`sessionEvent`, `sessionRect`, drop `gestureActive`)
- [ ] Strip overlay/gestures from `4k-sniffer.js` (keep the sheet)
- [ ] `InlineVideoToolbar.java` + `PlayerTheme.java`
- [ ] Build green + device check (Part 2 exit gate)
- [ ] `NativePlayerSurface.java` extraction
- [ ] `FullscreenVideoPlayer.java`
- [ ] `onShowCustomView` / `openPlayer` migration, delete decor-view code
- [ ] Settings "Player" rows in `www/`
- [ ] Build green + full device pass (Part 3 exit gate)

---

## 10. Build verification

**This session changed no Kotlin/Java/JS source, so no build was run and none is claimed.**
What is known and how it can be checked:

- Last recorded CI result for these commits: run `47642830934` — green (recorded in an earlier
  session). **Not re-verified in this session**: `gh api` failed with a TLS handshake timeout from this
  device, so treat CI status as unconfirmed.
- Local build is *possible* on this device (Java 21, `gradle`, `d8`, `aapt2`, `apksigner` installed and
  `android/gradlew` present; `dl.google.com` reachable) but needs the Android SDK for **API 36** and a
  full AGP dependency download. If used, call `android_sdk_install` (platform 36, gradle) once and then
  `cd android && ./gradlew assembleDebug`. Expect a long first run.
- Preferred check while iterating: push to `main` and read the `Build Android APK` workflow
  (`.github/workflows/build.yml` → `./gradlew assembleDebug`, artifact `app-debug`).
- Never mark a task complete in §9 without an actual compiler run.

---

## 11. Known problems / risks to watch

1. `EmbeddedWebViewPlugin.java` is 5754 lines. Splitting it is **not** part of this overhaul; touch only
   the regions listed in §6, and keep the existing `try/catch` discipline around WebView callbacks (an
   exception escaping one kills the process — see the `blocksRequest` wrapper).
2. The sniffer is the only path to the downloader. Any edit to `4k-sniffer.js` must keep the sheet,
   FAB badge, `pushSniffer` update protocol and `MEDIA_SCAN_JS` rows working. Nothing is committed
   unless the sniff harness still passes.
3. Bridge methods are called from page JS; they must keep validating `secretToken`.
4. `videoState`/`mediaProgress`/`videoSize` are currently the *only* producers of PiP and notification
   state. They must be re-pointed at `VideoSession` in the same commit that deletes them, or background
   audio/PiP breaks.
5. WebView rect → view coordinates: a `<video>` inside an iframe reports iframe-local coordinates.
   Do not draw the toolbar from iframe rects (the page agent only reports top-document geometry;
   iframes are handled by the site's own fullscreen, which lands in `MODE_PAGE`).
6. Horizontal-seek gesture must not fire while the controls are visible (conflicts with dragging the
   seekbar); gate it on `controlsHidden`.

---

## 12. Exact next action for Part 2

Create `android/app/src/main/java/com/swiss9/fourkeeper/VideoSession.java`:

- immutable-ish public fields per §5A (`tabId`, `elementKey`, `kind`, `playing`, `positionMs`,
  `durationMs`, `rate`, `volume`, `muted`, `title`, `videoW/H`, `rectLeft/Top/Width/Height`,
  `pageFullscreen`, `visible`);
- `static VideoSession of(int tabId)`, `static void remove(int tabId)`,
  `static void update(int tabId, JSONObject json)`, `static void addObserver(Observer o)` /
  `removeObserver(Observer o)`, `static void command(int tabId, String op, String arg)` (dispatches to
  the tab's `WebView.evaluateJavascript("window.__4KSession&&window.__4KSession.cmd(...)")`);
- observer callbacks dispatched on the main thread only, and only when a field actually changed.

Then, and only then, write `assets/4k-session.js` and wire the plugin. Build before moving on.

---

## 13. Session checkpoint (Part 1)

- Delivered: full architecture analysis, six root causes with line evidence, three-layer design,
  component responsibilities, file list, two-part plan, decisions log.
- Source code modified: **none**. Commit contains `VIDEO_PLAYER_HANDOFF.md` only.
- Builds run: **none** (nothing to build). No unverified functionality is claimed anywhere.
- Known unverified assumptions: the exact on-device behaviour of Back during `MODE_PAGE` fullscreen
  (§4.3), and whether any site relies on our page-side `skipAd` corner clicks once layer C exists.
- Next session starts at §12 and must not skip the build gate at §7 step 6.
