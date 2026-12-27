import type { MapModel } from './map-model';

const names = (prefix: string, count: number) => Array.from({ length: count }, (_, i) => `${prefix}${i + 1}`);

/** A map of up to eight files whose calls crowd a few methods. The same seed always gives the same map. */
export function randomMap(seed: number): MapModel {
  let state = seed * 7919 + 13;
  const upTo = (n: number) => { state = (state * 48271) % 2147483647; return state % n; };
  const groups = Array.from({ length: 1 + upTo(3) }, (_, i) => ({ id: `g${i}`, name: `g${i}` }));
  const files = Array.from({ length: 2 + upTo(7) }, (_, i) => ({ id: `f${i}`, groupId: `g${upTo(groups.length)}`, path: `f${i}.py`, status: 'changed' as const }));
  const members = files.flatMap((f) => names('m', 1 + upTo(7)).map((n) => ({ id: `${f.id}#${n}`, classId: `${f.id}:c`, signature: `${n}()`, status: 'changed' as const })));
  const some = (all: boolean) => members[upTo(all ? members.length : 2)]!.id;
  const calls = new Map(Array.from({ length: upTo(members.length * 3) }, () => [some(upTo(3) > 0), some(upTo(4) > 0)] as const).map((c) => [c.join(), c]));
  return {
    groups, files, members, classes: files.map((f) => ({ id: `${f.id}:c`, fileId: f.id, parentClassId: null, name: f.id, kind: 'class' })),
    edges: [...calls.values()].map(([from, to]) => ({ from, to, certainty: 'exact' as const })),
  };
}

/**
 * Methods with few and with many arrows on each side, within a file, between files and between groups.
 * `Hub` makes them and `Leaf`, `Far` and `Other` take them.
 */
export function fanMap(): MapModel {
  const files = { Hub: 'a', Leaf: 'a', Far: 'b', Other: 'c' };
  const methods: Record<keyof typeof files, string[]> = {
    Hub: ['few', 'many', 'helper', 'busy', ...names('caller', 6)], Leaf: names('leaf', 7), Far: names('far', 7), Other: names('other', 3),
  };
  const id = (file: string, name: string) => `${file}#${name}`;
  const calls: [string, string][] = [
    // Three files, two groups and its own file, with four arrows out.
    ['Hub#few', 'Hub#helper'], ['Hub#few', 'Leaf#leaf1'], ['Hub#few', 'Far#far1'], ['Hub#few', 'Other#other1'],
    // More than four out, everywhere.
    ['Hub#many', 'Hub#helper'], ['Hub#many', 'Hub#busy'], ...names('leaf', 5).map((n): [string, string] => ['Hub#many', id('Leaf', n)]),
    ...names('far', 3).map((n): [string, string] => ['Hub#many', id('Far', n)]), ['Hub#many', 'Other#other2'],
    // More than four in: inside the file, from another file and from another group.
    ...names('caller', 5).map((n): [string, string] => [id('Hub', n), 'Hub#busy']),
    ...names('caller', 6).map((n): [string, string] => [id('Hub', n), 'Leaf#leaf6']),
    ...names('caller', 6).map((n): [string, string] => [id('Hub', n), 'Far#far7']),
    ['Leaf#leaf1', 'Hub#helper'], ['Leaf#leaf2', 'Far#far2'], ['Far#far1', 'Other#other1'], ['Far#far2', 'Leaf#leaf7'], ['Far#far4', 'Far#far4'], ['Far#far5', 'Far#far6'], ['Far#far5', 'Far#far4'],
  ];
  return {
    groups: ['a', 'b', 'c'].map((g) => ({ id: g, name: g })),
    files: Object.entries(files).map(([name, groupId]) => ({ id: name, groupId, path: `${name}.py`, status: 'changed' as const })),
    classes: Object.keys(files).map((name) => ({ id: name, fileId: name, parentClassId: null, name, kind: name === 'Far' ? 'interface' : 'class', abstract: name === 'Other' })),
    members: Object.entries(methods).flatMap(([file, all]) => all.map((name) => ({ id: id(file, name), classId: file, signature: `${name}()`, status: 'changed' as const }))),
    edges: calls.map(([from, to]) => ({ from, to, certainty: 'exact' as const })),
  };
}
