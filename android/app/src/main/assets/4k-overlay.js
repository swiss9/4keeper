/* Removes full-screen interstitial layers that survive a blocked ad.
 *
 * A blocked ad frame is answered with 403, but the wrapper the site appended
 * around it stays at position:fixed over the whole viewport, usually with a
 * generated class name and a close button that only appears once the ad
 * reports back. It never does, so the page sits there covered.
 *
 * Two rules, both geometric, so a random class name cannot hide from them:
 *   1. the layer holds a frame or image from an ad host, or
 *   2. the layer covers the screen and is empty: no text, no media, no control.
 * Real page furniture is left alone: a fixed header never covers 60% of the
 * height, a player holds a <video>, and a real dialog carries readable text.
 */
(function () {
  try {
    if (window.__4kOverlay) return;
    window.__4kOverlay = 1;

    var AD_SRC = /(?:exoclick|exosrv|exdynsrv|pemsrv|realsrv|juicyads|trafficjunky|popads|popcash|tsyndicate|adsterra|propeller|clickadu|hilltopads|advertnative|onclckds|doubleclick|googlesyndication|googleadservices|adservice\.|adnxs|taboola|outbrain|revcontent|mgid)/i;
    var MAX_NODES = 400;
    var sweeps = 0;
    var removed = 0;

    function semantic(el) {
      var tag = el.tagName;
      return tag === 'HTML' || tag === 'BODY' || tag === 'HEAD';
    }

    /* A filled ad frame, whichever host generation it came from. */
    function adLike(el) {
      if (AD_SRC.test(el.getAttribute('src') || '')) return true;
      var inner = el.querySelectorAll('iframe,img,ins,embed,object');
      for (var i = 0; i < inner.length; i++) {
        var src = inner[i].getAttribute('src') || inner[i].getAttribute('data-src') || '';
        if (src && AD_SRC.test(src)) return true;
      }
      return false;
    }

    /* Nothing to read, nothing to play, nothing to press: an empty wrapper.
     * A real image keeps it: gallery lightboxes are full-screen and wordless
     * too, and only their picture is allowed to save them. */
    function blank(el) {
      if (el.querySelector('video,audio,canvas,input,select,textarea')) return false;
      if ((el.textContent || '').replace(/\s+/g, '').length >= 8) return false;
      var imgs = el.querySelectorAll('img');
      for (var i = 0; i < imgs.length; i++) {
        var src = imgs[i].getAttribute('src') || imgs[i].getAttribute('data-src') || '';
        if (src && !/^data:/i.test(src) && !AD_SRC.test(src)) return false;
      }
      return true;
    }

    function coversScreen(el) {
      var vw = window.innerWidth || 360;
      var vh = window.innerHeight || 640;
      var rect = el.getBoundingClientRect();
      if (!rect || rect.width <= 0 || rect.height <= 0) return false;
      return rect.width >= vw * 0.6 && rect.height >= vh * 0.6;
    }

    /* The site locks scrolling while its interstitial is up and never undoes
     * it when the ad inside dies, which is why the page also stops moving. */
    function unlockScroll() {
      try {
        var html = document.documentElement;
        var body = document.body;
        if (html) {
          html.style.overflow = '';
          html.style.overflowY = '';
        }
        if (body) {
          body.style.overflow = '';
          body.style.overflowY = '';
          body.style.touchAction = '';
          if (getComputedStyle(body).position === 'fixed') {
            body.style.position = 'static';
            body.style.top = 'auto';
            body.style.width = '';
          }
        }
      } catch (e) {}
    }

    function visit(el, depth, budget) {
      if (budget.left <= 0 || depth > 4) return;
      budget.left--;
      try {
        if (el.__4k) return;
        if (semantic(el)) return;
        var tag = el.tagName;
        if (tag === 'VIDEO' || tag === 'AUDIO' || tag === 'SCRIPT' || tag === 'STYLE') return;
        var cs = getComputedStyle(el);
        if (cs.display === 'none' || cs.visibility === 'hidden') return;
        var fixed = cs.position === 'fixed';
        if (!fixed && cs.position !== 'absolute') return;
        /* A low fixed layer is page furniture: nav bar, cookie strip, toolbar. */
        if (fixed && (parseInt(cs.zIndex, 10) || 0) < 100) return;
        if (coversScreen(el) && !el.querySelector('video,audio') && (adLike(el) || blank(el))) {
          el.__4k = 1;
          el.remove();
          removed++;
          return;
        }
      } catch (e) {}
      var kids = el.children;
      for (var i = 0; i < kids.length; i++) visit(kids[i], depth + 1, budget);
    }

    function sweep() {
      var body = document.body;
      if (!body) return removed;
      var budget = { left: MAX_NODES };
      var top = body.children;
      for (var i = 0; i < top.length; i++) visit(top[i], 0, budget);
      sweeps++;
      if (removed) unlockScroll();
      return removed;
    }

    var pending = 0;
    function schedule() {
      if (pending) return;
      pending = timeout.call(window, function () {
        pending = 0;
        sweep();
      }, 250);
    }
    /* setTimeout is captured so a page that replaces window.setTimeout (an
     * anti-adblock trick) cannot silence the sweeps. */
    var timeout = window.setTimeout;

    try {
      new MutationObserver(schedule).observe(document.documentElement, {
        childList: true,
        subtree: true
      });
    } catch (e) {
      setInterval(schedule, 700);
    }

    if (document.readyState === 'loading') {
      document.addEventListener('DOMContentLoaded', sweep, { once: true });
    } else {
      sweep();
    }
    window.addEventListener('load', sweep, { once: true });
    window.__4kOverlayStats = function () {
      return { sweeps: sweeps, removed: removed };
    };
  } catch (e) {}
})();
