/*
 * Goosle for YouTube. Injected into the YouTube website before its own scripts run.
 * window.__goosleConfig is set just before this file by the app.
 *
 * Ads are stopped in layers:
 *  1. The ad schedule is deleted from YouTube's video data (player responses), so the
 *     player never schedules ads before, during or after a video.
 *  2. Ad boxes, promoted videos and Premium nags are hidden with CSS.
 *  3. Backup: if an ad still starts, it's muted, skipped, or jumped to its end.
 * Ad and tracking requests are also blocked by the app, outside this script.
 */
(function () {
  if (window.__goosleLoaded) return;
  window.__goosleLoaded = true;
  var cfg = window.__goosleConfig || {};
  var bridge = window.GoosleBridge || null;

  /* -------- counting what was hidden -------- */
  var counts = { ads: 0, shorts: 0, slop: 0 };
  var reportTimer = 0;
  function count(kind, n) {
    counts[kind] += n || 1;
    if (!bridge || reportTimer) return;
    reportTimer = setTimeout(function () {
      reportTimer = 0;
      try { bridge.onCounts(counts.ads, counts.shorts, counts.slop); } catch (e) {}
    }, 400);
  }

  /* -------- 1. remove the ad schedule from video data -------- */
  var AD_KEYS = ["adPlacements", "adSlots", "playerAds", "adBreakHeartbeatParams"];
  function stripAds(o) {
    if (!o || typeof o !== "object") return false;
    var hit = false;
    for (var i = 0; i < AD_KEYS.length; i++) {
      if (Object.prototype.hasOwnProperty.call(o, AD_KEYS[i])) { delete o[AD_KEYS[i]]; hit = true; }
    }
    return hit;
  }
  function prune(o) {
    if (!o || typeof o !== "object") return o;
    var hit = false;
    try {
      var targets = [o, o.playerResponse, o.response && o.response.playerResponse];
      if (Array.isArray(o)) {
        for (var i = 0; i < o.length; i++) targets.push(o[i], o[i] && o[i].playerResponse);
      }
      for (var j = 0; j < targets.length; j++) if (stripAds(targets[j])) hit = true;
    } catch (e) {}
    if (hit) count("ads");
    return o;
  }
  window.__gooslePrune = prune;

  var origParse = JSON.parse;
  JSON.parse = function () {
    var r = origParse.apply(this, arguments);
    return prune(r);
  };
  try { JSON.parse.toString = origParse.toString.bind(origParse); } catch (e) {}

  if (window.Response && Response.prototype.json) {
    var origJson = Response.prototype.json;
    Response.prototype.json = function () {
      return origJson.apply(this, arguments).then(prune);
    };
  }

  // The first video's data arrives as a page variable, not through JSON.parse.
  ["ytInitialPlayerResponse"].forEach(function (name) {
    var value;
    try {
      Object.defineProperty(window, name, {
        configurable: true,
        get: function () { return value; },
        set: function (v) { value = prune(v); },
      });
    } catch (e) {}
  });

  /* -------- 2. CSS: ads, Shorts, algorithm suggestions -------- */
  var css = [
    // ads and promotions (mobile and desktop site)
    "ad-slot-renderer, ytm-ad-slot-renderer, ytm-promoted-sparkles-web-renderer, ytm-promoted-video-renderer,",
    "ytm-companion-ad-renderer, ytm-promoted-sparkles-text-search-renderer, ytm-rich-item-renderer:has(ad-slot-renderer),",
    "ytm-item-section-renderer:has(> lazy-list > ad-slot-renderer:only-child), ytm-mealbar-promo-renderer, ytm-statement-banner-renderer,",
    "ytm-brand-video-singleton-renderer, ytm-brand-video-shelf-renderer, ytm-display-ad-renderer, .ytm-promoted-sparkles-web-renderer,",
    "ytd-ad-slot-renderer, ytd-in-feed-ad-layout-renderer, ytd-promoted-sparkles-web-renderer, ytd-promoted-video-renderer,",
    "ytd-display-ad-renderer, ytd-banner-promo-renderer, ytd-statement-banner-renderer, ytd-companion-slot-renderer,",
    "ytd-action-companion-ad-renderer, ytd-merch-shelf-renderer, ytd-mealbar-promo-renderer, #masthead-ad, #player-ads,",
    ".ytp-ad-module, .ytp-ad-overlay-container, .video-ads, .ytp-ad-player-overlay, .ytp-ad-image-overlay",
    "{ display: none !important; }",
  ].join("\n");
  if (cfg.hideShorts !== false) {
    css += [
      "ytm-reel-shelf-renderer, ytm-shorts-lockup-view-model, ytm-shorts-lockup-view-model-v2,",
      "grid-shelf-view-model:has(ytm-shorts-lockup-view-model), grid-shelf-view-model:has(ytm-shorts-lockup-view-model-v2),",
      "ytm-rich-section-renderer:has(ytm-reel-shelf-renderer), ytm-rich-section-renderer:has(ytm-shorts-lockup-view-model-v2),",
      "ytm-pivot-bar-item-renderer:has(.pivot-shorts), ytm-video-with-context-renderer:has(a[href^='/shorts/']),",
      "ytd-reel-shelf-renderer, ytd-rich-shelf-renderer[is-shorts], ytd-guide-entry-renderer:has(a[href='/shorts/']),",
      "ytd-mini-guide-entry-renderer:has(a[href='/shorts/'])",
      "{ display: none !important; }",
    ].join("\n");
  }
  if (cfg.hideRecommendations !== false) {
    // Videos suggested under the one you're watching.
    css += [
      "ytm-item-section-renderer[section-identifier='related-items'], ytm-single-column-watch-next-results-renderer ytm-compact-video-renderer,",
      "ytm-single-column-watch-next-results-renderer ytm-video-with-context-renderer, .related-items-container,",
      "#related, ytd-watch-next-secondary-results-renderer, .ytp-endscreen-content, .ytp-ce-element, .ytp-autonav-endscreen-countdown-overlay",
      "{ display: none !important; }",
    ].join("\n");
  }
  css += "[data-goosle-hide] { display: none !important; }\n";
  css += [
    // Picture-in-picture: only the video, filling the small window.
    "html.goosle-pip, html.goosle-pip body { background: #000 !important; overflow: hidden !important; }",
    "html.goosle-pip body { visibility: hidden !important; }",
    "html.goosle-pip video { visibility: visible !important; position: fixed !important; inset: 0 !important;",
    "  width: 100vw !important; height: 100vh !important; object-fit: contain !important; z-index: 2147483647 !important;",
    "  background: #000 !important; transform: none !important; left: 0 !important; top: 0 !important; }",
  ].join("\n");

  function addStyle() {
    var parent = document.head || document.documentElement;
    if (!parent || document.getElementById("goosle-style")) return; // page not built yet; retried below
    var s = document.createElement("style");
    s.id = "goosle-style";
    s.textContent = css;
    parent.appendChild(s);
  }
  addStyle();
  document.addEventListener("DOMContentLoaded", addStyle);

  /* -------- background play -------- */
  if (cfg.backgroundPlay) {
    // Keep the page believing it's visible, so it doesn't pause when the screen turns off.
    try {
      Object.defineProperty(document, "hidden", { configurable: true, get: function () { return false; } });
      Object.defineProperty(document, "visibilityState", { configurable: true, get: function () { return "visible"; } });
      document.addEventListener("visibilitychange", function (e) { e.stopImmediatePropagation(); }, true);
    } catch (e) {}
  }

  /* -------- AI slop and Shorts in lists -------- */
  var slopRes = (cfg.slopWords || []).map(function (w) {
    var esc = String(w).trim().toLowerCase().replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
    return esc ? new RegExp("(?<![\\p{L}\\p{N}])" + esc + "(?![\\p{L}\\p{N}])", "u") : null;
  }).filter(Boolean);
  var TILES = "ytm-video-with-context-renderer, ytm-compact-video-renderer, ytm-media-item, ytm-rich-item-renderer," +
    " ytm-playlist-video-renderer, ytd-rich-item-renderer, ytd-video-renderer, ytd-compact-video-renderer, yt-lockup-view-model";
  function scanTiles() {
    var tiles = document.querySelectorAll(TILES);
    for (var i = 0; i < tiles.length; i++) {
      var t = tiles[i];
      if (t.hasAttribute("data-goosle-hide")) continue;
      var parentTile = t.parentElement && t.parentElement.closest(TILES);
      if (parentTile) continue;
      var sig = (t.textContent || "").length;
      if (t.__goosleSig === sig) continue;
      t.__goosleSig = sig;
      if (cfg.hideShorts !== false && t.querySelector("a[href^='/shorts/'], a[href*='youtube.com/shorts/']")) {
        t.setAttribute("data-goosle-hide", "shorts");
        count("shorts");
        continue;
      }
      if (cfg.hideSlop && slopRes.length) {
        var text = (t.innerText || t.textContent || "").toLowerCase().slice(0, 1500);
        for (var j = 0; j < slopRes.length; j++) {
          if (slopRes[j].test(text)) { t.setAttribute("data-goosle-hide", "slop"); count("slop"); break; }
        }
      }
    }
  }

  /* -------- 3. backup for any ad that still starts -------- */
  var mutedByUs = false;
  function adBackup() {
    var player = document.querySelector("#movie_player, .html5-video-player");
    var video = document.querySelector("video");
    if (!player || !video) return;
    var adShowing = player.classList.contains("ad-showing") || player.classList.contains("ad-interrupting");
    if (adShowing) {
      if (!video.muted) { video.muted = true; mutedByUs = true; }
      var skip = document.querySelector(".ytp-skip-ad-button, .ytp-ad-skip-button, .ytp-ad-skip-button-modern, .ytp-ad-skip-button-slot button");
      if (skip) skip.click();
      if (isFinite(video.duration) && video.duration > 0 && video.currentTime < video.duration - 0.2) {
        video.currentTime = video.duration;
      }
      if (!video.__goosleAdCounted) { video.__goosleAdCounted = true; count("ads"); }
    } else {
      video.__goosleAdCounted = false;
      if (mutedByUs) { video.muted = false; mutedByUs = false; }
    }
  }

  /* -------- Shorts pages open as normal videos; home is your subscriptions -------- */
  var lastPath = "";
  function route() {
    if (location.pathname === lastPath) return;
    lastPath = location.pathname;
    if (cfg.hideShorts !== false && location.pathname.indexOf("/shorts/") === 0) {
      var id = location.pathname.split("/")[2];
      if (id) location.replace("/watch?v=" + id);
      return;
    }
    if (cfg.hideRecommendations !== false && (location.pathname === "/" || location.pathname === "")) {
      location.replace("/feed/subscriptions");
      return;
    }
    if (bridge) try { bridge.onPage(location.href); } catch (e) {}
  }

  /* -------- playback state for the notification and picture-in-picture -------- */
  function hookVideo() {
    var v = document.querySelector("video");
    if (!v || v.__goosleHooked) return;
    v.__goosleHooked = true;
    function send() {
      if (!bridge) return;
      var title = (document.title || "").replace(/ - YouTube$/, "");
      try { bridge.onPlayback(!v.paused && !v.ended, title); } catch (e) {}
    }
    ["play", "playing", "pause", "ended"].forEach(function (ev) { v.addEventListener(ev, send); });
  }

  window.__goosleMedia = function (cmd) {
    var v = document.querySelector("video");
    if (!v) return;
    if (cmd === "play") v.play();
    else if (cmd === "pause") v.pause();
    else if (cmd === "toggle") { if (v.paused) v.play(); else v.pause(); }
    else if (cmd === "back") v.currentTime = Math.max(0, v.currentTime - 10);
    else if (cmd === "forward") v.currentTime = Math.min(v.duration || 1e9, v.currentTime + 10);
  };
  window.__gooslePip = function (on) {
    document.documentElement.classList.toggle("goosle-pip", !!on);
  };
  window.__goosleIsPlaying = function () {
    var v = document.querySelector("video");
    return !!(v && !v.paused && !v.ended);
  };

  setInterval(adBackup, 250);
  setInterval(function () { route(); addStyle(); scanTiles(); hookVideo(); }, 500);
})();
