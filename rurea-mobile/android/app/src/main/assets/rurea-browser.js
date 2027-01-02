(function (key, request) {
  'use strict';
  if (!Object.prototype.hasOwnProperty.call(document, key)) Object.defineProperty(document, key, {
    value: { nodes: new WeakMap(), next: 0, documentId: Array.from(crypto.getRandomValues(new Uint32Array(4))).join('-') }
  });
  const registry = document[key];
  const compact = (value, limit = 240) => String(value || '').replace(/\s+/g, ' ').trim().slice(0, limit);
  const visible = el => !el.closest('[hidden],[inert],[aria-hidden="true"]') &&
    el.getClientRects().length > 0 && getComputedStyle(el).visibility === 'visible';
  const excluded = 'input,textarea,select,script,style,template,noscript,[contenteditable],[hidden],[inert],[aria-hidden="true"]';
  // The words, and where each piece of them starts.
  function gather(root, limit) {
    const walker = document.createTreeWalker(root, NodeFilter.SHOW_TEXT), pieces = [];
    let out = '', node;
    while (out.length < limit && (node = walker.nextNode())) {
      const el = node.parentElement;
      // Menus and footers are left out of a page's text, but a button inside one keeps its own words.
      const aside = el && el.closest('nav,footer');
      const words = el && !el.closest(excluded) && !(aside && root.contains(aside)) && visible(el) && compact(node.data, limit - out.length);
      if (!words) continue;
      if (out) out += ' ';
      pieces.push([node, out.length]);
      out += words;
    }
    return {text: out.slice(0, limit), pieces};
  }
  const textOf = (root, limit) => gather(root, limit).text;
  // What the eye meets on a control. Its spoken label may say something else, and the words may be decoration,
  // the description of a picture, or drawn by the style sheet. Never what somebody typed.
  function seenOn(el) {
    if (el.localName === 'input') return compact(['submit','button','reset','image'].includes(el.type) ? el.value + ' ' + el.alt : el.placeholder, 160);
    if (el.localName === 'textarea') return compact(el.placeholder, 160);
    const words = [], range = document.createRange();
    const walker = document.createTreeWalker(el, NodeFilter.SHOW_ELEMENT | NodeFilter.SHOW_TEXT);
    let left = 120, length = 0;
    const add = word => { if (word) { words.push(word); length += word.length; } };
    for (let node = el; node && left-- > 0 && length < 160; node = walker.nextNode()) {
      const text = node.nodeType === Node.TEXT_NODE, holder = text ? node.parentElement : node;
      if (holder.closest('textarea,select,script,style,template,noscript,[contenteditable]')) continue;
      if (text) range.selectNodeContents(node);
      if (!(text ? range : node).getClientRects().length || getComputedStyle(holder).visibility !== 'visible') continue;
      if (text) { add(node.data); continue; }
      if (node !== el) { add(node.getAttribute('aria-label')); add(node.getAttribute('title')); }
      add(node.getAttribute('alt'));
      if (node.localName === 'svg') add(node.querySelector('title')?.textContent);
      for (const part of ['::before', '::after'])
        for (const drawn of getComputedStyle(node, part).content.matchAll(/"((?:[^"\\]|\\.)*)"/g)) add(drawn[1]);
    }
    return compact(words.join(' '), 160);
  }
  const invisible = /[\u200b-\u200f\u2060\ufeff\u00ad]/g;
  const bare = value => String(value || '').normalize('NFKC').replace(invisible, '');
  // Both when they differ: the model and the approval card must not be told only the harmless half.
  function together(spoken, seen) {
    const [a, b] = [spoken, seen].map(value => bare(value).replace(/\s+/g, '').toLowerCase());
    if (a.includes(b) || (b.match(/[\p{L}\p{N}]/gu) || []).length < 2) return spoken;
    return !a || b.includes(a) ? seen : compact(spoken + ' / ' + seen);
  }
  const payment = /\b(pay|checkout|confirm payment|purchase|place order|bank transfer)\b|付款|支付|转账|轉帳|结账|結帳/i;
  // "4000+人付款" says how many people bought it. Same rule as SalesCountText on the phone side.
  const salesCount = /(?<![¥￥$\d.,])\d[\d.,]*\s*[万千wWkK]?\s*\+?\s*人已?付款(?!\p{Script=Han})/gu;
  const charge = value => bare(value).replace(salesCount, ' ');
  const pays = (...parts) => payment.test(parts.map(charge).join(' '));
  // "付 款" on a button is still one word.
  const closed = value => charge(value).replace(/(?<=\p{Script=Han})\s+(?=\p{Script=Han})/gu, '');
  const challenge = /captcha|turnstile|challenges.cloudflare.com|verify (?:that )?you(?: are|'re) (?:a )?human|not a robot|人机校验|人机验证|人機驗證|验证码|驗證碼/i;
  const login = /\blog\s*in\b|\bsign[ -]?in\b|登录|登入/i;
  const typed = el => el.localName === 'textarea' || el.localName === 'input' && ['text','email','url','tel','search','number'].includes(el.type);
  // A box where Enter only looks something up. A form that posts, or that holds other filled boxes, hands over more than a query.
  function searches(el, label) {
    if (!typed(el) || !['text','search','textarea'].includes(el.type) || el.isContentEditable) return false;
    if (/发送|发布|评论|回复|留言|私信|弹幕|\b(?:send|post|reply|comment|message|chat)\b/i.test(label)) return false;
    if (el.type !== 'search' && el.getAttribute('role') !== 'searchbox' && !el.closest('[role="search"],search') &&
      !/搜|查找|检索|検索|\b(?:search|find|look up)\b/i.test(label)) return false;
    return !el.form || el.form.method === 'get' && Array.from(el.form.elements).every(other => other === el || !typed(other) || !other.value);
  }
  // A section that is closed: its words are not in the text, and nothing else on the page says that it holds any. What a closed
  // <details> holds has a place on the page in newer browsers, and then it is read like the rest.
  const folded = el => el.localName === 'summary' ? el.parentElement?.localName === 'details' && !el.parentElement.open &&
      Array.from(el.parentElement.children).every(other => other === el || !other.getClientRects().length) :
    el.getAttribute('aria-expanded') === 'false' && !el.matches('input,select,textarea');
  function describe(el) {
    const kind = el.localName, type = String(el.type || '').toLowerCase();
    const secret = type === 'password' || /password|one-time-code/i.test(el.autocomplete || '');
    const submit = el.hasAttribute('onclick') || kind === 'button' || el.getAttribute('role') === 'button' || ['submit','image','button'].includes(type);
    const seen = secret ? '' : seenOn(el);
    const label = secret ? '' : (together(compact(el.getAttribute('aria-label') ||
      (submit && kind === 'input' ? el.getAttribute('value') : '') ||
      (el.labels && el.labels.length ? textOf(el.labels[0], 160) : '') || textOf(el, 160)), seen) || compact(el.name || el.title)).replace(invisible, '');
    let ref = registry.nodes.get(el);
    // Of another document there must be no ref like it. One number of its name is enough for that, and short.
    if (!ref) { ref = Number(registry.documentId.split('-')[0]).toString(36) + '-' + (++registry.next); registry.nodes.set(el, ref); }
    // Whether a text box holds something, never what. An always empty value read as "nothing was typed".
    const textBox = !secret && typed(el);
    const href = kind === 'a' ? el.href : null;
    const destination = el.form ? (el.hasAttribute('formaction') ? el.formAction : el.form.action) : null;
    return {ref, kind, type, label, name: el.name || '', filled: textBox ? !!el.value : null, isPassword:secret, submit,
      payment:pays(label, seen, closed(label), closed(seen), el.name, el.title, el.getAttribute('aria-label'), submit && destination, submit && el.form && textOf(el.form, 600)), href, destination,
      ...(textBox && searches(el, label) ? {search:true} : {}), ...(folded(el) ? {folded:true} : {})};
  }
  if (!registry.guarded) {
    const guard = event => {
      const el = event.submitter || event.target.closest?.('a,button,input,[role="button"]');
      const form = event.type === 'submit' ? event.target : el?.form;
      const blocked = el && describe(el).payment || form && pays(form.action, textOf(form, 600));
      if (blocked) { event.preventDefault(); event.stopImmediatePropagation(); }
    };
    window.addEventListener('click', guard, true);
    window.addEventListener('submit', guard, true);
    const protectFields = () => {
      if (!document.head) return;
      const css = document.createElement('style');
      css.textContent = 'input[autocomplete~="current-password" i], input[autocomplete~="new-password" i] {-webkit-text-security:disc !important}';
      document.head.appendChild(css);
    };
    if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', protectFields, {once:true});
    else protectFields();
    registry.guarded = true;
  }
  if (request.op === 'guard') return {ok:true};
  // No finger is on the screen, so the browser drops a new window without a word. It opens in this tab, as for a tap.
  function here(el, act) {
    const leaves = name => !!name && !/^_(?:self|parent|top)$/i.test(name) && !document.querySelector('iframe[name="' + CSS.escape(name) + '"],frame[name="' + CSS.escape(name) + '"]');
    const base = document.querySelector('base[target]')?.target, link = el.closest('a[href]'), open = window.open, undo = [];
    for (const [node, name] of [[link, 'target'], [el.form, 'target'], [el.form && el, 'formtarget']]) {
      const own = node?.getAttribute(name);
      if (!node || !leaves(own ?? (name === 'target' && base))) continue;
      node.setAttribute(name, '_self');
      undo.push(() => own === null ? node.removeAttribute(name) : node.setAttribute(name, own));
    }
    // A page may have locked window.open. Then it stays as it is and the click still happens.
    Reflect.set(window, 'open', (address, name, ...rest) => {
      if (!leaves(name || '_blank')) return open.call(window, address, name, ...rest);
      const next = address ? new URL(address, document.baseURI) : null;
      if (next && /^https?:$/.test(next.protocol)) location.assign(next.href);
      return window;
    });
    try { return act(); } finally { Reflect.set(window, 'open', open); undo.forEach(restore => restore()); }
  }
  const clickHere = el => here(el, () => el.click());
  const sender = form => form && Array.from(form.querySelectorAll('input[type=image]')).concat(Array.from(form.elements)).find(el => el.type === 'submit' || el.type === 'image');
  // What the browser does when somebody presses Enter: the page is asked first, then the form is sent.
  function pressEnter(el, search) {
    el.focus();
    const key = type => el.dispatchEvent(new KeyboardEvent(type, {key:'Enter', code:'Enter', keyCode:13, which:13, charCode:type==='keypress' ? 13 : 0, bubbles:true, cancelable:true, composed:true}));
    return here(el, () => {
      let result = 'pressed, nothing seen yet';
      if (!key('keydown') || !key('keypress')) result = 'taken by the page';
      else if (el.isConnected && el.form && (el.localName === 'input' || search)) {
        el.dispatchEvent(new Event('change', {bubbles:true}));
        const button = sender(el.form);
        const boxes = Array.from(el.form.elements).filter(other => other.localName === 'input' && typed(other));
        if (button ? !button.disabled : boxes.length < 2) {
          if (button) clickHere(button); else el.form.requestSubmit();
          result = 'form submitted';
        }
      }
      if (el.isConnected) key('keyup');
      return result;
    });
  }
  const root = document.querySelector('main,article,[role="main"]') || document.body;
  if (!root) return {error:'BROWSER_PAGE_LOADING'};
  // Menus and footers come last. Before the page's own links they took all the places.
  const beside = el => !el.matches('input,select,textarea') && !el.closest('dialog,[role="dialog"],[aria-modal="true"]') &&
    (!root.contains(el) || !!el.closest('nav,footer'));
  const found = Array.from(document.querySelectorAll('a[href],button,input,select,textarea,summary,[role="button"]')).filter(visible);
  const ordered = found.filter(el => !beside(el)).concat(found.filter(beside));
  // To describe one takes time, so before a click or a scroll it is the first ones, and always the one that is meant. Of an article
  // with 314 links, the two buttons after the 250th could neither be seen nor pressed.
  const nodes = ordered.slice(0, request.forModel ? 1500 : 250);
  const meant = request.ref && ordered.find(el => registry.nodes.get(el) === request.ref);
  if (meant && !nodes.includes(meant)) nodes.push(meant);
  const controls = nodes.map(describe);
  // All of a long text is only gathered where it is read or compared, not before every click.
  const reach = request.forModel || ['scroll','place'].includes(request.op) ? 200000 : 16000;
  const {text, pieces} = gather(root, reach), start = text.slice(0, 16000);
  const loginWall = login.test(document.title+' '+start) && (controls.some(c=>c.kind==='input') || login.test(document.title));
  const captcha = challenge.test(document.title+' '+start) || nodes.some(el => el.autocomplete === 'one-time-code') ||
    Array.from(document.querySelectorAll('iframe')).some(el => visible(el) && challenge.test(el.title+' '+el.src));
  // On many phone pages not the page moves, but one large box in it. A body only moves by itself when the page above it is fixed.
  const page = document.scrollingElement || document.documentElement;
  const screen = el => (el === page ? innerHeight : el.clientHeight) || 1;
  const above = el => el === page ? scrollY : el.scrollTop;
  const below = el => el.scrollHeight - screen(el) - above(el);
  const movers = () => [page].concat(Array.from(document.querySelectorAll('body,body *')).filter(el => el !== page &&
    el.scrollHeight > el.clientHeight + 4 && el.clientHeight * 2 >= innerHeight && el.clientWidth * 2 >= innerWidth && el.localName !== 'textarea' &&
    /auto|scroll/.test(getComputedStyle(el).overflowY) && visible(el) &&
    (el !== document.body || getComputedStyle(document.documentElement).overflowY !== 'visible')));
  // What of this page is not in the answer: text beside the main part, menus, footers, frames, pictures and elements that keep
  // their content to themselves. And a page that is not at its end may load more.
  const holders = {iframe:'frame', frame:'frame', object:'frame', embed:'frame', canvas:'picture', video:'video', nav:'menu', footer:'footer'};
  const unread = () => {
    const kinds = new Set();
    if (movers().some(el => below(el) > 4)) kinds.add('further down');
    if (root !== document.body) kinds.add('beside the main part');
    if (found.some(el => folded(el) && !beside(el))) kinds.add('folded section');
    if (text.length >= reach || found.length > 1500) kinds.add('more than can be listed');
    for (const el of root.querySelectorAll('*')) {
      const kind = holders[el.localName] || (el.localName.includes('-') ? 'other' : '') ||
        (['img','svg','picture'].includes(el.localName) && el.getBoundingClientRect().width >= 80 && el.getBoundingClientRect().height >= 40 ? 'picture' : '');
      if (kind && !kinds.has(kind) && visible(el)) kinds.add(kind);
    }
    return Array.from(kinds);
  };
  // What is new after a scroll: other words, or more places to go. Not the name of a picture that came late.
  const words = () => text + '\n' + found.filter(el => el.localName === 'a' && root.contains(el) && !/^#|^$/.test(el.getAttribute('href') || '')).length;
  if (request.op === 'page') {
    if (request.forModel) registry.read = words();
    // Where in the text each one stands. Both are in the order of the page, so one walk finds all. What is outside the main part,
    // like a search box above it or an open dialog, stands at the start.
    const placesOf = list => {
      let i = 0;
      return list.map(el => {
        if (beside(el)) return text.length;
        if (!root.contains(el)) return 0;
        while (i < pieces.length && el.compareDocumentPosition(pieces[i][0]) & Node.DOCUMENT_POSITION_PRECEDING) i++;
        return i < pieces.length ? pieces[i][1] : text.length;
      });
    };
    const shown = Array.from(root.querySelectorAll('table')).filter(visible).slice(0,12), starts = placesOf(shown);
    const tables = shown.map((table, i) => {
      const all = Array.from(table.rows).filter(visible), rows = all.slice(0,80);
      const cells = row => Array.from(row.cells).slice(0,24).map(cell => textOf(cell, 200));
      const first = rows[0];
      const hasHeader = first && Array.from(first.cells).every(cell => cell.tagName==='TH');
      return {headers:hasHeader ? cells(first) : [], rows:(hasHeader ? rows.slice(1) : rows).map(cells), at:starts[i], rowsLeft:all.length - rows.length};
    });
    return {documentId:registry.documentId,url:location.href, title:compact(document.title), text, controls, places:placesOf(nodes), moreControls:found.length - nodes.length,
      textCut:text.length >= reach, tables, loginWall, captcha, unread:unread()};
  }
  if (request.url !== location.href || request.documentId !== registry.documentId) return {error:'BROWSER_STALE_DOCUMENT'};
  if (loginWall || captcha) return {error:'BROWSER_HANDOFF_REQUIRED'};
  // 'place' only looks: a list that loads more at its end needs a moment.
  if (request.op==='scroll' || request.op==='place') {
    if (request.op === 'scroll') registry.scrolled = words();
    const el = request.op === 'scroll' && movers().find(el => (request.up ? above(el) : below(el)) > 4);
    if (el) el.scrollBy({top:(request.up ? -1 : request.screens || 1) * screen(el), behavior:'instant'});
    const left = Math.max(...movers().map(el => below(el) > 4 ? below(el) / screen(el) : 0)), newText = words() !== registry.read;
    return {ok:true, atEnd:!left, screensBelow:Math.ceil(left * 10) / 10, newText, grew:words() !== registry.scrolled, ...(!newText && !unread().length ? {whole:true} : {})};
  }
  const index = controls.findIndex(c=>c.ref===request.ref);
  const control = controls[index], el=nodes[index];
  if (!el || !el.isConnected || el.disabled || Object.keys(control).some(k=>control[k]!==request.identity[k])) return {error:'BROWSER_STALE_CONTROL'};
  if (control.payment) return {error:'PAYMENT_HARD_DENIED'};
  if (control.isPassword) return {error:'PASSWORD_FIELD_DENIED'};
  if (request.op==='click') {
    if (control.type==='file') return {error:'BROWSER_USE_WORKSPACE_UPLOAD'};
    clickHere(el);
  } else if (request.op==='type') {
    if (el.readOnly || !typed(el)) return {error:'BROWSER_FIELD_DENIED'};
    if (request.submit && !!control.search !== !!request.identity.search) return {error:'BROWSER_STALE_CONTROL'};
    const button = request.submit && sender(el.form);
    if (request.submit && el.form && pays(el.form.action, textOf(el.form, 600)) || button && describe(button).payment) return {error:'PAYMENT_HARD_DENIED'};
    // Past the page's own setter: a page built with React notices nothing when its own one is used.
    Object.getOwnPropertyDescriptor(el instanceof HTMLTextAreaElement ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype, 'value').set.call(el, request.text);
    el.dispatchEvent(new Event('input',{bubbles:true}));
    if (request.submit) return {ok:true, enter:pressEnter(el, !!control.search)};
  } else if (request.op==='upload') {
    if (!(el instanceof HTMLInputElement) || el.type!=='file') return {error:'BROWSER_UPLOAD_CONTROL_DENIED'};
    const bytes = Uint8Array.from(atob(request.bytes), c=>c.charCodeAt(0));
    const transfer = new DataTransfer(); transfer.items.add(new File([bytes],request.filename,{type:request.mime}));
    el.files=transfer.files;
    if (el.files.length!==1 || el.files[0].size!==bytes.length) return {error:'BROWSER_FILE_SELECTION_FAILED'};
    el.dispatchEvent(new Event('input',{bubbles:true})); el.dispatchEvent(new Event('change',{bubbles:true}));
  } else return {error:'BROWSER_UNKNOWN_OPERATION'};
  return {ok:true};
})
