/**
 * 「界面风格」：标准，或手绘。默认标准，持久化，重启保留。
 * 手绘画聊天页、欢迎页、侧边栏和设置；弹窗、审批和其他页面保持原样。
 */
import { Platform } from 'react-native';
import { createSingleKeyAtom } from './persistedAtom';

export type InterfaceLook = 'standard' | 'hand';

const LOOK_KEY = 'rurea.interfaceLook.v1';

/** 手绘的线条由安卓原生画，别的系统没有这一项。 */
export const supportsHandLook = Platform?.OS === 'android';

const atom = createSingleKeyAtom<InterfaceLook>({
  key: LOOK_KEY,
  initial: 'standard',
  parse: (raw) => (raw === 'hand' && supportsHandLook ? 'hand' : 'standard'),
  serialize: (next) => next,
});

export const subscribeInterfaceLook = atom.subscribe;
export const getInterfaceLookSnapshot = atom.getSnapshot;
export const hydrateInterfaceLook = atom.hydrate;

export async function setInterfaceLook(next: InterfaceLook): Promise<InterfaceLook> {
  await atom.hydrate();
  return atom.set(next);
}
