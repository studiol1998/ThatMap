package jp.nikukiu.thatmap.world;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

final class Nbt {
    private static final int MAX_BYTES = 8 * 1024 * 1024;

    private Nbt() {
    }

    static Map<String, Object> read(InputStream stream) throws IOException {
        byte[] bytes = stream.readNBytes(MAX_BYTES + 1);
        if (bytes.length > MAX_BYTES) {
            throw new IOException("NBT data exceeds the size limit");
        }
        try (var input = new DataInputStream(new ByteArrayInputStream(bytes))) {
            if (input.readUnsignedByte() != 10) {
                throw new IOException("NBT root is not a compound");
            }
            input.readUTF();
            return readCompound(input, 0);
        }
    }

    private static Object readValue(DataInputStream input, int type, int depth) throws IOException {
        return switch (type) {
            case 1 -> input.readByte();
            case 2 -> input.readShort();
            case 3 -> input.readInt();
            case 4 -> input.readLong();
            case 5 -> input.readFloat();
            case 6 -> input.readDouble();
            case 7 -> input.readNBytes(readLength(input, 1));
            case 8 -> input.readUTF();
            case 9 -> readList(input, depth);
            case 10 -> readCompound(input, depth);
            case 11 -> readInts(input);
            case 12 -> readLongs(input);
            default -> throw new IOException("Unsupported NBT tag: " + type);
        };
    }

    private static Map<String, Object> readCompound(DataInputStream input, int depth) throws IOException {
        checkDepth(depth);
        var values = new HashMap<String, Object>();
        int type;
        while ((type = input.readUnsignedByte()) != 0) {
            values.put(input.readUTF(), readValue(input, type, depth + 1));
        }
        return values;
    }

    private static List<Object> readList(DataInputStream input, int depth) throws IOException {
        checkDepth(depth);
        int type = input.readUnsignedByte();
        int length = readLength(input, 1);
        var values = new ArrayList<>(length);
        for (int index = 0; index < length; index++) {
            values.add(readValue(input, type, depth + 1));
        }
        return values;
    }

    private static int[] readInts(DataInputStream input) throws IOException {
        var values = new int[readLength(input, Integer.BYTES)];
        for (int index = 0; index < values.length; index++) {
            values[index] = input.readInt();
        }
        return values;
    }

    private static long[] readLongs(DataInputStream input) throws IOException {
        var values = new long[readLength(input, Long.BYTES)];
        for (int index = 0; index < values.length; index++) {
            values[index] = input.readLong();
        }
        return values;
    }

    private static int readLength(DataInputStream input, int bytesPerItem) throws IOException {
        int length = input.readInt();
        if (length < 0 || length > input.available() / bytesPerItem) {
            throw new IOException("Invalid NBT collection length: " + length);
        }
        return length;
    }

    private static void checkDepth(int depth) throws IOException {
        if (depth > 64) {
            throw new IOException("NBT data exceeds the nesting limit");
        }
    }
}
