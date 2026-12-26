package dev.mcbenchkube;

import com.google.gson.*;
import java.util.*;
import dev.latvian.mods.rhino.Context;
import dev.latvian.mods.rhino.Parser;
import dev.latvian.mods.rhino.Token;
import dev.latvian.mods.rhino.ast.*;
import static dev.mcbench.Scripts.data;

// Recognize direct event registration and calls on the callback argument.
// Never infer types through aliases, computed expressions, nested scopes or mutable variables.
final class References {
    private final JsonArray result=new JsonArray();
    private final String text;
    private final String stage;
    private References(String text,String stage){this.text=text;this.stage=stage;}
    static JsonArray read(String path,String text,String stage){
        var reader=new References(text,stage);
        var root=new Parser(Context.enter()).parse(text,path,1);
        for(var statement:root){
            if(reader.result.size()>64)break;
            if(!(statement instanceof ExpressionStatement expr)||!(expr.getExpression() instanceof FunctionCall call))continue;
            var names=parts(call.getTarget());
            if(names.size()!=2||!names.get(0).endsWith("Events"))continue;
            String id=String.join(".",names);
            reader.add(call,"events",id,null,call.getArguments().size());
            for(var arg:call.getArguments()){
                if(!(arg instanceof FunctionNode fn)||fn.getParams().isEmpty()||!(fn.getParams().get(0) instanceof Name param))continue;
                for(var line:fn.getBody()){
                    if(line instanceof ExpressionStatement e)reader.callback(e.getExpression(),param.getIdentifier(),id);
                    if(line instanceof ReturnStatement ret)reader.callback(ret.getReturnValue(),param.getIdentifier(),id);
                }
            }
        }
        return reader.result;
    }
    // Only immutable literal syntax is converted. Never evaluate a getter, expression or variable.
    private int remaining=16384;
    private JsonElement literal(AstNode node,int depth){
        if(depth>32||--remaining<0)return null;
        if(node instanceof StringLiteral s)return new JsonPrimitive(s.getValue());
        if(node instanceof KeywordLiteral k)return switch(k.getType()){
            case Token.TRUE -> new JsonPrimitive(true);
            case Token.FALSE -> new JsonPrimitive(false);
            case Token.NULL -> JsonNull.INSTANCE;
            default -> null;
        };
        if(node instanceof NumberLiteral n&&Double.isFinite(n.getNumber()))return new JsonPrimitive(n.getNumber());
        if(node instanceof UnaryExpression u&&u.getOperator()==Token.NEG&&u.getOperand() instanceof NumberLiteral n
            &&Double.isFinite(n.getNumber()))return new JsonPrimitive(-n.getNumber());
        if(node instanceof ArrayLiteral array){
            var out=new JsonArray();
            for(var elem:array.getElements()){
                var value=literal(elem,depth+1);
                if(value==null)return null;
                out.add(value);
            }
            return out;
        }
        if(node instanceof ObjectLiteral object){
            var out=new JsonObject();
            for(var property:object.getElements()){
                if(property.isMethod()||property.getType()!=Token.COLON)return null;
                var key=property.getLeft();
                String name=key instanceof Name n?n.getIdentifier():key instanceof StringLiteral s?s.getValue():null;
                if(name==null||name.equals("__proto__")||out.has(name))return null;
                var value=literal(property.getRight(),depth+1);
                if(value==null)return null;
                out.add(name,value);
            }
            return out;
        }
        return null;
    }
    private record Link(AstNode location,String name,FunctionCall call){}
    private void recipe(JsonObject ref,FunctionCall call,Collection<Link> chain){
        if(ref==null||call.getArguments().size()!=1)return;
        var body=literal(call.getArguments().get(0),0);
        if(body!=null&&body.isJsonObject())ref.add("inlineRecipe",body);
        else ref.addProperty("dynamicRecipe",true);
        for(var link:chain)if(link.name().equals("id")&&link.call().getArguments().size()==1
                &&link.call().getArguments().get(0) instanceof StringLiteral value)
            ref.addProperty("recipeId",value.getValue());
    }
    private void callback(AstNode node,String param,String event){
        var suffix=new ArrayDeque<Link>();
        for(int n=0;n<8&&node instanceof FunctionCall call;n++){
            var target=call.getTarget();
            var names=parts(target);
            var site=target instanceof PropertyGet prop?prop.getProperty():target;
            if(names.size()==2&&names.get(0).equals(param)){
                String of=event;
                suffix.addFirst(new Link(site,names.get(1),call));
                for(var link:suffix){
                    var ref=add(link.location(),"members",link.name(),of,link.call().getArguments().size());
                    if(of.equals("ServerEvents.recipes")&&link.name().equals("custom"))recipe(ref,link.call(),suffix);
                    if(of.chars().filter(ch->ch=='/').count()>=5||link.name().contains("/"))break;
                    of+="/"+link.name();
                }
                return;
            }
            if(names.size()==4&&names.get(0).equals(param)&&names.get(1).equals("recipes")&&event.equals("ServerEvents.recipes")){
                var ref=add(site,"recipe",names.get(2)+":"+names.get(3),null,call.getArguments().size());
                recipe(ref,call,suffix);
                return;
            }
            if(!(target instanceof PropertyGet next)||!(next.getTarget() instanceof FunctionCall))return;
            suffix.addFirst(new Link(site,next.getProperty().getIdentifier(),call));
            node=next.getTarget();
        }
    }
    private static List<String> parts(AstNode node){
        var names=new LinkedList<String>();
        while(names.size()<6){
            if(node instanceof Name name){names.addFirst(name.getIdentifier());return names;}
            if(node instanceof PropertyGet p){names.addFirst(p.getProperty().getIdentifier());node=p.getTarget();}
            else if(node instanceof ElementGet e&&e.getElement() instanceof StringLiteral l){
                names.addFirst(l.getValue());node=e.getTarget();
            }else break;
        }
        return List.of();
    }
    private JsonObject add(AstNode node,String topic,String id,String of,int arity){
        if(result.size()>64||id.length()>512)return null;
        int offset=Math.max(0,Math.min(text.length(),node.getAbsolutePosition()));
        int start=text.lastIndexOf('\n',offset-1)+1;
        var args=data("id",id);
        if(of!=null)args.addProperty("of",of);
        if(!topic.equals("recipe"))args.addProperty("stage",stage);
        var ref=data("lookup",data("source","kubejs","topic",topic,"args",args),
            "arity",arity,"line",text.substring(0,offset).chars().filter(c->c=='\n').count()+1,"column",offset-start+1);
        result.add(ref);
        return ref;
    }
}
