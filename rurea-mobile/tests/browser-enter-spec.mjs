import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import {pathToFileURL} from 'node:url';
import {loadPage, skipWithoutBrowser as skip} from './support/real-browser.mjs';

// Enter in Rurea's own browser. Without it the model put the address of the results together by itself.
const script = fs.readFileSync(path.join(import.meta.dirname, '../android/app/src/main/assets/rurea-browser.js'), 'utf8');

// [html, is it a search box, what comes back, what the page got]. The field has the id "it".
const cases = {
  'search form without a button': ['<form action="found"><input id="it" type="search" name="q" placeholder="搜索花名"></form>', true, 'form submitted', 'submit 绣球'],
  'search form with a button': ['<form action="found"><input id="it" name="q" aria-label="搜索"><button>搜</button></form>', true, 'form submitted', 'click,submit 绣球'],
  'search form that opens a new window': ['<form action="found" target="_blank"><input id="it" name="q" placeholder="Search"></form>', true, 'form submitted', 'submit 绣球'],
  'several lines but marked as search': ['<form role="search" action="found"><textarea id="it" name="q" aria-label="搜索"></textarea></form>', true, 'form submitted', 'submit 绣球'],
  'the page listens itself': ['<input id="it" placeholder="搜索" onkeydown="if (event.key === \'Enter\' && event.keyCode === 13) { event.preventDefault(); got.push(\'key \' + this.value); }">', true, 'taken by the page', 'key 绣球'],
  'nobody listens': ['<input id="it" placeholder="搜索">', true, 'pressed, nothing seen yet', ''],
  'chat field': ['<form action="sent"><input id="it" name="t" placeholder="发消息"></form>', false, 'form submitted', 'submit 绣球'],
  'chat that calls itself a search': ['<form role="search" action="sent"><input id="it" name="t" placeholder="发送消息给店员"></form>', false, 'form submitted', 'submit 绣球'],
  'search box of a form that posts': ['<form action="sent" method="post"><input id="it" name="q" placeholder="搜索"></form>', false, 'form submitted', 'submit 绣球'],
  'search box beside a filled field': ['<form action="sent"><input id="it" name="q" placeholder="搜索"><input name="phone" value="1"><button>查</button></form>', false, 'form submitted', 'click,submit 绣球'],
  'two boxes and no button': ['<form action="sent"><input id="it" name="a" placeholder="姓名"><input name="b"></form>', false, 'pressed, nothing seen yet', ''],
  'button that is switched off': ['<form action="found"><input id="it" type="search" name="q"><button disabled>搜</button></form>', true, 'pressed, nothing seen yet', ''],
  'form that names a charge': ['<form action="found"><p>应付款 99 元</p><input id="it" type="search" name="q"></form>', true, 'PAYMENT_HARD_DENIED', ''],
  'the button pays': ['<form action="found"><input id="it" type="search" name="q"><button aria-label="立即付款">→</button></form>', true, 'PAYMENT_HARD_DENIED', ''],
};

async function press(submit) {
  const folder = fs.mkdtempSync(path.join(os.tmpdir(), 'rurea-enter-'));
  try {
    const page = path.join(folder, 'page.html');
    fs.writeFileSync(page, `<!doctype html><meta charset="utf-8"><body>${Object.values(cases).map(([html]) => `<section>${html.replace('id="it"', 'class="it"')}</section>`).join('')}
<script>
let got = [];
const run = ${script};
document.addEventListener('click', () => got.push('click'));
document.addEventListener('submit', event => { event.preventDefault(); got.push('submit ' + event.target.querySelector('.it').value + (event.target.target === '_blank' ? ' in a new window' : '')); });
const result = [...document.querySelectorAll('.it')].map((el, i) => {
  // As React does it: a setter of its own that notes what the page set, so that only what a person types is news.
  const own = Object.getOwnPropertyDescriptor(Object.getPrototypeOf(el), 'value');
  let noted = el.value, news = false;
  Object.defineProperty(el, 'value', {configurable: true, get() { return own.get.call(this); }, set(value) { noted = value; own.set.call(this, value); }});
  el.addEventListener('input', () => { news = own.get.call(el) !== noted; });
  const before = run('k', {op: 'page'}), all = [...document.querySelectorAll('a[href],button,input,select,textarea')], control = before.controls[all.indexOf(el)];
  got = [];
  const answer = run('k', {op: 'type', url: before.url, documentId: before.documentId, ref: control.ref, identity: control, text: '绣球', submit: ${submit}});
  const stale = run('k', {op: 'type', url: before.url, documentId: before.documentId, ref: control.ref, identity: {...control, filled: true, search: !control.search}, text: 'x', submit: true});
  return {search: control.search === true, label: control.label, answer: answer.error || answer.enter || 'typed', got: got.join(','), value: own.get.call(el), news, stale: stale.error};
});
document.body.innerHTML = '';
document.body.append(Object.assign(document.createElement('pre'), {id: 'out', textContent: 'OUT' + encodeURIComponent(JSON.stringify(result)) + 'END'}));
</script>`);
    const dumped = await loadPage(pathToFileURL(page).href);
    return JSON.parse(decodeURIComponent(dumped.match(/>OUT([^<]*?)END</)[1]));
  } finally {
    fs.rmSync(folder, {recursive: true, force: true});
  }
}

test('Enter does in Rurea\'s browser what it does under a finger', {skip}, async () => {
  const seen = await press(true);
  Object.entries(cases).forEach(([name, [, search, answer, got]], i) => {
    assert.deepEqual({search: seen[i].search, answer: seen[i].answer, got: seen[i].got}, {search, answer, got}, name);
    const refused = answer === 'PAYMENT_HARD_DENIED';
    assert.equal(seen[i].value, refused ? '' : '绣球', `${name}: a refused one types nothing`);
    if (!refused) assert.equal(seen[i].news, true, `${name}: a page built with React notices it`);
    if (!refused) assert.equal(seen[i].stale, 'BROWSER_STALE_CONTROL', `${name}: no longer the box that was judged`);
  });
});

test('typing alone hands nothing over', {skip}, async () => {
  for (const {answer, got, value} of await press(false)) assert.deepEqual({answer, got, value}, {answer: 'typed', got: '', value: '绣球'});
});
