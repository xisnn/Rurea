import assert from 'node:assert/strict';
import test from 'node:test';
import {
  CAPSULE_SIZE_OPTIONS,
  CAPSULE_STYLE_OPTIONS,
  DEFAULT_CAPSULE_APPEARANCE,
  normalizeCapsuleAppearance,
} from '../src/core/floatingCapsuleAppearance.ts';
import { componentHarness } from './support/component-harness.mjs';

const tick = () => new Promise((resolve) => setImmediate(resolve));

test('normalizeCapsuleAppearance preserves valid values and falls back safely on legacy/invalid input', () => {
  assert.deepEqual(normalizeCapsuleAppearance(undefined), DEFAULT_CAPSULE_APPEARANCE);
  assert.deepEqual(normalizeCapsuleAppearance(null), DEFAULT_CAPSULE_APPEARANCE);
  assert.deepEqual(normalizeCapsuleAppearance({}), DEFAULT_CAPSULE_APPEARANCE);
  assert.deepEqual(
    normalizeCapsuleAppearance({ style: 'unknown', size: 'huge', autoFade: 'yes' }),
    DEFAULT_CAPSULE_APPEARANCE,
  );
  assert.deepEqual(
    normalizeCapsuleAppearance({ style: 'EDGE_TAB', size: ' LARGE ', autoFade: false }),
    { style: 'edge_tab', size: 'large', autoFade: false },
  );
  assert.equal(CAPSULE_STYLE_OPTIONS.length, 4);
  assert.deepEqual(
    CAPSULE_SIZE_OPTIONS.map((o) => [o.id, o.dp]),
    [
      ['small', 40],
      ['medium', 48],
      ['large', 56],
    ],
  );
});

test('AppAccessPanel renders floating capsule appearance controls when enabled and persists hot updates', async () => {
  const savedPayloads = [];
  let enabled = false;
  const bridge = {
    getAppAccess: async () =>
      JSON.stringify({
        apps: [],
        repairEnabled: false,
        autoMute: true,
        floatingCapsule: true,
        capsuleAppearance: { style: 'glass_cloud', size: 'small', autoFade: true },
      }),
    setFloatingCapsule: async (value) => {
      enabled = value;
      return true;
    },
    setCapsuleAppearance: async (raw) => {
      savedPayloads.push(JSON.parse(raw));
      return raw;
    },
  };

  const panel = componentHarness(
    'components/AppAccessPanel.tsx',
    'AppAccessPanel',
    { section: 'phone' },
    {
      'react-native': {
        NativeModules: { OutpostAgent: bridge },
      },
    },
  );

  panel.effects.forEach((effect) => effect());
  await tick();
  panel.render();

  // Hydrated state reflects native saved appearance
  assert.equal(panel.button('悬浮球样式 流云徽章').props.accessibilityState.selected, true);
  assert.equal(panel.button('悬浮球尺寸 精巧 40dp').props.accessibilityState.selected, true);
  assert.equal(panel.button('闲置自动半透明').props.value, true);

  // Switch style to edge_tab
  panel.button('悬浮球样式 侧边隐形条').props.onPress();
  await tick();
  panel.render();
  assert.deepEqual(savedPayloads.at(-1), { style: 'edge_tab', size: 'small', autoFade: true });
  assert.equal(panel.button('悬浮球样式 侧边隐形条').props.accessibilityState.selected, true);

  // Switch size to large
  panel.button('悬浮球尺寸 醒目 56dp').props.onPress();
  await tick();
  panel.render();
  assert.deepEqual(savedPayloads.at(-1), { style: 'edge_tab', size: 'large', autoFade: true });
  assert.equal(panel.button('悬浮球尺寸 醒目 56dp').props.accessibilityState.selected, true);

  // Toggle autoFade off
  panel.button('闲置自动半透明').props.onValueChange(false);
  await tick();
  panel.render();
  assert.deepEqual(savedPayloads.at(-1), { style: 'edge_tab', size: 'large', autoFade: false });
  assert.equal(panel.button('闲置自动半透明').props.value, false);

  // Disabling floating capsule hides appearance customizer cleanly
  panel.button('全局悬浮胶囊').props.onValueChange(false);
  await tick();
  panel.render();
  assert.equal(enabled, false);
  assert.equal(panel.button('悬浮球样式 侧边隐形条'), undefined);
});

test('AppAccessPanel reverts optimistic appearance change and shows error when native save fails', async () => {
  const bridge = {
    getAppAccess: async () =>
      JSON.stringify({
        apps: [],
        repairEnabled: false,
        autoMute: true,
        floatingCapsule: true,
        capsuleAppearance: { style: 'orb', size: 'medium', autoFade: true },
      }),
    setFloatingCapsule: async () => true,
    setCapsuleAppearance: async () => {
      throw new Error('persist failed');
    },
  };

  const panel = componentHarness(
    'components/AppAccessPanel.tsx',
    'AppAccessPanel',
    { section: 'phone' },
    {
      'react-native': {
        NativeModules: { OutpostAgent: bridge },
      },
    },
  );

  panel.effects.forEach((effect) => effect());
  await tick();
  panel.render();

  panel.button('悬浮球样式 伙伴头像球').props.onPress();
  await tick();
  panel.render();

  // Reverted back to orb and surfaces error text
  assert.equal(panel.button('悬浮球样式 温润光环').props.accessibilityState.selected, true);
  assert.match(panel.text(), /persist failed/);
});
