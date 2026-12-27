import { spawnSync } from 'node:child_process'
import { fileURLToPath } from 'node:url'
import { join } from 'node:path'
import { homedir } from 'node:os'
import { existsSync } from 'node:fs'

export function pythonExecutable() {
  const local = join(homedir(), '.cache/codex-runtimes/codex-primary-runtime/dependencies/python/bin/python3')
  return process.env.MCTOOLS_PYTHON || (existsSync(local) ? local : 'python3')
}

export function pythonCLI(tool) {
  const python = pythonExecutable()
  const entry = fileURLToPath(new URL('../' + tool + '.py', import.meta.url))
  const result = spawnSync(python, ['-EBs', entry, ...process.argv.slice(2)], {stdio:'inherit',env:{...process.env,MCTOOLS_NODE:process.execPath}})
  if (result.error) console.log(JSON.stringify({ok:false, error: {code:'python_3_11_required',message:result.error.message}}))
  process.exitCode = result.status ?? 2
}
