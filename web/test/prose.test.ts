import assert from 'node:assert/strict';
import { test } from 'node:test';
import { partsOf, piecesOf, plain } from '../src/prose';

const kinds = (text: string) => piecesOf(text).map(({ kind, text }) => [kind, text]);

test('code and emphasis in an explanation are told apart from its words', () => {
  assert.deepEqual(kinds('Calls `Port.send()` and **always** waits.'), [
    ['text', 'Calls '], ['code', 'Port.send()'], ['text', ' and '], ['strong', 'always'], ['text', ' waits.'],
  ]);
  assert.deepEqual(kinds('`a ** b` is *not* bold'), [['code', 'a ** b'], ['text', ' is '], ['em', 'not'], ['text', ' bold']]);
  assert.equal(plain('Reads `a` and **b**.'), 'Reads a and b.');
});

test('what is not Markdown stays as it was written', () => {
  for (const text of ['Cut off in `Port.se…', 'Takes 2 * 3 * 4.', 'Reads src/**/*.java files.', 'Sets max_length_ok.', '<b>Not HTML</b>']) assert.deepEqual(kinds(text), [['text', text]]);
});

test('the name in a signature stands out, and nothing of it is lost', () => {
  assert.deepEqual(partsOf('Order.total: Money'), ['Order.', 'total', ': Money']);
  assert.deepEqual(partsOf('create(OrderRequest): Order'), ['', 'create', '(OrderRequest): Order']);
  for (const whole of ['GET /v1.0/books', 'operator fun', '`a name in quotes`()']) assert.deepEqual(partsOf(whole), ['', whole, '']);
});
