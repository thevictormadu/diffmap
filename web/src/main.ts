import { drawBulb, drawEdge, drawMap, drawNames, endRingOf, lineOf, outlineOf } from './draw';
import { nextBox, type Direction } from './keys';
import { placeNames } from './names';
import { noteFor, Popup } from './popup';
import { hiddenTip, useLogos } from './prose';
import { Tip } from './tip';
import { HEADER, callsOf, layoutMap, type Layout, type PlacedEdge, type Rect, type TextStyle } from './layout';
import { routeCounted } from './routes';
import type { Placement } from './placement';
import type { Picture } from './picture';
import { Drags } from './drags';
import { WalkControls, type WalkCard } from './walk';
import { enlargement, limited, type Area, type Point } from './zoom';

interface Theme { dark: boolean; colors: Record<string, string>; fontFamily: string }

/** Mirrors `Messages.kt`. */
type FromPlugin =
  | { type: 'theme'; theme: Theme }
  | { type: 'logos'; logos: Record<string, string> }
  | { type: 'picture'; picture: Picture; fresh: boolean }
  | { type: 'select'; id: string }
  | { type: 'offer'; offer: Offer | null }
  | { type: 'walk'; card: WalkCard | null }
  | { type: 'zoom'; by: number; x: number; y: number };

type ToPlugin =
  | { type: 'ready' }
  | { type: 'rendered'; methods: number; arrows: number; millis: number; scale: number }
  | { type: 'open'; id: string; focus: boolean }
  | { type: 'toggle'; id: string }
  | { type: 'more'; id: string; direction: string; x: number; y: number }
  | { type: 'hidden'; id: string; direction: string }
  | { type: 'hiddenChanges'; id: string }
  | { type: 'action'; id: string; action: string; x: number; y: number }
  | { type: 'tick'; id: string }
  | { type: 'menu'; id: string; x: number; y: number }
  | { type: 'mapMenu'; x: number; y: number }
  | { type: 'explain' }
  | { type: 'walk'; id: string }
  | { type: 'press'; name: string; value?: string }
  | { type: 'callers'; id: string; x: number; y: number }
  | { type: 'arrow'; id: string; x: number; y: number }
  | { type: 'used' }
  | { type: 'hand'; hand: 'open' | 'closed' | null }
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
/** Where the reader zoomed. What is there stays there when the boxes change size. */
let lookingAt: Point | undefined;
let shown: Picture | undefined;
/** Where the files were when every arrow of a large map was asked for. They need more room between them. */
let beforeAll: Placement | undefined;
let allArrows = false;
/** The flow that is shown on its own, and how the whole map was when it was left for a flow. */
let onlyFlow: string | undefined;
interface View { placement: Placement; scale: number; zoomed: boolean; near: boolean; left: number; top: number; selected: string | undefined }
let whole: View | undefined;
/** How the map was when a walk began. */
let beforeWalk: View | undefined;

function showWalk({ walk }: Picture): void {
  map.classList.toggle('walking', !!walk);
  for (const id of walk?.path ?? []) find(id)?.classList.add('on-way');
  for (const id of walk?.edges ?? []) map.querySelector(`[data-edge="${CSS.escape(id)}"]`)?.classList.add('walked');
}

/** What a bulb on each of these methods says it would explain. Hovering only shows it. */
interface Offer { text: string; ids: string[] }
let offer: Offer | null = null;
function showOffer(): void {
  tip.close();
  const ids = new Set(offer?.ids);
  for (const placed of layout?.members ?? []) {
    const box = find(placed.member.id);
    box?.querySelector('.bulb')?.remove();
    const offered = ids.has(placed.member.id);
    box?.classList.toggle('offered', offered);
    if (offered) {
      box?.append(drawBulb(placed, offer!.text));
      box?.setAttribute('aria-description', `Not explained yet. The menu can explain it. ${offer!.text}`);
    } else box?.removeAttribute('aria-description');
  }
}

/** The plugin only draws a map again by itself while the reader has done nothing with it. */
let used = false;
function use(): void {
  if (!used) send({ type: 'used' });
  used = true;
}

function setScale(next: number): void {
  if (next !== scale) popup.close();
  scale = next;
  const drawing = map.querySelector('svg');
  drawing?.setAttribute('width', String(Math.floor(size.width * scale)));
  drawing?.setAttribute('height', String(Math.floor(size.height * scale)));
  if (drawing && layout) drawNames(drawing, placeNames(layout, scale, measureName), scale);
}

function fitWidth(): void {
  if (!zoomed && size.width > 0) setScale(Math.min(1, map.clientWidth / size.width));
}

/**
 * The part of the map that a pinch, or turning the wheel, began on. A small map cannot scroll yet, so each step on its own
 * would lose the point a little more.
 */
let anchor: (Point & { time: number; on: Point }) | undefined;

/** Zooms and keeps the given point of the panel over the same part of the map. */
function zoomAt(next: number, x: number, y: number): void {
  if (size.width === 0) return;
  const now = performance.now();
  if (!anchor || anchor.x !== x || anchor.y !== y || now - anchor.time > 300) {
    anchor = { x, y, time: now, on: { x: (map.scrollLeft + x) / scale, y: (map.scrollTop + y) / scale } };
  }
  anchor.time = now;
  zoomed = true;
  setScale(limited(next, size, panel()));
  map.scrollTo(anchor.on.x * scale - x, anchor.on.y * scale - y);
  updateNear({ x, y });
}

const panel = () => ({ width: map.clientWidth, height: map.clientHeight });

/** Zooms until an area of the panel fills it. */
function zoomTo(area: Area): void {
  if (size.width === 0) return;
  const middle = { x: (map.scrollLeft + area.x + area.width / 2) / scale, y: (map.scrollTop + area.y + area.height / 2) / scale };
  zoomed = true;
  setScale(limited(scale * enlargement(area, panel()), size, panel()));
  map.scrollTo(middle.x * scale - map.clientWidth / 2, middle.y * scale - map.clientHeight / 2);
  updateNear({ x: middle.x * scale - map.scrollLeft, y: middle.y * scale - map.scrollTop });
}

/** Lays the same picture out again when the reader has zoomed in or out far enough. */
function updateNear(around?: Point): void {
  const next = scale >= (near ? NOT_NEAR : NEAR);
  if (next === near || !shown) return;
  near = next;
  lookingAt = around;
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
const FONTS: Record<TextStyle, string> = { member: '13px', tag: '11px', title: '600 12px', folder: '600 13px' };
function measure(text: string, style: TextStyle): number {
  context.font = `${FONTS[style]} ${getComputedStyle(document.body).fontFamily}`;
  return Math.ceil(context.measureText(text).width);
}

/** Names are measured again on every zoom step, so what is known is kept until the font changes. */
const widths = new Map<string, number>();
function measureName(text: string, style: TextStyle): number {
  const key = `${style} ${text}`;
  let width = widths.get(key);
  if (width === undefined) widths.set(key, width = measure(text, style));
  return width;
}

/** What an event is about. A name stands for the box it belongs to, also where it lies over another one. */
function targetOf(event: Event): Element {
  const target = event.target as Element;
  const name = target.closest<SVGGElement>('[data-for]');
  return (name && find(name.dataset['for']!)?.querySelector('.box')) ?? target;
}

const find = (id: string) => map.querySelector<SVGGElement>(`[data-id="${CSS.escape(id)}"]`);
const inView = (element: Element) => {
  const box = boxOf(element);
  return box.bottom > 0 && box.top < map.clientHeight && box.right > 0 && box.left < map.clientWidth;
};
const boxOf = (element: Element) => element.querySelector('.box')!.getBoundingClientRect();

function nearestTo({ x, y }: Point, elements: SVGGElement[]): SVGGElement | undefined {
  let best: { element: SVGGElement; distance: number } | undefined;
  for (const element of elements) {
    const box = boxOf(element);
    const distance = Math.hypot(Math.max(box.left - x, 0, x - box.right), Math.max(box.top - y, 0, y - box.bottom));
    if (!best || distance < best.distance) best = { element, distance };
  }
  return best?.element;
}

async function show(picture: Picture, fresh: boolean): Promise<void> {
  const draw = ++latestDraw;
  const started = performance.now();
  drawing = true;
  shown = picture;
  popup.close();
  const flow = picture.flow?.only ? picture.flow.start : undefined;
  if (fresh) {
    whole = undefined;
    used = false;
  }
  else if (flow !== onlyFlow && onlyFlow === undefined) {
    whole = placement && { placement, scale, zoomed, near, left: map.scrollLeft, top: map.scrollTop, selected };
  }
  if (fresh) beforeWalk = undefined;
  else if (picture.walk && !beforeWalk) beforeWalk = placement && { placement, scale, zoomed, near, left: map.scrollLeft, top: map.scrollTop, selected };
  const walkEnded = picture.walk ? undefined : beforeWalk;
  if (!picture.walk) beforeWalk = undefined;
  const back = !fresh && flow === undefined && onlyFlow !== undefined ? whole : fresh || flow !== onlyFlow ? undefined : walkEnded;
  // A flow is a map of its own, laid out from the start and fitted to the panel.
  if (flow !== onlyFlow && !back) fresh = true;
  onlyFlow = flow;
  if (back) {
    ({ placement, near, selected } = back);
    lookingAt = undefined;
  }
  // Cleared before the wait below, so that a selection arriving meanwhile is kept.
  if (fresh) {
    placement = undefined;
    selected = undefined;
    centerNext = undefined;
    near = false;
  }
  if (fresh) beforeAll = undefined;
  else if (!!picture.allArrows !== allArrows && flow === undefined) {
    const kept = picture.allArrows ? undefined : beforeAll;
    if (picture.allArrows) beforeAll = placement;
    placement = kept;
    beforeWalk = undefined;
  }
  if (flow === undefined) allArrows = !!picture.allArrows;
  try {
    const next = await layoutMap(picture, measure, placement, near);
    if (draw !== latestDraw) return; // A newer picture arrived while this one was being laid out.
    // The box being looked at stays where it is on the screen: the selected one, or the first in view.
    const around = lookingAt;
    lookingAt = undefined;
    const placed = (e: SVGGElement | null | undefined) => e?.dataset['id'] !== undefined && inView(e) && isPlaced(next, e.dataset['id']!);
    const nearest = around && nearestTo(around, [...map.querySelectorAll<SVGGElement>('.member')].filter(placed));
    const kept = fresh || back ? undefined : nearest ?? [...(selected ? [find(selected)] : []), ...map.querySelectorAll<SVGGElement>('.member'), ...map.querySelectorAll<SVGGElement>('.file')]
      .find(placed);
    const before = kept && { id: kept.dataset['id']!, at: boxOf(kept) };
    layout = next;
    placement = next.placement;
    anchor = undefined; // The boxes may have moved.
    size = { width: Math.ceil(layout.width), height: Math.ceil(layout.height) };
    if (fresh) zoomed = false;
    if (back) ({ zoomed, scale } = back);
    map.replaceChildren(drawMap(layout, picture.flow));
    showOffer();
    showWalk(picture);
    routed.clear();
    marked = undefined;
    pointedAt = null;
    map.classList.remove('pointing');
    fitWidth();
    setScale(scale);
    if (fresh) map.scrollTo(0, 0);
    if (back) map.scrollTo(back.left, back.top);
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
  widths.clear();
}

/** Draws an arrow above the others, so that it can be followed along a line that it shares. */
function raise(edge: SVGGElement, below = edge.parentElement!.querySelector('.member, .calls, .names')): void {
  edge.parentElement!.insertBefore(edge, below);
}

/** Puts the arrows that stand out, of the flow and of the selected box, back above the pale ones. */
function raiseLit(): void {
  const below = map.querySelector('.member, .calls, .names');
  for (const lit of ['on-flow', 'on', 'walked']) map.querySelectorAll<SVGGElement>(`.edge.${lit}`).forEach((edge) => raise(edge, below));
}

/** The way of the counted arrows of each box that was asked about, until the map is drawn again. */
const routed = new Map<string, PlacedEdge[]>();
function countedArrowsOf(id: string | undefined): PlacedEdge[] {
  if (id === undefined || !layout || !shown) return [];
  const known = routed.get(id);
  if (known) return known;
  const edges = shown.edges.filter((e) => e.counted && (e.from === id || e.to === id));
  const arrows = edges.length === 0 ? [] : routeCounted(layout, id, edges);
  routed.set(id, arrows);
  return arrows;
}

/** On a large map, draws the arrows of the selected box and of the one pointed at. */
let asked: string | undefined;
function drawAsked(): PlacedEdge[] {
  const wanted = [...countedArrowsOf(selected), ...(asked === selected ? [] : countedArrowsOf(asked))];
  const drawn = map.querySelectorAll('.edge.asked');
  if (wanted.length === 0 && drawn.length === 0) return wanted;
  drawn.forEach((e) => e.remove());
  const before = map.querySelector('.member, .calls');
  for (const arrow of wanted) before?.before(drawEdge(arrow));
  countBetween(new Set(wanted.map((a) => a.edge.id)));
  return wanted;
}

/** An arrow between groups leaves out the calls whose own arrows are drawn, so no call is on the screen twice. */
function countBetween(drawn: Set<string>): void {
  const counts = new Map(shown?.edges.map((e) => [e.id, e.count]));
  for (const { edge } of layout?.between ?? []) {
    const own = (edge.behind ?? []).filter((id) => drawn.has(id)).reduce((sum, id) => sum + counts.get(id)!, 0);
    const line = map.querySelector<SVGGElement>(`[data-edge="${CSS.escape(edge.id)}"]`);
    line?.classList.toggle('drawn', own === edge.count);
    const text = line?.querySelector('.count');
    if (text) text.textContent = own === 0 ? callsOf(edge.count) : `${edge.count - own} more`;
  }
}

/** The arrows stay while the pointer follows them, and go when it reaches another box. */
let asking: number | undefined;
function askAbout(id: string): void {
  window.clearTimeout(asking);
  if (id === asked) return;
  asking = window.setTimeout(() => {
    asked = id;
    markSelected();
  }, 80);
}

/** The way of every arrow that is drawn. */
let pointsOf = new Map<string, Point[]>();

/** An arrow keeps clear of what is drawn around the boxes at its ends. */
function drawLine(edge: SVGGElement): void {
  if (edge.matches('.between')) return; // It ends on the other side of its box, where nothing is drawn.
  const { from, to } = edge.dataset;
  const pointed = edge.classList.contains('pointed');
  const ends = pointed ? { from: true, to: true } : edge.classList.contains('on') ? { from: from === selected, to: to === selected } : undefined;
  edge.querySelector('.line')!.setAttribute('d', lineOf(pointsOf.get(edge.dataset['edge']!)!, ends));
}

/** Marks the selected box with everything it calls and everything that calls it, and dims the other arrows. */
function markSelected(): void {
  const related = new Set<string>();
  let hasArrows = false;
  pointsOf = new Map([...(layout?.edges ?? []), ...drawAsked()].map(({ edge, points }) => [edge.id, points]));
  for (const edge of map.querySelectorAll<SVGGElement>('.edge')) {
    const { from, to } = edge.dataset;
    const on = selected !== undefined && (from === selected || to === selected);
    const redraw = on || edge.classList.contains('on');
    edge.classList.toggle('on', on);
    if (redraw) drawLine(edge);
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
  for (const name of map.querySelectorAll<SVGGElement>('.name-of.off-flow')) {
    const id = name.dataset['for']!;
    name.classList.toggle('related', id === selected || related.has(id));
  }
  // Its line and the boxes at its ends are drawn anew.
  const pointed = pointedAt?.dataset['edge'];
  pointAt(null);
  if (pointed !== undefined) pointAt(map.querySelector<SVGGElement>(`[data-edge="${CSS.escape(pointed)}"]`));
}

/** Scrolls a box out from behind the controls of the walk. */
function uncover(id: string): void {
  const box = find(id);
  if (!box || walkCard.hidden) return;
  const at = boxOf(box);
  const card = walkCard.getBoundingClientRect();
  if (at.bottom > card.top - 8 && at.top < card.bottom && at.left < card.right + 8 && at.right > card.left) map.scrollBy(0, at.bottom - card.top + 24);
}

function select(id: string, center: boolean): void {
  selected = id;
  window.clearTimeout(asking);
  asked = undefined;
  markSelected();
  const box = find(id);
  if (!box) return;
  const at = boxOf(box);
  const outside = at.top < 0 || at.bottom > map.clientHeight || at.left < 0 || at.right > map.clientWidth;
  if (center || outside) {
    map.scrollBy(at.left + at.width / 2 - map.clientWidth / 2, at.top + at.height / 2 - map.clientHeight / 2);
  }
  uncover(id);
}

const popup = new Popup((id) => (shown ? noteFor(shown, id) : undefined));
const tip = new Tip((id) => shown !== undefined && noteFor(shown, id) !== undefined, (part) => {
  const direction = part.getAttribute('data-hidden');
  const id = part.closest<SVGGElement>('.member')?.dataset['id'];
  const member = direction === null ? undefined : shown?.members.find((m) => m.id === id);
  const hidden = direction === 'callers' ? member?.hiddenCallers : member?.hiddenCallees;
  return hidden ? hiddenTip(hidden, direction === 'callers') : undefined;
});

/**
 * Pointing at an arrow marks it and the boxes at its ends. The arrows that stood out until then step back, because there is
 * no colour left that is brighter than theirs and does not already mean something.
 */
let pointedAt: SVGGElement | null = null;
function pointAt(edge: SVGGElement | null): void {
  if (edge === pointedAt) return;
  const last = pointedAt;
  pointedAt = edge;
  map.querySelectorAll('.end-ring').forEach((e) => e.remove());
  map.classList.toggle('pointing', edge !== null);
  if (last?.isConnected) {
    last.classList.remove('pointed');
    drawLine(last);
  }
  raiseLit();
  if (!edge) return;
  raise(edge);
  edge.classList.add('pointed');
  drawLine(edge);
  for (const id of new Set([edge.dataset['from']!, edge.dataset['to']!])) {
    const box = id === selected ? undefined : find(id)?.querySelector<SVGRectElement>('.box');
    box?.after(endRingOf(box));
  }
}

/** Pointing at a class marks every method in it that has an explanation. */
let marked: string | undefined;
function markIn(cls: string | undefined): void {
  if (cls === marked) return;
  marked = cls;
  for (const mark of map.querySelectorAll<SVGGElement>('.ai-mark[data-in]')) mark.classList.toggle('on', mark.dataset['in'] === cls);
}

map.addEventListener('pointermove', (event) => {
  const target = targetOf(event);
  markIn(target.closest<SVGGElement>('.class')?.dataset['id']);
  if (event.buttons === 0) {
    pointAt(target.closest<SVGGElement>('.edge'));
    const box = target.closest<SVGGElement>('[data-calls], .member, .class, .collapsed');
    const id = box?.dataset['calls'] ?? box?.dataset['id'];
    if (id !== undefined && shown?.edges.some((e) => e.counted)) askAbout(id);
  }
  // Its own buttons say what they do.
  const part = event.buttons !== 0 || target.closest('.button') ? null : target.closest<SVGGElement>('.member, .edge, .class');
  popup.over(part?.dataset['id'] ?? part?.dataset['edge'], event.clientX, event.clientY);
});
map.addEventListener('pointerleave', () => {
  popup.leave();
  markIn(undefined);
  pointAt(null);
  window.clearTimeout(asking);
  if (asked !== undefined) {
    asked = undefined;
    markSelected();
  }
});
map.addEventListener('pointerdown', () => {
  use();
  popup.close();
  map.classList.remove('keys');
});
map.addEventListener('scroll', () => {
  popup.close();
  tip.close();
});

/** What a click does to a box as a whole. Returns whether the box has code, which a double-click or Enter opens. */
function activate(box: SVGGElement, x: number, y: number): boolean {
  const id = box.dataset['id']!;
  select(id, false);
  if (box.dataset['callers']) send({ type: 'callers', id: box.dataset['callers'], x, y });
  else if (box.matches('.collapsed, .fold')) send({ type: 'toggle', id });
  else return !box.classList.contains('group');
  return false;
}

/** The box with code that was clicked once. The map may have moved under the pointer by the second click. */
let clicked: string | undefined;

map.addEventListener('click', (event) => {
  const target = targetOf(event);
  const at = { x: event.clientX, y: event.clientY };
  const first = clicked;
  clicked = undefined;
  if (event.detail === 2 && first !== undefined) {
    send({ type: 'open', id: first, focus: false });
    return;
  }
  const part = target.closest<SVGGElement>('[data-calls], [data-toggle], [data-tick], [data-menu], [data-more], [data-hidden], [data-changes], [data-explain], [data-walk], [data-action], [data-edge]');
  const box = target.closest<SVGGElement>('[data-id]');
  const data = part?.dataset;
  if (data?.['calls']) select(data['calls'], false);
  else if (data?.['toggle']) send({ type: 'toggle', id: data['toggle'] });
  else if (data?.['tick']) send({ type: 'tick', id: data['tick'] });
  else if (data?.['menu']) send({ type: 'menu', id: data['menu'], ...at });
  else if (data?.['edge']) send({ type: 'arrow', id: data['edge'], ...at });
  else if (data?.['more']) {
    select(box!.dataset['id']!, false);
    send({ type: 'more', id: selected!, direction: data['more'], ...at });
  } else if (part?.matches('.bulb')) send({ type: 'explain' });
  else if (data?.['walk']) send({ type: 'walk', id: data['walk'] });
  else if (data?.['changes']) send({ type: 'hiddenChanges', id: data['changes'] });
  else if (data?.['hidden']) {
    select(box!.dataset['id']!, false);
    send({ type: 'hidden', id: selected!, direction: data['hidden'] });
  } else if (data?.['action']) {
    select(box!.dataset['id']!, false);
    send({ type: 'action', id: selected!, action: data['action'], ...at });
  } else if (box) {
    // The rest of a double-click that opened or closed a box is not a click on what is there now.
    if (event.detail > 1) return;
    const id = box.dataset['id']!;
    if (activate(box, at.x, at.y)) clicked = id;
    // Pressing the button closed the pop-up. It comes back while the pointer stays, to be read.
    if (box.matches('.member, .class')) popup.over(id, at.x, at.y);
  } else {
    selected = undefined;
    markSelected();
  }
});

map.addEventListener('contextmenu', (event) => {
  event.preventDefault();
  const box = targetOf(event).closest<SVGGElement>('.member, .class');
  if (!box) return send({ type: 'mapMenu', x: event.clientX, y: event.clientY });
  select(box.dataset['id']!, false);
  send({ type: 'menu', id: selected!, x: event.clientX, y: event.clientY });
});

document.addEventListener('keydown', (event) => {
  if (zoomButtons.contains(event.target as Node) || walkCard.contains(event.target as Node)) return; // They have their own use for Enter and Space.
  if (!['Shift', 'Control', 'Alt', 'Meta'].includes(event.key)) use();
  if (drags.key(event)) return;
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
  } else if (current && (event.key === 'Enter' || event.key === 'ContextMenu' || (event.key === 'F10' && event.shiftKey))) {
    event.preventDefault();
    const at = boxOf(current);
    const point = { x: Math.round(at.left + 12), y: Math.round(at.bottom) };
    if (event.key === 'Enter') {
      if (activate(current, point.x, point.y)) send({ type: 'open', id: selected!, focus: true });
    } else send({ type: 'menu', id: selected!, ...point });
  } else if (event.key === 'ContextMenu' || (event.key === 'F10' && event.shiftKey)) {
    event.preventDefault();
    send({ type: 'mapMenu', x: Math.round(map.clientWidth / 2), y: Math.round(map.clientHeight / 3) });
  }
});

/** The focus ring is hidden while another part of the IDE is in use. The IDE's browser cannot be asked whether it has the focus. */
for (const type of ['focus', 'blur']) window.addEventListener(type, () => map.classList.toggle('away', type === 'blur'));

const zoomButtons = document.getElementById('zoom')!;
const walkCard = document.getElementById('walk')!;
const walkControls = new WalkControls(walkCard, (name, value) => {
  tip.close();
  send({ type: 'press', name, ...(value === undefined ? {} : { value }) });
});
const drags = new Drags(map, zoomButtons.querySelector('[data-area]')!, {
  started: () => {
    use();
    popup.close();
    markIn(undefined);
    pointAt(null);
  },
  zoomTo,
  // The inside of an open group holds nothing itself. Its header does.
  isEmpty: (event) => {
    const target = event.target as Element;
    if (target.closest('.member, .class, .file, .edge, .button, .name-of, .collapsed')) return false;
    const group = target.closest('.group');
    return !group || event.clientY - boxOf(group).top > HEADER * scale;
  },
  hand: (hand) => send({ type: 'hand', hand: hand ?? null }),
  // For the keyboard, what resting the pointer does.
  tapped: () => {
    const current = selected === undefined ? null : find(selected);
    if (!current) return;
    map.classList.add('keys');
    if (popup.isOpen) popup.close();
    else popup.open(selected!, boxOf(current));
  },
});
zoomButtons.addEventListener('click', (event) => {
  const step = (event.target as Element).closest('button')?.dataset['step'];
  if (step) {
    use();
    zoom(step);
  }
});

new ResizeObserver(fitWidth).observe(map);

/** Cmd or Ctrl with the wheel zooms around the pointer. A pinch comes from the IDE, which does not pass it on to the page. */
map.addEventListener('wheel', (event) => {
  use();
  if (!event.ctrlKey && !event.metaKey) return;
  event.preventDefault();
  zoomAt(scale * Math.exp(-event.deltaY / 300), event.clientX, event.clientY);
}, { passive: false });

/** The plugin calls `connect` once the page has loaded, then talks through `receive`. */
const diffMap = {
  connect(post: (text: string) => void): void {
    send = (message) => post(JSON.stringify(message));
    send({ type: 'ready' });
  },
  receive(message: FromPlugin): void {
    if (message.type === 'theme') applyTheme(message.theme);
    else if (message.type === 'logos') useLogos(message.logos);
    else if (message.type === 'picture') void show(message.picture, message.fresh);
    else if (message.type === 'offer') {
      offer = message.offer;
      showOffer();
    } else if (message.type === 'walk') {
      walkControls.show(message.card);
      // Room to scroll, so that nothing has to stay behind the controls.
      map.style.paddingBottom = message.card ? `${walkCard.offsetHeight + 32}px` : '';
      if (message.card && selected !== undefined) uncover(selected);
    } else if (message.type === 'zoom') {
      use();
      zoomAt(scale * message.by, message.x, message.y);
    }
    else {
      if (drawing) centerNext = message.id;
      select(message.id, true);
    }
  },
};
Object.assign(window, { diffMap });
