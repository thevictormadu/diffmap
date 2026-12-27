import type { ELK, ElkNode } from 'elkjs/lib/elk-api';
import type { Picture } from './picture';

/**
 * The column of every file and its place within that column. It is worked out once, from the whole map with its
 * hidden parts, and then kept. So a toggle can only make room; it can never move a file to another column or
 * change the order.
 */
export interface Placement { column: Map<string, number>; order: Map<string, number> }

export async function placeFiles(elk: ELK, picture: Picture, previous?: Placement): Promise<Placement> {
  const ids = [...new Set([...picture.files.map((f) => f.id), ...picture.links.flatMap((l) => [l.from, l.to])])];
  return previous ? extend(previous, ids, picture) : first(elk, ids, picture);
}

async function first(elk: ELK, ids: string[], picture: Picture): Promise<Placement> {
  const graph: ElkNode = {
    id: 'columns',
    layoutOptions: {
      'elk.algorithm': 'layered', 'elk.direction': 'RIGHT', 'elk.separateConnectedComponents': 'false',
      'elk.layered.considerModelOrder.strategy': 'NODES_AND_EDGES',
    },
    children: ids.map((id) => ({ id, width: 100, height: 40 })),
    edges: picture.links.map((l, i) => ({ id: `l${i}`, sources: [l.from], targets: [l.to] })),
  };
  const nodes = (await elk.layout(graph)).children ?? [];
  const columns = [...new Set(nodes.map((n) => n.x!))].sort((a, b) => a - b);
  if (picture.edges.some((e) => e.counted)) return packed(nodes.sort((a, b) => a.x! - b.x! || a.y! - b.y!).map((n) => n.id), picture);
  return {
    column: new Map(nodes.map((n) => [n.id, columns.indexOf(n.x!)])),
    order: new Map(nodes.map((n) => [n.id, n.y!])),
  };
}

/** How many files a group of a large map puts side by side. */
const ACROSS = 4;

/** Without arrows between them there is nothing to make room for, so the files of a group fill a few columns, callers still first. */
function packed(ids: string[], picture: Picture): Placement {
  const groupOf = new Map(picture.files.map((f) => [f.id, f.groupId]));
  const groups = new Map<string | null | undefined, string[]>();
  for (const id of ids) groups.set(groupOf.get(id), [...(groups.get(groupOf.get(id)) ?? []), id]);
  const placement: Placement = { column: new Map(), order: new Map() };
  for (const files of groups.values()) {
    const down = Math.ceil(files.length / ACROSS);
    files.forEach((id, i) => {
      placement.column.set(id, Math.floor(i / down));
      placement.order.set(id, i % down);
    });
  }
  return placement;
}

/** New files go next to the file that brought them in, below everything already there. */
function extend(previous: Placement, ids: string[], picture: Picture): Placement {
  const column = new Map(previous.column);
  const order = new Map(previous.order);
  let bottom = Math.max(0, ...order.values());
  let waiting = ids.filter((id) => !column.has(id));
  while (waiting.length > 0) {
    const beside = (id: string): number | undefined => {
      const caller = picture.links.find((l) => l.to === id && column.has(l.from));
      if (caller) return column.get(caller.from)! + 1;
      const callee = picture.links.find((l) => l.from === id && column.has(l.to));
      return callee && column.get(callee.to)! - 1;
    };
    const id = waiting.find((w) => beside(w) !== undefined) ?? waiting[0]!;
    column.set(id, beside(id) ?? 0);
    order.set(id, ++bottom);
    waiting = waiting.filter((w) => w !== id);
  }
  return { column, order };
}
