import type { PictureEdge } from './picture';

/*
 * Where arrows leave and enter a box. Up to four arrows on a side get a line each. More share one line, so that a box
 * stays small, and a dot marks where it splits. Everything leaves on the right. A call from the same file also arrives
 * on the right, and any other call on the left.
 */

/** How many arrows may leave or enter one side of a box on lines of their own. */
export const OWN_LINES = 4;
/** Between lines of the same box. */
export const NEAR_LANE = 4;

/** `local` stays inside a file, `inner` inside a group, and `outer` goes from group to group. */
export type Reach = 'local' | 'inner' | 'outer';
export interface Ends { out: string; in: string }
type Side = 'out' | 'in' | 'loop-in';

interface Port { side: Side; anchor: string; index: number }

export class Ports {
  private readonly ends = new Map<PictureEdge, Ends>();
  private readonly ports = new Map<string, Port>();
  private readonly counts = new Map<string, number>();

  /** `rank` says where the other end lies, from top to bottom, so that lines of one box cross each other less. */
  constructor(edges: PictureEdge[], reachOf: (e: PictureEdge) => Reach, rank: (id: string) => number) {
    const outOf = (e: PictureEdge) => `out ${e.from}`;
    const into = (e: PictureEdge) => `${reachOf(e) === 'local' ? 'loop-in' : 'in'} ${e.to}`;
    const using = new Map<string, PictureEdge[]>();
    for (const e of edges) for (const side of [outOf(e), into(e)]) using.set(side, [...(using.get(side) ?? []), e]);
    const crowded = (side: string) => using.get(side)!.length > OWN_LINES;

    const sides = new Map<string, Map<string, number>>();
    const add = (side: string, port: string, place: number) => {
      const ports = sides.get(side) ?? new Map<string, number>();
      ports.set(port, Math.min(place, ports.get(port) ?? Infinity));
      sides.set(side, ports);
    };
    edges.forEach((e, i) => {
      const reach = reachOf(e);
      let [shareOut, shareIn] = [crowded(outOf(e)), crowded(into(e))];
      // ELK would draw two shared lines that meet in one arrow as a single line, also where they have nothing in common.
      if (reach === 'inner' && shareOut && shareIn) {
        if (using.get(outOf(e))!.length >= using.get(into(e))!.length) shareIn = false;
        else shareOut = false;
      }
      const ends = { out: shareOut ? outOf(e) : `${outOf(e)} ${i}`, in: shareIn ? into(e) : `${into(e)} ${i}` };
      this.ends.set(e, ends);

      const [from, to] = [rank(e.from), rank(e.to)];
      const far = Math.abs(from - to);
      const LAST = 1e12;
      // Of two lines beside a file, the longer runs further out. These orders keep it from crossing the shorter one.
      add(outOf(e), ends.out, reach === 'local' ? (to < from ? far - LAST : 2 * LAST - far) : reach === 'outer' ? LAST / 2 + to : to);
      add(into(e), ends.in, reach === 'local' ? (from < to ? far - LAST : LAST - far) : reach === 'outer' ? LAST + from : from);
    });
    for (const [key, ports] of sides) {
      const [side, anchor] = [key.slice(0, key.indexOf(' ')) as Side, key.slice(key.indexOf(' ') + 1)];
      this.counts.set(key, ports.size);
      [...ports].sort((a, b) => a[1] - b[1]).forEach(([id], index) => this.ports.set(id, { side, anchor, index }));
    }
  }

  of(edge: PictureEdge): Ends { return this.ends.get(edge)!; }
  anchorOf(port: string): string { return this.ports.get(port)!.anchor; }
  indexOf(port: string): number { return this.ports.get(port)!.index; }

  /** How far below the middle of its box a port sits. */
  offset(port: string, height: number): number {
    const { side, anchor, index } = this.ports.get(port)!;
    const reach = height / 2 - 3;
    const outs = this.counts.get(`out ${anchor}`) ?? 0;
    const loops = this.counts.get(`loop-in ${anchor}`) ?? 0;
    if (side === 'in') return spread(this.counts.get(`in ${anchor}`)!, 0, reach)[index]!;
    const upper = spread(outs, -5, reach);
    const lower = spread(loops, 6, reach);
    const clear = outs === 0 || loops === 0 || lower[0]! - upper.at(-1)! >= NEAR_LANE;
    if (clear) return (side === 'out' ? upper : lower)[index]!;
    return spread(outs + loops, 0, reach)[side === 'out' ? index : outs + index]!;
  }
}

/** Places around `middle`, moved or squeezed where they would leave the box. */
function spread(count: number, middle: number, reach: number): number[] {
  const step = Math.min(NEAR_LANE, (2 * reach) / Math.max(1, count - 1));
  const start = Math.max(-reach, Math.min(middle - (step * (count - 1)) / 2, reach - step * (count - 1)));
  return Array.from({ length: count }, (_, i) => start + i * step);
}
