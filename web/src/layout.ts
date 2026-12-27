import ELK from 'elkjs/lib/elk.bundled.js';
import type { ElkExtendedEdge, ElkNode } from 'elkjs/lib/elk-api';
import { placeFiles, type Placement } from './placement';
import type { Picture, PictureClass, PictureEdge, PictureFile, PictureGroup, PictureMember, Tag } from './picture';

/*
 * Methods are stacked in source order inside their class, and classes inside their file.
 * ELK then places the files in columns and routes the arrows between them. Because ELK never
 * routes an arrow through a file frame, and every method can be reached from the left and right
 * side of its own frame, no arrow has to pass over a method box.
 *
 * An arrow can also end at the header of a class, a collapsed file or a collapsed group. All of these, and the
 * methods, are called anchors here.
 *
 * Each group is laid out on its own, left to right, and the groups are stacked in the order given.
 * That keeps the map narrow enough for a panel beside the editor. An arrow to another group leaves
 * on the right, runs around the outside, and enters its target's group from the left.
 *
 * Calls that stay inside one file are routed here, in a gutter on the right of that file.
 */

export interface Point { x: number; y: number }
export interface Rect extends Point { width: number; height: number }
export type TextStyle = 'member' | 'tag' | 'title';
export type Measure = (text: string, style: TextStyle) => number;

export interface PlacedGroup extends Rect { group: PictureGroup }
export interface PlacedFile extends Rect { file: PictureFile }
export interface PlacedClass extends Rect { cls: PictureClass }
export interface PlacedTag extends Rect, Tag {}
export interface PlacedLine extends Point { text: string; kind: 'in-out' | 'ai-title' | 'ai' }
export interface PlacedMember extends Rect { member: PictureMember; tags: PlacedTag[]; lines: PlacedLine[] }
export interface PlacedEdge { edge: PictureEdge; points: Point[]; crossesGroups: boolean }

export interface Layout {
  width: number;
  height: number;
  groups: PlacedGroup[];
  files: PlacedFile[];
  classes: PlacedClass[];
  members: PlacedMember[];
  edges: PlacedEdge[];
  /** Pass this to the next layout of the same map to keep every file in place. */
  placement: Placement;
}

export const HEADER = 26;
export const NOTE = 16;
/** Room for the arrow that opens and closes a box, and for a class's menu button. */
export const BUTTON = 16;
export const ROW = 26;
/** Room for the box that says a change was reviewed. */
export const TICK = 20;
export const tickRoom = (reviewed: boolean | null) => (reviewed === null ? 0 : TICK);
/** Room for the letter that says a class is an interface or abstract. */
const MARK = 18;
export const markRoom = (cls: PictureClass) => (cls.mark === null ? 0 : MARK);
const FLAG = 19;
/** How wide the lines shown when zoomed in may get before they wrap. */
const NEAR_WIDTH = 300;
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
  file: PictureFile;
  width: number;
  height: number;
  classes: PlacedClass[];
  members: PlacedMember[];
  anchors: Map<string, Rect>;
  localEdges: PlacedEdge[];
}

/** With `near`, each method also shows what goes in and out and its explanation. */
export async function layoutMap(picture: Picture, measure: Measure, previous?: Placement, near = false): Promise<Layout> {
  const placement = await placeFiles(elk, picture, previous);
  const homes = indexAnchors(picture);
  const homeOf = (id: string) => homes.get(id)!;
  for (const e of picture.edges) {
    if (!homes.has(e.from) || !homes.has(e.to)) throw new Error(`Arrow ${e.from} -> ${e.to} points at something that is not drawn`);
  }
  const isLocal = (e: PictureEdge) => homeOf(e.from) === homeOf(e.to);

  const blocks = picture.files.map((file) =>
    buildBlock(file, picture, picture.edges.filter((e) => isLocal(e) && homeOf(e.from) === file.id), measure, near));
  const crossEdges = picture.edges.filter((e) => !isLocal(e));

  const groupIds = new Set(picture.groups.map((g) => g.id));
  const groupOfFile = new Map(picture.files.map((f) => [f.id, f.groupId !== null && groupIds.has(f.groupId) ? f.groupId : null]));
  // A collapsed group is its own home.
  const groupOf = (id: string) => (groupIds.has(homeOf(id)) ? homeOf(id) : groupOfFile.get(homeOf(id)) ?? null);
  const crossesGroups = (e: PictureEdge) => groupOf(e.from) !== groupOf(e.to);
  const outer = crossEdges.filter(crossesGroups);

  const sections = await Promise.all([null, ...picture.groups].flatMap((group) => {
    const id = group?.id ?? null;
    if (group?.collapsed) return [Promise.resolve(collapsedSection(group, outer, measure))];
    const own = blocks.filter((b) => groupOfFile.get(b.file.id) === id);
    if (own.length === 0) return [];
    return [layoutSection({
      group, blocks: own, placement, titleWidth: group ? measure(group.name, 'title') + BUTTON + 2 * PAD : 0,
      inner: crossEdges.filter((e) => !crossesGroups(e) && groupOf(e.from) === id),
      exits: unique(outer.filter((e) => groupOf(e.from) === id).map((e) => e.from)),
      entries: unique(outer.filter((e) => groupOf(e.to) === id).map((e) => e.to)),
    })];
  }));

  const result: Layout = { width: 0, height: 0, groups: [], files: [], classes: [], members: [], edges: [], placement };
  if (sections.length === 0) return result;
  const anchors = new Map<string, Rect>();
  const stack = stackSections(sections, outer);
  result.width = stack.width;
  result.height = stack.height;
  for (const { section, x, y } of stack.placed) {
    const move = <T extends Point>(p: T): T => ({ ...p, x: p.x + x, y: p.y + y });
    if (section.group) {
      const box = { x, y, width: section.width, height: section.height };
      result.groups.push({ group: section.group, ...box });
      anchors.set(section.group.id, box);
    }
    for (const block of section.blocks) {
      const at = move(section.position.get(block.file.id)!);
      const moveIn = <T extends Point>(p: T): T => ({ ...p, x: p.x + at.x, y: p.y + at.y });
      result.files.push({ file: block.file, x: at.x, y: at.y, width: block.width, height: block.height });
      result.classes.push(...block.classes.map(moveIn));
      for (const [id, box] of block.anchors) anchors.set(id, moveIn(box));
      result.members.push(...block.members.map((m) => ({ ...moveIn(m), tags: m.tags.map(moveIn), lines: m.lines.map(moveIn) })));
      result.edges.push(...block.localEdges.map((e) => ({ ...e, points: e.points.map(moveIn) })));
    }
  }

  // Routes end at the frame of a file. The last stretch to the anchor itself is a straight line.
  const join = (edge: PictureEdge, route: Point[], crosses: boolean) => {
    const from = anchors.get(edge.from)!;
    const to = anchors.get(edge.to)!;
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
  group: PictureGroup | null;
  blocks: Block[];
  width: number;
  height: number;
  position: Map<string, Point>;
  routes: { edge: PictureEdge; points: Point[] }[];
  /** From a method's file to the right side of the section, and from the left side to a method's file. */
  exits: Map<string, Point[]>;
  entries: Map<string, Point[]>;
}

const unique = <T>(items: T[]): T[] => [...new Set(items)];

async function layoutSection(input: {
  group: PictureGroup | null; blocks: Block[]; placement: Placement; titleWidth: number;
  inner: PictureEdge[]; exits: string[]; entries: string[];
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

/** Every arrow to or from a collapsed group meets its one small box. */
function collapsedSection(group: PictureGroup, outer: PictureEdge[], measure: Measure): Section {
  const width = 3 * PAD + BUTTON + measure(group.name, 'title') + measure(group.summary, 'tag');
  const height = HEADER + 6;
  const at = (x: number): Point[] => [{ x, y: height / 2 }];
  return {
    group, blocks: [], width, height, position: new Map(), routes: [],
    exits: new Map(outer.some((e) => e.from === group.id) ? [[group.id, at(width)]] : []),
    entries: new Map(outer.some((e) => e.to === group.id) ? [[group.id, at(0)]] : []),
  };
}

/** Stacks the sections and keeps free lanes beside and between them for arrows from group to group. */
function stackSections(sections: Section[], outer: PictureEdge[]) {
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
    routeOuter(edge: PictureEdge): Point[] {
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

/** The box that holds each anchor: a file, or a collapsed group for itself. */
function indexAnchors(picture: Picture): Map<string, string> {
  const fileOfClass = new Map(picture.classes.map((c) => [c.id, c.fileId]));
  return new Map([
    ...picture.groups.filter((g) => g.collapsed).map((g) => [g.id, g.id] as const),
    ...picture.files.map((f) => [f.id, f.id] as const),
    ...fileOfClass,
    ...picture.members.map((m) => [m.id, fileOfClass.get(m.classId)!] as const),
  ]);
}

function buildBlock(file: PictureFile, picture: Picture, localEdges: PictureEdge[], measure: Measure, near: boolean): Block {
  const classesIn = (parent: string | null) =>
    picture.classes.filter((c) => c.fileId === file.id && c.parentClassId === parent);
  const fileOf = (m: PictureMember) => picture.classes.find((c) => c.id === m.classId)!.fileId;
  const membersOf = (c: PictureClass) => picture.members.filter((m) => m.classId === c.id);
  const tagWidth = (text: string) => measure(text, 'tag') + 2 * TAG_PAD;
  const notesWidth = (notes: string[]) => Math.max(0, ...notes.map((n) => measure(n, 'tag')));

  // Reasons to look hard get a line each below the name, which keeps the map narrow.
  const flagsOf = (m: PictureMember) => m.tags.filter((t) => t.kind === 'flag');
  const linesOf = new Map(picture.members.map((m) => [m.id, near && fileOf(m) === file.id ? nearLines(m, measure) : []]));
  const rowWidth = (m: PictureMember) => 2 * PAD + Math.max(
    tickRoom(m.reviewed) + measure(m.label, 'member') + m.tags.filter((t) => t.kind !== 'flag').reduce((sum, t) => sum + TAG_GAP + tagWidth(t.text), 0),
    ...flagsOf(m).map((t) => tagWidth(t.text)),
    ...linesOf.get(m.id)!.map((line) => measure(line.text, 'tag')));
  const classWidth = (c: PictureClass): number =>
    2 * PAD + Math.max(
      tickRoom(c.reviewed) + markRoom(c) + measure(c.title, 'title') + PAD + BUTTON,
      notesWidth([...c.notes, ...c.flags]),
      ...membersOf(c).map(rowWidth),
      ...classesIn(c.id).map(classWidth));

  const headerWidth = BUTTON + measure(file.name, 'title') + (file.label ? PAD + measure(file.label, 'tag') : 0);
  const contentWidth = Math.max(headerWidth, notesWidth(file.notes), ...classesIn(null).map(classWidth));

  const classes: PlacedClass[] = [];
  const members: PlacedMember[] = [];
  const anchors = new Map<string, Rect>();

  /** Places a class at the given corner and returns the y just below it. */
  const place = (c: PictureClass, x: number, top: number, width: number): number => {
    const box: PlacedClass = { cls: c, x, y: top, width, height: 0 };
    classes.push(box);
    anchors.set(c.id, { x, y: top, width, height: HEADER });
    const lines = c.notes.length + c.flags.length;
    let y = top + HEADER + lines * NOTE + (lines > 0 ? GAP : 0);
    for (const m of membersOf(c)) {
      const flags = flagsOf(m);
      const linesTop = ROW + flags.length * FLAG + (flags.length > 0 ? 3 : 0);
      const lines = linesOf.get(m.id)!.map((line, i): PlacedLine => ({ ...line, x: x + 2 * PAD, y: y + linesTop + i * NOTE }));
      const row = { x: x + PAD, y, width: width - 2 * PAD, height: linesTop + lines.length * NOTE + (lines.length > 0 ? 4 : 0) };
      let tagX = row.x + PAD + tickRoom(m.reviewed) + measure(m.label, 'member');
      const tags = m.tags.map((t): PlacedTag => {
        if (t.kind === 'flag') {
          return { ...t, x: row.x + PAD, y: y + ROW - 1 + flags.indexOf(t) * FLAG, width: tagWidth(t.text), height: ROW - 10 };
        }
        const tag = { ...t, x: tagX + TAG_GAP, y: y + 5, width: tagWidth(t.text), height: ROW - 10 };
        tagX = tag.x + tag.width;
        return tag;
      });
      members.push({ member: m, tags, lines, ...row });
      anchors.set(m.id, row);
      y += row.height + GAP;
    }
    for (const nested of classesIn(c.id)) y = place(nested, x + PAD, y, width - 2 * PAD) + GAP;
    box.height = Math.max(HEADER, y - GAP + PAD - top);
    return top + box.height;
  };

  const inner = contentWidth + 2 * PAD;
  anchors.set(file.id, { x: 0, y: 0, width: inner, height: HEADER });
  let y = HEADER + file.notes.length * NOTE + (file.notes.length > 0 ? GAP : 0);
  for (const c of classesIn(null)) y = place(c, PAD, y, contentWidth) + PAD;

  const { routed, gutter } = routeLocalEdges(localEdges, anchors, inner);
  return { file, width: inner + gutter, height: y, classes, members, anchors, localEdges: routed };
}

function nearLines(m: PictureMember, measure: Measure): { text: string; kind: PlacedLine['kind'] }[] {
  const lines = (text: string | null | undefined, kind: PlacedLine['kind']) => (text ? wrap(text, measure).map((part) => ({ text: part, kind })) : []);
  const { inOut, explanation } = m;
  return [
    ...lines(inOut, 'in-out'), ...lines(explanation?.title, 'ai-title'), ...lines(explanation?.text, 'ai'),
    ...lines(explanation?.warning && `Warning: ${explanation.warning}`, 'ai'),
  ];
}

/** Breaks between words, and inside a word only when it is too long for a line of its own. */
export function wrap(text: string, measure: Measure): string[] {
  const lines: string[] = [];
  let line = '';
  for (let word of text.split(' ')) {
    if (line && measure(`${line} ${word}`, 'tag') <= NEAR_WIDTH) { line += ` ${word}`; continue; }
    if (line) lines.push(line);
    while (measure(word, 'tag') > NEAR_WIDTH) {
      let end = word.length - 1;
      while (end > 1 && measure(word.slice(0, end), 'tag') > NEAR_WIDTH) end--;
      lines.push(word.slice(0, end));
      word = word.slice(end);
    }
    line = word;
  }
  return line ? [...lines, line] : lines;
}

/** Gives every call inside a file its own vertical lane wherever two would overlap. */
function routeLocalEdges(edges: PictureEdge[], row: Map<string, Rect>, gutterStart: number) {
  const laneEnds: { top: number; bottom: number }[][] = [];
  const spans = edges.map((edge) => {
    const from = row.get(edge.from)!;
    const to = row.get(edge.to)!;
    const start = { x: from.x + from.width, y: from.y + from.height / 2 + OUT_DY };
    const end = { x: to.x + to.width, y: to.y + to.height / 2 + LOOP_IN_DY };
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

function toElkGraph({ group, blocks, placement, titleWidth, inner, exits, entries }: {
  group: PictureGroup | null; blocks: Block[]; placement: Placement; titleWidth: number;
  inner: PictureEdge[]; exits: string[]; entries: string[];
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
    // Columns and order are already decided, so ELK only makes room and routes the arrows.
    'elk.separateConnectedComponents': 'false',
    'elk.layered.cycleBreaking.strategy': 'INTERACTIVE',
    'elk.layered.layering.strategy': 'INTERACTIVE',
    'elk.layered.crossingMinimization.strategy': 'INTERACTIVE',
  };
  const section: ElkNode = {
    id: 'section',
    layoutOptions: {
      ...spacing,
      'elk.portConstraints': 'FIXED_SIDE',
      'elk.nodeSize.constraints': 'MINIMUM_SIZE',
      'elk.nodeSize.minimum': `(${titleWidth}, 0)`,
      'elk.padding': group ? `[top=${HEADER + 4},left=${PAD},bottom=${PAD},right=${PAD}]` : '[top=0,left=0,bottom=0,right=0]',
    },
    ports: [...exits.map((id) => port(`exit:${id}`, 'EAST')), ...entries.map((id) => port(`entry:${id}`, 'WEST'))],
    children: blocks.map((b) => ({
      id: b.file.id,
      width: b.width,
      height: b.height,
      // Far enough apart that no two columns or places can overlap.
      x: placement.column.get(b.file.id)! * 100_000,
      y: placement.order.get(b.file.id)! * 100_000,
      layoutOptions: { 'elk.portConstraints': 'FIXED_POS', 'elk.alignment': 'LEFT' },
      ports: [...b.anchors].flatMap(([id, box]) => {
        const mid = box.y + box.height / 2;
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
