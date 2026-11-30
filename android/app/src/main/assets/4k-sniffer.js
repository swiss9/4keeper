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
      + 'border-radius:28px;padding:8px 12px 14px;color:#fafafa;'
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
    sheet.appendChild(grabber);
    sheet.appendChild(head);
    sheet.appendChild(list);
    root.appendChild(fab);
    root.appendChild(scrim);
    root.appendChild(sheet);
    (d.body || d.documentElement).appendChild(host);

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
      actions.style.cssText = 'display:grid;grid-template-columns:1fr 1fr;gap:8px';

      if (isPage || isYtdlp(item.url)) {
        /* A watch page has no stream of its own: yt-dlp resolves the stream for
         * Play and lists the qualities for Download, so both stay one tap. */
        actions.appendChild(bigButton('Play', false, function () {
          window.FourKeeperHost.playYtdlp(item.url, tk);
        }));
        actions.appendChild(bigButton('Download', true, function () {
          window.FourKeeperHost.downloadYtdlp(item.url, tk, pageTitle());
        }));
      } else {
        actions.appendChild(bigButton('Play', false, function () {
          window.FourKeeperHost.playMedia(item.url, item.kind || 'video', tk);
        }));
        actions.appendChild(bigButton('Download', true, function () {
          if (item.kind === 'hls') window.FourKeeperHost.downloadHls(item.url, tk);
          else window.FourKeeperHost.downloadMedia(item.url, item.kind || 'video', tk);
        }));
      }

      card.appendChild(top);
      card.appendChild(actions);
      return card;
    }

    function sectionTitle(text) {
      var h = d.createElement('div');
      h.textContent = text;
      h.style.cssText = 'padding:14px 2px 4px;font:700 11px/1.2 system-ui,sans-serif;'
        + 'letter-spacing:.06em;text-transform:uppercase;color:rgba(255,255,255,.55)';
      return h;
    }

    function render() {
      clear(list);
      /* Any site can carry media: a plain <video>, a stream the sniffer saw in
       * the network, or a page yt-dlp can extract. Not YouTube-only any more. */
      var page = !isYtBrowsePage();
      if (!items.length && !d.querySelector('video') && !isYtdlp(location.href)) {
        fab.style.display = 'none';
        closeSheet();
        return;
      }
      list.appendChild(sectionTitle('Media on this page'));
      if (items.length) {
        for (var i = 0; i < items.length; i++) list.appendChild(row(items[i]));
      } else {
        var empty = d.createElement('div');
        empty.textContent = 'No direct stream found yet.';
        empty.style.cssText = 'padding:6px 2px 10px;font:400 13px system-ui,sans-serif;'
          + 'color:rgba(255,255,255,.5)';
        list.appendChild(empty);
      }
      /* A YouTube feed or search page is never one video, so the extractor row
       * is the only thing that page does not get. */
      if (page) {
        list.appendChild(sectionTitle('Extract with yt-dlp'));
        list.appendChild(row({ url: location.href, kind: 'page' }));
      }
      badge.textContent = String(items.length + (page ? 1 : 0));
      fab.style.display = 'flex';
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
    var lastHref = location.href;
    setInterval(function () {
      try {
        if (!host.isConnected && (d.body || d.documentElement)) {
          (d.body || d.documentElement).appendChild(host);
        }
        if (location.href !== lastHref) {
          lastHref = location.href;
          /* The new page has its own media. YouTube swaps pages without a load,
           * so nothing else clears these and the old video's button (and rows)
           * stayed on the search page. */
          items = [];
          render();
          setTimeout(render, 2000);
        } else if (fab.style.display === 'none' && d.querySelector('video')) {
          /* A player that appears after the first render (SPA, lazy iframe)
           * still gets the button. */
          render();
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
