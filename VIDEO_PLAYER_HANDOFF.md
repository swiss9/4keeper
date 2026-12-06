# 4Keeper — Video Player Overhaul: Session Handoff

**Read this file completely before touching code.** It is the only continuity between three
separate AI sessions. Verify every claim here against the repository before relying on it.

| | |
|---|---|
| Part | 2 of 3 — implementation of layers A, B and C (page mode) |
| Session date | 2026-12-06 |
| Branch | `video-player-overhaul` → merged to `main` at the end of this session |
| Commits this session | `c9b9cc9` (layers A + B + C), `2bac4d0` (session-agent fixes), then this handoff commit — fast-forwarded into `main` |
| Source changes this session | 5 files added, 3 modified, 0 removed (see §7) |
| Build run this session | **GitHub Actions `Build Android APK`, run `47671250420` on `c9b9cc9`: SUCCESS** (`./gradlew assembleDebug`, 2m40s). Local Gradle cannot run on this phone — see §10 |
| Tests performed | 4: javac type-check of the new native classes, 26-check headless browser test of the page agent, 7-check sniffer smoke test, CI APK build. All green — see §11 |
| Uncommitted at end of session | none (everything below is committed) |

> **Part 1 (analysis-only) is superseded where it proposed APIs.** Its root-cause analysis in §5
> is still accurate and worth reading; its proposed field list differed slightly from what was
> built. This document describes **what is actually in the tree now**, not what was planned.

---

## 1. Objective and status at a glance

Replace 4Keeper's three unrelated video surfaces with one coherent, Quetta-inspired player split
into three independent layers.

| Layer | Status | Where |
|---|---|---|
| A. Video detection + shared session | **Implemented** | `assets/4k-session.js`, `VideoSession.java` |
| B. InlineVideoToolbar | **Implemented** | `InlineVideoToolbar.java`, hosted by `EmbeddedWebViewPlugin` |
| C. FullscreenVideoPlayer | **Implemented for the site's own fullscreen (`MODE_PAGE`)**. **No `MODE_NATIVE`** (see §8) | `FullscreenVideoPlayer.java` |
| In-page overlay + gestures in `4k-sniffer.js` | **Removed** | — |
| External player intents | **Already existed, untouched** (`startViewIntent` → `Intent.createChooser("Open with")`, `EmbeddedWebViewPlugin.java:3615`) | — |

Visual system used by both native layers: background `#09090b`, primary `#ffffff`, secondary
`#a1a1aa`, surfaces `#18181b`, floating surfaces `0xE618181B`, hairline borders `0x1AFFFFFF`.

---

## 2. Repository facts you need first

- Shell UI: `www/` (`app.js`, `index.html`, `styles.css`). Capacitor copies it to
  `android/app/src/main/assets/public/` — generated, **gitignored**. Edit `www/`, never the copy.
- All native UI in this project is **programmatic** (no layout XML except the Capacitor template).
- Colors are literal ints (`PlayerUi.java` now holds the player palette; the rest of the app still
  uses literals inside Java strings).
- `minSdk 24`, `compileSdk/targetSdk 36`, Java 17 source level, AGP 8.13, Gradle 8.14.3 wrapper.
- Media libraries already present: media3 1.4.1 (`-exoplayer/-hls/-dash/-ui/-session/-transformer`),
  `androidx.media 1.7.0`, OkHttp 4.12, youtubedl-android 0.17.2, NewPipeExtractor 0.27.1,
  androidx.webkit 1.14, androidx.activity 1.11, androidx.core 1.17. **No dependency was added.**
- `androidx.activity.ComponentActivity` is available through `BridgeActivity`; `MainActivity`
  absorbs `orientation|keyboardHidden|…|screenSize|…` in the manifest, so config changes never
  recreate it.

---

## 3. Part 1 findings (verified again this session, kept for context)

The old design had three unconnected surfaces: the page-side overlay in `4k-sniffer.js`, the
decor-view hack in `TabChromeClient.onShowCustomView`, and `VideoPlayerActivity` (ExoPlayer for
direct URLs). Root causes, all re-verified in the tree before the rewrite:

1. **Gestures were page JavaScript**, registered `passive` in the capture phase and never
   cancelled. The site therefore saw `touchstart` … no `touchend` (an open touch), which made
   YouTube's player arm its tap detector and treat the next tap as a double tap → speed/seek
   disruption. This is unfixable from page JS; it needs native touch handling.
2. **The pill physically covered the site's bottom control bar** whenever the player reached the
   bottom of the screen (i.e. almost always), including YouTube's gear and fullscreen button.
3. **Fullscreen was not controlled by 4Keeper**: the site's custom view was dumped on the decor
   view with legacy `SYSTEM_UI_FLAG_*`, no orientation handling, no Back handling, nothing to
   restore the window afterwards.
4. **One shared `pageGestureActive` field** across all tabs, so a drag in tab A suppressed
   pull-to-refresh in tab B.
5. **Duplicated behaviour** between page overlay and `VideoPlayerActivity` (brightness, volume,
   auto-hide, HUD), with different semantics.
6. Non-causes confirmed: `skipAd()` only clicks ≤30-char "skip"-labelled nodes; `openPlayer` no
   longer substitutes a demo URL; `guessFileName` no longer returns "unknown".

---

## 4. Architecture as built

One rule: **native owns touch, layout and lifecycle; the page only reports and obeys.**

```
page video  ──(4k-session.js)──►  FourKeeperHost.session(json)  ──►  VideoSession (per tab)
     ▲                                                                   │  observers (main thread)
     │                                                                   ├──► InlineVideoToolbar (B)
     └──── window.__4KSession.cmd(op,arg) ◄── VideoSession.command() ◄───┤
                                                                         ├──► FullscreenVideoPlayer (C)
                                                                         └──► MainActivity (PiP + notification)
```

- `VideoSession` never holds a `WebView`. Commands go out through
  `VideoSession.setCommandSink(...)`, installed once in `EmbeddedWebViewPlugin.load()`
  (`EmbeddedWebViewPlugin.java:710`) and resolved to the tab's WebView on the UI thread.
- Observers fire on the **main thread only**, and only when a *layout-relevant* field changed.
  Position/rate/volume are excluded from the change signature (they update twice a second), so the
  toolbar never relayouts for a clock tick. C reads them from its own 500 ms ticker.
- B and C never reference each other. B calls `session.command("fullscreen")`; the page's own
  player enters fullscreen; WebView calls `onShowCustomView`; the plugin opens C. C closes itself
  and the page leaves fullscreen. That is the whole coupling.

### A. Page agent — `assets/4k-session.js` (220 lines)

- Injected per page in `TabClient.onPageFinished`, next to the sniffer but **outside** the
  "sniffer enabled" flag (`EmbeddedWebViewPlugin.java:2102`). Token substituted at injection.
- Picks the video the user is actually watching: `visibleBox()` needs ≥160×90 px, ≥50 % of viewport
  width, and ≥60 % of the video inside the viewport — a preview card is not a player.
- Reports `{hasVideo, visible, playing, ended, muted, fullscreen, title, pos, dur, rate, volume,
  vw, vh, l, t, w, h, pw, ph}` to `FourKeeperHost.session(json, token)` on media events, on
  `fullscreenchange`, on `resize`/`scroll` (throttled to 100 ms), and on a 500 ms interval.
- Accepts `cmd(op, arg)`: `play`, `pause`, `toggle`, `seek` (ms), `seekBy` (ms), `rate`,
  `volume`, `mute`, `fullscreen`, `fullscreen-exit`, `pip`.
- **Registers zero touch/pointer/mouse listeners.** Verified by the browser test in §11.
- Uses `requestFullscreen` on the video, then its parent, then `documentElement`; every rejection
  is caught (a rejected promise used to be an uncaught error — fixed this session).

### B. `InlineVideoToolbar.java` (176 lines)

- Added to `android.R.id.content` by `EmbeddedWebViewPlugin.installInlineToolbar()`
  (`:906`), i.e. the same container as the tab WebViews, so page CSS pixels map with
  `width / pageWidth`. `refreshToolbar()` (`:947`) keeps it above the raised tab WebView and is
  called from `activateTab`, `applyActiveVisibility` and `setUiOverlay`.
- Full-size, **not clickable** overlay; only the 40 dp pill and its three 44 dp buttons take
  touches. Everything else falls through to the WebView untouched (a `ViewGroup` that returns
  `false` from dispatch passes the event to the next sibling).
- Buttons: play/pause, PiP (`MainActivity.enterPip`), fullscreen (`session.command("fullscreen")`,
  with a "This page does not allow fullscreen." toast after 1.4 s if nothing happened).
- Own visibility state: shown while the page video plays and is on screen, hidden 2.2 s after a
  pause, hidden while `uiOverlayActive` (dashboard) or the browser is not visible, hidden while
  `pageFullscreen`. Fades with a 180 ms alpha animation.
- Anchored **top-left of the video + 10 dp**, clamped inside the WebView. Not bottom-right: that is
  where players put gear/fullscreen/skip. 44 dp tall, 132 dp wide.

### C. `FullscreenVideoPlayer.java` (823 lines) — `MODE_PAGE` only

- Opened by `TabChromeClient.onShowCustomView` (`EmbeddedWebViewPlugin.java:2274`) via
  `FullscreenVideoPlayer.show(activity, view, callback, tabId)`; it attaches itself to the
  **activity decor view** because the site's fullscreen view belongs to the WebView's window and
  cannot be moved to another activity. `onHideCustomView` (`:2288`) tears it down.
- Chrome over the video slot: close (44 dp), title, lock in a floating top row; play/pause, time,
  seekbar and speed (`1×` → 0.5/0.75/1/1.25/1.5/2 chips) in a floating 56 dp bottom bar.
- Auto-hide 3.2 s while playing; any chrome interaction wakes it. When hidden the bars are
  `INVISIBLE` (not just transparent) so they cannot swallow gestures.
- **Gestures exist only here** (see §5). Brightness uses the window's `screenBrightness`, volume
  `AudioManager.STREAM_MUSIC`, both restored/scoped correctly.
- Orientation: landscape video → `SCREEN_ORIENTATION_SENSOR_LANDSCAPE`; portrait video → leave the
  requested orientation `UNSPECIFIED`. The previous value is restored on exit. Landscape alone
  never opens C and never enables gestures.
- System bars: `WindowInsetsControllerCompat.hide(systemBars())` with
  `BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE`; restored on exit.
- Back: `OnBackPressedCallback` registered while open (Capacitor 7 does not override
  `onBackPressed`, so the dispatcher callback wins) → asks the page to exit fullscreen, force-closes
  after 700 ms if the page does not answer.
- One owner: `static FullscreenVideoPlayer current`; entering twice finishes the previous instance
  first; `MainActivity.onDestroy` calls `release(this)`; window brightness, orientation and bars are
  restored in `restoreFullscreenState()`.

---

## 5. Gesture matrix (only inside C)

| Gesture | Behaviour |
|---|---|
| Vertical drag, left half | Brightness 2 %–100 %, HUD shows percentage |
| Vertical drag, right half | Media volume (system stream), HUD shows percentage |
| Horizontal drag, **chrome hidden** | Seek preview in the HUD, applied on release (max ±120 s across the screen) |
| Horizontal drag, chrome visible | **Not claimed** — it would fight the seekbar |
| Single tap, chrome hidden | Shows our chrome (the tap is claimed); the site sees nothing |
| Single tap, chrome visible | Passes to the site, so its own controls stay reachable; ours hide on the 3.2 s timer |
| Locked | Every touch is consumed except the 44 dp unlock button |

Implementation notes:
- `onInterceptTouchEvent` claims a vertical drag only after `touchSlop` and `|dy| > 1.2|dx|`; the
  site's view then receives a real `ACTION_CANCEL` (the child already had `ACTION_DOWN`).
- Horizontal seek is only claimed after `1.5 × slop` and `|dx| > 1.5|dy|`.
- `ACTION_CANCEL` ends any gesture and keeps the brightness/volume already applied (that is what the
  user asked for), hides the HUD, re-arms auto-hide.
- A drag that starts on our own bars is never claimed (the bars are children; the `DOWN` hit-test
  returns false).

---

## 6. Playback state wiring (what replaced the old bridges)

Deleted from `PageBridge`: `videoState`, `mediaProgress`, `videoSize`, `gestureActive`
(and the plugin's `pageGestureActive` field plus its three uses in `PullToRefreshListener`).

Now:
- `FourKeeperHost.session(json, token)` → `VideoSession.update(tabId, JSONObject)` (bridge thread,
  posted to main).
- `MainActivity` observes the session (`MainActivity.java:42`): sets `webVideoPlaying`,
  `webVideoWidth/Height`, and starts/stops `MediaPlaybackService.startWeb/stopWeb` on a real
  transition. A 1 s ticker (`:55`) feeds `updateWebProgress` so the notification keeps its clock.
- `VideoSession.announce(tabId)` is called from `activateTab` so PiP/notification follow a tab
  switch even when that tab's fields did not change.
- `EmbeddedWebViewPlugin.webMediaCommand()` (notification play/pause) now goes through
  `VideoSession.command` first, with the old direct-`<video>` JS kept only as a fallback.
- `VideoSession.remove(tabId)` on tab close, `VideoSession.release()` on plugin destroy.

---

## 7. Files

**Added**

| File | Lines | Purpose |
|---|---|---|
| `android/app/src/main/assets/4k-session.js` | 220 | Layer A page agent |
| `android/app/src/main/java/com/swiss9/fourkeeper/VideoSession.java` | 203 | Per-tab shared state, observers, command sink |
| `android/app/src/main/java/com/swiss9/fourkeeper/PlayerUi.java` | 188 | Player palette, dp, pills, vector icon view, icon button |
| `android/app/src/main/java/com/swiss9/fourkeeper/InlineVideoToolbar.java` | 176 | Layer B |
| `android/app/src/main/java/com/swiss9/fourkeeper/FullscreenVideoPlayer.java` | 823 | Layer C (`MODE_PAGE`), chrome, gestures, lock |

**Modified**

| File | Change |
|---|---|
| `android/app/src/main/java/com/swiss9/fourkeeper/EmbeddedWebViewPlugin.java` | session agent injection + `session` bridge, command sink, toolbar install/refresh, `onShowCustomView`/`onHideCustomView` delegate to C, removed the four old bridges + `pageGestureActive`, `VideoSession.remove` on tab close/closeAll, `activeTabIdOf()` |
| `android/app/src/main/java/com/swiss9/fourkeeper/MainActivity.java` | session observer for PiP/notification, 1 s progress ticker, `onDestroy` cleanup + `FullscreenVideoPlayer.release` |
| `android/app/src/main/assets/4k-sniffer.js` | 1083 → 699 lines: removed `#4k-overlay`, `#4k-pill`, HUD, dim layer, all gesture listeners, the three state reports, `placePlay`/`asleep`/`paint`; kept the download sheet, FAB/badge, `skipAd`, `dropAdSlots`, `recoverStall`, SPA re-render |

**Removed:** nothing. `VideoPlayerActivity` and `MediaPlaybackService` are untouched (still the
player for direct streams/downloads).

---

## 8. Completed vs incomplete

### Completed and wired

- Shared session per tab, with command channel both ways.
- Inline toolbar with play/pause, PiP and fullscreen request, no page touch interception.
- C hosting the site's own fullscreen view with native chrome (close, title, lock, play/pause,
  seekbar, current/duration, 0.5×–2× speed).
- Brightness/volume/horizontal-seek gestures, HUD feedback, cancellation, screen lock.
- Auto-hiding controls, landscape orientation for landscape video, system bars hidden/restored,
  hardware Back exits C, brightness/orientation restored on exit, single-instance guard, release
  on activity destroy.
- PiP entry on leaving the app, PiP aspect from the video's real size, background notification
  with title/clock/progress driven from the session.
- Sniffer download flow unchanged (sheet, yt-dlp probe, formats, rows, FAB badge) and now free of
  player UI.

### Not implemented (do not claim otherwise)

1. **`MODE_NATIVE` (ExoPlayer inside C).** C only shows the site's own fullscreen view. Direct
   `.mp4`/`.m3u8` playback still opens `VideoPlayerActivity`, which has its own gestures. Merging
   the two is the Part 3 decision (§13).
2. **Reliable fullscreen entry from the toolbar.** `requestFullscreen` from
   `evaluateJavascript` has no user activation, so Chrome-based WebView may reject it. The button
   then toasts "This page does not allow fullscreen." The reliable path into C is the site's own
   fullscreen button (a real tap) → `onShowCustomView`. Not yet measured on a device.
3. **Double-tap seek, ±10 s buttons, per-video "hide toolbar" action.** Deliberately out of scope.
4. **Iframe / closed-shadow-root videos.** The page agent only sees the top document (same limit as
   before). A cross-origin iframe that goes fullscreen is handled by WebView itself; C is not
   involved.
5. **PiP button inside C** and "external player" shortcut inside C.
6. **Landscape lock for portrait videos** (a portrait video in C keeps the current orientation).
7. **C's chrome does not emulate the site's controls.** The site's own controls remain in its
   fullscreen view; ours floats above it. On YouTube both bars appear at the bottom — visually
   busy, functionally fine.

---

## 9. Known bugs / limitations found this session

1. **Toolbar covers the site's top-left area** (title, back-to-feed). Chosen deliberately over the
   bottom-right (gear/fullscreen/skip). If a site puts a control at the video's top-left, the pill
   sits over it. Not observed on a device yet.
2. **Our chrome and the site's chrome are both on screen in C.** Our bars auto-hide after 3.2 s;
   the site's behave as they do. No attempt is made to suppress the site's UI (that would require
   per-site hacks).
3. **Single tap while our chrome is hidden is consumed** to bring our chrome back; the site's own
   tap-toggle does not fire for that first tap. While our chrome is visible taps pass through, so a
   second tap reaches the site. This is a deliberate trade-off, documented in §5.
4. **`requestClose` force-closes after 700 ms** if the page does not answer `fullscreen-exit`. If a
   site exits fullscreen asynchronously slower than that, the player may close while the page thinks
   it is still fullscreen (it then restores on its own `fullscreenchange`). Unverified on a device.
5. **Speed changes can be overwritten by the site** (YouTube re-applies its own rate on quality
   switches). The session reports the real rate back twice a second, so the label self-corrects.
6. **`VideoSession` has no `elementKey`.** If a page swaps its `<video>` element, the session
   follows the new biggest video on the next report; the toolbar does not flicker because its
   visibility depends on flags, not identity.
7. **Not run on a phone at all this session.** Everything below the build gate is code-verified,
   type-checked and page-agent-tested in a browser, not observed in the app.

---

## 10. Build status

- **CI: green, twice.** `.github/workflows/build.yml` → `./gradlew assembleDebug`:
  run [47671250420](https://github.com/swiss9/4keeper/actions/runs/47671250420) on `c9b9cc9`
  (success, 2m40s) and run
  [47672735910](https://github.com/swiss9/4keeper/actions/runs/47672735910) on `2bac4d0`
  (success, 2m20s). Both produced the `app-debug` APK artifact.
- **Local Gradle is not usable on this phone** and was not used to claim a result:
  - `./gradlew` download of `gradle-8.14.3-all.zip` times out after the wrapper's 10 s
    `networkTimeout`, and the wrapper's default `GRADLE_USER_HOME` resolved to a non-existent
    Termux path (fix: `export GRADLE_USER_HOME=$PWD/.harness/gradle-home`, not committed);
  - the packaged `gradle` binary fails at startup: `Failed to load native library
    'libnative-platform.so' for Linux aarch64`.
  - The locally installed `android.jar` (API 36, via `android_sdk_install`) **is** usable with
    `javac`, which is how the new native classes were type-checked (§11).
- `android/local.properties` is gitignored and holds a machine-local `sdk.dir`; it is not committed.

---

## 11. Tests actually performed (commands + results)

1. **JS syntax:** `node --check` on `4k-session.js` and `4k-sniffer.js` → clean.
2. **Native type-check (no Gradle):**
   ```
   javac -cp $HOME/android-sdk/platforms/android-36/android.jar \
         -d .harness/tmp/javastub/out <androidx stub classes> \
         VideoSession.java PlayerUi.java InlineVideoToolbar.java FullscreenVideoPlayer.java
   ```
   → **compiles clean** (first run caught one real error: a field initializer in
   `InlineVideoToolbar` reading `host` before assignment; fixed). Stubs live in
   `.harness/tmp/javastub/` (gitignored) and cover only `ComponentActivity`,
   `OnBackPressedCallback`, `WindowCompat`, `WindowInsetsCompat`, `WindowInsetsControllerCompat`.
3. **Page agent browser test** (`.harness/tmp/session/index.html`, `python3 -m http.server 8793`,
   in-app browser): 26 checks, **26/26 pass** — payload + token, video pick, rect 353×240, page
   size, title, duration 120 s, play/pause/toggle command round-trip, `seek` 45 s, `seekBy` +10 s,
   `rate` 1.5, `volume` 0.4 (unmutes), `mute`, PiP through the host, fullscreen command does not
   throw, **no touch/pointer/mouse listeners installed**, `window.__4KSession` exposed.
   Console check after the fullscreen fix: **0 errors**.
4. **Sniffer smoke test** (`.harness/tmp/session/sniffer.html`): 7 checks, **7/7 pass** — host and
   shadow root attached, FAB visible, sheet opens with the Direct Media / yt-dlp tabs, **no touch
   listeners**, **no `#4k-pill` overlay**, no page errors.
5. **CI APK build:** see §10. This is the only full-project compiler run.

Not tested: anything requiring a device (gestures, lock, orientation, insets, Back, PiP,
notification, real YouTube/HTML5 playback). No instrumentation tests exist for these classes.

---

## 12. Risks the next session must know

1. **Touch handling is the sharp edge.** C claims `DOWN` in the centre band while its chrome is
   hidden; if a device shows problems, the first suspect is `onInterceptTouchEvent` returning
   `true` before the child ever gets `ACTION_DOWN`. The site's view gets no `ACTION_CANCEL` in that
   case because it never got a `DOWN` — that is intended for the tap-to-show-chrome gesture, but it
   also means the first tap is invisible to the page.
2. **`MediaPlaybackService` state is now driven by the session**, not by page bridge calls. If PiP or
   the notification misbehave, check `VideoSession` reporting first (`__4KSession` must exist and
   `FourKeeperHost.session` must be firing twice a second).
3. **The toolbar lives in `android.R.id.content` and is raised with `bringToFront()`** on tab
   switch and overlay changes. Anything that raises a WebView or the dashboard without calling
   `refreshToolbar()` will leave the toolbar behind that view.
4. **The sniffer is still the only path to the downloader.** Its sheet/FAB protocol
   (`pushSniffer` → `window.__4kSniffer.update`) was not touched; the 699-line file is now free of
   player UI.
5. **Do not re-add page-side gestures.** The one structural rule of this overhaul: page JS reports
   and obeys, native owns touch.

---

## 13. Exact next action for Part 3

1. **Device-test the built APK** (install `app-debug.apk` from the CI run). Walk this list and
   record pass/fail per item in this file:
   - plain HTML5 `<video>` on a test page: toolbar appears only while playing; its three buttons
     work; page taps/scroll are unaffected;
   - site fullscreen button → C opens with chrome, correct aspect, landscape, bars hidden;
   - brightness/volume drags, horizontal seek with chrome hidden, tap-to-show-chrome,
     lock/unlock, speed chips, Back exits, window/orientation/bars restored, re-enter C twice;
   - YouTube: tap speed menu, captions, timestamp drag — must behave exactly as without 4Keeper
     (this is the regression that started the overhaul);
   - background audio + notification toggle + PiP on home;
   - downloads still open the sheet, list formats, download.
2. **If the toolbar's fullscreen button is refused on device** (expected), decide between:
   (a) drop the button and rely on the site's own fullscreen control, or
   (b) implement `MODE_NATIVE` for direct `.mp4`/`.m3u8` sessions by hosting `PlayerView` bound to
   `MediaPlaybackService`'s player inside C instead of `VideoPlayerActivity`, pausing the page
   video while it plays. Option (b) is the only honest way to give portrait phones a fullscreen
   player on sites whose button is hard to hit; it must not create a second playback engine.
3. Then: per-site polish only if §13.1 shows a real problem. Do not tune the toolbar position
   blindly — it is already out of the bottom-right control zone.

---

## 14. Session checkpoint (Part 2)

- **Delivered:** layers A, B and C (`MODE_PAGE`) implemented and wired; old page overlay, page
  gestures and the four ad-hoc bridges deleted; sniffer trimmed to downloads + ad leftovers +
  stall watchdog; PiP/notification re-pointed at the shared session.
- **Verified:** CI `assembleDebug` green on both commits (runs 47671250420, 47672735910); new native classes compile against
  API 36; page agent 26/26; sniffer 7/7; no page-side touch listeners anywhere.
- **Unverified:** everything that needs a running phone (gestures, lock, orientation, insets, Back,
  PiP, notification, real sites).
- **Next session starts at §13.1** — install the CI APK and walk the device checklist before
  writing more code.
