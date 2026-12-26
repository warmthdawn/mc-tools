import java.util.*;
import javax.tools.*;
import com.sun.source.tree.*;
import com.sun.source.util.*;
import java.net.URI;
import java.nio.charset.StandardCharsets;

/** Parse only. No annotation processing, class loading or Java execution. */
public final class Extract {
    public static void main(String[] args) throws Exception {
        String code=new String(System.in.readAllBytes(),StandardCharsets.UTF_8);
        var source=new SimpleJavaFileObject(URI.create("string:///Input.java"),JavaFileObject.Kind.SOURCE){
            public CharSequence getCharContent(boolean ignore){return code;}
        };
        var compiler=ToolProvider.getSystemJavaCompiler();
        var task=(JavacTask)compiler.getTask(null,null,d->{},List.of("-proc:none"),null,List.of(source));
        var positions=Trees.instance(task).getSourcePositions();
        var pieces=new ArrayList<String>();
        for(var unit:task.parse()){
            new TreeScanner<Void,Void>(){
                public Void visitMethod(MethodTree node,Void data) {
                    boolean selected=args[0].equals("annotation")?
                        node.getModifiers().getAnnotations().stream().anyMatch(a->
                            a.getAnnotationType().toString().equals(args[1]) ||
                            a.getAnnotationType().toString().equals("dev.mctools."+args[1])):
                        node.getName().contentEquals(args[1]);
                    if(selected){
                        int start=(int)positions.getStartPosition(unit,node), end=(int)positions.getEndPosition(unit,node);
                        if(start>=0 && end>start){
                            var text=code.substring(start,end);
                            if(args[0].equals("annotation"))
                                text=text.replaceAll("@(?:dev\\.mctools\\.)?"+args[1]+"(?:\\(\\))?\\s*", "");
                            pieces.add(text);
                        }
                    }
                    return super.visitMethod(node,data);
                }
            }.scan(unit,null);
        }
        if(pieces.isEmpty())throw new IllegalArgumentException("method is absent from Java output; try --bytecode");
        System.out.print(String.join("\n\n",pieces)+"\n");
    }
}
