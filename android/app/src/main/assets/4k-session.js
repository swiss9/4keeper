/* Layer A page agent: reports the page player's state to VideoSession and
 * accepts playback commands from the native player layers.
 *
 * Deliberately dumb: it adds no touch, key or pointer listeners, wraps no media
 * method and never preventDefaults. Inline playback stays entirely the site's,
 * which is what keeps YouTube speed, captions, seeking and taps working.
 * __4K_TOKEN__ is replaced with the session token at injection time. */
(function () {
  try {
    if (window.__4KSession) return;
    var tk = '__4K_TOKEN__';
    var d = document;

    function host() {
      return window.FourKeeperHost;
    }

    function title() {
      var text = d.title || '';
      return text.replace(/\s+/g, ' ').trim().slice(0, 120);
    }

    /* The video the user is actually watching: big enough to matter and mostly
     * inside the viewport. Preview cards, hover thumbnails and muted autoplay
     * loops are page furniture, not a player. */
    function visibleBox(video) {
      if (!video || !video.getBoundingClientRect) return null;
      var r = video.getBoundingClientRect();
      if (r.width < 160 || r.height < 90) return null;
      if (r.width < window.innerWidth * 0.5) return null;
      var shown = Math.min(r.bottom, window.innerHeight) - Math.max(r.top, 0);
      if (shown < Math.min(r.height, window.innerHeight) * 0.6) return null;
      return r;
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

    function fullscreenElement() {
      return d.fullscreenElement || d.webkitFullscreenElement || null;
    }

    function state() {
      var video = biggestVideo();
      var box = video ? video.getBoundingClientRect() : null;
      /* Clamp to the viewport: the native toolbar is anchored from the document's
       * top-left, and a scrolled-away part of the rect must not place it outside
       * the visible page. */
      var left = box ? Math.max(0, box.left) : 0;
      var top = box ? Math.max(0, box.top) : 0;
      var width = box ? Math.max(0, Math.min(box.right, window.innerWidth) - left) : 0;
      var height = box ? Math.max(0, Math.min(box.bottom, window.innerHeight) - top) : 0;
      return {
        hasVideo: !!video,
        visible: !!box,
        playing: !!video && !video.paused && !video.ended,
        ended: !!video && video.ended,
        muted: !!video && !!video.muted,
        /* Video-element fullscreen (webkitEnterFullscreen) leaves
         * document.fullscreenElement null, so the video owns that flag. */
        fullscreen: !!fullscreenElement() || !!(video && video.webkitDisplayingFullscreen),
        title: title(),
        pos: video ? Math.round(video.currentTime * 1000) : 0,
        dur: video && isFinite(video.duration) ? Math.round(video.duration * 1000) : 0,
        rate: video && video.playbackRate ? video.playbackRate : 1,
        volume: video && typeof video.volume === 'number' ? video.volume : 1,
        vw: video ? video.videoWidth || 0 : 0,
        vh: video ? video.videoHeight || 0 : 0,
        l: Math.round(left),
        t: Math.round(top),
        w: Math.round(width),
        h: Math.round(height),
        pw: window.innerWidth,
        ph: window.innerHeight
      };
    }

    var lastReportAt = 0;

    /* Scroll fires per frame; the native side only needs the new rect a few
     * times a second, and every call crosses the JS bridge. */
    function reportSoon() {
      if (Date.now() - lastReportAt < 100) return;
      report();
    }

    function report() {
      lastReportAt = Date.now();
      var next = state();
      try {
        host().session(JSON.stringify(next), tk);
      } catch (e) {
      }
    }

    function play() {
      var video = biggestVideo();
      if (!video) return;
      var result = video.play();
      if (result && result.catch) result.catch(function () {});
    }

    function pause() {
      var video = biggestVideo();
      if (video) video.pause();
    }

    function requestFullscreen(element) {
      try {
        if (!element) return false;
        if (element.requestFullscreen) {
          var result = element.requestFullscreen({ navigationUI: 'hide' });
          if (result && result.catch) {
            result.catch(function () {
              /* Some players only expose fullscreen on their wrapper. */
              requestFullscreen(element.parentElement);
            });
          }
          return true;
        }
        if (element.webkitEnterFullscreen) {
          element.webkitEnterFullscreen();
          return true;
        }
      } catch (e) {
      }
      return false;
    }

    function enterFullscreen() {
      var video = biggestVideo() || d.querySelector('video');
      if (!video) return;
      if (requestFullscreen(video)) return;
      if (requestFullscreen(video.parentElement)) return;
      requestFullscreen(d.documentElement);
    }

    function exitFullscreen() {
      try {
        if (d.exitFullscreen) d.exitFullscreen();
        else if (d.webkitExitFullscreen) d.webkitExitFullscreen();
        else if (d.webkitCancelFullScreen) d.webkitCancelFullScreen();
      } catch (e) {
      }
    }

    /* The only entry point the native layers use. Numbers arrive as strings so
     * one signature covers every command. */
    function cmd(op, arg) {
      var video = biggestVideo();
      var value = parseFloat(arg);
      try {
        if (op === 'play') play();
        else if (op === 'pause') pause();
        else if (op === 'toggle') {
          if (video && !video.paused) pause();
          else play();
        } else if (op === 'seek' && video && isFinite(value)) {
          var max = isFinite(video.duration) ? video.duration : 0;
          var target = Math.max(0, value / 1000);
          video.currentTime = max > 0 ? Math.min(max - 0.25, target) : target;
        } else if (op === 'seekBy' && video && isFinite(value)) {
          var limit = isFinite(video.duration) ? video.duration : 0;
          var next = video.currentTime + value / 1000;
          video.currentTime = limit > 0 ? Math.max(0, Math.min(limit - 0.25, next)) : Math.max(0, next);
        } else if (op === 'rate' && video && isFinite(value) && value >= 0.25 && value <= 3) {
          video.playbackRate = value;
        } else if (op === 'volume' && video && isFinite(value)) {
          video.muted = value <= 0.01;
          video.volume = Math.max(0, Math.min(1, value));
        } else if (op === 'mute') {
          if (video) video.muted = !video.muted;
        } else if (op === 'fullscreen') {
          if (fullscreenElement()) exitFullscreen();
          else enterFullscreen();
        } else if (op === 'fullscreen-exit') {
          exitFullscreen();
        } else if (op === 'pip') {
          host().requestPiP(tk);
        }
      } catch (e) {
      }
      setTimeout(report, 200);
    }

    window.__4KSession = { cmd: cmd };

    d.addEventListener('play', function (event) {
      if (event.target && event.target.tagName === 'VIDEO') report();
    }, true);
    d.addEventListener('pause', function (event) {
      if (event.target && event.target.tagName === 'VIDEO') report();
    }, true);
    d.addEventListener('ended', function (event) {
      if (event.target && event.target.tagName === 'VIDEO') report();
    }, true);
    d.addEventListener('loadedmetadata', report, true);
    d.addEventListener('ratechange', report, true);
    d.addEventListener('volumechange', report, true);
    d.addEventListener('fullscreenchange', report, true);
    d.addEventListener('webkitfullscreenchange', report, true);
    window.addEventListener('resize', reportSoon);
    window.addEventListener('scroll', reportSoon, { passive: true, capture: true });

    /* Twice a second keeps the times and the rect honest without a page-side
     * animation loop; the native side only reacts to real changes. */
    setInterval(report, 500);
    report();
  } catch (e) {
  }
})();
