package com.elfmcys.yesstevemodel.client;

import com.elfmcys.yesstevemodel.YesSteveModel;
import com.elfmcys.yesstevemodel.capability.PlayerCapabilityProvider;
import com.elfmcys.yesstevemodel.client.entity.GeoEntity;
import com.elfmcys.yesstevemodel.client.entity.PlayerPreviewEntity;
import com.elfmcys.yesstevemodel.client.gui.IGuiWidget;
import com.elfmcys.yesstevemodel.config.GeneralConfig;
import com.elfmcys.yesstevemodel.client.model.ModelAssembly;
import com.elfmcys.yesstevemodel.client.model.ModelAssemblyFactory;
import com.elfmcys.yesstevemodel.client.texture.OuterFileTexture;
import com.elfmcys.yesstevemodel.client.upload.IResourceLocatable;
import com.elfmcys.yesstevemodel.client.upload.UploadManager;
import com.elfmcys.yesstevemodel.model.ServerModelManager;
import com.elfmcys.yesstevemodel.network.NetworkHandler;
import com.elfmcys.yesstevemodel.network.message.C2SModelSyncPayload;
import com.elfmcys.yesstevemodel.resource.YSMBinaryDeserializer;
import com.elfmcys.yesstevemodel.resource.YSMClientMapper;
import com.elfmcys.yesstevemodel.resource.YSMFolderDeserializer;
import com.elfmcys.yesstevemodel.resource.models.ModelPackData;
import com.elfmcys.yesstevemodel.resource.pojo.RawYsmModel;
import com.elfmcys.yesstevemodel.util.FileTypeUtil;
import com.elfmcys.yesstevemodel.util.YSMThreadPool;
import com.elfmcys.yesstevemodel.util.data.OrderedStringMap;
import com.mojang.blaze3d.systems.RenderSystem;
import io.netty.buffer.Unpooled;
import it.unimi.dsi.fastutil.objects.Object2ReferenceMaps;
import it.unimi.dsi.fastutil.objects.Object2ReferenceOpenHashMap;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.common.ServerboundCustomPayloadPacket;
import net.minecraft.resources.ResourceLocation;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.tuple.Pair;
import org.apache.logging.log4j.message.StringFormattedMessage;
import org.jetbrains.annotations.Nullable;
import rip.ysm.security.YSMByteBuf;
import rip.ysm.security.YSMClientCache;
import rip.ysm.security.YsmCrypt;

import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.net.URL;
import java.nio.ByteBuffer;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

public class ClientModelManager {
    private static final int PREPARING_CATALOG = 4;
    private static int syncStep = 1;
    private static Future<?> catalogScan;
    private static long catalogGeneration;
    private static byte[] key1;
    private static byte[] lastKey;
    private static byte[] serverKey;
    private static byte[] clientKey;
    private static String currentCacheFolderName;
    private final static AtomicInteger pendingModelsCount = new AtomicInteger(0);

    private static final int MAX_MODEL_DOWNLOAD_BYTES = 128 * 1024 * 1024;
    // The client thread owns downloads, including session reset.
    private static final Map<UUID, CachedPayload> pendingDownloads = new HashMap<>();
    private static volatile Map<String, CatalogModel> modelCatalog = Map.of();
    private static Map<String, CatalogModel> localCatalog = Map.of();
    private static ModelPackData[] localPacks = new ModelPackData[0];
    private static final WeakHashMap<GeoEntity<?>, Boolean> modelUsers = new WeakHashMap<>();
    private static final long REQUEST_MAX_AGE = TimeUnit.SECONDS.toNanos(5);
    private static final long RETRY_DELAY = TimeUnit.SECONDS.toNanos(2);
    private static final long FAILED_MODEL_DELAY = TimeUnit.SECONDS.toNanos(30);
    private static final int MAX_PENDING_LOADS = 32;
    private static long lastPruneAt = System.nanoTime();

    private static final java.security.SecureRandom SECURE_RANDOM = new java.security.SecureRandom();
    private static volatile ModelAssembly localModelContext;
    private static volatile Runnable pendingModelCallback;
    private static IResourceLocatable defaultTexture;
    private static volatile Connection serverConnection;

    private static volatile Map<String, ModelAssembly> modelAssemblyMap = Object2ReferenceMaps.emptyMap();
    private static volatile Map<String, ModelPackData> modelPackMap = new Object2ReferenceOpenHashMap<>();

    private static final ConcurrentLinkedQueue<Pair<ModelAssembly, String>> pendingModelQueue = new ConcurrentLinkedQueue<>();
    private static final WeakHashMap<IGuiWidget, Object> guiWidgets = new WeakHashMap<>();
    private static final SyncStatus syncState = new SyncStatus();

    public enum SyncState {
        WAITING, LOADING, IDLE, PREPARING, SYNCING
    }

    private static final class CachedPayload {
        final Path path;
        final byte[] key;
        volatile boolean available;
        byte[] incoming;
        int bytesReceived;

        CachedPayload(Path path, byte[] key, boolean available) {
            this.path = path;
            this.key = key;
            this.available = available;
        }
    }

    private static final class CatalogModel {
        final CachedPayload payload;
        final boolean requiresAuthorization;
        volatile long lastUsed;
        long retryAt;
        boolean loading;

        CatalogModel(CachedPayload payload, boolean requiresAuthorization) {
            this.payload = payload;
            this.requiresAuthorization = requiresAuthorization;
        }
    }

    public static void loadDefaultModel() {
        YesSteveModel.LOGGER.info("[YSM] Loading builtin default model...");
        try {
            String resourcePath = "/assets/yes_steve_model/builtin/default";
            URL resourceUrl = YesSteveModel.class.getResource(resourcePath);
            if (resourceUrl == null) {
                YesSteveModel.LOGGER.error("[YSM] Builtin default model not found in classpath: " + resourcePath);
                return;
            }
            URI uri = resourceUrl.toURI();
            Path defaultPath;
            FileSystem jarFs = null;
            if ("jar".equals(uri.getScheme())) {
                try {
                    jarFs = FileSystems.getFileSystem(uri);
                } catch (FileSystemNotFoundException e) {
                    jarFs = FileSystems.newFileSystem(uri, Collections.emptyMap());
                }
                defaultPath = jarFs.getPath(resourcePath);
            } else {
                defaultPath = Paths.get(uri);
            }

            try (YSMFolderDeserializer deserializer = new YSMFolderDeserializer(defaultPath)) {
                RawYsmModel rawModel = deserializer.deserialize();

                ClientModelInfo parsedBundle = YSMClientMapper.buildParsedBundle(rawModel, "default");

                onModelDataReceived(parsedBundle, "default", true, false);
                YesSteveModel.LOGGER.info("[YSM] Successfully pushed Default Model to render queue.");
            } catch (Exception e) {
                YesSteveModel.LOGGER.error("[YSM] Failed to dispatch Default Model", e);
            }
        } catch (Exception e) {
            YesSteveModel.LOGGER.error("[YSM] Failed to load builtin default model", e);
        }
    }

    private static void processServerData(ByteBuffer data) {
        try {
            if (!data.hasRemaining() && data.position() > 0) {
                data.flip();
            }
            if (!data.hasRemaining()) {
                YesSteveModel.LOGGER.warn("[YSM] processServerData: empty buffer, syncStep={}", syncStep);
                return;
            }

            byte[] packetBytes = new byte[data.remaining()];
            data.get(packetBytes);

            byte[] decrypted;
            if (syncStep == 1) {
                YesSteveModel.LOGGER.info("[YSM] processServerData: step1, packetLen={}", packetBytes.length);
                decrypted = YsmCrypt.decrypt(packetBytes, YsmCrypt.publicKey);
                if (decrypted != null) handlePacket01(decrypted);
                else YesSteveModel.LOGGER.warn("[YSM] processServerData: decrypt returned null at step1");
            } else if (syncStep == 2) {
                decrypted = YsmCrypt.decrypt(packetBytes, lastKey);
                if (decrypted != null) {
                    prepareCatalog(decrypted);
                }
            } else if (syncStep == 3) {
                decrypted = YsmCrypt.decrypt(packetBytes, key1);
                if (decrypted != null) {
                    try (YSMByteBuf buf = new YSMByteBuf(Unpooled.wrappedBuffer(decrypted))) {
                        handlePacket05(buf);
                    }
                }
            }
        } catch (Exception e) {
            YesSteveModel.LOGGER.error("[YSM] Sync Error at step " + syncStep, e);
        }
    }

    private static void handlePacket01(byte[] decryptedBuffer) throws Exception {
        key1 = new byte[56];
        System.arraycopy(decryptedBuffer, decryptedBuffer.length - 56, key1, 0, 56);
        syncStep = 2;

        YesSteveModel.LOGGER.info("[YSM] Exchanged Key1. Preparing to send Packet 02.");
        onSyncProgress(-1); // Preparing GUI stage

        int garbageLen = 16 + SECURE_RANDOM.nextInt(48);
        byte[] garbage = new byte[garbageLen];
        SECURE_RANDOM.nextBytes(garbage);

        try (YSMByteBuf outBuf = new YSMByteBuf(Unpooled.buffer())) {
            outBuf.writeGarbageHeader(garbageLen, garbage);
            outBuf.getRawBuf().writeByte(0x02);
            outBuf.getRawBuf().writeByte(0x00);

            YsmCrypt.EncryptedPacket result = YsmCrypt.encrypt(outBuf.toArray(), key1, true);
            lastKey = result.nextKey();

            sendModelFile(ByteBuffer.wrap(result.data()));
        }
    }

    private record ModelHash(long hash1, long hash2) {
    }

    private static final ExecutorService catalogExecutor = Executors.newSingleThreadExecutor(
            task -> daemonThread(task, "YSM-Cache-Scan"));
    private static final ThreadPoolExecutor cacheWriteExecutor = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
            new LinkedBlockingQueue<>(), task -> daemonThread(task, "YSM-Cache-Writer"));
    private static final ThreadPoolExecutor modelLoadExecutor = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(MAX_PENDING_LOADS), task -> daemonThread(task, "YSM-Model-On-Demand"));

    private static Thread daemonThread(Runnable task, String name) {
        Thread thread = new Thread(task, name);
        thread.setDaemon(true);
        return thread;
    }

    private static volatile String localPlayerModelId;

    private record PreparedCatalog(String folder, byte[] serverKey, byte[] clientKey,
                                   Map<String, CatalogModel> models, Map<UUID, CachedPayload> downloads,
                                   List<ModelHash> requests, ModelPackData[] packs) {}

    private static void prepareCatalog(byte[] data) {
        Connection connection = serverConnection;
        long generation = ++catalogGeneration;
        syncStep = PREPARING_CATALOG;
        catalogScan = catalogExecutor.submit(() -> {
            try (YSMByteBuf buf = new YSMByteBuf(Unpooled.wrappedBuffer(data))) {
                PreparedCatalog catalog = readCatalog(buf);
                Minecraft.getInstance().execute(() -> {
                    if (generation != catalogGeneration || connection != serverConnection
                            || !connection.isConnected()) return;
                    catalogScan = null;
                    try {
                        installPreparedCatalog(catalog);
                    } catch (Exception e) {
                        syncStep = 1;
                        YesSteveModel.LOGGER.error("[YSM] Failed to apply model catalog", e);
                        onSyncError(Component.literal("YSM could not apply the server model catalog."));
                    }
                });
            } catch (Exception e) {
                if (Thread.currentThread().isInterrupted()) return;
                Minecraft.getInstance().execute(() -> {
                    if (generation != catalogGeneration || connection != serverConnection) return;
                    catalogScan = null;
                    syncStep = 1;
                    YesSteveModel.LOGGER.error("[YSM] Failed to prepare model catalog", e);
                    onSyncError(Component.literal("YSM could not load the server model catalog."));
                });
            }
        });
    }

    private static PreparedCatalog readCatalog(YSMByteBuf buf) throws Exception {
        buf.skipGarbageHeader();
        if (buf.readVarInt() != 3) throw new IOException("Invalid model catalog packet");
        String folder = Long.toHexString(buf.readVarLong());

        byte[] serverKey = new byte[56];
        buf.getRawBuf().readBytes(serverKey);

        byte[] clientKey = new byte[56];
        buf.getRawBuf().readBytes(clientKey);

        File cacheDir = ServerModelManager.CACHE_CLIENT.resolve(folder).toFile();
        if (!cacheDir.exists()) cacheDir.mkdirs();

        Map<UUID, File> localCacheMap = YSMClientCache.buildCacheIndex(cacheDir, clientKey);
        List<ModelHash> modelsToRequest = new ArrayList<>();
        Map<UUID, CachedPayload> distinctPayloads = new HashMap<>();
        Map<String, CatalogModel> newCatalog = new LinkedHashMap<>();
        Map<UUID, CachedPayload> downloads = new HashMap<>();

        int modelCount = buf.readVarInt();
        for (int i = 0; i < modelCount; i++) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            long hash1 = buf.readVarLong();
            long hash2 = buf.readVarLong();
            UUID uuid = new UUID(hash1, hash2);
            String modelId = buf.readString();
            boolean isAuth = buf.readVarInt() == 1;
            buf.readVarInt(); // Custom skin flag
            buf.readVarInt(); // Format version

            CachedPayload payload = distinctPayloads.get(uuid);
            if (payload == null) {
                File cachedFile = localCacheMap.get(uuid);
                boolean validCache = YSMClientCache.verifyFileContent(cachedFile, hash1, hash2);
                Path file = validCache ? cachedFile.toPath()
                        : cacheDir.toPath().resolve(YSMClientCache.generateCacheFileName(hash1, hash2, clientKey));
                payload = new CachedPayload(file, clientKey, validCache);
                distinctPayloads.put(uuid, payload);
                if (!validCache) {
                    downloads.put(uuid, payload);
                    modelsToRequest.add(new ModelHash(hash1, hash2));
                }
            }
            newCatalog.put(modelId, new CatalogModel(payload, isAuth));
        }

        int unkSize2 = buf.readVarInt();
        List<ModelPackData> parsedPacks = new ArrayList<>();

        for (int i = 0; i < unkSize2; i++) {
            String folderPath = buf.readString();

            OuterFileTexture iconTexture = null;
            if (buf.readVarInt() != 0) {
                byte[] textureData = buf.readByteArray();
                int textureWidth = buf.readVarInt();
                int textureHeight = buf.readVarInt();
                int imageFormat = buf.readVarInt();
                int unkImageData = buf.readVarInt();

                byte[] png = YSMClientMapper.toPng(textureData, imageFormat, textureWidth, textureHeight);

                iconTexture = new OuterFileTexture(png);
            }

            String folderName = "";
            String folderDesc = "";
            int hasYSMPackInfo = buf.readVarInt();
            if (hasYSMPackInfo != 0) {
                folderName = buf.readString();
                folderDesc = buf.readString();
            }

            Map<String, Map<String, String>> languageData = new HashMap<>();
            int languageSize = buf.readVarInt();
            for (int j = 0; j < languageSize; j++) {
                String languageType = buf.readString();
                int translateKeySize = buf.readVarInt();
                Map<String, String> translationMap = new HashMap<>();
                for (int k = 0; k < translateKeySize; k++) {
                    translationMap.put(buf.readString(), buf.readString());
                }
                languageData.put(languageType, translationMap);
            }
            parsedPacks.add(new ModelPackData(folderPath, folderName, folderDesc, iconTexture, languageData));
        }

        return new PreparedCatalog(folder, serverKey, clientKey, newCatalog, downloads, modelsToRequest,
                parsedPacks.toArray(ModelPackData[]::new));
    }

    private static void installPreparedCatalog(PreparedCatalog catalog) throws Exception {
        currentCacheFolderName = catalog.folder();
        serverKey = catalog.serverKey();
        clientKey = catalog.clientKey();
        pendingDownloads.clear();
        pendingDownloads.putAll(catalog.downloads());
        List<ModelHash> modelsToRequest = catalog.requests();
        Map<String, CatalogModel> newCatalog = catalog.models();
        ModelPackData[] packs = catalog.packs();
        if (Minecraft.getInstance().isLocalServer()) {
            localCatalog = copyCatalog(newCatalog);
            localPacks = packs;
        }
        installCatalog(newCatalog, packs);
        syncStep = 3;
        pendingModelsCount.set(modelsToRequest.size());
        if (!modelsToRequest.isEmpty()) {
            onSyncProgress(modelsToRequest.size());
        }
        YesSteveModel.LOGGER.info("[YSM] Registered {} models ({} cache misses); model decoding is on demand.",
                newCatalog.size(), modelsToRequest.size());

        int garbageLen = 16 + SECURE_RANDOM.nextInt(48);
        byte[] garbage = new byte[garbageLen];
        SECURE_RANDOM.nextBytes(garbage);

        try (YSMByteBuf outBuf = new YSMByteBuf(Unpooled.buffer())) {
            outBuf.writeGarbageHeader(garbageLen, garbage);
            outBuf.getRawBuf().writeByte(0x04);

            outBuf.writeVarInt(modelsToRequest.size());
            for (ModelHash h : modelsToRequest) {
                outBuf.writeVarLong(h.hash1);
                outBuf.writeVarLong(h.hash2);
            }

            YsmCrypt.EncryptedPacket result = YsmCrypt.encrypt(outBuf.toArray(), key1, false);
            sendModelFile(ByteBuffer.wrap(result.data()));
        }

        if (modelsToRequest.isEmpty()) {
            onSyncComplete();
        }
    }

    private static void handlePacket05(YSMByteBuf buf) throws Exception {
        buf.skipGarbageHeader();
        if (buf.readVarInt() != 5) return;

        long hash1 = buf.readVarLong();
        long hash2 = buf.readVarLong();
        UUID uuid = new UUID(hash1, hash2);
        CachedPayload payload = pendingDownloads.get(uuid);
        if (payload == null) {
            YesSteveModel.LOGGER.warn("[YSM] Received unexpected file chunk for model: {}", uuid);
            return;
        }

        int totalSize = buf.readVarInt();
        int chunkOffset = buf.readVarInt();
        int chunkLength = buf.readVarInt();
        if (totalSize <= 0 || totalSize > MAX_MODEL_DOWNLOAD_BYTES || chunkLength <= 0
                || chunkOffset != payload.bytesReceived || chunkOffset > totalSize
                || chunkLength > totalSize - chunkOffset || chunkLength > buf.getRawBuf().readableBytes()
                || (payload.incoming != null && payload.incoming.length != totalSize)) {
            Connection connection = serverConnection;
            YesSteveModel.LOGGER.warn("[YSM] Rejected model chunk {} (size={}, offset={}, length={})",
                    uuid, totalSize, chunkOffset, chunkLength);
            resetSync();
            if (connection != null) {
                connection.disconnect(Component.literal("YSM received an invalid or oversized model download."));
            }
            return;
        }
        if (payload.incoming == null) {
            payload.incoming = new byte[totalSize];
        }
        buf.getRawBuf().readBytes(payload.incoming, chunkOffset, chunkLength);
        payload.bytesReceived += chunkLength;
        if (payload.bytesReceived != totalSize) return;

        byte[] fileBuffer = payload.incoming;
        payload.incoming = null;
        pendingDownloads.remove(uuid);
        byte[] downloadKey = serverKey;
        Map<String, CatalogModel> catalog = modelCatalog;
        cacheWriteExecutor.execute(() -> {
            Path temporaryFile = null;
            try {
                if (catalog != modelCatalog) return;
                byte[] data = YsmCrypt.transcodeServerDataToClientCache(fileBuffer, downloadKey, payload.key, hash1, hash2);
                temporaryFile = Files.createTempFile(payload.path.getParent(), "ysm-", ".tmp");
                Files.write(temporaryFile, data);
                Files.move(temporaryFile, payload.path, StandardCopyOption.REPLACE_EXISTING);
                payload.available = true;
            } catch (Exception e) {
                YesSteveModel.LOGGER.error("[YSM] Failed to cache downloaded model {}", uuid, e);
            } finally {
                if (temporaryFile != null) {
                    try {
                        Files.deleteIfExists(temporaryFile);
                    } catch (IOException e) {
                        YesSteveModel.LOGGER.warn("[YSM] Failed to remove temporary cache file {}", temporaryFile, e);
                    }
                }
                Minecraft.getInstance().execute(() -> finishCacheDownload(catalog));
            }
        });
    }

    private static void finishCacheDownload(Map<String, CatalogModel> catalog) {
        if (catalog != modelCatalog) return;
        int remaining = pendingModelsCount.decrementAndGet();
        if (syncState.currentState == SyncState.SYNCING) {
            int downloaded = ++syncState.syncedModels;
            forEachGuiWidget(widget -> widget.onSyncProgress(syncState.totalModels, downloaded));
        }
        if (remaining == 0) onSyncComplete();
    }

    private static ModelAssembly parseModel(byte[] decompressed, String modelId, boolean isAuth) throws Exception {
        try (YSMBinaryDeserializer deserializer = new YSMBinaryDeserializer(decompressed, 32)) {
            RawYsmModel rawModel = deserializer.deserializeKeepOpen();
            YSMByteBuf reader = deserializer.getReader();
            rawModel.footer.version = reader.readVarInt();
            rawModel.footer.unkInt1 = reader.readVarInt();
            if (rawModel.footer.unkInt1 != 0) {
                rawModel.footer.rand = reader.readString();
            }
            rawModel.footer.time = reader.readVarLong();
            if (rawModel.footer.unkInt1 != 0) {
                rawModel.footer.extra = reader.readString();
                rawModel.footer.unkInt2 = reader.readVarInt();
            }
            return ModelAssemblyFactory.buildAssembly(YSMClientMapper.buildParsedBundle(rawModel, modelId), false, isAuth);
        }
    }

    private static OrderedStringMap<String, OuterFileTexture> toOrderedTextureMap(Map<String, OuterFileTexture> textures) {
        if (textures == null || textures.isEmpty()) {
            return new OrderedStringMap<>(new String[0], new OuterFileTexture[0]);
        }
        return new OrderedStringMap<>(
                textures.keySet().toArray(new String[0]),
                textures.values().toArray(new OuterFileTexture[0])
        );
    }

    private static void resetClientState() {
        catalogGeneration++;
        if (catalogScan != null) {
            catalogScan.cancel(true);
            catalogScan = null;
        }
        syncStep = 1;
        key1 = null;
        lastKey = null;
        serverKey = null;
        clientKey = null;

        cacheWriteExecutor.getQueue().clear();
        modelLoadExecutor.getQueue().clear();
        currentCacheFolderName = null;
        localPlayerModelId = null;
        pendingModelsCount.set(0);
        // The local catalog shares disk payload descriptors, including completed downloads.
        pendingDownloads.values().forEach(payload -> payload.incoming = null);
        pendingDownloads.clear();
        modelCatalog = Collections.unmodifiableMap(copyCatalog(localCatalog));
        removeModels(modelAssemblyMap.keySet().stream().filter(id -> !"default".equals(id)).toList());
        modelUsers.clear();
        serverConnection = null;

        onModelPacksReceived(localPacks);

        forEachGuiWidget(l -> {
            try {
                l.onSyncBegin();
            } catch (Throwable t) {
                t.printStackTrace();
            }
        });
    }

    public static SyncStatus getSyncStatus() {
        RenderSystem.assertOnRenderThread();
        return syncState;
    }

    public static Map<String, ModelAssembly> getModelAssemblyMap() {
        return modelAssemblyMap;
    }

    public static Map<String, ModelPackData> getModelPackMap() {
        return modelPackMap;
    }

    public static Optional<ModelAssembly> getModelContext(String str) {
        return Optional.ofNullable(modelAssemblyMap.get(str));
    }

    public static ModelAssembly getLocalModelContext() {
        runPendingModelCallback();
        flushPendingModels();

        ModelAssembly model = localModelContext;
        if (model != null) return model;

        // 触发预加载
        loadDefaultModel();
        model = localModelContext;
        if (model != null) return model;

        Map<String, ModelAssembly> reg = modelAssemblyMap;
        if (reg != null && !reg.isEmpty()) {
            model = reg.get("default");
            if (model == null) {
                for (ModelAssembly v : reg.values()) {
                    if (v != null) {
                        model = v;
                        break;
                    }
                }
            }
            if (model != null) {
                localModelContext = model;
                return model;
            }
        }
        return null;
    }

    private static final ResourceLocation MISSING_DEFAULT_TEXTURE = ResourceLocation.fromNamespaceAndPath(YesSteveModel.MOD_ID, "textures/missing_default");

    public static ResourceLocation getDefaultTexture() {
        if (defaultTexture != null) {
            return defaultTexture.getResourceLocation().orElse(MISSING_DEFAULT_TEXTURE);
        }
        return MISSING_DEFAULT_TEXTURE;
    }

    public static <T extends IGuiWidget> T registerGuiWidget(T t) {
        guiWidgets.put(t, null);
        return t;
    }

    public static void unregisterGuiWidget(IGuiWidget guiWidget) {
        guiWidgets.remove(guiWidget, null);
    }

    private static void forEachGuiWidget(Consumer<IGuiWidget> consumer) {
        Iterator<IGuiWidget> it = guiWidgets.keySet().iterator();
        while (it.hasNext()) {
            try {
                consumer.accept(it.next());
            } catch (Throwable th) {
                th.printStackTrace();
            }
        }
    }

    public static void resetSync() {
        Minecraft.getInstance().execute(() -> {
            resetClientState();
            syncState.setState(SyncState.WAITING);
        });
    }

    private static void sendModelFile(ByteBuffer byteBuffer) {
        byte[] data = new byte[byteBuffer.remaining()];
        byteBuffer.get(data);
        if (Minecraft.getInstance().player != null) {
            try {
                NetworkHandler.sendToServer(new C2SModelSyncPayload(data));
                return;
            } catch (Exception e) {
                e.printStackTrace();
                return;
            }
        }
        Connection connection = serverConnection;
        if (connection == null || !connection.isConnected()) {
            return;
        }
        try {
            connection.send(new ServerboundCustomPayloadPacket(new C2SModelSyncPayload(data)));
        } catch (Exception e2) {
            e2.printStackTrace();
        }
    }

    public static void startSync(Connection connection, ByteBuffer byteBuffer) {
        Minecraft.getInstance().execute(() -> {
            if (!connection.isConnected()) return;
            YesSteveModel.LOGGER.info("[YSM] startSync called, syncStep={}", syncStep);
            serverConnection = connection;
            processServerData(byteBuffer);
        });
    }

    public static void onSyncConnected() {
        YesSteveModel.LOGGER.info("[YSM] onSyncConnected: isLocalServer={}", Minecraft.getInstance().isLocalServer());
        if (Minecraft.getInstance().isLocalServer()) {
            syncState.setState(SyncState.LOADING);
        } else {
            syncState.setState(SyncState.IDLE);
        }
        forEachGuiWidget(IGuiWidget::onSyncBegin);
    }

    private static void onSyncProgress(int totalModels) {
        if (totalModels == -1) {
            Minecraft.getInstance().execute(() -> {
                syncState.setState(SyncState.PREPARING);
                forEachGuiWidget(IGuiWidget::onSyncError);
            });
        } else {
            Minecraft.getInstance().execute(() -> {
                if (totalModels > 0) {
                    syncState.startSyncing(totalModels);
                } else {
                    syncState.setState(SyncState.IDLE);
                }
                forEachGuiWidget(guiWidget -> guiWidget.onSyncProgress(totalModels, 0));
            });
        }
    }

    private static void onModelPacksReceived(ModelPackData[] packDataArr) {
        Object2ReferenceOpenHashMap<String, ModelPackData> newPackMap = new Object2ReferenceOpenHashMap<>();

        for (ModelPackData packData : packDataArr) {
            if (StringUtils.isBlank(packData.getName())) {
                packData = new ModelPackData(packData.getPath(), FileTypeUtil.getFinalPathSegment(packData.getPath()), packData.getDescription(), packData.getTexture(), packData.getTranslations());
            }
            newPackMap.put(packData.getPath(), packData);
            OuterFileTexture iconTexture = packData.getTexture();
            if (iconTexture != null) {
                ResourceLocation location2 = FileTypeUtil.getPackIconLocation(packData.getPath());
                Minecraft.getInstance().submit(() -> {
                    Minecraft.getInstance().getTextureManager().register(location2, iconTexture);
                });
            }
        }

        for (ModelPackData packData : modelPackMap.values()) {
            ModelPackData replacement = newPackMap.get(packData.getPath());
            if (packData.getTexture() != null && (replacement == null || replacement.getTexture() == null)) {
                ResourceLocation location = FileTypeUtil.getPackIconLocation(packData.getPath());
                Minecraft.getInstance().submit(() -> Minecraft.getInstance().getTextureManager().release(location));
            }
        }
        modelPackMap = newPackMap;
    }

    private static Map<String, CatalogModel> copyCatalog(Map<String, CatalogModel> source) {
        Map<String, CatalogModel> copy = new LinkedHashMap<>();
        source.forEach((id, model) -> copy.put(id, new CatalogModel(model.payload, model.requiresAuthorization)));
        return copy;
    }

    private static void installCatalog(Map<String, CatalogModel> models, ModelPackData[] packs) {
        Map<String, CatalogModel> previous = modelCatalog;
        modelCatalog = Collections.unmodifiableMap(models);
        modelLoadExecutor.getQueue().clear();
        List<String> obsolete = new ArrayList<>();
        for (String id : modelAssemblyMap.keySet()) {
            if ("default".equals(id)) continue;
            CatalogModel old = previous.get(id);
            CatalogModel next = models.get(id);
            if (old == null || next == null || !next.payload.available || !old.payload.path.equals(next.payload.path)) {
                obsolete.add(id);
            } else {
                next.lastUsed = old.lastUsed;
                modelAssemblyMap.get(id).getTextureRegistry().setAuthModel(next.requiresAuthorization);
            }
        }
        removeModels(obsolete);
        onModelPacksReceived(packs);
        forEachGuiWidget(widget -> widget.onModelsLoaded(modelAssemblyMap));
        requestModel(localPlayerModelId);
    }

    public static Set<String> getAvailableModelIds() {
        Set<String> ids = new LinkedHashSet<>(modelCatalog.keySet());
        if (localModelContext != null || modelAssemblyMap.containsKey("default")) ids.add("default");
        return ids;
    }

    public static boolean requiresAuthorization(String modelId) {
        CatalogModel entry = modelCatalog.get(modelId);
        return entry != null && entry.requiresAuthorization;
    }

    public static void prioritizeLocalModel(String modelId) {
        localPlayerModelId = modelId;
        requestModel(modelId);
    }

    public static void requestModel(@Nullable String modelId) {
        if (modelId == null || "default".equals(modelId)) return;
        Minecraft minecraft = Minecraft.getInstance();
        if (!minecraft.isSameThread()) {
            minecraft.execute(() -> requestModel(modelId));
            return;
        }
        CatalogModel entry = modelCatalog.get(modelId);
        if (entry == null) return;
        long now = System.nanoTime();
        entry.lastUsed = now;
        if (modelAssemblyMap.containsKey(modelId) || entry.loading || !entry.payload.available
                || (entry.retryAt != 0 && now - entry.retryAt < 0)) return;

        entry.loading = true;
        try {
            // Model assembly inherits animations from the built-in default model.
            runPendingModelCallback();
            modelLoadExecutor.execute(() -> loadRequestedModel(modelId, entry));
        } catch (RejectedExecutionException e) {
            entry.loading = false;
            entry.retryAt = System.nanoTime() + RETRY_DELAY;
        }
    }

    private static void loadRequestedModel(String modelId, CatalogModel entry) {
        ModelAssembly assembly = null;
        boolean failed = false;
        try {
            if (modelCatalog.get(modelId) == entry && System.nanoTime() - entry.lastUsed <= REQUEST_MAX_AGE) {
                CachedPayload payload = entry.payload;
                byte[] data = YsmCrypt.read(Files.readAllBytes(payload.path), payload.key);
                assembly = parseModel(data, modelId, entry.requiresAuthorization);
            }
        } catch (Exception e) {
            failed = true;
            YesSteveModel.LOGGER.error("[YSM] Failed to load requested model {}", modelId, e);
        } finally {
            ModelAssembly result = assembly;
            boolean retryLater = failed;
            Minecraft.getInstance().execute(() -> finishModelLoad(modelId, entry, result, retryLater));
        }
    }

    private static void finishModelLoad(String modelId, CatalogModel entry, @Nullable ModelAssembly assembly, boolean failed) {
        if (modelCatalog.get(modelId) != entry) return;
        entry.loading = false;
        if (failed) entry.retryAt = System.nanoTime() + FAILED_MODEL_DELAY;
        if (assembly == null || System.nanoTime() - entry.lastUsed > REQUEST_MAX_AGE) return;

        var updated = new Object2ReferenceOpenHashMap<>(modelAssemblyMap);
        updated.put(modelId, assembly);
        modelAssemblyMap = updated;
        forEachGuiWidget(widget -> widget.onModelsUpdated(updated));
        YesSteveModel.LOGGER.debug("[YSM] Loaded model on demand: {} ({} resident)", modelId, updated.size());
    }

    public static Optional<ModelAssembly> getModelForEntity(GeoEntity<?> user) {
        String id = user.getModelId();
        var player = Minecraft.getInstance().player;
        var entity = user.getEntity();
        int distance = GeneralConfig.MODEL_LOAD_DISTANCE.get();
        if (!"default".equals(id) && !(user instanceof PlayerPreviewEntity)
                && (player == null || (entity != player && (entity.level() != player.level() || entity.distanceToSqr(player) > distance * distance)))) {
            return Optional.empty();
        }
        requestModel(id);
        Optional<ModelAssembly> assembly = getModelContext(id);
        if (!"default".equals(id) && assembly.isPresent()) modelUsers.put(user, Boolean.TRUE);
        return assembly;
    }

    public static void tickModelCache() {
        var player = Minecraft.getInstance().player;
        if (player != null) {
            var self = player.getCapability(PlayerCapabilityProvider.PLAYER_CAP);
            requestModel(self == null || "default".equals(self.getModelId()) ? localPlayerModelId : self.getModelId());
            if (!GeneralConfig.DISABLE_OTHER_MODEL.get()) {
                int distance = GeneralConfig.MODEL_LOAD_DISTANCE.get();
                for (var nearby : player.level().players()) {
                    if (nearby == player || nearby.isSpectator() || nearby.distanceToSqr(player) > distance * distance) continue;
                    var capability = nearby.getCapability(PlayerCapabilityProvider.PLAYER_CAP);
                    if (capability != null && capability.isModelActive()) requestModel(capability.getModelId());
                }
            }
        }
        long now = System.nanoTime();
        if (now - lastPruneAt < TimeUnit.SECONDS.toNanos(1)) return;
        lastPruneAt = now;
        long maxIdle = TimeUnit.SECONDS.toNanos(GeneralConfig.MODEL_IDLE_UNLOAD_SECONDS.get());
        List<String> expired = new ArrayList<>();
        for (String id : modelAssemblyMap.keySet()) {
            CatalogModel entry = modelCatalog.get(id);
            if (entry != null && !"default".equals(id) && now - entry.lastUsed >= maxIdle) expired.add(id);
        }
        if (!expired.isEmpty()) {
            removeModels(expired);
            YesSteveModel.LOGGER.debug("[YSM] Released {} idle models ({} resident)", expired.size(), modelAssemblyMap.size());
        }
    }

    private static void removeModels(Collection<String> ids) {
        if (ids.isEmpty()) return;
        var updated = new Object2ReferenceOpenHashMap<>(modelAssemblyMap);
        Set<ModelAssembly> removed = Collections.newSetFromMap(new IdentityHashMap<>());
        for (String id : ids) {
            ModelAssembly assembly = updated.remove(id);
            if (assembly != null) removed.add(assembly);
        }
        modelAssemblyMap = updated;
        for (GeoEntity<?> user : new ArrayList<>(modelUsers.keySet())) {
            user.invalidateModels(removed);
        }
        forEachGuiWidget(widget -> widget.onModelsUpdated(updated));
        for (ModelAssembly assembly : removed) {
            for (AbstractTexture tex : assembly.getTextures()) UploadManager.disposeTexture(tex);
        }
    }

    public static String getLocalPlayerModelId() {
        return localPlayerModelId;
    }

    private static void onModelDataReceived(@Nullable ClientModelInfo parsedBundle, String modelId, boolean isPrimary, boolean isAuth) throws Exception {        if (isPrimary) {
            pendingModelCallback = () -> {
                processModelData(parsedBundle, modelId, true, false);
            };
        } else {
            runPendingModelCallback();
            processModelData(parsedBundle, modelId, false, isAuth);
        }
    }

    public static void runPendingModelCallback() {
        Runnable runnable = pendingModelCallback;
        if (runnable != null) {
            synchronized (runnable) {
                Runnable runnable2 = pendingModelCallback;
                if (runnable2 != null) {
                    runnable2.run();
                    pendingModelCallback = null;
                }
            }
        }
    }

    public static void processModelData(@Nullable ClientModelInfo parsedBundle, String modelId, boolean isPrimary, boolean isAuth) {
        if (parsedBundle != null) {
            try {
                ModelAssembly runtimeModel = ModelAssemblyFactory.buildAssembly(parsedBundle, isPrimary, isAuth);
                pendingModelQueue.add(Pair.of(runtimeModel, modelId));
                if (isPrimary) {
                    localModelContext = runtimeModel;
                    if (runtimeModel.getAnimationBundle().getTextures().size() > 0) {
                        Runnable registerTexture = () -> {
                            defaultTexture = UploadManager.getOrCreateLocatable(runtimeModel.getAnimationBundle().getTextures().getValueAt(0), true);
                        };
                        if (RenderSystem.isOnRenderThread()) {
                            registerTexture.run();
                        } else {
                            Minecraft.getInstance().execute(registerTexture);
                        }
                    }
                    return;
                }
            } catch (Exception e) {
                if (isPrimary) throw e;
                YesSteveModel.LOGGER.error(
                        new StringFormattedMessage("Failed to process {}", modelId), e);
                return;
            }
        }
        Minecraft.getInstance().execute(() -> {
            if (syncState.currentState == SyncState.SYNCING) {
                syncState.syncedModels++;
                int loaded = syncState.syncedModels;
                if (loaded == syncState.totalModels) {
                    syncState.setState(SyncState.IDLE);
                }
                forEachGuiWidget(guiWidget -> {
                    guiWidget.onSyncProgress(syncState.getTotalModels(), loaded);
                });
            }
        });
    }

    private static void onSyncComplete() {
        syncStep = 1;
        pendingDownloads.clear();

        Minecraft.getInstance().execute(() -> {
            syncState.setState(SyncState.IDLE);
            forEachGuiWidget(IGuiWidget::onSyncComplete);
        });
    }

    private static void onSyncError(@Nullable Object obj) {
        Minecraft.getInstance().execute(() -> {
            syncState.setState(SyncState.IDLE);
            forEachGuiWidget(guiWidget -> {
                guiWidget.onSyncMessage(obj == null ? null : (Component) obj);
            });
            if (obj instanceof Component component) {
                if (Minecraft.getInstance().player != null) {
                    Minecraft.getInstance().player.sendSystemMessage(component);
                }
                YesSteveModel.LOGGER.error(component.getString(256));
            }
        });
    }

    public static void flushPendingModels() {
        if (pendingModelQueue.isEmpty())
            return;

        Object2ReferenceOpenHashMap<String, ModelAssembly> object2ReferenceOpenHashMap = new Object2ReferenceOpenHashMap<>(modelAssemblyMap);
        while (true) {
            Pair<ModelAssembly, String> pairPoll = pendingModelQueue.poll();
            if (pairPoll != null) {
                object2ReferenceOpenHashMap.put(pairPoll.getRight(), pairPoll.getLeft());
            } else {
                modelAssemblyMap = object2ReferenceOpenHashMap;
                forEachGuiWidget(guiWidget -> guiWidget.onModelsUpdated(object2ReferenceOpenHashMap));
                return;
            }
        }
    }

    public static int getPendingModelCount() {
        return pendingModelQueue.size();
    }

    public static class SyncStatus {
        private SyncState currentState = SyncState.WAITING;

        private int totalModels = -1;

        private int syncedModels = -1;

        public SyncState getCurrentState() {
            return this.currentState;
        }

        public int getSyncedModels() {
            return this.syncedModels;
        }

        public int getTotalModels() {
            return this.totalModels;
        }

        public void setState(SyncState syncState) {
            this.currentState = syncState;
            this.totalModels = -1;
            this.syncedModels = -1;
        }

        public void startSyncing(int totalModels) {
            this.currentState = SyncState.SYNCING;
            this.totalModels = totalModels;
            this.syncedModels = 0;
        }
    }

    public static void exportAllCachedModels(@Nullable String extra, @Nullable Consumer<ExportResult> callback) {
        YSMThreadPool.submit(() -> {
            try {
                if (clientKey == null) {
                    if (callback != null) {
                        callback.accept(new ExportResult(false, Component.literal("未连接到服务器或尚未完成握手同步，无法获取客户端解密密钥。"), "", "", 0));
                    }
                    return;
                }

                String folder = currentCacheFolderName != null ? currentCacheFolderName : "default_cache";
                File cacheDir = ServerModelManager.CACHE_CLIENT.resolve(folder).toFile();

                if (!cacheDir.exists() || !cacheDir.isDirectory()) {
                    if (callback != null) {
                        callback.accept(new ExportResult(false, Component.literal("尚未生成任何缓存或缓存文件夹不存在: " + folder), "", "", 0));
                    }
                    return;
                }

                File[] files = cacheDir.listFiles();
                if (files == null || files.length == 0) {
                    if (callback != null) {
                        callback.accept(new ExportResult(false, Component.literal("缓存文件夹中没有任何模型可供导出。"), "", "", 0));
                    }
                    return;
                }

                int successCount = 0;
                for (File file : files) {
                    if (!file.isFile()) continue;

                    try {
                        byte[] fileBytes = Files.readAllBytes(file.toPath());
                        byte[] clearText = YsmCrypt.read(fileBytes, clientKey);

                        int coreDataLength;
                        String exportName = file.getName(); // Fallback name

                        try (YSMBinaryDeserializer deserializer = new YSMBinaryDeserializer(clearText, 32)) {
                            RawYsmModel rawModel = deserializer.deserializeKeepOpen();
                            coreDataLength = deserializer.getReader().getRawBuf().readerIndex();

                            if (rawModel.metadata != null && rawModel.metadata.name != null && !rawModel.metadata.name.trim().isEmpty()) {
                                exportName = rawModel.metadata.name.trim();
                            } else if (rawModel.properties != null && rawModel.properties.sha256 != null && !rawModel.properties.sha256.isEmpty()) {
                                exportName = rawModel.properties.sha256;
                            }
                        }

                        exportName = exportName.replaceAll("[\\\\/:*?\"<>|]", "_");

                        try (YSMByteBuf outBuf = new YSMByteBuf(Unpooled.buffer())) {
                            outBuf.writeDword(32);

                            outBuf.getRawBuf().writeBytes(clearText, 0, coreDataLength);

                            outBuf.writeVarInt(32); // Version
                            outBuf.writeVarInt(1);

                            byte[] randBytes = new byte[8];
                            SECURE_RANDOM.nextBytes(randBytes);
                            StringBuilder sb = new StringBuilder(16);
                            for (byte b : randBytes) {
                                sb.append(String.format("%02x", b));
                            }
                            outBuf.writeString(sb.toString()); // rand hash

                            outBuf.writeVarLong(java.time.Instant.now().getEpochSecond()); // time
                            outBuf.writeString(extra != null ? extra : ""); // extra info
                            outBuf.writeVarInt(0); // padding

                            byte[] rawBytes = new byte[outBuf.getRawBuf().readableBytes()];
                            outBuf.getRawBuf().readBytes(rawBytes);

                            byte[] finalEncrypted = YsmCrypt.encryptYsmFile(rawBytes);

                            Path exportPath = ServerModelManager.EXPORT.resolve(exportName + ".ysm");
                            Files.createDirectories(exportPath.getParent());
                            Files.write(exportPath, finalEncrypted);

                            successCount++;
                            YesSteveModel.LOGGER.info("[YSM] Successfully exported cached model to: " + exportPath);
                        }
                    } catch (Exception e) {
                        YesSteveModel.LOGGER.error("[YSM] Failed to export cached model: " + file.getName(), e);
                    }
                }

                if (callback != null) {
                    String displayPath = Paths.get("export").toString();
                    if (successCount > 0) {
                        callback.accept(new ExportResult(true, null, displayPath, "", 0));
                    } else {
                        callback.accept(new ExportResult(false, Component.literal("导出完成，但没有成功导出任何模型。可能是缓存已损坏。"), "", "", 0));
                    }
                }
            } catch (Exception e) {
                YesSteveModel.LOGGER.error("[YSM] Error during batch export", e);
                if (callback != null) {
                    callback.accept(new ExportResult(false, Component.literal("批量导出过程发生严重错误: " + e.getMessage()), "", "", 0));
                }
            }
        });
    }
}
