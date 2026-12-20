import assert from 'node:assert/strict';
import test from 'node:test';
import {
  CAPSULE_SIZE_OPTIONS,
  CAPSULE_STYLE_OPTIONS,
  DEFAULT_CAPSULE_APPEARANCE,
  normalizeCapsuleAppearance,
  normalizeCapsuleStyle,
} from '../src/core/floatingCapsuleAppearance.ts';
import { componentHarness } from './support/component-harness.mjs';

test('normalizeCapsuleAppearance falls back to v3 dot_matrix defaults and migrates all legacy v1/v2 keys', () => {
  assert.deepEqual(normalizeCapsuleAppearance(null), DEFAULT_CAPSULE_APPEARANCE);
  assert.deepEqual(normalizeCapsuleAppearance(undefined), DEFAULT_CAPSULE_APPEARANCE);
  assert.deepEqual(normalizeCapsuleAppearance({}), {
    style: 'dot_matrix',
    size: 'medium',
    autoFade: true,
  });

  // All v1 & v2 legacy style keys migrate cleanly to v3 default `dot_matrix`
  for (const legacy of ['orb', 'star_core', 'edge_tab', 'liquid_drop', 'glass_cloud', 'origami_feather']) {
    assert.equal(normalizeCapsuleStyle(legacy), 'dot_matrix', `legacy '${legacy}' must map to dot_matrix`);
    assert.deepEqual(
      normalizeCapsuleAppearance({ style: legacy, size: 'small', autoFade: false }),
      { style: 'dot_matrix', size: 'small', autoFade: false },
    );
  }

  // All 5 curated v3 styles round-trip
  for (const style of ['dot_matrix', 'peek_rurea', 'peek_hotaru', 'peek_cat', 'avatar']) {
    assert.equal(normalizeCapsuleStyle(style), style);
    assert.deepEqual(
      normalizeCapsuleAppearance({ style: style.toUpperCase(), size: 'LARGE', autoFade: false }),
      { style, size: 'large', autoFade: false },
    );
  }

  // Corrupt values degrade safely
  assert.deepEqual(
    normalizeCapsuleAppearance({ style: 'hologram', size: 'giant', autoFade: 'yes' }),
    DEFAULT_CAPSULE_APPEARANCE,
  );
});

test('CAPSULE_STYLE_OPTIONS exposes the 5 curated v3 styles and CAPSULE_SIZE_OPTIONS exposes compact 3-tier scale', () => {
  assert.deepEqual(
    CAPSULE_STYLE_OPTIONS.map((o) => o.id),
    ['dot_matrix', 'peek_rurea', 'peek_hotaru', 'peek_cat', 'avatar'],
  );
  assert.deepEqual(
    CAPSULE_STYLE_OPTIONS.map((o) => o.title),
    ['玉瓷点阵', 'Rurea 扒边', 'Hotaru 扒边', '云灵猫扒边', '伙伴头像球'],
  );
  assert.equal(CAPSULE_STYLE_OPTIONS[0].featured, true);
  assert.deepEqual(
    CAPSULE_SIZE_OPTIONS.map((o) => [o.id, o.label, o.dp]),
    [
      ['small', '精巧', 36],
      ['medium', '标准', 44],
      ['large', '醒目', 52],
    ],
  );
});

test('FloatingCapsuleAppearanceSection renders 5-style picker and emits updates on interaction', () => {
  const events = [];
  const h = componentHarness(
    'components/FloatingCapsuleAppearanceSection.tsx',
    'FloatingCapsuleAppearanceSection',
    {
      appearance: { style: 'dot_matrix', size: 'medium', autoFade: true },
      onChange: (next) => events.push(next),
    },
    {
      '../core/useBrand': {
        useBrandIdentity: () => ({ brand: 'rurea', customName: null, customIcon: null }),
        useBrandAvatar: () => ({ source: { uri: 'mock-avatar' } }),
      },
    },
  );

  const text = h.text();
  for (const label of ['悬浮球样式', '玉瓷点阵', 'Rurea 扒边', 'Hotaru 扒边', '云灵猫扒边', '伙伴头像球', '精巧', '标准', '醒目', '闲置自动半透明']) {
    assert.ok(text.includes(label), `expected UI text to include "${label}"`);
  }

  h.button('悬浮球样式 云灵猫扒边').props.onPress();
  assert.deepEqual({ ...events.at(-1) }, { style: 'peek_cat', size: 'medium', autoFade: true });

  h.button('悬浮球样式 Hotaru 扒边').props.onPress();
  assert.deepEqual({ ...events.at(-1) }, { style: 'peek_hotaru', size: 'medium', autoFade: true });

  h.button('悬浮球尺寸 精巧').props.onPress();
  assert.deepEqual({ ...events.at(-1) }, { style: 'dot_matrix', size: 'small', autoFade: true });

  const sw = h.nodes().find((n) => n.props?.testID === 'capsule-auto-fade');
  assert.ok(sw, 'expected autoFade switch');
  sw.props.onValueChange(false);
  assert.deepEqual({ ...events.at(-1) }, { style: 'dot_matrix', size: 'medium', autoFade: false });

  // Busy mode suppresses duplicate updates
  const countBeforeBusy = events.length;
  h.render({
    appearance: { style: 'dot_matrix', size: 'medium', autoFade: true },
    busy: true,
    onChange: (next) => events.push(next),
  });
  h.button('悬浮球样式 Rurea 扒边').props.onPress();
  assert.equal(events.length, countBeforeBusy);
});
