import assert from 'node:assert/strict';
import test from 'node:test';
import { createReadPool } from '../src/data/readPool.ts';

test('shared first pages turn five overlapping reads of two statuses into two requests', async () => {
  const request = createReadPool(() => 0);
  let calls = 0;
  const load = async () => ++calls;
  const paths = ['ONGOING', 'OCCURRED'];
  await Promise.all(Array.from({ length: 5 }, () =>
    Promise.all(paths.map(path => request(1, path, load)))));
  assert.equal(calls, 2);
  await request(1, 'ONGOING', load);
  assert.equal(calls, 2);
  await request(1, 'ONGOING', load, true);
  assert.equal(calls, 3);
});

test('automatic reads cool down after 503 and recover at the boundary', async () => {
  let time = 0;
  let calls = 0;
  const request = createReadPool(() => time);
  const load = async () => {
    if (++calls === 1) throw new Error('503');
    return [];
  };
  await assert.rejects(request(1, 'warning', load), /503/);
  time = 19_999;
  await assert.rejects(request(1, 'warning', load), /503/);
  assert.equal(calls, 1);
  time = 20_000;
  assert.deepEqual(await request(1, 'warning', load), []);
  assert.equal(calls, 2);
});

test('an older request cannot refill another account or filter cache', async () => {
  const request = createReadPool(() => 0);
  let finish;
  const old = request(1, 'area-A', () => new Promise(resolve => { finish = resolve; }));
  await Promise.resolve();
  assert.equal(await request(2, 'area-B', async () => 'new area'), 'new area');
  assert.equal(await request(2, 'area-A', async () => 'new account'), 'new account');
  finish('old account');
  assert.equal(await old, 'old account');
  assert.equal(await request(2, 'area-A', async () => assert.fail()), 'new account');
});
