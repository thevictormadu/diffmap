import { BESIDE_NAME, BUTTON, HEADER, LINE, READABLE, markRoom, moreText, tickRoom, type Layout, type Measure, type Rect, type TextStyle } from './layout';

/*
 * The names of folders, files, layers and classes keep their size on the screen while everything else is scaled. So where
 * they go depends on the zoom, and is worked out again on every step. The boxes themselves never move for them.
 *
 * Where the methods can be read, the name of a file or class that would not fit gets smaller first, as far as the text of
 * the methods does. Every box is wide enough for that, so such a name is whole.
 */

export type NameKind = 'group' | 'file' | 'class' | 'layer' | 'more';

/** In pixels on the screen, counted from the corner of the map. */
export interface PlacedName extends Rect {
  /** The box it names. */
  id: string;
  kind: NameKind;
  /** As much of the name as fits. */
  text: string;
  full: string;
  /** What is cleared behind it, where it lies over methods or notes. */
  plate: Rect | null;
  /** 1 at full size. */
  size: number;
}

export { LINE, READABLE };
/** A box lower than this has no room for a name. */
const LOWEST = 11;
const FONT: Record<NameKind, TextStyle> = { group: 'folder', file: 'title', class: 'title', layer: 'tag', more: 'tag' };
/** What the name of an open file keeps when its layer stands beside it. Its class has the same name just below. */
const BESIDE = 50;
/** Fewer letters than this say nothing. */
const FEWEST = 3;

interface Wanted { id: string; kind: NameKind; full: string; box: Rect; middle: number; left: number; right: number;
  /** Room to keep free on the right, in pixels on the screen. */
  keep?: number;
  /** Never leaves the header. */
  inHeader?: boolean;
  /** Gets smaller before it is shortened. */
  shrinks?: boolean;
}

/** Folder names come first, then files, then their classes, then layers. A name that finds no room is left out, and shown on hover. */
export function placeNames(layout: Layout, scale: number, measure: Measure): PlacedName[] {
  const placed: PlacedName[] = [];
  const inGroup = new Map<string, PlacedName[]>();
  const inFile = new Map<string, PlacedName[]>();
  const put = (wanted: Wanted, ...others: PlacedName[][]) => {
    const name = place(wanted, others.flat(), scale, measure);
    if (name) {
      placed.push(name);
      others.at(-1)!.push(name);
    }
  };
  for (const { group, ...box } of layout.groups) {
    const own: PlacedName[] = [];
    inGroup.set(group.id, own);
    const keep = group.collapsed && scale >= READABLE ? (measure(group.summary, 'tag') + 12) * scale : 0;
    put({ id: group.id, kind: 'group', full: group.name, box, middle: group.collapsed ? box.height / 2 : 15, left: 12 + BUTTON, right: 6, keep }, own);
  }
  const oneWith = new Map(layout.classes.flatMap(({ cls, as }) => (as ? [[as.id, cls] as const] : [])));
  for (const { file, ...box } of layout.files) {
    const own: PlacedName[] = [];
    inFile.set(file.id, own);
    const cls = oneWith.get(file.id);
    const left = 12 + (file.callersOf ? 0 : BUTTON) + (cls ? tickRoom(cls.reviewed) + markRoom(cls) : 0);
    const right = cls ? BUTTON + 8 : 4;
    const layer = file.label && !file.collapsed ? measure(file.label, 'tag') + 12 : 0;
    // One box says its name only once, so there the layer gives way first.
    const more = file.more && scale >= READABLE ? (BESIDE_NAME + measure(moreText(file), 'tag')) * Math.min(1, scale) : 0;
    // The box is wide enough for the name, what is beside it, and the layer. With all three, the layer gets smaller too.
    const keep = more > 0 ? layer * Math.min(1, scale) : (box.width - left - right) * scale - layer >= (cls ? measure(file.name, 'title') : BESIDE) ? layer : 0;
    put({ id: cls?.id ?? file.id, kind: cls ? 'class' : 'file', full: file.name, box, middle: HEADER / 2, left, right, keep: keep + more, shrinks: true }, inGroup.get(file.groupId ?? '') ?? [], own);
    const name = own[0];
    // Beside a whole name only. Pointing at the file always says it.
    if (more > 0 && name && name.text === name.full) {
      put({ id: file.id, kind: 'more', full: moreText(file), box, middle: HEADER / 2, left: (name.x + name.width + BESIDE_NAME * Math.min(1, scale)) / scale - box.x, right, keep, inHeader: true, shrinks: true }, inGroup.get(file.groupId ?? '') ?? [], own);
    }
  }
  const groupOf = new Map(layout.files.map(({ file }) => [file.id, inGroup.get(file.groupId ?? '') ?? []]));
  const fileNames = new Map(layout.files.map(({ file }) => [file.id, file.name]));
  for (const { cls, as, ...box } of layout.classes) {
    if (as) continue;
    // Far out, a class with the name of its file would only cover the colours of its methods to say it again.
    if (scale < READABLE && fileNames.get(cls.fileId)?.replace(/\.\w+$/, '') === cls.title && inFile.get(cls.fileId)!.length > 0) continue;
    put({ id: cls.id, kind: 'class', full: cls.title, box, middle: HEADER / 2, left: 12 + tickRoom(cls.reviewed) + markRoom(cls), right: BUTTON + 8, shrinks: true },
      groupOf.get(cls.fileId) ?? [], inFile.get(cls.fileId) ?? []);
  }
  const besideMore = (file: { id: string }, box: Rect): Partial<Wanted> => {
    const more = inFile.get(file.id)!.find((n) => n.kind === 'more');
    return more ? { left: (more.x + more.width + 4) / scale - box.x, shrinks: true } : {};
  };
  for (const { file, ...box } of layout.files) {
    const cls = oneWith.get(file.id);
    if (file.label) put({ id: cls?.id ?? file.id, kind: 'layer', full: file.label, box, middle: HEADER / 2, left: 12, right: cls ? BUTTON + 8 : 6, inHeader: !file.collapsed, ...besideMore(file, box) }, groupOf.get(file.id)!, inFile.get(file.id)!);
  }
  return placed;
}

function place({ id, kind, full, box, middle, left, right, keep = 0, inHeader = false, shrinks = false }: Wanted, others: PlacedName[], scale: number, measure: Measure): PlacedName | undefined {
  const [top, bottom] = [box.y * scale, (box.y + box.height) * scale];
  if (bottom - top < LOWEST) return undefined;
  const start = (box.x + left) * scale;
  const end = (box.x + box.width - right) * scale - keep;
  const whole = measure(full, FONT[kind]);
  const fits = Math.min(1, (end - start) / whole);
  const size = shrinks && scale >= READABLE && fits >= Math.min(1, scale) - 0.001 ? fits : 1;
  const text = size < 1 ? full : shortened(full, end - start, (t) => measure(t, FONT[kind]));
  if (text === undefined || ((kind === 'layer' || kind === 'more') && text !== full)) return undefined;
  const width = measure(text, FONT[kind]) * size;
  const x = kind === 'layer' ? end - width : start;
  const height = Math.min(LINE, bottom - top);
  // Where the methods can be read, a name stays in the header.
  let y = Math.min(bottom - height, Math.max(top, top + middle * scale - height / 2));
  const last = scale >= READABLE || inHeader ? y : bottom - height;
  for (;;) {
    const area = { x: kind === 'more' ? x : x - 4, y, width: width + 8, height };
    const above = others.filter((o) => overlap(o, area)).map((o) => o.y + o.height);
    if (above.length === 0) break;
    y = Math.max(...above);
    if (y > last + 0.01) return undefined;
  }
  const plate = scale >= READABLE ? null : { x: x - 2, y, width: width + 4, height };
  return { id, kind, text, full, x, y, width, height, plate, size };
}

export const overlap = (a: Rect, b: Rect) =>
  a.x < b.x + b.width - 0.01 && b.x < a.x + a.width - 0.01 && a.y < b.y + b.height - 0.01 && b.y < a.y + a.height - 0.01;

/** The start of a name with `…`, or nothing when too little of it would be left. */
export function shortened(name: string, room: number, width: (text: string) => number): string | undefined {
  if (width(name) <= room) return name;
  let [fits, tooLong] = [0, name.length];
  while (tooLong - fits > 1) {
    const half = (fits + tooLong) >> 1;
    if (width(`${name.slice(0, half)}…`) <= room) fits = half;
    else tooLong = half;
  }
  // Half an ending, such as `.ja`, says less than none.
  const start = name.slice(0, fits).replace(/(?<=.)\.\w*$/, '');
  return start.length < FEWEST ? undefined : `${start}…`;
}
