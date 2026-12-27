import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import net.minecraftforge.srgutils.IMappingFile;

// Version-specific client mappings are read locally. No classpath loading of game/mod code.
public final class BuildNames {
    private static void verify(boolean ok, String key) throws IOException {
        if (!ok) throw new IOException("Mismatched Mojang and merged MCP mappings at "+key);
    }

    public static void main(String[] args) throws IOException {
        var dev=IMappingFile.load(new File(args[0]));  // Mojang names -> obfuscated names
        // NeoForge uses official names. Keep the table shape for the internal
        // reader and omit the SRG alias from the public result on that target.
        var run=args[1].equals("-")?dev.reverse():IMappingFile.load(new File(args[1]));
        var dst=Path.of(args[2]);
        int methods=0, fields=0;
        verify(dev.getClasses().size()==run.getClasses().size(),"class count");
        try (var out=Files.newBufferedWriter(dst,StandardCharsets.UTF_8,StandardOpenOption.CREATE_NEW)) {
            // Mojang owner = SRG owner for this Forge target. Method descriptors use internal names.
            for (var named : dev.getClasses()) {
                var raw=named.getMapped();
                var owner=named.getOriginal();
                var srg=run.getClass(raw);
                verify(srg!=null && owner.equals(srg.getMapped()),owner);
                out.write(String.join("\t","C",owner,"","","",raw,"","")+"\n");
                for (var m : named.getMethods()) {
                    var r=srg.getMethod(m.getMapped(),m.getMappedDescriptor());
                    verify(r!=null && m.getDescriptor().equals(r.getMappedDescriptor()),owner+"#"+m.getOriginal());
                    out.write(String.join("\t","M",owner,m.getOriginal(),m.getDescriptor(),r.getMapped(),
                        raw,m.getMapped(),m.getMappedDescriptor())+"\n");
                    ++methods;
                }
                for (var f : named.getFields()) {
                    var r=srg.getField(f.getMapped()); // TSRG2 may omit the field descriptor
                    verify(r!=null && f.getDescriptor().equals(run.remapDescriptor(f.getMappedDescriptor())),
                        owner+"#"+f.getOriginal());
                    out.write(String.join("\t","F",owner,f.getOriginal(),f.getDescriptor(),r.getMapped(),
                        raw,f.getMapped(),f.getMappedDescriptor())+"\n");
                    ++fields;
                }
            }
        }
        System.err.printf("%d classes, %d methods, %d fields%n",dev.getClasses().size(),methods,fields);
    }
}
