package dev.mcbenchjs;

import java.io.*;
import java.lang.instrument.*;
import java.net.*;
import java.nio.file.*;
import java.util.*;

// The system loader only sees this JDK-only entry point. Forge and other mods
// may have different versions of Nashorn and ASM on their module paths.
public final class Agent {
    private static ClassFileTransformer project;
    public static Object project(){return project;}

    public static void premain(String args,Instrumentation process) throws Exception {
        var root=Path.of(System.getProperty("mcbench.plugins",""));
        if(!root.isAbsolute()||System.getProperty("mcbench.dir","").isBlank()||project!=null)
            throw new IllegalStateException("Project plugins require a Bench session and an absolute directory");
        URL entry=Agent.class.getProtectionDomain().getCodeSource().getLocation();
        Path deps=Path.of(entry.toURI()).resolveSibling("deps");
        var urls=new ArrayList<>(List.of(entry));
        try(var files=new BufferedReader(new InputStreamReader(Agent.class.getResourceAsStream("/mcbench-libs.txt")))){
            for(String file;(file=files.readLine())!=null;){
                Path path=deps.resolve(file);
                if(!Files.isRegularFile(path))throw new FileNotFoundException(path.toString());
                urls.add(path.toUri().toURL());
            }
        }
        var libs=new URLClassLoader(urls.toArray(URL[]::new),ClassLoader.getPlatformClassLoader());
        project=(ClassFileTransformer)libs.loadClass("dev.mcbenchjs.Project").getConstructor(Path.class).newInstance(root);
        if((boolean)project.getClass().getMethod("hasTransforms").invoke(project))
            process.addTransformer(project,false);
    }
}
