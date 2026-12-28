/** Exactly what is drawn, as sent by the plugin. Mirrors `Picture.kt`. */
export type Status = 'new' | 'changed' | 'deleted' | 'existing';

export interface PictureGroup { id: string; name: string; collapsed: boolean; summary: string }

export interface PictureFile {
  id: string;
  groupId: string | null;
  name: string;
  /** The rest of the package, such as `service`. */
  label: string | null;
  tooltip: string;
  status: Status;
  notes: string[];
  collapsed: boolean;
  /** Set on the box that stands for many callers of one method. */
  callersOf: string | null;
  /** The class that is drawn as one box with this file, because it is all there is in it. */
  only?: string | null;
  /** How many classes of the file are not shown, such as `2 more classes`. The tooltip names them. */
  more?: string | null;
}

export interface PictureClass {
  id: string; fileId: string; parentClassId: string | null; title: string; notes: string[]; flags: string[]; reviewed: boolean | null;
  /** Drawn as a letter in a circle before the title. */
  mark: 'interface' | 'abstract class' | null;
}

export interface Tag { text: string; kind: 'status' | 'info' | 'flag' | 'start' | 'step'; action: string | null }

/** Written by the AI tool `provider`. `title` says so in words. `text` and `warning` can have code in backticks. */
export interface Explanation { title: string; text: string; warning: string | null; provider: string }

export interface PictureMember {
  id: string;
  classId: string;
  label: string;
  tooltip: string;
  status: Status;
  tags: Tag[];
  moreCallers: boolean;
  moreCallees: boolean;
  /** What goes in and what comes out, shown when zoomed in. */
  inOut: string | null;
  explanation: Explanation | null;
  /** Null when there is nothing to review. */
  reviewed: boolean | null;
  /** Only set on the row that stands for the deleted or the unchanged methods of a class: whether they are folded into it, or listed below it. */
  folded?: boolean | null;
  /** Known callers and calls that the view hides, or that are only shown because they were asked for here. */
  hiddenCallers?: Hidden | null;
  hiddenCallees?: Hidden | null;
  /** A walk through its calls can start here. */
  canWalk?: boolean;
}

/** Takes the place of the plus, with the count. `text` says it in words, and `groups` has the same in parts. With `shown`, a click hides them again. */
export interface Hidden { label: string; text: string; count: number; groups: HiddenGroup[]; shown: boolean }
/** `4 fields`, `hidden in View`, and which. */
export interface HiddenGroup { what: string; why: string; names: string[]; more: number }

/** `from` and `to` can be a member, a class, a collapsed file or a collapsed group. */
export interface PictureEdge { id: string; from: string; to: string; certainty: 'exact' | 'possible'; count: number; tooltip: string; explanation: Explanation | null;
  /** On a large map: only drawn when asked for. Its two boxes say how many calls they have. */
  counted?: boolean;
  /** For an arrow between groups: the counted arrows that it stands for. */
  behind?: string[];
}

export interface Picture {
  /** In drawing order, callers first. Empty when there is nothing to tell apart. */
  groups: PictureGroup[];
  files: PictureFile[];
  classes: PictureClass[];
  members: PictureMember[];
  edges: PictureEdge[];
  /** One arrow each way between two groups, for all the counted arrows from one to the other. */
  between?: PictureEdge[];
  /** Set when every arrow of a large map was asked for. */
  allArrows?: boolean;
  /** Which files are joined over the whole map, hidden parts included. */
  links: { from: string; to: string }[];
  /** The chosen flow: the ids of its steps, what is around them, and its arrows. The rest is dimmed, unless `only` the flow is shown. */
  flow: { boxes: string[]; edges: string[]; start: string; label: string; explanation: Explanation | null; only?: boolean } | null;
  /** The boxes on the way to where a walk is, and the arrows of the last call. */
  walk?: { path: string[]; edges: string[] } | null;
}
