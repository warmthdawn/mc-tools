import {mcbench} from 'mc-tools'

const host=await mcbench.connect()
try{
  const session=await host.query.session()
  const out={session}
  if(session.operations.includes('player.stack')){
    out.held=await host.play.stack({hand:'main'})
    if(!out.held.empty){
      out.defaultSample=await host.query.client.item({id:out.held.id})
      out.tags=await host.query.server.tag({entry:out.held.id,registry:'item'})
    }
  }
  console.log(JSON.stringify(out))
}finally{host.close()}
