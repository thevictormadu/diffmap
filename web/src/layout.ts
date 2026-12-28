import { plain } from './prose';
import ELK from 'elkjs/lib/elk.bundled.js';
import type { ElkExtendedEdge, ElkNode } from 'elkjs/lib/elk-api';
import { betweenRoom, layoutBetween } from './between';
import { joinsOf, separate, simplify } from './geometry';
import { placeFiles, type Placement } from './placement';
import { NEAR_LANE, Ports } from './ports';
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
 *
 * No two arrows run along each other, unless they share a line at a crowded box. See `ports.ts`.
 */

export interface Point { x: number; y: number }
export interface Rect extends Point { width: number; height: number }
export type TextStyle = 'member' | 'tag' | 'title' | 'folder';
export type Measure = (text: string, style: TextStyle) => number;

export interface PlacedGroup extends Rect { group: PictureGroup }
export interface PlacedFile extends Rect { file: PictureFile }
/** `as` is the file that it is one box with. */
export interface PlacedClass extends Rect { cls: PictureClass; as?: PictureFile }
export interface PlacedTag extends Rect, Tag {}
export interface PlacedLine extends Point { text: string; kind: 'in-out' | 'ai-title' | 'ai'; /** Room is kept at its end for the bulb. */ room?: boolean }
/** How many calls a box makes and gets that are not drawn. Clicking it draws them. */
export interface PlacedCalls extends Point { id: string; into: number; out: number; width: number }
export interface PlacedMember extends Rect { member: PictureMember; tags: PlacedTag[]; lines: PlacedLine[] }
/** `joins` are the places where the arrow leaves or enters a line that it shares. */
export interface PlacedEdge { edge: PictureEdge; points: Point[]; crossesGroups: boolean; joins: Point[];
  /** Where to say how many calls it stands for: at the end that it shares with no other arrow. */
  countAtEnd?: boolean;
}

export interface Layout {
  width: number;
  height: number;
  groups: PlacedGroup[];
  files: PlacedFile[];
  classes: PlacedClass[];
  members: PlacedMember[];
  edges: PlacedEdge[];
  /** From group to group, on the right of them all. */
  between: PlacedEdge[];
  calls: PlacedCalls[];
  /** Pass this to the next layout of the same map to keep every file in place. */
  placement: Placement;
}

export const HEADER = 26;
/** The height of a name on the screen. */
export const LINE = 14;
/** Below this scale a name no longer fits the header of its box, and the methods are too small to read. It may then use their room. */
export const READABLE = LINE / HEADER;
/** The widest a file name can make its box, so that a very long one does not stretch the map. */
const WIDEST = 320;
export const moreText = (file: PictureFile) => (file.more ? `· ${file.more}` : '');
export const BESIDE_NAME = 5;
export const NOTE = 16;
/** Room for the arrow that opens and closes a box, and for a class's menu button. */
export const BUTTON = 16;
export const ROW = 26;
/** Room for the box that says a change was reviewed. */
export const TICK = 20;
export const tickRoom = (reviewed: boolean | null) => (reviewed === null ? 0 : TICK);
/** Room before the name of a method: for its tick, or for the arrow that opens a row of deleted methods. */
export const leadRoom = (m: PictureMember) => (typeof m.folded === 'boolean' ? BUTTON : tickRoom(m.reviewed));
/** Room for the letter that says a class is an interface or abstract. */
const MARK = 18;
export const markRoom = (cls: PictureClass) => (cls.mark === null ? 0 : MARK);
const FLAG = 19;
/** How wide the lines shown when zoomed in may get before they wrap. */
const NEAR_WIDTH = 300;
const BULB_ROOM = 22;
const GAP = 6;
/** Between the methods of a class. Leaves room for the outline of a selected one. */
const ROW_GAP = 8;
const PAD = 12;
const TAG_GAP = 6;
const TAG_PAD = 6;
const LANE = 10;
const MARGIN = 20;

const elk = new ELK();

/** A click changes one group or two of a large map. The rest is asked for again exactly as before, so its answer is kept. */
let kept = new Map<string, Promise<ElkNode>>();
let used = new Map<string, Promise<ElkNode>>();
function laidOut(graph: ElkNode): Promise<ElkNode> {
  const question = JSON.stringify(graph);
  let answer = used.get(question) ?? kept.get(question);
  if (!answer) {
    answer = elk.layout(graph);
    answer.catch(() => used.delete(question));
  }
  used.set(question, answer);
  return answer;
}

/** Forgets what the last two maps did not need. */
function forget(): void {
  kept = used;
  used = new Map();
}

interface Block {
  file: PictureFile;
  width: number;
  height: number;
  classes: PlacedClass[];
  members: PlacedMember[];
  anchors: Map<string, Rect>;
  calls: PlacedCalls[];
  localEdges: PlacedEdge[];
}

/** With `near`, each method also shows what goes in and out and its explanation. */
export async function layoutMap(whole: Picture, measure: Measure, previous?: Placement, near = false): Promise<Layout> {
  forget();
  const placement = await placeFiles(elk, whole, previous);
  // What is only counted needs no room for its line. It is routed when it is asked for.
  const calls = countCalls(whole);
  const picture = { ...whole, edges: whole.edges.filter((e) => !e.counted) };
  const homes = indexAnchors(picture);
  const homeOf = (id: string) => homes.get(id)!;
  for (const e of whole.edges) {
    if (!homes.has(e.from) || !homes.has(e.to)) throw new Error(`Arrow ${e.from} -> ${e.to} points at something that is not drawn`);
  }
  const isLocal = (e: PictureEdge) => homeOf(e.from) === homeOf(e.to);

  const crossEdges = picture.edges.filter((e) => !isLocal(e));

  const groupIds = new Set(picture.groups.map((g) => g.id));
  const groupOfFile = new Map(picture.files.map((f) => [f.id, f.groupId !== null && groupIds.has(f.groupId) ? f.groupId : null]));
  // A collapsed group is its own home.
  const groupOf = (id: string) => (groupIds.has(homeOf(id)) ? homeOf(id) : groupOfFile.get(homeOf(id)) ?? null);
  const crossesGroups = (e: PictureEdge) => groupOf(e.from) !== groupOf(e.to);
  const outer = crossEdges.filter(crossesGroups);

  const down = new Map([...picture.classes, ...picture.members].map((box, i) => [box.id, i]));
  const groupAt = new Map(picture.groups.map((g, i) => [g.id, i]));
  const rank = (id: string) => (groupAt.get(groupOf(id) ?? '') ?? -1) * 1e8 + (placement.order.get(homeOf(id)) ?? 0) * 1e4 + (down.get(id) ?? 0);
  const ports = new Ports(picture.edges, (e) => (isLocal(e) ? 'local' : crossesGroups(e) ? 'outer' : 'inner'), rank);
  const blocks = picture.files.map((file) =>
    buildBlock(file, picture, picture.edges.filter((e) => isLocal(e) && homeOf(e.from) === file.id), ports, measure, near, calls));

  const sections = await Promise.all([null, ...picture.groups].flatMap((group) => {
    const id = group?.id ?? null;
    if (group?.collapsed) return [Promise.resolve(collapsedSection(group, outer, ports, measure, calls.get(group.id)))];
    const own = blocks.filter((b) => groupOfFile.get(b.file.id) === id);
    if (own.length === 0) return [];
    return [layoutSection({
      group, blocks: own, placement, ports, titleWidth: group ? measure(group.name, 'title') + BUTTON + 2 * PAD : 0,
      inner: crossEdges.filter((e) => !crossesGroups(e) && groupOf(e.from) === id),
      exits: unique(outer.filter((e) => groupOf(e.from) === id).map((e) => ports.of(e).out)),
      entries: unique(outer.filter((e) => groupOf(e.to) === id).map((e) => ports.of(e).in)),
    })];
  }));

  const result: Layout = { width: 0, height: 0, groups: [], files: [], classes: [], members: [], edges: [], between: [], calls: [], placement };
  if (sections.length === 0) return result;
  const between = whole.between ?? [];
  for (const s of sections) if (s.group) s.height = Math.max(s.height, betweenRoom(s.group.id, between));
  const anchors = new Map<string, Rect>();
  const stack = stackSections(sections, outer, ports);
  result.width = stack.width;
  result.height = stack.height;
  for (const { section, x, y } of stack.placed) {
    const move = <T extends Point>(p: T): T => ({ ...p, x: p.x + x, y: p.y + y });
    if (section.group) {
      const box = { x, y, width: section.width, height: section.height };
      result.groups.push({ group: section.group, ...box });
      anchors.set(section.group.id, box);
      const own = section.group.collapsed && calls.get(section.group.id);
      if (own) result.calls.push({ ...own, id: section.group.id, x: x + 2 * PAD + BUTTON + measure(section.group.name, 'title') + measure(section.group.summary, 'tag'), y: y + section.height / 2 - 7, width: callsWidth(own, measure) });
    }
    for (const block of section.blocks) {
      const at = move(section.position.get(block.file.id)!);
      const moveIn = <T extends Point>(p: T): T => ({ ...p, x: p.x + at.x, y: p.y + at.y });
      result.files.push({ file: block.file, x: at.x, y: at.y, width: block.width, height: block.height });
      result.classes.push(...block.classes.map(moveIn));
      result.calls.push(...block.calls.map(moveIn));
      for (const [id, box] of block.anchors) anchors.set(id, moveIn(box));
      result.members.push(...block.members.map((m) => ({ ...moveIn(m), tags: m.tags.map(moveIn), lines: m.lines.map(moveIn) })));
      result.edges.push(...block.localEdges.map((e) => ({ ...e, points: e.points.map(moveIn) })));
    }
  }

  if (between.length > 0) {
    const lines = layoutBetween(result.groups, between, stack.lanesEnd, (text) => measure(text, 'member'));
    result.between = lines.placed;
    result.width = Math.max(result.width, lines.right + MARGIN);
  }

  // Routes end at the frame of a file. The last stretch to the anchor itself is a straight line.
  const join = (edge: PictureEdge, route: Point[], crosses: boolean) => {
    const from = anchors.get(edge.from)!;
    const to = anchors.get(edge.to)!;
    result.edges.push({
      edge, crossesGroups: crosses, joins: [],
      points: simplify([
        { x: from.x + from.width, y: route[0]!.y }, ...route, { x: to.x, y: route.at(-1)!.y },
      ]),
    });
  };
  for (const { section, x, y } of stack.placed) {
    for (const { edge, points } of section.routes) join(edge, points.map((p) => ({ x: p.x + x, y: p.y + y })), false);
  }
  for (const edge of outer) join(edge, stack.routeOuter(edge), true);
  separate(result.edges, (a, b) => {
    const [p, q] = [ports.of(a.edge), ports.of(b.edge)];
    return p.out === q.out || p.in === q.in;
  }, ({ edge }, end) => anchors.get(edge[end])!);
  for (const end of ['out', 'in'] as const) {
    const sharing = new Map<string, PlacedEdge[]>();
    for (const e of result.edges) sharing.set(ports.of(e.edge)[end], [...(sharing.get(ports.of(e.edge)[end]) ?? []), e]);
    for (const edges of sharing.values()) {
      joinsOf(edges.map((e) => (end === 'out' ? e.points : [...e.points].reverse()))).forEach((joins, i) => edges[i]!.joins.push(...joins));
    }
  }
  return result;
}

interface Section {
  group: PictureGroup | null;
  blocks: Block[];
  width: number;
  height: number;
  position: Map<string, Point>;
  routes: { edge: PictureEdge; points: Point[] }[];
  /** By port: from a file to the right side of the section, and from the left side to a file. */
  exits: Map<string, Point[]>;
  entries: Map<string, Point[]>;
}

const unique = <T>(items: T[]): T[] => [...new Set(items)];

async function layoutSection(input: {
  group: PictureGroup | null; blocks: Block[]; placement: Placement; ports: Ports; titleWidth: number;
  inner: PictureEdge[]; exits: string[]; entries: string[];
}): Promise<Section> {
  const { group, blocks, inner, exits, entries } = input;
  const graph = await laidOut(toElkGraph(input));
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
function collapsedSection(group: PictureGroup, outer: PictureEdge[], ports: Ports, measure: Measure, calls?: Calls): Section {
  // Its name keeps its size while the box shrinks, and still has to fit beside the count.
  const width = 3 * PAD + BUTTON + measure(group.name, 'folder') / READABLE + measure(group.summary, 'tag') + (calls ? callsWidth(calls, measure) + PAD : 0);
  const height = HEADER + 6;
  const at = (used: string[], x: number) => new Map(used.map((port) => [port, [{ x, y: height / 2 + ports.offset(port, height) }]]));
  return {
    group, blocks: [], width, height, position: new Map(), routes: [],
    exits: at(outer.filter((e) => e.from === group.id).map((e) => ports.of(e).out), width),
    entries: at(outer.filter((e) => e.to === group.id).map((e) => ports.of(e).in), 0),
  };
}

/** Stacks the sections and keeps free lanes beside and between them for arrows from group to group. */
function stackSections(sections: Section[], outer: PictureEdge[], ports: Ports) {
  const inset = 3 * LANE;
  // Lines to one box run close together, and other lines keep their distance.
  const familiesOf = (section: Section) => {
    const families = new Map<string, string[]>();
    for (const port of section.entries.keys()) families.set(ports.anchorOf(port), [...(families.get(ports.anchorOf(port)) ?? []), port]);
    return [...families.values()].map((family) => family.sort((a, b) => ports.indexOf(a) - ports.indexOf(b)));
  };
  const thick = (family: string[]) => LANE + (family.length - 1) * NEAR_LANE;
  const roomFor = (section: Section) => familiesOf(section).reduce((sum, family) => sum + thick(family), 0);
  const leftGutter = MARGIN + Math.max(0, ...sections.map(roomFor));
  const right = leftGutter + Math.max(...sections.map((s) => s.width));

  let y = MARGIN;
  const placed = sections.map((section, i) => {
    // Arrows to this section pass through the space above it.
    if (section.entries.size > 0) y += roomFor(section) + LANE;
    const at = { section, x: leftGutter, y };
    y += section.height + (i < sections.length - 1 ? inset : 0);
    return at;
  });

  const lanes: { spans: { top: number; bottom: number }[]; width: number }[] = [];
  const laneOf = new Map<string, { lane: number; inLane: number; gapY: number; leftX: number }>();
  const exitPoints = (port: string): Point[] => {
    const at = placed.find((p) => p.section.exits.has(port))!;
    return at.section.exits.get(port)!.map((p) => ({ x: p.x + at.x, y: p.y + at.y }));
  };
  const exitsTo = (port: string) => outer.filter((e) => ports.of(e).in === port).map((e) => exitPoints(ports.of(e).out).at(-1)!.y);
  for (const { section, x, y: top } of placed) {
    let used = LANE;
    for (const family of familiesOf(section)) {
      const exits = family.flatMap(exitsTo);
      const nearest = top - used;
      const width = (family.length - 1) * NEAR_LANE;
      const span = { top: Math.min(nearest - width, ...exits), bottom: Math.max(nearest, ...exits) };
      let lane = lanes.findIndex((l) => l.spans.every((u) => span.bottom + NEAR_LANE < u.top || span.top - NEAR_LANE > u.bottom));
      if (lane < 0) lane = lanes.push({ spans: [], width: 0 }) - 1;
      lanes[lane]!.spans.push(span);
      lanes[lane]!.width = Math.max(lanes[lane]!.width, width);
      // The turns are nested, so that lines side by side do not cross at every corner.
      const fromAbove = exits[0]! < nearest;
      family.forEach((port, i) => laneOf.set(port, {
        lane, inLane: (fromAbove ? family.length - 1 - i : i) * NEAR_LANE, gapY: nearest - i * NEAR_LANE, leftX: x - used - i * NEAR_LANE,
      }));
      used += thick(family);
    }
  }
  const laneX: number[] = [];
  let end = right;
  for (const lane of lanes) {
    laneX.push(end + LANE);
    end += LANE + lane.width;
  }

  return {
    placed,
    width: end + MARGIN,
    /** Where the lanes for single arrows end. */
    lanesEnd: end,
    height: y + MARGIN,
    routeOuter(edge: PictureEdge): Point[] {
      const port = ports.of(edge).in;
      const { lane, inLane, gapY, leftX } = laneOf.get(port)!;
      const rightX = laneX[lane]! + inLane;
      const at = placed.find((p) => p.section.entries.has(port))!;
      const out = exitPoints(ports.of(edge).out);
      const into = at.section.entries.get(port)!.map((p) => ({ x: p.x + at.x, y: p.y + at.y }));
      return [
        ...out, { x: rightX, y: out.at(-1)!.y }, { x: rightX, y: gapY },
        { x: leftX, y: gapY }, { x: leftX, y: into[0]!.y }, ...into,
      ];
    },
  };
}

interface Calls { into: number; out: number }

/** The calls behind the arrows that are only counted, for each box they start or end at. */
function countCalls(picture: Picture): Map<string, Calls> {
  const calls = new Map<string, Calls>();
  const of = (id: string) => calls.get(id) ?? calls.set(id, { into: 0, out: 0 }).get(id)!;
  for (const e of picture.edges.filter((edge) => edge.counted)) {
    of(e.from).out += e.count;
    of(e.to).into += e.count;
  }
  return calls;
}

export const callsOf = (n: number) => `${n} call${n === 1 ? '' : 's'}`;
/** The arrow says which way the calls go: into the box, or out of it. */
export const callsText = ({ into, out }: Calls) => [...(into ? [`→ ${callsOf(into)}`] : []), ...(out ? [`${callsOf(out)} →`] : [])];
const CALLS_GAP = 14;
const callsWidth = (calls: Calls, measure: Measure) => callsText(calls).reduce((sum, text) => sum + measure(text, 'tag') + CALLS_GAP, 0);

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

function buildBlock(whole: PictureFile, picture: Picture, localEdges: PictureEdge[], ports: Ports, measure: Measure, near: boolean, callsAt: Map<string, Calls>): Block {
  let file = whole;
  const classesIn = (parent: string | null) =>
    picture.classes.filter((c) => c.fileId === file.id && c.parentClassId === parent);
  const fileOf = (m: PictureMember) => picture.classes.find((c) => c.id === m.classId)!.fileId;
  const membersOf = (c: PictureClass) => picture.members.filter((m) => m.classId === c.id);
  const tagWidth = (text: string) => measure(text, 'tag') + 2 * TAG_PAD;
  const notesWidth = (notes: string[]) => Math.max(0, ...notes.map((n) => measure(n, 'tag')));

  // Reasons to look hard get a line each below the name, which keeps the map narrow.
  const flagsOf = (m: PictureMember) => m.tags.filter((t) => t.kind === 'flag');
  const calls: PlacedCalls[] = [];
  const callsRoom = (id: string) => (callsAt.has(id) ? callsWidth(callsAt.get(id)!, measure) : 0);
  const linesOf = new Map(picture.members.map((m) => [m.id, near && fileOf(m) === file.id ? nearLines(m, measure) : []]));
  const rowWidth = (m: PictureMember) => 2 * PAD + Math.max(
    leadRoom(m) + measure(m.label, 'member') + m.tags.filter((t) => t.kind !== 'flag').reduce((sum, t) => sum + TAG_GAP + tagWidth(t.text), 0) + callsRoom(m.id),
    ...flagsOf(m).map((t) => tagWidth(t.text)),
    ...linesOf.get(m.id)!.map((line) => measure(line.text, 'tag') + (line.room ? BULB_ROOM : 0)));
  const classWidth = (c: PictureClass): number =>
    2 * PAD + Math.max(
      tickRoom(c.reviewed) + markRoom(c) + measure(c.title, 'title') + PAD + BUTTON,
      notesWidth([...c.notes, ...c.flags]), callsRoom(c.id),
      ...membersOf(c).map(rowWidth),
      ...classesIn(c.id).map(classWidth));

  const more = file.more ? BESIDE_NAME + measure(moreText(file), 'tag') : 0;
  const name = Math.min(WIDEST, measure(file.name, 'title'));
  const headerWidth = BUTTON + name + more + (file.label ? PAD + measure(file.label, 'tag') : 0);
  const contentWidth = Math.max(headerWidth, notesWidth(file.notes), callsRoom(file.id), ...classesIn(null).map(classWidth));

  const classes: PlacedClass[] = [];
  const members: PlacedMember[] = [];
  const anchors = new Map<string, Rect>();

  /** Places a class at the given corner and returns the y just below it. With `as`, it is one box with that file. */
  const place = (c: PictureClass, x: number, top: number, width: number, as?: PictureFile): number => {
    const box: PlacedClass = { cls: c, x, y: top, width, height: 0, ...(as ? { as } : {}) };
    classes.push(box);
    anchors.set(c.id, { x, y: top, width, height: HEADER });
    const lines = (as?.notes.length ?? 0) + c.notes.length + c.flags.length + (callsAt.has(c.id) ? 1 : 0);
    if (callsAt.has(c.id)) calls.push({ ...callsAt.get(c.id)!, id: c.id, x: x + PAD, y: top + HEADER - 4 + (lines - 1) * NOTE, width: callsRoom(c.id) });
    let y = top + HEADER + lines * NOTE + (lines > 0 ? GAP : 0);
    for (const m of membersOf(c)) {
      const flags = flagsOf(m);
      const linesTop = ROW + flags.length * FLAG + (flags.length > 0 ? 3 : 0);
      const lines = linesOf.get(m.id)!.map((line, i): PlacedLine => ({ ...line, x: x + 2 * PAD, y: y + linesTop + i * NOTE }));
      const row = { x: x + PAD, y, width: width - 2 * PAD, height: linesTop + lines.length * NOTE + (lines.length > 0 ? 4 : 0) };
      let tagX = row.x + PAD + leadRoom(m) + measure(m.label, 'member');
      const tags = m.tags.map((t): PlacedTag => {
        if (t.kind === 'flag') {
          return { ...t, x: row.x + PAD, y: y + ROW - 1 + flags.indexOf(t) * FLAG, width: tagWidth(t.text), height: ROW - 10 };
        }
        const tag = { ...t, x: tagX + TAG_GAP, y: y + 5, width: tagWidth(t.text), height: ROW - 10 };
        tagX = tag.x + tag.width;
        return tag;
      });
      if (callsAt.has(m.id)) calls.push({ ...callsAt.get(m.id)!, id: m.id, x: tagX + CALLS_GAP / 2 + 3, y: y + 7, width: callsRoom(m.id) });
      members.push({ member: m, tags, lines, ...row });
      anchors.set(m.id, row);
      y += row.height + ROW_GAP;
    }
    for (const nested of classesIn(c.id)) y = place(nested, x + PAD, y, width - 2 * PAD) + GAP;
    box.height = Math.max(HEADER, y - GAP + PAD - top);
    return top + box.height;
  };

  const only = picture.classes.find((c) => c.id === file.only);
  let inner = contentWidth + 2 * PAD;
  if (only) {
    const marks = tickRoom(only.reviewed) + markRoom(only) + PAD + BUTTON;
    inner = Math.max(classWidth(only), 2 * PAD + Math.max(BUTTON + name + marks, ...[...file.notes, file.label ?? ''].map((n) => measure(n, 'tag'))));
    // The layer never makes one box wider than its name and its methods do. It gets a line of its own instead.
    if (file.label && 2 * PAD + headerWidth + marks > inner) file = { ...file, label: null, notes: [file.label, ...file.notes] };
  }
  anchors.set(file.id, { x: 0, y: 0, width: inner, height: HEADER });
  const notes = file.notes.length + (callsAt.has(file.id) ? 1 : 0);
  if (callsAt.has(file.id)) calls.push({ ...callsAt.get(file.id)!, id: file.id, x: PAD, y: HEADER + (notes - 1) * NOTE, width: callsRoom(file.id) });
  let y = HEADER + notes * NOTE + (notes > 0 ? GAP : 0);
  if (only) y = place(only, 0, 0, inner, file);
  else for (const c of classesIn(null)) y = place(c, PAD, y, contentWidth) + PAD;

  const { routed, gutter } = routeLocalEdges(localEdges, anchors, ports, inner);
  // One box also has the room for arrows between its own methods, so its menu is in the corner.
  if (only) classes[0]!.width = inner + gutter;
  return { file, width: inner + gutter, height: y, classes, members, anchors, calls, localEdges: routed };
}

function nearLines(m: PictureMember, measure: Measure): { text: string; kind: PlacedLine['kind']; room?: boolean }[] {
  const lines = (text: string | null | undefined, kind: PlacedLine['kind'], room = false) =>
    (text ? wrap(text, measure, room ? NEAR_WIDTH - BULB_ROOM : NEAR_WIDTH).map((part, i, all) => ({ text: part, kind, ...(room && i === all.length - 1 ? { room } : {}) })) : []);
  const { inOut, explanation } = m;
  return [
    ...lines(inOut, 'in-out', !explanation), ...lines(explanation?.title, 'ai-title', true), ...lines(explanation && plain(explanation.text), 'ai'),
    ...lines(explanation?.warning && `Warning: ${plain(explanation.warning)}`, 'ai'),
  ];
}

/** Breaks between words, and inside a word only when it is too long for a line of its own. */
export function wrap(text: string, measure: Measure, widest = NEAR_WIDTH): string[] {
  const lines: string[] = [];
  let line = '';
  for (let word of text.split(' ')) {
    if (line && measure(`${line} ${word}`, 'tag') <= widest) { line += ` ${word}`; continue; }
    if (line) lines.push(line);
    while (measure(word, 'tag') > widest) {
      let end = word.length - 1;
      while (end > 1 && measure(word.slice(0, end), 'tag') > widest) end--;
      lines.push(word.slice(0, end));
      word = word.slice(end);
    }
    line = word;
  }
  return line ? [...lines, line] : lines;
}

/** Gives every call inside a file a vertical lane of its own wherever two would overlap. Calls that share a line share its lane. */
function routeLocalEdges(edges: PictureEdge[], row: Map<string, Rect>, ports: Ports, gutterStart: number) {
  const at = (id: string, port: string): Point => {
    const box = row.get(id)!;
    return { x: box.x + box.width, y: box.y + box.height / 2 + ports.offset(port, box.height) };
  };
  const { out: uses, in: takes } = countPorts(edges, ports);
  const lines = new Map<string, { edge: PictureEdge; start: Point; end: Point }[]>();
  for (const edge of edges) {
    const { out, in: into } = ports.of(edge);
    const line = takes.get(into)! > 1 || uses.get(out) === 1 ? into : out;
    lines.set(line, [...(lines.get(line) ?? []), { edge, start: at(edge.from, out), end: at(edge.to, into) }]);
  }
  const spans = [...lines.values()].map((calls) => {
    const ys = calls.flatMap(({ start, end }) => [start.y, end.y]);
    return { calls, top: Math.min(...ys), bottom: Math.max(...ys) };
  });
  // Short calls take the inner lanes, which keeps the long ones from being crossed.
  spans.sort((a, b) => (a.bottom - a.top) - (b.bottom - b.top));
  const laneEnds: { top: number; bottom: number }[][] = [];
  const routed = spans.flatMap(({ calls, top, bottom }) => {
    let lane = laneEnds.findIndex((used) => used.every((u) => bottom + 1 < u.top || top - 1 > u.bottom));
    if (lane < 0) lane = laneEnds.push([]) - 1;
    laneEnds[lane]!.push({ top, bottom });
    const x = gutterStart + lane * LANE;
    return calls.map(({ edge, start, end }): PlacedEdge => (
      { edge, crossesGroups: false, joins: [], points: [start, { x, y: start.y }, { x, y: end.y }, end] }));
  });
  return { routed, gutter: laneEnds.length * LANE };
}

function countPorts(edges: PictureEdge[], ports: Ports) {
  const counts = { out: new Map<string, number>(), in: new Map<string, number>() };
  for (const edge of edges) {
    for (const end of ['out', 'in'] as const) counts[end].set(ports.of(edge)[end], (counts[end].get(ports.of(edge)[end]) ?? 0) + 1);
  }
  return counts;
}

function toElkGraph({ group, blocks, placement, ports, titleWidth, inner, exits, entries }: {
  group: PictureGroup | null; blocks: Block[]; placement: Placement; ports: Ports; titleWidth: number;
  inner: PictureEdge[]; exits: string[]; entries: string[];
}): ElkNode {
  const sources = unique([...inner.map((e) => ports.of(e).out), ...exits]);
  const targets = unique([...inner.map((e) => ports.of(e).in), ...entries]);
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
        const y = (p: string) => box.y + box.height / 2 + ports.offset(p, box.height);
        return [
          ...targets.filter((p) => ports.anchorOf(p) === id).map((p) => port(p, 'WEST', { x: 0, y: y(p) })),
          ...sources.filter((p) => ports.anchorOf(p) === id).map((p) => port(p, 'EAST', { x: b.width, y: y(p) })),
        ];
      }),
    })),
    edges: [
      ...inner.map((e, i) => ({ id: `e${i}`, sources: [ports.of(e).out], targets: [ports.of(e).in] })),
      ...exits.map((id) => ({ id: `exit:${id}`, sources: [id], targets: [`exit:${id}`] })),
      ...entries.map((id) => ({ id: `entry:${id}`, sources: [`entry:${id}`], targets: [id] })),
    ],
  };
  return { id: 'map', layoutOptions: spacing, children: [section] };
}
