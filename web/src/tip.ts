/** How long the pointer has to rest on a small button, and on anything else. */
const BUTTON_REST = 300;
const REST = 600;

/** What the smallest part under the pointer says about itself. A method and an arrow have the pop-up instead. */
function saidBy(target: Element): { part: Element; text: string } | undefined {
  for (let part: Element | null = target; part; part = part.parentElement) {
    const text = part.getAttribute('data-tip') ?? [...part.children].find((e) => e.tagName === 'desc')?.textContent;
    if (text) return { part, text };
    if (part.matches('.member, .edge, .class')) return undefined;
  }
  return undefined;
}

/** Draws the tooltips, because those of the browser do not appear inside the IDE. */
export class Tip {
  private readonly element = document.createElement('div');
  private opening: number | undefined;
  private over: Element | undefined;

  /** `hasPopup` tells which boxes open the pop-up, which says more. `inParts` gives a tooltip that is more than a line of text. */
  constructor(hasPopup: (id: string) => boolean, private readonly inParts: (part: Element) => HTMLElement[] | undefined) {
    this.element.id = 'tip';
    this.element.hidden = true;
    this.element.setAttribute('aria-hidden', 'true');
    document.body.append(this.element);
    document.addEventListener('pointermove', (event) => {
      const said = event.buttons === 0 && event.target instanceof Element ? saidBy(event.target) : undefined;
      const id = said?.part.getAttribute('data-id');
      if (!said || (id && hasPopup(id))) return this.close();
      const button = said.part.matches('.button, button');
      if (said.part === this.over && (button || !this.element.hidden)) return;
      this.close();
      this.over = said.part;
      const { clientX: x, clientY: y } = event;
      this.opening = window.setTimeout(() => this.open(said.text, button ? said.part.getBoundingClientRect() : new DOMRect(x, y, 0, 14)), button ? BUTTON_REST : REST);
    });
    for (const type of ['pointerdown', 'pointerleave', 'keydown', 'wheel']) document.documentElement.addEventListener(type, () => this.close(), { capture: true, passive: true });
    window.addEventListener('blur', () => this.close());
  }

  close(): void {
    window.clearTimeout(this.opening);
    this.over = undefined;
    this.element.hidden = true;
  }

  private open(text: string, near: DOMRect): void {
    if (!this.over?.isConnected) return this.close();
    const parts = this.inParts(this.over);
    this.element.classList.toggle('parts', parts !== undefined);
    this.element.replaceChildren(...(parts ?? [text]));
    this.element.hidden = false;
    const { offsetWidth: width, offsetHeight: height } = this.element;
    const gap = 6;
    const below = near.bottom + gap;
    this.element.style.left = `${Math.max(gap, Math.min(near.left + near.width / 2 - 12, window.innerWidth - width - gap))}px`;
    this.element.style.top = `${below + height <= window.innerHeight ? below : Math.max(gap, near.top - gap - height)}px`;
  }
}
