import ELK from 'elkjs/lib/elk.bundled.js';
import type { ElkExtendedEdge, ElkNode } from 'elkjs/lib/elk-api';
import {
  fileName, memberLabel, memberTags,
  type MapClass, type MapEdge, type MapFile, type MapMember, type MapModel,
} from './model';

/*
 * Methods are stacked in source order inside their class, and classes inside their file.
 * ELK then places the files in columns and routes the arrows between them. Because ELK never
 * routes an arrow through a file frame, and every method can be reached from the left and right
 * side of its own frame, no arrow has to pass over a method box.
 *
 * Calls that stay inside one file are routed here, in a gutter on the right of that file.
 */

export interface Point { x: number; y: number }
export interface Rect extends Point { width: number; height: number }
export type TextStyle = 'member' | 'tag' | 'title';
export type Measure = (text: string, style: TextStyle) => number;

export interface PlacedFile extends Rect { file: MapFile }
export interface PlacedClass extends Rect { cls: MapClass }
export interface PlacedTag extends Rect { text: string; kind: 'status' | 'flag' }
export interface PlacedMember extends Rect { member: MapMember; tags: PlacedTag[] }
export interface PlacedEdge { edge: MapEdge; points: Point[] }

export interface Layout {
  width: number;
  height: number;
  files: PlacedFile[];
  classes: PlacedClass[];
  members: PlacedMember[];
  edges: PlacedEdge[];
}

export const HEADER = 26;
const ROW = 26;
const GAP = 6;
const PAD = 12;
const TAG_GAP = 6;
const TAG_PAD = 6;
const LANE = 10;
/** Offsets from the middle of a row, so arrows leaving and arriving on the right never overlap. */
const OUT_DY = -5;
const LOOP_IN_DY = 6;

const elk = new ELK();

interface Block {
  file: MapFile;
  width: number;
  height: number;
  classes: PlacedClass[];
  members: PlacedMember[];
  localEdges: PlacedEdge[];
}

export async function layoutMap(model: MapModel, measure: Measure): Promise<Layout> {
  const fileOfMember = indexMembers(model);
  const edges = model.edges.filter((e) => {
    if (fileOfMember.has(e.from) && fileOfMember.has(e.to)) return true;
    throw new Error(`Arrow ${e.from} -> ${e.to} points at a member that is not in the model`);
  });
  const isLocal = (e: MapEdge) => fileOfMember.get(e.from) === fileOfMember.get(e.to);

  const blocks = model.files.map((file) =>
    buildBlock(file, model, edges.filter((e) => isLocal(e) && fileOfMember.get(e.from) === file.id), measure));
  const rows = new Map(blocks.flatMap((b) => b.members.map((m) => [m.member.id, m] as const)));
  const crossEdges = edges.filter((e) => !isLocal(e));

  const graph = await elk.layout(toElkGraph(blocks, crossEdges, rows));
  const position = new Map((graph.children ?? []).map((n) => [n.id, { x: n.x ?? 0, y: n.y ?? 0 }]));

  const result: Layout = {
    width: graph.width ?? 0, height: graph.height ?? 0, files: [], classes: [], members: [], edges: [],
  };
  for (const block of blocks) {
    const at = position.get(block.file.id)!;
    const move = <T extends Point>(p: T): T => ({ ...p, x: p.x + at.x, y: p.y + at.y });
    result.files.push({ file: block.file, ...at, width: block.width, height: block.height });
    result.classes.push(...block.classes.map(move));
    result.members.push(...block.members.map((m) => ({ ...move(m), tags: m.tags.map(move) })));
    result.edges.push(...block.localEdges.map((e) => ({ edge: e.edge, points: e.points.map(move) })));
  }

  const placed = new Map(result.members.map((m) => [m.member.id, m]));
  (graph.edges ?? []).forEach((routed, i) => {
    const edge = crossEdges[i]!;
    const section = (routed as ElkExtendedEdge).sections?.[0];
    if (!section) throw new Error(`No route found for arrow ${edge.from} -> ${edge.to}`);
    const from = placed.get(edge.from)!;
    const to = placed.get(edge.to)!;
    result.edges.push({
      edge,
      points: simplify([
        { x: from.x + from.width, y: section.startPoint.y },
        section.startPoint, ...(section.bendPoints ?? []), section.endPoint,
        { x: to.x, y: section.endPoint.y },
      ]),
    });
  });
  return result;
}

function indexMembers(model: MapModel): Map<string, string> {
  const fileOfClass = new Map(model.classes.map((c) => [c.id, c.fileId]));
  return new Map(model.members.map((m) => [m.id, fileOfClass.get(m.classId) ?? '']));
}

function buildBlock(file: MapFile, model: MapModel, localEdges: MapEdge[], measure: Measure): Block {
  const classesIn = (parent: string | null) =>
    model.classes.filter((c) => c.fileId === file.id && c.parentClassId === parent);
  const membersOf = (c: MapClass) => model.members.filter((m) => m.classId === c.id);
  const tagWidth = (text: string) => measure(text, 'tag') + 2 * TAG_PAD;

  const rowWidth = (m: MapMember) =>
    2 * PAD + measure(memberLabel(m), 'member') +
    memberTags(m).reduce((sum, t) => sum + TAG_GAP + tagWidth(t.text), 0);
  const classWidth = (c: MapClass): number =>
    2 * PAD + Math.max(
      measure(classTitle(c), 'title'),
      ...membersOf(c).map(rowWidth),
      ...classesIn(c.id).map(classWidth));

  const contentWidth = Math.max(
    measure(fileName(file), 'title'), ...classesIn(null).map(classWidth));

  const classes: PlacedClass[] = [];
  const members: PlacedMember[] = [];

  /** Places a class at the given corner and returns the y just below it. */
  const place = (c: MapClass, x: number, top: number, width: number): number => {
    const box: PlacedClass = { cls: c, x, y: top, width, height: 0 };
    classes.push(box);
    let y = top + HEADER;
    for (const m of membersOf(c)) {
      const row = { x: x + PAD, y, width: width - 2 * PAD, height: ROW };
      let tagX = row.x + PAD + measure(memberLabel(m), 'member');
      const tags = memberTags(m).map((t): PlacedTag => {
        const tag = { ...t, x: tagX + TAG_GAP, y: y + 5, width: tagWidth(t.text), height: ROW - 10 };
        tagX = tag.x + tag.width;
        return tag;
      });
      members.push({ member: m, tags, ...row });
      y += ROW + GAP;
    }
    for (const nested of classesIn(c.id)) y = place(nested, x + PAD, y, width - 2 * PAD) + GAP;
    box.height = y - GAP + PAD - top;
    return top + box.height;
  };

  let y = HEADER;
  for (const c of classesIn(null)) y = place(c, PAD, y, contentWidth) + PAD;

  const inner = contentWidth + 2 * PAD;
  const { routed, gutter } = routeLocalEdges(localEdges, members, inner);
  return { file, width: inner + gutter, height: y, classes, members, localEdges: routed };
}

export function classTitle(c: MapClass): string {
  return c.kind === 'class' ? c.name : `${c.kind} ${c.name}`;
}

/** Gives every call inside a file its own vertical lane wherever two would overlap. */
function routeLocalEdges(edges: MapEdge[], members: PlacedMember[], gutterStart: number) {
  const row = new Map(members.map((m) => [m.member.id, m]));
  const laneEnds: { top: number; bottom: number }[][] = [];
  const spans = edges.map((edge) => {
    const from = row.get(edge.from)!;
    const to = row.get(edge.to)!;
    const start = { x: from.x + from.width, y: from.y + ROW / 2 + OUT_DY };
    const end = { x: to.x + to.width, y: to.y + ROW / 2 + LOOP_IN_DY };
    return { edge, start, end, top: Math.min(start.y, end.y), bottom: Math.max(start.y, end.y) };
  });
  // Short calls take the inner lanes, which keeps the long ones from being crossed.
  spans.sort((a, b) => (a.bottom - a.top) - (b.bottom - b.top));
  const routed = spans.map(({ edge, start, end, top, bottom }): PlacedEdge => {
    let lane = laneEnds.findIndex((used) => used.every((u) => bottom < u.top || top > u.bottom));
    if (lane < 0) lane = laneEnds.push([]) - 1;
    laneEnds[lane]!.push({ top, bottom });
    const x = gutterStart + lane * LANE;
    return { edge, points: [start, { x, y: start.y }, { x, y: end.y }, end] };
  });
  return { routed, gutter: laneEnds.length * LANE };
}

function toElkGraph(blocks: Block[], edges: MapEdge[], rows: Map<string, PlacedMember>): ElkNode {
  const sources = new Set(edges.map((e) => e.from));
  const targets = new Set(edges.map((e) => e.to));
  return {
    id: 'map',
    layoutOptions: {
      'elk.algorithm': 'layered',
      'elk.direction': 'RIGHT',
      'elk.edgeRouting': 'ORTHOGONAL',
      'elk.padding': '[top=24,left=24,bottom=24,right=24]',
      'elk.spacing.nodeNode': '28',
      'elk.spacing.edgeNode': '16',
      'elk.spacing.edgeEdge': '10',
      'elk.layered.spacing.nodeNodeBetweenLayers': '56',
      'elk.layered.spacing.edgeNodeBetweenLayers': '20',
      'elk.layered.spacing.edgeEdgeBetweenLayers': '10',
      'elk.layered.nodePlacement.strategy': 'NETWORK_SIMPLEX',
      'elk.layered.considerModelOrder.strategy': 'NODES_AND_EDGES',
    },
    children: blocks.map((b) => ({
      id: b.file.id,
      width: b.width,
      height: b.height,
      layoutOptions: { 'elk.portConstraints': 'FIXED_POS' },
      ports: b.members.flatMap(({ member: { id } }) => {
        const mid = rows.get(id)!.y + ROW / 2;
        const port = (suffix: string, side: string, x: number, y: number) =>
          ({ id: `${id}:${suffix}`, x, y, width: 0, height: 0, layoutOptions: { 'elk.port.side': side } });
        return [
          ...(targets.has(id) ? [port('in', 'WEST', 0, mid)] : []),
          ...(sources.has(id) ? [port('out', 'EAST', b.width, mid + OUT_DY)] : []),
        ];
      }),
    })),
    edges: edges.map((e, i) => ({ id: `e${i}`, sources: [`${e.from}:out`], targets: [`${e.to}:in`] })),
  };
}

/** Drops points that lie on a straight line between their neighbours. */
function simplify(points: Point[]): Point[] {
  return points.filter((p, i) => {
    const a = points[i - 1];
    const b = points[i + 1];
    return !a || !b || !((a.x === p.x && p.x === b.x) || (a.y === p.y && p.y === b.y));
  });
}
