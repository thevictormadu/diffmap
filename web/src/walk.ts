/** Mirrors `WalkCard` in `MapView.kt`. */
export interface Crumb { name: string; tip: string; id: string | null }
export interface WalkCard {
  way: Crumb[];
  place: string;
  notEntered: number;
  details: string;
  options: Crumb[];
  buttons: { press: string; tip: string; enabled: boolean }[];
  following: boolean;
  explanation: string | null;
  /** The next stop is still being looked up. */
  waiting: boolean;
}

/** As a debugger draws them: into the next call, over the rest of this one, and out to the caller. */
const ICONS: Record<string, string> = {
  NEXT: 'M8 2.5v7M5 6.5l3 3 3-3M7 13h2',
  SKIP: 'M2.5 8.5a5.5 5 0 0 1 10.6-1M13.5 4v3.7H9.8M7 12.5h2',
  OUT: 'M8 9.5v-7M5 5.5l3-3 3 3M7 13h2',
  BACK: 'M6 3 2.8 6.2 6 9.4M3 6.2h6.2a3.6 3.6 0 0 1 0 7.2H7',
  END: 'M4 4l8 8M12 4l-8 8',
  follow: 'M5.5 4.5 2 8l3.5 3.5M10.5 4.5 14 8l-3.5 3.5',
};

function element(tag: string, attributes: Record<string, string>, ...content: (Node | string)[]): HTMLElement {
  const made = document.createElement(tag);
  for (const [name, value] of Object.entries(attributes)) made.setAttribute(name, value);
  made.append(...content);
  return made;
}

/** The controls of a walk, which float over the map beside the zoom buttons. `press` is told what was clicked. */
export class WalkControls {
  constructor(private readonly root: HTMLElement, press: (name: string, value: string | undefined) => void) {
    // The map keeps the keyboard, whose keys work the same.
    root.addEventListener('pointerdown', (event) => event.preventDefault());
    root.addEventListener('mousedown', (event) => event.preventDefault());
    root.addEventListener('click', (event) => {
      const button = (event.target as Element).closest<HTMLElement>('button');
      const { press: name, value } = button?.dataset ?? {};
      if (name && !button!.hasAttribute('aria-disabled')) press(name, value);
    });
  }

  show(card: WalkCard | null): void {
    this.root.hidden = !card;
    // A button that has the keyboard keeps it.
    const focused = this.root.contains(document.activeElement) ? (document.activeElement as HTMLElement).dataset['press'] : undefined;
    this.root.replaceChildren(...(card ? this.parts(card) : []));
    if (focused) this.root.querySelector<HTMLElement>(`.keys [data-press="${focused}"]`)?.focus();
  }

  private parts(card: WalkCard): HTMLElement[] {
    const link = (press: string, { name, tip, id }: Crumb) =>
      id === null ? element('span', { 'data-tip': tip }, name) : element('button', { class: 'link', 'data-press': press, 'data-value': id, 'data-tip': tip }, name);
    const way = card.way.flatMap((crumb, i) => (i > 0 ? [element('span', { class: 'then' }, '›'), link('return', crumb)] : [link('return', crumb)]));
    const place = card.waiting ? card.place : [card.place, ...(card.notEntered > 0 ? [`${card.notEntered} not entered`] : []), 'likely path'].join(' · ');
    const icon = (press: string, tip: string, more: Record<string, string> = {}) => {
      const button = element('button', { 'data-press': press, 'data-tip': tip, 'aria-label': tip, ...more });
      button.innerHTML = `<svg width="16" height="16"><path d="${ICONS[press]}"/></svg>`;
      return button;
    };
    const buttons = card.buttons.map(({ press, tip, enabled }) => icon(press, tip, enabled ? {} : { 'aria-disabled': 'true' }));
    const follow = icon('follow', 'Follow in editor: open each call as you go', { 'aria-pressed': String(card.following) });
    buttons.splice(-1, 0, follow);
    return [
      ...(way.length > 0 ? [element('div', { class: 'way' }, ...way)] : []),
      element('div', { class: 'place', 'data-tip': card.details, 'aria-live': 'polite' }, place),
      ...(card.options.length > 0 && !card.waiting ? [element('div', { class: 'options' }, ...card.options.map((option) => link('choose', option)))] : []),
      ...(card.explanation ? [element('div', { class: 'explained' }, card.explanation)] : []),
      element('div', { class: 'keys' }, ...buttons),
    ];
  }
}
