package shardlab;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * One index of one shard: an immutable table from a content hash to the serialized map that the indexer made
 * for that content. It holds no file id and no path. The header names what the values depend on.
 */
final class ShardFile {
  private static final int MAGIC = 0x4b534831;
  /** Hash, wrapped so that it can be a map key. */
  record Key(ByteBuffer bytes) { static Key of(byte[] hash) { return new Key(ByteBuffer.wrap(hash)); } }
  record Slot(int offset, int length) {}

  final String version;
  private final Map<Key, Slot> slots;
  private final ByteBuffer data;

  private ShardFile(String version, Map<Key, Slot> slots, ByteBuffer data) {
    this.version = version;
    this.slots = slots;
    this.data = data;
  }

  int size() { return slots.size(); }

  byte[] get(byte[] hash) {
    Slot slot = slots.get(Key.of(hash));
    if (slot == null) return null;
    byte[] value = new byte[slot.length];
    data.get(slot.offset, value);
    return value;
  }

  static ShardFile open(Path file) throws IOException {
    try (FileChannel channel = FileChannel.open(file)) {
      ByteBuffer map = channel.map(FileChannel.MapMode.READ_ONLY, 0, channel.size());
      if (map.getInt() != MAGIC) throw new IOException("Not a shard: " + file);
      byte[] version = new byte[map.getInt()];
      map.get(version);
      int count = map.getInt();
      int keyLength = map.getInt();
      Map<Key, Slot> slots = new HashMap<>(count * 2);
      for (int i = 0; i < count; i++) {
        byte[] hash = new byte[keyLength];
        map.get(hash);
        slots.put(Key.of(hash), new Slot(map.getInt(), map.getInt()));
      }
      return new ShardFile(new String(version, "UTF-8"), slots, map.slice());
    }
  }

  /** Collects values. The same content must always give the same value, otherwise the key is not sufficient. */
  static final class Writer {
    private final Map<Key, byte[]> values = new ConcurrentHashMap<>();
    private final Set<Key> conflicts = ConcurrentHashMap.newKeySet();

    void put(byte[] hash, byte[] value) {
      Key key = Key.of(hash);
      byte[] old = values.putIfAbsent(key, value);
      if (old != null && !Arrays.equals(old, value)) conflicts.add(key);
    }

    int conflicts() { return conflicts.size(); }
    int size() { return values.size(); }

    void write(Path file, String version) throws IOException {
      // A key with two values says nothing about either file, so the shard leaves it out.
      List<Map.Entry<Key, byte[]>> entries = new ArrayList<>(values.entrySet());
      entries.removeIf(e -> conflicts.contains(e.getKey()));
      entries.sort(Comparator.comparing(e -> e.getKey().bytes()));
      try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(file)))) {
        byte[] text = version.getBytes("UTF-8");
        out.writeInt(MAGIC);
        out.writeInt(text.length);
        out.write(text);
        out.writeInt(entries.size());
        out.writeInt(entries.isEmpty() ? 0 : entries.get(0).getKey().bytes().array().length);
        int offset = 0;
        for (var e : entries) {
          out.write(e.getKey().bytes().array());
          out.writeInt(offset);
          out.writeInt(e.getValue().length);
          offset += e.getValue().length;
        }
        for (var e : entries) out.write(e.getValue());
      }
    }
  }
}
