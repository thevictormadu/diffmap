import assert from 'node:assert/strict';
import { test } from 'node:test';
import small from '../../src/test/resources/maps/order-service.json';
import grouped from '../../src/test/resources/maps/two-groups.json';
import large from '../../src/test/resources/maps/hundred-methods.json';
import { arrowsAlongEachOther, arrowsOverMethods, joinsOf } from '../src/geometry';
import { layoutMap, wrap, type Layout, type Rect } from '../src/layout';
import { middleOf, shorten } from '../src/draw';
import { noteFor } from '../src/popup';
import { nextBox } from '../src/keys';
import type { Picture } from '../src/picture';
import { fanMap, randomMap } from './fan-map';
import { pictureOf, type MapModel } from './map-model';

const measure = (text: string) => text.length * 7;
const lay = (model: unknown) => layoutMap(pictureOf(model as MapModel), measure);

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

for (const [name, model] of [['order service', small], ['two groups', grouped], ['100 methods', large], ['few and many arrows', fanMap()]] as const) {
  test(`${name}: no two arrows run along each other, except on the line that a crowded method shares`, async () => {
    const layout = await lay(model);
    assert.equal(layout.edges.length, model.edges.length);
    assert.deepEqual(arrowsAlongEachOther(layout), []);
    assert.deepEqual(arrowsOverMethods(layout), []);
    assertNested(layout);
  });
}

test('80 made-up maps: no two arrows run along each other and none passes over a method', async () => {
  for (let seed = 0; seed < 80; seed++) {
    const layout = await lay(randomMap(seed));
    assert.deepEqual([...arrowsAlongEachOther(layout), ...arrowsOverMethods(layout)], [], `map ${seed}`);
  }
});

test('the check itself notices two arrows on one line, and lets a crowded method share one', async () => {
  const line = (from: string, to: string, y: number, height: number) => ({
    edge: { id: `${from}${to}`, from, to, certainty: 'exact' as const, count: 1, tooltip: '', explanation: null }, crossesGroups: false, joins: [],
    points: [{ x: 0, y }, { x: 20, y }, { x: 20, y: height }, { x: 40, y: height }],
  });
  const layout = { ...(await lay(small)), edges: [line('a', 'b', 0, 50), line('c', 'd', 1, 90)] };
  assert.equal(arrowsAlongEachOther(layout).length, 1);
  layout.edges = ['b', 'c', 'd', 'e'].map((to, i) => line('a', to, 0, 50 + i * 10));
  assert.equal(arrowsAlongEachOther(layout).length, 6, 'four arrows have to be apart');
  layout.edges.push(line('a', 'f', 0, 90));
  assert.deepEqual(arrowsAlongEachOther(layout), [], 'five may share a line');
});

test('a dot marks each place where a shared line splits, and other arrows have none', async () => {
  assert.deepEqual(joinsOf([
    [{ x: 0, y: 0 }, { x: 10, y: 0 }, { x: 10, y: 20 }, { x: 30, y: 20 }],
    [{ x: 0, y: 0 }, { x: 10, y: 0 }, { x: 10, y: 40 }, { x: 30, y: 40 }],
    [{ x: 0, y: 0 }, { x: 50, y: 0 }],
  ]), [[{ x: 10, y: 20 }, { x: 10, y: 0 }], [{ x: 10, y: 20 }, { x: 10, y: 0 }], [{ x: 10, y: 0 }]]);
  const layout = await lay(fanMap());
  const joins = (from: string, to: string) => layout.edges.find((e) => e.edge.from === from && e.edge.to === to)!.joins.length;
  assert.equal(joins('Hub#few', 'Leaf#leaf1'), 0);
  assert.ok(joins('Hub#many', 'Leaf#leaf1') > 0);
  assert.ok(joins('Hub#caller1', 'Far#far7') > 0);
  for (const { points, joins: at } of layout.edges) {
    for (const p of at) assert.ok(points.slice(1).some((q, i) => (q.x === points[i]!.x && q.x === p.x) || (q.y === points[i]!.y && q.y === p.y)), 'a dot is on its line');
  }
});

test('two groups: each box holds exactly its own files', async () => {
  const layout = await lay(grouped);
  assert.deepEqual(layout.groups.map((g) => g.group.name), ['order', 'payment']);
  for (const g of layout.groups) {
    for (const f of layout.files) {
      const own = f.file.groupId === g.group.id;
      assert.ok(own ? inside(f, g) : !overlap(f, g), `${f.file.name} is ${own ? 'inside' : 'outside'} ${g.group.name}`);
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
    edge: { id: 'x', from: 'a', to: 'b', certainty: 'exact', count: 1, tooltip: '', explanation: null }, crossesGroups: false, joins: [],
    points: [{ x: box.x - 5, y: box.y + 9 }, { x: box.x + box.width + 5, y: box.y + 9 }],
  });
  assert.equal(arrowsOverMethods(layout).length, 1);
});

test('OrderService.java frames both of its classes', async () => {
  const layout = await lay(small);
  const file = layout.files.find((f) => f.file.name === 'OrderService.java')!;
  const names = layout.classes.filter((c) => inside(c, file)).map((c) => c.cls.title);
  assert.deepEqual(names, ['OrderService', 'PriceCalculator']);
});

test('files run left to right from caller to callee', async () => {
  const layout = await lay(small);
  const x = (name: string) => layout.files.find((f) => f.file.name === `${name}.java`)!.x;
  assert.ok(x('OrderController') < x('OrderService'));
  assert.ok(x('OrderService') < x('OrderRepository'));
  assert.equal(x('OrderRepository'), x('EmailSender'));
});

test('an arrow to an unknown member is an error, not a missing arrow', async () => {
  const broken = structuredClone(small) as unknown as MapModel;
  broken.edges[0]!.to = 'nowhere';
  await assert.rejects(lay(broken), /nowhere/);
});

/** A picture with arrows to a class header, a collapsed file and a collapsed group, plus a loop and notes. */
function mixed(): Picture {
  const picture = pictureOf(grouped as unknown as MapModel);
  const [first] = picture.files;
  const closed = picture.files.find((f) => f.groupId === first!.groupId && f !== first)!;
  const hidden = new Set(picture.classes.filter((c) => c.fileId === closed.id).map((c) => c.id));
  const gone = new Set(picture.members.filter((m) => hidden.has(m.classId)).map((m) => m.id));
  closed.collapsed = true;
  closed.notes = ['3 methods, 1 changed'];
  picture.classes = picture.classes.filter((c) => !hidden.has(c.id));
  picture.members = picture.members.filter((m) => !gone.has(m.id));
  picture.classes[0]!.notes = ['2 changed fields hidden'];
  const seen = new Set<string>();
  picture.edges = picture.edges.flatMap((e) => {
    const edge = { ...e, from: gone.has(e.from) ? closed.id : e.from, to: gone.has(e.to) ? closed.id : e.to };
    const key = `${edge.from} ${edge.to}`;
    if (edge.from === edge.to || seen.has(key)) return [];
    seen.add(key);
    return [edge];
  });
  const last = picture.classes.at(-1)!;
  const start = picture.members[0]!.id;
  picture.edges.push(
    { id: 'loop', from: start, to: start, certainty: 'exact', count: 1, tooltip: '', explanation: null },
    { id: 'creates', from: start, to: last.id, certainty: 'exact', count: 2, tooltip: '', explanation: null },
    { id: 'group', from: start, to: 'g:far', certainty: 'exact', count: 1, tooltip: '', explanation: null });
  picture.groups.push({ id: 'g:far', name: 'far', collapsed: true, summary: '6 changed methods' });
  return picture;
}

test('arrows reach class headers, collapsed files, collapsed groups and loop back', async () => {
  const picture = mixed();
  const layout = await layoutMap(picture, measure);
  assert.equal(layout.edges.length, picture.edges.length);
  assert.deepEqual(arrowsOverMethods(layout), []);
  assertNested(layout);
  const far = layout.groups.at(-1)!;
  assert.equal(layout.edges.find((e) => e.edge.id === 'group')!.points.at(-1)!.x, far.x);
});

/** Each group is laid out on its own, so its columns are counted on their own. */
const shape = (l: Layout) => {
  const columnsOf = (group: string | null) => [...new Set(l.files.filter((f) => f.file.groupId === group).map((f) => f.x))].sort((a, b) => a - b);
  return new Map(l.files.map((f) => [f.file.id, { column: columnsOf(f.file.groupId).indexOf(f.x), y: f.y }]));
};

for (const [name, model] of [['order service', small], ['two groups', grouped], ['100 methods', large]] as const) {
  test(`${name}: showing and hiding members keeps every column and order`, async () => {
    const full = pictureOf(model as unknown as MapModel);
    const before = await layoutMap(full, measure);
    // Every other member goes, as if its toggle were off, and every class gets wider.
    const kept = full.members.filter((_, i) => i % 2 === 0);
    const ids = new Set(kept.map((m) => m.id));
    const fewer: Picture = {
      ...full, members: kept.map((m) => ({ ...m, label: `${m.label} with a longer name` })),
      edges: full.edges.filter((e) => ids.has(e.from) && ids.has(e.to)),
    };
    const after = await layoutMap(fewer, measure, before.placement);
    const again = await layoutMap(full, measure, after.placement);
    const [a, b] = [shape(before), shape(after)];
    for (const [p, at] of a) {
      assert.equal(b.get(p)!.column, at.column, `${p} stays in its column`);
      for (const [q, other] of a) {
        if (other.column === at.column && at.y < other.y) assert.ok(b.get(p)!.y < b.get(q)!.y, `${p} stays above ${q}`);
      }
    }
    assert.deepEqual(shape(again), a, 'and flipping back restores the map');
  });
}

test('a file added later goes beside its caller and moves no other file to another column', async () => {
  const picture = pictureOf(small as unknown as MapModel);
  const before = await layoutMap(picture, measure);
  const caller = picture.files[0]!;
  const added = { ...caller, id: 'New.java', name: 'New.java', notes: ['new'] };
  const more = { ...picture, files: [...picture.files, added], links: [...picture.links, { from: caller.id, to: 'New.java' }] };
  const after = await layoutMap(more, measure, before.placement);
  const [a, b] = [shape(before), shape(after)];
  for (const [id, at] of a) assert.equal(b.get(id)!.column, at.column);
  assert.equal(b.get('New.java')!.column, b.get(caller.id)!.column + 1);
});

test('arrow keys pick the nearest box ahead', () => {
  const at = (name: string, x: number, y: number) => ({ name, box: { x, y, width: 10, height: 10 } });
  const all = [at('right', 50, 0), at('far right', 200, 0), at('below', 0, 30), at('aside', 20, 90)];
  const from = { x: 0, y: 0, width: 10, height: 10 };
  assert.equal(nextBox(from, all, 'ArrowRight')?.name, 'right');
  assert.equal(nextBox(from, all, 'ArrowDown')?.name, 'below');
  assert.equal(nextBox(from, all, 'ArrowLeft'), undefined);
});

test('reasons to look hard get a line each below the name, so they do not widen the map', async () => {
  const picture = pictureOf(small as unknown as MapModel);
  const plain = await layoutMap(picture, measure);
  const target = picture.members[0]!;
  const flag = (text: string) => ({ text, kind: 'flag' as const, action: null });
  target.tags.push(flag('Access'), flag('Untested'));
  const layout = await layoutMap(picture, measure);
  assertNested(layout);
  const [a, b] = layout.members.find((m) => m.member.id === target.id)!.tags.filter((t) => t.kind === 'flag');
  assert.ok(a!.y + a!.height <= b!.y);
  assert.equal(layout.width, plain.width);
});

test('zoomed in, inputs, output and explanation appear inside their method and nothing overlaps', async () => {
  for (const model of [small, grouped]) {
    const picture = pictureOf(model as MapModel);
    const text = 'Checks the order, takes the payment and then saves both of them for the people in the warehouse.';
    picture.members.forEach((m, i) => {
      m.inOut = 'In: OrderRequest · Out: Order';
      if (i % 2 === 0) m.explanation = { title: 'AI explanation', provider: 'Fake', text, warning: i % 4 === 0 ? 'A failed payment is not undone.' : null };
    });
    const far = await layoutMap(picture, measure);
    assert.ok(far.members.every((m) => m.lines.length === 0), 'nothing is added until the reader zooms in');
    const layout = await layoutMap(picture, measure, far.placement, true);
    assertNested(layout);
    assert.deepEqual(arrowsOverMethods(layout), []);
    assert.equal(layout.edges.length, picture.edges.length);
    for (const m of layout.members) {
      const said = m.lines.map((l) => l.text).join(' ');
      assert.ok(said.startsWith(m.member.inOut!));
      if (m.member.explanation) assert.ok(said.includes(`AI explanation ${text}`), 'an explanation is always labelled and never cut');
      for (const line of m.lines) assert.ok(inside({ x: line.x, y: line.y, width: measure(line.text), height: 12 }, m), `"${line.text}" fits`);
      m.lines.slice(1).forEach((line, i) => assert.ok(line.y > m.lines[i]!.y));
    }
  }
});

test('long words are broken so that a line always fits', () => {
  const word = 'x'.repeat(200);
  const lines = wrap(`a ${word} b`, measure);
  assert.equal(lines.join('').replaceAll(' ', ''), `a${word}b`);
  assert.ok(lines.every((line) => measure(line) <= 300));
});

test('the pop-up explains methods, lines, classes and the flow, and always says who wrote it', () => {
  const picture = pictureOf(small as MapModel);
  const explanation = (text: string) => ({ title: 'AI explanation', text, warning: null, provider: 'Fake' });
  const [member, other] = picture.members;
  const [edge, plain] = picture.edges;
  member!.tooltip = 'createOrder(): Order\n2 callers';
  member!.explanation = explanation('Makes an order.');
  edge!.tooltip = 'A.a() calls B.b(), line 4';
  edge!.explanation = explanation('It needs the price.');
  picture.flow = { boxes: [], edges: [], start: member!.id, label: 'POST /orders', explanation: explanation('Takes an order.') };
  const note = noteFor(picture, member!.id)!;
  assert.equal(note.heading, 'createOrder(): Order');
  assert.deepEqual(note.facts, ['2 callers']);
  assert.deepEqual(note.explanations.map((e) => [e.name, e.explanation.text, e.explanation.provider]), [[null, 'Makes an order.', 'Fake'], ['The flow POST /orders', 'Takes an order.', 'Fake']]);
  assert.equal(noteFor(picture, edge!.id)!.explanations[0]!.explanation.text, 'It needs the price.');
  assert.deepEqual(noteFor(picture, plain!.id)!.explanations, []);
  assert.deepEqual(noteFor(picture, member!.classId)!.explanations.map((e) => e.name), [member!.label]);
  assert.equal(noteFor(picture, other!.classId === member!.classId ? 'nothing' : other!.classId), undefined, 'a class with nothing explained has no pop-up');
});

test('the mark on a line sits on its longest stretch', () => {
  assert.deepEqual(middleOf([{ x: 0, y: 0 }, { x: 10, y: 0 }, { x: 10, y: 60 }, { x: 30, y: 60 }]), { x: 10, y: 30 });
});

test('an arrow of the selected box stops short of its outline, but keeps every bend', () => {
  const line = [{ x: 0, y: 0 }, { x: 30, y: 0 }, { x: 30, y: 60 }, { x: 50, y: 60 }];
  assert.deepEqual(shorten(line, 5, 8), [{ x: 5, y: 0 }, { x: 30, y: 0 }, { x: 30, y: 60 }, { x: 42, y: 60 }]);
  assert.deepEqual(shorten(line, 0, 90).at(-1), { x: 31, y: 60 }, 'a short stretch is never used up');
});

test('there is room between methods for the outline of a selected one', async () => {
  for (const model of [small, grouped, large]) {
    const { members } = await layoutMap(pictureOf(model as MapModel), measure);
    for (const a of members) for (const b of members) {
      if (a !== b && a.x < b.x + b.width && b.x < a.x + a.width && b.y > a.y) assert.ok(b.y - (a.y + a.height) >= 8, `${a.member.id} and ${b.member.id}`);
    }
  }
});

test('the mark of an interface or abstract class makes room for itself, and an ordinary class gets none', async () => {
  const picture = pictureOf(small as MapModel);
  const [cls] = picture.classes;
  // Nothing else in the file may decide how wide the class is.
  cls!.title = 'AVeryLongClassNameThatDecidesHowWideItsBoxHasToBeOnTheMap';
  const widthWith = async (mark: 'interface' | 'abstract class' | null) => {
    cls!.mark = mark;
    const layout = await layoutMap(picture, measure);
    assertNested(layout);
    return layout.classes.find((c) => c.cls.id === cls!.id)!.width;
  };
  const plain = await widthWith(null);
  assert.equal(plain, 12 + measure(cls!.title) + 12 + 16 + 12);
  assert.equal(await widthWith('interface'), plain + 18);
  assert.equal(await widthWith('abstract class'), plain + 18);
});

test('a tick box makes room for itself, and only where there is something to review', async () => {
  const picture = pictureOf(small as MapModel);
  const plain = await layoutMap(picture, measure);
  picture.members.forEach((m) => { m.reviewed = m.status === 'existing' ? null : true; m.label = 'aVeryLongMethodNameThatSetsTheWidth()'; });
  const ticked = await layoutMap(picture, measure);
  assert.ok(picture.members.some((m) => m.reviewed));
  for (const placed of ticked.members) {
    const start = placed.x + 12 + (placed.member.reviewed === null ? 0 : 20) + measure(placed.member.label);
    const first = placed.tags.find((t) => t.kind !== 'flag');
    if (first) assert.ok(first.x >= start, 'the name does not run into its tags');
    assert.ok(start <= placed.x + placed.width, 'the name fits');
  }
  assert.equal(plain.members.length, ticked.members.length);
});

test('a row of deleted methods has room for its arrow, and takes the place of the methods it holds', async () => {
  const picture = pictureOf(fanMap());
  const cls = picture.classes[0]!;
  const own = picture.members.filter((m) => m.classId === cls.id);
  const heightOf = async (p: typeof picture) => (await layoutMap(p, measure)).classes.find((c) => c.cls.id === cls.id)!.height;
  const row = { ...own[0]!, id: `deleted:${cls.id}`, label: '3 deleted methods', status: 'deleted' as const, tags: [{ text: '3 to look hard at', kind: 'flag' as const, action: null }], folded: true };
  const gone = [1, 2, 3].map((i) => ({ ...own[0]!, id: `${cls.id}#gone${i}`, label: `gone${i}()`, status: 'deleted' as const, tags: [] }));
  const folded = { ...picture, members: [...picture.members, row] };
  const opened = { ...picture, members: [...picture.members, { ...row, folded: false }, ...gone] };
  assert.ok(await heightOf(folded) < await heightOf({ ...picture, members: [...picture.members, ...gone] }));
  assert.ok(await heightOf(opened) > await heightOf(folded));
  const placed = (await layoutMap(folded, measure)).members.find((m) => m.member.id === row.id)!;
  assert.ok(placed.width >= measure(row.label) + 16 + 24, 'its name and arrow fit');
});

test('a file and its only class are one box, with everything both had', async () => {
  const two = pictureOf(large as unknown as MapModel);
  const byFile = new Map(two.files.map((f) => [f.id, two.classes.filter((c) => c.fileId === f.id)]));
  const one: Picture = { ...two,
    files: two.files.map((f, i) => ({ ...f, label: 'service', notes: i % 2 ? ['Also has unstaged edits'] : [], only: byFile.get(f.id)!.length === 1 ? byFile.get(f.id)![0]!.id : null })),
    classes: two.classes.map((c, i) => ({ ...c, mark: i % 3 ? null : 'interface', reviewed: i % 2 ? null : false, notes: ['1 changed field hidden'], flags: i % 4 ? ['Constructor changed'] : ['A reason that is long enough to leave room for the layer beside any name'] })) };
  const [before, after] = [await layoutMap({ ...one, files: one.files.map((f) => ({ ...f, only: null })) }, measure), await layoutMap(one, measure)];
  let [merged, beside, below] = [0, 0, 0];
  for (const c of after.classes) {
    const file = after.files.find((f) => f.file.id === c.cls.fileId)!;
    const own = after.members.filter((m) => m.member.classId === c.cls.id);
    const old = before.files.find((f) => f.file.id === file.file.id)!;
    if (!file.file.only) {
      assert.ok(!c.as && inside(c, file));
      continue;
    }
    merged++;
    assert.equal(c.as, file.file);
    assert.deepEqual([c.x, c.y, c.width, c.height], [file.x, file.y, file.width, file.height], 'they are the same box');
    const notes = file.file.notes.length + 2;
    for (const m of own) assert.ok(inside(m, c) && m.y >= c.y + 26 + notes * 16, 'methods come after every note');
    assert.ok(file.height < old.height, 'and it is lower than two');
    assert.ok(c.width >= 12 + 16 + (c.cls.reviewed === null ? 0 : 20) + (c.cls.mark ? 18 : 0) + measure(file.file.name) + (file.file.label ? measure('service') : 0) + 16, 'the header has room for all of it');
    assert.ok(file.file.label === 'service' || file.file.notes[0] === 'service', 'the layer is in the header or on a line of its own');
    file.file.label ? beside++ : below++;
  }
  assert.ok(merged > 0 && beside > 0 && below > 0, `${beside} beside, ${below} below`);
  assert.equal(after.members.length, before.members.length);
  assert.equal(after.edges.length, before.edges.length);
  assert.deepEqual(arrowsOverMethods(after), []);
});

test('from close by there is room for the bulb after the last word before an explanation', async () => {
  const picture = pictureOf(small as unknown as MapModel);
  for (const m of picture.members) m.inOut = 'in: OrderRequest request, String customer, long total, boolean express, out: Order';
  picture.members[0]!.explanation = { title: 'AI explanation. Out of date, because the code has changed', text: 'Places an order.', warning: null, provider: 'Fake' };
  const layout = await layoutMap(picture, measure, undefined, true);
  for (const m of layout.members) {
    const places = m.lines.filter((l) => l.room);
    assert.equal(places.length, 1, m.member.id);
    assert.equal(places[0]!.kind, m.member.explanation ? 'ai-title' : 'in-out');
    assert.ok(places[0]!.x + measure(places[0]!.text) <= m.x + m.width - 24, 'the bulb covers no text');
  }
});
