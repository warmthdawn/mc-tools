package dev.mcbenchftbquests;

import com.google.gson.*;
import dev.mcbench.ScreenReaders;
import dev.ftb.mods.ftblibrary.ui.*;
import dev.ftb.mods.ftbquests.client.ClientQuestFile;
import dev.ftb.mods.ftbquests.client.gui.quests.*;
import dev.ftb.mods.ftbquests.quest.*;
import dev.ftb.mods.ftbquests.quest.task.Task;
import java.util.*;
import java.util.stream.Collectors;
import net.minecraft.client.gui.screens.Screen;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent;

@Mod("mcbench_ftbquests")
@Mod.EventBusSubscriber(modid="mcbench_ftbquests",value=Dist.CLIENT,bus=Mod.EventBusSubscriber.Bus.MOD)
public final class QuestScreenReader {
    @SubscribeEvent public static void setup(FMLClientSetupEvent event){
        ScreenReaders.register(1,"ftbquests:screen",QuestScreenReader::read);
    }
    private static JsonObject summary(Quest quest,TeamData team,ScreenReaders.View view){
        var data=new JsonObject();
        data.addProperty("id",quest.getCodeString());
        if(team!=null){
            data.addProperty("done",team.isCompleted(quest));
            data.addProperty("canStart",team.canStartTasks(quest));
            data.addProperty("progress",team.getRelativeProgress(quest));
        }
        var deps=new JsonArray();
        quest.streamDependencies().limit(25).forEach(q->{
            if(deps.size()==24)view.truncate();else deps.add(q.getCodeString());
        });
        data.add("dependencies",deps);
        return data;
    }
    private static String shortText(String text,ScreenReaders.View view){
        if(text.length()<=512)return text;
        view.truncate();return text.substring(0,512);
    }
    private static void read(Screen screen,ScreenReaders.View view){
        if(!(screen instanceof ScreenWrapper wrap)||!(wrap.getGui() instanceof QuestScreen gui))return;
        var team=ClientQuestFile.INSTANCE==null?null:ClientQuestFile.INSTANCE.selfTeamData;
        var info=new JsonObject();
        info.addProperty("zoom",gui.getZoom());
        info.addProperty("teamAvailable",team!=null);
        Panel root=gui;
        if(gui.isViewingQuest()&&gui.getViewedQuest()!=null){
            var q=gui.getViewedQuest();
            var detail=summary(q,team,view);
            detail.addProperty("title",shortText(q.getTitle().getString(),view));
            detail.addProperty("subtitle",shortText(q.getSubtitle().getString(),view));
            var text=q.getDescription().stream().map(c->c.getString()).collect(Collectors.joining("\n"));
            detail.addProperty("description",shortText(text,view));
            var tasks=new JsonArray();
            for(var task:q.getTasks()){
                if(tasks.size()>=16){view.truncate();break;}
                var row=task(task,team);
                row.addProperty("title",shortText(task.getTitle().getString(),view));
                tasks.add(row);
            }
            detail.add("tasks",tasks);
            info.add("viewed",detail);
            root=gui.viewQuestPanel;
        }
        if(gui.getContextMenu().isPresent())root=gui.getContextMenu().get();
        view.describe(info);
        walk(root,team,view,0,0,0,new int[]{2048});
    }
    private static JsonObject task(Task task,TeamData team){
        var out=new JsonObject();
        out.addProperty("id",task.getCodeString());out.addProperty("max",task.getMaxProgress());
        if(team!=null){out.addProperty("current",team.getProgress(task));out.addProperty("done",team.isCompleted(task));}
        return out;
    }
    private static Task boundTask(TaskButton button){
        // This library version has no public task getter. Never infer a binding
        // from the order of icons in an independently scrolled panel.
        try{
            var field=TaskButton.class.getDeclaredField("task");
            if(field.trySetAccessible())return (Task)field.get(button);
        }catch(ReflectiveOperationException|RuntimeException ignored){}
        return null;
    }
    private static void walk(Panel parent,TeamData team,ScreenReaders.View view,int dx,int dy,int depth,int[] remaining){
        if(depth>24){view.truncate();return;}
        // FTB applies these offsets only during rendering and input handling.
        // Reconstruct the display coordinates without changing live scroll state.
        int left=parent.getX()+dx,top=parent.getY()+dy;
        if(!parent.isOffset()){dx-=(int)parent.getScrollX();dy-=(int)parent.getScrollY();}
        for(var w:parent.getWidgets()){
            if(--remaining[0]<0){view.truncate();return;}
            if(!w.shouldDraw())continue;
            int x=w.getX()+dx,y=w.getY()+dy,width=w.getWidth(),height=w.getHeight();
            if(w instanceof Panel child){walk(child,team,view,dx,dy,depth+1,remaining);continue;}
            if(parent.getOnlyInteractWithWidgetsInside()&&(x+width/2<left||y+height/2<top
                ||x+width/2>=left+parent.getWidth()||y+height/2>=top+parent.getHeight()))continue;
            if(w instanceof ExpandChaptersButton){
                view.add("hover","Chapters",x,y,width,height,false,null);
                continue;
            }
            if(!(w instanceof Button))continue;
            String kind="button",label=w.getTitle().getString();
            var data=new JsonObject();
            if(w instanceof QuestButton button){
                var target=button.moveAndDeleteFocus();
                Quest q=target instanceof Quest quest?quest:target instanceof QuestLink link?link.getQuest().orElse(null):null;
                if(q==null)continue;
                kind="quest";label=q.getTitle().getString();data=summary(q,team,view);
            }else if(w instanceof TaskButton button){
                kind="task";
                var task=boundTask(button);
                if(task!=null){label=task.getTitle().getString();data=task(task,team);}
                else view.truncate();
            }else if(w instanceof RewardButton button){
                kind="reward";data.addProperty("id",button.reward.getCodeString());
            }
            if(label.isBlank())label=w.getClass().getSimpleName();
            view.add(kind,label,x,y,width,height,w.isEnabled(),data);
        }
    }
}
