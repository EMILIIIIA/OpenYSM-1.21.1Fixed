package com.elfmcys.yesstevemodel.client.compat.touhoulittlemaid.capability;

import com.elfmcys.yesstevemodel.YesSteveModel;
import com.elfmcys.yesstevemodel.client.compat.touhoulittlemaid.TouhouMaidCompat;
import com.elfmcys.yesstevemodel.client.entity.LivingAnimatable;
import com.github.tartaricacid.touhoulittlemaid.TouhouLittleMaid;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.Entity;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;
import net.neoforged.neoforge.capabilities.EntityCapability;
import net.neoforged.neoforge.capabilities.ICapabilityProvider;
import net.neoforged.neoforge.capabilities.RegisterCapabilitiesEvent;
import net.neoforged.neoforge.event.entity.EntityLeaveLevelEvent;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import org.jetbrains.annotations.Nullable;

import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

@OnlyIn(Dist.CLIENT)
public final class MaidCapabilityProvider implements ICapabilityProvider<Entity, Void, MaidCapability> {

    private static final class MaidCapHolder {
        static final EntityCapability<MaidCapability, Void> CAP =
                EntityCapability.createVoid(
                        ResourceLocation.fromNamespaceAndPath(YesSteveModel.MOD_ID, "ysm_maid"),
                        MaidCapability.class);
    }

    @SuppressWarnings("unchecked")
    private static EntityCapability<MaidCapability, Void> createDummyCap() {
        return (EntityCapability<MaidCapability, Void>) (Object)
                EntityCapability.createVoid(
                        ResourceLocation.fromNamespaceAndPath(YesSteveModel.MOD_ID, "ysm_maid_dummy"),
                        Void.class);
    }

    public static final EntityCapability<MaidCapability, Void> MAID_CAP =
            TouhouMaidCompat.isLoaded() ? MaidCapHolder.CAP : createDummyCap();

    public static final MaidCapabilityProvider INSTANCE = new MaidCapabilityProvider();

    private final ConcurrentHashMap<UUID, MaidCapability> cache = new ConcurrentHashMap<>();

    private MaidCapabilityProvider() {}

    @Override
    @Nullable
    public MaidCapability getCapability(Entity entity, Void context) {
        if (entity instanceof EntityMaid maid) {
            return cache.computeIfAbsent(entity.getUUID(), uuid -> new MaidCapability(maid, true));
        }
        return null;
    }

    /**
     * 把女仆 capability 注册到 TLM 女仆实体类型上。
     * 原实现注册到了 EntityType.PLAYER，而 provider 只对 EntityMaid 返回实例，
     * 结果任何实体取到的都是 null（TLM 的 YSM 皮肤按钮点了没反应）。
     * 这个类只有在 TLM 存在时才会被加载（调用点在 isLoaded() 判断之后），
     * 因此这里引用 EntityMaid.TYPE 不会在没装 TLM 时触发 NoClassDefFoundError。
     */
    public static void register(RegisterCapabilitiesEvent event) {
        event.registerEntity(MAID_CAP, EntityMaid.TYPE, INSTANCE);
    }

    public void invalidate(UUID uuid) {
        cache.remove(uuid);
    }

    @EventBusSubscriber(value = Dist.CLIENT, modid = YesSteveModel.MOD_ID)
    private static class CleanupHandler {
        @SubscribeEvent
        public static void onEntityLeaveLevel(EntityLeaveLevelEvent event) {
            INSTANCE.invalidate(event.getEntity().getUUID());
        }
    }
}
