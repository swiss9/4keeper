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

    /* Player UI lives in the native layers now: InlineVideoToolbar draws the
     * floating controls and FullscreenVideoPlayer owns every gesture. This file
     * keeps the download sheet, the empty ad slots and the stall watchdog, and
     * it adds no touch listener at all, so the site's own player keeps every
     * tap, drag and scroll. */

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

    /* The sheet is reachable from one place only, so the floating button follows
     * what the sheet itself would show: a stream, a <video>, or an extractable
     * page. Pages with none of those keep the screen free. */
    function hasMedia() {
      return items.length > 0 || !!d.querySelector('video') || isYtdlp(location.href);
    }

    function syncFab() {
      fab.style.display = hasMedia() ? 'flex' : 'none';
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

    /* The button stays where the thumb left it, stored as a fraction of the
     * screen so a rotation or a resize cannot strand it off-screen. */
    var fabMoved = false;
    var fabDrag = null;
    try {
      var fabSaved = JSON.parse(localStorage.getItem('4k.fab') || 'null');
      if (fabSaved && isFinite(fabSaved.x) && isFinite(fabSaved.y)) {
        fab.style.left = (fabSaved.x * 100) + '%';
        fab.style.top = (fabSaved.y * 100) + '%';
        fab.style.right = 'auto';
        fab.style.bottom = 'auto';
      }
    } catch (e) {
    }
    fab.style.touchAction = 'none';
    fab.onpointerdown = function (event) {
      var box = fab.getBoundingClientRect();
      fabDrag = { x: event.clientX, y: event.clientY, left: box.left, top: box.top };
      fabMoved = false;
      try {
        fab.setPointerCapture(event.pointerId);
      } catch (e) {
      }
    };
    fab.onpointermove = function (event) {
      if (!fabDrag) return;
      var dx = event.clientX - fabDrag.x;
      var dy = event.clientY - fabDrag.y;
      if (!fabMoved && Math.abs(dx) < 8 && Math.abs(dy) < 8) return;
      fabMoved = true;
      var box = fab.getBoundingClientRect();
      var left = Math.max(0, Math.min(fabDrag.left + dx, window.innerWidth - box.width));
      var top = Math.max(0, Math.min(fabDrag.top + dy, window.innerHeight - box.height));
      fab.style.left = left + 'px';
      fab.style.top = top + 'px';
      fab.style.right = 'auto';
      fab.style.bottom = 'auto';
    };
    fab.onpointerup = fab.onpointercancel = function () {
      if (!fabDrag) return;
      fabDrag = null;
      if (!fabMoved) return;
      var box = fab.getBoundingClientRect();
      try {
        localStorage.setItem('4k.fab', JSON.stringify({
          x: box.left / Math.max(1, window.innerWidth),
          y: box.top / Math.max(1, window.innerHeight)
        }));
      } catch (e) {
      }
      setTimeout(function () { fabMoved = false; }, 350);
    };

    fab.onclick = function () {
      /* A drag that ends on the button is a move, not a tap. */
      if (fabMoved) {
        fabMoved = false;
        return;
      }
      openSheet();
    };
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
      if (!video || video.paused || video.ended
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
        recoverStall(video);
        syncFab();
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
