package dev.mcbenchinput;

import java.lang.instrument.ClassFileTransformer;
import java.security.ProtectionDomain;
import java.util.*;
import org.objectweb.asm.*;
import static org.objectweb.asm.Opcodes.*;

// Route only LWJGL 3.3.1's public Java input boundary in this process.
// Window creation, polling, framebuffer and rendering continue through the native implementation.
public final class Router implements ClassFileTransformer {
    private static final String GLFW="org/lwjgl/glfw/GLFW",DEVICE="dev/mcbenchdevice/Input";
    private static final Set<String> CALLBACKS=Set.of("Key","MouseButton","Char","CharMods","CursorPos","Scroll","CursorEnter","WindowFocus","Drop");
    private static final Set<String> REDIRECT=Set.of(
        "glfwGetKey(JI)I","glfwGetMouseButton(JI)I","glfwGetInputMode(JI)I","glfwSetInputMode(JII)V",
        "glfwGetCursorPos(J[D[D)V","glfwGetCursorPos(JLjava/nio/DoubleBuffer;Ljava/nio/DoubleBuffer;)V",
        "glfwSetCursorPos(JDD)V","glfwSetClipboardString(JLjava/nio/ByteBuffer;)V",
        "glfwSetClipboardString(JLjava/lang/CharSequence;)V","glfwGetClipboardString(J)Ljava/lang/String;");
    private static final Set<String> IGNORE=Set.of(
        "glfwShowWindow(J)V","glfwFocusWindow(J)V","glfwRequestWindowAttention(J)V","glfwSetCursor(JJ)V",
        "glfwRestoreWindow(J)V","glfwMaximizeWindow(J)V","glfwIconifyWindow(J)V","nglfwSetClipboardString(JJ)V",
        "nglfwGetClipboardString(J)J","nglfwGetCursorPos(JJJ)V");
    private static final Set<String> WINDOW=Set.of("nglfwCreateWindow(IIJJJ)J","glfwGetWindowAttrib(JI)I","glfwSetWindowMonitor(JJIIIII)V");
    @Override public byte[] transform(ClassLoader loader,String name,Class<?> old,ProtectionDomain domain,byte[] bytes){
        if(!GLFW.equals(name))return null;
        try{
            var reader=new ClassReader(bytes);
            var writer=new ClassWriter(reader,ClassWriter.COMPUTE_MAXS);
            var done=new HashSet<String>();
            var callbacks=new HashSet<String>();
            reader.accept(new ClassVisitor(ASM9,writer){
                @Override public MethodVisitor visitMethod(int access,String name,String desc,String signature,String[] exceptions){
                    var out=super.visitMethod(access,name,desc,signature,exceptions);
                    String key=name+desc;
                    if((access&ACC_STATIC)==0)return out;
                    if(WINDOW.contains(key)){
                        done.add(key);
                        return new Window(out,name);
                    }
                    if(REDIRECT.contains(key)||IGNORE.contains(key)){
                        done.add(key);
                        out.visitCode();
                        if(REDIRECT.contains(key)){
                            int index=0;
                            for(var type:Type.getArgumentTypes(desc)){
                                out.visitVarInsn(type.getOpcode(ILOAD),index);
                                index+=type.getSize();
                            }
                            out.visitMethodInsn(INVOKESTATIC,DEVICE,name,desc,false);
                        }else if(desc.endsWith("J"))out.visitInsn(LCONST_0);
                        out.visitInsn(Type.getReturnType(desc).getOpcode(IRETURN));
                        out.visitMaxs(0,0);out.visitEnd();
                        return null;
                    }
                    if(name.startsWith("glfwSet")&&name.endsWith("Callback")){
                        String kind=name.substring(7,name.length()-8);
                        if(!CALLBACKS.contains(kind))return out;
                        String c=GLFW+kind+"Callback";
                        if(!desc.equals("(JL"+c+"I;)L"+c+";"))throw new IllegalStateException(desc);
                        callbacks.add(kind);
                        out.visitCode();
                        out.visitVarInsn(LLOAD,0);
                        out.visitVarInsn(ALOAD,2);
                        out.visitLdcInsn(kind);
                        out.visitMethodInsn(INVOKESTATIC,DEVICE,"swap","(JLjava/lang/Object;Ljava/lang/String;)Ljava/lang/Object;",false);
                        Label empty=new Label();
                        out.visitInsn(DUP);
                        out.visitJumpInsn(IFNULL,empty);
                        out.visitTypeInsn(CHECKCAST,c+"I");
                        out.visitMethodInsn(INVOKESTATIC,c,"create","(L"+c+"I;)L"+c+";",false);
                        out.visitInsn(ARETURN);
                        out.visitLabel(empty);
                        out.visitFrame(F_SAME1,0,null,1,new Object[]{"java/lang/Object"});
                        out.visitInsn(POP);out.visitInsn(ACONST_NULL);out.visitInsn(ARETURN);
                        out.visitMaxs(0,0);out.visitEnd();
                        return null;
                    }
                    return out;
                }
            },0);
            var required=new HashSet<>(WINDOW);
            required.addAll(REDIRECT);required.addAll(IGNORE);
            required.removeAll(done);
            if(!required.isEmpty()||!callbacks.equals(CALLBACKS))
                throw new IllegalStateException("Incompatible LWJGL, missing "+required+", callbacks "+callbacks);
            byte[] result=writer.toByteArray();
            System.setProperty("mcbench.input.routes",Integer.toString(done.size()+callbacks.size()));
            return result;
        }catch(Throwable e){
            // The instrumentation API ignores a thrown transformer error. Fail this class load before creating a window.
            System.err.println("[mcbench] Cannot initialize virtual input: "+e);
            return new byte[0];
        }
    }
    private static final class Window extends MethodVisitor {
        final String name;
        Window(MethodVisitor out,String name){super(ASM9,out);this.name=name;}
        @Override public void visitCode(){
            super.visitCode();
            if(name.equals("nglfwCreateWindow")){
                mv.visitMethodInsn(INVOKESTATIC,DEVICE,"creating","()V",false);
                for(int hint:new int[]{0x20004,0x20001,0x2000C}){
                    mv.visitLdcInsn(hint);mv.visitInsn(ICONST_0);
                    mv.visitMethodInsn(INVOKESTATIC,GLFW,"glfwWindowHint","(II)V",false);
                }
                mv.visitInsn(LCONST_0);mv.visitVarInsn(LSTORE,4);
            }else if(name.equals("glfwSetWindowMonitor")){
                mv.visitInsn(LCONST_0);mv.visitVarInsn(LSTORE,2);
            }else{
                Label ordinary=new Label();
                mv.visitVarInsn(ILOAD,2);mv.visitLdcInsn(0x20001);
                mv.visitJumpInsn(IF_ICMPNE,ordinary);
                mv.visitInsn(ICONST_1);mv.visitInsn(IRETURN);
                mv.visitLabel(ordinary);mv.visitFrame(F_SAME,0,null,0,null);
            }
        }
        @Override public void visitInsn(int opcode){
            if(name.equals("nglfwCreateWindow")&&opcode==LRETURN){
                mv.visitInsn(DUP2);
                mv.visitMethodInsn(INVOKESTATIC,DEVICE,"bind","(J)V",false);
            }
            super.visitInsn(opcode);
        }
    }
}
