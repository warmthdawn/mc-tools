import { spawnSync } from 'node:child_process'
import { fileURLToPath } from 'node:url'
import { printVersion } from './cli.mjs'

export function pythonExecutable() {
  return process.env.MCTOOLS_PYTHON || 'python3'
}

export function pythonCLI(tool) {
  if(printVersion(tool))return
  const python = pythonExecutable()
  const entry = fileURLToPath(new URL('../' + tool + '.py', import.meta.url))
  const result = spawnSync(python, ['-EBs', entry, ...process.argv.slice(2)], {stdio:'inherit',env:{...process.env,MCTOOLS_NODE:process.execPath}})
  if (result.error) console.log(JSON.stringify({ok:false, error: {code:'python_3_11_required',message:result.error.message}}))
  process.exitCode = result.status ?? 2
}
