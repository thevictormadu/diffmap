import { drawMap } from './draw';
import { layoutMap, type TextStyle } from './layout';
import type { MapModel } from './model';

interface Theme { dark: boolean; colors: Record<string, string>; fontFamily: string }

type FromPlugin =
  | { type: 'theme'; theme: Theme }
  | { type: 'model'; model: MapModel }
  | { type: 'selected'; id: string };

type ToPlugin =
  | { type: 'ready' }
  | { type: 'rendered'; methods: number; arrows: number; millis: number; scale: number }
  | { type: 'select'; id: string }
  | { type: 'failed'; message: string };

const map = document.getElementById('map')!;
let send: (message: ToPlugin) => void = () => {};
let latestDraw = 0;

/** The drawing's natural size, and how much it is scaled. Until the reader zooms, it fits the panel's width. */
let size = { width: 0, height: 0 };
let scale = 1;
let zoomed = false;

function setScale(next: number): void {
  scale = next;
  const drawing = map.querySelector('svg');
  drawing?.setAttribute('width', String(Math.floor(size.width * scale)));
  drawing?.setAttribute('height', String(Math.floor(size.height * scale)));
}

function fitWidth(): void {
  if (!zoomed && size.width > 0) setScale(Math.min(1, map.clientWidth / size.width));
}

const context = document.createElement('canvas').getContext('2d')!;
const FONTS: Record<TextStyle, string> = { member: '13px', tag: '11px', title: '600 12px' };
function measure(text: string, style: TextStyle): number {
  context.font = `${FONTS[style]} ${getComputedStyle(document.body).fontFamily}`;
  return Math.ceil(context.measureText(text).width);
}

async function show(model: MapModel): Promise<void> {
  const draw = ++latestDraw;
  const started = performance.now();
  try {
    const layout = await layoutMap(model, measure);
    if (draw !== latestDraw) return; // A newer model arrived while this one was being laid out.
    size = { width: Math.ceil(layout.width), height: Math.ceil(layout.height) };
    zoomed = false;
    map.replaceChildren(drawMap(layout));
    fitWidth();
    send({
      type: 'rendered', methods: layout.members.length, arrows: layout.edges.length,
      millis: Math.round(performance.now() - started), scale: Math.round(scale * 100) / 100,
    });
  } catch (error) {
    const message = error instanceof Error ? error.message : String(error);
    map.textContent = `The map could not be drawn. ${message}`;
    send({ type: 'failed', message });
  }
}

function applyTheme({ dark, colors, fontFamily }: Theme): void {
  const root = document.documentElement;
  root.dataset['theme'] = dark ? 'dark' : 'light';
  for (const [name, value] of Object.entries(colors)) root.style.setProperty(`--${name}`, value);
  root.style.setProperty('--font', `"${fontFamily}", system-ui, sans-serif`);
}

function select(id: string): void {
  for (const member of map.querySelectorAll<SVGElement>('[data-member-id]')) {
    member.classList.toggle('selected', member.dataset['memberId'] === id);
  }
}

map.addEventListener('click', (event) => {
  const member = (event.target as Element).closest<SVGElement>('[data-member-id]');
  if (member) send({ type: 'select', id: member.dataset['memberId']! });
});

new ResizeObserver(fitWidth).observe(map);

/** Pinch, or Cmd or Ctrl with the wheel, zooms around the pointer. */
map.addEventListener('wheel', (event) => {
  if (!event.ctrlKey && !event.metaKey) return;
  event.preventDefault();
  const next = Math.min(2, Math.max(0.2, scale * Math.exp(-event.deltaY / 300)));
  const at = { x: map.scrollLeft + event.clientX, y: map.scrollTop + event.clientY };
  const ratio = next / scale;
  zoomed = true;
  setScale(next);
  map.scrollTo(at.x * ratio - event.clientX, at.y * ratio - event.clientY);
}, { passive: false });

/** The plugin calls `connect` once the page has loaded, then talks through `receive`. */
const codeMap = {
  connect(post: (text: string) => void): void {
    send = (message) => post(JSON.stringify(message));
    send({ type: 'ready' });
  },
  receive(message: FromPlugin): void {
    if (message.type === 'theme') applyTheme(message.theme);
    else if (message.type === 'model') void show(message.model);
    else select(message.id);
  },
};
Object.assign(window, { codeMap });
