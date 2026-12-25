import fs from 'node:fs';

const ROOT = new URL('../../', import.meta.url);

/** Screens whose code is spread over several files, main file first. */
const PARTS = {
  'src/components/AgentSidebarDrawer.tsx': ['src/components/AgentSidebarDrawerStyles.ts', 'src/components/useSidebarGesture.ts'],
  'src/screens/MiniAppsScreen.tsx': ['src/screens/MiniAppRunner.tsx', 'src/screens/MiniAppsParts.tsx', 'src/screens/MiniAppsStyles.ts'],
};

/**
 * The source of a screen as one text, so a check does not depend on which of its files holds the
 * code. "Must not contain" checks need this most: on the main file alone they would pass for code
 * that only moved. Any other file is returned as it is.
 */
export function splitSource(file) {
  const main = file.replace(/^\.\.\//, '');
  return [main, ...(PARTS[main] ?? [])]
    .map((part) => fs.readFileSync(new URL(part, ROOT), 'utf8').replaceAll('\r\n', '\n'))
    .join('\n');
}
