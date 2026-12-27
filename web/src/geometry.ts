import type { Layout, Point, Rect } from './layout';

/** True when a horizontal or vertical segment passes through the inside of the box. */
function passesThrough(a: Point, b: Point, box: Rect): boolean {
  const slack = 0.5;
  return Math.max(a.x, b.x) > box.x + slack && Math.min(a.x, b.x) < box.x + box.width - slack &&
    Math.max(a.y, b.y) > box.y + slack && Math.min(a.y, b.y) < box.y + box.height - slack;
}

/** Every place where an arrow passes over a method box, including its own two ends. */
export function arrowsOverMethods(layout: Layout): string[] {
  return layout.edges.flatMap(({ edge, points }) =>
    points.slice(1).flatMap((point, i) =>
      layout.members
        .filter((m) => passesThrough(points[i]!, point, m))
        .map((m) => `${edge.from} -> ${edge.to} passes over ${m.member.id}`)));
}

const same = (a: number, b: number) => Math.abs(a - b) < 0.01;

/** Drops points that lie on a straight line between their neighbours. */
export function simplify(points: Point[]): Point[] {
  return points.reduce<Point[]>((kept, p, i) => {
    const a = kept.at(-1);
    const b = points[i + 1];
    if (a && same(a.x, p.x) && same(a.y, p.y)) return kept;
    if (a && b && ((same(a.x, p.x) && same(p.x, b.x)) || (same(a.y, p.y) && same(p.y, b.y)))) return kept;
    return [...kept, p];
  }, []);
}

/** For lines with the same start, the points on each where it parts from another one. */
export function joinsOf(lines: Point[][]): Point[][] {
  const joins = lines.map(() => new Map<string, Point>());
  lines.forEach((a, i) => lines.slice(i + 1).forEach((b, n) => {
    const at = partingOf(a, b);
    if (!at) return;
    const key = `${at.x.toFixed(1)} ${at.y.toFixed(1)}`;
    joins[i]!.set(key, at);
    joins[i + 1 + n]!.set(key, at);
  }));
  return joins.map((points) => [...points.values()]);
}

function partingOf(a: Point[], b: Point[]): Point | undefined {
  for (let i = 0; i + 1 < Math.min(a.length, b.length); i++) {
    const [from, p, q] = [a[i]!, a[i + 1]!, b[i + 1]!];
    if (same(p.x, q.x) && same(p.y, q.y)) continue;
    const step = (to: Point) => [Math.sign(Math.round(to.x - from.x)), Math.sign(Math.round(to.y - from.y))].join();
    if (step(p) !== step(q)) return i === 0 ? undefined : from;
    const length = (to: Point) => Math.abs(to.x - from.x) + Math.abs(to.y - from.y);
    return length(p) < length(q) ? p : q;
  }
  return undefined;
}

/** How close two lines may run side by side. Less than this looks like one line. */
const APART = 2.5;

type Segment = readonly [Point, Point];
const segmentsOf = (points: Point[]): Segment[] => points.slice(1).map((p, i) => [points[i]!, p] as const);

function along([a, b]: Segment, [c, d]: Segment): boolean {
  const overlap = (axis: 'x' | 'y', other: 'x' | 'y') => Math.abs(a[other] - c[other]) < APART && same(a[other], b[other]) && same(c[other], d[other]) &&
    Math.min(Math.max(a[axis], b[axis]), Math.max(c[axis], d[axis])) - Math.max(Math.min(a[axis], b[axis]), Math.min(c[axis], d[axis])) > 1;
  return overlap('x', 'y') || overlap('y', 'x');
}

/**
 * ELK sometimes lets two lines pass each other a pixel or two apart. This moves one of them up or down a little, if that
 * gives both of them room. `related` lines share a port, and an end stays inside `boxOf` its method.
 */
export function separate<E extends { points: Point[] }>(edges: E[], related: (a: E, b: E) => boolean, boxOf: (edge: E, end: 'from' | 'to') => Rect): void {
  const clashes = (edge: E, points: Point[]) => {
    const own = segmentsOf(points);
    return edges.filter((e) => e !== edge && !related(e, edge) && segmentsOf(e.points).some((s) => own.some((o) => along(s, o)))).length;
  };
  /** The same stretch in every arrow that shares it. They can only move together. */
  const stretch = (edge: E, index: number) => {
    const [a, b] = [edge.points[index]!, edge.points[index + 1]!];
    return edges.filter((e) => e === edge || related(e, edge)).flatMap((e) => segmentsOf(e.points).flatMap(([c, d], i) =>
      (e === edge ? i === index : same(c.y, a.y) && same(d.y, a.y) && Math.max(c.x, d.x) >= Math.min(a.x, b.x) && Math.min(c.x, d.x) <= Math.max(a.x, b.x))
        ? [{ edge: e, index: i }] : []));
  };
  const move = ({ edge, index }: { edge: E; index: number }): boolean => {
    const parts = stretch(edge, index);
    const y = edge.points[index]!.y;
    const inBox = (at: number, { y: top, height }: Rect) => at >= top + 3 && at <= top + height - 3;
    const total = (lines: { edge: E; points: Point[] }[]) => lines.reduce((sum, line) => sum + clashes(line.edge, line.points), 0);
    const before = total(parts.map((part) => ({ edge: part.edge, points: part.edge.points })));
    for (const dy of [1, -1, 2, -2, 3, -3, 4, -4, 5, -5, 6, -6, 8, -8]) {
      if (parts.some((p) => (p.index === 0 && !inBox(y + dy, boxOf(p.edge, 'from'))) || (p.index === p.edge.points.length - 2 && !inBox(y + dy, boxOf(p.edge, 'to'))))) continue;
      const moved = parts.map((part) => ({ edge: part.edge, points: part.edge.points.map((p, i) => (i === part.index || i === part.index + 1 ? { ...p, y: y + dy } : p)) }));
      if (total(moved) >= before) continue;
      for (const line of moved) line.edge.points = line.points;
      return true;
    }
    return false;
  };
  // Moving one line can bring it close to another, so this looks again a few times.
  for (let round = 0, moved = true; moved && round < 4; round++) {
    moved = false;
    const flat = edges.flatMap((edge) => segmentsOf(edge.points).map((segment, index) => ({ edge, segment, index })))
      .filter(({ segment: [a, b] }) => same(a.y, b.y)).sort((a, b) => a.segment[0].y - b.segment[0].y);
    const now = ({ edge, index }: { edge: E; index: number }): Segment => [edge.points[index]!, edge.points[index + 1]!];
    flat.forEach((a, i) => {
      for (let j = i + 1; j < flat.length && flat[j]!.segment[0].y - a.segment[0].y < APART; j++) {
        const b = flat[j]!;
        if (a.edge !== b.edge && !related(a.edge, b.edge) && along(now(a), now(b)) && (move(a) || move(b))) moved = true;
      }
    });
  }
}

/** Every pair of arrows that runs along each other, apart from those that share a line at a crowded end. */
export function arrowsAlongEachOther(layout: Layout, ownLines = 4): string[] {
  const ends = layout.edges.map(({ edge, points }) => ({
    out: edge.from, in: `${edge.to} ${points.at(-1)!.x < points.at(-2)!.x ? 'right' : 'left'}`,
  }));
  const crowded = (end: 'out' | 'in', id: string) => ends.filter((e) => e[end] === id).length > ownLines;
  const segments = layout.edges.map(({ points }) => segmentsOf(points));
  return layout.edges.flatMap(({ edge }, i) => layout.edges.slice(i + 1).flatMap(({ edge: other }, n) => {
    const j = i + 1 + n;
    if ((['out', 'in'] as const).some((end) => ends[i]![end] === ends[j]![end] && crowded(end, ends[i]![end]))) return [];
    const at = segments[i]!.find((s) => segments[j]!.some((t) => along(s, t)));
    return at ? [`${edge.from} -> ${edge.to} runs along ${other.from} -> ${other.to} at ${at.map((p) => `${Math.round(p.x)},${Math.round(p.y)}`).join(' ')}`] : [];
  }));
}
