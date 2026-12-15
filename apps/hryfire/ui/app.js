/* HryFine Rust · interfaz ligera sin frameworks (0.6.0) */
(function () {
  'use strict';

  const $ = (id) => document.getElementById(id);
  const TAURI = window.__TAURI__;
  const LS_PROFILE = 'hryfire.profile.v1';
  const LS_ADDRESS = 'hryfire.lastAddress.v1';
  const LS_HEALTH = 'hryfire.health.v1';
  const LS_REPLACED = 'hryfire.replaced.v1';
  const LS_INSTALLED = 'hryfire.installed.v1';
  const LS_SETTINGS = 'hryfire.settings.v1';
  const LS_ALARMS = 'hryfire.alarms.v1';
  const LS_WORKOUTS = 'hryfire.workouts.v1';
  const DEFAULT_FEATURE = '1F';
  const STEPS_GOAL = 10000;

  const SETTING_DEFAULTS = {
    heart: false,
    hour24: true,
    unitMetric: true,
    photo: false,
    temperature: false,
    bloodOxygen: false,
    powerSave: false,
    wearingLeft: true,
    language: 4,
    languageVersion: 2,
    wrist: { enabled: false, start: '07:00', end: '22:00' },
    sleep: { enabled: false, start: '22:00', end: '07:00' },
    dnd: { enabled: false, start: '22:00', end: '07:00' },
    drink: { enabled: false, startHour: 8, endHour: 22, intervalMin: 45, lunchBreak: true },
    sedentary: { enabled: false, startHour: 9, endHour: 18, intervalMin: 45, lunchBreak: true }
  };

  const SPORTS = {
    walk: { name: 'Caminar', ico: '🚶', cadence: 1.7, speed: 1.35, met: 3.5 },
    run: { name: 'Correr', ico: '🏃', cadence: 2.8, speed: 2.8, met: 8.3 },
    bike: { name: 'Ciclismo', ico: '🚴', cadence: 0, speed: 5.5, met: 6.8 },
    hike: { name: 'Senderismo', ico: '🥾', cadence: 1.5, speed: 1.2, met: 6.0 },
    strength: { name: 'Fuerza', ico: '🏋️', cadence: 0.4, speed: 0.4, met: 4.0 }
  };

  const DAY_LETTERS = ['L', 'M', 'X', 'J', 'V', 'S', 'D'];
  const DAY_NAMES = ['Lunes', 'Martes', 'Miércoles', 'Jueves', 'Viernes', 'Sábado', 'Domingo'];

  // Los comandos Kotlin del plugin "ble" se invocan con el prefijo plugin:ble|...
  const BLE_COMMANDS = {
    ble_scan: 'plugin:ble|ble_scan',
    ble_connect: 'plugin:ble|ble_connect',
    ble_disconnect: 'plugin:ble|ble_disconnect',
    ble_refresh: 'plugin:ble|ble_refresh',
    ble_set_time: 'plugin:ble|ble_set_time',
    ble_find_watch: 'plugin:ble|ble_find_watch',
    ble_upload_face: 'plugin:ble|ble_upload_face',
    ble_upload_status: 'plugin:ble|ble_upload_status',
    ble_sync_health: 'plugin:ble|ble_sync_health',
    ble_select_face: 'plugin:ble|ble_select_face',
    ble_set_language: 'plugin:ble|ble_set_language',
    ble_set_toggle: 'plugin:ble|ble_set_toggle',
    ble_set_disturb: 'plugin:ble|ble_set_disturb',
    ble_set_range: 'plugin:ble|ble_set_range',
    ble_set_power_save: 'plugin:ble|ble_set_power_save',
    ble_set_wearing: 'plugin:ble|ble_set_wearing',
    ble_set_drink: 'plugin:ble|ble_set_drink',
    ble_set_sedentary: 'plugin:ble|ble_set_sedentary',
    ble_set_alarms: 'plugin:ble|ble_set_alarms',
    ble_exit_app: 'plugin:ble|ble_exit_app'
  };

  function pad2(n) { return String(n).padStart(2, '0'); }

  function todayStr() {
    const d = new Date();
    return d.getFullYear() + '-' + pad2(d.getMonth() + 1) + '-' + pad2(d.getDate());
  }

  function dateStrOfMs(ms) {
    const d = ms ? new Date(ms) : new Date();
    return d.getFullYear() + '-' + pad2(d.getMonth() + 1) + '-' + pad2(d.getDate());
  }

  function parseYmd(s) {
    const m = /^(\d{4})-(\d{2})-(\d{2})$/.exec(String(s || ''));
    if (!m) return new Date();
    return new Date(Number(m[1]), Number(m[2]) - 1, Number(m[3]));
  }

  function ymdOf(d) {
    return d.getFullYear() + '-' + pad2(d.getMonth() + 1) + '-' + pad2(d.getDate());
  }

  function addDaysYmd(ymd, delta) {
    const d = parseYmd(ymd);
    d.setDate(d.getDate() + delta);
    return ymdOf(d);
  }

  function dayLabel(ymd) {
    const s = String(ymd || '');
    const m = /^(\d{4})-(\d{2})-(\d{2})$/.exec(s);
    if (!m) return s || '--';
    try {
      const d = new Date(Number(m[1]), Number(m[2]) - 1, Number(m[3]));
      const txt = d.toLocaleDateString('es-CO', { weekday: 'short', day: 'numeric', month: 'short' });
      return txt.replace(/\.$/, '');
    } catch (_) { return s; }
  }

  function loadJson(key, fallback) {
    try {
      const raw = localStorage.getItem(key);
      if (!raw) return fallback;
      const v = JSON.parse(raw);
      return v == null ? fallback : v;
    } catch (_) { return fallback; }
  }

  function saveJson(key, value) {
    try { localStorage.setItem(key, JSON.stringify(value)); } catch (_) {}
  }

  function deepMerge(base, saved) {
    const out = Array.isArray(base) ? base.slice() : Object.assign({}, base);
    if (!saved || typeof saved !== 'object') return out;
    Object.keys(saved).forEach((k) => {
      const bv = out[k];
      const sv = saved[k];
      if (bv && typeof bv === 'object' && !Array.isArray(bv) && sv && typeof sv === 'object' && !Array.isArray(sv)) {
        out[k] = deepMerge(bv, sv);
      } else if (sv !== undefined) {
        out[k] = sv;
      }
    });
    return out;
  }

  function loadSettings() {
    const saved = loadJson(LS_SETTINGS, {}) || {};
    // Migración desde 0.3.0 (disturb planos -> dnd)
    if (saved.disturb !== undefined && !saved.dnd) {
      saved.dnd = { enabled: !!saved.disturb, start: saved.disturbStart || '22:00', end: saved.disturbEnd || '07:00' };
    }
    // Migración 0.5.1: tabla de códigos de idioma corregida según el APK oficial
    // (español = 4; antes se guardaban 35/7, que el reloj interpretaba como otro idioma).
    if (saved.languageVersion !== 2) {
      saved.language = SETTING_DEFAULTS.language;
      saved.languageVersion = 2;
    }
    return deepMerge(SETTING_DEFAULTS, saved);
  }

  function normalizeAlarm(a, index) {
    const days = Array.isArray(a && a.days) && a.days.length === 7 ? a.days.map(Boolean) : [true, true, true, true, true, true, true];
    return {
      id: (a && a.id) || ('a' + Date.now() + '_' + index),
      hour: Number(a && a.hour != null ? a.hour : 7),
      minute: Number(a && a.minute != null ? a.minute : 0),
      enabled: a && a.enabled != null ? !!a.enabled : true,
      days: days
    };
  }

  function loadAlarms() {
    const raw = loadJson(LS_ALARMS, []);
    if (!Array.isArray(raw)) return [];
    return raw.map(normalizeAlarm);
  }

  function loadWorkouts() {
    const raw = loadJson(LS_WORKOUTS, []);
    if (!Array.isArray(raw)) return [];
    return raw.filter((w) => w && SPORTS[w.sport]).map((w) => ({
      id: w.id || ('w' + w.start),
      sport: w.sport,
      start: Number(w.start || Date.now()),
      end: Number(w.end || w.start || Date.now()),
      durationSec: Math.max(0, Number(w.durationSec || 0)),
      steps: Math.max(0, Number(w.steps || 0)),
      distanceM: Math.max(0, Number(w.distanceM || 0)),
      calories: Math.max(0, Number(w.calories || 0))
    }));
  }

  function normCode(v) { return String(v || '').trim().toLowerCase(); }

  function invoke(cmd, args) {
    if (!TAURI || !TAURI.core || typeof TAURI.core.invoke !== 'function') {
      return Promise.reject(new Error('Esta función solo está disponible dentro de la app HryFine Rust.'));
    }
    return TAURI.core.invoke(BLE_COMMANDS[cmd] || cmd, args || {});
  }

  function errorText(err) {
    if (err == null) return 'Error desconocido';
    if (typeof err === 'string') return err;
    if (err.message) return err.message;
    try { return JSON.stringify(err); } catch (_) { return String(err); }
  }

  function normalizeProfile(raw) {
    if (!raw || raw.rid == null || raw.shape == null) return null;
    const formatId = String(raw.formatId != null ? raw.formatId : (raw.format_id != null ? raw.format_id : '8'));
    return {
      rid: Number(raw.rid),
      shape: Number(raw.shape),
      formatId: formatId === '8' ? '8' : '2',
      feature: raw.feature || DEFAULT_FEATURE,
      maxDialBytes: Number(raw.maxDialBytes || raw.max_dial_bytes || 73728),
      deviceName: raw.deviceName || raw.name || 'Smartwatch',
      address: raw.address || ''
    };
  }

  function loadProfile() {
    try {
      const raw = localStorage.getItem(LS_PROFILE);
      if (!raw) return null;
      const p = normalizeProfile(JSON.parse(raw));
      return p && p.rid > 0 && p.shape > 0 ? Object.assign(p, { saved: true }) : null;
    } catch (_) { return null; }
  }

  function loadAddress() {
    try { return localStorage.getItem(LS_ADDRESS) || ''; } catch (_) { return ''; }
  }

  function loadHealth() {
    try {
      const raw = localStorage.getItem(LS_HEALTH);
      if (!raw) return null;
      const h = JSON.parse(raw);
      return (h && h.data) ? h : null;
    } catch (_) { return null; }
  }

  function normalizeHealth(raw) {
    const r = raw || {};
    const arr = (v) => (Array.isArray(v) ? v : []);
    return {
      today: r.today || null,
      hourly: arr(r.hourly),
      heart: arr(r.heart),
      bloodPressure: arr(r.bloodPressure),
      sleep: arr(r.sleep),
      otherSubs: arr(r.otherSubs),
      frames: Number(r.frames || 0),
      ended: !!r.ended,
      reason: r.reason || ''
    };
  }

  const state = {
    view: 'home',
    conn: 'disconnected',
    device: null,
    profile: loadProfile(),
    lastAddress: loadAddress(),
    scanBusy: false,
    connectBusy: false,
    health: loadHealth(),
    healthBusy: false,
    healthError: '',
    healthDay: todayStr(),
    settings: loadSettings(),
    alarms: loadAlarms(),
    lastReplaced: loadJson(LS_REPLACED, null),
    workouts: loadWorkouts(),
    store: {
      items: [], page: 0, lastPage: 1, total: 0,
      loading: false, loaded: false, error: '', query: '', installId: null
    },
    pendingItem: null,
    pendingMode: 'install',
    transfer: null,
    exercise: {
      sport: 'walk', running: false, paused: false, startedAt: 0, elapsedMs: 0, timerId: null
    },
    stats: {
      kind: 'activity', mode: 'week', anchor: todayStr()
    }
  };

  function installedMap() {
    const m = loadJson(LS_INSTALLED, {});
    return (m && typeof m === 'object') ? m : {};
  }

  function rememberInstalled(item, code) {
    const key = normCode(code);
    if (!key || !item || item.id == null) return;
    const map = installedMap();
    map[key] = { id: item.id, name: item.alias_en || item.alias || item.name || 'Esfera', size: Number(item.bin_file_size || 0) };
    saveJson(LS_INSTALLED, map);
  }

  function installedInfoFor(code) {
    const map = installedMap();
    return map[normCode(code)] || null;
  }

  function setLastReplaced(value) {
    state.lastReplaced = value || null;
    if (value) saveJson(LS_REPLACED, value);
    else { try { localStorage.removeItem(LS_REPLACED); } catch (_) {} }
  }

  function parseTimeToMin(text, fallback) {
    const m = /^(\d{1,2}):(\d{2})$/.exec(String(text || '').trim());
    if (!m) return fallback;
    const h = Number(m[1]);
    const min = Number(m[2]);
    if (h > 23 || min > 59) return fallback;
    return h * 60 + min;
  }

  let toastTimer = null;
  function toast(msg, kind) {
    const el = $('toast');
    el.textContent = msg;
    el.className = 'toast show' + (kind ? ' ' + kind : '');
    clearTimeout(toastTimer);
    toastTimer = setTimeout(() => { el.className = 'toast' + (kind ? ' ' + kind : ''); }, 3600);
  }

  // Caché de miniaturas (data URLs obtenidas por Rust; nunca se pide la imagen al WebView).
  const imageCache = new Map();
  function loadThumb(url) {
    if (imageCache.has(url)) return imageCache.get(url);
    const p = invoke('store_thumb', { url: url }).catch((e) => { imageCache.delete(url); throw e; });
    imageCache.set(url, p);
    return p;
  }

  function kb(bytes) {
    const n = Number(bytes || 0);
    if (n >= 1024) return (n / 1024).toFixed(n >= 10240 ? 0 : 1) + ' KB';
    return n + ' B';
  }

  function screenFromProject(project) {
    const m = /(\d{2,4})x(\d{2,4})/.exec(project || '');
    return m ? m[1] + '×' + m[2] : '';
  }

  function fmtInt(n) {
    const v = Number(n || 0);
    try { return v.toLocaleString('es-CO'); } catch (_) { return String(v); }
  }

  function fmtHM(mins) {
    const m = Math.max(0, Math.round(Number(mins || 0)));
    return Math.floor(m / 60) + ' h ' + String(m % 60).padStart(2, '0') + ' min';
  }

  function fmtMinutes(min) {
    const m = ((Number(min || 0) % 1440) + 1440) % 1440;
    return String(Math.floor(m / 60)).padStart(2, '0') + ':' + String(m % 60).padStart(2, '0');
  }

  function fmtDateTime(ms) {
    try {
      return new Date(ms).toLocaleString('es-CO', { day: '2-digit', month: 'short', hour: '2-digit', minute: '2-digit' });
    } catch (_) { return new Date(ms).toLocaleString(); }
  }

  function fmtHMS(totalSec) {
    const s = Math.max(0, Math.floor(Number(totalSec || 0)));
    return pad2(Math.floor(s / 3600)) + ':' + pad2(Math.floor((s % 3600) / 60)) + ':' + pad2(s % 60);
  }

  function fmtKm(meters) {
    const km = Number(meters || 0) / 1000;
    return (km >= 10 ? km.toFixed(1) : km.toFixed(2)) + ' km';
  }

  // ------------------------------------------------------------------ navegación
  const TAB_PARENT = {
    home: 'home', watch: 'watch', health: 'health', store: 'store', settings: 'settings',
    exercise: 'home', stats: 'health', 'device-settings': 'settings'
  };

  function renderHeader() {
    const pill = $('connPill');
    const text = $('connPillText');
    if (state.conn === 'connected' && state.device) {
      pill.className = 'pill pill-on';
      text.textContent = 'Conectado';
    } else if (state.conn === 'connecting') {
      pill.className = 'pill pill-busy';
      text.textContent = 'Conectando…';
    } else {
      pill.className = 'pill pill-off';
      text.textContent = 'Sin reloj';
    }
    const sub = $('topSub');
    if (state.view === 'home') sub.textContent = 'Tu resumen diario, sin anuncios ni cuentas';
    else if (state.view === 'watch') sub.textContent = 'Tu reloj, sin anuncios ni cuentas';
    else if (state.view === 'health') sub.textContent = 'Pasos, sueño y constantes';
    else if (state.view === 'store') sub.textContent = 'Esferas gratuitas para tu reloj';
    else if (state.view === 'exercise') sub.textContent = 'Registra tu entrenamiento';
    else if (state.view === 'stats') sub.textContent = 'Semana, mes y año';
    else if (state.view === 'device-settings') sub.textContent = 'Ajustes del reloj';
    else sub.textContent = 'Privacidad primero';
    const parent = TAB_PARENT[state.view] || state.view;
    document.querySelectorAll('.tab').forEach((el) => el.classList.toggle('active', el.dataset.view === parent));
  }

  function switchView(view) {
    state.view = view;
    document.querySelectorAll('.view').forEach((el) => el.classList.toggle('active', el.id === 'view-' + view));
    renderHeader();
    if (view === 'home') renderHome();
    if (view === 'health') {
      // Al entrar a Salud siempre se muestra el día de hoy; el usuario puede cambiarlo después.
      state.healthDay = todayStr();
      renderHealth();
    }
    if (view === 'store') {
      if (!state.profile) {
        $('storeNoProfile').classList.remove('hidden');
        $('storeBody').classList.add('hidden');
      } else {
        $('storeNoProfile').classList.add('hidden');
        $('storeBody').classList.remove('hidden');
        renderStore();
        if (!state.store.loaded && !state.store.loading) loadStore(false);
      }
    }
    if (view === 'settings') renderSettings();
    if (view === 'device-settings') renderDeviceSettings();
    if (view === 'exercise') renderExercise();
    if (view === 'stats') renderStats();
    window.scrollTo(0, 0);
  }

  // ------------------------------------------------------------------ botón atrás / salida
  function openExitConfirm() {
    const el = $('exitOverlay');
    if (!el) return false;
    const txt = $('exitText');
    const ex = state.exercise;
    if (txt) {
      if (ex && (ex.running || ex.paused)) {
        txt.textContent = 'Hay un entrenamiento en curso. Si sales ahora, se cerrará la app y el entrenamiento no se guardará.';
      } else if (state.conn === 'connected') {
        txt.textContent = 'Si sales, se cerrará la app y se desconectará el reloj. No se modifica nada en el reloj ni en tus datos guardados.';
      } else {
        txt.textContent = 'Si sales, se cerrará la app. Tus datos guardados y la configuración del reloj no se modifican.';
      }
    }
    el.classList.remove('hidden');
    return true;
  }

  function closeExitConfirm() {
    const el = $('exitOverlay');
    if (el) el.classList.add('hidden');
  }

  async function exitApp() {
    closeExitConfirm();
    try {
      await invoke('ble_exit_app', {});
    } catch (e) {
      toast(errorText(e), 'err');
    }
  }

  // MainActivity llama a esta función al pulsar el botón atrás de Android.
  function handleBack() {
    const visible = (id) => { const el = $(id); return !!el && !el.classList.contains('hidden'); };
    if (visible('exitOverlay')) { closeExitConfirm(); return 'handled'; }
    if (visible('scanOverlay')) {
      if (state.scanBusy) { toast('Espera a que termine el escaneo…'); return 'handled'; }
      closeScan();
      return 'handled';
    }
    if (visible('confirmOverlay')) { closeConfirm(); return 'handled'; }
    if (visible('transferOverlay')) {
      if (state.transfer && state.transfer.active) { toast('Espera a que termine la transferencia de la esfera…'); return 'handled'; }
      closeTransfer();
      return 'handled';
    }
    if (state.view !== 'home') {
      switchView('home');
      return 'handled';
    }
    openExitConfirm();
    return 'handled';
  }
  window.__hryfireHandleBack = handleBack;

  // ------------------------------------------------------------------ datos de salud por día
  function healthForDate(ymd) {
    const entry = state.health;
    const d = normalizeHealth(entry ? entry.data : null);
    const totalsDate = entry ? (entry.todayDate || dateStrOfMs(entry.syncedAt)) : '';
    let steps = null, distance = null, calories = null;
    if (entry && ymd === totalsDate && d.today) {
      steps = Number(d.today.steps || 0);
      distance = Number(d.today.distance || 0);
      calories = Number(d.today.calories || 0);
    } else {
      const hourly = d.hourly.filter((h) => String(h.date) === ymd);
      if (hourly.length) {
        steps = hourly.reduce((a, h) => a + Number(h.steps || 0), 0);
        distance = hourly.reduce((a, h) => a + Number(h.distance || 0), 0);
        calories = hourly.reduce((a, h) => a + Number(h.calories || 0), 0);
      }
    }
    const hourly = d.hourly.filter((h) => String(h.date) === ymd);
    const hearts = d.heart.filter((h) => String(h.date) === ymd)
      .sort((a, b) => String(b.time || '').localeCompare(String(a.time || '')));
    const bps = d.bloodPressure.filter((b) => String(b.date) === ymd)
      .sort((a, b) => String(b.time || '').localeCompare(String(a.time || '')));
    const sleeps = d.sleep.filter((s) => String(s.date) === ymd)
      .sort((a, b) => String(b.startMin || '').localeCompare(String(a.startMin || '')));
    const sleepMin = sleeps.length ? (Number(sleeps[0].lightMin || 0) + Number(sleeps[0].deepMin || 0)) : null;
    return {
      hasEntry: !!entry, data: d, totalsDate,
      steps, distance, calories, sleepMin,
      heart: hearts.length ? Number(hearts[0].bpm || 0) : null,
      bp: bps.length ? { sys: Number(bps[0].systolic || 0), dia: Number(bps[0].diastolic || 0) } : null,
      hourly, hearts, bps, sleeps
    };
  }

  // ------------------------------------------------------------------ inicio
  function renderHome() {
    const now = new Date();
    const h = now.getHours();
    $('homeGreeting').textContent = h < 12 ? 'Buenos días' : (h < 19 ? 'Buenas tardes' : 'Buenas noches');
    let dateText = todayStr();
    try {
      dateText = now.toLocaleDateString('es-CO', { weekday: 'long', day: 'numeric', month: 'long' });
    } catch (_) {}
    $('homeDate').textContent = dateText;

    const connected = state.conn === 'connected' && state.device;
    const badge = $('homeConnBadge');
    badge.textContent = connected ? 'Reloj conectado' : 'Sin reloj';
    badge.className = 'badge' + (connected ? ' badge-green' : '');

    const today = todayStr();
    const info = healthForDate(today);
    const steps = info.steps == null ? 0 : info.steps;
    const ring = $('homeRing');
    const C = 2 * Math.PI * 50;
    const frac = Math.max(0, Math.min(1, steps / STEPS_GOAL));
    ring.style.strokeDasharray = C.toFixed(2);
    ring.style.strokeDashoffset = (C * (1 - frac)).toFixed(2);
    $('homeSteps').textContent = fmtInt(steps);
    $('homeDistance').textContent = info.distance == null ? '--' : fmtInt(info.distance);
    $('homeCalories').textContent = info.calories == null ? '--' : fmtInt(info.calories) + ' kcal';
    $('homeSleep').textContent = info.sleepMin == null ? '--' : fmtHM(info.sleepMin);
    $('homeHeart').textContent = info.heart == null ? '--' : info.heart + ' lpm';
    $('homeBattery').textContent = connected && state.device.battery != null ? state.device.battery + ' %' : '--';
    $('homeGoal').textContent = fmtInt(STEPS_GOAL);

    const hint = $('homeHint');
    if (!info.hasEntry) hint.textContent = 'Sincroniza Salud para ver tus datos de hoy.';
    else if (info.steps == null && info.heart == null && info.sleepMin == null) hint.textContent = 'Reloj sincronizado, pero aún no hay datos de hoy.';
    else hint.textContent = 'Datos de hoy · última sincronización ' + fmtDateTime(state.health.syncedAt) + '.';

    $('homeTodaySteps').textContent = info.steps == null ? '--' : fmtInt(info.steps);
    $('homeTodayDistance').textContent = info.distance == null ? '--' : fmtInt(info.distance);
    $('homeTodayCalories').textContent = info.calories == null ? '--' : fmtInt(info.calories);
    $('homeTodaySleep').textContent = info.sleepMin == null ? '--' : fmtHM(info.sleepMin);
    $('homeTodayHeart').textContent = info.heart == null ? '--' : info.heart + ' lpm';
    $('homeTodayBp').textContent = info.bp ? info.bp.sys + '/' + info.bp.dia : '--';

    const syncBtn = $('btnHomeSync');
    syncBtn.disabled = !connected || state.healthBusy;
    syncBtn.textContent = state.healthBusy ? 'Leyendo…' : 'Sincronizar';
    renderWorkoutList($('homeWorkouts'), state.workouts.slice().sort((a, b) => b.start - a.start).slice(0, 3), 'Aún no has registrado entrenamientos. Pulsa Ejercicio para empezar.');
  }

  function workoutSummary(w) {
    const sp = SPORTS[w.sport] || SPORTS.walk;
    return {
      icon: sp.ico,
      title: sp.name,
      sub: fmtDateTime(w.start) + ' · ' + fmtHMS(w.durationSec),
      val: fmtKm(w.distanceM) + ' · ' + fmtInt(w.calories) + ' kcal'
    };
  }

  function renderWorkoutList(box, list, emptyText) {
    box.innerHTML = '';
    if (!list.length) {
      const e = document.createElement('div');
      e.className = 'empty-readings';
      e.textContent = emptyText;
      box.appendChild(e);
      return;
    }
    list.forEach((w) => {
      const s = workoutSummary(w);
      const row = document.createElement('div');
      row.className = 'workout-row';
      const ico = document.createElement('span'); ico.className = 'workout-ico'; ico.textContent = s.icon;
      const main = document.createElement('div'); main.className = 'workout-main';
      const t = document.createElement('strong'); t.textContent = s.title;
      const sub = document.createElement('small'); sub.textContent = s.sub;
      main.appendChild(t); main.appendChild(sub);
      const val = document.createElement('div'); val.className = 'workout-val'; val.textContent = s.val;
      row.appendChild(ico); row.appendChild(main); row.appendChild(val);
      box.appendChild(row);
    });
  }

  // ------------------------------------------------------------------ reloj
  function renderWatch() {
    const connected = state.conn === 'connected' && state.device;
    $('watchEmpty').classList.toggle('hidden', !!connected);
    $('watchConnected').classList.toggle('hidden', !connected);
    $('btnReconnect').classList.toggle('hidden', !state.lastAddress || !!connected);
    if (!connected) {
      $('btnReconnect').textContent = state.lastAddress ? 'Conectar al último reloj' : '';
      return;
    }
    const d = state.device;
    const p = state.profile || normalizeProfile(d) || {};
    $('devName').textContent = d.name || 'Smartwatch';
    $('devAddr').textContent = d.address || '--';
    $('devBattery').textContent = (d.battery != null ? d.battery : '--');
    $('devFirmware').textContent = d.firmware || '--';
    $('devFirmware').title = d.project || '';
    $('devProfile').textContent = 'rid ' + p.rid + ' · forma ' + p.shape + ' · fmt ' + p.formatId;
    const screen = screenFromProject(d.project);
    $('devScreen').textContent = (screen ? screen + ' px · ' : '') + 'máx ' + Math.round((p.maxDialBytes || 73728) / 1024) + ' KB';
    $('devScreen').title = d.project || '';
    $('devMtu').textContent = d.mtu ? 'BLE · MTU ' + d.mtu : 'BLE';
    renderFaces(d.faces || [], d.activeFace);
  }

  function renderFaces(faces, active) {
    const list = $('facesList');
    list.innerHTML = '';
    const items = Array.isArray(faces) ? faces : [];
    $('facesCount').textContent = String(items.length);
    const activeLower = (active || '').toLowerCase();
    if (!items.length) {
      const row = document.createElement('div');
      row.className = 'face-row';
      row.innerHTML = '<span class="face-dot"></span><span class="face-code">Aún no se leyó la lista de esferas</span>';
      list.appendChild(row);
      return;
    }
    items.forEach((code) => {
      const codeLower = normCode(code);
      const isActive = codeLower === activeLower;
      const row = document.createElement('div');
      row.className = 'face-row' + (isActive ? ' active' : '');
      const dot = document.createElement('span'); dot.className = 'face-dot';
      const c = document.createElement('span'); c.className = 'face-code'; c.textContent = codeLower;
      const info = installedInfoFor(codeLower);
      if (info && info.name) c.title = info.name;
      row.appendChild(dot); row.appendChild(c);
      if (isActive) {
        const tag = document.createElement('span'); tag.className = 'face-tag'; tag.textContent = 'ACTIVA';
        row.appendChild(tag);
      } else {
        const btn = document.createElement('button');
        btn.className = 'btn btn-soft face-activate';
        btn.textContent = 'Activar';
        btn.disabled = state.conn !== 'connected';
        btn.addEventListener('click', () => activateFace(codeLower));
        row.appendChild(btn);
      }
      list.appendChild(row);
    });
  }

  async function activateFace(code) {
    const codeLower = normCode(code);
    if (!codeLower) return;
    if (state.conn !== 'connected') { toast('Conecta el reloj para activar una esfera', 'err'); return; }
    try {
      await invoke('ble_select_face', { code: codeLower });
      if (state.device) state.device.activeFace = codeLower;
      if (state.lastReplaced && normCode(state.lastReplaced.code) === codeLower) setLastReplaced(null);
      toast('Esfera activada en el reloj', 'ok');
      renderAll();
      await refreshWatch(true);
    } catch (e) {
      toast(errorText(e), 'err');
    }
  }

  function applySnapshot(snap) {
    const raw = snap || {};
    const profile = normalizeProfile(raw);
    state.device = {
      name: raw.name || 'Smartwatch',
      address: raw.address || (state.device && state.device.address) || state.lastAddress || '',
      battery: raw.battery != null ? raw.battery : null,
      firmware: raw.firmware || '',
      project: raw.project || '',
      mtu: raw.mtu || 0,
      faces: Array.isArray(raw.faces) ? raw.faces : [],
      activeFace: raw.activeFace || ''
    };
    if (profile) {
      profile.deviceName = state.device.name;
      profile.address = state.device.address;
      state.profile = profile;
      try { localStorage.setItem(LS_PROFILE, JSON.stringify(profile)); } catch (_) {}
    }
    if (state.device.address) {
      state.lastAddress = state.device.address;
      try { localStorage.setItem(LS_ADDRESS, state.device.address); } catch (_) {}
    }
    renderAll();
  }

  async function connectTo(address) {
    if (!address || state.connectBusy) return;
    state.connectBusy = true;
    state.conn = 'connecting';
    renderHeader();
    try {
      const snap = await invoke('ble_connect', { address: address });
      state.conn = 'connected';
      applySnapshot(snap);
      toast('Reloj conectado', 'ok');
      return true;
    } catch (e) {
      state.conn = 'disconnected';
      renderHeader();
      throw new Error(errorText(e));
    } finally {
      state.connectBusy = false;
      renderHeader();
    }
  }

  // ------------------------------------------------------------------ escaneo
  function renderScanReconnect() {
    const btn = $('btnScanReconnect');
    if (!btn) return;
    const show = !!state.lastAddress && state.conn !== 'connected';
    btn.classList.toggle('hidden', !show);
    btn.disabled = state.scanBusy || state.connectBusy;
    if (show) btn.textContent = 'Conectar directamente al último reloj (' + state.lastAddress + ')';
  }

  function openScan() {
    $('scanOverlay').classList.remove('hidden');
    $('scanResults').innerHTML = '';
    $('scanError').classList.add('hidden');
    $('scanProgress').classList.remove('hidden');
    $('scanSub').textContent = 'Acerca el reloj, activa su Bluetooth y cierra HryFine.';
    state.scanBusy = true;
    renderScanReconnect();
    invoke('ble_scan', { durationMs: 10000 }).then((res) => {
      state.scanBusy = false;
      $('scanProgress').classList.add('hidden');
      renderScanReconnect();
      const devices = (res && Array.isArray(res.devices)) ? res.devices.slice() : [];
      devices.sort((a, b) => score(b) - score(a) || (b.rssi || -999) - (a.rssi || -999));
      if (!devices.length) {
        showScanError('No se encontró ningún dispositivo Bluetooth. Comprueba que el Bluetooth del teléfono esté activo y que el reloj esté cerca.');
        return;
      }
      renderScanResults(devices);
    }).catch((e) => {
      state.scanBusy = false;
      $('scanProgress').classList.add('hidden');
      renderScanReconnect();
      showScanError(errorText(e));
    });
  }

  function isLastWatch(d) {
    return !!state.lastAddress && !!d.address && d.address.toUpperCase() === state.lastAddress.toUpperCase();
  }

  function isHryName(d) {
    const n = String(d.name || '').toLowerCase().trim();
    return n.includes('smartwatch') || n.includes('hry') || n.includes('laxas') || n.includes('e06b') || n.includes('t39');
  }

  function isStrongWatch(d) {
    return !!d.compatible || isLastWatch(d) || isHryName(d);
  }

  function score(d) {
    let s = 0;
    if (d.compatible) s += 20;
    if (isLastWatch(d)) s += 10;
    if (isHryName(d)) s += 8;
    const n = String(d.name || '').toLowerCase().trim();
    if (n.includes('watch') || n.includes('band')) s += 2;
    return s;
  }

  function scanBadge(d) {
    if (isLastWatch(d)) return 'Tu reloj';
    if (d.compatible) return 'Compatible';
    if (isHryName(d)) return 'Reloj HryFine';
    return '';
  }

  function showScanError(msg) {
    const el = $('scanError');
    el.textContent = msg;
    el.classList.remove('hidden');
  }

  function makeScanItem(d) {
    const btn = document.createElement('button');
    btn.className = 'scan-item';
    btn.type = 'button';
    const ico = document.createElement('span'); ico.className = 'scan-ico';
    ico.innerHTML = '<svg viewBox="0 0 24 24" width="20" height="20"><path d="M9 2h6l1 4.2a8 8 0 0 1 0 11.6L15 22H9l-1-4.2a8 8 0 0 1 0-11.6L9 2Zm-1 10a4 4 0 1 0 8 0 4 4 0 0 0-8 0Z" fill="currentColor"/></svg>';
    const txt = document.createElement('span');
    const strong = document.createElement('strong'); strong.textContent = d.name || 'Dispositivo sin nombre';
    const small = document.createElement('small'); small.textContent = d.address || '';
    txt.appendChild(strong); txt.appendChild(small);
    const badgeText = scanBadge(d);
    if (badgeText) {
      const badge = document.createElement('span');
      badge.className = 'scan-badge' + (badgeText === 'Tu reloj' ? ' scan-badge-own' : '');
      badge.textContent = badgeText;
      txt.appendChild(badge);
    }
    const rssi = document.createElement('span'); rssi.className = 'scan-rssi'; rssi.textContent = (d.rssi != null ? d.rssi + ' dBm' : '');
    btn.appendChild(ico); btn.appendChild(txt); btn.appendChild(rssi);
    btn.addEventListener('click', () => pickScanDevice(d, btn));
    return btn;
  }

  function renderScanResults(devices) {
    const box = $('scanResults');
    box.innerHTML = '';
    const watches = devices.filter(isStrongWatch);
    if (!watches.length) {
      showScanError('No se detectó tu reloj HryFine. Si HryFine sigue abierto (aunque esté en segundo plano), ciérralo o fuerza su detención en Ajustes › Aplicaciones: mientras está conectado, el reloj deja de anunciarse por Bluetooth. También puedes probar con los dispositivos de abajo.');
      devices.forEach((d) => box.appendChild(makeScanItem(d)));
      return;
    }
    watches.forEach((d) => box.appendChild(makeScanItem(d)));
    const others = devices.filter((d) => !isStrongWatch(d));
    if (others.length) {
      const details = document.createElement('details');
      details.className = 'scan-others';
      const summary = document.createElement('summary');
      summary.textContent = 'Otros dispositivos cercanos (' + others.length + ')';
      details.appendChild(summary);
      others.forEach((d) => details.appendChild(makeScanItem(d)));
      box.appendChild(details);
    }
  }

  async function pickScanDevice(d, btn) {
    if (state.connectBusy) return;
    const items = $('scanResults').querySelectorAll('button');
    items.forEach((b) => { b.disabled = true; });
    $('scanSub').textContent = 'Conectando con ' + (d.name || d.address) + '…';
    $('scanError').classList.add('hidden');
    try {
      await connectTo(d.address);
      closeScan();
    } catch (e) {
      items.forEach((b) => { b.disabled = false; });
      $('scanSub').textContent = 'No se pudo conectar. Cierra HryFine y vuelve a intentarlo.';
      showScanError(errorText(e));
      renderHeader();
    }
  }

  function closeScan() {
    $('scanOverlay').classList.add('hidden');
    renderHeader();
  }

  // ------------------------------------------------------------------ tienda
  function profileForStore() { return state.profile; }

  function renderProfileBar() {
    const p = state.profile;
    const el = $('storeProfileText');
    if (!p) { el.textContent = 'Conecta el reloj para cargar su perfil'; return; }
    const live = state.conn === 'connected';
    el.textContent = 'rid ' + p.rid + ' · forma ' + p.shape + ' · formato ' + p.formatId +
      ' · hasta ' + Math.round((p.maxDialBytes || 73728) / 1024) + ' KB' + (live ? '' : ' · perfil guardado');
  }

  async function loadStore(reset, force) {
    const p = profileForStore();
    if (!p) {
      $('storeNoProfile').classList.remove('hidden');
      $('storeBody').classList.add('hidden');
      return;
    }
    if (state.store.loading) return;
    if (reset) {
      state.store.page = 0;
      state.store.lastPage = 1;
      state.store.items = [];
      state.store.loaded = false;
      state.store.error = '';
    }
    if (state.store.loaded && state.store.page >= state.store.lastPage && !force) return;
    state.store.loading = true;
    state.store.error = '';
    renderStore();
    try {
      const nextPage = state.store.page + 1;
      const res = await invoke('store_list', {
        rid: p.rid,
        shape: p.shape,
        formatId: String(p.formatId),
        binsize: p.maxDialBytes || 73728,
        page: nextPage,
        limit: 100,
        feature: p.feature || DEFAULT_FEATURE,
        force: !!force
      });
      const items = (res && Array.isArray(res.data)) ? res.data : [];
      const seen = new Set(state.store.items.map((x) => x.id));
      items.forEach((it) => { if (!seen.has(it.id)) state.store.items.push(it); });
      state.store.page = nextPage;
      state.store.lastPage = Number(res && res.last_page) || nextPage;
      state.store.total = Number(res && res.total) || state.store.items.length;
      state.store.loaded = true;
    } catch (e) {
      state.store.error = errorText(e);
    } finally {
      state.store.loading = false;
      if (state.view === 'store') renderStore();
    }
  }

  function renderStore() {
    renderProfileBar();
    const p = state.profile;
    if (!p) return;
    const st = state.store;
    const rep = state.lastReplaced;
    const active = normCode(state.device && state.device.activeFace);
    const canReinstall = rep && rep.id != null && normCode(rep.code) !== active;
    $('storeReplaced').classList.toggle('hidden', !canReinstall);
    if (canReinstall) {
      $('replacedName').textContent = rep.name || 'Esfera anterior';
      $('replacedCode').textContent = normCode(rep.code);
    }
    $('storeLoading').classList.toggle('hidden', !st.loading);
    $('btnStoreRefresh').disabled = st.loading;
    if (st.error) {
      $('storeErrorText').textContent = st.error;
      $('storeError').classList.remove('hidden');
    } else {
      $('storeError').classList.add('hidden');
    }
    const q = (st.query || '').trim().toLowerCase();
    const items = st.items.filter((it) => {
      if (!q) return true;
      const hay = [it.alias, it.alias_en, it.title, String(it.id)].join(' ').toLowerCase();
      return hay.includes(q);
    });
    const grid = $('storeGrid');
    grid.innerHTML = '';
    if (!items.length && !st.loading && !st.error && st.loaded) {
      $('storeEmpty').classList.remove('hidden');
    } else {
      $('storeEmpty').classList.add('hidden');
    }
    items.forEach((it) => grid.appendChild(renderDialCard(it)));
    observeThumbs(grid);
    if (st.loaded) {
      $('storeStatus').textContent = items.length + ' de ' + st.total + ' esferas gratuitas compatibles';
    } else if (!st.loading && !st.error) {
      $('storeStatus').textContent = '';
    } else if (st.loading) {
      $('storeStatus').textContent = 'Consultando el catálogo público…';
    }
    const more = st.loaded && st.page < st.lastPage;
    $('btnLoadMore').classList.toggle('hidden', !more);
    $('btnLoadMore').disabled = st.loading;
    $('btnLoadMore').textContent = st.loading ? 'Cargando…' : 'Cargar más esferas';
  }

  let thumbObserver = null;
  function observeThumbs(root) {
    if (thumbObserver) { thumbObserver.disconnect(); thumbObserver = null; }
    const cards = Array.from(root.querySelectorAll('.dial-card'));
    if (!cards.length) return;
    if (!('IntersectionObserver' in window)) {
      cards.forEach((c) => { if (c._loadThumb) c._loadThumb(); });
      return;
    }
    thumbObserver = new IntersectionObserver((entries) => {
      entries.forEach((entry) => {
        if (entry.isIntersecting) {
          thumbObserver.unobserve(entry.target);
          if (entry.target._loadThumb) entry.target._loadThumb();
        }
      });
    }, { rootMargin: '320px 0px' });
    cards.forEach((c) => thumbObserver.observe(c));
  }

  function renderDialCard(it) {
    const card = document.createElement('article');
    card.className = 'dial-card';
    const code = normCode(it.title);
    const active = normCode(state.device && state.device.activeFace);
    const faces = new Set(((state.device && state.device.faces) || []).map(normCode));
    const isActive = !!code && code === active;
    const isInstalled = !!code && (faces.has(code) || isActive);
    if (isInstalled) card.className += isActive ? ' is-active' : ' is-installed';
    const thumb = document.createElement('div');
    thumb.className = 'dial-thumb';
    const name = it.alias_en || it.alias || 'Esfera';
    if (it.thumb) {
      const placeholder = document.createElement('div'); placeholder.className = 'fallback';
      placeholder.textContent = 'Cargando vista…';
      thumb.appendChild(placeholder);
      const img = document.createElement('img');
      img.alt = name;
      img.decoding = 'async';
      let usedDirect = false;
      const attach = (src) => {
        placeholder.remove();
        img.src = src;
        if (!img.parentNode) thumb.appendChild(img);
      };
      img.onload = () => { placeholder.remove(); };
      img.onerror = () => {
        if (!usedDirect) {
          usedDirect = true;
          // Segundo intento: el CDN público por HTTP directo (la CSP y el manifiesto lo permiten).
          img.src = it.thumb;
          return;
        }
        placeholder.textContent = 'Sin vista previa';
        if (img.parentNode) img.remove();
        if (!placeholder.parentNode) thumb.appendChild(placeholder);
      };
      card.dataset.thumbPending = '1';
      card._loadThumb = () => {
        if (card.dataset.thumbPending !== '1') return;
        card.dataset.thumbPending = '0';
        loadThumb(it.thumb).then((dataUrl) => {
          if (!dataUrl) { placeholder.textContent = 'Sin vista previa'; return; }
          attach(dataUrl);
        }).catch(() => {
          usedDirect = true;
          attach(it.thumb);
        });
      };
    } else {
      const fb = document.createElement('div'); fb.className = 'fallback';
      fb.textContent = 'Sin vista previa';
      thumb.appendChild(fb);
    }
    if (isInstalled) {
      const badge = document.createElement('span');
      badge.className = 'dial-badge' + (isActive ? ' active' : '');
      badge.textContent = isActive ? 'Activa' : 'Instalada';
      thumb.appendChild(badge);
    }
    const info = document.createElement('div');
    info.className = 'dial-info';
    const nameEl = document.createElement('div'); nameEl.className = 'dial-name'; nameEl.textContent = name; nameEl.title = (it.alias || '') + ' ' + (it.alias_en || '');
    const codeEl = document.createElement('div'); codeEl.className = 'dial-code'; codeEl.textContent = it.title || ('#' + it.id);
    const meta = document.createElement('div'); meta.className = 'dial-meta';
    const size = document.createElement('span'); size.className = 'dial-size'; size.textContent = kb(it.bin_file_size);
    const btn = document.createElement('button');
    btn.className = 'btn btn-soft dial-install';
    const installing = state.store.installId != null;
    const limit = Number((state.profile && state.profile.maxDialBytes) || 73728);
    const tooBig = Number(it.bin_file_size || 0) > limit;
    const connected = state.conn === 'connected';
    if (installing) {
      btn.textContent = '...';
      btn.disabled = true;
    } else if (isActive) {
      btn.textContent = 'Activa';
      btn.disabled = true;
      btn.classList.add('is-active');
    } else if (isInstalled) {
      btn.textContent = 'Activar';
      btn.disabled = !connected;
      btn.classList.add('is-installed');
      btn.title = 'Ya está instalada en el reloj; pulsa para activarla.';
    } else if (tooBig) {
      btn.textContent = 'No cabe';
      btn.disabled = true;
      btn.title = 'La esfera supera el máximo de tu reloj (' + Math.round(limit / 1024) + ' KB)';
    } else {
      btn.textContent = 'Instalar';
      btn.disabled = !connected;
    }
    btn.addEventListener('click', () => {
      if (isInstalled && !isActive) activateFace(it.title);
      else openConfirm(it);
    });
    meta.appendChild(size); meta.appendChild(btn);
    info.appendChild(nameEl); info.appendChild(codeEl); info.appendChild(meta);
    card.appendChild(thumb); card.appendChild(info);
    return card;
  }

  function openConfirm(it) {
    if (state.conn !== 'connected') { toast('Conecta el reloj para instalar esferas', 'err'); return; }
    state.pendingItem = it;
    const name = it.alias_en || it.alias || 'Esfera';
    $('confirmTitle').textContent = 'Instalar «' + name + '»';
    $('confirmText').textContent = 'Se descargará la esfera gratuita (' + kb(it.bin_file_size) + ', código ' + it.title + '), se enviará a tu reloj y se activará. La esfera activa actual será reemplazada; si se descargó antes con HryFine Rust podrás reinstalarla desde la tienda sin volver a descargarla. Las demás esferas instaladas se conservan. HryFine debe estar cerrado.';
    $('btnConfirmOk').textContent = 'Instalar en reloj';
    $('confirmOverlay').classList.remove('hidden');
  }

  function closeConfirm() {
    $('confirmOverlay').classList.add('hidden');
    state.pendingItem = null;
  }

  function findStoreItemByCode(code) {
    const c = normCode(code);
    if (!c) return null;
    const found = state.store.items.find((it) => normCode(it.title) === c);
    if (found) return { id: found.id, name: found.alias_en || found.alias || 'Esfera', code: c };
    const info = installedInfoFor(c);
    return info ? { id: info.id, name: info.name || 'Esfera', code: c } : null;
  }

  async function reinstallReplaced() {
    const rep = state.lastReplaced;
    if (!rep || rep.id == null) { toast('No hay una esfera anterior guardada para reinstalar', 'err'); return; }
    if (state.conn !== 'connected') { toast('Conecta el reloj para reinstalar', 'err'); return; }
    if (state.store.installId != null) return;
    const item = state.store.items.find((x) => Number(x.id) === Number(rep.id)) || {
      id: rep.id,
      title: rep.code,
      alias: rep.name || 'Esfera anterior',
      alias_en: rep.name || 'Esfera anterior',
      bin_file_size: 0
    };
    startInstall(item);
  }

  // ------------------------------------------------------------------ transferencia
  function setTransferUI(opts) {
    const o = opts || {};
    const icon = $('transferIcon');
    if (o.mode === 'ok') {
      icon.className = 'transfer-icon ok'; icon.textContent = '✓';
    } else if (o.mode === 'err') {
      icon.className = 'transfer-icon err'; icon.textContent = '!';
    } else {
      icon.className = 'transfer-icon'; icon.innerHTML = '<span class="spinner big"></span>';
    }
    if (o.title != null) $('transferTitle').textContent = o.title;
    if (o.name != null) $('transferName').textContent = o.name;
    if (o.pct != null) {
      const pct = Math.max(0, Math.min(100, Math.round(o.pct)));
      $('transferBar').style.width = pct + '%';
      $('transferPct').textContent = pct + ' %';
    }
    if (o.phase != null) $('transferPhase').textContent = o.phase;
    if (o.detail != null) $('transferDetail').textContent = o.detail;
    $('transferActions').classList.toggle('hidden', !o.showClose);
    if (o.showClose) $('btnTransferClose').textContent = o.mode === 'ok' ? 'Listo' : 'Cerrar';
  }

  function closeTransfer() {
    if (state.transfer && state.transfer.active) return;
    $('transferOverlay').classList.add('hidden');
    state.transfer = null;
    state.store.installId = null;
    renderStore();
    renderWatch();
  }

  async function startInstall(item) {
    const name = item.alias_en || item.alias || 'Esfera';
    $('transferOverlay').classList.remove('hidden');
    state.transfer = { active: true };
    state.store.installId = item.id;
    renderStore();
    setTransferUI({ mode: 'busy', title: 'Preparando esfera', name: name, pct: 0, phase: 'Descargando esfera…', detail: 'Sesión anónima para esferas gratuitas', showClose: false });
    let fetched = null;
    try {
      fetched = await invoke('store_fetch', { id: item.id });
      if (!fetched || !fetched.dataB64 || !fetched.code) throw new Error('La tienda devolvió una esfera incompleta.');
      setTransferUI({ pct: 2, phase: 'Conectando con el reloj…', detail: 'Archivo ' + kb(fetched.size) + ' · ' + fetched.code });
      await invoke('ble_upload_face', { code: fetched.code, dataBase64: fetched.dataB64 });
      let finished = false;
      let lastProgress = -1;
      const startedAt = Date.now();
      while (!finished) {
        if (Date.now() - startedAt > 120000) throw new Error('La transferencia tardó demasiado.');
        await new Promise((r) => setTimeout(r, 350));
        let st;
        try { st = await invoke('ble_upload_status', {}); }
        catch (e) { throw new Error(errorText(e)); }
        if (!st) continue;
        if (st.error) throw new Error(String(st.error));
        const pct = Math.max(2, Math.min(99, Number(st.progress || 0)));
        if (pct !== lastProgress || st.phase) {
          lastProgress = pct;
          const phase = st.phase || 'Enviando esfera al reloj…';
          let detail = '';
          if (st.totalBytes) detail = 'Grupo ' + (st.groupsDone || 0) + ' de ' + (st.groupsTotal || 0) + ' · ' + kb(st.bytesSent || 0) + ' de ' + kb(st.totalBytes);
          setTransferUI({ pct: pct, phase: phase, detail: detail });
        }
        if (st.done) {
          if (!st.success) throw new Error(st.error || 'El reloj rechazó la esfera.');
          finished = true;
        }
      }
      const newCode = normCode(fetched.code);
      const prevActive = normCode(state.device && state.device.activeFace);
      if (prevActive && prevActive !== newCode) {
        const prevInfo = findStoreItemByCode(prevActive);
        setLastReplaced(prevInfo ? { id: prevInfo.id, name: prevInfo.name, code: prevActive, at: Date.now() } : null);
      }
      rememberInstalled({
        id: item.id,
        alias_en: item.alias_en || name,
        alias: item.alias || name,
        bin_file_size: item.bin_file_size || fetched.size
      }, newCode);
      if (state.device) state.device.activeFace = newCode;
      state.transfer = { active: false };
      setTransferUI({ mode: 'ok', title: 'Esfera instalada', name: name + ' · ' + fetched.code, pct: 100, phase: 'Activada en tu reloj', detail: 'La lista de esferas instaladas se actualizará sola.', showClose: true });
      toast('Esfera instalada y activada', 'ok');
      setTimeout(() => { refreshWatch(true); }, 1300);
    } catch (e) {
      state.transfer = { active: false };
      setTransferUI({ mode: 'err', title: 'No se pudo instalar', name: name, phase: errorText(e), detail: 'No se modificó la esfera activa del reloj.', showClose: true });
    }
  }

  async function refreshWatch(silent) {
    if (state.conn !== 'connected') return;
    try {
      const snap = await invoke('ble_refresh', {});
      applySnapshot(snap);
      if (!silent) toast('Reloj actualizado', 'ok');
    } catch (e) {
      if (!silent) toast(errorText(e), 'err');
    }
  }

  // ------------------------------------------------------------------ salud (vista)
  function byDateDesc(a, b) {
    return (String(b.date || '') + ' ' + String(b.time || '')).localeCompare(String(a.date || '') + ' ' + String(a.time || ''));
  }

  function setHealthRows(box, emptyText, rows, rowClass, build) {
    box.innerHTML = '';
    if (!rows.length) {
      const empty = document.createElement('div');
      empty.className = 'empty-readings';
      empty.textContent = emptyText;
      box.appendChild(empty);
      return;
    }
    rows.forEach((r) => {
      const row = document.createElement('div');
      row.className = rowClass;
      build(r, row);
      box.appendChild(row);
    });
  }

  function healthDates(d, today) {
    const set = new Set([today]);
    ['hourly', 'heart', 'bloodPressure', 'sleep'].forEach((key) => {
      d[key].forEach((x) => { if (x && x.date) set.add(String(x.date)); });
    });
    return Array.from(set).sort((a, b) => b.localeCompare(a));
  }

  function mergeHealthData(prevEntry, nextData) {
    const old = normalizeHealth(prevEntry ? prevEntry.data : null);
    const today = todayStr();
    const oldTodayDate = prevEntry ? (prevEntry.todayDate || dateStrOfMs(prevEntry.syncedAt)) : '';
    const sameDay = oldTodayDate === today;

    const hourly = new Map();
    old.hourly.forEach((h) => hourly.set(String(h.date) + '|' + String(h.hour), h));
    nextData.hourly.forEach((h) => hourly.set(String(h.date) + '|' + String(h.hour), h));

    const heart = new Map();
    old.heart.forEach((h) => heart.set([h.date, h.time, h.bpm].join('|'), h));
    nextData.heart.forEach((h) => heart.set([h.date, h.time, h.bpm].join('|'), h));

    const bp = new Map();
    old.bloodPressure.forEach((b) => bp.set([b.date, b.time, b.systolic, b.diastolic].join('|'), b));
    nextData.bloodPressure.forEach((b) => bp.set([b.date, b.time, b.systolic, b.diastolic].join('|'), b));

    const sleep = new Map();
    old.sleep.forEach((s) => sleep.set(String(s.date), s));
    nextData.sleep.forEach((s) => sleep.set(String(s.date), s));

    return normalizeHealth({
      today: nextData.today || (sameDay ? old.today : null),
      hourly: Array.from(hourly.values()),
      heart: Array.from(heart.values()),
      bloodPressure: Array.from(bp.values()),
      sleep: Array.from(sleep.values()),
      otherSubs: nextData.otherSubs,
      frames: nextData.frames,
      ended: nextData.ended,
      reason: nextData.reason
    });
  }

  function renderHealthHourly(hourly, date) {
    const box = $('healthHourly');
    $('hsHourlyDate').textContent = date ? (date === todayStr() ? 'Hoy · ' + dayLabel(date) : dayLabel(date)) : '--';
    box.innerHTML = '';
    const slots = [];
    for (let h = 0; h < 24; h++) slots.push({ hour: h, steps: 0, valid: false, hasData: false });
    (hourly || []).forEach((h) => {
      const i = Number(h.hour);
      if (i >= 0 && i < 24) slots[i] = { hour: i, steps: Number(h.steps || 0), valid: h.valid !== false, hasData: true };
    });
    const anyData = slots.some((s) => s.hasData);
    if (!anyData) {
      const empty = document.createElement('div');
      empty.className = 'empty-readings';
      empty.textContent = 'Sin datos de pasos por hora para este día.';
      box.appendChild(empty);
      return;
    }
    const max = Math.max(1, ...slots.map((s) => s.steps));
    slots.forEach((s) => {
      const col = document.createElement('div');
      col.className = 'bar-col';
      const bar = document.createElement('div');
      bar.className = 'bar' + (s.steps > 0 ? '' : ' empty');
      const pct = s.steps > 0 ? Math.max(5, Math.round((s.steps / max) * 80)) : 2;
      bar.style.height = pct + '%';
      bar.title = String(s.hour).padStart(2, '0') + ':00 · ' + fmtInt(s.steps) + ' pasos';
      col.appendChild(bar);
      const label = document.createElement('div');
      label.className = 'bar-label';
      label.textContent = (s.hour % 6 === 0) ? String(s.hour) : '';
      col.appendChild(label);
      box.appendChild(col);
    });
  }

  function renderHealth() {
    const connected = state.conn === 'connected';
    const entry = state.health;
    const d = normalizeHealth(entry ? entry.data : null);
    const today = todayStr();
    const dates = healthDates(d, today);
    if (!dates.includes(state.healthDay)) state.healthDay = today;
    const selDay = state.healthDay;
    const isToday = selDay === today;

    const sel = $('healthDaySelect');
    sel.innerHTML = '';
    dates.forEach((date) => {
      const opt = document.createElement('option');
      opt.value = date;
      opt.textContent = date === today ? ('Hoy · ' + dayLabel(date)) : dayLabel(date);
      sel.appendChild(opt);
    });
    sel.value = selDay;
    const dayIdx = dates.indexOf(selDay);
    $('btnDayPrev').disabled = dayIdx < 0 || dayIdx >= dates.length - 1;
    $('btnDayNext').disabled = dayIdx <= 0;
    $('btnHealthToday').disabled = isToday;

    $('healthNoConn').classList.toggle('hidden', connected);
    const btn = $('btnSyncHealth');
    btn.disabled = !connected || state.healthBusy;
    btn.textContent = state.healthBusy ? 'Leyendo…' : 'Sincronizar salud';

    const dayInfo = healthForDate(selDay);
    const selectedHourly = dayInfo.hourly;
    const hearts = dayInfo.hearts;
    const bps = dayInfo.bps;
    const sleeps = dayInfo.sleeps;

    const badge = $('healthBadge');
    const readings = hearts.length + bps.length + sleeps.length;
    if (state.healthBusy) {
      badge.textContent = 'Sincronizando';
      badge.className = 'badge badge-green';
    } else if (entry && d.frames > 0) {
      badge.textContent = readings ? readings + ' lecturas' : (isToday ? 'Hoy sin datos' : 'Sin datos');
      badge.className = readings ? 'badge badge-green' : 'badge';
    } else {
      badge.textContent = 'Sin datos';
      badge.className = 'badge';
    }

    const stateEl = $('healthSyncState');
    if (state.healthError) stateEl.textContent = state.healthError;
    else if (state.healthBusy) stateEl.textContent = 'Leyendo el historial del reloj. Mantén el reloj cerca…';
    else if (entry) {
      let text = 'Última sincronización: ' + fmtDateTime(entry.syncedAt) + ' · ' + d.frames + ' tramas';
      if (!d.ended) text += ' · el reloj no envió el fin de historial (datos parciales)';
      if (d.frames === 0) text += ' · el reloj no devolvió datos';
      stateEl.textContent = text;
    } else stateEl.textContent = 'Aún no has sincronizado datos de salud.';

    const steps = dayInfo.steps;
    const distance = dayInfo.distance;
    const calories = dayInfo.calories;
    $('hsStepsLabel').textContent = isToday ? 'Pasos de hoy' : 'Pasos del día';
    $('hsSteps').textContent = steps == null ? '--' : fmtInt(steps);
    $('hsStepsSub').textContent = !entry ? 'Sin sincronizar'
      : (isToday ? (steps == null ? 'Sin datos de hoy' : 'Total de hoy')
        : (selectedHourly.length ? 'Suma por horas' : 'Sin datos de este día'));
    $('hsDistance').textContent = distance == null ? '--' : fmtInt(distance);
    $('hsCalories').textContent = calories == null ? '--' : fmtInt(calories);

    if (sleeps.length) {
      const s = sleeps[0];
      $('hsSleep').textContent = fmtHM(Number(s.lightMin || 0) + Number(s.deepMin || 0));
      $('hsSleepSub').textContent = fmtMinutes(s.startMin) + '–' + fmtMinutes(s.endMin);
    } else {
      $('hsSleep').textContent = '--';
      $('hsSleepSub').textContent = '';
    }

    if (hearts.length) {
      $('hsHeart').textContent = hearts[0].bpm + ' lpm';
      $('hsHeartSub').textContent = hearts[0].time;
    } else {
      $('hsHeart').textContent = '--';
      $('hsHeartSub').textContent = '';
    }

    if (bps.length) {
      $('hsBp').textContent = bps[0].systolic + '/' + bps[0].diastolic;
      $('hsBpSub').textContent = 'mmHg · ' + bps[0].time;
    } else {
      $('hsBp').textContent = '--';
      $('hsBpSub').textContent = '';
    }

    renderHealthHourly(selectedHourly, selDay);

    $('hsHeartCount').textContent = String(hearts.length);
    setHealthRows($('healthHeart'), 'Sin lecturas de frecuencia cardiaca para este día.', hearts.slice(0, 24), 'reading-row', (h, row) => {
      const main = document.createElement('div'); main.className = 'reading-main'; main.textContent = h.bpm + ' lpm';
      const sub = document.createElement('div'); sub.className = 'reading-sub'; sub.textContent = h.time || '';
      row.appendChild(main); row.appendChild(sub);
    });

    $('hsBpCount').textContent = String(bps.length);
    setHealthRows($('healthBp'), 'Sin lecturas de presión arterial para este día.', bps.slice(0, 24), 'reading-row', (b, row) => {
      const main = document.createElement('div'); main.className = 'reading-main'; main.textContent = b.systolic + '/' + b.diastolic + ' mmHg';
      const sub = document.createElement('div'); sub.className = 'reading-sub'; sub.textContent = b.time || '';
      row.appendChild(main); row.appendChild(sub);
    });

    $('hsSleepCount').textContent = String(sleeps.length);
    setHealthRows($('healthSleep'), 'Sin resumen de sueño para este día.', sleeps, 'sleep-row', (s, row) => {
      const left = document.createElement('div');
      const main = document.createElement('div'); main.className = 'sleep-main';
      main.textContent = fmtHM(Number(s.lightMin || 0) + Number(s.deepMin || 0));
      const when = document.createElement('div'); when.className = 'sleep-sub'; when.style.textAlign = 'left';
      when.textContent = fmtMinutes(s.startMin) + '–' + fmtMinutes(s.endMin);
      left.appendChild(main); left.appendChild(when);
      const right = document.createElement('div'); right.className = 'sleep-sub';
      right.textContent = 'Ligero ' + fmtHM(s.lightMin) + ' · Profundo ' + fmtHM(s.deepMin) + ' · Despierto ' + Number(s.awakeMin || 0) + ' min';
      row.appendChild(left); row.appendChild(right);
    });
  }

  function moveHealthDay(delta) {
    const entry = state.health;
    const d = normalizeHealth(entry ? entry.data : null);
    const dates = healthDates(d, todayStr());
    const idx = dates.indexOf(state.healthDay);
    if (idx < 0) return;
    const next = idx + delta;
    if (next >= 0 && next < dates.length) {
      state.healthDay = dates[next];
      renderHealth();
    }
  }

  async function syncHealth() {
    if (state.conn !== 'connected') { toast('Conecta el reloj para sincronizar salud', 'err'); return; }
    if (state.healthBusy) return;
    state.healthBusy = true;
    state.healthError = '';
    renderAll();
    try {
      const res = await invoke('ble_sync_health', {});
      const data = normalizeHealth(res);
      const today = todayStr();
      const merged = mergeHealthData(state.health, data);
      const entry = {
        address: (state.device && state.device.address) || state.lastAddress || '',
        syncedAt: Date.now(),
        todayDate: today,
        data: merged
      };
      state.health = entry;
      state.healthDay = today;
      saveJson(LS_HEALTH, entry);
      if (data.frames === 0) toast('El reloj no devolvió datos de salud', 'err');
      else if (!data.ended) toast('Sincronización parcial: el reloj no envió el fin del historial', 'err');
      else toast('Datos de salud actualizados', 'ok');
    } catch (e) {
      state.healthError = errorText(e);
      toast(state.healthError, 'err');
    } finally {
      state.healthBusy = false;
      renderAll();
    }
  }

  // ------------------------------------------------------------------ ejercicio
  function activeElapsedMs() {
    const ex = state.exercise;
    return ex.elapsedMs + (ex.running ? Math.max(0, Date.now() - ex.startedAt) : 0);
  }

  function exerciseMetrics(sportKey, sec) {
    const sp = SPORTS[sportKey] || SPORTS.walk;
    const hours = sec / 3600;
    const steps = Math.round(sec * sp.cadence);
    const distanceM = sec * sp.speed;
    const calories = Math.round(sp.met * 70 * hours);
    return { steps, distanceM, calories };
  }

  function renderExercise() {
    const ex = state.exercise;
    const chips = $('sportChips');
    chips.innerHTML = '';
    Object.keys(SPORTS).forEach((key) => {
      const sp = SPORTS[key];
      const b = document.createElement('button');
      b.type = 'button';
      b.className = 'sport-chip' + (ex.sport === key ? ' active' : '');
      b.textContent = sp.ico + ' ' + sp.name;
      b.disabled = ex.running || ex.paused;
      b.addEventListener('click', () => {
        if (ex.running || ex.paused) return;
        ex.sport = key;
        renderExercise();
      });
      chips.appendChild(b);
    });
    const sec = Math.floor(activeElapsedMs() / 1000);
    const m = exerciseMetrics(ex.sport, sec);
    $('exTimer').textContent = fmtHMS(sec);
    $('exState').textContent = ex.running ? 'Entrenamiento en curso' : (ex.paused ? 'En pausa' : 'Listo para empezar');
    $('exSteps').textContent = fmtInt(m.steps);
    $('exDistance').textContent = fmtKm(m.distanceM);
    $('exCalories').textContent = fmtInt(m.calories);

    const startBtn = $('btnExStart');
    const pauseBtn = $('btnExPause');
    const stopBtn = $('btnExStop');
    startBtn.classList.toggle('hidden', ex.running);
    pauseBtn.classList.toggle('hidden', !ex.running);
    stopBtn.classList.toggle('hidden', !(ex.running || ex.paused));
    startBtn.textContent = ex.paused ? 'Reanudar' : 'Iniciar';
    startBtn.classList.toggle('btn-wide', !(ex.running || ex.paused));

    const history = state.workouts.slice().sort((a, b) => b.start - a.start);
    $('exCount').textContent = String(history.length);
    renderWorkoutList($('exHistory'), history, 'Sin entrenamientos guardados todavía.');
  }

  function ensureExerciseTicker() {
    const ex = state.exercise;
    if (ex.running && !ex.timerId) {
      ex.timerId = setInterval(() => {
        if (!state.exercise.running) return;
        if (state.view === 'exercise') renderExercise();
      }, 500);
    } else if (!ex.running && ex.timerId) {
      clearInterval(ex.timerId);
      ex.timerId = null;
    }
  }

  function startExercise() {
    const ex = state.exercise;
    if (ex.running) return;
    if (!ex.paused) {
      ex.elapsedMs = 0;
      ex.paused = false;
    } else {
      ex.paused = false;
    }
    ex.startedAt = Date.now();
    ex.running = true;
    ensureExerciseTicker();
    renderExercise();
  }

  function pauseExercise() {
    const ex = state.exercise;
    if (!ex.running) return;
    ex.elapsedMs += Math.max(0, Date.now() - ex.startedAt);
    ex.running = false;
    ex.paused = true;
    ensureExerciseTicker();
    renderExercise();
  }

  function stopExercise() {
    const ex = state.exercise;
    const totalMs = activeElapsedMs();
    if (ex.running) ex.elapsedMs += Math.max(0, Date.now() - ex.startedAt);
    ex.running = false;
    ex.paused = false;
    ensureExerciseTicker();
    const sec = Math.max(0, Math.round(totalMs / 1000));
    if (sec >= 1) {
      const m = exerciseMetrics(ex.sport, sec);
      const end = Date.now();
      const w = {
        id: 'w' + end,
        sport: ex.sport,
        start: end - totalMs,
        end: end,
        durationSec: sec,
        steps: m.steps,
        distanceM: m.distanceM,
        calories: m.calories
      };
      state.workouts.unshift(w);
      if (state.workouts.length > 200) state.workouts.length = 200;
      saveJson(LS_WORKOUTS, state.workouts);
      toast('Entrenamiento guardado: ' + SPORTS[ex.sport].name + ' · ' + fmtHMS(sec), 'ok');
    }
    ex.elapsedMs = 0;
    ex.startedAt = 0;
    renderAll();
  }

  function resetExerciseIfIdle() {
    const ex = state.exercise;
    if (!ex.running && !ex.paused) { ex.elapsedMs = 0; ex.startedAt = 0; }
  }

  // ------------------------------------------------------------------ estadísticas
  function startOfWeek(d) {
    const x = new Date(d.getFullYear(), d.getMonth(), d.getDate());
    const diff = (x.getDay() + 6) % 7; // lunes = 0
    x.setDate(x.getDate() - diff);
    return x;
  }

  function daysInMonth(year, month) {
    return new Date(year, month + 1, 0).getDate();
  }

  function monthShort(d) {
    try { return d.toLocaleDateString('es-CO', { month: 'short' }).replace(/\.$/, ''); } catch (_) { return String(d.getMonth() + 1); }
  }

  function monthLong(d) {
    try {
      const s = d.toLocaleDateString('es-CO', { month: 'long', year: 'numeric' });
      return s.charAt(0).toUpperCase() + s.slice(1);
    } catch (_) { return (d.getMonth() + 1) + '/' + d.getFullYear(); }
  }

  function buildBuckets() {
    const st = state.stats;
    const anchor = parseYmd(st.anchor);
    const buckets = [];
    if (st.mode === 'week') {
      const start = startOfWeek(anchor);
      for (let i = 0; i < 7; i++) {
        const d = new Date(start.getFullYear(), start.getMonth(), start.getDate() + i);
        buckets.push({ key: ymdOf(d), date: d, label: ['lun', 'mar', 'mié', 'jue', 'vie', 'sáb', 'dom'][i] });
      }
      const end = buckets[6].date;
      return {
        buckets,
        label: dayLabel(ymdOf(start)).replace(/^\w/, (c) => c.toUpperCase()) + ' – ' + dayLabel(ymdOf(end)).replace(/^\w/, (c) => c.toUpperCase()),
        sub: String(start.getFullYear()),
        startDate: start,
        endDate: end
      };
    }
    if (st.mode === 'month') {
      const y = anchor.getFullYear();
      const m = anchor.getMonth();
      const n = daysInMonth(y, m);
      for (let day = 1; day <= n; day++) {
        const d = new Date(y, m, day);
        buckets.push({ key: ymdOf(d), date: d, label: (day === 1 || day % 5 === 0) ? String(day) : '' });
      }
      return {
        buckets,
        label: monthLong(anchor),
        sub: 'Por día',
        startDate: new Date(y, m, 1),
        endDate: new Date(y, m, n)
      };
    }
    const y = anchor.getFullYear();
    for (let m = 0; m < 12; m++) {
      const d = new Date(y, m, 1);
      buckets.push({ key: String(y) + '-' + pad2(m + 1), date: d, label: monthShort(d).slice(0, 3), month: m, year: y });
    }
    return {
      buckets,
      label: 'Año ' + y,
      sub: 'Por mes',
      startDate: new Date(y, 0, 1),
      endDate: new Date(y, 11, 31)
    };
  }

  function workoutsInRange(startDate, endDate) {
    const a = new Date(startDate.getFullYear(), startDate.getMonth(), startDate.getDate()).getTime();
    const b = new Date(endDate.getFullYear(), endDate.getMonth(), endDate.getDate(), 23, 59, 59).getTime();
    return state.workouts.filter((w) => w.start >= a && w.start <= b);
  }

  function activityValueForBucket(mode, bucket, field) {
    if (mode === 'year') {
      const y = bucket.year, m = bucket.month;
      const n = daysInMonth(y, m);
      let total = 0;
      for (let day = 1; day <= n; day++) {
        const info = healthForDate(String(y) + '-' + pad2(m + 1) + '-' + pad2(day));
        total += Number(info[field] || 0);
      }
      return total;
    }
    const info = healthForDate(bucket.key);
    return Number(info[field] || 0);
  }

  function openStats(kind, mode) {
    state.stats.kind = kind || 'activity';
    if (mode) state.stats.mode = mode;
    state.stats.anchor = todayStr();
    switchView('stats');
  }

  function rangeContainsToday(startDate, endDate) {
    const t = parseYmd(todayStr());
    return t >= startDate && t <= endDate;
  }

  function shiftStatsAnchor(delta) {
    const st = state.stats;
    const d = parseYmd(st.anchor);
    if (st.mode === 'week') d.setDate(d.getDate() + delta * 7);
    else if (st.mode === 'month') d.setMonth(d.getMonth() + delta, 1);
    else d.setFullYear(d.getFullYear() + delta, 0, 1);
    st.anchor = ymdOf(d);
    renderStats();
  }

  function renderStats() {
    const st = state.stats;
    const range = buildBuckets();
    const today = todayStr();
    const isActivity = st.kind === 'activity';
    $('statsTitle').textContent = isActivity ? 'Estadísticas' : 'Estadísticas deportivas';
    $('statsSubtitle').textContent = isActivity ? 'Actividad y salud por semana, mes o año.' : 'Tus entrenamientos por semana, mes o año.';
    document.querySelectorAll('#statsKindTabs button').forEach((b) => b.classList.toggle('active', b.dataset.kind === st.kind));
    document.querySelectorAll('#statsPeriodTabs button').forEach((b) => b.classList.toggle('active', b.dataset.mode === st.mode));
    $('statsRangeLabel').textContent = range.label;
    $('statsRangeSub').textContent = range.sub;
    $('statsDatePick').value = st.anchor;
    $('statsToday').disabled = rangeContainsToday(range.startDate, range.endDate);
    const nextDisabled = range.endDate >= parseYmd(today);
    $('btnStatsNext').disabled = nextDisabled;

    const workouts = workoutsInRange(range.startDate, range.endDate);
    const chart = $('statsChart');
    chart.innerHTML = '';

    let values = [];
    if (isActivity) {
      values = range.buckets.map((b) => activityValueForBucket(st.mode, b, 'steps'));
    } else {
      values = range.buckets.map((b) => {
        const a = new Date(b.date.getFullYear(), b.date.getMonth(), b.date.getDate()).getTime();
        const endD = st.mode === 'year'
          ? new Date(b.year, b.month + 1, 0, 23, 59, 59)
          : (st.mode === 'month' ? new Date(b.date.getFullYear(), b.date.getMonth(), b.date.getDate(), 23, 59, 59) : new Date(b.date.getFullYear(), b.date.getMonth(), b.date.getDate(), 23, 59, 59));
        const end = st.mode === 'year' ? endD.getTime() : endD.getTime();
        return workouts.filter((w) => w.start >= a && w.start <= end).reduce((acc, w) => acc + w.durationSec / 60, 0);
      });
    }
    const maxVal = Math.max(1, ...values);
    const isYear = st.mode === 'year';
    range.buckets.forEach((b, i) => {
      const val = values[i];
      const col = document.createElement('div');
      col.className = 'stats-bar-col';
      const bar = document.createElement('div');
      bar.className = 'stats-bar' + (val > 0 ? '' : ' empty') + (isActivity ? '' : ' sport');
      const pct = val > 0 ? Math.max(6, Math.round((val / maxVal) * 84)) : 2;
      bar.style.height = pct + '%';
      const labelTxt = b.label || (b.key === today ? 'hoy' : '');
      const titleVal = isActivity ? fmtInt(val) + ' pasos' : (Math.round(val) + ' min');
      bar.title = (st.mode === 'year' ? b.label + ' ' + b.date.getFullYear() : dayLabel(b.key)) + ' · ' + titleVal;
      if (b.key === today || (isYear && b.year === parseYmd(today).getFullYear() && b.month === parseYmd(today).getMonth())) bar.classList.add('today');
      col.appendChild(bar);
      const lbl = document.createElement('div');
      lbl.className = 'stats-bar-label';
      if (st.mode === 'week' || isYear) lbl.textContent = labelTxt;
      else lbl.textContent = (b.date.getDate() === 1 || b.date.getDate() % 5 === 0) ? String(b.date.getDate()) : '';
      col.appendChild(lbl);
      chart.appendChild(col);
    });

    const summary = $('statsSummary');
    summary.innerHTML = '';
    const addStat = (label, value, sub) => {
      const div = document.createElement('div');
      div.className = 'mini-stat';
      const s = document.createElement('span'); s.textContent = label;
      const strong = document.createElement('strong'); strong.textContent = value;
      div.appendChild(s); div.appendChild(strong);
      if (sub) { const small = document.createElement('small'); small.textContent = sub; div.appendChild(small); }
      summary.appendChild(div);
    };

    const breakdown = $('statsBreakdown');
    breakdown.innerHTML = '';

    if (isActivity) {
      let totalSteps = 0, totalDist = 0, totalCal = 0, totalSleep = 0, activeDays = 0;
      if (isYear) {
        range.buckets.forEach((b, i) => { totalSteps += values[i]; });
        for (let ymd = ymdOf(range.startDate); ymd <= ymdOf(range.endDate); ymd = addDaysYmd(ymd, 1)) {
          const info = healthForDate(ymd);
          if (info.distance != null) totalDist += info.distance;
          if (info.calories != null) totalCal += info.calories;
          if (info.sleepMin != null) totalSleep += info.sleepMin;
          if (info.steps != null && info.steps > 0) activeDays++;
        }
      } else {
        range.buckets.forEach((b, i) => {
          const info = healthForDate(b.key);
          totalSteps += values[i];
          if (info.distance != null) totalDist += info.distance;
          if (info.calories != null) totalCal += info.calories;
          if (info.sleepMin != null) totalSleep += info.sleepMin;
          if (values[i] > 0) activeDays++;
        });
      }
      $('statsChartTitle').textContent = 'Pasos';
      $('statsChartTotal').textContent = fmtInt(totalSteps) + ' pasos';
      $('statsLegend').textContent = 'Máximo del periodo: ' + fmtInt(maxVal) + ' pasos · Desliza para cambiar de fecha.';
      $('statsBreakdownTitle').textContent = st.mode === 'year' ? 'Meses' : 'Días';
      addStat('Pasos', fmtInt(totalSteps), activeDays + ' días con actividad');
      addStat('Distancia', fmtInt(totalDist), 'unidades del reloj');
      addStat('Calorías', fmtInt(totalCal), 'kcal');
      addStat('Sueño', fmtHM(totalSleep), 'acumulado');
      addStat('Entrenamientos', String(workouts.length), 'registrados en HryFine Rust');
      addStat('Tiempo', fmtHM(workouts.reduce((a, w) => a + w.durationSec, 0) / 60), 'de ejercicio');

      if (isYear) {
        const rows = range.buckets.map((b, i) => ({ label: b.label + ' ' + b.year, steps: values[i] })).filter((r) => r.steps > 0);
        if (!rows.length) {
          const e = document.createElement('div'); e.className = 'empty-readings'; e.textContent = 'Sin pasos registrados en este año.'; breakdown.appendChild(e);
        } else {
          rows.forEach((r) => {
            const row = document.createElement('div'); row.className = 'reading-row';
            const main = document.createElement('div'); main.className = 'reading-main'; main.textContent = r.label;
            const sub = document.createElement('div'); sub.className = 'reading-sub'; sub.textContent = fmtInt(r.steps) + ' pasos';
            row.appendChild(main); row.appendChild(sub); breakdown.appendChild(row);
          });
        }
      } else {
        const rows = range.buckets.map((b, i) => ({ key: b.key, steps: values[i], date: b.date })).slice().reverse();
        rows.forEach((r) => {
          const row = document.createElement('div'); row.className = 'reading-row';
          const main = document.createElement('div'); main.className = 'reading-main'; main.textContent = dayLabel(r.key);
          const sub = document.createElement('div'); sub.className = 'reading-sub'; sub.textContent = r.steps > 0 ? fmtInt(r.steps) + ' pasos' : 'Sin datos';
          row.appendChild(main); row.appendChild(sub); breakdown.appendChild(row);
        });
      }
    } else {
      $('statsChartTitle').textContent = 'Minutos entrenados';
      const totalMin = values.reduce((a, v) => a + v, 0);
      $('statsChartTotal').textContent = Math.round(totalMin) + ' min';
      $('statsLegend').textContent = 'Máximo del periodo: ' + Math.round(maxVal) + ' min · Desliza para cambiar de fecha.';
      $('statsBreakdownTitle').textContent = 'Por deporte y sesiones';
      const totalSec = workouts.reduce((a, w) => a + w.durationSec, 0);
      const totalDist = workouts.reduce((a, w) => a + w.distanceM, 0);
      const totalCal = workouts.reduce((a, w) => a + w.calories, 0);
      addStat('Entrenamientos', String(workouts.length), 'en el periodo');
      addStat('Tiempo', fmtHMS(totalSec), 'total');
      addStat('Distancia', fmtKm(totalDist), 'estimada');
      addStat('Calorías', fmtInt(totalCal), 'estimadas');
      addStat('Pasos', fmtInt(workouts.reduce((a, w) => a + w.steps, 0)), 'estimados');
      addStat('Promedio', workouts.length ? fmtHMS(totalSec / workouts.length) : '00:00:00', 'por sesión');

      const bySport = {};
      workouts.forEach((w) => {
        if (!bySport[w.sport]) bySport[w.sport] = { count: 0, sec: 0, dist: 0, cal: 0 };
        bySport[w.sport].count++;
        bySport[w.sport].sec += w.durationSec;
        bySport[w.sport].dist += w.distanceM;
        bySport[w.sport].cal += w.calories;
      });
      const keys = Object.keys(bySport);
      if (!keys.length) {
        const e = document.createElement('div'); e.className = 'empty-readings'; e.textContent = 'Sin entrenamientos en este periodo. Ve a Ejercicio y registra uno.'; breakdown.appendChild(e);
      } else {
        keys.sort((a, b) => bySport[b].sec - bySport[a].sec).forEach((k) => {
          const sp = SPORTS[k], v = bySport[k];
          const row = document.createElement('div'); row.className = 'workout-row';
          const ico = document.createElement('span'); ico.className = 'workout-ico'; ico.textContent = sp.ico;
          const main = document.createElement('div'); main.className = 'workout-main';
          const t = document.createElement('strong'); t.textContent = sp.name + ' · ' + v.count + (v.count === 1 ? ' sesión' : ' sesiones');
          const sub = document.createElement('small'); sub.textContent = fmtHMS(v.sec) + ' · ' + fmtKm(v.dist);
          main.appendChild(t); main.appendChild(sub);
          const val = document.createElement('div'); val.className = 'workout-val'; val.textContent = fmtInt(v.cal) + ' kcal';
          row.appendChild(ico); row.appendChild(main); row.appendChild(val);
          breakdown.appendChild(row);
        });
        const recent = workouts.slice().sort((a, b) => b.start - a.start).slice(0, 12);
        recent.forEach((w) => {
          const s = workoutSummary(w);
          const row = document.createElement('div'); row.className = 'workout-row';
          const ico = document.createElement('span'); ico.className = 'workout-ico'; ico.textContent = s.icon;
          const main = document.createElement('div'); main.className = 'workout-main';
          const t = document.createElement('strong'); t.textContent = s.title;
          const sub = document.createElement('small'); sub.textContent = s.sub;
          main.appendChild(t); main.appendChild(sub);
          const val = document.createElement('div'); val.className = 'workout-val'; val.textContent = s.val;
          row.appendChild(ico); row.appendChild(main); row.appendChild(val);
          breakdown.appendChild(row);
        });
      }
    }
  }

  // ------------------------------------------------------------------ ajustes generales
  function renderSettings() {
    const box = $('savedProfile');
    box.innerHTML = '';
    const p = state.profile;
    const rows = p ? [
      ['Perfil de tienda', 'rid ' + p.rid + ' · forma ' + p.shape + ' · formato ' + p.formatId],
      ['Tamaño máximo de esfera', Math.round((p.maxDialBytes || 73728) / 1024) + ' KB'],
      ['Último reloj', (p.deviceName || 'Smartwatch') + (p.address ? ' · ' + p.address : '')]
    ] : [['Perfil guardado', 'Ninguno. Conecta tu reloj una vez.']];
    rows.forEach((r) => {
      const div = document.createElement('div');
      const span = document.createElement('span'); span.textContent = r[0];
      const strong = document.createElement('strong'); strong.textContent = r[1];
      div.appendChild(span); div.appendChild(strong); box.appendChild(div);
    });

    const connected = state.conn === 'connected';
    const connBadge = $('settingsConn');
    if (connBadge) {
      connBadge.textContent = connected ? 'Conectado' : 'Sin reloj';
      connBadge.className = 'badge' + (connected ? ' badge-green' : '');
    }
    const summary = $('deviceSettingsSummary');
    if (summary) {
      summary.textContent = connected
        ? 'Conectado · idioma, pantalla, salud, recordatorios y más'
        : 'Conecta el reloj para aplicar cambios';
    }
  }

  // ------------------------------------------------------------------ ajustes del dispositivo
  function fillHourSelect(sel, value) {
    if (!sel) return;
    if (!sel.options.length) {
      for (let h = 0; h < 24; h++) {
        const o = document.createElement('option');
        o.value = String(h);
        o.textContent = pad2(h) + ':00';
        sel.appendChild(o);
      }
    }
    sel.value = String(value);
  }

  function fillIntervalSelect(sel, values, value) {
    if (!sel) return;
    if (!sel.options.length) {
      values.forEach((v) => {
        const o = document.createElement('option');
        o.value = String(v);
        o.textContent = v + ' min';
        sel.appendChild(o);
      });
    }
    sel.value = String(value);
  }

  function initDeviceSelects() {
    const s = state.settings;
    fillHourSelect($('dsDrinkStart'), s.drink.startHour);
    fillHourSelect($('dsDrinkEnd'), s.drink.endHour);
    fillIntervalSelect($('dsDrinkInterval'), [15, 20, 30, 45, 60, 90, 120], s.drink.intervalMin);
    fillHourSelect($('dsSedStart'), s.sedentary.startHour);
    fillHourSelect($('dsSedEnd'), s.sedentary.endHour);
    fillIntervalSelect($('dsSedInterval'), [30, 45, 60, 75, 90, 105, 120], s.sedentary.intervalMin);
  }

  function alarmDaysText(days) {
    if (days.every(Boolean)) return 'Todos los días';
    if (days[0] && days[1] && days[2] && days[3] && days[4] && !days[5] && !days[6]) return 'Entre semana';
    return DAY_LETTERS.map((l, i) => days[i] ? l : '·').join(' ');
  }

  function alarmReport(days) {
    let mask = 0;
    days.forEach((on, i) => { if (on) mask |= (1 << i); });
    return mask || 0x7F;
  }

  function renderAlarms() {
    const box = $('alarmList');
    if (!box) return;
    box.innerHTML = '';
    $('alarmCount').textContent = String(state.alarms.length);
    if (!state.alarms.length) {
      const e = document.createElement('div');
      e.className = 'alarm-empty';
      e.textContent = 'Sin alarmas configuradas.';
      box.appendChild(e);
    }
    state.alarms.forEach((a, idx) => {
      const row = document.createElement('div');
      row.className = 'alarm-row' + (a.enabled ? '' : ' off');
      const time = document.createElement('div');
      time.className = 'alarm-time';
      time.textContent = pad2(a.hour) + ':' + pad2(a.minute);
      const days = document.createElement('div');
      days.className = 'alarm-days';
      days.textContent = alarmDaysText(a.days);
      const sw = document.createElement('input');
      sw.type = 'checkbox'; sw.className = 'switch'; sw.checked = !!a.enabled;
      sw.setAttribute('aria-label', 'Activar alarma ' + time.textContent);
      sw.disabled = state.conn !== 'connected';
      sw.addEventListener('change', () => {
        a.enabled = !!sw.checked;
        saveAlarmsAndSend(false);
      });
      const del = document.createElement('button');
      del.type = 'button'; del.className = 'alarm-del'; del.textContent = '✕'; del.setAttribute('aria-label', 'Eliminar alarma');
      del.disabled = state.conn !== 'connected';
      del.addEventListener('click', () => {
        state.alarms.splice(idx, 1);
        saveAlarmsAndSend(false);
      });
      row.appendChild(time); row.appendChild(days); row.appendChild(sw); row.appendChild(del);
      box.appendChild(row);
    });
  }

  function saveAlarmsAndSend(showToast) {
    saveJson(LS_ALARMS, state.alarms);
    renderAlarms();
    if (state.conn !== 'connected') {
      if (showToast) toast('Alarmas guardadas en el teléfono. Conecta el reloj para enviarlas.', 'err');
      return;
    }
    const payload = state.alarms.filter((a) => a.enabled).map((a) => ({
      hour: a.hour, minute: a.minute, report: alarmReport(a.days)
    }));
    invoke('ble_set_alarms', { alarmsJson: JSON.stringify(payload) }).then(() => {
      if (showToast) toast(payload.length ? ('Alarmas enviadas al reloj (' + payload.length + ')') : 'Alarmas borradas del reloj', 'ok');
    }).catch((e) => toast(errorText(e), 'err'));
  }

  function renderDeviceSettings() {
    const connected = state.conn === 'connected';
    const s = state.settings;
    $('deviceSettingsSub').textContent = connected
      ? 'Conectado · los cambios se envían al reloj al instante.'
      : 'Sin reloj · conecta el reloj para aplicar cambios.';
    $('dsLanguage').value = String(s.language);
    $('dsLanguage').disabled = !connected;
    $('btnLangApply').disabled = !connected;
    document.querySelectorAll('input[data-dtoggle]').forEach((input) => {
      const key = input.dataset.dtoggle;
      input.checked = !!s[key];
      input.disabled = !connected;
    });
    // Pantalla / horarios
    $('dsWristEnabled').checked = !!s.wrist.enabled;
    $('dsWristEnabled').disabled = !connected;
    $('dsWristStart').value = s.wrist.start || '07:00';
    $('dsWristEnd').value = s.wrist.end || '22:00';
    $('dsWristStart').disabled = !connected || !s.wrist.enabled;
    $('dsWristEnd').disabled = !connected || !s.wrist.enabled;
    $('btnWristSave').disabled = !connected;

    $('dsSleepEnabled').checked = !!s.sleep.enabled;
    $('dsSleepEnabled').disabled = !connected;
    $('dsSleepStart').value = s.sleep.start || '22:00';
    $('dsSleepEnd').value = s.sleep.end || '07:00';
    $('dsSleepStart').disabled = !connected || !s.sleep.enabled;
    $('dsSleepEnd').disabled = !connected || !s.sleep.enabled;
    $('btnSleepSave').disabled = !connected;

    $('dsDndEnabled').checked = !!s.dnd.enabled;
    $('dsDndEnabled').disabled = !connected;
    $('dsDndStart').value = s.dnd.start || '22:00';
    $('dsDndEnd').value = s.dnd.end || '07:00';
    $('dsDndStart').disabled = !connected || !s.dnd.enabled;
    $('dsDndEnd').disabled = !connected || !s.dnd.enabled;
    $('btnDndSave').disabled = !connected;

    initDeviceSelects();
    $('dsDrinkEnabled').checked = !!s.drink.enabled;
    $('dsDrinkEnabled').disabled = !connected;
    $('dsDrinkStart').value = String(s.drink.startHour);
    $('dsDrinkEnd').value = String(s.drink.endHour);
    $('dsDrinkInterval').value = String(s.drink.intervalMin);
    $('dsDrinkLunch').checked = !!s.drink.lunchBreak;
    ['dsDrinkStart', 'dsDrinkEnd', 'dsDrinkInterval', 'dsDrinkLunch'].forEach((id) => { $(id).disabled = !connected; });
    $('btnDrinkSave').disabled = !connected;

    $('dsSedEnabled').checked = !!s.sedentary.enabled;
    $('dsSedEnabled').disabled = !connected;
    $('dsSedStart').value = String(s.sedentary.startHour);
    $('dsSedEnd').value = String(s.sedentary.endHour);
    $('dsSedInterval').value = String(s.sedentary.intervalMin);
    $('dsSedLunch').checked = !!s.sedentary.lunchBreak;
    ['dsSedStart', 'dsSedEnd', 'dsSedInterval', 'dsSedLunch'].forEach((id) => { $(id).disabled = !connected; });
    $('btnSedSave').disabled = !connected;

    $('dsPowerSave').checked = !!s.powerSave;
    $('dsPowerSave').disabled = !connected;
    document.querySelectorAll('#dsWearing button').forEach((b) => {
      const isLeft = b.dataset.left === '1';
      b.classList.toggle('active', !!s.wearingLeft === isLeft);
      b.disabled = !connected;
    });
    renderAlarms();
    const alarmAdd = $('btnAlarmAdd');
    if (alarmAdd) alarmAdd.disabled = !connected || state.alarms.length >= 7;
    const alarmTime = $('alarmTime');
    if (alarmTime) alarmTime.disabled = !connected;
    document.querySelectorAll('#alarmDays .day-chip').forEach((b) => { b.disabled = !connected; });
  }

  function deviceSaveSettings() {
    saveJson(LS_SETTINGS, state.settings);
    renderSettings();
  }

  async function setDeviceToggle(key, value) {
    if (state.conn !== 'connected') { renderDeviceSettings(); return; }
    const prev = !!state.settings[key];
    state.settings[key] = value;
    deviceSaveSettings();
    try {
      if (key === 'powerSave') await invoke('ble_set_power_save', { enabled: value ? 1 : 0 });
      else await invoke('ble_set_toggle', { kind: key, value: value ? 1 : 0 });
      toast('Ajuste enviado al reloj', 'ok');
    } catch (e) {
      state.settings[key] = prev;
      deviceSaveSettings();
      toast(errorText(e), 'err');
      renderDeviceSettings();
    }
  }

  async function sendRange(kind) {
    if (state.conn !== 'connected') { toast('Conecta el reloj para cambiar el horario', 'err'); return; }
    const nested = state.settings[kind];
    const startMin = parseTimeToMin(nested.start, 22 * 60);
    const endMin = parseTimeToMin(nested.end, 7 * 60);
    try {
      await invoke('ble_set_range', {
        kind: kind,
        enabled: nested.enabled ? 1 : 0,
        startMin: startMin,
        endMin: endMin
      });
      toast('Horario enviado al reloj', 'ok');
    } catch (e) {
      toast(errorText(e), 'err');
    }
  }

  async function sendDrink() {
    if (state.conn !== 'connected') { toast('Conecta el reloj para cambiar el recordatorio', 'err'); return; }
    const d = state.settings.drink;
    try {
      await invoke('ble_set_drink', {
        enabled: d.enabled ? 1 : 0,
        startHour: d.startHour,
        endHour: d.endHour,
        intervalMin: d.intervalMin,
        lunchBreak: d.lunchBreak ? 1 : 0,
        repeat: 0x7F
      });
      toast('Recordatorio de agua enviado al reloj', 'ok');
    } catch (e) { toast(errorText(e), 'err'); }
  }

  async function sendSedentary() {
    if (state.conn !== 'connected') { toast('Conecta el reloj para cambiar el recordatorio', 'err'); return; }
    const s = state.settings.sedentary;
    try {
      await invoke('ble_set_sedentary', {
        enabled: s.enabled ? 1 : 0,
        startHour: s.startHour,
        endHour: s.endHour,
        intervalMin: s.intervalMin,
        lunchBreak: s.lunchBreak ? 1 : 0,
        repeat: 0x7F
      });
      toast('Recordatorio de sedentarismo enviado al reloj', 'ok');
    } catch (e) { toast(errorText(e), 'err'); }
  }

  async function sendLanguage(code) {
    state.settings.language = Number(code);
    deviceSaveSettings();
    if (state.conn !== 'connected') { renderDeviceSettings(); return; }
    try {
      await invoke('ble_set_language', { language: Number(code) });
      const opt = Array.from($('dsLanguage').options).find((o) => o.value === String(code));
      toast('Idioma enviado al reloj: ' + (opt ? opt.textContent : code), 'ok');
    } catch (e) { toast(errorText(e), 'err'); }
  }

  async function sendWearing(left) {
    state.settings.wearingLeft = !!left;
    deviceSaveSettings();
    renderDeviceSettings();
    if (state.conn !== 'connected') return;
    try {
      await invoke('ble_set_wearing', { left: !!left });
      toast('Método de uso enviado al reloj', 'ok');
    } catch (e) { toast(errorText(e), 'err'); }
  }

  // ------------------------------------------------------------------ render global
  function renderAll() {
    renderHeader();
    renderHome();
    renderWatch();
    renderProfileBar();
    renderHealth();
    renderSettings();
    renderDeviceSettings();
    renderExercise();
    renderStats();
    if (state.view === 'store') renderStore();
  }

  // ------------------------------------------------------------------ eventos
  function bind() {
    document.addEventListener('contextmenu', (ev) => ev.preventDefault());
    document.addEventListener('selectstart', (ev) => {
      const t = ev.target;
      if (t && (t.tagName === 'INPUT' || t.tagName === 'TEXTAREA')) return;
      ev.preventDefault();
    });

    document.querySelectorAll('.tab').forEach((btn) => {
      btn.addEventListener('click', () => switchView(btn.dataset.view));
    });
    document.querySelectorAll('.back-btn[data-back]').forEach((btn) => {
      btn.addEventListener('click', () => switchView(btn.dataset.back));
    });
    $('connPill').addEventListener('click', () => switchView('watch'));

    // Inicio
    $('btnOpenExercise').addEventListener('click', () => {
      resetExerciseIfIdle();
      switchView('exercise');
    });
    $('btnOpenStats').addEventListener('click', () => openStats('activity', 'week'));
    $('btnHomeAllWorkouts').addEventListener('click', () => openStats('sport', 'week'));
    $('btnHomeSync').addEventListener('click', syncHealth);

    // Reloj
    $('btnScan').addEventListener('click', openScan);
    $('btnReconnect').addEventListener('click', async () => {
      if (!state.lastAddress) return;
      state.conn = 'connecting'; renderHeader();
      try { await connectTo(state.lastAddress); toast('Reloj reconectado', 'ok'); }
      catch (e) { toast(errorText(e), 'err'); state.conn = 'disconnected'; renderHeader(); }
    });
    $('btnScanClose').addEventListener('click', () => { if (!state.scanBusy) closeScan(); });
    $('scanOverlay').addEventListener('click', (ev) => { if (ev.target === $('scanOverlay') && !state.scanBusy) closeScan(); });
    $('btnScanReconnect').addEventListener('click', async () => {
      if (!state.lastAddress || state.connectBusy) return;
      const btn = $('btnScanReconnect');
      btn.disabled = true;
      btn.textContent = 'Conectando con ' + state.lastAddress + '…';
      $('scanError').classList.add('hidden');
      try {
        await connectTo(state.lastAddress);
        toast('Reloj reconectado', 'ok');
        closeScan();
      } catch (e) {
        showScanError(errorText(e));
        renderScanReconnect();
        renderHeader();
      }
    });
    $('btnRefresh').addEventListener('click', () => refreshWatch(false));
    $('btnDisconnect').addEventListener('click', async () => {
      try { await invoke('ble_disconnect', {}); } catch (_) {}
      state.conn = 'disconnected';
      state.device = null;
      renderAll();
      toast('Reloj desconectado');
    });
    $('btnSetTime').addEventListener('click', async () => {
      try { await invoke('ble_set_time', {}); toast('Hora enviada al reloj', 'ok'); }
      catch (e) { toast(errorText(e), 'err'); }
    });
    $('btnFindWatch').addEventListener('click', async () => {
      try { await invoke('ble_find_watch', {}); toast('El reloj debería estar vibrando', 'ok'); }
      catch (e) { toast(errorText(e), 'err'); }
    });
    $('btnWatchSettings').addEventListener('click', () => switchView('device-settings'));
    $('btnOpenDeviceSettings').addEventListener('click', () => switchView('device-settings'));

    // Salud
    $('btnGoWatch').addEventListener('click', () => switchView('watch'));
    $('btnHealthGoWatch').addEventListener('click', () => switchView('watch'));
    $('btnSyncHealth').addEventListener('click', syncHealth);
    $('btnHealthStats').addEventListener('click', () => openStats('activity', 'week'));
    $('btnHealthToday').addEventListener('click', () => { state.healthDay = todayStr(); renderHealth(); });
    $('btnDayPrev').addEventListener('click', () => moveHealthDay(1));
    $('btnDayNext').addEventListener('click', () => moveHealthDay(-1));
    $('healthDaySelect').addEventListener('change', (ev) => {
      const v = ev.target.value;
      if (v) { state.healthDay = v; renderHealth(); }
    });

    // Tienda
    $('btnStoreRefresh').addEventListener('click', () => loadStore(true, true));
    $('btnStoreRetry').addEventListener('click', () => loadStore(true, true));
    $('btnLoadMore').addEventListener('click', () => loadStore(false));
    $('btnReinstallReplaced').addEventListener('click', reinstallReplaced);
    let searchTimer = null;
    $('storeSearch').addEventListener('input', (ev) => {
      state.store.query = ev.target.value || '';
      clearTimeout(searchTimer);
      searchTimer = setTimeout(renderStore, 120);
    });
    $('btnConfirmCancel').addEventListener('click', closeConfirm);
    $('btnConfirmOk').addEventListener('click', () => {
      const item = state.pendingItem;
      closeConfirm();
      if (item) startInstall(item);
    });
    $('confirmOverlay').addEventListener('click', (ev) => { if (ev.target === $('confirmOverlay')) closeConfirm(); });
    $('btnTransferClose').addEventListener('click', closeTransfer);
    $('btnExitCancel').addEventListener('click', closeExitConfirm);
    $('btnExitConfirm').addEventListener('click', exitApp);
    $('exitOverlay').addEventListener('click', (ev) => { if (ev.target === $('exitOverlay')) closeExitConfirm(); });

    // Ejercicio
    $('btnExStart').addEventListener('click', startExercise);
    $('btnExPause').addEventListener('click', pauseExercise);
    $('btnExStop').addEventListener('click', stopExercise);

    // Estadísticas
    document.querySelectorAll('#statsKindTabs button').forEach((b) => {
      b.addEventListener('click', () => { state.stats.kind = b.dataset.kind; renderStats(); });
    });
    document.querySelectorAll('#statsPeriodTabs button').forEach((b) => {
      b.addEventListener('click', () => { state.stats.mode = b.dataset.mode; renderStats(); });
    });
    $('btnStatsPrev').addEventListener('click', () => shiftStatsAnchor(-1));
    $('btnStatsNext').addEventListener('click', () => shiftStatsAnchor(1));
    $('statsToday').addEventListener('click', () => { state.stats.anchor = todayStr(); renderStats(); });
    $('statsDatePick').addEventListener('change', (ev) => {
      if (ev.target.value) { state.stats.anchor = ev.target.value; renderStats(); }
    });
    let swipeX = 0, swipeY = 0;
    const chartWrap = $('statsChartWrap');
    chartWrap.addEventListener('touchstart', (ev) => {
      const t = ev.changedTouches && ev.changedTouches[0];
      if (!t) return;
      swipeX = t.clientX; swipeY = t.clientY;
    }, { passive: true });
    chartWrap.addEventListener('touchend', (ev) => {
      const t = ev.changedTouches && ev.changedTouches[0];
      if (!t) return;
      const dx = t.clientX - swipeX;
      const dy = t.clientY - swipeY;
      if (Math.abs(dx) > 42 && Math.abs(dx) > Math.abs(dy) * 1.4) {
        if (dx < 0) { if (!$('btnStatsNext').disabled) shiftStatsAnchor(1); }
        else shiftStatsAnchor(-1);
      }
    }, { passive: true });

    // Ajustes generales
    $('btnForgetSession').addEventListener('click', async () => {
      try { await invoke('store_forget_session', {}); toast('Sesión anónima olvidada', 'ok'); }
      catch (e) { toast(errorText(e), 'err'); }
    });
    $('btnForgetProfile').addEventListener('click', () => {
      try {
        localStorage.removeItem(LS_PROFILE);
        localStorage.removeItem(LS_ADDRESS);
        localStorage.removeItem(LS_HEALTH);
        localStorage.removeItem(LS_REPLACED);
        localStorage.removeItem(LS_INSTALLED);
        localStorage.removeItem(LS_SETTINGS);
        localStorage.removeItem(LS_ALARMS);
        localStorage.removeItem(LS_WORKOUTS);
      } catch (_) {}
      state.profile = null;
      state.lastAddress = '';
      state.health = null;
      state.healthError = '';
      state.healthDay = todayStr();
      state.settings = deepMerge(SETTING_DEFAULTS, {});
      state.alarms = [];
      state.lastReplaced = null;
      state.workouts = [];
      state.workouts = [];
      state.store = { items: [], page: 0, lastPage: 1, total: 0, loading: false, loaded: false, error: '', query: '', installId: null };
      if (state.exercise.timerId) { clearInterval(state.exercise.timerId); }
      state.exercise = { sport: 'walk', running: false, paused: false, startedAt: 0, elapsedMs: 0, timerId: null };
      ensureExerciseTicker();
      if (state.conn !== 'connected') { state.device = null; }
      renderAll();
      toast('Perfil, ajustes y datos guardados borrados');
    });

    // Ajustes del dispositivo
    $('dsLanguage').addEventListener('change', (ev) => sendLanguage(ev.target.value));
    $('btnLangApply').addEventListener('click', () => sendLanguage($('dsLanguage').value));
    document.querySelectorAll('input[data-dtoggle]').forEach((input) => {
      input.addEventListener('change', () => setDeviceToggle(input.dataset.dtoggle, !!input.checked));
    });
    $('dsPowerSave').addEventListener('change', () => setDeviceToggle('powerSave', !!$('dsPowerSave').checked));
    document.querySelectorAll('#dsWearing button').forEach((b) => {
      b.addEventListener('click', () => sendWearing(b.dataset.left === '1'));
    });

    // Horarios plegables (levantar muñeca, sueño, no molestar)
    const rangeBind = (kind, switchId, startId, endId, saveId) => {
      $(switchId).addEventListener('change', () => {
        const nested = state.settings[kind];
        nested.enabled = !!$(switchId).checked;
        deviceSaveSettings();
        renderDeviceSettings();
        if (state.conn === 'connected') sendRange(kind);
        else toast('Horario guardado en el teléfono. Conecta el reloj para enviarlo.', 'err');
      });
      $(startId).addEventListener('change', () => {
        state.settings[kind].start = $(startId).value || '07:00';
        deviceSaveSettings();
      });
      $(endId).addEventListener('change', () => {
        state.settings[kind].end = $(endId).value || '22:00';
        deviceSaveSettings();
      });
      $(saveId).addEventListener('click', () => {
        state.settings[kind].start = $(startId).value || '07:00';
        state.settings[kind].end = $(endId).value || '22:00';
        deviceSaveSettings();
        sendRange(kind);
      });
    };
    rangeBind('wrist', 'dsWristEnabled', 'dsWristStart', 'dsWristEnd', 'btnWristSave');
    rangeBind('sleep', 'dsSleepEnabled', 'dsSleepStart', 'dsSleepEnd', 'btnSleepSave');
    rangeBind('dnd', 'dsDndEnabled', 'dsDndStart', 'dsDndEnd', 'btnDndSave');

    // Beber agua
    $('dsDrinkEnabled').addEventListener('change', () => {
      state.settings.drink.enabled = !!$('dsDrinkEnabled').checked;
      deviceSaveSettings();
      renderDeviceSettings();
      sendDrink();
    });
    $('btnDrinkSave').addEventListener('click', () => {
      const d = state.settings.drink;
      d.startHour = Number($('dsDrinkStart').value);
      d.endHour = Number($('dsDrinkEnd').value);
      d.intervalMin = Number($('dsDrinkInterval').value);
      d.lunchBreak = !!$('dsDrinkLunch').checked;
      deviceSaveSettings();
      sendDrink();
    });

    // Sedentarismo
    $('dsSedEnabled').addEventListener('change', () => {
      state.settings.sedentary.enabled = !!$('dsSedEnabled').checked;
      deviceSaveSettings();
      renderDeviceSettings();
      sendSedentary();
    });
    $('btnSedSave').addEventListener('click', () => {
      const s = state.settings.sedentary;
      s.startHour = Number($('dsSedStart').value);
      s.endHour = Number($('dsSedEnd').value);
      s.intervalMin = Number($('dsSedInterval').value);
      s.lunchBreak = !!$('dsSedLunch').checked;
      deviceSaveSettings();
      sendSedentary();
    });

    // Alarmas
    document.querySelectorAll('#alarmDays .day-chip').forEach((btn) => {
      btn.addEventListener('click', () => btn.classList.toggle('active'));
    });
    $('btnAlarmAdd').addEventListener('click', () => {
      if (state.conn !== 'connected') { toast('Conecta el reloj para configurar alarmas', 'err'); return; }
      if (state.alarms.length >= 7) { toast('Máximo 7 alarmas', 'err'); return; }
      const days = Array.from(document.querySelectorAll('#alarmDays .day-chip')).map((b) => b.classList.contains('active'));
      if (!days.some(Boolean)) { toast('Elige al menos un día para la alarma', 'err'); return; }
      const tm = /^(\d{1,2}):(\d{2})$/.exec($('alarmTime').value || '');
      const hour = tm ? Math.min(23, Number(tm[1])) : 7;
      const minute = tm ? Math.min(59, Number(tm[2])) : 0;
      state.alarms.push({ id: 'a' + Date.now(), hour, minute, enabled: true, days });
      state.alarms.sort((a, b) => (a.hour * 60 + a.minute) - (b.hour * 60 + b.minute));
      saveAlarmsAndSend(true);
    });
  }

  initDeviceSelects();
  bind();
  renderAll();
})();
