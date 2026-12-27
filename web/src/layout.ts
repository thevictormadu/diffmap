import ELK from 'elkjs/lib/elk.bundled.js';
import type { ElkExtendedEdge, ElkNode } from 'elkjs/lib/elk-api';
import {
  fileName, memberLabel, memberTags, visibleGroups,
  type MapClass, type MapEdge, type MapFile, type MapGroup, type MapMember, type MapModel,
} from './model';

/*
 * Methods are stacked in source order inside their class, and classes inside their file.
 * ELK then places the files in columns and routes the arrows between them. Because ELK never
 * routes an arrow through a file frame, and every method can be reached from the left and right
 * side of its own frame, no arrow has to pass over a method box.
 *
 * Each group is laid out on its own, left to right, and the groups are stacked with callers first.
 * That keeps the map narrow enough for a panel beside the editor. An arrow to another group leaves
 * on the right, runs around the outside, and enters its target's group from the left.
 *
 * Calls that stay inside one file are routed here, in a gutter on the right of that file.
 */

export interface Point { x: number; y: number }
export interface Rect extends Point { width: number; height: number }
export type TextStyle = 'member' | 'tag' | 'title';
export type Measure = (text: string, style: TextStyle) => number;

export interface PlacedGroup extends Rect { group: MapGroup }
export interface PlacedFile extends Rect { file: MapFile }
export interface PlacedClass extends Rect { cls: MapClass }
export interface PlacedTag extends Rect { text: string; kind: 'status' | 'flag' }
export interface PlacedMember extends Rect { member: MapMember; tags: PlacedTag[] }
export interface PlacedEdge { edge: MapEdge; points: Point[]; crossesGroups: boolean }

export interface Layout {
  width: number;
  height: number;
  groups: PlacedGroup[];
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
const MARGIN = 20;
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

  const groups = visibleGroups(model);
  const groupIds = new Set(groups.map((g) => g.id));
  const groupOfFile = new Map(model.files.map((f) => [f.id, groupIds.has(f.groupId ?? '') ? f.groupId! : null]));
  const groupOf = (memberId: string) => groupOfFile.get(fileOfMember.get(memberId)!) ?? null;
  const crossesGroups = (e: MapEdge) => groupOf(e.from) !== groupOf(e.to);
  const outer = crossEdges.filter(crossesGroups);

  const sections = await Promise.all([...groups, null].flatMap((group) => {
    const id = group?.id ?? null;
    const own = blocks.filter((b) => groupOfFile.get(b.file.id) === id);
    if (own.length === 0) return [];
    return [layoutSection({
      group, blocks: own, rows,
      inner: crossEdges.filter((e) => !crossesGroups(e) && groupOf(e.from) === id),
      exits: unique(outer.filter((e) => groupOf(e.from) === id).map((e) => e.from)),
      entries: unique(outer.filter((e) => groupOf(e.to) === id).map((e) => e.to)),
    })];
  }));

  const result: Layout = { width: 0, height: 0, groups: [], files: [], classes: [], members: [], edges: [] };
  const stack = stackSections(callersFirst(sections, outer, groupOf), outer);
  result.width = stack.width;
  result.height = stack.height;
  for (const { section, x, y } of stack.placed) {
    const move = <T extends Point>(p: T): T => ({ ...p, x: p.x + x, y: p.y + y });
    if (section.group) result.groups.push({ group: section.group, x, y, width: section.width, height: section.height });
    for (const block of section.blocks) {
      const at = move(section.position.get(block.file.id)!);
      const moveIn = <T extends Point>(p: T): T => ({ ...p, x: p.x + at.x, y: p.y + at.y });
      result.files.push({ file: block.file, x: at.x, y: at.y, width: block.width, height: block.height });
      result.classes.push(...block.classes.map(moveIn));
      result.members.push(...block.members.map((m) => ({ ...moveIn(m), tags: m.tags.map(moveIn) })));
      result.edges.push(...block.localEdges.map((e) => ({ ...e, points: e.points.map(moveIn) })));
    }
  }

  // Routes end at the frame of a file. The last stretch to the method itself is a straight line.
  const placed = new Map(result.members.map((m) => [m.member.id, m]));
  const join = (edge: MapEdge, route: Point[], crosses: boolean) => {
    const from = placed.get(edge.from)!;
    const to = placed.get(edge.to)!;
    result.edges.push({
      edge, crossesGroups: crosses,
      points: simplify([
        { x: from.x + from.width, y: route[0]!.y }, ...route, { x: to.x, y: route.at(-1)!.y },
      ]),
    });
  };
  for (const { section, x, y } of stack.placed) {
    for (const { edge, points } of section.routes) join(edge, points.map((p) => ({ x: p.x + x, y: p.y + y })), false);
  }
  for (const edge of outer) join(edge, stack.routeOuter(edge), true);
  return result;
}

interface Section {
  group: MapGroup | null;
  blocks: Block[];
  width: number;
  height: number;
  position: Map<string, Point>;
  routes: { edge: MapEdge; points: Point[] }[];
  /** From a method's file to the right side of the section, and from the left side to a method's file. */
  exits: Map<string, Point[]>;
  entries: Map<string, Point[]>;
}

const unique = <T>(items: T[]): T[] => [...new Set(items)];

async function layoutSection(input: {
  group: MapGroup | null; blocks: Block[]; rows: Map<string, PlacedMember>;
  inner: MapEdge[]; exits: string[]; entries: string[];
}): Promise<Section> {
  const { group, blocks, inner, exits, entries } = input;
  const graph = await elk.layout(toElkGraph(input));
  const node = graph.children![0]!;
  const routed = new Map((node.edges ?? []).map((e) => [e.id, e as ElkExtendedEdge]));
  const route = (id: string, what: string): Point[] => {
    const section = routed.get(id)?.sections?.[0];
    if (!section) throw new Error(`No route found for arrow ${what}`);
    return [section.startPoint, ...(section.bendPoints ?? []), section.endPoint];
  };
  return {
    group, blocks, width: node.width ?? 0, height: node.height ?? 0,
    position: new Map((node.children ?? []).map((n) => [n.id, { x: n.x ?? 0, y: n.y ?? 0 }])),
    routes: inner.map((edge, i) => ({ edge, points: route(`e${i}`, `${edge.from} -> ${edge.to}`) })),
    exits: new Map(exits.map((id) => [id, route(`exit:${id}`, `out of ${id}`)])),
    entries: new Map(entries.map((id) => [id, route(`entry:${id}`, `into ${id}`)])),
  };
}

/** Repeatedly takes the section that the fewest remaining sections call. Ties keep the given order. */
function callersFirst(sections: Section[], outer: MapEdge[], groupOf: (id: string) => string | null): Section[] {
  const left = [...sections];
  const ordered: Section[] = [];
  const idOf = (s: Section) => s.group?.id ?? null;
  while (left.length > 0) {
    const waiting = new Set(left.map(idOf));
    const calls = left.map((s) =>
      outer.filter((e) => groupOf(e.to) === idOf(s) && waiting.has(groupOf(e.from))).length);
    ordered.push(...left.splice(calls.indexOf(Math.min(...calls)), 1));
  }
  return ordered;
}

/** Stacks the sections and keeps free lanes beside and between them for arrows from group to group. */
function stackSections(sections: Section[], outer: MapEdge[]) {
  const inset = 3 * LANE;
  const leftGutter = MARGIN + LANE * Math.max(0, ...sections.map((s) => s.entries.size));
  const right = leftGutter + Math.max(...sections.map((s) => s.width));

  let y = MARGIN;
  const placed = sections.map((section, i) => {
    // Arrows to this section pass through the space above it.
    if (section.entries.size > 0) y += (section.entries.size + 1) * LANE;
    const at = { section, x: leftGutter, y };
    y += section.height + (i < sections.length - 1 ? inset : 0);
    return at;
  });

  // All arrows to one method share a lane, so they arrive as one line.
  const lanes: { top: number; bottom: number }[][] = [];
  const laneOf = new Map<string, { rightX: number; gapY: number; leftX: number }>();
  const exitPoints = (id: string): Point[] => {
    const at = placed.find((p) => p.section.exits.has(id))!;
    return at.section.exits.get(id)!.map((p) => ({ x: p.x + at.x, y: p.y + at.y }));
  };
  for (const { section, x, y: top } of placed) {
    [...section.entries.keys()].forEach((target, i) => {
      const gapY = top - (i + 1) * LANE;
      const ys = [gapY, ...outer.filter((e) => e.to === target).map((e) => exitPoints(e.from).at(-1)!.y)];
      const span = { top: Math.min(...ys), bottom: Math.max(...ys) };
      let lane = lanes.findIndex((used) => used.every((u) => span.bottom < u.top || span.top > u.bottom));
      if (lane < 0) lane = lanes.push([]) - 1;
      lanes[lane]!.push(span);
      laneOf.set(target, { rightX: right + (lane + 1) * LANE, gapY, leftX: x - (i + 1) * LANE });
    });
  }

  return {
    placed,
    width: right + lanes.length * LANE + MARGIN,
    height: y + MARGIN,
    routeOuter(edge: MapEdge): Point[] {
      const { rightX, gapY, leftX } = laneOf.get(edge.to)!;
      const at = placed.find((p) => p.section.entries.has(edge.to))!;
      const out = exitPoints(edge.from);
      const into = at.section.entries.get(edge.to)!.map((p) => ({ x: p.x + at.x, y: p.y + at.y }));
      return [
        ...out, { x: rightX, y: out.at(-1)!.y }, { x: rightX, y: gapY },
        { x: leftX, y: gapY }, { x: leftX, y: into[0]!.y }, ...into,
      ];
    },
  };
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
    fileHeaderWidth(file, measure), ...classesIn(null).map(classWidth));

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

function fileHeaderWidth(file: MapFile, measure: Measure): number {
  const label = file.layerLabel ? PAD + measure(file.layerLabel, 'tag') : 0;
  return measure(fileName(file), 'title') + label;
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
    return { edge, crossesGroups: false, points: [start, { x, y: start.y }, { x, y: end.y }, end] };
  });
  return { routed, gutter: laneEnds.length * LANE };
}

function toElkGraph({ group, blocks, rows, inner, exits, entries }: {
  group: MapGroup | null; blocks: Block[]; rows: Map<string, PlacedMember>;
  inner: MapEdge[]; exits: string[]; entries: string[];
}): ElkNode {
  const sources = new Set([...inner.map((e) => e.from), ...exits]);
  const targets = new Set([...inner.map((e) => e.to), ...entries]);
  const port = (id: string, side: 'WEST' | 'EAST', at?: Point) =>
    ({ id, ...at, width: 0, height: 0, layoutOptions: { 'elk.port.side': side } });
  const spacing = {
    'elk.algorithm': 'layered',
    'elk.direction': 'RIGHT',
    'elk.edgeRouting': 'ORTHOGONAL',
    'elk.spacing.nodeNode': '28',
    'elk.spacing.edgeNode': '16',
    'elk.spacing.edgeEdge': '10',
    'elk.layered.spacing.nodeNodeBetweenLayers': '48',
    'elk.layered.spacing.edgeNodeBetweenLayers': '18',
    'elk.layered.spacing.edgeEdgeBetweenLayers': '10',
    'elk.layered.nodePlacement.strategy': 'NETWORK_SIMPLEX',
    'elk.layered.considerModelOrder.strategy': 'NODES_AND_EDGES',
  };
  const section: ElkNode = {
    id: 'section',
    layoutOptions: {
      ...spacing,
      'elk.portConstraints': 'FIXED_SIDE',
      'elk.padding': group ? `[top=${HEADER + 4},left=${PAD},bottom=${PAD},right=${PAD}]` : '[top=0,left=0,bottom=0,right=0]',
    },
    ports: [...exits.map((id) => port(`exit:${id}`, 'EAST')), ...entries.map((id) => port(`entry:${id}`, 'WEST'))],
    children: blocks.map((b) => ({
      id: b.file.id,
      width: b.width,
      height: b.height,
      layoutOptions: { 'elk.portConstraints': 'FIXED_POS' },
      ports: b.members.flatMap(({ member: { id } }) => {
        const mid = rows.get(id)!.y + ROW / 2;
        return [
          ...(targets.has(id) ? [port(`${id}:in`, 'WEST', { x: 0, y: mid })] : []),
          ...(sources.has(id) ? [port(`${id}:out`, 'EAST', { x: b.width, y: mid + OUT_DY })] : []),
        ];
      }),
    })),
    edges: [
      ...inner.map((e, i) => ({ id: `e${i}`, sources: [`${e.from}:out`], targets: [`${e.to}:in`] })),
      ...exits.map((id) => ({ id: `exit:${id}`, sources: [`${id}:out`], targets: [`exit:${id}`] })),
      ...entries.map((id) => ({ id: `entry:${id}`, sources: [`entry:${id}`], targets: [`${id}:in`] })),
    ],
  };
  return { id: 'map', layoutOptions: spacing, children: [section] };
}

/** Drops points that lie on a straight line between their neighbours. */
function simplify(points: Point[]): Point[] {
  return points.filter((p, i) => {
    const a = points[i - 1];
    const b = points[i + 1];
    return !a || !b || !((a.x === p.x && p.x === b.x) || (a.y === p.y && p.y === b.y));
  });
}
