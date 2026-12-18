package com.elfmcys.yesstevemodel.client.compat.oculus;

import com.elfmcys.yesstevemodel.client.texture.OuterFileTexture;
import com.elfmcys.yesstevemodel.YesSteveModel;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.irisshaders.iris.pbr.loader.PBRTextureLoader;
import net.irisshaders.iris.pbr.loader.PBRTextureLoaderRegistry;
import net.irisshaders.iris.uniforms.CapturedRenderingState;
import net.irisshaders.iris.api.v0.IrisApi;
import net.irisshaders.iris.vertices.IrisVertexFormats;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.server.packs.resources.ResourceManager;
import net.neoforged.fml.ModList;
import org.apache.maven.artifact.versioning.DefaultArtifactVersion;

import java.util.function.LongSupplier;

public class OculusCompat {

    private static final String MOD_ID = "oculus";

    private static LongSupplier currentFrameSupplier;

    private static VertexFormat vertexFormat;

    private static boolean IS_LOADED = false;

    private static long lastFrameId = -1;

    private static boolean pbrActive = false;

    public static void init() {
        // 1.20.x 上这个兼容层叫 Oculus（modId=oculus），1.21.1 起统一为 Iris（modId=iris）。
        // 这里只查 "oculus" 会导致 1.21.1 上 IS_LOADED 恒为 false：
        // isPBRActive()（= IrisApi.isRenderingShadowPass()）永远返回 false，
        // 于是光影影子阶段没有走“跳过本体/首人称”分支，影子仍是原版模型。
        var container = ModList.get().getModContainerById("iris");
        if (container.isEmpty()) {
            container = ModList.get().getModContainerById(MOD_ID);
        }
        container.ifPresent(modContainer -> {
            try {
                if (modContainer.getModInfo().getVersion().compareTo(new DefaultArtifactVersion("1.7.0")) >= 0) {
                    vertexFormat = IrisVertexFormats.ENTITY;
                    currentFrameSupplier = OculusCompat::getOrUpdateFrame;
                    PBRTextureLoaderV2.register();
                } else {
                    vertexFormat = net.irisshaders.iris.vertices.IrisVertexFormats.ENTITY;
                    currentFrameSupplier = OculusCompat::getCurrentFrame;
                    PBRTextureLoaderV1.register();
                }
                currentFrameSupplier.getAsLong();
                isPBRActive();
                IS_LOADED = true;
            } catch (Throwable th) {
                YesSteveModel.LOGGER.error("Failed to setup oculus compat", th);
                vertexFormat = null;
                currentFrameSupplier = null;
                IS_LOADED = false;
            }
        });
    }

    public static boolean isLoaded() {
        return IS_LOADED;
    }

    public static boolean isPBRActive() {
        return IS_LOADED && IrisApi.getInstance().isRenderingShadowPass();
    }

    private static long getCurrentFrame() {
        return ((short) CapturedRenderingState.INSTANCE.getCurrentRenderedEntity()) | (((short) CapturedRenderingState.INSTANCE.getCurrentRenderedBlockEntity()) << 16) | ((long) ((short) CapturedRenderingState.INSTANCE.getCurrentRenderedItem()) << 32);
    }

    private static long getOrUpdateFrame() {
        return ((short) net.irisshaders.iris.uniforms.CapturedRenderingState.INSTANCE.getCurrentRenderedEntity()) | (((short) net.irisshaders.iris.uniforms.CapturedRenderingState.INSTANCE.getCurrentRenderedBlockEntity()) << 16) | ((long) ((short) net.irisshaders.iris.uniforms.CapturedRenderingState.INSTANCE.getCurrentRenderedItem()) << 32);
    }

    public static void updatePBRState() {
        if (IS_LOADED) {
            lastFrameId = currentFrameSupplier.getAsLong();
            pbrActive = IrisApi.getInstance().isRenderingShadowPass();
        }
    }

    private static class PBRTextureLoaderV1 implements PBRTextureLoader<OuterFileTexture> {

        private static final PBRTextureLoaderV1 INSTANCE = new PBRTextureLoaderV1();

        private PBRTextureLoaderV1() {
        }

        public void load(OuterFileTexture texture, ResourceManager resourceManager, PBRTextureLoader.PBRTextureConsumer pBRTextureConsumer) {
            AbstractTexture abstractTexture = texture.getSuffixTextures().get(ShadersTextureType.NORMAL);
            if (abstractTexture != null) {
                pBRTextureConsumer.acceptNormalTexture(abstractTexture);
            }
            AbstractTexture abstractTexture2 = texture.getSuffixTextures().get(ShadersTextureType.SPECULAR);
            if (abstractTexture2 != null) {
                pBRTextureConsumer.acceptSpecularTexture(abstractTexture2);
            }
        }

        public static void register() {
            PBRTextureLoaderRegistry.INSTANCE.register(OuterFileTexture.class, INSTANCE);
        }
    }

    private static class PBRTextureLoaderV2 implements net.irisshaders.iris.pbr.loader.PBRTextureLoader<OuterFileTexture> {

        private static final PBRTextureLoaderV2 INSTANCE = new PBRTextureLoaderV2();

        private PBRTextureLoaderV2() {
        }

        @Override
        public void load(OuterFileTexture texture, ResourceManager resourceManager, net.irisshaders.iris.pbr.loader.PBRTextureLoader.PBRTextureConsumer pBRTextureConsumer) {
            AbstractTexture abstractTexture = texture.getSuffixTextures().get(ShadersTextureType.NORMAL);
            if (abstractTexture != null) {
                pBRTextureConsumer.acceptNormalTexture(abstractTexture);
            }
            AbstractTexture abstractTexture2 = texture.getSuffixTextures().get(ShadersTextureType.SPECULAR);
            if (abstractTexture2 != null) {
                pBRTextureConsumer.acceptSpecularTexture(abstractTexture2);
            }
        }

        public static void register() {
            net.irisshaders.iris.pbr.loader.PBRTextureLoaderRegistry.INSTANCE.register(OuterFileTexture.class, INSTANCE);
        }
    }
}