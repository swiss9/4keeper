/* Media sniffer UI, injected into every page by EmbeddedWebViewPlugin.
 * Kept in assets/ instead of a Java string so the shadow-DOM markup stays
 * readable; __4K_TOKEN__ is replaced with the session token at injection time. */
(function () {
  try {
    if (window.__4kSniffer) return;
    var tk = '__4K_TOKEN__';
    var d = document;
    var host = d.createElement('div');
    host.id = '4k-sniffer';
    host.style.cssText = 'position:fixed;right:0;bottom:0;width:0;height:0;z-index:2147483647';
    if (!host.attachShadow) return;
    var root = host.attachShadow({ mode: 'open' });

    var fab = d.createElement('button');
    fab.type = 'button';
    fab.setAttribute('aria-label', 'Media on this page');
    /* 140px clears the site's own floating controls (chat bubbles, cookie bars). */
    fab.style.cssText = 'position:fixed;right:16px;bottom:140px;width:52px;height:52px;border:0;'
      + 'border-radius:50%;background:#fafafa;color:#09090b;display:none;align-items:center;'
      + 'justify-content:center;box-shadow:0 8px 24px rgba(0,0,0,.45);cursor:pointer;padding:0;'
      + 'font:700 22px/1 system-ui,-apple-system,sans-serif';
    fab.textContent = '\u2193';
    var badge = d.createElement('span');
    badge.style.cssText = 'position:absolute;top:-3px;right:-3px;min-width:18px;height:18px;'
      + 'border-radius:9px;background:#09090b;color:#fafafa;font:700 10px/18px system-ui,sans-serif;'
      + 'text-align:center;padding:0 4px;box-sizing:border-box';
    fab.appendChild(badge);

    var scrim = d.createElement('div');
    scrim.style.cssText = 'position:fixed;inset:0;background:rgba(0,0,0,.45);opacity:0;'
      + 'pointer-events:none;transition:opacity .24s ease;z-index:2147483646';

    /* iOS menu: floating card, heavy blur, grabber, no hard borders. */
    var sheet = d.createElement('div');
    sheet.setAttribute('role', 'dialog');
    sheet.setAttribute('aria-label', 'Media on this page');
    sheet.style.cssText = 'position:fixed;left:10px;right:10px;bottom:10px;max-height:66vh;'
      + 'overflow:auto;-webkit-overflow-scrolling:touch;box-sizing:border-box;'
      + 'background:rgba(28,28,30,.78);-webkit-backdrop-filter:blur(30px) saturate(180%);'
      + 'backdrop-filter:blur(30px) saturate(180%);border:1px solid rgba(255,255,255,.12);'
      + 'border-radius:24px;padding:8px 12px 14px;color:#fafafa;'
      + 'transform:translateY(140%);transition:transform .34s cubic-bezier(.32,.72,0,1);'
      + 'z-index:2147483647;font-family:system-ui,-apple-system,sans-serif;'
      + 'box-shadow:0 24px 70px rgba(0,0,0,.6)';

    var grabber = d.createElement('div');
    grabber.style.cssText = 'width:36px;height:5px;border-radius:3px;margin:2px auto 8px;'
      + 'background:rgba(255,255,255,.28)';
    var head = d.createElement('div');
    head.style.cssText = 'display:flex;align-items:center;justify-content:space-between;padding:0 2px 8px';
    var title = d.createElement('div');
    title.textContent = 'Media';
    title.style.cssText = 'font-size:17px;font-weight:700;letter-spacing:-.01em';
    var close = d.createElement('button');
    close.type = 'button';
    close.textContent = 'Done';
    close.style.cssText = 'border:0;background:transparent;color:rgba(255,255,255,.72);'
      + 'font:600 15px system-ui,sans-serif;padding:6px 8px;cursor:pointer';
    head.appendChild(title);
    head.appendChild(close);

    var list = d.createElement('div');

    /* One sheet, two tabs: streams found on the page and the yt-dlp extractor.
     * A single sheet keeps the header, grabber and blur identical everywhere. */
    var tabsBar = d.createElement('div');
    tabsBar.setAttribute('role', 'tablist');
    tabsBar.style.cssText = 'display:grid;grid-template-columns:1fr 1fr;gap:4px;'
      + 'background:rgba(120,120,128,.24);border-radius:12px;padding:3px;margin:0 0 4px';
    var tabButtons = {};
    var mode = 'direct';
    var userPickedTab = false;
    /* yt-dlp tab state: the format list comes from a native probe, so it is
     * cached per page and the poll is stopped when the sheet closes. */
    var ytProbe = { href: '', done: false, json: '' };
    var ytTimer = null;
    var ytFormat = '';

    function tabButton(key, label) {
      var button = d.createElement('button');
      button.type = 'button';
      button.textContent = label;
      button.setAttribute('role', 'tab');
      button.onclick = function () {
        mode = key;
        userPickedTab = true;
        render();
      };
      tabButtons[key] = button;
      tabsBar.appendChild(button);
    }
    tabButton('direct', 'Direct Media');
    tabButton('ytdlp', 'yt-dlp');

    sheet.appendChild(grabber);
    sheet.appendChild(head);
    sheet.appendChild(tabsBar);
    sheet.appendChild(list);
    root.appendChild(fab);
    root.appendChild(scrim);
    root.appendChild(sheet);
    (d.body || d.documentElement).appendChild(host);

    /* Overlay player: a transparent layer over the site's <video> that owns our
     * Play/Pause and PiP buttons plus the brightness/volume gestures. It lives in
     * the shadow tree, so site CSS can neither style nor hide it. */
    var overlay = d.createElement('div');
    overlay.id = '4k-overlay';
    overlay.style.cssText = 'position:fixed;display:none;z-index:2147483645;pointer-events:none;'
      + 'font:600 15px system-ui,-apple-system,sans-serif';

    /* Quetta-style bar: one horizontal pill under the player's right edge, in
     * the app's own palette (#09090b surfaces, #fafafa glyphs, 22px corners).
     * The site's control bar, centre play button and progress line stay clear. */
    var pill = d.createElement('div');
    pill.id = '4k-pill';
    pill.style.cssText = 'position:absolute;right:10px;display:flex;gap:2px;padding:4px;'
      + 'border-radius:24px;background:rgba(18,18,20,.82);'
      + '-webkit-backdrop-filter:blur(18px) saturate(160%);'
      + 'backdrop-filter:blur(18px) saturate(160%);border:1px solid rgba(255,255,255,.1);'
      + 'box-shadow:0 10px 28px rgba(0,0,0,.5);pointer-events:auto';

    function glyph(paths, filled) {
      var svg = d.createElementNS('http://www.w3.org/2000/svg', 'svg');
      svg.setAttribute('viewBox', '0 0 24 24');
      svg.setAttribute('width', '20');
      svg.setAttribute('height', '20');
      svg.setAttribute('aria-hidden', 'true');
      svg.style.cssText = 'display:block';
      for (var i = 0; i < paths.length; i++) {
        var path = d.createElementNS('http://www.w3.org/2000/svg', 'path');
        path.setAttribute('d', paths[i]);
        if (filled) {
          path.setAttribute('fill', 'currentColor');
        } else {
          path.setAttribute('fill', 'none');
          path.setAttribute('stroke', 'currentColor');
          path.setAttribute('stroke-width', '2');
          path.setAttribute('stroke-linecap', 'round');
          path.setAttribute('stroke-linejoin', 'round');
        }
        svg.appendChild(path);
      }
      return svg;
    }

    function pillButton(label, paths, filled, primary) {
      var button = d.createElement('button');
      button.type = 'button';
      button.setAttribute('aria-label', label);
      button.style.cssText = 'width:40px;height:40px;border:0;border-radius:20px;cursor:pointer;'
        + 'padding:0;display:flex;align-items:center;justify-content:center;'
        + (primary
          ? 'background:#fafafa;color:#09090b;'
          : 'background:transparent;color:#f4f4f5;');
      button.appendChild(glyph(paths, filled));
      return button;
    }

    var playToggle = pillButton('Play or pause', ['M8 5v14l11-7.5z'], true, true);
    var pipBtn = pillButton('Picture in picture',
      ['M4 5h16v14H4z', 'M11 11h6v5h-6z'], false, false);
    /* Playback controls only: the floating button is the one way into the
     * download sheet, so the pill never shows a second download icon. */
    pill.appendChild(playToggle);
    pill.appendChild(pipBtn);

    var hud = d.createElement('div');
    hud.style.cssText = 'position:absolute;left:50%;top:50%;transform:translate(-50%,-50%);'
      + 'min-width:136px;padding:10px 14px;border-radius:16px;background:rgba(21,21,25,.88);'
      + 'border:1px solid rgba(255,255,255,.1);color:#f4f4f5;'
      + 'font:600 13px system-ui,-apple-system,sans-serif;text-align:center;opacity:0;'
      + 'transition:opacity .18s ease;pointer-events:none';
    var hudLabel = d.createElement('div');
    var hudBar = d.createElement('div');
    hudBar.style.cssText = 'height:4px;border-radius:2px;background:rgba(255,255,255,.24);'
      + 'margin-top:8px;overflow:hidden';
    var hudFill = d.createElement('div');
    hudFill.style.cssText = 'height:100%;width:0;background:#fafafa';
    hudBar.appendChild(hudFill);
    hud.appendChild(hudLabel);
    hud.appendChild(hudBar);

    overlay.appendChild(hud);
    overlay.appendChild(pill);

    /* The brightness drag dims the player, not the phone: a window-level
     * brightness change darkened the whole app, and the system volume change
     * took every other app's sound with it. */
    var dim = d.createElement('div');
    dim.style.cssText = 'position:absolute;inset:0;background:#000;opacity:0;'
      + 'pointer-events:none;transition:opacity .1s linear';
    overlay.insertBefore(dim, overlay.firstChild);
    /* Player brightness, 1 = untouched. Only this tab can change it. */
    var dimLevel = 1;

    var lastReported = null;
    /* The page's own player is the source of truth: PiP entry, the background
     * notification and the media session all follow this one flag. */
    function reportState(video) {
      var playing = !!video && !video.paused;
      if (playing === lastReported) return;
      lastReported = playing;
      try {
        window.FourKeeperHost.videoState(playing, pageTitle(), tk);
      } catch (e) {
      }
    }

    /* The notification's progress bar and clock come from the page: the WebView
     * owns the playback, so nothing native knows where the video is. */
    function reportProgress() {
      var video = biggestVideo();
      /* A live stream has an infinite duration, which would reach the
       * notification as a nonsense clock. */
      if (!video || video.paused || !video.duration || !isFinite(video.duration)) return;
      try {
        window.FourKeeperHost.mediaProgress(
          video.currentTime * 1000, video.duration * 1000, true, pageTitle(), tk);
      } catch (e) {
      }
    }

    /* PiP keeps the video's shape; the size is only known once metadata loads. */
    var lastSize = '';
    function reportSize(video) {
      if (!video || !video.videoWidth || !video.videoHeight) return;
      var size = video.videoWidth + 'x' + video.videoHeight;
      if (size === lastSize) return;
      lastSize = size;
      try {
        window.FourKeeperHost.videoSize(video.videoWidth, video.videoHeight, tk);
      } catch (e) {
      }
    }

    function paint() {
      var video = biggestVideo();
      var playing = !!video && !video.paused;
      clear(playToggle);
      playToggle.appendChild(playing
        ? glyph(['M7 5h3.5v14H7z', 'M13.5 5H17v14h-3.5z'], true)
        : glyph(['M8 5v14l11-7.5z'], true));
      playToggle.setAttribute('aria-label', playing ? 'Pause' : 'Play');
      reportState(video);
    }

    playToggle.onclick = function (event) {
      event.stopPropagation();
      event.preventDefault();
      var video = biggestVideo();
      if (!video) return;
      if (video.paused) video.play();
      else video.pause();
      setTimeout(paint, 120);
    };
    pipBtn.onclick = function (event) {
      event.stopPropagation();
      event.preventDefault();
      try {
        window.FourKeeperHost.requestPiP(tk);
      } catch (e) {
      }
    };

    /* Play/pause can also come from the site's own controls, the lock screen or
     * the notification, so the state is read from the element, not from a tap. */
    d.addEventListener('play', function (event) {
      if (event.target && event.target.tagName === 'VIDEO') paint();
    }, true);
    d.addEventListener('pause', function (event) {
      if (event.target && event.target.tagName === 'VIDEO') paint();
    }, true);
    d.addEventListener('ended', function (event) {
      if (event.target && event.target.tagName === 'VIDEO') paint();
    }, true);

    /* The overlay follows only a player the user is actually watching: a feed
     * preview, a hover thumbnail or a video scrolled out of view never gets it. */
    var activeVideo = null;

    function visibleBox(video) {
      var r = video.getBoundingClientRect();
      if (r.width < 160 || r.height < 90) return null;
      if (r.width < window.innerWidth * 0.5) return null;
      /* At least 60% of the video inside the viewport: a card half behind the
       * bottom bar is not something the user is watching. */
      var shown = Math.min(r.bottom, window.innerHeight) - Math.max(r.top, 0);
      if (shown < Math.min(r.height, window.innerHeight) * 0.6) return null;
      return r;
    }

    /* Brightness and volume belong to a player that owns the screen. An inline
     * player shares it with the page, so the same vertical drag there is a page
     * scroll: that is what kept changing the volume while browsing for a video. */
    function fullscreen(video) {
      if (!video) return false;
      var r = video.getBoundingClientRect();
      return r.width >= window.innerWidth * 0.95 && r.height >= window.innerHeight * 0.85
        && r.top <= 8;
    }

    function biggestVideo() {
      var best = null;
      var area = 0;
      var videos = d.querySelectorAll('video');
      for (var i = 0; i < videos.length; i++) {
        var r = visibleBox(videos[i]);
        if (!r) continue;
        if (r.width * r.height <= area) continue;
        area = r.width * r.height;
        best = videos[i];
      }
      return best;
    }

    /* Controls exist for a video that plays, or played and was paused here.
     * A muted looping preview is site chrome, not the video the user opened. */
    function watching(video) {
      if (!video || video.ended) return false;
      if (d.visibilityState === 'hidden') return false;
      if (video.muted && video.loop) return false;
      if (!video.paused) {
        activeVideo = video;
        return true;
      }
      return video === activeVideo;
    }

    /* Quetta placement: the pill hangs under the player's right edge, over the
     * page below it. A player that reaches the screen bottom (fullscreen,
     * landscape) keeps the pill inside its lower-right corner instead. */
    function placePlay() {
      var video = biggestVideo();
      if (!watching(video)) {
        overlay.style.display = 'none';
        bindGestures(false);
        syncFab();
        return;
      }
      var r = video.getBoundingClientRect();
      var h = r.height;
      var top = r.bottom + 56 <= window.innerHeight ? h + 8 : h - 56;
      overlay.style.display = 'block';
      overlay.style.left = Math.round(r.left) + 'px';
      overlay.style.top = Math.round(r.top) + 'px';
      overlay.style.width = Math.round(r.width) + 'px';
      overlay.style.height = Math.round(r.height) + 'px';
      pill.style.top = Math.max(8, Math.round(top)) + 'px';
      bindGestures(true);
      syncFab();
      paint();
    }

    /* The sheet is reachable from one place only, so the floating button follows
     * what the sheet itself would show: a stream, a <video>, or an extractable
     * page. Pages with none of those keep the screen free. */
    function hasMedia() {
      return items.length > 0 || !!d.querySelector('video') || isYtdlp(location.href);
    }

    function syncFab() {
      fab.style.display = hasMedia() ? 'flex' : 'none';
    }

    /* Leaving the page or the app takes the overlay and any half-finished drag
     * with it, so nothing keeps steering the phone from a hidden page. */
    function asleep() {
      dropGesture();
      bindGestures(false);
      hud.style.opacity = '0';
      if (hudTimer) {
        clearTimeout(hudTimer);
        hudTimer = null;
      }
      overlay.style.display = 'none';
      syncFab();
    }
    d.addEventListener('visibilitychange', function () {
      if (d.visibilityState === 'hidden') asleep();
      else placePlay();
    });
    window.addEventListener('blur', asleep);
    window.addEventListener('focus', placePlay);
    window.addEventListener('scroll', placePlay, { passive: true, capture: true });
    window.addEventListener('resize', placePlay);
    root.appendChild(overlay);

    /* Gestures listen from the document capture phase and never intercept a
     * tap: a touch on the player still reaches the site's own controls with a
     * real, trusted event (a synthetic click is ignored by YouTube and friends,
     * which is what made the first tap look dead). Only a vertical drag that
     * starts on the playing video is claimed: at once when the player fills the
     * screen, otherwise only after a short hold, so a scroll over a video stays
     * a scroll. */
    var gesture = null;
    var hudTimer = null;
    var holdTimer = null;
    var gestureBound = false;

    function onGestureStart(event) {
      dropGesture();
      if (overlay.style.display !== 'block') return;
      var touch = event.touches && event.touches[0];
      if (!touch) return;
      var video = biggestVideo();
      if (!video || video.paused || video.ended || d.visibilityState === 'hidden') return;
      var box = video.getBoundingClientRect();
      if (touch.clientX < box.left || touch.clientX > box.right
        || touch.clientY < box.top || touch.clientY > box.bottom) return;
      /* The pill is above the player: its buttons belong to us, not the drag. */
      var control = pill.getBoundingClientRect();
      if (touch.clientX >= control.left && touch.clientX <= control.right
        && touch.clientY >= control.top && touch.clientY <= control.bottom) return;
      var left = touch.clientX < box.left + box.width / 2;
      gesture = {
        x: touch.clientX,
        y: touch.clientY,
        left: left,
        height: Math.max(200, box.height),
        /* A fullscreen player leaves nothing to scroll, so it can claim the drag
         * at once. In the page the same drag is normally a scroll, so the finger
         * has to rest first: moving before the hold ends scrolls the page. */
        armed: fullscreen(video),
        fired: false,
        level: left ? dimLevel : (typeof video.volume === 'number' ? video.volume : 1)
      };
      if (!gesture.armed) {
        holdTimer = setTimeout(function () {
          holdTimer = null;
          if (gesture) gesture.armed = true;
        }, 180);
      }
    }

    function dropGesture() {
      if (holdTimer) {
        clearTimeout(holdTimer);
        holdTimer = null;
      }
      gesture = null;
      /* The app pulls to refresh on a downward drag at the top of the page,
       * which is exactly what this gesture looks like from the native side. */
      claimGesture(false);
    }

    function claimGesture(active) {
      try {
        window.FourKeeperHost.gestureActive(active, tk);
      } catch (e) {
      }
    }

    function onGestureMove(event) {
      if (!gesture) return;
      var touch = event.touches && event.touches[0];
      if (!touch) return;
      var delta = touch.clientY - gesture.y;
      if (!gesture.armed) {
        /* The page owns this touch: it is scrolling, not changing a level. */
        if (Math.abs(delta) > 10 || Math.abs(touch.clientX - gesture.x) > 10) dropGesture();
        return;
      }
      if (!gesture.fired) {
        /* A drag that is mostly sideways is a page swipe, not a level change. */
        if (Math.abs(delta) < 12) return;
        if (Math.abs(delta) < Math.abs(touch.clientX - gesture.x) * 1.2) return;
        gesture.fired = true;
        claimGesture(true);
      }
      /* The player owns this drag: the page must neither scroll nor see it. */
      event.stopPropagation();
      if (event.cancelable) event.preventDefault();
      var level = gesture.level - delta / gesture.height;
      level = Math.max(0, Math.min(1, level));
      if (gesture.left) {
        dimLevel = level;
        dim.style.opacity = String((1 - level) * 0.75);
        showHud('Brightness', level);
      } else {
        setVideoVolume(level);
        showHud('Volume', level);
      }
    }

    function onGestureEnd(event) {
      /* A claimed drag is not a tap: letting the page see the release is what
       * made players react (double-tap speed, pause) after a brightness pull. */
      if (gesture && gesture.fired && event) {
        event.stopPropagation();
      }
      dropGesture();
    }

    /* Bound only while the controls are on screen, so pages that never show a
     * player keep their normal passive scrolling. */
    function bindGestures(on) {
      if (on === gestureBound) return;
      gestureBound = on;
      var method = on ? 'addEventListener' : 'removeEventListener';
      d[method]('touchstart', onGestureStart, { capture: true, passive: true });
      d[method]('touchmove', onGestureMove, { capture: true, passive: false });
      d[method]('touchend', onGestureEnd, { capture: true, passive: true });
      d[method]('touchcancel', onGestureEnd, { capture: true, passive: true });
      if (!on) dropGesture();
    }

    /* The page's own element, so a video playing in another app keeps its
     * volume. STREAM_MUSIC is global and was moving that too. */
    function setVideoVolume(level) {
      var video = biggestVideo();
      if (!video) return;
      video.muted = level <= 0.01;
      video.volume = Math.max(0, Math.min(1, level));
    }

    /* An in-stream ad is a second video the network layer cannot block: the
     * player swaps its own source. Its Skip control is real page UI, so click
     * it the moment it is clickable. Only the points where players put that
     * control are probed, inside the player we already watch. */
    var skipped = [];
    function skipAd() {
      var video = biggestVideo();
      if (!video || video.paused) return;
      var box = video.getBoundingClientRect();
      var points = [
        [box.right - 56, box.bottom - 72],
        [box.right - 56, box.bottom - 132],
        [box.right - 56, box.top + 48]
      ];
      for (var i = 0; i < points.length; i++) {
        var stack = d.elementsFromPoint(points[i][0], points[i][1]) || [];
        for (var j = 0; j < stack.length && j < 6; j++) {
          var node = stack[j];
          if (skipped.indexOf(node) >= 0) continue;
          var text = ((node.textContent || '') + ' '
            + (node.getAttribute('aria-label') || '')).trim();
          if (text.length > 30 || !/skip/i.test(text)) continue;
          skipped.push(node);
          try {
            node.click();
          } catch (e) {
          }
          return;
        }
      }
    }

    /* A blocked ad leaves the slot that reserved its space: a big, near-empty
     * box with nothing but the site's own "Remove Ads" label. Hiding only the
     * frame leaves the hole, so hide the empty box around it too. */
    function hostOf(src) {
      var match = /^(?:[a-z]+:)?\/\/([^\/:?#]+)/i.exec(src || '');
      return match ? match[1].toLowerCase() : '';
    }
    function plateau(node) {
      var box = node.getBoundingClientRect();
      if (box.height < 90 || box.width < 100) return false;
      if (node.querySelector('video,canvas,audio,input,article')) return false;
      var media = node.querySelectorAll('img,iframe');
      for (var i = 0; i < media.length; i++) {
        if (!media[i].__4kGone && media[i].offsetHeight >= 40) return false;
      }
      return (node.textContent || '').trim().length < 40;
    }

    function dropAdSlots() {
      var nodes = d.querySelectorAll('iframe,ins,img');
      for (var i = 0; i < nodes.length; i++) {
        var node = nodes[i];
        if (node.__4kGone) continue;
        /* A creative that the filter refused is complete with no pixels. */
        if (node.tagName === 'IMG' && (!node.complete || node.naturalWidth > 0)) continue;
        /* .src is resolved, so a relative frame URL still gets a host. */
        var src = node.src || node.getAttribute('src') || '';
        if (!hostOf(src)) continue;
        var blocked = false;
        try {
          blocked = !!window.FourKeeperHost.isBlockedUrl(src, tk);
        } catch (e) {
        }
        if (!blocked) continue;
        node.__4kGone = true;
        node.style.setProperty('display', 'none', 'important');
        var parent = node.parentElement;
        for (var hop = 0; hop < 4 && parent && parent !== d.body; hop++) {
          if (!plateau(parent)) break;
          parent.style.setProperty('display', 'none', 'important');
          parent = parent.parentElement;
        }
      }
    }

    function showHud(label, value) {
      hudLabel.textContent = label + ' ' + Math.round(value * 100) + '%';
      hudFill.style.width = Math.round(Math.max(0, Math.min(1, value)) * 100) + '%';
      hud.style.opacity = '1';
      if (hudTimer) clearTimeout(hudTimer);
      hudTimer = setTimeout(function () {
        hud.style.opacity = '0';
        hudTimer = null;
      }, 900);
    }

    var items = [];

    function openSheet() {
      scrim.style.opacity = '1';
      scrim.style.pointerEvents = 'auto';
      sheet.style.transform = 'translateY(0)';
    }
    function closeSheet() {
      scrim.style.opacity = '0';
      scrim.style.pointerEvents = 'none';
      sheet.style.transform = 'translateY(140%)';
      if (ytTimer) clearInterval(ytTimer);
      ytTimer = null;
    }
    function clear(node) {
      while (node.firstChild) node.removeChild(node.firstChild);
    }
    function nameOf(url) {
      try {
        var n = decodeURIComponent(url.split('#')[0].split('?')[0].split('/').pop() || '');
        return n || url;
      } catch (e) {
        return url;
      }
    }
    function qualityOf(url, kind) {
      var m = url.match(/(\d{3,4})x(\d{3,4})/);
      if (m) return m[2] + 'p';
      m = url.match(/(2160|1440|1080|720|480|360)p/i);
      if (m) return m[1] + 'p';
      if (/4k|uhd/i.test(url)) return '4K';
      if (kind === 'hls') return 'HLS';
      if (kind === 'dash') return 'DASH';
      if (kind === 'audio') return 'AUDIO';
      return 'VIDEO';
    }
    function pageTitle() {
      var t = (d.title || '').trim();
      if (t) return t;
      try {
        return new URL(location.href).hostname;
      } catch (e) {
        return location.href;
      }
    }
    function resOf(url) {
      var v = d.querySelectorAll('video');
      for (var i = 0; i < v.length; i++) {
        var el = v[i];
        if (!el.videoWidth) continue;
        var src = el.currentSrc || el.src || '';
        if (!url || src === url || el.getAttribute('src') === url) {
          return el.videoWidth + '\u00d7' + el.videoHeight;
        }
      }
      return '';
    }
    function posterFor(url) {
      var v = d.querySelectorAll('video');
      for (var i = 0; i < v.length; i++) {
        var src = v[i].currentSrc || v[i].src || '';
        if (src && (src === url || v[i].getAttribute('src') === url)) return v[i].poster || '';
      }
      return '';
    }
    /* yt-dlp is only offered for a real video page. A YouTube search, channel
     * or feed page hosts preview players, so its <video> elements are not the
     * video the user opened the page for. */
    function isYtdlp(url) {
      try {
        var u = new URL(url);
        var h = u.hostname.toLowerCase();
        if (/(^|\.)youtube\.com$/.test(h)) {
          return u.pathname === '/watch'
            ? !!u.searchParams.get('v')
            : /^\/(shorts|live|embed)\/[\w-]{6,}/.test(u.pathname);
        }
        if (/(^|\.)youtu\.be$/.test(h)) return /^\/[\w-]{6,}/.test(u.pathname);
        return /(^|\.)(twitter\.com|x\.com|instagram\.com|tiktok\.com)$/.test(h);
      } catch (e) {
        return false;
      }
    }

    /* Browse pages (home, search, feed, channel) are never one video: no page
     * row and no floating button, whatever player they render. */
    function isYtBrowsePage() {
      try {
        var u = new URL(location.href);
        if (!/(^|\.)youtube\.com$/.test(u.hostname.toLowerCase())) return false;
        if (u.pathname === '/' || u.pathname === '/results') return true;
        if (/^\/(feed|@|channel|c|user|playlist)\//.test(u.pathname)) return true;
        return /^#\/?(search|results)/.test(u.hash);
      } catch (e) {
        return false;
      }
    }

    function bigButton(label, primary, handler) {
      var button = d.createElement('button');
      button.type = 'button';
      button.textContent = label;
      button.style.cssText = 'height:46px;border-radius:14px;font:600 15px system-ui,-apple-system,sans-serif;'
        + 'cursor:pointer;padding:0 12px;white-space:nowrap;overflow:hidden;text-overflow:ellipsis;'
        + (primary
          ? 'border:0;background:#fafafa;color:#09090b;font-weight:700;'
          : 'border:1px solid rgba(255,255,255,.16);background:rgba(255,255,255,.12);color:#fafafa;');
      button.onclick = function (event) {
        event.stopPropagation();
        closeSheet();
        try {
          handler();
        } catch (error) {
        }
      };
      return button;
    }

    function row(item) {
      var card = d.createElement('div');
      card.style.cssText = 'display:flex;flex-direction:column;gap:10px;padding:12px 2px;'
        + 'border-top:1px solid rgba(255,255,255,.08)';

      var top = d.createElement('div');
      top.style.cssText = 'display:flex;align-items:center;gap:10px;min-width:0';
      var thumb = d.createElement('div');
      thumb.style.cssText = 'flex:0 0 auto;width:46px;height:46px;border-radius:12px;overflow:hidden;'
        + 'background:rgba(255,255,255,.1);display:flex;align-items:center;justify-content:center;'
        + 'font:700 10px system-ui,sans-serif;color:rgba(255,255,255,.7)';
      var poster = posterFor(item.url);
      if (poster) {
        var img = d.createElement('img');
        img.src = poster;
        img.alt = '';
        img.style.cssText = 'width:100%;height:100%;object-fit:cover';
        thumb.appendChild(img);
      } else {
        thumb.textContent = item.kind === 'audio' ? 'AUD' : 'VID';
      }

      var meta = d.createElement('div');
      meta.style.cssText = 'flex:1 1 auto;min-width:0';
      var isPage = item.kind === 'page';
      var name = d.createElement('div');
      name.textContent = isPage ? pageTitle() : nameOf(item.url);
      name.style.cssText = 'font-size:15px;font-weight:600;line-height:1.25;'
        + 'display:-webkit-box;-webkit-line-clamp:2;-webkit-box-orient:vertical;overflow:hidden';
      var sub = d.createElement('div');
      /* A page row claims no resolution: the DOM <video> only reports what it
       * is decoding right now (often 640x360), while yt-dlp lists the real
       * qualities in the picker once Download is tapped. */
      var quality = isPage ? '' : (resOf(item.url) || qualityOf(item.url, item.kind));
      sub.textContent = isPage
        ? 'This page URL \u00b7 yt-dlp'
        : quality + ' \u00b7 ' + (item.kind === 'audio' ? 'Audio' : 'Video');
      sub.style.cssText = 'font-size:12px;color:rgba(255,255,255,.6);margin-top:3px';
      meta.appendChild(name);
      meta.appendChild(sub);
      top.appendChild(thumb);
      top.appendChild(meta);

      var actions = d.createElement('div');
      actions.style.cssText = 'display:grid;grid-template-columns:1fr;gap:8px';

      /* Playback is the overlay on the page's own player, so a row only ever
       * downloads: yt-dlp for a page, the direct downloader for a sniffed stream. */
      actions.appendChild(bigButton('Download', true, function () {
        if (isPage || isYtdlp(item.url)) window.FourKeeperHost.downloadYtdlp(item.url, tk, pageTitle());
        else if (item.kind === 'hls') window.FourKeeperHost.downloadHls(item.url, tk);
        else window.FourKeeperHost.downloadMedia(item.url, item.kind || 'video', tk);
      }));

      card.appendChild(top);
      card.appendChild(actions);
      return card;
    }

    function paintTabs(page) {
      for (var key in tabButtons) {
        var button = tabButtons[key];
        var active = key === mode;
        button.style.cssText = 'height:34px;border:0;border-radius:9px;cursor:pointer;'
          + 'background:transparent;color:rgba(255,255,255,.62);'
          + 'font:600 13px system-ui,-apple-system,sans-serif;'
          + (active ? 'background:rgba(255,255,255,.92);color:#09090b' : '');
        button.setAttribute('aria-selected', active ? 'true' : 'false');
      }
      tabButtons.direct.textContent = 'Direct Media' + (items.length ? ' ' + items.length : '');
      tabButtons.ytdlp.style.display = page ? '' : 'none';
      tabsBar.style.gridTemplateColumns = page ? '1fr 1fr' : '1fr';
    }

    function emptyLine(text) {
      var node = d.createElement('div');
      node.textContent = text;
      node.style.cssText = 'padding:14px 2px 16px;font:400 13px system-ui,sans-serif;'
        + 'color:rgba(255,255,255,.5)';
      return node;
    }

    /* One tappable format line. An empty id means "best", which is what a user
     * who does not care about codecs should always get first. */
    function ytOption(id, label, selected, pick) {
      var li = d.createElement('li');
      var button = d.createElement('button');
      button.type = 'button';
      button.setAttribute('role', 'option');
      button.setAttribute('aria-selected', selected ? 'true' : 'false');
      button.textContent = label;
      button.style.cssText = 'width:100%;text-align:left;height:44px;border-radius:12px;'
        + 'padding:0 12px;cursor:pointer;font:500 14px system-ui,-apple-system,sans-serif;'
        + (selected
          ? 'border:1px solid rgba(255,255,255,.9);background:rgba(255,255,255,.18);color:#fafafa;'
          : 'border:1px solid rgba(255,255,255,.12);background:rgba(255,255,255,.06);'
            + 'color:rgba(255,255,255,.85);');
      button.onclick = function (event) {
        event.stopPropagation();
        pick(id);
      };
      li.appendChild(button);
      return li;
    }

    function ytLabel(format) {
      var bits = [];
      var res = String(format.resolution || '');
      if (format.video) bits.push(res && res !== 'audio only' ? res.replace('x', '\u00d7') : 'Video');
      else bits.push('Audio');
      if (format.ext) bits.push(String(format.ext).toUpperCase());
      /* No size beats a wrong size: a ranged CDN answer used to show a chunk
       * length as if it were the file. */
      if (Number(format.size) > 0) bits.push((Number(format.size) / 1048576).toFixed(1) + ' MB');
      else bits.push('Size Unknown');
      if (format.video && !format.audio) bits.push('no audio');
      var abr = Number(format.abr) || 0;
      if (abr > 0 && !format.video) bits.push(Math.round(abr) + 'kbps');
      return bits.join(' \u00b7 ');
    }

    /* The whole download flow lives here: a typed name, the formats yt-dlp
     * reports for this page, one Download button. The probe takes seconds, so
     * the list fills when it answers and stays on "Best available" otherwise. */
    function ytdlpBlock() {
      var wrap = d.createElement('div');
      wrap.style.cssText = 'display:flex;flex-direction:column;gap:8px;padding:12px 2px 16px';

      var heading = d.createElement('div');
      heading.textContent = 'Save as';
      heading.style.cssText = 'font:600 11px system-ui,sans-serif;letter-spacing:.08em;'
        + 'text-transform:uppercase;color:rgba(255,255,255,.55)';
      wrap.appendChild(heading);

      var input = d.createElement('input');
      input.type = 'text';
      input.value = pageTitle();
      input.setAttribute('aria-label', 'File name');
      input.style.cssText = 'height:44px;border-radius:12px;border:1px solid rgba(255,255,255,.16);'
        + 'background:rgba(255,255,255,.08);color:#fafafa;padding:0 12px;width:100%;'
        + 'box-sizing:border-box;font:400 15px system-ui,sans-serif';
      wrap.appendChild(input);

      var options = d.createElement('ul');
      options.style.cssText = 'list-style:none;margin:0;padding:0;display:flex;flex-direction:column;'
        + 'gap:6px;max-height:34vh;overflow-y:auto';
      wrap.appendChild(options);

      var formats = [];
      try {
        formats = (JSON.parse(ytProbe.json || '{}').formats || []).filter(function (f) {
          return f && f.id;
        });
      } catch (error) {
        formats = [];
      }

      function paint() {
        clear(options);
        options.appendChild(ytOption('', 'Best available', ytFormat === '', function () {
          ytFormat = '';
          paint();
        }));
        for (var i = 0; i < formats.length && i < 60; i++) {
          (function (format) {
            options.appendChild(ytOption(format.id, ytLabel(format), ytFormat === format.id,
              function () {
                ytFormat = format.id;
                paint();
              }));
          })(formats[i]);
        }
      }
      paint();

      wrap.appendChild(bigButton('Download', true, function () {
        window.FourKeeperHost.downloadYtdlpFormat(
          location.href, tk, pageTitle(), ytFormat || 'best', input.value.trim());
      }));

      ytFormat = '';
      if (ytProbe.href !== location.href) {
        ytProbe = { href: location.href, done: false, json: '' };
        if (ytTimer) clearInterval(ytTimer);
        ytTimer = null;
        try {
          window.FourKeeperHost.probeYtdlp(location.href, tk);
        } catch (error) {
          return wrap;
        }
        var started = Date.now();
        ytTimer = setInterval(function () {
          var raw = '';
          try {
            raw = window.FourKeeperHost.ytdlpFormats(tk) || '';
          } catch (error) {
          }
          if (!raw) {
            if (Date.now() - started > 25000) {
              clearInterval(ytTimer);
              ytTimer = null;
            }
            return;
          }
          clearInterval(ytTimer);
          ytTimer = null;
          ytProbe.done = true;
          ytProbe.json = raw;
          try {
            formats = (JSON.parse(raw).formats || []).filter(function (f) {
              return f && f.id;
            });
          } catch (error) {
          }
          paint();
        }, 700);
      }
      return wrap;
    }

    function render() {
      clear(list);
      /* Any site can carry media: a plain <video>, a stream the sniffer saw in
       * the network, or a page yt-dlp can extract. Not YouTube-only any more. */
      var page = !isYtBrowsePage();
      if (!hasMedia()) {
        fab.style.display = 'none';
        closeSheet();
        return;
      }
      /* Until the user picks a tab, show whichever one has content. */
      if (!userPickedTab) mode = items.length ? 'direct' : (page ? 'ytdlp' : 'direct');
      paintTabs(page);

      if (mode === 'ytdlp') {
        if (!page) {
          list.appendChild(emptyLine('yt-dlp is not available for this page.'));
        } else {
          /* The page is never one of its own preview players: only the URL is
           * handed to the extractor, which lists the real qualities here. */
          list.appendChild(ytdlpBlock());
        }
      } else if (items.length) {
        for (var i = 0; i < items.length; i++) list.appendChild(row(items[i]));
      } else {
        list.appendChild(emptyLine('No direct stream found yet.'));
      }
      badge.textContent = String(items.length + (page ? 1 : 0));
      syncFab();
    }

    fab.onclick = openSheet;
    scrim.onclick = closeSheet;
    close.onclick = closeSheet;

    /* The sheet only ever shows streams: thumbnails, hover previews and sprite
     * sheets are dropped, and a player's variant playlists are reduced to the
     * one HLS entry the page asked for first. */
    function clean(next) {
      var seen = {};
      var out = [];
      var hls = 0;
      if (!Array.isArray(next)) return out;
      for (var i = 0; i < next.length; i++) {
        var it = next[i];
        if (!it || !it.url) continue;
        var u = String(it.url);
        if (seen[u]) continue;
        var low = u.toLowerCase();
        if (low.indexOf('thumb') >= 0 || low.indexOf('preview') >= 0
          || low.indexOf('sprite') >= 0 || low.indexOf('poster') >= 0) continue;
        /* Ad creative is media too: a pre-roll or banner video is never the
         * stream the user opened the page for. */
        if (/doubleclick|googlesyndication|\/ads?\/|\/banners?\/|popunder|pagead/.test(low)) continue;
        if (it.kind === 'hls') {
          if (hls) continue;
          hls = 1;
        }
        seen[u] = 1;
        out.push(it);
      }
      return out;
    }

    window.__4kSniffer = {
      update: function (next) {
        items = clean(next);
        render();
      }
    };

    /* YouTube, X and friends swap the document without a page load, so
     * onPageFinished never fires again. Keep the button attached and redraw the
     * page row when only the URL changed. */
    /* A player that stalls at 0:00 (a blocked pre-roll whose player waits for
     * an answer that never comes) gets one reload per URL: the second attempt
     * usually goes straight to the video instead of the ad. The stored URL
     * stops a reload loop when the site itself is broken. */
    var stallSince = 0;
    function recoverStall(video) {
      if (!video || overlay.style.display !== 'block' || video.paused || video.ended
        || video.currentTime > 0.5 || video.readyState >= 3 || navigator.onLine === false) {
        stallSince = 0;
        return;
      }
      if (!stallSince) {
        stallSince = Date.now();
        return;
      }
      if (Date.now() - stallSince < 15000) return;
      stallSince = 0;
      try {
        if (sessionStorage.getItem('4k.stall') === location.href) return;
        sessionStorage.setItem('4k.stall', location.href);
      } catch (e) {
        return;
      }
      location.reload();
    }

    var lastHref = location.href;
    var tick = 0;
    setInterval(function () {
      try {
        tick++;
        if (!host.isConnected && (d.body || d.documentElement)) {
          (d.body || d.documentElement).appendChild(host);
        }
        var video = biggestVideo();
        placePlay();
        reportProgress();
        reportSize(video);
        recoverStall(video);
        if (tick % 2 === 0) skipAd();
        if (tick % 3 === 0) dropAdSlots();
        if (location.href !== lastHref) {
          lastHref = location.href;
          /* The new page has its own media. YouTube swaps pages without a load,
           * so nothing else clears these and the old video's button (and rows)
           * stayed on the search page. */
          items = [];
          render();
          setTimeout(render, 2000);
        }
      } catch (e) {
      }
    }, 1000);

    try {
      if (!window.matchMedia || !window.matchMedia('(prefers-reduced-motion: reduce)').matches) {
        fab.animate(
          [{ transform: 'scale(1)' }, { transform: 'scale(1.06)' }, { transform: 'scale(1)' }],
          { duration: 2400, iterations: Infinity, easing: 'ease-in-out' }
        );
      }
    } catch (e) {
    }
  } catch (e) {
  }
})();
