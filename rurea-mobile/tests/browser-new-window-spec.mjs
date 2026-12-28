import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import http from 'node:http';
import path from 'node:path';
import {loadPage, skipWithoutBrowser as skip} from './support/real-browser.mjs';

const script = fs.readFileSync(path.join(import.meta.dirname, '../android/app/src/main/assets/rurea-browser.js'), 'utf8');

// Each page has one control with the id "it". GO is an address that tells the server it was opened.
const opensHere = {
  'plain link': '<a id="it" href="GO">读</a>',
  'link to a new window': '<a id="it" href="GO" target="_blank" rel="noopener">读</a>',
  'link to a named window': '<a id="it" href="GO" target="shop">读</a>',
  'every link of the page goes to a new window': '<base target="_blank"><a id="it" href="GO">读</a>',
  'button inside such a link': '<a href="GO" target="_blank"><span id="it" role="button">读</span></a>',
  'script opens a window': `<button id="it" onclick="window.open('GO', '_blank', 'noopener')">读</button>`,
  'script opens a window and sends it on': `<button id="it" onclick="const w = window.open('', 'later'); w.location.href = 'GO'">读</button>`,
  'form answers in a new window': '<form action="GO" method="post" target="_blank"><button id="it">查</button></form>',
  'button sends its form to a new window': '<form action="GO" method="post"><button id="it" formtarget="_blank">查</button></form>',
};
const locked = "<script>Object.defineProperty(window, 'open', {value: () => null, writable: false})</script>";
opensHere['page that locked window.open'] = locked + '<a id="it" href="GO" target="_blank">读</a>';
const staysPut = {
  'link into a frame of the page': ['<iframe name="side"></iframe><a id="it" href="GO" target="side">读</a>', true],
  'page handles the click itself': ['<a id="it" href="GO" target="_blank" onclick="event.preventDefault()">读</a>', false],
  'script asks to run code': [`<button id="it" onclick="window.open('javascript:void fetch(&quot;GO&quot;)')">读</button>`, false],
};
const cases = [...Object.entries(opensHere), ...Object.entries(staysPut).map(([name, [html]]) => [name, html])];

/** Serves the pages in frames of one page and reports which addresses each of them really opened. */
async function clickAll() {
  const seen = cases.map(() => ({opened: [], stayed: false, answer: null, tidy: null}));
  let release;
  const settled = new Promise(resolve => { release = resolve; });
  // A busy computer may take seconds, so the end is when every page has shown its result, not a fixed time.
  const finished = ({opened, stayed, answer}, i) => {
    const [name] = cases[i], leaves = name in opensHere;
    return answer && (leaves || stayed) && (opened.length > 0 || !leaves && !staysPut[name][1]);
  };
  const server = http.createServer((request, response) => {
    const url = new URL(request.url, 'http://127.0.0.1'), n = Number(url.searchParams.get('n'));
    const send = (body, type = 'text/html; charset=utf-8') => {
      response.setHeader('content-type', type);
      response.end(body);
      if (seen.every(finished)) release();
    };
    if (url.pathname === '/') {
      send(`<!doctype html>${cases.map((_, i) => `<iframe src="/case?n=${i}"></iframe>`).join('')}<img src="/hold?n=0">`);
    } else if (url.pathname === '/case') {
      send(`<!doctype html><meta charset="utf-8"><body>${cases[n][1].replaceAll('GO', `/opened?n=${n}`)}<script>
const run = ${script};
const it = document.getElementById('it'), native = window.open, before = document.body.innerHTML;
const page = run('k', {op: 'page'}), at = [...document.querySelectorAll('a[href],button,[role="button"]')].indexOf(it);
const control = page.controls[at];
setTimeout(() => fetch('/stayed?n=${n}'), 1200);
const answer = run('k', {op: 'click', url: page.url, documentId: page.documentId, ref: control.ref, identity: control});
navigator.sendBeacon('/clicked?n=${n}&answer=' + encodeURIComponent(JSON.stringify(answer)) + '&tidy=' + (before === document.body.innerHTML && window.open === native));
</script>`);
    } else if (url.pathname === '/opened') {
      seen[n].opened.push(request.headers['sec-fetch-dest']);
      send('<!doctype html>opened');
    } else if (url.pathname === '/hold') {
      settled.then(() => send('', 'image/png'));
    } else {
      if (url.pathname === '/clicked') Object.assign(seen[n], {answer: url.searchParams.get('answer'), tidy: url.searchParams.get('tidy') === 'true'});
      if (url.pathname === '/stayed') seen[n].stayed = true;
      send('');
    }
  });
  await new Promise(resolve => server.listen(0, '127.0.0.1', resolve));
  const timer = setTimeout(release, 30_000);
  try {
    await loadPage(`http://127.0.0.1:${server.address().port}/`);
  } finally {
    clearTimeout(timer);
    server.closeAllConnections();
    server.close();
  }
  return seen;
}

test('a link that wants a new window opens in the same tab, as it does for a tap', {skip}, async () => {
  const seen = await clickAll();
  cases.forEach(([name], i) => {
    const {opened, stayed, answer, tidy} = seen[i];
    assert.equal(answer, '{"ok":true}', name);
    assert.ok(tidy, `${name}: the click left something changed in the page`);
    // The browser itself says where an address was opened: a new window would be a "document".
    if (name in opensHere) assert.deepEqual(opened, ['iframe'], name);
    else assert.deepEqual({opened, stayed}, {opened: staysPut[name][1] ? ['iframe'] : [], stayed: true}, name);
  });
});
