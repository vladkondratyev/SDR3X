import test from 'node:test';
import assert from 'node:assert/strict';
import { lanMerge, lanRead, lanTouch } from '../www/core.js';
const k = 's:https://sdr.example.org/', a = ['DEMO', '', ''], b = ['DEMO 2', 'kiwi', '1'], m = x => new Map([[k, x]]);
test('обмен: отметки времени', () => {
  const first = lanTouch(m(a), null, 1000); assert.equal(first.get(k).t, 1);
  assert.deepEqual(lanTouch(m([...a]), first, 2000), first);
  const gone = lanTouch(new Map(), first, 4000); assert.deepEqual(gone.get(k), { k, t: 4000, v: null });
  assert.equal(lanMerge(first, [...gone.values()]).get(k).v, null);
  assert.deepEqual(lanMerge(gone, [{ k, t: 5000, v: b }]).get(k).v, b);
  assert.equal(lanTouch(m(b), m({ k, t: 9000, v: a }), 10).get(k).t, 9001);
  assert.equal(lanTouch(new Map(), gone, 4000 + 200 * 24 * 3600e3).size, 0);
});
test('обмен: порядок сторон не важен', () => {
  const x = { k, t: 7, v: a }, y = { k, t: 7, v: b }, z = { k, t: 7, v: null };
  assert.deepEqual(lanMerge(m(x), [y]).get(k).v, lanMerge(m(y), [x]).get(k).v); assert.deepEqual(lanMerge(m(z), [x]).get(k).v, a);
});
test('обмен: чужой мусор не берём', () => {
  const good = { k: 'b:145500000', t: 5, v: ['DEMO', 'nfm'] };
  assert.deepEqual(lanRead([null, 1, {}, { k: 's:javascript:1', t: 5, v: a }, { k: 'b:-5', t: 5, v: ['x'] }, { ...good, t: 0 }, { ...good, v: [' '] }, { k: 'b:145500000', t: 5 }, { k: 'z:1', t: 5, v: null }, good]), [good]);
  assert.deepEqual(lanRead('x'), []);
});
