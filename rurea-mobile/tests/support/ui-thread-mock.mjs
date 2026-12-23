// 让 Node 单测跑到真机才会走的 Reanimated + RNGH 分支。
//
// 纯 Node 环境里 require('react-native-reanimated') 会失败，组件自动回退到 PanResponder / Animated，
// 于是「只在真机分支出错」的问题全部测不到。这里按两个库的真实语义做最小模拟：
//   - 给 SharedValue 赋值会取消它正在跑的动画，回调在下一帧收到 finished=false；
//   - scheduleOnRN 是异步的，回调排队到 flush() 才执行；
//   - 手势激活后 onTouchesMove 仍会继续触发，此时 manager.fail() 会直接终止手势，
//     并先后触发 onEnd(e, false) 与 onFinalize(e, false)（见 RNGH useAnimatedGesture.ts / GestureHandler.kt）。
export const GESTURE_STATE = { UNDETERMINED: 0, FAILED: 1, BEGAN: 2, CANCELLED: 3, ACTIVE: 4, END: 5 };

const GESTURE_CALLBACKS = ['onTouchesDown', 'onTouchesMove', 'onStart', 'onUpdate', 'onEnd', 'onFinalize'];

/** @param useRef 被测 harness 自己的 useRef，保证 useSharedValue 跨渲染稳定。 */
export function createUiThreadMock(useRef) {
  const animations = [];
  const jsQueue = [];
  const frameQueue = [];

  const makeMutable = (initial) => {
    let current = initial;
    let running = null;
    return {
      get value() { return current; },
      set value(next) {
        if (running) {
          const cancelled = running;
          running = null;
          cancelled.live = false;
          if (cancelled.callback) frameQueue.push(() => cancelled.callback(false));
        }
        if (next?.isAnimation && next.toValue === current) {
          // 目标值与当前值相同：Reanimated 不启动动画，直接回调完成。
          next.callback?.(true);
        } else if (next?.isAnimation) {
          running = next;
          next.from = current;
          next.live = true;
          next.finish = () => {
            if (!next.live) throw new Error('animation was already cancelled');
            running = null;
            next.live = false;
            current = next.toValue;
            next.callback?.(true);
          };
          animations.push(next);
        } else {
          current = next;
        }
      },
    };
  };
  const animation = (kind) => (toValue, config, callback) => ({ isAnimation: true, kind, toValue, config, callback, live: false });

  const Pan = () => {
    const gesture = { handlers: {}, manualActivation() { return gesture; } };
    for (const name of GESTURE_CALLBACKS) {
      gesture[name] = (fn) => { gesture.handlers[name] = fn; return gesture; };
    }
    return gesture;
  };

  const easing = Object.assign(() => 0, { bezier: () => 'bezier', out: (x) => `out:${x}`, in: (x) => x, quad: 'quad', cubic: 'cubic' });
  const modules = {
    'react-native-reanimated': {
      __esModule: true,
      default: { View: 'ReanimatedView', ScrollView: 'ReanimatedScrollView' },
      makeMutable,
      useSharedValue: (initial) => {
        const ref = useRef(null);
        ref.current ??= makeMutable(initial);
        return ref.current;
      },
      useAnimatedStyle: (worklet) => ({ get current() { return worklet(); } }),
      withTiming: animation('timing'),
      withSpring: animation('spring'),
      withDelay: (delay, next) => Object.assign(next, { delay }),
      cancelAnimation: (shared) => { shared.value = shared.value; },
      runOnJS: (fn) => (...args) => { jsQueue.push(() => fn(...args)); },
      Easing: easing,
    },
    'react-native-gesture-handler': {
      Gesture: { Pan, Native: () => ({ native: true }), Simultaneous: (...gestures) => ({ gestures }) },
      GestureDetector: 'GestureDetector',
      GestureHandlerRootView: 'GestureHandlerRootView',
      State: GESTURE_STATE,
    },
    'react-native-worklets': { scheduleOnRN: (fn, ...args) => { jsQueue.push(() => fn(...args)); } },
  };
  /** 先执行 UI 线程已排队的 JS 回调，再推进一帧，把「动画被取消」的回调送达。 */
  const flush = () => {
    while (jsQueue.length || frameQueue.length) {
      while (jsQueue.length) jsQueue.shift()();
      while (frameQueue.length) frameQueue.shift()();
    }
  };

  /**
   * 单指手势驱动器。
   * @param getGesture 每次都取当前树上的手势，模拟 GestureDetector 重渲染后更新回调。
   * @param settle     每个事件之后让 JS 线程追上（通常是 flush + render）。
   */
  function finger(getGesture, settle = flush) {
    let state = GESTURE_STATE.UNDETERMINED;
    let start = null;
    let last = null;
    let previous = null;
    const handlers = () => getGesture().handlers;
    const payload = (velocity = {}) => ({
      translationX: last.x - start.x, translationY: last.y - start.y,
      velocityX: velocity.x ?? 0, velocityY: velocity.y ?? 0,
    });
    const finish = (next, velocity) => {
      const wasActive = state === GESTURE_STATE.ACTIVE;
      state = next;
      const success = next === GESTURE_STATE.END;
      if (wasActive) handlers().onEnd?.(payload(velocity), success);
      handlers().onFinalize?.(payload(velocity), success);
    };
    const manager = {
      activate() {
        if (state === GESTURE_STATE.ACTIVE) return;
        // PanGestureHandler.activate() 会把位移起点重置到上一个已处理的触点。
        start = previous;
        state = GESTURE_STATE.ACTIVE;
        handlers().onStart?.(payload());
      },
      fail() {
        if (state === GESTURE_STATE.FAILED || state === GESTURE_STATE.END || state === GESTURE_STATE.CANCELLED) return;
        finish(GESTURE_STATE.FAILED);
      },
    };
    const done = () => [GESTURE_STATE.FAILED, GESTURE_STATE.CANCELLED, GESTURE_STATE.END].includes(state);
    const touches = (count = 1) => ({
      state, numberOfTouches: count,
      allTouches: Array.from({ length: count }, (_, id) => ({ id, x: last.x, y: last.y, absoluteX: last.x, absoluteY: last.y })),
    });
    return {
      get active() { return state === GESTURE_STATE.ACTIVE; },
      down(x, y) {
        start = last = previous = { x, y };
        state = GESTURE_STATE.BEGAN;
        handlers().onTouchesDown?.(touches(), manager);
        settle();
        return this;
      },
      secondFinger() {
        if (!done()) handlers().onTouchesDown?.(touches(2), manager);
        settle();
        return this;
      },
      move(x, y = last.y) {
        previous = last;
        last = { x, y };
        if (!done()) handlers().onTouchesMove?.(touches(), manager);
        if (state === GESTURE_STATE.ACTIVE) handlers().onUpdate?.(payload());
        settle();
        return this;
      },
      up(velocity) {
        // Android 在 ACTION_UP 里也会先补发一次 touches move。
        if (!done()) handlers().onTouchesMove?.(touches(), manager);
        if (!done()) finish(state === GESTURE_STATE.ACTIVE ? GESTURE_STATE.END : GESTURE_STATE.FAILED, velocity);
        settle();
        return this;
      },
      cancel() {
        if (!done()) finish(GESTURE_STATE.CANCELLED);
        settle();
        return this;
      },
    };
  }

  return { modules, animations, flush, finger };
}
