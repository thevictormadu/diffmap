/** The map model, as sent by the plugin. Mirrors `MapModel.kt`. */
export type Status = 'new' | 'changed' | 'deleted' | 'existing';

export interface MapGroup { id: string; name: string; kind: 'package' | 'layer' | 'module' }

export interface MapFile {
  id: string;
  groupId?: string | null;
  /** The layer inside a feature package, such as `service`. */
  layerLabel?: string | null;
  path: string;
  status: Status;
  alsoUnstaged?: boolean;
  test?: boolean;
}

export interface MapClass {
  id: string;
  fileId: string;
  parentClassId: string | null;
  name: string;
  kind: 'class' | 'interface' | 'record' | 'enum';
  status?: Status;
}

export interface MapMember {
  id: string;
  classId: string;
  kind: 'method' | 'constructor' | 'field' | 'property';
  signature: string;
  status: Status;
  attention?: { level: 'look_hard' | 'normal' | 'skim'; reasons: string[] } | null;
  /** The old signature, when the method was renamed or its parameters changed. */
  renamedFrom?: string | null;
  /** Null when its callers were not searched. Can be more than the arrows shown. */
  callerCount?: number | null;
  /** False when the search stopped at its limit, so there may be more. */
  callersComplete?: boolean;
  implementationCount?: number;
  libraryCalls?: string[];
}

export interface MapEdge {
  from: string;
  /** A class when an object is created through a constructor nobody wrote. */
  to: string;
  kind: 'calls' | 'creates' | 'reads' | 'writes' | 'publishes';
  certainty: 'exact' | 'possible';
  order?: number;
  context?: string | null;
  callSites?: { line: number }[];
}

export interface MapModel {
  groups?: MapGroup[];
  files: MapFile[];
  classes: MapClass[];
  members: MapMember[];
  edges: MapEdge[];
  unresolved?: { from: string; text: string; line: number }[];
  /** The member the map was started from in caret mode. */
  start?: string | null;
  /** Changed files the map cannot show, such as XML. */
  otherChangedFiles?: number;
}

/** The groups worth drawing: none when every visible file is in the same one. */
export function visibleGroups(model: MapModel): MapGroup[] {
  const used = new Set(model.files.map((f) => f.groupId ?? null));
  return used.size < 2 ? [] : (model.groups ?? []).filter((g) => used.has(g.id));
}

export function fileName(file: MapFile): string {
  return file.path.slice(file.path.lastIndexOf('/') + 1);
}

/** `placeOrder(OrderRequest)` is shown as `placeOrder()`. */
export function memberLabel(member: MapMember): string {
  const paren = member.signature.indexOf('(');
  return paren < 0 ? member.signature : `${member.signature.slice(0, paren)}()`;
}

/** Short words shown after the name. Colour alone never carries a status. */
export function memberTags(member: MapMember): { text: string; kind: 'status' | 'flag' }[] {
  const status = member.status === 'existing' ? [] : [{ text: member.status, kind: 'status' as const }];
  const flags = (member.attention?.reasons ?? []).map((text) => ({ text, kind: 'flag' as const }));
  return [...status, ...flags];
}
