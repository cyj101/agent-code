package cn.edu.sit.agent.config;

import cn.edu.sit.agent.llm.ModelCatalog;
import cn.edu.sit.agent.llm.ModelCatalog.Selection;
import cn.edu.sit.agent.llm.ModelProfile;
import cn.edu.sit.agent.llm.ModelProvider;
import cn.edu.sit.agent.memory.StoragePaths;
import cn.edu.sit.agent.util.Json;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.UnaryOperator;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Stores selections and metadata only. Runtime endpoints and credentials never enter this type. */
public final class ModelConfigStore {
    private static final int MAX_BYTES = 2 * 1024 * 1024;
    private static final Object LOCAL_LOCK = new Object();
    private final Path root;

    public ModelConfigStore(Path root) { this.root = Objects.requireNonNull(root); }

    public record State(Selection selected, Map<String, Map<String, ModelProfile>> models) {
        public static final State EMPTY = new State(null, Map.of());

        public State {
            var copy = new LinkedHashMap<String, Map<String, ModelProfile>>();
            if (models != null) models.forEach((name, profiles) -> {
                var provider = ModelProvider.parse(name);
                if (!name.equals(provider.id()) || provider == ModelProvider.MOCK)
                    throw new ConfigException("模型目录中的供应商无效。");
                profiles.keySet().forEach(ModelCatalog::requireModelId);
                copy.put(name, Map.copyOf(profiles));
            });
            models = Map.copyOf(copy);
        }

        public Map<String, ModelProfile> profiles(ModelProvider provider) { return models.getOrDefault(provider.id(), Map.of()); }

        public State select(Selection selection) {
            ModelProvider provider = ModelProvider.parse(selection.provider());
            State directory = provider == ModelProvider.MOCK ? this : register(provider, List.of(selection.model()));
            return new State(selection, directory.models);
        }

        public State register(ModelProvider provider, List<String> ids) {
            if (provider == ModelProvider.MOCK) throw new ConfigException("mock 只提供内置离线模型。");
            var nextProfiles = new LinkedHashMap<>(profiles(provider));
            for (String id : ids) {
                ModelCatalog.requireModelId(id);
                if (!ModelCatalog.isBuiltIn(provider, id)) nextProfiles.putIfAbsent(id, ModelProfile.UNKNOWN);
            }
            if (nextProfiles.equals(profiles(provider))) return this;
            var nextModels = new LinkedHashMap<>(models);
            nextModels.put(provider.id(), nextProfiles);
            return new State(selected, nextModels);
        }
    }

    public record Update(State before, State after) { }

    public State read() throws IOException {
        return read(new StoragePaths(root).resolve(".").resolve("config.json"));
    }

    public Update update(UnaryOperator<State> mutation) throws IOException {
        // A stable sidecar lock covers reads and replacement even across separate CLI processes.
        synchronized (LOCAL_LOCK) {
            Path directory = new StoragePaths(root).resolve(".");
            Path destination = directory.resolve("config.json");
            try (var channel = FileChannel.open(directory.resolve("config.json.lock"),
                    StandardOpenOption.CREATE, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
                 var ignored = channel.lock()) {
                State before = read(destination);
                State after = Objects.requireNonNull(mutation.apply(before));
                if (!after.equals(before)) write(destination, after);
                return new Update(before, after);
            }
        }
    }

    private static State read(Path destination) throws IOException {
        try (var input = Files.newInputStream(destination, LinkOption.NOFOLLOW_LINKS)) {
            byte[] bytes = input.readNBytes(MAX_BYTES + 1);
            if (bytes.length > MAX_BYTES) throw new IOException("模型配置文件超过大小限制。");
            State state = Json.read(new String(bytes, UTF_8), State.class);
            if (state == null) throw new IOException("模型配置不能为空。");
            return state;
        } catch (NoSuchFileException missing) {
            return State.EMPTY;
        } catch (IOException | RuntimeException malformed) {
            throw new IOException("无法读取模型配置，原文件已保留。");
        }
    }

    private static void write(Path destination, State state) throws IOException {
        byte[] bytes = Json.write(state).getBytes(UTF_8);
        if (bytes.length > MAX_BYTES) throw new IOException("模型配置超过大小限制。");
        Path temp = Files.createTempFile(destination.getParent(), ".model-config-", ".tmp");
        try {
            try (var output = FileChannel.open(temp, StandardOpenOption.WRITE)) {
                ByteBuffer encoded = ByteBuffer.wrap(bytes);
                while (encoded.hasRemaining()) output.write(encoded);
                output.force(true);
            }
            Files.move(temp, destination, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temp);
        }
    }
}
