import type { Explanation, Picture } from './picture';

/** What the pop-up says about a method, a class or an arrow. */
export interface Note { heading: string; explanations: { name: string | null; explanation: Explanation }[]; facts: string[] }

export function noteFor(picture: Picture, id: string): Note | undefined {
  const member = picture.members.find((m) => m.id === id);
  if (member) {
    const [heading = member.label, ...facts] = member.tooltip.split('\n');
    const { flow } = picture;
    return {
      heading, facts,
      explanations: [
        ...(member.explanation ? [{ name: null, explanation: member.explanation }] : []),
        ...(flow?.start === id && flow.explanation ? [{ name: `The flow ${flow.label}`, explanation: flow.explanation }] : []),
      ],
    };
  }
  const edge = [...picture.edges, ...(picture.between ?? [])].find((e) => e.id === id);
  if (edge) {
    const [heading = '', ...facts] = edge.tooltip.split('\n');
    return { heading, facts, explanations: edge.explanation ? [{ name: null, explanation: edge.explanation }] : [] };
  }
  const cls = picture.classes.find((c) => c.id === id);
  if (!cls) return undefined;
  const explanations = picture.members.filter((m) => m.classId === id && m.explanation).map((m) => ({ name: m.label, explanation: m.explanation! }));
  return explanations.length > 0 ? { heading: cls.mark ? `${cls.mark} ${cls.title}` : cls.title, facts: [], explanations } : undefined;
}

/** How long the pointer has to rest before the pop-up opens, and how long it may stray before it closes. */
const REST = 500;
const STRAY = 200;

/** One pop-up for the whole page. It can be entered, so its text can be read slowly, selected and scrolled. */
export class Popup {
  private readonly element = document.createElement('div');
  private opening: number | undefined;
  private closing: number | undefined;
  private shown: string | undefined;

  constructor(private readonly find: (id: string) => Note | undefined) {
    this.element.id = 'popup';
    this.element.setAttribute('role', 'tooltip');
    this.element.hidden = true;
    this.element.addEventListener('pointerenter', () => this.stay());
    this.element.addEventListener('pointerleave', () => this.leave());
    document.body.append(this.element);
  }

  /** The pointer is over `id`, or over nothing that has a pop-up. */
  over(id: string | undefined, x: number, y: number): void {
    if (id !== undefined && id === this.shown) return this.stay();
    if (this.shown !== undefined) this.leave();
    window.clearTimeout(this.opening); // It moved, so the rest starts again.
    if (id !== undefined) this.opening = window.setTimeout(() => this.open(id, { left: x, right: x, top: y, bottom: y + 12 }), REST);
  }

  private stay(): void {
    window.clearTimeout(this.closing);
    this.closing = undefined;
  }

  leave(): void {
    window.clearTimeout(this.opening);
    if (this.shown !== undefined && this.closing === undefined) this.closing = window.setTimeout(() => this.hide(), STRAY);
  }

  /** Closes it, and does not open the one that was about to follow. */
  close(): void {
    window.clearTimeout(this.opening);
    this.hide();
  }

  private hide(): void {
    this.stay();
    this.shown = undefined;
    this.element.hidden = true;
  }

  get isOpen(): boolean { return this.shown !== undefined; }

  /** Opens below the given place, or above it when there is no room, and always inside the window. */
  open(id: string, near: { left: number; right: number; top: number; bottom: number }): void {
    const note = this.find(id);
    this.close();
    if (!note) return;
    this.shown = id;
    this.element.replaceChildren(...content(note));
    this.element.hidden = false;
    this.element.scrollTop = 0;
    const { offsetWidth: width, offsetHeight: height } = this.element;
    const gap = 6;
    const below = near.bottom + gap;
    const top = below + height <= window.innerHeight ? below : Math.max(gap, near.top - gap - height);
    this.element.style.left = `${Math.max(gap, Math.min(near.left, window.innerWidth - width - gap))}px`;
    this.element.style.top = `${top}px`;
  }
}

/** Only ever plain text, whatever the AI tool wrote. */
function content(note: Note): Node[] {
  const line = (kind: string, text: string) => {
    const element = document.createElement('div');
    element.className = kind;
    element.textContent = text;
    return element;
  };
  return [
    line('heading', note.heading),
    ...note.explanations.flatMap(({ name, explanation: e }, i) => [
      ...(i === 0 || e.title !== note.explanations[i - 1]!.explanation.title ? [line('ai-title', `${e.title} · ${e.provider}`)] : []),
      ...(name ? [line('name', name)] : []),
      line('ai', e.text), ...(e.warning ? [line('ai warning', `Warning: ${e.warning}`)] : []),
    ]),
    ...note.facts.map((fact) => line('fact', fact)),
  ];
}
