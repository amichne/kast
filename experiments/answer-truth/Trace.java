package probe;

import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.junit.Test;
import org.junit.runner.Description;
import org.junit.runner.JUnitCore;
import org.junit.runner.notification.RunListener;

/** Record entries on the JUnit thread, only during a test, including setup and teardown. */
public final class Trace extends RunListener {
    private static final ThreadLocal<Set<String>> active = new ThreadLocal<>();
    private final Map<String, String> ids = new TreeMap<>();
    private final Map<String, Set<String>> seen = new TreeMap<>();
    private final Map<String, Integer> runs = new TreeMap<>();
    private final Map<String, String> skipped = new TreeMap<>();

    public static void hit(String change) {
        var current = active.get();
        if (current != null) current.add(change);
    }

    private String id(Description desc) {
        String method = desc.getMethodName().split("\\[", 2)[0];
        String key = desc.getClassName() + "." + method;
        String id = ids.get(key);
        if (id == null) throw new IllegalStateException("Unknown test " + key);
        return id;
    }

    @Override public void testStarted(Description desc) {
        if (active.get() != null) throw new IllegalStateException("Overlapping tests");
        String id = id(desc);
        runs.merge(id, 1, Integer::sum);
        active.set(seen.computeIfAbsent(id, key -> new TreeSet<>()));
    }

    @Override public void testFinished(Description desc) {
        active.remove();
    }

    @Override public void testIgnored(Description desc) {
        skipped.put(id(desc), "ignored");
    }

    private void check(Path inventory, Path output) throws Exception {
        var classes = new TreeMap<String, Class<?>>();
        List<String> inputs = Files.readAllLines(inventory);
        for (var row : inputs.subList(1, inputs.size())) {
            String[] fields = row.split("\t");
            String name = Path.of("src/test/java").relativize(Path.of(fields[1])).toString()
                    .replaceFirst("\\.kt$", "").replace('/', '.');
            Class<?> suite = Class.forName(name);
            String key = name + "." + fields[3];
            if (!suite.getMethod(fields[3]).isAnnotationPresent(Test.class) ||
                    ids.putIfAbsent(key, fields[0]) != null) throw new IllegalStateException(key);
            if (Modifier.isAbstract(suite.getModifiers())) skipped.put(fields[0], "abstract");
            else classes.put(name, suite);
        }
        var runner = new JUnitCore();
        runner.addListener(this);
        var result = runner.run(classes.values().toArray(Class<?>[]::new));
        if (!result.wasSuccessful() || result.getAssumptionFailureCount() != 0 ||
                result.getRunCount() != runs.values().stream().mapToInt(Integer::intValue).sum()) {
            result.getFailures().forEach(failure -> System.err.println(failure.getTrace()));
            throw new IllegalStateException("Check JUnit outcomes");
        }
        var lines = new ArrayList<String>();
        lines.add("test\truns\tentered");
        for (String id : new TreeSet<>(ids.values())) {
            if (runs.containsKey(id) == skipped.containsKey(id)) throw new IllegalStateException(id);
            var hits = seen.getOrDefault(id, Set.of());
            String status = skipped.containsKey(id) ? skipped.get(id) : runs.get(id).toString();
            lines.add(id + "\t" + status + "\t" + (hits.isEmpty() ? "-" : String.join(" ", hits)));
        }
        Files.write(output, lines);
        System.out.printf("%d invocations passed, %d distinct tests ran, %d omitted%n",
                result.getRunCount(), runs.size(), skipped.size());
    }

    public static void main(String[] args) throws Exception {
        new Trace().check(Path.of(args[0]), Path.of(args[1]));
    }
}
