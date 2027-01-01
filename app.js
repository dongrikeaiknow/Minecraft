(function () {
  'use strict';

  function byId(id) { return document.getElementById(id); }
  function all(selector, root) { return Array.prototype.slice.call((root || document).querySelectorAll(selector)); }

  function start() {
    const errorBox = byId('appError');
    function fatal(error) {
      if (errorBox) {
        errorBox.hidden = false;
        errorBox.textContent = '页面初始化失败：' + (error && error.message ? error.message : String(error));
      }
    }

    try {
      if (!window.WorldCore) throw new Error('没有加载到 core.js 的 WorldCore。');
      const core = window.WorldCore;
      const esc = core.escapeHtml;
      const model = core.normalizeWorld(window.WORLD);

      const state = {
        tab: 'overview',
        diagram: { statuses: new Set(Object.keys(core.STATUS)), zoom: 1 },
        routeAttempted: false
      };

      function statusLabel(status) { return core.STATUS[status] && core.STATUS[status].label ? core.STATUS[status].label : status; }
      function kindLabel(kind) { return core.KIND[kind] && core.KIND[kind].label ? core.KIND[kind].label : kind; }
      function statusPill(status) {
        return '<span class="status-pill" data-status="' + esc(status) + '">' + esc(statusLabel(status)) + '</span>';
      }
      function fmtNumber(value, digits) {
        if (!Number.isFinite(value)) return '—';
        if (digits !== undefined) return Number(value.toFixed(digits)).toString();
        return Number.isInteger(value) ? String(value) : String(Number(value.toFixed(2)));
      }
      function estimateTextWidth(text, fontSize) {
        let width = 0;
        for (const ch of String(text)) {
          const cp = ch.codePointAt(0);
          if (cp > 0x2e7f) width += fontSize;
          else if (ch === ' ') width += fontSize * 0.35;
          else width += fontSize * 0.6;
        }
        return width;
      }
      function placeName(id) { const place = model.placeById.get(id); return place ? place.name : id; }
      function groupEntries(group) { return group && group.entries ? group.entries : []; }
      function codesLabel(group) { return groupEntries(group).map(function (entry) { return entry.code; }).join(' / '); }

      /* ---------- Tabs ---------- */

      function switchTab(name) {
        const target = document.querySelector('[data-panel="' + name + '"]');
        if (!target) return;
        state.tab = name;
        all('.tab').forEach(function (tab) {
          const active = tab.getAttribute('data-tab') === name;
          tab.classList.toggle('is-active', active);
          tab.setAttribute('aria-selected', active ? 'true' : 'false');
          tab.tabIndex = active ? 0 : -1;
        });
        all('.panel').forEach(function (panel) {
          const active = panel.getAttribute('data-panel') === name;
          panel.classList.toggle('is-active', active);
          panel.hidden = !active;
        });
      }

      function initTabs() {
        const tabButtons = all('.tab');
        tabButtons.forEach(function (tab) {
          tab.addEventListener('click', function () { switchTab(tab.getAttribute('data-tab')); });
        });
        const tablist = document.querySelector('.tabs');
        if (tablist) {
          tablist.addEventListener('keydown', function (event) {
            if (event.key !== 'ArrowRight' && event.key !== 'ArrowLeft') return;
            const current = tabButtons.indexOf(document.activeElement);
            if (current < 0) return;
            event.preventDefault();
            const next = (current + (event.key === 'ArrowRight' ? 1 : tabButtons.length - 1)) % tabButtons.length;
            tabButtons[next].focus();
            switchTab(tabButtons[next].getAttribute('data-tab'));
          });
        }
        all('[data-open-tab]').forEach(function (button) {
          button.addEventListener('click', function () { switchTab(button.getAttribute('data-open-tab')); });
        });
        all('[data-tab-link]').forEach(function (link) {
          link.addEventListener('click', function (event) {
            event.preventDefault();
            switchTab(link.getAttribute('data-tab-link'));
            window.scrollTo(0, 0);
          });
        });
      }

      /* ---------- Diagnostics ---------- */

      function renderDiagnostics() {
        const errors = model.diagnostics.filter(function (d) { return d.level === 'error'; }).length;
        const warnings = model.diagnostics.filter(function (d) { return d.level === 'warning'; }).length;
        const total = errors + warnings;
        const button = byId('diagToggle');
        button.classList.toggle('has-warning', errors === 0 && warnings > 0);
        button.classList.toggle('has-error', errors > 0);
        byId('diagBadge').textContent = total === 0 ? '0 项' : (errors > 0 ? errors + ' 错' : '') + (errors > 0 && warnings > 0 ? ' · ' : '') + (warnings > 0 ? warnings + ' 提醒' : '');
        byId('diagSummary').textContent = total === 0
          ? '已检查 ' + model.stats.placeCount + ' 个地点、' + model.stats.lineCount + ' 条线路：没有发现问题。'
          : '发现 ' + errors + ' 个错误、' + warnings + ' 个提醒。错误项会被跳过；提醒项会按可用的数据继续显示。';
        const list = byId('diagList');
        if (total === 0) {
          list.innerHTML = '<li>所有记录通过检查：ID 唯一、站牌号合法、状态有效、示意图布局与地图范围可用。</li>';
        } else {
          list.innerHTML = model.diagnostics.map(function (d) {
            const where = d.where ? ' · <code>' + esc(d.where) + '</code>' : '';
            return '<li class="' + (d.level === 'error' ? 'is-error' : 'is-warning') + '"><code>' + esc(d.code) + '</code>' + where + '：' + esc(d.message) + '</li>';
          }).join('');
        }
      }

      function initDiagnostics() {
        const panel = byId('diagPanel');
        const toggle = byId('diagToggle');
        function setOpen(open) {
          panel.hidden = !open;
          toggle.setAttribute('aria-expanded', open ? 'true' : 'false');
        }
        toggle.addEventListener('click', function () { setOpen(panel.hidden); });
        byId('diagClose').addEventListener('click', function () { setOpen(false); toggle.focus(); });
      }

      /* ---------- Overview ---------- */

      function renderOverview() {
        const meta = model.meta;
        document.title = meta.name + ' · 世界图谱';
        byId('worldName').textContent = meta.name;
        byId('worldNote').textContent = meta.note || '还没有填写世界介绍，可以在 data/world.js 的 meta.note 里补上。';
        byId('demoBadge').hidden = !meta.demo;
        const metaParts = [];
        if (meta.version) metaParts.push('版本 ' + meta.version);
        if (meta.seed) metaParts.push('种子 ' + meta.seed);
        if (meta.updated) metaParts.push('更新 ' + meta.updated);
        if (!metaParts.length) metaParts.push('尚未填写版本信息');
        byId('worldMeta').innerHTML = metaParts.map(function (part) { return '<span class="meta-item">' + esc(part) + '</span>'; }).join('');

        const s = model.stats;
        const nonStation = model.places.filter(function (p) { return p.kind !== 'station'; }).length;
        const unlocated = s.placeCount - s.locatedCount;
        const cards = [
          { label: '线路', value: s.lineCount, unit: '条', note: s.builtLineCount + ' 条已建成' },
          { label: '在线站点', value: s.stationCount, unit: '站', note: s.interchangeCount + ' 个换乘站' },
          { label: '地点档案', value: s.placeCount, unit: '处', note: nonStation + ' 处非站点地点' },
          { label: '已定位', value: s.locatedCount, unit: '处', note: unlocated > 0 ? unlocated + ' 处待补坐标' : (s.placeCount ? '所有地点都有坐标' : '还没有地点') }
        ];
        byId('statGrid').innerHTML = cards.map(function (card) {
          return '<article class="stat-card"><div class="stat-label">' + esc(card.label) + '</div><div class="stat-value">' + esc(card.value) + '<small>' + esc(card.unit) + '</small></div><div class="stat-note">' + esc(card.note) + '</div></article>';
        }).join('');

        const lineBox = byId('lineOverview');
        if (!model.lines.length) {
          lineBox.innerHTML = '<div class="empty-state" style="min-height:180px;padding:30px 16px"><p>还没有线路。先在 data/world.js 里登记 places 和 lines。</p></div>';
        } else {
          lineBox.innerHTML = model.lines.map(function (line) {
            const names = line.entries.map(function (entry) { return placeName(entry.placeId); }).join(' → ');
            return '<div class="line-row">' +
              '<span class="line-badge" style="--line-color:' + esc(line.color) + '">' + esc(line.id) + '</span>' +
              '<div class="line-row-main"><div class="line-row-title"><strong>' + esc(line.name) + '</strong>' + statusPill(line.status) + '</div><div class="line-row-stations" title="' + esc(names) + '">' + esc(names) + '</div></div>' +
              '<span class="line-row-count">' + line.entries.length + ' 站</span>' +
            '</div>';
          }).join('');
        }

        const scope = [
          { done: true, title: '线路示意图', desc: '站牌号、换乘同心环、状态实线/虚线；自动排布加手工坐标。' },
          { done: true, title: '真实位置图', desc: '用 X / Z 等比例画地点和线路；后续可换存档地图做底图。' },
          { done: true, title: '换乘与最短路', desc: '同一地点多条线就是换乘；按乘车段数与换乘代价找最短路。' },
          { done: true, title: '地点图鉴', desc: '建筑、地标、区域和站点共用一个清单，支持搜索与状态筛选。' },
          { done: false, title: '自动读存档 / 种子识别', desc: '等新世界确定后再写适配器；现在手动填 data/world.js 即可。' }
        ];
        byId('scopeList').innerHTML = scope.map(function (item) {
          return '<li class="' + (item.done ? '' : 'pending') + '"><span class="scope-mark" aria-hidden="true">' + (item.done ? '✓' : '·') + '</span><div class="scope-text"><strong>' + esc(item.title) + '</strong><span>' + esc(item.desc) + '</span></div></li>';
        }).join('');
      }

      /* ---------- Diagram ---------- */

      const DIAGRAM_UNIT = 118;

      function buildPlate(group, position, visibleEntries) {
        const side = position.label || 'right';
        const nameSize = 14;
        const tagSize = 11;
        const nameWidth = estimateTextWidth(group.place.name, nameSize);
        const tags = visibleEntries.map(function (entry) {
          const line = model.lineById.get(entry.lineId);
          return { text: entry.code, color: line ? line.color : '#b9a3b4', width: Math.ceil(estimateTextWidth(entry.code, tagSize) + 11) };
        });
        const tagGap = 4;
        const nameGap = tags.length ? 9 : 0;
        let tagsWidth = 0;
        tags.forEach(function (tag, i) { tagsWidth += tag.width + (i > 0 ? tagGap : 0); });
        const width = Math.ceil(12 + nameWidth + nameGap + tagsWidth + 12);
        const height = 29;
        const cx = position.x * DIAGRAM_UNIT;
        const cy = position.y * DIAGRAM_UNIT;
        const offset = (visibleEntries.length > 1 ? 14 : 8.5) + 15;
        let x, y, connector;
        if (side === 'left') {
          x = cx - offset - width; y = cy - height / 2;
          connector = { x1: cx - offset, y1: cy, x2: x + width, y2: cy };
        } else if (side === 'top') {
          x = cx - width / 2; y = cy - offset - height;
          connector = { x1: cx, y1: cy - offset, x2: cx, y2: y + height };
        } else if (side === 'bottom') {
          x = cx - width / 2; y = cy + offset;
          connector = { x1: cx, y1: cy + offset, x2: cx, y2: y };
        } else {
          x = cx + offset; y = cy - height / 2;
          connector = { x1: cx + offset, y1: cy, x2: x, y2: cy };
        }
        return { side: side, x: x, y: y, width: width, height: height, nameWidth: nameWidth, nameGap: nameGap, tags: tags, tagGap: tagGap, cx: cx, cy: cy, connector: connector };
      }

      function renderSchematic() {
        const host = byId('schematicHost');
        const visibleStatuses = state.diagram.statuses;
        const visibleLines = model.lines.filter(function (line) { return visibleStatuses.has(line.status); });
        const visibleByPlace = new Map();
        visibleLines.forEach(function (line) {
          line.entries.forEach(function (entry) {
            if (!model.schematic.positions[entry.placeId]) return;
            if (!visibleByPlace.has(entry.placeId)) visibleByPlace.set(entry.placeId, []);
            visibleByPlace.get(entry.placeId).push(entry);
          });
        });
        if (!visibleByPlace.size) {
          host.innerHTML = '<div class="empty-state"><span class="empty-glyph" aria-hidden="true">∅</span><h2>没有符合筛选条件的线路</h2><p>打开上方至少一个状态筛选，或在 data/world.js 里添加线路。</p></div>';
          byId('schematicCaption').textContent = '当前没有可画的线路。';
          return;
        }

        const metrics = new Map();
        let minX = Infinity, minY = Infinity, maxX = -Infinity, maxY = -Infinity;
        function extend(x, y) { if (x < minX) minX = x; if (x > maxX) maxX = x; if (y < minY) minY = y; if (y > maxY) maxY = y; }

        model.groups.forEach(function (group) {
          const entries = visibleByPlace.get(group.placeId);
          if (!entries || !entries.length) return;
          const position = model.schematic.positions[group.placeId];
          const plate = buildPlate(group, position, entries);
          metrics.set(group.placeId, { group: group, position: position, entries: entries, plate: plate });
          const radius = entries.length > 1 ? 16 : 11;
          extend(plate.cx - radius, plate.cy - radius);
          extend(plate.cx + radius, plate.cy + radius);
          extend(plate.x, plate.y);
          extend(plate.x + plate.width, plate.y + plate.height);
          extend(plate.connector.x1, plate.connector.y1);
          extend(plate.connector.x2, plate.connector.y2);
        });

        const pad = 28;
        const vx = Math.floor(minX - pad), vy = Math.floor(minY - pad);
        const vw = Math.ceil(maxX - minX + pad * 2), vh = Math.ceil(maxY - minY + pad * 2);
        const parts = [];
        parts.push('<svg class="sch-svg" viewBox="' + vx + ' ' + vy + ' ' + vw + ' ' + vh + '" width="' + vw + '" height="' + vh + '" role="img" aria-label="' + esc(model.meta.name) + ' 的线路示意图，共 ' + metrics.size + ' 个站点" preserveAspectRatio="xMidYMid meet">');
        parts.push('<title>' + esc(model.meta.name) + ' · 线路示意图</title>');

        // 规划中的线路画在最底层，其次建设中，最后已建成。
        const orderedLines = visibleLines.slice().sort(function (a, b) { return core.STATUS[b.status].rank - core.STATUS[a.status].rank; });
        orderedLines.forEach(function (line) {
          const coords = [];
          line.entries.forEach(function (entry) {
            const m = metrics.get(entry.placeId);
            if (m) coords.push(m.plate.cx.toFixed(1) + ',' + m.plate.cy.toFixed(1));
          });
          if (coords.length < 2) return;
          const points = coords.join(' ');
          const dash = core.STATUS[line.status].dash;
          parts.push('<g data-line="' + esc(line.id) + '">');
          parts.push('<title>' + esc(line.id + ' ' + line.name + ' · ' + statusLabel(line.status) + ' · ' + line.entries.length + ' 站') + '</title>');
          parts.push('<polyline class="line-halo" points="' + points + '" stroke-width="11"/>');
          parts.push('<polyline class="line-stroke" points="' + points + '" stroke="' + esc(line.color) + '" stroke-width="6"' + (dash ? ' stroke-dasharray="' + esc(dash) + '"' : '') + '/>');
          parts.push('</g>');
        });

        model.groups.forEach(function (group) {
          const m = metrics.get(group.placeId);
          if (!m) return;
          const plate = m.plate;
          const count = m.entries.length;
          parts.push('<g class="station-group" data-place="' + esc(group.placeId) + '">');
          parts.push('<title>' + esc(group.place.name + ' · ' + group.entries.map(function (entry) { return entry.code; }).join(' / ') + ' · ' + statusLabel(m.position ? (model.lineById.get(m.entries[0].lineId) || {}).status || 'planned' : 'planned')) + '</title>');
          parts.push('<line class="station-connector" x1="' + plate.connector.x1.toFixed(1) + '" y1="' + plate.connector.y1.toFixed(1) + '" x2="' + plate.connector.x2.toFixed(1) + '" y2="' + plate.connector.y2.toFixed(1) + '"/>');

          if (count === 1) {
            const line = model.lineById.get(m.entries[0].lineId);
            const dash = line ? core.STATUS[line.status].dash : '';
            parts.push('<circle class="station-dot" cx="' + plate.cx.toFixed(1) + '" cy="' + plate.cy.toFixed(1) + '" r="8.5" stroke="' + esc(line ? line.color : '#b9a3b4') + '" stroke-width="3.2"' + (dash ? ' stroke-dasharray="' + esc(dash) + '"' : '') + '/>');
          } else {
            parts.push('<circle class="station-dot" cx="' + plate.cx.toFixed(1) + '" cy="' + plate.cy.toFixed(1) + '" r="15.5"/>');
            let radii;
            if (count === 2) radii = [13, 6.5];
            else if (count === 3) radii = [14, 9.5, 5];
            else radii = m.entries.map(function (_, i) { return 14 - i * (9 / (count - 1)); });
            m.entries.forEach(function (entry, i) {
              const line = model.lineById.get(entry.lineId);
              const dash = line ? core.STATUS[line.status].dash : '';
              parts.push('<circle cx="' + plate.cx.toFixed(1) + '" cy="' + plate.cy.toFixed(1) + '" r="' + radii[i].toFixed(1) + '" fill="none" stroke="' + esc(line ? line.color : '#b9a3b4') + '" stroke-width="' + (count > 3 ? '2.2' : '2.8') + '"' + (dash ? ' stroke-dasharray="' + esc(dash) + '"' : '') + '/>');
            });
          }

          parts.push('<rect class="station-plate" x="' + plate.x.toFixed(1) + '" y="' + plate.y.toFixed(1) + '" width="' + plate.width + '" height="' + plate.height + '" rx="8"/>');
          parts.push('<text class="station-name" x="' + (plate.x + 12).toFixed(1) + '" y="' + (plate.y + plate.height / 2).toFixed(1) + '" dominant-baseline="central">' + esc(group.place.name) + '</text>');
          let tx = plate.x + 12 + plate.nameWidth + plate.nameGap;
          plate.tags.forEach(function (tag) {
            parts.push('<rect x="' + tx.toFixed(1) + '" y="' + (plate.y + (plate.height - 18) / 2).toFixed(1) + '" width="' + tag.width + '" height="18" rx="5" fill="' + esc(tag.color) + '"/>');
            parts.push('<text class="station-code" x="' + (tx + 5.5).toFixed(1) + '" y="' + (plate.y + plate.height / 2).toFixed(1) + '" dominant-baseline="central">' + esc(tag.text) + '</text>');
            tx += tag.width + plate.tagGap;
          });
          parts.push('</g>');
        });
        parts.push('</svg>');
        host.innerHTML = parts.join('');

        let interchanges = 0;
        metrics.forEach(function (m) { if (m.entries.length > 1) interchanges += 1; });
        byId('schematicCaption').textContent = '当前显示 ' + visibleLines.length + ' 条线路、' + metrics.size + ' 个站点（' + interchanges + ' 个换乘站）。';
        applyDiagramZoom();
      }

      function applyDiagramZoom() {
        const zoom = state.diagram.zoom;
        const svg = byId('schematicHost').querySelector('svg');
        if (svg) svg.style.width = (zoom * 100) + '%';
        byId('zoomReadout').textContent = Math.round(zoom * 100) + '%';
      }

      // 「适配」同时照顾宽和高：高而窄的示意图按高度缩小，而不是按宽度撑满后只能看到一小截。
      function fitDiagram() {
        const scroll = byId('schematicScroll');
        const svg = byId('schematicHost').querySelector('svg');
        if (!svg || !scroll.clientWidth) return;
        svg.style.width = '100%';
        const style = window.getComputedStyle(scroll);
        const availableWidth = scroll.clientWidth - parseFloat(style.paddingLeft) - parseFloat(style.paddingRight) - 2;
        const availableHeight = scroll.clientHeight - parseFloat(style.paddingTop) - parseFloat(style.paddingBottom) - 2;
        const rect = svg.getBoundingClientRect();
        const fit = Math.min(1, availableWidth / rect.width, availableHeight / rect.height);
        state.diagram.zoom = Math.max(0.2, Math.round(fit * 100) / 100);
        applyDiagramZoom();
        scroll.scrollLeft = 0;
        scroll.scrollTop = 0;
      }

      function initDiagram() {
        all('[data-status-filter]').forEach(function (button) {
          button.addEventListener('click', function () {
            const status = button.getAttribute('data-status-filter');
            if (state.diagram.statuses.has(status)) state.diagram.statuses.delete(status);
            else state.diagram.statuses.add(status);
            const pressed = state.diagram.statuses.has(status);
            button.classList.toggle('is-active', pressed);
            button.setAttribute('aria-pressed', pressed ? 'true' : 'false');
            renderSchematic();
          });
        });
        byId('zoomIn').addEventListener('click', function () {
          state.diagram.zoom = Math.min(2.6, Math.round((state.diagram.zoom + 0.2) * 100) / 100);
          applyDiagramZoom();
        });
        byId('zoomOut').addEventListener('click', function () {
          state.diagram.zoom = Math.max(0.2, Math.round((state.diagram.zoom - 0.2) * 100) / 100);
          applyDiagramZoom();
        });
        byId('zoomReset').addEventListener('click', function () {
          fitDiagram();
        });
        renderSchematic();
      }

      /* ---------- Route ---------- */

      function populateRoute() {
        const from = byId('routeFrom');
        const to = byId('routeTo');
        const options = model.groups.map(function (group) {
          return '<option value="' + esc(group.placeId) + '">' + esc(group.place.name) + '（' + esc(codesLabel(group)) + '）</option>';
        }).join('');
        from.innerHTML = options;
        to.innerHTML = options;
        if (model.groups.length >= 2) {
          from.value = model.groups[0].placeId;
          to.value = model.groups[model.groups.length - 1].placeId;
        }
        if (model.groups.length < 2) {
          const button = byId('routeForm').querySelector('button[type="submit"]');
          button.disabled = true;
          button.style.opacity = '0.55';
          button.style.cursor = 'not-allowed';
          byId('routeSwap').disabled = true;
        }
      }

      function renderRouteFailure(reason) {
        const messages = {
          same: ['起点和终点相同', '换一个终点再试试；两站相同不需要乘车。'],
          unknown: ['这个地点不在线路网里', '请选择已经加入线路的地点，或检查 data/world.js 里的车站引用。'],
          'no-route': ['两站之间还没有连通线路', '当前已登记的线路里没有能到达的路径；可以继续补线路或换乘站。']
        };
        const message = messages[reason] || ['无法规划这条路线', '请检查起点、终点和线路数据。'];
        return '<div class="empty-state route-empty"><span class="empty-glyph" aria-hidden="true">×</span><h2>' + esc(message[0]) + '</h2><p>' + esc(message[1]) + '</p></div>';
      }

      function runRoute() {
        const fromId = byId('routeFrom').value;
        const toId = byId('routeTo').value;
        const resultBox = byId('routeResult');
        state.routeAttempted = true;
        if (!fromId || !toId) {
          resultBox.innerHTML = renderRouteFailure('unknown');
          return;
        }
        const route = core.findRoute(model, fromId, toId);
        if (!route.ok) {
          resultBox.innerHTML = renderRouteFailure(route.reason);
          return;
        }
        const cost = route.hops * core.RIDE_COST + route.transfers * core.TRANSFER_COST;
        const html = [];
        html.push('<div class="route-result-head"><div>');
        html.push('<p class="route-od">' + esc(fromId + ' → ' + toId) + '</p>');
        html.push('<h2>' + esc(placeName(fromId)) + ' → ' + esc(placeName(toId)) + '</h2>');
        html.push('<div class="route-summary"><span class="summary-pill">乘车 <b>' + route.hops + '</b> 段</span><span class="summary-pill">换乘 <b>' + route.transfers + '</b> 次</span><span class="summary-pill">经过 <b>' + route.pathPlaceIds.length + '</b> 站</span><span class="summary-pill">总代价 <b>' + cost + '</b></span></div>');
        html.push('</div></div>');
        html.push('<div class="route-legs">');
        route.legs.forEach(function (leg, legIndex) {
          html.push('<section class="leg" style="--leg-color:' + esc(leg.color) + ';--line-color:' + esc(leg.color) + '" aria-label="' + esc(leg.name) + ' 乘车段">');
          html.push('<div class="leg-head"><span class="leg-badge">' + esc(leg.lineId) + '</span><span class="leg-name">' + esc(leg.name) + '</span>' + statusPill(leg.status) + '<span class="leg-count">' + leg.placeIds.length + ' 站</span></div>');
          html.push('<ol class="leg-stops">');
          leg.placeIds.forEach(function (pid, stopIndex) {
            html.push('<li class="leg-stop"><span class="stop-code">' + esc(leg.codes[stopIndex]) + '</span><span class="stop-dot"></span><span class="stop-name">' + esc(placeName(pid)) + '</span></li>');
          });
          html.push('</ol>');
          const transfer = route.transferPlaces[legIndex];
          if (transfer) {
            const nextLeg = route.legs[legIndex + 1];
            html.push('<div class="transfer-note"><span class="transfer-icon" aria-hidden="true">⇄</span>在 <b>' + esc(placeName(transfer.placeId)) + '</b> 换乘 <b>' + esc(nextLeg ? nextLeg.name : transfer.toLineId) + '</b></div>');
          }
          html.push('</section>');
        });
        html.push('</div>');
        html.push('<p class="route-note">规划会经过所有已登记的线路，包括建设中与规划中的线路；请以上方线路状态判断是否已可通行。此结果不包含步行接驳。</p>');
        resultBox.innerHTML = html.join('');
      }

      function initRoute() {
        populateRoute();
        byId('routeForm').addEventListener('submit', function (event) {
          event.preventDefault();
          runRoute();
        });
        byId('routeSwap').addEventListener('click', function () {
          const from = byId('routeFrom'), to = byId('routeTo');
          const tmp = from.value; from.value = to.value; to.value = tmp;
          if (state.routeAttempted) runRoute();
        });
      }

      /* ---------- Map ---------- */

      function initMap() {
        const host = byId('mapHost');
        const located = model.places.filter(function (p) { return p.hasCoords; });
        const meta = byId('mapMeta');
        const hint = byId('mapHint');
        const notice = byId('mapNotice');
        notice.hidden = true;
        notice.textContent = '';
        meta.textContent = located.length ? '已定位 ' + located.length + ' / ' + model.stats.placeCount + ' 处' : '还没有可定位的地点';

        if (!located.length) {
          host.innerHTML = '<div class="empty-state"><span class="empty-glyph" aria-hidden="true">⌖</span><h2>还没有坐标</h2><p>在 data/world.js 的 places 里给地点填上 x 和 z，位置图就会自动出现；y 只用于图鉴展示。</p></div>';
          hint.textContent = '位置图只使用 X / Z；Y 高度不参与平面摆放。';
          return;
        }

        const extent = core.getMapExtent(model);
        const W = 1000, H = 610, padX = 64, top = 42, bottom = 50;
        const b = extent.bounds;
        const spanX = Math.max(1, b.maxX - b.minX);
        const spanZ = Math.max(1, b.maxZ - b.minZ);
        const innerW = W - padX * 2;
        const innerH = H - top - bottom;
        const scale = Math.min(innerW / spanX, innerH / spanZ);
        const centerX = (b.minX + b.maxX) / 2;
        const centerZ = (b.minZ + b.maxZ) / 2;
        const originX = W / 2;
        const originY = top + innerH / 2;
        function mapX(x) { return originX + (x - centerX) * scale; }
        function mapY(z) { return originY + (z - centerZ) * scale; }

        hint.textContent = '坐标范围 X ' + fmtNumber(b.minX) + '…' + fmtNumber(b.maxX) + ' · Z ' + fmtNumber(b.minZ) + '…' + fmtNumber(b.maxZ) + ' · 北在上方';
        const parts = [];
        parts.push('<svg class="map-svg" viewBox="0 0 ' + W + ' ' + H + '" width="' + W + '" height="' + H + '" role="img" aria-label="' + esc(model.meta.name) + ' 的真实位置图，按 X Z 坐标摆放地点" preserveAspectRatio="xMidYMid meet">');
        parts.push('<title>' + esc(model.meta.name) + ' · 真实位置图</title>');
        parts.push('<defs><clipPath id="mapClip"><rect x="0" y="0" width="' + W + '" height="' + H + '" rx="18"/></clipPath></defs>');
        parts.push('<g clip-path="url(#mapClip)">');
        parts.push('<rect class="map-frame" x="0.5" y="0.5" width="' + (W - 1) + '" height="' + (H - 1) + '" rx="18"/>');
        for (let gx = 80; gx < W; gx += 80) parts.push('<line class="map-grid" x1="' + gx + '" y1="0" x2="' + gx + '" y2="' + H + '"/>');
        for (let gy = 80; gy < H; gy += 80) parts.push('<line class="map-grid" x1="0" y1="' + gy + '" x2="' + W + '" y2="' + gy + '"/>');

        if (extent.image && extent.imageBounds) {
          const ib = extent.imageBounds;
          const ix = mapX(ib.minX), iy = mapY(ib.minZ);
          const iw = (ib.maxX - ib.minX) * scale, ih = (ib.maxZ - ib.minZ) * scale;
          parts.push('<image id="mapBackgroundImage" href="' + esc(extent.image) + '" x="' + ix.toFixed(1) + '" y="' + iy.toFixed(1) + '" width="' + iw.toFixed(1) + '" height="' + ih.toFixed(1) + '" preserveAspectRatio="none" opacity="0.72"/>');
        }

        const lineOrder = model.lines.slice().sort(function (a, b2) { return core.STATUS[b2.status].rank - core.STATUS[a.status].rank; });
        lineOrder.forEach(function (line) {
          const segments = [];
          let current = [];
          line.entries.forEach(function (entry) {
            const p = model.placeById.get(entry.placeId);
            if (p && p.hasCoords) current.push(p);
            else { if (current.length > 1) segments.push(current); current = []; }
          });
          if (current.length > 1) segments.push(current);
          const dash = core.STATUS[line.status].dash;
          segments.forEach(function (segment) {
            const points = segment.map(function (p) { return mapX(p.x).toFixed(1) + ',' + mapY(p.z).toFixed(1); }).join(' ');
            parts.push('<g data-line="' + esc(line.id) + '"><title>' + esc(line.id + ' ' + line.name + ' · ' + statusLabel(line.status)) + '</title>');
            parts.push('<polyline class="map-line-halo" points="' + points + '" stroke-width="9"/>');
            parts.push('<polyline class="map-line" points="' + points + '" stroke="' + esc(line.color) + '" stroke-width="4.6"' + (dash ? ' stroke-dasharray="' + esc(dash) + '"' : '') + ' opacity="0.95"/>');
            parts.push('</g>');
          });
        });

        const kindRank = { area: 0, building: 1, landmark: 2, other: 2, station: 3 };
        const orderedPlaces = located.slice().sort(function (a, c) { return (kindRank[a.kind] || 0) - (kindRank[c.kind] || 0); });
        orderedPlaces.forEach(function (p) {
          const x = mapX(p.x), y = mapY(p.z);
          const group = model.groupByPlace.get(p.id);
          const isInterchange = group && group.entries.length > 1;
          const coordText = 'X ' + fmtNumber(p.x) + (p.y !== null ? ' · Y ' + fmtNumber(p.y) : '') + ' · Z ' + fmtNumber(p.z);
          parts.push('<g class="map-place" data-place="' + esc(p.id) + '">');
          parts.push('<title>' + esc(p.name + ' · ' + kindLabel(p.kind) + ' · ' + coordText) + '</title>');
          if (p.kind === 'station') {
            if (isInterchange) {
              parts.push('<circle class="map-marker-interchange" cx="' + x.toFixed(1) + '" cy="' + y.toFixed(1) + '" r="7.2"/>');
              parts.push('<circle cx="' + x.toFixed(1) + '" cy="' + y.toFixed(1) + '" r="2.8" fill="#ffffff"/>');
            } else {
              parts.push('<circle class="map-marker" cx="' + x.toFixed(1) + '" cy="' + y.toFixed(1) + '" r="5"/>');
            }
          } else if (p.kind === 'landmark') {
            parts.push('<path d="M ' + x.toFixed(1) + ' ' + (y - 7).toFixed(1) + ' L ' + (x + 7).toFixed(1) + ' ' + y.toFixed(1) + ' L ' + x.toFixed(1) + ' ' + (y + 7).toFixed(1) + ' L ' + (x - 7).toFixed(1) + ' ' + y.toFixed(1) + ' Z" fill="#f3b76e" stroke="#8f5b2a" stroke-width="1.4"/>');
          } else if (p.kind === 'building') {
            parts.push('<rect x="' + (x - 5.5).toFixed(1) + '" y="' + (y - 5.5).toFixed(1) + '" width="11" height="11" rx="1.5" fill="#83dccd" stroke="#2f8074" stroke-width="1.4"/>');
          } else if (p.kind === 'area') {
            parts.push('<rect x="' + (x - 8).toFixed(1) + '" y="' + (y - 6).toFixed(1) + '" width="16" height="12" rx="3" fill="#f7f4ff" stroke="#9b88e0" stroke-width="1.8" stroke-dasharray="3 3"/>');
          } else {
            parts.push('<circle cx="' + x.toFixed(1) + '" cy="' + y.toFixed(1) + '" r="4.5" fill="#b9a3b4" stroke="#6e5869" stroke-width="1.4"/>');
          }

          const labelW = Math.ceil(estimateTextWidth(p.name, 12) + 16);
          const labelH = 22;
          // 标签放在标记的右上方：既避开竖直走线，也避开水平走线。
          let lx = x + 11, ly = y - labelH - 8;
          if (lx + labelW > W - 10) lx = x - 11 - labelW;
          if (lx < 8) lx = x + 11;
          if (ly < 6) ly = y + 9;
          ly = Math.max(6, Math.min(H - labelH - 6, ly));
          parts.push('<rect class="map-label-plate" x="' + lx.toFixed(1) + '" y="' + ly.toFixed(1) + '" width="' + labelW + '" height="' + labelH + '" rx="5"/>');
          parts.push('<text class="map-label" x="' + (lx + 8).toFixed(1) + '" y="' + (ly + labelH / 2).toFixed(1) + '" dominant-baseline="central">' + esc(p.name) + '</text>');
          parts.push('</g>');
        });

        // 坐标刻度：根据当前范围（含底图范围）标出 X / Z 端点与中点。
        const xTicks = [b.minX, (b.minX + b.maxX) / 2, b.maxX];
        xTicks.forEach(function (value, i) {
          const anchor = i === 0 ? 'start' : i === 2 ? 'end' : 'middle';
          parts.push('<text class="map-axis-label" x="' + mapX(value).toFixed(1) + '" y="' + (H - 17) + '" text-anchor="' + anchor + '">X ' + esc(fmtNumber(value)) + '</text>');
        });
        parts.push('<text class="map-axis-label" x="12" y="' + mapY(b.minZ).toFixed(1) + '" dominant-baseline="central">Z ' + esc(fmtNumber(b.minZ)) + '</text>');
        parts.push('<text class="map-axis-label" x="12" y="' + mapY(b.maxZ).toFixed(1) + '" dominant-baseline="central">Z ' + esc(fmtNumber(b.maxZ)) + '</text>');
        parts.push('<text class="map-north" x="' + (W - 20) + '" y="25" text-anchor="end">N ↑</text>');
        parts.push('</g></svg>');
        host.innerHTML = parts.join('');

        const background = host.querySelector('#mapBackgroundImage');
        if (background) {
          background.addEventListener('error', function () {
            background.style.display = 'none';
            notice.hidden = false;
            notice.textContent = '底图加载失败：已保留坐标网格和地点。请检查 data/world.js 里 map.image 的路径，或确认图片与页面在同一发布目录下。';
          });
        }
      }

      /* ---------- Catalog ---------- */

      function catalogHaystack(p) {
        const group = model.groupByPlace.get(p.id);
        const lineParts = groupEntries(group).map(function (entry) {
          const line = model.lineById.get(entry.lineId);
          return entry.code + ' ' + (line ? line.id + ' ' + line.name : '');
        });
        return [p.id, p.name, p.kind, kindLabel(p.kind), p.status, statusLabel(p.status), p.summary, p.tags.join(' ')].concat(lineParts).join(' ').toLowerCase();
      }

      function renderCatalog() {
        const query = (byId('catalogSearch').value || '').trim().toLowerCase();
        const status = byId('catalogStatus').value;
        const filtered = model.places.filter(function (p) {
          if (status && p.status !== status) return false;
          if (!query) return true;
          return catalogHaystack(p).indexOf(query) >= 0;
        });
        byId('catalogCount').textContent = '筛选后 ' + filtered.length + ' / 共 ' + model.places.length + ' 个地点';
        const grid = byId('catalogGrid');
        if (!filtered.length) {
          grid.innerHTML = '<div class="empty-state"><span class="empty-glyph" aria-hidden="true">⌕</span><h2>' + (model.places.length ? '没有符合条件的地点' : '还没有地点档案') + '</h2><p>' + (model.places.length ? '换个关键词或清除状态筛选；搜索会匹配名称、标签、线路和站牌号。' : '在 data/world.js 的 places 里登记第一个地点。') + '</p></div>';
          return;
        }
        grid.innerHTML = filtered.map(function (p) {
          const group = model.groupByPlace.get(p.id);
          const entries = groupEntries(group);
          const kind = core.KIND[p.kind] || core.KIND.other;
          const interchange = entries.length > 1;
          const lineHtml = entries.length
            ? '<div class="place-lines">' + entries.map(function (entry) {
                const line = model.lineById.get(entry.lineId);
                return '<div class="place-line" style="--line-color:' + esc(line ? line.color : '#b9a3b4') + '"><i class="line-dot"></i><span>' + esc(line ? line.id + ' ' + line.name : entry.lineId) + '</span><code>' + esc(entry.code) + '</code></div>';
              }).join('') + '</div>'
            : '<p class="place-empty-lines">不在线路网中</p>';
          const tags = p.tags.length ? '<div class="tag-row">' + p.tags.map(function (tag) { return '<span class="tag">' + esc(tag) + '</span>'; }).join('') + '</div>' : '';
          const coords = p.hasCoords
            ? '<div class="coord-box"><span><b>X</b>' + esc(fmtNumber(p.x)) + '</span>' + (p.y !== null ? '<span><b>Y</b>' + esc(fmtNumber(p.y)) + '</span>' : '') + '<span><b>Z</b>' + esc(fmtNumber(p.z)) + '</span></div>'
            : '<div class="coord-box is-empty">还没有填写 X / Z 坐标</div>';
          return '<article class="place-card" data-place-id="' + esc(p.id) + '">' +
            '<div class="place-card-top"><span class="kind-tag"><i class="kind-icon" aria-hidden="true">' + esc(kind.icon) + '</i>' + esc(kind.label) + (interchange ? ' · 换乘站' : '') + '</span>' + statusPill(p.status) + '</div>' +
            '<h3>' + esc(p.name) + '</h3><div class="place-id">' + esc(p.id) + '</div>' +
            '<p class="place-summary' + (p.summary ? '' : ' is-empty') + '">' + esc(p.summary || '暂无说明。') + '</p>' + tags + coords + lineHtml +
          '</article>';
        }).join('');
      }

      function initCatalog() {
        byId('catalogSearch').addEventListener('input', renderCatalog);
        byId('catalogStatus').addEventListener('change', renderCatalog);
        renderCatalog();
      }

      /* ---------- Boot ---------- */

      initTabs();
      renderOverview();
      renderDiagnostics();
      initDiagnostics();
      initDiagram();
      initRoute();
      initMap();
      initCatalog();
      switchTab('overview');
    } catch (error) {
      fatal(error);
      if (window.console && window.console.error) window.console.error(error);
    }
  }

  if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', start);
  else start();
})();
