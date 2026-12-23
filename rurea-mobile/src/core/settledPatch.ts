/**
 * 动画期间逐帧变化的尺寸，停稳后只交出一次最终值。
 *
 * React 每提交一次更新，Reanimated 都会暂停自己的提交直到更新画完；若展开动画的每一帧
 * 都触发整页重渲染，动画就会停住约 50ms 再一下跳过去。
 */
export const LAYOUT_SETTLE_MS = 100;

export function createSettledPatch<T extends object>(apply: (patch: Partial<T>) => void, waitMs = LAYOUT_SETTLE_MS) {
  let pending: Partial<T> = {};
  let timer: ReturnType<typeof setTimeout> | undefined;
  const cancel = () => {
    clearTimeout(timer);
    timer = undefined;
    pending = {};
  };
  /** 立即生效，连同还没交出的值一起。 */
  const flush = (patch: Partial<T> = {}) => {
    const settled = { ...pending, ...patch };
    cancel();
    apply(settled);
  };
  return {
    push(patch: Partial<T>) {
      pending = { ...pending, ...patch };
      clearTimeout(timer);
      timer = setTimeout(flush, waitMs);
    },
    flush,
    cancel,
  };
}
