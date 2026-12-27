import type { Layout, Point, Rect } from './layout';

/** True when a horizontal or vertical segment passes through the inside of the box. */
function passesThrough(a: Point, b: Point, box: Rect): boolean {
  const slack = 0.5;
  return Math.max(a.x, b.x) > box.x + slack && Math.min(a.x, b.x) < box.x + box.width - slack &&
    Math.max(a.y, b.y) > box.y + slack && Math.min(a.y, b.y) < box.y + box.height - slack;
}

/** Every place where an arrow passes over a method box, including its own two ends. */
export function arrowsOverMethods(layout: Layout): string[] {
  return layout.edges.flatMap(({ edge, points }) =>
    points.slice(1).flatMap((point, i) =>
      layout.members
        .filter((m) => passesThrough(points[i]!, point, m))
        .map((m) => `${edge.from} -> ${edge.to} passes over ${m.member.id}`)));
}
