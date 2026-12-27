import { classTitle, HEADER, type Layout, type Point } from './layout';
import { fileName, memberLabel, type Status } from './model';

type Attributes = Record<string, string | number>;

function svg<K extends keyof SVGElementTagNameMap>(
  tag: K, attributes: Attributes = {}, ...children: (Node | string)[]
): SVGElementTagNameMap[K] {
  const element = document.createElementNS('http://www.w3.org/2000/svg', tag);
  for (const [name, value] of Object.entries(attributes)) element.setAttribute(name, String(value));
  element.append(...children);
  return element;
}

const statusClass = (status: Status) => `status-${status}`;

export function drawMap(layout: Layout): SVGSVGElement {
  const root = svg('svg', {
    width: Math.ceil(layout.width), height: Math.ceil(layout.height),
    viewBox: `0 0 ${Math.ceil(layout.width)} ${Math.ceil(layout.height)}`,
  });
  root.append(svg('defs', {}, svg('marker', {
    id: 'arrow', viewBox: '0 0 8 8', refX: 8, refY: 4, markerWidth: 8, markerHeight: 8,
    orient: 'auto', markerUnits: 'userSpaceOnUse',
  }, svg('path', { d: 'M0 0 L8 4 L0 8 z', class: 'arrow-head' }))));

  for (const { group, x, y, width, height } of layout.groups) {
    root.append(svg('g', { class: 'group', 'data-group-id': group.id },
      svg('rect', { x, y, width, height, rx: 10 }),
      svg('text', { x: x + 12, y: y + 19, class: 'title' }, group.name)));
  }
  for (const { file, x, y, width, height } of layout.files) {
    root.append(svg('g', { class: `file ${statusClass(file.status)}`, 'data-file-id': file.id },
      svg('rect', { x, y, width, height, rx: 8 }),
      svg('text', { x: x + 12, y: y + 17, class: 'title' }, fileName(file)),
      ...(file.layerLabel
        ? [svg('text', { x: x + width - 12, y: y + 17, class: 'layer', 'text-anchor': 'end' }, file.layerLabel)]
        : []),
      svg('title', {}, file.path)));
  }
  for (const { cls, x, y, width, height } of layout.classes) {
    root.append(svg('g', { class: 'class', 'data-class-id': cls.id },
      svg('rect', { x, y, width, height, rx: 5 }),
      svg('text', { x: x + 12, y: y + HEADER / 2 + 4, class: 'title' }, classTitle(cls))));
  }
  for (const { edge, points, crossesGroups } of layout.edges) {
    root.append(svg('path', {
      class: `edge ${edge.certainty}${crossesGroups ? ' crosses-groups' : ''}`, d: roundedPath(points), 'marker-end': 'url(#arrow)',
      'data-from': edge.from, 'data-to': edge.to,
    }));
  }
  for (const { member, tags, x, y, width, height } of layout.members) {
    root.append(svg('g', { class: `member ${statusClass(member.status)}`, 'data-member-id': member.id },
      svg('title', {}, member.signature),
      svg('rect', { x, y, width, height, rx: 4, class: 'box' }),
      svg('text', { x: x + 12, y: y + height / 2 + 4, class: 'name' }, memberLabel(member)),
      ...tags.flatMap((tag) => [
        svg('rect', { x: tag.x, y: tag.y, width: tag.width, height: tag.height, rx: 3, class: `tag ${tag.kind}` }),
        svg('text', { x: tag.x + 6, y: tag.y + tag.height / 2 + 4, class: `tag ${tag.kind}` }, tag.text),
      ])));
  }
  return root;
}

function roundedPath(points: Point[]): string {
  const [first, ...rest] = points;
  if (!first) return '';
  let path = `M${first.x} ${first.y}`;
  rest.forEach((p, i) => {
    const next = rest[i + 1];
    if (!next) {
      path += ` L${p.x} ${p.y}`;
      return;
    }
    const previous = points[i]!;
    const length = (a: Point, b: Point) => Math.abs(a.x - b.x) + Math.abs(a.y - b.y);
    const radius = Math.min(4, length(previous, p) / 2, length(p, next) / 2);
    const towards = (q: Point) =>
      `${p.x + Math.sign(q.x - p.x) * radius} ${p.y + Math.sign(q.y - p.y) * radius}`;
    path += ` L${towards(previous)} Q${p.x} ${p.y} ${towards(next)}`;
  });
  return path;
}
