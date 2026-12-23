import { isDefaultTitle } from '../core/agentPersistence';
import { tr } from './uiSettings';

/** 改名框里放什么：没起过名的显示当前语言的「新对话」，原样留着就不算改名。 */
export function titleForEditing(title: string): string {
  return isDefaultTitle(title) ? tr(title) : title;
}
