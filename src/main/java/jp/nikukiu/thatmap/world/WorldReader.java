package jp.nikukiu.thatmap.world;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.UUID;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPInputStream;
import java.util.zip.InflaterInputStream;

public final class WorldReader {
    private static final System.Logger LOG = System.getLogger(WorldReader.class.getName());
    private static final int CHUNK_SIZE = 16;
    private static final int SECTION_BLOCKS = CHUNK_SIZE * CHUNK_SIZE * CHUNK_SIZE;
    private static final int REGION_CHUNKS = 32;
    private static final int SECTOR_BYTES = 4096;
    public static final int MAP_SIZE = CHUNK_SIZE * REGION_CHUNKS;
    private static final int CACHE_VERSION = 0x544d0001;
    private static final Surface[] SURFACES = Surface.values();
    private final Path cacheRoot;

    public WorldReader() {
        this(defaultCacheRoot());
    }

    public WorldReader(Path cacheRoot) {
        this.cacheRoot = cacheRoot;
    }

    private static Path defaultCacheRoot() {
        String local = System.getenv("LOCALAPPDATA");
        return local == null || local.isBlank()
                ? Path.of(System.getProperty("user.home"), ".thatmap", "map-cache")
                : Path.of(local, "ThatMap", "map-cache");
    }

    private record CachedRegion(long[] stamps, Surface[] surface) {}

    public enum Surface {
        EMPTY, WATER, GRASS, DIRT, STONE, SAND, LEAVES, OTHER
    }

    public record RegionPosition(int x, int z) {}

    public record WorldMap(String name, Path regionDirectory, RegionPosition origin, RegionMap initialRegion,
                           double centerX, double centerZ, MapCenter spawn, MapCenter player) {}

    public record MapCenter(double x, double z) {}

    public record RegionMap(Surface[] surface, int failedChunks) {
    }

    public WorldMap read(Path world) throws IOException {
        Map<?, ?> data;
        try (var file = Files.newInputStream(world.resolve("level.dat"));
             var input = new GZIPInputStream(file)) {
            data = compound(Nbt.read(input).get("Data"), "Data");
        } catch (IOException ex) {
            throw new IOException("ワールド情報（level.dat）を読み込めませんでした。", ex);
        }

        if (!(data.get("LevelName") instanceof String name)) {
            throw new IOException("ワールド名を取得できませんでした。");
        }
        if (!(data.get("Version") instanceof Map<?, ?> version) || !"26.3".equals(version.get("Name"))) {
            throw new IOException("このワールドの保存形式には対応していません。（対応バージョン：26.3）");
        }
        Object player = data.get("Player");
        if (player == null) {
            player = readLatestPlayer(world.resolve("players/data"));
        }
        MapCenter spawn = spawnCenter(data.get("spawn"));
        MapCenter savedPlayer = playerCenter(player);
        MapCenter center = savedPlayer;
        if (center == null) {
            center = spawn;
        }
        if (center == null) {
            throw new IOException("ワールドスポーンを取得できないため、初期地図を表示できません。");
        }
        var origin = new RegionPosition((int) Math.floor(center.x() / MAP_SIZE),
                (int) Math.floor(center.z() / MAP_SIZE));
        Path directory = world.resolve("dimensions/minecraft/overworld/region");
        return new WorldMap(name, directory, origin, readRegion(directory, origin),
                center.x(), center.z(), spawn, savedPlayer);
    }

    private static Object readLatestPlayer(Path directory) {
        try (var files = Files.list(directory)) {
            Path latest = null;
            java.nio.file.attribute.FileTime latestTime = null;
            for (Path file : files.filter(path -> path.getFileName().toString().matches(
                    "(?i)[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}\\.dat")).sorted().toList()) {
                if (!Files.isRegularFile(file)) {
                    continue;
                }
                var time = Files.getLastModifiedTime(file);
                if (latestTime == null || time.compareTo(latestTime) > 0) {
                    latest = file;
                    latestTime = time;
                }
            }
            if (latest != null) {
                try (var file = Files.newInputStream(latest); var input = new GZIPInputStream(file)) {
                    return Nbt.read(input);
                }
            }
        } catch (IOException | java.io.UncheckedIOException | SecurityException ex) {
            LOG.log(System.Logger.Level.DEBUG, "Could not read the latest player position", ex);
        }
        return null;
    }

    private static MapCenter playerCenter(Object value) {
        if (value instanceof Map<?, ?> player && "minecraft:overworld".equals(player.get("Dimension"))
                && player.get("Pos") instanceof List<?> position && position.size() == 3
                && position.get(0) instanceof Number x && position.get(2) instanceof Number z
                && validCoordinate(x.doubleValue()) && validCoordinate(z.doubleValue())) {
            return new MapCenter(x.doubleValue(), z.doubleValue());
        }
        return null;
    }

    private static boolean validCoordinate(double coordinate) {
        return coordinate >= Integer.MIN_VALUE && coordinate <= Integer.MAX_VALUE;
    }

    private static MapCenter spawnCenter(Object value) {
        if (!(value instanceof Map<?, ?> spawn)
                || !"minecraft:overworld".equals(spawn.get("dimension"))
                || !(spawn.get("pos") instanceof int[] position) || position.length != 3) {
            return null;
        }

        return new MapCenter(position[0] + 0.5, position[2] + 0.5);
    }

    public RegionMap readRegion(Path directory, RegionPosition position) throws IOException {
        int regionX = position.x();
        int regionZ = position.z();
        Path region = directory.resolve("r.%d.%d.mca".formatted(regionX, regionZ));
        if (Files.notExists(region)) {
            return new RegionMap(null, 0);
        }
        var surface = new Surface[MAP_SIZE * MAP_SIZE];
        int failures = 0;
        try (var file = new RandomAccessFile(region.toFile(), "r")) {
            long length = file.length();
            if (length == 0) {
                return new RegionMap(null, 0);
            }
            if (length < 2L * SECTOR_BYTES) {
                throw new IOException("Incomplete region header");
            }
            long[] stamps = readStamps(file);
            Path cache = null;
            CachedRegion cached = null;
            try {
                if (cacheRoot != null) {
                    String key = UUID.nameUUIDFromBytes(directory.toRealPath().toString()
                            .getBytes(StandardCharsets.UTF_8)).toString();
                    cache = cacheRoot.resolve(key).resolve(region.getFileName() + ".cache");
                    cached = readCache(cache);
                }
            } catch (IOException | SecurityException ex) {
                LOG.log(System.Logger.Level.DEBUG, "Could not read map cache", ex);
            }
            for (int index = 0; index < stamps.length; index++) {
                int location = (int) (stamps[index] >>> 32);
                if (location == 0) {
                    continue;
                }
                int chunkX = index % REGION_CHUNKS;
                int chunkZ = index / REGION_CHUNKS;
                int destination = chunkZ * CHUNK_SIZE * MAP_SIZE + chunkX * CHUNK_SIZE;
                if (cached != null && cached.stamps()[index] == stamps[index]) {
                    for (int z = 0; z < CHUNK_SIZE; z++) {
                        int row = destination + z * MAP_SIZE;
                        System.arraycopy(cached.surface(), row, surface, row, CHUNK_SIZE);
                    }
                    continue;
                }
                int worldChunkX = regionX * REGION_CHUNKS + chunkX;
                int worldChunkZ = regionZ * REGION_CHUNKS + chunkZ;
                Object dataVersion = null;
                try {
                    var chunk = readChunk(file, location);
                    dataVersion = chunk.get("DataVersion");
                    validateCoordinates(chunkBody(chunk), worldChunkX, worldChunkZ);
                    Surface[] columns = readSurface(chunk);
                    for (int z = 0; z < CHUNK_SIZE; z++) {
                        System.arraycopy(columns, z * CHUNK_SIZE, surface, destination + z * MAP_SIZE, CHUNK_SIZE);
                    }
                } catch (IOException ex) {
                    failures++;
                    LOG.log(System.Logger.Level.WARNING,
                            "{0} chunk=({1},{2}) DataVersion={3}: {4}",
                            region.getFileName().toString(), Integer.toString(worldChunkX),
                            Integer.toString(worldChunkZ), dataVersion == null ? "unknown" : dataVersion.toString(),
                            ex.getMessage());
                }
            }
            if (cache != null && failures == 0 && (cached == null || !Arrays.equals(stamps, cached.stamps()))) {
                if (file.length() == length && Arrays.equals(stamps, readStamps(file))) {
                    writeCache(cache, stamps, surface);
                }
            }
        } catch (IOException ex) {
            throw new IOException("オーバーワールドのリージョンを読み込めませんでした（"
                    + region.getFileName() + "）。", ex);
        }
        return new RegionMap(surface, failures);
    }

    private static long[] readStamps(RandomAccessFile file) throws IOException {
        file.seek(0);
        long[] stamps = new long[REGION_CHUNKS * REGION_CHUNKS];
        for (int index = 0; index < stamps.length; index++) {
            stamps[index] = (long) file.readInt() << 32;
        }
        for (int index = 0; index < stamps.length; index++) {
            stamps[index] |= Integer.toUnsignedLong(file.readInt());
        }
        return stamps;
    }

    private static CachedRegion readCache(Path cache) throws IOException {
        if (Files.notExists(cache)) {
            return null;
        }
        try (var input = new DataInputStream(new BufferedInputStream(Files.newInputStream(cache)))) {
            if (input.readInt() != CACHE_VERSION) {
                return null;
            }
            long[] stamps = new long[REGION_CHUNKS * REGION_CHUNKS];
            for (int index = 0; index < stamps.length; index++) {
                stamps[index] = input.readLong();
            }
            byte[] pixels = new byte[MAP_SIZE * MAP_SIZE];
            input.readFully(pixels);
            Surface[] surface = new Surface[pixels.length];
            for (int index = 0; index < pixels.length; index++) {
                int value = Byte.toUnsignedInt(pixels[index]);
                if (value > SURFACES.length) {
                    return null;
                }
                surface[index] = value == 0 ? null : SURFACES[value - 1];
            }
            return new CachedRegion(stamps, surface);
        }
    }

    private static void writeCache(Path cache, long[] stamps, Surface[] surface) {
        try {
            Files.createDirectories(cache.getParent());
            Path pending = Files.createTempFile(cache.getParent(), "region-", ".tmp");
            try {
                try (var output = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(pending)))) {
                    output.writeInt(CACHE_VERSION);
                    for (long stamp : stamps) {
                        output.writeLong(stamp);
                    }
                    byte[] pixels = new byte[surface.length];
                    for (int index = 0; index < pixels.length; index++) {
                        pixels[index] = (byte) (surface[index] == null ? 0 : surface[index].ordinal() + 1);
                    }
                    output.write(pixels);
                }
                Files.move(pending, cache, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(pending);
            }
        } catch (IOException | SecurityException ex) {
            LOG.log(System.Logger.Level.DEBUG, "Could not save map cache", ex);
        }
    }

    private Map<String, Object> readChunk(RandomAccessFile file, int location) throws IOException {
        int sector = location >>> 8;
        int sectors = location & 255;
        long offset = (long) sector * SECTOR_BYTES;
        if (sector < 2 || sectors == 0 || offset + (long) sectors * SECTOR_BYTES > file.length()) {
            throw new IOException("Invalid chunk location");
        }
        file.seek(offset);
        int length = file.readInt();
        if (length <= 1 || length > sectors * SECTOR_BYTES - Integer.BYTES) {
            throw new IOException("Invalid chunk length");
        }
        int compression = file.readUnsignedByte();
        var payload = new byte[length - 1];
        file.readFully(payload);
        var bytes = new ByteArrayInputStream(payload);
        try (InputStream input = switch (compression) {
            case 1 -> new GZIPInputStream(bytes);
            case 2 -> new InflaterInputStream(bytes);
            case 3 -> bytes;
            default -> throw new IOException("Unsupported chunk compression: " + compression);
        }) {
            return Nbt.read(input);
        }
    }

    private static Map<?, ?> chunkBody(Map<?, ?> chunk) throws IOException {
        if (chunk.containsKey("xPos") || chunk.containsKey("zPos")) {
            return chunk;
        }
        return chunk.containsKey("Level") ? compound(chunk.get("Level"), "Level") : chunk;
    }

    private static void validateCoordinates(Map<?, ?> body, int x, int z) throws IOException {
        if (!Integer.valueOf(x).equals(body.get("xPos")) || !Integer.valueOf(z).equals(body.get("zPos"))) {
            throw new IOException("Unexpected chunk coordinates: " + body.get("xPos") + ", " + body.get("zPos"));
        }
    }

    private Surface[] readSurface(Map<String, Object> chunk) throws IOException {
        Map<?, ?> body = chunkBody(chunk);
        boolean legacy = body != chunk;
        if (!(body.get(legacy ? "Sections" : "sections") instanceof List<?> sections)) {
            throw new IOException("Missing chunk sections");
        }
        var layers = new ArrayList<Section>();
        for (Object entry : sections) {
            var section = compound(entry, "section");
            if (legacy && (section.containsKey("Palette") || section.containsKey("BlockStates"))) {
                layers.add(readPalette(section.get("Y"), section.get("Palette"), section.get("BlockStates"), true));
            } else if (legacy && (section.containsKey("Blocks") || section.containsKey("Data")
                    || section.containsKey("Add"))) {
                layers.add(readNumericSection(section));
            } else if (!legacy && section.containsKey("block_states")) {
                var states = compound(section.get("block_states"), "block_states");
                layers.add(readSection(section, states));
            } else if (!section.keySet().stream().allMatch(key -> List.of("Y", "BlockLight", "SkyLight", "biomes").contains(key))) {
                throw new IOException("Unsupported block section tags: " + section.keySet());
            }
        }
        layers.sort(Comparator.comparingInt(Section::y).reversed());
        var columns = new Surface[CHUNK_SIZE * CHUNK_SIZE];
        int unresolved = columns.length;
        for (Section layer : layers) {
            if (layer.uniform() == Surface.EMPTY) {
                continue;
            }
            for (int column = 0; column < columns.length; column++) {
                if (columns[column] != null) {
                    continue;
                }
                for (int y = CHUNK_SIZE - 1; y >= 0; y--) {
                    Surface block = layer.blockAt(y * columns.length + column);
                    if (block != Surface.EMPTY) {
                        columns[column] = block;
                        unresolved--;
                        break;
                    }
                }
            }
            if (unresolved == 0) {
                break;
            }
        }
        return columns;
    }

    private Section readSection(Map<?, ?> section, Map<?, ?> states) throws IOException {
        return readPalette(section.get("Y"), states.get("palette"), states.get("data"), false);
    }

    private Section readPalette(Object height, Object paletteTag, Object packedTag, boolean legacy) throws IOException {
        if (!(height instanceof Number y) || !(paletteTag instanceof List<?> entries)
                || entries.isEmpty() || entries.size() > SECTION_BLOCKS) {
            throw new IOException("Invalid block palette");
        }
        var palette = new Surface[entries.size()];
        for (int index = 0; index < palette.length; index++) {
            Object entry = entries.get(index);
            Object id = entry;
            if (entry instanceof Map<?, ?> state) {
                if (state.containsKey("id")) {
                    id = state.get("id");
                } else if (state.containsKey("")) {
                    id = state.get("");
                } else {
                    id = state.get("Name");
                }
            }
            if (!(id instanceof String block)) {
                throw new IOException("Invalid block state");
            }
            palette[index] = classify(block);
        }
        if (palette.length == 1) {
            return new Section(y.intValue(), palette[0], null);
        }

        int bits = Math.max(4, Integer.SIZE - Integer.numberOfLeadingZeros(palette.length - 1));
        int valuesPerWord = Long.SIZE / bits;
        int paddedWords = Math.ceilDiv(SECTION_BLOCKS, valuesPerWord);
        int contiguousWords = Math.ceilDiv(SECTION_BLOCKS * bits, Long.SIZE);
        if (!(packedTag instanceof long[] packed)
                || (packed.length != paddedWords && (!legacy || packed.length != contiguousWords))) {
            throw new IOException("Invalid packed block states");
        }
        // Older arrays can carry a palette index across a word boundary.
        boolean contiguous = packed.length != paddedWords;
        long mask = (1L << bits) - 1;
        return new Section(y.intValue(), null, offset -> {
            int bit = offset * bits;
            int word = contiguous ? bit / Long.SIZE : offset / valuesPerWord;
            int shift = contiguous ? bit % Long.SIZE : offset % valuesPerWord * bits;
            long value = packed[word] >>> shift;
            if (contiguous && shift + bits > Long.SIZE) {
                value |= packed[word + 1] << (Long.SIZE - shift);
            }
            int index = (int) (value & mask);
            if (index >= palette.length) {
                throw new IOException("Block state index outside palette");
            }
            return palette[index];
        });
    }

    private Section readNumericSection(Map<?, ?> section) throws IOException {
        Object highBits = section.get("Add");
        if (!(section.get("Y") instanceof Number y)
                || !(section.get("Blocks") instanceof byte[] blocks) || blocks.length != SECTION_BLOCKS
                || !(section.get("Data") instanceof byte[] data) || data.length != SECTION_BLOCKS / 2
                || (highBits != null && (!(highBits instanceof byte[] add) || add.length != SECTION_BLOCKS / 2))) {
            throw new IOException("Invalid legacy Blocks / Data / Add arrays");
        }
        byte[] add = (byte[]) highBits;
        return new Section(y.intValue(), null, offset -> {
            int id = Byte.toUnsignedInt(blocks[offset]);
            if (add != null) {
                id |= nibble(add, offset) << Byte.SIZE;
            }
            return classifyLegacy(id);
        });
    }

    private static int nibble(byte[] values, int offset) {
        return (values[offset / 2] >>> ((offset & 1) * 4)) & 15;
    }

    private static Surface classifyLegacy(int id) {
        // Metadata in Data selects block variants. Variants share these map colors.
        return switch (id) {
            case 0, 6, 31, 32, 37, 38, 39, 40, 50, 59, 78, 83, 106, 141, 142, 175 -> Surface.EMPTY;
            case 8, 9 -> Surface.WATER;
            case 2 -> Surface.GRASS;
            case 3, 60, 208 -> Surface.DIRT;
            case 1, 4, 7, 13, 14, 15, 16, 21, 48, 56, 73, 74, 129 -> Surface.STONE;
            case 12, 24, 179 -> Surface.SAND;
            case 18, 161 -> Surface.LEAVES;
            default -> Surface.OTHER;
        };
    }

    @FunctionalInterface
    private interface BlockLookup {
        Surface blockAt(int offset) throws IOException;
    }

    private record Section(int y, Surface uniform, BlockLookup blocks) {
        Surface blockAt(int offset) throws IOException {
            return uniform == null ? blocks.blockAt(offset) : uniform;
        }
    }

    private static Map<?, ?> compound(Object value, String tag) throws IOException {
        if (value instanceof Map<?, ?> result) {
            return result;
        }
        throw new IOException("Missing or invalid NBT compound: " + tag);
    }

    private static Surface classify(String id) {
        String block = id.startsWith("minecraft:") ? id.substring("minecraft:".length()) : id;
        return switch (block) {
            case "air", "cave_air", "void_air", "short_grass", "tall_grass", "fern", "large_fern",
                 "dead_bush", "seagrass", "tall_seagrass", "kelp", "kelp_plant", "vine", "snow",
                 "dandelion", "poppy", "blue_orchid", "allium", "azure_bluet", "oxeye_daisy",
                 "cornflower", "lily_of_the_valley", "pink_petals" -> Surface.EMPTY;
            case "water" -> Surface.WATER;
            case "grass_block", "moss_block" -> Surface.GRASS;
            case "dirt", "coarse_dirt", "rooted_dirt", "podzol", "mud", "farmland", "dirt_path" -> Surface.DIRT;
            case "stone", "deepslate", "andesite", "diorite", "granite", "tuff", "gravel",
                 "cobblestone", "bedrock" -> Surface.STONE;
            case "sand", "red_sand", "sandstone" -> Surface.SAND;
            default -> {
                if (block.endsWith("_leaves")) {
                    yield Surface.LEAVES;
                }
                yield block.endsWith("_ore") ? Surface.STONE : Surface.OTHER;
            }
        };
    }
}
