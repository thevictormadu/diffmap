import { drawMap, lineOf, outlineOf } from './draw';
import { nextBox, type Direction } from './keys';
import { noteFor, Popup } from './popup';
import { layoutMap, type Layout, type Rect, type TextStyle } from './layout';
import type { Placement } from './placement';
import type { Picture } from './picture';

interface Theme { dark: boolean; colors: Record<string, string>; fontFamily: string }

/** Mirrors `Messages.kt`. */
type FromPlugin =
  | { type: 'theme'; theme: Theme }
  | { type: 'picture'; picture: Picture; fresh: boolean }
  | { type: 'select'; id: string };

type ToPlugin =
  | { type: 'ready' }
  | { type: 'rendered'; methods: number; arrows: number; millis: number; scale: number }
  | { type: 'open'; id: string; focus: boolean }
  | { type: 'toggle'; id: string }
  | { type: 'more'; id: string; direction: string }
  | { type: 'action'; id: string; action: string; x: number; y: number }
  | { type: 'tick'; id: string }
  | { type: 'menu'; id: string; x: number; y: number }
  | { type: 'callers'; id: string; x: number; y: number }
  | { type: 'arrow'; id: string; x: number; y: number }
  | { type: 'failed'; message: string };

const map = document.getElementById('map')!;
let send: (message: ToPlugin) => void = () => {};
let latestDraw = 0;
let layout: Layout | undefined;
let placement: Placement | undefined;
let selected: string | undefined;
/** Set while a picture is being laid out, for a box that should be centred once it is drawn. */
let drawing = false;
let centerNext: string | undefined;

/** The drawing's natural size, and how much it is scaled. Until the reader zooms, it fits the panel's width. */
let size = { width: 0, height: 0 };
let scale = 1;
let zoomed = false;
/** From this scale each method also shows its inputs, output and explanation. It goes away a little later, so it cannot flicker. */
const NEAR = 1.2;
const NOT_NEAR = 1.05;
let near = false;
let shown: Picture | undefined;

function setScale(next: number): void {
  if (next !== scale) popup.close();
  scale = next;
  const drawing = map.querySelector('svg');
  drawing?.setAttribute('width', String(Math.floor(size.width * scale)));
  drawing?.setAttribute('height', String(Math.floor(size.height * scale)));
}

function fitWidth(): void {
  if (!zoomed && size.width > 0) setScale(Math.min(1, map.clientWidth / size.width));
}

/** Zooms and keeps the given point of the panel over the same part of the map. */
function zoomAt(next: number, x: number, y: number): void {
  const ratio = Math.min(2, Math.max(0.2, next)) / scale;
  const at = { x: map.scrollLeft + x, y: map.scrollTop + y };
  zoomed = true;
  setScale(scale * ratio);
  map.scrollTo(at.x * ratio - x, at.y * ratio - y);
  updateNear();
}

/** Lays the same picture out again when the reader has zoomed in or out far enough. */
function updateNear(): void {
  const next = scale >= (near ? NOT_NEAR : NEAR);
  if (next === near || !shown) return;
  near = next;
  void show(shown, false);
}

function zoom(step: string): void {
  if (step === 'fit') {
    zoomed = false;
    fitWidth();
    map.scrollTo(0, 0);
    updateNear();
  } else zoomAt(scale * (step === 'in' ? 1.25 : 0.8), map.clientWidth / 2, map.clientHeight / 2);
}

const context = document.createElement('canvas').getContext('2d')!;
const FONTS: Record<TextStyle, string> = { member: '13px', tag: '11px', title: '600 12px' };
function measure(text: string, style: TextStyle): number {
  context.font = `${FONTS[style]} ${getComputedStyle(document.body).fontFamily}`;
  return Math.ceil(context.measureText(text).width);
}

const find = (id: string) => map.querySelector<SVGGElement>(`[data-id="${CSS.escape(id)}"]`);
const inView = (element: Element) => {
  const box = boxOf(element);
  return box.bottom > 0 && box.top < map.clientHeight && box.right > 0 && box.left < map.clientWidth;
};
const boxOf = (element: Element) => element.querySelector('.box')!.getBoundingClientRect();

async function show(picture: Picture, fresh: boolean): Promise<void> {
  const draw = ++latestDraw;
  const started = performance.now();
  drawing = true;
  shown = picture;
  popup.close();
  // Cleared before the wait below, so that a selection arriving meanwhile is kept.
  if (fresh) {
    placement = undefined;
    selected = undefined;
    centerNext = undefined;
    near = false;
  }
  try {
    const next = await layoutMap(picture, measure, placement, near);
    if (draw !== latestDraw) return; // A newer picture arrived while this one was being laid out.
    // The box being looked at stays where it is on the screen: the selected one, or the first in view.
    const kept = fresh ? undefined : [...(selected ? [find(selected)] : []), ...map.querySelectorAll<SVGGElement>('.member'), ...map.querySelectorAll<SVGGElement>('.file')]
      .find((e) => e && inView(e) && e.dataset['id'] !== undefined && isPlaced(next, e.dataset['id']!));
    const before = kept && { id: kept.dataset['id']!, at: boxOf(kept) };
    layout = next;
    placement = next.placement;
    size = { width: Math.ceil(layout.width), height: Math.ceil(layout.height) };
    if (fresh) zoomed = false;
    map.replaceChildren(drawMap(layout, picture.flow));
    marked = undefined;
    fitWidth();
    setScale(scale);
    if (fresh) map.scrollTo(0, 0);
    const after = before && find(before.id);
    if (before && after) map.scrollBy(boxOf(after).left - before.at.left, boxOf(after).top - before.at.top);
    drawing = false;
    if (centerNext) select(centerNext, true);
    else markSelected();
    centerNext = undefined;
    send({
      type: 'rendered', methods: layout.members.length, arrows: layout.edges.length,
      millis: Math.round(performance.now() - started), scale: Math.round(scale * 100) / 100,
    });
  } catch (error) {
    const message = error instanceof Error ? error.message : String(error);
    drawing = false;
    map.textContent = `The map could not be drawn. ${message}`;
    send({ type: 'failed', message });
  }
}

const isPlaced = (l: Layout, id: string) =>
  l.members.some((m) => m.member.id === id) || l.files.some((f) => f.file.id === id) ||
  l.classes.some((c) => c.cls.id === id) || l.groups.some((g) => g.group.id === id);

function applyTheme({ dark, colors, fontFamily }: Theme): void {
  const root = document.documentElement;
  root.dataset['theme'] = dark ? 'dark' : 'light';
  for (const [name, value] of Object.entries(colors)) root.style.setProperty(`--${name}`, value);
  root.style.setProperty('--font', `"${fontFamily}", system-ui, sans-serif`);
}

/** Draws an arrow above the others, so that it can be followed along a line that it shares. */
function raise(edge: SVGGElement): void {
  edge.parentElement!.insertBefore(edge, edge.parentElement!.querySelector('.member'));
}

/** Puts the arrows that stand out, of the flow and of the selected box, back above the pale ones. */
function raiseLit(): void {
  for (const lit of ['on-flow', 'on']) map.querySelectorAll<SVGGElement>(`.edge.${lit}`).forEach(raise);
}

/** Marks the selected box with everything it calls and everything that calls it, and dims the other arrows. */
function markSelected(): void {
  const related = new Set<string>();
  let hasArrows = false;
  const pointsOf = new Map(layout?.edges.map(({ edge, points }) => [edge.id, points]));
  for (const edge of map.querySelectorAll<SVGGElement>('.edge')) {
    const { from, to } = edge.dataset;
    const on = selected !== undefined && (from === selected || to === selected);
    if (on || edge.classList.contains('on')) {
      edge.querySelector('.line')!.setAttribute('d', lineOf(pointsOf.get(edge.dataset['edge']!)!, on ? { from: from === selected, to: to === selected } : undefined));
    }
    edge.classList.toggle('on', on);
    if (on) {
      hasArrows = true;
      related.add(from!).add(to!);
    }
  }
  raiseLit();
  map.classList.toggle('focused', hasArrows);
  map.querySelectorAll('.outline, .focus-ring').forEach((e) => e.remove());
  for (const box of map.querySelectorAll<SVGGElement>('[data-id]')) {
    const id = box.dataset['id']!;
    box.classList.toggle('selected', id === selected);
    if (id === selected) box.querySelector<SVGRectElement>('.box')!.after(...outlineOf(box.querySelector('.box')!));
    box.classList.toggle('related', id !== selected && related.has(id));
  }
}

function select(id: string, center: boolean): void {
  selected = id;
  markSelected();
  const box = find(id);
  if (!box) return;
  const at = boxOf(box);
  const outside = at.top < 0 || at.bottom > map.clientHeight || at.left < 0 || at.right > map.clientWidth;
  if (center || outside) {
    map.scrollBy(at.left + at.width / 2 - map.clientWidth / 2, at.top + at.height / 2 - map.clientHeight / 2);
  }
}

const popup = new Popup((id) => (shown ? noteFor(shown, id) : undefined));

/** Pointing at an arrow raises it once. */
let pointedAt: SVGGElement | null = null;
function pointAt(edge: SVGGElement | null): void {
  if (edge === pointedAt) return;
  raiseLit();
  if (edge) raise(edge);
  pointedAt = edge;
}

/** Pointing at a class marks every method in it that has an explanation. */
let marked: string | undefined;
function markIn(cls: string | undefined): void {
  if (cls === marked) return;
  marked = cls;
  for (const mark of map.querySelectorAll<SVGGElement>('.ai-mark[data-in]')) mark.classList.toggle('on', mark.dataset['in'] === cls);
}

map.addEventListener('pointermove', (event) => {
  const target = event.target as Element;
  markIn(target.closest<SVGGElement>('.class')?.dataset['id']);
  if (event.buttons === 0) pointAt(target.closest<SVGGElement>('.edge'));
  // Its own buttons say what they do.
  const part = event.buttons !== 0 || target.closest('.button') ? null : target.closest<SVGGElement>('.member, .edge, .class');
  popup.over(part?.dataset['id'] ?? part?.dataset['edge'], event.clientX, event.clientY);
});
map.addEventListener('pointerleave', () => {
  popup.leave();
  markIn(undefined);
  pointAt(null);
});
map.addEventListener('pointerdown', () => {
  popup.close();
  map.classList.remove('keys');
});
map.addEventListener('scroll', () => popup.close());

/** What a click, or Enter, does to a box as a whole. */
function activate(box: SVGGElement, focus: boolean, x: number, y: number): void {
  const id = box.dataset['id']!;
  select(id, false);
  if (box.dataset['callers']) send({ type: 'callers', id: box.dataset['callers'], x, y });
  else if (box.classList.contains('collapsed')) send({ type: 'toggle', id });
  else if (!box.classList.contains('group')) send({ type: 'open', id, focus });
}

map.addEventListener('click', (event) => {
  const target = event.target as Element;
  const at = { x: event.clientX, y: event.clientY };
  const part = target.closest<SVGGElement>('[data-toggle], [data-tick], [data-menu], [data-more], [data-action], [data-edge]');
  const box = target.closest<SVGGElement>('[data-id]');
  const data = part?.dataset;
  if (data?.['toggle']) send({ type: 'toggle', id: data['toggle'] });
  else if (data?.['tick']) send({ type: 'tick', id: data['tick'] });
  else if (data?.['menu']) send({ type: 'menu', id: data['menu'], ...at });
  else if (data?.['edge']) send({ type: 'arrow', id: data['edge'], ...at });
  else if (data?.['more']) {
    select(box!.dataset['id']!, false);
    send({ type: 'more', id: selected!, direction: data['more'] });
  } else if (data?.['action']) {
    select(box!.dataset['id']!, false);
    send({ type: 'action', id: selected!, action: data['action'], ...at });
  } else if (box) activate(box, false, at.x, at.y);
  else {
    selected = undefined;
    markSelected();
  }
});

map.addEventListener('contextmenu', (event) => {
  event.preventDefault();
  const box = (event.target as Element).closest<SVGGElement>('.member, .class');
  if (!box) return;
  select(box.dataset['id']!, false);
  send({ type: 'menu', id: selected!, x: event.clientX, y: event.clientY });
});

document.addEventListener('keydown', (event) => {
  if (zoomButtons.contains(event.target as Node)) return; // They have their own use for Enter and Space.
  if (!['Shift', 'Control', 'Alt', 'Meta'].includes(event.key)) map.classList.add('keys');
  const boxes = [...map.querySelectorAll<SVGGElement>('.nav')];
  const current = selected === undefined ? null : find(selected);
  if (event.key.startsWith('Arrow') && !event.metaKey && !event.ctrlKey && !event.altKey) {
    event.preventDefault();
    const items = boxes.filter((b) => b !== current).map((element) => ({ element, box: boxOf(element) as Rect }));
    popup.close();
    const next = current ? nextBox(boxOf(current), items, event.key as Direction)?.element : boxes[0];
    if (next) select(next.dataset['id']!, false);
  } else if (event.key === 'Escape') {
    popup.close();
  } else if (current && event.key === ' ') {
    // For the keyboard, what resting the pointer does.
    event.preventDefault();
    if (popup.isOpen) popup.close();
    else popup.open(selected!, boxOf(current));
  } else if (current && (event.key === 'Enter' || event.key === 'ContextMenu' || (event.key === 'F10' && event.shiftKey))) {
    event.preventDefault();
    const at = boxOf(current);
    const point = { x: Math.round(at.left + 12), y: Math.round(at.bottom) };
    if (event.key === 'Enter') activate(current, true, point.x, point.y);
    else send({ type: 'menu', id: selected!, ...point });
  }
});

/** The focus ring is hidden while another part of the IDE is in use. The IDE's browser cannot be asked whether it has the focus. */
for (const type of ['focus', 'blur']) window.addEventListener(type, () => map.classList.toggle('away', type === 'blur'));

const zoomButtons = document.getElementById('zoom')!;
zoomButtons.addEventListener('click', (event) => {
  const step = (event.target as Element).closest('button')?.dataset['step'];
  if (step) zoom(step);
});

new ResizeObserver(fitWidth).observe(map);

/** Pinch, or Cmd or Ctrl with the wheel, zooms around the pointer. */
map.addEventListener('wheel', (event) => {
  if (!event.ctrlKey && !event.metaKey) return;
  event.preventDefault();
  zoomAt(scale * Math.exp(-event.deltaY / 300), event.clientX, event.clientY);
}, { passive: false });

/** The plugin calls `connect` once the page has loaded, then talks through `receive`. */
const codeMap = {
  connect(post: (text: string) => void): void {
    send = (message) => post(JSON.stringify(message));
    send({ type: 'ready' });
  },
  receive(message: FromPlugin): void {
    if (message.type === 'theme') applyTheme(message.theme);
    else if (message.type === 'picture') void show(message.picture, message.fresh);
    else {
      if (drawing) centerNext = message.id;
      select(message.id, true);
    }
  },
};
Object.assign(window, { codeMap });
