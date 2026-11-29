package com.elfmcys.yesstevemodel.client.compat.touhoulittlemaid.event;

import com.elfmcys.yesstevemodel.client.compat.touhoulittlemaid.TouhouMaidCompat;
import com.elfmcys.yesstevemodel.client.gui.TouhouMaidModelScreen;
import com.github.tartaricacid.touhoulittlemaid.compat.ysm.event.OpenYsmMaidScreenEvent;
import net.minecraft.client.Minecraft;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;
import net.neoforged.bus.api.SubscribeEvent;

@OnlyIn(Dist.CLIENT)
public final class MaidScreenEvent {
    @SubscribeEvent
    public void onOpenMaidScreen(OpenYsmMaidScreenEvent event) {
        // 不再用 capability 做门槛：TouhouMaidModelScreen 内部对 cap 为 null 已经做了兜底，
        // 这样即使 capability 机制出问题，TLM 的按钮也不会变成“点了没反应”。
        if (!TouhouMaidCompat.isLoaded()) {
            return;
        }
        Minecraft.getInstance().setScreen(new TouhouMaidModelScreen(event.getMaid()));
    }
}
