/** The map model, as sent by the plugin. Mirrors `MapModel.kt`. */
export type Status = 'new' | 'changed' | 'deleted' | 'existing';

export interface MapFile { id: string; path: string; status: Status }

export interface MapClass {
  id: string;
  fileId: string;
  parentClassId: string | null;
  name: string;
  kind: 'class' | 'interface' | 'record' | 'enum';
}

export interface MapMember {
  id: string;
  classId: string;
  kind: 'method' | 'constructor' | 'field' | 'property';
  signature: string;
  status: Status;
  attention?: { level: 'look_hard' | 'normal' | 'skim'; reasons: string[] } | null;
}

export interface MapEdge {
  from: string;
  to: string;
  kind: 'calls' | 'creates' | 'reads' | 'writes' | 'publishes';
  certainty: 'exact' | 'possible';
}

export interface MapModel {
  files: MapFile[];
  classes: MapClass[];
  members: MapMember[];
  edges: MapEdge[];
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
