import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import {spawn} from 'node:child_process';

/** Chrome or Edge on this computer. The page script depends on layout and navigation, which no imitation has. */
export const browserPath = (() => {
  const under = (base, ...rest) => base && path.join(base, ...rest);
  return [
    process.env.CHROME_PATH, '/usr/bin/google-chrome', '/usr/bin/chromium', '/usr/bin/chromium-browser',
    '/Applications/Google Chrome.app/Contents/MacOS/Google Chrome',
    ...[process.env['ProgramFiles(x86)'], process.env.ProgramFiles, process.env.LOCALAPPDATA].flatMap(base => [
      under(base, 'Google/Chrome/Application/chrome.exe'), under(base, 'Microsoft/Edge/Application/msedge.exe'),
    ]),
  ].find(file => file && fs.existsSync(file));
})();

/** CI always has Chrome, so a missing browser fails there instead of passing in silence. */
export const skipWithoutBrowser = browserPath || process.env.CI ? false : 'no Chrome or Edge on this computer';

/** Loads one address with no way out to the network and returns the page as it stands afterwards. */
export async function loadPage(address) {
  if (!browserPath) throw new Error('this test needs Chrome or Edge');
  const profile = fs.mkdtempSync(path.join(os.tmpdir(), 'rurea-browser-test-'));
  try {
    return await new Promise((resolve, reject) => {
      const child = spawn(browserPath, [
        '--headless=new', '--disable-gpu', '--no-first-run', '--disable-extensions',
        '--host-resolver-rules=MAP * ~NOTFOUND , EXCLUDE 127.0.0.1',
        ...(process.platform === 'linux' ? ['--no-sandbox'] : []),
        `--user-data-dir=${profile}`, '--dump-dom', address,
      ], {timeout: 60_000});
      let page = '', log = '';
      child.stdout.setEncoding('utf8').on('data', part => { page += part; });
      child.stderr.setEncoding('utf8').on('data', part => { log += part; });
      child.on('error', reject);
      child.on('close', () => page ? resolve(page) : reject(new Error(`the browser gave no page: ${log.slice(-2000)}`)));
    });
  } finally {
    fs.rmSync(profile, {recursive: true, force: true, maxRetries: 10, retryDelay: 200});
  }
}
