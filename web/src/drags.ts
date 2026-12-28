import { areaBetween, type Area, type Point } from './zoom';

/** How long Space can be held and still count as a tap. */
const TAP = 400;
/** How far the pointer moves, in pixels, before pressing an empty part becomes a drag and is no longer a click. */
const DRAG = 4;

interface Actions {
  /** Space was tapped, and nothing was dragged. */
  tapped(): void;
  zoomTo(area: Area): void;
  /** The IDE has to show the hand, because its browser cannot. */
  hand(hand: 'open' | 'closed' | undefined): void;
  /** Whether there is nothing under the pointer that could be clicked. */
  isEmpty(event: PointerEvent): boolean;
  /** A drag begins. */
  started(): void;
}

/**
 * Dragging an empty part of the map moves it. Holding Space and dragging does that anywhere. Holding Shift, or pressing the button first, and dragging zooms to an area.
 * Neither is a click on what is under the pointer.
 */
export class Drags {
  private readonly frame = document.createElement('div');
  private space: { since: number; dragged: boolean } | undefined;
  private shift = false;
  private armed = false;
  private drag: { kind: 'move' | 'area'; pointer: number; from: Point; to: Point; scroll: Point } | undefined;
  private swallow = false;
  /** Pressed on an empty part, which may still become a click. */
  private pressed: { pointer: number; at: Point } | undefined;
  private overEmpty = false;
  private hand: 'open' | 'closed' | undefined;

  constructor(private readonly map: HTMLElement, private readonly button: HTMLElement, private readonly actions: Actions) {
    this.frame.id = 'area';
    this.frame.hidden = true;
    document.body.append(this.frame);
    // Before anything else on the map sees them.
    map.addEventListener('pointerdown', (event) => this.down(event), true);
    // The browser would start to select text, and scroll by itself when the pointer leaves the panel.
    map.addEventListener('mousedown', (event) => {
      if (!this.pressed) return;
      event.preventDefault();
      map.focus();
    }, true);
    map.addEventListener('pointermove', (event) => this.move(event), true);
    map.addEventListener('pointerup', (event) => this.up(event), true);
    map.addEventListener('pointercancel', () => this.stop(), true);
    map.addEventListener('pointerleave', () => {
      this.overEmpty = false;
      this.look();
    });
    map.addEventListener('click', (event) => {
      if (this.swallow) event.stopImmediatePropagation();
      this.swallow = false;
    }, true);
    window.addEventListener('blur', () => {
      this.space = undefined;
      this.shift = false;
      this.stop();
    });
    document.addEventListener('keyup', (event) => {
      if (event.key === 'Shift') this.shift = false;
      if (event.key === ' ' && this.space) {
        const { since, dragged } = this.space;
        this.space = undefined;
        if (!dragged && performance.now() - since < TAP) this.actions.tapped();
      }
      this.look();
    });
    button.addEventListener('click', () => {
      this.armed = !this.armed;
      this.look();
    });
  }

  /** Whether the key belongs to a drag. */
  key(event: KeyboardEvent): boolean {
    if (event.key === 'Shift') this.shift = true;
    else if (event.key === ' ') {
      event.preventDefault(); // It would scroll the map.
      this.space ??= { since: performance.now(), dragged: false };
    } else if (event.key === 'Escape' && (this.drag || this.armed)) this.stop();
    else return false;
    this.look();
    return event.key !== 'Shift';
  }

  private down(event: PointerEvent): void {
    this.swallow = false;
    const kind = event.button !== 0 ? undefined : this.space ? 'move' : event.shiftKey || this.armed ? 'area' : undefined;
    this.pressed = undefined;
    if (onScrollbar(this.map, event)) return;
    const at = { x: event.clientX, y: event.clientY };
    if (!kind) {
      if (event.button === 0 && this.actions.isEmpty(event)) this.pressed = { pointer: event.pointerId, at };
      return;
    }
    event.preventDefault();
    event.stopImmediatePropagation();
    this.map.focus();
    if (this.space) this.space.dragged = true;
    this.begin(kind, event.pointerId, at);
  }

  private begin(kind: 'move' | 'area', pointer: number, at: Point): void {
    this.pressed = undefined;
    this.swallow = true;
    this.drag = { kind, pointer, from: at, to: at, scroll: { x: this.map.scrollLeft, y: this.map.scrollTop } };
    this.map.setPointerCapture(pointer);
    this.actions.started();
    this.look();
  }

  private move(event: PointerEvent): void {
    // The keyboard may belong to another part of the IDE, and the pointer still knows about Shift.
    if (event.shiftKey !== this.shift) {
      this.shift = event.shiftKey;
      this.look();
    }
    const { pressed } = this;
    if (pressed && !(event.buttons & 1)) this.pressed = undefined; // Released outside the window.
    else if (pressed && pressed.pointer === event.pointerId && Math.hypot(event.clientX - pressed.at.x, event.clientY - pressed.at.y) >= DRAG) {
      this.begin('move', pressed.pointer, pressed.at);
    }
    const { drag } = this;
    if (!drag && event.buttons === 0) {
      const overEmpty = !onScrollbar(this.map, event) && this.actions.isEmpty(event);
      if (overEmpty !== this.overEmpty) {
        this.overEmpty = overEmpty;
        this.look();
      }
    }
    if (drag) {
      drag.to = { x: event.clientX, y: event.clientY };
      if (drag.kind === 'move') this.map.scrollTo(drag.scroll.x + drag.from.x - drag.to.x, drag.scroll.y + drag.from.y - drag.to.y);
      this.look();
    }
    if (drag || this.busy) event.stopImmediatePropagation();
  }

  private up(event: PointerEvent): void {
    this.pressed = undefined;
    const { drag } = this;
    if (!drag || event.pointerId !== drag.pointer) return;
    event.stopImmediatePropagation();
    const area = drag.kind === 'area' ? this.area() : undefined;
    this.stop();
    if (area) this.actions.zoomTo(area);
  }

  private get busy(): boolean {
    return this.space !== undefined || this.shift || this.armed;
  }

  private area(): Area | undefined {
    return this.drag && areaBetween(this.drag.from, this.drag.to, { width: this.map.clientWidth, height: this.map.clientHeight });
  }

  private stop(): void {
    const pointer = this.drag?.pointer;
    this.drag = undefined;
    this.pressed = undefined;
    this.armed = false;
    if (pointer !== undefined && this.map.hasPointerCapture(pointer)) this.map.releasePointerCapture(pointer);
    this.look();
  }

  private look(): void {
    const { classList } = this.map;
    const moving = this.drag ? this.drag.kind === 'move' : this.space !== undefined || (this.overEmpty && !this.busy);
    classList.toggle('dragging', this.drag !== undefined || this.busy);
    classList.toggle('hand', moving);
    classList.toggle('grabbing', this.drag?.kind === 'move');
    const hand = !moving ? undefined : this.drag ? 'closed' : 'open';
    if (hand !== this.hand) this.actions.hand(this.hand = hand);
    this.button.setAttribute('aria-pressed', String(this.armed));
    const area = this.drag?.kind === 'area' ? this.area() : undefined;
    this.frame.hidden = !area;
    if (area) Object.assign(this.frame.style, { left: `${area.x}px`, top: `${area.y}px`, width: `${area.width}px`, height: `${area.height}px` });
  }
}

const onScrollbar = (map: HTMLElement, event: PointerEvent) => event.clientX >= map.clientWidth || event.clientY >= map.clientHeight;
