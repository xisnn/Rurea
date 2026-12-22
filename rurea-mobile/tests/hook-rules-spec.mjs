import assert from 'node:assert/strict';
import test from 'node:test';
import { fileURLToPath } from 'node:url';
import { ESLint } from 'eslint';

// A hook behind an early return only crashes once the branch flips on a device
// ("Rendered more hooks than during the previous render"), which neither tsc nor
// specs that stay on one branch can see.
const cwd = fileURLToPath(new URL('..', import.meta.url));
const eslint = new ESLint({
  cwd,
  useEslintrc: false,
  allowInlineConfig: false,
  overrideConfig: {
    parser: '@typescript-eslint/parser',
    parserOptions: { ecmaVersion: 2022, sourceType: 'module', ecmaFeatures: { jsx: true } },
    plugins: ['react-hooks'],
    rules: { 'react-hooks/rules-of-hooks': 'error' },
  },
});

test('the check notices a hook behind an early return', async () => {
  const [result] = await eslint.lintText(
    "import { useMemo } from 'react';\nexport function Pane({ a }) {\n  if (a) return null;\n  return useMemo(() => a, [a]);\n}\n",
    { filePath: 'src/example.tsx' },
  );
  assert.deepEqual(result.messages.map((message) => message.ruleId), ['react-hooks/rules-of-hooks']);
});

test('app code calls hooks unconditionally', async () => {
  const results = await eslint.lintFiles(['src/**/*.{ts,tsx}']);
  assert.ok(results.length > 50, 'the app sources must be found');
  const problems = results.flatMap((result) => result.messages.map((message) => `${result.filePath}:${message.line} ${message.message}`));
  assert.deepEqual(problems, []);
});
