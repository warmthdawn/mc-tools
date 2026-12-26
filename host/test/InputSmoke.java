package dev.mcbench;

import dev.mcbenchdevice.Input;
import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static org.lwjgl.glfw.GLFW.*;

// No glfwInit, windows, native event loop or desktop operations.
public final class InputSmoke {
    public static void main(String[] args) throws Exception {
        Class.forName("org.lwjgl.glfw.GLFW",false,InputSmoke.class.getClassLoader());
        if(Integer.getInteger("mcbench.input.routes",0)<30)throw new AssertionError("Missing input adapter");
        long id=1024;
        Input.bind(id);
        var events=new ArrayList<String>();
        glfwSetKeyCallback(id,(w,key,scan,action,mods)->events.add("key/"+key+"/"+action+"/"+mods));
        glfwSetCharModsCallback(id,(w,key,mods)->events.add("text/"+key));
        glfwSetMouseButtonCallback(id,(w,button,action,mods)->events.add("button/"+button+"/"+action+"/"+mods));
        glfwSetCursorPosCallback(id,(w,x,y)->events.add("move/"+x+"/"+y));
        glfwSetScrollCallback(id,(w,x,y)->events.add("scroll/"+y));
        if(glfwGetWindowAttrib(id,GLFW_FOCUSED)!=1)throw new AssertionError();
        Input.key(id,GLFW_KEY_LEFT_SHIFT,0,GLFW_PRESS);
        Input.button(id,GLFW_MOUSE_BUTTON_RIGHT,GLFW_PRESS);
        if(glfwGetKey(id,GLFW_KEY_LEFT_SHIFT)!=1||glfwGetMouseButton(id,1)!=1)throw new AssertionError();
        Input.scroll(id,0,2);
        Input.text(id,"中");
        Input.move(id,50,30);
        glfwSetCursorPos(id,100.5,70);
        double[] x=new double[1];
        var y=DoubleBuffer.allocate(1);
        glfwGetCursorPos(id,x,null);
        glfwGetCursorPos(id,null,y);
        if(x[0]!=100.5||y.get(0)!=70)throw new AssertionError();
        Input.pump(id);
        Input.button(id,1,0);
        Input.key(id,340,0,0);
        var expected=List.of("key/340/1/1","button/1/1/1","scroll/2.0","text/20013",
            "move/50.0/30.0","move/100.5/70.0","button/1/0/1","key/340/0/0");
        if(!events.equals(expected))throw new AssertionError(events);
        glfwSetInputMode(id,GLFW_CURSOR,GLFW_CURSOR_DISABLED);
        if(glfwGetInputMode(id,GLFW_CURSOR)!=GLFW_CURSOR_DISABLED)throw new AssertionError();
        glfwSetClipboardString(id,ByteBuffer.wrap("私有".getBytes(StandardCharsets.UTF_8)));
        if(!glfwGetClipboardString(id).equals("私有"))throw new AssertionError();
        try{Input.creating();throw new AssertionError("Unexpected second window");}
        catch(IllegalStateException ok){}
        try{Input.key(id,340,0,0);throw new AssertionError();}
        catch(IllegalArgumentException ok){}
        var previous=glfwSetKeyCallback(id,(w,key,scan,action,mods)->events.add("chain"));
        if(previous==null)throw new AssertionError("callback chain");
        previous.invoke(id,71,0,1,0);
        if(!events.get(events.size()-1).equals("key/71/1/0"))throw new AssertionError();
        System.out.println("OK: "+Integer.getInteger("mcbench.input.routes")+" virtual routes, "+Input.state(id));
    }
}
