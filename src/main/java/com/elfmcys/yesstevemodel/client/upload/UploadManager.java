package com.elfmcys.yesstevemodel.client.upload;

import com.elfmcys.yesstevemodel.ResourceCleanupHelper;
import com.elfmcys.yesstevemodel.YesSteveModel;
import com.elfmcys.yesstevemodel.client.texture.ITextureMap;
import com.google.common.collect.Queues;
import com.mojang.blaze3d.systems.RenderSystem;
import it.unimi.dsi.fastutil.Pair;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.resources.ResourceLocation;
import org.apache.commons.lang3.time.StopWatch;

import java.lang.ref.WeakReference;
import java.util.*;

public class UploadManager {

    private static final int UPLOAD_TIME_LIMIT_MS = 20;

    private static long textureCounter = 0;

    private static final IdentityHashMap<AbstractTexture, WeakReference<TextureLocatable>> textureCache = new IdentityHashMap<>();

    private static final Queue<Pair<TextureLocatable, AbstractTexture>> pendingUploads = Queues.newArrayDeque();

    private static final IdentityHashMap<AbstractTexture, TextureRegistration> registeredTextures = new IdentityHashMap<>();

    public static IResourceLocatable getOrCreateLocatable(AbstractTexture texture, boolean register) {
        return getOrCreateLocatableWithSize(texture, register, 200);
    }

    public static IResourceLocatable getOrCreateLocatableWithSize(AbstractTexture texture, boolean register, int sizeHint) {
        RenderSystem.assertOnRenderThread();
        WeakReference<TextureLocatable> weakReference = textureCache.get(texture);
        if (weakReference != null) {
            TextureLocatable locatable = weakReference.get();
            if (locatable != null) {
                if (register && !locatable.registered) {
                    registerTexture(texture, locatable);
                }
                return locatable;
            }
            textureCache.remove(texture);
        }
        TextureRegistration registration = registeredTextures.get(texture);
        TextureLocatable locatable = registration == null
                ? new TextureLocatable(sizeHint)
                : new TextureLocatable(registration.location, sizeHint);
        if (registration != null) {
            // Keep the uploaded texture and transfer cleanup ownership to the new handle.
            trackRegistration(texture, locatable);
        }
        if (texture instanceof ITextureMap) {
            for (AbstractTexture suffixTexture : ((ITextureMap) texture).getSuffixTextures().values()) {
                if (locatable.suffixTextures == null)
                    locatable.suffixTextures = new ArrayList<>(2);

                locatable.suffixTextures.add(getOrCreateLocatableWithSize(suffixTexture, register, sizeHint));
            }
        }
        textureCache.put(texture, new WeakReference<>(locatable));
        if (register) {
            registerTexture(texture, locatable);
        } else if (!locatable.registered) {
            pendingUploads.add(Pair.of(locatable, texture));
        }
        return locatable;
    }

    public static void disposeTexture(AbstractTexture texture) {
        RenderSystem.assertOnRenderThread();
        textureCache.remove(texture);
        pendingUploads.removeIf(entry -> entry.right() == texture);
        TextureRegistration registration = registeredTextures.remove(texture);
        if (registration != null) {
            Minecraft.getInstance().getTextureManager().release(registration.location);
        }
    }

    public static void processPendingUploads() {
        RenderSystem.assertOnRenderThread();
        StopWatch budget = StopWatch.createStarted();
        TextureManager textureManager = Minecraft.getInstance().getTextureManager();
        Iterator<Map.Entry<AbstractTexture, TextureRegistration>> iterator = registeredTextures.entrySet().iterator();
        while (iterator.hasNext()) {
            Map.Entry<AbstractTexture, TextureRegistration> entry = iterator.next();
            TextureRegistration registration = entry.getValue();
            if (registration.unreferenced && registration.ticksRemaining-- <= 0
                    && budget.getTime() < UPLOAD_TIME_LIMIT_MS) {
                textureManager.release(registration.location);
                textureCache.remove(entry.getKey());
                iterator.remove();
            }
        }
        while (budget.getTime() < UPLOAD_TIME_LIMIT_MS) {
            Pair<TextureLocatable, AbstractTexture> pending = pendingUploads.poll();
            if (pending == null) {
                return;
            }
            registerTexture(pending.right(), pending.left());
        }
    }

    private static void registerTexture(AbstractTexture texture, TextureLocatable locatable) {
        if (!locatable.registered) {
            Minecraft.getInstance().getTextureManager().register(locatable.resourceLocation, texture);
            trackRegistration(texture, locatable);
        }
    }

    private static void trackRegistration(AbstractTexture texture, TextureLocatable locatable) {
        TextureRegistration registration = new TextureRegistration(locatable.resourceLocation, locatable.resolution);
        registeredTextures.put(texture, registration);
        ResourceCleanupHelper.registerCleanup(locatable, registration, TextureRegistration::markUnreferenced);
        locatable.markRegistered();
    }

    private static final class TextureRegistration {
        private final ResourceLocation location;
        private int ticksRemaining;
        private volatile boolean unreferenced;

        private TextureRegistration(ResourceLocation location, int ticksRemaining) {
            this.location = location;
            this.ticksRemaining = ticksRemaining;
        }

        private void markUnreferenced() {
            unreferenced = true;
        }
    }

    private static class TextureLocatable implements IResourceLocatable {

        private final ResourceLocation resourceLocation;

        private final int resolution;

        private List<IResourceLocatable> suffixTextures;

        private volatile boolean registered;

        public TextureLocatable(ResourceLocation resourceLocation, int resolution) {
            this.resourceLocation = resourceLocation;
            this.resolution = resolution;
        }

        TextureLocatable(int resolution) {
            this.resourceLocation = ResourceLocation.fromNamespaceAndPath(YesSteveModel.MOD_ID, "textures/" + ++textureCounter);
            this.resolution = resolution;
            this.registered = false;
        }

        @Override
        public Optional<ResourceLocation> getResourceLocation() {
            return this.registered ? Optional.of(this.resourceLocation) : Optional.empty();
        }

        public void markRegistered() {
            this.registered = true;
        }
    }
}