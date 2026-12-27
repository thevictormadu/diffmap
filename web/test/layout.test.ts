import assert from 'node:assert/strict';
import { test } from 'node:test';
import small from '../../src/main/resources/samples/order-service.json';
import grouped from '../../src/main/resources/samples/two-groups.json';
import large from '../../src/main/resources/samples/hundred-methods.json';
import { arrowsOverMethods } from '../src/geometry';
import { layoutMap, type Layout, type Rect } from '../src/layout';
import type { MapModel } from '../src/model';

const measure = (text: string) => text.length * 7;
const lay = (model: unknown) => layoutMap(model as MapModel, measure);

const inside = (inner: Rect, outer: Rect) =>
  inner.x > outer.x && inner.y > outer.y &&
  inner.x + inner.width < outer.x + outer.width && inner.y + inner.height < outer.y + outer.height;
const overlap = (a: Rect, b: Rect) =>
  a.x < b.x + b.width && b.x < a.x + a.width && a.y < b.y + b.height && b.y < a.y + a.height;

function assertNested(layout: Layout) {
  const files = new Map(layout.files.map((f) => [f.file.id, f]));
  const classes = new Map(layout.classes.map((c) => [c.cls.id, c]));
  for (const c of layout.classes) {
    const parent = c.cls.parentClassId ? classes.get(c.cls.parentClassId)! : files.get(c.cls.fileId)!;
    assert.ok(inside(c, parent), `${c.cls.id} is drawn inside its parent`);
  }
  for (const m of layout.members) {
    assert.ok(inside(m, classes.get(m.member.classId)!), `${m.member.id} is drawn inside its class`);
    for (const t of m.tags) assert.ok(inside(t, m), `"${t.text}" fits inside ${m.member.id}`);
  }
  const apart = (boxes: Rect[], what: string) => boxes.forEach((a, i) =>
    boxes.slice(i + 1).forEach((b) => assert.ok(!overlap(a, b), `${what} do not overlap`)));
  apart(layout.files, 'files');
  apart(layout.members, 'methods');
}

for (const [name, model, methods] of [['order service', small, 6], ['two groups', grouped, 11], ['100 methods', large, 100]] as const) {
  test(`${name}: every boundary is drawn, nested and separate`, async () => {
    const layout = await lay(model);
    assert.equal(layout.members.length, methods);
    assert.equal(layout.files.length, model.files.length);
    assert.equal(layout.classes.length, model.classes.length);
    assertNested(layout);
  });

  test(`${name}: every arrow is drawn, joins its methods and passes over none`, async () => {
    const layout = await lay(model);
    assert.equal(layout.edges.length, model.edges.length);
    assert.deepEqual(arrowsOverMethods(layout), []);
    const boxes = new Map(layout.members.map((m) => [m.member.id, m]));
    const touches = (p: { x: number; y: number }, b: Rect) =>
      (Math.abs(p.x - b.x) < 0.5 || Math.abs(p.x - b.x - b.width) < 0.5) && p.y > b.y && p.y < b.y + b.height;
    for (const { edge, points } of layout.edges) {
      assert.ok(touches(points[0]!, boxes.get(edge.from)!), `${edge.from} -> ${edge.to} starts at its caller`);
      assert.ok(touches(points.at(-1)!, boxes.get(edge.to)!), `${edge.from} -> ${edge.to} ends at its callee`);
      points.slice(1).forEach((p, i) => assert.ok(
        Math.abs(p.x - points[i]!.x) < 0.01 || Math.abs(p.y - points[i]!.y) < 0.01, 'segments are straight'));
    }
  });
}

test('two groups: each box holds exactly its own files', async () => {
  const layout = await lay(grouped);
  assert.deepEqual(layout.groups.map((g) => g.group.name), ['order', 'payment']);
  for (const g of layout.groups) {
    for (const f of layout.files) {
      const own = f.file.groupId === g.group.id;
      assert.ok(own ? inside(f, g) : !overlap(f, g), `${f.file.path} is ${own ? 'inside' : 'outside'} ${g.group.name}`);
    }
  }
  assert.ok(!overlap(layout.groups[0]!, layout.groups[1]!));
});

test('two groups: stacked with the caller first, so the map fits half a MacBook screen', async () => {
  const layout = await lay(grouped);
  const [order, payment] = layout.groups;
  assert.ok(order!.y + order!.height < payment!.y);
  const flat = structuredClone(grouped) as unknown as MapModel;
  for (const f of flat.files) f.groupId = null;
  assert.ok(layout.width < (await lay(flat)).width, 'group boxes do not make the map wider');
});

test('two groups: only arrows between groups are marked as crossing', async () => {
  const layout = await lay(grouped);
  const crossing = layout.edges.filter((e) => e.crossesGroups).map((e) => e.edge.to.split('#')[1]);
  assert.deepEqual(crossing.sort(), ['charge(Order)', 'refund(Order)']);
});

test('group boxes are hidden when all files are in one group', async () => {
  const single = structuredClone(grouped) as unknown as MapModel;
  for (const f of single.files) f.groupId = 'package:order';
  const layout = await lay(single);
  assert.deepEqual(layout.groups, []);
  assert.ok(layout.edges.every((e) => !e.crossesGroups));
});

test('the check itself notices an arrow drawn over a method', async () => {
  const layout = await lay(small);
  const box = layout.members[0]!;
  layout.edges.push({
    edge: { from: 'a', to: 'b', kind: 'calls', certainty: 'exact' }, crossesGroups: false,
    points: [{ x: box.x - 5, y: box.y + 9 }, { x: box.x + box.width + 5, y: box.y + 9 }],
  });
  assert.equal(arrowsOverMethods(layout).length, 1);
});

test('OrderService.java frames both of its classes', async () => {
  const layout = await lay(small);
  const file = layout.files.find((f) => f.file.path.endsWith('OrderService.java'))!;
  const names = layout.classes.filter((c) => inside(c, file)).map((c) => c.cls.name);
  assert.deepEqual(names, ['OrderService', 'PriceCalculator']);
});

test('files run left to right from caller to callee', async () => {
  const layout = await lay(small);
  const x = (name: string) => layout.files.find((f) => f.file.path.endsWith(`/${name}.java`))!.x;
  assert.ok(x('OrderController') < x('OrderService'));
  assert.ok(x('OrderService') < x('OrderRepository'));
  assert.equal(x('OrderRepository'), x('EmailSender'));
});

test('an arrow to an unknown member is an error, not a missing arrow', async () => {
  const broken = structuredClone(small) as unknown as MapModel;
  broken.edges[0]!.to = 'nowhere';
  await assert.rejects(lay(broken), /nowhere/);
});
