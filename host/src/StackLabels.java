package dev.mcbench;

import com.google.gson.JsonObject;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.world.item.ItemStack;
import static dev.mcbench.Wire.obj;

/** Read one actual stack on the game thread. A slot identifies an observation, not a permanent subtype. */
public final class StackLabels {
    private StackLabels() {}
    public static JsonObject read(ItemStack stack, String location, String locale) {
        if (stack.m_41619_()) throw new IllegalArgumentException("empty stack");
        var item=stack.m_41720_();
        var registry=BuiltInRegistries.f_257033_;
        var key=registry.m_7981_(item);
        if (key==null || registry.m_7745_(key)!=item) throw new IllegalArgumentException("unregistered item");
        var name=stack.m_41786_();
        var row=obj("registry","minecraft:item","id",key.toString(),"variant",location,
            "locale",locale,"label",name.getString());
        if (name.m_214077_() instanceof TranslatableContents t) row.addProperty("displayKey",t.m_237508_());
        return row;
    }
}
