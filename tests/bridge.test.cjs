const test = require('node:test');
const assert = require('node:assert/strict');
const vm = require('node:vm');
const fs = require('node:fs');
const source = fs.readFileSync('app/src/main/assets/gas-bridge.js', 'utf8').replace('__PAGE_NONCE__', 'test-page');

function fixture(native = null) {
  const requests = [];
  const context = { console, TextDecoder, atob, Uint8Array, window: {},
    AndroidGas: { callGasFunction: native || ((id, name, args) => requests.push({ id, name, args: JSON.parse(args) })) } };
  vm.createContext(context);
  vm.runInContext(source, context);
  function respond(index, result) {
    context.window.__gasGateReceive(requests[index].id, Buffer.from(JSON.stringify(result), 'utf8').toString('base64'));
  }
  return { run: context.window.google.script.run, requests, respond };
}

test('UTF-8/JSON round trip, null, number, boolean and escaping', () => {
  const { run, requests, respond } = fixture();
  const actual = [];
  const values = ['こんにちは 🐯 "quote" \\ slash\n改行', { a: [null, true, 42] }, null, false, 0];
  for (const value of values) run.withSuccessHandler(v => actual.push(v)).example(value);
  for (let i = 0; i < values.length; i++) respond(i, { ok: true, result: values[i] });
  assert.deepEqual(requests.map(r => r.args[0]), values);
  assert.deepEqual(JSON.parse(JSON.stringify(actual)), values);
});
test('runners are immutable; out-of-order replies route to the correct handler', () => {
  const { run, requests, respond } = fixture();
  const actual = [];
  const r = run.withFailureHandler(e => actual.push(e.message));
  r.withSuccessHandler(v => actual.push('A:' + v)).alpha();
  r.withSuccessHandler(v => actual.push('B:' + v)).beta();
  r.gamma();
  respond(1, { ok: true, result: 2 });
  respond(0, { ok: true, result: 1 });
  respond(2, { ok: false, error: 'エラー' });
  respond(1, { ok: true, result: 3 });
  assert.deepEqual(actual, ['B:2', 'A:1', 'エラー']);
  assert.equal(new Set(requests.map(r => r.id)).size, 3);
});
test('native errors and user objects reach failure callback', () => {
  const { run } = fixture(() => { throw new Error('offline'); });
  let actual;
  run.withUserObject('context').withFailureHandler((e, object) => actual = [e.message, object]).go();
  assert.deepEqual(actual, ['Error: offline', 'context']);
});
test('invalid reply triggers a single failure callback', () => {
  const { run, respond } = fixture();
  let fails = 0;
  run.withFailureHandler(() => fails++).call();
  respond(0, { ok: false, error: 'bad' });
  respond(0, { ok: false, error: 'duplicate' });
  assert.equal(fails, 1);
});
