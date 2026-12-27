export interface Size { width: number; height: number }
export interface Point { x: number; y: number }
export interface Area extends Point, Size {}

export const LARGEST = 2;
/** As far out as anyone needs on a map that fits well before that. */
const SMALLEST = 0.2;
/** A drag shorter than this, in pixels, was not meant as one. */
const TINY = 6;

/** Zooming out ends where the whole map is in view, however large it is. */
export function limited(scale: number, map: Size, panel: Size): number {
  const whole = Math.min(panel.width / map.width, panel.height / map.height);
  return Math.min(LARGEST, Math.max(Math.min(SMALLEST, whole), scale));
}

/** The area between two points, inside the panel. Nothing for a tiny drag. */
export function areaBetween(a: Point, b: Point, panel: Size): Area | undefined {
  const inside = (p: Point) => ({ x: Math.min(panel.width, Math.max(0, p.x)), y: Math.min(panel.height, Math.max(0, p.y)) });
  const [p, q] = [inside(a), inside(b)];
  const area = { x: Math.min(p.x, q.x), y: Math.min(p.y, q.y), width: Math.abs(p.x - q.x), height: Math.abs(p.y - q.y) };
  return Math.max(area.width, area.height) < TINY ? undefined : area;
}

/** How much larger the map has to be for the area to fill the panel. */
export const enlargement = (area: Area, panel: Size): number =>
  Math.min(panel.width / Math.max(1, area.width), panel.height / Math.max(1, area.height));
