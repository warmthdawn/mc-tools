package dev.mcbench;
import com.google.gson.JsonObject;
import dev.mcbenchkube.KubeAdapter;
import dev.mcbenchcrt.CrtAdapter;
import java.util.Map;
import static dev.mcbench.Wire.*;

public final class ScriptSmoke {
    public static final class Example {
        public String add(int amount){throw new AssertionError();}
        public String add(String text){throw new AssertionError();}
        @dev.latvian.mods.rhino.util.HideFromJS public void secret(){}
        @dev.latvian.mods.rhino.util.RemapForJS("testAlias") public void renamed(){}
    }
    static void members(){
        var cx=dev.latvian.mods.rhino.Context.enter();
        var scope=cx.initStandardObjects();
        var view=new Scripts.View(obj("of","Example"));
        KubeAdapter.inspect(view,cx,scope,Example.class,false,new String[]{"Example"});
        int overloads=0;
        boolean alias=false;
        for(var r:view.page.rows){
            var name=str(r.getAsJsonObject(),"id");
            if(name.equals("secret"))throw new AssertionError("hidden method");
            if(name.equals("add"))overloads++;
            if(name.equals("testAlias"))alias=true;
        }
        if(overloads!=2||!alias)throw new AssertionError(view.page.rows);
        System.out.println("Rhino public API: 2 overloads, renamed and hidden members");
    }
    static void check(JsonObject report,boolean good){
        System.out.println(report);
        if(report.getAsJsonArray("diagnostics").isEmpty()!=good)throw new AssertionError(report);
    }
    public static void main(String[] args){
        members();
        var kube=new KubeAdapter();
        var hooks=kube.check("sample.js","ServerEvents.recipes(e => {\n e.remove({id: 'demo:a'})\n e.recipes.create.mixing('a', ['b']).id('demo:b')\n})","server");
        System.out.println(hooks);
        if(hooks.getAsJsonArray("references").size()!=3)throw new AssertionError(hooks);
        check(kube.check("one.js","throw Error('never run')","server"),true);
        check(kube.check("two.js","ServerEvents.recipes(event => {\n  const bad = ;\n})","server"),false);
        check(CrtAdapter.parse("three.zs","val name = 42;",Map.of()),true);
        check(CrtAdapter.parse("four.zs","val name = 42;\nval broken = ;",Map.of()),false);
    }
}
