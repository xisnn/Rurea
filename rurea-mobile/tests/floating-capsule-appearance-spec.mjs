import assert from 'node:assert/strict';
import { existsSync, readFileSync, statSync } from 'node:fs';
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

test('R27.27 peek characters ship full-body DRAG sprites with physics swing, snap bounce, and zero-flicker preload', () => {
  for (const slug of ['rurea', 'hotaru', 'cat']) {
    const assetUrl = new URL(`../android/app/src/main/assets/capsule/peek_${slug}_drag.png`, import.meta.url);
    assert.ok(existsSync(assetUrl), `missing peek_${slug}_drag.png`);
    const bytes = readFileSync(assetUrl);
    assert.ok(statSync(assetUrl).size > 20_000, `peek_${slug}_drag.png unexpectedly small`);
    // Valid PNG magic header
    assert.deepEqual([...bytes.subarray(0, 8)], [0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]);
  }

  const readRel = (rel) => readFileSync(new URL(`../${rel}`, import.meta.url), 'utf8');
  const brand = readRel('android/app/src/main/java/com/dshpocket/agent/BrandLauncher.kt');
  const pill = readRel('android/app/src/main/java/com/dshpocket/agent/FloatingCapsulePillView.kt');
  const controller = readRel('android/app/src/main/java/com/dshpocket/agent/FloatingCapsuleController.kt');
  const dragStage = readRel('android/app/src/main/java/com/dshpocket/agent/FloatingCapsuleDragStage.kt');
  const preview = readRel('android/app/src/main/java/com/dshpocket/agent/FloatingCapsulePreviewViewManager.kt');

  assert.match(brand, /CapsulePeekPose\.DRAG\s*->\s*"drag"/);
  assert.match(pill, /fun setDragMotion\(tiltDeg: Float, facingLeft: Boolean\)/);
  assert.match(pill, /CapsuleDragPhysics\.PENDULUM_PIVOT_Y_FRACTION/);
  assert.match(pill, /canvas\.rotate\(dragTiltDeg,\s*pivotX,\s*pivotY\)/);
  assert.match(controller, /peekSpriteCache\.getOrLoad\(appearance\.style,\s*CapsulePeekPose\.DRAG\)/);
  assert.match(controller, /preloadDragSpriteIfNeeded\(\)/);
  assert.match(controller, /playPokePressBounce\(\)/);
  assert.match(controller, /playPokeReleaseBounce\(\)/);
  assert.match(controller, /beginDrag\(lp,\s*event\.eventTime\)/);
  assert.match(controller, /releaseDrag\(cancel\)/);
  assert.match(controller, /CapsuleDragMotion\.stepGlide/);
  assert.match(controller, /playLandingSquishBounce\(\)/);
  assert.match(controller, /resetPillBounceImmediate\(\)/);
  assert.match(controller, /abortDrag\(\)/);
  assert.match(controller, /stopBounceAnimator\(\)/);
  assert.match(dragStage, /FLAG_NOT_TOUCHABLE/);
  assert.match(dragStage, /view\.translationX\s*=/);
  assert.match(preview, /dragging = style\.isPeekCharacter && peekPose == CapsulePeekPose\.DRAG/);
});
