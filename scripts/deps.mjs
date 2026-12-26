import { artifacts, dependency, minecraftHome } from '../src/java/runtime.mjs'
import { cli, parse } from '../src/common/cli.mjs'

await cli('deps', args=>{
  const {values:o,positionals}=parse(args,['mc-home'],['fetch'])
  if(o.help){console.log('node scripts/deps.mjs [--mc-home DIR] [--fetch]');return}
  if(positionals.length)throw Error('不接受位置参数')
  for(const key of Object.keys(artifacts)) console.log(dependency(key,minecraftHome(o),true,o.fetch))
})
