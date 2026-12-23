import { Easing } from 'react-native';
/** Shared durations for user-triggered motion; streaming content has no entrance animation. */
export const MOTION = Object.freeze({ press: 100, enter: 160, exit: 120, layout: 240, toggle: 200, navigation: 220,
  sheetEnter: 300, sheetExit: 220, page: 220, stagger: 20, segment: 280,
  approval: 240, reducedFade: 120 });
export { MotionPreferenceProvider as MotionProvider, useReduceMotion as useMotionPreference } from './useReduceMotion';
export const decelerate = Easing.bezier(0, 0, 0.2, 1);

export const continuity = Easing.bezier(0.32, 0.72, 0, 1);
