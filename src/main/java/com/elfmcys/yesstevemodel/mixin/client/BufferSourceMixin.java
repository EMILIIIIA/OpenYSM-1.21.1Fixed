package com.elfmcys.yesstevemodel.mixin.client;

import com.elfmcys.yesstevemodel.util.accessors.BufferSourceAccessor;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

import java.util.SequencedMap;

/*
 * 原版（移植前的反编译产物）这里写的是 Map<RenderType, BufferBuilder> 且 @Shadow 被注释掉了，
 * 但 1.21.1 的 MultiBufferSource.BufferSource.fixedBuffers 实际类型是
 * SequencedMap<RenderType, ByteBufferBuilder>。字段类型不匹配会让 mixin 直接抛异常，
 * 所以这里按真实签名重写。
 */
@Mixin({MultiBufferSource.BufferSource.class})
public class BufferSourceMixin implements BufferSourceAccessor {

    @Shadow(remap = false)
    @Final
    protected SequencedMap<RenderType, ByteBufferBuilder> fixedBuffers;

    @Override
    @Unique
    public void initialize() {
        for (RenderType renderType : this.fixedBuffers.keySet()) {
            ((MultiBufferSource.BufferSource) (Object) this).endBatch(renderType);
        }
    }
}
