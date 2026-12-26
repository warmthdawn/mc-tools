import { spawnSync } from 'node:child_process'
import { fileURLToPath } from 'node:url'
import { join } from 'node:path'
import { homedir } from 'node:os'
import { existsSync } from 'node:fs'

export function pythonCLI(tool) {
  const local = join(homedir(), '.cache/codex-runtimes/codex-primary-runtime/dependencies/python/bin/python3')
  const python = process.env.MCTOOLS_PYTHON || (existsSync(local) ? local : 'python3')
  const entry = fileURLToPath(new URL('../' + tool + '.py', import.meta.url))
  const result = spawnSync(python, ['-EBs', entry, ...process.argv.slice(2)], {stdio: 'inherit'})
  if (result.error) console.log(JSON.stringify({ok:false, error: {code:'python_3_11_required',message:result.error.message}}))
  process.exitCode = result.status ?? 2
}
