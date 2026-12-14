(function (global) {
  'use strict';

  const DEFAULT_HEADER = {
    AppPackageName: 'com.lerist.fakelocation',
    AppVersionCode: '1702',
    AppVersionName: '1.5.2',
    Language: 'ru',
    Version: '1.1',
  };

  const DEFAULT_ROUTE_SETTINGS = {
    working_speed: 30.0,
    mock_stride_frequency: 2.5,
    mock_floating_speed: true,
    is_mock_step: false,
    mock_repeat_count: -1,
    mock_repeat_interval: 0,
  };

  let _lastGenId = 0;
  function generateId(offset) {
    const base = Date.now() + Math.trunc(Number(offset) || 0);
    _lastGenId = base > _lastGenId ? base : _lastGenId + 1;
    return String(_lastGenId);
  }

  function cloneJson(obj) {
    return JSON.parse(JSON.stringify(obj));
  }

  function normalizePoint(raw, fallbackId) {
    const lat = Number(raw && raw.latitude);
    const lon = Number(raw && raw.longitude);
    const pt = {
      altitude: Number.isFinite(Number(raw && raw.altitude)) ? Number(raw.altitude) : 0.0,
      city: typeof (raw && raw.city) === 'string' ? raw.city : '',
      from: Number.isFinite(Number(raw && raw.from)) ? Math.trunc(Number(raw.from)) : 0,
      id: (raw && raw.id != null && String(raw.id) !== '') ? String(raw.id) : String(fallbackId || generateId()),
      latitude: Number.isFinite(lat) ? lat : 0.0,
      longitude: Number.isFinite(lon) ? lon : 0.0,
      stability: Number.isFinite(Number(raw && raw.stability)) ? Math.trunc(Number(raw.stability)) : 0,
      stickTime: Number.isFinite(Number(raw && raw.stickTime)) ? Math.trunc(Number(raw.stickTime)) : 0,
    };
    if (raw && typeof raw.name === 'string' && raw.name.length > 0) {
      pt.name = raw.name;
    }
    if (raw && typeof raw.address === 'string' && raw.address.length > 0) {
      pt.address = raw.address;
    }
    if (raw && typeof raw.country === 'string' && raw.country.length > 0) {
      pt.country = raw.country;
    }
    return pt;
  }

  function createEmptyRoute(name, points, existingId) {
    const rid = existingId ? String(existingId) : generateId();
    const normPts = Array.isArray(points) && points.length > 0
      ? points.map((p, idx) => normalizePoint(p, rid))
      : [];
    const startPt = normPts.length > 0
      ? normalizePoint(normPts[0], rid)
      : normalizePoint({ latitude: 40.4093, longitude: 49.8671, name: 'Başlanğıc' }, rid);
    const endPt = normPts.length > 0
      ? normalizePoint(normPts[normPts.length - 1], rid)
      : normalizePoint(startPt, rid);

    return {
      id: rid,
      name: (name && String(name).trim()) || 'Yeni Marşrut',
      stability: 0,
      stickTime: 0,
      startPoint: startPt,
      endPoint: endPt,
      points: normPts,
      _waypoints: null,
    };
  }

  function normalizeRoute(raw, indexHint) {
    if (!raw || typeof raw !== 'object') return null;
    const rid = raw.id != null && String(raw.id) !== ''
      ? String(raw.id)
      : generateId(indexHint || 0);

    let pts = Array.isArray(raw.points)
      ? raw.points
          .filter((p) => p && Number.isFinite(Number(p.latitude)) && Number.isFinite(Number(p.longitude)))
          .map((p) => normalizePoint(p, rid))
      : [];

    if (pts.length === 0 && raw.startPoint && Number.isFinite(Number(raw.startPoint.latitude))) {
      pts.push(normalizePoint(raw.startPoint, rid));
    }
    if (pts.length === 1 && raw.endPoint && Number.isFinite(Number(raw.endPoint.latitude))) {
      const ep = normalizePoint(raw.endPoint, rid);
      if (ep.latitude !== pts[0].latitude || ep.longitude !== pts[0].longitude) {
        pts.push(ep);
      }
    }

    const startPoint = raw.startPoint && Number.isFinite(Number(raw.startPoint.latitude))
      ? normalizePoint(raw.startPoint, rid)
      : (pts[0] ? normalizePoint(pts[0], rid) : normalizePoint({ latitude: 40.4093, longitude: 49.8671 }, rid));

    const endPoint = raw.endPoint && Number.isFinite(Number(raw.endPoint.latitude))
      ? normalizePoint(raw.endPoint, rid)
      : (pts[pts.length - 1] ? normalizePoint(pts[pts.length - 1], rid) : normalizePoint(startPoint, rid));

    if (pts.length > 0) {
      if (!pts[0].name && startPoint.name) pts[0].name = startPoint.name;
      if (!pts[pts.length - 1].name && endPoint.name) pts[pts.length - 1].name = endPoint.name;
    }

    return {
      id: rid,
      name: (typeof raw.name === 'string' && raw.name.trim()) ? raw.name.trim() : 'Adsız Marşrut',
      stability: Number.isFinite(Number(raw.stability)) ? Math.trunc(Number(raw.stability)) : 0,
      stickTime: Number.isFinite(Number(raw.stickTime)) ? Math.trunc(Number(raw.stickTime)) : 0,
      startPoint: startPoint,
      endPoint: endPoint,
      points: pts,
      _waypoints: Array.isArray(raw._waypoints) ? cloneJson(raw._waypoints) : null,
    };
  }

  function syncRouteEndpoints(route) {
    if (!route) return route;
    if (!Array.isArray(route.points)) route.points = [];
    if (route.points.length > 0) {
      const first = route.points[0];
      const last = route.points[route.points.length - 1];
      const prevStartName = route.startPoint && route.startPoint.name;
      const prevEndName = route.endPoint && route.endPoint.name;
      route.startPoint = normalizePoint(first, route.id);
      if (!route.startPoint.name && prevStartName) route.startPoint.name = prevStartName;
      route.endPoint = normalizePoint(last, route.id);
      if (!route.endPoint.name && prevEndName) route.endPoint.name = prevEndName;
      if (!route.endPoint.id) route.endPoint.id = String(route.id);
    }
    return route;
  }

  function stripInternalRoute(route) {
    syncRouteEndpoints(route);
    const exportPoints = route.points.map((p) => {
      const clean = {
        altitude: Number.isFinite(Number(p.altitude)) ? Number(p.altitude) : 0.0,
        city: typeof p.city === 'string' ? p.city : '',
        from: Number.isFinite(Number(p.from)) ? Math.trunc(Number(p.from)) : 0,
        id: String(p.id || route.id),
        latitude: Number(p.latitude),
        longitude: Number(p.longitude),
        stability: Number.isFinite(Number(p.stability)) ? Math.trunc(Number(p.stability)) : 0,
        stickTime: Number.isFinite(Number(p.stickTime)) ? Math.trunc(Number(p.stickTime)) : 0,
      };
      if (typeof p.name === 'string' && p.name.length > 0) clean.name = p.name;
      if (typeof p.address === 'string' && p.address.length > 0) clean.address = p.address;
      if (typeof p.country === 'string' && p.country.length > 0) clean.country = p.country;
      return clean;
    });

    const cleanStart = normalizePoint(route.startPoint, route.id);
    const cleanEnd = normalizePoint(route.endPoint, route.id);

    return {
      endPoint: cleanEnd,
      id: String(route.id),
      name: String(route.name || 'Marşrut'),
      points: exportPoints,
      stability: Number.isFinite(Number(route.stability)) ? Math.trunc(Number(route.stability)) : 0,
      startPoint: cleanStart,
      stickTime: Number.isFinite(Number(route.stickTime)) ? Math.trunc(Number(route.stickTime)) : 0,
    };
  }

  function parseBakText(text) {
    let parsed;
    try {
      parsed = JSON.parse(text);
    } catch (e) {
      throw new Error('JSON oxuna bilmədi: fayl etibarlı .bak deyil.');
    }
    if (!parsed || typeof parsed !== 'object' || !parsed.data || !parsed.data.route) {
      throw new Error('Bu faylda Fake Location marşrut strukturu (data.route) tapılmadı.');
    }

    const header = Object.assign({}, DEFAULT_HEADER, parsed.header || {});
    const rawRouteBlock = parsed.data.route || {};

    const settings = {
      working_speed: Number.isFinite(Number(rawRouteBlock.working_speed))
        ? Number(rawRouteBlock.working_speed) : DEFAULT_ROUTE_SETTINGS.working_speed,
      mock_stride_frequency: Number.isFinite(Number(rawRouteBlock.mock_stride_frequency))
        ? Number(rawRouteBlock.mock_stride_frequency) : DEFAULT_ROUTE_SETTINGS.mock_stride_frequency,
      mock_floating_speed: typeof rawRouteBlock.mock_floating_speed === 'boolean'
        ? rawRouteBlock.mock_floating_speed : DEFAULT_ROUTE_SETTINGS.mock_floating_speed,
      is_mock_step: typeof rawRouteBlock.is_mock_step === 'boolean'
        ? rawRouteBlock.is_mock_step : DEFAULT_ROUTE_SETTINGS.is_mock_step,
      mock_repeat_count: Number.isFinite(Number(rawRouteBlock.mock_repeat_count))
        ? Math.trunc(Number(rawRouteBlock.mock_repeat_count)) : DEFAULT_ROUTE_SETTINGS.mock_repeat_count,
      mock_repeat_interval: Number.isFinite(Number(rawRouteBlock.mock_repeat_interval))
        ? Math.trunc(Number(rawRouteBlock.mock_repeat_interval)) : DEFAULT_ROUTE_SETTINGS.mock_repeat_interval,
    };

    const extraData = {};
    Object.keys(parsed.data).forEach((k) => {
      if (k !== 'route') extraData[k] = cloneJson(parsed.data[k]);
    });

    const extraRouteKeys = {};
    const knownRouteBlockKeys = new Set([
      'history_route', 'current_route',
      'working_speed', 'mock_stride_frequency', 'mock_floating_speed',
      'is_mock_step', 'mock_repeat_count', 'mock_repeat_interval',
    ]);
    Object.keys(rawRouteBlock).forEach((k) => {
      if (!knownRouteBlockKeys.has(k)) extraRouteKeys[k] = cloneJson(rawRouteBlock[k]);
    });

    const routes = [];
    const byId = new Map();

    const historyList = Array.isArray(rawRouteBlock.history_route) ? rawRouteBlock.history_route : [];
    historyList.forEach((rawR, idx) => {
      const r = normalizeRoute(rawR, idx);
      if (r) {
        if (byId.has(r.id)) {
          r.id = generateId(idx + 100);
        }
        byId.set(r.id, r);
        routes.push(r);
      }
    });

    let activeRouteId = null;
    if (rawRouteBlock.current_route && typeof rawRouteBlock.current_route === 'object') {
      const cr = normalizeRoute(rawRouteBlock.current_route, routes.length + 1);
      if (cr) {
        if (byId.has(cr.id)) {
          const existing = byId.get(cr.id);
          // Prefer current_route if existing had fewer points, else keep id match
          if (cr.points.length >= existing.points.length) {
            Object.assign(existing, cr);
          }
          activeRouteId = existing.id;
        } else {
          byId.set(cr.id, cr);
          routes.unshift(cr);
          activeRouteId = cr.id;
        }
      }
    }

    if (!activeRouteId && routes.length > 0) {
      activeRouteId = routes[0].id;
    }

    return {
      header,
      settings,
      extraData,
      extraRouteKeys,
      routes,
      activeRouteId,
    };
  }

  function buildBakText(workspace, pretty) {
    const header = Object.assign({}, DEFAULT_HEADER, workspace.header || {});
    const settings = Object.assign({}, DEFAULT_ROUTE_SETTINGS, workspace.settings || {});
    const routes = Array.isArray(workspace.routes) ? workspace.routes : [];

    const exportedHistory = routes.map(stripInternalRoute);
    let activeExport = null;
    if (workspace.activeRouteId) {
      const found = routes.find((r) => r.id === workspace.activeRouteId);
      if (found) activeExport = stripInternalRoute(found);
    }
    if (!activeExport && exportedHistory.length > 0) {
      activeExport = cloneJson(exportedHistory[0]);
    }

    const routeBlock = Object.assign(
      {},
      workspace.extraRouteKeys || {},
      {
        history_route: exportedHistory,
        mock_stride_frequency: Number(settings.mock_stride_frequency),
        working_speed: Number(settings.working_speed),
        mock_floating_speed: Boolean(settings.mock_floating_speed),
        is_mock_step: Boolean(settings.is_mock_step),
        mock_repeat_count: Math.trunc(Number(settings.mock_repeat_count)),
        mock_repeat_interval: Math.trunc(Number(settings.mock_repeat_interval)),
      }
    );

    if (activeExport) {
      routeBlock.current_route = activeExport;
    }

    const dataObj = Object.assign({}, workspace.extraData || {}, {
      route: routeBlock,
    });

    const out = {
      header: header,
      data: dataObj,
    };

    return pretty ? JSON.stringify(out, null, 2) : JSON.stringify(out);
  }

  function haversineMeters(lat1, lon1, lat2, lon2) {
    const R = 6371000;
    const toRad = Math.PI / 180;
    const dLat = (lat2 - lat1) * toRad;
    const dLon = (lon2 - lon1) * toRad;
    const a = Math.sin(dLat / 2) * Math.sin(dLat / 2)
      + Math.cos(lat1 * toRad) * Math.cos(lat2 * toRad)
      * Math.sin(dLon / 2) * Math.sin(dLon / 2);
    return 2 * R * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
  }

  function routeDistanceMeters(points) {
    if (!Array.isArray(points) || points.length < 2) return 0;
    let total = 0;
    for (let i = 0; i < points.length - 1; i++) {
      total += haversineMeters(
        points[i].latitude,
        points[i].longitude,
        points[i + 1].latitude,
        points[i + 1].longitude
      );
    }
    return total;
  }

  function formatDistance(meters) {
    if (!Number.isFinite(meters) || meters < 1) return '0 m';
    if (meters < 1000) return Math.round(meters) + ' m';
    return (meters / 1000).toFixed(2) + ' km';
  }

  function formatDuration(seconds) {
    if (!Number.isFinite(seconds) || seconds <= 0) return '0 dəq';
    const mins = Math.round(seconds / 60);
    if (mins < 60) return mins + ' dəq';
    const h = Math.floor(mins / 60);
    const m = mins % 60;
    return m > 0 ? `${h} s ${m} dəq` : `${h} saat`;
  }

  function densifyPoints(points, stepMeters) {
    if (!Array.isArray(points) || points.length < 2) return cloneJson(points || []);
    const maxSeg = Math.max(3, Number(stepMeters) || 15);
    const out = [cloneJson(points[0])];
    let idCounter = Date.now();

    for (let i = 0; i < points.length - 1; i++) {
      const a = points[i];
      const b = points[i + 1];
      const d = haversineMeters(a.latitude, a.longitude, b.latitude, b.longitude);
      if (d > maxSeg) {
        const steps = Math.ceil(d / maxSeg);
        for (let k = 1; k < steps; k++) {
          const t = k / steps;
          out.push(normalizePoint({
            altitude: a.altitude + (b.altitude - a.altitude) * t,
            city: a.city || b.city || '',
            from: 0,
            id: b.id || String(idCounter),
            latitude: a.latitude + (b.latitude - a.latitude) * t,
            longitude: a.longitude + (b.longitude - a.longitude) * t,
            stability: 0,
            stickTime: 0,
          }, b.id));
        }
      }
      out.push(cloneJson(b));
    }
    return out;
  }

  function pointToSegmentDistMeters(p, a, b) {
    const cosLat = Math.cos(((a.latitude + b.latitude) * 0.5) * (Math.PI / 180));
    const kx = 111320 * cosLat;
    const ky = 110540;
    const px = (p.longitude - a.longitude) * kx;
    const py = (p.latitude - a.latitude) * ky;
    const bx = (b.longitude - a.longitude) * kx;
    const by = (b.latitude - a.latitude) * ky;
    const lenSq = bx * bx + by * by;
    if (lenSq === 0) return Math.hypot(px, py);
    let t = (px * bx + py * by) / lenSq;
    t = Math.max(0, Math.min(1, t));
    return Math.hypot(px - t * bx, py - t * by);
  }

  function simplifyPoints(points, toleranceMeters) {
    if (!Array.isArray(points) || points.length <= 2) return cloneJson(points || []);
    const tol = Math.max(1, Number(toleranceMeters) || 8);

    // Keep endpoints and any points that have stickTime > 0 or custom names
    const keep = new Uint8Array(points.length);
    keep[0] = 1;
    keep[points.length - 1] = 1;
    for (let i = 1; i < points.length - 1; i++) {
      if ((points[i].stickTime && points[i].stickTime > 0) || points[i].name) {
        keep[i] = 1;
      }
    }

    function dp(start, end) {
      if (end - start <= 1) return;
      let maxDist = -1;
      let maxIdx = -1;
      for (let i = start + 1; i < end; i++) {
        const d = pointToSegmentDistMeters(points[i], points[start], points[end]);
        if (d > maxDist) {
          maxDist = d;
          maxIdx = i;
        }
      }
      if (maxDist > tol && maxIdx !== -1) {
        keep[maxIdx] = 1;
        dp(start, maxIdx);
        dp(maxIdx, end);
      }
    }

    // Run DP between locked anchor points
    let prev = 0;
    for (let i = 1; i < points.length; i++) {
      if (keep[i]) {
        dp(prev, i);
        prev = i;
      }
    }

    const res = [];
    for (let i = 0; i < points.length; i++) {
      if (keep[i]) res.push(cloneJson(points[i]));
    }
    return res;
  }

  function reverseRoute(route) {
    const revPts = cloneJson(route.points || []).reverse();
    const copy = cloneJson(route);
    copy.points = revPts;
    if (Array.isArray(copy._waypoints)) {
      copy._waypoints = copy._waypoints.slice().reverse();
    }
    const oldStart = copy.startPoint;
    copy.startPoint = copy.endPoint ? cloneJson(copy.endPoint) : (revPts[0] ? cloneJson(revPts[0]) : oldStart);
    copy.endPoint = oldStart ? cloneJson(oldStart) : (revPts[revPts.length - 1] ? cloneJson(revPts[revPts.length - 1]) : copy.startPoint);
    syncRouteEndpoints(copy);
    return copy;
  }

  function deriveWaypointsFromRoute(route, maxHandles) {
    if (!route || !Array.isArray(route.points) || route.points.length === 0) return [];
    if (Array.isArray(route._waypoints) && route._waypoints.length >= 2) {
      return cloneJson(route._waypoints);
    }
    const pts = route.points;
    if (pts.length === 1) {
      return [{ latitude: pts[0].latitude, longitude: pts[0].longitude, name: pts[0].name || '' }];
    }

    // Check if Fake Location recorded segment ID transitions
    const idChanges = [0];
    for (let i = 1; i < pts.length; i++) {
      if (pts[i].id !== pts[i - 1].id) {
        idChanges.push(i);
      }
    }
    if (idChanges[idChanges.length - 1] !== pts.length - 1) {
      idChanges.push(pts.length - 1);
    }

    const limit = maxHandles || 12;
    let indices = idChanges;
    if (indices.length < 2 || indices.length > limit) {
      // Fallback: simplify geometrically then sample evenly up to limit
      const simplified = simplifyPoints(pts, 45);
      if (simplified.length <= limit) {
        return simplified.map((p) => ({
          latitude: p.latitude,
          longitude: p.longitude,
          name: p.name || '',
        }));
      }
      const wps = [];
      for (let k = 0; k < limit; k++) {
        const idx = Math.round((k / (limit - 1)) * (simplified.length - 1));
        wps.push({
          latitude: simplified[idx].latitude,
          longitude: simplified[idx].longitude,
          name: simplified[idx].name || '',
        });
      }
      return wps;
    }

    return indices.map((idx) => ({
      latitude: pts[idx].latitude,
      longitude: pts[idx].longitude,
      name: pts[idx].name || '',
    }));
  }

  function parseCoordInput(raw) {
    if (!raw || typeof raw !== 'string') return null;
    const s = raw.trim();

    // Google Maps @lat,lng or !3dlat!4dlng or q=lat,lng
    let m = s.match(/@(-?\d+(?:\.\d+)?)\s*,\s*(-?\d+(?:\.\d+)?)/);
    if (!m) m = s.match(/!3d(-?\d+(?:\.\d+)?)!4d(-?\d+(?:\.\d+)?)/);
    if (!m) m = s.match(/[?&](?:q|ll|query|destination|origin)=(-?\d+(?:\.\d+)?)\s*(?:,|%2C)\s*(-?\d+(?:\.\d+)?)/i);
    if (!m) m = s.match(/^(-?\d+(?:\.\d+)?)\s*[,;\s]+\s*(-?\d+(?:\.\d+)?)$/);

    if (m) {
      const lat = parseFloat(m[1]);
      const lon = parseFloat(m[2]);
      if (Number.isFinite(lat) && Number.isFinite(lon) && Math.abs(lat) <= 90 && Math.abs(lon) <= 180) {
        return { latitude: lat, longitude: lon };
      }
    }
    return null;
  }

  function escapeXml(str) {
    return String(str || '')
      .replace(/&/g, '&amp;')
      .replace(/</g, '&lt;')
      .replace(/>/g, '&gt;')
      .replace(/"/g, '&quot;')
      .replace(/'/g, '&apos;');
  }

  function buildGpxText(routes) {
    const list = Array.isArray(routes) ? routes : [routes];
    const lines = [
      '<?xml version="1.0" encoding="UTF-8"?>',
      '<gpx version="1.1" creator="MarsrutStudiyasi" xmlns="http://www.topografix.com/GPX/1/1">',
    ];
    list.forEach((r) => {
      if (!r || !r.points || r.points.length === 0) return;
      lines.push('  <trk>');
      lines.push(`    <name>${escapeXml(r.name)}</name>`);
      lines.push('    <trkseg>');
      r.points.forEach((p) => {
        lines.push(`      <trkpt lat="${p.latitude}" lon="${p.longitude}"><ele>${p.altitude || 0}</ele></trkpt>`);
      });
      lines.push('    </trkseg>');
      lines.push('  </trk>');
    });
    lines.push('</gpx>');
    return lines.join('\n');
  }

  function parseGpxText(xmlText, fallbackName) {
    const doc = new DOMParser().parseFromString(xmlText, 'text/xml');
    if (doc.querySelector('parsererror')) {
      throw new Error('GPX faylı oxuna bilmədi.');
    }
    const routes = [];
    const trks = Array.from(doc.querySelectorAll('trk'));
    trks.forEach((trk, idx) => {
      const nameEl = trk.querySelector('name');
      const name = (nameEl && nameEl.textContent.trim()) || `${fallbackName || 'GPX Marşrut'} ${idx + 1}`;
      const pts = Array.from(trk.querySelectorAll('trkpt')).map((el, i) => ({
        latitude: parseFloat(el.getAttribute('lat')),
        longitude: parseFloat(el.getAttribute('lon')),
        altitude: parseFloat((el.querySelector('ele') && el.querySelector('ele').textContent) || '0') || 0,
        id: generateId(idx * 1000 + i),
      })).filter((p) => Number.isFinite(p.latitude) && Number.isFinite(p.longitude));
      if (pts.length > 0) {
        routes.push(createEmptyRoute(name, pts, generateId(idx)));
      }
    });

    if (routes.length === 0) {
      const rtes = Array.from(doc.querySelectorAll('rte'));
      rtes.forEach((rte, idx) => {
        const nameEl = rte.querySelector('name');
        const name = (nameEl && nameEl.textContent.trim()) || `${fallbackName || 'GPX Marşrut'} ${idx + 1}`;
        const pts = Array.from(rte.querySelectorAll('rtept')).map((el, i) => ({
          latitude: parseFloat(el.getAttribute('lat')),
          longitude: parseFloat(el.getAttribute('lon')),
          altitude: 0,
          id: generateId(idx * 1000 + i),
        })).filter((p) => Number.isFinite(p.latitude) && Number.isFinite(p.longitude));
        if (pts.length > 0) {
          routes.push(createEmptyRoute(name, pts, generateId(idx)));
        }
      });
    }

    if (routes.length === 0) {
      const wpts = Array.from(doc.querySelectorAll('wpt')).map((el, i) => ({
        latitude: parseFloat(el.getAttribute('lat')),
        longitude: parseFloat(el.getAttribute('lon')),
        name: (el.querySelector('name') && el.querySelector('name').textContent.trim()) || '',
        id: generateId(i),
      })).filter((p) => Number.isFinite(p.latitude) && Number.isFinite(p.longitude));
      if (wpts.length > 0) {
        routes.push(createEmptyRoute(fallbackName || 'GPX Marşrut', wpts));
      }
    }

    if (routes.length === 0) {
      throw new Error('GPX faylında marşrut nöqtələri tapılmadı.');
    }
    return routes;
  }

  function buildGeoJsonText(routes) {
    const list = Array.isArray(routes) ? routes : [routes];
    const features = list.filter((r) => r && r.points && r.points.length > 0).map((r) => ({
      type: 'Feature',
      properties: {
        id: r.id,
        name: r.name,
        pointCount: r.points.length,
        distanceMeters: Math.round(routeDistanceMeters(r.points)),
      },
      geometry: {
        type: 'LineString',
        coordinates: r.points.map((p) => [p.longitude, p.latitude]),
      },
    }));
    return JSON.stringify({
      type: 'FeatureCollection',
      features: features,
    }, null, 2);
  }

  function parseGeoJsonText(text, fallbackName) {
    let gj;
    try {
      gj = JSON.parse(text);
    } catch (e) {
      throw new Error('GeoJSON oxuna bilmədi.');
    }
    const features = gj.type === 'FeatureCollection'
      ? (gj.features || [])
      : (gj.type === 'Feature' ? [gj] : [{ type: 'Feature', properties: {}, geometry: gj }]);

    const routes = [];
    features.forEach((f, idx) => {
      if (!f || !f.geometry) return;
      const g = f.geometry;
      const baseName = (f.properties && f.properties.name) || `${fallbackName || 'GeoJSON'} ${idx + 1}`;
      const extractLine = (coords, suffix) => {
        const pts = (coords || []).map((c, i) => ({
          longitude: Number(c[0]),
          latitude: Number(c[1]),
          altitude: c.length > 2 ? (Number(c[2]) || 0) : 0,
          id: generateId(idx * 1000 + i),
        })).filter((p) => Number.isFinite(p.latitude) && Number.isFinite(p.longitude));
        if (pts.length > 0) {
          routes.push(createEmptyRoute(suffix ? `${baseName} (${suffix})` : baseName, pts, generateId(idx)));
        }
      };
      if (g.type === 'LineString') {
        extractLine(g.coordinates);
      } else if (g.type === 'MultiLineString') {
        (g.coordinates || []).forEach((line, li) => extractLine(line, String(li + 1)));
      }
    });

    if (routes.length === 0) {
      throw new Error('GeoJSON daxilində LineString marşrut tapılmadı.');
    }
    return routes;
  }

  function applyGpsJitter(points, maxMeters) {
    if (!Array.isArray(points) || points.length <= 2) return cloneJson(points || []);
    const amp = Math.max(0.5, Math.min(25, Number(maxMeters) || 2.5));
    const out = cloneJson(points);
    let driftLat = 0;
    let driftLon = 0;

    for (let i = 1; i < out.length - 1; i++) {
      const p = out[i];
      if ((p.stickTime && p.stickTime > 0) || p.name) {
        driftLat *= 0.4;
        driftLon *= 0.4;
        continue;
      }
      // Smooth low-pass GPS drift in meters
      driftLat = 0.6 * driftLat + 0.4 * ((Math.random() * 2 - 1) * amp);
      driftLon = 0.6 * driftLon + 0.4 * ((Math.random() * 2 - 1) * amp);
      const cosLat = Math.max(0.2, Math.cos((p.latitude * Math.PI) / 180));
      p.latitude = Number((p.latitude + driftLat / 111320).toFixed(7));
      p.longitude = Number((p.longitude + driftLon / (111320 * cosLat)).toFixed(7));
    }
    return out;
  }

  function buildCumulativeDistances(points) {
    const cum = [0];
    if (!Array.isArray(points) || points.length < 2) return cum;
    for (let i = 1; i < points.length; i++) {
      const prev = points[i - 1];
      const cur = points[i];
      cum.push(cum[i - 1] + haversineMeters(prev.latitude, prev.longitude, cur.latitude, cur.longitude));
    }
    return cum;
  }

  function sampleAtDistance(points, cumDists, targetMeters) {
    if (!Array.isArray(points) || points.length === 0) return null;
    if (points.length === 1 || targetMeters <= 0) {
      return { latitude: points[0].latitude, longitude: points[0].longitude, bearing: 0 };
    }
    const total = cumDists[cumDists.length - 1];
    if (targetMeters >= total) {
      const last = points[points.length - 1];
      return { latitude: last.latitude, longitude: last.longitude, bearing: 0 };
    }
    let lo = 0;
    let hi = cumDists.length - 1;
    while (lo < hi - 1) {
      const mid = (lo + hi) >> 1;
      if (cumDists[mid] <= targetMeters) lo = mid;
      else hi = mid;
    }
    const segStart = cumDists[lo];
    const segLen = cumDists[hi] - segStart;
    const t = segLen > 0 ? (targetMeters - segStart) / segLen : 0;
    const a = points[lo];
    const b = points[hi];
    return {
      latitude: a.latitude + (b.latitude - a.latitude) * t,
      longitude: a.longitude + (b.longitude - a.longitude) * t,
      bearing: Math.atan2(b.longitude - a.longitude, b.latitude - a.latitude) * (180 / Math.PI),
    };
  }

  function decodePolyline(str, precision) {
    if (!str || typeof str !== 'string') return [];
    const factor = precision || 1e6;
    const out = [];
    let index = 0;
    let lat = 0;
    let lon = 0;
    while (index < str.length) {
      for (let k = 0; k < 2; k++) {
        let shift = 0;
        let result = 0;
        let byte;
        do {
          if (index >= str.length) return out;
          byte = str.charCodeAt(index++) - 63;
          result |= (byte & 0x1f) << shift;
          shift += 5;
        } while (byte >= 0x20);
        const delta = (result & 1) ? ~(result >> 1) : (result >> 1);
        if (k === 0) lat += delta;
        else lon += delta;
      }
      out.push({ latitude: lat / factor, longitude: lon / factor });
    }
    return out;
  }

  global.BakCodec = {
    DEFAULT_HEADER,
    DEFAULT_ROUTE_SETTINGS,
    generateId,
    cloneJson,
    normalizePoint,
    createEmptyRoute,
    syncRouteEndpoints,
    parseBakText,
    buildBakText,
    haversineMeters,
    routeDistanceMeters,
    formatDistance,
    formatDuration,
    densifyPoints,
    simplifyPoints,
    reverseRoute,
    deriveWaypointsFromRoute,
    parseCoordInput,
    buildGpxText,
    parseGpxText,
    buildGeoJsonText,
    parseGeoJsonText,
    applyGpsJitter,
    buildCumulativeDistances,
    sampleAtDistance,
    decodePolyline,
  };
})(window);
