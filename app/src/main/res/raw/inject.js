(function () {
  if (window.__dbInjected) return;
  window.__dbInjected = true;
  var B = window.DB;
  if (!B) return;

  // ---------- 剧名提取：优先页面大标题，剔掉站点品牌/域名/通用词 ----------
  var SITE_WORD = /看剧|追剧|影视|影院|视频|剧场|在线观看|免费|高清|app|客户端|官网|首页|下载|登录/;
  function txtOf(sel) {
    try {
      var e = document.querySelector(sel);
      if (!e) return '';
      return (e.textContent || '').replace(/\s+/g, ' ').trim();
    } catch (e) { return ''; }
  }
  function stripEp(t) {
    return (t || '')
      .replace(/[\s\-_·]*(第\s*\d+\s*[集话期回]|EP?\s*\d+|全\s*\d+\s*集|更新至.*)$/i, '')
      .replace(/[\s\-_·]*(HD|高清|蓝光|超清|国语|粤语|完整版|在线观看|免费在线|高清在线).*$/i, '')
      .replace(/\s+/g, ' ').trim();
  }
  function metaContent(sel) {
    try {
      var m = document.querySelector(sel);
      return m && m.content ? m.content : '';
    } catch (e) { return ''; }
  }
  function jsonLdNames() {
    var out = [];
    try {
      var scripts = document.querySelectorAll('script[type="application/ld+json"]');
      for (var i = 0; i < scripts.length; i++) {
        var raw = (scripts[i].textContent || '').trim();
        if (!raw) continue;
        try {
          var o = JSON.parse(raw);
          var arr = Array.isArray(o) ? o : [o];
          for (var k = 0; k < arr.length; k++) {
            var n = arr[k] && (arr[k].name || arr[k].headline || arr[k].alternateName);
            if (n) out.push(n);
          }
        } catch (e) {}
      }
    } catch (e) {}
    return out;
  }
  function bestTitle() {
    var host = (location.hostname || '').replace(/^www\./, '');
    var brand = (host.split('.')[0] || '').toLowerCase();
    var cands = [];
    // 页面大标题优先（“遮天”这种）
    var sel = ['h1', 'h2', '.video-title', '.player-title', '.detail-title', '.vod-name', '.vod-title',
      '#videoTitle', '.v-title', '.episode-title', '.title h1', '.media-title', '.movie-title',
      '.book-title', '.detail-name', '.video-name', '[class*="vod-name"]', '[class*="detail-title"]',
      '[class*="video-title"]', '[class*="media-title"]', '[class*="detail-name"]', '[class*="film-name"]',
      '.detail h1', '.info h1', '.content h1'];
    for (var i = 0; i < sel.length; i++) {
      var t0 = txtOf(sel[i]);
      if (t0) cands.push(t0);
    }
    cands.push(metaContent('meta[property="og:title"],meta[name="og:title"]'));
    cands.push(metaContent('meta[name="title"]'));
    cands.push(metaContent('meta[itemprop="name"]'));
    cands = cands.concat(jsonLdNames());
    cands.push(document.title);
    for (var j = 0; j < cands.length; j++) {
      var raw = (cands[j] || '').replace(/\s+/g, ' ').trim();
      if (!raw) continue;
      var segs = raw.split(/\s*[-–—_|｜·]\s*/);
      for (var k = 0; k < segs.length; k++) {
        var seg = stripEp(segs[k].replace(/\s+/g, ' ').trim());
        if (seg.length < 2 || seg.length > 40) continue;
        if (seg.indexOf('.') >= 0) continue;              // KANJU.AI 之类域名
        if (/^[\w\s.\-]+$/.test(seg)) continue;            // 纯英文/域名式
        if (brand && seg.toLowerCase().indexOf(brand) >= 0) continue;
        if (SITE_WORD.test(seg) && seg.length <= 10) continue; // 看剧AI / 影视大全
        if (/^(首页|登录|注册|搜索|全部|更多|我的)$/.test(seg)) continue;
        return seg;
      }
    }
    return host;
  }
  window.__dbTitle = bestTitle;

  // 当前这一集的标签（第N集）
  window.__dbEpTag = function () {
    try {
      var body = (document.body ? document.body.innerText : '').slice(0, 30000);
      var m = body.match(/当前[：:\s]*第\s*(\d+)\s*[集话期]/);
      if (m) return '第' + m[1] + '集';
      var m2 = body.match(/正在播放[：:\s]*第\s*(\d+)\s*[集话期]/);
      if (m2) return '第' + m2[1] + '集';
    } catch (e) {}
    try {
      var on = document.querySelector('.episode-list .active,.ep-list .active,.play-list .active,'
        + '.ep-item.active,.act,.cur,[class*="episode"][class*="active"]');
      if (on) {
        var t = (on.textContent || '').replace(/\s+/g, ' ').trim();
        var m3 = t.match(/(\d{1,4})/);
        if (m3) return '第' + m3[1] + '集';
      }
    } catch (e) {}
    var m4 = (document.title || '').match(/第\s*(\d+)\s*[集话]/);
    if (m4) return '第' + m4[1] + '集';
    return '';
  };

  // 一共多少集：从“共208集 / 全208集 / 更新至194集”里读
  window.__dbEpTotal = function () {
    try {
      var body = (document.body ? document.body.innerText : '').slice(0, 40000);
      var m = body.match(/共\s*(\d{1,4})\s*[集话期]/);
      if (m) return parseInt(m[1], 10);
      var m2 = body.match(/全\s*(\d{1,4})\s*[集话期]/);
      if (m2) return parseInt(m2[1], 10);
      var m3 = body.match(/更新至\s*第?\s*(\d{1,4})\s*[集话期]/);
      if (m3) return parseInt(m3[1], 10);
    } catch (e) {}
    return 0;
  };

  // 按当前网址的规律生成整剧地址：/vodplay/123-1-1.html → 改最后一节
  function genByUrl(total) {
    var href = location.href, out = [], m, i;
    m = href.match(/^(.*-\d+-)(\d+)(\.s?html?)?(\?.*)?$/i);
    if (m) {
      for (i = 1; i <= total; i++) out.push({ t: '第' + i + '集', u: m[1] + i + (m[3] || '') });
      return out;
    }
    m = href.match(/^([^?]*\/)(\d+)(\.s?html?)(\?.*)?$/i);
    if (m) {
      for (i = 1; i <= total; i++) out.push({ t: '第' + i + '集', u: m[1] + i + m[3] });
      return out;
    }
    m = href.match(/([?&](?:ep|episode|e|index|ji|n|pid)=)(\d+)/i);
    if (m) {
      for (i = 1; i <= total; i++) {
        out.push({ t: '第' + i + '集', u: href.replace(m[0], m[1] + i) });
      }
      return out;
    }
    return [];
  }

  // 选集列表：页面上的选集链接 + 按网址规律补齐到总集数
  function urlPref(u) {
    try {
      return u.replace(/\d+(\.s?html?)?(\?.*)?$/i, '');
    } catch (e) { return u; }
  }

  window.__dbEpisodes = function () {
    var out = [], seen = {};
    var curPref = urlPref(location.href);
    var host = location.host;
    function num(t) {
      var m = (t || '').match(/(\d{1,4})/);
      return m ? parseInt(m[1], 10) : 9999;
    }
    function add(t, u) {
      if (!u) return;
      if (u.indexOf('javascript:') === 0 || u.indexOf('#') === 0) return;
      var abs;
      try { abs = new URL(u, location.href).href; } catch (e) { return; }
      if (abs.indexOf('http') !== 0) return;
      try { if (new URL(abs).host !== host) return; } catch (e) { return; }
      if (seen[abs]) return;
      var tv = (t || '').replace(/\s+/g, ' ').trim();
      // 只认“12”或“第12集”这种，排除推荐位的别的剧
      if (!/^第?\s*\d{1,4}\s*集?$/.test(tv) && !/^\d{1,4}$/.test(tv)) return;
      seen[abs] = 1;
      out.push({ t: (t || '').replace(/\s+/g, ' ').trim(), u: abs });
    }
    // 只保留“和当前页同一播放线路”的那一串（不同线路只差集数之前那一段）
    function sameLine(u) { return urlPref(u) === urlPref(location.href); }
    var as = document.querySelectorAll('a[href]');
    for (var i = 0; i < as.length; i++) {
      var a = as[i];
      var txt = (a.textContent || '').replace(/\s+/g, ' ').trim();
      if (!txt || txt.length > 20) continue;
      if (/^第\s*\d+\s*[集话期回]/.test(txt) || /^EP?\s*\d+$/i.test(txt) || /^\d{1,4}$/.test(txt)) {
        add(txt, a.getAttribute('href'));
      }
    }
    var total = window.__dbEpTotal();
    if (total > 1 && out.length < total) {
      var gen = genByUrl(total);
      if (gen.length > out.length) {
        out = gen;
      }
    }
    if (out.length < 2) {
      for (var j = 0; j < as.length; j++) {
        var h = as[j].getAttribute('href') || '';
        if (/(episode|play|vod|detail|\/e\/|\/v\/)[^?#]*?\d{1,4}/i.test(h)) {
          var t2 = (as[j].textContent || '').replace(/\s+/g, ' ').trim();
          if (t2 && t2.length <= 20) add(t2, h);
        }
      }
    }
    var same = out.filter(function (e) { return sameLine(e.u); });
    if (same.length >= 2 && same.length < out.length) out = same;
    out.sort(function (x, y) { return num(x.t) - num(y.t); });
    if (out.length > 300) out = out.slice(0, 300);
    return out;
  };


  // ---------- 播放线路名（1080P-官方Z 之类）----------
  window.__dbLines = {};
  function scanLines(txt) {
    if (!txt || txt.indexOf('m3u8') < 0) return;
    var t = txt.replace(/\\\//g, '/');
    var urlRe = /"(https?:\/\/[^"]*?m3u8[^"]*)"/g, m;
    var nameRe = /"(?:name|title|label|quality|tag|lineName|source|from)"\s*:\s*"([^"]{1,40})"/g;
    while ((m = urlRe.exec(t))) {
      var u = m[1], pos = m.index, best = '', bestD = 1e9;
      nameRe.lastIndex = 0;
      var n2;
      while ((n2 = nameRe.exec(t))) {
        var d = Math.abs(n2.index - pos);
        if (d < 400 && d < bestD) {
          bestD = d;
          best = n2[1];
        }
      }
      if (best && !window.__dbLines[u]) window.__dbLines[u] = best;
    }
  }
  window.__dbLineName = function (u) { return window.__dbLines[u] || ''; };

  // 页面里任何属性里的 m3u8（iframe 的播放器地址、data-* 等）
  function scanAttrs() {
    try {
      var els = document.querySelectorAll('iframe[src],iframe[data-src],video[src],[data-url],[data-src],[data-play]');
      for (var i = 0; i < els.length; i++) {
        var e = els[i];
        var attrs = ['src', 'data-src', 'data-url', 'data-play'];
        for (var j = 0; j < attrs.length; j++) {
          var v = e.getAttribute(attrs[j]);
          if (!v) continue;
          var dec = v;
          try { dec = decodeURIComponent(v); } catch (err) {}
          var mm = dec.match(/https?:\/\/[^\s"'&<>]+?\.m3u8[^\s"'<>]*/i)
            || dec.match(/[?&]url=(https?[^&"'\s]+)/i);
          if (mm) note(mm[1] || mm[0], true);
        }
      }
    } catch (e) {}
  }

  // SPA 站（如看剧AI）没有选集链接：直接点选集面板里的第 n 集
  window.__dbPlayEpisode = function (n) {
    var want = String(n);
    function hit(el) {
      if ((el.textContent || '').replace(/\s+/g, '') !== want) return false;
      try {
        el.click();
        return true;
      } catch (e) {
        return false;
      }
    }
    // 先找“一大排纯数字”的容器，那就是选集面板
    var all = document.querySelectorAll('div,ul,section');
    var bestBox = null, bestCnt = 0;
    for (var i = 0; i < all.length; i++) {
      var c = all[i], kids = c.children;
      if (!kids || kids.length < 5 || kids.length > 400) continue;
      var num = 0;
      for (var k = 0; k < kids.length; k++) {
        if (/^\d{1,4}$/.test((kids[k].textContent || '').trim())) num++;
      }
      if (num >= 5 && num > bestCnt) { bestCnt = num; bestBox = c; }
    }
    if (bestBox) {
      for (var j = 0; j < bestBox.children.length; j++) if (hit(bestBox.children[j])) return true;
    }
    var pool = document.querySelectorAll('button,a,li,div,span');
    for (var q = 0; q < pool.length; q++) {
      if (pool[q].children.length > 0) continue;
      if (hit(pool[q])) return true;
    }
    return false;
  };

  var wantRate = parseFloat(B.getRate()) || 1;

  function applyRate() {
    var list = document.querySelectorAll('video,audio');
    for (var i = 0; i < list.length; i++) {
      try {
        if (Math.abs(list[i].playbackRate - wantRate) > 0.01) list[i].playbackRate = wantRate;
      } catch (e) {}
    }
  }
  window.__dbSetRate = function (r) {
    wantRate = parseFloat(r) || 1;
    applyRate();
    try { B.toast('倍速 ' + wantRate + 'x'); } catch (e) {}
  };
  window.__dbGetRate = function () { return wantRate; };

  applyRate();
  document.addEventListener('loadedmetadata', applyRate, true);
  document.addEventListener('play', applyRate, true);
  document.addEventListener('ratechange', function (e) {
    var v = e.target;
    if (v && Math.abs(v.playbackRate - wantRate) > 0.01) {
      try { v.playbackRate = wantRate; } catch (err) {}
    }
  }, true);
  try {
    new MutationObserver(applyRate).observe(document.documentElement, { childList: true, subtree: true });
  } catch (e) {}

  // 进度上报
  var lastSaved = -999;
  setInterval(function () {
    var v = null;
    var vs = document.querySelectorAll('video');
    for (var i = 0; i < vs.length; i++) {
      if (vs[i].currentTime > 0 && vs[i].duration > 0) { v = vs[i]; break; }
    }
    if (!v || !v.duration || isNaN(v.duration)) return;
    var t = v.currentTime;
    if (Math.abs(t - lastSaved) >= 5) {
      lastSaved = t;
      var title = bestTitle();
      try { B.saveProgress(title, location.href, t, v.duration); } catch (e) {}
    }
  }, 5000);

  // 续播
  try {
    var r = 0;
    try { r = B.getResume(location.href) || 0; } catch (e) {}
    if (r > 15) {
      var tries = 0;
      var iv = setInterval(function () {
        tries++;
        var vs = document.querySelectorAll('video');
        for (var i = 0; i < vs.length; i++) {
          var v = vs[i];
          if (v.duration && v.duration > r + 20 && Math.abs(v.currentTime - r) > 5) {
            try { v.currentTime = r; } catch (e) {}
            clearInterval(iv);
            try { B.toast('已回到上次位置 ' + Math.floor(r / 60) + '分' + Math.floor(r % 60) + '秒'); } catch (e) {}
            return;
          }
        }
        if (tries > 40) clearInterval(iv);
      }, 800);
    }
  } catch (e) {}


  // 抓 fetch / XHR 里请求的流地址（hls.js、dash.js 之类用 blob 播放的站，靠这个才能拿到真地址）
  var sniff = [];
  window.__dbSniff = sniff;
  var BADEXT = /\.(css|js|png|jpe?g|webp|gif|svg|ico|woff2?|ttf|otf|eot|map|html?|json)(\?|#|$)/i;
  var HINT = /\.(m3u8|mp4|flv|mkv|m4s|webm|mov)(\?|#|$)|m3u8|playlist|master\.|\/vod|\/play|stream|getvideo|videoplay|\/media\//i;
  function note(u, force) {
    if (!u) return;
    u = String(u);
    if (u.indexOf('blob:') === 0 || u.indexOf('data:') === 0) return;
    var abs;
    try { abs = new URL(u, location.href).href; } catch (e) { return; }
    if (!force) {
      if (BADEXT.test(abs)) return;
      if (!HINT.test(abs)) return;
    }
    for (var i = 0; i < sniff.length; i++) if (sniff[i] === abs) return;
    sniff.push(abs);
    if (sniff.length > 60) sniff.shift();
  }
  // 从 JSON 响应里抠媒体地址：很多站（artplayer / 自建 API）流地址在接口返回的 JSON 里
  function scanText(txt) {
    if (!txt || txt.length > 3000000) return;
    var t = txt.replace(/\\\//g, '/');
    var re = /https?:\/\/[^\s"'<>\\)\\]+/g, m;
    while ((m = re.exec(t))) {
      var u = m[0];
      if (/\.(m3u8|mp4|flv|m4s|mov)(\?|#|$)/i.test(u) || /m3u8/i.test(u)) note(u, true);
    }
    var re2 = /["'](\/[^\s"'<>]+?\.(?:m3u8|mp4|flv|m4s)[^\s"'<>]*)["']/gi;
    while ((m = re2.exec(t))) note(m[1], true);
  }

  function mediaType(ct) {
    return /video\/|audio\/|mpegurl|octet-stream|mp2t/i.test(ct || '');
  }
  try {
    var _fetch = window.fetch;
    if (_fetch) {
      window.fetch = function (input, init) {
        var u = '';
        try { u = typeof input === 'string' ? input : (input && input.url); note(u); } catch (e) {}
        var pr = _fetch.apply(this, arguments);
        try {
          pr.then(function (r) {
            try {
              var ct = r.headers.get('content-type') || '';
              if (mediaType(ct)) note(r.url || u, true);
              else if (/json|text/i.test(ct) && r.clone) {
                r.clone().text().then(function (txt) { scanText(txt); scanLines(txt); scanEpisodes(txt); }, function () {});
              }
            } catch (e) {}
          }, function () {});
        } catch (e) {}
        return pr;
      };
    }
    var _open = XMLHttpRequest.prototype.open;
    XMLHttpRequest.prototype.open = function (m, u) {
      this.__dbUrl = u;
      try { note(u); } catch (e) {}
      return _open.apply(this, arguments);
    };
    var _send = XMLHttpRequest.prototype.send;
    XMLHttpRequest.prototype.send = function () {
      try {
        var self = this;
        self.addEventListener('load', function () {
          try {
            var ct = self.getResponseHeader('content-type') || '';
            if (mediaType(ct)) note(self.responseURL || self.__dbUrl, true);
            else if (/json|text/i.test(ct)) {
              try {
                if (!self.responseType || self.responseType === 'text') { scanText(self.responseText); scanLines(self.responseText); scanEpisodes(self.responseText); }
                else if (self.responseType === 'json' && self.response) scanText(JSON.stringify(self.response));
              } catch (e) {}
            }
          } catch (e) {}
        });
      } catch (e) {}
      return _send.apply(this, arguments);
    };
    // Worker 里发的请求主线程看不到：包一层，让 worker 把地址回传
    try {
      var _W = window.Worker;
      if (_W) {
        window.Worker = function (u, o) {
          var w = o ? new _W(u, o) : new _W(u);
          try {
            w.addEventListener('message', function (e) {
              var d = e && e.data;
              if (d && typeof d === 'object' && d.__dbm && d.u) note(d.u, true);
            });
          } catch (e) {}
          return w;
        };
      }
    } catch (e) {}


    // WebSocket 也可能把流地址推下来
    try {
      var _WS = window.WebSocket;
      if (_WS) {
        var WS = function (u, pr) {
          var w = pr ? new _WS(u, pr) : new _WS(u);
          try {
            w.addEventListener('message', function (e) {
              if (typeof e.data === 'string' && e.data.length < 500000) scanText(e.data);
            });
          } catch (e) {}
          return w;
        };
        WS.prototype = _WS.prototype;
        WS.CONNECTING = 0; WS.OPEN = 1; WS.CLOSING = 2; WS.CLOSED = 3;
        window.WebSocket = WS;
      }
    } catch (e) {}

    // 站点解析 JSON 后把地址交给播放器：盯 JSON.parse 是最稳的一层
    try {
      var _jp = JSON.parse;
      JSON.parse = function (txt) {
        var r = _jp.apply(this, arguments);
        try { if (typeof txt === 'string' && txt.length < 2000000) scanText(txt); } catch (e) {}
        return r;
      };
    } catch (e) {}

    // 资源表持续监听：比每次点下载才去翻更早拿到地址
    try {
      if (window.PerformanceObserver) {
        var po = new PerformanceObserver(function (list) {
          var es = list.getEntries();
          for (var i = 0; i < es.length; i++) note(es[i].name);
        });
        po.observe({ entryTypes: ['resource'] });
      }
    } catch (e) {}

    // video.load() / setAttribute('src') 也算一次取流
    try {
      var _load = HTMLMediaElement.prototype.load;
      HTMLMediaElement.prototype.load = function () {
        try { if (this.currentSrc) note(this.currentSrc, true); if (this.src) note(this.src, true); } catch (e) {}
        return _load.apply(this, arguments);
      };
      var _setAttr = Element.prototype.setAttribute;
      Element.prototype.setAttribute = function (k, v) {
        try {
          if ((k === 'src' || k === 'data-src') && this.tagName && /VIDEO|SOURCE/i.test(this.tagName)) note(v, true);
        } catch (e) {}
        return _setAttr.apply(this, arguments);
      };
    } catch (e) {}
    var _setSrc = Object.getOwnPropertyDescriptor(HTMLMediaElement.prototype, 'src');
    if (_setSrc && _setSrc.set) {
      Object.defineProperty(HTMLMediaElement.prototype, 'src', {
        set: function (v) { try { note(v, true); } catch (e) {} return _setSrc.set.call(this, v); },
        get: function () { return _setSrc.get.call(this); }
      });
    }
  } catch (e) {}

  function isMediaUrl(u) {
    if (!u) return false;
    var x = String(u);
    // 播放器封装页（xxx.html?url=...m3u8）不是视频本身
    if (/\.(html?|php)(\?|#|$)/i.test(x)) return false;
    if (/\.(js|css|json|png|jpe?g|gif|webp|svg|woff2?|ico)(\?|#|$)/i.test(x)) return false;
    if (/\.m3u8|\/m3u8|\.mp4|\.m4v|\.flv|\.ts(\?|#|$)|\.m4s/i.test(x)) return true;
    // 无扩展名的签名直链（字节 TOS/图床等）
    if (/(x-signature|x-expires|tos-cn|byteimg|bytetos)/i.test(x) && /video|play|stream|hls|media/i.test(x)) return true;
    return false;
  }

  // 当前真正在播的那条流
  // ---------- SPA 站的选集列表：读页面自己（已签名）的接口响应 ----------
  window.__dbStudioEps = [];
  function scanEpisodes(txt) {
    if (!txt || txt.indexOf('"episodes"') < 0) return;
    try {
      var o = JSON.parse(txt);
      var arr = (o && o.episodes) || (o && o.data && o.data.episodes) || null;
      if (!arr || !arr.length) return;
      var out = [];
      for (var i = 0; i < arr.length; i++) {
        var e = arr[i] || {};
        var tk = (typeof e.token === 'string' && e.token) || (typeof e.id === 'string' && e.id) || '';
        if (!tk) continue;
        if (tk.indexOf('av_') !== 0) tk = 'av_' + tk;
        var t = (e.title || '').replace(/\s+/g, '');
        if (!/^第?\s*\d{1,4}\s*集?$/.test(t)) t = String(e.number || (i + 1));
        out.push({ t: t, u: 'https://' + location.host + '/player/' + tk });
      }
      if (out.length >= 1) window.__dbStudioEps = out;
    } catch (e) {}
  }
  window.__dbStudioEpsGet = function () { return window.__dbStudioEps || []; };

  // 有些站换集后要真的开始播才会去请求流，主动推一把
  window.__dbKick = function () {
    var did = false;
    try {
      var vs = document.querySelectorAll('video');
      for (var i = 0; i < vs.length; i++) {
        try {
          vs[i].muted = true;
          var pr = vs[i].play();
          if (pr && pr.catch) pr.catch(function () {});
          did = true;
        } catch (e) {}
      }
      var bs = document.querySelectorAll('.vjs-big-play-button,[class*="bigplay"],[class*="play-btn"],[class*="playBtn"]');
      for (var j = 0; j < bs.length && j < 3; j++) {
        try {
          bs[j].click();
          did = true;
        } catch (e) {}
      }
    } catch (e) {}
    return did;
  };

  window.__dbNow = function () {
    try {
      var vs = document.querySelectorAll('video');
      for (var i = vs.length - 1; i >= 0; i--) {
        var v = vs[i];
        var s = v.currentSrc || v.src || '';
        if (isMediaUrl(s)) return s;
      }
    } catch (e) {}
    var arr = window.__dbSniff || [];
    for (var k = arr.length - 1; k >= 0; k--) if (isMediaUrl(arr[k])) return arr[k];
    return '';
  };

  // 媒体嗅探
  window.__dbCollect = function () {
    var out = [], seen = {};
    function add(u, n) {
      if (!u) return;
      u = String(u);
      if (u.indexOf('blob:') === 0 || u.indexOf('data:') === 0) return;
      var abs;
      try { abs = new URL(u, location.href).href; } catch (e) { return; }
      if (!isMediaUrl(abs)) return;
      if (seen[abs]) return; seen[abs] = 1;
      var line = window.__dbLines[abs] || '';
      out.push({ u: abs, n: (line || n || '').substring(0, 60) });
    }
    var vs = document.querySelectorAll('video,audio');
    for (var i = 0; i < vs.length; i++) { add(vs[i].currentSrc); add(vs[i].src); }
    var ss = document.querySelectorAll('source');
    for (var j = 0; j < ss.length; j++) add(ss[j].src);
    for (var q = sniff.length - 1; q >= 0; q--) add(sniff[q]);
    // 资源计时表里能拿到所有真实请求地址（有些站直接把 m3u8 塞给 video.src，不走 fetch）
    try {
      scanAttrs();
      var rs = performance.getEntriesByType('resource');
      for (var r2 = rs.length - 1; r2 >= 0 && rs.length - r2 < 400; r2--) add(rs[r2].name);
    } catch (e) {}
    var as = document.querySelectorAll('a[href]');
    for (var k = 0; k < as.length; k++) {
      var h = as[k].href || '';
      if (/\.(mp4|m3u8|flv|mkv|ts)(\?|#|$)/i.test(h)) add(h, (as[k].textContent || '').trim());
    }
    try { B.onMediaList(JSON.stringify(out)); } catch (e) {}
  };

  // ---------- 隐藏常见浮层广告 / 推广弹窗（不碰播放器与视频元素）----------
  var AD_KW = /广告|推广|赞助|特惠|优惠券|下载\s*APP|扫码|添加微信|博彩|娱乐城|棋牌|彩票|弹窗|advert|ad-banner|adbanner|sponsor|promo[-_ ]?ad|popup[-_ ]?ad|modal[-_ ]?ad|ads?ense|ad-placement|gg-banner|gg-box|tj-box|kefu|qrcode/i;
  // 按浮层文本内容识别的站外推广 / 下载引导（不误伤影片标题）
  var TEXT_KW = /下载\s*APP|下载\s*app|观看更清晰|下载地址|扫码关注|扫码下载|关注公众号|添加微信|加粉丝群|福利领取|VIP\s*会员|立即充值|点击下载|客户端下载|免费看|海量大片|联系客服/i;
  function clsIdOf(e) {
    var c = e && e.className;
    if (c && typeof c === 'object' && c.baseVal !== undefined) c = c.baseVal;
    return String(c || '') + ' ' + String(e.id || '');
  }
  function killAds() {
    try {
      var all = document.querySelectorAll('div,section,aside,iframe,ins,a,span,article');
      for (var i = 0; i < all.length && i < 400; i++) {
        var e = all[i];
        if (!e || !e.parentNode) continue;
        var tag = e.tagName || '';
        if (/VIDEO|SOURCE|CANVAS|AUDIO|PLAYER|VJS|ARTPLAYER|VIDEOJS/i.test(tag)) continue;
        var st = getComputedStyle(e);
        var pos = st.position;
        var w = e.offsetWidth || 0, h = e.offsetHeight || 0;
        var fixed = pos === 'fixed' || pos === 'absolute';
        var isFrame = /IFRAME|INS/i.test(tag);
        var key = clsIdOf(e);
        var byKey = AD_KW.test(key);
        var byText = false;
        if (!byKey && fixed && w > 120 && h > 50) {
          var t = (e.innerText || '').replace(/\s+/g, ' ').trim();
          if (t && t.length < 120 && TEXT_KW.test(t)) byText = true;
        }
        if (isFrame || ((byKey || byText) && (fixed || isFrame) && w > 120 && h > 50)) {
          e.style.display = 'none';
        }
      }
    } catch (e) {}
  }
  setInterval(killAds, 2500);
  killAds();
})();
