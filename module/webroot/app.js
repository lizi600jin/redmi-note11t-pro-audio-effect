/* ==========================================================================
 * Redmi Note 11T Pro (xaga) 音效 v1.0 — MOONDROP 风格中性灰声学调音台
 * ========================================================================== */
(function () {
  'use strict';

  var MOD_ID = 'xaga_spk_eq';
  var MAX_SLOTS = 16;
  var MAX_HISTORY = 30;
  var GAIN_MIN = -15, GAIN_MAX = 12;
  var GEQ_MIN = -12, GEQ_MAX = 12;
  var BIN_CANDIDATES = [
    '/data/adb/modules/' + MOD_ID + '/bin/spkeq',
    '/data/adb/modules_update/' + MOD_ID + '/bin/spkeq'
  ];

  var BUILTIN_PRESETS = [
    { id: 'dolby_plus', name: '杜比声场精校' },
    { id: 'bass',     name: '澎湃低音' },
    { id: 'balanced', name: '均衡自然' },
    { id: 'punch',    name: '高能饱满' },
    { id: 'vocal',    name: '清澈人声' }
  ];

  var FILTER_TYPES = [
    { id: 'PK', label: '峰值滤波器',     short: '峰值',     svg: 'M1 9.5 C3.8 9.5 4.8 2.5 7 2.5 C9.2 2.5 10.2 9.5 13 9.5' },
    { id: 'LP', label: '低通滤波器',     short: '低通',     svg: 'M1 3.5 L6.5 3.5 C9.5 3.5 11.2 6 12.8 10' },
    { id: 'HP', label: '高通滤波器',     short: '高通',     svg: 'M1.2 10 C2.8 6 4.5 3.5 7.5 3.5 L13 3.5' },
    { id: 'LS', label: '低频搁架滤波器', short: '低频搁架', svg: 'M1 3.5 L4.2 3.5 C6.5 3.5 7.5 9 9.8 9 L13 9' },
    { id: 'HS', label: '高频搁架滤波器', short: '高频搁架', svg: 'M1 9 L4.2 9 C6.5 9 7.5 3.5 9.8 3.5 L13 3.5' }
  ];

  /* Redmi Note 11T Pro (xaga) 官方 Android 14 杜比 DAP audio-optimizer-bands 曲线
   * 来源：/vendor/etc/dolby/dax-default.xml (speaker_landscape & speaker_portrait, raw/16 dB) */
  var STOCK_DOLBY = {
    dolby_land: {
      name: '原厂杜比 (横屏)',
      freqs: [47, 141, 234, 328, 469, 656, 844, 1031, 1313, 1688, 2250, 3000, 3750, 4688, 5813, 7125, 9000, 11250, 13875, 19688],
      L: [-11.00, -4.00, -1.56, -3.19, -8.50, -9.69, -7.44, -4.06, -2.00, -1.25, -2.13, -5.50, -10.19, -10.00, -1.19, 2.38, 3.00, 0.69, -2.25, -1.00],
      R: [-5.00, -2.00, -1.00, -1.69, -4.00, -6.69, -5.50, -4.25, -3.50, -3.75, -5.50, -12.75, -12.19, -13.69, -6.19, -1.75, -2.94, -6.56, -3.63, -2.00]
    },
    dolby_port: {
      name: '原厂杜比 (竖屏)',
      freqs: [47, 141, 234, 328, 469, 656, 844, 1031, 1313, 1688, 2250, 3000, 3750, 4688, 5813, 7125, 9000, 11250, 13875, 19688],
      L: [0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0],
      R: [0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0]
    }
  };

  var MOCK_APPS = [
    { p: 'com.netease.cloudmusic',   n: '网易云音乐',   s: false },
    { p: 'com.tencent.qqmusic',      n: 'QQ音乐',       s: false },
    { p: 'com.dragon.read',          n: '番茄免费小说', s: false },
    { p: 'tv.danmaku.bili',          n: '哔哩哔哩',     s: false },
    { p: 'com.ss.android.ugc.aweme', n: '抖音',         s: false },
    { p: 'com.tencent.tmgp.pubgmhd', n: '和平精英',     s: false },
    { p: 'com.heytap.music',         n: '音乐',         s: true }
  ];

  var GEQ_FREQS = [32, 64, 125, 190, 315, 500, 750, 1000, 2000, 4000, 8000, 16000];
  var GEQ_LABELS = ['32', '64', '125', '190', '315', '500', '750', '1k', '2k', '4k', '8k', '16k'];

  var PRESET_BLUEPRINTS = {
    dolby_plus: [
      { f: 165,   g:  2.5, q: 1.05, t: 'PK', on: true },
      { f: 450,   g: -1.2, q: 1.40, t: 'PK', on: true },
      { f: 2200,  g:  1.4, q: 1.30, t: 'PK', on: true },
      { f: 10000, g:  1.8, q: 1.20, t: 'HS', on: true }
    ],
    bass: [
      { f: 135,   g:  5.5, q: 0.95, t: 'PK', on: true },
      { f: 230,   g:  3.5, q: 1.15, t: 'PK', on: true },
      { f: 520,   g: -2.5, q: 1.35, t: 'PK', on: true },
      { f: 4500,  g: -1.8, q: 1.40, t: 'PK', on: true },
      { f: 9500,  g: -2.2, q: 1.10, t: 'HS', on: true }
    ],
    balanced: [
      { f: 180,   g:  0.4, q: 1.10, t: 'PK', on: true },
      { f: 420,   g: -0.4, q: 1.40, t: 'PK', on: true }
    ],
    punch: [
      { f: 160,   g:  4.2, q: 1.00, t: 'PK', on: true },
      { f: 750,   g: -2.8, q: 1.25, t: 'PK', on: true },
      { f: 1400,  g: -1.8, q: 1.35, t: 'PK', on: true },
      { f: 5200,  g:  2.8, q: 1.45, t: 'PK', on: true },
      { f: 10000, g:  3.8, q: 1.20, t: 'HS', on: true }
    ],
    vocal: [
      { f: 150,   g: -3.0, q: 1.05, t: 'PK', on: true },
      { f: 380,   g: -2.2, q: 1.30, t: 'PK', on: true },
      { f: 1600,  g:  3.2, q: 1.20, t: 'PK', on: true },
      { f: 2800,  g:  3.8, q: 1.35, t: 'PK', on: true },
      { f: 6500,  g: -2.5, q: 1.80, t: 'PK', on: true },
      { f: 11000, g: -3.0, q: 1.15, t: 'HS', on: true }
    ]
  };

  var state = {
    bin: null,
    bridgeName: null,
    bridgeForm: null,
    data: null,
    preset: 'dolby_plus',
    hpPreset: 'hp_custom',
    hpConfText: '',
    benchScene: 'spk', // 'spk' = 外放调音台 | 'hp' = 耳机纯净 EQ 调音台
    benchSceneInited: false,
    abComparing: false,
    wbTab: 'peq',

    /* 对照曲线与图例显示 */
    refCurve: 'dolby_land', // 'dolby_land' | 'dolby_port' | 'flat' | 'none'
    showRef: true,
    showRefBot: true,
    showBot: true,
    stackView: false,     // true = 显示原厂 + 当前音效串联总电域响应
    legendVisible: true,

    /* 自定义多槽位 */
    slots: [],
    previewSlotSeq: 0,
    legacyConf: '',
    nodes: [],
    selIdx: 0,
    loadedSlotKey: null,
    editingCustom: false,
    justSavedUntil: 0,
    draggingIdx: -1,
    faderDragging: false,
    saveTimer: null,
    delSlotPendingId: null,
    delSlotTimer: null,

    /* 撤销 / 重做栈 */
    undoStack: [],
    redoStack: [],

    /* 滤波器浮动下拉菜单 */
    menuBandIdx: -1,

    /* 槽位弹窗 */
    slotModalMode: 'create',
    slotModalTargetId: null,
    slotModalTpl: 'flat',

    /* 应用专属音效 */
    appAuto: true,
    appRules: [],
    appsList: null,
    appsLoading: false,
    showSysApps: false,
    pickedApp: null,

    /* 硬件 PA 确认与轮询防抖 */
    paPendingTier: null,
    paConfirmTimer: null,
    pollTimer: null,
    holdPollUntil: 0
  };

  function $(id) { return document.getElementById(id); }

  function filterMeta(id) {
    for (var i = 0; i < FILTER_TYPES.length; i++) {
      if (FILTER_TYPES[i].id === id) return FILTER_TYPES[i];
    }
    return FILTER_TYPES[0];
  }

  function makeFilterSvg(id) {
    var meta = filterMeta(id);
    var ns = 'http://www.w3.org/2000/svg';
    var svg = document.createElementNS(ns, 'svg');
    svg.setAttribute('viewBox', '0 0 14 12');
    svg.setAttribute('class', 'ft-ico');
    var path = document.createElementNS(ns, 'path');
    path.setAttribute('d', meta.svg);
    svg.appendChild(path);
    return svg;
  }

  function isSlotPreset(p) { return typeof p === 'string' && p.indexOf('slot:') === 0 && p.length > 5; }
  function isCustomPreset(p) { return p === 'custom' || p === 'hp_custom' || isSlotPreset(p); }
  function activeBenchPreset() { return state.benchScene === 'hp' ? state.hpPreset : state.preset; }
  function slotIdOf(p) { return isSlotPreset(p) ? p.slice(5) : null; }
  function findSlot(id) {
    for (var i = 0; i < state.slots.length; i++) {
      if (state.slots[i].id === id) return state.slots[i];
    }
    return null;
  }
  function getPresetLabel(p) {
    if (p === 'bypass') return '原厂直出';
    if (p === 'custom') return '经典自定义';
    if (p === 'hp_custom') return '耳机独立槽';
    for (var i = 0; i < BUILTIN_PRESETS.length; i++) {
      if (BUILTIN_PRESETS[i].id === p) return BUILTIN_PRESETS[i].name;
    }
    if (isSlotPreset(p)) {
      var s = findSlot(slotIdOf(p));
      return s ? s.name : ('自定义 ' + slotIdOf(p));
    }
    return p || '杜比声场精校';
  }
  function frameLabel(fm) {
    if (fm === 10) return '低延迟';
    if (fm === 40) return '高解析';
    if (fm === 20) return '均衡';
    return '';
  }
  function mbcModeLabel(m) {
    if (m === 'night') return '夜间均衡';
    if (m === 'cinema') return '影院对白';
    if (m === 'standard') return '标准';
    return '';
  }
  function fmtBalance(val, isLand) {
    var n = Number(val || 0);
    if (Math.abs(n) < 0.05) return '居中';
    var side = isLand ? (n > 0 ? '左 +' : '右 +') : (n > 0 ? '上 +' : '下 +');
    return side + Math.abs(n).toFixed(1) + ' dB';
  }
  function avatarChar(label) {
    var s = String(label || '?').trim();
    if (!s) return '?';
    return String.fromCodePoint(s.codePointAt(0)).toUpperCase();
  }
  function showToast(msg, cls) {
    var el = $('toast');
    el.textContent = msg;
    el.className = 'toast' + (cls ? ' ' + cls : '');
    clearTimeout(el._t);
    el._t = setTimeout(function () { el.classList.add('hidden'); }, 3000);
  }

  /* ========================================================= 主题与参考曲线偏好 */
  function initPrefs() {
    var savedTheme = null, savedRef = null, savedStack = null, savedLegend = null;
    try {
      savedTheme = localStorage.getItem('spkeq_theme');
      savedRef = localStorage.getItem('spkeq_ref_curve');
      savedStack = localStorage.getItem('spkeq_stack_view');
      savedLegend = localStorage.getItem('spkeq_legend_show');
    } catch (_) {}
    if (!savedTheme) {
      savedTheme = (window.matchMedia && window.matchMedia('(prefers-color-scheme: light)').matches) ? 'light' : 'dark';
    }
    if (savedRef && ['dolby_land', 'dolby_port', 'flat', 'none'].indexOf(savedRef) >= 0) {
      state.refCurve = savedRef;
    }
    if (savedStack === '1') state.stackView = true;
    if (savedLegend === '0') state.legendVisible = false;
    $('selRefCurve').value = state.refCurve;
    applyTheme(savedTheme);
  }

  function applyTheme(t) {
    document.documentElement.setAttribute('data-theme', t);
    $('btnTheme').textContent = t === 'dark' ? '☀' : '☾';
    try { localStorage.setItem('spkeq_theme', t); } catch (_) {}
    drawCanvas();
  }

  /* ========================================================= 撤销 / 重做 */
  function cloneNodes(list) {
    return (list || []).map(function (n) {
      return { f: n.f, g: n.g, q: n.q, t: n.t || 'PK', on: n.on !== false };
    });
  }
  function resetHistory() {
    state.undoStack = [];
    state.redoStack = [];
    syncUndoButtons();
  }
  function pushHistory() {
    var snap = JSON.stringify(state.nodes);
    if (state.undoStack.length && state.undoStack[state.undoStack.length - 1] === snap) return;
    state.undoStack.push(snap);
    if (state.undoStack.length > MAX_HISTORY) state.undoStack.shift();
    state.redoStack = [];
    syncUndoButtons();
  }
  function doUndo() {
    if (!state.undoStack.length) return;
    state.redoStack.push(JSON.stringify(state.nodes));
    state.nodes = JSON.parse(state.undoStack.pop());
    if (state.selIdx >= state.nodes.length) state.selIdx = Math.max(0, state.nodes.length - 1);
    syncUndoButtons();
    renderWorkbench();
    drawCanvas();
    saveNodesNow();
  }
  function doRedo() {
    if (!state.redoStack.length) return;
    state.undoStack.push(JSON.stringify(state.nodes));
    state.nodes = JSON.parse(state.redoStack.pop());
    if (state.selIdx >= state.nodes.length) state.selIdx = Math.max(0, state.nodes.length - 1);
    syncUndoButtons();
    renderWorkbench();
    drawCanvas();
    saveNodesNow();
  }
  function syncUndoButtons() {
    $('btnUndo').disabled = state.undoStack.length === 0;
    $('btnRedo').disabled = state.redoStack.length === 0;
  }

  /* ========================================================= Root 桥接 */
  function findBridgeObj() {
    var names = ['ksu', 'KsuBridge', 'apatch', 'mmrl'];
    for (var i = 0; i < names.length; i++) {
      var o = window[names[i]];
      if (o && typeof o.exec === 'function') return { name: names[i], obj: o };
    }
    return null;
  }

  var cbSeq = 0;
  function rawExec(cmd, form, bridgeObj, timeoutMs) {
    return new Promise(function (resolve) {
      var settled = false;
      function finish(code, stdout, stderr) {
        if (settled) return;
        settled = true;
        resolve({ code: Number(code || 0), stdout: String(stdout || ''), stderr: String(stderr || '') });
      }
      var timer = setTimeout(function () { finish(-99, '', 'timeout'); }, timeoutMs || 6000);
      function done(code, out, err) {
        clearTimeout(timer);
        if (typeof code === 'object' && code !== null) {
          finish(code.errno != null ? code.errno : code.code, code.stdout || code.out, code.stderr || code.err);
        } else {
          finish(code, out, err);
        }
      }
      try {
        if (form === 'name3-json') {
          var cbName = '__spkeq_cb_' + (++cbSeq) + '_' + Date.now();
          window[cbName] = function (c, o, e) {
            try { delete window[cbName]; } catch (_) {}
            done(c, o, e);
          };
          bridgeObj.exec(cmd, '{"cwd":"/"}', cbName);
        } else if (form === 'fn3-json') {
          bridgeObj.exec(cmd, '{"cwd":"/"}', done);
        } else if (form === 'fn2') {
          bridgeObj.exec(cmd, done);
        } else if (form === 'obj3') {
          bridgeObj.exec(cmd, { cwd: '/' }, done);
        } else {
          var r = bridgeObj.exec(cmd);
          if (r && typeof r.then === 'function') r.then(done, function (e) { done(-1, '', String(e)); });
          else if (typeof r === 'string') done(0, r, '');
        }
      } catch (e) {
        clearTimeout(timer);
        finish(-1, '', String(e));
      }
    });
  }

  async function initBridge() {
    var b = findBridgeObj();
    if (!b) {
      $('bridgeInfo').textContent = '预览模式（未检测到 KernelSU / APatch Root 桥接）';
      $('statusSub').textContent = '本地预览 · 可直接体验曲线与调音台';
      return false;
    }
    var forms = ['name3-json', 'fn3-json', 'fn2', 'obj3', 'direct'];
    for (var i = 0; i < forms.length; i++) {
      var res = await rawExec('echo SPKEQ_OK', forms[i], b.obj, 5000);
      if (res.code === 0 && res.stdout.indexOf('SPKEQ_OK') >= 0) {
        state.bridgeName = b.name;
        state.bridgeForm = forms[i];
        break;
      }
    }
    if (!state.bridgeForm) {
      $('bridgeInfo').textContent = 'Root 桥接握手失败';
      return false;
    }
    var probeCmd = 'for p in ' + BIN_CANDIDATES.join(' ') + '; do [ -x "$p" ] && echo "$p" && break; done';
    var pr = await execShell(probeCmd);
    var p = pr.stdout.trim().split('\n')[0];
    if (p) state.bin = p;
    $('bridgeInfo').textContent = '已连接 ' + state.bridgeName + ' (' + state.bridgeForm + ')';
    return !!state.bin;
  }

  function execShell(cmd, timeoutMs) {
    var b = findBridgeObj();
    if (!b || !state.bridgeForm) return Promise.resolve({ code: -1, stdout: '', stderr: 'no bridge' });
    return rawExec(cmd, state.bridgeForm, b.obj, timeoutMs);
  }
  function spkeq(args, timeoutMs) {
    if (!state.bin) return Promise.resolve({ code: -1, stdout: '', stderr: 'preview' });
    return execShell('sh "' + state.bin + '" ' + args, timeoutMs);
  }
  function toBase64(str) {
    var bytes = new TextEncoder().encode(str);
    var bin = '';
    for (var i = 0; i < bytes.length; i++) bin += String.fromCharCode(bytes[i]);
    return btoa(bin);
  }

  /* ========================================================= Biquad 原厂参考曲线求值 */
  function evalBiquadChainDb(chain, f) {
    var w = 2 * Math.PI * f / 48000;
    var c1 = Math.cos(w), s1 = -Math.sin(w);
    var c2 = Math.cos(2 * w), s2 = -Math.sin(2 * w);
    var mag2 = 1.0;
    for (var i = 0; i < chain.length; i++) {
      var b = chain[i];
      var nr = b[0] + b[1] * c1 + b[2] * c2;
      var ni = b[1] * s1 + b[2] * s2;
      var dr = 1.0 + b[3] * c1 + b[4] * c2;
      var di = b[3] * s1 + b[4] * s2;
      var num = nr * nr + ni * ni;
      var den = dr * dr + di * di;
      mag2 *= num / Math.max(den, 1e-24);
    }
    return 10 * Math.log10(Math.max(mag2, 1e-18));
  }

  function evalStockDb(mode, f, which) {
    var entry = STOCK_DOLBY[mode];
    if (!entry) return 0;
    if (which === 'top') return interpSample(entry.freqs, entry.L, f);
    if (which === 'bot') return interpSample(entry.freqs, entry.R, f);
    return 0.5 * (interpSample(entry.freqs, entry.L, f) + interpSample(entry.freqs, entry.R, f));
  }

  var stockGridCache = {};
  var DENSE_STEPS = 200;
  function getDenseFreqs() {
    if (!stockGridCache._f) {
      var arr = new Float64Array(DENSE_STEPS + 1);
      for (var i = 0; i <= DENSE_STEPS; i++) {
        arr[i] = Math.pow(10, LOG_MIN + (i / DENSE_STEPS) * (LOG_MAX - LOG_MIN));
      }
      stockGridCache._f = arr;
    }
    return stockGridCache._f;
  }
  function getStockDense(mode, which) {
    var key = mode + '_' + (which || 'avg');
    if (!stockGridCache[key]) {
      var fs = getDenseFreqs();
      var out = new Float64Array(fs.length);
      for (var i = 0; i < fs.length; i++) out[i] = evalStockDb(mode, fs[i], which);
      stockGridCache[key] = out;
    }
    return stockGridCache[key];
  }

  /* ========================================================= PEQ 数学求值（与 Java 引擎一致） */
  function evalSingleNode(n, f) {
    if (n.on === false) return 0;
    var fs = Math.max(f, 1);
    var fc = Math.max(n.f, 15);
    var q = Math.max(0.3, n.q || 1.4);
    var t = n.t || 'PK';
    if (t === 'PK') {
      if (Math.abs(n.g) < 1e-4) return 0;
      var x = q * (fs / fc - fc / fs);
      return n.g / (1 + x * x);
    }
    if (t === 'LS') {
      if (Math.abs(n.g) < 1e-4) return 0;
      var uL = (Math.log(fc / fs) / Math.LN2) * q * 2;
      return n.g * 0.5 * (1 + Math.tanh(uL));
    }
    if (t === 'HS') {
      if (Math.abs(n.g) < 1e-4) return 0;
      var uH = (Math.log(fs / fc) / Math.LN2) * q * 2;
      return n.g * 0.5 * (1 + Math.tanh(uH));
    }
    if (t === 'HP') {
      var r = fc / fs, r4 = r * r; r4 *= r4;
      return Math.max(-24, 20 * Math.log10(1 / Math.sqrt(1 + r4) + 1e-12));
    }
    if (t === 'LP') {
      var r2 = fs / fc, r4p = r2 * r2; r4p *= r4p;
      return Math.max(-24, 20 * Math.log10(1 / Math.sqrt(1 + r4p) + 1e-12));
    }
    return 0;
  }

  function evalAllNodes(nodes, f) {
    var sum = 0;
    for (var i = 0; i < nodes.length; i++) sum += evalSingleNode(nodes[i], f);
    return Math.max(-24, Math.min(15, sum));
  }

  /* 支持解析：#OFF 禁用行 / 水月雨 APO / AutoEQ / 原生 freq:gain[:Q[:type]] */
  function parseEqText(txt) {
    var out = [];
    var lines = String(txt || '').split('\n');
    for (var i = 0; i < lines.length; i++) {
      var ln = lines[i].trim();
      if (!ln) continue;

      var isMutedLine = false;
      if (ln.indexOf('#OFF ') === 0 || ln.indexOf('#OFF\t') === 0) {
        isMutedLine = true;
        ln = ln.slice(5).trim();
      } else if (ln.charAt(0) === '#') {
        continue;
      }

      var m = ln.match(/Filter\s+\d+\s*:\s*(ON|OFF)\s+(PK|LSC|LS|HSC|HS|HP|LP)\s+Fc\s+([\d.]+)\s*Hz(?:\s+Gain\s+([-\d.]+)\s*dB)?(?:\s+Q\s+([\d.]+))?/i);
      if (m) {
        var ty = m[2].toUpperCase();
        if (ty === 'LSC') ty = 'LS';
        if (ty === 'HSC') ty = 'HS';
        out.push({
          f: Math.max(20, Math.min(20000, Math.round(parseFloat(m[3])))),
          g: Math.max(GAIN_MIN, Math.min(GAIN_MAX, parseFloat(m[4] || '0'))),
          q: Math.max(0.3, Math.min(10, parseFloat(m[5] || '1.4'))),
          t: ty,
          on: !isMutedLine && m[1].toUpperCase() === 'ON'
        });
        continue;
      }

      var parts = ln.split(':');
      if (parts.length >= 2) {
        var f = parseFloat(parts[0].trim());
        var g = parseFloat(parts[1].trim());
        if (!isFinite(f) || !isFinite(g) || f < 15 || f > 24000) continue;
        var q = parts.length >= 3 && parts[2].trim() ? parseFloat(parts[2].trim()) : 1.4;
        var t = parts.length >= 4 && parts[3].trim() ? parts[3].trim().toUpperCase() : 'PK';
        if (['PK', 'LS', 'HS', 'HP', 'LP'].indexOf(t) < 0) t = 'PK';
        out.push({
          f: Math.max(20, Math.min(20000, Math.round(f))),
          g: Math.max(GAIN_MIN, Math.min(GAIN_MAX, g)),
          q: Math.max(0.3, Math.min(10, isFinite(q) ? q : 1.4)),
          t: t,
          on: !isMutedLine
        });
      }
    }
    return out.slice(0, 20);
  }

  function serializeNodesConf(nodes) {
    return nodes.map(function (n) {
      var prefix = (n.on === false) ? '#OFF ' : '';
      return prefix + Math.round(n.f) + ':' + Number(n.g).toFixed(1) + ':' + Number(n.q).toFixed(2) + ':' + (n.t || 'PK');
    }).join('\n') + '\n';
  }

  function serializeNodesApo(nodes) {
    return nodes.map(function (n, idx) {
      return 'Filter ' + (idx + 1) + ': ' + (n.on === false ? 'OFF ' : 'ON ')
        + (n.t || 'PK') + ' Fc ' + Math.round(n.f)
        + ' Hz Gain ' + Number(n.g).toFixed(1) + ' dB Q ' + Number(n.q).toFixed(2);
    }).join('\n');
  }

  function cloneBlueprint(name) {
    if (name === 'flat') return make12BandFlat();
    return cloneNodes(PRESET_BLUEPRINTS[name] || PRESET_BLUEPRINTS.dolby_plus);
  }

  function make12BandFlat() {
    return GEQ_FREQS.map(function (f) { return { f: f, g: 0, q: 1.4, t: 'PK', on: true }; });
  }

  function fmtFreq(f) {
    if (f >= 1000) return (f / 1000).toFixed(f >= 10000 ? 1 : 2).replace(/\.?0+$/, '') + 'k';
    return Math.round(f) + '';
  }

  function freqStepFor(f) {
    if (f < 100) return 1;
    if (f < 500) return 5;
    if (f < 2000) return 10;
    if (f < 8000) return 50;
    return 100;
  }

  function parseRawCurveText(txt) {
    var pts = [];
    var hasPeq = false;
    var meta = { preamp: 0, bal: 0, limiter: null, mbcCount: 0 };
    var lines = String(txt || '').split('\n');
    for (var i = 0; i < lines.length; i++) {
      var ln = lines[i].trim();
      if (!ln) continue;
      if (ln.indexOf('#@') === 0) {
        var kv = ln.slice(2).trim().split(/\s+/);
        if (kv.length >= 2) {
          var k = kv[0].toLowerCase();
          if (k === 'preamp' || k === 'loudness') meta.preamp = parseFloat(kv[1]) || 0;
          else if (k === 'bal' || k === 'balance') meta.bal = parseFloat(kv[1]) || 0;
          else if (k === 'limiter') meta.limiter = kv.slice(1).join(' ');
          else if (k === 'mbc') meta.mbcCount++;
        }
        continue;
      }
      if (ln.charAt(0) === '#') continue;
      if (/^Filter\s+\d+\s*:/i.test(ln)) { hasPeq = true; break; }
      var parts = ln.split(':');
      if (parts.length >= 3 && parts[2].trim()) { hasPeq = true; break; }
      if (parts.length >= 2) {
        var f = parseFloat(parts[0].trim());
        var g = parseFloat(parts[1].trim());
        if (isFinite(f) && isFinite(g) && f >= 15 && f <= 24000) {
          pts.push({ f: f, g: Math.max(-24, Math.min(15, g)) });
        }
      }
    }
    if (hasPeq || pts.length < 21) return null;
    pts.sort(function (a, b) { return a.f - b.f; });
    return { pts: pts.slice(0, 256), meta: meta };
  }

  function loadNodesForPreset(presetKey, force) {
    if (!isCustomPreset(presetKey)) return;
    if (!force && state.loadedSlotKey === presetKey && (state.nodes.length > 0 || (state.rawCurve && state.rawCurve.length > 0))) return;
    var raw = '';
    if (isSlotPreset(presetKey)) {
      var s = findSlot(slotIdOf(presetKey));
      raw = s ? (s.conf || '') : '';
    } else if (presetKey === 'hp_custom') {
      raw = state.hpConfText || '';
    } else {
      raw = state.legacyConf || '';
    }
    var rawParsed = parseRawCurveText(raw);
    if (rawParsed) {
      state.isRawCurve = true;
      state.rawCurve = rawParsed.pts;
      state.rawCurveMeta = rawParsed.meta;
      state.nodes = [];
      state.editingCustom = false;
    } else {
      state.isRawCurve = false;
      state.rawCurve = [];
      state.rawCurveMeta = null;
      var parsed = parseEqText(raw);
      state.nodes = parsed.length ? parsed : make12BandFlat();
    }
    state.selIdx = 0;
    state.loadedSlotKey = presetKey;
    resetHistory();
  }

  /* 与 DynEqService.computeDsp 严格一致的实时预设净频响求值（方案 A：切预设 0ms 无跳变直出双扬曲线） */
  function dspBell(f, fc, g, q) {
    var fs = Math.max(f, 1);
    var x = q * (fs / fc - fc / fs);
    return g / (1 + x * x);
  }
  function dspHighShelf(f, fc, g, slope) {
    var u = (Math.log(Math.max(f, 1) / fc) / Math.LN2) * slope * 2;
    return g * 0.5 * (1 + Math.tanh(u));
  }
  function dspHpf4(f, fc) {
    if (fc <= 1) return 0;
    if (f < 1) return -24;
    var r = fc / f, r8 = r * r; r8 *= r8; r8 *= r8;
    return Math.max(-24, 20 * Math.log10(1 / Math.sqrt(1 + r8) + 1e-12));
  }
  function dspUnitHpf(hpfFc, speakerMode) {
    if (hpfFc <= 1) return 0;
    return (speakerMode === 1) ? Math.max(230, hpfFc + 120) : hpfFc;
  }
  function dspPreEqDb(f, speakerMode, hpfFc, preset, isLandscape) {
    var fc = dspUnitHpf(hpfFc, speakerMode);
    var g = dspHpf4(f, fc);
    if (speakerMode === 1) {
      var v1 = g + dspBell(f, 600, 2.8, 1.05) + dspBell(f, 1120, 4.2, 1.15)
        + dspBell(f, 2550, 1.5, 1.80) + dspBell(f, 3180, -5.2, 2.60)
        + dspBell(f, 5200, 3.2, 1.35) + dspBell(f, 9200, 4.4, 1.25)
        + dspBell(f, 15200, -3.4, 2.00);
      if (!isLandscape) v1 += dspBell(f, 650, -3.5, 1.10) + dspBell(f, 4100, -4.5, 1.15);
      return v1;
    }
    if (speakerMode === 2) {
      var v2 = g + dspBell(f, 580, 2.4, 1.10) + dspBell(f, 1150, -1.8, 1.20)
        + dspBell(f, 2950, 2.0, 1.60) + dspBell(f, 6300, -1.8, 1.80)
        + dspBell(f, 9800, -2.0, 1.50);
      if (!isLandscape) v2 += dspBell(f, 680, -2.5, 1.15) + dspBell(f, 3800, -5.5, 1.05);
      return v2;
    }
    var v0 = g + dspBell(f, 590, 2.6, 1.08) + dspBell(f, 1135, 1.2, 1.18)
      + dspBell(f, 3100, -1.6, 2.10) + dspBell(f, 5750, 0.7, 1.55)
      + dspBell(f, 9500, 1.2, 1.35);
    if (!isLandscape) v0 += dspBell(f, 665, -3.0, 1.12) + dspBell(f, 3950, -5.0, 1.10);
    return v0;
  }
  function dspPostEqDb(f, preset) {
    if (preset === 'bass') {
      return dspBell(f, 135, 5.5, 0.95) + dspBell(f, 230, 3.5, 1.15) + dspBell(f, 520, -2.5, 1.35)
        + dspBell(f, 4500, -1.8, 1.40) + dspHighShelf(f, 9500, -2.2, 1.10);
    }
    if (preset === 'balanced') {
      return dspBell(f, 180, 0.4, 1.10) + dspBell(f, 420, -0.4, 1.40);
    }
    if (preset === 'punch') {
      return dspBell(f, 160, 4.2, 1.00) + dspBell(f, 750, -2.8, 1.25) + dspBell(f, 1400, -1.8, 1.35)
        + dspBell(f, 5200, 2.8, 1.45) + dspHighShelf(f, 10000, 3.8, 1.20);
    }
    if (preset === 'vocal') {
      return dspBell(f, 150, -3.0, 1.05) + dspBell(f, 380, -2.2, 1.30) + dspBell(f, 1600, 3.2, 1.20)
        + dspBell(f, 2800, 3.8, 1.35) + dspBell(f, 6500, -2.5, 1.80) + dspHighShelf(f, 11000, -3.0, 1.15);
    }
    return dspBell(f, 165, 2.5, 1.05) + dspBell(f, 450, -1.2, 1.40) + dspBell(f, 2200, 1.4, 1.30)
      + dspHighShelf(f, 10000, 1.8, 1.20);
  }
  function dspHiVolProtectDb(f, speakerMode, preset, hiF) {
    if (hiF <= 0) return 0;
    var isBass = (preset === 'bass');
    var isPunch = (preset === 'punch');
    if (speakerMode === 1) {
      var hfTop = isPunch ? -2.8 : (isBass ? -1.2 : -2.0);
      return hiF * dspBell(f, 9200, hfTop, 1.15);
    }
    if (speakerMode === 2) {
      var lfBot = isBass
        ? (dspBell(f, 145, -3.8, 1.00) + dspBell(f, 230, -1.2, 1.20))
        : dspBell(f, 175, -2.4, 1.10);
      var hfBot = isPunch ? -1.2 : -0.8;
      return hiF * (lfBot + dspBell(f, 8500, hfBot, 1.30));
    }
    var lfSym = isBass
      ? (dspBell(f, 145, -3.8, 1.00) + dspBell(f, 230, -1.2, 1.20))
      : dspBell(f, 175, -2.4, 1.10);
    var hfSym = isPunch ? -2.0 : (isBass ? -1.0 : -1.4);
    return hiF * (lfSym + dspBell(f, 8900, hfSym, 1.20));
  }
  function evalPresetNetDb(preset, f, speakerMode, st) {
    var s = st || {};
    var maxVol = (s.maxVolume > 0) ? s.maxVolume : 15;
    var vol = (s.volume != null) ? s.volume : 10;
    var v160 = Math.max(0, Math.min(160, vol * 160 / maxVol));
    var baseHpf = (s.hpfHz != null) ? Number(s.hpfHz) : 110;
    if (preset === 'vocal' && baseHpf > 0 && baseHpf < 135) baseHpf = 135;
    else if (preset === 'bass' && baseHpf > 95) baseHpf = Math.max(95, baseHpf - 20);

    var isExt = !!s.externalRoute;
    var isLand = !!s.isLandscape;
    var volAdapt = !isExt && (s.volAdapt !== false) && vol > 0;
    var effHpf = isExt ? 0 : baseHpf, lowF = 0, hiF = 0;
    if (volAdapt) {
      if (v160 < 95) lowF = Math.max(0, Math.min(1, (95 - v160) / 85));
      else if (v160 > 105) {
        hiF = Math.max(0, Math.min(1, (v160 - 105) / 55));
        if (effHpf > 0) effHpf += (preset === 'bass' ? 38 : 28) * hiF;
      }
    }
    var pre = isExt ? 0 : Math.max(-24, Math.min(12, dspPreEqDb(f, speakerMode, effHpf, preset, isLand)));
    var post = dspPostEqDb(f, preset);
    if (lowF > 0) {
      post += lowF * (dspBell(f, preset === 'bass' ? 165 : 185, preset === 'bass' ? 2.2 : 2.5, 1.1) + dspBell(f, 8200, 1.4, 1.2));
    } else if (hiF > 0) {
      post += dspHiVolProtectDb(f, speakerMode, preset, hiF);
    }
    var bt = Number(s.bassTrim || 0), mt = Number(s.midTrim || 0), tt = Number(s.trebleTrim || 0);
    if (Math.abs(bt) > 0.01) post += dspBell(f, 190, bt, 1.05);
    if (Math.abs(mt) > 0.01) post += dspBell(f, 2200, mt, 0.85);
    if (Math.abs(tt) > 0.01) post += dspHighShelf(f, 6500, tt, 1.0);
    post = Math.max(-18, Math.min(14, post));
    return pre + post;
  }
  function isCustomEditing() {
    return isCustomPreset(activeBenchPreset()) && state.editingCustom;
  }
  function evalCustomNetDb(nodes, f, speakerMode, st) {
    var s = st || {};
    var maxVol = (s.maxVolume > 0) ? s.maxVolume : 15;
    var vol = (s.volume != null) ? s.volume : 10;
    var v160 = Math.max(0, Math.min(160, vol * 160 / maxVol));
    var isExt = !!s.externalRoute;
    var isLand = !!s.isLandscape;
    var effHpf = isExt ? 0 : ((s.hpfHz != null) ? Number(s.hpfHz) : 110);
    var volAdapt = !isExt && (s.volAdapt !== false) && vol > 0;
    var lowF = 0, hiF = 0;
    if (volAdapt) {
      if (v160 < 95) lowF = Math.max(0, Math.min(1, (95 - v160) / 85));
      else if (v160 > 105) {
        hiF = Math.max(0, Math.min(1, (v160 - 105) / 55));
        if (effHpf > 0) effHpf += 28 * hiF;
      }
    }
    var preRaw = isExt ? 0 : ((speakerMode === 0) ? dspHpf4(f, effHpf) : dspPreEqDb(f, speakerMode, effHpf, 'custom', isLand));
    var pre = Math.max(-24, Math.min(12, preRaw));
    var post = evalAllNodes(nodes, f);
    if (lowF > 0) {
      post += lowF * (dspBell(f, 185, 2.5, 1.1) + dspBell(f, 8200, 1.4, 1.2));
    } else if (hiF > 0) {
      post += dspHiVolProtectDb(f, speakerMode, 'custom', hiF);
    }
    var bt = Number(s.bassTrim || 0), mt = Number(s.midTrim || 0), tt = Number(s.trebleTrim || 0);
    if (Math.abs(bt) > 0.01) post += dspBell(f, 190, bt, 1.05);
    if (Math.abs(mt) > 0.01) post += dspBell(f, 2200, mt, 0.85);
    if (Math.abs(tt) > 0.01) post += dspHighShelf(f, 6500, tt, 1.0);
    post = Math.max(-18, Math.min(14, post));
    return pre + post;
  }

  /* ========================================================= Canvas 坐标与 MOONDROP 精密绘制 */
  var PAD = { l: 34, r: 12, t: 15, b: 22 };
  var F_MIN = 20, F_MAX = 20000;
  var LOG_MIN = Math.log10(F_MIN), LOG_MAX = Math.log10(F_MAX);

  function dbRange() {
    var isStock = (state.benchScene !== 'hp') && (state.refCurve === 'dolby_land' || state.refCurve === 'dolby_port');
    if (isStock && state.stackView) return { min: -20, max: 12, ticks: [-18, -12, -6, 0, 6, 12] };
    return { min: -16, max: 12, ticks: [-12, -6, 0, 6, 12] };
  }

  function canvasGeom() {
    var cv = $('eqCanvas');
    var w = cv.clientWidth || 320;
    var h = cv.clientHeight || 236;
    var rng = dbRange();
    return { cv: cv, w: w, h: h, pw: w - PAD.l - PAD.r, ph: h - PAD.t - PAD.b, min: rng.min, max: rng.max, ticks: rng.ticks };
  }
  function xOf(f, g) {
    var lf = Math.log10(Math.max(F_MIN, Math.min(F_MAX, f)));
    return PAD.l + g.pw * (lf - LOG_MIN) / (LOG_MAX - LOG_MIN);
  }
  function fOf(x, g) {
    var frac = Math.max(0, Math.min(1, (x - PAD.l) / g.pw));
    return Math.pow(10, LOG_MIN + frac * (LOG_MAX - LOG_MIN));
  }
  function yOf(db, g) {
    return PAD.t + g.ph * (g.max - db) / (g.max - g.min);
  }
  function dbOf(y, g) {
    var frac = Math.max(0, Math.min(1, (y - PAD.t) / g.ph));
    return g.max - frac * (g.max - g.min);
  }
  function cssVar(name) {
    return getComputedStyle(document.documentElement).getPropertyValue(name).trim();
  }

  var MINOR_TICKS = [30, 40, 60, 70, 80, 90, 300, 400, 600, 700, 800, 900, 3000, 4000, 6000, 7000, 8000, 9000];
  var MAJOR_TICKS = [
    [20, '20Hz'], [50, '50Hz'], [100, '100Hz'], [200, '200Hz'],
    [500, '500Hz'], [1000, '1kHz'], [2000, '2kHz'], [5000, '5kHz'],
    [10000, '10kHz'], [20000, '20kHz']
  ];

  function syncLegendUi() {
    var isHpBench = (state.benchScene === 'hp');
    var isEditing = isCustomEditing();
    var hasRef = isHpBench || state.refCurve !== 'none';
    var isStock = !isHpBench && (state.refCurve === 'dolby_land' || state.refCurve === 'dolby_port');
    var st = (state.data && state.data.status) || {};

    $('btnStackView').classList.toggle('hidden', !isStock);
    $('btnStackView').classList.toggle('active', isStock && state.stackView);
    $('btnLegendShow').classList.toggle('active', state.legendVisible);
    if ($('selRefCurve')) $('selRefCurve').classList.toggle('hidden', isHpBench);

    $('lgRefItem').classList.toggle('hidden', !hasRef);
    $('lgRefItem').classList.toggle('muted', !state.showRef);
    $('lgRefText').textContent = isStock ? '原厂杜比 1012H' : '平直 0dB';

    $('lgRefBotItem').classList.toggle('hidden', !isStock);
    $('lgRefBotItem').classList.toggle('muted', !state.showRefBot);

    var isExt = isHpBench || !!st.externalRoute;
    var showBotOption = !isHpBench && !isEditing && !isExt && st.asym !== false;
    $('lgBotItem').classList.toggle('hidden', !showBotOption);
    $('lgBotItem').classList.toggle('muted', !state.showBot);

    if (isStock && state.stackView) {
      $('lgMainText').textContent = isEditing ? '叠加目标' : (showBotOption ? '叠加 (1012H)' : '叠加总响应');
    } else {
      $('lgMainText').textContent = isHpBench
        ? (isEditing ? '耳机纯净 EQ' : '耳机纯净 EQ')
        : (isEditing ? '目标 EQ' : (isExt ? '耳机纯净 EQ' : (showBotOption ? '1012H 校准' : '当前音效')));
    }
    $('floatLegend').classList.toggle('hidden', !state.legendVisible);
  }

  function interpSample(xs, ys, f) {
    if (f <= xs[0]) return ys[0];
    var last = xs.length - 1;
    if (f >= xs[last]) return ys[last];
    var lo = 0, hi = last;
    while (hi - lo > 1) {
      var mid = (lo + hi) >> 1;
      if (xs[mid] <= f) lo = mid; else hi = mid;
    }
    var t = (Math.log(f) - Math.log(xs[lo])) / Math.max(1e-9, Math.log(xs[hi]) - Math.log(xs[lo]));
    return ys[lo] + (ys[hi] - ys[lo]) * t;
  }

  function drawCanvas() {
    syncLegendUi();
    var g = canvasGeom();
    var cv = g.cv;
    var dpr = Math.min(window.devicePixelRatio || 1, 2.5);
    if (cv.width !== Math.round(g.w * dpr) || cv.height !== Math.round(g.h * dpr)) {
      cv.width = Math.round(g.w * dpr);
      cv.height = Math.round(g.h * dpr);
    }
    var ctx = cv.getContext('2d');
    ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
    ctx.clearRect(0, 0, g.w, g.h);

    var cMajor = cssVar('--grid-major');
    var cMinor = cssVar('--grid-minor');
    var cZero = cssVar('--grid-zero');
    var cText = cssVar('--text-3');
    var cMain = cssVar('--curve-main');
    var cMainFill = cssVar('--curve-main-fill');
    var cMainFillMid = cssVar('--curve-main-fill-mid');
    var cNodeFill = cssVar('--curve-node-fill');
    var cBot = cssVar('--curve-bot');
    var cRef = cssVar('--curve-ref');
    var cRefBot = cssVar('--curve-ref-bot') || cRef;
    var cGraph = cssVar('--graph-bg');
    var cInkInv = cssVar('--ink-inv');

    // 1) 对数次网格虚线（还原 MOONDROP 精密声学网格）
    ctx.save();
    ctx.lineWidth = 1;
    ctx.strokeStyle = cMinor;
    ctx.setLineDash([2, 4]);
    MINOR_TICKS.forEach(function (ft) {
      var x = Math.round(xOf(ft, g)) + 0.5;
      ctx.beginPath();
      ctx.moveTo(x, PAD.t);
      ctx.lineTo(x, PAD.t + g.ph);
      ctx.stroke();
    });

    // 2) 主垂直对数网格与刻度
    ctx.font = '9.5px ui-monospace, Menlo, monospace';
    ctx.fillStyle = cText;
    ctx.textAlign = 'center';
    ctx.textBaseline = 'top';
    MAJOR_TICKS.forEach(function (t, idx) {
      var x = Math.round(xOf(t[0], g)) + 0.5;
      ctx.beginPath();
      ctx.strokeStyle = (idx === 0 || idx === MAJOR_TICKS.length - 1) ? cMajor : cMajor;
      ctx.setLineDash((idx === 0) ? [] : [3, 3]);
      ctx.moveTo(x, PAD.t);
      ctx.lineTo(x, PAD.t + g.ph);
      ctx.stroke();
      // 窄屏统一去掉 Hz 后缀保持间距清爽一致
      ctx.textAlign = (idx === 0) ? 'left' : (idx === MAJOR_TICKS.length - 1 ? 'right' : 'center');
      var lbl = (g.w < 440) ? t[1].replace('Hz', '') : t[1];
      ctx.fillText(lbl, x, PAD.t + g.ph + 5);
    });

    // 3) 水平 dB 虚线网格与刻度
    ctx.textAlign = 'right';
    ctx.textBaseline = 'middle';
    g.ticks.forEach(function (d) {
      var y = Math.round(yOf(d, g)) + 0.5;
      ctx.beginPath();
      ctx.strokeStyle = (d === 0) ? cZero : cMajor;
      ctx.setLineDash((d === 0) ? [] : [3, 3]);
      ctx.moveTo(PAD.l, y);
      ctx.lineTo(g.w - PAD.r, y);
      ctx.stroke();
      ctx.fillText((d > 0 ? '+' : '') + d, PAD.l - 5, y);
    });
    ctx.restore();

    // 裁剪绘图区域，让原厂 <60Hz 滚降自然平滑滑出底边
    ctx.save();
    ctx.beginPath();
    ctx.rect(PAD.l, PAD.t, g.pw, g.ph);
    ctx.clip();

    var denseF = getDenseFreqs();
    var isHpBench = (state.benchScene === 'hp');
    var isStockRef = !isHpBench && (state.refCurve === 'dolby_land' || state.refCurve === 'dolby_port');
    var stackOn = isStockRef && state.stackView;

    // 4) 可选对照曲线（耳机模式默认 0dB 平直基准；外放模式支持原厂上下扬双线）
    if ((isHpBench || state.refCurve === 'flat') && state.showRef) {
      ctx.save();
      var y0 = yOf(0, g);
      ctx.beginPath();
      ctx.moveTo(PAD.l, y0);
      ctx.lineTo(PAD.l + g.pw, y0);
      ctx.strokeStyle = cRef;
      ctx.lineWidth = 1.5;
      ctx.stroke();
      ctx.restore();
    } else if (isStockRef) {
      if (state.showRefBot) {
        var refBotArr = getStockDense(state.refCurve, 'bot');
        ctx.save();
        ctx.beginPath();
        for (var rb = 0; rb < denseF.length; rb++) {
          var rbx = xOf(denseF[rb], g);
          var rby = yOf(refBotArr[rb], g);
          if (rb === 0) ctx.moveTo(rbx, rby); else ctx.lineTo(rbx, rby);
        }
        ctx.setLineDash([2, 3]);
        ctx.strokeStyle = cRefBot;
        ctx.lineWidth = 1.3;
        ctx.lineJoin = 'round';
        ctx.stroke();
        ctx.restore();
      }
      if (state.showRef) {
        var refTopArr = getStockDense(state.refCurve, 'top');
        ctx.save();
        ctx.beginPath();
        for (var r = 0; r < denseF.length; r++) {
          var rx = xOf(denseF[r], g);
          var ry = yOf(refTopArr[r], g);
          if (r === 0) ctx.moveTo(rx, ry); else ctx.lineTo(rx, ry);
        }
        ctx.setLineDash([5, 4]);
        ctx.strokeStyle = cRef;
        ctx.lineWidth = 1.55;
        ctx.lineJoin = 'round';
        ctx.stroke();
        ctx.restore();
      }
    }

    var benchKey = activeBenchPreset();
    var isCustom = isCustomPreset(benchKey);
    var isEditing = isCustomEditing();
    var st = (state.data && state.data.status) || null;

    if (isEditing && state.nodes.length > 0) {
      var stockAvg = stackOn ? getStockDense(state.refCurve, 'avg') : null;
      var sel = state.nodes[state.selIdx];

      // 选中单段滤波器阴影贡献
      if (sel && sel.on !== false) {
        ctx.beginPath();
        for (var i = 0; i < denseF.length; i++) {
          var baseS = stockAvg ? stockAvg[i] : 0;
          var xi = xOf(denseF[i], g);
          var yi = yOf(baseS + evalSingleNode(sel, denseF[i]), g);
          if (i === 0) ctx.moveTo(xi, yi); else ctx.lineTo(xi, yi);
        }
        for (var ib = denseF.length - 1; ib >= 0; ib--) {
          ctx.lineTo(xOf(denseF[ib], g), yOf(stockAvg ? stockAvg[ib] : 0, g));
        }
        ctx.closePath();
        ctx.fillStyle = cNodeFill;
        ctx.fill();
      }

      // 合成主曲线 + 柔和渐变填充
      ctx.beginPath();
      for (var j = 0; j < denseF.length; j++) {
        var valJ = evalAllNodes(state.nodes, denseF[j]) + (stockAvg ? stockAvg[j] : 0);
        var xj = xOf(denseF[j], g);
        var yj = yOf(valJ, g);
        if (j === 0) ctx.moveTo(xj, yj); else ctx.lineTo(xj, yj);
      }
      ctx.strokeStyle = cMain;
      ctx.lineWidth = 2.3;
      ctx.lineJoin = 'round';
      ctx.stroke();

      if (!stackOn) {
        var grad = ctx.createLinearGradient(0, PAD.t, 0, PAD.t + g.ph);
        grad.addColorStop(0, cMainFill);
        grad.addColorStop(0.65, cMainFillMid);
        grad.addColorStop(1, 'rgba(0,0,0,0)');
        ctx.lineTo(xOf(F_MAX, g), yOf(0, g));
        ctx.lineTo(xOf(F_MIN, g), yOf(0, g));
        ctx.closePath();
        ctx.fillStyle = grad;
        ctx.fill();
      }

      ctx.restore(); // 解除裁剪以便边缘节点圆圈完整显示

      // 绘制可拖拽编号节点
      for (var k = 0; k < state.nodes.length; k++) {
        var nd = state.nodes[k];
        var isOff = (nd.on === false);
        var isSel = (k === state.selIdx);
        var nx = xOf(nd.f, g);
        var rawYDb = ((nd.t === 'HP' || nd.t === 'LP') ? 0 : nd.g)
          + (stackOn ? evalStockDb(state.refCurve, nd.f, 'avg') : 0);
        var clampedDb = Math.max(g.min + 0.8, Math.min(g.max - 0.8, rawYDb));
        var ny = yOf(clampedDb, g);
        var rad = isSel ? 10 : 7.5;

        ctx.save();
        if (isOff) ctx.globalAlpha = 0.32;
        if (isSel) {
          ctx.beginPath();
          ctx.arc(nx, ny, 15.5, 0, Math.PI * 2);
          ctx.fillStyle = cNodeFill;
          ctx.fill();
        }
        ctx.beginPath();
        ctx.arc(nx, ny, rad, 0, Math.PI * 2);
        ctx.fillStyle = isSel ? cMain : cGraph;
        ctx.fill();
        ctx.lineWidth = isSel ? 2 : 1.7;
        ctx.strokeStyle = cMain;
        ctx.stroke();

        ctx.font = (isSel ? '700 9.5px ' : '600 8.5px ') + 'ui-monospace, -apple-system, sans-serif';
        ctx.fillStyle = isSel ? cInkInv : cMain;
        ctx.textAlign = 'center';
        ctx.textBaseline = 'middle';
        ctx.fillText(String(k + 1), nx, ny + 0.5);
        ctx.restore();
      }
      return;
    }

    // ---- 查看模式（内置预设 & 已保存锁定的自定义/耳机槽位） ----
    if (isHpBench || (isCustom && state.isRawCurve && state.rawCurve && state.rawCurve.length > 0)) {
      ctx.beginPath();
      if (state.isRawCurve && state.rawCurve && state.rawCurve.length > 0) {
        // 1:1 逐点绘制 FlowMix / AutoEQ 127 段原版直通曲线（完整保留 20Hz-20kHz 所有波峰波谷）
        for (var rI = 0; rI < state.rawCurve.length; rI++) {
          var rxp = xOf(state.rawCurve[rI].f, g);
          var ryp = yOf(state.rawCurve[rI].g, g);
          if (rI === 0) ctx.moveTo(rxp, ryp); else ctx.lineTo(rxp, ryp);
        }
      } else {
        for (var hpI = 0; hpI < denseF.length; hpI++) {
          var hpV = state.nodes.length ? evalAllNodes(state.nodes, denseF[hpI]) : 0;
          var hpx = xOf(denseF[hpI], g);
          var hpy = yOf(hpV, g);
          if (hpI === 0) ctx.moveTo(hpx, hpy); else ctx.lineTo(hpx, hpy);
        }
      }
      ctx.strokeStyle = cMain;
      ctx.lineWidth = 2.1;
      ctx.lineJoin = 'round';
      ctx.stroke();
      var gradHp = ctx.createLinearGradient(0, PAD.t, 0, PAD.t + g.ph);
      gradHp.addColorStop(0, cMainFill);
      gradHp.addColorStop(0.65, cMainFillMid);
      gradHp.addColorStop(1, 'rgba(0,0,0,0)');
      var endX = (state.isRawCurve && state.rawCurve.length) ? xOf(state.rawCurve[state.rawCurve.length - 1].f, g) : xOf(F_MAX, g);
      var startX = (state.isRawCurve && state.rawCurve.length) ? xOf(state.rawCurve[0].f, g) : xOf(F_MIN, g);
      ctx.lineTo(endX, yOf(0, g));
      ctx.lineTo(startX, yOf(0, g));
      ctx.closePath();
      ctx.fillStyle = gradHp;
      ctx.fill();
      ctx.restore();
      return;
    }

    var freqs = (st && st.plotFreqs) ? st.plotFreqs : null;
    var cTop = (st && st.curveTop) ? st.curveTop : null;
    var cBotArr = (st && st.curveBot) ? st.curveBot : null;
    // 内置预设始终采用与 Java 引擎 1:1 对齐的 200 点连续模型绘制，消除 status.json 40 点粗采样回传导致的二次跳变
    var plotPreset = (st && st.activeAppPkg && st.effectivePreset && st.effectivePreset !== 'bypass')
      ? st.effectivePreset : state.preset;
    var plotIsCustom = isCustomPreset(plotPreset);
    var useInstantModel = !plotIsCustom || !freqs || !cTop
      || (isCustom && state.nodes.length > 0 && ((st && st.effectivePreset !== state.preset) || state.saveTimer || state.justSavedUntil > Date.now()));
    var asymOn = !st || (!st.externalRoute && st.asym !== false);

    var stockTop = stackOn ? getStockDense(state.refCurve, 'top') : null;
    var stockBot = stackOn ? getStockDense(state.refCurve, 'bot') : null;

    if (asymOn && state.showBot && (useInstantModel || cBotArr)) {
      ctx.beginPath();
      for (var b = 0; b < denseF.length; b++) {
        var bv = useInstantModel
          ? (plotIsCustom ? evalCustomNetDb(state.nodes, denseF[b], 2, st) : evalPresetNetDb(plotPreset, denseF[b], 2, st))
          : interpSample(freqs, cBotArr, denseF[b]);
        bv += (stockBot ? stockBot[b] : 0);
        var bx = xOf(denseF[b], g);
        var by = yOf(bv, g);
        if (b === 0) ctx.moveTo(bx, by); else ctx.lineTo(bx, by);
      }
      ctx.strokeStyle = cBot;
      ctx.lineWidth = 1.6;
      ctx.lineJoin = 'round';
      ctx.stroke();
    }

    ctx.beginPath();
    for (var m = 0; m < denseF.length; m++) {
      var mv = useInstantModel
        ? (plotIsCustom ? evalCustomNetDb(state.nodes, denseF[m], asymOn ? 1 : 0, st) : evalPresetNetDb(plotPreset, denseF[m], asymOn ? 1 : 0, st))
        : interpSample(freqs, cTop, denseF[m]);
      mv += (stockTop ? stockTop[m] : 0);
      var mx = xOf(denseF[m], g);
      var my = yOf(mv, g);
      if (m === 0) ctx.moveTo(mx, my); else ctx.lineTo(mx, my);
    }
    ctx.strokeStyle = cMain;
    ctx.lineWidth = 2.3;
    ctx.lineJoin = 'round';
    ctx.stroke();

    if (!stackOn) {
      var gradP = ctx.createLinearGradient(0, PAD.t, 0, PAD.t + g.ph);
      gradP.addColorStop(0, cMainFill);
      gradP.addColorStop(0.65, cMainFillMid);
      gradP.addColorStop(1, 'rgba(0,0,0,0)');
      ctx.lineTo(xOf(F_MAX, g), yOf(0, g));
      ctx.lineTo(xOf(F_MIN, g), yOf(0, g));
      ctx.closePath();
      ctx.fillStyle = gradP;
      ctx.fill();
    }

    ctx.restore();
  }

  /* ========================================================= 画布触摸 / 鼠标直拖节点 */
  function pointerPos(e) {
    var rect = $('eqCanvas').getBoundingClientRect();
    var pt = (e.touches && e.touches.length) ? e.touches[0] : e;
    return { x: pt.clientX - rect.left, y: pt.clientY - rect.top };
  }

  function findHitNode(pos) {
    var g = canvasGeom();
    var stackOn = (state.benchScene !== 'hp') && (state.refCurve === 'dolby_land' || state.refCurve === 'dolby_port') && state.stackView;
    var best = -1, bestD = 28;
    for (var i = 0; i < state.nodes.length; i++) {
      var n = state.nodes[i];
      var dx = xOf(n.f, g) - pos.x;
      var rawDb = ((n.t === 'HP' || n.t === 'LP') ? 0 : n.g)
        + (stackOn ? evalStockDb(state.refCurve, n.f, 'avg') : 0);
      var dy = yOf(Math.max(g.min + 0.8, Math.min(g.max - 0.8, rawDb)), g) - pos.y;
      var d = Math.hypot(dx, dy);
      if (d < bestD) { bestD = d; best = i; }
    }
    return best;
  }

  function updateHud(idx) {
    var n = state.nodes[idx];
    if (!n) return;
    $('hudIdx').textContent = '#' + (idx + 1);
    var isPass = (n.t === 'HP' || n.t === 'LP');
    $('hudVal').textContent = isPass
      ? (fmtFreq(n.f) + ' Hz · ' + filterMeta(n.t).short)
      : (fmtFreq(n.f) + ' Hz · ' + (n.g >= 0 ? '+' : '') + Number(n.g).toFixed(1) + ' dB · Q ' + Number(n.q).toFixed(2));
    $('dragHud').classList.remove('hidden');
  }

  function scrollColIntoView(idx) {
    var rack = $('peqRack');
    var col = rack.querySelector('[data-col="' + idx + '"]');
    if (col && typeof col.scrollIntoView === 'function') {
      col.scrollIntoView({ behavior: 'smooth', inline: 'nearest', block: 'nearest' });
    }
  }

  function onPointerDown(e) {
    if (!isCustomEditing()) return;
    var pos = pointerPos(e);
    var hit = findHitNode(pos);
    if (hit >= 0) {
      e.preventDefault();
      pushHistory();
      state.draggingIdx = hit;
      state.selIdx = hit;
      if (state.nodes[hit].on === false) state.nodes[hit].on = true;
      updateHud(hit);
      highlightSelectedCol();
      scrollColIntoView(hit);
      drawCanvas();
    }
  }

  function onPointerMove(e) {
    if (state.draggingIdx < 0) return;
    e.preventDefault();
    var pos = pointerPos(e);
    var g = canvasGeom();
    var stackOn = (state.benchScene !== 'hp') && (state.refCurve === 'dolby_land' || state.refCurve === 'dolby_port') && state.stackView;
    var nd = state.nodes[state.draggingIdx];
    nd.f = Math.max(20, Math.min(20000, Math.round(fOf(pos.x, g))));
    if (nd.t !== 'HP' && nd.t !== 'LP') {
      var targetDb = dbOf(pos.y, g) - (stackOn ? evalStockDb(state.refCurve, nd.f, 'avg') : 0);
      nd.g = Math.max(GAIN_MIN, Math.min(GAIN_MAX, Math.round(targetDb * 10) / 10));
    }
    updateHud(state.draggingIdx);
    updatePeqColValues(state.draggingIdx);
    syncGeqBoard();
    drawCanvas();
    scheduleSaveNodes();
  }

  function onPointerUp() {
    if (state.draggingIdx < 0) return;
    state.draggingIdx = -1;
    $('dragHud').classList.add('hidden');
    saveNodesNow();
  }

  /* ========================================================= MOONDROP 胶囊竖向推子 */
  function positionCapsuleFader(el, val, minV, maxV) {
    var frac = (maxV - val) / (maxV - minV); // 0=top(+max), 1=bottom(-min)
    var zeroFrac = maxV / (maxV - minV);
    var topPct = Math.min(frac, zeroFrac) * 100;
    var hPct = Math.abs(frac - zeroFrac) * 100;
    var fill = el.querySelector('.mfader-fill');
    var thumb = el.querySelector('.mfader-thumb');
    var zero = el.querySelector('.mfader-zero');
    if (zero) zero.style.top = (zeroFrac * 100) + '%';
    if (fill) { fill.style.top = topPct + '%'; fill.style.height = hPct + '%'; }
    if (thumb) thumb.style.top = (frac * 100) + '%';
  }

  function createCapsuleFader(minV, maxV, step, initVal, onStart, onInput, onEnd) {
    var wrap = document.createElement('div');
    wrap.className = 'mfader';
    var track = document.createElement('div');
    track.className = 'mfader-track';
    var zero = document.createElement('div');
    zero.className = 'mfader-zero';
    var fill = document.createElement('div');
    fill.className = 'mfader-fill';
    var thumb = document.createElement('div');
    thumb.className = 'mfader-thumb';
    track.appendChild(zero);
    track.appendChild(fill);
    track.appendChild(thumb);
    wrap.appendChild(track);
    positionCapsuleFader(wrap, initVal, minV, maxV);

    var lastTap = 0;
    function valFromClientY(clientY) {
      var rect = track.getBoundingClientRect();
      var frac = Math.max(0, Math.min(1, (clientY - rect.top) / Math.max(1, rect.height)));
      var raw = maxV - frac * (maxV - minV);
      var snapped = Math.round(raw / step) * step;
      return Math.max(minV, Math.min(maxV, Number(snapped.toFixed(2))));
    }

    function startDrag(e) {
      e.preventDefault();
      e.stopPropagation();
      var now = Date.now();
      if (now - lastTap < 280) {
        // 双击推子快速归零
        lastTap = 0;
        if (onStart) onStart();
        positionCapsuleFader(wrap, 0, minV, maxV);
        if (onInput) onInput(0);
        if (onEnd) onEnd(0);
        return;
      }
      lastTap = now;
      state.faderDragging = true;
      if (onStart) onStart();
      var isTouch = (e.type === 'touchstart');
      var pt0 = isTouch ? e.touches[0] : e;
      var v0 = valFromClientY(pt0.clientY);
      positionCapsuleFader(wrap, v0, minV, maxV);
      if (onInput) onInput(v0);

      function move(ev) {
        ev.preventDefault();
        var pt = (ev.touches && ev.touches.length) ? ev.touches[0] : ev;
        var v = valFromClientY(pt.clientY);
        positionCapsuleFader(wrap, v, minV, maxV);
        if (onInput) onInput(v);
      }
      function end() {
        state.faderDragging = false;
        window.removeEventListener('mousemove', move);
        window.removeEventListener('mouseup', end);
        window.removeEventListener('touchmove', move);
        window.removeEventListener('touchend', end);
        window.removeEventListener('touchcancel', end);
        if (onEnd) onEnd();
      }
      if (isTouch) {
        window.addEventListener('touchmove', move, { passive: false });
        window.addEventListener('touchend', end);
        window.addEventListener('touchcancel', end);
      } else {
        window.addEventListener('mousemove', move);
        window.addEventListener('mouseup', end);
      }
    }

    wrap.addEventListener('mousedown', startDrag);
    wrap.addEventListener('touchstart', startDrag, { passive: false });
    return wrap;
  }

  /* ========================================================= 滤波器型号浮动菜单 */
  function closeFilterMenu() {
    state.menuBandIdx = -1;
    $('filterMenu').classList.add('hidden');
  }

  function openFilterMenu(idx, anchorBtn) {
    var menu = $('filterMenu');
    if (state.menuBandIdx === idx && !menu.classList.contains('hidden')) {
      closeFilterMenu();
      return;
    }
    state.menuBandIdx = idx;
    var nd = state.nodes[idx];
    if (!nd) return;
    menu.innerHTML = '';

    FILTER_TYPES.forEach(function (ft) {
      var opt = document.createElement('button');
      opt.type = 'button';
      var isCur = (nd.t || 'PK') === ft.id;
      opt.className = 'fm-opt' + (isCur ? ' active' : '');
      var left = document.createElement('span');
      left.className = 'fm-opt-l';
      left.appendChild(makeFilterSvg(ft.id));
      var lbl = document.createElement('span');
      lbl.textContent = ft.label;
      left.appendChild(lbl);
      opt.appendChild(left);
      if (isCur) {
        var chk = document.createElement('span');
        chk.className = 'fm-chk';
        chk.textContent = '✓';
        opt.appendChild(chk);
      }
      opt.addEventListener('click', function (ev) {
        ev.stopPropagation();
        pushHistory();
        nd.t = ft.id;
        state.selIdx = idx;
        closeFilterMenu();
        renderPeqRack();
        drawCanvas();
        saveNodesNow();
      });
      menu.appendChild(opt);
    });

    menu.classList.remove('hidden');
    var rect = anchorBtn.getBoundingClientRect();
    var mw = menu.offsetWidth || 164;
    var mh = menu.offsetHeight || 195;
    var leftPos = Math.max(10, Math.min(window.innerWidth - mw - 10, rect.left));
    var topPos = (rect.bottom + mh + 10 <= window.innerHeight) ? (rect.bottom + 5) : Math.max(10, rect.top - mh - 5);
    menu.style.left = leftPos + 'px';
    menu.style.top = topPos + 'px';
  }

  /* ========================================================= MOONDROP 竖向通道条 PEQ 渲染 */
  function highlightSelectedCol() {
    var cols = $('peqRack').querySelectorAll('.peq-col');
    for (var i = 0; i < cols.length; i++) {
      cols[i].classList.toggle('selected', Number(cols[i].getAttribute('data-col')) === state.selIdx);
    }
  }

  function updatePeqColValues(idx) {
    var col = $('peqRack').querySelector('[data-col="' + idx + '"]');
    var nd = state.nodes[idx];
    if (!col || !nd) return;
    var mf = col.querySelector('.mfader');
    if (mf) positionCapsuleFader(mf, nd.g, GAIN_MIN, GAIN_MAX);
    var gv = col.querySelector('.gs-val');
    if (gv) gv.textContent = (nd.g > 0 ? '+' : '') + Number(nd.g).toFixed(1) + ' dB';
    var fi = col.querySelector('.in-freq');
    if (fi && document.activeElement !== fi) fi.value = Math.round(nd.f);
    var qi = col.querySelector('.in-q');
    if (qi && document.activeElement !== qi) qi.value = Number(nd.q).toFixed(2);
    var sw = col.querySelector('.switch-mini');
    if (sw) sw.checked = nd.on !== false;
    col.classList.toggle('disabled', nd.on === false);
  }

  function renderPeqRack() {
    var rack = $('peqRack');
    var prevScroll = rack.scrollLeft;
    rack.innerHTML = '';

    var activeCnt = 0;
    state.nodes.forEach(function (nd, idx) {
      if (nd.on !== false) activeCnt++;
      var isPass = (nd.t === 'HP' || nd.t === 'LP');
      var col = document.createElement('div');
      col.className = 'peq-col' + (idx === state.selIdx ? ' selected' : '') + (nd.on === false ? ' disabled' : '');
      col.setAttribute('data-col', String(idx));
      col.addEventListener('click', function () {
        if (state.selIdx !== idx) {
          state.selIdx = idx;
          highlightSelectedCol();
          drawCanvas();
        }
      });

      // 顶行：#编号 + 删除
      var head = document.createElement('div');
      head.className = 'pc-head';
      var badge = document.createElement('span');
      badge.className = 'pc-idx';
      badge.textContent = String(idx + 1);
      head.appendChild(badge);
      if (state.nodes.length > 1) {
        var del = document.createElement('button');
        del.type = 'button';
        del.className = 'pc-del';
        del.title = '删除此频段';
        del.textContent = '×';
        del.addEventListener('click', function (ev) {
          ev.stopPropagation();
          pushHistory();
          state.nodes.splice(idx, 1);
          state.selIdx = Math.max(0, Math.min(state.selIdx, state.nodes.length - 1));
          renderWorkbench();
          drawCanvas();
          saveNodesNow();
        });
        head.appendChild(del);
      }
      col.appendChild(head);

      // 行 1：滤波器型号药丸下拉按钮（带 SVG 图标）
      var ftBtn = document.createElement('button');
      ftBtn.type = 'button';
      ftBtn.className = 'ft-btn pc-body-dim';
      var ftL = document.createElement('span');
      ftL.className = 'ft-btn-l';
      ftL.appendChild(makeFilterSvg(nd.t || 'PK'));
      var ftTxt = document.createElement('span');
      ftTxt.textContent = filterMeta(nd.t || 'PK').short;
      ftL.appendChild(ftTxt);
      var ftCh = document.createElement('span');
      ftCh.className = 'ft-chev';
      ftCh.textContent = '▾';
      ftBtn.appendChild(ftL);
      ftBtn.appendChild(ftCh);
      ftBtn.addEventListener('click', function (ev) {
        ev.stopPropagation();
        state.selIdx = idx;
        highlightSelectedCol();
        drawCanvas();
        openFilterMenu(idx, ftBtn);
      });
      col.appendChild(ftBtn);

      // 行 2：单段启用开关
      var swRow = document.createElement('div');
      swRow.className = 'pc-sw-row';
      var sw = document.createElement('input');
      sw.type = 'checkbox';
      sw.className = 'switch-mini';
      sw.checked = nd.on !== false;
      sw.setAttribute('aria-label', '启用频段 ' + (idx + 1));
      sw.addEventListener('change', function (ev) {
        ev.stopPropagation();
        pushHistory();
        nd.on = sw.checked;
        col.classList.toggle('disabled', !nd.on);
        updateBandSummary();
        drawCanvas();
        saveNodesNow();
      });
      swRow.appendChild(sw);
      col.appendChild(swRow);

      // 行 3：标志性 MOONDROP 胶囊竖向推子 + (− 2.6 dB +)
      var fw = document.createElement('div');
      fw.className = 'pc-fader-wrap pc-body-dim' + (isPass ? ' is-pass' : '');
      var gVal = document.createElement('span');
      gVal.className = 'gs-val';
      gVal.textContent = (nd.g > 0 ? '+' : '') + Number(nd.g).toFixed(1) + ' dB';

      var fader = createCapsuleFader(
        GAIN_MIN, GAIN_MAX, 0.1, nd.g,
        function () {
          pushHistory();
          state.selIdx = idx;
          highlightSelectedCol();
          if (nd.on === false) { nd.on = true; sw.checked = true; col.classList.remove('disabled'); updateBandSummary(); }
        },
        function (v) {
          nd.g = v;
          gVal.textContent = (v > 0 ? '+' : '') + v.toFixed(1) + ' dB';
          syncGeqBoard();
          drawCanvas();
          scheduleSaveNodes();
        },
        function () { saveNodesNow(); }
      );
      fw.appendChild(fader);

      var gStep = document.createElement('div');
      gStep.className = 'gain-step';
      var gm = document.createElement('button');
      gm.type = 'button'; gm.className = 'gs-btn'; gm.textContent = '−';
      var gp = document.createElement('button');
      gp.type = 'button'; gp.className = 'gs-btn'; gp.textContent = '+';
      function bumpGain(delta) {
        pushHistory();
        nd.g = Math.max(GAIN_MIN, Math.min(GAIN_MAX, Math.round((nd.g + delta) * 10) / 10));
        state.selIdx = idx;
        updatePeqColValues(idx);
        highlightSelectedCol();
        syncGeqBoard();
        drawCanvas();
        saveNodesNow();
      }
      gm.addEventListener('click', function (ev) { ev.stopPropagation(); bumpGain(-0.2); });
      gp.addEventListener('click', function (ev) { ev.stopPropagation(); bumpGain(0.2); });
      gStep.appendChild(gm);
      gStep.appendChild(gVal);
      gStep.appendChild(gp);
      fw.appendChild(gStep);
      col.appendChild(fw);

      // 行 4：频率药丸微调框
      var fStep = document.createElement('div');
      fStep.className = 'pill-step pc-body-dim';
      var fm = document.createElement('button');
      fm.type = 'button'; fm.className = 'ps-btn'; fm.textContent = '−';
      var fi = document.createElement('input');
      fi.type = 'number'; fi.className = 'ps-in in-freq';
      fi.min = '20'; fi.max = '20000'; fi.step = '1';
      fi.value = String(Math.round(nd.f));
      var fp = document.createElement('button');
      fp.type = 'button'; fp.className = 'ps-btn'; fp.textContent = '+';
      function setFreq(val) {
        pushHistory();
        nd.f = Math.max(20, Math.min(20000, Math.round(val)));
        fi.value = String(nd.f);
        state.selIdx = idx;
        highlightSelectedCol();
        drawCanvas();
        saveNodesNow();
      }
      fm.addEventListener('click', function (ev) { ev.stopPropagation(); setFreq(nd.f - freqStepFor(nd.f)); });
      fp.addEventListener('click', function (ev) { ev.stopPropagation(); setFreq(nd.f + freqStepFor(nd.f)); });
      fi.addEventListener('change', function () { setFreq(Number(fi.value) || nd.f); });
      fStep.appendChild(fm); fStep.appendChild(fi); fStep.appendChild(fp);
      col.appendChild(fStep);

      // 行 5：Q 值药丸微调框
      var qStep = document.createElement('div');
      qStep.className = 'pill-step pc-body-dim' + (isPass ? ' is-pass' : '');
      var qm = document.createElement('button');
      qm.type = 'button'; qm.className = 'ps-btn'; qm.textContent = '−';
      var qi = document.createElement('input');
      qi.type = 'number'; qi.className = 'ps-in in-q';
      qi.min = '0.3'; qi.max = '10'; qi.step = '0.05';
      qi.value = Number(nd.q).toFixed(2);
      var qp = document.createElement('button');
      qp.type = 'button'; qp.className = 'ps-btn'; qp.textContent = '+';
      function setQ(val) {
        pushHistory();
        nd.q = Math.max(0.3, Math.min(10, Math.round(val * 100) / 100));
        qi.value = nd.q.toFixed(2);
        state.selIdx = idx;
        highlightSelectedCol();
        drawCanvas();
        saveNodesNow();
      }
      qm.addEventListener('click', function (ev) { ev.stopPropagation(); setQ(nd.q - 0.1); });
      qp.addEventListener('click', function (ev) { ev.stopPropagation(); setQ(nd.q + 0.1); });
      qi.addEventListener('change', function () { setQ(Number(qi.value) || nd.q); });
      qStep.appendChild(qm); qStep.appendChild(qi); qStep.appendChild(qp);
      col.appendChild(qStep);

      rack.appendChild(col);
    });

    if (state.nodes.length < 20) {
      var addCol = document.createElement('button');
      addCol.type = 'button';
      addCol.className = 'peq-col-add';
      var ico = document.createElement('span');
      ico.className = 'plus-ico';
      ico.textContent = '+';
      var tx = document.createElement('span');
      tx.textContent = '加频段';
      addCol.appendChild(ico);
      addCol.appendChild(tx);
      addCol.addEventListener('click', function () {
        pushHistory();
        var candidates = [60, 120, 250, 500, 1000, 2500, 4000, 6000, 10000, 15000];
        var pick = 1000;
        for (var c = 0; c < candidates.length; c++) {
          var close = state.nodes.some(function (x) { return Math.abs(Math.log2(x.f / candidates[c])) < 0.22; });
          if (!close) { pick = candidates[c]; break; }
        }
        state.nodes.push({ f: pick, g: 0, q: 1.4, t: 'PK', on: true });
        state.selIdx = state.nodes.length - 1;
        renderWorkbench();
        scrollColIntoView(state.selIdx);
        drawCanvas();
        saveNodesNow();
      });
      rack.appendChild(addCol);
    }

    rack.scrollLeft = prevScroll;
    $('peqBandSummary').textContent = '已启用 ' + activeCnt + ' / ' + state.nodes.length + ' 段';
  }

  function updateBandSummary() {
    var activeCnt = state.nodes.filter(function (n) { return n.on !== false; }).length;
    $('peqBandSummary').textContent = '已启用 ' + activeCnt + ' / ' + state.nodes.length + ' 段';
  }

  /* ========================================================= 12 段推子（同款胶囊推子） */
  var geqFaders = [];
  function buildGeqBoardOnce() {
    var board = $('geqBoard');
    if (board.children.length > 0) return;
    geqFaders = [];
    GEQ_FREQS.forEach(function (freq, idx) {
      var col = document.createElement('div');
      col.className = 'geq-col';
      var valEl = document.createElement('div');
      valEl.className = 'geq-val';
      valEl.id = 'geqV' + idx;
      valEl.textContent = '0.0';

      var fader = createCapsuleFader(
        GEQ_MIN, GEQ_MAX, 0.5, 0,
        function () { pushHistory(); },
        function (v) {
          valEl.textContent = (v > 0 ? '+' : '') + v.toFixed(1);
          applyGeqSlider(idx, v);
        },
        function () { saveNodesNow(); }
      );
      geqFaders.push(fader);

      var freqEl = document.createElement('div');
      freqEl.className = 'geq-freq';
      freqEl.textContent = GEQ_LABELS[idx];

      col.appendChild(valEl);
      col.appendChild(fader);
      col.appendChild(freqEl);
      board.appendChild(col);
    });
  }

  function applyGeqSlider(idx, gainVal) {
    if (state.nodes.length !== GEQ_FREQS.length || !state.nodes.every(function (n, i) { return n.f === GEQ_FREQS[i]; })) {
      var prev = state.nodes.slice();
      state.nodes = GEQ_FREQS.map(function (f) {
        var curG = prev.length ? evalAllNodes(prev, f) : 0;
        return { f: f, g: Math.max(GEQ_MIN, Math.min(GEQ_MAX, Math.round(curG * 2) / 2)), q: 1.5, t: 'PK', on: true };
      });
    }
    state.nodes[idx].g = gainVal;
    state.nodes[idx].on = true;
    state.selIdx = idx;
    drawCanvas();
    scheduleSaveNodes();
  }

  function syncGeqBoard() {
    buildGeqBoardOnce();
    GEQ_FREQS.forEach(function (f, i) {
      var exact = state.nodes.find(function (n) { return n.on !== false && Math.abs(n.f - f) <= f * 0.08 && n.t === 'PK'; });
      var v = exact ? exact.g : evalAllNodes(state.nodes, f);
      v = Math.max(GEQ_MIN, Math.min(GEQ_MAX, Math.round(v * 2) / 2));
      if (geqFaders[i]) positionCapsuleFader(geqFaders[i], v, GEQ_MIN, GEQ_MAX);
      var ve = $('geqV' + i);
      if (ve) ve.textContent = (v > 0 ? '+' : '') + v.toFixed(1);
    });
  }

  /* ========================================================= 自定义工作台保存与渲染 */
  function scheduleSaveNodes() {
    $('saveBadge').textContent = '调音中…';
    clearTimeout(state.saveTimer);
    state.saveTimer = setTimeout(saveNodesNow, 380);
  }

  async function saveNodesNow() {
    clearTimeout(state.saveTimer);
    state.saveTimer = null;
    var targetKey = activeBenchPreset();
    if (!state.nodes.length || !isCustomPreset(targetKey)) return;
    var confTxt = serializeNodesConf(state.nodes);
    if (document.activeElement !== $('txtIo')) {
      $('txtIo').value = serializeNodesApo(state.nodes);
    }

    if (isSlotPreset(targetKey)) {
      var sid = slotIdOf(targetKey);
      var slotObj = findSlot(sid);
      if (slotObj) slotObj.conf = confTxt;
      renderSlotGrid();
      renderHpSlotStrip();
      if (!state.bin) {
        $('saveBadge').textContent = '预览已保存';
        return;
      }
      state.holdPollUntil = Date.now() + 1400;
      $('saveBadge').textContent = '写入中…';
      var r = await spkeq('slot-save ' + sid + ' "' + toBase64(confTxt) + '"');
      if (r.code === 0 && r.stdout.indexOf('OK') === 0) {
        $('saveBadge').textContent = '已永久生效';
        setTimeout(function () { refresh(false); }, 550);
      } else {
        $('saveBadge').textContent = '写入失败';
        showToast('保存槽位曲线失败', 'err');
      }
      return;
    }

    if (targetKey === 'hp_custom') {
      state.hpConfText = confTxt;
      if (!state.bin) {
        $('saveBadge').textContent = '预览生效';
        return;
      }
      state.holdPollUntil = Date.now() + 1400;
      $('saveBadge').textContent = '写入中…';
      var rh = await spkeq('set-hp-conf-b64 "' + toBase64(confTxt) + '"');
      if (rh.code === 0 && rh.stdout.indexOf('OK') === 0) {
        $('saveBadge').textContent = '已永久生效';
        setTimeout(function () { refresh(false); }, 550);
      } else {
        $('saveBadge').textContent = '写入失败';
        showToast('保存耳机 PEQ 失败', 'err');
      }
      return;
    }

    state.legacyConf = confTxt;
    if (!state.bin) {
      $('saveBadge').textContent = '预览生效';
      return;
    }
    state.holdPollUntil = Date.now() + 1400;
    $('saveBadge').textContent = '写入中…';
    var r2 = await spkeq('set-conf-b64 "' + toBase64(confTxt) + '"');
    if (r2.code === 0 && r2.stdout.indexOf('OK') === 0) {
      $('saveBadge').textContent = '已永久生效';
      setTimeout(function () { refresh(false); }, 550);
    } else {
      $('saveBadge').textContent = '写入失败';
      showToast('保存自定义曲线失败', 'err');
    }
  }

  async function selectHpPreset(key, label) {
    if (state.saveTimer) await saveNodesNow();
    state.hpPreset = key;
    state.editingCustom = false;
    state.loadedSlotKey = null;
    loadNodesForPreset(key, true);
    renderWorkbench();
    renderSlotGrid();
    drawCanvas();
    if (!state.bin) {
      showToast('耳机纯净 EQ 已切换：' + (label || getPresetLabel(key)) + '（预览）');
      return;
    }
    state.holdPollUntil = Date.now() + 1600;
    var r = await spkeq('set-multi hp_preset=' + key + ' hp_eq_on=1');
    if (r.code === 0) {
      showToast('耳机纯净 EQ 已切换并启用：' + (label || getPresetLabel(key)));
      setTimeout(function () { refresh(false); }, 500);
    } else {
      showToast('切换耳机槽位失败', 'err');
    }
  }

  function renderHpSlotStrip() {
    var strip = $('hpSlotStrip');
    if (!strip) return;
    var isHp = (state.benchScene === 'hp');
    strip.classList.toggle('hidden', !isHp);
    if (!isHp) return;
    strip.innerHTML = '';

    if (state.hpPreset === 'hp_custom') {
      var leg = document.createElement('button');
      leg.type = 'button';
      leg.className = 'hp-slot-pill active';
      leg.textContent = '耳机默认槽';
      leg.addEventListener('click', function () { selectHpPreset('hp_custom', '耳机默认槽'); });
      strip.appendChild(leg);
    }

    state.slots.forEach(function (s) {
      var key = 'slot:' + s.id;
      var btn = document.createElement('button');
      btn.type = 'button';
      btn.className = 'hp-slot-pill' + (state.hpPreset === key ? ' active' : '');
      btn.textContent = s.name;
      btn.addEventListener('click', function () { selectHpPreset(key, s.name); });
      strip.appendChild(btn);
    });

    if (state.slots.length < MAX_SLOTS) {
      var add = document.createElement('button');
      add.type = 'button';
      add.className = 'hp-slot-pill add';
      add.textContent = '+ 新建耳机槽位 (' + state.slots.length + '/' + MAX_SLOTS + ')';
      add.addEventListener('click', function () { openSlotModal('create', null, 'flat', ''); });
      strip.appendChild(add);
    }
  }

  function renderWorkbench() {
    var isHp = (state.benchScene === 'hp');
    var benchKey = activeBenchPreset();
    var isCustom = isCustomPreset(benchKey);
    var isEditing = isCustom && state.editingCustom;
    var isSlot = isSlotPreset(benchKey);
    var st = (state.data && state.data.status) || {};
    var curName = getPresetLabel(benchKey);

    if ($('segBenchScene')) setSeg('segBenchScene', state.benchScene);
    if ($('benchSceneTag')) {
      $('benchSceneTag').className = 'bench-scene-tag' + (isHp ? ' hp' : '');
      $('benchSceneTag').textContent = isHp
        ? (st.hpEqOn ? '纯净 EQ · 零外放算法' : '纯净 EQ · 当前暂停')
        : '双扬 1012H + 1216';
    }
    renderHpSlotStrip();

    if (isCustom && state.loadedSlotKey !== benchKey) loadNodesForPreset(benchKey, true);
    var isRaw = isCustom && !!state.isRawCurve && state.rawCurve && state.rawCurve.length > 0;
    if (isRaw) isEditing = false;

    $('customWorkbench').classList.toggle('hidden', !isEditing);
    $('canvasStage').style.touchAction = isEditing ? 'none' : 'pan-y';
    $('btnCopyToCustom').classList.toggle('hidden', isCustom || isHp);
    $('btnEditCustom').classList.toggle('hidden', !isCustom || isEditing);
    $('btnSaveCustom').classList.toggle('hidden', !isEditing);
    $('btnUndo').classList.toggle('hidden', !isEditing);
    $('btnRedo').classList.toggle('hidden', !isEditing);
    $('graphTitle').textContent = curName;

    if (isRaw) {
      var rMin = 99, rMax = -99;
      for (var ri = 0; ri < state.rawCurve.length; ri++) {
        if (state.rawCurve[ri].g < rMin) rMin = state.rawCurve[ri].g;
        if (state.rawCurve[ri].g > rMax) rMax = state.rawCurve[ri].g;
      }
      var metaParts = [state.rawCurve.length + ' 段 1:1 原版直通'];
      metaParts.push(rMin.toFixed(1) + ' ~ ' + (rMax >= 0 ? '+' : '') + rMax.toFixed(1) + ' dB');
      if (state.rawCurveMeta && Math.abs(state.rawCurveMeta.preamp) > 0.01) {
        metaParts.push('Preamp ' + (state.rawCurveMeta.preamp > 0 ? '+' : '') + state.rawCurveMeta.preamp.toFixed(1) + 'dB');
      }
      if (state.rawCurveMeta && state.rawCurveMeta.limiter) {
        metaParts.push('Lim ' + state.rawCurveMeta.limiter);
      }
      $('graphHint').textContent = metaParts.join(' · ') + '（零拟合无损直通）';
    } else if (isHp) {
      $('graphHint').textContent = isEditing
        ? '耳机纯净 EQ 编辑中 · 零外放校准/虚拟低音/压缩干扰，拖点实时生效'
        : ('纯净直通曲线 · 仅对蓝牙/有线耳机生效' + (st.hpEqOn ? '（已开启）' : '（当前已关闭开关）'));
    } else if (isEditing) {
      if (st.activeAppPkg && st.activeAppTarget !== state.preset) {
        $('graphHint').textContent = '编辑中 · 当前正由「' + (st.activeAppLabel || st.activeAppPkg) + '」专属规则接管';
      } else {
        $('graphHint').textContent = '直拖圆点或滑推子实时试听 · 调完点右侧「保存」锁定';
      }
    } else if (isCustom) {
      var calTxt = st.externalRoute
        ? '耳机纯净 EQ（已自动跳过扬声器校准）'
        : ((st.asym !== false) ? '已自动叠加双扬声场校准' : '纯自定义曲线（双扬校准已关）');
      if (st.activeAppPkg && st.activeAppTarget !== state.preset) {
        $('graphHint').textContent = '已锁定防误触 · 当前由「' + (st.activeAppLabel || st.activeAppPkg) + '」接管';
      } else {
        $('graphHint').textContent = '已锁定防误触 · ' + calTxt;
      }
    } else if (st.activeAppPkg) {
      $('graphHint').textContent = '当前由「' + (st.activeAppLabel || st.activeAppPkg) + '」专属接管：' + getPresetLabel(st.activeAppTarget);
    } else {
      $('graphHint').textContent = '系统级常驻生效，免后台 · 插耳机自动避让';
    }

    if (isCustom && state.loadedSlotKey !== benchKey) loadNodesForPreset(benchKey, true);
    if (!isEditing) {
      closeFilterMenu();
      return;
    }

    $('slotBarTag').textContent = isHp ? '耳机纯净槽' : (isSlot ? '自定义槽位' : '经典配置');
    $('slotBarName').textContent = curName;
    $('btnSlotRename').classList.toggle('hidden', !isSlot);
    $('btnSlotDelete').classList.toggle('hidden', !isSlot);
    $('btnSlotSaveAs').classList.toggle('hidden', isSlot);

    var delBtn = $('btnSlotDelete');
    var curSid = slotIdOf(benchKey);
    var confirming = isSlot && state.delSlotPendingId === curSid;
    delBtn.classList.toggle('confirm', confirming);
    delBtn.textContent = confirming ? '确认删除？' : '删除';

    if (!state.nodes.length) loadNodesForPreset(benchKey, true);
    if (state.selIdx >= state.nodes.length) state.selIdx = 0;

    syncUndoButtons();
    if (!state.faderDragging) {
      renderPeqRack();
      syncGeqBoard();
    }
    if (document.activeElement !== $('txtIo')) {
      $('txtIo').value = serializeNodesApo(state.nodes);
    }
  }

  /* ========================================================= 动态多槽位网格（奇偶对称） */
  function renderSlotGrid() {
    var grid = $('slotGrid');
    grid.innerHTML = '';
    $('slotCount').textContent = state.slots.length + ' / ' + MAX_SLOTS;

    if (state.preset === 'custom') {
      var leg = document.createElement('button');
      leg.type = 'button';
      leg.className = 'slot-card active';
      var lt = document.createElement('div'); lt.className = 'p-top';
      var ln = document.createElement('span'); ln.className = 'p-name'; ln.textContent = '经典自定义';
      var ltag = document.createElement('span'); ltag.className = 'p-tag custom'; ltag.textContent = '旧版';
      lt.appendChild(ln); lt.appendChild(ltag);
      var ld = document.createElement('div'); ld.className = 'p-desc'; ld.textContent = '沿用旧版配置，可另存为命名槽位';
      leg.appendChild(lt); leg.appendChild(ld);
      grid.appendChild(leg);
    }

    state.slots.forEach(function (s) {
      var key = 'slot:' + s.id;
      var isSpkAct = (state.preset === key);
      var isHpAct = (state.hpPreset === key);
      var isBenchAct = (state.benchScene === 'hp') ? isHpAct : isSpkAct;
      var card = document.createElement('button');
      card.type = 'button';
      card.className = 'slot-card' + (isBenchAct ? ' active' : '');
      card.setAttribute('data-slot', s.id);

      var top = document.createElement('div'); top.className = 'p-top';
      var nm = document.createElement('span'); nm.className = 'p-name'; nm.textContent = s.name;
      top.appendChild(nm);
      if (isSpkAct || isHpAct) {
        var tg = document.createElement('span'); tg.className = 'p-tag custom';
        tg.textContent = (isSpkAct && isHpAct) ? '双场景' : (isHpAct ? '耳机 EQ' : '外放中');
        top.appendChild(tg);
      }
      var desc = document.createElement('div'); desc.className = 'p-desc';
      var rawParsed = parseRawCurveText(s.conf);
      if (rawParsed) {
        desc.textContent = rawParsed.pts.length + ' 段 1:1 原版直通 · ' + (isBenchAct ? '当前生效' : '点选切换');
      } else {
        var parsed = parseEqText(s.conf);
        var onCnt = parsed.filter(function (x) { return x.on !== false; }).length;
        desc.textContent = parsed.length > 0
          ? (onCnt + ' / ' + parsed.length + ' 段启用 · ' + (isBenchAct ? (state.editingCustom ? '编辑中' : '当前生效，点上方编辑') : '点选切换'))
          : ('平直曲线 · ' + (isBenchAct ? (state.editingCustom ? '编辑中' : '点上方编辑调音') : '点选切换'));
      }

      card.appendChild(top);
      card.appendChild(desc);
      card.addEventListener('click', function () { selectPreset(key, s.name); });
      grid.appendChild(card);
    });

    if (state.slots.length < MAX_SLOTS) {
      var add = document.createElement('button');
      add.type = 'button';
      add.className = 'slot-add';
      var plus = document.createElement('span'); plus.className = 'plus-ico'; plus.textContent = '+';
      var txt = document.createElement('span'); txt.textContent = state.slots.length === 0 ? '新建自定义调音' : '新建槽位';
      add.appendChild(plus); add.appendChild(txt);
      if (state.slots.length === 0) {
        var sub = document.createElement('span'); sub.className = 'slot-add-sub'; sub.textContent = '20Hz–20kHz 自由调音';
        add.appendChild(sub);
      }
      add.addEventListener('click', function () { openSlotModal('create', null, 'flat', ''); });
      grid.appendChild(add);
    }
  }

  function highlightPresetCards() {
    var isHp = (state.benchScene === 'hp');
    var cards = $('presetGrid').querySelectorAll('.p-card');
    for (var i = 0; i < cards.length; i++) {
      cards[i].classList.toggle('active', !isHp && cards[i].getAttribute('data-preset') === state.preset);
    }
    renderSlotGrid();
  }

  function selectPreset(presetKey, label) {
    if (state.benchScene === 'hp' && isSlotPreset(presetKey)) {
      selectHpPreset(presetKey, label);
      return;
    }
    if (state.saveTimer) saveNodesNow();
    state.benchScene = 'spk';
    state.isRawCurve = false;
    state.rawCurve = [];
    state.rawCurveMeta = null;
    state.delSlotPendingId = null;
    clearTimeout(state.delSlotTimer);
    closeFilterMenu();
    if (presetKey !== state.preset) state.editingCustom = false;
    state.preset = presetKey;
    state.loadedSlotKey = null;
    if (isCustomPreset(presetKey)) loadNodesForPreset(presetKey, true);
    highlightPresetCards();
    renderWorkbench();
    drawCanvas();
    setParam('preset', presetKey, '已切换：' + (label || getPresetLabel(presetKey)));
  }

  /* ========================================================= 弹窗管理 */
  function openModal(id) {
    closeFilterMenu();
    $(id).classList.remove('hidden');
    document.body.classList.add('modal-open');
  }
  function closeModal(id) {
    $(id).classList.add('hidden');
    if ($('slotModal').classList.contains('hidden') && $('appModal').classList.contains('hidden')) {
      document.body.classList.remove('modal-open');
    }
  }

  function openSlotModal(mode, targetId, tpl, defaultName) {
    state.slotModalMode = mode;
    state.slotModalTargetId = targetId || null;
    state.slotModalTpl = tpl || 'flat';

    var isRename = (mode === 'rename');
    var isSaveAs = (mode === 'saveas');
    $('slotModalTitle').textContent = isRename ? '重命名调音槽位' : (isSaveAs ? '另存为新槽位' : '新建自定义调音');
    $('btnSlotModalConfirm').textContent = isRename ? '保存名称' : '创建并开始调音';
    $('slotTplWrap').classList.toggle('hidden', isRename || isSaveAs);
    $('inSlotName').value = defaultName || '';

    var pills = $('slotTplGrid').querySelectorAll('.tpl-pill');
    for (var i = 0; i < pills.length; i++) {
      pills[i].classList.toggle('active', pills[i].getAttribute('data-tpl') === state.slotModalTpl);
    }

    openModal('slotModal');
    setTimeout(function () { $('inSlotName').focus(); }, 60);
  }

  async function confirmSlotModal() {
    var name = $('inSlotName').value.replace(/[\r\n\t]/g, ' ').trim();
    if (state.slotModalMode === 'rename') {
      if (!name) { showToast('请输入槽位名称', 'warn'); return; }
      var sid = state.slotModalTargetId;
      var slot = findSlot(sid);
      if (!state.bin) {
        if (slot) slot.name = name;
        closeModal('slotModal');
        renderSlotGrid(); renderWorkbench(); renderAppRules();
        showToast('已重命名为：' + name + '（预览）');
        return;
      }
      state.holdPollUntil = Date.now() + 1500;
      var r = await spkeq('slot-rename ' + sid + ' "' + toBase64(name) + '"');
      if (r.code === 0 && r.stdout.indexOf('OK') === 0) {
        if (slot) slot.name = name;
        closeModal('slotModal');
        renderSlotGrid(); renderWorkbench(); renderAppRules();
        showToast('已重命名为：' + name);
        setTimeout(function () { refresh(false); }, 450);
      } else {
        showToast('重命名失败：' + (r.stdout || r.stderr), 'err');
      }
      return;
    }

    if (state.slots.length >= MAX_SLOTS) {
      showToast('最多可创建 ' + MAX_SLOTS + ' 个自定义槽位', 'warn');
      return;
    }
    var initNodes = (state.slotModalMode === 'saveas' && state.nodes.length)
      ? cloneNodes(state.nodes)
      : cloneBlueprint(state.slotModalTpl);
    var confTxt = serializeNodesConf(initNodes);
    var finalName = name || ('自定义 ' + (state.slots.length + 1));

    var isHpCreate = (state.benchScene === 'hp');
    if (!state.bin) {
      var nid = 's' + (++state.previewSlotSeq);
      state.slots.push({ id: nid, name: finalName, conf: confTxt });
      if (isHpCreate) state.hpPreset = 'slot:' + nid; else state.preset = 'slot:' + nid;
      state.nodes = initNodes;
      state.selIdx = 0;
      state.loadedSlotKey = 'slot:' + nid;
      state.editingCustom = true;
      resetHistory();
      closeModal('slotModal');
      highlightPresetCards(); renderWorkbench(); renderAppRules(); drawCanvas();
      showToast('已新建槽位：' + finalName + '（预览）');
      $('graphCard').scrollIntoView({ behavior: 'smooth', block: 'start' });
      return;
    }

    state.holdPollUntil = Date.now() + 1800;
    var rc = await spkeq('slot-create "' + toBase64(finalName) + '" "' + toBase64(confTxt) + '"' + (isHpCreate ? ' hp_preset' : ''));
    if (rc.code === 0 && rc.stdout.indexOf('OK ') === 0) {
      var createdId = rc.stdout.trim().split(/\s+/)[1];
      state.slots.push({ id: createdId, name: finalName, conf: confTxt });
      if (isHpCreate) state.hpPreset = 'slot:' + createdId; else state.preset = 'slot:' + createdId;
      state.nodes = initNodes;
      state.selIdx = 0;
      state.loadedSlotKey = 'slot:' + createdId;
      state.editingCustom = true;
      resetHistory();
      closeModal('slotModal');
      highlightPresetCards(); renderWorkbench(); renderAppRules(); drawCanvas();
      showToast(isHpCreate ? ('已新建耳机纯净槽「' + finalName + '」，拖点即可实时调音') : ('已新建「' + finalName + '」，调完点右上角保存即可锁定'));
      $('graphCard').scrollIntoView({ behavior: 'smooth', block: 'start' });
      setTimeout(function () { refresh(false); }, 650);
    } else {
      showToast('新建槽位失败：' + (rc.stdout || rc.stderr), 'err');
    }
  }

  async function handleDeleteActiveSlot() {
    var benchKey = activeBenchPreset();
    var isHpDel = (state.benchScene === 'hp');
    var sid = slotIdOf(benchKey);
    if (!sid) return;
    if (state.delSlotPendingId !== sid) {
      state.delSlotPendingId = sid;
      renderWorkbench();
      showToast('再次点击「确认删除？」将移除该槽位及对应应用规则', 'warn');
      clearTimeout(state.delSlotTimer);
      state.delSlotTimer = setTimeout(function () {
        state.delSlotPendingId = null;
        renderWorkbench();
      }, 4000);
      return;
    }
    clearTimeout(state.delSlotTimer);
    state.delSlotPendingId = null;

    var slot = findSlot(sid);
    var delName = slot ? slot.name : sid;
    var dropKey = 'slot:' + sid;

    if (!state.bin) {
      state.slots = state.slots.filter(function (x) { return x.id !== sid; });
      state.appRules = state.appRules.filter(function (x) { return x.target !== dropKey; });
      if (state.preset === dropKey) state.preset = 'dolby_plus';
      if (state.hpPreset === dropKey) state.hpPreset = 'hp_custom';
      state.editingCustom = false;
      state.loadedSlotKey = null;
      highlightPresetCards(); renderWorkbench(); renderAppRules(); drawCanvas();
      showToast('已删除槽位：' + delName + '（预览）');
      return;
    }

    state.holdPollUntil = Date.now() + 1800;
    var rd = await spkeq('slot-delete ' + sid);
    if (rd.code === 0 && rd.stdout.indexOf('OK') === 0) {
      state.slots = state.slots.filter(function (x) { return x.id !== sid; });
      state.appRules = state.appRules.filter(function (x) { return x.target !== dropKey; });
      if (state.preset === dropKey) state.preset = 'dolby_plus';
      if (state.hpPreset === dropKey) state.hpPreset = 'hp_custom';
      state.editingCustom = false;
      state.loadedSlotKey = null;
      highlightPresetCards(); renderWorkbench(); renderAppRules(); drawCanvas();
      showToast('已删除「' + delName + '」' + (isHpDel ? '' : '，切回杜比声场精校'));
      setTimeout(function () { refresh(false); }, 650);
    } else {
      showToast('删除失败：' + (rd.stdout || rd.stderr), 'err');
    }
  }

  /* ========================================================= 应用专属音效 UI */
  function fillTargetSelect(sel, selectedVal) {
    sel.innerHTML = '';
    var gBuiltin = document.createElement('optgroup');
    gBuiltin.label = '内置预设';
    BUILTIN_PRESETS.forEach(function (p) {
      var o = document.createElement('option');
      o.value = p.id; o.textContent = p.name;
      gBuiltin.appendChild(o);
    });
    sel.appendChild(gBuiltin);

    if (state.slots.length > 0) {
      var gSlots = document.createElement('optgroup');
      gSlots.label = '我的调音槽位';
      state.slots.forEach(function (s) {
        var o = document.createElement('option');
        o.value = 'slot:' + s.id; o.textContent = s.name;
        gSlots.appendChild(o);
      });
      sel.appendChild(gSlots);
    }

    if (selectedVal === 'custom') {
      var oLeg = document.createElement('option');
      oLeg.value = 'custom'; oLeg.textContent = '经典自定义';
      sel.appendChild(oLeg);
    }

    var gSpecial = document.createElement('optgroup');
    gSpecial.label = '直出模式';
    var oBp = document.createElement('option');
    oBp.value = 'bypass'; oBp.textContent = '原厂直出（暂停音效）';
    gSpecial.appendChild(oBp);
    sel.appendChild(gSpecial);

    sel.value = selectedVal || 'dolby_plus';
    if (!sel.value) sel.value = 'dolby_plus';
  }

  function renderAppRules() {
    var st = (state.data && state.data.status) || {};
    var activePkg = st.activeAppPkg || '';
    $('swAppAuto').checked = state.appAuto;
    $('appRulesBody').classList.toggle('paused', !state.appAuto);

    var pill = $('appLivePill');
    if (activePkg && state.appAuto) {
      var isBp = (st.activeAppTarget === 'bypass');
      var fTag = frameLabel(Number(st.activeAppFrameMs || 0));
      var vTag = (st.activeAppVolPct != null && Number(st.activeAppVolPct) >= 0) ? ('音量 ' + st.activeAppVolPct + '%') : '';
      var mTag = mbcModeLabel(st.activeAppMbcMode || '');
      $('appLiveText').textContent = '正在生效：' + (st.activeAppLabel || activePkg)
        + ' → ' + getPresetLabel(st.activeAppTarget)
        + (vTag ? (' · ' + vTag) : '')
        + (mTag ? (' · ' + mTag) : '')
        + (fTag ? (' · ' + fTag) : '');
      pill.className = 'app-live-pill' + (isBp ? ' bypass' : '');
    } else {
      pill.classList.add('hidden');
    }

    var box = $('appRuleList');
    if (document.activeElement && box.contains(document.activeElement) && document.activeElement.tagName === 'SELECT') {
      return;
    }
    box.innerHTML = '';

    if (!state.appRules.length) {
      var empty = document.createElement('div');
      empty.className = 'app-empty';
      empty.textContent = '暂未设置专属应用 · 可为音乐、听书、视频或游戏单独指定音效';
      box.appendChild(empty);
      return;
    }

    state.appRules.forEach(function (r) {
      var row = document.createElement('div');
      var isHit = (state.appAuto && activePkg && activePkg === r.pkg);
      row.className = 'app-rule-row' + (isHit ? ' matching' : '');

      var top = document.createElement('div'); top.className = 'arr-top';
      var idWrap = document.createElement('div'); idWrap.className = 'arr-id';
      var av = document.createElement('span'); av.className = 'app-avatar'; av.textContent = avatarChar(r.label || r.pkg);
      var meta = document.createElement('div'); meta.className = 'app-meta';
      var nl = document.createElement('div'); nl.className = 'app-name-line';
      var nm = document.createElement('span'); nm.className = 'app-name'; nm.textContent = r.label || r.pkg;
      nl.appendChild(nm);
      if (isHit) {
        var mb = document.createElement('span'); mb.className = 'match-badge'; mb.textContent = '生效中';
        nl.appendChild(mb);
      }
      var pk = document.createElement('div'); pk.className = 'app-pkg'; pk.textContent = r.pkg;
      meta.appendChild(nl); meta.appendChild(pk);
      idWrap.appendChild(av); idWrap.appendChild(meta);

      var del = document.createElement('button');
      del.type = 'button'; del.className = 'row-del-btn';
      del.setAttribute('aria-label', '删除规则'); del.textContent = '✕';
      del.addEventListener('click', function () { deleteAppRule(r.pkg, r.label); });
      top.appendChild(idWrap); top.appendChild(del);

      var rVol = (r.volPct != null && Number(r.volPct) >= 0) ? Number(r.volPct) : -1;
      var rMbc = r.mbcMode || '';
      var rBt = r.btMode || '';
      var showFrame = isCompatFrameUiVisible();
      var ctrls = document.createElement('div');
      ctrls.className = 'arr-controls' + (showFrame ? '' : ' no-frame');
      var selT = document.createElement('select'); selT.className = 'pill-select';
      fillTargetSelect(selT, r.target);
      selT.addEventListener('change', function () {
        upsertAppRule(r.pkg, selT.value, r.frameMs || 0, r.label || r.pkg, rVol, rMbc, rBt);
      });

      var selF = document.createElement('select');
      selF.className = 'pill-select compact' + (showFrame ? '' : ' hidden');
      [[0, '延迟：跟随'], [10, '低延迟'], [20, '均衡'], [40, '高解析']].forEach(function (pair) {
        var o = document.createElement('option');
        o.value = String(pair[0]); o.textContent = pair[1];
        selF.appendChild(o);
      });
      selF.value = String(r.frameMs || 0);
      selF.addEventListener('change', function () {
        upsertAppRule(r.pkg, r.target, Number(selF.value), r.label || r.pkg, rVol, rMbc, rBt);
      });

      var selV = document.createElement('select'); selV.className = 'pill-select compact';
      var volOpts = [[-1, '音量：跟随'], [20, '音量 20%'], [30, '音量 30%'], [40, '音量 40%'],
        [50, '音量 50%'], [60, '音量 60%'], [70, '音量 70%'], [80, '音量 80%'], [90, '音量 90%'], [100, '音量 100%']];
      if (rVol >= 0 && !volOpts.some(function (x) { return x[0] === rVol; })) volOpts.push([rVol, '音量 ' + rVol + '%']);
      volOpts.forEach(function (pair) {
        var o = document.createElement('option');
        o.value = String(pair[0]); o.textContent = pair[1];
        selV.appendChild(o);
      });
      selV.value = String(rVol);
      selV.addEventListener('change', function () {
        upsertAppRule(r.pkg, r.target, r.frameMs || 0, r.label || r.pkg, Number(selV.value), rMbc, rBt);
      });

      var selM = document.createElement('select'); selM.className = 'pill-select compact';
      [['', '动态：跟随'], ['standard', '动态：标准'], ['night', '动态：夜间'], ['cinema', '动态：影院']].forEach(function (pair) {
        var o = document.createElement('option');
        o.value = pair[0]; o.textContent = pair[1];
        selM.appendChild(o);
      });
      selM.value = rMbc;
      selM.addEventListener('change', function () {
        upsertAppRule(r.pkg, r.target, r.frameMs || 0, r.label || r.pkg, rVol, selM.value, rBt);
      });

      var selBt = document.createElement('select'); selBt.className = 'pill-select compact';
      [['', '蓝牙：跟随'], ['lowlat', '蓝牙：低延迟'], ['hires', '蓝牙：高音质']].forEach(function (pair) {
        var o = document.createElement('option');
        o.value = pair[0]; o.textContent = pair[1];
        selBt.appendChild(o);
      });
      selBt.value = rBt;
      selBt.addEventListener('change', function () {
        upsertAppRule(r.pkg, r.target, r.frameMs || 0, r.label || r.pkg, rVol, rMbc, selBt.value);
      });

      ctrls.appendChild(selT); ctrls.appendChild(selF);
      ctrls.appendChild(selV); ctrls.appendChild(selM); ctrls.appendChild(selBt);
      row.appendChild(top); row.appendChild(ctrls);
      box.appendChild(row);
    });
  }

  async function upsertAppRule(pkg, target, frameMs, label, volPct, mbcMode, btMode) {
    var cleanLabel = String(label || pkg).replace(/[\r\n\t]/g, ' ').trim() || pkg;
    var fm = (frameMs === 10 || frameMs === 20 || frameMs === 40) ? frameMs : 0;
    var vp = (volPct != null && Number(volPct) >= 0 && Number(volPct) <= 100) ? Math.round(Number(volPct)) : -1;
    var mm = (mbcMode === 'standard' || mbcMode === 'night' || mbcMode === 'cinema') ? mbcMode : '';
    var bm = (btMode === 'lowlat' || btMode === 'hires') ? btMode : '';
    var item = { pkg: pkg, target: target, frameMs: fm, label: cleanLabel, volPct: vp, mbcMode: mm, btMode: bm };

    function updateLocal() {
      var found = false;
      for (var i = 0; i < state.appRules.length; i++) {
        if (state.appRules[i].pkg === pkg) {
          state.appRules[i] = item;
          found = true; break;
        }
      }
      if (!found) state.appRules.push(item);
    }

    if (!state.bin) {
      updateLocal(); renderAppRules();
      showToast(cleanLabel + ' → ' + getPresetLabel(target) + '（预览）');
      return true;
    }

    state.holdPollUntil = Date.now() + 1500;
    var r = await spkeq('app-set "' + pkg + '" "' + target + '" ' + fm + ' "' + toBase64(cleanLabel) + '" ' + vp + ' "' + (mm || 'follow') + '" "' + (bm || 'follow') + '"');
    if (r.code === 0 && r.stdout.indexOf('OK') === 0) {
      updateLocal(); renderAppRules();
      showToast('已设置：' + cleanLabel + ' → ' + getPresetLabel(target));
      setTimeout(function () { refresh(false); }, 550);
      return true;
    }
    showToast('保存规则失败：' + (r.stdout || r.stderr), 'err');
    return false;
  }

  async function deleteAppRule(pkg, label) {
    if (!state.bin) {
      state.appRules = state.appRules.filter(function (x) { return x.pkg !== pkg; });
      renderAppRules();
      showToast('已移除：' + (label || pkg) + '（预览）');
      return;
    }
    state.holdPollUntil = Date.now() + 1500;
    var r = await spkeq('app-del "' + pkg + '"');
    if (r.code === 0 && r.stdout.indexOf('OK') === 0) {
      state.appRules = state.appRules.filter(function (x) { return x.pkg !== pkg; });
      renderAppRules();
      showToast('已移除「' + (label || pkg) + '」专属音效');
      setTimeout(function () { refresh(false); }, 500);
    } else {
      showToast('移除失败：' + (r.stdout || r.stderr), 'err');
    }
  }

  /* ========================================================= 应用搜索选择器弹窗 */
  async function loadInstalledApps(forceRefresh) {
    if (state.appsLoading) return;
    if (!forceRefresh && Array.isArray(state.appsList) && state.appsList.length > 0) {
      renderAppPickerList(); return;
    }
    state.appsLoading = true;
    $('appPickCount').textContent = forceRefresh ? '正在重新扫描已安装应用…' : '正在读取应用列表…';
    $('appPickerList').innerHTML = '<div class="app-empty" style="margin-top:24px">正在读取手机上的应用列表，首次约需 1–3 秒…</div>';

    if (!state.bin) {
      state.appsList = MOCK_APPS.slice();
      state.appsLoading = false;
      renderAppPickerList();
      return;
    }

    var res = await spkeq(forceRefresh ? 'apps-refresh' : 'apps', 15000);
    state.appsLoading = false;
    if (res.code === 0 && res.stdout) {
      try {
        var parsed = JSON.parse(res.stdout);
        if (Array.isArray(parsed)) {
          state.appsList = parsed;
          renderAppPickerList();
          if (forceRefresh) showToast('已刷新，共读取 ' + parsed.length + ' 个应用');
          return;
        }
      } catch (_) {}
    }
    state.appsList = [];
    $('appPickCount').textContent = '读取失败，请点击右上角刷新重试';
    $('appPickerList').innerHTML = '<div class="app-empty" style="margin-top:24px">未能获取应用列表，请点击「↻ 刷新」重试</div>';
  }

  function renderAppPickerList() {
    var list = state.appsList || [];
    var q = $('inAppSearch').value.trim().toLowerCase();
    $('btnClearSearch').classList.toggle('hidden', !q);
    $('btnToggleSysApps').classList.toggle('active', state.showSysApps);

    var ruleMap = {};
    state.appRules.forEach(function (r) { ruleMap[r.pkg] = r; });

    var filtered = list.filter(function (a) {
      if (q) {
        return (a.n && a.n.toLowerCase().indexOf(q) >= 0)
            || (a.p && a.p.toLowerCase().indexOf(q) >= 0);
      }
      return state.showSysApps || !a.s;
    });

    $('appPickCount').textContent = q
      ? ('匹配到 ' + filtered.length + ' 个应用')
      : ('显示 ' + filtered.length + ' / ' + list.length + ' 个应用');

    var box = $('appPickerList');
    box.innerHTML = '';

    if (!filtered.length) {
      var empty = document.createElement('div');
      empty.className = 'app-empty';
      empty.style.marginTop = '24px';
      empty.textContent = q ? ('没有找到包含「' + $('inAppSearch').value.trim() + '」的应用') : '暂无可显示应用，可尝试点击「显示系统应用」或「刷新」';
      box.appendChild(empty);
      return;
    }

    var frag = document.createDocumentFragment();
    filtered.forEach(function (a) {
      var bound = ruleMap[a.p];
      var isSel = state.pickedApp && state.pickedApp.p === a.p;
      var btn = document.createElement('button');
      btn.type = 'button';
      btn.className = 'app-pick-row' + (isSel ? ' selected' : '');

      var left = document.createElement('div'); left.className = 'arr-id';
      var av = document.createElement('span'); av.className = 'app-avatar'; av.textContent = avatarChar(a.n || a.p);
      var meta = document.createElement('div'); meta.className = 'app-meta';
      var nm = document.createElement('div'); nm.className = 'app-name'; nm.textContent = a.n || a.p;
      var pk = document.createElement('div'); pk.className = 'app-pkg'; pk.textContent = a.p;
      meta.appendChild(nm); meta.appendChild(pk);
      left.appendChild(av); left.appendChild(meta);
      btn.appendChild(left);

      if (bound) {
        var tag = document.createElement('span'); tag.className = 'app-pick-tag bound';
        tag.textContent = getPresetLabel(bound.target);
        btn.appendChild(tag);
      } else if (a.s) {
        var stag = document.createElement('span'); stag.className = 'app-pick-tag'; stag.textContent = '系统';
        btn.appendChild(stag);
      }

      btn.addEventListener('click', function () {
        state.pickedApp = a;
        $('assignAppName').textContent = a.n || a.p;
        $('assignAppPkg').textContent = a.p;
        fillTargetSelect($('selAssignTarget'), bound ? bound.target : (isCustomPreset(state.preset) ? state.preset : 'dolby_plus'));
        $('selAssignFrame').value = String(bound ? (bound.frameMs || 0) : 0);
        $('selAssignVol').value = String((bound && bound.volPct != null) ? bound.volPct : -1);
        $('selAssignMbc').value = (bound && bound.mbcMode) ? bound.mbcMode : '';
        $('appAssignBar').classList.remove('hidden');
        renderAppPickerList();
      });
      frag.appendChild(btn);
    });
    box.appendChild(frag);
  }

  function openAppPicker() {
    state.pickedApp = null;
    $('inAppSearch').value = '';
    $('btnClearSearch').classList.add('hidden');
    $('appAssignBar').classList.add('hidden');
    openModal('appModal');
    loadInstalledApps(false);
    setTimeout(function () { $('inAppSearch').focus(); }, 100);
  }

  /* ========================================================= 主 UI 状态同步 */
  var ROUTE_ZH = {
    speaker: '内置扬声器', speaker_safe: '安全扬声器', bt_a2dp: '蓝牙耳机',
    ble_headset: '蓝牙 LE 耳机', bt_sco: '蓝牙通话', usb_headset: 'USB 耳机',
    usb_device: 'USB 解码/小尾巴', wired_headset: '有线耳麦', wired_headphones: '有线耳机',
    earpiece: '听筒', unknown: '内置扬声器'
  };
  var PA_ZH = {
    tfa9874_stock: 'TFA9874×2 原厂', stock: '原厂未开启', active: '硬件增压中', standby_bypass: '耳机避让待机',
    low_batt_fallback: '低电自动回退原厂', watchdog_tripped: '过载保护已熔断',
    unavailable: '未检测到功放', write_failed: '写入未通过'
  };

  function isCompatFrameUiVisible() {
    var st = (state.data && state.data.status) || null;
    if (!st) return false;
    return st.engineMode === 'fft' || st.activeEngine === 'compat_fft' || !!st.nativeFused || st.nativeAvailable === false;
  }

  function syncFrameModeVisibility() {
    var show = isCompatFrameUiVisible();
    $('frameModeWrap').classList.toggle('hidden', !show);
    var af = $('selAssignFrame');
    if (af) {
      af.classList.toggle('hidden', !show);
      if (af.parentElement) af.parentElement.classList.toggle('no-frame', !show);
    }
  }

  function renderBundle(bundle) {
    state.data = bundle;
    var st = bundle.status || {};
    var running = !!bundle.running;
    var off = !!bundle.masterOff;
    var active = running && !off && !!st.active;

    if (Array.isArray(bundle.slots)) state.slots = bundle.slots;
    if (Array.isArray(bundle.appRules)) state.appRules = bundle.appRules;
    if (typeof bundle.customConf === 'string') state.legacyConf = bundle.customConf;
    state.appAuto = (st.appAuto !== false);

    if (st.version) $('verTag').textContent = String(st.version).replace(/^v(\d+\.\d+)\.0$/, 'v$1');

    var dot = $('statusDot'), pBtn = $('btnMaster'), abBtn = $('btnAB');
    var isNativeLive = (st.activeEngine === 'native_iir');
    var engShort = isNativeLive ? '自研引擎 · 1.5 ms' : ('系统兼容 · ' + (st.effectiveFrameMs || st.frameMs || 20) + ' ms');
    var devDisplay = (st.routeDeviceName && st.routeDeviceName.trim())
      ? st.routeDeviceName.trim()
      : (ROUTE_ZH[st.routeName] || '外部音频');
    if (!running) {
      dot.className = 'dot off'; pBtn.className = 'power-btn off'; $('masterTxt').textContent = '已停止';
      $('statusSub').textContent = '音效服务未运行，点击右上角开启';
    } else if (off) {
      dot.className = 'dot off'; pBtn.className = 'power-btn off'; $('masterTxt').textContent = '已关闭';
      $('statusSub').textContent = state.abComparing ? '原厂对比中 · 再次点击恢复调音' : '已暂停音效，当前为手机原厂声音';
    } else if (st.bypassReason === 'call_mode' || st.reason === 'CALL_MODE') {
      dot.className = 'dot bypass'; pBtn.className = 'power-btn on'; $('masterTxt').textContent = '开启';
      $('statusSub').textContent = '通话 / VoIP 语音中 · 已自动直通原厂';
    } else if (st.reason === 'APP_BYPASS' && st.activeAppPkg) {
      dot.className = 'dot bypass'; pBtn.className = 'power-btn on'; $('masterTxt').textContent = '开启';
      $('statusSub').textContent = '正在播放 ' + (st.activeAppLabel || st.activeAppPkg) + ' · 原厂直出';
    } else if (!active) {
      dot.className = 'dot bypass'; pBtn.className = 'power-btn on'; $('masterTxt').textContent = '开启';
      $('statusSub').textContent = '检测到 ' + devDisplay + '，纯净直出';
    } else if (st.activeAppPkg) {
      dot.className = 'dot on'; pBtn.className = 'power-btn on'; $('masterTxt').textContent = '开启';
      $('statusSub').textContent = (st.activeAppLabel || st.activeAppPkg) + ' → ' + getPresetLabel(st.activeAppTarget) + ' · ' + engShort;
    } else {
      dot.className = 'dot on'; pBtn.className = 'power-btn on'; $('masterTxt').textContent = '开启';
      $('statusSub').textContent = st.externalRoute
        ? ('纯净 EQ · ' + devDisplay + '（已跳过扬声器校准）')
        : ('生效中 · ' + engShort);
    }

    state.abComparing = off;
    abBtn.classList.toggle('comparing', off);
    abBtn.textContent = off ? '切回调音' : '原厂对比';

    var curPreset = st.preset || 'dolby_plus';
    var curHpPreset = st.hpPreset || 'hp_custom';
    if (!state.benchSceneInited) {
      state.benchSceneInited = true;
      if (st.externalRoute && st.hpEqOn) state.benchScene = 'hp';
    }
    if (Date.now() < state.holdPollUntil) {
      if (curPreset !== state.preset) curPreset = state.preset;
      if (curHpPreset !== state.hpPreset) curHpPreset = state.hpPreset;
    }
    var prevBenchKey = activeBenchPreset();
    state.preset = curPreset;
    state.hpPreset = curHpPreset;
    var nextBenchKey = activeBenchPreset();
    var presetChanged = (nextBenchKey !== prevBenchKey);
    if (presetChanged) state.editingCustom = false;
    if (isCustomPreset(nextBenchKey) && state.draggingIdx < 0 && !state.faderDragging && !state.saveTimer) {
      if (presetChanged || state.loadedSlotKey !== nextBenchKey) {
        loadNodesForPreset(nextBenchKey, true);
      }
    }
    highlightPresetCards();
    renderAppRules();

    setSeg('segDrive', String(st.drive != null ? st.drive : 1));
    setSeg('segFrame', String(st.frameMs || 20));
    setSeg('segMbcMode', st.mbcMode || 'standard');
    setSeg('segEngine', st.engineMode || 'auto');
    setRange('slBass', 'valBass', st.bassTrim || 0, ' dB', false);
    setRange('slMid', 'valMid', st.midTrim || 0, ' dB', false);
    setRange('slTreble', 'valTreble', st.trebleTrim || 0, ' dB', false);
    setRange('slHpf', 'valHpf', st.hpfHz != null ? st.hpfHz : 115, ' Hz', true);

    var vb = (st.vbass != null) ? Number(st.vbass) : 20;
    var wd = (st.width != null) ? Number(st.width) : 50;
    if (document.activeElement !== $('slVbass')) $('slVbass').value = vb;
    if (document.activeElement !== $('slWidth')) $('slWidth').value = wd;
    paintRange($('slVbass'));
    paintRange($('slWidth'));
    $('valVbass').textContent = vb <= 0 ? '已关闭' : (Math.round(vb) + '%');
    $('valWidth').textContent = wd <= 0 ? '已关闭' : (Math.round(wd) + '%' + (isNativeLive && !st.isLandscape ? ' (待机)' : ''));
    var isExtLive = !!st.externalRoute;
    $('nativeFxBox').classList.toggle('inactive', isExtLive || (running && !isNativeLive && st.activeEngine === 'compat_fft'));
    $('nativeFxPill').textContent = isExtLive ? '耳机已跳过' : (isNativeLive ? '自研 1.5 ms' : '需自研引擎');
    $('tagVbass').className = 'mini-tag' + (!isExtLive && isNativeLive && vb > 0 ? ' live' : '');
    $('tagWidth').className = 'mini-tag' + (!isExtLive && isNativeLive && wd > 0 && st.isLandscape ? ' live' : '');
    $('tagVbass').textContent = isExtLive ? '已跳过' : (isNativeLive ? (vb > 0 ? '生效中' : '已关') : '未激活');
    $('tagWidth').textContent = isExtLive ? '已跳过' : (isNativeLive ? (wd <= 0 ? '已关' : (st.isLandscape ? '横屏生效' : '竖屏收回')) : '未激活');

    var bp = (st.balPort != null) ? Number(st.balPort) : 0;
    var bl = (st.balLand != null) ? Number(st.balLand) : 0;
    if (document.activeElement !== $('slBalPort')) $('slBalPort').value = bp;
    if (document.activeElement !== $('slBalLand')) $('slBalLand').value = bl;
    paintRange($('slBalPort'));
    paintRange($('slBalLand'));
    $('valBalPort').textContent = fmtBalance(bp, false);
    $('valBalLand').textContent = fmtBalance(bl, true);
    $('mbcModeWrap').style.opacity = (st.mbc === false) ? '0.48' : '';
    syncFrameModeVisibility();
    $('btnNativeReset').classList.toggle('hidden', !st.nativeFused);
    $('engineHint').textContent = st.nativeFused
      ? '已触发开机熔断，当前使用系统兼容'
      : (st.engineMode === 'fft'
        ? '已手动切至系统兼容（可随时切回）'
        : (st.nativeAvailable ? '自研低延迟引擎已就绪（1.5 ms）' : '重启后挂载自研引擎，当前使用系统兼容'));
    $('stEngine').textContent = isNativeLive
      ? '自研时域引擎 (1.5 ms)'
      : (st.activeEngine === 'compat_fft' ? ('系统兼容 (' + (st.effectiveFrameMs || st.frameMs || 20) + ' ms)') : '待机 / 已旁路');

    $('swMbc').checked = st.mbc !== false;
    $('swVolAdapt').checked = st.volAdapt !== false;
    $('swAsym').checked = st.asym !== false;
    if ($('swNotifyStatus')) $('swNotifyStatus').checked = st.notifyStatus !== false;
    if ($('swDaxEnhance')) $('swDaxEnhance').checked = st.daxEnhance !== false;
    if ($('swDolbySceneAuto')) $('swDolbySceneAuto').checked = st.dolbySceneAuto !== false;
    $('swAllDev').checked = !!bundle.allDevices;

    // v1.2 机型自检温和提示（非 xaga 机型）+ 杜比基线自检告警条
    var blInfo = st.baseline || {};
    var devWarn = $('deviceWarn');
    if (devWarn) {
      var dismissed = false;
      try { dismissed = sessionStorage.getItem('spkeq_dev_warn_dismissed') === '1'; } catch (_) {}
      var showDevWarn = (blInfo.isXaga === false) && !dismissed;
      devWarn.classList.toggle('hidden', !showDevWarn);
      if (showDevWarn) {
        var dName = blInfo.device || '未知机型';
        $('deviceWarnTitle').textContent = '当前设备 (' + dName + ') 非 xaga · 通用兼容模式';
        $('deviceWarnDesc').textContent = '内置扬声器声学曲线按 Redmi Note 11T Pro (xaga) 腔体实测定制，音效不一定适配本机；自研 1.5 ms 引擎、自定义 PEQ 与杜比总控均正常可用，建议在自定义槽位微调。';
      }
    }
    var blWarn = $('baselineWarn');
    if (blWarn) {
      var badBl = (blInfo.status === 'changed');
      blWarn.classList.toggle('hidden', !badBl);
      if (badBl) {
        $('baselineWarnTitle').textContent = '检测到杜比配置格式不兼容';
        $('baselineWarnDesc').textContent = '当前 SDK ' + (blInfo.sdk || '?') + ' 的 dax-default.xml 非 DAX3 v3 结构，已自动跳过底层杜比增强挂载；自研 1.5 ms 音效引擎仍正常生效。';
      }
    }

    // v1.2 杜比全景声实时总控（支持外放/耳机双场景独立记忆与耳机空间虚拟环绕）
    var db = st.dolby || {};
    var dbProfNames = { 0: '智能', 1: '影院', 2: '音乐', 3: '自定义', 8: '人声' };
    var dbAvail = !!db.available;
    var isHpScene = (db.activeScene === 'headphone' || !!st.externalRoute);
    if ($('dolbyPill')) {
      $('dolbyPill').className = 'dolby-pill' + (dbAvail ? (db.dsOn ? ' live' : ' warn') : '');
      $('dolbyPill').textContent = !dbAvail ? '未连接'
        : (db.dsOn ? ('已开启 · ' + (dbProfNames[db.profile] || db.profileName || ('模式 ' + db.profile))) : '已关闭');
    }
    var isWiredOrUsb = (st.routeName === 'wired_headphones' || st.routeName === 'wired_headset'
      || st.routeName === 'usb_device' || st.routeName === 'usb_headset');
    var is35mm = (st.routeName === 'wired_headphones' || st.routeName === 'wired_headset');
    var wh = st.wiredHiFi || {};
    state.lastWiredHiFi = wh;
    state.lastRouteIsWired = isWiredOrUsb;
    state.lastRouteIs35mm = is35mm;
    state.lastWiredName = st.wiredName || '';
    if ($('dolbyScenePill')) {
      var scEl = $('dolbyScenePill');
      scEl.className = 'dolby-scene-pill' + (isHpScene ? ' hp' : '');
      scEl.style.cursor = is35mm ? 'pointer' : '';
      scEl.title = is35mm ? '点击自定义 3.5mm 有线耳机名称' : '';
      if (isHpScene) {
        var shortDev = devDisplay.length > 18 ? (devDisplay.slice(0, 17) + '…') : devDisplay;
        scEl.textContent = (shortDev || ((st.routeName === 'bt_a2dp' || st.routeName === 'ble_headset') ? '蓝牙耳机场景' : '耳机场景'))
          + (is35mm ? ' ✎' : '');
      } else {
        scEl.textContent = '外放场景';
      }
    }
    var bt = st.btCodec || {};
    state.lastBtCodec = bt;
    var btCodecName = bt.codec || '';
    var btSrKhz = bt.sampleRate ? ((bt.sampleRate % 1000 === 0) ? (bt.sampleRate / 1000) : (bt.sampleRate / 1000).toFixed(1)) : '';
    var btHiRes = /LHDC|LDAC|aptX HD/i.test(btCodecName) || (bt.sampleRate >= 96000);
    var whSrKhz = wh.sampleRate ? ((wh.sampleRate % 1000 === 0) ? (wh.sampleRate / 1000) : (wh.sampleRate / 1000).toFixed(1)) : '';
    if ($('btCodecPill')) {
      var bcEl = $('btCodecPill');
      if (isHpScene && btCodecName) {
        var bcTxt = btCodecName;
        if (btSrKhz) bcTxt += ' · ' + btSrKhz + 'kHz';
        if (bt.bits) bcTxt += '/' + bt.bits + 'bit';
        if (bt.bitrateKbps > 0) bcTxt += ' · ' + bt.bitrateKbps + 'k';
        var hCls = (bt.linkHealth === 'poor' || bt.linkHealth === 'warn') ? bt.linkHealth : 'good';
        bcEl.textContent = '';
        var dot = document.createElement('span');
        dot.className = 'bt-health-dot ' + hCls;
        bcEl.appendChild(dot);
        bcEl.appendChild(document.createTextNode(bcTxt + ' ▾'));
        bcEl.className = 'bt-codec-pill' + (btHiRes ? ' hires' : '');
      } else if (isHpScene && isWiredOrUsb) {
        var isUsbRoute = (st.routeName === 'usb_device' || st.routeName === 'usb_headset');
        var hiResCap = isUsbRoute ? '44.1~384kHz' : '44.1~192kHz';
        var whTxt = wh.hifiState ? 'Hi-Fi 防重采样' : '有线直通';
        if (whSrKhz) whTxt += ' · ' + whSrKhz + 'kHz' + (wh.bits ? ('/' + wh.bits + 'bit') : '');
        else if (wh.policyHiRes) whTxt += ' · ' + hiResCap;
        bcEl.textContent = '';
        var wDot = document.createElement('span');
        wDot.className = 'bt-health-dot good';
        bcEl.appendChild(wDot);
        bcEl.appendChild(document.createTextNode(whTxt));
        bcEl.className = 'bt-codec-pill' + ((wh.hifiState || wh.policyHiRes || wh.sampleRate >= 88200) ? ' hires' : '');
      } else {
        bcEl.className = 'bt-codec-pill hidden';
      }
    }
    if (bundle.hpConf != null) state.hpConfText = String(bundle.hpConf || '');
    if ($('swHpEqOn')) $('swHpEqOn').checked = !!st.hpEqOn;
    var hpRawTxt = '';
    var hpActiveLabel = '';
    if (isSlotPreset(state.hpPreset)) {
      var hpSlotObj = findSlot(slotIdOf(state.hpPreset));
      hpRawTxt = hpSlotObj ? (hpSlotObj.conf || '') : '';
      hpActiveLabel = hpSlotObj ? hpSlotObj.name : getPresetLabel(state.hpPreset);
    } else {
      hpRawTxt = state.hpConfText || '';
      var hpTitleMatch = hpRawTxt.match(/^#\s*(.+)$/m);
      hpActiveLabel = hpTitleMatch ? hpTitleMatch[1].trim() : '耳机独立槽';
    }
    var hpLines = hpRawTxt.split('\n').filter(function (l) {
      var t = l.trim(); return t && t.charAt(0) !== '#';
    });
    if ($('hpEqQuickRow')) {
      $('hpEqQuickRow').classList.toggle('active', !!st.hpEqOn && hpLines.length > 0);
    }
    if ($('hpEqBadge')) {
      $('hpEqBadge').textContent = hpLines.length > 0
        ? (hpLines.length + ' 段' + (st.hpEqOn ? ' · 生效中' : ' · 已暂停'))
        : '未配置';
    }
    if ($('hpEqSub')) {
      $('hpEqSub').textContent = hpLines.length > 0
        ? (hpActiveLabel + ' · 纯净直通无外放算法')
        : '仅蓝牙/有线耳机生效，与外放完全隔离';
    }
    if ($('swBtAutoRestore')) $('swBtAutoRestore').checked = (st.btAutoRestore !== false);
    if ($('swBtSmartAbr')) $('swBtSmartAbr').checked = !!st.btSmartAbr;
    if ($('btCodecModal') && !$('btCodecModal').classList.contains('hidden')) {
      renderBtCodecModal();
    }
    if ($('dolbySub')) {
      $('dolbySub').textContent = (blInfo.daxEnhanced ? '外放增强已挂载 · ' : '')
        + (db.version ? (db.version + ' · ') : '')
        + (!dbAvail && blInfo.status === 'missing'
            ? '当前 ROM 未集成杜比，自研 1.5 ms 引擎独立生效'
            : (isHpScene
                ? (bt.lhdcModActive
                    ? 'lhdcv5-xaga 已协同 · 蓝牙零 EQ 染色 + 双耳空间虚拟环绕'
                    : '蓝牙/耳机零 EQ 染色 · 支持双耳空间虚拟环绕')
                : '外放与耳机独立记忆，切换设备自动同步'));
    }
    if ($('swDolbyOn')) {
      $('swDolbyOn').disabled = !dbAvail;
      $('swDolbyOn').checked = dbAvail && !!db.dsOn;
    }
    if ($('dolbyHpQuickWrap')) {
      $('dolbyHpQuickWrap').classList.toggle('dimmed', !dbAvail);
    }
    if ($('dolbyBody')) {
      $('dolbyBody').classList.toggle('dimmed', !dbAvail || !db.dsOn);
    }
    if ($('segDolbyProfile')) setSeg('segDolbyProfile', String(db.profile != null ? db.profile : 0));
    if ($('segDolbyIeq')) setSeg('segDolbyIeq', String(db.ieqPreset != null ? db.ieqPreset : 0));
    if ($('segDolbyHpPreset')) {
      var hpAct = !db.dsOn ? 'hp_direct'
        : ((db.profile === 1 && db.hvEnabled && db.deEnabled) ? 'hp_cinema'
        : ((db.profile === 2 && db.hvEnabled && db.ieqPreset === 0 && !db.beEnabled) ? 'hp_spatial' : ''));
      setSeg('segDolbyHpPreset', hpAct);
    }
    function syncDolbyCtrl(swId, slId, valId, ctrlId, on, amt) {
      var sw = $(swId), sl = $(slId), vl = $(valId), ct = $(ctrlId);
      if (sw) sw.checked = !!on;
      var v = Math.max(0, Math.min(10, Number(amt || 0)));
      if (sl && document.activeElement !== sl) { sl.value = v; paintRange(sl); }
      if (vl) vl.textContent = on ? (v + ' / 10') : '已关闭';
      if (ct) ct.classList.toggle('off', !on);
    }
    syncDolbyCtrl('swDolbyDe', 'slDolbyDe', 'valDolbyDe', 'ctrlDolbyDe', db.deEnabled, db.deAmount);
    syncDolbyCtrl('swDolbyVl', 'slDolbyVl', 'valDolbyVl', 'ctrlDolbyVl', db.vlEnabled, db.vlAmount);
    syncDolbyCtrl('swDolbyRr', 'slDolbyRr', 'valDolbyRr', 'ctrlDolbyRr', db.rrEnabled, db.rrAmount);
    if ($('swDolbySv')) $('swDolbySv').checked = !!db.svEnabled;
    if ($('swDolbyHv')) $('swDolbyHv').checked = !!db.hvEnabled;
    if ($('swDolbyBe')) $('swDolbyBe').checked = !!db.beEnabled;

    if ($('stDolby')) {
      $('stDolby').textContent = !dbAvail ? '未连接'
        : ((db.dsOn ? '开 · ' : '关 · ') + (dbProfNames[db.profile] || db.profileName || ('#' + db.profile))
           + (isHpScene && db.hvEnabled ? ' (空间)' : (blInfo.daxEnhanced ? ' (增强)' : '')));
    }
    if ($('stBaseline')) {
      var sdkTxt = blInfo.sdk ? (' (SDK ' + blInfo.sdk + ')') : '';
      $('stBaseline').textContent = blInfo.status === 'ok'
        ? ('A14 原厂匹配' + sdkTxt)
        : (blInfo.status === 'ok_sdk_diff' ? ('原厂指纹匹配' + sdkTxt)
        : (blInfo.status === 'compat' ? ('DAX3 兼容挂载' + sdkTxt)
        : (blInfo.status === 'non_xaga' ? ('保留原机配置' + sdkTxt)
        : (blInfo.status === 'changed' ? ('格式不兼容' + sdkTxt)
        : (blInfo.status === 'missing' ? '无杜比配置' : '未知')))));
    }
    if ($('stDevice')) {
      var devLabel = blInfo.device || 'unknown';
      $('stDevice').textContent = blInfo.isXaga === false
        ? (devLabel + '（非 xaga · 通用兼容模式）')
        : (devLabel + '（xaga 原生精准适配）');
    }
    if ($('stBtCodec')) {
      var linkDiag = '';
      if (btCodecName) {
        linkDiag = btCodecName
          + (btSrKhz ? (' · ' + btSrKhz + 'kHz') : '')
          + (bt.bits ? ('/' + bt.bits + 'bit') : '')
          + (bt.bitrateKbps > 0 ? (' · ' + bt.bitrateKbps + 'kbps') : '')
          + (bt.lhdcModActive ? ' · lhdcv5-xaga 已挂载' : ' · 原厂蓝牙通路');
      } else if (isWiredOrUsb) {
        var isUsbDiag = (st.routeName === 'usb_device' || st.routeName === 'usb_headset');
        var capStr = isUsbDiag ? '44.1~384kHz' : '44.1~192kHz';
        linkDiag = (wh.hifiState ? 'MTK Hi-Fi 防重采样已开启' : '有线直通')
          + (whSrKhz ? (' · 实时 ' + whSrKhz + 'kHz' + (wh.bits ? ('/' + wh.bits + 'bit') : '')) : ' · 待机')
          + (wh.policyHiRes ? (' · ' + capStr + ' 策略已挂载') : (' · 重启后生效 ' + (isUsbDiag ? '384kHz' : '192kHz') + ' 策略'));
      } else {
        linkDiag = '未连接外接音频' + (bt.lhdcModActive ? ' · lhdcv5-xaga 已挂载' : '');
      }
      $('stBtCodec').textContent = linkDiag;
    }

    var pa = st.pa || {};

    var routeTypeZh = ROUTE_ZH[st.routeName] || st.routeName || '—';
    $('stRoute').textContent = (st.routeDeviceName && st.routeDeviceName.trim() && st.routeDeviceName.trim() !== routeTypeZh)
      ? st.routeDeviceName.trim()
      : routeTypeZh;
    $('stVol').textContent = st.volume != null ? (st.volume + ' / ' + (st.maxVolume || 15)) : '—';
    $('stRot').textContent = st.rotation != null ? (st.rotation + '°' + (st.swapped ? ' 镜像' : '')) : '—';
    $('stBatt').textContent = pa.battMv ? ((pa.battMv / 1000).toFixed(2) + ' V') : '—';
    var paLabel = pa.chip ? (pa.chip + ' 原厂') : (PA_ZH[pa.status] || 'TFA9874×2 原厂');
    if (pa.profile) paLabel += ' · ' + pa.profile;
    $('stPaAtt').textContent = paLabel;
    if (pa.calReL > 0 && pa.calReR > 0) {
      $('stPaErr').textContent = (pa.calReL / 1000).toFixed(2) + 'Ω / ' + (pa.calReR / 1000).toFixed(2) + 'Ω'
        + (pa.algoEnabled === false ? ' · 保护关' : ' · 保护开');
    } else {
      $('stPaErr').textContent = pa.algoEnabled === false ? '原厂保护关' : '原厂保护开';
    }
    if (bundle.logs) $('logBox').textContent = bundle.logs;

    var editingInput = document.activeElement && $('peqRack').contains(document.activeElement);
    if (state.draggingIdx < 0 && !state.faderDragging && !editingInput && state.menuBandIdx < 0) {
      renderWorkbench();
      drawCanvas();
    } else if (state.draggingIdx < 0 && !state.faderDragging) {
      drawCanvas();
    }
  }

  function paintRange(sl) {
    if (!sl) return;
    var min = Number(sl.min || 0), max = Number(sl.max || 100), val = Number(sl.value || 0);
    var span = Math.max(1e-6, max - min);
    var pct = Math.max(0, Math.min(100, (val - min) / span * 100));
    if (min < 0 && max > 0) {
      var mid = (0 - min) / span * 100;
      sl.style.setProperty('--fa', Math.min(mid, pct).toFixed(2) + '%');
      sl.style.setProperty('--fb', Math.max(mid, pct).toFixed(2) + '%');
    } else {
      sl.style.setProperty('--fa', '0%');
      sl.style.setProperty('--fb', pct.toFixed(2) + '%');
    }
  }

  function setRange(slId, valId, val, unit, zeroAsOff) {
    var sl = $(slId);
    if (document.activeElement !== sl) sl.value = val;
    paintRange(sl);
    var n = Number(val);
    $(valId).textContent = (zeroAsOff && n <= 0) ? '已关闭'
      : ((n > 0 && !zeroAsOff ? '+' : '') + (zeroAsOff ? Math.round(n) : n.toFixed(1)) + unit);
  }

  function setSeg(groupId, activeVal, confirmVal) {
    var grp = $(groupId);
    if (!grp) return;
    var btns = grp.querySelectorAll('.seg');
    for (var i = 0; i < btns.length; i++) {
      var v = btns[i].getAttribute('data-val');
      btns[i].classList.toggle('active', v === activeVal);
      btns[i].classList.toggle('confirm', confirmVal != null && v === confirmVal && v !== activeVal);
    }
  }

  async function refresh(isAutoPoll) {
    if (!state.bin) return;
    if (isAutoPoll && (state.draggingIdx >= 0 || state.faderDragging || state.saveTimer || Date.now() < state.holdPollUntil)) return;
    var res = await spkeq('get');
    if (res.code === 0 && res.stdout) {
      try { renderBundle(JSON.parse(res.stdout)); } catch (_) {}
    }
  }

  async function setParam(key, val, tip) {
    state.holdPollUntil = Date.now() + 450;
    if (!state.bin) {
      if (key === 'preset') { state.preset = val; highlightPresetCards(); renderWorkbench(); drawCanvas(); }
      if (key === 'app_auto') { state.appAuto = (val === '1'); renderAppRules(); }
      if (tip) showToast(tip + '（预览）');
      return;
    }
    var res = await spkeq('set ' + key + ' ' + val);
    if (res.code === 0 && res.stdout.indexOf('OK') === 0) {
      if (tip) showToast(tip);
      setTimeout(function () { refresh(false); }, 110);
    } else {
      showToast('设置失败：' + (res.stdout || res.stderr), 'err');
    }
  }

  /* ========================================================= 事件绑定 */
  function renderBtCodecModal(forceRebuild) {
    var bt = state.lastBtCodec || {};
    var caps = Array.isArray(bt.selectable) ? bt.selectable : [];
    var curType = bt.codecType != null ? Number(bt.codecType) : -1;
    var curSrMask = Number(bt.sampleRateMask || 0);
    var curBitsMask = Number(bt.bitsMask || 0);
    var curS1 = Number(bt.codecSpecific1 || 0);
    var curCap = null;
    for (var i = 0; i < caps.length; i++) {
      if (Number(caps[i].type) === curType) { curCap = caps[i]; break; }
    }
    if ($('btModalSummary')) {
      var sumEl = $('btModalSummary');
      sumEl.textContent = '';
      var topRow = document.createElement('div');
      topRow.className = 'bt-tel-top';
      var nameEl = document.createElement('span');
      nameEl.className = 'bt-tel-name';
      nameEl.textContent = bt.deviceName || (bt.codec ? '蓝牙音频设备' : '未连接蓝牙音频');
      topRow.appendChild(nameEl);
      var statEl = document.createElement('span');
      statEl.className = 'bt-tel-status';
      var hDot = document.createElement('span');
      hDot.className = 'bt-health-dot' + (bt.linkHealth === 'poor' ? ' poor' : (bt.linkHealth === 'warn' ? ' warn' : ''));
      statEl.appendChild(hDot);
      statEl.appendChild(document.createTextNode(
        bt.linkHealth === 'poor' ? '链路波动' : (bt.linkHealth === 'warn' ? '轻微丢包' : '链路稳定')
      ));
      topRow.appendChild(statEl);
      sumEl.appendChild(topRow);

      var specs = document.createElement('div');
      specs.className = 'bt-tel-specs';
      function addChip(txt, isAccent) {
        if (!txt) return;
        var sp = document.createElement('span');
        sp.className = 'bt-spec-chip' + (isAccent ? ' accent' : '');
        sp.textContent = txt;
        specs.appendChild(sp);
      }
      var isHr = bt.codec && (/LHDC|LDAC|aptX/i.test(bt.codec) || bt.sampleRate >= 88200);
      addChip(bt.codec || '未连接', isHr);
      if (bt.sampleRate) {
        addChip((bt.sampleRate % 1000 === 0 ? bt.sampleRate / 1000 : (bt.sampleRate / 1000).toFixed(1)) + ' kHz', bt.sampleRate >= 88200);
      }
      if (bt.bits) addChip(bt.bits + ' bit', bt.bits >= 24);
      if (bt.bitrateKbps > 0) addChip(bt.bitrateKbps + ' kbps', false);
      if (bt.qualityMode) addChip(bt.qualityMode, false);
      sumEl.appendChild(specs);

      if (bt.autoNote) {
        var noteEl = document.createElement('div');
        noteEl.className = 'bt-tel-note';
        noteEl.textContent = bt.autoNote;
        sumEl.appendChild(noteEl);
      }
    }
    if ($('btSavedSub')) {
      $('btSavedSub').textContent = bt.savedSummary
        ? ('已记住当前耳机：' + bt.savedSummary)
        : '按设备独立记忆编码、采样率、位深与码率';
    }
    if ($('btModalHint')) {
      var hintEl = $('btModalHint');
      var curMaxSr = 0;
      if (curCap) {
        var sm = Number(curCap.srMask || 0);
        curMaxSr = (sm & 0x20) ? 192000 : ((sm & 0x10) ? 176400 : ((sm & 0x08) ? 96000 : ((sm & 0x04) ? 88200 : ((sm & 0x02) ? 48000 : ((sm & 0x01) ? 44100 : 0)))));
      }
      if (bt.localMaxSr > 0 && curMaxSr > 0 && bt.localMaxSr > curMaxSr) {
        hintEl.textContent = '手机端已解锁至 ' + (bt.localMaxSr / 1000) + ' kHz，但当前耳机仅宣告最高 ' + (curMaxSr / 1000) + ' kHz；如需更高规格，请在耳机配套 App 中开启「高音质 / Hi-Res」并重连。';
        hintEl.classList.remove('hidden');
      } else {
        hintEl.classList.add('hidden');
      }
    }
    var modalSig = [
      curType, curSrMask, curBitsMask, curS1, bt.qualityMode || '',
      caps.map(function (c) { return c.type + ':' + c.srMask + ':' + c.bitsMask; }).join(',')
    ].join('|');
    if (!forceRebuild && state.lastBtModalSig === modalSig) return;
    state.lastBtModalSig = modalSig;

    function markSegActive(container, activeBtn) {
      if (!container) return;
      var btns = container.querySelectorAll('.seg');
      for (var k = 0; k < btns.length; k++) btns[k].classList.toggle('active', btns[k] === activeBtn);
    }

    var segCodec = $('segBtCodec');
    if (segCodec) {
      segCodec.innerHTML = '';
      caps.forEach(function (c) {
        var btn = document.createElement('button');
        btn.type = 'button';
        btn.className = 'seg' + (Number(c.type) === curType ? ' active' : '');
        btn.textContent = c.name;
        btn.addEventListener('click', function () {
          markSegActive(segCodec, btn);
          applyBtCodec(String(c.type) + ' 0 0', '正在切换编码协议：' + c.name);
        });
        segCodec.appendChild(btn);
      });
    }
    var srOpts = [
      { mask: 0x01, label: '44.1k' },
      { mask: 0x02, label: '48k' },
      { mask: 0x04, label: '88.2k' },
      { mask: 0x08, label: '96k' },
      { mask: 0x10, label: '176.4k' },
      { mask: 0x20, label: '192k' }
    ];
    var segSr = $('segBtSr');
    if (segSr) {
      segSr.innerHTML = '';
      var availSr = curCap ? Number(curCap.srMask || 0) : curSrMask;
      srOpts.forEach(function (o) {
        var btn = document.createElement('button');
        btn.type = 'button';
        var ok = (availSr & o.mask) !== 0;
        btn.className = 'seg' + ((curSrMask & o.mask) !== 0 ? ' active' : '');
        btn.disabled = !ok;
        btn.textContent = o.label;
        btn.addEventListener('click', function () {
          markSegActive(segSr, btn);
          applyBtCodec(String(curType) + ' ' + o.mask + ' ' + curBitsMask, '采样率已切至 ' + o.label + 'Hz');
        });
        segSr.appendChild(btn);
      });
    }
    var btOpts = [
      { mask: 0x01, label: '16 bit' },
      { mask: 0x02, label: '24 bit' },
      { mask: 0x04, label: '32 bit' }
    ];
    var segBits = $('segBtBits');
    if (segBits) {
      segBits.innerHTML = '';
      var availBits = curCap ? Number(curCap.bitsMask || 0) : curBitsMask;
      btOpts.forEach(function (o) {
        var btn = document.createElement('button');
        btn.type = 'button';
        var ok = (availBits & o.mask) !== 0;
        btn.className = 'seg' + ((curBitsMask & o.mask) !== 0 ? ' active' : '');
        btn.disabled = !ok;
        btn.textContent = o.label;
        btn.addEventListener('click', function () {
          markSegActive(segBits, btn);
          applyBtCodec(String(curType) + ' ' + curSrMask + ' ' + o.mask, '位深已切至 ' + o.label);
        });
        segBits.appendChild(btn);
      });
    }
    var qBlock = $('btQualityBlock');
    var segQ = $('segBtQuality');
    var isLhdc = (curType === 12 || curType === 10 || curType === 9);
    var isLdac = (curType === 4);
    if (qBlock && segQ) {
      if (isLhdc || isLdac) {
        qBlock.classList.remove('hidden');
        segQ.innerHTML = '';
        var qOpts = isLhdc ? [
          { s1: 32772, label: '自适应 ABR' },
          { s1: 32771, label: '900k 音质' },
          { s1: 32770, label: '500k 均衡' },
          { s1: 32769, label: '400k 稳定' },
          { s1: 32768, label: '256k 低延迟' }
        ] : [
          { s1: 1003, label: '自适应 ABR' },
          { s1: 1000, label: '990k 音质' },
          { s1: 1001, label: '660k 均衡' },
          { s1: 1002, label: '330k 稳定' }
        ];
        if ($('btQualityHint')) {
          $('btQualityHint').textContent = isLhdc
            ? 'ABR 遇干扰会自动降档；锁 500k/900k 可防掉至 256k'
            : 'ABR 会随信号自动调整；锁 990k/660k 可保稳定高码率';
        }
        qOpts.forEach(function (o) {
          var btn = document.createElement('button');
          btn.type = 'button';
          var isAct = (curS1 === o.s1) || (curS1 === 0 && (o.s1 === 32772 || o.s1 === 1003) && /ABR/i.test(bt.qualityMode || ''));
          btn.className = 'seg' + (isAct ? ' active' : '');
          btn.textContent = o.label;
          btn.addEventListener('click', function () {
            markSegActive(segQ, btn);
            applyBtCodec(String(curType) + ' ' + curSrMask + ' ' + curBitsMask + ' ' + o.s1, '码率模式已切至 ' + o.label);
          });
          segQ.appendChild(btn);
        });
      } else {
        qBlock.classList.add('hidden');
      }
    }
  }

  async function applyBtCodec(argStr, toastMsg) {
    state.holdPollUntil = Date.now() + 2600;
    state.lastBtModalSig = '';
    var res = await spkeq('btcodec ' + argStr);
    var out = (res && typeof res === 'object') ? (res.stdout || res.stderr || '') : String(res || '');
    if (out.indexOf('OK_BTCODEC') >= 0) {
      showToast(toastMsg || '蓝牙编码已更新');
    } else {
      showToast('切换失败：' + ((out || '耳机拒绝该配置').slice(0, 48)), 'err');
    }
    setTimeout(function () { refresh(false); }, 650);
    setTimeout(function () { refresh(false); }, 1600);
    setTimeout(function () { refresh(false); }, 2800);
  }

  function bindEvents() {
    $('btnTheme').addEventListener('click', function () {
      document.documentElement.classList.add('theme-anim');
      var cur = document.documentElement.getAttribute('data-theme');
      applyTheme(cur === 'dark' ? 'light' : 'dark');
    });

    // 对照曲线 / 叠加视图 / 悬浮图例
    function setLegendVisible(vis) {
      state.legendVisible = !!vis;
      try { localStorage.setItem('spkeq_legend_show', state.legendVisible ? '1' : '0'); } catch (_) {}
      syncLegendUi();
    }
    ['mousedown', 'touchstart', 'pointerdown'].forEach(function (ev) {
      $('floatLegend').addEventListener(ev, function (e) { e.stopPropagation(); }, { passive: true });
    });
    $('selRefCurve').addEventListener('change', function () {
      state.refCurve = this.value;
      state.showRef = (this.value !== 'none');
      state.showRefBot = (this.value === 'dolby_land' || this.value === 'dolby_port');
      try { localStorage.setItem('spkeq_ref_curve', state.refCurve); } catch (_) {}
      drawCanvas();
    });
    $('btnStackView').addEventListener('click', function () {
      state.stackView = !state.stackView;
      try { localStorage.setItem('spkeq_stack_view', state.stackView ? '1' : '0'); } catch (_) {}
      drawCanvas();
      showToast(state.stackView ? '已切换：原厂 + 本模块叠加总响应' : '已切换：独立 EQ 曲线对照');
    });
    $('btnLegendShow').addEventListener('click', function () {
      setLegendVisible(!state.legendVisible);
    });
    $('btnLegendToggle').addEventListener('click', function (e) {
      e.stopPropagation();
      setLegendVisible(false);
    });
    $('lgRefItem').addEventListener('click', function () {
      state.showRef = !state.showRef;
      drawCanvas();
    });
    $('lgRefBotItem').addEventListener('click', function () {
      state.showRefBot = !state.showRefBot;
      drawCanvas();
    });
    $('lgBotItem').addEventListener('click', function () {
      state.showBot = !state.showBot;
      drawCanvas();
    });

    // 撤销 / 重做
    $('btnUndo').addEventListener('click', doUndo);
    $('btnRedo').addEventListener('click', doRedo);

    async function doToggleMaster() {
      if (!state.bin) { showToast('预览模式下无法切换硬件状态'); return; }
      state.holdPollUntil = Date.now() + 1400;
      var res = await spkeq('toggle');
      var isOn = res.stdout.indexOf('on') >= 0;
      showToast(isOn ? '已恢复音效调音' : '已切至原厂直出（随时可一键切回）');
      setTimeout(function () { refresh(false); }, 650);
    }
    $('btnMaster').addEventListener('click', doToggleMaster);
    $('btnAB').addEventListener('click', doToggleMaster);

    $('presetGrid').addEventListener('click', function (e) {
      var card = e.target.closest('.p-card');
      if (!card) return;
      selectPreset(card.getAttribute('data-preset'), card.querySelector('.p-name').textContent);
    });

    $('btnCopyToCustom').addEventListener('click', function () {
      var base = PRESET_BLUEPRINTS[state.preset] ? state.preset : 'dolby_plus';
      openSlotModal('create', null, base, getPresetLabel(base) + ' · 微调');
    });
    if ($('segBenchScene')) {
      $('segBenchScene').addEventListener('click', async function (e) {
        var b = e.target.closest('.seg');
        if (!b) return;
        var nextScene = b.getAttribute('data-val');
        if (!nextScene || nextScene === state.benchScene) return;
        if (state.saveTimer) await saveNodesNow();
        state.benchScene = nextScene;
        state.editingCustom = false;
        state.loadedSlotKey = null;
        var bk = activeBenchPreset();
        if (isCustomPreset(bk)) loadNodesForPreset(bk, true);
        highlightPresetCards();
        renderWorkbench();
        drawCanvas();
      });
    }
    function openRawTextEditorFor(presetKey) {
      var raw = '';
      if (isSlotPreset(presetKey)) {
        var s = findSlot(slotIdOf(presetKey));
        raw = s ? (s.conf || '') : '';
      } else if (presetKey === 'hp_custom') {
        raw = state.hpConfText || '';
      } else {
        raw = state.legacyConf || '';
      }
      state.hpModalTargetKey = presetKey;
      if ($('hpEqText')) $('hpEqText').value = raw;
      if ($('hpEqModal')) $('hpEqModal').classList.remove('hidden');
    }

    $('btnEditCustom').addEventListener('click', function () {
      var bk = activeBenchPreset();
      if (!isCustomPreset(bk)) return;
      state.holdPollUntil = Date.now() + 1600;
      if (state.loadedSlotKey !== bk) loadNodesForPreset(bk, true);
      if (state.isRawCurve && state.rawCurve && state.rawCurve.length > 0) {
        openRawTextEditorFor(bk);
        return;
      }
      if (!state.nodes.length) loadNodesForPreset(bk, true);
      state.editingCustom = true;
      highlightPresetCards();
      renderWorkbench();
      drawCanvas();
    });
    $('btnSaveCustom').addEventListener('click', async function () {
      var bk = activeBenchPreset();
      if (!isCustomPreset(bk)) return;
      await saveNodesNow();
      state.editingCustom = false;
      state.justSavedUntil = Date.now() + 2000;
      closeFilterMenu();
      highlightPresetCards();
      renderWorkbench();
      drawCanvas();
      if (state.benchScene === 'hp') {
        showToast('已保存耳机纯净 EQ 并锁定（零外放算法干扰）');
      } else {
        var asymOn = !state.data || !state.data.status || state.data.status.asym !== false;
        showToast(asymOn ? '已保存并锁定，当前显示双扬校准曲线' : '已保存并锁定调音');
      }
    });

    $('btnSlotRename').addEventListener('click', function () {
      var sid = slotIdOf(activeBenchPreset());
      var s = sid ? findSlot(sid) : null;
      if (s) openSlotModal('rename', sid, 'flat', s.name);
    });
    $('btnSlotDelete').addEventListener('click', handleDeleteActiveSlot);
    $('btnSlotSaveAs').addEventListener('click', function () {
      openSlotModal('saveas', null, 'flat', '我的调音');
    });

    $('slotTplGrid').addEventListener('click', function (e) {
      var b = e.target.closest('.tpl-pill');
      if (!b) return;
      state.slotModalTpl = b.getAttribute('data-tpl');
      var all = $('slotTplGrid').querySelectorAll('.tpl-pill');
      for (var i = 0; i < all.length; i++) all[i].classList.toggle('active', all[i] === b);
    });
    $('btnSlotModalConfirm').addEventListener('click', confirmSlotModal);
    $('inSlotName').addEventListener('keydown', function (e) {
      if (e.key === 'Enter') { e.preventDefault(); confirmSlotModal(); }
    });

    // 应用专属音效
    $('swAppAuto').addEventListener('change', function () {
      state.appAuto = this.checked;
      renderAppRules();
      setParam('app_auto', this.checked ? '1' : '0', this.checked ? '已开启应用专属音效自动切换' : '已暂停应用专属切换');
    });
    $('btnAddApp').addEventListener('click', openAppPicker);
    $('btnRefreshApps').addEventListener('click', function () { loadInstalledApps(true); });
    $('inAppSearch').addEventListener('input', renderAppPickerList);
    $('btnClearSearch').addEventListener('click', function () {
      $('inAppSearch').value = '';
      renderAppPickerList();
      $('inAppSearch').focus();
    });
    $('btnToggleSysApps').addEventListener('click', function () {
      state.showSysApps = !state.showSysApps;
      renderAppPickerList();
    });
    $('btnSaveAppRule').addEventListener('click', async function () {
      if (!state.pickedApp) return;
      var ok = await upsertAppRule(
        state.pickedApp.p,
        $('selAssignTarget').value,
        Number($('selAssignFrame').value || 0),
        state.pickedApp.n || state.pickedApp.p,
        Number($('selAssignVol').value),
        $('selAssignMbc').value || ''
      );
      if (ok) closeModal('appModal');
    });

    // 浮层与弹窗关闭
    document.addEventListener('click', function (e) {
      if (state.menuBandIdx >= 0 && !e.target.closest('#filterMenu') && !e.target.closest('.ft-btn')) {
        closeFilterMenu();
      }
      var target = e.target.closest('[data-close]');
      if (target) closeModal(target.getAttribute('data-close'));
    });
    $('peqRack').addEventListener('scroll', closeFilterMenu, { passive: true });
    document.addEventListener('keydown', function (e) {
      if (e.key === 'Escape') {
        closeFilterMenu();
        closeModal('slotModal');
        closeModal('appModal');
      }
    });

    $('btnFlatCurve').addEventListener('click', async function () {
      pushHistory();
      state.nodes = make12BandFlat();
      state.selIdx = 0;
      renderWorkbench();
      drawCanvas();
      await saveNodesNow();
      showToast('已重置为 12 段全频平直曲线');
    });

    $('wbTabs').addEventListener('click', function (e) {
      var tab = e.target.closest('.wb-tab');
      if (!tab) return;
      closeFilterMenu();
      var k = tab.getAttribute('data-tab');
      state.wbTab = k;
      var all = $('wbTabs').querySelectorAll('.wb-tab');
      for (var i = 0; i < all.length; i++) all[i].classList.toggle('active', all[i] === tab);
      $('panePeq').classList.toggle('hidden', k !== 'peq');
      $('paneGeq').classList.toggle('hidden', k !== 'geq');
      $('paneIo').classList.toggle('hidden', k !== 'io');
      if (k === 'peq') renderPeqRack();
      if (k === 'geq') syncGeqBoard();
      if (k === 'io') $('txtIo').value = serializeNodesApo(state.nodes);
    });

    var cv = $('eqCanvas');
    cv.addEventListener('mousedown', onPointerDown);
    window.addEventListener('mousemove', onPointerMove);
    window.addEventListener('mouseup', onPointerUp);
    cv.addEventListener('touchstart', onPointerDown, { passive: false });
    cv.addEventListener('touchmove', onPointerMove, { passive: false });
    cv.addEventListener('touchend', onPointerUp);
    cv.addEventListener('touchcancel', onPointerUp);

    $('btnImportIo').addEventListener('click', async function () {
      var parsed = parseEqText($('txtIo').value);
      if (!parsed.length) {
        showToast('未能识别有效频点，请检查格式', 'err');
        return;
      }
      pushHistory();
      state.nodes = parsed;
      state.selIdx = 0;
      renderWorkbench();
      drawCanvas();
      await saveNodesNow();
      showToast('已导入 ' + parsed.length + ' 个频段并实时生效');
    });

    $('btnCopyShare').addEventListener('click', function () {
      var txt = serializeNodesApo(state.nodes);
      $('txtIo').value = txt;
      if (navigator.clipboard && navigator.clipboard.writeText) {
        navigator.clipboard.writeText(txt).then(function () {
          showToast('已复制 PEQ 曲线文本，可直接分享');
        }, function () {
          $('txtIo').select();
          showToast('已生成分享文本，可全选复制');
        });
      } else {
        $('txtIo').select();
        showToast('已生成分享文本，可全选复制');
      }
    });

    $('segDrive').addEventListener('click', function (e) {
      var b = e.target.closest('.seg'); if (!b) return;
      setParam('drive', b.getAttribute('data-val'), '响度增强：' + b.textContent);
    });
    $('segFrame').addEventListener('click', function (e) {
      var b = e.target.closest('.seg'); if (!b) return;
      setParam('frame_ms', b.getAttribute('data-val'), '已切换：' + b.textContent);
    });
    $('segMbcMode').addEventListener('click', function (e) {
      var b = e.target.closest('.seg'); if (!b) return;
      setParam('mbc_mode', b.getAttribute('data-val'), '动态风格：' + b.textContent);
    });
    $('segEngine').addEventListener('click', function (e) {
      var b = e.target.closest('.seg'); if (!b) return;
      var v = b.getAttribute('data-val');
      if (state.data && state.data.status) {
        state.data.status.engineMode = v;
        if (v === 'auto' && state.data.status.nativeAvailable && !state.data.status.nativeFused) {
          state.data.status.activeEngine = 'native_iir';
        } else if (v === 'fft') {
          state.data.status.activeEngine = 'compat_fft';
        }
      }
      setSeg('segEngine', v);
      syncFrameModeVisibility();
      renderAppRules();
      setParam('engine_mode', v, v === 'auto' ? '已设为自研低延迟引擎（1.5 ms）' : '已切换为系统兼容模式');
    });
    $('btnNativeReset').addEventListener('click', async function () {
      await spkeq('native-reset');
      showToast('已清除原生引擎熔断标记，重启后重新启用');
      setTimeout(function () { refresh(false); }, 550);
    });

    function bindPctRange(id, valId, key) {
      var el = $(id);
      paintRange(el);
      el.addEventListener('input', function () {
        paintRange(el);
        var n = Math.round(Number(el.value));
        $(valId).textContent = n <= 0 ? '已关闭' : (n + '%');
      });
      el.addEventListener('change', function () {
        setParam(key, String(Math.round(Number(el.value))));
      });
    }
    bindPctRange('slVbass', 'valVbass', 'vbass');
    bindPctRange('slWidth', 'valWidth', 'width');
    $('btnResetFx').addEventListener('click', async function () {
      state.holdPollUntil = Date.now() + 1400;
      $('slVbass').value = 20; $('slWidth').value = 50;
      paintRange($('slVbass')); paintRange($('slWidth'));
      $('valVbass').textContent = '20%'; $('valWidth').textContent = '50%';
      if (!state.bin) { showToast('空间与低音已恢复推荐值（预览）'); return; }
      await spkeq('set-multi vbass=20 width=50');
      showToast('空间与低音已恢复推荐（20% / 50%）');
      setTimeout(function () { refresh(false); }, 500);
    });

    function bindBalRange(id, valId, key, isLand) {
      var el = $(id);
      paintRange(el);
      el.addEventListener('input', function () {
        paintRange(el);
        $(valId).textContent = fmtBalance(el.value, isLand);
      });
      el.addEventListener('change', function () {
        setParam(key, Number(el.value).toFixed(1));
      });
      el.addEventListener('dblclick', function () {
        el.value = 0; paintRange(el); $(valId).textContent = '居中';
        setParam(key, '0.0');
      });
    }
    bindBalRange('slBalPort', 'valBalPort', 'bal_port', false);
    bindBalRange('slBalLand', 'valBalLand', 'bal_land', true);
    $('btnResetBal').addEventListener('click', async function () {
      state.holdPollUntil = Date.now() + 1400;
      $('slBalPort').value = 0; $('slBalLand').value = 0;
      paintRange($('slBalPort')); paintRange($('slBalLand'));
      $('valBalPort').textContent = '居中'; $('valBalLand').textContent = '居中';
      if (!state.bin) { showToast('横竖屏平衡已归中（预览）'); return; }
      await spkeq('set-multi bal_port=0.0 bal_land=0.0');
      showToast('横竖屏平衡已归中');
      setTimeout(function () { refresh(false); }, 500);
    });

    function bindRange(id, valId, key, unit, zeroAsOff) {
      var el = $(id);
      paintRange(el);
      el.addEventListener('input', function () {
        paintRange(el);
        var n = Number(el.value);
        $(valId).textContent = (zeroAsOff && n <= 0) ? '已关闭'
          : ((n > 0 && !zeroAsOff ? '+' : '') + (zeroAsOff ? Math.round(n) : n.toFixed(1)) + unit);
      });
      el.addEventListener('change', function () {
        var v = zeroAsOff
          ? (Number(el.value) > 0 && Number(el.value) < 60 ? 60 : Math.round(Number(el.value)))
          : Number(el.value).toFixed(1);
        if (zeroAsOff) { el.value = v; paintRange(el); }
        setParam(key, v);
      });
      if (!zeroAsOff) {
        el.addEventListener('dblclick', function () {
          el.value = 0; paintRange(el); $(valId).textContent = '0.0' + unit;
          setParam(key, '0.0');
        });
      }
    }
    bindRange('slBass', 'valBass', 'bass_trim', ' dB', false);
    bindRange('slMid', 'valMid', 'mid_trim', ' dB', false);
    bindRange('slTreble', 'valTreble', 'treble_trim', ' dB', false);
    bindRange('slHpf', 'valHpf', 'hpf_hz', ' Hz', true);

    $('btnResetTrim').addEventListener('click', async function () {
      state.holdPollUntil = Date.now() + 1400;
      if (!state.bin) {
        setRange('slBass', 'valBass', 0, ' dB', false);
        setRange('slMid', 'valMid', 0, ' dB', false);
        setRange('slTreble', 'valTreble', 0, ' dB', false);
        showToast('三频微调已恢复归零（预览）');
        return;
      }
      await spkeq('set-multi bass_trim=0.0 mid_trim=0.0 treble_trim=0.0');
      showToast('三频微调已恢复归零');
      setTimeout(function () { refresh(false); }, 500);
    });

    $('swMbc').addEventListener('change', function () { setParam('mbc', this.checked ? '1' : '0'); });
    $('swVolAdapt').addEventListener('change', function () { setParam('vol_adapt', this.checked ? '1' : '0'); });
    $('swAsym').addEventListener('change', function () {
      var on = this.checked;
      if (state.data && state.data.status) state.data.status.asym = on;
      state.justSavedUntil = Date.now() + 1400;
      renderWorkbench();
      drawCanvas();
      setParam('asym', on ? '1' : '0');
    });
    if ($('swNotifyStatus')) {
      $('swNotifyStatus').addEventListener('change', function () {
        setParam('notify_status', this.checked ? '1' : '0',
          this.checked ? '已开启通知栏实时状态显示' : '已关闭通知栏实时状态显示');
      });
    }
    if ($('swDaxEnhance')) {
      $('swDaxEnhance').addEventListener('change', function () {
        setParam('dax_enhance', this.checked ? '1' : '0',
          this.checked ? '已开启底层杜比增强（重启后生效）' : '已关闭底层杜比增强（重启后恢复原厂配置）');
      });
    }

    async function setDolby(key, val, tip) {
      state.holdPollUntil = Date.now() + 450;
      if (!state.bin) { if (tip) showToast(tip + '（预览）'); return; }
      // 乐观即时反馈：杜比总开关点击瞬间同步灰显与胶囊，无需等回包
      if (key === 'on') {
        var onBool = (val === '1' || val === 'true');
        if ($('dolbyBody')) $('dolbyBody').classList.toggle('dimmed', !onBool);
        if ($('dolbyPill')) {
          $('dolbyPill').className = 'dolby-pill ' + (onBool ? 'live' : 'warn');
          $('dolbyPill').textContent = onBool ? '已开启' : '已关闭';
        }
      }
      var arg = 'dolby ' + key + (val != null && val !== '' ? (' ' + val) : '');
      var r = await spkeq(arg);
      if (r.code === 0) {
        if (tip) showToast(tip);
        setTimeout(function () { refresh(false); }, 90);
      } else {
        showToast('杜比设置失败：' + (r.stderr || r.stdout || '请确认服务运行中'));
      }
    }
    if ($('dolbyScenePill')) {
      $('dolbyScenePill').addEventListener('click', function () {
        if (!state.lastRouteIs35mm) return;
        var cur = state.lastWiredName || '';
        var inp = window.prompt('自定义 3.5mm 有线耳机名称（留空恢复默认显示）：', cur);
        if (inp === null) return;
        var cleaned = inp.trim().slice(0, 36);
        var b64 = cleaned ? btoa(unescape(encodeURIComponent(cleaned))) : '-';
        setParam('wired_name_b64', b64, cleaned ? ('3.5mm 耳机已命名为：' + cleaned) : '已恢复 3.5mm 默认名称');
      });
    }
    if ($('swDolbyOn')) {
      $('swDolbyOn').addEventListener('change', function () {
        setDolby('on', this.checked ? '1' : '0', this.checked ? '杜比全景声已开启' : '杜比全景声已关闭');
      });
    }
    if ($('btnDolbyReset')) {
      $('btnDolbyReset').addEventListener('click', function () {
        setDolby('reset', '', '已重置当前杜比情景参数');
      });
    }
    function bindSeg(groupId, onPick) {
      var grp = $(groupId);
      if (!grp) return;
      grp.addEventListener('click', function (e) {
        var b = e.target.closest('.seg');
        if (!b) return;
        var v = b.getAttribute('data-val');
        setSeg(groupId, v);
        if (onPick) onPick(v, b);
      });
    }
    if ($('segDolbyProfile')) {
      bindSeg('segDolbyProfile', function (v) {
        var names = { '0': '智能', '1': '影院', '2': '音乐', '3': '自定义', '8': '人声' };
        setDolby('profile', v, '杜比情景已切换为：' + (names[v] || v));
      });
    }
    if ($('segDolbyIeq')) {
      bindSeg('segDolbyIeq', function (v) {
        var names = { '0': '关闭', '1': '细致', '2': '均衡', '3': '温暖' };
        setDolby('ieq', v, '杜比智能均衡：' + (names[v] || v));
      });
    }
    function bindDolbySlider(swId, slId, valId, ctrlId, onKey, amtKey, label) {
      var sw = $(swId), sl = $(slId), vl = $(valId), ct = $(ctrlId);
      if (sl) paintRange(sl);
      if (sw) {
        sw.addEventListener('change', function () {
          if (ct) ct.classList.toggle('off', !this.checked);
          if (vl) vl.textContent = this.checked ? ((sl ? sl.value : 0) + ' / 10') : '已关闭';
          setDolby(onKey, this.checked ? '1' : '0', label + (this.checked ? '已开启' : '已关闭'));
        });
      }
      if (sl) {
        sl.addEventListener('input', function () {
          paintRange(sl);
          if (vl) vl.textContent = sl.value + ' / 10';
        });
        sl.addEventListener('change', function () {
          var v = Math.round(Number(sl.value));
          if (sw && !sw.checked && v > 0) {
            sw.checked = true;
            if (ct) ct.classList.remove('off');
            spkeq('dolby ' + onKey + ' 1');
          }
          setDolby(amtKey, String(v), label + '强度：' + v + ' / 10');
        });
      }
    }
    bindDolbySlider('swDolbyDe', 'slDolbyDe', 'valDolbyDe', 'ctrlDolbyDe', 'de_on', 'de_amt', '对白增强');
    bindDolbySlider('swDolbyVl', 'slDolbyVl', 'valDolbyVl', 'ctrlDolbyVl', 'vl_on', 'vl_amt', '音量均衡');
    bindDolbySlider('swDolbyRr', 'slDolbyRr', 'valDolbyRr', 'ctrlDolbyRr', 'rr_on', 'rr_amt', '混响抑制');
    if ($('btnDismissDevWarn')) {
      $('btnDismissDevWarn').addEventListener('click', function () {
        try { sessionStorage.setItem('spkeq_dev_warn_dismissed', '1'); } catch (_) {}
        if ($('deviceWarn')) $('deviceWarn').classList.add('hidden');
      });
    }
    if ($('segDolbyHpPreset')) {
      bindSeg('segDolbyHpPreset', function (v) {
        var names = { hp_direct: '纯净直出（已关闭耳机杜比）', hp_spatial: '透明空间音频（零 EQ 染色 + 双耳虚拟环绕）', hp_cinema: '影院沉浸（空间环绕 + 对白与稳压）' };
        setDolby('scene_preset', v, '已应用：' + (names[v] || v));
      });
    }
    if ($('swDolbySv')) {
      $('swDolbySv').addEventListener('change', function () {
        setDolby('sv_on', this.checked ? '1' : '0', this.checked ? '扬声器虚拟环绕已开启' : '扬声器虚拟环绕已关闭');
      });
    }
    if ($('swDolbyHv')) {
      $('swDolbyHv').addEventListener('change', function () {
        setDolby('hv_on', this.checked ? '1' : '0', this.checked ? '耳机空间虚拟环绕已开启' : '耳机空间虚拟环绕已关闭');
      });
    }
    if ($('swDolbyBe')) {
      $('swDolbyBe').addEventListener('change', function () {
        setDolby('be_on', this.checked ? '1' : '0', this.checked ? '杜比低音增强已开启' : '杜比低音增强已关闭');
      });
    }
    if ($('btCodecPill')) {
      $('btCodecPill').addEventListener('click', function () {
        if (state.lastRouteIsWired && !(state.lastBtCodec && state.lastBtCodec.codec)) {
          var wh = state.lastWiredHiFi || {};
          var sr = wh.sampleRate ? ((wh.sampleRate % 1000 === 0 ? (wh.sampleRate / 1000) : (wh.sampleRate / 1000).toFixed(1)) + 'kHz') : '待机';
          var capLabel = state.lastRouteIs35mm ? '44.1~192kHz' : '44.1~384kHz';
          toast('有线/USB 防重采样：MTK Hi-Fi ' + (wh.hifiState ? '已开' : '关')
            + ' · 采样率 ' + sr + (wh.bits ? ('/' + wh.bits + 'bit') : '')
            + (wh.policyHiRes ? (' · ' + capLabel + ' 策略已就绪') : (' · 重启后解锁 ' + capLabel + ' 策略')));
          return;
        }
        renderBtCodecModal(true);
        if ($('btCodecModal')) $('btCodecModal').classList.remove('hidden');
      });
    }
    if ($('btnBtCodecBest')) {
      $('btnBtCodecBest').addEventListener('click', function () {
        applyBtCodec('best', '已拉满当前耳机最高编码规格');
      });
    }
    if ($('swHpEqOn')) {
      $('swHpEqOn').addEventListener('change', function () {
        setParam('hp_eq_on', this.checked ? '1' : '0',
          this.checked ? '已开启耳机独立 PEQ 调音槽' : '已关闭耳机独立 PEQ（恢复纯净直出）');
      });
    }
    if ($('btnHpEqEdit')) {
      $('btnHpEqEdit').addEventListener('click', async function () {
        if (state.saveTimer) await saveNodesNow();
        state.benchScene = 'hp';
        state.loadedSlotKey = null;
        loadNodesForPreset(state.hpPreset, true);
        state.editingCustom = true;
        highlightPresetCards();
        renderWorkbench();
        drawCanvas();
        if ($('graphCard')) $('graphCard').scrollIntoView({ behavior: 'smooth', block: 'start' });
      });
    }
    if ($('btnHpEqClear')) {
      $('btnHpEqClear').addEventListener('click', async function () {
        if ($('hpEqText')) $('hpEqText').value = '';
        state.hpConfText = '';
        if (state.bin) {
          await spkeq('set-hp-conf-b64 ""');
          await spkeq('set hp_eq_on 0');
          setTimeout(function () { refresh(false); }, 450);
        }
        if ($('hpEqModal')) $('hpEqModal').classList.add('hidden');
        showToast('已清空耳机独立 PEQ');
      });
    }
    if ($('btnHpEqSave')) {
      $('btnHpEqSave').addEventListener('click', async function () {
        var raw = ($('hpEqText') ? $('hpEqText').value : '') || '';
        var targetKey = state.hpModalTargetKey || state.hpPreset || 'hp_custom';
        var parsed = [];
        var bandCount = 0;
        raw.split('\n').forEach(function (ln) {
          var s = ln.trim();
          if (!s) return;
          if (s.indexOf('#@') === 0) {
            parsed.push(s);
            return;
          }
          if (s.charAt(0) === '#') return;
          // AutoEQ / EqualizerAPO 格式: Filter N: ON PK Fc 105 Hz Gain -2.3 dB Q 0.70
          var mApo = s.match(/Filter\s*\d*\s*:\s*ON\s+([A-Z]+)\s+Fc\s+([0-9.]+)\s*Hz(?:\s+Gain\s+([-+]?[0-9.]+)\s*dB)?(?:\s+Q\s+([0-9.]+))?/i);
          if (mApo) {
            var ft = mApo[1].toUpperCase();
            var tMap = { PK: 'PK', PEQ: 'PK', LS: 'LS', LSC: 'LS', HS: 'HS', HSC: 'HS', HP: 'HP', HPQ: 'HP', LP: 'LP', LPQ: 'LP' };
            var fType = tMap[ft] || 'PK';
            var fc = Number(mApo[2]);
            var gn = mApo[3] != null ? Number(mApo[3]) : 0;
            var qv = mApo[4] != null ? Number(mApo[4]) : 1.0;
            if (fc >= 15 && fc <= 22000 && qv > 0.05) {
              parsed.push(fc.toFixed(1) + ':' + gn.toFixed(2) + ':' + qv.toFixed(2) + ':' + fType);
              bandCount++;
            }
            return;
          }
          // 原生格式: freq:gain[:Q[:type]]
          if (/^[0-9.]+\s*:\s*[-+]?[0-9.]+/.test(s)) {
            parsed.push(s.replace(/\s+/g, ''));
            bandCount++;
          }
        });
        var payload = parsed.join('\n');
        var fullPayload = payload ? (payload + '\n') : '';
        if (isSlotPreset(targetKey)) {
          var sid = slotIdOf(targetKey);
          var sl = findSlot(sid);
          if (sl) sl.conf = fullPayload;
          if (state.bin && payload) {
            state.holdPollUntil = Date.now() + 1800;
            var rs = await spkeq('slot-save ' + sid + ' "' + toBase64(fullPayload) + '"');
            if (rs.code === 0) showToast('已保存 ' + bandCount + ' 段曲线至槽位：' + (sl ? sl.name : sid));
            else showToast('保存槽位失败', 'err');
            setTimeout(function () { refresh(false); }, 550);
          } else {
            showToast('已更新 ' + bandCount + ' 段曲线（预览）');
          }
        } else if (targetKey === 'custom') {
          state.legacyConf = fullPayload;
          if (state.bin) {
            state.holdPollUntil = Date.now() + 1800;
            await spkeq('set-conf-b64 "' + toBase64(fullPayload) + '"');
            showToast('已保存 ' + bandCount + ' 段自定义曲线');
            setTimeout(function () { refresh(false); }, 550);
          }
        } else {
          state.hpConfText = fullPayload;
          if (state.bin) {
            state.holdPollUntil = Date.now() + 1800;
            if (payload) {
              await spkeq('set-hp-conf-b64 "' + toBase64(fullPayload) + '"');
              await spkeq('set hp_eq_on 1');
              showToast('已解析并启用 ' + bandCount + ' 段耳机 EQ');
            } else {
              await spkeq('set-hp-conf-b64 ""');
              await spkeq('set hp_eq_on 0');
              showToast('未检测到有效频点，已清空耳机 EQ');
            }
            setTimeout(function () { refresh(false); }, 550);
          } else {
            showToast('已解析 ' + bandCount + ' 段耳机 EQ（预览）');
          }
        }
        state.loadedSlotKey = null;
        loadNodesForPreset(activeBenchPreset(), true);
        highlightPresetCards();
        renderWorkbench();
        drawCanvas();
        if ($('hpEqModal')) $('hpEqModal').classList.add('hidden');
      });
    }
    if ($('swBtAutoRestore')) {
      $('swBtAutoRestore').addEventListener('change', function () {
        setParam('bt_auto_restore', this.checked ? '1' : '0',
          this.checked ? '已开启蓝牙耳机重连自动恢复偏好' : '已关闭重连自动恢复');
      });
    }
    if ($('swBtSmartAbr')) {
      $('swBtSmartAbr').addEventListener('change', function () {
        setParam('bt_smart_abr', this.checked ? '1' : '0',
          this.checked ? '已开启强干扰智能防卡顿降档' : '已关闭智能防卡顿降档');
      });
    }
    if ($('swDolbySceneAuto')) {
      $('swDolbySceneAuto').addEventListener('change', function () {
        setParam('dolby_scene_auto', this.checked ? '1' : '0',
          this.checked ? '已开启外放 / 耳机杜比双场景独立记忆' : '已关闭杜比双场景自动切换');
      });
    }
    $('swAllDev').addEventListener('change', async function () {
      state.holdPollUntil = Date.now() + 1400;
      await spkeq('all-devices ' + (this.checked ? '1' : '0'));
      showToast(this.checked ? '耳机连接时也将保持生效' : '已恢复插耳机自动避让');
      setTimeout(function () { refresh(false); }, 550);
    });

    $('btnRefresh').addEventListener('click', function () { refresh(false); showToast('状态已刷新'); });
    $('btnRestart').addEventListener('click', async function () {
      showToast('正在重启音效服务…');
      await spkeq('restart');
      setTimeout(function () { refresh(false); }, 1100);
    });
    $('btnResetAll').addEventListener('click', async function () {
      state.holdPollUntil = Date.now() + 1800;
      await spkeq('reset');
      state.loadedSlotKey = null;
      showToast('已恢复默认推荐设置（自定义槽位与应用规则已保留）');
      setTimeout(function () { refresh(false); }, 800);
    });

    window.addEventListener('resize', function () { closeFilterMenu(); drawCanvas(); });
  }

  /* ========================================================= 启动 */
  initPrefs();
  state.nodes = cloneBlueprint('dolby_plus');
  bindEvents();
  highlightPresetCards();
  renderAppRules();
  renderWorkbench();
  drawCanvas();

  initBridge().then(function (ok) {
    if (ok) {
      refresh(false);
      state.pollTimer = setInterval(function () { refresh(true); }, 2500);
    }
  });
})();
