package dev.mcbenchinput;

import java.lang.instrument.*;
import java.net.*;
import java.nio.file.*;
import java.util.*;

// Installed only at JVM startup for mcenv's opt-in test profile.
public final class Agent {
    public static void premain(String args,Instrumentation process) throws Exception {
        if(System.getProperty("mcbench.dir","").isBlank()||!Boolean.getBoolean("mcbench.virtual"))
            throw new IllegalStateException("Virtual input requires a Bench session");
        Class.forName("dev.mcbenchdevice.Input",true,null);
        var self=Agent.class.getProtectionDomain().getCodeSource().getLocation();
        var asm=Path.of(self.toURI()).resolveSibling("deps/asm-9.7.1.jar");
        if(!Files.isRegularFile(asm))throw new IllegalStateException("Missing "+asm);
        var libraries=new URLClassLoader(new URL[]{self,asm.toUri().toURL()},ClassLoader.getPlatformClassLoader());
        var router=(ClassFileTransformer)libraries.loadClass("dev.mcbenchinput.Router").getConstructor().newInstance();
        if(Arrays.stream(process.getAllLoadedClasses()).anyMatch(c->c.getName().equals("org.lwjgl.glfw.GLFW")))
            throw new IllegalStateException("GLFW already initialized");
        process.addTransformer(router,false);
    }
}
