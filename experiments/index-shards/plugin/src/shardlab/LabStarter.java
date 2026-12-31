package shardlab;

import com.intellij.openapi.application.*;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.module.ModuleManager;
import com.intellij.openapi.project.*;
import com.intellij.openapi.project.ex.ProjectManagerEx;
import com.intellij.openapi.projectRoots.*;
import com.intellij.openapi.roots.*;
import com.intellij.openapi.roots.libraries.Library;
import com.intellij.openapi.vfs.*;
import com.intellij.psi.*;
import com.intellij.psi.search.*;
import com.intellij.psi.search.searches.ClassInheritorsSearch;
import com.intellij.psi.stubs.SerializedStubTree;
import com.intellij.psi.util.PsiUtilCore;
import com.intellij.ide.impl.OpenProjectTask;
import com.intellij.util.indexing.*;
import java.io.*;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;

/**
 * Opens a project with one JDK and some JARs, waits until indexing ends, then writes what the indexes answer.
 *
 * <p>Arguments: PROJECT_DIR JDK_HOME JARS_FILE ANSWERS_FILE METRICS_FILE. JARS_FILE lists one JAR per line and
 * JDK_HOME may be {@code -}. ANSWERS_FILE may be {@code -} to skip the answers.
 *
 * <p>Answer lines name a file by its root and its path inside the root, so two runs at different paths compare equal.
 */
public final class LabStarter implements ApplicationStarter {
  @Override public int getRequiredModality() { return NOT_IN_EDT; }

  @Override
  public void main(List<String> args) {
    int status = 1;
    try {
      run(args.subList(1, args.size()));
      status = 0;
    }
    catch (Throwable e) {
      e.printStackTrace();
    }
    int exit = status;
    com.intellij.openapi.application.ex.ApplicationManagerEx.getApplicationEx().exit(com.intellij.openapi.application.ex.ApplicationEx.FORCE_EXIT, exit);
  }

  private static void run(List<String> args) throws Exception {
    Path dir = Path.of(args.get(0));
    Files.createDirectories(dir);
    long start = System.nanoTime();
    long cpu = cpu();
    Project project = ProjectManagerEx.getInstanceEx().openProject(dir, OpenProjectTask.build().asNewProject().withForceOpenInNewFrame(true));
    if (project == null) throw new IllegalStateException("The project did not open");
    List<VirtualFile> roots = configure(project, dir, args.get(1), Files.readAllLines(Path.of(args.get(2))));
    DumbService dumb = DumbService.getInstance(project);
    // Scanning ends shortly before dumb mode begins, so only a quiet period of two seconds means that indexing ended.
    long busyUntil = System.nanoTime();
    long busyCpu = cpu();
    for (int quiet = 0; quiet < 20; quiet++) {
      dumb.waitForSmartMode();
      UnindexedFilesScannerExecutor scanner = UnindexedFilesScannerExecutor.getInstance(project);
      if (dumb.isDumb() || scanner.isRunning().getValue() || scanner.getHasQueuedTasks() || Activity.pending(project)) quiet = -1;
      if (quiet <= 0) {
        busyUntil = System.nanoTime();
        busyCpu = cpu();
      }
      Thread.sleep(100);
    }
    long ready = busyUntil - start;
    long readyCpu = busyCpu - cpu;

    StringBuilder metrics = new StringBuilder("{\"readyMs\":" + ready / 1_000_000 + ",\"readyCpuMs\":" + readyCpu / 1_000_000);
    if (!args.get(3).equals("-")) {
      long answers = System.nanoTime();
      try (PrintWriter out = new PrintWriter(Files.newBufferedWriter(Path.of(args.get(3))))) {
        int files = dumb.runReadActionInSmartMode(() -> writeFileValues(project, roots, out));
        dumb.runReadActionInSmartMode(() -> writeSearches(project, roots, out));
        metrics.append(",\"files\":").append(files);
      }
      metrics.append(",\"answersMs\":").append((System.nanoTime() - answers) / 1_000_000);
    }
    metrics.append(",\"shardOpenMs\":").append(ShardExtension.openNs / 1_000_000)
      .append(",\"hashMs\":").append(ShardExtension.HASH_NS.sum() / 1_000_000).append(",\"indexes\":{");
    String comma = "";
    for (var e : ShardExtension.COUNTERS.entrySet()) {
      ShardExtension.Counters c = e.getValue();
      if (c.served.sum() + c.computed.sum() + c.withoutContent.sum() + c.disagreed.sum() == 0) continue;
      metrics.append(comma).append('"').append(e.getKey()).append("\":{\"served\":").append(c.served.sum())
        .append(",\"withoutContent\":").append(c.withoutContent.sum()).append(",\"computed\":").append(c.computed.sum())
        .append(",\"disagreed\":").append(c.disagreed.sum()).append(",\"mapMs\":").append(c.mapNs.sum() / 1_000_000)
        .append(",\"decodeMs\":").append(c.decodeNs.sum() / 1_000_000).append(",\"updateMs\":").append(c.updateNs.sum() / 1_000_000).append('}');
      comma = ",";
    }
    metrics.append("},\"refused\":[");
    comma = "";
    for (String refused : new TreeSet<>(ShardExtension.REFUSED)) {
      metrics.append(comma).append('"').append(refused.replace("\"", "'")).append('"');
      comma = ",";
    }
    metrics.append("],\"recorded\":{");
    comma = "";
    for (var e : ShardExtension.writeShard().entrySet()) {
      metrics.append(comma).append('"').append(e.getKey()).append("\":\"").append(e.getValue()).append('"');
      comma = ",";
    }
    metrics.append("}}");
    Files.writeString(Path.of(args.get(4)), metrics + "\n");
    ApplicationManager.getApplication().invokeAndWait(() -> ProjectManagerEx.getInstanceEx().forceCloseProject(project));
  }

  /** Between a scan that queued files and the indexing of those files nothing else says that work is pending. */
  public static final class Activity implements com.intellij.util.indexing.diagnostic.ProjectIndexingActivityHistoryListener {
    private static volatile long scanned, indexed, scans;

    @Override
    public void onFinishedScanning(com.intellij.util.indexing.diagnostic.ProjectScanningHistory history) {
      if (history.getScanningStatistics().stream().anyMatch(s -> s.getNumberOfFilesForIndexing() > 0)) scanned = System.nanoTime();
      scans++;
    }

    @Override
    public void onFinishedDumbIndexing(com.intellij.util.indexing.diagnostic.ProjectDumbIndexingHistory history) { indexed = System.nanoTime(); }

    static boolean pending(Project project) { return scans == 0 || scanned > indexed; }
  }

  private static long cpu() {
    return ((com.sun.management.OperatingSystemMXBean)ManagementFactory.getOperatingSystemMXBean()).getProcessCpuTime();
  }

  private static List<VirtualFile> configure(Project project, Path dir, String jdkHome, List<String> jars) {
    List<VirtualFile> roots = new ArrayList<>();
    ApplicationManager.getApplication().invokeAndWait(() -> WriteAction.run(() -> {
      Module[] modules = ModuleManager.getInstance(project).getModules();
      if (modules.length > 0) throw new IllegalStateException("Use a new project directory");
      Module module = ModuleManager.getInstance(project).newModule(dir.resolve("lab.iml"), "JAVA_MODULE");
      ModifiableRootModel model = ModuleRootManager.getInstance(module).getModifiableModel();
      if (!jdkHome.equals("-")) {
        Sdk jdk = ProjectJdkTable.getInstance().findJdk("lab-jdk");
        if (jdk == null) {
          jdk = JavaSdk.getInstance().createJdk("lab-jdk", jdkHome, false);
          ProjectJdkTable.getInstance().addJdk(jdk);
        }
        model.setSdk(jdk);
        roots.addAll(List.of(jdk.getRootProvider().getFiles(OrderRootType.CLASSES)));
      }
      Library library = model.getModuleLibraryTable().createLibrary("lab-libraries");
      Library.ModifiableModel change = library.getModifiableModel();
      for (String jar : jars) {
        if (jar.isBlank()) continue;
        VirtualFile file = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(Path.of(jar));
        if (file == null) throw new IllegalStateException("Missing " + jar);
        VirtualFile root = JarFileSystem.getInstance().getJarRootForLocalFile(file);
        change.addRoot(root, OrderRootType.CLASSES);
        roots.add(root);
      }
      change.commit();
      model.commit();
    }));
    return roots;
  }

  /** The value of each content index for each file, read back from the index by the file's id. */
  private static int writeFileValues(Project project, List<VirtualFile> roots, PrintWriter out) {
    List<FileBasedIndexExtension<?, ?>> indexes = new ArrayList<>();
    for (FileBasedIndexExtension<?, ?> e : FileBasedIndexExtension.EXTENSION_POINT_NAME.getExtensionList()) {
      if (e.dependsOnFileContent() && e.canBeShared()) indexes.add(e);
    }
    indexes.sort(Comparator.comparing(e -> e.getName().getName()));
    int[] count = {0};
    for (VirtualFile root : roots) {
      VfsUtilCore.visitChildrenRecursively(root, new VirtualFileVisitor<Void>() {
        @Override
        public boolean visitFile(VirtualFile file) {
          if (file.isDirectory()) return true;
          count[0]++;
          for (FileBasedIndexExtension<?, ?> index : indexes) {
            String value = value(index, file, project);
            if (value != null) out.println("F\t" + index.getName().getName() + "\t" + label(root, file) + "\t" + value);
          }
          return true;
        }
      });
    }
    return count[0];
  }

  private static <K, V> String value(FileBasedIndexExtension<K, V> index, VirtualFile file, Project project) {
    Map<K, V> data = FileBasedIndex.getInstance().getFileData(index.getName(), file, project);
    if (data.isEmpty()) return null;
    try {
      SerializedStubTree tree = data.values().iterator().next() instanceof SerializedStubTree t ? t : null;
      if (tree == null) return digest(ShardExtension.Codec.write(index, data, ""));
      byte[] text = ShardExtension.Codec.canonical(tree);
      String wanted = System.getProperty("shard.show");
      return digest(text) + (wanted != null && file.getPath().endsWith(wanted)
                             ? " " + new String(text, StandardCharsets.ISO_8859_1).replaceAll("[^ -~]+", " ") : "");
    }
    catch (IOException | RuntimeException e) {
      return "UNREADABLE " + e;
    }
  }

  /** Answers of the inverted and stub indexes, which map a key to file ids. */
  private static void writeSearches(Project project, List<VirtualFile> roots, PrintWriter out) {
    GlobalSearchScope scope = GlobalSearchScope.allScope(project);
    PsiShortNamesCache names = PsiShortNamesCache.getInstance(project);
    for (String name : new TreeSet<>(Arrays.asList(names.getAllClassNames()))) {
      List<String> found = new ArrayList<>();
      for (PsiClass type : names.getClassesByName(name, scope)) found.add(describe(type, roots));
      Collections.sort(found);
      if (!found.isEmpty()) out.println("C\t" + name + "\t" + found.size() + "\t" + digest(String.join("\n", found).getBytes(StandardCharsets.UTF_8)));
    }
    for (String name : List.of("forEach", "parse", "resolve")) {
      List<String> found = new ArrayList<>();
      for (PsiMethod method : names.getMethodsByName(name, scope)) {
        PsiClass owner = method.getContainingClass();
        if (owner != null) found.add(describe(owner, roots) + "#" + method.getParameterList().getParametersCount());
      }
      Collections.sort(found);
      out.println("M\t" + name + "\t" + found.size() + "\t" + digest(String.join("\n", found).getBytes(StandardCharsets.UTF_8)));
    }
    JavaPsiFacade facade = JavaPsiFacade.getInstance(project);
    String wanted = System.getProperty("shard.classes", "java.util.AbstractMap,com.google.common.collect.ForwardingObject");
    for (String name : wanted.split(",")) {
      PsiClass[] types = facade.findClasses(name, scope);
      List<String> places = new ArrayList<>();
      for (PsiClass type : types) {
        StringBuilder line = new StringBuilder(describe(type, roots)).append(" methods=");
        TreeSet<String> methods = new TreeSet<>();
        for (PsiMethod method : type.getMethods()) methods.add(method.getName());
        places.add(line.append(methods).toString());
      }
      Collections.sort(places);
      out.println("Q\t" + name + "\t" + places.size() + "\t" + places);
      if (types.length == 0) continue;
      List<String> inheritors = new ArrayList<>();
      for (PsiClass type : ClassInheritorsSearch.search(types[0], scope, true)) inheritors.add(describe(type, roots));
      Collections.sort(inheritors);
      out.println("I\t" + name + "\t" + inheritors.size() + "\t" + digest(String.join("\n", inheritors).getBytes(StandardCharsets.UTF_8)));
    }
  }

  private static String describe(PsiClass type, List<VirtualFile> roots) {
    VirtualFile file = PsiUtilCore.getVirtualFile(type);
    if (file == null) return type.getQualifiedName() + "@?";
    VirtualFile best = null;
    for (VirtualFile root : roots) if (VfsUtilCore.isAncestor(root, file, false)) best = root;
    return type.getQualifiedName() + "@" + (best == null ? file.getUrl() : label(best, file));
  }

  private static String label(VirtualFile root, VirtualFile file) {
    String rootName = root.getFileSystem() instanceof JarFileSystem jar ? jar.getLocalByEntry(root).getName() : root.getName();
    return rootName + "!/" + VfsUtilCore.getRelativePath(file, root);
  }

  private static String digest(byte[] bytes) {
    try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes), 0, 10); }
    catch (Exception e) { throw new IllegalStateException(e); }
  }
}
