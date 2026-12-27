import assert from 'node:assert/strict';
import { test } from 'node:test';
import { areaBetween, enlargement, limited } from '../src/zoom';

const panel = { width: 700, height: 800 };

test('a small map stops at the usual limits', () => {
  const map = { width: 900, height: 600 };
  assert.equal(limited(0.01, map, panel), 0.2);
  assert.equal(limited(9, map, panel), 2);
  assert.equal(limited(0.7, map, panel), 0.7);
});

test('a very large map can be zoomed out until all of it is in view, and no further', () => {
  const map = { width: 14_000, height: 4_000 };
  assert.equal(limited(0.01, map, panel), 0.05);
  // It opens at the width, and the first step from there must not jump back up.
  assert.equal(limited(0.05 * 0.8, map, panel), 0.05);
  assert.equal(limited(0.1, map, panel), 0.1);
});

test('an area can be dragged in any direction, and stays inside the panel', () => {
  const area = { x: 100, y: 200, width: 50, height: 80 };
  assert.deepEqual(areaBetween({ x: 100, y: 200 }, { x: 150, y: 280 }, panel), area);
  assert.deepEqual(areaBetween({ x: 150, y: 280 }, { x: 100, y: 200 }, panel), area);
  assert.deepEqual(areaBetween({ x: 650, y: 700 }, { x: 900, y: -50 }, panel), { x: 650, y: 0, width: 50, height: 700 });
});

test('a tiny drag is no area', () => {
  assert.equal(areaBetween({ x: 10, y: 10 }, { x: 13, y: 12 }, panel), undefined);
});

test('an area is enlarged until its longer side fills the panel', () => {
  assert.equal(enlargement({ x: 0, y: 0, width: 350, height: 100 }, panel), 2);
  assert.equal(enlargement({ x: 0, y: 0, width: 10, height: 400 }, panel), 2);
});
