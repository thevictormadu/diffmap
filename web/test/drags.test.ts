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
  const page = { empty: false };
  const drags = new Drags(map as unknown as HTMLElement, new Element() as unknown as HTMLElement, {
    tapped: () => done.push('tapped'), started: () => done.push('started'), zoomTo: () => done.push('zoom'), hand: (hand) => hands.push(hand), isEmpty: () => page.empty,
  });
  const send = (to: EventTarget, type: string, values: object = {}) => to.dispatchEvent(Object.assign(new Event(type, { cancelable: true }), values));
  return Object.assign(page, {
    map, hands, done,
    key: (key: string) => drags.key(Object.assign(new Event('keydown', { cancelable: true }), { key }) as KeyboardEvent),
    release: (key: string) => send(document, 'keyup', { key }),
    blur: () => send(window, 'blur'),
    pointer: (type: string, x: number, y: number, more: object = {}) =>
      send(map, `pointer${type}`, { button: 0, buttons: type === 'up' ? 0 : 1, pointerId: 1, clientX: x, clientY: y, shiftKey: false, ...more }),
  });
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

test('dragging an empty part moves the map, and pressing it is still a click', () => {
  const page = setUp();
  const clicks: string[] = [];
  page.map.addEventListener('click', () => clicks.push('click'));
  const click = () => page.map.dispatchEvent(new Event('click'));
  page.empty = true;
  page.pointer('move', 100, 100, { buttons: 0 });
  page.pointer('down', 100, 100);
  page.pointer('move', 102, 101); // A hand is never quite still.
  page.pointer('up', 102, 101);
  click();
  assert.deepEqual([page.map.scrollLeft, clicks.length], [0, 1]);

  page.pointer('down', 100, 100);
  page.pointer('move', 60, 90);
  page.pointer('move', 50, 80);
  assert.deepEqual([page.map.scrollLeft, page.map.scrollTop], [50, 20]);
  page.pointer('up', 50, 80);
  click();
  assert.equal(clicks.length, 1, 'The end of a drag is not a click');
  assert.deepEqual(page.hands, ['open', 'closed', 'open']);
  page.pointer('leave', 0, 0);
  assert.equal(page.hands.at(-1), undefined);
});

test('dragging a box does not move the map, unless Space is held', () => {
  const page = setUp();
  page.pointer('down', 100, 100);
  page.pointer('move', 50, 50);
  page.pointer('up', 50, 50);
  assert.deepEqual([page.map.scrollLeft, page.hands.length], [0, 0]);
  page.key(' ');
  page.pointer('down', 100, 100);
  page.pointer('move', 50, 50);
  assert.equal(page.map.scrollLeft, 50);
});

test('Shift still chooses an area on an empty part, and a scrollbar still scrolls', () => {
  const page = setUp();
  page.empty = true;
  page.pointer('down', 10, 10, { shiftKey: true });
  page.pointer('move', 90, 90, { shiftKey: true });
  page.pointer('up', 90, 90, { shiftKey: true });
  assert.deepEqual([page.map.scrollLeft, page.done.at(-1)], [0, 'zoom']);
  const scrollbar = page.map.clientWidth + 5;
  page.pointer('down', scrollbar, 50);
  page.pointer('move', scrollbar, 150);
  assert.deepEqual([page.map.scrollLeft, page.map.scrollTop], [0, 0]);
});

test('a button released outside the window does not leave the map stuck to the pointer', () => {
  const page = setUp();
  page.empty = true;
  page.pointer('down', 100, 100);
  page.pointer('move', 40, 40, { buttons: 0 });
  assert.equal(page.map.scrollLeft, 0);
});
