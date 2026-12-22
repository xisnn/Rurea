/**
 * Pure TS mirror of Kotlin `ThinkingEffortPolicy`:
 * - Dynamically computes exact reasoning tiers supported by each (protocol, model) pair;
 * - Non-reasoning models return `mode: 'none'` and `tiers: []` so the UI never displays
 *   misleading thinking-effort buttons;
 * - Fixed-on reasoning models (e.g. `deepseek-reasoner`, `qwq`) return `mode: 'fixed_on'`
 *   with a clean badge label and zero bogus effort toggles.
 */
import type { AgentProtocol, AgentThinkingEffort } from './agent';

export type ModelThinkingMode =
  | 'none'
  | 'fixed_on'
  | 'effort'
  | 'effort_with_off'
  | 'budget'
  | 'budget_no_off';

export interface ModelThinkingSpec {
  mode: ModelThinkingMode;
  tiers: readonly AgentThinkingEffort[];
  label: string;
  hint: string;
}

const NON_REASONING_PATTERNS: readonly RegExp[] = [
  /(?:^|-)gpt-4o(?:$|[-.])/,
  /^gpt-4\.1(?:$|[-.])/,
  /^gpt-4-turbo/,
  /^gpt-4(?:$|-\d)/,
  /^gpt-3\.5/,
  /^deepseek-chat(?:$|[-.])/,
  /^claude-3-5-/,
  /^claude-3-(?:opus|sonnet|haiku)/,
  /^claude-2/,
  /^claude-instant/,
  /^gemini-1\.[05]/,
  /^gemini-pro$/,
  /^qwen-(?:plus|max|turbo|long)(?:$|-\d)/,
  /^qwen2(?:\.5)?-/,
  /^glm-4-(?:plus|flash|air|long|0520)/,
  /^glm-3-/,
  /^minimax-text-/,
  /^abab\d/,
];

function normalizedModel(raw: string | null | undefined): string {
  const clean = (raw ?? '').trim().toLowerCase().replace(/^models\//, '');
  const slash = clean.lastIndexOf('/');
  return slash >= 0 ? clean.slice(slash + 1) : clean;
}

/** `[major, minor]` of `claude-sonnet-5-6` or `claude-sonnet-5.6`; a date is not a minor version. */
function claudeVersion(m: string): readonly [number, number] | null {
  const found = /^claude-[a-z]+-(\d{1,2})(?!\d)(?:[-.](\d{1,2})(?!\d))?/.exec(m);
  return found ? [Number(found[1]), Number(found[2] ?? 0)] : null;
}

export function getModelThinkingSpec(
  protocol: AgentProtocol | null | undefined,
  model: string | null | undefined,
): ModelThinkingSpec {
  const m = normalizedModel(model);
  if (!m) {
    return { mode: 'none', tiers: [], label: '', hint: '' };
  }

  if (/^deepseek-(?:flash|pro|v(?:[4-9]|\d\d))(?:$|[-.])/.test(m)) {
    return {
      mode: 'effort',
      tiers: ['auto', 'low', 'high'],
      label: '思考强度',
      hint: '自动：直接回答，反应最快；轻度和深度会先思考再回答',
    };
  }

  if (
    m === 'deepseek-reasoner' ||
    m.startsWith('deepseek-r1') ||
    m.endsWith('-r1') ||
    (/(?:^|-)r1(?:$|[-.])/.test(m) && m.includes('deepseek')) ||
    m.startsWith('qwq')
  ) {
    return {
      mode: 'fixed_on',
      tiers: [],
      label: '内置深度思考',
      hint: '该模型原生内置深度推理，无需手动切换思考档位',
    };
  }

  if (m.startsWith('gemini-2.0-flash') && !m.includes('thinking')) {
    return { mode: 'none', tiers: [], label: '', hint: '' };
  }

  if (!m.includes('thinking') && NON_REASONING_PATTERNS.some((re) => re.test(m))) {
    return { mode: 'none', tiers: [], label: '', hint: '' };
  }

  if (m.startsWith('gpt-5') || m.startsWith('codex')) {
    return {
      mode: 'effort_with_off',
      tiers: ['auto', 'off', 'low', 'medium', 'high'],
      label: '思考强度',
      hint: '按需调节 OpenAI 思考强度，关闭档使用最轻思考',
    };
  }

  if (/^o[134](?:$|[-.])/.test(m)) {
    return {
      mode: 'effort',
      tiers: ['auto', 'low', 'medium', 'high'],
      label: '思考强度',
      hint: 'OpenAI 推理系列支持轻度、均衡与深度思考',
    };
  }

  const claude = claudeVersion(m);
  if (claude && (claude[0] >= 5 || (claude[0] === 4 && claude[1] >= 6))) {
    const canSwitchOff = protocol === 'ANTHROPIC' && claude[0] < 5;
    return {
      mode: canSwitchOff ? 'effort_with_off' : 'effort',
      tiers: canSwitchOff ? ['auto', 'off', 'low', 'medium', 'high'] : ['auto', 'low', 'medium', 'high'],
      label: '思考强度',
      hint: '由 Claude 自己决定何时思考，档位越高想得越深',
    };
  }

  if (
    m === 'claude' ||
    m.startsWith('claude-3-7') ||
    m.startsWith('claude-4') ||
    /^claude-(?:sonnet|opus|haiku)-4/.test(m)
  ) {
    return {
      mode: protocol === 'ANTHROPIC' ? 'budget' : 'effort_with_off',
      tiers: ['auto', 'off', 'low', 'medium', 'high'],
      label: '思考预算',
      hint: '支持按档调节 Claude 扩展思考预算或关闭直出',
    };
  }

  if (m.startsWith('gemini-2.5-flash')) {
    return {
      mode: protocol === 'GEMINI' ? 'budget' : 'effort_with_off',
      tiers: ['auto', 'off', 'low', 'medium', 'high'],
      label: '思考预算',
      hint: 'Gemini 2.5 Flash 支持关闭思考直出或分档调节预算',
    };
  }

  if (
    m.startsWith('gemini-2.5-pro') ||
    m.startsWith('gemini-2.0-flash-thinking') ||
    (m.startsWith('gemini-') && !/^gemini-[12]/.test(m) && m !== 'gemini-pro')
  ) {
    return {
      mode: protocol === 'GEMINI' ? 'budget_no_off' : 'effort',
      tiers: ['auto', 'low', 'medium', 'high'],
      label: '思考深度',
      hint: 'Gemini 推理档位按模型协议映射为思考深度参数',
    };
  }

  if (
    m.startsWith('qwen3') ||
    m.startsWith('glm-z1') ||
    /^glm-4\.[5-9]/.test(m) ||
    /^minimax-m[12]/.test(m) ||
    m.includes('thinking') ||
    m.includes('reasoner')
  ) {
    return {
      mode: 'effort_with_off',
      tiers: ['auto', 'off', 'low', 'medium', 'high'],
      label: '思考强度',
      hint: '支持按任务复杂度调节模型思考强度',
    };
  }

  if (protocol === 'ANTHROPIC' || protocol === 'GEMINI') {
    return {
      mode: 'budget',
      tiers: ['auto', 'off', 'low', 'medium', 'high'],
      label: '思考预算',
      hint: '跟随所选协议映射思考预算参数',
    };
  }

  return {
    mode: 'effort',
    tiers: ['auto', 'low', 'medium', 'high'],
    label: '思考强度',
    hint: '跟随所选协议映射思考强度参数',
  };
}

export function normalizeEffortForModel(
  protocol: AgentProtocol | null | undefined,
  model: string | null | undefined,
  requested: AgentThinkingEffort | null | undefined,
): AgentThinkingEffort | null {
  const spec = getModelThinkingSpec(protocol, model);
  if (spec.tiers.length === 0) return null;
  const current = requested ?? 'auto';
  return spec.tiers.includes(current) ? current : 'auto';
}

export function compactModelLabel(model: string | null | undefined, maxLen = 18): string {
  const raw = (model ?? '').trim().replace(/^models\//, '');
  if (!raw) return '选择模型';
  const tail = raw.includes('/') ? raw.slice(raw.lastIndexOf('/') + 1) : raw;
  return tail.length <= maxLen ? tail : `${tail.slice(0, maxLen - 1)}…`;
}
