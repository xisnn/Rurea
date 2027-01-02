import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import {pathToFileURL} from 'node:url';
import {loadPage, skipWithoutBrowser as skip} from './support/real-browser.mjs';

// Found on a phone: a long article ended after 16000 characters without a word about it, and the "next" link was never seen.
const script = fs.readFileSync(path.join(import.meta.dirname, '../android/app/src/main/assets/rurea-browser.js'), 'utf8');
const row = i => `<tr><td>第 ${i} 行</td></tr>`;
const long = '<p>' + '浇水看盆土，干了再浇。'.repeat(3000) + '</p>';
const pages = {
  order: '<nav><a href="#m1">首页</a><a href="#m2">分类</a></nav><header><input type="search" placeholder="搜索"><a href="#logo">店名</a></header>' +
    '<main><h1>养花</h1><a href="#top">目录</a><p>水仙喜欢冷。</p><button>收藏</button><p>腊梅先开花。</p><a href="#next">下一篇</a></main>' +
    '<footer><a href="#about">关于</a></footer><div role="dialog"><button>接受</button></div>',
  many: '<nav>' + '<a href="#m">菜单</a> '.repeat(300) + '</nav><p>正文</p><a href="#own">自己的链接</a>',
  long: long + '<a href="#next">下一篇</a>',
  'a word far down is no login page': long + '<p>请先登录</p><input placeholder="评论">',
  'a login page': '<p>请先登录</p><input placeholder="手机号">',
  'longer than is ever read': '<p>' + '花'.repeat(210000) + '</p>',
  table: '<p>价目表</p><table>' + Array.from({length: 85}, (_, i) => row(i)).join('') + '</table>',
};

test('a long page is read to its end, and each control is found with its text', {skip}, async () => {
  const folder = fs.mkdtempSync(path.join(os.tmpdir(), 'rurea-long-'));
  try {
    const file = path.join(folder, 'page.html');
    fs.writeFileSync(file, `<!doctype html><meta charset="utf-8"><body><script>
const run = ${script};
const out = {};
for (const [name, html] of Object.entries(${JSON.stringify(pages)})) {
  document.body.innerHTML = html;
  const some = run('k', {op: 'page'}), all = run('k', {op: 'page', forModel: true});
  out[name] = {before: some.text.length, length: all.text.length, cut: all.textCut, more: all.moreControls, login: all.loginWall, count: all.controls.length, documentId: all.documentId,
    refs: all.controls.slice(0, 2).map(c => c.ref), same: JSON.stringify(some.controls) === JSON.stringify(all.controls.slice(0, 250)), tables: all.tables.map(t => [t.at, t.rows.length, t.rowsLeft]),
    placed: all.controls.slice(0, 12).map((c, i) => [c.label, all.text.slice(0, all.places[i]).trim().slice(-6)])};
}
// Of 1600 buttons 1500 are named, and the last of them can be pressed although it is far beyond the first 250.
document.body.innerHTML = '<button>按</button>'.repeat(1600);
const named = run('k', {op: 'page', forModel: true}), last = named.controls.at(-1), pressed = [];
document.querySelectorAll('button').forEach((el, i) => el.addEventListener('click', () => pressed.push(i)));
const ahead = run('k', {op: 'page', ref: last.ref}), control = ahead.controls.find(c => c.ref === last.ref);
const act = {op: 'click', url: named.url, documentId: named.documentId};
out.far = {named: named.controls.length, more: named.moreControls, listed: ahead.controls.length, answer: run('k', {...act, ref: last.ref, identity: control}), pressed,
  gone: run('k', {...act, ref: 'none-1', identity: control}), payment: (() => {
    document.querySelectorAll('button')[1499].textContent = '立即付款';
    return run('k', {...act, ref: last.ref, identity: run('k', {op: 'page', ref: last.ref}).controls.at(-1)});
  })()};
document.body.innerHTML = '<h2 role="button" aria-expanded="false" onclick="this.nextSibling.hidden=false">更多</h2><p hidden>深蓝色的灯</p><button aria-expanded="true">已展开</button>';
const shut = run('k', {op: 'page', forModel: true}), more = shut.controls[0];
out.folded = {flags: shut.controls.map(c => [c.label, c.folded]), before: shut.text, answer: run('k', {...act, url: shut.url, documentId: shut.documentId, ref: more.ref, identity: more}), after: run('k', {op: 'page', forModel: true}).text};
document.body.innerHTML = '';
document.body.append(Object.assign(document.createElement('pre'), {textContent: 'OUT' + btoa(unescape(encodeURIComponent(JSON.stringify(out)))) + 'END'}));
</script>`);
    const seen = JSON.parse(Buffer.from((await loadPage(pathToFileURL(file).href)).match(/>OUT([^<]*?)END</)[1], 'base64').toString());
    // What stands before each one in the text. Box and dialog first, menu and footer last.
    assert.deepEqual(seen.order.placed, [['搜索', ''], ['目录', '养花'], ['收藏', '水仙喜欢冷。'], ['下一篇', '腊梅先开花。'], ['接受', ''],
      ...['首页', '分类', '店名', '关于'].map(label => [label, '花。 下一篇'])]);
    assert.deepEqual([seen.many.placed[0][0], seen.many.count, seen.many.more], ['自己的链接', 301, 0], 'a big menu comes after the page itself');
    assert.deepEqual([seen.long.before, seen.long.length, seen.long.cut, seen.long.placed[0][0]], [16000, 33004, false, '下一篇']);
    assert.equal(seen['a word far down is no login page'].login, false);
    assert.equal(seen['a login page'].login, true);
    assert.deepEqual([seen['longer than is ever read'].length, seen['longer than is ever read'].cut], [200000, true]);
    assert.deepEqual(seen.table.tables, [[4, 80, 5]]);
    const {far, folded, ...read} = seen;
    assert.deepEqual(folded, {flags: [['更多', true], ['已展开', null]], before: '更多 已展开', answer: {ok: true}, after: '更多 深蓝色的灯 已展开'});
    assert.deepEqual(far, {named: 1500, more: 100, listed: 251, answer: {ok: true}, pressed: [1499], gone: {error: 'BROWSER_STALE_CONTROL'}, payment: {error: 'PAYMENT_HARD_DENIED'}});
    for (const [name, page] of Object.entries(read)) assert.ok(page.same, 'a click finds the same controls: ' + name);
    const [prefix] = seen.order.refs[0].split('-');
    assert.equal(parseInt(prefix, 36), Number(seen.order.documentId.split('-')[0]), 'a ref belongs to one document');
  } finally {
    fs.rmSync(folder, {recursive: true, force: true});
  }
});
