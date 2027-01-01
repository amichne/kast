package shardlab;

import com.intellij.openapi.application.ApplicationInfo;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.JarFileSystem;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.stubs.*;
import com.intellij.util.indexing.*;
import com.intellij.util.indexing.impl.InputData;
import com.intellij.util.io.DataExternalizer;
import java.io.*;
import java.lang.management.*;
import java.lang.reflect.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.LongAdder;

/**
 * Serves file-based index values from read-only shards. Every value goes into the IDE's own storage under the file id
 * that this IDE gave the file, so a shard never sees a file id. Settings:
 *
 * <pre>
 * -Dshard.record=DIR          write a shard with every value that this run computes
 * -Dshard.serve=DIR[:DIR]     read these shards
 * -Dshard.entries=true        also use the archive digest and entry name as a key, so no content is read
 * -Dshard.skip=INDEX[,INDEX]  let the IDE compute these indexes
 * -Dshard.ignoreVersion=true  drop the version check, to show what it prevents
 * </pre>
 */
public final class ShardExtension implements FileBasedIndexInfrastructureExtension {
  private static final Logger LOG = Logger.getInstance(ShardExtension.class);
  private static final String ENTRIES = "entries";
  private static final Path RECORD = path("shard.record");
  private static final List<Path> SERVE = Arrays.stream(System.getProperty("shard.serve", "").split(":"))
    .filter(s -> !s.isEmpty()).map(Path::of).toList();
  private static final boolean BY_ENTRY = Boolean.getBoolean("shard.entries");
  private static final Set<String> SKIP = Set.of(System.getProperty("shard.skip", "").split(","));
  private static final boolean IGNORE_VERSION = Boolean.getBoolean("shard.ignoreVersion");

  static final Map<String, Counters> COUNTERS = new ConcurrentSkipListMap<>();
  static final List<String> REFUSED = new CopyOnWriteArrayList<>();
  static final LongAdder HASH_NS = new LongAdder();
  static long openNs;

  private static final Map<String, List<ShardFile>> SHARDS = new ConcurrentHashMap<>();
  private static final Map<String, ShardFile.Writer> WRITERS = new ConcurrentHashMap<>();
  private static final Map<String, String> VERSIONS = new ConcurrentHashMap<>();
  private static final Map<String, Combined<?, ?>> INDEXES = new ConcurrentHashMap<>();
  private static final Map<String, byte[]> CONTAINERS = new ConcurrentHashMap<>();

  static final class Counters {
    final LongAdder served = new LongAdder(), computed = new LongAdder(), withoutContent = new LongAdder(),
      disagreed = new LongAdder(), decodeNs = new LongAdder(), mapNs = new LongAdder(), updateNs = new LongAdder();
  }

  private static Path path(String property) {
    String value = System.getProperty(property);
    return value == null ? null : Path.of(value);
  }

  private static final ThreadMXBean THREADS = ManagementFactory.getThreadMXBean();

  /** CPU time of this thread. It stays comparable when other programs use the machine. */
  private static long cpu() { return THREADS.getCurrentThreadCpuTime(); }

  private static boolean active() { return RECORD != null || !SERVE.isEmpty(); }

  /** Everything that a value depends on and that the content hash does not cover. */
  private static String version(FileBasedIndexExtension<?, ?> extension) {
    return ApplicationInfo.getInstance().getBuild() + "|" + extension.getName().getName() + "|" + extension.getVersion()
           + "|hash" + IndexedHashesSupport.getVersion();
  }

  private static List<ShardFile> shards(String name, String version) {
    List<ShardFile> result = new ArrayList<>();
    long start = System.nanoTime();
    for (Path dir : SERVE) {
      Path file = dir.resolve(name + ".shard");
      if (!Files.exists(file)) continue;
      try {
        ShardFile shard = ShardFile.open(file);
        if (IGNORE_VERSION || shard.version.equals(version)) result.add(shard);
        else REFUSED.add(dir.getFileName() + "/" + name + ": has " + shard.version + ", needs " + version);
      }
      catch (IOException | RuntimeException e) {
        REFUSED.add(dir.getFileName() + "/" + name + ": " + e);
      }
    }
    synchronized (ShardExtension.class) { openNs += System.nanoTime() - start; }
    return result;
  }

  @Override
  @SuppressWarnings({"unchecked", "rawtypes"})
  public <K, V> UpdatableIndex<K, V, FileContent, ?> combineIndex(FileBasedIndexExtension<K, V> extension,
                                                                  UpdatableIndex<K, V, FileContent, ?> base) {
    // canBeShared() is the platform's own statement that a value depends on the content hash alone. It is true by
    // default, also for java.source.module.name, which takes the module name from the name of the JAR.
    if (!active() || !extension.dependsOnFileContent() || !extension.canBeShared()
        || SKIP.contains(extension.getName().getName())) return null;
    if (extension instanceof SingleEntryFileBasedIndexExtension && !(extension instanceof StubUpdatingIndex)
        && extension.getIndexer() == null) return null;
    String name = extension.getName().getName();
    String version = version(extension);
    Combined<K, V> combined = new Combined<>(extension, base, shards(name, version));
    INDEXES.put(name, combined);
    VERSIONS.put(name, version);
    if (RECORD != null) WRITERS.put(name, new ShardFile.Writer());
    return (UpdatableIndex<K, V, FileContent, ?>)Proxy.newProxyInstance(
      ShardExtension.class.getClassLoader(), new Class<?>[]{FileBasedIndexInfrastructureExtensionUpdatableIndex.class}, combined);
  }

  /** Delegates to the IDE's index, except that it asks the shards for the value of a file first. */
  private static final class Combined<K, V> implements InvocationHandler {
    final FileBasedIndexExtension<K, V> extension;
    final UpdatableIndex<K, V, FileContent, ?> base;
    final List<ShardFile> shards;
    final Counters counters;
    final String name;
    /** File id to the version of the indexer part, until the platform asks to record the state. */
    final Map<Integer, String> servedWithoutContent = new ConcurrentHashMap<>();

    Combined(FileBasedIndexExtension<K, V> extension, UpdatableIndex<K, V, FileContent, ?> base, List<ShardFile> shards) {
      this.extension = extension;
      this.base = base;
      this.shards = shards;
      name = extension.getName().getName();
      counters = COUNTERS.computeIfAbsent(name, n -> new Counters());
    }

    @Override
    public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
      switch (method.getName()) {
        case "getBaseIndex": return base;
        case "equals": return proxy == args[0];
        case "hashCode": return System.identityHashCode(proxy);
        case "mapInputAndPrepareUpdate": return prepare((Integer)args[0], (FileContent)args[1]);
        case "setIndexedStateForFile":
          if (servedWithoutContent.containsKey((Integer)args[0]) && !(args[1] instanceof FileContent)) {
            base.setIndexedStateForFileOnFileIndexMetaData((Integer)args[0], stateOf((Integer)args[0], (IndexedFile)args[1]), true);
            return null;
          }
          break;
        default:
      }
      try {
        return method.invoke(base, args);
      }
      catch (InvocationTargetException e) {
        throw e.getCause();
      }
    }

    /** The version of the part of the indexer that handles this file, for example the Kotlin class file stub builder. */
    @SuppressWarnings({"unchecked", "rawtypes"})
    String partVersion(IndexedFile file) {
      if (!(extension.getIndexer() instanceof CompositeDataIndexer indexer)) return "";
      Object part = indexer.calculateSubIndexer(file);
      return part == null ? "none" : String.valueOf(indexer.getSubIndexerVersion(part));
    }

    /**
     * The stub index records which part of the indexer made a value. The platform finds that part from the content, and
     * throws a ClassCastException without it. The shard knows the version of the part, so this uses the shard's.
     */
    private <M> M stateOf(int inputId, IndexedFile file) throws ReflectiveOperationException {
      Object retriever = StubStamps.field(base, "mySubIndexerRetriever");
      Object versions = StubStamps.field(retriever, "myPersistentVersionEnumerator");
      Method enumerate = versions.getClass().getMethod("enumerate", Object.class);
      enumerate.setAccessible(true);
      return StubStamps.data((Integer)enumerate.invoke(versions, servedWithoutContent.remove(inputId)), file.getFileType());
    }

    IndexInfrastructureExtensionUpdate prepare(int inputId, FileContent content) throws IOException {
      if (!(content instanceof FileContentImpl full)) {
        return new IndexInfrastructureExtensionUpdate(base.mapInputAndPrepareUpdate(inputId, content), false);
      }
      byte[] hash = hash(full);
      Found<K, V> found = find(hash, inputId);
      if (found != null && (IGNORE_VERSION || found.partVersion.equals(partVersion(content)))) {
        counters.served.increment();
        return new IndexInfrastructureExtensionUpdate(diagnosed(inputId, content, base.prepareUpdate(inputId, found.data)), true);
      }
      counters.computed.increment();
      ShardFile.Writer writer = WRITERS.get(name);
      long start = cpu();
      if (writer == null) {
        StorageUpdate update = base.mapInputAndPrepareUpdate(inputId, content);
        counters.mapNs.add(cpu() - start);
        return new IndexInfrastructureExtensionUpdate(update, false);
      }
      Map<K, V> map = extension.getIndexer().map(content);
      counters.mapNs.add(cpu() - start);
      writer.put(hash, Codec.write(extension, map, partVersion(content)));
      recordEntry(content.getFile(), hash);
      return new IndexInfrastructureExtensionUpdate(
        diagnosed(inputId, content, base.prepareUpdate(inputId, new InputData<>(map))), false);
    }

    /** The value for this content, or null when no shard has it or two shards disagree. */
    Found<K, V> find(byte[] hash, int inputId) throws IOException {
      byte[] found = null;
      for (ShardFile shard : shards) {
        byte[] value = shard.get(hash);
        if (value == null) continue;
        if (found != null && !Arrays.equals(found, value)) {
          counters.disagreed.increment();
          return null;
        }
        found = value;
      }
      if (found == null) return null;
      long start = cpu();
      DataInputStream in = new DataInputStream(new ByteArrayInputStream(found));
      Found<K, V> result = new Found<>(in.readUTF(), new InputData<>(Codec.read(extension, in, inputId)));
      counters.decodeNs.add(cpu() - start);
      return result;
    }

    /** The stub index also keeps a stamp per file. Its own mapInputAndPrepareUpdate adds that; prepareUpdate does not. */
    StorageUpdate diagnosed(int inputId, FileContent content, StorageUpdate update) {
      StorageUpdate stamped = extension instanceof StubUpdatingIndex ? StubStamps.with(inputId, content, update) : update;
      return () -> {
        long start = cpu();
        try { return stamped.update(); } finally { counters.updateNs.add(cpu() - start); }
      };
    }
  }

  record Found<K, V>(String partVersion, InputData<K, V> data) {}

  /** Parts of the platform's stub index that have no public access. */
  static final class StubStamps {
    private static final Method WITH;
    static {
      try {
        WITH = Class.forName("com.intellij.psi.stubs.StubUpdatingIndexStorage", false, StubUpdatingIndex.class.getClassLoader())
          .getDeclaredMethod("withStubIndexingDiagnosticUpdate", int.class, FileContent.class, StorageUpdate.class);
        WITH.setAccessible(true);
      }
      catch (ReflectiveOperationException e) { throw new ExceptionInInitializerError(e); }
    }
    static Object field(Object owner, String name) throws ReflectiveOperationException {
      for (Class<?> type = owner.getClass(); type != null; type = type.getSuperclass()) {
        for (Field field : type.getDeclaredFields()) {
          if (!field.getName().equals(name)) continue;
          field.setAccessible(true);
          return field.get(owner);
        }
      }
      throw new NoSuchFieldException(name);
    }

    @SuppressWarnings("unchecked")
    static <M> M data(int part, com.intellij.openapi.fileTypes.FileType type) throws ReflectiveOperationException {
      Constructor<?> constructor = Class.forName("com.intellij.psi.stubs.StubUpdatingIndexStorage$Data", false, StubUpdatingIndex.class.getClassLoader())
        .getDeclaredConstructor(int.class, com.intellij.openapi.fileTypes.FileType.class);
      constructor.setAccessible(true);
      return (M)constructor.newInstance(part, type);
    }

    static StorageUpdate with(int inputId, FileContent content, StorageUpdate update) {
      try { return (StorageUpdate)WITH.invoke(null, inputId, content, update); }
      catch (ReflectiveOperationException e) { throw new IllegalStateException(e); }
    }
  }

  private static byte[] hash(FileContentImpl content) {
    long start = cpu();
    try { return IndexedHashesSupport.getOrInitIndexedHash(content); } finally { HASH_NS.add(cpu() - start); }
  }

  // ---- Second key: archive digest + entry name -> content hash. It lets a scan index a file without reading it.

  private static void recordEntry(VirtualFile file, byte[] hash) {
    byte[] key = entryKey(file);
    if (key != null) WRITERS.computeIfAbsent(ENTRIES, n -> new ShardFile.Writer()).put(key, hash);
  }

  private static byte[] entryKey(VirtualFile file) {
    String url = file.getUrl();
    int bang = url.indexOf("!/");
    if (bang < 0) return null;
    String protocol = url.substring(0, url.indexOf("://"));
    byte[] container = CONTAINERS.computeIfAbsent(url.substring(0, bang), key -> {
      Path root = Path.of(key.substring(protocol.length() + 3));
      Path file1 = protocol.equals(JarFileSystem.PROTOCOL) ? root : root.resolve("lib/modules");
      return Files.isRegularFile(file1) ? digest(file1) : new byte[0];
    });
    if (container.length == 0) return null;
    MessageDigest digest = sha256();
    digest.update(container);
    return digest.digest(url.substring(bang).getBytes(StandardCharsets.UTF_8));
  }

  private static byte[] digest(Path file) {
    MessageDigest digest = sha256();
    byte[] buffer = new byte[1 << 20];
    try (InputStream in = Files.newInputStream(file)) {
      for (int n; (n = in.read(buffer)) >= 0; ) digest.update(buffer, 0, n);
    }
    catch (IOException e) { return new byte[0]; }
    return digest.digest();
  }

  private static MessageDigest sha256() {
    try { return MessageDigest.getInstance("SHA-256"); } catch (Exception e) { throw new IllegalStateException(e); }
  }

  @Override
  public FileIndexingStatusProcessor createFileIndexingStatusProcessor(Project project) {
    return new FileIndexingStatusProcessor() {
      private final List<ShardFile> entries = BY_ENTRY ? shards(ENTRIES, entriesVersion()) : List.of();

      @Override public boolean shouldProcessUpToDateFiles() { return false; }
      @Override public boolean processUpToDateFile(IndexedFile file, int inputId, ID<?, ?> indexId) { return true; }
      @Override public boolean hasIndexForFile(VirtualFile file, int inputId, FileBasedIndexExtension<?, ?> extension) { return false; }

      @Override
      public boolean tryIndexFileWithoutContent(IndexedFile file, int inputId, ID<?, ?> indexId) {
        if (entries.isEmpty()) return false;
        Combined<?, ?> index = INDEXES.get(indexId.getName());
        byte[] key = index == null ? null : entryKey(file.getFile());
        if (key == null) return false;
        for (ShardFile table : entries) {
          byte[] hash = table.get(key);
          if (hash != null) return serve(index, file, inputId, hash);
        }
        return false;
      }

      private <K, V> boolean serve(Combined<K, V> index, IndexedFile file, int inputId, byte[] hash) {
        try {
          Found<K, V> found = index.find(hash, inputId);
          if (found == null) return false;
          long start = cpu();
          index.base.prepareUpdate(inputId, found.data).update();
          if (!found.partVersion.isEmpty()) index.servedWithoutContent.put(inputId, found.partVersion);
          index.counters.updateNs.add(cpu() - start);
          index.counters.withoutContent.increment();
          return true;
        }
        catch (ProcessCanceledException e) { throw e; }
        catch (IOException | RuntimeException e) {
          LOG.warn("shard value unusable for " + file.getFile(), e);
          return false;
        }
      }
    };
  }

  private static String entriesVersion() { return ApplicationInfo.getInstance().getBuild() + "|" + ENTRIES + "|hash" + IndexedHashesSupport.getVersion(); }

  /** Writes the shard. Called by the starter after indexing, before exit. */
  static Map<String, String> writeShard() throws IOException {
    Map<String, String> report = new TreeMap<>();
    if (RECORD == null) return report;
    Files.createDirectories(RECORD);
    for (var e : WRITERS.entrySet()) {
      ShardFile.Writer writer = e.getValue();
      if (writer.size() == 0) continue;
      Path file = RECORD.resolve(e.getKey() + ".shard");
      writer.write(file, e.getKey().equals(ENTRIES) ? entriesVersion() : VERSIONS.get(e.getKey()));
      report.put(e.getKey(), "values=" + writer.size() + " conflicts=" + writer.conflicts() + " bytes=" + Files.size(file));
    }
    return report;
  }

  @Override public void onFileBasedIndexVersionChanged(ID<?, ?> indexId) {}
  @Override public void onStubIndexVersionChanged(StubIndexKey<?, ?> indexId) {}
  @Override public InitializationResult initialize(String layout) { return InitializationResult.SUCCESSFULLY; }
  @Override public void attachData(Project project) {}
  @Override public void resetPersistentState() {}
  @Override public void resetPersistentState(ID<?, ?> indexId) {}
  @Override public void shutdown() {}
  @Override public int getVersion() { return 1; }

  /** Serialization without store-local numbers. Stub trees normally hold ids from the store's own name table. */
  static final class Codec {
    private static final class Shareable {
      static final StubTreeSerializer SERIALIZER = new ShareableStubTreeSerializer();
      static final StubForwardIndexExternalizer<?> KEYS = StubForwardIndexExternalizer.createFileLocalExternalizer();
      static final DataExternalizer<SerializedStubTree> TREE = new SerializedStubTreeDataExternalizer(SERIALIZER, KEYS);
    }

    /**
     * The key of such an index is the file id that the producer gave the file: SingleEntryIndexer.map returns
     * singletonMap(fileId, value). A shard must leave it out, and the reader puts its own id in.
     */
    private static boolean isFileId(FileBasedIndexExtension<?, ?> extension) {
      return extension instanceof SingleEntryFileBasedIndexExtension;
    }

    static <K, V> byte[] write(FileBasedIndexExtension<K, V> extension, Map<K, V> map, String partVersion) throws IOException {
      ByteArrayOutputStream bytes = new ByteArrayOutputStream();
      DataOutputStream out = new DataOutputStream(bytes);
      out.writeUTF(partVersion);
      if (extension instanceof CustomInputMapIndexExtension<?, ?> custom) {
        // Such an index accepts only its own map class.
        ((CustomInputMapIndexExtension<K, V>)custom).createInputMapExternalizer().save(out, map);
        return bytes.toByteArray();
      }
      out.writeInt(map.size());
      List<byte[]> entries = new ArrayList<>();
      for (var e : map.entrySet()) {
        ByteArrayOutputStream one = new ByteArrayOutputStream();
        DataOutputStream to = new DataOutputStream(one);
        if (!isFileId(extension)) extension.getKeyDescriptor().save(to, e.getKey());
        if (e.getValue() instanceof SerializedStubTree tree) Shareable.TREE.save(to, shareable(tree));
        else extension.getValueExternalizer().save(to, e.getValue());
        entries.add(one.toByteArray());
      }
      entries.sort(Arrays::compare);
      for (byte[] entry : entries) out.write(entry);
      return bytes.toByteArray();
    }

    @SuppressWarnings("unchecked")
    static <K, V> Map<K, V> read(FileBasedIndexExtension<K, V> extension, DataInputStream in, int inputId) throws IOException {
      if (extension instanceof CustomInputMapIndexExtension<?, ?> custom) {
        return ((CustomInputMapIndexExtension<K, V>)custom).createInputMapExternalizer().read(in);
      }
      int size = in.readInt();
      if (size == 0) return Map.of();
      boolean stubs = extension instanceof StubUpdatingIndex;
      Map<K, V> map = new HashMap<>(size * 2);
      for (int i = 0; i < size; i++) {
        K key = isFileId(extension) ? (K)Integer.valueOf(inputId) : extension.getKeyDescriptor().read(in);
        map.put(key, stubs ? (V)local(Shareable.TREE.read(in)) : extension.getValueExternalizer().read(in));
      }
      return map;
    }

    /**
     * The same stub always gives the same bytes, so equal shards have equal digests. The platform iterates over a map
     * whose order depends on object identity, therefore the keys are sorted here.
     */
    static SerializedStubTree shareable(SerializedStubTree tree) throws IOException {
      ByteArrayOutputStream stub = new ByteArrayOutputStream();
      try { Shareable.SERIALIZER.serialize(tree.getStub(), stub); } catch (SerializerNotFoundException e) { throw new IOException(e); }
      Map<StubIndexKey<?, ?>, Map<Object, StubIdList>> keys = new LinkedHashMap<>();
      tree.getStubIndicesValueMap().entrySet().stream().sorted(Comparator.comparing(e -> e.getKey().getName()))
        .forEach(e -> keys.put(e.getKey(), e.getValue()));
      ByteArrayOutputStream index = new ByteArrayOutputStream();
      Shareable.KEYS.save(new DataOutputStream(index), keys);
      return new SerializedStubTree(stub.toByteArray(), stub.size(), index.toByteArray(), index.size(), null, Shareable.KEYS, Shareable.SERIALIZER);
    }

    /** The stub tree and the stub index keys as sorted text, to compare two stores. */
    static byte[] canonical(SerializedStubTree tree) throws IOException {
      ByteArrayOutputStream bytes = new ByteArrayOutputStream();
      try { Shareable.SERIALIZER.serialize(tree.getStub(), bytes); } catch (SerializerNotFoundException e) { throw new IOException(e); }
      TreeSet<String> keys = new TreeSet<>();
      // A tree from the cache holds names and one from the disk holds hashes, so both take the way through the disk form.
      ByteArrayOutputStream stored = new ByteArrayOutputStream();
      Shareable.KEYS.save(new DataOutputStream(stored), tree.getStubIndicesValueMap());
      Shareable.KEYS.read(new DataInputStream(new ByteArrayInputStream(stored.toByteArray()))).forEach((index, map) -> map.forEach((key, ids) -> {
        StringBuilder line = new StringBuilder(index.getName()).append(' ').append(key);
        for (int i = 0; i < ids.size(); i++) line.append(' ').append(ids.get(i));
        keys.add(line.toString());
      }));
      bytes.write(String.join("\n", keys).getBytes(StandardCharsets.UTF_8));
      return bytes.toByteArray();
    }

    private static SerializedStubTree local(SerializedStubTree tree) throws IOException {
      return convert(tree, SerializationManagerEx.getInstanceEx(), StubForwardIndexExternalizer.getIdeUsedExternalizer());
    }

    private static SerializedStubTree convert(SerializedStubTree tree, StubTreeSerializer to, StubForwardIndexExternalizer<?> keys)
      throws IOException {
      Stub stub;
      try { stub = tree.getStub(); } catch (SerializerNotFoundException e) { throw new IOException(e); }
      return SerializedStubTree.serializeStub(stub, to, keys);
    }
  }
}
