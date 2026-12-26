import {mkdtempDisposableSync, writeFileSync, mkdirSync} from 'node:fs'
import {tmpdir} from 'node:os'
import {join} from 'node:path'
import {execute,jdk} from '../src/java/runtime.mjs'

export function classes(t) {
  const lab=mkdtempDisposableSync(join(tmpdir(),'mcjava 测试 '))
  t.after(()=>lab.remove())
  const jar=join(lab.path,'sample.jar'), source=join(lab.path,'sample-sources.jar')
  const folder=join(lab.path,'demo')
  mkdirSync(folder)
  const file=join(folder,'Demo.java')
  writeFileSync(file,`package demo;
interface Count { int count(); }
public class Demo implements Count {
    public int amount = 3;
    @Deprecated public int count() { return amount; }
    public int count(int factor) { return amount * factor; }
    public static class Sub extends Demo {
        @Override public int count() { return super.count() + 1; }
    }
    public int use(Demo other) { return other.count(2); }
    public java.util.function.IntSupplier ref() { return this::count; }
}`)
  execute(jdk('javac'),['--release','17','-proc:none','-g',file])
  execute(jdk('jar'),['cf',jar,'demo/Demo.class','demo/Count.class','demo/Demo$Sub.class'],{cwd:lab.path})
  execute(jdk('jar'),['cf',source,'demo/Demo.java'],{cwd:lab.path})
  return {jar,source,path:jar+'!/demo/Demo.class',dir:lab.path}
}
