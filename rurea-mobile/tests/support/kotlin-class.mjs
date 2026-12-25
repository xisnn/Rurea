import fs from 'node:fs';

const DIR = new URL('../../android/app/src/main/java/com/dshpocket/agent/', import.meta.url);

/**
 * The source of a Kotlin class that is split over several files (`AgentRuntime.kt`,
 * `AgentRuntimeSkills.kt`, …) as one text. Its extension functions read like members, so a check
 * does not depend on which of the files holds a function. A class in a sub-package is named with
 * its folder: `background/BackgroundDisplayController`.
 */
export function kotlinClass(path) {
  const name = path.split('/').pop();
  const dir = new URL(path.slice(0, -name.length) || '.', DIR);
  return fs.readdirSync(dir)
    .filter((file) => file.startsWith(name) && file.endsWith('.kt'))
    .sort((a, b) => a.length - b.length || a.localeCompare(b))
    .map((file) => fs.readFileSync(new URL(file, dir), 'utf8').replaceAll('\r\n', '\n'))
    .join('\n')
    .replaceAll(`fun ${name}.`, 'fun ');
}

/** One function of such a text, from its header to the brace that closes it. */
export function kotlinFunction(source, name) {
  const match = new RegExp(`^( *)[^\\n]*\\bfun ${name}\\([\\s\\S]*?\\n\\1\\}\\n`, 'm').exec(source);
  if (!match) throw new Error(`no function ${name}`);
  return match[0];
}
