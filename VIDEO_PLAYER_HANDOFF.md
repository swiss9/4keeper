# 4Keeper — Video Player Overhaul: Session Handoff

**Latest session (§19): Quetta-style fullscreen overlay — commits `39c4877`, `66cacd2` and the handoff commit, CI run `49786842335` SUCCESS; device pass not done.**

**Read this file completely before touching code.** It is the only continuity between three
separate AI sessions. Verify every claim here against the repository before relying on it.

| | |
|---|---|
| Part | **3 of 3 — QA, refinement and final build** (the table below this one describes Part 2; §15 describes this session) |
| Session date | 2026-12-06 |
| Branch | `main` (Part 2's branch was already merged) |
| Commits this session | `6fd37b5` (fullscreen chrome no longer covers the site's controls), `f1555b9` (landscape only for a landscape picture), `c0cf1d5` + `885a43b` (device pass 1 fixes), then this handoff commit |
| Source changes this session | 5 files modified, 0 added, 0 removed (see §15.3 and §16.2) |
| Build run this session | **GitHub Actions, run `47676571050` on `f1555b9`: SUCCESS**; run `47681736368` on `885a43b`: **SUCCESS**. Both produced the `app-debug` artifact |
| Tests performed here | 5: javac type-check, page-agent browser harness 31/31, sniffer harness 10/10 (2 new drag checks), layout-math check 50/50, two CI APK builds - see §15.4 and §16.3 |
| Real-device tests | **PERFORMED** by the user on the phone: 8 of 10 passed, 2 failed; both failures fixed in `885a43b` and awaiting re-test - see §16 |
| Uncommitted at end of session | none |
| Status | **Implementation complete; two device items pending re-test.** Not marked COMPLETE - see §16.5 |

### Part 2 session record (kept verbatim)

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

---

## 15. Part 3 — QA, refinement and final build

### 15.1 What this session did

Read this file, then read the code it describes line by line (`FullscreenVideoPlayer`,
`InlineVideoToolbar`, `VideoSession`, the plugin's fullscreen/toolbar/destroy wiring, the page
agent). Nothing here is taken from Part 2's claims: every statement below was checked against the
tree. Seven defects were found and fixed; four checks were run here, and the project was compiled
by CI twice. **No device test was possible in this environment** (§15.5) and the project is
therefore **not** marked COMPLETE.

### 15.2 Final architecture (unchanged, confirmed)

| Layer | Owns | Never does |
|---|---|---|
| A `4k-session.js` + `VideoSession` | the per-tab report (hasVideo/playing/visible/fullscreen/rect/pos/dur/rate/volume/vw/vh) and the command channel | touch listeners, `preventDefault`, wrapping media methods |
| B `InlineVideoToolbar` | its own 3-button pill, visibility, 2.2 s pause grace | touch anything outside the pill; reference C |
| C `FullscreenVideoPlayer` | hosting the site's fullscreen view, its two pills, gestures, lock, orientation, system bars, Back | own a player; reference B |

The page's own player stays the only playback engine. Both native layers read the session and send
commands through it; they do not talk to each other.

**Chrome placement (the rule that answers regression 2).** Anything we draw is placed from the
*letterboxed picture* and the window insets, never from a fixed screen offset:

```
picture  = centre-fit of (videoWidth x videoHeight) in the view
band     = max(56dp, 12 % of picture height)        // the strip a site bar draws in
pillY    = viewHeight - (viewHeight - pictureBottom) - band - insetBottom
topPillY = pictureTop + 10dp + insetTop
```

If a window is too short for both a site bar and the pill, the band gives way first so the pill
stays on screen (`.harness/tmp/geometry_check.py` asserts both halves of that promise).

**Tap policy (the answer to regression 1).** A tap is *never* taken from the page:

| Situation | What happens |
|---|---|
| clean tap on the picture, our chrome hidden | site's player gets the tap; our chrome appears |
| clean tap on the picture, our chrome visible | site's player gets the tap; our chrome hides |
| tap on our pills | our buttons only (they are the touch target) |
| drag past the slop | we take the stream: left half brightness, right half volume; horizontal seek only while our chrome is hidden |
| locked | every touch but the unlock button is swallowed (that is the point of lock) |

So a tap on a paused video resumes it through the site's own play affordance, and a tap on
YouTube's settings, captions or progress bar reaches YouTube every time.

### 15.3 Bugs fixed this session

1. **Duplicate control bars (regression 2).** The bottom bar was `MATCH_PARENT` wide, 56 dp tall,
   12 dp from the bottom edge - the exact strip a site's fullscreen bar draws in. It is now a
   compact floating pill in the band above it, sized from the picture
   (`FullscreenVideoPlayer.applyChromeGeometry`).
2. **Every tap was intercepted (regression 1).** `onInterceptTouchEvent` claimed any tap in the
   centre 76 % of the screen before the page saw it, so the site's own play, settings and captions
   buttons never received those taps. Taps are now dispatched untouched; only drags are stolen.
   The bookkeeping moved to `dispatchTouchEvent` so it runs exactly once per gesture.
3. **The top bar covered the site's top chrome.** A full-width opaque row became a compact centred
   pill (close, title capped at 40 % of the picture width, lock).
4. **Auto-hide could not start.** It was only armed by user interaction and refused to run unless
   the video was already playing, so a player opened on a paused video kept both bars forever.
   It now runs on presence and stands down while dragging, over the speed chips, or locked.
5. **`InlineVideoToolbar` never left a paused video.** `apply()` posted `hideAfterPause`
   (= [refresh]) and `refresh()` re-entered `apply()`, which posted it again: an infinite 2.2 s poll
   that never hid anything. The grace now runs off the last time playback was observed.
6. **Unknown video shape forced landscape.** `videoWidth > 0 && videoHeight >= videoWidth` sent
   everything else to `SENSOR_LANDSCAPE`, including "not reported yet". Landscape now needs
   `videoWidth > videoHeight`; anything else leaves the phone's rotation alone.
7. **Stale session command sink.** `VideoSession.setCommandSink` was never cleared in
   `handleOnDestroy`, leaving a reference to destroyed WebViews. Now cleared.
8. Also removed: the now-dead `tapZone()` helper.

Files touched: `FullscreenVideoPlayer.java`, `InlineVideoToolbar.java`,
`EmbeddedWebViewPlugin.java` (one line, item 7). No file added or removed.

### 15.4 QA actually performed (with results)

| # | Check | Command / harness | Result |
|---|---|---|---|
| 1 | Native type-check, API 36 | `javac -cp $HOME/android-sdk/platforms/android-36/android.jar .harness/tmp/javastub/out ... VideoSession PlayerUi InlineVideoToolbar FullscreenVideoPlayer` | **clean** (the androidx stubs needed `androidx.core.graphics.Insets` and `WindowInsetsCompat.toWindowInsetsCompat/getInsets` added first) |
| 2 | Page agent, in-app WebView | `.harness/tmp/session/index.html` on `localhost:8793` | **31/31** - the 26 Part 2 checks plus 5 new: site play/speed/CC taps still reach the page, no site tap had its default suppressed, a site range input still drives the page, the agent injects nothing into the player, a 40-event scroll storm produces at most 4 bridge calls |
| 3 | Sniffer smoke | `.harness/tmp/session/sniffer.html` | **7/7** |
| 4 | Chrome placement maths | `python3 .harness/tmp/geometry_check.py` | **50/50** - 5 windows x 5 picture shapes x 2 bottom insets: pill clears a 48 dp site bar, stays inside the picture, stays on screen |
| 5 | APK build | CI `Build Android APK` run `47676317332` on `6fd37b5`, then run `47676571050` on `f1555b9` | **SUCCESS / SUCCESS**, artifact `app-debug` 45.8 MB |
| 6 | JS syntax | `node --check 4k-session.js` | clean |

Checks 2 and 4 are page-level and maths-level. They prove the page agent does not interfere and
that the placement formula keeps its promise; they **cannot** prove what a real WebView, a real
site player or a real finger does. That is §15.5.

### 15.5 Device checklist - NOT performed, and why

This environment has **no Shizuku, no root and no adb** (`env_status`: "Privileged shell ready:
false; transport: none"). The CI APK cannot be installed, taps cannot be injected and another
package's logcat cannot be read, so no item below has been verified on hardware. Do not treat any
of them as passing.

Install `app-debug` from run 47676571050 and walk this list; each line names what to look at if it
fails.

1. **YouTube inline** - play, speed menu, timestamp drag, captions, settings gear, page scroll.
   Fail signal: a control needs two taps or ignores the first, so re-read item 2 of §15.3.
2. **Fullscreen entry and exit** - the site's own fullscreen button, our close button, hardware
   Back, re-enter twice. Fail signal: stuck landscape (item 6), blocked page (`pageCallback`).
3. **First tap on a paused fullscreen video** - must resume through the site's own player and show
   our pill. Fail signal: nothing happens, so the custom view is eating DOWN - check
   `dispatchTouchEvent`.
4. **Duplicate bars** - watch whether the site's bar and our pill are both visible and both
   tappable. Fail signal: overlap means the site bar is taller than `max(56dp, 12 %)`; raise the
   floor in `applyChromeGeometry`, do not add a second offset.
5. **Gestures in C** - brightness on the left half, volume on the right half, horizontal seek with
   the chrome hidden, HUD, lock, unlock, auto-hide after 3.2 s.
6. **Inline gestures must do nothing** - drag over an inline player: the page scrolls or the site
   gets its own gesture, 4Keeper changes nothing.
7. **Orientation** - a landscape video rotates, a portrait video does not, exiting restores.
8. **Tab switch while playing** - audio continues, the notification follows the tab, the toolbar
   moves or hides, returning restores.
9. **Background and return** - notification toggle, PiP on Home while a page video plays.
10. **Regression sweep** - ad blocking, downloads sheet, yt-dlp probe, browser back, settings.

### 15.6 Known limitations (unchanged or newly explicit)

- **`MODE_NATIVE` does not exist.** C only hosts the site's own fullscreen view. Direct `.mp4` and
  `.m3u8` playback still opens `VideoPlayerActivity`, which has its own gestures.
- **The toolbar's fullscreen button is unreliable.** `requestFullscreen` from
  `evaluateJavascript` has no user activation, so Blink refuses it and the button toasts "This page
  does not allow fullscreen." The reliable door into C is the site's own fullscreen button. Part 2
  §13.2 left the choice (drop the button vs build `MODE_NATIVE`) open; Part 3 kept the button and
  the honest toast.
- **We cannot measure the site's bar.** A bar taller than `max(56dp, 12 % of the picture)` will be
  overlapped by our pill. No API reports it, and guessing harder is worse than a documented floor.
- **The site's top chrome can still be overlapped** by our centred top pill (YouTube draws a back
  arrow at the far left and icons at the far right, so the centre is the least harmful spot).
- **Iframes and closed shadow roots** are invisible to the page agent, as before. A cross-origin
  iframe that goes fullscreen is still hosted by C, but the session has no rect for it.
- **PiP while C is open** is untested; it would mirror the fullscreen player into the PiP window.

### 15.7 Verdict and next action

- **Implementation: complete** for layers A, B and C in page mode, with the two Part 2 regressions
  fixed and verified as far as this environment allows.
- **Verification: incomplete.** §15.5 has ten items that only a device can answer.
- **Status: NOT COMPLETE.** The handoff stays open.
- **Exact next action:** install `app-debug` from run `47676571050`, run §15.5 in order, and record
  each result here (pass/fail plus what was seen). If item 4 or item 5 fails, the fix belongs in
  `applyChromeGeometry()` or `onInterceptTouchEvent()`, not in a new layer.

---

## 16. Device pass 1 — the user's results and what they changed (commit `885a43b`)

The APK from run `47676571050` was installed on the phone and the §15.5 list was run by the user.
This is the first real-device evidence in the whole overhaul.

### 16.1 Results as reported

| # | Test | Result |
|---|---|---|
| 1 | YouTube inline playback | **PASS** |
| 2 | Fullscreen entry and exit | **PASS** |
| 3 | First tap on a paused video | **PASS** |
| 4 | Duplicate control bars | **FAIL** — our pill sat on top of YouTube's fullscreen bar |
| 5 | Fullscreen gestures | **PASS** |
| 6 | Inline gestures | **PASS** |
| 7 | Orientation | **PASS** |
| 8 | Tab switching | **PASS** |
| 9 | Background and return | **FAIL** — PiP showed a shrunken copy of the whole app |
| 10 | Browser regression sweep | **PASS** |

Four extra complaints came with the screenshots: the unlock button did not respond after locking;
"This page does not allow fullscreen" appeared *while already fullscreen*; the floating pill should
default to where a thumb rests and be movable; and the PiP button does not put the video in the
window.

### 16.2 Fixed in `885a43b`

1. **Unlock was dead.** In the locked branch, `onInterceptTouchEvent` returned `false` for the DOWN
   (so the unlock button received it) and `true` for every later action — which cancels the child's
   stream and with it the click. Whatever the DOWN decides now stands for the whole gesture
   (`lockedGrab`). The button is also opaque with a hairline and elevation instead of a dark ghost.
2. **Duplicate bars.** The evidence settles the earlier debate: YouTube's fullscreen bar reaches up
   to roughly two thirds of the picture, so **no bottom offset can clear it**. Both pills are now
   stacked at the top of the picture (`max(content.top, insetTop) + 10dp`, then +52+8, then the
   speed chips), the only strip that is reliably free. Nothing of ours goes near the bottom edge.
3. **False "does not allow fullscreen" toast.** Video-element fullscreen (`webkitEnterFullscreen`)
   leaves `document.fullscreenElement` null, so the session never reported fullscreen. The agent now
   reports `webkitDisplayingFullscreen` as well, and the toolbar cancels the probe the moment the
   session reports fullscreen.
4. **Movable floats.** The inline pill defaults to the video's bottom-right and can be dragged
   anywhere; the spot is stored as a fraction of the page in the `4k-player` preferences and
   survives restarts and rotation. The download button does the same with pointer events and
   `localStorage['4k.fab']`, and a drag never opens the sheet (the `fabMoved` guard).
5. **PiP showed the app shell.** `setPipMode(true)` now hides the shell container, gives the tab
   WebView the whole window and hides the floating pill; leaving PiP restores the shell and the
   shell-reported bounds. The window now shows the page (with the video at the top), not a
   shrunken address bar.
6. Removing a drag also no longer leaves the pill pinned by the `dragMoved` guard.

Files: `FullscreenVideoPlayer.java`, `InlineVideoToolbar.java`, `EmbeddedWebViewPlugin.java`,
`assets/4k-session.js`, `assets/4k-sniffer.js`.

### 16.3 Verification of `885a43b`

| Check | Result |
|---|---|
| `javac` type-check, API 36 | clean |
| Page-agent harness | **31/31** |
| Sniffer harness, now including drag | **10/10** (new: a drag moves the button, the drag is remembered, a drag does not open the sheet) |
| Chrome placement maths, rewritten for the top stack | **50/50** — the always-on stack stays on screen and clear of the bottom third of the picture |
| `node --check` on both assets | clean |
| CI `Build Android APK` run `47681736368` on `885a43b` | **SUCCESS** |

### 16.4 What the device must answer next

1. **#4 again** — enter YouTube fullscreen and confirm the site's bar is untouched and our two pills
   sit at the top without covering CC / settings.
2. **#9 again** — leave the app mid-video: the PiP window must show the page, not the shell; come
   back and confirm the tabs and address bar return and the page keeps its bounds.
3. **Lock / unlock** — lock, then tap the round unlock button at the left edge.
4. **Dragged positions** — drag the inline pill and the download button, kill the app, relaunch;
   both must come back where they were left.
5. **Fullscreen toast** — with the fix, tapping our expand button on YouTube should still toast
   (YouTube refuses a scripted request), but tapping the *site's* button must never toast.

### 16.5 Status

Implementation for the device-pass failures is complete and builds green. Two of the ten original
device items (#4, #9) plus the four bug reports need one more pass on the phone; until they are
recorded here the project stays **NOT COMPLETE**.

Known limits after this pass:

- The PiP window shows the page, so the video keeps whatever position and size the page gives it;
  it is not a cropped, full-bleed video.
- Our top pills sit over the top-centre of the picture. On a site that draws its own title or chips
  there, they will be visually covered (never made untappable — taps still reach the page).
- The speed chips, when opened, extend below the two pills and can touch a site bar on a very short
  picture.

---

## 17. Device pass 2: onboarding buttons dead, onboarding restyled

### 17.1 Root cause

`InlineVideoToolbar` is a full-screen `FrameLayout` added to `android.R.id.content` at plugin load and
brought to front by `refreshToolbar()`. Commit `885a43b` added drag support with an `onTouchEvent`
that returned `true` for every action, including the `ACTION_DOWN` that lands outside the pill. A
`ViewGroup` whose `onTouchEvent` consumes `DOWN` becomes the touch target for the whole gesture, so
every tap on the app — starting with the first-launch onboarding buttons — was swallowed before the
WebView saw it. The JS-side onboarding fixes in `e61e758` could never help.

### 17.2 Fix

- `onInterceptTouchEvent`: `dragging` is only true when the pill is actually visible and the `DOWN`
  is inside it.
- `onTouchEvent`: returns `false` when `dragging` is false, so a tap outside the pill falls through
  to the page underneath. The pill's own buttons and its drag behaviour are unchanged.

### 17.3 Onboarding UI

Same IDs and same JS contract (`data-on`, `.onboarding-row-state`, `onboardingContinue`,
`onboardingSkip`). Markup gained an eyebrow, a hero wrapper for the logo and a `.onboarding-hint`
under Continue that CSS shows only while the button is disabled. `styles.css` onboarding block was
replaced: radial top glow, centred logo + rows group, 20px card, white "Allow" pill that flips to a
green tick "On", white Continue, disabled Continue with a grey hint that explains the lock.
Checked in the browser preview at phone width in both states.

### 17.4 Verification

| Check | Result |
|---|---|
| `node --check www/app.js` | clean |
| CSS brace balance | 0 |
| Browser preview, phone width (Allow + On states) | layout correct |
| Java compile | **not run** — no JDK/D8 in the phone userspace; relies on CI `Build Android APK` |

### 17.5 Still to confirm on the phone

1. First launch: tap Storage "Allow" → Android opens the all-files access page; back → row flips to
   "On"; Continue unlocks once both rows are green.
2. Dashboard and browser taps respond again (this was the same touch-swallow bug).
3. With a video playing, the inline pill still drags and its three buttons still work.

---

## 18. Fullscreen player UI redesign (Quetta-inspired, adaptive) — commit `3257a5c`

### 18.1 Request, and what was read first

Replace the two floating pills with a cohesive fullscreen player like the Quetta reference,
**without** breaking site controls, without a second engine and without global touch
interception. Read before editing: `FullscreenVideoPlayer.java` (both pills at the top: close |
title | lock, then play | time | seekbar | speed), `PlayerUi.java`, `InlineVideoToolbar.java`,
`VideoSession.java`, `4k-session.js`, §15–§17 and the device-pass-1 evidence in §16.

### 18.2 Who owns the overlapping controls (the investigation asked for)

- `TabChromeClient.onShowCustomView` (`EmbeddedWebViewPlugin.java:2295`) hands the site's own
  fullscreen view to `FullscreenVideoPlayer.show`. `hostPage` adds it `MATCH_PARENT` into
  `videoSlot`; our chrome is a **sibling above it** in the same decor view. Every control the
  site draws in fullscreen (YouTube's bottom bar, centre play, top title strip) is painted
  inside that page view and positioned by the site's CSS. **No margin or offset of ours can
  move it** — only our own views can be moved out of its way. Changing margins alone was never
  going to fix it.
- What made "entering landscape through the site's own button" look worse: the site enters
  fullscreen while the window is still portrait; `hostPage` then asks for `SENSOR_LANDSCAPE`
  (portrait videos keep the phone's rotation, `f1555b9`). The page re-reports its visible video
  rect in the rotated viewport, but the old `updateContentBox()` ignored that report and assumed
  a **centred letterbox of the intrinsic video size**. Where the site crops or sizes the video
  itself, that assumption puts our chrome somewhere other than the picture the site is drawing.
- Conclusion used for the layout: the site's controls stay put, so our chrome goes only where
  the site is not drawing — the letterbox below the picture when that space fits it, otherwise
  the top strip (the only band §16.2 found reliably clear of YouTube's bar, which reaches up to
  roughly two thirds of the picture from the bottom).

### 18.3 What changed (2 files, +384 / −129)

`FullscreenVideoPlayer.java` (1121 lines) — all chrome rebuilt; gestures, lifecycle, session
wiring and every system-level restore are the previous code, carried over.

| Area | Before | After |
|---|---|---|
| Top | pill: X, title, lock | 52 dp full-width band `#B318181B`: back chevron (left, 44 dp), centred 16 sp medium title (ellipsized between 54 dp insets), overflow "more" (right, 44 dp) |
| Lock | inside the top pill | own 44 dp round button, right edge, vertical centre (`#6618181B` + hairline ring, ripple). Unlock stays on the left edge while locked (§16.2 #1 kept) |
| Centre | play + time + seekbar + speed in a second pill | 44 dp rewind 10 s, 72 dp play/pause (`#8C000000` disc), 44 dp forward 10 s (`#59000000` discs); centred on the picture rect, clamped between the bands and inside the screen |
| Rail | (was the same pill) | full-width 80 dp band `#B318181B`: 36 dp SeekBar full width (`splitTrack=false`, 16 dp side padding, white progress + thumb), 44 dp row: mono 12 sp time `0:13 / 6:06` left; 13 sp bold speed (opens chips), 44 dp mute right |
| Speed chips | centred under the pills | same 6 chips (46 dp, 13 sp, `FLOATING` pill), anchored against the rail: above it when the rail is at the bottom, under it when stacked |
| More | did not exist | 180 dp card (`#E618181B`, 14 dp radius, hairline, 3 × 44 dp rows): Playback speed, Mute/Unmute (label follows the session), Exit fullscreen |
| HUD | centre card | unchanged |

Adaptive placement (`applyChromeGeometry`, the only rule that decides where the rail goes):

```
bottomFree = height - content.bottom - insetBottom
atBottom   = bottomFree >= railHeight(80 dp) + 8 dp
railTop    = atBottom ? height - insetBottom - railHeight : insetTop + headerHeight
```

- Rail at the screen's bottom inside the letterbox when it fits → **nothing of ours covers the
  picture at all** (the Quetta-style bottom layout; happens for portrait / 4:3 / square pictures
  in landscape and other letterboxed cases).
- Otherwise it stacks directly under the header band as one continuous 132 dp top band.
- `content` (the picture box) now comes from the page-reported video rect
  (`l/t/w/h` × `pageWidth/Height` from `4k-session.js`) when it covers at least half the view in
  both axes; a stale pre-fullscreen rect is ignored and the old intrinsic letterbox is used.
- Transport, lock, menu and chips are clamped so none of them can land on the bands or off
  screen on short/wide windows.
- Bands are `clickable` no-ops (consume taps in their own area; previous pills let taps through
  to the site underneath) and `INVISIBLE` while hidden, so hidden chrome takes no touch. The
  hidden-area tap still toggles our chrome and the rest of the picture still goes to the page.

`PlayerUi.java` (242 lines) — `BAND` colour (surface at 70 %), `iconButton(…, float sizeDp,
int fill, listener)` overload with a circular translucent fill, new glyphs `back`, `more`,
`rewind`, `forward`, `volume`, `mute`. Existing icons unchanged.

**Preserved, unchanged:** touch model (`onInterceptTouchEvent` takes only drags, taps reach the
page), brightness / volume / horizontal-seek gestures, lock grab (`lockedGrab`), 3.2 s auto-hide
+ 500 ms ticker, landscape only for a landscape video, `onShowCustomView` /
`onHideCustomView` contract, Back dispatcher + 700 ms fallback, brightness / orientation /
system-bars restore, `VideoSession` wiring (no new session commands — `seekBy` and `mute`
already existed in `4k-session.js`), `InlineVideoToolbar` untouched, no `MODE_NATIVE`, no new
touch interception.

Not added on purpose: PiP in the fullscreen chrome — PiP keeps the decor view, so the player
would need to hide itself in `setPipMode` (`EmbeddedWebViewPlugin.java:587`) first; out of
scope for a visual redesign.

### 18.4 Verification actually performed

| Check | Result |
|---|---|
| `javac` type-check against API 36 `android.jar` + minimal androidx stubs (PlayerUi, VideoSession, InlineVideoToolbar, FullscreenVideoPlayer) | **clean**, 19 classes, 0 errors. (`MediaPlaybackService` excluded — its androidx.media jars are not present here; it was not touched.) |
| Placement maths `.harness/tmp/geometry_check.py` (mirror of `applyChromeGeometry`) | **1721/1721** — 8 window sizes × 5 picture shapes × 3 inset sets: bands fit, bottom rail clears the picture, transport stays picture-centred and inside its free band, lock clear of transport and rail, chips and menu fit |
| `node --check` on `4k-session.js` and `4k-sniffer.js` | clean (both unchanged) |
| HTML mock of both placements, `.harness/tmp/player-mock.html` (screenshot `.harness/screenshots/20261216_172945.jpg`) | proportions and readability checked at 800×360 dp; not the real app |
| CI `Build Android APK` run `49781877994` on `3257a5c` | **SUCCESS**, artifact `app-debug` 43.8 MB |
| Real device (install, touch, YouTube fullscreen, rotation) | **NOT performed** — no Shizuku / root / adb here; the CI APK was not installed |

The maths check and the compile prove bounds and syntax only. They cannot prove what a real
WebView, a real site player or a finger does.

### 18.5 Known limits

- On the common case (a 16:9 or wider picture filling a landscape phone's height) the rail
  **stacks at the top**, not the bottom: the letterbox has no free space and YouTube's own bar
  owns the bottom band (§16.2). The Quetta-style bottom rail appears only when the picture
  leaves ≥ 88 dp under it.
- The centre transport and the 132 dp top band can still visually share space with the site's
  own controls while both are visible (YouTube draws a centre play button and a top title
  strip). They cannot be moved; ours hide after 3.2 s, and the hidden ones are `INVISIBLE`.
- Taps on our visible bands are now consumed instead of falling through to the site.
- Not verified on any real screen size: dp breakpoints (e.g. 720 dp-tall landscape) are only
  covered by the maths check.

### 18.6 Device checklist — NOT performed

1. YouTube fullscreen via the site's own button, phone rotates: site's bar untouched, our
   header + rail at the top, transport centred on the picture, lock at right middle.
2. Exit with our back chevron, hardware Back, and the site's own exit; re-enter twice.
3. Play/pause, ±10 s, seekbar drag + thumb, time text, speed chips (0.5–2×), mute (icon and
   the menu label follow the session).
4. More menu opens under its button, closes on an outside tap; speed chips close on outside
   tap; auto-hide stays off while either is open.
5. Lock: chrome hides, unlock appears at the left edge and responds; unlock restores chrome.
6. Portrait or 4:3 video in fullscreen: rail sits at the bottom inside the letterbox (the
   Quetta-style layout).
7. Brightness / volume drags, hidden-chrome horizontal seek drag, split-screen resize: chrome
   re-places itself without overlap.

---

## 19. Quetta-style overlay redesign (§18 rejected)

### 19.1 Why §18 was rejected

The user rejected commit `3257a5c` with screenshots. On the common case — a 16:9 landscape
picture that fills the phone's height (YouTube fullscreen) — there is no letterbox under the
picture, so `applyChromeGeometry` took its `atBottom == false` branch and stacked the rail
directly under the 52 dp header. Result: two opaque `#B318181B` bands about 132 dp tall over the
top third of the screen, the transport pushed inside that stack and the picture squeezed below it.
The adaptive "dodge the site's controls" rule is repealed.

### 19.2 Target layout (Quetta)

| Part | Placement |
|---|---|
| Header | Back chevron, centred title, more button: a floating row at the very top, over the picture. No opaque band. A top-to-bottom gradient scrim (transparent → 50 % black, 100 dp) sits behind the row for legibility |
| Rail | **Always at the bottom edge, over the picture.** Full-width 36 dp SeekBar, then time `0:08 / 6:06` left, speed and mute right. A bottom gradient scrim (transparent → 50 % black, 120 dp) rises from the bottom edge. No `atBottom` branch, one placement only |
| Transport | Rewind / play / forward centred on the picture rect, plain white icons, no background discs |
| Lock | Unchanged: 44 dp circle at the right edge, vertical centre |
| More menu, speed chips | Re-anchored to the rail: both open upward above it |

### 19.3 Accepted trade-off (explicit, and deliberate)

While our chrome is visible it may cover the site's own controls (for example YouTube's bottom
bar). That is what Quetta does too. The 3.2 s auto-hide resolves it, and hidden chrome stays
`INVISIBLE`, so it takes no touch. **Do not detect or dodge the site's controls** — the §18
letterbox-dodging rule is repealed.

### 19.4 Scope

Changed: `FullscreenVideoPlayer.java` (single bottom placement, gradient scrims, transparent
header and rail, upward menu and chips), `PlayerUi.java` (gradient scrim helper).

Unchanged on purpose: the gesture pipeline (`onInterceptTouchEvent` drag-only), brightness /
volume / seek gestures, lock grab, the 3.2 s auto-hide and 500 ms ticker, session wiring,
`InlineVideoToolbar`, back / orientation / system-bars restore, the single playback engine and the
no-new-touch-interception rule. The PiP button stays out of scope.

### 19.5 PLANNED — 2026-12-06

| # | Step | Done when |
|---|---|---|
| 1 | Read §15–§18 and the current `FullscreenVideoPlayer` / `PlayerUi` / `geometry_check.py` | layout maths and the rejected branch understood |
| 2 | Append this §19 with a PLANNED entry | commit pushed |
| 3 | `PlayerUi`: add a `scrim()` gradient helper | compiles, no colour literals duplicated in the player |
| 4 | `FullscreenVideoPlayer`: header row transparent + 100 dp top scrim; rail transparent + 120 dp bottom scrim; transport plain white, no discs; rail, menu and chips placed from the bottom edge only; delete the `atBottom` branch | `applyChromeGeometry` has one placement |
| 5 | Rewrite `.harness/tmp/geometry_check.py` for the single bottom placement: rail always at `H - insetBottom - RAIL_H`, header row and both scrims on screen, transport centred on the picture and clear of rail and header, lock clear, chips and menu opening upward above the rail | script exits 0 with all checks passing |
| 6 | `javac` type-check against the API 36 `android.jar` with the existing androidx stubs | 0 errors |
| 7 | Commit, push to `main`, watch the `Build Android APK` run | CI SUCCESS on the final commit |
| 8 | Append a DONE entry with real hashes, check counts, CI run URL and `app-debug` artifact link | §19 complete, `git status` clean |

**Risks.** Our rail now always covers the bottom of the picture while visible, including
YouTube's own bar; that is accepted above. The gradient scrims must stay non-clickable so a tap on
the picture still reaches the page. No real-device pass is possible from this environment; the
device list goes in the DONE entry.

### 19.6 DONE — 2026-12-06

| | |
|---|---|
| Plan commit | `39c4877` — handoff §19 PLANNED entry |
| Implementation commit | `66cacd2` — Fullscreen player: Quetta-style overlay with gradient scrims |
| Handoff commit | the commit that adds this DONE entry |
| CI run | **run `49786842335` on `66cacd2`: SUCCESS** — https://github.com/swiss9/4keeper/actions/runs/49786842335 |
| Artifact | `app-debug` (id `16994177270`, 45 939 788 bytes) — https://github.com/swiss9/4keeper/actions/runs/49786842335/artifacts |
| `javac` type-check | API 36 `android.jar` + existing androidx stubs (`VideoSession`, `PlayerUi`, `InlineVideoToolbar`, `FullscreenVideoPlayer`): **clean, 19 classes, 0 errors** |
| Layout-maths check | `.harness/tmp/geometry_check.py` rewritten for the single bottom placement: **2382/2382 checks passed** (8 screens × 5 picture shapes × 3 inset pairs) |
| Device pass | **NOT performed** — checklist below |

What changed (2 files, +67 / −34):

- `PlayerUi.java`: new `scrim()` gradient (transparent → 50 % black). The opaque `BAND` colour
  is deleted; no full-width opaque band remains in the player.
- `FullscreenVideoPlayer.java`:
  - Header is a floating row at the safe top over the picture with a 100 dp gradient scrim
    behind it (background and elevation removed).
  - Rail is **always** at the bottom edge over the picture (`height - insetBottom - RAIL_H`)
    with a 120 dp gradient scrim rising from the bottom; the `atBottom` branch and the
    header-stacked placement are gone.
  - Transport stays centred on the picture rect; rewind / play / forward are plain white icons
    with no background discs.
  - More menu and speed chips are bottom-anchored and open upward above the rail (`railTop - 8`
    and `railTop - 10`).
  - Both scrims are part of the chrome array, so they fade and auto-hide with the controls, and
    they are not clickable, so a tap on the picture still reaches the page.
- Unchanged: gesture pipeline (`onInterceptTouchEvent` drag-only), brightness / volume / seek
  gestures, lock (44 dp circle, right edge, vertical centre, unlock on the left), 3.2 s auto-hide
  and 500 ms ticker, session wiring, `InlineVideoToolbar`, back / orientation / system-bars
  restore, single playback engine, no new touch interception. PiP stays out of scope.

Accepted trade-off, restated: while our chrome is visible it can cover the site's own controls
(e.g. YouTube's bottom bar); the 3.2 s auto-hide resolves it and hidden chrome is `INVISIBLE`, so
it takes no touch. No site-control detection or dodging exists any more.

#### Device checklist — NOT performed

1. YouTube fullscreen via the site's own button, phone rotates: header row at the very top over
   the picture (no opaque band), rail at the bottom over the picture, transport centred on the
   picture, lock at the right middle.
2. Exit with our back chevron, hardware Back, and the site's own exit; re-enter twice.
3. Play/pause, ±10 s, seekbar drag + thumb, time text, speed chips (0.5–2×), mute (icon and the
   menu label follow the session).
4. More menu opens upward above the rail, closes on an outside tap; speed chips open upward
   above the rail and close on an outside tap; auto-hide stays off while either is open.
5. Lock: chrome hides, unlock appears at the left edge and responds; unlock restores chrome.
6. Portrait or 4:3 video in fullscreen: rail still at the bottom edge over the picture.
7. Brightness / volume drags, hidden-chrome horizontal seek drag, split-screen resize: chrome
   re-places itself without overlap.

**Open risk:** no real device has run this layout yet; the maths check covers bounds only, not
how the gradient scrims read on an OLED screen or how the WebView draws them over real video.
