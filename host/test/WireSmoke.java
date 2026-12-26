package dev.mcbench;

import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;
import static dev.mcbench.Wire.*;

public final class WireSmoke {
    public static void main(String[] args) throws Exception {
        AtomicInteger calls=new AtomicInteger();
        listen(Path.of(args[0]),()->(op,a)->switch(op) {
            case "session.describe" -> obj("source","fixture","calls",calls.get());
            case "echo" -> obj("message",str(a,"message"),"call",calls.incrementAndGet());
            case "publish" -> {
                Events.live.add("block.use","server","fixture",a);
                yield obj("published",true);
            }
            case "uncertain" -> throw uncertain();
            default -> throw fail("unsupported");
        });
    }
}
