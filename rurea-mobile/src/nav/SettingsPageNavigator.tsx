import React, { useLayoutEffect, useMemo, useState } from 'react';
import { Animated, StyleSheet, useWindowDimensions, View } from 'react-native';
import { SETTINGS_PAGES, settingsDepth, settingsPageChain, type SettingsPageId } from '../core/settingsPages';
import { MOTION, useMotionPreference } from '../design/motion';
import { ENTER_DELAY_MS, NavigationPane, navigationTiming } from './NavigationPane';

interface PageMotion {
  upper: SettingsPageId;
  lower: SettingsPageId;
  offset: Animated.Value;
  destination: 0 | 1;
}

interface Presentation {
  page: SettingsPageId;
  motion: PageMotion | null;
}

function presentPage(previous: Presentation, page: SettingsPageId, reduced: boolean): Presentation {
  if (reduced) return { page, motion: null };
  const motion = previous.motion;
  if (motion && (page === motion.upper || page === motion.lower)) {
    return { page, motion: { ...motion, destination: page === motion.upper ? 0 : 1 } };
  }
  const returning = settingsPageChain(previous.page).includes(page);
  return {
    page,
    motion: {
      upper: returning ? previous.page : page,
      lower: returning ? page : previous.page,
      offset: new Animated.Value(returning ? 0 : 1),
      destination: returning ? 1 : 0,
    },
  };
}

export function SettingsPageNavigator({ page, active, acceptsInput, children }: {
  page: SettingsPageId;
  active: boolean;
  acceptsInput?: () => boolean;
  /** Keep its identity while the page contents are unchanged: moving between pages then renders only the new one. */
  children: (page: SettingsPageId) => React.ReactNode;
}) {
  const { width } = useWindowDimensions();
  const reduced = useMotionPreference();
  const [presentation, setPresentation] = useState<Presentation>({ page, motion: null });
  if (presentation.page !== page) {
    setPresentation(presentPage(presentation, page, reduced));
  }

  const motion = reduced ? null : presentation.motion;
  useLayoutEffect(() => {
    if (!motion) {
      if (presentation.motion) setPresentation({ page, motion: null });
      return;
    }
    let currentAnimation = true;
    const delay = motion.destination === 0 ? ENTER_DELAY_MS : 0;
    const animation = navigationTiming(motion.offset, motion.destination, MOTION.navigation, delay);
    animation.start(({ finished }) => {
      if (finished && currentAnimation) {
        setPresentation(current => current.motion === motion ? { page: current.page, motion: null } : current);
      }
    });
    return () => {
      currentAnimation = false;
      animation.stop();
    };
  }, [motion, page, presentation.motion]);

  // React skips a page whose element is unchanged. Without this every mounted page renders again
  // when a move starts and when it settles, which delays the first frame of the move.
  const contents = useMemo(() => {
    const rendered = new Map<SettingsPageId, React.ReactNode>();
    return (id: SettingsPageId) => {
      if (!rendered.has(id)) rendered.set(id, children(id));
      return rendered.get(id);
    };
  }, [children]);

  // The pages below the current one stay laid out and drawn: showing a hidden page again costs the
  // first frames of the way back. A fixed layer per level also keeps Android from reordering views.
  const retained = settingsPageChain(page);
  const layerOf = (id: SettingsPageId) => {
    const depth = settingsDepth(id);
    return motion?.upper === id && depth <= settingsDepth(motion.lower) ? styles.jump : layers[depth];
  };
  return (
    <View style={styles.viewport}>
      {SETTINGS_PAGES.map(({ id }) => {
        const upper = motion?.upper === id;
        const lower = motion?.lower === id;
        if (!upper && !lower && !retained.includes(id)) return null;
        const selected = page === id;
        return (
          <NavigationPane
            key={id}
            active={active && selected && !motion}
            acceptsInput={acceptsInput}
            width={width}
            offset={upper ? motion?.offset : undefined}
            coverOffset={lower ? motion?.offset : undefined}
            layoutStyle={layerOf(id)}
            testID={'settings-page-' + id}
          >
            {contents(id)}
          </NavigationPane>
        );
      })}
    </View>
  );
}

const styles = StyleSheet.create({
  viewport: { flex: 1, overflow: 'hidden' },
  level0: { zIndex: 0 },
  level1: { zIndex: 1 },
  level2: { zIndex: 2 },
  level3: { zIndex: 3 },
  /** A page opened from one at the same or a deeper level, for example through the search. */
  jump: { zIndex: 9 },
});

const layers = [styles.level0, styles.level1, styles.level2, styles.level3];
