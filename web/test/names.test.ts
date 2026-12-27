import assert from 'node:assert/strict';
import { test } from 'node:test';
import { layoutMap, type Layout } from '../src/layout';
import { LINE, READABLE, overlap, placeNames, shortened, type PlacedName } from '../src/names';
import { fanMap, randomMap } from './fan-map';
import { pictureOf } from './map-model';

const measure = (text: string) => text.length * 7;
const SCALES = [2, 1.2, 1, 0.84, 0.62, 0.6, 0.45, 0.3, 0.19, 0.08];

const boxOf = (layout: Layout, id: string) =>
  layout.groups.find((g) => g.group.id === id) ?? layout.files.find((f) => f.file.id === id) ?? layout.classes.find((c) => c.cls.id === id)!;

async function maps(): Promise<Layout[]> {
  return Promise.all([fanMap(), ...[1, 2, 3, 4, 5, 6].map(randomMap)].map((m) => layoutMap(pictureOf(m), measure)));
}

test('names stay in their box, never overlap, and only get smaller to be whole, at every zoom', async () => {
  let seen = 0;
  for (const layout of await maps()) {
    const before = JSON.stringify(layout);
    for (const scale of SCALES) {
      const names = placeNames(layout, scale, measure);
      seen += names.length;
      for (const name of names) {
        const box = boxOf(layout, name.id);
        assert.ok(name.height <= LINE && Math.abs(name.width - measure(name.text) * name.size) < 0.01);
        assert.ok(name.size === 1 || (scale >= READABLE && name.size >= Math.min(1, scale) - 0.01 && name.text === name.full), 'only a whole name is smaller, and never smaller than the methods');
        assert.ok(name.x >= box.x * scale && name.x + name.width <= (box.x + box.width) * scale + 0.01, `${name.full} at ${scale} is as wide as its box at most`);
        assert.ok(name.y >= box.y * scale - 0.01 && name.y + name.height <= (box.y + box.height) * scale + 0.01, `${name.full} at ${scale} stays in its box`);
      }
      names.forEach((a, i) => names.slice(i + 1).forEach((b) => assert.ok(!overlap(a, b), `${a.full} and ${b.full} at ${scale}`)));
    }
    assert.equal(JSON.stringify(layout), before, 'no box moves for a name');
  }
  assert.ok(seen > 200, `${seen} names were checked`);
});

test('where methods can be read, no name leaves the header', async () => {
  for (const layout of await maps()) for (const scale of SCALES.filter((s) => s >= READABLE)) {
    for (const name of placeNames(layout, scale, measure)) {
      for (const { member, ...box } of layout.members) {
        const onScreen = { x: box.x * scale, y: box.y * scale, width: box.width * scale, height: box.height * scale };
        assert.ok(!overlap(name, onScreen), `${name.full} covers ${member.label} at ${scale}`);
      }
    }
  }
});

test('far out, a class does not repeat the name of its file', async () => {
  const picture = pictureOf(fanMap());
  const kinds = async (name: (title: string) => string) => {
    picture.classes.forEach((c) => { picture.files.find((f) => f.id === c.fileId)!.name = name(c.title); });
    return placeNames(await layoutMap(picture, measure), 0.5, measure).filter((n) => n.kind === 'class').length;
  };
  assert.equal(await kinds((title) => `${title}.java`), 0);
  assert.ok(await kinds(() => 'Other.java') > 0);
});

test('a class name gives way to the name of its folder', async () => {
  let gaveWay = 0;
  for (const layout of await maps()) {
    const at = (scale: number) => placeNames(layout, scale, measure);
    const has = (names: PlacedName[], kind: string) => names.filter((n) => n.kind === kind).length;
    for (const scale of SCALES) {
      const roomy = layout.groups.filter((g) => g.height * scale >= LINE && (g.width - 40) * scale >= measure(g.group.name)).length;
      assert.ok(has(at(scale), 'group') >= roomy, `every folder with room has its name at ${scale}`);
    }
    if (has(at(0.19), 'class') < has(at(1), 'class')) gaveWay++;
  }
  assert.ok(gaveWay > 0);
});

test('a collapsed folder has its whole name beside its count', async () => {
  const picture = pictureOf(fanMap());
  picture.groups.push({ id: 'g:far', name: 'Tests', collapsed: true, summary: '1 method' });
  const layout = await layoutMap(picture, measure);
  for (const scale of [READABLE, 0.6, 0.75, 1, 1.5])
    assert.equal(placeNames(layout, scale, measure).find((n) => n.id === 'g:far')?.text, 'Tests', `at ${scale}`);
});

test('the layer of an open file stays in its header, beside the name', async () => {
  const picture = pictureOf(fanMap());
  picture.files.forEach((f) => { f.label = 'service'; });
  const layout = await layoutMap(picture, measure);
  let beside = 0;
  for (const scale of SCALES) for (const layer of placeNames(layout, scale, measure).filter((n) => n.kind === 'layer')) {
    const { file, y } = layout.files.find((f) => f.file.id === layer.id)!;
    if (file.collapsed) continue;
    beside++;
    assert.ok(layer.y + layer.height <= y * scale + Math.max(LINE, 26 * scale) + 0.01, `${file.name} at ${scale}`);
    assert.equal(layer.text, 'service');
  }
  assert.ok(beside > 0);
});

test('a name that does not fit is shortened, and says so', () => {
  assert.equal(shortened('OrderService.java', 200, measure), 'OrderService.java');
  assert.equal(shortened('OrderService.java', 70, measure), 'OrderServ…');
  assert.equal(shortened('OrderService.java', 110, measure), 'OrderService…', 'half an ending is left out');
  assert.equal(shortened('OrderService.java', 20, measure), undefined, 'too little to say anything');
});

test('one box for a file and its class has one name, beside its marks and its menu', async () => {
  const picture = pictureOf(randomMap(3));
  for (const f of picture.files) {
    const own = picture.classes.filter((c) => c.fileId === f.id);
    if (own.length === 1) Object.assign(f, { only: own[0]!.id, label: 'service', name: `${own[0]!.title}.java` });
  }
  picture.classes.forEach((c) => { c.flags = ['A reason that is long enough to leave room for the layer beside any name']; });
  const layout = await layoutMap(picture, measure);
  const merged = layout.classes.filter((c) => c.as);
  assert.ok(merged.length > 0);
  let labels = 0;
  for (const scale of SCALES) {
    const names = placeNames(layout, scale, measure);
    names.forEach((a, i) => names.slice(i + 1).forEach((b) => assert.ok(!overlap(a, b), `${a.full} and ${b.full} at ${scale}`)));
    for (const { cls, as, ...box } of merged) {
      assert.equal(names.filter((n) => n.id === as!.id).length, 0, 'everything on it belongs to the class');
      const own = names.filter((n) => n.id === cls.id);
      const said = own.filter((n) => n.kind !== 'layer');
      assert.ok(said.length <= 1 && said.every((n) => n.full === as!.name));
      if (own.some((n) => n.kind === 'layer')) {
        labels++;
        if (scale >= READABLE) assert.equal(said[0]?.text, as!.name, 'the layer gives way before the name does');
      }
      if (scale >= READABLE) for (const n of own) assert.ok(n.x + n.width <= (box.x + box.width - 24) * scale + 0.01, 'the menu stays free');
    }
  }
  assert.ok(labels > 0);
});

test('the name of a file is whole wherever its methods can be read', async () => {
  const picture = pictureOf(randomMap(3));
  const long = `${'VeryLong'.repeat(9)}.java`;
  picture.files.forEach((f, i) => {
    f.name = i === 0 ? long : `JdbcOrderRepository${i}.java`;
    const own = picture.classes.filter((c) => c.fileId === f.id);
    if (own.length === 1 && i % 2) f.only = own[0]!.id;
  });
  const layout = await layoutMap(picture, measure);
  for (const scale of [READABLE, 0.6, 0.75, 1, 1.5]) {
    const names = placeNames(layout, scale, measure);
    for (const f of picture.files.slice(1)) assert.equal(names.find((n) => n.full === f.name)?.text, f.name, `${f.name} at ${scale}`);
  }
  assert.ok(placeNames(layout, 1, measure).find((n) => n.full === long)!.text.endsWith('…'), 'a very long name is shortened');
  assert.ok(layout.files.every((f) => f.file.name !== long || f.width < measure(long)), 'and does not stretch the map');
});

test('a file says beside its name that it has more classes', async () => {
  const picture = pictureOf(fanMap());
  picture.files.forEach((f) => { f.more = '2 more classes'; f.label = 'service'; });
  const layout = await layoutMap(picture, measure);
  for (const scale of SCALES) {
    const names = placeNames(layout, scale, measure);
    const more = names.filter((n) => n.kind === 'more');
    if (scale >= READABLE) assert.equal(more.length, picture.files.length, `at ${scale}`);
    if (scale >= READABLE) assert.equal(names.filter((n) => n.kind === 'layer').length, picture.files.length, `the layer is still there at ${scale}`);
    if (scale < READABLE) assert.equal(more.length, 0, 'far out it would cover the methods');
    for (const m of more) {
      const name = names.find((n) => n.id === m.id && n.kind === 'file')!;
      assert.equal(m.text, '· 2 more classes');
      assert.ok(name.text === name.full && m.x > name.x + name.width && m.y === name.y);
    }
    names.forEach((a, i) => names.slice(i + 1).forEach((b) => assert.ok(!overlap(a, b), `${a.full} and ${b.full} at ${scale}`)));
  }
});
