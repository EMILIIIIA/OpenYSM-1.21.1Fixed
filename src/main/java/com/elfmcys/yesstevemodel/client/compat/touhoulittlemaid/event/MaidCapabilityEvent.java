package com.elfmcys.yesstevemodel.client.compat.touhoulittlemaid.event;

import com.elfmcys.yesstevemodel.YesSteveModel;
import com.elfmcys.yesstevemodel.client.compat.touhoulittlemaid.TouhouMaidCompat;
import com.elfmcys.yesstevemodel.client.compat.touhoulittlemaid.capability.MaidCapabilityProvider;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.capabilities.RegisterCapabilitiesEvent;

@OnlyIn(Dist.CLIENT)
@EventBusSubscriber(value = Dist.CLIENT, modid = YesSteveModel.MOD_ID)
public final class MaidCapabilityEvent {

    @SubscribeEvent
    public static void registerCapabilities(RegisterCapabilitiesEvent event) {
        if (!YesSteveModel.isAvailable() || !TouhouMaidCompat.isLoaded()) {
            return;
        }
        // 女仆是 EntityMaid，capability 必须注册到女仆的 EntityType 上。
        // 原实现写成 EntityType.PLAYER，而 provider 只对 EntityMaid 返回实例，
        // 导致 maid.getCapability(MAID_CAP) 恒为 null：TLM 的“YSM 皮肤”按钮点了没反应。
        MaidCapabilityProvider.register(event);
    }
}
