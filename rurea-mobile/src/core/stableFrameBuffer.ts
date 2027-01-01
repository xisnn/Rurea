export type FrameSlot = 0 | 1;

export interface StableFrameBuffer {
  slots: readonly [string | null, string | null];
  activeSlot: FrameSlot | null;
  pendingSlot: FrameSlot | null;
  queuedFrame: string | null;
  /** The slot holds its picture already. Handed the same one again, an image does not load and never reports back. */
  loaded: readonly [boolean, boolean];
}

export function stableFrameUri(frame: string): string {
  if (frame.startsWith('data:')) return frame;
  const mime = frame.startsWith('/9j/') ? 'image/jpeg' : 'image/png';
  return `data:${mime};base64,${frame}`;
}

export function createStableFrameBuffer(): StableFrameBuffer {
  return { slots: [null, null], activeSlot: null, pendingSlot: null, queuedFrame: null, loaded: [false, false] };
}

function withSlot(loaded: StableFrameBuffer['loaded'], slot: FrameSlot, value: boolean): StableFrameBuffer['loaded'] {
  return slot === 0 ? [value, loaded[1]] : [loaded[0], value];
}

function loadFrame(state: StableFrameBuffer, frame: string, slot: FrameSlot): StableFrameBuffer {
  if (state.slots[slot] === frame) {
    // A blinking cursor: the screen goes back and forth between the same two pictures.
    return state.loaded[slot]
      ? { ...state, activeSlot: slot, pendingSlot: null, queuedFrame: null }
      : { ...state, pendingSlot: slot, queuedFrame: null };
  }
  const slots: [string | null, string | null] = [...state.slots];
  slots[slot] = frame;
  return { ...state, slots, pendingSlot: slot, queuedFrame: null, loaded: withSlot(state.loaded, slot, false) };
}

export function receiveStableFrame(state: StableFrameBuffer, frame: string): StableFrameBuffer {
  if (state.activeSlot !== null && frame === state.slots[state.activeSlot]) {
    return { ...state, pendingSlot: null, queuedFrame: null };
  }
  if (state.pendingSlot === null) {
    return loadFrame(state, frame, state.activeSlot === 0 ? 1 : 0);
  }
  if (frame === state.slots[state.pendingSlot]) return { ...state, queuedFrame: null };
  if (frame === state.queuedFrame) return state;
  return { ...state, queuedFrame: frame };
}

export function completeStableFrame(state: StableFrameBuffer, slot: FrameSlot, frame: string): StableFrameBuffer {
  if (state.slots[slot] !== frame) return state;
  const loaded = withSlot(state.loaded, slot, true);
  // Nobody waits for it any more, but it is there and may be wanted again.
  if (state.pendingSlot !== slot) return state.loaded[slot] ? state : { ...state, loaded };
  const activated = { ...state, activeSlot: slot, pendingSlot: null, loaded };
  return state.queuedFrame === null ? activated : loadFrame(activated, state.queuedFrame, slot === 0 ? 1 : 0);
}

export function failStableFrame(state: StableFrameBuffer, slot: FrameSlot, frame: string): StableFrameBuffer {
  if (state.slots[slot] !== frame || state.activeSlot === slot) return state;
  const slots: [string | null, string | null] = [...state.slots];
  slots[slot] = null;
  const loaded = withSlot(state.loaded, slot, false);
  if (state.pendingSlot !== slot) return { ...state, slots, loaded };
  const failed = { ...state, slots, pendingSlot: null, loaded };
  return state.queuedFrame === null
    ? { ...failed, queuedFrame: null }
    : loadFrame(failed, state.queuedFrame, state.activeSlot === 0 ? 1 : 0);
}
