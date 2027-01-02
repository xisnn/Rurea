import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import {pathToFileURL} from 'node:url';
import {loadPage, skipWithoutBrowser as skip} from './support/real-browser.mjs';

// Found on a phone: a scroll only answered "ok". She scrolled on after the end of the page and read all of it again each time.
const script = fs.readFileSync(path.join(import.meta.dirname, '../android/app/src/main/assets/rurea-browser.js'), 'utf8');
const rows = '<p style="height:900px">花</p>'.repeat(3);
const boxed = '<header>青山花艺</header><div id="box" style="height:90vh;overflow:auto">' + rows + '</div>';
// A page, what is done with it, and what the last of these answers. The screen of the test browser is smaller than 900 points.
const cases = {
  'a page that fits': ['<p>花</p>', ['read', 'down'], {atEnd: true, screensBelow: 0, newText: false, whole: true}],
  'on the way down': [rows, ['read', 'down'], {atEnd: false, newText: false}],
  'at the end': [rows, ['read', ...Array(9).fill('down')], {atEnd: true, screensBelow: 0, newText: false, whole: true}],
  'never read': [rows, Array(9).fill('down'), {atEnd: true, newText: true}],
  'more came at the end': [rows, ['read', ...Array(9).fill('down'), 'more', 'place'], {atEnd: false, newText: true, grew: true}],
  'unread, but nothing came since': [rows, [...Array(9).fill('down'), 'place'], {atEnd: true, newText: true, grew: false}],
  'unread, and more came since': [rows, [...Array(9).fill('down'), 'more', 'place'], {atEnd: false, newText: true, grew: true}],
  'looking does not scroll': [rows, ['read', 'place'], {atEnd: false, moved: false}],
  'two screens in one step': [rows, ['read', 'down', 'up', 'two'], {moved: true, screens: 2}],
  'a picture that came late is nothing to read': ['<p>花</p><a href="/a"><img width="20" height="20"></a>' + rows, ['read', 'picture', 'down'], {newText: false}],
  'a button back to the top is nothing to read': [rows, ['read', 'top', 'down'], {newText: false}],
  'a new link is': ['<p>花</p><a href="/a">一</a>' + rows, ['read', 'link', 'down'], {newText: true}],
  'up again': [rows, ['read', 'down', 'up'], {atEnd: false, moved: false}],
  'a page that glides': ['<style>html{scroll-behavior:smooth}</style>' + rows, ['read', 'down'], {moved: true}],
  'a menu is never read, so not whole': ['<nav>首页</nav><p>花</p>', ['read', 'down'], {atEnd: true, newText: false, whole: undefined}],
  'a box in the page that moves': [boxed, ['read', 'down'], {atEnd: false, boxMoved: true}],
  'the end of that box': [boxed, ['read', ...Array(9).fill('down')], {atEnd: true, newText: false, whole: true}],
  'a small box is no page': ['<div id="box" style="height:60px;overflow:auto">' + rows + '</div>', ['read', 'down'], {atEnd: true, boxMoved: false}],
  'a body that moves in a page that stands': ['<style>html{overflow:hidden;height:100%}body{overflow:auto;height:100%;margin:0}</style>' + rows,
    ['read', ...Array(9).fill('down')], {atEnd: true, whole: true, bodyMoved: true}],
  'a body whose page moves for it': ['<style>html{height:100%}body{overflow:auto;height:100%;margin:0}</style>' + rows,
    ['read', ...Array(9).fill('down')], {atEnd: true, whole: true, moved: true}],
};

test('a scroll tells where the page is and whether anything is new', {skip}, async () => {
  const folder = fs.mkdtempSync(path.join(os.tmpdir(), 'rurea-scroll-'));
  try {
    const file = path.join(folder, 'page.html');
    fs.writeFileSync(file, `<!doctype html><meta charset="utf-8"><body><script>
const run = ${script};
const seen = ${JSON.stringify(Object.values(cases))}.map(([html, steps], i) => {
  document.body.innerHTML = html;
  scrollTo({top: 0, behavior: 'instant'}); document.body.scrollTop = 0;
  const key = 'k' + i;
  let page = run(key, {op: 'page'}), answer = {};
  for (const step of steps) {
    if (step === 'read') page = run(key, {op: 'page', forModel: true});
    else if (step === 'picture') document.querySelector('img').alt = '牡丹';
    else if (step === 'top') document.body.insertAdjacentHTML('beforeend', '<a href="#" role="button" aria-label="回到顶部" style="position:fixed;bottom:0"><svg width="20" height="20"></svg></a>');
    else if (step === 'link') document.querySelector('a').insertAdjacentHTML('afterend', '<a href="/b"><svg width="20" height="20"></svg></a>');
    else if (step === 'more') document.body.insertAdjacentHTML('beforeend', '<p style="height:900px">又来了一行</p>');
    else answer = run(key, {op: step === 'place' ? 'place' : 'scroll', up: step === 'up', screens: step === 'two' ? 2 : undefined, url: location.href, documentId: page.documentId});
  }
  return {...answer, screens: Math.round(scrollY / innerHeight), moved: scrollY > 0, boxMoved: (document.getElementById('box')?.scrollTop || 0) > 0, bodyMoved: document.body !== document.scrollingElement && document.body.scrollTop > 0};
});
document.body.innerHTML = '';
document.body.append(Object.assign(document.createElement('pre'), {textContent: 'OUT' + JSON.stringify(seen) + 'END'}));
</script>`);
    const seen = JSON.parse((await loadPage(pathToFileURL(file).href)).match(/>OUT([^<]*?)END</)[1]);
    Object.entries(cases).forEach(([name, [, , wanted]], i) => {
      assert.equal(seen[i].ok, true, name + ' ' + JSON.stringify(seen[i]));
      for (const [key, value] of Object.entries(wanted)) assert.equal(seen[i][key], value, `${name}: ${key} ${JSON.stringify(seen[i])}`);
    });
  } finally {
    fs.rmSync(folder, {recursive: true, force: true});
  }
});
