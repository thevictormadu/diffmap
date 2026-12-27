import type { Rect } from './layout';

export type Direction = 'ArrowLeft' | 'ArrowRight' | 'ArrowUp' | 'ArrowDown';

/** The nearest box in a direction. Boxes straight ahead win over closer ones off to the side. */
export function nextBox<T extends { box: Rect }>(from: Rect, all: T[], direction: Direction): T | undefined {
  const middle = (r: Rect) => ({ x: r.x + r.width / 2, y: r.y + r.height / 2 });
  const start = middle(from);
  const sideways = direction === 'ArrowLeft' || direction === 'ArrowRight';
  const sign = direction === 'ArrowRight' || direction === 'ArrowDown' ? 1 : -1;
  let best: { item: T; score: number } | undefined;
  for (const item of all) {
    const at = middle(item.box);
    const ahead = sign * (sideways ? at.x - start.x : at.y - start.y);
    const aside = Math.abs(sideways ? at.y - start.y : at.x - start.x);
    if (ahead <= 1) continue;
    const score = ahead + 2 * aside;
    if (!best || score < best.score) best = { item, score };
  }
  return best?.item;
}
