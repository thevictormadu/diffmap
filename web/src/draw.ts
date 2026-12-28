import { BUTTON, HEADER, NOTE, ROW, callsOf, callsText, leadRoom, tickRoom, type Layout, type PlacedCalls, type PlacedEdge, type PlacedLine, type PlacedMember, type Point, type Rect } from './layout';
import { type NameKind, type PlacedName } from './names';
import type { Hidden, Picture, PictureClass, PictureMember, Status } from './picture';

type Attributes = Record<string, string | number>;

function svg<K extends keyof SVGElementTagNameMap>(
  tag: K, attributes: Attributes = {}, ...children: (Node | string)[]
): SVGElementTagNameMap[K] {
  const element = document.createElementNS('http://www.w3.org/2000/svg', tag);
  for (const [name, value] of Object.entries(attributes)) element.setAttribute(name, String(value));
  element.append(...children);
  return element;
}

const statusClass = (status: Status) => `status-${status}`;

/** The small triangle that opens and closes a box. */
const chevron = (id: string, collapsed: boolean, x: number, y: number) =>
  svg('g', { class: 'button', 'data-toggle': id },
    svg('desc', {}, collapsed ? 'Open' : 'Collapse'),
    svg('rect', { x: x - 4, y: y - 9, width: BUTTON + 2, height: 18, class: 'hit' }),
    svg('path', { d: collapsed ? `M${x} ${y - 4} l6 4 l-6 4 z` : `M${x - 1} ${y - 3} l8 0 l-4 6 z` }));

/** The box to tick once a change was reviewed. Nothing is drawn when there is nothing to review. */
const tick = (id: string, reviewed: boolean | null, x: number, y: number) =>
  reviewed === null ? [] : [svg('g', { class: `button tick${reviewed ? ' done' : ''}`, 'data-tick': id },
    svg('desc', {}, reviewed ? 'Reviewed. Click to undo' : 'Mark as reviewed'),
    svg('rect', { x: x - 8, y: y - 12, width: 26, height: 24, class: 'hit' }),
    svg('rect', { x, y: y - 6.5, width: 13, height: 13, rx: 3, class: 'tick-box' }),
    ...(reviewed ? [svg('path', { d: `M${x + 3} ${y} l2.6 2.8 l4.6 -5.6` })] : []))];

/** Grey, because green and blue already mean new and changed. A solid ring, because dashes already mean possible. */
const classMark = (mark: PictureClass['mark'], x: number, y: number) =>
  mark === null ? [] : [svg('g', { class: 'class-mark', role: 'img', 'aria-label': mark === 'interface' ? 'Interface' : 'Abstract class' },
    svg('desc', {}, mark === 'interface' ? 'Interface' : 'Abstract class'),
    svg('circle', { cx: x + 6.5, cy: y, r: 6.5 }),
    svg('text', { x: x + 6.5, y: y + 3.2, 'text-anchor': 'middle' }, mark === 'interface' ? 'I' : 'A'))];

/** Says that there is an AI explanation to read. Only seen while the pointer is near. */
const aiMark = (x: number, y: number, attributes: Attributes = {}) =>
  svg('g', { class: 'ai-mark', transform: `translate(${x} ${y})`, ...attributes },
    svg('path', { d: 'M0 -8 Q1.3 -1.3 8 0 Q1.3 1.3 0 8 Q-1.3 1.3 -8 0 Q-1.3 -1.3 0 -8 z' }));

/** How wide the count of what is hidden next to a method is. */
const countWidth = (hidden: Hidden) => String(hidden.count).length * 6.5 + 22;
/** The count of hidden calls is at the right end of the upper edge, where the calls leave. The mark or bulb and the walk move left of it. */
const countRoom = (member: PictureMember) => (member.moreCallees || !member.hiddenCallees ? 0 : countWidth(member.hiddenCallees) + 2);

/**
 * Offers to explain the view. It takes the place of the mark: on the edge of the box, or from close by where the explanation will be.
 * So it covers nothing, and there is never one with the other.
 */
export function drawBulb({ member, x, y, width, lines }: Rect & { member: PictureMember; lines: PlacedLine[] }, text: string): SVGGElement {
  const line = lines.find((l) => l.room);
  const end = x + width - countRoom(member);
  return svg('g', { class: 'button bulb', 'data-explain': '', transform: line ? `translate(${x + width - 14} ${line.y + 6})` : `translate(${end - 16} ${y - 2})` },
    svg('desc', {}, text),
    svg('circle', { r: 9, class: 'hit' }),
    svg('path', { transform: 'scale(.85)', d: 'M-2.4 4 V3 C-2.4 1.8 -4.8 .6 -4.8 -2.6 A4.8 4.8 0 0 1 4.8 -2.6 C4.8 .6 2.4 1.8 2.4 3 V4 Z M-2 5.4 H2 V6.8 H-2 Z' }));
}

/** The middle of the longest stretch, where a mark on the line has most room. */
export function middleOf(points: Point[]): Point {
  let best = { x: points[0]!.x, y: points[0]!.y, length: -1 };
  points.slice(1).forEach((p, i) => {
    const q = points[i]!;
    const length = Math.abs(p.x - q.x) + Math.abs(p.y - q.y);
    if (length > best.length) best = { x: (p.x + q.x) / 2, y: (p.y + q.y) / 2, length };
  });
  return { x: best.x, y: best.y };
}

const noteLines = (notes: string[], x: number, y: number, kind = '') =>
  notes.map((note, i) => svg('text', { x, y: y + i * NOTE + 10, class: `note ${kind}` }, note));

/**
 * Everything that can be selected carries `data-id`, and everything the arrow keys can reach carries `nav`.
 * Other `data-` attributes say what a click on that part does.
 */
export function drawMap(layout: Layout, flow: Picture['flow']): SVGSVGElement {
  const root = svg('svg', {
    width: Math.ceil(layout.width), height: Math.ceil(layout.height),
    viewBox: `0 0 ${Math.ceil(layout.width)} ${Math.ceil(layout.height)}`,
  });
  root.append(svg('defs', {}, svg('marker', {
    id: 'arrow', viewBox: '0 0 8 8', refX: 8, refY: 4, markerWidth: 8, markerHeight: 8,
    orient: 'auto', markerUnits: 'userSpaceOnUse',
  }, svg('path', { d: 'M0 0 L8 4 L0 8 z', class: 'arrow-head' })),
  // Its line stops inside the head, so a thick line does not blunt the tip.
  svg('marker', {
    id: 'arrow-on', viewBox: '0 0 10 10', refX: 10 - HEAD, refY: 5, markerWidth: 10, markerHeight: 10,
    orient: 'auto', markerUnits: 'userSpaceOnUse',
  }, svg('path', { d: 'M0 0 L10 5 L0 10 z', class: 'arrow-head' }))));

  for (const { group, x, y, width, height } of layout.groups) {
    const middle = group.collapsed ? y + height / 2 : y + 15;
    root.append(svg('g', { class: `group${group.collapsed ? ' collapsed nav' : ''}`, 'data-id': group.id },
      svg('rect', { x, y, width, height, rx: 10, class: 'box' }),
      chevron(group.id, group.collapsed, x + 12, middle),
      ...(group.collapsed ? [svg('text', { x: x + width - 12, y: middle + 4, class: 'note', 'text-anchor': 'end' }, group.summary)] : [])));
  }
  for (const { file, x, y, width, height } of layout.files) {
    // One box with its class, which lies over it and has the rest.
    if (file.only) {
      root.append(svg('g', { class: `file only ${statusClass(file.status)}`, 'data-id': file.id }, svg('rect', { x, y, width, height, rx: 8, class: 'box' })));
      continue;
    }
    root.append(svg('g', {
      class: `file ${statusClass(file.status)}${file.collapsed ? ' collapsed nav' : ''}${file.callersOf ? ' callers' : ''}`, 'data-id': file.id,
      ...(file.callersOf ? { 'data-callers': file.callersOf } : {}),
    },
      svg('desc', {}, file.tooltip),
      svg('rect', { x, y, width, height, rx: 8, class: 'box' }),
      ...(file.callersOf ? [] : [chevron(file.id, file.collapsed, x + 12, y + 13)]),
      ...noteLines(file.notes, x + 12, y + HEADER)));
  }
  for (const { cls, as, x, y, width, height } of layout.classes) {
    const left = x + 12 + (as ? BUTTON : 0);
    const above = as?.notes ?? [];
    root.append(svg('g', { class: `class${as ? ' only' : ''}`, 'data-id': cls.id },
      ...(as ? [svg('desc', {}, as.tooltip)] : []),
      svg('rect', { x, y, width, height, rx: as ? 8 : 5, class: 'box' }),
      ...(as ? [chevron(as.id, false, x + 12, y + HEADER / 2)] : []),
      ...tick(cls.id, cls.reviewed, left, y + HEADER / 2),
      ...classMark(cls.mark, left + tickRoom(cls.reviewed), y + HEADER / 2),
      svg('g', { class: 'button', 'data-menu': cls.id },
        svg('desc', {}, 'Choose what this class shows'),
        svg('rect', { x: x + width - BUTTON - 6, y: y + 4, width: BUTTON + 2, height: 18, class: 'hit' }),
        ...[0, 5, 10].map((dx) => svg('circle', { cx: x + width - BUTTON - 2 + dx, cy: y + 13, r: 1.4 }))),
      ...noteLines(above, x + 12, y + HEADER - 4),
      ...(cls.notes.length === 0 ? [] : [svg('g', { class: 'button', 'data-changes': cls.id },
        svg('desc', {}, 'Click to show them in this class'),
        svg('rect', { x: x + 8, y: y + HEADER - 5 + above.length * NOTE, width: width - 16, height: cls.notes.length * NOTE, class: 'hit' }),
        ...noteLines(cls.notes, x + 12, y + HEADER - 4 + above.length * NOTE))]),
      ...noteLines(cls.flags, x + 12, y + HEADER - 4 + (above.length + cls.notes.length) * NOTE, 'flag')));
  }
  for (const placed of layout.between) root.append(drawBetween(placed));
  const numbers = numbersOf(layout.edges);
  for (const placed of layout.edges) root.append(drawEdge(placed, numbers.get(placed)));
  for (const placed of layout.members) root.append(drawMember(placed));
  for (const calls of layout.calls) root.append(drawCalls(calls));
  // Last, so that nothing covers a name.
  root.append(svg('g', { class: 'names' }));
  if (flow) {
    const lit = new Set([...flow.boxes, ...flow.edges]);
    for (const part of root.querySelectorAll<SVGGElement>('[data-id], [data-edge]')) {
      part.classList.toggle('off-flow', !flow.only && !lit.has(part.dataset['id'] ?? part.dataset['edge']!));
      part.classList.toggle('on-flow', lit.has(part.dataset['edge'] ?? ''));
    }
  }
  return root;
}

/** Draws the names for a scale, in place of those of the last one. Pointing at one, or clicking it, is the same as its box. */
export function drawNames(root: SVGSVGElement, names: PlacedName[], scale: number): void {
  const styles: Record<NameKind, string> = { group: 'group-name', file: 'file-name', class: 'class-name', layer: 'layer', more: 'layer' };
  const layer = root.querySelector('.names')!;
  const boxes = new Map([...root.querySelectorAll<SVGGElement>('[data-id]')].reverse().map((box) => [box.dataset['id']!, box]));
  // Undoes the scale of the map, so everything in here is in pixels on the screen.
  layer.setAttribute('transform', `scale(${1 / scale})`);
  layer.replaceChildren(...names.map(({ id, kind, text, full, x, y, height, plate, size }) => {
    const box = boxes.get(id);
    return svg('g', { class: `name-of ${styles[kind]}${box?.classList.contains('off-flow') ? ' off-flow' : ''}`, 'data-for': id },
      svg('desc', {}, kind === 'layer' ? full : box?.querySelector(':scope > desc')?.textContent ?? full),
      ...(plate ? [svg('rect', { ...plate, class: 'plate' })] : []),
      svg('text', size === 1 ? { x, y: y + height / 2 + 4 } : { transform: `translate(${x} ${y + height / 2 + 4 * size}) scale(${size})` }, text));
  }));
}

interface LineNumber { calls: number; before: number }

/**
 * How many calls each line stands for. Arrows that share a line have one number, on the first of them, and each says its
 * own when it is pointed at. The numbers of lines that leave a box close together stand side by side.
 */
export function numbersOf(edges: PlacedEdge[]): Map<PlacedEdge, LineNumber> {
  const lines = new Map<string, PlacedEdge[]>();
  for (const e of edges) {
    const start = `${e.edge.from} ${e.points[0]!.x} ${e.points[0]!.y}`;
    lines.set(start, [...(lines.get(start) ?? []), e]);
  }
  const before = new Map<string, number>();
  const numbers = new Map<PlacedEdge, LineNumber>();
  for (const [first, ...others] of lines.values()) {
    const calls = [first!, ...others].reduce((sum, e) => sum + e.edge.count, 0);
    // A single call on each arrow is what the arrows already say.
    const shown = others.some((e) => e.edge.count > 1) || first!.edge.count > 1 ? calls : 1;
    numbers.set(first!, { calls: shown, before: before.get(first!.edge.from) ?? 0 });
    others.forEach((e) => numbers.set(e, { calls: 1, before: 0 }));
    if (shown > 1) before.set(first!.edge.from, (before.get(first!.edge.from) ?? 0) + 1);
  }
  return numbers;
}

export function drawEdge({ edge, points, crossesGroups, joins, countAtEnd }: PlacedEdge, number: LineNumber | undefined = { calls: edge.count, before: 0 }): SVGGElement {
  const d = roundedPath(points);
  const middle = middleOf(points);
  const at = countAtEnd ? { x: points.at(-1)!.x - 24, y: points.at(-1)!.y - 4 } : { x: points[0]!.x + 3 + number.before * 16, y: points[0]!.y - 3 };
  return svg('g', { class: `edge ${edge.certainty}${crossesGroups ? ' crosses-groups' : ''}${edge.counted ? ' asked' : ''}`, 'data-edge': edge.id, 'data-from': edge.from, 'data-to': edge.to },
    svg('path', { d, class: 'hit' }),
    svg('path', { d, class: 'line', 'marker-end': 'url(#arrow)' }),
    // A dot says that a line splits here, so a branch does not look like a crossing.
    ...joins.map(({ x, y }) => svg('circle', { cx: x, cy: y, r: 2.75, class: 'join' })),
    ...(number.calls > 1 ? [svg('text', { ...at, class: 'count' }, `×${number.calls}`)] : []),
    ...(edge.explanation ? [aiMark(middle.x, middle.y)] : []));
}

/** One arrow for all the calls from one group to another. */
function drawBetween({ edge, points, joins }: PlacedEdge): SVGGElement {
  const d = roundedPath(points);
  const end = points.at(-1)!;
  return svg('g', { class: `edge between ${edge.certainty}`, 'data-edge': edge.id, 'data-from': edge.from, 'data-to': edge.to, role: 'button', 'aria-label': edge.tooltip.replaceAll('\n', '. ') },
    svg('path', { d, class: 'hit' }),
    svg('path', { d, class: 'line', 'marker-end': 'url(#arrow)' }),
    ...joins.map(({ x, y }) => svg('circle', { cx: x, cy: y, r: 2.5, class: 'join' })),
    svg('text', { x: end.x + 10, y: end.y - 4, class: 'count' }, callsOf(edge.count)));
}

/** `4 calls →`, in place of the arrows. */
function drawCalls(calls: PlacedCalls): SVGGElement {
  return svg('g', { class: 'button calls', 'data-calls': calls.id },
    svg('desc', {}, 'Click to draw these calls'),
    svg('rect', { x: calls.x - 4, y: calls.y - 2, width: calls.width, height: 17, rx: 3, class: 'hit' }),
    svg('text', { x: calls.x, y: calls.y + 10 }, callsText(calls).join('\u2003')));
}

const hiddenNote = (hidden: Hidden | null | undefined) => (hidden && !hidden.shown ? `\n${hidden.text}` : '');

function drawMember({ member, tags, lines, x, y, width, height }: PlacedMember): SVGGElement {
  const more = (direction: 'callers' | 'callees', cx: number) =>
    svg('g', { class: 'button more', 'data-more': direction },
      svg('desc', {}, (direction === 'callers' ? 'Show what calls this' : 'Show what this calls') + hiddenNote(direction === 'callers' ? member.hiddenCallers : member.hiddenCallees)),
      svg('circle', { cx, cy: y + height / 2, r: 7 }),
      svg('path', { d: `M${cx - 3.5} ${y + height / 2} h7 M${cx} ${y + height / 2 - 3.5} v7` }));
  /**
   * In place of the plus when there is nothing more to find, only something hidden: a plus or a minus in a circle, and how many.
   * It is on the upper edge and within the width of the box, because arrows leave and arrive at the sides.
   */
  const hidden = (direction: 'callers' | 'callees', what: Hidden) => {
    const wide = countWidth(what);
    const left = direction === 'callers' ? x + 4 : x + width - 4 - wide;
    const middle = y - 3;
    return svg('g', { class: 'button more hidden-count', 'data-hidden': direction },
      svg('desc', {}, `${what.text}. ${what.shown ? 'Click to hide them again' : 'Click to show them'}`),
      svg('rect', { x: left, y: middle - 8, width: wide, height: 16, rx: 8 }),
      svg('circle', { cx: left + 9, cy: middle, r: 5 }),
      svg('path', { d: `M${left + 6.5} ${middle} h5${what.shown ? '' : ` M${left + 9} ${middle - 2.5} v5`}` }),
      svg('text', { x: left + 17, y: middle + 3.75 }, String(what.count)));
  };
  const side = (direction: 'callers' | 'callees', canFindMore: boolean, what: Hidden | null | undefined, cx: number) =>
    canFindMore ? [more(direction, cx)] : what ? [hidden(direction, what)] : [];
  const box: Rect = { x, y, width, height };
  const end = x + width - countRoom(member);
  const isRow = typeof member.folded === 'boolean';
  return svg('g', {
    class: `member nav ${statusClass(member.status)}${member.reviewed ? ' reviewed' : ''}${isRow ? ' fold' : ''}`, 'data-id': member.id, role: 'button',
    'aria-label': [member.label, ...member.tags.map((t) => t.text), ...(member.reviewed === null ? [] : [member.reviewed ? 'reviewed' : 'not reviewed']), ...(member.explanation ? ['has an AI explanation'] : []),
      ...[member.hiddenCallers, member.hiddenCallees].flatMap((h) => (h && !h.shown ? [h.text] : []))].join(', '),
  },
    svg('rect', { ...box, rx: 4, class: 'box' }),
    ...(isRow ? [chevron(member.id, member.folded!, x + 12, y + ROW / 2)] : tick(member.id, member.reviewed, x + 11, y + ROW / 2)),
    svg('text', { x: x + 12 + leadRoom(member), y: y + ROW / 2 + 4, class: 'name' }, member.label),
    ...tags.map((tag) => svg('g', { class: `tag ${tag.kind}${tag.action ? ' button' : ''}`, ...(tag.action ? { 'data-action': tag.action } : {}) },
      svg('rect', { x: tag.x, y: tag.y, width: tag.width, height: tag.height, rx: 3 }),
      svg('text', { x: tag.x + 6, y: tag.y + tag.height / 2 + 4 }, tag.text))),
    ...lines.map((line) => svg('text', { x: line.x, y: line.y + 10, class: `detail ${line.kind}` }, line.text)),
    // On the edge of the box, so it covers nothing. Not needed where the text itself is shown.
    ...(member.explanation && lines.length === 0 ? [aiMark(end - 16, y, { 'data-in': member.classId })] : []),
    ...(member.canWalk ? [walkButton(member.id, end - 36, y)] : []),
    ...side('callers', member.moreCallers, member.hiddenCallers, x),
    ...side('callees', member.moreCallees, member.hiddenCallees, x + width));
}

/** On the upper edge of the selected method, left of the bulb and clear of the details that open below it: an arrow into the next step, as in a debugger. */
const walkButton = (id: string, cx: number, cy: number): SVGGElement =>
  svg('g', { class: 'button walk', 'data-walk': id, transform: `translate(${cx} ${cy - 3})` },
    svg('desc', {}, 'Walk from here, through its calls one by one'),
    svg('circle', { r: 7.5 }),
    svg('path', { d: 'M0 -4.5 V1 M-2.5 -1.5 L0 1 L2.5 -1.5 M-1.5 4 H1.5' }));

/** From the edge of a selected box to the middle of its outline, to the middle of the focus ring, and to where arrows stop. */
const OUTLINE = 4.25;
const FOCUS = 6.25;
const CLEAR = 7.5;
/** How far the head of a selected box's arrow reaches past its line. */
const HEAD = 6;

/** What is drawn around the selected box. */
export const outlineOf = (box: SVGRectElement): SVGRectElement[] => [ringOf(box, 'outline', OUTLINE), ringOf(box, 'focus-ring', FOCUS)];

/** What is drawn around the boxes at the ends of the arrow under the pointer. */
export const endRingOf = (box: SVGRectElement): SVGRectElement => ringOf(box, 'end-ring', OUTLINE);

function ringOf(box: SVGRectElement, name: string, by: number): SVGRectElement {
  const [x, y, width, height, rx] = ['x', 'y', 'width', 'height', 'rx'].map((name) => Number(box.getAttribute(name))) as [number, number, number, number, number];
  return svg('rect', { x: x - by, y: y - by, width: width + 2 * by, height: height + 2 * by, rx: rx + by, class: name });
}

/** The line of an arrow. One of the selected box, [on], keeps clear of the outline at the ends that touch it. */
export const lineOf = (points: Point[], on?: { from: boolean; to: boolean }) =>
  roundedPath(on ? shorten(points, on.from ? CLEAR : 0, HEAD + (on.to ? CLEAR : 0)) : points);

/** Takes a length off both ends, but never a whole stretch. */
export function shorten(points: Point[], start: number, end: number): Point[] {
  const cut = (at: Point, next: Point, by: number): Point => {
    const length = Math.abs(next.x - at.x) + Math.abs(next.y - at.y);
    const part = length === 0 ? 0 : Math.min(by, length - 1) / length;
    return { x: at.x + (next.x - at.x) * part, y: at.y + (next.y - at.y) * part };
  };
  if (points.length < 2) return points;
  const result = [...points];
  result[0] = cut(points[0]!, points[1]!, start);
  result[result.length - 1] = cut(points.at(-1)!, result.at(-2)!, end);
  return result;
}

function roundedPath(points: Point[]): string {
  const [first, ...rest] = points;
  if (!first) return '';
  let path = `M${first.x} ${first.y}`;
  rest.forEach((p, i) => {
    const next = rest[i + 1];
    if (!next) {
      path += ` L${p.x} ${p.y}`;
      return;
    }
    const previous = points[i]!;
    const length = (a: Point, b: Point) => Math.abs(a.x - b.x) + Math.abs(a.y - b.y);
    const radius = Math.min(4, length(previous, p) / 2, length(p, next) / 2);
    const towards = (q: Point) =>
      `${p.x + Math.sign(q.x - p.x) * radius} ${p.y + Math.sign(q.y - p.y) * radius}`;
    path += ` L${towards(previous)} Q${p.x} ${p.y} ${towards(next)}`;
  });
  return path;
}
