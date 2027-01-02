/**
 * 中文输入法会把地址里的「: / .」打成「：、。」。这些字在网址里没有别的意思，直接改成对应的符号，
 * 不去怪用户「必须使用 HTTPS」。
 */
export function tidyModelAddress(value: string): string {
  return value.normalize('NFKC').replace(/。/g, '.').replace(/、/g, '/').replace(/\s+/g, '');
}

const LOCAL = ['127.0.0.1', 'localhost', '::1', '[::1]'];

/** 地址哪里不对；能用就是 null。入参先过一遍 tidyModelAddress */
export function modelAddressProblem(address: string): string | null {
  if (!address) return '请先填写服务地址';
  if (!/^https?:\/\//i.test(address)) return '服务地址要以 https:// 开头，例如 https://你的地址/v1';
  let parsed: URL;
  try {
    parsed = new URL(address);
  } catch {
    return '这个地址打不开，请对照服务商给的地址再看一遍';
  }
  if (parsed.protocol === 'https:' || LOCAL.includes(parsed.hostname)) return null;
  return '服务地址必须使用 HTTPS；仅本地测试可用 localhost / 127.0.0.1';
}
