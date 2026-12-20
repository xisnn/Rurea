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

test('normalizeCapsuleAppearance preserves v2 values, maps legacy v1 keys, and falls back safely', () => {
  assert.deepEqual(normalizeCapsuleAppearance(undefined), DEFAULT_CAPSULE_APPEARANCE);
  assert.deepEqual(normalizeCapsuleAppearance(null), DEFAULT_CAPSULE_APPEARANCE);
  assert.deepEqual(normalizeCapsuleAppearance({}), DEFAULT_CAPSULE_APPEARANCE);
  assert.equal(DEFAULT_CAPSULE_APPEARANCE.style, 'star_core');
  assert.deepEqual(
    normalizeCapsuleAppearance({ style: 'unknown', size: 'huge', autoFade: 'yes' }),
    DEFAULT_CAPSULE_APPEARANCE,
  );
  // Legacy v1 style keys map smoothly to v2 sculptural styles
  assert.deepEqual(
    normalizeCapsuleAppearance({ style: 'orb', size: 'medium', autoFade: true }),
    { style: 'star_core', size: 'medium', autoFade: true },
  );
  assert.deepEqual(
    normalizeCapsuleAppearance({ style: 'EDGE_TAB', size: ' LARGE ', autoFade: false }),
    { style: 'liquid_drop', size: 'large', autoFade: false },
  );
  assert.deepEqual(
    normalizeCapsuleAppearance({ style: 'glass_cloud', size: 'small', autoFade: true }),
    { style: 'origami_feather', size: 'small', autoFade: true },
  );
  assert.deepEqual(
    CAPSULE_STYLE_OPTIONS.map((o) => [o.id, o.title]),
    [
      ['star_core', '琉璃星核'],
      ['liquid_drop', '流体水滴'],
      ['origami_feather', '折纸飞羽'],
      ['avatar', '伙伴头像球'],
    ],
  );
  assert.deepEqual(
    CAPSULE_SIZE_OPTIONS.map((o) => [o.id, o.dp]),
    [
      ['small', 40],
      ['medium', 48],
      ['large', 56],
    ],
  );
});

test('AppAccessPanel renders v2 floating capsule appearance controls when enabled and persists hot updates', async () => {
  const savedPayloads = [];
  let enabled = false;
  const bridge = {
    getAppAccess: async () =>
      JSON.stringify({
        apps: [],
        repairEnabled: false,
        autoMute: true,
        floatingCapsule: true,
        capsuleAppearance: { style: 'origami_feather', size: 'small', autoFade: true },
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

  // Hydrated state reflects native saved v2 appearance
  assert.equal(panel.button('悬浮球样式 折纸飞羽').props.accessibilityState.selected, true);
  assert.equal(panel.button('悬浮球尺寸 精巧 40dp').props.accessibilityState.selected, true);
  assert.equal(panel.button('闲置自动半透明').props.value, true);

  // Switch style to liquid_drop
  panel.button('悬浮球样式 流体水滴').props.onPress();
  await tick();
  panel.render();
  assert.deepEqual(savedPayloads.at(-1), { style: 'liquid_drop', size: 'small', autoFade: true });
  assert.equal(panel.button('悬浮球样式 流体水滴').props.accessibilityState.selected, true);

  // Switch size to large
  panel.button('悬浮球尺寸 醒目 56dp').props.onPress();
  await tick();
  panel.render();
  assert.deepEqual(savedPayloads.at(-1), { style: 'liquid_drop', size: 'large', autoFade: true });
  assert.equal(panel.button('悬浮球尺寸 醒目 56dp').props.accessibilityState.selected, true);

  // Toggle autoFade off
  panel.button('闲置自动半透明').props.onValueChange(false);
  await tick();
  panel.render();
  assert.deepEqual(savedPayloads.at(-1), { style: 'liquid_drop', size: 'large', autoFade: false });
  assert.equal(panel.button('闲置自动半透明').props.value, false);

  // Disabling floating capsule hides appearance customizer cleanly
  panel.button('全局悬浮胶囊').props.onValueChange(false);
  await tick();
  panel.render();
  assert.equal(enabled, false);
  assert.equal(panel.button('悬浮球样式 流体水滴'), undefined);
});

test('AppAccessPanel reverts optimistic appearance change and shows error when native save fails', async () => {
  const bridge = {
    getAppAccess: async () =>
      JSON.stringify({
        apps: [],
        repairEnabled: false,
        autoMute: true,
        floatingCapsule: true,
        capsuleAppearance: { style: 'star_core', size: 'medium', autoFade: true },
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

  // Reverted back to star_core and surfaces error text
  assert.equal(panel.button('悬浮球样式 琉璃星核').props.accessibilityState.selected, true);
  assert.match(panel.text(), /persist failed/);
});
