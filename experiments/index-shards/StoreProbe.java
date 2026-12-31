import com.intellij.openapi.vfs.newvfs.persistent.FSRecordsImpl;
import java.nio.file.*;
import java.util.*;

/**
 * Compares two VFS stores that two Hosts made. Opens them with the IDE's own classes, so give it private copies.
 *
 * <p>java -cp 'HOST/lib/*' StoreProbe.java COPY_OF_CACHES_A COPY_OF_CACHES_B
 */
public final class StoreProbe {
  record Store(FSRecordsImpl records, Map<Integer, String> roots, Map<String, Integer> rootIds) {
    static Store open(String path) {
      FSRecordsImpl records = FSRecordsImpl.connect(Path.of(path));
      Map<Integer, String> roots = new HashMap<>();
      Map<String, Integer> ids = new TreeMap<>();
      records.forEachRoot((String url, int id) -> { roots.put(id, url); ids.put(url, id); });
      return new Store(records, roots, ids);
    }

    String path(int id) {
      StringBuilder path = new StringBuilder();
      for (int i = id; i > 0; i = records.getParent(i)) {
        String root = roots.get(i);
        if (root != null) return root + path;
        path.insert(0, "/" + records.getName(i));
      }
      return "?" + path;
    }

    int max() { return records.connection().records().maxAllocatedID(); }
  }

  public static void main(String[] args) {
    int status = 1;
    try {
      compare(args);
      status = 0;
    }
    catch (Throwable e) {
      e.printStackTrace();
    }
    Runtime.getRuntime().halt(status); // A platform thread that is not a daemon would keep the process.
  }

  private static void compare(String[] args) {
    Store a = Store.open(args[0]), b = Store.open(args[1]);
    int both = Math.min(a.max(), b.max()), same = 0, different = 0;
    List<String> examples = new ArrayList<>();
    Set<String> namesA = new HashSet<>(), names = new HashSet<>();
    for (int id = 2; id <= both; id++) {
      if (a.records.isDeleted(id) || b.records.isDeleted(id)) continue;
      namesA.add(a.records.getName(id));
      names.add(b.records.getName(id));
      String left = a.path(id), right = b.path(id);
      if (left.equals(right)) same++;
      else if (different++ % 25000 == 12000) examples.add("  id " + id + "\n    A " + left + "\n    B " + right);
    }
    System.out.println("records A=" + a.max() + " B=" + b.max() + "; ids in both=" + (same + different)
      + ", same file=" + same + ", other file=" + different);
    examples.forEach(System.out::println);

    names.retainAll(namesA);
    int shared = 0, moved = 0;
    for (String name : names) {
      int left = a.records.getNameId(name), right = b.records.getNameId(name);
      shared++;
      if (left != right) moved++;
    }
    System.out.println("file names in both=" + shared + ", with another name id=" + moved);

    System.out.println("roots A=" + a.rootIds.size() + " B=" + b.rootIds.size());
    int equalId = 0, otherId = 0;
    for (var e : a.rootIds.entrySet()) {
      Integer other = b.rootIds.get(e.getKey());
      if (other == null) continue;
      if (other.equals(e.getValue())) equalId++; else otherId++;
    }
    System.out.println("roots in both: same id=" + equalId + ", other id=" + otherId);
    int listed = 0;
    for (String url : a.rootIds.keySet()) {
      if (listed == 2 || !b.rootIds.containsKey(url)) continue;
      String left = children(a, a.rootIds.get(url)), right = children(b, b.rootIds.get(url));
      if (left.equals(right) || left.equals("[]")) continue;
      listed++;
      System.out.println("children of " + url + "\n    A " + left + "\n    B " + right);
    }
    a.records.close();
    b.records.close();
  }

  private static String children(Store store, int id) {
    StringJoiner list = new StringJoiner(", ", "[", "]");
    store.records.list(id).children.stream().limit(4).forEach(child -> list.add(child.getId() + ":" + store.records.getName(child.getId())));
    return list.toString();
  }
}
