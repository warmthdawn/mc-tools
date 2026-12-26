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
        var miss=new Scripts.View(obj("of","Example","id","testAlisa"));
        KubeAdapter.inspect(miss,cx,scope,Example.class,false,new String[]{"Example"});
        if(!miss.page.rows.isEmpty()||!miss.suggestions().equals(java.util.List.of("testAlias")))
            throw new AssertionError(miss.suggestions());
        System.out.println("Rhino public API: 2 overloads, renamed and hidden members, exact miss with suggestion");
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
        var nested=kube.check("sample.js","ServerEvents.recipes(e => { e.custom({}).idd('demo:test') })","server");
        var calls=nested.getAsJsonArray("references");
        if(calls.size()!=3||!calls.get(2).toString().contains("ServerEvents.recipes/custom")||
           !calls.get(2).toString().contains("idd"))throw new AssertionError(nested);
        var literal=kube.check("r.js","ServerEvents.recipes(e=>{ e.custom({type:'a:b', values:[-2, true, null, {x: 0.1}]}).id('a:id'); e.custom({type:compute()}) })","server");
        var refs=literal.getAsJsonArray("references");
        var custom=refs.get(1).getAsJsonObject();
        if(!custom.has("inlineRecipe")||!str(custom,"recipeId").equals("a:id")||
            custom.getAsJsonObject("inlineRecipe").getAsJsonArray("values").size()!=4||
            !refs.get(3).getAsJsonObject().has("dynamicRecipe"))throw new AssertionError(literal);
        System.out.println("Literal recipe extracted, dynamic recipe left untouched");
        var many=kube.check("sample.js","ServerEvents.recipes(e => { "+"e.remove({});".repeat(66)+"})","server");
        if(!many.has("referencesTruncated")||many.getAsJsonArray("references").size()!=64)throw new AssertionError(many);
        check(kube.check("one.js","throw Error('never run')","server"),true);
        check(kube.check("two.js","ServerEvents.recipes(event => {\n  const bad = ;\n})","server"),false);
        check(CrtAdapter.parse("three.zs","val name = 42;",Map.of()),true);
        check(CrtAdapter.parse("four.zs","val name = 42;\nval broken = ;",Map.of()),false);
    }
}
