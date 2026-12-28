import assert from 'node:assert/strict';
import { test } from 'node:test';
import { Drags } from '../src/drags';

/** Just enough of a page to press keys and move a pointer on. */
class Element extends EventTarget {
  classes = new Set<string>();
  classList = { toggle: (name: string, on: boolean) => (on ? this.classes.add(name) : this.classes.delete(name)) };
  style = {};
  hidden = false;
  id = '';
  clientWidth = 400;
  clientHeight = 300;
  scrollLeft = 0;
  scrollTop = 0;
  scrollTo(x: number, y: number) { [this.scrollLeft, this.scrollTop] = [x, y]; }
  setAttribute() {}
  append() {}
  focus() {}
  setPointerCapture() {}
  releasePointerCapture() {}
  hasPointerCapture() { return true; }
}

function setUp() {
  const window = new EventTarget();
  const document = Object.assign(new EventTarget(), { createElement: () => new Element(), body: new Element() });
  Object.assign(globalThis, { window, document });
  const map = new Element();
  const hands: (string | undefined)[] = [];
  const done: string[] = [];
  const drags = new Drags(map as unknown as HTMLElement, new Element() as unknown as HTMLElement, {
    tapped: () => done.push('tapped'), started: () => done.push('started'), zoomTo: () => done.push('zoom'), hand: (hand) => hands.push(hand),
  });
  const send = (to: EventTarget, type: string, values: object = {}) => to.dispatchEvent(Object.assign(new Event(type, { cancelable: true }), values));
  return {
    map, hands, done,
    key: (key: string) => drags.key(Object.assign(new Event('keydown', { cancelable: true }), { key }) as KeyboardEvent),
    release: (key: string) => send(document, 'keyup', { key }),
    blur: () => send(window, 'blur'),
    pointer: (type: string, x: number, y: number, more: object = {}) =>
      send(map, `pointer${type}`, { button: 0, buttons: type === 'up' ? 0 : 1, pointerId: 1, clientX: x, clientY: y, shiftKey: false, ...more }),
  };
}

test('Space shows an open hand, and dragging closes it', () => {
  const page = setUp();
  page.key(' ');
  page.key(' '); // Held down, it repeats.
  page.pointer('down', 100, 100);
  page.pointer('move', 60, 90);
  assert.deepEqual([page.map.scrollLeft, page.map.scrollTop], [40, 10]);
  page.pointer('up', 60, 90);
  page.release(' ');
  assert.deepEqual(page.hands, ['open', 'closed', 'open', undefined]);
});

test('the hand goes away however the drag ends', () => {
  for (const end of ['blur', 'Escape', 'cancel']) {
    const page = setUp();
    page.key(' ');
    page.pointer('down', 100, 100);
    if (end === 'blur') page.blur();
    else if (end === 'Escape') page.key('Escape');
    else page.pointer('cancel', 0, 0);
    page.release(' ');
    assert.equal(page.hands.at(-1), undefined, end);
    page.pointer('move', 50, 50);
    assert.equal(page.map.scrollLeft, 0, end);
  }
});

test('Shift has no hand', () => {
  const page = setUp();
  page.key('Shift');
  page.pointer('down', 10, 10, { shiftKey: true });
  page.pointer('move', 90, 90, { shiftKey: true });
  page.pointer('up', 90, 90, { shiftKey: true });
  page.release('Shift');
  assert.deepEqual(page.hands, []);
  assert.deepEqual(page.done, ['started', 'zoom']);
});
