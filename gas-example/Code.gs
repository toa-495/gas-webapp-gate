/**
 * Example adapter for an existing GAS web app.
 * Set script property GAS_GATE_SECRET to a long random secret.
 * Deploy as a web app, execute as yourself, access "Anyone".
 * Never dispatch to global functions dynamically; expose only intentional functions.
 */
function doPost(e) {
  try {
    const req = JSON.parse(e.postData.contents);
    const secret = PropertiesService.getScriptProperties().getProperty('GAS_GATE_SECRET');
    if (!secret || typeof req.secret !== 'string' || !sameSecret_(secret, req.secret)) {
      return json_({ok: false, error: 'Unauthorized'});
    }
    if (req.action === 'getHtml') {
      return json_({ok: true, html: HtmlService.createTemplateFromFile('Index').evaluate().getContent()});
    }
    if (req.action === 'call') {
      const allowed = Object.create(null);
      allowed.echo = echo;
      allowed.now = now;
      // allowed.myExistingFunction = myExistingFunction;
      if (!Array.isArray(req.args) || typeof req.fn !== 'string' ||
          !Object.prototype.hasOwnProperty.call(allowed, req.fn)) {
        return json_({ok: false, error: 'Function not allowed'});
      }
      const value = allowed[req.fn].apply(null, req.args);
      return json_({ok: true, result: value === undefined ? null : value});
    }
    return json_({ok: false, error: 'Unknown action'});
  } catch (_) {
    // Do not leak execution details, secret values, or stack traces.
    return json_({ok: false, error: 'Server error'});
  }
}

function sameSecret_(a, b) {
  const x = Utilities.computeDigest(Utilities.DigestAlgorithm.SHA_256, a, Utilities.Charset.UTF_8);
  const y = Utilities.computeDigest(Utilities.DigestAlgorithm.SHA_256, b, Utilities.Charset.UTF_8);
  let diff = 0;
  for (let i = 0; i < x.length; i++) diff |= x[i] ^ y[i];
  return diff === 0;
}
function json_(value) {
  return ContentService.createTextOutput(JSON.stringify(value)).setMimeType(ContentService.MimeType.JSON);
}
function echo(value) { return value; }
function now() { return new Date().toISOString(); }
