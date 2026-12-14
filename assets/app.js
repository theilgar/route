(function () {
  'use strict';

  const C = window.BakCodec;
  const hasBridge = typeof window.AndroidBridge !== 'undefined';

  // --- Minimalist SVG Icons (zero emojis) ---
  const SVG = {
    car: '<svg class="ico ico-sm" viewBox="0 0 24 24"><path d="M5 17h14v-5l-2-5H7L5 12v5z"/><circle cx="7.5" cy="17.5" r="1.5"/><circle cx="16.5" cy="17.5" r="1.5"/></svg>',
    foot: '<svg class="ico ico-sm" viewBox="0 0 24 24"><circle cx="12" cy="4" r="2"/><path d="M12 8v5l3 3v5"/><path d="M12 13l-3 3v5"/><path d="M9 10l3-2 3 2"/></svg>',
    bike: '<svg class="ico ico-sm" viewBox="0 0 24 24"><circle cx="5.5" cy="17.5" r="3.5"/><circle cx="18.5" cy="17.5" r="3.5"/><path d="M15 6a1 1 0 1 0 0-2 1 1 0 0 0 0 2zm-3 11.5V14l-3-3 4-3 2 3h2"/></svg>',
    straight: '<svg class="ico ico-sm" viewBox="0 0 24 24"><line x1="4" y1="20" x2="20" y2="4"/><circle cx="4" cy="20" r="2"/><circle cx="20" cy="4" r="2"/></svg>',
    trash: '<svg class="ico ico-sm" viewBox="0 0 24 24"><polyline points="3 6 5 6 21 6"/><path d="M19 6l-1 14a2 2 0 0 1-2 2H8a2 2 0 0 1-2-2L5 6"/><path d="M10 11v6"/><path d="M14 11v6"/></svg>',
    plus: '<svg class="ico ico-sm" viewBox="0 0 24 24"><line x1="12" y1="5" x2="12" y2="19"/><line x1="5" y1="12" x2="19" y2="12"/></svg>',
    edit: '<svg class="ico ico-sm" viewBox="0 0 24 24"><path d="M11 4H4a2 2 0 0 0-2 2v14a2 2 0 0 0 2 2h14a2 2 0 0 0 2-2v-7"/><path d="M18.5 2.5a2.121 2.121 0 0 1 3 3L12 15l-4 1 1-4 9.5-9.5z"/></svg>',
    densify: '<svg class="ico ico-sm" viewBox="0 0 24 24"><circle cx="4" cy="12" r="2"/><circle cx="9.3" cy="12" r="1.5"/><circle cx="14.7" cy="12" r="1.5"/><circle cx="20" cy="12" r="2"/></svg>',
    simplify: '<svg class="ico ico-sm" viewBox="0 0 24 24"><circle cx="4" cy="16" r="2"/><circle cx="20" cy="8" r="2"/><line x1="5.8" y1="15.1" x2="18.2" y2="8.9"/></svg>',
    star: '<svg class="ico ico-sm ico-fill" viewBox="0 0 24 24"><polygon points="12 2 15.09 8.26 22 9.27 17 14.14 18.18 21.02 12 17.77 5.82 21.02 7 14.14 2 9.27 8.91 8.26 12 2"/></svg>',
    ruler: '<svg class="ico ico-sm" viewBox="0 0 24 24"><path d="M21 6H3a1 1 0 0 0-1 1v10a1 1 0 0 0 1 1h18a1 1 0 0 0 1-1V7a1 1 0 0 0-1-1z"/><line x1="7" y1="6" x2="7" y2="11"/><line x1="12" y1="6" x2="12" y2="10"/><line x1="17" y1="6" x2="17" y2="11"/></svg>',
    pin: '<svg class="ico ico-sm" viewBox="0 0 24 24"><path d="M21 10c0 7-9 13-9 13s-9-6-9-13a9 9 0 0 1 18 0z"/><circle cx="12" cy="10" r="3"/></svg>',
    reverse: '<svg class="ico ico-sm" viewBox="0 0 24 24"><polyline points="17 1 21 5 17 9"/><path d="M3 11V9a4 4 0 0 1 4-4h14"/><polyline points="7 23 3 19 7 15"/><path d="M21 13v2a4 4 0 0 1-4 4H3"/></svg>',
    map: '<svg class="ico ico-sm" viewBox="0 0 24 24"><polygon points="1 6 1 22 8 18 16 22 23 18 23 2 16 6 8 2 1 6"/></svg>',
    playPaths: '<polygon points="6 4 20 12 6 20 6 4"/>',
    pausePaths: '<rect x="6" y="4" width="4" height="16"/><rect x="14" y="4" width="4" height="16"/>',
  };

  // --- Safe Area Insets from Native Android ---
  window.__setSafeInsets = function (topDp, bottomDp) {
    const t = Math.max(0, Number(topDp) || 0);
    const b = Math.max(0, Number(bottomDp) || 0);
    document.documentElement.style.setProperty('--safe-top', t + 'px');
    document.documentElement.style.setProperty('--safe-bottom', b + 'px');
  };

  // --- Base64 UTF-8 helpers ---
  function strToB64(str) {
    const bytes = new TextEncoder().encode(str);
    let bin = '';
    const chunk = 0x8000;
    for (let i = 0; i < bytes.length; i += chunk) {
      bin += String.fromCharCode.apply(null, bytes.subarray(i, i + chunk));
    }
    return btoa(bin);
  }

  function b64ToStr(b64) {
    const bin = atob(b64);
    const bytes = new Uint8Array(bin.length);
    for (let i = 0; i < bin.length; i++) {
      bytes[i] = bin.charCodeAt(i);
    }
    return new TextDecoder('utf-8').decode(bytes);
  }

  // --- Native HTTP Bridge ---
  const pendingHttp = new Map();
  let httpSeq = 0;

  window.__onNativeHttp = function (reqId, status, bodyB64, err) {
    const entry = pendingHttp.get(reqId);
    if (!entry) return;
    pendingHttp.delete(reqId);
    clearTimeout(entry.timer);
    if (err) {
      entry.reject(new Error(err));
      return;
    }
    let body = '';
    try {
      body = bodyB64 ? b64ToStr(bodyB64) : '';
    } catch (e) {
      entry.reject(new Error('Cavab oxuna bilmədi'));
      return;
    }
    entry.resolve({ status, body });
  };

  function sendBridgeHttp(timeoutMs, timeoutMsg, invokeFn) {
    return new Promise((resolve, reject) => {
      const reqId = 'req_' + (++httpSeq);
      const timer = setTimeout(() => {
        pendingHttp.delete(reqId);
        reject(new Error(timeoutMsg));
      }, timeoutMs);
      pendingHttp.set(reqId, { resolve, reject, timer });
      invokeFn(reqId);
    });
  }

  function httpGetText(url, timeoutMs) {
    if (hasBridge && typeof window.AndroidBridge.nativeHttpGet === 'function') {
      return sendBridgeHttp(timeoutMs || 25000, 'Sorğu vaxtı bitdi', (reqId) => {
        window.AndroidBridge.nativeHttpGet(reqId, url);
      });
    }
    return fetch(url).then(async (res) => ({
      status: res.status,
      body: await res.text(),
    }));
  }

  function httpPostJson(url, headersObj, bodyObj, timeoutMs) {
    const bodyText = typeof bodyObj === 'string' ? bodyObj : JSON.stringify(bodyObj);
    const hdrs = Object.assign({ 'Content-Type': 'application/json' }, headersObj || {});
    if (hasBridge && typeof window.AndroidBridge.nativeHttpPost === 'function') {
      return sendBridgeHttp(timeoutMs || 38000, 'AI sorğusunun vaxtı bitdi', (reqId) => {
        window.AndroidBridge.nativeHttpPost(reqId, url, JSON.stringify(hdrs), strToB64(bodyText));
      });
    }
    return fetch(url, {
      method: 'POST',
      headers: hdrs,
      body: bodyText,
    }).then(async (res) => ({
      status: res.status,
      body: await res.text(),
    }));
  }

  // --- App State & Multi-Profile Store ---
  const DEFAULT_UI = {
    theme: 'dark',
    provider: 'google',
    layer: 'dark',
    layerVersion: 5,
    cardCollapsed: false,
    geminiKey: '',
    geminiModel: 'auto',
    routeEngine: 'auto',
    googleRoutesKey: '',
  };

  function suggestedBakFilename(profileName) {
    const mapAz = {
      'ə': 'e', 'Ə': 'E', 'ö': 'o', 'Ö': 'O', 'ü': 'u', 'Ü': 'U',
      'ğ': 'g', 'Ğ': 'G', 'ç': 'c', 'Ç': 'C', 'ş': 's', 'Ş': 'S',
      'ı': 'i', 'İ': 'I',
    };
    const clean = String(profileName || '')
      .trim()
      .replace(/[əƏöÖüÜğĞçÇşŞıİ]/g, (ch) => mapAz[ch] || ch)
      .replace(/[^a-zA-Z0-9._-]+/g, '_')
      .replace(/^_+|_+$/g, '')
      .replace(/\.bak$/i, '');
    return (clean || 'data') + '.bak';
  }

  function createProfileObject(name, seed, idx) {
    const s = seed || {};
    const pName = (name || s.name || 'Əsas Profil').trim();
    const defBak = pName === 'Əsas Profil' ? 'data.bak' : suggestedBakFilename(pName);
    return {
      id: s.id || C.generateId((idx || 0) + 1),
      name: pName,
      header: C.cloneJson(s.header || C.DEFAULT_HEADER),
      settings: C.cloneJson(s.settings || C.DEFAULT_ROUTE_SETTINGS),
      extraData: C.cloneJson(s.extraData || {}),
      extraRouteKeys: C.cloneJson(s.extraRouteKeys || {}),
      routes: Array.isArray(s.routes) ? s.routes : [],
      activeRouteId: s.activeRouteId || null,
      selectedRouteId: s.selectedRouteId || null,
      lastBakName: s.lastBakName || defBak,
      lastBakUri: s.lastBakUri || '',
    };
  }

  let appState = {
    version: 2,
    activeProfileId: null,
    profiles: [createProfileObject('Əsas Profil', { lastBakName: 'data.bak' }, 0)],
    ui: C.cloneJson(DEFAULT_UI),
  };
  appState.activeProfileId = appState.profiles[0].id;
  let workspace = appState.profiles[0];

  let activeTab = 'routes'; // 'routes' | 'settings' | 'map'
  let editorActive = false;
  let editMode = 'route'; // 'route' | 'vertex'
  let routingProfile = 'car'; // 'car' | 'foot' | 'bike' | 'straight'
  let undoStack = [];
  let pendingImportData = null;
  let pendingSaveFallback = null;
  let selectedVertexIdx = -1;
  let mergeOrder = [];
  let isBusyRouting = false;
  let routingOpSeq = 0;
  let isBusyAi = false;
  let batchMode = false;
  let selectedBatchIds = new Set();
  let transferMode = 'copy';

  const shortcutState = {
    routeId: null,
    sub: 'pick',       // 'pick' | 'draw' | 'alt'
    activeHandle: 1,   // 1 | 2
    startIdx: 0,
    endIdx: 0,
    viaPoints: [],
    viaUndoStack: [],
    profile: 'car',    // 'car' | 'foot' | 'bike' | 'straight'
    strategy: 'shortest', // 'shortest' | 'fastest' | 'no_highways'
    candidates: [],
    selectedIdx: 0,
    computedSpanKey: '',
    loading: false,
    reqSeq: 0,
    marker1: null,
    marker2: null,
  };

  const optPreview = {
    active: false,
    routeId: null,
    strategy: 'fastest',
    waypoints: [],
    candidates: [],
    selectedIdx: 0,
    loading: false,
    reqSeq: 0,
  };

  const PLAY_SPEEDS = [1, 3, 10, 25];
  const playback = {
    active: false,
    playing: false,
    routeId: null,
    cumDists: null,
    totalDist: 0,
    dist: 0,
    speedIdx: 1,
    lastTs: 0,
    rafId: 0,
    marker: null,
  };

  // --- MapLibre GL Static High-DPI Raster Style ---
  const EMPTY_FC = { type: 'FeatureCollection', features: [] };
  const PROVIDER_LABELS = {
    google: 'Google HD',
    carto: 'CARTO HD',
    osm: 'OSM + Esri',
  };
  const ALL_TILE_LAYERS = [
    'prov-google-street',
    'prov-google-sat',
    'prov-carto-street',
    'prov-osm-street',
    'prov-esri-sat',
    'prov-dark',
  ];

  function resolveTileLayerId(provider, layerMode) {
    if (layerMode === 'dark') return 'prov-dark';
    if (layerMode === 'sat') {
      return provider === 'google' ? 'prov-google-sat' : 'prov-esri-sat';
    }
    if (provider === 'carto') return 'prov-carto-street';
    if (provider === 'osm') return 'prov-osm-street';
    return 'prov-google-street';
  }

  function buildStaticMapStyle(activeTileId) {
    return {
      version: 8,
      sources: {
        'prov-google-street': {
          type: 'raster',
          tiles: [
            'https://mt0.google.com/vt/lyrs=m&hl=az&scale=2&x={x}&y={y}&z={z}',
            'https://mt1.google.com/vt/lyrs=m&hl=az&scale=2&x={x}&y={y}&z={z}',
            'https://mt2.google.com/vt/lyrs=m&hl=az&scale=2&x={x}&y={y}&z={z}',
            'https://mt3.google.com/vt/lyrs=m&hl=az&scale=2&x={x}&y={y}&z={z}',
          ],
          tileSize: 256,
          maxzoom: 20,
          attribution: '© Google Maps',
        },
        'prov-google-sat': {
          type: 'raster',
          tiles: [
            'https://mt0.google.com/vt/lyrs=y&hl=az&scale=2&x={x}&y={y}&z={z}',
            'https://mt1.google.com/vt/lyrs=y&hl=az&scale=2&x={x}&y={y}&z={z}',
            'https://mt2.google.com/vt/lyrs=y&hl=az&scale=2&x={x}&y={y}&z={z}',
            'https://mt3.google.com/vt/lyrs=y&hl=az&scale=2&x={x}&y={y}&z={z}',
          ],
          tileSize: 256,
          maxzoom: 20,
          attribution: '© Google Maps',
        },
        'prov-carto-street': {
          type: 'raster',
          tiles: [
            'https://a.basemaps.cartocdn.com/rastertiles/voyager/{z}/{x}/{y}@2x.png',
            'https://b.basemaps.cartocdn.com/rastertiles/voyager/{z}/{x}/{y}@2x.png',
            'https://c.basemaps.cartocdn.com/rastertiles/voyager/{z}/{x}/{y}@2x.png',
          ],
          tileSize: 256,
          maxzoom: 19,
          attribution: '© CARTO / OSM',
        },
        'prov-osm-street': {
          type: 'raster',
          tiles: ['https://tile.openstreetmap.org/{z}/{x}/{y}.png'],
          tileSize: 256,
          maxzoom: 19,
          attribution: '© OpenStreetMap',
        },
        'prov-esri-sat': {
          type: 'raster',
          tiles: ['https://server.arcgisonline.com/ArcGIS/rest/services/World_Imagery/MapServer/tile/{z}/{y}/{x}'],
          tileSize: 256,
          maxzoom: 19,
          attribution: '© Esri World Imagery',
        },
        'prov-dark': {
          type: 'raster',
          tiles: [
            'https://a.basemaps.cartocdn.com/dark_all/{z}/{x}/{y}@2x.png',
            'https://b.basemaps.cartocdn.com/dark_all/{z}/{x}/{y}@2x.png',
            'https://c.basemaps.cartocdn.com/dark_all/{z}/{x}/{y}@2x.png',
          ],
          tileSize: 256,
          maxzoom: 19,
          attribution: '© CARTO / OSM',
        },
        'old-span-line': { type: 'geojson', data: EMPTY_FC },
        'alt-route-lines': { type: 'geojson', data: EMPTY_FC },
        'route-line': { type: 'geojson', data: EMPTY_FC },
        'route-vertices': { type: 'geojson', data: EMPTY_FC },
        'route-midpoints': { type: 'geojson', data: EMPTY_FC },
      },
      layers: [
        ...ALL_TILE_LAYERS.map((id) => ({
          id: 'tile-' + id,
          type: 'raster',
          source: id,
          layout: { visibility: id === activeTileId ? 'visible' : 'none' },
        })),
        {
          id: 'old-span-line-layer',
          type: 'line',
          source: 'old-span-line',
          filter: ['!=', ['get', 'kind'], 'pick'],
          layout: { 'line-cap': 'round', 'line-join': 'round' },
          paint: {
            'line-color': '#ef4444',
            'line-width': 4,
            'line-opacity': 0.8,
            'line-dasharray': [2, 1.4],
          },
        },
        {
          id: 'route-line-casing',
          type: 'line',
          source: 'route-line',
          layout: { 'line-cap': 'round', 'line-join': 'round' },
          paint: { 'line-color': '#064e3b', 'line-width': 8, 'line-opacity': 0.45 },
        },
        {
          id: 'alt-route-lines-layer',
          type: 'line',
          source: 'alt-route-lines',
          layout: { 'line-cap': 'round', 'line-join': 'round' },
          paint: {
            'line-color': '#38bdf8',
            'line-width': 5.5,
            'line-opacity': 0.9,
            'line-dasharray': [2, 1.4],
          },
        },
        {
          id: 'route-line-main',
          type: 'line',
          source: 'route-line',
          layout: { 'line-cap': 'round', 'line-join': 'round' },
          paint: { 'line-color': '#10b981', 'line-width': 5, 'line-opacity': 0.96 },
        },
        {
          id: 'pick-span-line-layer',
          type: 'line',
          source: 'old-span-line',
          filter: ['==', ['get', 'kind'], 'pick'],
          layout: { 'line-cap': 'round', 'line-join': 'round' },
          paint: {
            'line-color': '#f97316',
            'line-width': 6.5,
            'line-opacity': 0.98,
          },
        },
        {
          id: 'alt-route-lines-hit',
          type: 'line',
          source: 'alt-route-lines',
          layout: { 'line-cap': 'round', 'line-join': 'round' },
          paint: { 'line-color': '#38bdf8', 'line-width': 28, 'line-opacity': 0.02 },
        },
        {
          id: 'route-line-hit',
          type: 'line',
          source: 'route-line',
          layout: { 'line-cap': 'round', 'line-join': 'round' },
          paint: { 'line-color': '#10b981', 'line-width': 24, 'line-opacity': 0.02 },
        },
        {
          id: 'route-midpoints-circle',
          type: 'circle',
          source: 'route-midpoints',
          paint: {
            'circle-radius': 7,
            'circle-color': '#10b981',
            'circle-opacity': 0.92,
            'circle-stroke-width': 2,
            'circle-stroke-color': '#ffffff',
          },
        },
        {
          id: 'route-vertices-circle',
          type: 'circle',
          source: 'route-vertices',
          paint: {
            'circle-radius': [
              'match',
              ['get', 'kind'],
              'selected', 9.5,
              'endpoint', 8,
              6.5,
            ],
            'circle-color': [
              'match',
              ['get', 'kind'],
              'selected', '#ef4444',
              'endpoint', '#10b981',
              'stick', '#f59e0b',
              '#38bdf8',
            ],
            'circle-stroke-width': 2,
            'circle-stroke-color': '#ffffff',
          },
        },
      ],
    };
  }

  try {
    localStorage.removeItem('ofm_style_v1_vec-liberty');
    localStorage.removeItem('ofm_style_v1_vec-fiord');
  } catch (e) {}

  const el = (id) => document.getElementById(id);

  // --- Persistence ---
  let saveTimer = null;
  function persistWorkspaceNow() {
    try {
      const json = JSON.stringify(appState);
      if (hasBridge && typeof window.AndroidBridge.saveWorkspace === 'function') {
        window.AndroidBridge.saveWorkspace(strToB64(json));
      } else {
        localStorage.setItem('marsrut_studio_ws', json);
      }
    } catch (e) {}
  }

  function schedulePersist() {
    clearTimeout(saveTimer);
    saveTimer = setTimeout(persistWorkspaceNow, 450);
  }

  function loadStoredWorkspace() {
    try {
      let json = '';
      if (hasBridge && typeof window.AndroidBridge.loadWorkspace === 'function') {
        const b64 = window.AndroidBridge.loadWorkspace();
        if (b64) json = b64ToStr(b64);
      } else {
        json = localStorage.getItem('marsrut_studio_ws') || '';
      }
      if (!json) return;
      const parsed = JSON.parse(json);
      if (!parsed || typeof parsed !== 'object') return;

      if (parsed.version === 2 && Array.isArray(parsed.profiles) && parsed.profiles.length > 0) {
        appState.profiles = parsed.profiles.map((p, idx) => createProfileObject(p.name, p, idx));
        appState.ui = Object.assign(C.cloneJson(DEFAULT_UI), parsed.ui || {});
        const found = appState.profiles.find((p) => p.id === parsed.activeProfileId) || appState.profiles[0];
        appState.activeProfileId = found.id;
        workspace = found;
      } else if (Array.isArray(parsed.routes)) {
        const legacyName = (parsed.lastBakName || '').replace(/\.bak$/i, '').trim() || 'Əsas Profil';
        const migrated = createProfileObject(legacyName, parsed, 0);
        appState.profiles = [migrated];
        appState.activeProfileId = migrated.id;
        appState.ui = Object.assign(C.cloneJson(DEFAULT_UI), parsed.ui || {});
        workspace = migrated;
      }
    } catch (e) {}
  }

  loadStoredWorkspace();
  if (appState.ui.layerVersion !== 5) {
    if (!PROVIDER_LABELS[appState.ui.provider]) appState.ui.provider = 'google';
    if (appState.ui.layer !== 'sat') {
      appState.ui.layer = (appState.ui.theme || 'dark') === 'dark' ? 'dark' : 'street';
    }
    appState.ui.layerVersion = 5;
  }
  if (!PROVIDER_LABELS[appState.ui.provider]) appState.ui.provider = 'google';
  if (!['street', 'sat', 'dark'].includes(appState.ui.layer)) {
    appState.ui.layer = (appState.ui.theme || 'dark') === 'dark' ? 'dark' : 'street';
  }
  if (typeof appState.ui.geminiKey !== 'string') appState.ui.geminiKey = '';
  else appState.ui.geminiKey = sanitizeApiKey(appState.ui.geminiKey);
  if (!appState.ui.geminiModel || appState.ui.geminiModel === 'gemini-2.0-flash') {
    appState.ui.geminiModel = 'auto';
  }
  if (!['auto', 'valhalla', 'google'].includes(appState.ui.routeEngine)) appState.ui.routeEngine = 'auto';
  if (typeof appState.ui.googleRoutesKey !== 'string') appState.ui.googleRoutesKey = '';

  let map = null;
  let mapLoaded = false;
  let pendingFitAfterLoad = false;
  let lastTileWarnAt = 0;
  let isDraggingShortcutPin = false;
  let activeDomMarkers = [];
  let selectedVertexDragMarker = null;
  let searchMarker = null;
  let myLocMarker = null;

  function getInitialMapCenter() {
    const r = getSelectedRoute();
    if (r && r.points && r.points.length > 0) {
      return [r.points[0].longitude, r.points[0].latitude];
    }
    const any = workspace.routes.find((x) => x.points && x.points.length > 0);
    if (any) {
      return [any.points[0].longitude, any.points[0].latitude];
    }
    return [49.82, 40.425];
  }

  function ensureMap(shouldFit) {
    if (shouldFit) pendingFitAfterLoad = true;
    if (map) {
      if (mapLoaded) {
        requestAnimationFrame(() => {
          if (map) map.resize();
        });
      }
      return map;
    }

    map = new maplibregl.Map({
      container: 'map',
      style: buildStaticMapStyle(resolveTileLayerId(appState.ui.provider, appState.ui.layer)),
      center: getInitialMapCenter(),
      zoom: 12,
      dragRotate: false,
      touchPitch: false,
      pitchWithRotate: false,
      attributionControl: false,
      fadeDuration: 80,
    });
    map.touchZoomRotate.disableRotation();
    map.addControl(new maplibregl.AttributionControl({ compact: true }), 'bottom-left');

    map.on('load', () => {
      mapLoaded = true;
      applyMapLayerAndProvider(appState.ui.provider || 'google', appState.ui.layer || 'street');
      renderMapGeometry();
      if (pendingFitAfterLoad) {
        pendingFitAfterLoad = false;
        fitSelectedRoute();
      }
    });

    map.on('error', () => {
      const now = Date.now();
      if (now - lastTileWarnAt > 8000) {
        lastTileWarnAt = now;
        showToast('Xəritə kadrı yüklənmədi — şəbəkəni və ya provayderi yoxlayın');
      }
    });

    map.on('click', (ev) => {
      if (ev.originalEvent && ev.originalEvent.target && ev.originalEvent.target.closest('.maplibregl-marker')) {
        return;
      }
      closePopovers();

      if (mapLoaded && (optPreview.active || (editorActive && editMode === 'shortcut' && shortcutState.sub === 'alt'))) {
        const hitBox = [[ev.point.x - 14, ev.point.y - 14], [ev.point.x + 14, ev.point.y + 14]];
        const hitAlt = map.queryRenderedFeatures(hitBox, { layers: ['alt-route-lines-hit'] });
        if (hitAlt && hitAlt.length > 0) {
          const candIdx = Number(hitAlt[0].properties && hitAlt[0].properties.candIdx);
          if (optPreview.active && Number.isInteger(candIdx) && optPreview.candidates[candIdx]) {
            optPreview.selectedIdx = candIdx;
            renderOptPreviewPanel();
            renderMapGeometry();
            showToast('Alternativ yol seçildi');
            return;
          }
          if (editorActive && editMode === 'shortcut' && shortcutState.sub === 'alt' && Number.isInteger(candIdx) && shortcutState.candidates[candIdx]) {
            const selCand = shortcutState.candidates[shortcutState.selectedIdx];
            const altCand = shortcutState.candidates[candIdx];
            const dSel = selCand ? minDistToCoordsMeters(selCand.coords, ev.lngLat.lat, ev.lngLat.lng) : Infinity;
            const dAlt = minDistToCoordsMeters(altCand.coords, ev.lngLat.lat, ev.lngLat.lng);
            if (dAlt < dSel - 10) {
              shortcutState.selectedIdx = candIdx;
              renderEditorUi();
              renderMapGeometry();
              showToast('Alternativ yol seçildi');
              return;
            }
          }
        }
      }

      if (!editorActive) return;

      const r = getSelectedRoute();
      if (!r) return;

      if (editMode === 'vertex' && mapLoaded) {
        const hitVtx = map.queryRenderedFeatures(ev.point, { layers: ['route-vertices-circle'] });
        if (hitVtx && hitVtx.length > 0) {
          const idx = Number(hitVtx[0].properties.idx);
          if (Number.isInteger(idx)) {
            if (selectedVertexIdx === idx) {
              openVertexModal(idx);
            } else {
              selectedVertexIdx = idx;
              renderEditorUi();
              renderMapGeometry();
            }
          }
          return;
        }

        const hitMid = map.queryRenderedFeatures(ev.point, { layers: ['route-midpoints-circle'] });
        if (hitMid && hitMid.length > 0) {
          const afterIdx = Number(hitMid[0].properties.afterIdx);
          if (Number.isInteger(afterIdx) && r.points[afterIdx] && r.points[afterIdx + 1]) {
            pushUndo();
            const a = r.points[afterIdx];
            const b = r.points[afterIdx + 1];
            const np = C.normalizePoint({
              latitude: (a.latitude + b.latitude) / 2,
              longitude: (a.longitude + b.longitude) / 2,
            }, a.id);
            r.points.splice(afterIdx + 1, 0, np);
            selectedVertexIdx = afterIdx + 1;
            r._waypoints = null;
            C.syncRouteEndpoints(r);
            schedulePersist();
            renderAll(false);
            showToast('Araya yeni nöqtə əlavə olundu');
          }
          return;
        }

        pushUndo();
        const segId = r.points.length ? r.points[r.points.length - 1].id : r.id;
        r.points.push(C.normalizePoint({ latitude: ev.lngLat.lat, longitude: ev.lngLat.lng }, segId));
        selectedVertexIdx = r.points.length - 1;
        r._waypoints = null;
        C.syncRouteEndpoints(r);
        schedulePersist();
        renderAll(false);
        showToast('Sonuna yeni nöqtə əlavə olundu');
        return;
      }

      if (editMode === 'route') {
        appendWaypointToRoute(r, ev.lngLat.lat, ev.lngLat.lng);
      } else if (editMode === 'shortcut') {
        handleShortcutMapClick(r, ev.lngLat.lat, ev.lngLat.lng, ev.point);
      }
    });

    map.on('moveend', () => {
      if (!editorActive) return;
      if (editMode === 'vertex') {
        const r = getSelectedRoute();
        if (r) updateVertexGpuLayers(r);
      } else if (editMode === 'shortcut' && shortcutState.sub === 'alt' && !shortcutState.loading && !isDraggingShortcutPin) {
        renderMapGeometry();
      }
    });

    return map;
  }

  // --- Toast ---
  let toastTimer = null;
  function showToast(msg, ms) {
    const t = el('toast');
    t.textContent = msg;
    t.classList.add('show');
    clearTimeout(toastTimer);
    toastTimer = setTimeout(() => t.classList.remove('show'), ms || 2600);
  }

  // --- Route Selection & Undo ---
  function getSelectedRoute() {
    if (!workspace.routes.length) return null;
    let r = workspace.routes.find((x) => x.id === workspace.selectedRouteId);
    if (!r) {
      r = workspace.routes.find((x) => x.id === workspace.activeRouteId) || workspace.routes[0];
      workspace.selectedRouteId = r.id;
    }
    return r;
  }

  function hasRouteUndoFor(r) {
    return Boolean(r && undoStack.some((x) => x.routeId === r.id));
  }

  function hasViaUndoActive() {
    return Boolean(
      editorActive
      && editMode === 'shortcut'
      && (shortcutState.sub === 'draw' || shortcutState.sub === 'alt')
      && shortcutState.viaUndoStack.length > 0
    );
  }

  function pushViaUndo(snapshot) {
    if (!editorActive || editMode !== 'shortcut') return;
    const item = snapshot ? C.cloneJson(snapshot) : C.cloneJson(shortcutState.viaPoints);
    shortcutState.viaUndoStack.push(item);
    if (shortcutState.viaUndoStack.length > 35) shortcutState.viaUndoStack.shift();
    updateUndoButton();
  }

  function pushUndo(customSnapshot, customRouteId) {
    const r = getSelectedRoute();
    const rid = customRouteId || (r && r.id);
    const snap = customSnapshot || (r ? C.cloneJson(r) : null);
    if (!rid || !snap) return;
    undoStack.push({
      routeId: rid,
      snapshot: snap,
    });
    if (undoStack.length > 35) undoStack.shift();
    updateUndoButton();
  }

  function popUndo() {
    const r = getSelectedRoute();
    if (!r) return;

    if (hasViaUndoActive()) {
      shortcutState.viaPoints = shortcutState.viaUndoStack.pop();
      renderMapGeometry();
      refreshShortcutPreview();
      showToast('Son əlavə olunan nöqtə geri alındı');
      return;
    }

    let matchIdx = -1;
    for (let i = undoStack.length - 1; i >= 0; i--) {
      if (undoStack[i].routeId === r.id) {
        matchIdx = i;
        break;
      }
    }
    if (matchIdx === -1) {
      updateUndoButton();
      return;
    }

    routingOpSeq++;
    isBusyRouting = false;
    stopPlayback();
    const item = undoStack.splice(matchIdx, 1)[0];
    const idx = workspace.routes.findIndex((x) => x.id === r.id);
    if (idx !== -1) {
      workspace.routes[idx] = item.snapshot;
    }
    selectedVertexIdx = -1;
    if (editMode === 'shortcut') {
      const restored = getSelectedRoute();
      shortcutState.candidates = [];
      shortcutState.computedSpanKey = '';
      shortcutState.viaPoints = [];
      shortcutState.viaUndoStack = [];
      shortcutState.reqSeq++;
      shortcutState.loading = false;
      getClampedShortcutSpan(restored);
    }
    updateUndoButton();
    schedulePersist();
    renderAll(false);
    if (editMode === 'shortcut' && shortcutState.sub !== 'pick') {
      refreshShortcutPreview();
    }
    showToast('Son dəyişiklik geri alındı');
  }

  function updateUndoButton() {
    const r = getSelectedRoute();
    const routeUndo = hasRouteUndoFor(r);
    el('btnEditorUndo').disabled = !(hasViaUndoActive() || routeUndo);
    const cardUndoBtn = el('btnCardUndo');
    if (cardUndoBtn) {
      cardUndoBtn.style.display = routeUndo ? 'inline-flex' : 'none';
    }
  }

  // --- Theme & Map Provider/Layer ---
  function applyTheme(theme, syncMapLayer) {
    const t = theme === 'light' ? 'light' : 'dark';
    appState.ui.theme = t;
    document.documentElement.setAttribute('data-theme', t);
    el('btnThemeDark').classList.toggle('active', t === 'dark');
    el('btnThemeLight').classList.toggle('active', t === 'light');
    if (hasBridge && typeof window.AndroidBridge.setThemeMode === 'function') {
      window.AndroidBridge.setThemeMode(t === 'dark');
    }
    if (syncMapLayer && appState.ui.layer !== 'sat') {
      applyMapLayerAndProvider(appState.ui.provider || 'google', t === 'dark' ? 'dark' : 'street');
    } else {
      schedulePersist();
    }
  }

  function applyMapLayerAndProvider(providerKey, layerMode) {
    const prov = PROVIDER_LABELS[providerKey] ? providerKey : 'google';
    const lmode = ['street', 'sat', 'dark'].includes(layerMode) ? layerMode : 'street';
    appState.ui.provider = prov;
    appState.ui.layer = lmode;

    document.querySelectorAll('.layer-opt[data-layer]').forEach((btn) => {
      btn.classList.toggle('active', btn.dataset.layer === lmode);
    });
    el('layerProviderLabel').textContent = 'Provayder: ' + PROVIDER_LABELS[prov];
    el('setMapProvider').value = prov;

    const activeTileId = resolveTileLayerId(prov, lmode);
    if (map && mapLoaded) {
      ALL_TILE_LAYERS.forEach((id) => {
        if (map.getLayer('tile-' + id)) {
          map.setLayoutProperty('tile-' + id, 'visibility', id === activeTileId ? 'visible' : 'none');
        }
      });
    }
    schedulePersist();
  }

  function syncEditorLayoutMetrics() {
    const fabs = el('mapFabs');
    if (!fabs) return;
    if (!editorActive) {
      fabs.style.bottom = '';
      return;
    }
    const dock = el('editorDock');
    if (!dock || dock.style.display === 'none') return;
    const rect = dock.getBoundingClientRect ? dock.getBoundingClientRect() : null;
    if (rect && rect.height > 0 && window.innerHeight > 0) {
      const bottomPx = Math.max(146, Math.round(window.innerHeight - rect.top + 10));
      fabs.style.bottom = `${bottomPx}px`;
    }
  }

  // --- Screen / Navigation Controller ---
  function updateChromeVisibility() {
    const onMap = !editorActive && activeTab === 'map';
    const onRoutes = !editorActive && activeTab === 'routes';
    const onSettings = !editorActive && activeTab === 'settings';
    const showNav = onRoutes || onSettings;

    el('mapTopBar').style.display = onMap ? 'flex' : 'none';
    el('mapBottomArea').style.display = onMap ? 'block' : 'none';
    el('mapFabs').style.display = (onMap || editorActive) ? 'flex' : 'none';

    el('editorTopBar').style.display = editorActive ? 'flex' : 'none';
    el('editorDock').style.display = editorActive ? 'flex' : 'none';
    el('bottomNav').style.display = showNav ? 'grid' : 'none';
    document.body.classList.toggle('is-editing', editorActive);
    document.body.classList.toggle('is-shortcut', editorActive && editMode === 'shortcut');

    el('pageRoutes').classList.toggle('open', onRoutes);
    el('pageSettings').classList.toggle('open', onSettings);

    if (!onMap) closePopovers();

    document.querySelectorAll('.nav-tab').forEach((btn) => {
      btn.classList.toggle('active', !editorActive && btn.dataset.tab === activeTab);
    });
    requestAnimationFrame(syncEditorLayoutMetrics);
  }

  function openMapView(shouldFit) {
    editorActive = false;
    activeTab = 'map';
    ensureMap(shouldFit);
    updateChromeVisibility();
    renderMapViewCard();
    renderMapGeometry();
    if (shouldFit) fitSelectedRoute();
  }

  function exitMapToRoutes() {
    closeOptPreview(false);
    stopPlayback();
    routingOpSeq++;
    isBusyRouting = false;
    editorActive = false;
    selectedVertexIdx = -1;
    resetShortcutState(null);
    activeTab = 'routes';
    renderRoutesPage();
    updateChromeVisibility();
  }

  function switchTab(tab) {
    if (tab === 'map') {
      openMapView(true);
      return;
    }
    closeOptPreview(false);
    stopPlayback();
    routingOpSeq++;
    isBusyRouting = false;
    editorActive = false;
    selectedVertexIdx = -1;
    resetShortcutState(null);
    activeTab = tab;
    if (tab === 'routes') {
      renderRoutesPage();
    } else if (tab === 'settings') {
      refreshSettingsPage();
    }
    updateChromeVisibility();
  }

  function openDrawEntry() {
    openModal('drawChoiceModal');
  }

  function enterEditor(subMode, shouldFit) {
    if (!getSelectedRoute()) {
      createNewRouteFlow();
      return;
    }
    closeOptPreview(false);
    stopPlayback();
    activeTab = 'map';
    editorActive = true;
    editMode = (subMode === 'vertex' || subMode === 'shortcut') ? subMode : 'route';
    selectedVertexIdx = -1;
    resetShortcutState(editMode === 'shortcut' ? getSelectedRoute() : null);
    ensureMap(Boolean(shouldFit));
    updateChromeVisibility();
    renderEditorUi();
    renderMapGeometry();
    if (shouldFit) fitSelectedRoute();
  }

  function exitEditor() {
    routingOpSeq++;
    isBusyRouting = false;
    editorActive = false;
    selectedVertexIdx = -1;
    resetShortcutState(null);
    activeTab = 'map';
    updateChromeVisibility();
    renderMapViewCard();
    renderMapGeometry();
  }

  // --- Multi-Engine Optimal & Alternative Routing ---
  async function fetchOsrmCandidates(coordsList, profile, allowAlts) {
    const coordStr = coordsList.map((c) => `${c.longitude.toFixed(6)},${c.latitude.toFixed(6)}`).join(';');
    const altParam = (allowAlts && coordsList.length <= 4) ? '&alternatives=true' : '';
    const urls = [];
    if (profile === 'foot') {
      urls.push(`https://routing.openstreetmap.de/routed-foot/route/v1/driving/${coordStr}?overview=full&geometries=geojson${altParam}`);
    } else if (profile === 'bike') {
      urls.push(`https://routing.openstreetmap.de/routed-bike/route/v1/driving/${coordStr}?overview=full&geometries=geojson${altParam}`);
    } else {
      urls.push(`https://router.project-osrm.org/route/v1/driving/${coordStr}?overview=full&geometries=geojson${altParam}`);
      urls.push(`https://routing.openstreetmap.de/routed-car/route/v1/driving/${coordStr}?overview=full&geometries=geojson`);
    }

    let lastErr = null;
    for (const url of urls) {
      try {
        const res = await httpGetText(url);
        if (res.status >= 200 && res.status < 300) {
          const data = JSON.parse(res.body);
          if (data && data.code === 'Ok' && Array.isArray(data.routes) && data.routes.length > 0) {
            const cands = data.routes.slice(0, 3).map((rt, idx) => {
              const rawCoords = (rt.geometry && rt.geometry.coordinates) || [];
              const coords = rawCoords.map((pair) => ({
                latitude: Number(pair[1]),
                longitude: Number(pair[0]),
              }));
              return {
                label: idx === 0 ? 'Əsas yol' : `Alternativ ${idx}`,
                sourceName: 'OSRM',
                distanceMeters: Number(rt.distance) || C.routeDistanceMeters(coords),
                durationSec: Number(rt.duration) || 0,
                coords,
                waypoints: coordsList,
              };
            }).filter((c) => c.coords.length >= 2);
            if (cands.length > 0) return cands;
          }
        }
      } catch (e) {
        lastErr = e;
      }
    }
    throw lastErr || new Error('OSRM cavab vermədi');
  }

  async function fetchOsrmTripCandidate(coordsList, profile) {
    if (coordsList.length < 3) {
      return fetchOsrmCandidates(coordsList, profile, true);
    }
    const coordStr = coordsList.map((c) => `${c.longitude.toFixed(6)},${c.latitude.toFixed(6)}`).join(';');
    const url = `https://router.project-osrm.org/trip/v1/driving/${coordStr}?source=first&destination=last&roundtrip=false&overview=full&geometries=geojson`;
    const res = await httpGetText(url);
    if (res.status < 200 || res.status >= 300) throw new Error(`OSRM Trip HTTP ${res.status}`);
    const data = JSON.parse(res.body);
    if (!data || data.code !== 'Ok' || !data.trips || !data.trips[0]) {
      throw new Error('Optimal dayancaq sırası tapılmadı');
    }
    const trip = data.trips[0];
    const orderedWps = new Array(coordsList.length);
    if (Array.isArray(data.waypoints) && data.waypoints.length === coordsList.length) {
      data.waypoints.forEach((wInfo, origIdx) => {
        const pos = Number(wInfo.waypoint_index);
        if (Number.isInteger(pos) && pos >= 0 && pos < orderedWps.length) {
          orderedWps[pos] = coordsList[origIdx];
        }
      });
    }
    const finalWps = orderedWps.every(Boolean) ? orderedWps : coordsList;
    const rawCoords = (trip.geometry && trip.geometry.coordinates) || [];
    const coords = rawCoords.map((pair) => ({ latitude: Number(pair[1]), longitude: Number(pair[0]) }));
    if (coords.length < 2) throw new Error('Trip boş yol qaytardı');
    return [{
      label: 'Optimal sıra',
      sourceName: 'OSRM Trip',
      distanceMeters: Number(trip.distance) || C.routeDistanceMeters(coords),
      durationSec: Number(trip.duration) || 0,
      coords,
      waypoints: finalWps,
    }];
  }

  function decodeValhallaTrip(tripObj, waypoints, label) {
    const coords = [];
    const legs = Array.isArray(tripObj && tripObj.legs) ? tripObj.legs : [];
    legs.forEach((leg) => {
      const seg = C.decodePolyline(leg.shape, 1e6);
      if (!seg.length) return;
      if (coords.length > 0) seg.shift();
      coords.push(...seg);
    });
    const summary = (tripObj && tripObj.summary) || {};
    return {
      label,
      sourceName: 'Valhalla',
      distanceMeters: Number.isFinite(Number(summary.length)) ? Number(summary.length) * 1000 : C.routeDistanceMeters(coords),
      durationSec: Number(summary.time) || 0,
      coords,
      waypoints,
    };
  }

  async function fetchValhallaCandidates(coordsList, profile, strategy, allowAlts) {
    const costing = ({ car: 'auto', foot: 'pedestrian', bike: 'bicycle' })[profile] || 'auto';
    const body = {
      locations: coordsList.map((c) => ({ lat: c.latitude, lon: c.longitude })),
      costing,
      alternates: (allowAlts && coordsList.length <= 4) ? 2 : 0,
      units: 'km',
    };
    if (costing === 'auto') {
      body.costing_options = {
        auto: {
          shortest: strategy === 'shortest',
          use_highways: strategy === 'no_highways' ? 0.05 : 1.0,
        },
      };
    }
    const res = await httpPostJson('https://valhalla1.openstreetmap.de/route', {}, body, 18000);
    if (res.status < 200 || res.status >= 300) throw new Error(`Valhalla HTTP ${res.status}`);
    const data = JSON.parse(res.body);
    if (!data || !data.trip) throw new Error('Valhalla cavabı boşdur');

    const cands = [];
    const primaryLabel = strategy === 'shortest'
      ? 'Ən qısa yol'
      : (strategy === 'no_highways' ? 'Magistralsız' : 'Əsas yol');
    cands.push(decodeValhallaTrip(data.trip, coordsList, primaryLabel));
    if (Array.isArray(data.alternates)) {
      data.alternates.slice(0, 2).forEach((alt, idx) => {
        if (alt && alt.trip) {
          cands.push(decodeValhallaTrip(alt.trip, coordsList, `Alternativ ${idx + 1}`));
        }
      });
    }
    const valid = cands.filter((c) => c.coords.length >= 2);
    if (!valid.length) throw new Error('Valhalla marşrut qaytarmadı');
    return valid;
  }

  async function fetchGoogleRoutesCandidates(coordsList, profile, strategy, apiKey) {
    const travelMode = ({ car: 'DRIVE', foot: 'WALK', bike: 'BICYCLE' })[profile] || 'DRIVE';
    const origin = coordsList[0];
    const destination = coordsList[coordsList.length - 1];
    const intermediates = coordsList.slice(1, -1);

    const body = {
      origin: { location: { latLng: { latitude: origin.latitude, longitude: origin.longitude } } },
      destination: { location: { latLng: { latitude: destination.latitude, longitude: destination.longitude } } },
      travelMode,
      polylineEncoding: 'GEO_JSON_LINESTRING',
    };
    if (intermediates.length > 0) {
      body.intermediates = intermediates.map((w) => ({
        location: { latLng: { latitude: w.latitude, longitude: w.longitude } },
      }));
      if (strategy === 'optimize_order' && intermediates.length >= 2) {
        body.optimizeWaypointOrder = true;
      }
    } else if (strategy !== 'optimize_order') {
      body.computeAlternativeRoutes = true;
    }
    if (travelMode === 'DRIVE') {
      body.routingPreference = 'TRAFFIC_AWARE';
      if (strategy === 'no_highways') {
        body.routeModifiers = { avoidHighways: true };
      }
    }

    const res = await httpPostJson(
      'https://routes.googleapis.com/directions/v2:computeRoutes',
      {
        'X-Goog-Api-Key': apiKey,
        'X-Goog-FieldMask': 'routes.duration,routes.distanceMeters,routes.polyline.geoJsonLinestring,routes.optimizedIntermediateWaypointIndex',
      },
      body,
      20000
    );
    if (res.status < 200 || res.status >= 300) {
      let msg = `Google Routes HTTP ${res.status}`;
      try {
        const err = JSON.parse(res.body);
        if (err && err.error && err.error.message) msg = err.error.message;
      } catch (e) {}
      throw new Error(msg);
    }
    const data = JSON.parse(res.body);
    if (!data || !Array.isArray(data.routes) || !data.routes.length) {
      throw new Error('Google Routes nəticə qaytarmadı');
    }

    return data.routes.slice(0, 3).map((rt, idx) => {
      const rawCoords = (rt.polyline && rt.polyline.geoJsonLinestring && rt.polyline.geoJsonLinestring.coordinates) || [];
      const coords = rawCoords.map((pair) => ({ latitude: Number(pair[1]), longitude: Number(pair[0]) }));
      let outWps = coordsList;
      if (Array.isArray(rt.optimizedIntermediateWaypointIndex) && intermediates.length > 0) {
        const reordered = rt.optimizedIntermediateWaypointIndex
          .map((oldIdx) => intermediates[oldIdx])
          .filter(Boolean);
        if (reordered.length === intermediates.length) {
          outWps = [origin, ...reordered, destination];
        }
      }
      const durSec = parseFloat(String(rt.duration || '0').replace('s', '')) || 0;
      return {
        label: idx === 0 ? 'Google Optimal' : `Google Alt ${idx}`,
        sourceName: 'Google Routes',
        distanceMeters: Number(rt.distanceMeters) || C.routeDistanceMeters(coords),
        durationSec: durSec,
        coords,
        waypoints: outWps,
      };
    }).filter((c) => c.coords.length >= 2);
  }

  function areCandidatePathsSimilar(a, b) {
    const dA = Number(a && a.distanceMeters) || 0;
    const dB = Number(b && b.distanceMeters) || 0;
    if (Math.abs(dA - dB) > Math.max(45, dA * 0.02)) return false;
    const ca = (a && a.coords) || [];
    const cb = (b && b.coords) || [];
    if (ca.length < 2 || cb.length < 2) return true;
    const fracs = [0.25, 0.5, 0.75];
    for (const f of fracs) {
      const pa = ca[Math.min(ca.length - 1, Math.floor((ca.length - 1) * f))];
      const pb = cb[Math.min(cb.length - 1, Math.floor((cb.length - 1) * f))];
      const d = C.haversineMeters(pa.latitude, pa.longitude, pb.latitude, pb.longitude);
      if (d > 45) return false;
    }
    return true;
  }

  function mergeDistinctCandidates(lists, maxCount) {
    const out = [];
    const limit = maxCount || 4;
    for (const item of lists) {
      const cand = item.cand;
      if (!cand || !Array.isArray(cand.coords) || cand.coords.length < 2) continue;
      if (out.some((existing) => areCandidatePathsSimilar(existing, cand))) continue;
      const cloned = Object.assign({}, cand);
      if (out.length > 0 && item.tag && !String(cloned.label || '').includes(item.tag)) {
        const base = String(cloned.label || 'Alt');
        cloned.label = base.startsWith('Alternativ') ? `${item.tag} Alt` : `${base} · ${item.tag}`;
      }
      out.push(cloned);
      if (out.length >= limit) break;
    }
    return out;
  }

  async function computeOptimalCandidates(coordsList, profile, strategy, wantAlternatives) {
    if (profile === 'straight' || coordsList.length < 2) {
      return [{
        label: 'Düz xətt',
        sourceName: 'Direct',
        distanceMeters: C.routeDistanceMeters(coordsList),
        durationSec: 0,
        coords: coordsList.map((c) => ({ latitude: c.latitude, longitude: c.longitude })),
        waypoints: coordsList,
      }];
    }

    const strat = strategy || 'fastest';
    const engine = appState.ui.routeEngine || 'auto';
    const googleKey = (appState.ui.googleRoutesKey || '').trim();

    if (engine === 'google' && googleKey) {
      try {
        return await fetchGoogleRoutesCandidates(coordsList, profile, strat, googleKey);
      } catch (gErr) {
        showToast('Google Routes işləmədi (' + (gErr.message || 'xəta') + ') — pulsuz mühərrikə keçildi', 3200);
      }
    }

    if (strat === 'optimize_order' && coordsList.length >= 3) {
      try {
        return await fetchOsrmTripCandidate(coordsList, profile);
      } catch (e) {}
    }

    if (wantAlternatives) {
      const [osrmRes, valRes] = await Promise.allSettled([
        fetchOsrmCandidates(coordsList, profile, true),
        fetchValhallaCandidates(coordsList, profile, strat, true),
      ]);
      const osrmItems = osrmRes.status === 'fulfilled' ? osrmRes.value.map((cand) => ({ cand, tag: 'OSRM' })) : [];
      const valItems = valRes.status === 'fulfilled' ? valRes.value.map((cand) => ({ cand, tag: 'Valhalla' })) : [];
      const preferVal = engine === 'valhalla' || strat === 'shortest' || strat === 'no_highways';
      let ordered = preferVal ? [...valItems, ...osrmItems] : [...osrmItems, ...valItems];
      let merged = mergeDistinctCandidates(ordered, 4);

      if (merged.length < 2 && coordsList.length > 4) {
        const directPair = [coordsList[0], coordsList[coordsList.length - 1]];
        const [dOsrm, dVal] = await Promise.allSettled([
          fetchOsrmCandidates(directPair, profile, true),
          fetchValhallaCandidates(directPair, profile, strat, true),
        ]);
        const extra = [];
        if (dOsrm.status === 'fulfilled') dOsrm.value.forEach((cand) => extra.push({ cand, tag: 'Birbaşa OSRM' }));
        if (dVal.status === 'fulfilled') dVal.value.forEach((cand) => extra.push({ cand, tag: 'Birbaşa Val' }));
        merged = mergeDistinctCandidates([...merged.map((cand) => ({ cand, tag: '' })), ...extra], 4);
      }

      if (merged.length > 0) return merged;
      if (osrmRes.status === 'rejected') throw osrmRes.reason;
      if (valRes.status === 'rejected') throw valRes.reason;
      throw new Error('Alternativ yol tapılmadı');
    }

    if (engine === 'valhalla' || strat === 'shortest' || strat === 'no_highways') {
      try {
        return await fetchValhallaCandidates(coordsList, profile, strat, false);
      } catch (e) {
        return fetchOsrmCandidates(coordsList, profile, false);
      }
    }

    try {
      return await fetchOsrmCandidates(coordsList, profile, false);
    } catch (e) {
      return fetchValhallaCandidates(coordsList, profile, strat, false);
    }
  }

  async function fetchOsrmPolyline(coordsList, profile, strategy) {
    const cands = await computeOptimalCandidates(coordsList, profile, strategy || 'fastest', false);
    return cands[0].coords;
  }

  function buildStitchedPoints(rawCoords, startRef, endRef, segIdOrFn) {
    const idFor = typeof segIdOrFn === 'function' ? segIdOrFn : () => String(segIdOrFn || C.generateId());
    const pts = (rawCoords || []).map((c, idx) => C.normalizePoint({
      latitude: c.latitude,
      longitude: c.longitude,
      altitude: 0.0,
      from: 0,
      stability: 0,
      stickTime: 0,
    }, idFor(idx)));
    if (!pts.length) return pts;

    if (startRef && Number.isFinite(Number(startRef.latitude)) && Number.isFinite(Number(startRef.longitude))) {
      const sLat = Number(startRef.latitude);
      const sLon = Number(startRef.longitude);
      const dStart = C.haversineMeters(sLat, sLon, pts[0].latitude, pts[0].longitude);
      if (dStart > 4 && dStart < 5000) {
        pts.unshift(C.normalizePoint({
          latitude: sLat,
          longitude: sLon,
          altitude: Number(startRef.altitude) || 0,
          from: Number(startRef.from) || 0,
          stability: Number(startRef.stability) || 0,
          stickTime: Number(startRef.stickTime) || 0,
          name: startRef.name || '',
        }, pts[0].id));
      } else {
        if (dStart <= 4) {
          pts[0].latitude = sLat;
          pts[0].longitude = sLon;
        }
        if (startRef.name) pts[0].name = startRef.name;
        if (startRef.stickTime) pts[0].stickTime = startRef.stickTime;
      }
    }

    if (endRef && Number.isFinite(Number(endRef.latitude)) && Number.isFinite(Number(endRef.longitude))) {
      const eLat = Number(endRef.latitude);
      const eLon = Number(endRef.longitude);
      const last = pts[pts.length - 1];
      const dEnd = C.haversineMeters(eLat, eLon, last.latitude, last.longitude);
      if (dEnd > 4 && dEnd < 5000) {
        pts.push(C.normalizePoint({
          latitude: eLat,
          longitude: eLon,
          altitude: Number(endRef.altitude) || 0,
          from: Number(endRef.from) || 0,
          stability: Number(endRef.stability) || 0,
          stickTime: Number(endRef.stickTime) || 0,
          name: endRef.name || '',
        }, last.id));
      } else {
        if (dEnd <= 4) {
          last.latitude = eLat;
          last.longitude = eLon;
        }
        if (endRef.name) last.name = endRef.name;
        if (endRef.stickTime) last.stickTime = endRef.stickTime;
      }
    }
    return pts;
  }

  function coordsToPointsWithWaypoints(route, rawCoords, waypoints) {
    const baseTs = Date.now();
    const sRef = waypoints && waypoints.length > 0 ? waypoints[0] : (route.points && route.points[0]);
    const eRef = waypoints && waypoints.length > 0 ? waypoints[waypoints.length - 1] : (route.points && route.points[route.points.length - 1]);
    route.points = buildStitchedPoints(rawCoords, sRef, eRef, (idx) => String(baseTs + Math.floor(idx / 15)));
    route._waypoints = C.cloneJson(waypoints);
    C.syncRouteEndpoints(route);
  }

  async function rerouteFromWaypoints(route, waypoints, profile) {
    const targetId = route && route.id;
    if (!targetId) return false;
    if (!waypoints || waypoints.length === 0) {
      route.points = [];
      route._waypoints = [];
      return true;
    }
    if (waypoints.length === 1) {
      const p = C.normalizePoint(waypoints[0], route.id);
      route.points = [p];
      route._waypoints = C.cloneJson(waypoints);
      C.syncRouteEndpoints(route);
      return true;
    }
    const mySeq = ++routingOpSeq;
    isBusyRouting = true;
    renderEditorHint();
    try {
      const roadCoords = await fetchOsrmPolyline(waypoints, profile);
      const fresh = workspace.routes.find((x) => x.id === targetId);
      if (mySeq !== routingOpSeq || !fresh) return false;
      coordsToPointsWithWaypoints(fresh, roadCoords, waypoints);
      return true;
    } catch (e) {
      const fresh = workspace.routes.find((x) => x.id === targetId);
      if (mySeq !== routingOpSeq || !fresh) return false;
      showToast('Yol serveri əlçatan deyil — düz xəttlə çəkildi');
      coordsToPointsWithWaypoints(fresh, waypoints, waypoints);
      return true;
    } finally {
      if (mySeq === routingOpSeq) {
        isBusyRouting = false;
        renderEditorHint();
      }
    }
  }

  async function appendWaypointToRoute(route, lat, lon) {
    if (!route) return;
    if (isBusyRouting) {
      showToast('Əvvəlki nöqtə hesablanır, gözləyin...');
      return;
    }
    const targetId = route.id;
    pushUndo();
    const newWp = { latitude: lat, longitude: lon, name: '' };

    if (!route.points || route.points.length === 0) {
      const p = C.normalizePoint(newWp, route.id);
      route.points = [p];
      route._waypoints = [newWp];
      C.syncRouteEndpoints(route);
      schedulePersist();
      renderAll(false);
      return;
    }

    const wps = C.deriveWaypointsFromRoute(route, 24);
    const prevLast = route.points[route.points.length - 1];
    wps.push(newWp);

    const mySeq = ++routingOpSeq;
    isBusyRouting = true;
    renderEditorHint();
    try {
      const seg = await fetchOsrmPolyline([prevLast, newWp], routingProfile);
      const fresh = workspace.routes.find((x) => x.id === targetId);
      if (mySeq !== routingOpSeq || !fresh) return;
      const segId = C.generateId();
      const newPts = seg.slice(1).map((c) => C.normalizePoint({
        latitude: c.latitude,
        longitude: c.longitude,
      }, segId));
      if (newPts.length === 0) {
        newPts.push(C.normalizePoint(newWp, segId));
      }
      fresh.points.push(...newPts);
      fresh._waypoints = wps;
      C.syncRouteEndpoints(fresh);
    } catch (e) {
      const fresh = workspace.routes.find((x) => x.id === targetId);
      if (mySeq !== routingOpSeq || !fresh) return;
      showToast('Yol serveri əlçatan deyil — düz xətt əlavə olundu');
      fresh.points.push(C.normalizePoint(newWp, C.generateId()));
      fresh._waypoints = wps;
      C.syncRouteEndpoints(fresh);
    } finally {
      if (mySeq === routingOpSeq) {
        isBusyRouting = false;
        schedulePersist();
        renderAll(false);
      }
    }
  }

  // --- Qısalt / Alternativ Shortcut Editor Helpers ---
  function linesWithPropsToGeoJson(items) {
    const valid = (items || []).filter((it) => it && Array.isArray(it.coords) && it.coords.length >= 2);
    if (!valid.length) return EMPTY_FC;
    return {
      type: 'FeatureCollection',
      features: valid.map((it) => ({
        type: 'Feature',
        properties: it.props || {},
        geometry: {
          type: 'LineString',
          coordinates: it.coords.map((p) => [p.longitude, p.latitude]),
        },
      })),
    };
  }

  function linesToGeoJson(coordLists) {
    return linesWithPropsToGeoJson((coordLists || []).map((coords) => ({ coords, props: {} })));
  }

  function getClampedShortcutSpan(r) {
    if (!r || !r.points || r.points.length < 2) return { sIdx: 0, eIdx: 0 };
    const maxI = r.points.length - 1;
    const sIdx = Math.max(0, Math.min(shortcutState.startIdx, maxI - 1));
    const eIdx = Math.max(sIdx + 1, Math.min(shortcutState.endIdx, maxI));
    shortcutState.startIdx = sIdx;
    shortcutState.endIdx = eIdx;
    return { sIdx, eIdx };
  }

  function isShortcutPreviewReady(r) {
    if (!r || !r.points || r.points.length < 2 || shortcutState.sub === 'pick') return false;
    if (!shortcutState.candidates.length) return false;
    const { sIdx, eIdx } = getClampedShortcutSpan(r);
    return shortcutState.computedSpanKey === `${sIdx}:${eIdx}`;
  }

  function resetShortcutState(r) {
    shortcutState.reqSeq++;
    shortcutState.loading = false;
    shortcutState.candidates = [];
    shortcutState.selectedIdx = 0;
    shortcutState.computedSpanKey = '';
    shortcutState.viaPoints = [];
    shortcutState.viaUndoStack = [];
    shortcutState.activeHandle = 1;
    shortcutState.sub = 'pick';
    shortcutState.marker1 = null;
    shortcutState.marker2 = null;
    if (r && r.points && r.points.length >= 2) {
      shortcutState.routeId = r.id;
      shortcutState.startIdx = 0;
      const lastIdx = r.points.length - 1;
      const dEnd = C.haversineMeters(
        r.points[0].latitude,
        r.points[0].longitude,
        r.points[lastIdx].latitude,
        r.points[lastIdx].longitude
      );
      shortcutState.endIdx = (r.points.length >= 6 && dEnd < 50)
        ? Math.max(1, Math.floor(lastIdx * 0.65))
        : lastIdx;
      shortcutState.profile = routingProfile === 'straight' ? 'car' : routingProfile;
      shortcutState.strategy = 'shortest';
    } else {
      shortcutState.routeId = null;
      shortcutState.startIdx = 0;
      shortcutState.endIdx = 0;
    }
  }

  function minDistToCoordsMeters(coords, lat, lon) {
    if (!coords || !coords.length) return Infinity;
    const step = Math.max(1, Math.floor(coords.length / 80));
    let best = Infinity;
    for (let i = 0; i < coords.length; i += step) {
      const d = C.haversineMeters(lat, lon, coords[i].latitude, coords[i].longitude);
      if (d < best) best = d;
    }
    const last = coords[coords.length - 1];
    const dLast = C.haversineMeters(lat, lon, last.latitude, last.longitude);
    return Math.min(best, dLast);
  }

  function nearestIndexInRange(points, lat, lon, minIdx, maxIdx) {
    const cosLat = Math.cos((lat || 40.4) * (Math.PI / 180));
    let bestIdx = minIdx;
    let bestD2 = Infinity;
    for (let i = minIdx; i <= maxIdx; i++) {
      const p = points[i];
      const dy = p.latitude - lat;
      const dx = (p.longitude - lon) * cosLat;
      const d2 = dy * dy + dx * dx;
      if (d2 < bestD2) {
        bestD2 = d2;
        bestIdx = i;
      }
    }
    return bestIdx;
  }

  function syncShortcutSliderDom(r) {
    const wrap = el('shortcutRangeWrap');
    if (!editorActive || editMode !== 'shortcut' || shortcutState.sub !== 'pick' || !r || !r.points || r.points.length < 2) {
      wrap.style.display = 'none';
      return;
    }
    wrap.style.display = 'flex';
    const maxI = r.points.length - 1;
    const { sIdx, eIdx } = getClampedShortcutSpan(r);
    const rs = el('scRangeStart');
    const re = el('scRangeEnd');
    rs.min = '0';
    rs.max = String(maxI);
    rs.value = String(sIdx);
    re.min = '0';
    re.max = String(maxI);
    re.value = String(eIdx);

    el('scRangeStartLbl').textContent = `1: #${sIdx + 1}`;
    el('scRangeEndLbl').textContent = `2: #${eIdx + 1}`;
  }

  function updateShortcutLiveDrag(r, fromSlider) {
    if (!r || !r.points || r.points.length < 2) return;
    const { sIdx, eIdx } = getClampedShortcutSpan(r);
    if (fromSlider) {
      const p1 = r.points[sIdx];
      const p2 = r.points[eIdx];
      if (shortcutState.marker1 && p1) shortcutState.marker1.setLngLat([p1.longitude, p1.latitude]);
      if (shortcutState.marker2 && p2) shortcutState.marker2.setLngLat([p2.longitude, p2.latitude]);
    }
    if (shortcutState.marker1) {
      const el1 = shortcutState.marker1.getElement();
      const f1 = shortcutState.sub === 'pick' && shortcutState.activeHandle === 1;
      el1.classList.toggle('focus-ring', f1);
      el1.classList.toggle('active-pin', f1);
    }
    if (shortcutState.marker2) {
      const el2 = shortcutState.marker2.getElement();
      const f2 = shortcutState.sub === 'pick' && shortcutState.activeHandle === 2;
      el2.classList.toggle('focus-ring', f2);
      el2.classList.toggle('active-pin', f2);
    }
    const b1 = document.getElementById('btnScHandle1');
    const b2 = document.getElementById('btnScHandle2');
    if (b1) {
      b1.textContent = `1-ci nöqtə (#${sIdx + 1})`;
      b1.classList.toggle('active', shortcutState.activeHandle === 1);
    }
    if (b2) {
      b2.textContent = `2-ci nöqtə (#${eIdx + 1})`;
      b2.classList.toggle('active', shortcutState.activeHandle === 2);
    }
    syncShortcutSliderDom(r);
    updateLineSourceOnly(r);
    renderShortcutFooter(r);
  }

  function renderShortcutFooter(r) {
    const foot = el('editorShortcutFooter');
    if (!editorActive || editMode !== 'shortcut' || !r || r.points.length < 2) {
      foot.style.display = 'none';
      return;
    }
    foot.style.display = 'flex';
    const { sIdx, eIdx } = getClampedShortcutSpan(r);
    const oldDist = C.routeDistanceMeters(r.points.slice(sIdx, eIdx + 1));
    const deltaEl = el('shortcutDeltaLabel');
    const applyBtn = el('btnShortcutApply');

    if (shortcutState.loading) {
      deltaEl.classList.remove('saved');
      deltaEl.textContent = 'Yeni yol hesablanır...';
      applyBtn.disabled = true;
      return;
    }

    const cand = isShortcutPreviewReady(r) ? shortcutState.candidates[shortcutState.selectedIdx] : null;
    if (!cand) {
      deltaEl.classList.remove('saved');
      deltaEl.textContent = `Seçilmiş hissə (#${sIdx + 1} -> #${eIdx + 1}): ${C.formatDistance(oldDist)}`;
      applyBtn.disabled = true;
      return;
    }

    const newDist = cand.distanceMeters;
    const diff = newDist - oldDist;
    const sign = diff <= 0 ? '-' : '+';
    deltaEl.classList.toggle('saved', diff < 0);
    deltaEl.textContent = `${C.formatDistance(oldDist)} -> ${C.formatDistance(newDist)} (${sign}${C.formatDistance(Math.abs(diff))})`;
    applyBtn.disabled = false;
  }

  async function refreshShortcutPreview() {
    const r = getSelectedRoute();
    if (!r || !editorActive || editMode !== 'shortcut' || r.points.length < 2) return;
    if (shortcutState.sub === 'pick') {
      shortcutState.candidates = [];
      shortcutState.computedSpanKey = '';
      shortcutState.loading = false;
      renderEditorUi();
      renderMapGeometry();
      return;
    }

    const { sIdx, eIdx } = getClampedShortcutSpan(r);
    const spanKey = `${sIdx}:${eIdx}`;
    const sPt = r.points[sIdx];
    const ePt = r.points[eIdx];
    const wantAlt = shortcutState.sub === 'alt';
    const wps = [sPt, ...shortcutState.viaPoints, ePt];
    const prof = wantAlt && shortcutState.profile === 'straight' ? 'car' : shortcutState.profile;
    const strat = wantAlt ? shortcutState.strategy : 'fastest';

    shortcutState.loading = true;
    shortcutState.candidates = [];
    shortcutState.selectedIdx = 0;
    shortcutState.computedSpanKey = '';
    const seq = ++shortcutState.reqSeq;
    renderEditorUi();
    updateLineSourceOnly(r);

    try {
      const cands = await computeOptimalCandidates(wps, prof, strat, wantAlt);
      if (!editorActive || editMode !== 'shortcut' || seq !== shortcutState.reqSeq) return;
      shortcutState.candidates = cands;
      shortcutState.selectedIdx = 0;
      shortcutState.computedSpanKey = spanKey;
    } catch (e) {
      if (!editorActive || editMode !== 'shortcut' || seq !== shortcutState.reqSeq) return;
      const fallbackCoords = wps.map((p) => ({ latitude: p.latitude, longitude: p.longitude }));
      shortcutState.candidates = [{
        label: 'Düz xətt (ehtiyat)',
        sourceName: 'Direct',
        distanceMeters: C.routeDistanceMeters(fallbackCoords),
        durationSec: 0,
        coords: fallbackCoords,
      }];
      shortcutState.computedSpanKey = spanKey;
      showToast('Yol serveri cavab vermədi — düz xətt çəkildi');
    } finally {
      if (editorActive && editMode === 'shortcut' && seq === shortcutState.reqSeq) {
        shortcutState.loading = false;
        renderEditorUi();
        renderMapGeometry();
      }
    }
  }

  function insertViaPointOnActiveLine(r, lat, lon) {
    const { sIdx, eIdx } = getClampedShortcutSpan(r);
    const cand = shortcutState.candidates[shortcutState.selectedIdx];
    const line = (cand && cand.coords && cand.coords.length >= 2)
      ? cand.coords
      : [r.points[sIdx], ...shortcutState.viaPoints, r.points[eIdx]];

    if (!shortcutState.viaPoints.length) {
      shortcutState.viaPoints.push({ latitude: lat, longitude: lon });
      return;
    }
    const tapCi = nearestIndexInRange(line, lat, lon, 0, line.length - 1);
    let insertIdx = shortcutState.viaPoints.length;
    let minSearch = 0;
    for (let v = 0; v < shortcutState.viaPoints.length; v++) {
      const vp = shortcutState.viaPoints[v];
      const vpCi = nearestIndexInRange(line, vp.latitude, vp.longitude, minSearch, line.length - 1);
      minSearch = vpCi;
      if (tapCi <= vpCi) {
        insertIdx = v;
        break;
      }
    }
    shortcutState.viaPoints.splice(insertIdx, 0, { latitude: lat, longitude: lon });
  }

  function handleShortcutMapClick(r, lat, lon, pt) {
    if (!r || r.points.length < 2) return;
    const { sIdx, eIdx } = getClampedShortcutSpan(r);
    if (shortcutState.sub === 'pick') {
      const near = nearestIndexInRange(r.points, lat, lon, 0, r.points.length - 1);
      if (shortcutState.activeHandle === 1) {
        if (near < eIdx) {
          shortcutState.startIdx = near;
          shortcutState.activeHandle = 2;
        } else if (near > eIdx) {
          shortcutState.startIdx = eIdx;
          shortcutState.endIdx = near;
          shortcutState.activeHandle = 1;
        } else {
          shortcutState.startIdx = Math.max(0, near - 1);
          shortcutState.activeHandle = 2;
        }
      } else {
        if (near > sIdx) {
          shortcutState.endIdx = near;
        } else if (near < sIdx) {
          shortcutState.endIdx = sIdx;
          shortcutState.startIdx = near;
        } else {
          shortcutState.endIdx = Math.min(r.points.length - 1, near + 1);
        }
      }
      shortcutState.candidates = [];
      shortcutState.computedSpanKey = '';
      renderEditorUi();
      renderMapGeometry();
      return;
    }

    if (shortcutState.sub === 'draw') {
      pushViaUndo();
      shortcutState.viaPoints.push({ latitude: lat, longitude: lon });
      renderMapGeometry();
      refreshShortcutPreview();
      return;
    }

    if (shortcutState.sub === 'alt' && pt && mapLoaded) {
      const hitBox = [[pt.x - 14, pt.y - 14], [pt.x + 14, pt.y + 14]];
      const hitLine = map.queryRenderedFeatures(hitBox, { layers: ['route-line-hit', 'pick-span-line-layer'] });
      if (hitLine && hitLine.length > 0 && isShortcutPreviewReady(r)) {
        const cand = shortcutState.candidates[shortcutState.selectedIdx];
        if (cand && cand.coords && cand.coords.length >= 2) {
          const ci = nearestIndexInRange(cand.coords, lat, lon, 0, cand.coords.length - 1);
          const nearPt = cand.coords[ci];
          const dSpan = C.haversineMeters(lat, lon, nearPt.latitude, nearPt.longitude);
          if (dSpan < 140) {
            pushViaUndo();
            insertViaPointOnActiveLine(r, nearPt.latitude, nearPt.longitude);
            renderMapGeometry();
            refreshShortcutPreview();
            showToast('Nöqtə qoyuldu — başqa küçəyə sürükləyin');
          }
        }
      }
    }
  }

  function applyShortcutPreview() {
    const r = getSelectedRoute();
    const cand = isShortcutPreviewReady(r) ? shortcutState.candidates[shortcutState.selectedIdx] : null;
    if (!r || !cand || !cand.coords || cand.coords.length < 2) {
      showToast('Əvvəlcə tətbiq ediləcək yeni yol hesablanmalıdır');
      return;
    }

    const { sIdx, eIdx } = getClampedShortcutSpan(r);
    const oldDist = C.routeDistanceMeters(r.points.slice(sIdx, eIdx + 1));

    pushUndo();
    const startRef = r.points[sIdx];
    const endRef = r.points[eIdx];
    const midPts = buildStitchedPoints(cand.coords, startRef, endRef, C.generateId());

    const prefix = r.points.slice(0, sIdx);
    const suffix = r.points.slice(eIdx + 1);
    r.points = [...prefix, ...midPts, ...suffix];
    r._waypoints = null;
    C.syncRouteEndpoints(r);

    const newDist = C.routeDistanceMeters(midPts);
    const diff = newDist - oldDist;

    schedulePersist();
    exitEditor();
    const msg = diff < 0
      ? `Hissə qısaldıldı (-${C.formatDistance(Math.abs(diff))}) · Geri al ilə qaytara bilərsiniz`
      : 'Dəyişiklik tətbiq olundu · Geri al ilə qaytara bilərsiniz';
    showToast(msg, 3200);
  }

  // --- MapLibre Vector Layers & Handles ---
  function clearDomMarkers() {
    activeDomMarkers.forEach((m) => m.remove());
    activeDomMarkers = [];
    shortcutState.marker1 = null;
    shortcutState.marker2 = null;
    if (selectedVertexDragMarker) {
      selectedVertexDragMarker.remove();
      selectedVertexDragMarker = null;
    }
  }

  function updateLineSourceOnly(r) {
    if (!map || !mapLoaded) return;
    const lineSrc = map.getSource('route-line');
    const altSrc = map.getSource('alt-route-lines');
    const oldSrc = map.getSource('old-span-line');
    if (!lineSrc) return;

    if (editorActive && editMode === 'shortcut' && r && r.points && r.points.length >= 2) {
      const { sIdx, eIdx } = getClampedShortcutSpan(r);
      const oldSpan = r.points.slice(sIdx, eIdx + 1);

      if (isShortcutPreviewReady(r)) {
        if (oldSrc) oldSrc.setData(linesWithPropsToGeoJson([{ coords: oldSpan, props: { kind: 'old' } }]));
        const sel = shortcutState.candidates[shortcutState.selectedIdx] || shortcutState.candidates[0];
        const fullPreview = [...r.points.slice(0, sIdx), ...sel.coords, ...r.points.slice(eIdx + 1)];
        lineSrc.setData(linesToGeoJson([fullPreview]));
        if (altSrc) {
          const altItems = shortcutState.candidates
            .map((c, idx) => ({ coords: c.coords, props: { candIdx: idx } }))
            .filter((it) => it.props.candIdx !== shortcutState.selectedIdx);
          altSrc.setData(linesWithPropsToGeoJson(altItems));
        }
      } else {
        if (oldSrc) oldSrc.setData(linesWithPropsToGeoJson([{ coords: oldSpan, props: { kind: 'pick' } }]));
        const segs = [r.points.slice(0, sIdx + 1), r.points.slice(eIdx)].filter((seg) => seg.length >= 2);
        lineSrc.setData(linesToGeoJson(segs));
        if (altSrc) altSrc.setData(EMPTY_FC);
      }
      return;
    }

    if (oldSrc) oldSrc.setData(EMPTY_FC);

    if (optPreview.active && optPreview.candidates.length > 0 && r && r.id === optPreview.routeId) {
      const sel = optPreview.candidates[optPreview.selectedIdx] || optPreview.candidates[0];
      lineSrc.setData(linesToGeoJson([sel.coords]));
      if (altSrc) {
        const altItems = optPreview.candidates
          .map((c, idx) => ({ coords: c.coords, props: { candIdx: idx } }))
          .filter((it) => it.props.candIdx !== optPreview.selectedIdx);
        altSrc.setData(linesWithPropsToGeoJson(altItems));
      }
      return;
    }

    if (altSrc) altSrc.setData(EMPTY_FC);
    if (!r || !r.points || r.points.length < 2) {
      lineSrc.setData(EMPTY_FC);
      return;
    }
    lineSrc.setData(linesToGeoJson([r.points]));
  }

  function updateVertexGpuLayers(r) {
    if (!map || !mapLoaded) return;
    const vtxSrc = map.getSource('route-vertices');
    const midSrc = map.getSource('route-midpoints');
    if (!vtxSrc || !midSrc) return;

    if (!editorActive || editMode !== 'vertex' || !r || !r.points || r.points.length === 0) {
      vtxSrc.setData(EMPTY_FC);
      midSrc.setData(EMPTY_FC);
      return;
    }

    const vtxFeatures = r.points.map((p, idx) => {
      const isEnd = idx === 0 || idx === r.points.length - 1;
      const isStick = p.stickTime && p.stickTime > 0;
      const kind = idx === selectedVertexIdx
        ? 'selected'
        : (isEnd ? 'endpoint' : (isStick ? 'stick' : 'normal'));
      return {
        type: 'Feature',
        properties: { idx, kind },
        geometry: { type: 'Point', coordinates: [p.longitude, p.latitude] },
      };
    });
    vtxSrc.setData({ type: 'FeatureCollection', features: vtxFeatures });

    const midFeatures = [];
    if (map.getZoom() >= 14.5 && r.points.length >= 2) {
      const bounds = map.getBounds();
      for (let i = 0; i < r.points.length - 1 && midFeatures.length < 120; i++) {
        const a = r.points[i];
        const b = r.points[i + 1];
        const midLon = (a.longitude + b.longitude) / 2;
        const midLat = (a.latitude + b.latitude) / 2;
        if (!bounds.contains([midLon, midLat])) continue;
        if (C.haversineMeters(a.latitude, a.longitude, b.latitude, b.longitude) > 12) {
          midFeatures.push({
            type: 'Feature',
            properties: { afterIdx: i },
            geometry: { type: 'Point', coordinates: [midLon, midLat] },
          });
        }
      }
    }
    midSrc.setData({ type: 'FeatureCollection', features: midFeatures });
  }

  function findFarthestAltPoint(altCoords, activeCoords) {
    if (!altCoords || altCoords.length < 2) return null;
    if (!activeCoords || activeCoords.length < 2) return altCoords[Math.floor(altCoords.length / 2)];
    const aStep = Math.max(1, Math.floor(altCoords.length / 22));
    const bStep = Math.max(1, Math.floor(activeCoords.length / 32));
    let bestPt = altCoords[Math.floor(altCoords.length / 2)];
    let bestD2 = -1;
    const endI = altCoords.length - 1;
    for (let i = Math.max(1, aStep); i < endI; i += aStep) {
      const p = altCoords[i];
      let minD2 = Infinity;
      for (let j = 0; j < activeCoords.length; j += bStep) {
        const q = activeCoords[j];
        const dy = p.latitude - q.latitude;
        const dx = (p.longitude - q.longitude) * 0.76;
        const d2 = dy * dy + dx * dx;
        if (d2 < minD2) minD2 = d2;
      }
      if (minD2 > bestD2) {
        bestD2 = minD2;
        bestPt = p;
      }
    }
    return bestPt;
  }

  function renderAltBadgeMarkers(candidates, selectedIdx, onSelectIdx) {
    if (!map || !candidates || candidates.length < 2) return;
    const sel = candidates[selectedIdx] || candidates[0];
    const activeCoords = sel ? sel.coords : [];
    candidates.forEach((cand, idx) => {
      if (idx === selectedIdx || !cand || !cand.coords || cand.coords.length < 2) return;
      const pt = findFarthestAltPoint(cand.coords, activeCoords);
      if (!pt) return;
      const badge = document.createElement('div');
      badge.className = 'alt-badge-pin';
      badge.textContent = C.formatDistance(cand.distanceMeters);
      badge.addEventListener('click', (ev) => {
        ev.stopPropagation();
        onSelectIdx(idx);
      });
      activeDomMarkers.push(
        new maplibregl.Marker({ element: badge })
          .setLngLat([pt.longitude, pt.latitude])
          .addTo(map)
      );
    });
  }

  function computeReshapeMidpoints(candCoords, wps) {
    if (!candCoords || candCoords.length < 2 || !wps || wps.length < 2) return [];
    const anchorIdxs = new Array(wps.length);
    anchorIdxs[0] = 0;
    anchorIdxs[wps.length - 1] = candCoords.length - 1;
    for (let k = 1; k < wps.length - 1; k++) {
      anchorIdxs[k] = nearestIndexInRange(
        candCoords,
        wps[k].latitude,
        wps[k].longitude,
        anchorIdxs[k - 1],
        candCoords.length - 1
      );
    }
    const bounds = (map && mapLoaded && typeof map.getBounds === 'function') ? map.getBounds() : null;
    const mids = [];
    const cap = Math.min(6, wps.length - 1);
    for (let k = 0; k < cap; k++) {
      const a = anchorIdxs[k];
      const b = anchorIdxs[k + 1];
      let chosenIdx = Math.floor((a + b) / 2);
      if (bounds && candCoords[chosenIdx] && !bounds.contains([candCoords[chosenIdx].longitude, candCoords[chosenIdx].latitude])) {
        const visIdxs = [];
        for (let ci = a; ci <= b; ci++) {
          const p = candCoords[ci];
          if (bounds.contains([p.longitude, p.latitude])) visIdxs.push(ci);
        }
        if (visIdxs.length > 0) {
          chosenIdx = visIdxs[Math.floor(visIdxs.length / 2)];
        }
      }
      const coord = candCoords[chosenIdx] || {
        latitude: (wps[k].latitude + wps[k + 1].latitude) / 2,
        longitude: (wps[k].longitude + wps[k + 1].longitude) / 2,
      };
      mids.push({ insertAt: k, coord });
    }
    return mids;
  }

  function rubberBandShortcutLine(r, tempVia) {
    if (!map || !mapLoaded || !r || r.points.length < 2) return;
    const lineSrc = map.getSource('route-line');
    if (!lineSrc) return;
    const { sIdx, eIdx } = getClampedShortcutSpan(r);
    const full = [
      ...r.points.slice(0, sIdx + 1),
      ...tempVia,
      ...r.points.slice(eIdx),
    ];
    lineSrc.setData(linesToGeoJson([full]));
  }

  function renderMapGeometry() {
    if (!map || !mapLoaded) return;
    clearDomMarkers();

    const r = getSelectedRoute();
    updateLineSourceOnly(r);
    updateVertexGpuLayers(r);

    if (!r || !r.points || r.points.length === 0) return;

    if (!editorActive) {
      if (optPreview.active && optPreview.candidates.length > 1) {
        renderAltBadgeMarkers(optPreview.candidates, optPreview.selectedIdx, (idx) => {
          optPreview.selectedIdx = idx;
          renderOptPreviewPanel();
          renderMapGeometry();
          showToast('Alternativ yol seçildi');
        });
      }

      const startPt = r.points[0];
      const endPt = r.points[r.points.length - 1];

      const sEl = document.createElement('div');
      sEl.className = 'wp-pin start';
      sEl.textContent = 'A';
      activeDomMarkers.push(
        new maplibregl.Marker({ element: sEl })
          .setLngLat([startPt.longitude, startPt.latitude])
          .addTo(map)
      );

      if (r.points.length > 1) {
        const eEl = document.createElement('div');
        eEl.className = 'wp-pin end';
        eEl.textContent = 'B';
        activeDomMarkers.push(
          new maplibregl.Marker({ element: eEl })
            .setLngLat([endPt.longitude, endPt.latitude])
            .addTo(map)
        );
      }
      return;
    }

    if (editMode === 'route') {
      const wps = C.deriveWaypointsFromRoute(r, 20);
      wps.forEach((wp, idx) => {
        const isFirst = idx === 0;
        const isLast = idx === wps.length - 1 && wps.length > 1;
        const cls = isFirst ? 'start' : (isLast ? 'end' : 'via');
        const label = isFirst ? 'A' : (isLast ? 'B' : String(idx));

        const pin = document.createElement('div');
        pin.className = `wp-pin ${cls}`;
        pin.textContent = label;

        const marker = new maplibregl.Marker({ element: pin, draggable: true })
          .setLngLat([wp.longitude, wp.latitude])
          .addTo(map);

        let wasDragged = false;
        let preDragSnap = null;
        const origWpLat = wp.latitude;
        const origWpLon = wp.longitude;
        marker.on('dragstart', () => {
          wasDragged = true;
          preDragSnap = C.cloneJson(r);
        });
        marker.on('dragend', async () => {
          const pos = marker.getLngLat();
          if (C.haversineMeters(origWpLat, origWpLon, pos.lat, pos.lng) > 0.3) {
            if (preDragSnap) pushUndo(preDragSnap, r.id);
            wps[idx].latitude = pos.lat;
            wps[idx].longitude = pos.lng;
            const ok = await rerouteFromWaypoints(r, wps, routingProfile);
            if (ok) {
              schedulePersist();
              renderAll(false);
            }
          }
          setTimeout(() => { wasDragged = false; }, 120);
        });

        pin.addEventListener('click', (ev) => {
          ev.stopPropagation();
          if (wasDragged) return;
          if (wps.length > 1) {
            openConfirmModal(`${label} nöqtəsi silinsin?`, 'Bu dayancaq silinəcək və marşrut yenidən hesablanacaq.', () => {
              pushUndo();
              wps.splice(idx, 1);
              rerouteFromWaypoints(r, wps, routingProfile).then((ok) => {
                if (ok) {
                  schedulePersist();
                  renderAll(false);
                }
              });
            });
          }
        });

        activeDomMarkers.push(marker);
      });
      return;
    }

    if (editMode === 'shortcut' && r.points.length >= 2) {
      const { sIdx, eIdx } = getClampedShortcutSpan(r);
      const handles = [
        { num: 1, cls: 'start', idx: sIdx },
        { num: 2, cls: 'end', idx: eIdx },
      ];
      handles.forEach((h) => {
        const pt = r.points[h.idx];
        const pin = document.createElement('div');
        const focused = shortcutState.sub === 'pick' && shortcutState.activeHandle === h.num;
        pin.className = `wp-pin ${h.cls}${focused ? ' focus-ring active-pin' : ''}`;
        pin.textContent = String(h.num);

        const mk = new maplibregl.Marker({ element: pin, draggable: true })
          .setLngLat([pt.longitude, pt.latitude])
          .addTo(map);
        if (h.num === 1) shortcutState.marker1 = mk;
        else shortcutState.marker2 = mk;

        let wasDragged = false;
        mk.on('dragstart', () => {
          wasDragged = true;
          isDraggingShortcutPin = true;
          shortcutState.activeHandle = h.num;
        });
        mk.on('drag', () => {
          const pos = mk.getLngLat();
          if (h.num === 1) {
            shortcutState.startIdx = nearestIndexInRange(r.points, pos.lat, pos.lng, 0, shortcutState.endIdx - 1);
          } else {
            shortcutState.endIdx = nearestIndexInRange(r.points, pos.lat, pos.lng, shortcutState.startIdx + 1, r.points.length - 1);
          }
          updateShortcutLiveDrag(r, false);
        });
        mk.on('dragend', () => {
          isDraggingShortcutPin = false;
          const curIdx = h.num === 1 ? shortcutState.startIdx : shortcutState.endIdx;
          const snapped = r.points[curIdx];
          if (snapped) mk.setLngLat([snapped.longitude, snapped.latitude]);
          if (shortcutState.sub !== 'pick') {
            refreshShortcutPreview();
          } else {
            renderEditorUi();
            renderMapGeometry();
          }
          setTimeout(() => { wasDragged = false; }, 120);
        });
        pin.addEventListener('click', (ev) => {
          ev.stopPropagation();
          if (wasDragged) return;
          shortcutState.activeHandle = h.num;
          renderEditorUi();
          renderMapGeometry();
        });
        activeDomMarkers.push(mk);
      });

      if (shortcutState.sub === 'alt' && isShortcutPreviewReady(r) && shortcutState.candidates.length > 1) {
        renderAltBadgeMarkers(shortcutState.candidates, shortcutState.selectedIdx, (idx) => {
          shortcutState.selectedIdx = idx;
          renderEditorUi();
          renderMapGeometry();
          showToast('Alternativ yol seçildi');
        });
      }

      if (shortcutState.sub === 'draw' || shortcutState.sub === 'alt') {
        shortcutState.viaPoints.forEach((vp, vIdx) => {
          const vPin = document.createElement('div');
          vPin.className = 'wp-pin via';
          vPin.textContent = String(vIdx + 1);
          const vMk = new maplibregl.Marker({ element: vPin, draggable: true })
            .setLngLat([vp.longitude, vp.latitude])
            .addTo(map);
          let dragged = false;
          let preDragVia = null;
          const origLat = vp.latitude;
          const origLon = vp.longitude;
          vMk.on('dragstart', () => {
            dragged = true;
            isDraggingShortcutPin = true;
            preDragVia = C.cloneJson(shortcutState.viaPoints);
          });
          vMk.on('drag', () => {
            const p = vMk.getLngLat();
            const temp = shortcutState.viaPoints.map((x, j) => (j === vIdx ? { latitude: p.lat, longitude: p.lng } : x));
            rubberBandShortcutLine(r, temp);
          });
          vMk.on('dragend', () => {
            isDraggingShortcutPin = false;
            const p = vMk.getLngLat();
            if (C.haversineMeters(origLat, origLon, p.lat, p.lng) > 0.3) {
              if (preDragVia) pushViaUndo(preDragVia);
              shortcutState.viaPoints[vIdx] = { latitude: p.lat, longitude: p.lng };
              refreshShortcutPreview();
            } else {
              updateLineSourceOnly(r);
            }
            setTimeout(() => { dragged = false; }, 120);
          });
          vPin.addEventListener('click', (ev) => {
            ev.stopPropagation();
            if (dragged) return;
            pushViaUndo();
            shortcutState.viaPoints.splice(vIdx, 1);
            renderMapGeometry();
            refreshShortcutPreview();
          });
          activeDomMarkers.push(vMk);
        });

        if (shortcutState.sub === 'alt' && isShortcutPreviewReady(r)) {
          const selCand = shortcutState.candidates[shortcutState.selectedIdx];
          if (selCand && selCand.coords && selCand.coords.length >= 2) {
            const wps = [r.points[sIdx], ...shortcutState.viaPoints, r.points[eIdx]];
            const mids = computeReshapeMidpoints(selCand.coords, wps);
            mids.forEach((m) => {
              const rPin = document.createElement('div');
              rPin.className = 'wp-pin reshape';
              rPin.textContent = '+';
              const rMk = new maplibregl.Marker({ element: rPin, draggable: true })
                .setLngLat([m.coord.longitude, m.coord.latitude])
                .addTo(map);
              let dragged = false;
              let preDragVia = null;
              rMk.on('dragstart', () => {
                dragged = true;
                isDraggingShortcutPin = true;
                preDragVia = C.cloneJson(shortcutState.viaPoints);
              });
              rMk.on('drag', () => {
                const p = rMk.getLngLat();
                const temp = [...shortcutState.viaPoints];
                temp.splice(m.insertAt, 0, { latitude: p.lat, longitude: p.lng });
                rubberBandShortcutLine(r, temp);
              });
              rMk.on('dragend', () => {
                isDraggingShortcutPin = false;
                const p = rMk.getLngLat();
                if (C.haversineMeters(m.coord.latitude, m.coord.longitude, p.lat, p.lng) > 0.3) {
                  if (preDragVia) pushViaUndo(preDragVia);
                  shortcutState.viaPoints.splice(m.insertAt, 0, { latitude: p.lat, longitude: p.lng });
                  refreshShortcutPreview();
                } else {
                  updateLineSourceOnly(r);
                }
                setTimeout(() => { dragged = false; }, 120);
              });
              rPin.addEventListener('click', (ev) => {
                ev.stopPropagation();
                if (dragged) return;
                pushViaUndo();
                shortcutState.viaPoints.splice(m.insertAt, 0, { latitude: m.coord.latitude, longitude: m.coord.longitude });
                renderMapGeometry();
                refreshShortcutPreview();
                showToast('Nöqtə əlavə olundu — başqa küçəyə sürükləyin');
              });
              activeDomMarkers.push(rMk);
            });
          }
        }
      }
      return;
    }

    if (editMode === 'vertex' && selectedVertexIdx >= 0 && r.points[selectedVertexIdx]) {
      const pt = r.points[selectedVertexIdx];
      const dragEl = document.createElement('div');
      dragEl.className = 'vtx-drag-pin';
      selectedVertexDragMarker = new maplibregl.Marker({ element: dragEl, draggable: true })
        .setLngLat([pt.longitude, pt.latitude])
        .addTo(map);

      let vtxPreSnap = null;
      let vtxLat0 = pt.latitude;
      let vtxLon0 = pt.longitude;
      selectedVertexDragMarker.on('dragstart', () => {
        vtxPreSnap = C.cloneJson(r);
        vtxLat0 = r.points[selectedVertexIdx].latitude;
        vtxLon0 = r.points[selectedVertexIdx].longitude;
      });
      selectedVertexDragMarker.on('drag', () => {
        const pos = selectedVertexDragMarker.getLngLat();
        r.points[selectedVertexIdx].latitude = pos.lat;
        r.points[selectedVertexIdx].longitude = pos.lng;
        updateLineSourceOnly(r);
      });
      selectedVertexDragMarker.on('dragend', () => {
        const pos = selectedVertexDragMarker.getLngLat();
        if (C.haversineMeters(vtxLat0, vtxLon0, pos.lat, pos.lng) > 0.3) {
          if (vtxPreSnap) pushUndo(vtxPreSnap, r.id);
          r.points[selectedVertexIdx].latitude = pos.lat;
          r.points[selectedVertexIdx].longitude = pos.lng;
          r._waypoints = null;
          C.syncRouteEndpoints(r);
          schedulePersist();
          renderEditorStats();
        } else {
          r.points[selectedVertexIdx].latitude = vtxLat0;
          r.points[selectedVertexIdx].longitude = vtxLon0;
          updateLineSourceOnly(r);
        }
        updateVertexGpuLayers(r);
        updateUndoButton();
      });
      dragEl.addEventListener('click', (ev) => {
        ev.stopPropagation();
        openVertexModal(selectedVertexIdx);
      });
    }
  }

  // --- Playback Simulation ---
  function updatePlaybackUi() {
    const bar = el('playbackBar');
    const playBtn = el('btnCardPlay');
    if (!playback.active) {
      bar.style.display = 'none';
      playBtn.classList.remove('btn-primary');
      return;
    }
    bar.style.display = 'flex';
    playBtn.classList.add('btn-primary');
    el('icoPlayToggle').innerHTML = playback.playing ? SVG.pausePaths : SVG.playPaths;
    el('btnPlaySpeed').textContent = PLAY_SPEEDS[playback.speedIdx] + 'x';
    const pct = playback.totalDist > 0
      ? Math.round((playback.dist / playback.totalDist) * 1000)
      : 0;
    el('playSlider').value = String(Math.max(0, Math.min(1000, pct)));
  }

  function placePlaybackMarkerAtDist(r, targetDist) {
    if (!map || !r || !r.points || r.points.length < 2 || !playback.cumDists) return;
    const pos = C.sampleAtDistance(r.points, playback.cumDists, targetDist);
    if (!playback.marker) {
      const pEl = document.createElement('div');
      pEl.className = 'play-pin';
      playback.marker = new maplibregl.Marker({ element: pEl })
        .setLngLat([pos.longitude, pos.latitude])
        .addTo(map);
    } else {
      playback.marker.setLngLat([pos.longitude, pos.latitude]);
    }
  }

  function stopPlayback() {
    if (playback.rafId) {
      cancelAnimationFrame(playback.rafId);
      playback.rafId = 0;
    }
    if (playback.marker) {
      playback.marker.remove();
      playback.marker = null;
    }
    playback.active = false;
    playback.playing = false;
    playback.routeId = null;
    playback.cumDists = null;
    playback.totalDist = 0;
    playback.dist = 0;
    playback.lastTs = 0;
    updatePlaybackUi();
  }

  function tickPlayback(ts) {
    if (!playback.active || !playback.playing) {
      playback.rafId = 0;
      return;
    }
    const r = getSelectedRoute();
    if (!r || r.id !== playback.routeId || !r.points || r.points.length < 2) {
      stopPlayback();
      return;
    }
    if (!playback.lastTs) playback.lastTs = ts;
    const dt = Math.min(0.12, Math.max(0, (ts - playback.lastTs) / 1000));
    playback.lastTs = ts;

    const kmh = Number(workspace.settings.working_speed) || 30;
    const step = ((kmh * 1000) / 3600) * PLAY_SPEEDS[playback.speedIdx] * dt;
    playback.dist += step;

    if (playback.dist >= playback.totalDist) {
      playback.dist = playback.totalDist;
      placePlaybackMarkerAtDist(r, playback.dist);
      playback.playing = false;
      playback.rafId = 0;
      updatePlaybackUi();
      return;
    }
    placePlaybackMarkerAtDist(r, playback.dist);
    const pct = playback.totalDist > 0 ? Math.round((playback.dist / playback.totalDist) * 1000) : 0;
    el('playSlider').value = String(pct);
    playback.rafId = requestAnimationFrame(tickPlayback);
  }

  function startOrTogglePlayback() {
    const r = getSelectedRoute();
    if (!r || !r.points || r.points.length < 2) {
      showToast('Simulyasiya üçün ən azı 2 nöqtə lazımdır');
      return;
    }
    if (playback.active && playback.routeId === r.id) {
      stopPlayback();
      return;
    }
    stopPlayback();
    const cumDists = C.buildCumulativeDistances(r.points);
    const total = cumDists[cumDists.length - 1] || 0;
    if (total <= 0) {
      showToast('Marşrut məsafəsi 0 m-dir');
      return;
    }
    if (appState.ui.cardCollapsed) {
      appState.ui.cardCollapsed = false;
      el('mapRouteCard').classList.remove('collapsed');
      schedulePersist();
    }
    playback.active = true;
    playback.playing = true;
    playback.routeId = r.id;
    playback.cumDists = cumDists;
    playback.totalDist = total;
    playback.dist = 0;
    playback.lastTs = 0;
    placePlaybackMarkerAtDist(r, 0);
    updatePlaybackUi();
    playback.rafId = requestAnimationFrame(tickPlayback);
  }

  // --- Optimal Route Preview & External Navigation ---
  function renderOptPreviewPanel() {
    const panel = el('optRoutePanel');
    if (!optPreview.active) {
      panel.style.display = 'none';
      return;
    }
    panel.style.display = 'block';
    el('mapRouteCard').style.display = 'none';

    el('btnOptStratOrder').style.display = optPreview.waypoints.length >= 3 ? 'inline-flex' : 'none';
    document.querySelectorAll('#optStrategyBar [data-optstrat]').forEach((btn) => {
      btn.classList.toggle('active', btn.dataset.optstrat === optPreview.strategy);
    });

    const candBar = el('optCandidatesBar');
    if (optPreview.loading) {
      el('optPanelSub').textContent = 'Alternativ və optimal yollar hesablanır...';
      candBar.innerHTML = '';
      el('btnOptApply').disabled = true;
      return;
    }

    if (!optPreview.candidates.length) {
      el('optPanelSub').textContent = 'Bu rejim üçün yol tapılmadı';
      candBar.innerHTML = '';
      el('btnOptApply').disabled = true;
      return;
    }

    const activeCand = optPreview.candidates[optPreview.selectedIdx] || optPreview.candidates[0];
    const srcTag = activeCand.sourceName || 'OSRM';
    const durStr = activeCand.durationSec > 0 ? ` · ~${C.formatDuration(activeCand.durationSec)}` : '';
    el('optPanelSub').textContent = `${srcTag}: ${C.formatDistance(activeCand.distanceMeters)}${durStr}`;
    el('btnOptApply').disabled = false;

    candBar.innerHTML = optPreview.candidates.map((c, idx) => {
      const sel = idx === optPreview.selectedIdx ? 'active' : '';
      const tm = c.durationSec > 0 ? ` · ~${C.formatDuration(c.durationSec)}` : '';
      return `<button class="chip-btn ${sel}" data-optcand="${idx}">${escapeHtml(c.label)} (${C.formatDistance(c.distanceMeters)}${tm})</button>`;
    }).join('');

    candBar.querySelectorAll('[data-optcand]').forEach((btn) => {
      btn.addEventListener('click', () => {
        optPreview.selectedIdx = Number(btn.dataset.optcand) || 0;
        renderOptPreviewPanel();
        renderMapGeometry();
      });
    });
  }

  async function loadOptStrategy(strategy) {
    const r = getSelectedRoute();
    if (!r || !optPreview.active) return;
    optPreview.strategy = strategy || 'fastest';
    optPreview.loading = true;
    optPreview.candidates = [];
    optPreview.selectedIdx = 0;
    const seq = ++optPreview.reqSeq;
    renderOptPreviewPanel();

    try {
      const cands = await computeOptimalCandidates(
        optPreview.waypoints,
        routingProfile === 'straight' ? 'car' : routingProfile,
        optPreview.strategy,
        true
      );
      if (!optPreview.active || seq !== optPreview.reqSeq) return;
      optPreview.candidates = cands;
      optPreview.selectedIdx = 0;
    } catch (e) {
      if (!optPreview.active || seq !== optPreview.reqSeq) return;
      showToast(e.message || 'Alternativ yollar hesablanmadı');
    } finally {
      if (optPreview.active && seq === optPreview.reqSeq) {
        optPreview.loading = false;
        renderOptPreviewPanel();
        renderMapGeometry();
        if (map && mapLoaded && optPreview.candidates.length > 0) {
          const bounds = new maplibregl.LngLatBounds();
          optPreview.candidates.forEach((c) => c.coords.forEach((p) => bounds.extend([p.longitude, p.latitude])));
          map.fitBounds(bounds, {
            padding: { top: 90, bottom: 235, left: 45, right: 65 },
            duration: 380,
            maxZoom: 17,
          });
        }
      }
    }
  }

  function openOptPreview() {
    const r = getSelectedRoute();
    if (!r || !r.points || r.points.length < 2) {
      showToast('Ən azı 2 nöqtəli marşrut seçin');
      return;
    }
    stopPlayback();
    const wps = C.deriveWaypointsFromRoute(r, 14);
    if (wps.length < 2) {
      showToast('Kifayət qədər dayancaq nöqtəsi yoxdur');
      return;
    }
    optPreview.active = true;
    optPreview.routeId = r.id;
    optPreview.waypoints = wps;
    optPreview.strategy = 'fastest';
    optPreview.candidates = [];
    optPreview.selectedIdx = 0;
    closeModal('toolsModal');
    renderOptPreviewPanel();
    loadOptStrategy('fastest');
  }

  function closeOptPreview(restoreRender) {
    if (!optPreview.active) return;
    optPreview.active = false;
    optPreview.loading = false;
    optPreview.candidates = [];
    optPreview.reqSeq++;
    el('optRoutePanel').style.display = 'none';
    if (restoreRender) {
      renderMapViewCard();
      renderMapGeometry();
    }
  }

  function openExternalUrlBridge(url) {
    if (hasBridge && typeof window.AndroidBridge.openExternalUrl === 'function') {
      window.AndroidBridge.openExternalUrl(url);
      return;
    }
    window.open(url, '_blank');
  }

  function launchInExternalNav(appTarget) {
    const r = getSelectedRoute();
    if (!r || !r.points || r.points.length === 0) {
      showToast('Keçid üçün marşrut seçin');
      return;
    }
    const pts = r.points;
    const start = pts[0];
    const end = pts[pts.length - 1];
    if (appTarget === 'waze') {
      const fromPart = pts.length > 1 ? `&from=${start.latitude.toFixed(6)},${start.longitude.toFixed(6)}` : '';
      const url = `https://waze.com/ul?ll=${end.latitude.toFixed(6)},${end.longitude.toFixed(6)}${fromPart}&navigate=yes`;
      closeModal('toolsModal');
      openExternalUrlBridge(url);
      return;
    }
    const wps = C.deriveWaypointsFromRoute(r, 10);
    const mids = wps.slice(1, -1).slice(0, 8);
    const modeMap = { car: 'driving', foot: 'walking', bike: 'bicycling' };
    const travelmode = modeMap[routingProfile] || 'driving';
    let url = `https://www.google.com/maps/dir/?api=1&origin=${start.latitude.toFixed(6)},${start.longitude.toFixed(6)}&destination=${end.latitude.toFixed(6)},${end.longitude.toFixed(6)}&travelmode=${travelmode}`;
    if (mids.length > 0) {
      const wpStr = mids.map((m) => `${m.latitude.toFixed(6)},${m.longitude.toFixed(6)}`).join('|');
      url += `&waypoints=${encodeURIComponent(wpStr)}`;
    }
    closeModal('toolsModal');
    openExternalUrlBridge(url);
  }

  // --- UI Renderers ---
  function renderMapViewCard() {
    const r = getSelectedRoute();
    const badge = el('navRoutesBadge');
    if (workspace.routes.length > 0) {
      badge.textContent = String(workspace.routes.length);
      badge.style.display = 'flex';
    } else {
      badge.style.display = 'none';
    }

    const hasPoints = Boolean(r && r.points && r.points.length > 0);
    el('btnFit').style.display = hasPoints ? 'inline-flex' : 'none';

    if (!r) {
      stopPlayback();
      closeOptPreview(false);
      el('mapRouteCard').style.display = 'none';
      updateUndoButton();
      return;
    }

    if (optPreview.active) {
      if (optPreview.routeId !== r.id) {
        closeOptPreview(false);
      } else {
        renderOptPreviewPanel();
        return;
      }
    }

    el('mapRouteCard').style.display = 'block';
    el('mapRouteCard').classList.toggle('collapsed', Boolean(appState.ui.cardCollapsed));
    updateUndoButton();

    el('cardRouteName').textContent = r.name;

    const dist = C.routeDistanceMeters(r.points);
    const speed = Number(workspace.settings.working_speed) || 30;
    const secs = dist > 0 ? (dist / (speed * 1000 / 3600)) : 0;
    el('cardRouteMeta').textContent = `${C.formatDistance(dist)} · ${r.points.length} nöqtə · ~${C.formatDuration(secs)}`;

    el('btnCardPlay').style.display = r.points.length >= 2 ? 'inline-flex' : 'none';
    if (playback.active && (playback.routeId !== r.id || r.points.length < 2)) {
      stopPlayback();
    } else {
      updatePlaybackUi();
    }
  }

  function renderEditorStats() {
    const r = getSelectedRoute();
    if (!r) return;
    el('editorRouteName').textContent = r.name;
    const dist = C.routeDistanceMeters(r.points);
    el('editorRouteStats').textContent = `${C.formatDistance(dist)} · ${r.points.length} nöqtə`;
  }

  function renderEditorHint() {
    const h = el('editorHint');
    if (isBusyRouting) {
      h.textContent = 'Yol hesablanır...';
      return;
    }
    if (editMode === 'route') {
      const pNames = { car: 'Maşın', foot: 'Piyada', bike: 'Velosiped', straight: 'Düz xətt' };
      h.textContent = `Xəritəyə toxunun: nöqtələr "${pNames[routingProfile]}" ilə birləşəcək. Pini sürükləyin və ya silmək üçün toxunun.`;
    } else if (editMode === 'shortcut') {
      if (shortcutState.sub === 'pick') {
        h.textContent = '1 və 2 pinlərini sürükləyin, xəttə toxunun və ya aşağıdakı sürgü ilə narıncı hissəni seçin.';
      } else if (shortcutState.sub === 'draw') {
        h.textContent = 'Öz qısa yolunuz üçün xəritəyə ara nöqtələr toxunun (1-dən 2-yə çəkilir), sonra "Tətbiq et" basın.';
      } else {
        h.textContent = 'Mavi yola/düyməyə toxunub alternativ seçin və ya "+" nöqtəsini başqa küçəyə dartın.';
      }
    } else if (selectedVertexIdx >= 0) {
      h.textContent = `Qırmızı nöqtə #${selectedVertexIdx + 1} seçilib: sürükləyin və ya təkrar toxunaraq koordinat/gözləməni dəyişin.`;
    } else {
      h.textContent = 'Mövcud nöqtəyə toxunun (seçin/sürükləyin), "+" ilə araya artırın və ya boş yerə toxunaraq sona əlavə edin.';
    }
  }

  function renderEditorUi() {
    renderEditorStats();
    renderEditorHint();
    updateUndoButton();

    document.body.classList.toggle('is-shortcut', editorActive && editMode === 'shortcut');
    document.querySelectorAll('.ed-mode-btn').forEach((btn) => {
      btn.classList.toggle('active', btn.dataset.edmode === editMode);
    });

    const scSeg = el('editorShortcutSeg');
    scSeg.style.display = editMode === 'shortcut' ? 'grid' : 'none';
    scSeg.querySelectorAll('[data-scsub]').forEach((btn) => {
      btn.classList.toggle('active', btn.dataset.scsub === shortcutState.sub);
    });

    const bar = el('editorSubControls');
    const altCandsEl = el('shortcutAltCands');
    const r = getSelectedRoute();
    renderShortcutFooter(r);
    syncShortcutSliderDom(r);
    requestAnimationFrame(syncEditorLayoutMetrics);

    if (editMode === 'shortcut') {
      bar.style.display = 'flex';
      if (shortcutState.sub === 'pick') {
        altCandsEl.style.display = 'none';
        const len = r && r.points ? r.points.length : 0;
        const { sIdx, eIdx } = getClampedShortcutSpan(r);
        bar.innerHTML = `
          <button class="chip-btn ${shortcutState.activeHandle === 1 ? 'active' : ''}" id="btnScHandle1">1-ci nöqtə (#${sIdx + 1})</button>
          <button class="chip-btn ${shortcutState.activeHandle === 2 ? 'active' : ''}" id="btnScHandle2">2-ci nöqtə (#${eIdx + 1})</button>
          <button class="chip-btn" id="btnScFullSpan">Tam yol (A->B)</button>
        `;
        el('btnScHandle1').addEventListener('click', () => {
          shortcutState.activeHandle = 1;
          renderEditorUi();
          renderMapGeometry();
        });
        el('btnScHandle2').addEventListener('click', () => {
          shortcutState.activeHandle = 2;
          renderEditorUi();
          renderMapGeometry();
        });
        el('btnScFullSpan').addEventListener('click', () => {
          if (len >= 2) {
            shortcutState.startIdx = 0;
            shortcutState.endIdx = len - 1;
            renderEditorUi();
            renderMapGeometry();
          }
        });
      } else if (shortcutState.sub === 'draw') {
        altCandsEl.style.display = 'none';
        const profiles = [
          { id: 'car', icon: SVG.car, label: 'Maşın' },
          { id: 'foot', icon: SVG.foot, label: 'Piyada' },
          { id: 'bike', icon: SVG.bike, label: 'Velosiped' },
          { id: 'straight', icon: SVG.straight, label: 'Düz xətt' },
        ];
        bar.innerHTML = profiles.map((p) =>
          `<button class="chip-btn ${shortcutState.profile === p.id ? 'active' : ''}" data-scprof="${p.id}">${p.icon}${p.label}</button>`
        ).join('') + (shortcutState.viaPoints.length
          ? `<button class="chip-btn danger" id="btnScPopVia">Son nöqtə (${shortcutState.viaPoints.length}) sil</button><button class="chip-btn" id="btnScClearVia">Sıfırla</button>`
          : '');
        bar.querySelectorAll('[data-scprof]').forEach((btn) => {
          btn.addEventListener('click', () => {
            shortcutState.profile = btn.dataset.scprof;
            refreshShortcutPreview();
          });
        });
        if (shortcutState.viaPoints.length) {
          el('btnScPopVia').addEventListener('click', () => {
            pushViaUndo();
            shortcutState.viaPoints.pop();
            renderMapGeometry();
            refreshShortcutPreview();
          });
          el('btnScClearVia').addEventListener('click', () => {
            pushViaUndo();
            shortcutState.viaPoints = [];
            renderMapGeometry();
            refreshShortcutPreview();
          });
        }
      } else {
        const strats = [
          { id: 'shortest', label: 'Ən qısa' },
          { id: 'fastest', label: 'Ən sürətli' },
          { id: 'no_highways', label: 'Magistralsız' },
        ];
        const altProf = shortcutState.profile === 'straight' ? 'car' : shortcutState.profile;
        const profCycle = { car: 'Maşın', foot: 'Piyada', bike: 'Velosiped' };
        const clearBtn = shortcutState.viaPoints.length
          ? `<button class="chip-btn danger" id="btnScClearAltVia">Dartma (${shortcutState.viaPoints.length}) sıfırla</button>`
          : '';
        bar.innerHTML = strats.map((s) =>
          `<button class="chip-btn ${shortcutState.strategy === s.id ? 'active' : ''}" data-scstrat="${s.id}">${s.label}</button>`
        ).join('') + `<button class="chip-btn" id="btnScAltProf">${SVG[altProf]}${profCycle[altProf]}</button>` + clearBtn;

        bar.querySelectorAll('[data-scstrat]').forEach((btn) => {
          btn.addEventListener('click', () => {
            shortcutState.strategy = btn.dataset.scstrat;
            refreshShortcutPreview();
          });
        });
        el('btnScAltProf').addEventListener('click', () => {
          const order = ['car', 'foot', 'bike'];
          const next = order[(order.indexOf(altProf) + 1) % order.length];
          shortcutState.profile = next;
          refreshShortcutPreview();
        });
        if (shortcutState.viaPoints.length) {
          el('btnScClearAltVia').addEventListener('click', () => {
            pushViaUndo();
            shortcutState.viaPoints = [];
            renderMapGeometry();
            refreshShortcutPreview();
          });
        }

        altCandsEl.style.display = 'flex';
        if (shortcutState.loading) {
          altCandsEl.innerHTML = '<span class="shortcut-delta">Alternativlər axtarılır...</span>';
        } else if (shortcutState.candidates.length) {
          altCandsEl.innerHTML = shortcutState.candidates.map((c, idx) =>
            `<button class="chip-btn ${idx === shortcutState.selectedIdx ? 'active' : ''}" data-sccand="${idx}">${escapeHtml(c.label)} · ${C.formatDistance(c.distanceMeters)}</button>`
          ).join('');
          altCandsEl.querySelectorAll('[data-sccand]').forEach((btn) => {
            btn.addEventListener('click', () => {
              shortcutState.selectedIdx = Number(btn.dataset.sccand) || 0;
              renderEditorUi();
              renderMapGeometry();
            });
          });
        } else {
          altCandsEl.innerHTML = '<span class="shortcut-delta">Alternativ tapılmadı</span>';
        }
      }
      return;
    }

    altCandsEl.style.display = 'none';

    if (editMode === 'route') {
      bar.style.display = 'flex';
      const profiles = [
        { id: 'car', icon: SVG.car, label: 'Maşın' },
        { id: 'foot', icon: SVG.foot, label: 'Piyada' },
        { id: 'bike', icon: SVG.bike, label: 'Velosiped' },
        { id: 'straight', icon: SVG.straight, label: 'Düz xətt' },
      ];
      bar.innerHTML = profiles.map((p) =>
        `<button class="chip-btn ${routingProfile === p.id ? 'active' : ''}" data-prof="${p.id}">${p.icon}${p.label}</button>`
      ).join('') + `<button class="chip-btn danger" id="btnClearPoints">${SVG.trash}Hamısını sil</button>`;

      bar.querySelectorAll('[data-prof]').forEach((btn) => {
        btn.addEventListener('click', () => {
          routingProfile = btn.dataset.prof;
          renderEditorUi();
        });
      });
      el('btnClearPoints').addEventListener('click', () => {
        if (!r || !r.points.length) return;
        openConfirmModal('Nöqtələri təmizlə', 'Bu marşrutun bütün nöqtələri silinsin?', () => {
          pushUndo();
          r.points = [];
          r._waypoints = [];
          schedulePersist();
          renderAll(false);
        });
      });
    } else {
      const hasSel = Boolean(r && selectedVertexIdx >= 0 && r.points[selectedVertexIdx]);
      if (hasSel) {
        bar.style.display = 'flex';
        bar.innerHTML = `
          <button class="chip-btn active" id="btnEditSelVtx">${SVG.edit}Nöqtə #${selectedVertexIdx + 1} Redaktə</button>
          <button class="chip-btn" id="btnAddAfterSel">${SVG.plus}Sonraya +</button>
          <button class="chip-btn danger" id="btnDelSelVtx">${SVG.trash}Sil</button>
          <button class="chip-btn" id="btnDeselectVtx">Ləğv et</button>
        `;
        el('btnEditSelVtx').addEventListener('click', () => openVertexModal(selectedVertexIdx));
        el('btnAddAfterSel').addEventListener('click', () => insertAfterVertex(selectedVertexIdx));
        el('btnDelSelVtx').addEventListener('click', () => deleteVertexAt(selectedVertexIdx));
        el('btnDeselectVtx').addEventListener('click', () => {
          selectedVertexIdx = -1;
          renderEditorUi();
          renderMapGeometry();
        });
      } else {
        bar.innerHTML = '';
        bar.style.display = 'none';
      }
    }
  }

  function getFilteredRoutes() {
    const q = (el('routesSearchInput').value || '').trim().toLowerCase();
    return workspace.routes.filter((r) => !q || r.name.toLowerCase().includes(q));
  }

  function renderRoutesPage() {
    el('activeProfileName').textContent = workspace.name || 'Əsas Profil';
    el('activeProfileFile').textContent = workspace.lastBakName || suggestedBakFilename(workspace.name);
    el('routesPageSub').textContent = `${workspace.routes.length} marşrut`;

    const validIds = new Set(workspace.routes.map((r) => r.id));
    Array.from(selectedBatchIds).forEach((id) => {
      if (!validIds.has(id)) selectedBatchIds.delete(id);
    });
    if (!workspace.routes.length) batchMode = false;

    el('btnPageBatch').style.display = workspace.routes.length > 0 ? 'inline-flex' : 'none';
    el('btnPageBatch').classList.toggle('active', batchMode);
    el('batchActionBar').style.display = batchMode ? 'flex' : 'none';
    el('batchCountLabel').textContent = `${selectedBatchIds.size} seçilib`;

    const container = el('routesListContainer');
    const filtered = getFilteredRoutes();

    if (!workspace.routes.length) {
      container.innerHTML = `
        <div class="settings-card" style="padding:20px 16px">
          <div class="card-title">Hələ marşrut yoxdur</div>
          <div class="muted-note" style="margin-bottom:4px">Yeni marşrut yaradın (AI və ya əl ilə) və ya cihazdakı <code>.bak</code> / GPX faylını açın.</div>
          <div class="action-list">
            <button id="btnEmptyNew" class="action-row primary">
              <span class="action-ico">${SVG.plus}</span>
              <span class="action-body">
                <span class="action-title">Yeni marşrut yarat (AI / Xəritə)</span>
                <span class="action-sub">Gemini AI planlayıcısı və ya əl ilə çəkmək</span>
              </span>
            </button>
            <button id="btnEmptyImport" class="action-row">
              <span class="action-ico">${SVG.map}</span>
              <span class="action-body">
                <span class="action-title">.bak / GPX / GeoJSON faylı aç</span>
                <span class="action-sub">Fake Location backup fayllarını yüklə</span>
              </span>
            </button>
          </div>
        </div>`;
      el('btnEmptyNew').addEventListener('click', openDrawEntry);
      el('btnEmptyImport').addEventListener('click', triggerImportPicker);
      return;
    }

    if (!filtered.length) {
      container.innerHTML = `
        <div class="settings-card" style="text-align:center;padding:24px">
          <div class="card-title">Nəticə tapılmadı</div>
          <div class="muted-note">Başqa ad ilə axtarın.</div>
        </div>`;
      return;
    }

    container.innerHTML = filtered.map((r) => {
      const isSelected = r.id === workspace.selectedRouteId;
      const isChecked = selectedBatchIds.has(r.id);
      const rawDist = C.routeDistanceMeters(r.points);
      const dist = C.formatDistance(rawDist);
      const speed = Number(workspace.settings.working_speed) || 30;
      const secs = rawDist > 0 ? (rawDist / (speed * 1000 / 3600)) : 0;
      return `
        <div class="route-card ${isSelected ? 'selected' : ''}" data-rid="${r.id}">
          <div class="route-card-top">
            <div style="display:flex;align-items:center;gap:10px;min-width:0;flex:1">
              ${batchMode ? `<input type="checkbox" class="route-check" ${isChecked ? 'checked' : ''} />` : ''}
              <div class="route-card-name">${escapeHtml(r.name)}</div>
            </div>
          </div>
          <div class="route-card-meta">
            <span class="meta-item">${SVG.ruler}${dist}</span>
            <span class="meta-item">${SVG.pin}${r.points.length} nöqtə</span>
            <span class="meta-item">~${C.formatDuration(secs)}</span>
          </div>
          ${batchMode ? '' : `
          <div class="route-card-btns">
            <button class="mini-btn primary" data-act="edit" data-rid="${r.id}">${SVG.edit}Redaktə</button>
            <button class="mini-btn danger" data-act="del" data-rid="${r.id}">${SVG.trash}Sil</button>
          </div>`}
        </div>
      `;
    }).join('');

    container.querySelectorAll('.route-card').forEach((card) => {
      card.addEventListener('click', (ev) => {
        const rid = card.dataset.rid;
        if (batchMode) {
          if (selectedBatchIds.has(rid)) selectedBatchIds.delete(rid);
          else selectedBatchIds.add(rid);
          renderRoutesPage();
          return;
        }
        const btn = ev.target.closest('button[data-act]');
        if (btn) {
          ev.stopPropagation();
          handleCardAction(btn.dataset.act, rid);
          return;
        }
        selectRoute(rid, false);
        openMapView(true);
      });
    });
  }

  function handleCardAction(act, rid) {
    const idx = workspace.routes.findIndex((r) => r.id === rid);
    if (idx === -1) return;
    if (act === 'edit') {
      selectRoute(rid, false);
      enterEditor('route', true);
    } else if (act === 'del') {
      openConfirmModal('Marşrutu sil', `"${workspace.routes[idx].name}" silinsin?`, () => {
        stopPlayback();
        workspace.routes.splice(idx, 1);
        if (workspace.activeRouteId === rid) {
          workspace.activeRouteId = workspace.routes[0] ? workspace.routes[0].id : null;
        }
        if (workspace.selectedRouteId === rid) {
          workspace.selectedRouteId = workspace.routes[0] ? workspace.routes[0].id : null;
        }
        schedulePersist();
        renderAll(activeTab === 'map');
      });
    }
  }

  function switchSettingsSubTab(sub) {
    const isPrefs = sub === 'settings';
    el('btnTabFile').classList.toggle('active', !isPrefs);
    el('btnTabSettings').classList.toggle('active', isPrefs);
    const fPane = el('settingsPaneFile');
    const pPane = el('settingsPanePrefs');
    fPane.classList.toggle('active', !isPrefs);
    pPane.classList.toggle('active', isPrefs);
    (isPrefs ? pPane : fPane).scrollTop = 0;
  }

  function saveFakeLocationSettings() {
    workspace.settings.working_speed = Math.max(0.5, Number(el('setSpeed').value) || 30.0);
    workspace.settings.mock_stride_frequency = Math.max(0.1, Number(el('setStride').value) || 2.5);
    workspace.settings.mock_repeat_count = Math.trunc(Number(el('setRepeatCount').value));
    if (!Number.isFinite(workspace.settings.mock_repeat_count)) workspace.settings.mock_repeat_count = -1;
    workspace.settings.mock_repeat_interval = Math.max(0, Math.trunc(Number(el('setRepeatInterval').value) || 0));
    workspace.settings.mock_floating_speed = el('setFloatingSpeed').checked;
    workspace.settings.is_mock_step = el('setMockStep').checked;
    schedulePersist();
    renderMapViewCard();
  }

  function refreshSettingsPage() {
    el('settingsFileMeta').textContent = `${workspace.name} · ${workspace.lastBakName || 'data.bak'} · ${workspace.routes.length} marşrut`;

    const owBtn = el('btnPageOverwriteBak');
    if (workspace.lastBakUri && hasBridge && workspace.routes.length > 0) {
      owBtn.style.display = 'flex';
      el('overwriteBakSub').textContent = workspace.lastBakName || 'data.bak';
    } else {
      owBtn.style.display = 'none';
    }

    el('setMapProvider').value = PROVIDER_LABELS[appState.ui.provider] ? appState.ui.provider : 'google';
    el('setGeminiKey').value = appState.ui.geminiKey || '';
    const gModel = appState.ui.geminiModel || 'auto';
    ensureGeminiModelOption(gModel);
    el('setGeminiModel').value = gModel;
    el('setRouteEngine').value = appState.ui.routeEngine || 'auto';
    el('setGoogleRoutesKey').value = appState.ui.googleRoutesKey || '';
    const s = workspace.settings;
    el('setSpeed').value = s.working_speed;
    el('setStride').value = s.mock_stride_frequency;
    el('setRepeatCount').value = s.mock_repeat_count;
    el('setRepeatInterval').value = s.mock_repeat_interval;
    el('setFloatingSpeed').checked = Boolean(s.mock_floating_speed);
    el('setMockStep').checked = Boolean(s.is_mock_step);
    const h = workspace.header || {};
    el('headerInfoNote').textContent = `Fayl başlığı: ${h.AppPackageName || 'com.lerist.fakelocation'} v${h.AppVersionName || '1.5.2'} (Format ${h.Version || '1.1'})`;
  }

  function escapeHtml(s) {
    return String(s || '')
      .replace(/&/g, '&amp;')
      .replace(/</g, '&lt;')
      .replace(/>/g, '&gt;')
      .replace(/"/g, '&quot;');
  }

  function selectRoute(rid, fit) {
    workspace.selectedRouteId = rid;
    workspace.activeRouteId = rid;
    selectedVertexIdx = -1;
    schedulePersist();
    renderAll(fit);
  }

  function fitSelectedRoute() {
    if (!map || !mapLoaded) {
      pendingFitAfterLoad = true;
      return;
    }
    const r = getSelectedRoute();
    if (!r || !r.points || r.points.length === 0) return;
    if (r.points.length === 1) {
      map.easeTo({ center: [r.points[0].longitude, r.points[0].latitude], zoom: 16, duration: 350 });
      return;
    }
    const bounds = new maplibregl.LngLatBounds();
    r.points.forEach((p) => bounds.extend([p.longitude, p.latitude]));
    const activePanel = editorActive
      ? el('editorDock')
      : (optPreview.active ? el('optRoutePanel') : el('mapRouteCard'));
    const rectH = activePanel && activePanel.getBoundingClientRect ? activePanel.getBoundingClientRect().height : 0;
    const bottomPad = rectH > 0
      ? Math.round(rectH + 28)
      : (editorActive ? (editMode === 'shortcut' ? 295 : 170) : 155);
    map.fitBounds(bounds, {
      padding: { top: 90, bottom: bottomPad, left: 45, right: 65 },
      duration: 420,
      maxZoom: 17,
    });
  }

  function renderAll(shouldFit) {
    renderMapViewCard();
    if (editorActive) renderEditorUi();
    if (activeTab === 'routes') renderRoutesPage();
    if (activeTab === 'settings') refreshSettingsPage();
    renderMapGeometry();
    if (shouldFit && activeTab === 'map') fitSelectedRoute();
  }

  // --- In-app Prompt / Confirm Modals ---
  let pendingPromptCb = null;
  let pendingConfirmCb = null;

  function openPromptModal(title, label, defaultValue, okText, cb) {
    el('promptTitle').textContent = title || 'Daxil edin';
    el('promptLabel').textContent = label || '';
    el('promptInput').value = defaultValue || '';
    el('btnPromptOk').textContent = okText || 'Təsdiq';
    pendingPromptCb = cb;
    openModal('promptModal');
    setTimeout(() => {
      el('promptInput').focus();
      el('promptInput').select();
    }, 60);
  }

  function openConfirmModal(title, message, cb) {
    el('confirmTitle').textContent = title || 'Təsdiq';
    el('confirmMessage').textContent = message || '';
    pendingConfirmCb = cb;
    openModal('confirmModal');
  }

  function createNewRouteFlow() {
    const num = workspace.routes.length + 1;
    openPromptModal('Yeni marşrut', 'Marşrutun adı', `Marşrut ${num}`, 'Yarat', (val) => {
      const r = C.createEmptyRoute(val.trim() || `Marşrut ${num}`, []);
      workspace.routes.unshift(r);
      workspace.selectedRouteId = r.id;
      workspace.activeRouteId = r.id;
      schedulePersist();
      enterEditor('route');
      renderAll(false);
      showToast('Xəritəyə toxunaraq nöqtələr əlavə edin');
    });
  }

  // --- Modals & Popovers ---
  function openModal(id) {
    closePopovers();
    el(id).classList.add('open');
  }
  function closeModal(id) {
    el(id).classList.remove('open');
  }
  function closePopovers() {
    el('searchPanel').classList.remove('open');
    el('layerMenu').classList.remove('open');
    el('btnLayerToggle').classList.remove('active-ring');
  }

  // --- File Import / Export ---
  function triggerImportPicker() {
    if (hasBridge && typeof window.AndroidBridge.pickImportFile === 'function') {
      window.AndroidBridge.pickImportFile('auto');
      return;
    }
    const inp = document.createElement('input');
    inp.type = 'file';
    inp.accept = '.bak,.json,.gpx,.geojson';
    inp.onchange = () => {
      const file = inp.files && inp.files[0];
      if (!file) return;
      const reader = new FileReader();
      reader.onload = () => {
        handleImportedText(file.name, '', String(reader.result || ''));
      };
      reader.readAsText(file, 'utf-8');
    };
    inp.click();
  }

  window.__onFileOpened = function (openMode, fileName, uriStr, b64Content) {
    try {
      const text = b64ToStr(b64Content);
      handleImportedText(fileName, uriStr, text);
    } catch (e) {
      showToast('Fayl oxunarkən xəta: ' + (e.message || e));
    }
  };
  window.__onFileOpenError = function (err) {
    showToast('Fayl xətası: ' + err);
  };
  window.__onFileOpenCancelled = function () {};

  function handleImportedText(fileName, uriStr, text) {
    const trimmed = (text || '').trim();
    const lowerName = (fileName || '').toLowerCase();
    let parsedBundle = null;

    try {
      if (lowerName.endsWith('.gpx') || trimmed.startsWith('<')) {
        const gpxRoutes = C.parseGpxText(text, fileName.replace(/\.[^.]+$/, ''));
        parsedBundle = { kind: 'routes', routes: gpxRoutes, fileName, uriStr };
      } else {
        let maybeJson;
        try {
          maybeJson = JSON.parse(text);
        } catch (err) {
          throw new Error('Fayl nə .bak JSON, nə də GPX formatındadır.');
        }
        if (maybeJson && maybeJson.data && maybeJson.data.route) {
          const bak = C.parseBakText(text);
          parsedBundle = Object.assign({ kind: 'bak', fileName, uriStr }, bak);
        } else if (maybeJson && (maybeJson.type === 'FeatureCollection' || maybeJson.type === 'Feature' || maybeJson.type === 'LineString' || maybeJson.type === 'MultiLineString')) {
          const gjRoutes = C.parseGeoJsonText(text, fileName.replace(/\.[^.]+$/, ''));
          parsedBundle = { kind: 'routes', routes: gjRoutes, fileName, uriStr };
        } else {
          throw new Error('Tanınmayan fayl strukturu.');
        }
      }
    } catch (e) {
      showToast(e.message || 'Fayl oxuna bilmədi', 3500);
      return;
    }

    if (workspace.routes.length === 0) {
      applyImport(parsedBundle, 'replace');
      return;
    }

    pendingImportData = parsedBundle;
    el('importModalTitle').textContent = `İdxal: ${fileName}`;
    el('importSummary').textContent = `Faylda ${parsedBundle.routes.length} marşrut tapıldı. Hazırda proqramda ${workspace.routes.length} marşrut var.`;
    openModal('importModal');
  }

  // --- Multi-Profile Switcher & Transfer ---
  function switchProfile(profileId) {
    const next = appState.profiles.find((p) => p.id === profileId);
    if (!next) return;
    stopPlayback();
    closeOptPreview(false);
    editorActive = false;
    batchMode = false;
    selectedBatchIds.clear();
    selectedVertexIdx = -1;
    undoStack = [];
    appState.activeProfileId = next.id;
    workspace = next;
    el('routesSearchInput').value = '';
    schedulePersist();
    renderAll(false);
  }

  function createNewProfileFlow() {
    const num = appState.profiles.length + 1;
    openPromptModal('Yeni profil yarat', 'Profilin adı (öz .bak faylı olacaq)', `Profil ${num}`, 'Yarat', (val) => {
      const name = val.trim() || `Profil ${num}`;
      const p = createProfileObject(name, { lastBakName: suggestedBakFilename(name) }, appState.profiles.length);
      appState.profiles.push(p);
      closeModal('profilesModal');
      switchProfile(p.id);
      showToast(`Profil yaradıldı: ${p.name} (${p.lastBakName})`);
    });
  }

  function renderProfilesModal() {
    const list = el('profilesList');
    const canDel = appState.profiles.length > 1;
    list.innerHTML = appState.profiles.map((p) => {
      const isAct = p.id === appState.activeProfileId;
      const fname = p.lastBakName || suggestedBakFilename(p.name);
      return `
        <div class="profile-card ${isAct ? 'active' : ''}" data-pid="${p.id}">
          <div class="route-card-top">
            <div class="route-card-name">${escapeHtml(p.name)}</div>
            ${isAct ? '<span class="badge">Aktiv</span>' : ''}
          </div>
          <div class="route-card-meta">
            <span>${escapeHtml(fname)}</span>
            <span>${p.routes.length} marşrut</span>
          </div>
          <div class="route-card-btns">
            <button class="mini-btn" data-pact="rename" data-pid="${p.id}">Adını dəyiş</button>
            <button class="mini-btn" data-pact="dup" data-pid="${p.id}">Kopyala</button>
            ${canDel ? `<button class="mini-btn danger" data-pact="del" data-pid="${p.id}">Sil</button>` : ''}
          </div>
        </div>
      `;
    }).join('');

    list.querySelectorAll('.profile-card').forEach((card) => {
      card.addEventListener('click', (ev) => {
        const pid = card.dataset.pid;
        const btn = ev.target.closest('button[data-pact]');
        if (btn) {
          ev.stopPropagation();
          handleProfileAction(btn.dataset.pact, pid);
          return;
        }
        if (pid !== appState.activeProfileId) {
          switchProfile(pid);
          showToast(`Profil: ${workspace.name}`);
        }
        closeModal('profilesModal');
      });
    });
  }

  function handleProfileAction(act, pid) {
    const idx = appState.profiles.findIndex((p) => p.id === pid);
    if (idx === -1) return;
    const p = appState.profiles[idx];
    if (act === 'rename') {
      openPromptModal('Profilin adını dəyiş', 'Yeni profil adı', p.name, 'Saxla', (val) => {
        const nv = val.trim();
        if (!nv) return;
        p.name = nv;
        if (!p.lastBakUri) p.lastBakName = suggestedBakFilename(nv);
        schedulePersist();
        renderProfilesModal();
        if (p.id === appState.activeProfileId) renderAll(false);
        showToast('Profil adı yeniləndi');
      });
    } else if (act === 'dup') {
      const copyName = `${p.name} (Kopya)`;
      const clonedRoutes = C.cloneJson(p.routes).map((r, i) => {
        r.id = C.generateId(i + 20);
        return r;
      });
      const firstId = clonedRoutes[0] ? clonedRoutes[0].id : null;
      const copyProf = createProfileObject(copyName, {
        header: p.header,
        settings: p.settings,
        extraData: p.extraData,
        extraRouteKeys: p.extraRouteKeys,
        routes: clonedRoutes,
        activeRouteId: firstId,
        selectedRouteId: firstId,
        lastBakName: suggestedBakFilename(copyName),
        lastBakUri: '',
      }, appState.profiles.length);
      appState.profiles.push(copyProf);
      schedulePersist();
      renderProfilesModal();
      showToast(`Profil kopyalandı: ${copyProf.name}`);
    } else if (act === 'del') {
      if (appState.profiles.length <= 1) {
        showToast('Ən azı 1 profil qalmalıdır');
        return;
      }
      openConfirmModal('Profili sil', `"${p.name}" profili və içindəki ${p.routes.length} marşrut silinsin?`, () => {
        appState.profiles.splice(idx, 1);
        if (appState.activeProfileId === pid) {
          switchProfile(appState.profiles[0].id);
        } else {
          schedulePersist();
        }
        if (el('profilesModal').classList.contains('open')) renderProfilesModal();
        showToast('Profil silindi');
      });
    }
  }

  function openProfilesModal() {
    renderProfilesModal();
    openModal('profilesModal');
  }

  function syncTransferModeUi() {
    el('btnTransferModeCopy').classList.toggle('active', transferMode === 'copy');
    el('btnTransferModeMove').classList.toggle('active', transferMode === 'move');
  }

  function executeTransferToProfile(targetProf) {
    const chosen = workspace.routes.filter((r) => selectedBatchIds.has(r.id));
    if (!chosen.length) return;
    const existingIds = new Set(targetProf.routes.map((r) => r.id));
    chosen.forEach((r, idx) => {
      const copy = C.cloneJson(r);
      if (existingIds.has(copy.id)) {
        copy.id = C.generateId(idx + 80);
      }
      existingIds.add(copy.id);
      targetProf.routes.unshift(copy);
    });
    if (!targetProf.selectedRouteId && targetProf.routes[0]) {
      targetProf.selectedRouteId = targetProf.routes[0].id;
    }
    if (!targetProf.activeRouteId && targetProf.routes[0]) {
      targetProf.activeRouteId = targetProf.routes[0].id;
    }
    if (transferMode === 'move') {
      workspace.routes = workspace.routes.filter((r) => !selectedBatchIds.has(r.id));
      if (!workspace.routes.some((r) => r.id === workspace.selectedRouteId)) {
        workspace.selectedRouteId = workspace.routes[0] ? workspace.routes[0].id : null;
      }
      workspace.activeRouteId = workspace.selectedRouteId;
    }
    batchMode = false;
    selectedBatchIds.clear();
    closeModal('transferModal');
    schedulePersist();
    renderAll(false);
    const verb = transferMode === 'move' ? 'köçürüldü' : 'kopyalandı';
    showToast(`${chosen.length} marşrut "${targetProf.name}" profilinə ${verb}`);
  }

  function openTransferModal() {
    const count = selectedBatchIds.size;
    if (!count) {
      showToast('Göndərmək üçün ən azı 1 marşrut seçin');
      return;
    }
    transferMode = 'copy';
    syncTransferModeUi();
    el('transferModalTitle').textContent = `${count} marşrut başqa profilə`;
    const others = appState.profiles.filter((p) => p.id !== workspace.id);
    const list = el('transferTargetsList');
    if (!others.length) {
      list.innerHTML = '<div class="muted-note">Başqa profil hələ yoxdur — aşağıdan yeni profil yaradın.</div>';
    } else {
      list.innerHTML = others.map((p) => `
        <div class="merge-item" data-tpid="${p.id}">
          <div style="flex:1;min-width:0">
            <div style="font-weight:700;font-size:14.5px;white-space:nowrap;overflow:hidden;text-overflow:ellipsis">${escapeHtml(p.name)}</div>
            <div class="muted-note">${escapeHtml(p.lastBakName || suggestedBakFilename(p.name))} · ${p.routes.length} marşrut</div>
          </div>
        </div>
      `).join('');
      list.querySelectorAll('[data-tpid]').forEach((item) => {
        item.addEventListener('click', () => {
          const target = appState.profiles.find((p) => p.id === item.dataset.tpid);
          if (target) executeTransferToProfile(target);
        });
      });
    }
    openModal('transferModal');
  }

  function applyImport(bundle, action) {
    stopPlayback();
    if (action === 'profile') {
      const baseName = (bundle.fileName || '').replace(/\.[^.]+$/, '').trim() || `Profil ${appState.profiles.length + 1}`;
      const firstId = bundle.activeRouteId || (bundle.routes[0] ? bundle.routes[0].id : null);
      const newProf = createProfileObject(baseName, {
        header: bundle.kind === 'bak' ? bundle.header : C.cloneJson(C.DEFAULT_HEADER),
        settings: bundle.kind === 'bak' ? bundle.settings : C.cloneJson(C.DEFAULT_ROUTE_SETTINGS),
        extraData: bundle.extraData || {},
        extraRouteKeys: bundle.extraRouteKeys || {},
        routes: bundle.routes,
        activeRouteId: firstId,
        selectedRouteId: firstId,
        lastBakName: (bundle.kind === 'bak' && bundle.fileName) ? bundle.fileName : suggestedBakFilename(baseName),
        lastBakUri: (bundle.kind === 'bak' && bundle.uriStr) ? bundle.uriStr : '',
      }, appState.profiles.length);
      appState.profiles.push(newProf);
      switchProfile(newProf.id);
      switchTab('routes');
      showToast(`Yeni profil "${newProf.name}" (${newProf.routes.length} marşrut)`);
      return;
    }
    if (action === 'replace') {
      batchMode = false;
      selectedBatchIds.clear();
      if (bundle.kind === 'bak') {
        workspace.header = bundle.header;
        workspace.settings = bundle.settings;
        workspace.extraData = bundle.extraData || {};
        workspace.extraRouteKeys = bundle.extraRouteKeys || {};
        workspace.lastBakName = bundle.fileName || suggestedBakFilename(workspace.name);
        workspace.lastBakUri = bundle.uriStr || '';
      }
      workspace.routes = bundle.routes;
      workspace.activeRouteId = bundle.activeRouteId || (bundle.routes[0] ? bundle.routes[0].id : null);
      workspace.selectedRouteId = workspace.activeRouteId;
      selectedVertexIdx = -1;
      undoStack = [];
      schedulePersist();
      switchTab('routes');
      renderAll(false);
      showToast(`${bundle.routes.length} marşrut yükləndi`);
    } else {
      const existingIds = new Set(workspace.routes.map((r) => r.id));
      let added = 0;
      bundle.routes.forEach((r, idx) => {
        const copy = C.cloneJson(r);
        if (existingIds.has(copy.id)) {
          copy.id = C.generateId(idx + 50);
        }
        existingIds.add(copy.id);
        workspace.routes.push(copy);
        added++;
      });
      if (!workspace.activeRouteId && workspace.routes[0]) {
        workspace.activeRouteId = workspace.routes[0].id;
      }
      if (bundle.routes[0]) {
        workspace.selectedRouteId = workspace.routes[workspace.routes.length - added].id;
        workspace.activeRouteId = workspace.selectedRouteId;
      }
      if (bundle.kind === 'bak' && !workspace.lastBakUri && bundle.uriStr) {
        workspace.lastBakName = bundle.fileName;
        workspace.lastBakUri = bundle.uriStr;
      }
      selectedVertexIdx = -1;
      schedulePersist();
      switchTab('routes');
      renderAll(false);
      showToast(`${added} marşrut əlavə olundu`);
    }
  }

  function exportBytes(suggestedName, textContent, tryOverwriteUri) {
    const b64 = strToB64(textContent);
    if (hasBridge) {
      if (tryOverwriteUri) {
        pendingSaveFallback = { suggestedName, b64 };
        window.AndroidBridge.overwriteUri(tryOverwriteUri, b64);
      } else {
        pendingSaveFallback = null;
        window.AndroidBridge.saveAsFile(suggestedName, b64);
      }
      return;
    }
    const blob = new Blob([textContent], { type: 'application/octet-stream' });
    const a = document.createElement('a');
    a.href = URL.createObjectURL(blob);
    a.download = suggestedName;
    a.click();
    URL.revokeObjectURL(a.href);
    showToast(`${suggestedName} endirildi`);
  }

  window.__onFileSaved = function (ok, fileName, uriStr, err) {
    if (ok) {
      pendingSaveFallback = null;
      if ((fileName || '').toLowerCase().endsWith('.bak') && uriStr) {
        workspace.lastBakName = fileName;
        workspace.lastBakUri = uriStr;
        schedulePersist();
        if (activeTab === 'settings') refreshSettingsPage();
      }
      showToast(`Yadda saxlanıldı: ${fileName || 'Fayl'}`);
      return;
    }
    if (err === 'cancelled') {
      pendingSaveFallback = null;
      return;
    }
    if (pendingSaveFallback && hasBridge) {
      const fb = pendingSaveFallback;
      pendingSaveFallback = null;
      showToast('Birbaşa yazmaq mümkün olmadı — yeni fayl kimi saxlayın');
      window.AndroidBridge.saveAsFile(fb.suggestedName, fb.b64);
    } else {
      showToast('Saxlama xətası: ' + (err || 'Naməlum'));
    }
  };

  // --- Tools & Vertex helpers ---
  function openToolsSheet() {
    const r = getSelectedRoute();
    if (!r) {
      showToast('Əvvəlcə marşrut seçin və ya yaradın');
      return;
    }
    el('toolRouteName').value = r.name;
    openModal('toolsModal');
  }

  function openVertexModal(idx) {
    const r = getSelectedRoute();
    if (!r || !r.points[idx]) return;
    selectedVertexIdx = idx;
    const p = r.points[idx];
    el('vertexModalTitle').textContent = `Nöqtə #${idx + 1} / ${r.points.length}`;
    el('vtxLat').value = p.latitude;
    el('vtxLon').value = p.longitude;
    el('vtxStick').value = p.stickTime || 0;
    el('vtxName').value = p.name || '';
    renderEditorUi();
    renderMapGeometry();
    openModal('vertexModal');
  }

  function insertAfterVertex(idx) {
    const r = getSelectedRoute();
    if (!r || idx < 0 || !r.points[idx]) return;
    pushUndo();
    const cur = r.points[idx];
    const nxt = r.points[idx + 1];
    const lat = nxt ? (cur.latitude + nxt.latitude) / 2 : cur.latitude + 0.0002;
    const lon = nxt ? (cur.longitude + nxt.longitude) / 2 : cur.longitude + 0.0002;
    r.points.splice(idx + 1, 0, C.normalizePoint({ latitude: lat, longitude: lon }, cur.id));
    selectedVertexIdx = idx + 1;
    r._waypoints = null;
    C.syncRouteEndpoints(r);
    schedulePersist();
    renderAll(false);
    showToast('Yeni nöqtə əlavə edildi');
  }

  function deleteVertexAt(idx) {
    const r = getSelectedRoute();
    if (!r || idx < 0 || !r.points[idx]) return;
    if (r.points.length <= 1) {
      showToast('Sonuncu nöqtəni silmək olmaz');
      return;
    }
    pushUndo();
    r.points.splice(idx, 1);
    selectedVertexIdx = -1;
    r._waypoints = null;
    C.syncRouteEndpoints(r);
    schedulePersist();
    renderAll(false);
    showToast('Nöqtə silindi');
  }

  // --- Search (Coords + Nominatim) ---
  async function runSearch() {
    const q = (el('searchInput').value || '').trim();
    const out = el('searchResults');
    if (!q) return;

    const coord = C.parseCoordInput(q);
    if (coord) {
      out.innerHTML = renderSearchResultHtml({
        title: `Koordinat: ${coord.latitude.toFixed(6)}, ${coord.longitude.toFixed(6)}`,
        lat: coord.latitude,
        lon: coord.longitude,
        shortName: `${coord.latitude.toFixed(5)}, ${coord.longitude.toFixed(5)}`,
      });
      wireSearchResultButtons();
      return;
    }

    out.innerHTML = '<div class="muted-note">Axtarılır...</div>';
    try {
      const url = `https://nominatim.openstreetmap.org/search?format=json&limit=6&accept-language=az,ru,en&q=${encodeURIComponent(q)}`;
      const res = await httpGetText(url);
      if (res.status < 200 || res.status >= 300) throw new Error('Server xətası');
      const items = JSON.parse(res.body);
      if (!Array.isArray(items) || items.length === 0) {
        out.innerHTML = '<div class="muted-note">Nəticə tapılmadı.</div>';
        return;
      }
      out.innerHTML = items.map((it) => renderSearchResultHtml({
        title: it.display_name,
        lat: parseFloat(it.lat),
        lon: parseFloat(it.lon),
        shortName: it.display_name.split(',')[0],
      })).join('');
      wireSearchResultButtons();
    } catch (e) {
      out.innerHTML = `<div class="muted-note">Axtarış xətası: ${escapeHtml(e.message || 'İnternet yoxdur')}</div>`;
    }
  }

  function renderSearchResultHtml(item) {
    return `
      <div class="search-item">
        <div class="search-item-title">${escapeHtml(item.title)}</div>
        <div class="search-item-actions">
          <button class="mini-btn" data-sact="goto" data-lat="${item.lat}" data-lon="${item.lon}" data-name="${escapeHtml(item.shortName)}">${SVG.pin}Göstər</button>
          <button class="mini-btn primary" data-sact="add" data-lat="${item.lat}" data-lon="${item.lon}" data-name="${escapeHtml(item.shortName)}">${SVG.plus}Marşruta əlavə et</button>
        </div>
      </div>
    `;
  }

  function wireSearchResultButtons() {
    el('searchResults').querySelectorAll('button[data-sact]').forEach((btn) => {
      btn.addEventListener('click', () => {
        const lat = parseFloat(btn.dataset.lat);
        const lon = parseFloat(btn.dataset.lon);
        const name = btn.dataset.name || '';
        const act = btn.dataset.sact;

        if (searchMarker) searchMarker.remove();
        const pin = document.createElement('div');
        pin.className = 'search-pin';
        searchMarker = new maplibregl.Marker({ element: pin })
          .setLngLat([lon, lat])
          .setPopup(new maplibregl.Popup({ offset: 14 }).setText(name || 'Nöqtə'))
          .addTo(map);
        searchMarker.togglePopup();
        map.easeTo({ center: [lon, lat], zoom: 16, duration: 350 });

        if (act === 'add') {
          let r = getSelectedRoute();
          if (!r) {
            r = C.createEmptyRoute(name || 'Yeni Marşrut', []);
            workspace.routes.unshift(r);
            workspace.selectedRouteId = r.id;
            if (!workspace.activeRouteId) workspace.activeRouteId = r.id;
          }
          enterEditor('route');
          appendWaypointToRoute(r, lat, lon).then(() => {
            if (r.points.length && name) {
              r.points[r.points.length - 1].name = name;
              C.syncRouteEndpoints(r);
              schedulePersist();
            }
          });
          closePopovers();
        }
      });
    });
  }

  // --- Merge Modal ---
  function openMergeModal(preselectedIds) {
    if (workspace.routes.length < 2) {
      showToast('Birləşdirmək üçün ən azı 2 marşrut olmalıdır');
      return;
    }
    mergeOrder = Array.isArray(preselectedIds) ? preselectedIds.slice() : [];
    el('mergeName').value = 'Birləşmiş marşrut';
    renderMergeList();
    openModal('mergeModal');
  }

  function renderMergeList() {
    const list = el('mergeList');
    const ordered = [
      ...mergeOrder.map((id) => workspace.routes.find((r) => r.id === id)).filter(Boolean),
      ...workspace.routes.filter((r) => !mergeOrder.includes(r.id)),
    ];
    list.innerHTML = ordered.map((r) => {
      const orderIdx = mergeOrder.indexOf(r.id);
      return `
        <div class="merge-item" data-mrid="${r.id}">
          <div class="merge-order" style="background:${orderIdx >= 0 ? 'var(--accent)' : 'var(--surface-3)'};color:${orderIdx >= 0 ? '#fff' : 'var(--text-muted)'}">
            ${orderIdx >= 0 ? orderIdx + 1 : '+'}
          </div>
          <div style="flex:1;min-width:0">
            <div style="font-weight:700;font-size:14px;white-space:nowrap;overflow:hidden;text-overflow:ellipsis">${escapeHtml(r.name)}</div>
            <div class="muted-note">${C.formatDistance(C.routeDistanceMeters(r.points))} · ${r.points.length} nöqtə</div>
          </div>
        </div>
      `;
    }).join('');

    list.querySelectorAll('.merge-item').forEach((item) => {
      item.addEventListener('click', () => {
        const rid = item.dataset.mrid;
        const pos = mergeOrder.indexOf(rid);
        if (pos >= 0) mergeOrder.splice(pos, 1);
        else mergeOrder.push(rid);
        renderMergeList();
      });
    });
  }

  async function executeMerge() {
    if (mergeOrder.length < 2) {
      showToast('Ən azı 2 marşrut seçin');
      return;
    }
    const bridgeRoad = el('mergeBridgeRoad').checked;
    const chosen = mergeOrder.map((id) => workspace.routes.find((r) => r.id === id)).filter(Boolean);
    const mergedPoints = [];
    isBusyRouting = true;
    if (editorActive) renderEditorHint();

    try {
      for (let i = 0; i < chosen.length; i++) {
        const pts = C.cloneJson(chosen[i].points || []);
        if (!pts.length) continue;

        if (mergedPoints.length > 0 && bridgeRoad) {
          const prevEnd = mergedPoints[mergedPoints.length - 1];
          const nextStart = pts[0];
          const gap = C.haversineMeters(prevEnd.latitude, prevEnd.longitude, nextStart.latitude, nextStart.longitude);
          if (gap > 30) {
            try {
              const bridge = await fetchOsrmPolyline([prevEnd, nextStart], routingProfile);
              const segId = C.generateId(i);
              bridge.slice(1, -1).forEach((c) => {
                mergedPoints.push(C.normalizePoint({ latitude: c.latitude, longitude: c.longitude }, segId));
              });
            } catch (e) {}
          }
        }
        mergedPoints.push(...pts);
      }
    } finally {
      isBusyRouting = false;
      if (editorActive) renderEditorHint();
    }

    if (!mergedPoints.length) {
      showToast('Seçilmiş marşrutlarda nöqtə yoxdur');
      return;
    }
    const name = el('mergeName').value.trim() || chosen.map((x) => x.name).join(' + ');
    const newRoute = C.createEmptyRoute(name, mergedPoints);
    workspace.routes.unshift(newRoute);
    workspace.selectedRouteId = newRoute.id;
    workspace.activeRouteId = newRoute.id;
    batchMode = false;
    selectedBatchIds.clear();
    schedulePersist();
    closeModal('mergeModal');
    openMapView(true);
    showToast(`Birləşdirildi (${mergedPoints.length} nöqtə)`);
  }

  // --- Workspace Reset / Clear ---
  function resetToNewBakWorkspace() {
    stopPlayback();
    workspace.header = C.cloneJson(C.DEFAULT_HEADER);
    workspace.settings = C.cloneJson(C.DEFAULT_ROUTE_SETTINGS);
    workspace.extraData = {};
    workspace.extraRouteKeys = {};
    workspace.routes = [];
    workspace.activeRouteId = null;
    workspace.selectedRouteId = null;
    workspace.lastBakName = suggestedBakFilename(workspace.name);
    workspace.lastBakUri = '';
    selectedVertexIdx = -1;
    undoStack = [];
    batchMode = false;
    selectedBatchIds.clear();
    schedulePersist();
    renderAll(false);
    showToast(`"${workspace.name}" profili üçün yeni boş .bak yaradıldı`);
  }

  // --- Gemini AI Route Assistant ---
  const AI_RUN_BTN_HTML = '<svg class="ico" viewBox="0 0 24 24"><polygon points="13 2 3 14 12 14 11 22 21 10 12 10 13 2"/></svg> AI ilə Marşrutları Hazırla';

  function setAiStatus(msg, isError) {
    const box = el('aiStatusBox');
    if (!msg) {
      box.style.display = 'none';
      box.textContent = '';
      box.style.borderColor = '';
      box.style.color = '';
      return;
    }
    box.style.display = 'block';
    box.textContent = msg;
    box.style.borderColor = isError ? 'var(--danger)' : 'var(--accent)';
    box.style.color = isError ? 'var(--danger)' : 'var(--text)';
  }

  function sanitizeApiKey(raw) {
    let s = String(raw || '')
      .replace(/[\u200B-\u200F\u202A-\u202E\uFEFF]/g, '')
      .replace(/^['"`]+|['"`]+$/g, '')
      .trim();
    const aiMatch = s.match(/AIza[0-9A-Za-z_-]{20,}/);
    if (aiMatch) return aiMatch[0];
    s = s.replace(/^(?:bearer|x-goog-api-key)\s*[:=]?\s*/i, '');
    s = s.replace(/^(?:key|api_key)\s*=\s*/i, '');
    return s.replace(/\s+/g, '');
  }

  function ensureGeminiModelOption(modelName) {
    const sel = el('setGeminiModel');
    if (!sel || !modelName) return;
    const exists = Array.from(sel.options).some((opt) => opt.value === modelName);
    if (!exists) {
      const opt = document.createElement('option');
      opt.value = modelName;
      opt.textContent = `${modelName} (Aşkarlandı)`;
      sel.appendChild(opt);
    }
  }

  function setGeminiTestStatus(msg, state) {
    const box = el('geminiTestStatus');
    if (!box) return;
    if (!msg) {
      box.style.display = 'none';
      box.textContent = '';
      box.style.borderColor = '';
      box.style.color = '';
      return;
    }
    box.style.display = 'block';
    box.textContent = msg;
    box.style.borderColor = state === 'err' ? 'var(--danger)' : (state === 'ok' ? 'var(--accent)' : 'var(--border)');
    box.style.color = state === 'err' ? 'var(--danger)' : 'var(--text)';
  }

  function parseGeminiApiError(status, bodyText) {
    let rawMsg = `HTTP ${status}`;
    let reason = '';
    try {
      const parsed = JSON.parse(bodyText || '{}');
      const err = parsed && parsed.error;
      if (err) {
        if (err.message) rawMsg = err.message;
        if (Array.isArray(err.details)) {
          const info = err.details.find((d) => d && d.reason);
          if (info && info.reason) reason = String(info.reason);
        }
        if (!reason && err.status) reason = String(err.status);
      }
    } catch (e) {}

    const low = `${reason} ${rawMsg}`.toLowerCase();
    const isKeyInvalid = reason === 'API_KEY_INVALID' || low.includes('api key not valid') || low.includes('api key expired');
    const isKeyBlocked = reason === 'API_KEY_SERVICE_BLOCKED' || reason === 'SERVICE_DISABLED' || status === 403
      || low.includes('has not been used') || low.includes('are blocked') || low.includes('restriction');
    const isKeyError = isKeyInvalid || isKeyBlocked;
    const isModelError = status === 404 || low.includes('is not found') || low.includes('not supported for generatecontent');
    const isQuotaError = status === 429 || reason === 'RESOURCE_EXHAUSTED' || low.includes('quota');
    const isSchemaError = status === 400 && !isKeyError;

    let displayMsg = rawMsg;
    if (isKeyInvalid) {
      displayMsg = `Gemini API açarı etibarsızdır. Google AI Studio (aistudio.google.com)-dan düzgün "AIza..." açarını boşluqsuz daxil edin. (${rawMsg})`;
    } else if (isKeyBlocked) {
      displayMsg = `Bu açar üçün Gemini API (Generative Language API) bağlıdır və ya tətbiq məhdudiyyəti qoyulub. Google AI Studio-dan məhdudiyyətsiz açar yaradın. (${rawMsg})`;
    } else if (isModelError) {
      displayMsg = `Seçilmiş model bu açar üçün mövcud deyil (${rawMsg}).`;
    } else if (isQuotaError) {
      displayMsg = `Bu model üçün limit (quota) dolub (${rawMsg}).`;
    }

    const errObj = new Error(displayMsg);
    errObj.status = status;
    errObj.reason = reason;
    errObj.rawMsg = rawMsg;
    errObj.isKeyError = isKeyError;
    errObj.isModelError = isModelError;
    errObj.isQuotaError = isQuotaError;
    errObj.isSchemaError = isSchemaError;
    return errObj;
  }

  function rankGeminiModel(name) {
    if (/(?:-exp|thinking|learnlm|-live|preview-0)/i.test(name)) return 220;
    const prefs = [
      'gemini-3.8-flash',
      'gemini-3.6-flash',
      'gemini-3.5-flash-lite',
      'gemini-3-flash-preview',
      'gemini-3-flash',
      'gemini-2.5-flash',
      'gemini-2.5-flash-lite',
      'gemini-2.5-pro',
    ];
    const idx = prefs.indexOf(name);
    if (idx !== -1) return idx;
    if (/gemini-3.*flash/i.test(name)) return 20;
    if (/flash-lite/i.test(name)) return 30;
    if (/flash/i.test(name)) return 40;
    if (/gemini-3/i.test(name)) return 50;
    if (/gemini-2\.5/i.test(name)) return 60;
    if (/2\.0-flash/i.test(name)) return 90;
    return 120;
  }

  async function discoverGeminiModels(apiKey) {
    const cleanKey = sanitizeApiKey(apiKey);
    const url = `https://generativelanguage.googleapis.com/v1beta/models?key=${encodeURIComponent(cleanKey)}&pageSize=100`;
    const res = await httpGetText(url);
    if (res.status < 200 || res.status >= 300) {
      throw parseGeminiApiError(res.status, res.body);
    }
    let data;
    try {
      data = JSON.parse(res.body);
    } catch (e) {
      throw new Error('Gemini model siyahısı oxuna bilmədi');
    }
    const rawModels = Array.isArray(data && data.models) ? data.models : [];
    const usable = rawModels
      .filter((m) => m && Array.isArray(m.supportedGenerationMethods) && m.supportedGenerationMethods.includes('generateContent'))
      .map((m) => String(m.name || '').replace(/^models\//, ''))
      .filter((name) => name && !/(?:tts|image|imagen|veo|embedding|aqa|robotics|computer-use|deep-research|audio|gemma)/i.test(name));
    usable.sort((a, b) => rankGeminiModel(a) - rankGeminiModel(b));
    return usable;
  }

  async function verifyGeminiKey(rawKey, sourceBox) {
    const cleanKey = sanitizeApiKey(rawKey);
    if (!cleanKey) {
      if (sourceBox === 'settings') setGeminiTestStatus('Əvvəlcə API açarını daxil edin.', 'err');
      else setAiStatus('Əvvəlcə API açarını daxil edin.', true);
      return null;
    }
    appState.ui.geminiKey = cleanKey;
    if (el('setGeminiKey')) el('setGeminiKey').value = cleanKey;
    if (el('aiQuickKeyInput')) el('aiQuickKeyInput').value = cleanKey;
    persistWorkspaceNow();

    if (sourceBox === 'settings') setGeminiTestStatus('Gemini açarı yoxlanılır...', 'info');
    else setAiStatus('Gemini açarı yoxlanılır...', false);

    try {
      const models = await discoverGeminiModels(cleanKey);
      if (!models.length) {
        throw new Error('Açar düzgündür, lakin uyğun mətn Gemini modeli tapılmadı');
      }
      const curChoice = appState.ui.geminiModel || 'auto';
      const best = models[0];
      if (curChoice !== 'auto' && !models.includes(curChoice)) {
        appState.ui.geminiModel = 'auto';
        el('setGeminiModel').value = 'auto';
        persistWorkspaceNow();
      }
      models.slice(0, 6).forEach(ensureGeminiModelOption);
      const okText = `Açar işləyir. Tövsiyə olunan model: ${best} (${models.length} aktiv model tapıldı).`;
      if (sourceBox === 'settings') setGeminiTestStatus(okText, 'ok');
      else {
        el('aiMissingKeyBox').style.display = 'none';
        setAiStatus(okText, false);
      }
      return models;
    } catch (e) {
      const msg = e.message || 'Yoxlama zamanı xəta baş verdi';
      if (sourceBox === 'settings') setGeminiTestStatus(msg, 'err');
      else setAiStatus(msg, true);
      return null;
    }
  }

  function openAiModal() {
    const key = sanitizeApiKey(appState.ui.geminiKey || el('setGeminiKey').value);
    appState.ui.geminiKey = key;
    el('aiQuickKeyInput').value = key;
    el('aiMissingKeyBox').style.display = key ? 'none' : 'block';
    setAiStatus('', false);
    openModal('aiModal');
  }

  function sleepMs(ms) {
    return new Promise((resolve) => setTimeout(resolve, ms));
  }

  async function geocodeAiWaypoint(wp, cache, viewboxParam) {
    const rawQuery = String((wp && (wp.query || wp.label)) || '').trim();
    const label = String((wp && (wp.label || wp.query)) || rawQuery || 'Nöqtə').trim();
    if (!rawQuery) {
      if (wp && Number.isFinite(wp.lat) && Number.isFinite(wp.lon) && (Math.abs(wp.lat) > 0.01 || Math.abs(wp.lon) > 0.01)) {
        return { latitude: wp.lat, longitude: wp.lon, name: label };
      }
      throw new Error('Boş məkan sorğusu');
    }

    const directCoord = C.parseCoordInput(rawQuery);
    if (directCoord) {
      return { latitude: directCoord.latitude, longitude: directCoord.longitude, name: label };
    }

    const candidates = [];
    const addCand = (s) => {
      const v = String(s || '').trim();
      if (v && !candidates.includes(v)) candidates.push(v);
    };
    const lowerQ = rawQuery.toLowerCase();
    addCand(rawQuery);
    if (!lowerQ.includes('azərbaycan') && !lowerQ.includes('azerbaijan')) {
      addCand(rawQuery + ', Azərbaycan');
    }
    if (wp && wp.label && wp.label.trim() && wp.label.trim() !== rawQuery) {
      const lbl = wp.label.trim();
      addCand(lbl);
      if (!lbl.toLowerCase().includes('azərbaycan') && !lbl.toLowerCase().includes('azerbaijan')) {
        addCand(lbl + ', Azərbaycan');
      }
    }
    const words = rawQuery.replace(/[,.;]+/g, ' ').trim().split(/\s+/);
    if (words.length >= 2) {
      addCand(words[0] + ', Azərbaycan');
    }

    for (const cand of candidates) {
      const cacheKey = cand.toLowerCase();
      if (cache.has(cacheKey)) {
        const hit = cache.get(cacheKey);
        return { latitude: hit.latitude, longitude: hit.longitude, name: label };
      }
      if (cache.size > 0) await sleepMs(220);
      const url = `https://nominatim.openstreetmap.org/search?format=json&limit=2&accept-language=az,ru,en${viewboxParam}&q=${encodeURIComponent(cand)}`;
      try {
        const res = await httpGetText(url);
        if (res.status >= 200 && res.status < 300) {
          const arr = JSON.parse(res.body);
          if (Array.isArray(arr) && arr.length > 0) {
            const pt = { latitude: parseFloat(arr[0].lat), longitude: parseFloat(arr[0].lon) };
            if (Number.isFinite(pt.latitude) && Number.isFinite(pt.longitude)) {
              cache.set(cacheKey, pt);
              return { latitude: pt.latitude, longitude: pt.longitude, name: label };
            }
          }
        }
      } catch (e) {}
    }

    if (wp && Number.isFinite(wp.lat) && Number.isFinite(wp.lon) && (Math.abs(wp.lat) > 0.01 || Math.abs(wp.lon) > 0.01)) {
      return { latitude: wp.lat, longitude: wp.lon, name: label };
    }
    throw new Error(`Məkan tapılmadı: "${label}"`);
  }

  async function runGeminiRouteGenerator() {
    if (isBusyAi) return;
    const rawInputKey = appState.ui.geminiKey || (el('aiQuickKeyInput') && el('aiQuickKeyInput').value) || el('setGeminiKey').value;
    const apiKey = sanitizeApiKey(rawInputKey);
    if (!apiKey) {
      el('aiMissingKeyBox').style.display = 'block';
      setAiStatus('Əvvəlcə Gemini API açarını daxil edin (Google AI Studio AIza...).', true);
      return;
    }
    if (apiKey !== appState.ui.geminiKey) {
      appState.ui.geminiKey = apiKey;
      el('setGeminiKey').value = apiKey;
      if (el('aiQuickKeyInput')) el('aiQuickKeyInput').value = apiKey;
      schedulePersist();
    }
    const userPrompt = (el('aiPromptInput').value || '').trim();
    if (!userPrompt) {
      showToast('Zəhmət olmasa sorğu mətnini yazın');
      return;
    }

    const prefModel = appState.ui.geminiModel || el('setGeminiModel').value || 'auto';
    const includeCtx = el('aiIncludeCtx').checked;
    const initCenter = getInitialMapCenter();
    const center = map ? map.getCenter() : { lat: initCenter[1], lng: initCenter[0] };
    const viewboxParam = includeCtx
      ? `&viewbox=${(center.lng - 0.8).toFixed(3)},${(center.lat + 0.6).toFixed(3)},${(center.lng + 0.8).toFixed(3)},${(center.lat - 0.6).toFixed(3)}`
      : '';

    const ctxLines = [];
    if (includeCtx) {
      ctxLines.push(`Hazırki xəritə mərkəzi: ${center.lat.toFixed(5)}, ${center.lng.toFixed(5)}.`);
      if (workspace.routes.length > 0) {
        const listText = workspace.routes.slice(0, 10).map((r) => {
          const s = r.points && r.points[0] ? `${r.points[0].latitude.toFixed(4)},${r.points[0].longitude.toFixed(4)}` : '';
          const e = r.points && r.points.length > 1 ? `${r.points[r.points.length - 1].latitude.toFixed(4)},${r.points[r.points.length - 1].longitude.toFixed(4)}` : '';
          return `- "${r.name}" (${s} -> ${e})`;
        }).join('\n');
        ctxLines.push(`Mövcud marşrutlar:\n${listText}`);
      }
    }

    const systemPrompt = [
      'Sən GPS marşrut planlayıcısısan. İstifadəçinin mətninə əsasən JSON formatında marşrut planı qaytar.',
      'Qaydalar:',
      '1. İstifadəçi A-dan iki fərqli B-yə və ya bir neçə ayrı marşrut istəsə, "routes" massivində hər biri üçün AYRI obyekt yarat.',
      '2. Əgər istifadəçi "əksini də yarat", "gediş-dönüş", "və ya əksinə" deyirsə, "addReverseCopy": true qoy (və ya əks marşrutu ayrıca əlavə et).',
      '3. Hər marşrutda ən azı 2 waypoint olsun (başlanğıc -> ara nöqtələr -> son).',
      '4. Hər waypoint üçün "query" sahəsinə OpenStreetMap Nominatim-də asan tapılan konkret yer adı yaz (məsələn: "Hökməli, Abşeron, Azərbaycan", "KFC Xırdalan, Azərbaycan", "Masazır, Abşeron, Azərbaycan", "20 Yanvar metrosu, Bakı, Azərbaycan").',
      '5. Əgər mətn koordinat ehtiva edirsə "query"-ə koordinatı yaz. Ehtiyat üçün təxmini "lat" və "lon" da verə bilərsən.',
      '6. "profile" dəyəri "car", "foot", "bike" və ya "straight" olmalıdır (susmaya görə "car").',
      '7. "strategy" dəyəri "fastest", "shortest", "no_highways" və ya "optimize_order" olmalıdır (məs. "ən qısa" -> "shortest", "magistralsız" -> "no_highways", "ardıcıllığı optimallaşdır" -> "optimize_order", əks halda "fastest").',
      ctxLines.join('\n'),
      'İstifadəçi sorğusu: ' + userPrompt,
    ].filter(Boolean).join('\n');

    isBusyAi = true;
    const runBtn = el('btnRunAi');
    runBtn.disabled = true;
    runBtn.textContent = 'AI planlaşdırır...';
    setAiStatus('Gemini AI ilə əlaqə saxlanılır...', false);

    async function callGeminiModel(modelName, useSchema) {
      const endpoint = `https://generativelanguage.googleapis.com/v1beta/models/${encodeURIComponent(modelName)}:generateContent`;
      const genCfg = {
        maxOutputTokens: 4096,
      };
      if (useSchema) {
        genCfg.temperature = 0.2;
        genCfg.responseMimeType = 'application/json';
        genCfg.responseSchema = {
          type: 'OBJECT',
          properties: {
            routes: {
              type: 'ARRAY',
              items: {
                type: 'OBJECT',
                properties: {
                  name: { type: 'STRING' },
                  profile: { type: 'STRING', enum: ['car', 'foot', 'bike', 'straight'] },
                  strategy: { type: 'STRING', enum: ['fastest', 'shortest', 'no_highways', 'optimize_order'] },
                  addReverseCopy: { type: 'BOOLEAN' },
                  waypoints: {
                    type: 'ARRAY',
                    items: {
                      type: 'OBJECT',
                      properties: {
                        query: { type: 'STRING' },
                        label: { type: 'STRING' },
                        lat: { type: 'NUMBER' },
                        lon: { type: 'NUMBER' },
                      },
                      required: ['query', 'label'],
                    },
                  },
                },
                required: ['name', 'waypoints'],
              },
            },
            note: { type: 'STRING' },
          },
          required: ['routes'],
        };
      }
      const payload = {
        contents: [{ role: 'user', parts: [{ text: systemPrompt }] }],
        generationConfig: genCfg,
      };
      const res = await httpPostJson(endpoint, { 'x-goog-api-key': apiKey }, payload, 55000);
      if (res.status < 200 || res.status >= 300) {
        throw parseGeminiApiError(res.status, res.body);
      }
      return JSON.parse(res.body);
    }

    try {
      let modelsToTry = [];
      if (prefModel === 'auto') {
        setAiStatus('Aktiv Gemini modeli seçilir...', false);
        const discovered = await discoverGeminiModels(apiKey);
        if (!discovered.length) {
          throw new Error('Bu açar üçün uyğun Gemini modeli tapılmadı');
        }
        modelsToTry = discovered.slice(0, 3);
      } else {
        modelsToTry = [prefModel];
      }

      let data = null;
      let lastErr = null;
      let triedDiscovery = prefModel === 'auto';

      for (let mIdx = 0; mIdx < modelsToTry.length; mIdx++) {
        const curModel = modelsToTry[mIdx];
        setAiStatus(`Gemini (${curModel}) ilə plan hazırlanır...`, false);
        try {
          data = await callGeminiModel(curModel, true);
          break;
        } catch (err) {
          lastErr = err;
          if (err && err.isKeyError) throw err;
          if (err && err.isSchemaError) {
            try {
              data = await callGeminiModel(curModel, false);
              break;
            } catch (err2) {
              lastErr = err2;
              if (err2 && err2.isKeyError) throw err2;
            }
          }
          if (!triedDiscovery && ((err && err.isModelError) || (err && err.isQuotaError))) {
            triedDiscovery = true;
            try {
              const altModels = await discoverGeminiModels(apiKey);
              altModels.forEach((am) => {
                if (!modelsToTry.includes(am) && modelsToTry.length < 4) {
                  modelsToTry.push(am);
                }
              });
            } catch (discErr) {
              if (discErr && discErr.isKeyError) throw discErr;
            }
          }
        }
      }

      if (!data) {
        throw lastErr || new Error('Gemini cavab vermədi');
      }
      const parts = (data.candidates && data.candidates[0] && data.candidates[0].content && Array.isArray(data.candidates[0].content.parts))
        ? data.candidates[0].content.parts
        : [];
      const rawText = parts
        .filter((p) => p && !p.thought && typeof p.text === 'string')
        .map((p) => p.text)
        .join('')
        .trim();
      const finishReason = data.candidates && data.candidates[0] && data.candidates[0].finishReason;
      if (!rawText) throw new Error('AI boş cavab qaytardı' + (finishReason ? ` (${finishReason})` : ''));

      let cleanedJson = rawText.replace(/^```(?:json)?\s*/i, '').replace(/```\s*$/i, '').trim();
      const firstBrace = cleanedJson.indexOf('{');
      const lastBrace = cleanedJson.lastIndexOf('}');
      if (firstBrace >= 0 && lastBrace > firstBrace) {
        cleanedJson = cleanedJson.slice(firstBrace, lastBrace + 1);
      }
      const plan = JSON.parse(cleanedJson);
      if (!plan || !Array.isArray(plan.routes) || plan.routes.length === 0) {
        throw new Error('AI marşrut siyahısı qaytarmadı');
      }

      const geoCache = new Map();
      const created = [];
      const warnings = [];

      for (let i = 0; i < plan.routes.length; i++) {
        const spec = plan.routes[i];
        const rName = (spec.name || `AI Marşrut ${i + 1}`).trim();
        const prof = ['car', 'foot', 'bike', 'straight'].includes(spec.profile) ? spec.profile : 'car';
        const rawWps = Array.isArray(spec.waypoints) ? spec.waypoints : [];
        if (rawWps.length < 2) {
          warnings.push(`${rName}: kifayət qədər nöqtə yoxdur`);
          continue;
        }

        const resolvedWps = [];
        try {
          for (let j = 0; j < rawWps.length; j++) {
            setAiStatus(`Məkanlar tapılır (${i + 1}/${plan.routes.length}): ${rawWps[j].label || rawWps[j].query}...`, false);
            const pt = await geocodeAiWaypoint(rawWps[j], geoCache, viewboxParam);
            resolvedWps.push(pt);
          }
        } catch (geoErr) {
          warnings.push(`${rName}: ${geoErr.message}`);
          continue;
        }

        setAiStatus(`Optimal yol çəkilir: ${rName}...`, false);
        const strat = ['fastest', 'shortest', 'no_highways', 'optimize_order'].includes(spec.strategy) ? spec.strategy : 'fastest';
        const fwdRoute = C.createEmptyRoute(rName, [], i);
        let fwdCoords = resolvedWps;
        let finalWps = resolvedWps;
        try {
          const cands = await computeOptimalCandidates(resolvedWps, prof, strat, false);
          if (cands && cands[0]) {
            fwdCoords = cands[0].coords;
            finalWps = cands[0].waypoints || resolvedWps;
          }
        } catch (e) {}
        coordsToPointsWithWaypoints(fwdRoute, fwdCoords, finalWps);
        created.push(fwdRoute);

        if (spec.addReverseCopy) {
          setAiStatus(`Əks istiqamət çəkilir: ${rName} (Tərs)...`, false);
          const revWps = finalWps.slice().reverse();
          const revRoute = C.createEmptyRoute(`${rName} (Tərs)`, [], i + 50);
          try {
            const revCoords = await fetchOsrmPolyline(revWps, prof, strat === 'optimize_order' ? 'fastest' : strat);
            coordsToPointsWithWaypoints(revRoute, revCoords, revWps);
          } catch (e) {
            const fallbackRev = C.reverseRoute(fwdRoute);
            revRoute.points = fallbackRev.points;
            revRoute._waypoints = fallbackRev._waypoints;
            C.syncRouteEndpoints(revRoute);
          }
          created.push(revRoute);
        }
      }

      if (created.length === 0) {
        throw new Error(warnings.join(' | ') || 'Heç bir marşrut çəkilə bilmədi');
      }

      stopPlayback();
      for (let k = created.length - 1; k >= 0; k--) {
        workspace.routes.unshift(created[k]);
      }
      workspace.selectedRouteId = created[0].id;
      workspace.activeRouteId = created[0].id;
      schedulePersist();
      closeModal('aiModal');
      openMapView(true);
      const warnSuffix = warnings.length ? ` (${warnings.length} atlandı)` : '';
      showToast(`${created.length} AI marşrutu yaradıldı${warnSuffix}`, 3400);
    } catch (e) {
      if (e && e.isKeyError) {
        el('aiQuickKeyInput').value = apiKey;
        el('aiMissingKeyBox').style.display = 'block';
      }
      setAiStatus(e.message || 'AI sorğusu zamanı xəta baş verdi', true);
    } finally {
      isBusyAi = false;
      runBtn.disabled = false;
      runBtn.innerHTML = AI_RUN_BTN_HTML;
    }
  }

  // --- Native Location Callback ---
  window.__onNativeLocation = function (lat, lon, err) {
    if (err || lat === null || lon === null) {
      showToast(err || 'Məkan tapılmadı');
      return;
    }
    ensureMap(false);
    if (myLocMarker) myLocMarker.remove();
    const locEl = document.createElement('div');
    locEl.className = 'my-loc-pin';
    myLocMarker = new maplibregl.Marker({ element: locEl })
      .setLngLat([lon, lat])
      .addTo(map);
    map.easeTo({ center: [lon, lat], zoom: 16, duration: 400 });
  };

  // --- Android Back Button Handler ---
  window.__onAndroidBack = function () {
    const openModalEl = document.querySelector('.modal.open');
    if (openModalEl) {
      openModalEl.classList.remove('open');
      return 'handled';
    }
    if (el('searchPanel').classList.contains('open') || el('layerMenu').classList.contains('open')) {
      closePopovers();
      return 'handled';
    }
    if (editorActive) {
      exitEditor();
      return 'handled';
    }
    if (playback.active) {
      stopPlayback();
      return 'handled';
    }
    if (optPreview.active) {
      closeOptPreview(true);
      return 'handled';
    }
    if (activeTab === 'map') {
      exitMapToRoutes();
      return 'handled';
    }
    if (activeTab === 'settings') {
      switchTab('routes');
      return 'handled';
    }
    return 'exit';
  };

  // --- Wire Events ---
  // Bottom Nav Tabs
  document.querySelectorAll('.nav-tab').forEach((btn) => {
    btn.addEventListener('click', () => switchTab(btn.dataset.tab));
  });

  // Search
  el('searchBarTrigger').addEventListener('click', () => {
    el('layerMenu').classList.remove('open');
    el('btnLayerToggle').classList.remove('active-ring');
    el('searchPanel').classList.add('open');
    setTimeout(() => el('searchInput').focus(), 40);
  });
  el('btnCloseSearch').addEventListener('click', () => el('searchPanel').classList.remove('open'));
  el('btnRunSearch').addEventListener('click', runSearch);
  el('searchInput').addEventListener('keydown', (e) => {
    if (e.key === 'Enter') runSearch();
  });

  // Layer Menu
  el('btnLayerToggle').addEventListener('click', () => {
    const open = el('layerMenu').classList.toggle('open');
    el('btnLayerToggle').classList.toggle('active-ring', open);
    el('searchPanel').classList.remove('open');
  });
  document.querySelectorAll('.layer-opt[data-layer]').forEach((btn) => {
    btn.addEventListener('click', () => {
      applyMapLayerAndProvider(appState.ui.provider, btn.dataset.layer);
      el('layerMenu').classList.remove('open');
      el('btnLayerToggle').classList.remove('active-ring');
    });
  });
  el('btnLayerOpenSettings').addEventListener('click', () => {
    closePopovers();
    switchSettingsSubTab('settings');
    switchTab('settings');
  });

  // Map FABs
  el('btnFit').addEventListener('click', fitSelectedRoute);
  el('btnMyLoc').addEventListener('click', () => {
    if (hasBridge && typeof window.AndroidBridge.requestCurrentLocation === 'function') {
      showToast('Məkan alınır...');
      window.AndroidBridge.requestCurrentLocation();
    } else if (navigator.geolocation) {
      navigator.geolocation.getCurrentPosition(
        (p) => window.__onNativeLocation(p.coords.latitude, p.coords.longitude, ''),
        () => showToast('Məkan icazəsi yoxdur')
      );
    }
  });

  // Map Top Back & Card Controls
  el('btnMapBack').addEventListener('click', exitMapToRoutes);

  el('btnCardCollapse').addEventListener('click', () => {
    appState.ui.cardCollapsed = !appState.ui.cardCollapsed;
    el('mapRouteCard').classList.toggle('collapsed', appState.ui.cardCollapsed);
    schedulePersist();
  });
  el('btnCollapseIcon').addEventListener('click', () => {
    appState.ui.cardCollapsed = !appState.ui.cardCollapsed;
    el('mapRouteCard').classList.toggle('collapsed', appState.ui.cardCollapsed);
    schedulePersist();
  });
  el('btnCardPlay').addEventListener('click', startOrTogglePlayback);
  el('btnPlayToggle').addEventListener('click', () => {
    const r = getSelectedRoute();
    if (!r || !playback.active) {
      startOrTogglePlayback();
      return;
    }
    if (playback.playing) {
      playback.playing = false;
      if (playback.rafId) {
        cancelAnimationFrame(playback.rafId);
        playback.rafId = 0;
      }
      updatePlaybackUi();
    } else {
      if (playback.dist >= playback.totalDist) playback.dist = 0;
      playback.playing = true;
      playback.lastTs = 0;
      updatePlaybackUi();
      playback.rafId = requestAnimationFrame(tickPlayback);
    }
  });
  el('btnPlaySpeed').addEventListener('click', () => {
    playback.speedIdx = (playback.speedIdx + 1) % PLAY_SPEEDS.length;
    updatePlaybackUi();
  });
  el('btnPlayStop').addEventListener('click', stopPlayback);
  el('playSlider').addEventListener('input', () => {
    const r = getSelectedRoute();
    if (!r || !playback.active) return;
    const pct = Math.max(0, Math.min(1000, Number(el('playSlider').value) || 0));
    playback.dist = (pct / 1000) * playback.totalDist;
    playback.lastTs = 0;
    placePlaybackMarkerAtDist(r, playback.dist);
  });
  el('btnCardEdit').addEventListener('click', () => enterEditor('route'));
  el('btnCardUndo').addEventListener('click', popUndo);
  el('btnCardTools').addEventListener('click', openToolsSheet);

  // Focused Editor Controls
  el('btnEditorDone').addEventListener('click', exitEditor);
  el('btnEditorUndo').addEventListener('click', popUndo);
  document.querySelectorAll('.ed-mode-btn').forEach((btn) => {
    btn.addEventListener('click', () => {
      const nextMode = btn.dataset.edmode;
      const r = getSelectedRoute();
      if (nextMode === 'shortcut') {
        if (!r || !r.points || r.points.length < 2) {
          showToast('Qısaltmaq üçün marşrutda ən azı 2 nöqtə olmalıdır');
          return;
        }
        editMode = 'shortcut';
        resetShortcutState(r);
      } else {
        editMode = nextMode === 'vertex' ? 'vertex' : 'route';
        resetShortcutState(null);
      }
      selectedVertexIdx = -1;
      renderEditorUi();
      renderMapGeometry();
    });
  });

  document.querySelectorAll('#editorShortcutSeg [data-scsub]').forEach((btn) => {
    btn.addEventListener('click', () => {
      const nextSub = btn.dataset.scsub;
      shortcutState.sub = nextSub;
      if (nextSub === 'pick') {
        shortcutState.reqSeq++;
        shortcutState.candidates = [];
        shortcutState.computedSpanKey = '';
        shortcutState.loading = false;
        renderEditorUi();
        renderMapGeometry();
      } else {
        renderMapGeometry();
        refreshShortcutPreview();
      }
    });
  });

  el('scRangeStart').addEventListener('input', () => {
    const r = getSelectedRoute();
    if (!r || !r.points || r.points.length < 2) return;
    shortcutState.activeHandle = 1;
    const raw = Number(el('scRangeStart').value) || 0;
    shortcutState.startIdx = Math.max(0, Math.min(raw, shortcutState.endIdx - 1));
    shortcutState.candidates = [];
    shortcutState.computedSpanKey = '';
    updateShortcutLiveDrag(r, true);
  });
  el('scRangeEnd').addEventListener('input', () => {
    const r = getSelectedRoute();
    if (!r || !r.points || r.points.length < 2) return;
    shortcutState.activeHandle = 2;
    const raw = Number(el('scRangeEnd').value) || 0;
    shortcutState.endIdx = Math.min(r.points.length - 1, Math.max(raw, shortcutState.startIdx + 1));
    shortcutState.candidates = [];
    shortcutState.computedSpanKey = '';
    updateShortcutLiveDrag(r, true);
  });

  el('btnShortcutApply').addEventListener('click', applyShortcutPreview);

  // New Route Choice Modal & Routes New Button
  el('btnPageNew').addEventListener('click', openDrawEntry);
  el('btnChoiceNewRoute').addEventListener('click', () => {
    closeModal('drawChoiceModal');
    createNewRouteFlow();
  });
  el('btnChoiceAi').addEventListener('click', () => {
    closeModal('drawChoiceModal');
    openAiModal();
  });

  // Routes Page
  el('routesSearchInput').addEventListener('input', renderRoutesPage);
  el('btnPageBatch').addEventListener('click', () => {
    if (!workspace.routes.length) {
      showToast('Seçim üçün marşrut yoxdur');
      return;
    }
    batchMode = !batchMode;
    selectedBatchIds.clear();
    renderRoutesPage();
  });
  el('btnBatchSelectAll').addEventListener('click', () => {
    getFilteredRoutes().forEach((r) => selectedBatchIds.add(r.id));
    renderRoutesPage();
  });
  el('btnBatchClearAll').addEventListener('click', () => {
    selectedBatchIds.clear();
    renderRoutesPage();
  });
  el('btnBatchMerge').addEventListener('click', () => {
    const chosenIds = workspace.routes.filter((r) => selectedBatchIds.has(r.id)).map((r) => r.id);
    if (chosenIds.length < 2) {
      showToast('Birləşdirmək üçün ən azı 2 marşrut seçin');
      return;
    }
    openMergeModal(chosenIds);
  });
  // Profiles Switcher & Transfer Modal Controls
  el('btnProfileSwitcher').addEventListener('click', openProfilesModal);
  el('btnQuickNewProfile').addEventListener('click', createNewProfileFlow);
  el('btnModalNewProfile').addEventListener('click', createNewProfileFlow);

  el('btnBatchTransfer').addEventListener('click', openTransferModal);
  el('btnTransferModeCopy').addEventListener('click', () => {
    transferMode = 'copy';
    syncTransferModeUi();
  });
  el('btnTransferModeMove').addEventListener('click', () => {
    transferMode = 'move';
    syncTransferModeUi();
  });
  el('btnTransferNewProfile').addEventListener('click', () => {
    const num = appState.profiles.length + 1;
    openPromptModal('Yeni profil yarat', 'Marşrutların göndəriləcəyi profil adı', `Profil ${num}`, 'Yarat və Göndər', (val) => {
      const name = val.trim() || `Profil ${num}`;
      const newProf = createProfileObject(name, { lastBakName: suggestedBakFilename(name) }, appState.profiles.length);
      appState.profiles.push(newProf);
      executeTransferToProfile(newProf);
    });
  });

  el('btnBatchExportBak').addEventListener('click', () => {
    const chosen = workspace.routes.filter((r) => selectedBatchIds.has(r.id));
    if (!chosen.length) {
      showToast('İxrac üçün ən azı 1 marşrut seçin');
      return;
    }
    const subWs = {
      header: workspace.header,
      settings: workspace.settings,
      extraData: workspace.extraData,
      extraRouteKeys: workspace.extraRouteKeys,
      routes: chosen,
      activeRouteId: chosen[0].id,
    };
    exportBytes(suggestedBakFilename(workspace.name + '_secilmis'), C.buildBakText(subWs, false), null);
  });
  el('btnBatchDelete').addEventListener('click', () => {
    const count = selectedBatchIds.size;
    if (!count) {
      showToast('Silmək üçün ən azı 1 marşrut seçin');
      return;
    }
    openConfirmModal('Seçilmiş marşrutları sil', `${count} seçilmiş marşrut silinsin?`, () => {
      stopPlayback();
      workspace.routes = workspace.routes.filter((r) => !selectedBatchIds.has(r.id));
      if (!workspace.routes.some((r) => r.id === workspace.activeRouteId)) {
        workspace.activeRouteId = workspace.routes[0] ? workspace.routes[0].id : null;
      }
      if (!workspace.routes.some((r) => r.id === workspace.selectedRouteId)) {
        workspace.selectedRouteId = workspace.routes[0] ? workspace.routes[0].id : null;
      }
      selectedVertexIdx = -1;
      batchMode = false;
      selectedBatchIds.clear();
      schedulePersist();
      renderAll(activeTab === 'map');
      showToast(`${count} marşrut silindi`);
    });
  });

  // Settings / File Page & Segmented Tabs
  el('btnTabFile').addEventListener('click', () => switchSettingsSubTab('file'));
  el('btnTabSettings').addEventListener('click', () => switchSettingsSubTab('settings'));
  el('btnPageImport').addEventListener('click', triggerImportPicker);
  el('btnPageNewBak').addEventListener('click', () => {
    if (!workspace.routes.length) {
      resetToNewBakWorkspace();
      return;
    }
    openConfirmModal(
      'Yeni boş .bak yarat',
      `"${workspace.name}" profilindəki marşrutlar təmizlənəcək və sıfırdan boş .bak iş sahəsi açılacaq. Davam edilsin?`,
      resetToNewBakWorkspace
    );
  });
  el('btnPageClearAll').addEventListener('click', () => {
    if (!workspace.routes.length) {
      showToast('Silinəcək marşrut yoxdur');
      return;
    }
    openConfirmModal(
      'Bütün marşrutları sil',
      `"${workspace.name}" profilindəki bütün (${workspace.routes.length}) marşrut silinsin?`,
      () => {
        stopPlayback();
        workspace.routes = [];
        workspace.activeRouteId = null;
        workspace.selectedRouteId = null;
        selectedVertexIdx = -1;
        undoStack = [];
        batchMode = false;
        selectedBatchIds.clear();
        schedulePersist();
        renderAll(false);
        showToast('Bütün marşrutlar silindi');
      }
    );
  });
  el('btnPageOverwriteBak').addEventListener('click', () => {
    if (!workspace.routes.length) return;
    const bakText = C.buildBakText(workspace, false);
    exportBytes(workspace.lastBakName || 'data.bak', bakText, workspace.lastBakUri);
  });
  el('btnPageSaveAsBak').addEventListener('click', () => {
    const bakText = C.buildBakText(workspace, false);
    const sug = workspace.lastBakName && workspace.lastBakName.endsWith('.bak')
      ? workspace.lastBakName
      : 'data.bak';
    exportBytes(sug, bakText, null);
  });
  el('btnPageExportGpx').addEventListener('click', () => {
    const r = getSelectedRoute();
    if (!r) {
      showToast('Seçili marşrut yoxdur');
      return;
    }
    const safeName = (r.name || 'marsrut').replace(/[^a-zA-Z0-9_\-\u00C0-\u024F]/g, '_') + '.gpx';
    exportBytes(safeName, C.buildGpxText([r]), null);
  });
  el('btnPageExportGeoJson').addEventListener('click', () => {
    if (!workspace.routes.length) {
      showToast('İxrac etmək üçün marşrut yoxdur');
      return;
    }
    exportBytes('marsrutlar.geojson', C.buildGeoJsonText(workspace.routes), null);
  });

  el('setMapProvider').addEventListener('change', () => {
    applyMapLayerAndProvider(el('setMapProvider').value, appState.ui.layer || 'street');
    showToast('Xəritə provayderi dəyişdirildi');
  });
  el('btnThemeDark').addEventListener('click', () => applyTheme('dark', true));
  el('btnThemeLight').addEventListener('click', () => applyTheme('light', true));

  function bindSecretToggle(inputId, btnId) {
    el(btnId).addEventListener('click', () => {
      const inp = el(inputId);
      const isVis = inp.type === 'password';
      inp.type = isVis ? 'text' : 'password';
      const btn = el(btnId);
      btn.classList.toggle('active', isVis);
      if (!btn.querySelector('svg')) btn.textContent = isVis ? 'Gizlət' : 'Göstər';
    });
  }
  bindSecretToggle('setGeminiKey', 'btnToggleGeminiKey');
  bindSecretToggle('setGoogleRoutesKey', 'btnToggleGoogleKey');
  bindSecretToggle('aiQuickKeyInput', 'btnToggleAiQuickKey');

  el('setRouteEngine').addEventListener('change', () => {
    appState.ui.routeEngine = el('setRouteEngine').value || 'auto';
    schedulePersist();
    showToast('Marşrut mühərriki yeniləndi');
  });
  el('setGoogleRoutesKey').addEventListener('change', () => {
    appState.ui.googleRoutesKey = sanitizeApiKey(el('setGoogleRoutesKey').value);
    el('setGoogleRoutesKey').value = appState.ui.googleRoutesKey;
    schedulePersist();
  });
  el('btnSaveRouteEngine').addEventListener('click', () => {
    appState.ui.routeEngine = el('setRouteEngine').value || 'auto';
    appState.ui.googleRoutesKey = sanitizeApiKey(el('setGoogleRoutesKey').value);
    el('setGoogleRoutesKey').value = appState.ui.googleRoutesKey;
    persistWorkspaceNow();
    showToast('Mühərrik və Google Routes açarı saxlanıldı');
  });
  el('setGeminiKey').addEventListener('input', () => {
    appState.ui.geminiKey = sanitizeApiKey(el('setGeminiKey').value);
    setGeminiTestStatus('', 'info');
    schedulePersist();
  });
  el('setGeminiKey').addEventListener('change', () => {
    const clean = sanitizeApiKey(el('setGeminiKey').value);
    el('setGeminiKey').value = clean;
    appState.ui.geminiKey = clean;
    persistWorkspaceNow();
  });
  el('setGeminiModel').addEventListener('change', () => {
    appState.ui.geminiModel = el('setGeminiModel').value || 'auto';
    persistWorkspaceNow();
    showToast('Gemini modeli seçildi');
  });
  el('btnTestGeminiKey').addEventListener('click', () => {
    verifyGeminiKey(el('setGeminiKey').value, 'settings');
  });
  el('btnSaveGeminiSettings').addEventListener('click', () => {
    const clean = sanitizeApiKey(el('setGeminiKey').value);
    el('setGeminiKey').value = clean;
    appState.ui.geminiKey = clean;
    appState.ui.geminiModel = el('setGeminiModel').value || 'auto';
    persistWorkspaceNow();
    if (clean) {
      verifyGeminiKey(clean, 'settings');
    } else {
      setGeminiTestStatus('Açar silindi', 'info');
    }
    showToast('Gemini API parametrləri saxlanıldı');
  });

  // Gemini AI Modal Actions
  el('btnAiSaveQuickKey').addEventListener('click', () => {
    verifyGeminiKey(el('aiQuickKeyInput').value, 'modal');
  });
  el('btnAiGoSettings').addEventListener('click', () => {
    closeModal('aiModal');
    switchSettingsSubTab('settings');
    switchTab('settings');
    setTimeout(() => {
      const keyInp = el('setGeminiKey');
      if (keyInp) {
        keyInp.scrollIntoView({ behavior: 'smooth', block: 'center' });
        keyInp.focus();
      }
    }, 220);
  });
  document.querySelectorAll('.ai-sample[data-prompt]').forEach((btn) => {
    btn.addEventListener('click', () => {
      el('aiPromptInput').value = btn.dataset.prompt || '';
      setAiStatus('', false);
    });
  });
  el('btnRunAi').addEventListener('click', runGeminiRouteGenerator);

  ['setSpeed', 'setStride', 'setRepeatCount', 'setRepeatInterval', 'setFloatingSpeed', 'setMockStep'].forEach((id) => {
    el(id).addEventListener('change', () => {
      saveFakeLocationSettings();
      showToast('Parametr avtomatik saxlanıldı');
    });
  });

  // Modals common close
  document.querySelectorAll('[data-close]').forEach((btn) => {
    btn.addEventListener('click', () => closeModal(btn.dataset.close));
  });
  document.querySelectorAll('.modal').forEach((m) => {
    m.addEventListener('click', (ev) => {
      if (ev.target === m) m.classList.remove('open');
    });
  });

  // Import Mode Choice
  el('btnImportAsProfile').addEventListener('click', () => {
    if (pendingImportData) applyImport(pendingImportData, 'profile');
    pendingImportData = null;
    closeModal('importModal');
  });
  el('btnImportMerge').addEventListener('click', () => {
    if (pendingImportData) applyImport(pendingImportData, 'merge');
    pendingImportData = null;
    closeModal('importModal');
  });
  el('btnImportReplace').addEventListener('click', () => {
    if (pendingImportData) applyImport(pendingImportData, 'replace');
    pendingImportData = null;
    closeModal('importModal');
  });

  // Prompt & Confirm Modals
  el('btnPromptCancel').addEventListener('click', () => {
    pendingPromptCb = null;
    closeModal('promptModal');
  });
  el('btnPromptOk').addEventListener('click', () => {
    const cb = pendingPromptCb;
    const val = el('promptInput').value;
    pendingPromptCb = null;
    closeModal('promptModal');
    if (cb) cb(val);
  });
  el('promptInput').addEventListener('keydown', (e) => {
    if (e.key === 'Enter') el('btnPromptOk').click();
  });

  el('btnConfirmCancel').addEventListener('click', () => {
    pendingConfirmCb = null;
    closeModal('confirmModal');
  });
  el('btnConfirmOk').addEventListener('click', () => {
    const cb = pendingConfirmCb;
    pendingConfirmCb = null;
    closeModal('confirmModal');
    if (cb) cb();
  });

  // Optimal Preview Panel Actions
  document.querySelectorAll('#optStrategyBar [data-optstrat]').forEach((btn) => {
    btn.addEventListener('click', () => loadOptStrategy(btn.dataset.optstrat));
  });
  el('btnOptCancel').addEventListener('click', () => closeOptPreview(true));
  el('btnOptCancelFoot').addEventListener('click', () => closeOptPreview(true));
  el('btnOptApply').addEventListener('click', () => {
    const r = getSelectedRoute();
    const cand = optPreview.candidates[optPreview.selectedIdx];
    if (!r || !cand || !cand.coords || cand.coords.length < 2) return;
    pushUndo();
    const origStart = r.points && r.points[0];
    const origEnd = r.points && r.points.length > 0 ? r.points[r.points.length - 1] : origStart;
    const wps = C.cloneJson(cand.waypoints || optPreview.waypoints || []);
    if (wps.length > 0 && origStart) {
      if (C.haversineMeters(origStart.latitude, origStart.longitude, wps[0].latitude, wps[0].longitude) < 350) {
        wps[0].latitude = origStart.latitude;
        wps[0].longitude = origStart.longitude;
      }
      if (!wps[0].name && origStart.name) wps[0].name = origStart.name;
      if (!wps[0].stickTime && origStart.stickTime) wps[0].stickTime = origStart.stickTime;
    }
    if (wps.length > 0 && origEnd) {
      const li = wps.length - 1;
      if (C.haversineMeters(origEnd.latitude, origEnd.longitude, wps[li].latitude, wps[li].longitude) < 350) {
        wps[li].latitude = origEnd.latitude;
        wps[li].longitude = origEnd.longitude;
      }
      if (!wps[li].name && origEnd.name) wps[li].name = origEnd.name;
      if (!wps[li].stickTime && origEnd.stickTime) wps[li].stickTime = origEnd.stickTime;
    }
    coordsToPointsWithWaypoints(r, cand.coords, wps);
    closeOptPreview(false);
    schedulePersist();
    renderAll(true);
    showToast(`Tətbiq edildi: ${cand.label} (${C.formatDistance(cand.distanceMeters)}) · Geri al mümkündür`, 3200);
  });

  // Tools actions
  el('btnOpenOptimize').addEventListener('click', openOptPreview);
  el('btnOpenGoogleMaps').addEventListener('click', () => launchInExternalNav('google'));
  el('btnOpenWaze').addEventListener('click', () => launchInExternalNav('waze'));
  el('btnSaveRename').addEventListener('click', () => {
    const r = getSelectedRoute();
    const nv = el('toolRouteName').value.trim();
    if (!r || !nv) return;
    pushUndo();
    r.name = nv;
    schedulePersist();
    renderAll(false);
    showToast('Ad yeniləndi');
  });
  el('btnReverseRoute').addEventListener('click', () => {
    const r = getSelectedRoute();
    if (!r) return;
    stopPlayback();
    pushUndo();
    const rev = C.reverseRoute(r);
    const idx = workspace.routes.findIndex((x) => x.id === r.id);
    if (idx !== -1) workspace.routes[idx] = rev;
    schedulePersist();
    renderAll(false);
    closeModal('toolsModal');
    showToast('Marşrut istiqaməti tərsinə çevrildi');
  });
  el('btnDuplicateRoute').addEventListener('click', () => {
    const r = getSelectedRoute();
    if (!r) return;
    const copy = C.cloneJson(r);
    copy.id = C.generateId();
    copy.name = r.name + ' (Kopya)';
    workspace.routes.unshift(copy);
    workspace.selectedRouteId = copy.id;
    workspace.activeRouteId = copy.id;
    schedulePersist();
    renderAll(false);
    closeModal('toolsModal');
    showToast('Dublikat yaradıldı');
  });
  el('btnRerouteAll').addEventListener('click', async () => {
    const r = getSelectedRoute();
    if (!r || r.points.length < 2) return;
    stopPlayback();
    pushUndo();
    const wps = C.deriveWaypointsFromRoute(r, 15);
    closeModal('toolsModal');
    const ok = await rerouteFromWaypoints(r, wps, routingProfile === 'straight' ? 'car' : routingProfile);
    if (ok) {
      schedulePersist();
      renderAll(false);
      showToast('Küçələr üzrə yenidən hesablandı');
    }
  });
  el('btnDensify').addEventListener('click', () => {
    const r = getSelectedRoute();
    if (!r || r.points.length < 2) return;
    const m = Math.max(3, parseFloat(el('densifyMeters').value) || 15);
    stopPlayback();
    pushUndo();
    r.points = C.densifyPoints(r.points, m);
    r._waypoints = null;
    C.syncRouteEndpoints(r);
    schedulePersist();
    renderAll(false);
    closeModal('toolsModal');
    showToast(`Sıxlaşdırıldı: ${r.points.length} nöqtə`);
  });
  el('btnSimplify').addEventListener('click', () => {
    const r = getSelectedRoute();
    if (!r || r.points.length <= 2) return;
    const tol = Math.max(1, parseFloat(el('simplifyMeters').value) || 8);
    stopPlayback();
    pushUndo();
    const before = r.points.length;
    r.points = C.simplifyPoints(r.points, tol);
    r._waypoints = null;
    C.syncRouteEndpoints(r);
    schedulePersist();
    renderAll(false);
    closeModal('toolsModal');
    showToast(`Sadələşdirildi: ${before} -> ${r.points.length} nöqtə`);
  });
  el('btnJitterRoute').addEventListener('click', () => {
    const r = getSelectedRoute();
    if (!r || !r.points || r.points.length < 2) {
      showToast('Ən azı 2 nöqtəli marşrut seçin');
      return;
    }
    stopPlayback();
    pushUndo();
    r.points = C.applyGpsJitter(r.points, 2.5);
    r._waypoints = null;
    C.syncRouteEndpoints(r);
    schedulePersist();
    renderAll(false);
    closeModal('toolsModal');
    showToast('Realistik GPS titrəmə (±2.5m) tətbiq olundu');
  });
  el('btnDeleteCurrentRoute').addEventListener('click', () => {
    const r = getSelectedRoute();
    if (!r) return;
    openConfirmModal('Marşrutu sil', `"${r.name}" silinsin?`, () => {
      stopPlayback();
      const idx = workspace.routes.findIndex((x) => x.id === r.id);
      if (idx !== -1) workspace.routes.splice(idx, 1);
      if (workspace.activeRouteId === r.id) workspace.activeRouteId = workspace.routes[0] ? workspace.routes[0].id : null;
      workspace.selectedRouteId = workspace.routes[0] ? workspace.routes[0].id : null;
      selectedVertexIdx = -1;
      schedulePersist();
      closeModal('toolsModal');
      exitMapToRoutes();
      showToast('Marşrut silindi');
    });
  });

  // Vertex modal actions
  el('btnSaveVertex').addEventListener('click', () => {
    const r = getSelectedRoute();
    if (!r || selectedVertexIdx < 0 || !r.points[selectedVertexIdx]) return;
    const lat = parseFloat(el('vtxLat').value);
    const lon = parseFloat(el('vtxLon').value);
    if (!Number.isFinite(lat) || !Number.isFinite(lon) || Math.abs(lat) > 90 || Math.abs(lon) > 180) {
      showToast('Etibarlı koordinat daxil edin');
      return;
    }
    pushUndo();
    const p = r.points[selectedVertexIdx];
    p.latitude = lat;
    p.longitude = lon;
    p.stickTime = Math.max(0, Math.trunc(Number(el('vtxStick').value) || 0));
    const nm = el('vtxName').value.trim();
    if (nm) p.name = nm;
    else delete p.name;
    r._waypoints = null;
    C.syncRouteEndpoints(r);
    schedulePersist();
    closeModal('vertexModal');
    renderAll(false);
    showToast('Nöqtə yeniləndi');
  });
  el('btnInsertAfterVtx').addEventListener('click', () => {
    closeModal('vertexModal');
    insertAfterVertex(selectedVertexIdx);
  });
  el('btnDeleteVertex').addEventListener('click', () => {
    closeModal('vertexModal');
    deleteVertexAt(selectedVertexIdx);
  });
  el('btnTrimBefore').addEventListener('click', () => {
    const r = getSelectedRoute();
    if (!r || selectedVertexIdx <= 0) {
      showToast('Bu başlanğıc nöqtəsidir');
      return;
    }
    pushUndo();
    r.points = r.points.slice(selectedVertexIdx);
    selectedVertexIdx = -1;
    r._waypoints = null;
    C.syncRouteEndpoints(r);
    schedulePersist();
    closeModal('vertexModal');
    renderAll(false);
    showToast('Əvvəlki hissə kəsildi');
  });
  el('btnTrimAfter').addEventListener('click', () => {
    const r = getSelectedRoute();
    if (!r || selectedVertexIdx >= r.points.length - 1) {
      showToast('Bu sonuncu nöqtədir');
      return;
    }
    pushUndo();
    r.points = r.points.slice(0, selectedVertexIdx + 1);
    selectedVertexIdx = -1;
    r._waypoints = null;
    C.syncRouteEndpoints(r);
    schedulePersist();
    closeModal('vertexModal');
    renderAll(false);
    showToast('Sonrakı hissə kəsildi');
  });

  // Merge
  el('btnDoMerge').addEventListener('click', executeMerge);

  window.addEventListener('visibilitychange', () => {
    if (document.visibilityState === 'hidden') persistWorkspaceNow();
  });
  window.addEventListener('pagehide', persistWorkspaceNow);

  // --- Init ---
  applyTheme(appState.ui.theme || 'dark', false);
  applyMapLayerAndProvider(appState.ui.provider || 'google', appState.ui.layer || 'dark');
  renderRoutesPage();
  renderMapViewCard();
  updateChromeVisibility();
})();
