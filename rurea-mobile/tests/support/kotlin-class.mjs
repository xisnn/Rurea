import fs from 'node:fs';

const DIR = new URL('../../android/app/src/main/java/com/dshpocket/agent/', import.meta.url);

/**
 * The source of a Kotlin class that is split over several files (`AgentRuntime.kt`,
 * `AgentRuntimeSkills.kt`, …) as one text. Its extension functions read like members, so a check
 * does not depend on which of the files holds a function.
 */
export function kotlinClass(name) {
  return fs.readdirSync(DIR)
    .filter((file) => file.startsWith(name) && file.endsWith('.kt'))
    .sort((a, b) => a.length - b.length || a.localeCompare(b))
    .map((file) => fs.readFileSync(new URL(file, DIR), 'utf8').replaceAll('\r\n', '\n'))
    .join('\n')
    .replaceAll(`fun ${name}.`, 'fun ');
}

/** One function of such a text, from its header to the brace that closes it. */
export function kotlinFunction(source, name) {
  const match = new RegExp(`^( *)[^\\n]*\\bfun ${name}\\([\\s\\S]*?\\n\\1\\}\\n`, 'm').exec(source);
  if (!match) throw new Error(`no function ${name}`);
  return match[0];
}
