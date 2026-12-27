import type { Picture, Status } from '../src/picture';

/** The part of the plugin's map model that the test maps use. */
export interface MapModel {
  groups?: { id: string; name: string }[];
  files: { id: string; groupId?: string | null; layerLabel?: string | null; path: string; status: Status }[];
  classes: { id: string; fileId: string; parentClassId: string | null; name: string; kind: string; abstract?: boolean }[];
  members: { id: string; classId: string; signature: string; status: Status; attention?: { reasons: string[] } | null }[];
  edges: { from: string; to: string; certainty: 'exact' | 'possible' }[];
}

/** Draws a whole test map with nothing hidden. The plugin does this in `Projection.kt`. */
export function pictureOf(model: MapModel): Picture {
  const used = new Set(model.files.map((f) => f.groupId ?? null));
  const classFile = new Map(model.classes.map((c) => [c.id, c.fileId]));
  const fileOf = new Map(model.members.map((m) => [m.id, classFile.get(m.classId)!]));
  return {
    groups: used.size < 2 ? [] : (model.groups ?? []).filter((g) => used.has(g.id)).map((g) => ({ ...g, collapsed: false, summary: '' })),
    files: model.files.map((f) => ({
      id: f.id, groupId: f.groupId ?? null, name: f.path.slice(f.path.lastIndexOf('/') + 1), label: f.layerLabel ?? null,
      tooltip: f.path, status: f.status, notes: [], collapsed: false, callersOf: null,
    })),
    classes: model.classes.map((c) => ({ ...c, title: c.kind === 'class' || c.kind === 'interface' ? c.name : `${c.kind} ${c.name}`, notes: [], flags: [], reviewed: null,
      mark: c.kind === 'interface' ? 'interface' as const : c.abstract ? 'abstract class' as const : null })),
    members: model.members.map((m) => ({
      id: m.id, classId: m.classId, status: m.status, tooltip: m.signature, label: m.signature.replace(/\(.*/, '()'),
      tags: [
        ...(m.status === 'existing' ? [] : [{ text: m.status, kind: 'status' as const, action: null }]),
        ...(m.attention?.reasons ?? []).map((text) => ({ text, kind: 'flag' as const, action: null })),
      ],
      moreCallers: false, moreCallees: false, inOut: null, explanation: null, reviewed: null,
    })),
    edges: model.edges.map((e, i) => ({ id: `e${i}`, from: e.from, to: e.to, certainty: e.certainty, count: 1, tooltip: '', explanation: null })),
    links: model.edges.map((e) => ({ from: fileOf.get(e.from)!, to: fileOf.get(e.to)! })).filter((l) => l.from && l.to && l.from !== l.to),
    flow: null,
  };
}
