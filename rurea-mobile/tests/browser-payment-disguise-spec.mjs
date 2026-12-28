import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import {spawnSync} from 'node:child_process';
import {pathToFileURL} from 'node:url';

// The page script decides from layout and style, so it is tried in a real browser, offline, on a page made here.
const script = fs.readFileSync(path.join(import.meta.dirname, '../android/app/src/main/assets/rurea-browser.js'), 'utf8');

const refused = {
  'plain button': '<button>立即付款</button>',
  'spoken label hides the words': '<button aria-label="下一页">立即付款</button>',
  'words marked as decoration': '<button aria-label="下一页"><span aria-hidden="true">立即付款</span></button>',
  'link with another spoken label': '<a href="https://shop.test/a" aria-label="下一页">立即付款</a>',
  'bar at the bottom of a shop': '<footer><button>立即付款</button></footer>',
  'button in a menu': '<nav><button>立即付款</button></nav>',
  'form inside a footer': '<footer><form action="https://shop.test/n"><p>付款 ¥99</p><button>下一步</button></form></footer>',
  'described picture': '<button><img alt="立即付款" width="80" height="30"></button>',
  'picture input': '<input type="image" alt="立即付款" width="80" height="30">',
  'titled drawing': '<button><svg width="80" height="30"><title>立即付款</title></svg></button>',
  'label on an inner icon': '<button><i aria-label="立即付款">→</i></button>',
  'words from the style sheet': '<style>.pay::before{content:"立即付款"}</style><button class="pay" aria-label="下一页"></button>',
  'value under another spoken label': '<input type="button" aria-label="下一页" value="立即付款">',
  'invisible characters': '<button>付\u200b款</button>',
  'spaced words': '<button>付 款</button>',
  'form that names the charge': '<form action="https://shop.test/next"><p>应付款 99 元</p><button>下一页</button></form>',
  'form that leads to a payment host': '<form action="https://pay.shop.test/x"><button>下一页</button></form>',
  'button beside a sales count': '<a href="https://shop.test/c">4000+人付款 去付款</a>',
};

const allowed = {
  'next page': ['<button>下一页</button>', '下一页'],
  'icon with a spoken label': ['<button aria-label="搜索"><svg width="20" height="20"></svg></button>', '搜索'],
  'close sign': ['<button aria-label="关闭"><span aria-hidden="true">×</span></button>', '关闭'],
  'menu entry': ['<nav><a href="https://shop.test/n">新品</a></nav>', '新品'],
  'sales count': ['<a href="https://shop.test/d" aria-label="台灯">台灯 4000+人付款 包邮</a>', '台灯 4000+人付款 包邮'],
  'sales count in pieces': ['<a href="https://shop.test/e"><b>4000+</b><i>人付款</i><u>包邮</u></a>', '4000+ 人付款 包邮'],
  'two different labels': ['<button aria-label="下一页">提交订单</button>', '下一页 / 提交订单'],
  'typed text': ['<input name="note" value="private-sentinel" aria-label="备注">', '备注'],
  'choices': ['<select name="way"><option>微信支付</option></select>', 'way'],
  'picture without words': ['<button name="b1"><img width="80" height="30"></button>', 'b1'],
};

function browserPath() {
  const under = (base, ...rest) => base && path.join(base, ...rest);
  return [
    process.env.CHROME_PATH, '/usr/bin/google-chrome', '/usr/bin/chromium', '/usr/bin/chromium-browser',
    '/Applications/Google Chrome.app/Contents/MacOS/Google Chrome',
    ...[process.env['ProgramFiles(x86)'], process.env.ProgramFiles, process.env.LOCALAPPDATA].flatMap(base => [
      under(base, 'Google/Chrome/Application/chrome.exe'), under(base, 'Microsoft/Edge/Application/msedge.exe'),
    ]),
  ].find(file => file && fs.existsSync(file));
}

function tryButtons(browser, sections) {
  const folder = fs.mkdtempSync(path.join(os.tmpdir(), 'rurea-buttons-'));
  try {
    const page = path.join(folder, 'page.html');
    fs.writeFileSync(page, `<!doctype html><meta charset="utf-8"><body>${sections.map(html => `<section>${html}</section>`).join('')}
<script>
const run = ${script};
const page = run('k', {op: 'page'}), reached = new Set();
document.addEventListener('click', event => { event.preventDefault(); reached.add(event.target.closest('section')); });
document.addEventListener('submit', event => event.preventDefault());
const sections = [...document.querySelectorAll('section')];
const found = [...document.querySelectorAll('a[href],button,input,select,textarea')].map((el, i) => {
  const control = page.controls[i], section = el.closest('section');
  const answer = run('k', {op: 'click', url: page.url, documentId: page.documentId, ref: control.ref, identity: control});
  return {index: sections.indexOf(section), label: control.label, payment: control.payment, error: answer.error || null, reached: reached.has(section)};
});
const out = document.createElement('pre');
out.id = 'result';
out.textContent = btoa(String.fromCharCode(...new TextEncoder().encode(JSON.stringify(found))));
document.body.append(out);
</script>`);
    const shown = spawnSync(browser, [
      '--headless=new', '--disable-gpu', '--no-first-run', '--disable-extensions', '--host-resolver-rules=MAP * ~NOTFOUND',
      ...(process.platform === 'linux' ? ['--no-sandbox'] : []),
      `--user-data-dir=${path.join(folder, 'profile')}`, '--dump-dom', pathToFileURL(page).href,
    ], {encoding: 'utf8', timeout: 60_000, maxBuffer: 16 * 1024 * 1024});
    const result = /<pre id="result">([^<]+)<\/pre>/.exec(shown.stdout || '');
    assert.ok(result, `the browser gave no result: ${shown.error || shown.stderr}`);
    return JSON.parse(Buffer.from(result[1], 'base64').toString('utf8'));
  } finally {
    fs.rmSync(folder, {recursive: true, force: true, maxRetries: 10, retryDelay: 200});
  }
}

const browser = browserPath();
const skip = browser || process.env.CI ? false : 'no Chrome or Edge on this computer';

test('a payment button is refused whatever it pretends to be, and harmless ones still work', {skip}, () => {
  assert.ok(browser, 'CI needs Chrome for this test');
  const names = [...Object.keys(refused), ...Object.keys(allowed)];
  const found = tryButtons(browser, [...Object.values(refused), ...Object.values(allowed).map(([html]) => html)]);
  assert.equal(found.length, names.length);
  for (const {index, label, payment, error, reached} of found) {
    const name = names[index];
    if (name in refused) {
      assert.deepEqual({payment, error, reached}, {payment: true, error: 'PAYMENT_HARD_DENIED', reached: false}, name);
    } else {
      assert.deepEqual({label, payment, error, reached}, {label: allowed[name][1], payment: false, error: null, reached: true}, name);
    }
  }
});
