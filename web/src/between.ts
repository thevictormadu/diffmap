import { callsOf, type PlacedEdge, type PlacedGroup, type Point } from './layout';
import { joinsOf } from './geometry';
import type { PictureEdge } from './picture';

/*
 * On a large map, where most arrows are only counted, one arrow each way says that two groups are joined. These arrows
 * run down the right of all the groups. All that leave a group share one line, so there is never more than one lane for
 * each group, and each says how many calls it stands for where it arrives.
 */

const LANE = 9;
/** With many groups the lanes move closer together, so that they never take much more room than this from the map. */
const LANES = 90;
/** From one line to the next at the side of a group. The number above a line has to fit. */
const APART = 16;
/** From the top of a group to its first line. */
const TOP = 16;
const LABEL_GAP = 8;

/** How tall a group has to be for all of its lines. */
export function betweenRoom(id: string, edges: PictureEdge[]): number {
  const lines = edges.filter((e) => e.to === id).length + (edges.some((e) => e.from === id) ? 1 : 0);
  return lines === 0 ? 0 : TOP + (lines - 1) * APART + 10;
}

export function layoutBetween(groups: PlacedGroup[], edges: PictureEdge[], lanesEnd: number, measure: (text: string) => number): { placed: PlacedEdge[]; right: number } {
  const at = new Map(groups.map((g, i) => [g.group.id, { ...g, i }]));
  const sources = [...new Set(edges.map((e) => e.from))].map((id) => {
    const places = [id, ...edges.filter((e) => e.from === id).map((e) => e.to)].map((g) => at.get(g)!);
    return { id, top: Math.min(...places.map((p) => p.y)), bottom: Math.max(...places.map((p) => p.y + p.height)) };
  });
  // Short lines take the inner lanes, so that long ones cross fewer of them.
  const lanes: { top: number; bottom: number }[][] = [];
  const laneOf = new Map<string, number>();
  for (const s of sources.sort((a, b) => (a.bottom - a.top) - (b.bottom - b.top))) {
    let lane = lanes.findIndex((l) => l.every((o) => s.bottom < o.top || s.top > o.bottom));
    if (lane < 0) lane = lanes.push([]) - 1;
    lanes[lane]!.push(s);
    laneOf.set(s.id, lane);
  }
  const apart = Math.min(LANE, LANES / lanes.length);
  const widest = Math.max(...groups.map((g) => g.x + g.width));
  const room = Math.max(...edges.map((e) => measure(callsOf(e.count)))) + 2 * LABEL_GAP;
  const first = Math.max(lanesEnd + LANE, widest + room);
  const laneX = (id: string) => first + laneOf.get(id)! * apart;

  // What comes from above arrives above what leaves, and what comes from below arrives below it.
  const leaves = new Map<string, number>();
  const arrives = new Map<PictureEdge, number>();
  for (const [id, box] of at) {
    const into = edges.filter((e) => e.to === id);
    const above = into.filter((e) => at.get(e.from)!.i < box.i).sort((a, b) => laneOf.get(a.from)! - laneOf.get(b.from)!);
    const below = into.filter((e) => at.get(e.from)!.i > box.i).sort((a, b) => laneOf.get(b.from)! - laneOf.get(a.from)!);
    let y = box.y + TOP;
    const next = () => (y += APART) - APART;
    above.forEach((e) => arrives.set(e, next()));
    if (laneOf.has(id)) leaves.set(id, next());
    below.forEach((e) => arrives.set(e, next()));
  }

  const placed = edges.map((edge): PlacedEdge => {
    const [from, to] = [at.get(edge.from)!, at.get(edge.to)!];
    const [x, out, into] = [laneX(edge.from), leaves.get(edge.from)!, arrives.get(edge)!];
    const points: Point[] = [{ x: from.x + from.width, y: out }, { x, y: out }, { x, y: into }, { x: to.x + to.width, y: into }];
    return { edge, points, crossesGroups: true, joins: [] };
  });
  for (const { id } of sources) {
    const own = placed.filter((p) => p.edge.from === id);
    joinsOf(own.map((p) => p.points)).forEach((joins, i) => own[i]!.joins.push(...joins));
  }
  return { placed, right: first + (lanes.length - 1) * apart };
}
