package dev.mcbenchdevice;

import java.lang.reflect.*;
import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

// JDK-only bridge for one disposable game JVM. No desktop API, native callback installation or system clipboard.
public final class Input {
    private static final int CURSOR=0x33001,NORMAL=0x34001,DISABLED=0x34003;
    private static final Map<Integer,Integer> modes=new HashMap<>();
    private static final Set<Integer> keys=new TreeSet<>(),buttons=new TreeSet<>();
    private static final Map<String,Listener> listeners=new HashMap<>();
    private static long window;
    private static double x,y;
    private static boolean pending;
    private static String clipboard="";
    private static long warps;
    private record Listener(Object target,Method invoke){}
    private Input(){}
    public static synchronized void creating(){
        if(window!=0)throw new IllegalStateException("Only one virtual game window is allowed");
    }
    public static synchronized void bind(long id){
        if(id==0)return;
        if(window!=0&&window!=id)throw new IllegalStateException("Second game window");
        window=id;
    }
    private static void check(long id){
        if(window==0||id!=window)throw new IllegalArgumentException("Unknown virtual window");
    }
    public static synchronized Object swap(long id,Object next,String kind){
        check(id);
        var previous=listeners.get(kind);
        if(next==null)listeners.remove(kind);
        else try{
            Class<?> type=Class.forName("org.lwjgl.glfw.GLFW"+kind+"CallbackI",false,next.getClass().getClassLoader());
            var invoke=Arrays.stream(type.getMethods()).filter(m->m.getName().equals("invoke")).findFirst().orElseThrow();
            listeners.put(kind,new Listener(next,invoke));
        }catch(ClassNotFoundException e){throw new IllegalStateException(e);}
        return previous==null?null:previous.target();
    }
    private static void send(String kind,Object... arguments){
        var listener=listeners.get(kind);
        if(listener==null)throw new IllegalStateException("Missing "+kind+" callback");
        try{listener.invoke().invoke(listener.target(),arguments);}
        catch(ReflectiveOperationException e){throw new IllegalStateException(kind+" callback failed",e);}
    }
    public static synchronized int glfwGetKey(long id,int key){check(id);return keys.contains(key)?1:0;}
    public static synchronized int glfwGetMouseButton(long id,int b){check(id);return buttons.contains(b)?1:0;}
    public static synchronized void glfwGetCursorPos(long id,double[] a,double[] b){
        check(id);
        if(a!=null)a[0]=x;
        if(b!=null)b[0]=y;
    }
    public static synchronized void glfwGetCursorPos(long id,DoubleBuffer a,DoubleBuffer b){
        check(id);
        if(a!=null)a.put(a.position(),x);
        if(b!=null)b.put(b.position(),y);
    }
    public static synchronized void glfwSetCursorPos(long id,double a,double b){
        check(id);
        if(!Double.isFinite(a)||!Double.isFinite(b))throw new IllegalArgumentException("bad position");
        x=a;y=b;pending=true;warps++;
    }
    public static synchronized int glfwGetInputMode(long id,int k){
        check(id);return modes.getOrDefault(k,k==CURSOR?NORMAL:0);
    }
    public static synchronized void glfwSetInputMode(long id,int k,int value){check(id);modes.put(k,value);}
    public static synchronized void glfwSetClipboardString(long id,CharSequence s){
        if(id!=0)check(id);
        if(s.length()>1048576)throw new IllegalArgumentException("clipboard limit");
        clipboard=s.toString().split("\u0000",2)[0];
    }
    public static synchronized void glfwSetClipboardString(long id,ByteBuffer bytes){
        if(bytes.remaining()>4*1048576)throw new IllegalArgumentException("clipboard limit");
        glfwSetClipboardString(id,StandardCharsets.UTF_8.decode(bytes.duplicate()));
    }
    public static synchronized String glfwGetClipboardString(long id){if(id!=0)check(id);return clipboard;}
    private static int modifiers(){
        int value=0;
        for(int i=0;i<4;i++)if(keys.contains(340+i)||keys.contains(344+i))value|=1<<i;
        return value;
    }
    private static void transition(Set<Integer> held,int code,int action){
        boolean ok=switch(action){
            case 0->held.remove(code);
            case 1->held.add(code);
            case 2->held.contains(code)&&held==keys;
            default->false;
        };
        if(!ok)throw new IllegalArgumentException("Invalid input transition");
    }
    public static synchronized void key(long id,int code,int scan,int action){
        check(id);
        if(code<32||code>348||scan<0)throw new IllegalArgumentException("key");
        transition(keys,code,action);
        send("Key",window,code,scan,action,modifiers());
    }
    public static synchronized void button(long id,int button,int action){
        check(id);
        if(button<0||button>7)throw new IllegalArgumentException("button");
        transition(buttons,button,action);
        send("MouseButton",window,button,action,modifiers());
    }
    public static synchronized void text(long id,String s){
        check(id);
        if(s.length()>512||s.codePoints().anyMatch(c->Character.isISOControl(c)||c>=0xd800&&c<=0xdfff))
            throw new IllegalArgumentException("not plain text");
        s.codePoints().forEach(c->{
            if(listeners.containsKey("CharMods"))send("CharMods",window,c,modifiers());
            else send("Char",window,c);
        });
    }
    public static synchronized void move(long id,double a,double b){
        check(id);
        if(!Double.isFinite(a)||!Double.isFinite(b))throw new IllegalArgumentException("bad position");
        x=a;y=b;pending=false;
        send("CursorPos",window,x,y);
    }
    public static synchronized void scroll(long id,double dx,double dy){
        check(id);
        if(!Double.isFinite(dx)||!Double.isFinite(dy))throw new IllegalArgumentException("scroll");
        send("Scroll",window,dx,dy);
    }
    public static synchronized void pump(long id){
        check(id);
        if(pending&&listeners.containsKey("CursorPos")){pending=false;send("CursorPos",window,x,y);}
    }
    public static synchronized Map<String,Object> state(long id){
        check(id);
        return Map.of("x",x,"y",y,"relative",glfwGetInputMode(id,CURSOR)==DISABLED,
            "keys",List.copyOf(keys),"buttons",List.copyOf(buttons),"modifiers",modifiers(),
            "warps",warps,"callbacks",List.copyOf(new TreeSet<>(listeners.keySet())));
    }
    /** Discard polled state without sending a release to a changed screen. */
    public static synchronized void clear(long id){
        check(id);keys.clear();buttons.clear();pending=false;
    }
}
