import type { Explanation, Hidden } from './picture';

/** The logos of the AI tools by their names, as SVG path data. The plugin sends them. */
let logos: Record<string, string> = {};
export const useLogos = (sent: Record<string, string>): void => { logos = sent; };

export function element(tag: string, attributes: Record<string, string>, ...content: (Node | string)[]): HTMLElement {
  const made = document.createElement(tag);
  for (const [name, value] of Object.entries(attributes)) made.setAttribute(name, value);
  made.append(...content);
  return made;
}

function icon(kind: string, size: number, d: string, label: string): SVGSVGElement {
  const [svg, path] = ['svg', 'path'].map((tag) => document.createElementNS('http://www.w3.org/2000/svg', tag)) as [SVGSVGElement, SVGElement];
  for (const [name, value] of Object.entries({ class: kind, viewBox: `0 0 ${size} ${size}`, role: 'img', 'aria-label': label, 'data-tip': label })) svg.setAttribute(name, value);
  path.setAttribute('d', d);
  svg.append(path);
  return svg;
}

export interface Piece { kind: 'text' | 'code' | 'strong' | 'em'; text: string }

/** The little Markdown that fits in a sentence. What is not closed, or stands alone like the star in `2 * 3`, stays as it was written. */
export function piecesOf(text: string): Piece[] {
  const pieces: Piece[] = [];
  let done = 0;
  for (const found of text.matchAll(/(`+)(.+?)\1(?!`)|\*\*(?=\S)([^*]*[^*\s])\*\*|(?<![\w*])\*(?=[^\s*])([^*]*[^*\s])\*(?![\w*])/g)) {
    if (found.index > done) pieces.push({ kind: 'text', text: text.slice(done, found.index) });
    const [whole, , code, strong, em] = found;
    pieces.push(code !== undefined ? { kind: 'code', text: code.trim() } : strong !== undefined ? { kind: 'strong', text: strong } : { kind: 'em', text: em! });
    done = found.index + whole.length;
  }
  if (done < text.length) pieces.push({ kind: 'text', text: text.slice(done) });
  return pieces;
}

/** For places that can only show plain text. */
export const plain = (text: string): string => piecesOf(text).map((piece) => piece.text).join('');

/** Only ever text in elements made here, whatever the AI tool wrote. */
const prose = (text: string): (Node | string)[] => piecesOf(text).map((piece) => (piece.kind === 'text' ? piece.text : element(piece.kind, {}, piece.text)));

const WARNING = 'M8 2.2 14.6 13.6H1.4ZM8 6.4v3.4M8 11.6v.2';

/** The mark that a method with an explanation has on the map. */
const SPARK = 'M8 0Q9.3 6.7 16 8 9.3 9.3 8 16 6.7 9.3 0 8 6.7 6.7 8 0Z';

/** What an AI tool wrote, after its logo. A tool without one is named. With `repeated`, the text above it is by the same tool. */
export function explained({ title, text, warning, provider }: Explanation, repeated = false): HTMLElement {
  const logo = logos[provider];
  const says = `${title} · ${provider}`;
  const late = title.split(' · ')[1];
  const notes = [...(logo || repeated ? [] : [`AI · ${provider}`]), ...(late ? [late] : [])];
  return element('div', { class: 'explained' },
    ...(repeated ? [] : [logo ? icon('logo', 24, logo, says) : icon('logo', 16, SPARK, says)]),
    ...(notes.length > 0 ? [element('div', { class: 'by' }, notes.join(' · '))] : []),
    element('div', { class: 'ai' }, ...prose(text)),
    ...(warning ? [icon('alert', 16, WARNING, 'AI warning'), element('div', { class: 'ai warning' }, ...prose(warning))] : []));
}

/** `Order.total: Money` in parts, so that the name itself stands out. The path of a route is all name. */
export function partsOf(text: string): [owner: string, name: string, rest: string] {
  const parts = text.includes('/') ? null : /^((?:[\w$]+\.)*)([\w$]+)(?![\w$ ])(.*)$/s.exec(text);
  return parts ? [parts[1]!, parts[2]!, parts[3]!] : ['', text, ''];
}

export function codeLine(kind: string, text: string): HTMLElement {
  const [owner, name, rest] = partsOf(text);
  return element('div', { class: `code ${kind}` }, owner, element('b', {}, name), rest);
}

/** What the label of hidden calls says: each reason with its names below it, then what a click does. */
export function hiddenTip(hidden: Hidden, callers: boolean): HTMLElement[] {
  return [
    element('div', { class: 'title' }, callers ? 'Called by' : 'Calls'),
    ...hidden.groups.map(({ what, why, names, more }) => element('div', { class: 'reason' },
      element('div', {}, element('b', {}, what), element('span', { class: 'why' }, why)),
      ...names.map((name) => codeLine('item', name)),
      ...(more > 0 ? [element('div', { class: 'item why' }, `and ${more} more`)] : []))),
    element('div', { class: 'foot' }, hidden.shown ? 'Shown for this method only. Click to hide' : 'Click to show for this method only'),
  ];
}
