/*
 * 世界图谱的纯算法层：不碰 DOM，可在浏览器和 Node 里运行。
 * 负责：数据规范化/自检、站牌编号、示意图草稿排布、换乘识别、最短路、位置图范围。
 */
(function (root, factory) {
  if (typeof module === 'object' && module.exports) module.exports = factory();
  else root.WorldCore = factory();
})(typeof globalThis !== 'undefined' ? globalThis : this, function () {
  'use strict';

  const STATUS = Object.freeze({
    built: Object.freeze({ label: '已建成', dash: '', rank: 0 }),
    building: Object.freeze({ label: '建设中', dash: '12 7', rank: 1 }),
    planned: Object.freeze({ label: '规划中', dash: '3 8', rank: 2 })
  });

  const KIND = Object.freeze({
    station: Object.freeze({ label: '车站', icon: '●' }),
    building: Object.freeze({ label: '建筑', icon: '▦' }),
    landmark: Object.freeze({ label: '地标', icon: '◆' }),
    area: Object.freeze({ label: '区域', icon: '▢' }),
    other: Object.freeze({ label: '其他', icon: '•' })
  });

  const PALETTE = Object.freeze(['#ef7c8e', '#55b7d4', '#8e8fe0', '#e6a95b', '#62b993', '#b987d6', '#e08368', '#7d9e68']);
  const LABEL_SIDES = Object.freeze(['top', 'bottom', 'left', 'right']);
  const CODE_RE = /^\d{2}-\d{2}$/;
  const RIDE_COST = 10;
  const TRANSFER_COST = 30;

  function escapeHtml(value) {
    return String(value === undefined || value === null ? '' : value).replace(/[&<>"']/g, function (c) {
      return { '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c];
    });
  }

  function pad2(n) { return String(n).padStart(2, '0'); }

  function asFinite(value) {
    if (value === null || value === undefined || value === '' || typeof value === 'boolean') return null;
    const n = Number(value);
    return Number.isFinite(n) ? n : null;
  }

  function normalizeLineId(value) {
    if (value === null || value === undefined) return null;
    const s = String(value).trim();
    if (!/^\d{1,2}$/.test(s)) return null;
    const n = Number(s);
    return n >= 1 && n <= 99 ? pad2(n) : null;
  }

  function safeColor(value, fallback) {
    const s = typeof value === 'string' ? value.trim() : '';
    return /^#[0-9a-fA-F]{3}(?:[0-9a-fA-F]{3})?$/.test(s) ? s : fallback;
  }

  function safeImageUrl(value) {
    if (typeof value !== 'string') return '';
    const s = value.trim();
    if (!s) return '';
    if (/^https:\/\//i.test(s)) return s;
    if (/^\/\//.test(s)) return '';
    if (/^[a-zA-Z][a-zA-Z0-9+.-]*:/.test(s)) return '';
    return s;
  }

  function autoLabel(placeId, positions, adjacency) {
    let dx = 0, dy = 0;
    const a = positions[placeId];
    (adjacency.get(placeId) || []).forEach(function (otherId) {
      const b = positions[otherId];
      if (!a || !b) return;
      const vx = b.x - a.x, vy = b.y - a.y;
      const length = Math.hypot(vx, vy) || 1;
      dx += vx / length;
      dy += vy / length;
    });
    // 牌面放在邻站的反方向，尽量不压到线路。
    if (dx > 0.35) return 'left';
    if (dx < -0.35) return 'right';
    if (dy > 0.35) return 'top';
    if (dy < -0.35) return 'bottom';
    return 'right';
  }

  function normalizeWorld(raw) {
    const diagnostics = [];
    function add(level, code, message, where) {
      diagnostics.push({ level: level, code: code, message: message, where: where || '' });
    }

    const input = raw && typeof raw === 'object' ? raw : null;
    if (!input) {
      add('error', 'world-missing', '没有找到 window.WORLD：请检查 data/world.js 是否被 index.html 正确加载。');
      return { meta: { name: '未载入世界', version: '', seed: '', updated: '', demo: false, note: '' }, places: [], lines: [], groups: [], lineById: new Map(), groupByPlace: new Map(), placeById: new Map(), diagnostics: diagnostics, stats: { lineCount: 0, builtLineCount: 0, placeCount: 0, stationCount: 0, interchangeCount: 0, locatedCount: 0, kindCounts: {} }, schematic: { positions: {}, hasManual: false }, map: { image: '', bounds: null } };
    }

    const metaIn = input.meta && typeof input.meta === 'object' ? input.meta : {};
    const meta = {
      name: typeof metaIn.name === 'string' && metaIn.name.trim() ? metaIn.name.trim() : '未命名世界',
      version: typeof metaIn.version === 'string' ? metaIn.version.trim() : '',
      seed: typeof metaIn.seed === 'string' || typeof metaIn.seed === 'number' ? String(metaIn.seed).trim() : '',
      updated: typeof metaIn.updated === 'string' ? metaIn.updated.trim() : '',
      demo: metaIn.demo === true,
      note: typeof metaIn.note === 'string' ? metaIn.note.trim() : ''
    };

    const places = [];
    const placeById = new Map();
    if (!Array.isArray(input.places)) add('warning', 'places-missing', 'places 不是数组：当前按没有地点处理。');
    const rawPlaces = Array.isArray(input.places) ? input.places : [];
    rawPlaces.forEach(function (item, i) {
      const where = 'places[' + i + ']';
      if (!item || typeof item !== 'object') { add('error', 'place-invalid', '地点记录不是对象，已跳过。', where); return; }
      const id = typeof item.id === 'string' ? item.id.trim() : '';
      if (!id) { add('error', 'place-id-missing', '地点缺少 id，已跳过。', where); return; }
      if (placeById.has(id)) { add('error', 'place-id-duplicate', '地点 id「' + id + '」重复，后一条已跳过。', where); return; }

      let kind = typeof item.kind === 'string' ? item.kind : 'other';
      if (!Object.prototype.hasOwnProperty.call(KIND, kind)) { add('warning', 'place-kind-invalid', '地点「' + id + '」的 kind 不认识，暂按其他处理。', where); kind = 'other'; }
      let status = typeof item.status === 'string' ? item.status : '';
      if (!Object.prototype.hasOwnProperty.call(STATUS, status)) { add('warning', 'place-status-invalid', '地点「' + id + '」的 status 必须是 built / building / planned，暂按规划中处理。', where); status = 'planned'; }
      const name = typeof item.name === 'string' && item.name.trim() ? item.name.trim() : id;
      const x = asFinite(item.x), y = asFinite(item.y), z = asFinite(item.z);
      if ((x === null || z === null) && (status === 'built' || status === 'building')) {
        add('warning', 'place-coordinate-missing', '地点「' + name + '」已建成/建设中，但缺少 X 或 Z：位置图不会显示它。', where);
      }
      const tags = Array.isArray(item.tags) ? item.tags.filter(function (t) { return typeof t === 'string' && t.trim(); }).map(function (t) { return t.trim(); }).slice(0, 12) : [];
      const place = {
        id: id, name: name, kind: kind, status: status, x: x, y: y, z: z,
        summary: typeof item.summary === 'string' ? item.summary.trim() : '',
        tags: tags, hasCoords: x !== null && z !== null
      };
      placeById.set(id, place);
      places.push(place);
    });

    const lines = [];
    const lineById = new Map();
    if (!Array.isArray(input.lines)) add('warning', 'lines-missing', 'lines 不是数组：当前按没有线路处理。');
    const rawLines = Array.isArray(input.lines) ? input.lines : [];
    rawLines.forEach(function (item, i) {
      const where = 'lines[' + i + ']';
      if (!item || typeof item !== 'object') { add('error', 'line-invalid', '线路记录不是对象，已跳过。', where); return; }
      const id = normalizeLineId(item.id);
      if (!id) { add('error', 'line-id-invalid', '线路 id 必须是 1–99 的数字（页面会显示成 01–99），这条线路已跳过。', where); return; }
      if (lineById.has(id)) { add('error', 'line-id-duplicate', '线路 id「' + id + '」重复，后一条已跳过。', where); return; }
      const name = typeof item.name === 'string' && item.name.trim() ? item.name.trim() : id + ' 号线';
      let status = typeof item.status === 'string' ? item.status : '';
      if (!Object.prototype.hasOwnProperty.call(STATUS, status)) { add('warning', 'line-status-invalid', '线路「' + name + '」的 status 必须是 built / building / planned，暂按规划中处理。', where); status = 'planned'; }
      let color = safeColor(item.color, PALETTE[lines.length % PALETTE.length]);
      if (item.color !== undefined && color !== String(item.color).trim()) add('warning', 'line-color-invalid', '线路「' + name + '」的颜色不是十六进制色，已用默认色。', where);

      if (!Array.isArray(item.stations)) add('warning', 'line-stations-missing', '线路「' + name + '」的 stations 不是数组，当前按空线处理。', where);
      const rawStops = Array.isArray(item.stations) ? item.stations : [];
      const entries = [];
      const seen = new Set();
      const usedCodes = new Set();
      rawStops.forEach(function (stop, si) {
        const whereStop = where + '.stations[' + si + ']';
        let placeId = '', overrideCode = '';
        if (typeof stop === 'string') placeId = stop.trim();
        else if (stop && typeof stop === 'object') {
          if (typeof stop.place === 'string') placeId = stop.place.trim();
          if (stop.code !== undefined && stop.code !== null && stop.code !== '') overrideCode = String(stop.code).trim();
        }
        if (!placeId) { add('error', 'stop-place-missing', '这一站没有填写地点 ID，已跳过。', whereStop); return; }
        const place = placeById.get(placeId);
        if (!place) { add('error', 'stop-place-unknown', '找不到地点「' + placeId + '」，这一站已跳过。', whereStop); return; }
        if (seen.has(placeId)) { add('error', 'stop-duplicate', '地点「' + place.name + '」在同一线路重复出现，后一次已跳过。', whereStop); return; }
        seen.add(placeId);
        const seq = entries.length + 1;
        let code = '';
        if (overrideCode) {
          if (!CODE_RE.test(overrideCode)) add('warning', 'code-format-invalid', '固定站牌号「' + overrideCode + '」不是 XX-NN 格式，已改回自动编号。', whereStop);
          else if (usedCodes.has(overrideCode)) add('error', 'code-duplicate', '站牌号「' + overrideCode + '」在 ' + id + ' 号线重复，已改回自动编号。', whereStop);
          else code = overrideCode;
        }
        if (!code) {
          let autoSeq = seq;
          code = id + '-' + pad2(autoSeq);
          while (usedCodes.has(code) && autoSeq < 99) {
            autoSeq += 1;
            code = id + '-' + pad2(autoSeq);
          }
          if (autoSeq !== seq) add('warning', 'code-auto-adjusted', '自动站牌号与固定号冲突，已顺延为「' + code + '」。', whereStop);
          if (usedCodes.has(code)) add('warning', 'code-auto-conflict', '自动站牌号「' + code + '」与固定号冲突，且 01–99 内没有空号，请调整站点顺序或固定号。', whereStop);
          if (autoSeq > 99) add('warning', 'code-overflow', '线路「' + name + '」超过 99 站，自动站牌号会超过 XX-NN 的两位序号。', whereStop);
        }
        usedCodes.add(code);
        entries.push({ lineId: id, placeId: placeId, seq: seq, code: code, status: status });
      });
      if (entries.length < 2) add('warning', 'line-too-short', '线路「' + name + '」少于两站，不会画出连线段。', where);

      if (status === 'built') {
        entries.forEach(function (entry) {
          const place = placeById.get(entry.placeId);
          if (place && place.status !== 'built') add('warning', 'line-status-mismatch', '线路「' + name + '」标为已建成，但站点「' + place.name + '」还是' + STATUS[place.status].label + '；请确认线路状态。', where);
        });
      }
      if (status !== 'planned') {
        entries.forEach(function (entry) {
          const place = placeById.get(entry.placeId);
          if (place && !place.hasCoords) add('warning', 'line-coordinate-missing', '线路「' + name + '」是' + STATUS[status].label + '，但站点「' + place.name + '」没有坐标，位置图会断开。', where);
        });
      }
      const line = { id: id, name: name, color: color, status: status, entries: entries };
      lineById.set(id, line);
      lines.push(line);
    });

    const groups = [];
    const groupByPlace = new Map();
    lines.forEach(function (line) {
      line.entries.forEach(function (entry) {
        let group = groupByPlace.get(entry.placeId);
        if (!group) {
          group = { placeId: entry.placeId, entries: [] };
          groupByPlace.set(entry.placeId, group);
          groups.push(group);
        }
        group.entries.push(entry);
      });
    });
    groups.forEach(function (group) {
      group.place = placeById.get(group.placeId);
      group.isInterchange = group.entries.length > 1;
    });
    places.forEach(function (place) {
      if (place.kind === 'station' && !groupByPlace.has(place.id)) add('warning', 'station-unlinked', '地点「' + place.name + '」标为车站，但还没有加入任何线路。');
    });

    // 示意图：先给每条线一行，再取同一地点在各线中的均值；手工 layout 优先。
    const autoSums = new Map();
    lines.forEach(function (line, li) {
      const n = line.entries.length;
      line.entries.forEach(function (entry, si) {
        const sum = autoSums.get(entry.placeId) || { x: 0, y: 0, n: 0 };
        sum.x += (si - (n - 1) / 2) * 2;
        sum.y += li * 2;
        sum.n += 1;
        autoSums.set(entry.placeId, sum);
      });
    });

    const rawLayout = input.layout && typeof input.layout === 'object' && !Array.isArray(input.layout) ? input.layout : {};
    const pin = new Map();
    Object.keys(rawLayout).forEach(function (id) {
      if (!groupByPlace.has(id)) return;
      const spec = rawLayout[id];
      if (!spec || typeof spec !== 'object') { add('warning', 'layout-invalid', '示意图坐标「' + id + '」不是对象，已忽略。', 'layout.' + id); return; }
      const x = asFinite(spec.x), y = asFinite(spec.y);
      if (x === null || y === null) { add('warning', 'layout-invalid', '示意图坐标「' + id + '」需要数字 x / y，已使用自动排布。', 'layout.' + id); return; }
      let label = '';
      if (spec.label !== undefined && spec.label !== '') {
        if (LABEL_SIDES.indexOf(String(spec.label)) >= 0) label = String(spec.label);
        else add('warning', 'layout-label-invalid', '示意图标注方位「' + spec.label + '」无效，可选 top / bottom / left / right。', 'layout.' + id);
      }
      pin.set(id, { x: x, y: y, label: label });
    });

    const positions = {};
    groups.forEach(function (group) {
      const sum = autoSums.get(group.placeId) || { x: 0, y: 0, n: 1 };
      const pinned = pin.get(group.placeId);
      positions[group.placeId] = {
        x: pinned ? pinned.x : sum.x / (sum.n || 1),
        y: pinned ? pinned.y : sum.y / (sum.n || 1),
        label: pinned && pinned.label ? pinned.label : '',
        pinned: !!pinned
      };
    });

    const adjacency = new Map();
    lines.forEach(function (line) {
      line.entries.forEach(function (entry, si) {
        [line.entries[si - 1], line.entries[si + 1]].forEach(function (neighbor) {
          if (!neighbor) return;
          if (!adjacency.has(entry.placeId)) adjacency.set(entry.placeId, new Set());
          adjacency.get(entry.placeId).add(neighbor.placeId);
        });
      });
    });
    groups.forEach(function (group) {
      const pos = positions[group.placeId];
      if (!pos.label) pos.label = autoLabel(group.placeId, positions, adjacency);
    });

    const occupied = new Map();
    groups.forEach(function (group) {
      const pos = positions[group.placeId];
      const key = pos.x.toFixed(4) + ',' + pos.y.toFixed(4);
      if (occupied.has(key)) add('warning', 'layout-overlap', '示意图里「' + group.place.name + '」和「' + placeById.get(occupied.get(key)).name + '」坐标重合，可调整 layout。', 'layout.' + group.placeId);
      else occupied.set(key, group.placeId);
    });

    const kinds = {};
    places.forEach(function (p) { kinds[p.kind] = (kinds[p.kind] || 0) + 1; });
    const stats = {
      lineCount: lines.length,
      builtLineCount: lines.filter(function (l) { return l.status === 'built'; }).length,
      placeCount: places.length,
      stationCount: groups.length,
      interchangeCount: groups.filter(function (g) { return g.isInterchange; }).length,
      locatedCount: places.filter(function (p) { return p.hasCoords; }).length,
      kindCounts: kinds
    };

    const rawMap = input.map && typeof input.map === 'object' ? input.map : {};
    let image = safeImageUrl(rawMap.image);
    if (typeof rawMap.image === 'string' && rawMap.image.trim() && !image) add('warning', 'map-image-invalid', 'map.image 只支持相对路径或 https 地址；当前已忽略。', 'map.image');
    let mapBounds = null;
    if (rawMap.bounds !== undefined && rawMap.bounds !== null) {
      const b = rawMap.bounds || {};
      const minX = asFinite(b.minX), maxX = asFinite(b.maxX), minZ = asFinite(b.minZ), maxZ = asFinite(b.maxZ);
      if (minX === null || maxX === null || minZ === null || maxZ === null || minX >= maxX || minZ >= maxZ) add('warning', 'map-bounds-invalid', 'map.bounds 需要 minX < maxX 且 minZ < maxZ 的数字，当前已忽略。', 'map.bounds');
      else mapBounds = { minX: minX, maxX: maxX, minZ: minZ, maxZ: maxZ };
    }
    if (image && !mapBounds) add('warning', 'map-bounds-missing', '填了 map.image 但缺少有效 map.bounds，底图无法对齐坐标。', 'map.image');

    return {
      meta: meta, places: places, lines: lines, groups: groups,
      lineById: lineById, groupByPlace: groupByPlace, placeById: placeById,
      diagnostics: diagnostics, stats: stats,
      schematic: { positions: positions, hasManual: pin.size > 0 },
      map: { image: image, bounds: mapBounds }
    };
  }

  // 最短路：状态 = (当前线路, 当前地点)。乘车一段代价 10，换乘一次 30。
  function findRoute(model, fromId, toId) {
    if (!model || !model.groupByPlace || !model.groupByPlace.has(fromId) || !model.groupByPlace.has(toId)) return { ok: false, reason: 'unknown' };
    if (fromId === toId) return { ok: false, reason: 'same' };

    const stateByKey = new Map();
    const lineOf = new Map();
    model.lines.forEach(function (line) {
      line.entries.forEach(function (entry, index) {
        const key = entry.lineId + '\u0000' + entry.placeId;
        stateByKey.set(key, Object.assign({}, entry, { indexInLine: index, key: key }));
        lineOf.set(key, line);
      });
    });

    const dist = new Map();
    const prev = new Map();
    const heap = [];
    let sequence = 0;
    function push(cost, key) {
      const node = { cost: cost, seq: sequence++, key: key };
      heap.push(node);
      let i = heap.length - 1;
      while (i > 0) {
        const p = (i - 1) >> 1;
        if (heap[p].cost < heap[i].cost || (heap[p].cost === heap[i].cost && heap[p].seq <= heap[i].seq)) break;
        [heap[p], heap[i]] = [heap[i], heap[p]];
        i = p;
      }
    }
    function pop() {
      const top = heap[0];
      const last = heap.pop();
      if (heap.length) {
        heap[0] = last;
        let i = 0;
        for (;;) {
          const left = i * 2 + 1, right = left + 1;
          let small = i;
          if (left < heap.length && (heap[left].cost < heap[small].cost || (heap[left].cost === heap[small].cost && heap[left].seq < heap[small].seq))) small = left;
          if (right < heap.length && (heap[right].cost < heap[small].cost || (heap[right].cost === heap[small].cost && heap[right].seq < heap[small].seq))) small = right;
          if (small === i) break;
          [heap[i], heap[small]] = [heap[small], heap[i]];
          i = small;
        }
      }
      return top;
    }
    function relax(entry, cost, previousKey) {
      const key = entry.lineId + '\u0000' + entry.placeId;
      const old = dist.get(key);
      if (old === undefined || cost < old) {
        dist.set(key, cost);
        prev.set(key, previousKey);
        push(cost, key);
      }
    }

    model.groupByPlace.get(fromId).entries.forEach(function (entry) {
      const key = entry.lineId + '\u0000' + fromId;
      dist.set(key, 0);
      push(0, key);
    });

    let bestKey = null;
    while (heap.length) {
      const node = pop();
      if (dist.get(node.key) !== node.cost) continue;
      const state = stateByKey.get(node.key);
      if (!state) continue;
      if (state.placeId === toId) { bestKey = node.key; break; }
      const line = lineOf.get(node.key);
      [line.entries[state.indexInLine - 1], line.entries[state.indexInLine + 1]].forEach(function (neighbor) {
        if (neighbor) relax(neighbor, node.cost + RIDE_COST, node.key);
      });
      model.groupByPlace.get(state.placeId).entries.forEach(function (other) {
        if (other.lineId !== state.lineId) relax(other, node.cost + TRANSFER_COST, node.key);
      });
    }

    if (!bestKey) return { ok: false, reason: 'no-route' };

    const keys = [];
    let cursor = bestKey;
    while (cursor !== null && cursor !== undefined) {
      keys.push(cursor);
      cursor = prev.has(cursor) ? prev.get(cursor) : null;
    }
    keys.reverse();
    const sequenceEntries = keys.map(function (key) { return stateByKey.get(key); });

    const legs = [];
    const pathPlaceIds = [fromId];
    const transferPlaces = [];
    let hops = 0;
    let transfers = 0;
    let current = null;
    sequenceEntries.forEach(function (entry, i) {
      const line = model.lineById.get(entry.lineId);
      if (i === 0) {
        current = { lineId: line.id, name: line.name, color: line.color, status: line.status, placeIds: [entry.placeId], codes: [entry.code] };
        return;
      }
      const previous = sequenceEntries[i - 1];
      if (entry.lineId === previous.lineId) {
        current.placeIds.push(entry.placeId);
        current.codes.push(entry.code);
        pathPlaceIds.push(entry.placeId);
        hops += 1;
      } else {
        transfers += 1;
        transferPlaces.push({ placeId: entry.placeId, fromLineId: previous.lineId, toLineId: entry.lineId });
        legs.push(current);
        current = { lineId: line.id, name: line.name, color: line.color, status: line.status, placeIds: [entry.placeId], codes: [entry.code] };
      }
    });
    if (current) legs.push(current);
    return {
      ok: true, from: fromId, to: toId, legs: legs, transfers: transfers, hops: hops,
      pathPlaceIds: pathPlaceIds, transferPlaces: transferPlaces
    };
  }

  function getMapExtent(model) {
    const located = model.places.filter(function (p) { return p.hasCoords; });
    if (!located.length) return { ok: false, image: model.map.image, imageBounds: model.map.bounds, bounds: null };
    let minX = Math.min.apply(null, located.map(function (p) { return p.x; }));
    let maxX = Math.max.apply(null, located.map(function (p) { return p.x; }));
    let minZ = Math.min.apply(null, located.map(function (p) { return p.z; }));
    let maxZ = Math.max.apply(null, located.map(function (p) { return p.z; }));
    if (model.map.bounds) {
      minX = Math.min(minX, model.map.bounds.minX);
      maxX = Math.max(maxX, model.map.bounds.maxX);
      minZ = Math.min(minZ, model.map.bounds.minZ);
      maxZ = Math.max(maxZ, model.map.bounds.maxZ);
    }
    return { ok: true, image: model.map.image, imageBounds: model.map.bounds, bounds: { minX: minX, maxX: maxX, minZ: minZ, maxZ: maxZ } };
  }

  return {
    STATUS: STATUS, KIND: KIND, PALETTE: PALETTE, LABEL_SIDES: LABEL_SIDES,
    RIDE_COST: RIDE_COST, TRANSFER_COST: TRANSFER_COST,
    escapeHtml: escapeHtml, normalizeLineId: normalizeLineId,
    normalizeWorld: normalizeWorld, findRoute: findRoute, getMapExtent: getMapExtent
  };
});
