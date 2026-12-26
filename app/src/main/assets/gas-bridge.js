(() => {
  "use strict";
  const page = "__PAGE_NONCE__";
  const pending = new Map();
  let seq = 0;
  const asError = e => e instanceof Error ? e : new Error(String(e));
  const invoke = (handler, value, userObject) => {
    if (typeof handler === "function") handler(value, userObject);
  };
  const fail = (entry, error) => {
    if (entry.failure) invoke(entry.failure, asError(error), entry.userObject);
    else console.error("GAS request failed:", asError(error).message);
  };
  function runner(success = null, failure = null, userObject = undefined) {
    return new Proxy(Object.create(null), {
      get(_target, name) {
        if (name === "withSuccessHandler") return fn => runner(fn, failure, userObject);
        if (name === "withFailureHandler") return fn => runner(success, fn, userObject);
        if (name === "withUserObject") return obj => runner(success, failure, obj);
        if (typeof name !== "string" || name === "then" || name === "toJSON") return undefined;
        return (...args) => {
          const id = page + ":" + (++seq);
          const entry = { success, failure, userObject };
          try {
            const serialized = JSON.stringify(args);
            pending.set(id, entry);
            AndroidGas.callGasFunction(id, name, serialized);
          } catch (e) {
            pending.delete(id);
            fail(entry, e);
          }
        };
      }
    });
  }
  window.__gasGateReceive = (id, b64) => {
    const entry = pending.get(id);
    if (!entry) return;
    pending.delete(id);
    let json;
    try {
      const bytes = Uint8Array.from(atob(b64), c => c.charCodeAt(0));
      json = JSON.parse(new TextDecoder("utf-8", { fatal: true }).decode(bytes));
    } catch (e) {
      fail(entry, e);
      return;
    }
    if (json.ok === true) invoke(entry.success, json.result, entry.userObject);
    else fail(entry, new Error(typeof json.error === "string" ? json.error : "GAS通信エラー"));
  };
  window.google = window.google || {};
  window.google.script = window.google.script || {};
  window.google.script.run = runner();
})();
