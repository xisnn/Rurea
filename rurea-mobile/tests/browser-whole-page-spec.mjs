import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import {pathToFileURL} from 'node:url';
import {loadPage, skipWithoutBrowser as skip} from './support/real-browser.mjs';

// "There is no such button on the page" is true only when all of the page was read. Found on a phone: a page of one line
// had been read to its end, and the answer was taken back all the same.
const script = fs.readFileSync(path.join(import.meta.dirname, '../android/app/src/main/assets/rurea-browser.js'), 'utf8');
const far = '<div style="height:5000px">长页面</div>';
const cases = {
  'one short page': ['<h2>搜索结果</h2><p>绣球 · 一束 68 元</p><form><input name="q"><button>搜</button></form>', []],
  'an icon is no content': ['<p>绣球</p><svg width="24" height="24"></svg><img width="24" height="24" alt="">', []],
  'what nobody can see does not count': ['<p>绣球</p><nav hidden>更多</nav><iframe hidden></iframe>', []],
  'more further down': [far, ['further down']],
  'the same page at its end': [far, [], 'end'],
  'a box in the page that goes on': ['<div style="height:90vh;overflow:auto"><p style="height:3000px">绣球</p></div>', ['further down']],
  'a closed section': ['<h2 role="button" aria-expanded="false">外部链接</h2><p hidden>深蓝色的灯</p>', ['folded section']],
  'closed details that are read all the same': ['<details><summary>更多</summary><p>深蓝色的灯</p></details>', []],
  'closed details of an older browser': ['<details><summary>更多</summary><p style="display:none">深蓝色的灯</p></details>', ['folded section']],
  'an open section': ['<h2 role="button" aria-expanded="true">外部链接</h2><details open><summary>更多</summary><p>深蓝色的灯</p></details>', []],
  'a search box with suggestions': ['<p>绣球</p><input type="search" aria-expanded="false">', []],
  'a menu': ['<nav>首页 店员电话</nav><p>绣球</p>', ['menu']],
  'a footer': ['<p>绣球</p><footer>退款说明</footer>', ['footer']],
  'only the main part was read': ['<div>公告：周三休息</div><main>绣球</main>', ['beside the main part']],
  'a frame': ['<p>绣球</p><iframe width="300" height="200"></iframe>', ['frame']],
  'a picture may hold words': ['<p>绣球</p><img width="300" height="200" alt="价目表" src="data:image/svg+xml,<svg xmlns=%22http://www.w3.org/2000/svg%22/>">', ['picture']],
  'an element that keeps its content to itself': ['<p>绣球</p><shop-card style="display:block;height:80px"></shop-card>', ['other']],
  'more words than are read': [`<div style="height:100px;overflow:hidden">${'花'.repeat(210000)}</div>`, ['more than can be listed']],
  'more buttons than are read': [`<div style="height:100px;overflow:hidden">${'<button>a</button>'.repeat(1510)}</div>`, ['more than can be listed']],
};

test('a page says by itself what of it was not read', {skip}, async () => {
  const folder = fs.mkdtempSync(path.join(os.tmpdir(), 'rurea-whole-'));
  try {
    const file = path.join(folder, 'page.html');
    fs.writeFileSync(file, `<!doctype html><meta charset="utf-8"><body><script>
const run = ${script};
const seen = ${JSON.stringify(Object.values(cases))}.map(([html, , place]) => {
  document.body.innerHTML = html;
  scrollTo(0, place ? document.documentElement.scrollHeight : 0);
  return run('k', {op: 'page', forModel: true}).unread;
});
document.body.innerHTML = '';
document.body.append(Object.assign(document.createElement('pre'), {textContent: 'OUT' + JSON.stringify(seen) + 'END'}));
</script>`);
    const seen = JSON.parse((await loadPage(pathToFileURL(file).href)).match(/>OUT([^<]*?)END</)[1]);
    Object.entries(cases).forEach(([name, [, unread]], i) => assert.deepEqual(seen[i], unread, name));
  } finally {
    fs.rmSync(folder, {recursive: true, force: true});
  }
});
