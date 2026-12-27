import { HEADER, type Layout, type PlacedEdge, type Point, type Rect } from './layout';
import { joinsOf, simplify } from './geometry';
import type { PictureEdge } from './picture';

/*
 * On a large map most arrows are only counted. When someone points at a box or selects it, this finds the way of its
 * arrows round every file. All that leave the box form one tree, and all that reach it form another a little further
 * from the files, so the two never lie on each other.
 */

/** How far from a file a line runs. The gaps between files have room for both. */
const LEAVING = 7;
const ARRIVING = 13;
/** No line comes closer to any file than this, or it would look like part of its border. */
const CLEAR = 5;
/** What a corner costs, in map units, so that a line with fewer corners wins over a slightly shorter one. */
const CORNER = 40;

export function routeCounted(layout: Layout, id: string, edges: PictureEdge[]): PlacedEdge[] {
  const homes = homesOf(layout);
  const own = homes.get(id);
  if (!own) return [];
  const other = (e: PictureEdge) => homes.get(e.from === id ? e.to : e.from)!;
  const tree = (its: PictureEdge[], leaving: boolean): PlacedEdge[] => {
    if (its.length === 0) return [];
    const grid = new Grid(layout, leaving ? LEAVING : ARRIVING);
    // A tree that arrives is found backwards, from the box to where the calls come from.
    const port = (home: Home, right: boolean): Point => ({ x: right ? home.box.x + home.box.width : home.box.x, y: home.at.y + Math.min(home.at.height, HEADER) / 2 });
    const ways = grid.ways(port(own, leaving), leaving, its.map((e) => port(other(e), !leaving)));
    const lines = ways.map((way, i) => {
      const [first, last] = [edgeOf(own.at, leaving), edgeOf(other(its[i]!).at, !leaving)];
      return simplify([{ x: first, y: way[0]!.y }, ...way, { x: last, y: way.at(-1)!.y }]);
    });
    const joins = joinsOf(lines);
    return its.map((edge, i) => ({
      edge, points: leaving ? lines[i]! : lines[i]!.reverse(), joins: joins[i]!, crossesGroups: own.group !== other(edge).group, countAtEnd: leaving,
    }));
  };
  return [...tree(edges.filter((e) => e.from === id), true), ...tree(edges.filter((e) => e.to === id), false)];
}

/** `at` is the box itself, and `box` the file or collapsed group that it is in. */
interface Home { at: Rect; box: Rect; group: string | null }

const edgeOf = (box: Rect, right: boolean) => (right ? box.x + box.width : box.x);

function homesOf(layout: Layout): Map<string, Home> {
  const files = new Map(layout.files.map((f) => [f.file.id, f]));
  const classes = new Map(layout.classes.map((c) => [c.cls.id, c]));
  const inFile = (at: Rect, fileId: string): Home => ({ at, box: files.get(fileId)!, group: files.get(fileId)!.file.groupId });
  return new Map([
    ...layout.groups.filter((g) => g.group.collapsed).map((g) => [g.group.id, { at: g, box: g, group: g.group.id }] as const),
    ...layout.files.map((f) => [f.file.id, inFile(f, f.file.id)] as const),
    ...layout.classes.map((c) => [c.cls.id, inFile(c, c.cls.fileId)] as const),
    ...layout.members.map((m) => [m.member.id, inFile(m, classes.get(m.member.classId)!.cls.fileId)] as const),
  ]);
}

/** The lines along which arrows may run: just beside every box. */
class Grid {
  private xs: number[] = [];
  private ys: number[] = [];
  private readonly boxes: Rect[];

  constructor(layout: Layout, private readonly margin: number) {
    this.boxes = [
      ...layout.files, ...layout.groups.filter((g) => g.group.collapsed),
      // The names of the groups.
      ...layout.groups.filter((g) => !g.group.collapsed).map((g) => ({ x: g.x, y: g.y, width: Math.min(g.width, 34 + g.group.name.length * 8), height: HEADER - 9 })),
    ];
  }

  /** The best way from `start` to each of `ends`. All of them leave their box on the same side, and arrive on the other. */
  ways(start: Point, right: boolean, ends: Point[]): Point[][] {
    const out = right ? this.margin : -this.margin;
    const from = { x: start.x + out, y: start.y };
    const to = ends.map((p) => ({ x: p.x - out, y: p.y }));
    const sorted = (all: number[]) => [...new Set(all)].sort((a, b) => a - b);
    this.xs = sorted([from.x, ...to.map((p) => p.x), ...this.boxes.flatMap((b) => [b.x - this.margin, b.x + b.width + this.margin])]);
    this.ys = sorted([from.y, ...to.map((p) => p.y), ...this.boxes.flatMap((b) => [b.y - this.margin, b.y + b.height + this.margin])]);
    const { across, down } = this.blocked();
    const [width, height] = [this.xs.length, this.ys.length];
    const node = (p: Point) => this.ys.indexOf(p.y) * width + this.xs.indexOf(p.x);

    // Shortest ways from one place to all others. Each place counts twice: reached along a row, and along a column.
    const cost = new Float64Array(width * height * 2).fill(Infinity);
    const via = new Int32Array(width * height * 2).fill(-1);
    const waiting = new Heap();
    const first = node(from) * 2;
    cost[first] = 0;
    waiting.push(0, first);
    const wanted = new Set(to.map(node));
    for (let next = waiting.pop(); next && wanted.size > 0; next = waiting.pop()) {
      const [spent, state] = next;
      if (spent > cost[state]!) continue;
      const [place, upright] = [state >> 1, state & 1];
      wanted.delete(place);
      const [x, y] = [place % width, Math.floor(place / width)];
      const step = (free: boolean, target: number, length: number, vertical: number) => {
        if (!free) return;
        const total = spent + length + (vertical === upright ? 0 : CORNER);
        const reached = target * 2 + vertical;
        if (total >= cost[reached]!) return;
        cost[reached] = total;
        via[reached] = state;
        waiting.push(total, reached);
      };
      if (x + 1 < width) step(!across[place], place + 1, this.xs[x + 1]! - this.xs[x]!, 0);
      if (x > 0) step(!across[place - 1], place - 1, this.xs[x]! - this.xs[x - 1]!, 0);
      if (y + 1 < height) step(!down[place], place + width, this.ys[y + 1]! - this.ys[y]!, 1);
      if (y > 0) step(!down[place - width], place - width, this.ys[y]! - this.ys[y - 1]!, 1);
    }
    return to.map((p, i) => {
      const place = node(p);
      const points: Point[] = [];
      // It ends along a row, so a column costs one more corner.
      for (let state = cost[place * 2]! <= cost[place * 2 + 1]! + CORNER ? place * 2 : place * 2 + 1; state >= 0; state = via[state]!) {
        points.push({ x: this.xs[(state >> 1) % width]!, y: this.ys[Math.floor((state >> 1) / width)]! });
      }
      return [start, ...points.reverse(), ends[i]!];
    });
  }

  /** Marks each stretch that would pass through a box: from a place to the next one across, and to the next one down. */
  private blocked(): { across: Uint8Array; down: Uint8Array } {
    const width = this.xs.length;
    const [across, down] = [new Uint8Array(width * this.ys.length), new Uint8Array(width * this.ys.length)];
    const after = (all: number[], value: number) => {
      const at = all.findIndex((v) => v > value);
      return at < 0 ? all.length : at;
    };
    const from = (all: number[], value: number) => {
      const at = all.findIndex((v) => v >= value);
      return at < 0 ? all.length : at;
    };
    for (const box of this.boxes) {
      const b = { x: box.x - CLEAR, y: box.y - CLEAR, width: box.width + 2 * CLEAR, height: box.height + 2 * CLEAR };
      const [left, right] = [after(this.xs, b.x), from(this.xs, b.x + b.width)];
      const [top, bottom] = [after(this.ys, b.y), from(this.ys, b.y + b.height)];
      for (let y = top; y < bottom; y++) across.fill(1, y * width + Math.max(0, left - 1), y * width + right);
      for (let y = Math.max(0, top - 1); y < bottom; y++) down.fill(1, y * width + left, y * width + Math.max(left, right));
    }
    return { across, down };
  }
}

/** Gives back the cheapest entry first. */
class Heap {
  private readonly items: [number, number][] = [];

  push(cost: number, value: number): void {
    let at = this.items.push([cost, value]) - 1;
    while (at > 0) {
      const parent = (at - 1) >> 1;
      if (this.items[parent]![0] <= cost) break;
      this.items[at] = this.items[parent]!;
      at = parent;
    }
    this.items[at] = [cost, value];
  }

  pop(): [number, number] | undefined {
    const top = this.items[0];
    const last = this.items.pop();
    if (!top || !last || this.items.length === 0) return top;
    let at = 0;
    for (;;) {
      let child = 2 * at + 1;
      if (child >= this.items.length) break;
      if (child + 1 < this.items.length && this.items[child + 1]![0] < this.items[child]![0]) child++;
      if (this.items[child]![0] >= last[0]) break;
      this.items[at] = this.items[child]!;
      at = child;
    }
    this.items[at] = last;
    return top;
  }
}
