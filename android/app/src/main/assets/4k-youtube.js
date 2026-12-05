/* YouTube ad placements, removed from the player response before the page
 * reads it. URL blocking alone cannot do this: the ad decision travels inside
 * the youtubei/v1/player JSON, and answering the ad media with 403 is what
 * left the player spinning on a black screen.
 *
 * Injected at document start on youtube.com only, so the page's own scripts
 * never see adPlacements/playerAds. Every step is wrapped: a player change
 * must degrade to normal playback, never to a broken page. */
(function () {
  try {
    if (window.__4kYtAds) return;
    window.__4kYtAds = 1;

    var KEYS = ['adPlacements', 'adSlots', 'playerAds', 'adBreakHeartbeatParams', 'importantAdSlots'];
    var PLAYER = /\/youtubei\/v1\/player|\/get_video_info/;

    function prune(value) {
      if (!value || typeof value !== 'object') return value;
      for (var i = 0; i < KEYS.length; i++) {
        if (Object.prototype.hasOwnProperty.call(value, KEYS[i])) delete value[KEYS[i]];
      }
      return value;
    }

    function scrub(text) {
      if (!text || (text.indexOf('adPlacements') < 0 && text.indexOf('"playerAds"') < 0
        && text.indexOf('"adSlots"') < 0)) return text;
      try {
        return JSON.stringify(prune(JSON.parse(text)));
      } catch (e) {
        return text;
      }
    }

    var rawText = Object.getOwnPropertyDescriptor(XMLHttpRequest.prototype, 'responseText');
    var rawJson = Object.getOwnPropertyDescriptor(XMLHttpRequest.prototype, 'response');
    var open = XMLHttpRequest.prototype.open;
    var send = XMLHttpRequest.prototype.send;

    XMLHttpRequest.prototype.open = function (method, url) {
      this.__4kPlayer = PLAYER.test(String(url || ''));
      return open.apply(this, arguments);
    };

    XMLHttpRequest.prototype.send = function () {
      if (this.__4kPlayer) {
        if (rawText && rawText.get) {
          Object.defineProperty(this, 'responseText', {
            configurable: true,
            get: function () {
              var text;
              try {
                text = rawText.get.call(this);
              } catch (e) {
                return '';
              }
              if (this.__4kClean === text) return text;
              this.__4kClean = scrub(text);
              return this.__4kClean;
            }
          });
        }
        if (rawJson && rawJson.get) {
          Object.defineProperty(this, 'response', {
            configurable: true,
            get: function () {
              var value;
              try {
                value = rawJson.get.call(this);
              } catch (e) {
                return null;
              }
              return typeof value === 'string' ? scrub(value) : prune(value);
            }
          });
        }
      }
      return send.apply(this, arguments);
    };

    if (window.fetch) {
      var original = window.fetch;
      window.fetch = function (input) {
        var url = typeof input === 'string' ? input : (input && input.url) || '';
        var pending = original.apply(this, arguments);
        if (!PLAYER.test(url)) return pending;
        return pending.then(function (response) {
          return response.clone().text().then(function (text) {
            var clean = scrub(text);
            if (clean === text) return response;
            return new Response(clean, {
              status: response.status,
              statusText: response.statusText,
              headers: response.headers
            });
          }).catch(function () {
            return response;
          });
        });
      };
    }
  } catch (e) {
  }
})();
