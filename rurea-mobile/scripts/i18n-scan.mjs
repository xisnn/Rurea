// 找出源码里所有会显示给用户的中文，供翻译和测试核对。用法：node scripts/i18n-scan.mjs [--missing]
import ts from 'typescript';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const CJK = /[\u3400-\u9fff]/;

/** 不面向用户的文件：开发调试页、词表自身。 */
const SKIP_FILES = [/^src\/i18n\//, /AgentDemoScreen\.tsx$/];

const walk = (dir, test, out = []) => {
  for (const entry of fs.readdirSync(path.join(ROOT, dir), { withFileTypes: true })) {
    const file = path.posix.join(dir, entry.name);
    if (entry.isDirectory()) walk(file, test, out);
    else if (test.test(file)) out.push(file);
  }
  return out;
};

/** 句子里的变量按出现顺序编号。 */
function numbered(parts) {
  let slot = 0;
  const text = parts.map(part => (typeof part === 'string' ? part : `{${slot++}}`)).join('');
  return slot > 10 ? null : text;
}

/** 「{path}」这类留给代码替换的位置也是变量。 */
const withNamedSlots = parts => parts.flatMap(part => (typeof part === 'string'
  ? part.split(/(\{[a-z]\w*\})/i).map(piece => (/^\{[a-z]\w*\}$/i.test(piece) ? {} : piece)) : [part]));

function fromTemplate(node) {
  const parts = [node.head.text];
  for (const span of node.templateSpans) parts.push(...fromExpression(span.expression), span.literal.text);
  return parts;
}

/** 字符串和字符串相加按一句话算；其余表达式是变量。 */
function fromExpression(node) {
  while (ts.isParenthesizedExpression(node)) node = node.expression;
  if (ts.isStringLiteral(node) || ts.isNoSubstitutionTemplateLiteral(node)) return [node.text];
  if (ts.isTemplateExpression(node)) return fromTemplate(node);
  if (ts.isBinaryExpression(node) && node.operatorToken.kind === ts.SyntaxKind.PlusToken) {
    const sides = [...fromExpression(node.left), ...fromExpression(node.right)];
    if (sides.some(part => typeof part === 'string')) return sides;
  }
  return [{}];
}

/** 与 JSX 编译一致：去掉换行两侧的缩进，剩下的行用空格连起来。 */
const jsxText = text => text.split(/\r?\n/).map((line, index, all) =>
  (index === 0 ? line : line.trimStart()) && (index === all.length - 1 ? (index === 0 ? line : line.trimStart()) : (index === 0 ? line : line.trimStart()).trimEnd()))
  .filter(Boolean).join(' ');

const holdsJsx = node => {
  let found = false;
  (function visit(child) {
    if (ts.isJsxElement(child) || ts.isJsxSelfClosingElement(child) || ts.isJsxFragment(child)) found = true;
    if (!found) ts.forEachChild(child, visit);
  })(node);
  return found;
};

const COMPARE = new Set([ts.SyntaxKind.EqualsEqualsEqualsToken, ts.SyntaxKind.ExclamationEqualsEqualsToken]);
const MATCHERS = new Set(['includes', 'startsWith', 'endsWith', 'indexOf', 'split', 'replace', 'test', 'match', 'has']);

function onlyCompared(node) {
  const { parent } = node;
  if (ts.isBinaryExpression(parent) && COMPARE.has(parent.operatorToken.kind)) return true;
  if (ts.isCaseClause(parent) || ts.isImportDeclaration(parent) || ts.isLiteralTypeNode(parent)) return true;
  return ts.isCallExpression(parent) && ts.isPropertyAccessExpression(parent.expression) &&
    MATCHERS.has(parent.expression.name.text) && parent.arguments[0] === node;
}

export function scanTypeScript(file, add) {
  const source = ts.createSourceFile(file, fs.readFileSync(path.join(ROOT, file), 'utf8'), ts.ScriptTarget.Latest, true,
    file.endsWith('x') ? ts.ScriptKind.TSX : ts.ScriptKind.TS);
  const emit = parts => {
    const text = numbered(withNamedSlots(parts))?.trim();
    if (text && CJK.test(text)) add(text, file);
  };
  (function visit(node) {
    if (ts.isJsxElement(node) || ts.isJsxFragment(node)) {
      let run = [];
      const flush = () => { if (run.some(part => typeof part === 'string')) emit(run); run = []; };
      for (const child of node.children) {
        if (ts.isJsxText(child)) { const text = jsxText(child.text); if (text) run.push(text); }
        else if (ts.isJsxExpression(child) && child.expression && !holdsJsx(child)) run.push(...fromExpression(child.expression));
        else if (!ts.isJsxExpression(child) || child.expression) flush();
      }
      flush();
    }
    if (ts.isJsxText(node)) return;
    const whole = ts.isTemplateExpression(node) ||
      (ts.isBinaryExpression(node) && node.operatorToken.kind === ts.SyntaxKind.PlusToken);
    if (whole) {
      const parts = fromExpression(node);
      if (parts.length > 1 || typeof parts[0] === 'string') {
        emit(parts);
        // 句子本身已经收了，只往变量里面找。
        (function inside(child) {
          if (ts.isStringLiteral(child) || ts.isNoSubstitutionTemplateLiteral(child)) return;
          if (ts.isTemplateExpression(child)) { child.templateSpans.forEach(span => inside(span.expression)); return; }
          if (ts.isParenthesizedExpression(child)) { inside(child.expression); return; }
          if (ts.isBinaryExpression(child) && child.operatorToken.kind === ts.SyntaxKind.PlusToken) { inside(child.left); inside(child.right); return; }
          visit(child);
        })(node);
        return;
      }
    }
    if ((ts.isStringLiteral(node) || ts.isNoSubstitutionTemplateLiteral(node)) && CJK.test(node.text) && !onlyCompared(node)) emit([node.text]);
    ts.forEachChild(node, visit);
  })(source);
}

/** Kotlin 没有现成的语法树：逐字符跳过注释，取出字符串，"$x" 和 "${…}" 是变量。 */
export function scanKotlin(file, add) {
  const code = fs.readFileSync(path.join(ROOT, file), 'utf8');
  const strings = [];
  let at = 0;
  const readString = () => {
    const start = at, raw = code.startsWith('"""', at), parts = [''];
    at += raw ? 3 : 1;
    while (at < code.length) {
      if (raw ? code.startsWith('"""', at) : code[at] === '"') { at += raw ? 3 : 1; break; }
      if (!raw && code[at] === '\\') {
        const escaped = code[at + 1];
        if (escaped === 'u') { parts[parts.length - 1] += String.fromCharCode(parseInt(code.slice(at + 2, at + 6), 16)); at += 6; continue; }
        parts[parts.length - 1] += { n: '\n', t: '\t', r: '\r' }[escaped] ?? escaped; at += 2; continue;
      }
      if (code[at] === '$' && code[at + 1] === '{') {
        at += 2; let depth = 1;
        while (at < code.length && depth > 0) {
          if (code[at] === '"') { readString(); continue; }
          if (code[at] === '{') depth++; else if (code[at] === '}') depth--;
          at++;
        }
        parts.push({}, ''); continue;
      }
      const name = code[at] === '$' ? /^\$[A-Za-z_]\w*/.exec(code.slice(at, at + 80)) : null;
      if (name) { at += name[0].length; parts.push({}, ''); continue; }
      parts[parts.length - 1] += code[at++];
    }
    strings.push({ start, end: at, parts, raw });
  };
  while (at < code.length) {
    if (code.startsWith('//', at)) { at = code.indexOf('\n', at); if (at < 0) break; continue; }
    if (code.startsWith('/*', at)) { at = code.indexOf('*/', at) + 2; continue; }
    if (code[at] === "'" ) { at += code[at + 1] === '\\' ? 4 : 3; continue; }
    if (code[at] === '"') { readString(); continue; }
    at++;
  }
  strings.sort((a, b) => a.start - b.start);
  for (let index = 0; index < strings.length; index++) {
    const item = strings[index];
    let parts = [...item.parts];
    // "a" + "b" 是一句话；"a" + 变量 + "b" 也是，变量占一个位置。
    while (index + 1 < strings.length) {
      const gap = /^\s*\+\s*(?:([\w.()[\]?!]+)\s*\+\s*)?$/.exec(code.slice(strings[index].end, strings[index + 1].start));
      if (!gap) break;
      parts.push(...(gap[1] ? [{}] : []), ...strings[++index].parts);
    }
    if (/^\s*\+\s*[A-Za-z_(]/.test(code.slice(strings[index].end, strings[index].end + 40))) parts.push({});
    const text = numbered(parts)?.trim();
    if (text && CJK.test(text)) add(text, file, code.slice(Math.max(0, item.start - 60), item.start).split('\n').pop().trim());
  }
}

export function scanAll({ kotlin = false } = {}) {
  const found = new Map();
  const add = (text, file, before) => {
    if (!found.has(text)) found.set(text, { files: new Set(), before: [] });
    if (before) found.get(text).before.push(before);
    found.get(text).files.add(file);
  };
  if (kotlin) for (const file of walk('android', /\/src\/main\/.*\.kt$/)) scanKotlin(file, add);
  else for (const file of walk('src', /\.tsx?$/)) if (!SKIP_FILES.some(skip => skip.test(file))) scanTypeScript(file, add);
  return found;
}

export const readMessages = () => JSON.parse(fs.readFileSync(path.join(ROOT, 'src/i18n/messages.json'), 'utf8'));

if (process.argv[1] && path.resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  const known = new Set(readMessages().map(message => message[0]));
  const found = scanAll({ kotlin: process.argv.includes('--kotlin') });
  for (const [text, { files, before }] of found) {
    if (process.argv.includes('--missing') && known.has(text)) continue;
    console.log(JSON.stringify([text, [...files][0], before[0] ?? '']));
  }
}
