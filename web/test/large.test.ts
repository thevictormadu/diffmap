import assert from 'node:assert/strict';
import { test } from 'node:test';
import { callsOf, callsText, layoutMap, type Layout, type Point, type Rect } from '../src/layout';
import { numbersOf } from '../src/draw';
import { routeCounted } from '../src/routes';
import type { Picture, PictureEdge } from '../src/picture';
import { fanMap, randomMap } from './fan-map';
import { pictureOf } from './map-model';

const measure = (text: string) => text.length * 7;

/** The same map as a large one, where every arrow from file to file is only counted. */
function counted(picture: Picture): Picture {
  const fileOfClass = new Map(picture.classes.map((c) => [c.id, c.fileId]));
  const fileOf = new Map(picture.members.map((m) => [m.id, fileOfClass.get(m.classId)]));
  return { ...picture, edges: picture.edges.map((e) => ({ ...e, counted: fileOf.get(e.from) !== fileOf.get(e.to) })) };
}

/** Forty files in three groups. Each calls four others. */
function overview(): Picture {
  const ids = Array.from({ length: 40 }, (_, i) => `f${i}`);
  return pictureOf({
    groups: ['a', 'b', 'c'].map((id) => ({ id, name: id })),
    files: ids.map((id, i) => ({ id, groupId: 'abc'[Math.min(2, Math.floor(i / 6))]!, path: `${id}.java`, status: 'changed' })),
    classes: ids.map((id) => ({ id: `${id}:c`, fileId: id, parentClassId: null, name: id, kind: 'class' })),
    members: ids.map((id) => ({ id: `${id}#m`, classId: `${id}:c`, signature: 'm()', status: 'changed' })),
    edges: ids.flatMap((id, i) => [1, 7, 11, 23].map((by) => ({ from: `${id}#m`, to: `f${(i + by) % 40}#m`, certainty: 'exact' as const }))),
  });
}

const passes = (a: Point, b: Point, box: Rect, by: number) =>
  Math.max(a.x, b.x) > box.x - by && Math.min(a.x, b.x) < box.x + box.width + by && Math.max(a.y, b.y) > box.y - by && Math.min(a.y, b.y) < box.y + box.height + by;

function checkArrows(picture: Picture, layout: Layout): number {
  let routed = 0;
  const homeOf = new Map(layout.members.map((m) => [m.member.id, layout.files.find((f) => f.file.id === picture.classes.find((c) => c.id === m.member.classId)!.fileId)!]));
  const boxes = new Map(layout.members.map((m) => [m.member.id, m]));
  for (const { member } of layout.members) {
    const edges = picture.edges.filter((e) => e.counted && (e.from === member.id || e.to === member.id));
    const arrows = routeCounted(layout, member.id, edges);
    assert.equal(arrows.length, edges.length, `every arrow of ${member.id} is drawn`);
    for (const { edge, points } of arrows) {
      routed++;
      const [from, to] = [boxes.get(edge.from)!, boxes.get(edge.to)!];
      assert.equal(points[0]!.x, from.x + from.width, 'it leaves its caller on the right');
      assert.equal(points.at(-1)!.x, to.x, 'it reaches what is called on the left');
      assert.ok(points.at(-1)!.y > to.y && points.at(-1)!.y < to.y + to.height);
      points.slice(1).forEach((p, i) => {
        assert.ok(p.x === points[i]!.x || p.y === points[i]!.y, 'it only runs along rows and columns');
        for (const file of layout.files) {
          if (file === homeOf.get(edge.from) || file === homeOf.get(edge.to)) continue;
          assert.ok(!passes(points[i]!, p, file, 4), `${edge.from} -> ${edge.to} keeps clear of ${file.file.id}`);
        }
      });
    }
  }
  return routed;
}

test('asked-for arrows run round every file, on a crowded map and on 40 made-up ones', async () => {
  let routed = 0;
  for (const model of [fanMap(), ...Array.from({ length: 40 }, (_, i) => randomMap(i + 1))]) {
    const picture = counted(pictureOf(model));
    routed += checkArrows(picture, await layoutMap(picture, measure));
  }
  assert.ok(routed > 500, `${routed} arrows were checked`);
});

test('a large map is narrow, keeps its groups, and only its counts say what is not drawn', async () => {
  const drawn = await layoutMap(overview(), measure);
  const picture = counted(overview());
  const layout = await layoutMap(picture, measure);
  assert.ok(layout.width < drawn.width / 1.5, `${layout.width} instead of ${drawn.width}`);
  assert.equal(layout.edges.length, 0);
  assert.equal(layout.calls.reduce((sum, c) => sum + c.out, 0), picture.edges.length);
  assert.equal(layout.calls.reduce((sum, c) => sum + c.into, 0), picture.edges.length);
  assert.deepEqual(callsText({ into: 1, out: 4 }), ['→ 1 call', '4 calls →']);
  for (const c of layout.calls) {
    const row = layout.members.find((m) => m.member.id === c.id)!;
    assert.ok(c.x > row.x && c.x + c.width <= row.x + row.width + 1, 'the count fits in its row');
  }
  checkArrows(picture, layout);
});

test('opening a file on a large map moves no other file to another column', async () => {
  const picture = counted(overview());
  const shut: Picture = { ...picture, members: picture.members.filter((m) => m.id !== 'f9#m'), classes: picture.classes.filter((c) => c.fileId !== 'f9'),
    files: picture.files.map((f) => (f.id === 'f9' ? { ...f, collapsed: true } : f)),
    edges: picture.edges.map((e) => ({ ...e, from: e.from === 'f9#m' ? 'f9' : e.from, to: e.to === 'f9#m' ? 'f9' : e.to })) };
  const before = await layoutMap(shut, measure);
  const after = await layoutMap(picture, measure, before.placement);
  assert.deepEqual(after.placement, before.placement);
  assert.ok(before.calls.some((c) => c.id === 'f9' && c.out === 4 && c.into === 4));
});

test('a map that is drawn again is the same as one drawn for the first time', async () => {
  const picture = pictureOf(fanMap());
  const first = await layoutMap(picture, measure);
  const wider: Picture = { ...picture, members: picture.members.map((m, i) => (i === 0 ? { ...m, label: `${m.label} with a much longer name` } : m)) };
  const changed = await layoutMap(wider, measure, first.placement);
  assert.notDeepEqual(changed.members, first.members);
  assert.deepEqual(await layoutMap(picture, measure, first.placement), first);
});

test('the arrows of a flow are drawn on a large map', async () => {
  const picture = counted(overview());
  picture.edges[0]!.counted = false;
  const layout = await layoutMap(picture, measure);
  assert.deepEqual(layout.edges.map((e) => e.edge.id), [picture.edges[0]!.id]);
});

test('arrows that share a line have one number for all their calls', async () => {
  const picture = pictureOf(fanMap());
  const plain = await layoutMap(picture, measure);
  assert.ok([...numbersOf(plain.edges).values()].every((n) => n.calls === 1), 'nothing to add up');
  for (const e of picture.edges) if (e.from === 'Hub#many') e.count = 3;
  const layout = await layoutMap(picture, measure);
  const numbers = [...numbersOf(layout.edges)].filter(([e, n]) => e.edge.from === 'Hub#many' && n.calls > 1);
  assert.deepEqual(numbers.map(([, n]) => n.calls), [3 * picture.edges.filter((e) => e.from === 'Hub#many').length]);
});

/** Joins the groups of a map as the plugin does. */
function joined(picture: Picture): Picture {
  const groupOf = new Map(picture.members.map((m) => [m.id, picture.files.find((f) => `${f.id}:c` === m.classId)!.groupId!]));
  const between = new Map<string, PictureEdge>();
  for (const e of picture.edges.filter((edge) => edge.counted)) {
    const [from, to] = [groupOf.get(e.from)!, groupOf.get(e.to)!];
    if (from === to) continue;
    const id = `groups ${from} -> ${to}`;
    const line = between.get(id) ?? { id, from, to, certainty: 'exact', count: 0, tooltip: '', explanation: null, behind: [] };
    between.set(id, { ...line, count: line.count + e.count, behind: [...line.behind!, e.id] });
  }
  return { ...picture, between: [...between.values()] };
}

/** Forty files in as many groups as asked for. */
function grouped(many: number): Picture {
  const picture = counted(overview());
  const id = (i: number) => `g${String(i % many).padStart(2, '0')}`;
  return joined({ ...picture, groups: Array.from({ length: many }, (_, i) => ({ id: id(i), name: id(i), collapsed: false, summary: '' })),
    files: picture.files.map((f, i) => ({ ...f, groupId: id(i) })) });
}

test('arrows between groups run on the right of every group, and none hides another or a number', async () => {
  for (const many of [2, 3, 8, 20]) {
    const picture = grouped(many);
    const layout = await layoutMap(picture, measure);
    assert.equal(layout.between.length, picture.between!.length);
    const right = Math.max(...layout.groups.map((g) => g.x + g.width));
    const arrivals = layout.between.map(({ edge, points }) => {
      const [from, to] = [edge.from, edge.to].map((id) => layout.groups.find((g) => g.group.id === id)!) as unknown as [Rect, Rect];
      const [start, end] = [points[0]!, points.at(-1)!];
      assert.equal(start.x, from.x + from.width);
      assert.equal(end.x, to.x + to.width);
      assert.ok(start.y > from.y && start.y < from.y + from.height && end.y > to.y && end.y < to.y + to.height, 'both ends are at their group');
      const lane = points[1]!.x;
      assert.ok(lane >= right + measure(callsOf(edge.count)) + 10, 'the number has room');
      assert.ok(lane < layout.width && lane <= right + 200, 'the lanes stay narrow');
      return { id: edge.id, from: edge.from, lane, y: end.y, out: start.y };
    });
    for (const a of arrivals) {
      for (const b of arrivals) {
        if (a.id !== b.id) assert.ok(Math.abs(a.y - b.y) >= 14, `${a.id} and ${b.id} arrive apart`);
        assert.ok(Math.abs(a.y - b.out) >= 14, `${a.id} arrives apart from where ${b.id} leaves`);
        if (a.from !== b.from && a.lane === b.lane) {
          const span = (of: string) => arrivals.filter((x) => x.from === of).flatMap((x) => [x.y, x.out]);
          assert.ok(Math.max(...span(a.from)) < Math.min(...span(b.from)) || Math.max(...span(b.from)) < Math.min(...span(a.from)), 'no two groups share a stretch');
        }
      }
    }
  }
});

test('a map without arrows between groups is laid out as before', async () => {
  const { between: _, ...picture } = grouped(3);
  assert.deepEqual(await layoutMap({ ...picture, between: [] }, measure), await layoutMap(picture, measure));
});
