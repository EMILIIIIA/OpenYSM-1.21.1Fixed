package com.elfmcys.yesstevemodel.model;

import com.elfmcys.yesstevemodel.YesSteveModel;
import com.elfmcys.yesstevemodel.capability.AuthModelsCapability;
import com.elfmcys.yesstevemodel.capability.AuthModelsCapabilityProvider;
import com.elfmcys.yesstevemodel.capability.ModelInfoCapability;
import com.elfmcys.yesstevemodel.capability.ModelInfoCapabilityProvider;
import com.elfmcys.yesstevemodel.client.ExportResult;
import com.elfmcys.yesstevemodel.config.ServerConfig;
import com.elfmcys.yesstevemodel.model.format.*;
import com.elfmcys.yesstevemodel.network.NetworkHandler;
import com.elfmcys.yesstevemodel.network.message.S2CModelSyncPayload;
import com.elfmcys.yesstevemodel.network.message.S2CSyncAuthModelsPacket;
import com.elfmcys.yesstevemodel.resource.YSMBinaryDeserializer;
import com.elfmcys.yesstevemodel.resource.YSMBinarySerializer;
import com.elfmcys.yesstevemodel.resource.YSMFolderDeserializer;
import com.elfmcys.yesstevemodel.resource.pojo.RawYsmModel;
import com.elfmcys.yesstevemodel.util.DigestUtil;
import com.elfmcys.yesstevemodel.util.YSMNativeHelper;
import com.elfmcys.yesstevemodel.util.YSMThreadPool;
import com.google.common.util.concurrent.RateLimiter;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.netty.buffer.Unpooled;
import it.unimi.dsi.fastutil.floats.FloatReferencePair;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import net.minecraft.client.Minecraft;
import net.minecraft.network.Connection;
import net.minecraft.network.PacketSendListener;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.server.ServerLifecycleHooks;
import net.neoforged.neoforgespi.locating.IModFile;
import org.apache.commons.lang3.tuple.Pair;
import org.jetbrains.annotations.Nullable;
import rip.ysm.legacy.YesModelUtils;
import rip.ysm.security.YSMByteBuf;
import rip.ysm.security.YsmCrypt;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.SecureRandom;
import java.util.*;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;
import java.util.stream.Stream;

public final class ServerModelManager {
    /**
     * 配置相关文件夹
     */
    public static final Path FOLDER = Paths.get("config", YesSteveModel.MOD_ID);

    /**
     * 自定义模型所放置的文件夹
     */
    public static final Path BUILT = FOLDER.resolve("built");
    public static final Path CUSTOM = FOLDER.resolve("custom");
    public static final Path AUTH = FOLDER.resolve("auth");
    public static final Path EXPORT = FOLDER.resolve("export");

    /**
     * 生成缓存文件的文件夹
     */
    public static final Path CACHE = FOLDER.resolve("cache");
    public static final Path CACHE_SERVER_INDEX_FILE = CACHE.resolve("server_index");
    public static final Path CACHE_SERVER = CACHE.resolve("server");
    public static final Path CACHE_CLIENT = CACHE.resolve("client");

    /**
     * 模型名称 -> 模型额外信息缓存
     * 可以方便的通过此缓存，来判断客户端发来的 MD5 在不在服务端
     * 从而将服务器文件发送给玩家
     * 还可以获取其他服务端模型信息
     */
    private static volatile Map<String, ServerModelData> CACHE_NAME_INFO = new HashMap<>();

    private static IntOpenHashSet modelHashSet = new IntOpenHashSet();

    /**
     * 放置授权模型名称
     */
    private static volatile Set<String> AUTH_MODELS = new HashSet<>();

    private static final Map<UUID, PlayerSyncState> syncStates = new ConcurrentHashMap<>();
    private static volatile Map<String, ServerPackData> packs = Map.of();
    private static final SecureRandom theRandom = new SecureRandom();
    public static byte[] serverKey;
    private static volatile boolean initialized = false;

    // Keep the handshake worker free while model data is read or waits for bandwidth.
    private static final RateLimiter bandwidthLimiter = RateLimiter.create(5 * 125_000.0);
    private static final ThreadPoolExecutor modelTransferExecutor = new ThreadPoolExecutor(
            1, 1, 30, TimeUnit.SECONDS, new ArrayBlockingQueue<>(128), task -> {
                Thread thread = new Thread(task, "YSM Model Transfer");
                thread.setDaemon(true);
                return thread;
            });

    static {
        modelTransferExecutor.allowCoreThreadTimeOut(true);
    }

    private static synchronized void submitModelTransfer(Runnable task) {
        int threads = ServerConfig.THREAD_COUNT.get();
        if (threads == 0) {
            threads = Math.max(2, Runtime.getRuntime().availableProcessors() - 1);
        }
        if (threads > modelTransferExecutor.getMaximumPoolSize()) {
            modelTransferExecutor.setMaximumPoolSize(threads);
        }
        modelTransferExecutor.setCorePoolSize(threads);
        modelTransferExecutor.setMaximumPoolSize(threads);
        modelTransferExecutor.execute(task);
    }

    public static class ServerPackData {
        public String folderPath;
        public byte[] iconData;
        public int iconWidth, iconHeight, iconFormat;
        public String name;
        public String description;
        public Map<String, Map<String, String>> lang;
    }

    private static final Object SCAN_LOCK = new Object();
    private static volatile boolean modelScanDone = false;
    @Nullable
    private static volatile ModelLoadResult lastModelLoadResult = null;

    /**
     * 启动阶段用：已经完整扫过一遍就直接返回。
     * 原来 common setup 里 reloadPacks() 被调用两次、服务器启动时 loadModels() 又扫一次，
     * 等于把 ~900 个模型完整解析 3 遍（日志里同一批错误也正好出现 3 次），启动明显变慢。
     */
    public static void ensureLoaded() throws IOException {
        if (modelScanDone) {
            return;
        }
        synchronized (SCAN_LOCK) {
            if (modelScanDone) {
                return;
            }
            reloadPacksInternal();
        }
    }

    /** 强制重扫（/ysm reload、模型目录变动等场景） */
    public static void reloadPacks() throws IOException {
        synchronized (SCAN_LOCK) {
            modelScanDone = false;
            lastModelLoadResult = null;
            reloadPacksInternal();
        }
    }

    private static void reloadPacksInternal() throws IOException {
        createFolder(FOLDER);
        createFolder(BUILT);
        createFolder(CUSTOM);
        createFolder(AUTH);
        createFolder(EXPORT);

        createFolder(CACHE);
        createFolder(CACHE_SERVER);
        createFolder(CACHE_CLIENT);

        extractBuiltinModels();

        Files.writeString(BUILT.resolve("notice.txt"),
                "This directory is cleared every time the game starts!\n" +
                        "该目录会在每次游戏启动时清空！",
                StandardCharsets.UTF_8);

        Path blacklistFile = FOLDER.resolve("blacklist.txt");
        if (!Files.exists(blacklistFile)) {
            String content =
                    "# Yes Steve Model 模组 - 内置模型黑名单配置文件\n" +
                            "# Yes Steve Model Mod - Built-in Model Blacklist Configuration File\n" +
                            "\n" +
                            "# 功能说明：\n" +
                            "# 随着内置模型数量的增加，为了满足个性化定制需求，本模组提供了黑名单功能\n" +
                            "# 允许用户选择性地禁用不需要的内置模型，以节省存储空间和加载时间\n" +
                            "#\n" +
                            "# Feature Description:\n" +
                            "# As the number of built-in models increases, this mod provides blacklist functionality\n" +
                            "# to meet customization needs, allowing users to selectively disable unwanted built-in\n" +
                            "# models to save storage space and loading time.\n" +
                            "\n" +
                            "# 使用方法：\n" +
                            "# 1. 在游戏启动前编辑此文件\n" +
                            "# 2. 清空 <游戏目录>/config/yes_steve_model/builtin 文件夹中的已解压模型文件\n" +
                            "# 3. 重新启动游戏，模组将根据黑名单规则跳过指定模型的解压\n" +
                            "#\n" +
                            "# Usage Instructions:\n" +
                            "# 1. Edit this file before starting the game\n" +
                            "# 2. Clear extracted model files in <game_directory>/config/yes_steve_model/builtin folder\n" +
                            "# 3. Restart the game, the mod will skip extracting specified models based on blacklist rules\n" +
                            "\n" +
                            "# 注意事项：\n" +
                            "# - default 模型采用特殊加载机制，无法通过黑名单禁用\n" +
                            "# - 配置文件位置：<游戏目录>/config/yes_steve_model/blacklist.txt\n" +
                            "# - 以 # 开头的行被视为注释，不会被处理\n" +
                            "# - 每行一个规则，使用正则表达式匹配模型的完整解压路径\n" +
                            "#\n" +
                            "# Important Notes:\n" +
                            "# - The default model uses special loading mechanism and cannot be disabled via blacklist\n" +
                            "# - Config file location: <game_directory>/config/yes_steve_model/blacklist.txt\n" +
                            "# - Lines starting with # are comments and will not be processed\n" +
                            "# - One rule per line, using regular expressions to match the complete extraction path of models\n" +
                            "\n" +
                            "# 路径匹配规则：\n" +
                            "# 模组解压时会使用以下格式的路径进行正则表达式匹配：\n" +
                            "#\n" +
                            "# Path Matching Rules:\n" +
                            "# The mod will use the following path formats for regular expression matching during extraction:\n" +
                            "#\n" +
                            "# assets/yes_steve_model/builtin/wine_fox/01_taisho_maid/animations/arrow.animation.json\n" +
                            "# assets/yes_steve_model/builtin/wine_fox/01_taisho_maid/avatar/nico.png\n" +
                            "# assets/yes_steve_model/builtin/misc/2_steve/ysm.json\n" +
                            "\n" +
                            "# 配置示例：\n" +
                            "# 重要提示：下面的示例都以 # 开头，这表示它们目前是注释状态，不会生效\n" +
                            "# 如果你想要启用某个规则，请删除该行开头的 # 号和空格\n" +
                            "#\n" +
                            "# Configuration Examples:\n" +
                            "# Important Notice: All examples below start with #, meaning they are currently commented out and inactive\n" +
                            "# To enable a rule, delete the # symbol and space at the beginning of that line\n" +
                            "\n" +
                            "# 示例1：禁用所有酒狐系列模型 | Example 1: Disable all Wine Fox series models\n" +
                            "# assets/yes_steve_model/builtin/wine_fox/.*\n" +
                            "\n" +
                            "# 示例2：禁用杂项模型文件夹下的所有模型 | Example 2: Disable all models in misc folder\n" +
                            "# assets/yes_steve_model/builtin/misc/.*\n" +
                            "\n" +
                            "# 示例3：禁用特定的大正女仆酒狐模型 | Example 3: Disable specific Taisho Maid Wine Fox model\n" +
                            "# assets/yes_steve_model/builtin/wine_fox/01_taisho_maid/.*\n" +
                            "\n" +
                            "# 示例4：禁用所有内置模型 | Example 4: Disable all built-in models\n" +
                            "# .*";
            Files.writeString(blacklistFile, content, StandardCharsets.UTF_8);
        }
        processBlacklist(blacklistFile);

        Path serverIndex = CACHE_SERVER_INDEX_FILE;
        byte[] serverKeyBytes;

        if (Files.exists(serverIndex)) {
            try {
                String jsonStr = Files.readString(serverIndex, StandardCharsets.UTF_8);
                JsonObject jsonElement = JsonParser.parseString(jsonStr).getAsJsonObject();

                if (jsonElement.get("server_key") != null && jsonElement.get("server_key").getAsJsonPrimitive().isString()) {
                    serverKeyBytes = Base64.getDecoder().decode(jsonElement.get("server_key").getAsString());
                    if (serverKeyBytes.length != 56) {
                        throw new IllegalStateException("ServerKey length must be 56 bytes, but got " + serverKeyBytes.length);
                    }
                } else {
                    serverKeyBytes = new byte[56];
                    new SecureRandom().nextBytes(serverKeyBytes);
                    jsonElement.addProperty("server_key", Base64.getEncoder().encodeToString(serverKeyBytes));
                    Files.writeString(serverIndex, jsonElement.toString(), StandardCharsets.UTF_8);
                }
            } catch (Exception e) {
                serverKeyBytes = new byte[56];
                new SecureRandom().nextBytes(serverKeyBytes);
                JsonObject jsonElement = new JsonObject();
                jsonElement.addProperty("server_key", Base64.getEncoder().encodeToString(serverKeyBytes));
                Files.writeString(serverIndex, jsonElement.toString(), StandardCharsets.UTF_8);
            }
        } else {
            serverKeyBytes = new byte[56];
            new SecureRandom().nextBytes(serverKeyBytes);
            JsonObject jsonElement = new JsonObject();
            jsonElement.addProperty("server_key", Base64.getEncoder().encodeToString(serverKeyBytes));
            Files.writeString(serverIndex, jsonElement.toString(), StandardCharsets.UTF_8);
        }

        serverKey = serverKeyBytes;
        nativeLoadModels(null);
    }

    private static void extractBuiltinModels() {
        if (Files.isDirectory(BUILT)) {
            try (var s = Files.walk(BUILT)) {
                s.sorted(java.util.Comparator.reverseOrder()).forEach(p -> {
                    if (!p.equals(BUILT)) try {
                        Files.deleteIfExists(p);
                    } catch (IOException ignored) {
                    }
                });
            } catch (IOException ignored) {
            }
        }
        try {
            IModFile modFile = ModList.get().getModFileById(YesSteveModel.MOD_ID).getFile();
            Path modRoot = modFile.getSecureJar().getRootPath();
            Path assetsBuiltin = modRoot.resolve("assets/yes_steve_model/builtin");

            if (!Files.isDirectory(assetsBuiltin)) return;

            try (Stream<Path> walker = Files.walk(assetsBuiltin)) {
                walker.forEach(src -> {
                    try {
                        Path relative = assetsBuiltin.relativize(src);
                        Path dest = ServerModelManager.BUILT.resolve(relative.toString());
                        if (Files.isDirectory(src)) {
                            Files.createDirectories(dest);
                        } else {
                            Files.createDirectories(dest.getParent());
                            try (InputStream in = Files.newInputStream(src)) {
                                Files.copy(in, dest);
                            }
                        }
                    } catch (IOException e) {
                        YesSteveModel.LOGGER.warn("Failed to extract builtin: " + src.getFileName(), e);
                    }
                });
            }
        } catch (Exception e) {
            YesSteveModel.LOGGER.error("Failed to extract builtin models", e);
        }
    }

    private static void processBlacklist(Path blacklistFile) {
        List<Pattern> rules = new ArrayList<>();
        try (BufferedReader reader = Files.newBufferedReader(blacklistFile, StandardCharsets.UTF_8)) {
            String line;
            while ((line = reader.readLine()) != null) {
                line = line.trim();
                if (line.isEmpty() || line.startsWith("#")) continue;
                try {
                    rules.add(Pattern.compile(line));
                } catch (PatternSyntaxException ignored) {
                }
            }
        } catch (IOException e) {
            return;
        }

        if (rules.isEmpty() || !Files.isDirectory(BUILT)) return;

        try (DirectoryStream<Path> groups = Files.newDirectoryStream(BUILT)) {
            for (Path group : groups) {
                if (!Files.isDirectory(group)) continue;
                try (DirectoryStream<Path> models = Files.newDirectoryStream(group)) {
                    for (Path model : models) {
                        if (!Files.isDirectory(model)) continue;
                        String matchPath = "assets/yes_steve_model/builtin/" + group.getFileName() + "/" + model.getFileName() + "/";
                        for (Pattern rule : rules) {
                            if (rule.matcher(matchPath).find()) {
                                deleteRecursively(model);
                                break;
                            }
                        }
                    }
                }
            }
        } catch (IOException ignored) {
        }
    }

    private static void deleteRecursively(Path dir) throws IOException {
        if (!Files.isDirectory(dir)) {
            Files.deleteIfExists(dir);
            return;
        }
        try (DirectoryStream<Path> entries = Files.newDirectoryStream(dir)) {
            for (Path entry : entries) {
                deleteRecursively(entry);
            }
        }
        Files.deleteIfExists(dir);
    }

    private static void createFolder(Path path) {
        File folder = path.toFile();
        if (!folder.isDirectory()) {
            try {
                Files.createDirectories(folder.toPath());
            } catch (Exception e) {
                e.printStackTrace();
            }
        }
    }

    private static final long MODEL_PACKET_TIMEOUT_NANOS = TimeUnit.SECONDS.toNanos(5);
    private static final long BACKPRESSURE_POLL_NANOS = TimeUnit.MILLISECONDS.toNanos(10);

    static class PlayerSyncState {
        byte[] clientKey = new byte[56];
        byte[] key1;
        byte[] clientNextKey;
        int step = 0;
        List<ServerModelData> allowedModels = new ArrayList<>();

        // TODO: 未来可基于UUID持久化，这里目前每次加入生成固定clientKey
        PlayerSyncState() {
            new Random(114514).nextBytes(clientKey);
        }
    }

    public static void nativeSendModelData(UUID uuid, @Nullable ByteBuffer data) {
        if (data != null && !data.hasRemaining() && data.position() > 0) {
            data.flip();
        }

        if (data == null || data.remaining() == 0) {
            syncStates.remove(uuid);
            return;
        }

        PlayerSyncState state = syncStates.get(uuid);
        if (state == null) return;

        try {
            byte[] packetBytes = new byte[data.remaining()];
            data.get(packetBytes);
            System.out.println("Server Handle packet, step=" + state.step + ", length=" + packetBytes.length);

            if (state.step == 1) {
                // 等待Pong
                byte[] decrypted = YsmCrypt.decrypt(packetBytes, state.key1);
                if (decrypted == null || decrypted.length < 56) return;

                // 客戶端生成的密鑰
                state.clientNextKey = Arrays.copyOfRange(decrypted, decrypted.length - 56, decrypted.length);
                byte[] payload = Arrays.copyOfRange(decrypted, 0, decrypted.length - 56);

                try (YSMByteBuf buf = new YSMByteBuf(Unpooled.wrappedBuffer(payload))) {
                    buf.skipGarbageHeader();
                    if (buf.getRawBuf().readByte() != 0x02) return;
                }

                // 發送可用模型
                state.step = 2;
                Connection connection = getPlayerConnection(uuid);
                if (connection != null) {
                    submitModelSync(() -> {
                        if (syncStates.get(uuid) == state && connection.isConnected()) {
                            sendPacket03(uuid, connection, state);
                        }
                    });
                }
            } else if (state.step == 2) {
                byte[] decrypted = YsmCrypt.decrypt(packetBytes, state.key1);
                if (decrypted == null) return;

                try (YSMByteBuf buf = new YSMByteBuf(Unpooled.wrappedBuffer(decrypted))) {
                    buf.skipGarbageHeader();
                    if (buf.getRawBuf().readByte() != 0x04) return;

                    int numRequests = buf.readVarInt();
                    List<long[]> requestedHashes = new ArrayList<>();
                    for (int i = 0; i < numRequests; i++) {
                        requestedHashes.add(new long[]{buf.readVarLong(), buf.readVarLong()});
                    }
                    state.step = 3;
                    sendPacket05(uuid, state, requestedHashes);
                }
            }
        } catch (Exception e) {
            YesSteveModel.LOGGER.error("[YSM] Server sync error for " + uuid, e);
        }
    }

    public static boolean nativeLoadModels(Object callback) {
        synchronized (SCAN_LOCK) {
            ModelLoadResult cached = lastModelLoadResult;
            if (modelScanDone && cached != null) {
                // 复用上次扫描结果，避免重复解析全部模型
                onModelLoadComplete(cached, callback);
                return true;
            }
            return nativeLoadModelsInternal(callback);
        }
    }

    private static boolean nativeLoadModelsInternal(Object callback) {
        try {
            Map<String, ServerModelData> loadedModels = new LinkedHashMap<>();
            Set<String> authIds = new HashSet<>();
            Set<String> validCacheFiles = new HashSet<>();

            Map<String, ServerPackData> scannedPacks = new LinkedHashMap<>();
            scanDirectoryPacks(BUILT, scannedPacks);
            scanDirectoryPacks(CUSTOM, scannedPacks);
            scanDirectoryPacks(AUTH, scannedPacks);

            scanDirectoryModels(BUILT, CACHE_SERVER, loadedModels, authIds, validCacheFiles, false);
            scanDirectoryModels(CUSTOM, CACHE_SERVER, loadedModels, authIds, validCacheFiles, false);
            scanDirectoryModels(AUTH, CACHE_SERVER, loadedModels, authIds, validCacheFiles, true);
            try (Stream<Path> stream = Files.list(CACHE_SERVER)) {
                stream.forEach(file -> {
                    if (!validCacheFiles.contains(file.getFileName().toString())) {
                        try {
                            Files.deleteIfExists(file);
                        } catch (Exception ignored) {
                        }
                    }
                });
            } catch (Exception ignored) {
            }

            ModelLoadResult result = new ModelLoadResult(true, null, loadedModels, authIds.toArray(new String[0]));
            packs = Map.copyOf(scannedPacks);

            lastModelLoadResult = result;
            modelScanDone = true;
            onModelLoadComplete(result, callback);
            return true;
        } catch (Exception e) {
            YesSteveModel.LOGGER.error("[YSM] Model loading failed", e);
            return false;
        }
    }

    private static void scanDirectoryModels(Path baseDir, Path cacheDir, Map<String, ServerModelData> loaded, Set<String> authIds, Set<String> validCaches, boolean isAuth) {
        if (baseDir == null || !Files.isDirectory(baseDir)) return;
        try (Stream<Path> stream = Files.walk(baseDir)) {
            stream.forEach(path -> {
                String fileName = path.getFileName().toString();
                try {
                    if (fileName.equals("ysm.json")) {
                        Path modelDir = path.getParent();
                        // 提取相對路徑作為ID
                        String modelId = baseDir.relativize(modelDir).toString().replace('\\', '/');

                        try (YSMFolderDeserializer deserializer = new YSMFolderDeserializer(modelDir)) {
                            RawYsmModel rawModel = deserializer.deserialize();
                            ServerModelData data = processAndCacheModel(modelId, rawModel, cacheDir, isAuth, validCaches);
                            if (data != null) {
                                loaded.put(modelId, data);
                                if (isAuth) authIds.add(modelId);
                            }
                        }
                    } else if (fileName.endsWith(".ysm")) {
                        String relativePath = baseDir.relativize(path).toString().replace('\\', '/');
                        String modelId = /*relativePath.substring(0, relativePath.length() - 4)*/relativePath;
                        byte[] raw = Files.readAllBytes(path);
                        RawYsmModel rawModel = deserializeYsmFile(raw);
                        if (rawModel != null) {
                            normalizeModel(rawModel, modelId, raw);
                            ServerModelData data = processAndCacheModel(modelId, rawModel, cacheDir, isAuth, validCaches);
                            if (data != null) {
                                loaded.put(modelId, data);
                                if (isAuth) authIds.add(modelId);
                            }
                        }
                    } else if (fileName.endsWith(".zip")) {
                        // 模型包也常以 .zip 分发（内含 ysm.json 或 models/ + textures/ 目录），
                        // 官方 YSM 会把这些 zip 也当成模型加载；移植版原来只认 .ysm 和 ysm.json 目录。
                        // 另外不少中文模型包的 zip 条目名是 GBK（没有 UTF-8 标志位），
                        // 直接 FileSystems.newFileSystem 会抛 "invalid CEN header (bad entry name)"，
                        // 所以这里自己按 UTF-8 → GBK 依次尝试读取条目。
                        String relativePath = baseDir.relativize(path).toString().replace('\\', '/');
                        String modelId = relativePath;
                        Map<String, byte[]> zipFiles = readModelZip(path);
                        if (zipFiles.isEmpty()) {
                            throw new IllegalStateException("empty model zip");
                        }
                        try (YSMFolderDeserializer deserializer = new YSMFolderDeserializer(zipFiles)) {
                            RawYsmModel rawModel = deserializer.deserialize();
                            normalizeModel(rawModel, modelId, Files.readAllBytes(path));
                            ServerModelData data = processAndCacheModel(modelId, rawModel, cacheDir, isAuth, validCaches);
                            if (data != null) {
                                loaded.put(modelId, data);
                                if (isAuth) authIds.add(modelId);
                            }
                        }
                    }
                } catch (Exception e) {
                    YesSteveModel.LOGGER.error("Failed to load model at: " + path, e);
                }
            });
        } catch (Exception e) {
            YesSteveModel.LOGGER.error("Failed to walk directory: " + baseDir, e);
        }
    }

    /**
     * 按 YSGP 头部区分 .ysm 容器版本，再走对应的解析路径：
     *  - crypto 3：BOM + "YSGP\r\n\r\n-" 的新版加密容器（YsmCrypt + YSMBinaryDeserializer）
     *  - crypto 1/2："YSGP" + 大端版本号 + 16 字节 MD5 + AES/Deflate 负载的老版容器（YesModelUtils）
     * 移植版原来对所有 .ysm 一律按 crypto 3 处理，老容器全部抛
     * "Corrupted YSM file: File hash mismatch." 被 catch 掉（日志里 384 条），
     * 这就是"同一批模型包官方 YSM 能认 900 多个、这边只认 500 多个"的原因。
     */
    @Nullable
    private static RawYsmModel deserializeYsmFile(byte[] raw) throws Exception {
        int cryptoVersion = YesModelUtils.getYsmCryptoVersion(raw);
        if (cryptoVersion == 3) {
            byte[] decrypted = YsmCrypt.decryptYsmFile(raw);
            try (YSMBinaryDeserializer deserializer = new YSMBinaryDeserializer(decrypted)) {
                RawYsmModel rawModel = deserializer.deserializeKeepOpen();
                deserializer.parseYSMFooter(rawModel); //只用于gui展示数据
                return rawModel;
            }
        }
        if (cryptoVersion == 1 || cryptoVersion == 2) {
            Map<String, byte[]> files = YesModelUtils.input(raw);
            if (files == null || files.isEmpty()) {
                throw new IllegalStateException("Legacy YSM container could not be unpacked (crypto=" + cryptoVersion + ")");
            }
            try (YSMFolderDeserializer deserializer = new YSMFolderDeserializer(files)) {
                return deserializer.deserialize();
            }
        }
        throw new IllegalStateException("Unknown YSM container format (crypto=" + cryptoVersion + ")");
    }

    /**
     * 读取模型 zip 的条目。很多中文模型包的条目名是 GBK 且没有 UTF-8 标志位，
     * FileSystems.newFileSystem 会直接抛 "invalid CEN header (bad entry name)"，
     * 所以这里按 UTF-8 / GBK 依次尝试，取"看起来像模型"（有 ysm.json 或 main.json）的那次。
     */
    private static Map<String, byte[]> readModelZip(Path path) throws IOException {
        Map<String, byte[]> utf8;
        try {
            utf8 = normalizeZipRoot(readZipEntries(path, StandardCharsets.UTF_8));
        } catch (IllegalArgumentException malformedUtf8Name) {
            return normalizeZipRoot(readZipEntries(path, Charset.forName("GBK")));
        }
        if (looksLikeModelEntries(utf8)) {
            return utf8;
        }
        try {
            Map<String, byte[]> gbk = normalizeZipRoot(readZipEntries(path, Charset.forName("GBK")));
            return looksLikeModelEntries(gbk) || utf8.isEmpty() ? gbk : utf8;
        } catch (IllegalArgumentException malformedGbkName) {
            return utf8;
        }
    }

    private static Map<String, byte[]> normalizeZipRoot(Map<String, byte[]> files) {
        if (looksLikeModelEntries(files)) {
            return files;
        }
        Map<String, byte[]> unwrapped = unwrapSingleRoot(files);
        return unwrapped != null && looksLikeModelEntries(unwrapped) ? unwrapped : files;
    }

    @Nullable
    private static Map<String, byte[]> unwrapSingleRoot(Map<String, byte[]> files) {
        String root = null;
        for (String name : files.keySet()) {
            if (isJunkZipEntry(name)) {
                continue;
            }
            int slash = name.indexOf('/');
            if (slash <= 0) {
                return null; // 存在顶层文件，说明没有统一前缀
            }
            String head = name.substring(0, slash);
            if (root == null) {
                root = head;
            } else if (!root.equals(head)) {
                return null;
            }
        }
        if (root == null) {
            return null;
        }
        Map<String, byte[]> out = new LinkedHashMap<>();
        int cut = root.length() + 1;
        for (Map.Entry<String, byte[]> entry : files.entrySet()) {
            String name = entry.getKey();
            if (isJunkZipEntry(name) || name.length() <= cut) {
                continue;
            }
            out.put(name.substring(cut), entry.getValue());
        }
        return out;
    }

    /** 压缩包里常见的垃圾条目（macOS 打包残留、缩略图缓存等），会影响"统一前缀"判断。 */
    private static boolean isJunkZipEntry(String name) {
        String base = name.substring(name.lastIndexOf('/') + 1);
        return base.isEmpty()
                || base.startsWith(".")
                || base.equalsIgnoreCase("Thumbs.db")
                || name.startsWith("__MACOSX/");
    }

    private static boolean looksLikeModelEntries(Map<String, byte[]> files) {
        // 注意：必须是"根层级"的条目，不能用 endsWith("main.json")，
        // 否则 2b/models/main.json 这种套了一层目录的包会被误判为已经就绪，永远走不到剥壳逻辑。
        return files.containsKey("ysm.json")
                || files.containsKey("main.json")
                || files.containsKey("models/main.json")
                || files.containsKey("models/arm.json");
    }

    private static Map<String, byte[]> readZipEntries(Path path, Charset charset) throws IOException {
        Map<String, byte[]> files = new LinkedHashMap<>();
        try (java.util.zip.ZipInputStream zis = new java.util.zip.ZipInputStream(Files.newInputStream(path), charset)) {
            java.util.zip.ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                if (entry.isDirectory()) {
                    continue;
                }
                files.put(entry.getName(), zis.readAllBytes());
            }
        }
        return files;
    }

    /**
     * 老格式模型（crypto 1/2、或内部 format&lt;16 的二进制模型）常常没有 sha256，
     * 而 processAndCacheModel 依赖 sha256 做缓存键，缺了就会直接 return null（模型被丢弃）。
     * 这里用原始文件字节补一个稳定 hash，并用文件名兜底补空名字。
     */
    private static void normalizeModel(RawYsmModel model, String modelId, byte[] fileBytes) {
        if (model == null) {
            return;
        }
        if (model.properties != null) {
            String sha = model.properties.sha256;
            if (sha == null || sha.isEmpty()) {
                model.properties.sha256 = DigestUtil.sha256Hex(fileBytes);
            }
        }
        if (model.metadata != null) {
            String name = model.metadata.name;
            if (name == null || name.isEmpty()) {
                String fallback = modelId.replace('\\', '/');
                int slash = fallback.lastIndexOf('/');
                if (slash >= 0) {
                    fallback = fallback.substring(slash + 1);
                }
                int dot = fallback.lastIndexOf('.');
                if (dot > 0) {
                    fallback = fallback.substring(0, dot);
                }
                model.metadata.name = fallback;
            }
        }
    }

    private static void scanDirectoryPacks(Path baseDir, Map<String, ServerPackData> scannedPacks) {
        if (baseDir == null || !Files.isDirectory(baseDir)) return;
        try (var stream = Files.walk(baseDir, 1)) {
            stream.filter(Files::isDirectory).forEach(path -> {
                if (path.equals(baseDir)) return;
                Path packJson = path.resolve("ysm-pack.json");
                if (Files.exists(packJson)) {
                    try {
                        ServerPackData packData = new ServerPackData();
                        packData.folderPath = baseDir.toFile().toURI().relativize(path.toFile().toURI()).getPath();

                        String jsonStr = Files.readString(packJson, StandardCharsets.UTF_8);
                        JsonObject json = JsonParser.parseString(jsonStr).getAsJsonObject();
                        if (json.has("name")) packData.name = json.get("name").getAsString();
                        if (json.has("description")) packData.description = json.get("description").getAsString();

                        if (json.has("lang") && json.get("lang").isJsonObject()) {
                            packData.lang = new HashMap<>();
                            JsonObject langObj = json.getAsJsonObject("lang");
                            for (Map.Entry<String, JsonElement> entry : langObj.entrySet()) {
                                if (entry.getValue().isJsonObject()) {
                                    Map<String, String> translations = new HashMap<>();
                                    for (Map.Entry<String, JsonElement> transEntry : entry.getValue().getAsJsonObject().entrySet()) {
                                        translations.put(transEntry.getKey(), transEntry.getValue().getAsString());
                                    }
                                    packData.lang.put(entry.getKey(), translations);
                                }
                            }
                        }

                        Path packPng = path.resolve("ysm-pack.png");
                        if (Files.exists(packPng)) {
                            byte[] data = Files.readAllBytes(packPng);
                            int[] dims = getPngDimensions(data);
                            packData.iconData = data;
                            packData.iconWidth = dims[0];
                            packData.iconHeight = dims[1];
                            packData.iconFormat = 2; // 2=PNG
                        }
                        scannedPacks.put(packData.folderPath, packData);
                    } catch (Exception e) {
                        YesSteveModel.LOGGER.error("Failed to load pack metadata: " + packJson, e);
                    }
                }
            });
        } catch (Exception e) {
            YesSteveModel.LOGGER.error("Failed to walk directory for packs: " + baseDir, e);
        }
    }

    private static int[] getPngDimensions(byte[] data) {
        if (data == null || data.length < 24) return new int[]{0, 0};
        if ((data[0] & 0xFF) != 0x89 || data[1] != 0x50 || data[2] != 0x4E || data[3] != 0x47) return new int[]{0, 0};
        int width = ((data[16] & 0xFF) << 24) | ((data[17] & 0xFF) << 16) | ((data[18] & 0xFF) << 8) | (data[19] & 0xFF);
        int height = ((data[20] & 0xFF) << 24) | ((data[21] & 0xFF) << 16) | ((data[22] & 0xFF) << 8) | (data[23] & 0xFF);
        return new int[]{width, height};
    }

    private static ServerModelData processAndCacheModel(String modelId, RawYsmModel model, Path serverCacheDir, boolean isAuth, Set<String> validCacheFiles) {
        String sha256 = model.properties.sha256;
        if (sha256 == null || sha256.isEmpty()) return null;

        try {
            // Format 32 requires a base texture for every projectile and vehicle.
            model.projectiles.values().removeIf(entity -> entity.textures.isEmpty());
            model.vehicles.values().removeIf(entity -> entity.textures.isEmpty());
            long[] hashes = YsmCrypt.calculateModelHashes(sha256, serverKey);
            String cacheFileName = String.format("%016x%016x", hashes[0], hashes[1]);
            Path cacheFile = serverCacheDir.resolve(cacheFileName);
            if (!serverCacheDir.toFile().isDirectory()) {
                Files.createDirectories(serverCacheDir);
            }
            boolean needsUpdate = true;
            if (Files.exists(cacheFile)) {
                byte[] existingData = Files.readAllBytes(cacheFile);
                if (YsmCrypt.verifyServerCache(existingData, hashes[0], hashes[1])) {
                    needsUpdate = false;
                }
            }
            if (needsUpdate) {
                try (YSMByteBuf serialized = YSMBinarySerializer.serialize(model, 32, true)) {
                    byte[] rawBytes = new byte[serialized.getRawBuf().readableBytes()];
                    serialized.getRawBuf().readBytes(rawBytes);

                    byte[] encryptedCache = YsmCrypt.encryptServerCache(rawBytes, serverKey, hashes[0], hashes[1]);
                    Path temporaryFile = Files.createTempFile(serverCacheDir, "ysm-", ".tmp");
                    try {
                        Files.write(temporaryFile, encryptedCache);
                        Files.move(temporaryFile, cacheFile, StandardCopyOption.ATOMIC_MOVE,
                                StandardCopyOption.REPLACE_EXISTING);
                    } finally {
                        Files.deleteIfExists(temporaryFile);
                    }
                }
            }
            validCacheFiles.add(cacheFileName);

            boolean isCustomSkinModel = "misc/2_steve".equals(modelId) || "misc/1_alex".equals(modelId); // 对没错就是写死的

            return mapToDataClass(modelId, model, isAuth, isCustomSkinModel);
        } catch (Exception e) {
            YesSteveModel.LOGGER.error("Failed to process and cache model: " + modelId, e);
            return null;
        }
    }


    private static ServerModelData mapToDataClass(String modelId, RawYsmModel raw, boolean isAuth, boolean isCustomSkinModel) {
        ServerModelInfo serverModelInfo = ServerModelInfoBuilder.buildModelInfo(raw);
        // Animations
        Map<String, String[]> animMap = new HashMap<>();
        for (Map.Entry<String, RawYsmModel.RawAnimationFile> e : raw.mainEntity.animationFiles.entrySet()) {
            animMap.put(e.getKey(), e.getValue().animations.keySet().toArray(new String[0]));
        }
        String[] texArr = raw.mainEntity.textures.keySet().toArray(new String[0]);
        ServerAnimationInfo animInfo = new ServerAnimationInfo(animMap, texArr);

        // Sub Entities
        Object[] projectiles = raw.projectiles.values().stream().map(v -> v.matchIds != null ? v.matchIds : new String[]{v.identifier}).toArray();
        Object[] vehicles = raw.vehicles.values().stream().map(v -> v.matchIds != null ? v.matchIds : new String[]{v.identifier}).toArray();
        return new ServerModelData(modelId, animInfo, projectiles, vehicles, serverModelInfo, isCustomSkinModel, isAuth);
    }

    public static MinecraftServer THE_SERVER;

    private static MinecraftServer contextSuitableServer() {
        return ServerLifecycleHooks.getCurrentServer();
    }

    public static void nativeSyncModels(UUID[] uuids, String[] playerNames, String[] modelIds, Object callback) {
        submitModelSync(() -> {
            try {
                MinecraftServer currentServer = contextSuitableServer();
                if (currentServer == null) return;

                for (UUID uuid : uuids) {
                    Connection connection = getPlayerConnection(uuid);
                    if (connection == null) {
                        continue;
                    }
                    PlayerSyncState state = new PlayerSyncState();
                    state.allowedModels.addAll(CACHE_NAME_INFO.values());
                    state.step = 1;

                    int garbageLen = 16 + theRandom.nextInt(48);
                    byte[] garbage = new byte[garbageLen];
                    theRandom.nextBytes(garbage);

                    try (YSMByteBuf outBuf = new YSMByteBuf(Unpooled.buffer())) {
                        outBuf.writeGarbageHeader(garbageLen, garbage);
                        outBuf.writeByte((byte) 0x01);
                        YsmCrypt.EncryptedPacket result = YsmCrypt.encrypt(outBuf.toArray(), YsmCrypt.publicKey, true);
                        state.key1 = result.nextKey();

                        syncStates.put(uuid, state);
                        if (!sendModelData(connection, result.data())) {
                            syncStates.remove(uuid, state);
                            YesSteveModel.LOGGER.warn("[YSM] Failed to send model handshake to {}", uuid);
                        }
                    }
                }
//                if (callback != null) onAuthDataReceived(null, callback);
            } catch (Exception e) {
                YesSteveModel.LOGGER.error("[YSM] Sync initiation failed", e);
            }
        });
    }

    private static void sendPacket03(UUID uuid, Connection connection, PlayerSyncState state) {
        int garbageLen = 16 + theRandom.nextInt(48);
        byte[] garbage = new byte[garbageLen];
        theRandom.nextBytes(garbage);

        try (YSMByteBuf outBuf = new YSMByteBuf(Unpooled.buffer())) {
            outBuf.writeGarbageHeader(garbageLen, garbage);

            outBuf.writeVarInt(3); // Type
            outBuf.writeVarLong(0L); // 這個決定了cache資料夾的名稱

            outBuf.getRawBuf().writeBytes(serverKey);
            outBuf.getRawBuf().writeBytes(state.clientKey);

            outBuf.writeVarInt(state.allowedModels.size());
            for (ServerModelData model : state.allowedModels) {
                String sha256 = model.getLoadedModelData().getModelHash();
                long[] hashes = YsmCrypt.calculateModelHashes(sha256, serverKey);
                outBuf.writeVarLong(hashes[0]);
                outBuf.writeVarLong(hashes[1]);
                outBuf.writeString(model.getModelId());
                outBuf.writeVarInt(model.isCustomSkinModel() ? 1 : 0);
                outBuf.writeVarInt(model.isAuth() ? 1 : 0);
                outBuf.writeVarInt(32); // format
            }

            Map<String, ServerPackData> catalogPacks = packs;
            outBuf.writeVarInt(catalogPacks.size());
            for (ServerPackData pack : catalogPacks.values()) {
                outBuf.writeString(pack.folderPath);

                // 寫入圖標資訊
                if (pack.iconData != null) {
                    outBuf.writeVarInt(1);
                    outBuf.writeByteArray(pack.iconData);
                    outBuf.writeVarInt(pack.iconWidth);
                    outBuf.writeVarInt(pack.iconHeight);
                    outBuf.writeVarInt(pack.iconFormat);
                    outBuf.writeVarInt(1); // unkImageData
                } else {
                    outBuf.writeVarInt(0);
                }

                // 寫入基礎資訊
                if (pack.name != null || pack.description != null) {
                    outBuf.writeVarInt(1);
                    outBuf.writeString(pack.name != null ? pack.name : "");
                    outBuf.writeString(pack.description != null ? pack.description : "");
                } else {
                    outBuf.writeVarInt(0);
                }

                // 寫入語言本地化
                if (pack.lang != null && !pack.lang.isEmpty()) {
                    outBuf.writeVarInt(pack.lang.size());
                    for (Map.Entry<String, Map<String, String>> langEntry : pack.lang.entrySet()) {
                        outBuf.writeString(langEntry.getKey());
                        outBuf.writeVarInt(langEntry.getValue().size());
                        for (Map.Entry<String, String> kv : langEntry.getValue().entrySet()) {
                            outBuf.writeString(kv.getKey());
                            outBuf.writeString(kv.getValue());
                        }
                    }
                } else {
                    outBuf.writeVarInt(0);
                }
            }

            outBuf.writeVarInt(0);  // \0

            YsmCrypt.EncryptedPacket result = YsmCrypt.encrypt(outBuf.toArray(), state.clientNextKey, false);
            if (!sendModelData(connection, result.data())) {
                syncStates.remove(uuid, state);
                YesSteveModel.LOGGER.warn("[YSM] Failed to send model catalog to {}", uuid);
            }
        } catch (Exception e) {
            syncStates.remove(uuid, state);
            YesSteveModel.LOGGER.warn("[YSM] Failed to build model catalog for {}", uuid, e);
        }
    }

    private static void sendPacket05(UUID uuid, PlayerSyncState state, List<long[]> requestedHashes) {
        Connection connection = getPlayerConnection(uuid);
        if (connection == null) {
            return;
        }
        MinecraftServer server = contextSuitableServer();
        boolean limitBandwidth = server != null && server.isDedicatedServer();
        if (limitBandwidth) {
            bandwidthLimiter.setRate(ServerConfig.BANDWIDTH_LIMIT.get() * 125_000.0);
        }

        try {
            submitModelTransfer(() -> sendModelChunks(uuid, state, connection, requestedHashes, limitBandwidth));
        } catch (RejectedExecutionException e) {
            syncStates.remove(uuid, state);
            YesSteveModel.LOGGER.warn("[YSM] Model transfer queue full for {}", uuid);
            connection.disconnect(Component.literal("YSM model transfer queue is full. Please reconnect."));
        }
    }

    private static void sendModelChunks(UUID uuid, PlayerSyncState state, Connection connection,
                                        List<long[]> requestedHashes, boolean limitBandwidth) {
        try {
            byte[] chunk = new byte[32_000];
            for (long[] hashes : requestedHashes) {
                if (!connection.isConnected() || syncStates.get(uuid) != state) {
                    return;
                }
                long hash1 = hashes[0];
                long hash2 = hashes[1];
                String fileName = String.format("%016x%016x", hash1, hash2);
                Path file = ServerModelManager.CACHE_SERVER.resolve(fileName);

                if (!Files.exists(file)) continue;

                try (FileChannel fileChannel = FileChannel.open(file, StandardOpenOption.READ)) {
                    long size = fileChannel.size();
                    if (size <= 0 || size > Integer.MAX_VALUE) {
                        throw new IOException("Invalid model cache size " + size + " for " + fileName);
                    }
                    int totalSize = (int) size;
                    int offset = 0;
                    InputStream input = Channels.newInputStream(fileChannel);
                    while (offset < totalSize) {
                        if (!connection.isConnected() || syncStates.get(uuid) != state) {
                            return;
                        }
                        int length = Math.min(chunk.length, totalSize - offset);
                        if (input.readNBytes(chunk, 0, length) != length) {
                            throw new IOException("Model cache file ended during transfer: " + fileName);
                        }

                        int garbageLen = 16 + theRandom.nextInt(48);
                        byte[] garbage = new byte[garbageLen];
                        theRandom.nextBytes(garbage);

                        try (YSMByteBuf outBuf = new YSMByteBuf(Unpooled.buffer())) {
                            outBuf.writeGarbageHeader(garbageLen, garbage);
                            outBuf.writeVarInt(5); // Type
                            outBuf.writeVarLong(hash1);
                            outBuf.writeVarLong(hash2);
                            outBuf.writeVarInt(totalSize);
                            outBuf.writeVarInt(offset);
                            outBuf.writeVarInt(length);
                            outBuf.getRawBuf().writeBytes(chunk, 0, length);
                            YsmCrypt.EncryptedPacket result = YsmCrypt.encrypt(outBuf.toArray(), state.key1, false);

                            if (limitBandwidth) {
                                bandwidthLimiter.acquire(result.data().length);
                            }
                            if (!sendModelData(connection, result.data())) {
                                YesSteveModel.LOGGER.warn("[YSM] Model transfer to {} stopped at byte {} of {}",
                                        uuid, offset, fileName);
                                return;
                            }
                            offset += length;
                        }
                    }
                }
            }
        } catch (Exception e) {
            YesSteveModel.LOGGER.error("Failed to send model chunks to " + uuid, e);
        }
    }

    public static void nativeExportModel(String modelID, @Nullable String extra, @Nullable Consumer<ExportResult> callback) {
        YSMThreadPool.submit(() -> {
            try {
                ServerModelData modelData = CACHE_NAME_INFO.get(modelID);
                if (modelData == null) {
                    if (callback != null) {
                        callback.accept(new ExportResult(false, (Component) YSMNativeHelper.createTranslatableComponent("commands.yes_steve_model.export.failure", new Object[]{": " + modelID + "\n Model not found"}), "", "", 0));
                    }
                    return;
                }

                String sha256 = modelData.getLoadedModelData().getModelHash();
                long[] hashes = YsmCrypt.calculateModelHashes(sha256, serverKey);
                String cacheFileName = String.format("%016x%016x", hashes[0], hashes[1]);
                Path cacheFile = CACHE_SERVER.resolve(cacheFileName);

                if (!Files.exists(cacheFile)) {
                    if (callback != null) {
                        callback.accept(new ExportResult(false, Component.literal("Cache file missing for: " + modelID), "", "", 0));
                    }
                    return;
                }

                byte[] cacheData = Files.readAllBytes(cacheFile);
                byte[] clearText = YsmCrypt.read(cacheData, serverKey);

                int coreDataLength;
                try (YSMBinaryDeserializer deserializer = new YSMBinaryDeserializer(clearText, 32)) {
                    deserializer.deserializeKeepOpen();
                    coreDataLength = deserializer.getReader().getOffset();
                }

                try (YSMByteBuf outBuf = new YSMByteBuf(Unpooled.buffer())) {
                    outBuf.writeDword(32);
                    outBuf.getRawBuf().writeBytes(clearText, 0, coreDataLength);
                    outBuf.writeVarInt(32); // version
                    outBuf.writeVarInt(1);
                    byte[] randBytes = new byte[8];
                    theRandom.nextBytes(randBytes);
                    StringBuilder sb = new StringBuilder(16);
                    for (byte b : randBytes) {
                        sb.append(String.format("%02x", b));
                    }
                    outBuf.writeString(sb.toString());
                    outBuf.writeVarLong(java.time.Instant.now().getEpochSecond());
                    outBuf.writeString(extra != null ? extra : "");
                    outBuf.writeVarInt(0);
                    byte[] rawBytes = new byte[outBuf.getRawBuf().readableBytes()];
                    outBuf.getRawBuf().readBytes(rawBytes);
                    byte[] finalEncrypted = YsmCrypt.encryptYsmFile(rawBytes);
                    Path exportPath = EXPORT.resolve(modelID + ".ysm");
                    Files.createDirectories(exportPath.getParent());
                    Files.write(exportPath, finalEncrypted);
                    if (callback != null) {
                        String displayPath = Paths.get("export", modelID + ".ysm").toString();
                        callback.accept(new ExportResult(true, null, displayPath, "", 0));
                    }
                }
            } catch (Exception e) {
                if (callback != null) {
                    callback.accept(new ExportResult(false, Component.literal("Export failed: " + e.getMessage()), "", "", 0));
                }
            }
        });
    }

    public static Optional<ServerModelData> getModelDefinition(String str) {
        return Optional.ofNullable(CACHE_NAME_INFO.get(str));
    }

    public static Map<String, ServerModelData> getServerModelInfo() {
        return CACHE_NAME_INFO;
    }

    public static Set<String> getAuthModels() {
        return AUTH_MODELS;
    }

    public static void requestPlayerAuth(ServerPlayer serverPlayer, @Nullable Consumer<UUIDComponentData> consumer) {
        MinecraftServer currentServer = ServerLifecycleHooks.getCurrentServer();
        currentServer.execute(() -> {
            List<ServerPlayer> players = currentServer.getPlayerList().getPlayers();
            ArrayList<FloatReferencePair<ServerPlayer>> arrayList = new ArrayList<>();
            for (ServerPlayer serverPlayer2 : players) {
                if (serverPlayer2.level().dimensionType() == serverPlayer.level().dimensionType()) {
                    arrayList.add(FloatReferencePair.of(serverPlayer2.distanceTo(serverPlayer), serverPlayer2));
                }
            }
            arrayList.sort((a, b) -> Float.compare(a.firstFloat(), b.firstFloat()));
            nativeSyncModels(new UUID[]{serverPlayer.getUUID()}, new String[]{serverPlayer.getGameProfile().getName()}, collectPlayerModelIds(arrayList.stream().map(it.unimi.dsi.fastutil.Pair::second).toList()), consumer);
        });
    }

    public static boolean reloadModels(@Nullable Consumer<ModelLoadResult> consumer) throws IOException {
        synchronized (SCAN_LOCK) {
            reloadPacks();
            return loadModels(consumer, null);
        }
    }

    public static boolean loadModels(@Nullable Consumer<ModelLoadResult> consumer, @Nullable Consumer<UUIDComponentData> consumer2) {
        Consumer<ModelLoadResult> action = modelLoadResult -> {
            if (consumer != null) {
                consumer.accept(modelLoadResult);
            }
            MinecraftServer currentServer = ServerLifecycleHooks.getCurrentServer();
            if (currentServer == null) {
                return;
            }
            currentServer.execute(() -> {
                List<ServerPlayer> players = currentServer.getPlayerList().getPlayers();
                for (ServerPlayer value : players) {
                    validatePlayerModel(value);
                }
                nativeSyncModels(players.stream().filter(NetworkHandler::isPlayerConnected).map((player) -> player.getUUID()).toArray(i -> new UUID[i]), players.stream().filter(NetworkHandler::isPlayerConnected).map(serverPlayer -> serverPlayer.getGameProfile().getName()).toArray(i2 -> new String[i2]), collectPlayerModelIds(players), consumer2);
            });
        };
        return nativeLoadModels(action);
    }

    private static String[] collectPlayerModelIds(Collection<ServerPlayer> collection) {
        return collection.stream().filter(NetworkHandler::isPlayerConnected).map(serverPlayer -> {
            ModelInfoCapability cap = serverPlayer.getCapability(ModelInfoCapabilityProvider.MODEL_INFO_CAP);
            return cap != null ? cap.getModelId() : null;
        }).filter(Objects::nonNull).distinct().toArray(String[]::new);
    }

    private static void onModelLoadComplete(ModelLoadResult modelLoadResult, @Nullable Object obj) {
        Consumer<ModelLoadResult> consumer = (Consumer<ModelLoadResult>) obj;
        MinecraftServer currentServer = ServerLifecycleHooks.getCurrentServer();
        initialized = true;
        if (currentServer != null) {
            currentServer.execute(() -> {
                if (modelLoadResult.isSuccess()) {
                    IntOpenHashSet intOpenHashSet = new IntOpenHashSet(modelLoadResult.getModelDefinitions().size());
                    for (ServerModelData data : modelLoadResult.getModelDefinitions().values()) {
                        intOpenHashSet.add(data.getLoadedModelData().getHashId());
                    }
                    CACHE_NAME_INFO = modelLoadResult.getModelDefinitions();
                    modelHashSet = intOpenHashSet;
                    AUTH_MODELS = modelLoadResult.getAuthModelIds();
                }
                if (consumer != null) {
                    YSMThreadPool.submit(() -> consumer.accept(modelLoadResult));
                }
            });
            return;
        }
        if (modelLoadResult.isSuccess()) {
            CACHE_NAME_INFO = modelLoadResult.getModelDefinitions();
            AUTH_MODELS = modelLoadResult.getAuthModelIds();
        }
        if (consumer != null) {
            consumer.accept(modelLoadResult);
        }
    }

    public static void syncModelToPlayer(UUID uuid) {
        nativeSendModelData(uuid, null);
    }

    private static Connection getPlayerConnection(UUID uuid) {
        ServerPlayer player;
        MinecraftServer currentServer = contextSuitableServer();
        if (currentServer == null || (player = currentServer.getPlayerList().getPlayer(uuid)) == null) {
            return null;
        }
        ServerGamePacketListenerImpl serverGamePacketListenerImpl = player.connection;
        if (!serverGamePacketListenerImpl.isAcceptingMessages() || !(serverGamePacketListenerImpl instanceof ServerGamePacketListenerImpl)) {
            return null;
        }
        return serverGamePacketListenerImpl.getConnection();
    }

    private static void submitModelSync(Runnable task) {
        try {
            YSMThreadPool.submitSync(task);
        } catch (RejectedExecutionException e) {
            YesSteveModel.LOGGER.warn("[YSM] Model sync task rejected because the sync executor is unavailable");
        }
    }

    private static boolean sendModelData(Connection connection, byte[] data) {
        long deadline = System.nanoTime() + MODEL_PACKET_TIMEOUT_NANOS;
        var channel = connection.channel();
        try {
            // Netty applies byte-based write-buffer watermarks through isWritable().
            while (connection.isConnected() && !channel.isWritable()) {
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) {
                    return false;
                }
                TimeUnit.NANOSECONDS.sleep(Math.min(remaining, BACKPRESSURE_POLL_NANOS));
            }

            if (!connection.isConnected() || deadline - System.nanoTime() <= 0) {
                return false;
            }

            var result = new CompletableFuture<Boolean>();
            connection.send(new ClientboundCustomPayloadPacket(new S2CModelSyncPayload(data)), new PacketSendListener() {
                @Override
                public void onSuccess() {
                    result.complete(true);
                }

                @Override
                @Nullable
                public Packet<?> onFailure() {
                    result.complete(false);
                    return null;
                }
            });
            return result.get(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        } catch (TimeoutException e) {
            return false;
        } catch (ExecutionException | RuntimeException e) {
            YesSteveModel.LOGGER.warn("[YSM] Failed to send model data", e);
            return false;
        }
    }

    public static Pair<String, String> getDefaultModelConfig() {
        String defaultModelId = ServerConfig.DEFAULT_MODEL_ID.get();
        String defaultTexture = ServerConfig.DEFAULT_MODEL_TEXTURE.get();
        if (defaultTexture.toLowerCase().endsWith(".png") && defaultTexture.length() > 4) {
            defaultTexture = defaultTexture.substring(0, defaultTexture.length() - 4);
        }
        if (!initialized) {
            return Pair.of(defaultModelId, defaultTexture);
        }
        ServerModelData modelData = CACHE_NAME_INFO.get(defaultModelId);
        if (modelData == null) {
            return Pair.of("default", "default");
        }
        if (!modelData.getModelInfo().getTextures().contains(defaultTexture)) {
            if (modelData.getModelInfo().getTextures().contains(modelData.getLoadedModelData().getModelProperties().getDefaultTexture())) {
                defaultTexture = modelData.getLoadedModelData().getModelProperties().getDefaultTexture();
            } else {
                defaultTexture = modelData.getModelInfo().getTextures().get(0);
            }
        }
        return Pair.of(defaultModelId, defaultTexture);
    }

    private static void onAuthDataReceived(UUIDComponentData uuidComponentData, @Nullable Object obj) {
        Consumer consumer = (Consumer) obj;
        if (consumer != null) {
            consumer.accept(uuidComponentData);
        }
    }

    public static void validatePlayerModel(ServerPlayer serverPlayer) {
        if (!CACHE_NAME_INFO.isEmpty()) {
            ModelInfoCapability modelInfoCap = serverPlayer.getCapability(ModelInfoCapabilityProvider.MODEL_INFO_CAP);
            if (modelInfoCap != null) {
                AuthModelsCapability authModelsCap = serverPlayer.getCapability(AuthModelsCapabilityProvider.AUTH_MODELS_CAP);
                if (authModelsCap != null) {
                    if (authModelsCap.getAuthModels().removeIf(str -> !CACHE_NAME_INFO.containsKey(str))) {
                        NetworkHandler.sendToClientPlayer(new S2CSyncAuthModelsPacket(authModelsCap.getAuthModels()), serverPlayer);
                    }
                    String modelId = modelInfoCap.getModelId();
                    if (!getServerModelInfo().containsKey(modelId) || ((AUTH_MODELS.contains(modelId) && !authModelsCap.containsModel(modelInfoCap.getModelId())) || !CACHE_NAME_INFO.get(modelId).getModelInfo().getTextures().contains(modelInfoCap.getSelectTexture()))) {
                        modelInfoCap.resetToDefault();
                    }
                    modelInfoCap.retainAnimationKeys(modelHashSet);
                }
            }
        }
    }
}
