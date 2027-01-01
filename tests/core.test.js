'use strict';

const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');
const core = require('../core.js');

const root = path.join(__dirname, '..');

function loadSample() {
  const sandbox = { window: {} };
  vm.runInNewContext(fs.readFileSync(path.join(root, 'data', 'world.js'), 'utf8'), sandbox, { filename: 'data/world.js' });
  return sandbox.window.WORLD;
}

function clone(value) { return JSON.parse(JSON.stringify(value)); }

function makeWorld() {
  return {
    meta: { name: '测试世界', version: '1.21.1', seed: '', updated: '', demo: false, note: '' },
    places: [
      { id: 'a', name: '甲', kind: 'station', status: 'built', x: 0, z: 0 },
      { id: 'b', name: '乙', kind: 'station', status: 'built', x: 100, z: 0 },
      { id: 'c', name: '丙', kind: 'station', status: 'built', x: 200, z: 100 },
      { id: 'd', name: '丁', kind: 'station', status: 'built', x: 300, z: 100 }
    ],
    lines: [
      { id: '01', name: '一号线', color: '#ef7c8e', status: 'built', stations: ['a', 'b'] },
      { id: '02', name: '二号线', color: '#55b7d4', status: 'built', stations: ['c', 'd'] }
    ],
    layout: {},
    map: { image: '', bounds: { minX: -50, maxX: 350, minZ: -50, maxZ: 150 } }
  };
}

function codesOf(model) {
  return model.diagnostics.map(function (d) { return d.code; });
}

test('示例世界：无自检问题，线路、换乘和站牌号一致', function () {
  const raw = loadSample();
  const snapshot = JSON.stringify(raw);
  const model = core.normalizeWorld(raw);

  assert.equal(JSON.stringify(raw), snapshot, 'normalizeWorld 不应改动原始数据');
  assert.deepEqual(model.diagnostics, []);
  assert.equal(model.meta.demo, true);
  assert.equal(model.stats.lineCount, 3);
  assert.equal(model.stats.builtLineCount, 2);
  assert.equal(model.stats.placeCount, 9);
  assert.equal(model.stats.stationCount, 8);
  assert.equal(model.stats.interchangeCount, 3);
  assert.equal(model.stats.locatedCount, 9);
  assert.deepEqual(model.lines.map(function (line) { return line.id; }), ['01', '02', '03']);
  assert.deepEqual(model.lines[0].entries.map(function (entry) { return entry.code; }), ['01-01', '01-02', '01-03', '01-04']);
  assert.deepEqual(model.lines[2].entries.map(function (entry) { return entry.code; }), ['03-01', '03-02', '03-03']);

  const harbor = model.groupByPlace.get('harbor');
  assert.equal(harbor.isInterchange, true);
  assert.deepEqual(harbor.entries.map(function (entry) { return entry.lineId; }), ['01', '02']);
  assert.deepEqual(harbor.entries.map(function (entry) { return entry.code; }), ['01-01', '02-02']);
  assert.equal(model.groupByPlace.get('wishwell'), undefined, '不在线路里的地标不是车站');

  assert.equal(model.schematic.positions.harbor.pinned, true);
  assert.equal(model.schematic.positions.harbor.label, 'right');
  assert.equal(model.schematic.positions.library.x, -3);
});

test('站牌号：线路号补零、自动编号、固定编号与回退', function () {
  const raw = makeWorld();
  raw.lines = [
    { id: 1, status: 'built', stations: ['a', { place: 'b', code: '01-09' }, 'c'] }
  ];
  raw.lines[0].stations.push('a'); // 同线重复
  raw.lines[0].stations.push('missing'); // 未知地点
  raw.lines[0].stations.push({ place: 'd', code: 'BAD' }); // 非法固定号 → 自动
  const model = core.normalizeWorld(raw);
  const line = model.lines[0];

  assert.equal(line.id, '01');
  assert.equal(line.name, '01 号线', '缺省名称使用线路号');
  assert.equal(line.entries.length, 4, '重复站和未知站应被跳过');
  assert.deepEqual(line.entries.map(function (entry) { return entry.code; }), ['01-01', '01-09', '01-03', '01-04']);
  const diags = codesOf(model);
  assert.ok(diags.includes('stop-duplicate'));
  assert.ok(diags.includes('stop-place-unknown'));
  assert.ok(diags.includes('code-format-invalid'));

  // 固定号重复：后一个回退到自动号。
  const raw2 = makeWorld();
  raw2.lines = [{ id: '01', status: 'built', stations: [{ place: 'a', code: '01-01' }, { place: 'b', code: '01-01' }] }];
  const model2 = core.normalizeWorld(raw2);
  assert.deepEqual(model2.lines[0].entries.map(function (entry) { return entry.code; }), ['01-01', '01-02']);
  assert.ok(codesOf(model2).includes('code-duplicate'));

  // 固定的后段站牌号会挡住后面的自动号，自动号要顺延到空号。
  const raw3 = makeWorld();
  raw3.lines = [{ id: '01', status: 'built', stations: [{ place: 'a', code: '01-02' }, 'b', 'c', 'd'] }];
  const model3 = core.normalizeWorld(raw3);
  assert.deepEqual(model3.lines[0].entries.map(function (entry) { return entry.code; }), ['01-02', '01-03', '01-04', '01-05']);
  assert.ok(codesOf(model3).includes('code-auto-adjusted'));
  assert.equal(codesOf(model3).includes('code-duplicate'), false);
});

test('自检：非法状态回退、缺坐标、状态不一致、未入线车站', function () {
  const raw = makeWorld();
  raw.places = [
    { id: 'a', name: '甲', kind: 'station', status: 'built', x: 0, z: 0 },
    { id: 'b', name: '乙', kind: 'station', status: 'planned', x: null, z: 0 },
    { id: 'c', name: '丙', kind: 'station', status: 'weird', x: 10, z: 10 },
    { id: 'd', name: '丁', kind: 'castle', status: 'built', x: 20, z: 20 },
    { id: 'x', name: '未知', kind: 'landmark', status: 'built', x: 5, z: 5 }
  ];
  raw.lines = [{ id: '01', status: 'built', stations: ['a', 'b', 'd'] }];

  const model = core.normalizeWorld(raw);
  const diags = codesOf(model);
  assert.equal(model.placeById.get('c').status, 'planned');
  assert.equal(model.placeById.get('d').kind, 'other');
  assert.ok(diags.includes('place-status-invalid'));
  assert.ok(diags.includes('place-kind-invalid'));
  assert.ok(diags.includes('line-status-mismatch'));
  assert.ok(diags.includes('station-unlinked'));
  assert.ok(diags.includes('line-coordinate-missing'));
  assert.equal(model.diagnostics.some(function (d) { return d.level === 'error'; }), false);

  // 已建成/建设中却缺坐标必须提醒。
  const raw2 = makeWorld();
  raw2.places[0].x = null;
  raw2.places[0].status = 'building';
  raw2.lines = [{ id: '01', status: 'planned', stations: ['a'] }];
  const model2 = core.normalizeWorld(raw2);
  assert.ok(codesOf(model2).includes('place-coordinate-missing'));
  assert.ok(codesOf(model2).includes('line-too-short'));
});

test('自检：重复 ID、非法线路号、空世界、缺世界', function () {
  const raw = makeWorld();
  raw.places.push({ id: 'a', name: '重复甲', kind: 'station', status: 'built', x: 0, z: 0 });
  raw.lines.push({ id: '01', name: '重复线', status: 'built', stations: ['a', 'b'] });
  raw.lines.push({ id: '100', name: '非法线', status: 'built', stations: ['a', 'b'] });
  const model = core.normalizeWorld(raw);
  assert.equal(model.places.length, 4);
  assert.equal(model.lines.length, 2);
  const diags = codesOf(model);
  assert.ok(diags.includes('place-id-duplicate'));
  assert.ok(diags.includes('line-id-duplicate'));
  assert.ok(diags.includes('line-id-invalid'));

  const empty = core.normalizeWorld({});
  assert.equal(empty.stats.lineCount, 0);
  assert.equal(empty.stats.placeCount, 0);
  assert.ok(codesOf(empty).includes('places-missing'));
  assert.ok(codesOf(empty).includes('lines-missing'));

  const missing = core.normalizeWorld(undefined);
  assert.ok(codesOf(missing).includes('world-missing'));
  assert.deepEqual(core.findRoute(missing, 'a', 'b'), { ok: false, reason: 'unknown' });
});

test('示意图：自动布局、手工覆盖、标签和重合提醒', function () {
  const raw = makeWorld();
  raw.lines = [
    { id: '01', status: 'built', stations: ['a', 'b'] },
    { id: '02', status: 'built', stations: ['b', 'c'] }
  ];
  // 不写 layout：全是自动排布草稿。
  const auto = core.normalizeWorld(raw);
  assert.equal(auto.schematic.hasManual, false);
  assert.equal(auto.schematic.positions.a.x, -1);
  assert.equal(auto.schematic.positions.a.y, 0);
  assert.equal(auto.schematic.positions.b.x, 0);
  assert.equal(auto.schematic.positions.b.y, 1);
  assert.equal(auto.schematic.positions.c.x, 1);
  assert.equal(auto.schematic.positions.c.y, 2);
  assert.equal(auto.schematic.positions.b.label, 'right', '两侧邻站方向抵消时回退为右侧标签');
  assert.equal(auto.schematic.positions.a.label, 'left', '邻站在右边时标签放左边');

  // 手工覆盖：只认在线地点；不合法的手工坐标回退自动。
  const raw2 = clone(raw);
  raw2.layout = {
    b: { x: 10, y: 20, label: 'top' },
    a: { x: 'oops', y: 3 },
    missing: { x: 1, y: 2 }
  };
  const manual = core.normalizeWorld(raw2);
  assert.equal(manual.schematic.hasManual, true);
  assert.equal(manual.schematic.positions.b.x, 10);
  assert.equal(manual.schematic.positions.b.y, 20);
  assert.equal(manual.schematic.positions.b.label, 'top');
  assert.equal(manual.schematic.positions.b.pinned, true);
  assert.equal(manual.schematic.positions.a.x, -1);
  assert.equal(manual.schematic.positions.a.pinned, false);
  assert.ok(codesOf(manual).includes('layout-invalid'));
  assert.equal(codesOf(manual).includes('layout-overlap'), false);

  // 两个站被固定到同一个坐标 → 提醒；坏标签回退自动方位。
  const raw3 = clone(raw);
  raw3.layout = { a: { x: 5, y: 5, label: 'diagonal' }, b: { x: 5, y: 5 } };
  const overlapped = core.normalizeWorld(raw3);
  assert.ok(codesOf(overlapped).includes('layout-overlap'));
  assert.ok(codesOf(overlapped).includes('layout-label-invalid'));
  assert.notEqual(overlapped.schematic.positions.a.label, 'diagonal');
});

test('线路规划：直达、跨线换乘、同站与未知地点', function () {
  const model = core.normalizeWorld(loadSample());

  const direct = core.findRoute(model, 'harbor', 'ranch');
  assert.equal(direct.ok, true);
  assert.equal(direct.transfers, 0);
  assert.equal(direct.hops, 3);
  assert.deepEqual(direct.legs.map(function (leg) { return leg.lineId; }), ['01']);
  assert.deepEqual(direct.pathPlaceIds, ['harbor', 'bakery', 'library', 'ranch']);
  assert.deepEqual(direct.legs[0].codes, ['01-01', '01-02', '01-03', '01-04']);

  // harbor → museum：沿 02 号线坐到观星台，换 03 号线坐一站。比经 01 号线在图书馆换乘更短。
  const transfer = core.findRoute(model, 'harbor', 'museum');
  assert.equal(transfer.ok, true);
  assert.equal(transfer.transfers, 1);
  assert.equal(transfer.hops, 2);
  assert.deepEqual(transfer.legs.map(function (leg) { return leg.lineId; }), ['02', '03']);
  assert.deepEqual(transfer.pathPlaceIds, ['harbor', 'observatory', 'museum']);
  assert.deepEqual(transfer.transferPlaces, [{ placeId: 'observatory', fromLineId: '02', toLineId: '03' }]);
  assert.equal(transfer.hops * core.RIDE_COST + transfer.transfers * core.TRANSFER_COST, 50);

  // 跨一条线：花园 → 牧场，在晴湾由 02 换 01。
  const across = core.findRoute(model, 'garden', 'ranch');
  assert.equal(across.ok, true);
  assert.equal(across.transfers, 1);
  assert.equal(across.hops, 4);
  assert.deepEqual(across.legs.map(function (leg) { return leg.lineId; }), ['02', '01']);
  assert.deepEqual(across.transferPlaces, [{ placeId: 'harbor', fromLineId: '02', toLineId: '01' }]);
  assert.equal(across.hops * core.RIDE_COST + across.transfers * core.TRANSFER_COST, 70);

  // 反向等价（代价与换乘次数不变）。
  const reverse = core.findRoute(model, 'museum', 'harbor');
  assert.equal(reverse.ok, true);
  assert.equal(reverse.transfers, 1);
  assert.equal(reverse.hops, 2);
  assert.deepEqual(reverse.legs.map(function (leg) { return leg.lineId; }), ['03', '02']);

  assert.deepEqual(core.findRoute(model, 'harbor', 'harbor'), { ok: false, reason: 'same' });
  assert.deepEqual(core.findRoute(model, 'harbor', 'wishwell'), { ok: false, reason: 'unknown' });
  assert.deepEqual(core.findRoute(model, 'harbor', 'nope'), { ok: false, reason: 'unknown' });
});

test('线路规划：不连通线路返回 no-route；单线可规划', function () {
  const raw = makeWorld();
  const model = core.normalizeWorld(raw);
  assert.deepEqual(core.findRoute(model, 'b', 'c'), { ok: false, reason: 'no-route' });

  const one = makeWorld();
  one.lines = [{ id: '01', name: '一号线', status: 'built', stations: ['a', 'b'] }];
  const oneModel = core.normalizeWorld(one);
  const route = core.findRoute(oneModel, 'b', 'a');
  assert.equal(route.ok, true);
  assert.equal(route.hops, 1);
  assert.equal(route.transfers, 0);
  assert.deepEqual(route.pathPlaceIds, ['b', 'a']);
  assert.deepEqual(route.legs[0].codes, ['01-02', '01-01'], '反向乘车时站牌号顺序随停靠顺序');
});

test('位置图范围：并集会包含底图范围；非法底图配置被拒绝', function () {
  const sample = core.normalizeWorld(loadSample());
  const extent = core.getMapExtent(sample);
  assert.equal(extent.ok, true);
  assert.deepEqual(extent.imageBounds, { minX: -400, maxX: 120, minZ: -280, maxZ: 400 });
  assert.deepEqual(extent.bounds, { minX: -400, maxX: 120, minZ: -280, maxZ: 400 });
  assert.equal(extent.image, '');

  const raw = makeWorld();
  raw.map = { image: 'javascript:alert(1)', bounds: { minX: 10, maxX: 0, minZ: -5, maxZ: 5 } };
  const bad = core.normalizeWorld(raw);
  assert.equal(bad.map.image, '');
  assert.equal(bad.map.bounds, null);
  assert.ok(codesOf(bad).includes('map-image-invalid'));
  assert.ok(codesOf(bad).includes('map-bounds-invalid'));
  for (const unsafe of ['http://example.com/map.png', 'data:image/png;base64,AA==', '//example.com/map.png']) {
    const unsafeRaw = makeWorld();
    unsafeRaw.map = { image: unsafe };
    assert.equal(core.normalizeWorld(unsafeRaw).map.image, '', '仅允许相对路径或 https：' + unsafe);
  }
  const secure = makeWorld();
  secure.map = { image: 'https://example.com/map.png' };
  assert.equal(core.normalizeWorld(secure).map.image, 'https://example.com/map.png');
  const fallback = core.getMapExtent(bad);
  assert.equal(fallback.ok, true);
  assert.deepEqual(fallback.bounds, { minX: 0, maxX: 300, minZ: 0, maxZ: 100 });

  const good = makeWorld();
  good.map = { image: 'assets/world-map.png', bounds: { minX: -100, maxX: 500, minZ: -50, maxZ: 300 } };
  const model = core.normalizeWorld(good);
  assert.equal(model.map.image, 'assets/world-map.png');
  assert.deepEqual(model.map.bounds, { minX: -100, maxX: 500, minZ: -50, maxZ: 300 });
  const merged = core.getMapExtent(model);
  assert.deepEqual(merged.bounds, { minX: -100, maxX: 500, minZ: -50, maxZ: 300 });

  const noBounds = makeWorld();
  noBounds.map = { image: 'assets/world-map.png' };
  const noBoundsModel = core.normalizeWorld(noBounds);
  assert.ok(codesOf(noBoundsModel).includes('map-bounds-missing'));

  // bounds: null 表示还没量底图范围，不应误报成非法范围。
  const explicitNull = makeWorld();
  explicitNull.map = { image: '', bounds: null };
  const explicitNullModel = core.normalizeWorld(explicitNull);
  assert.equal(explicitNullModel.map.bounds, null);
  assert.equal(codesOf(explicitNullModel).includes('map-bounds-invalid'), false);

  const noCoords = core.normalizeWorld({ meta: {} });
  assert.equal(core.getMapExtent(noCoords).ok, false);
});

test('文本转义与线路号规范化', function () {
  assert.equal(core.escapeHtml('<b>&"\'</b>'), '&lt;b&gt;&amp;&quot;&#39;&lt;/b&gt;');
  assert.equal(core.escapeHtml(null), '');
  assert.equal(core.normalizeLineId('7'), '07');
  assert.equal(core.normalizeLineId('01'), '01');
  assert.equal(core.normalizeLineId('0'), null);
  assert.equal(core.normalizeLineId('100'), null);
  assert.equal(core.normalizeLineId('1.5'), null);
  assert.equal(core.normalizeLineId('A1'), null);
  assert.equal(core.normalizeLineId(null), null);
});
