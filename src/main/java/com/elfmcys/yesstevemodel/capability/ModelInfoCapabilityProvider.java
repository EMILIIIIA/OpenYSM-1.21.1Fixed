package com.elfmcys.yesstevemodel.capability;

import com.elfmcys.yesstevemodel.YesSteveModel;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.Entity;
import net.neoforged.neoforge.capabilities.EntityCapability;
import net.neoforged.neoforge.capabilities.ICapabilityProvider;
import org.jetbrains.annotations.Nullable;

import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public final class ModelInfoCapabilityProvider implements ICapabilityProvider<Entity, Void, ModelInfoCapability> {

    public static final EntityCapability<ModelInfoCapability, Void> MODEL_INFO_CAP =
            EntityCapability.createVoid(ResourceLocation.fromNamespaceAndPath(YesSteveModel.MOD_ID, "model_id"), ModelInfoCapability.class);

    public static final ModelInfoCapabilityProvider INSTANCE = new ModelInfoCapabilityProvider();

    private final ConcurrentHashMap<UUID, ModelInfoCapability> cache = new ConcurrentHashMap<>();

    private ModelInfoCapabilityProvider() {}

    @Override
    @Nullable
    public ModelInfoCapability getCapability(Entity entity, Void context) {
        return cache.computeIfAbsent(entity.getUUID(), uuid -> new ModelInfoCapability());
    }

    public CompoundTag serializeNBT(Entity entity) {
        ModelInfoCapability cap = getCapability(entity, null);
        return cap != null ? cap.serializeNBT() : new CompoundTag();
    }

    public void deserializeNBT(Entity entity, CompoundTag nbt) {
        ModelInfoCapability cap = getCapability(entity, null);
        if (cap != null) {
            cap.deserializeNBT(nbt);
        }
    }

    /** 玩家存档里保存模型选择用的 NBT 键。 */
    public static final String PERSIST_KEY = "yes_steve_model:model_info";

    /**
     * 把当前选择（模型 id / 贴图 / molang 变量 / mandatory / disabled）写进玩家持久化 NBT。
     * capability 本身不会被 NeoForge 自动持久化，必须落到玩家数据里才能在重进世界后恢复。
     */
    public static void saveToPlayer(Entity entity, ModelInfoCapability cap) {
        if (entity == null || cap == null) {
            return;
        }
        try {
            entity.getPersistentData().put(PERSIST_KEY, cap.serializeNBT());
            cap.markPersisted();
        } catch (RuntimeException e) {
            YesSteveModel.LOGGER.warn("[YSM] Failed to persist model selection and MoLang variables", e);
        }
    }

    /** 从玩家持久化 NBT 恢复模型选择；存档里没有或模型已不存在时返回 false。 */
    public static boolean loadFromPlayer(Entity entity, ModelInfoCapability cap) {
        if (entity == null || cap == null) {
            return false;
        }
        CompoundTag saved = entity.getPersistentData().getCompound(PERSIST_KEY);
        if (saved.isEmpty() || saved.getString("model_id").isEmpty()) {
            return false;
        }
        try {
            cap.deserializeNBT(saved);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }
}
