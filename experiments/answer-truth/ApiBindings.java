import com.sun.source.tree.ClassTree;
import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.tree.MemberSelectTree;
import com.sun.source.tree.MethodInvocationTree;
import com.sun.source.tree.MethodTree;
import com.sun.source.util.JavacTask;
import com.sun.source.util.TreePathScanner;
import com.sun.source.util.Trees;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.Modifier;
import javax.lang.model.type.TypeKind;
import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaFileObject;
import javax.tools.ToolProvider;

/** Run at the checkout root. Emit migration sites by default or full static call edges with --graph. */
class ApiBindings {
    record Declaration(String id, String details) {}
    record Call(ExecutableElement method, String location) {}

    private final JavacTask task;
    private final Trees trees;
    private final LinkedHashMap<ExecutableElement, Declaration> declarations = new LinkedHashMap<>();
    private final List<Call> calls = new ArrayList<>();

    private ApiBindings(JavacTask task) {
        this.task = task;
        this.trees = Trees.instance(task);
    }

    public static void main(String[] args) throws Exception {
        var compiler = ToolProvider.getSystemJavaCompiler();
        var diagnostics = new DiagnosticCollector<JavaFileObject>();
        try (var manager = compiler.getStandardFileManager(diagnostics, Locale.ROOT, StandardCharsets.UTF_8);
             var paths = Files.walk(Path.of("src"))) {
            var sources = paths.filter(p -> p.toString().endsWith(".java")).sorted().toList();
            var options = List.of("-classpath", Files.readString(Path.of("build/test.cp")), "-proc:none", "-Xlint:none");
            var task = (JavacTask) compiler.getTask(null, manager, diagnostics, options, null,
                    manager.getJavaFileObjectsFromPaths(sources));
            var units = task.parse();
            task.analyze();
            var errors = diagnostics.getDiagnostics().stream()
                    .filter(d -> d.getKind() == Diagnostic.Kind.ERROR).toList();
            if (!errors.isEmpty()) {
                errors.stream().limit(5).forEach(System.err::println);
                throw new IllegalStateException(errors.size() + " compiler errors");
            }
            var bindings = new ApiBindings(task);
            if (args.length == 0) {
                for (var unit : units) bindings.scan(unit);
                bindings.print();
            } else if (args.length == 1 && args[0].equals("--graph")) {
                bindings.graph(units);
            } else {
                throw new IllegalArgumentException("Expected no arguments or --graph");
            }
        }
    }

    private boolean test(ExecutableElement method) {
        if (method.getAnnotationMirrors().stream().anyMatch(a -> List.of("org.junit.Test",
                "org.junit.jupiter.api.Test", "org.junit.jupiter.params.ParameterizedTest")
                .contains(a.getAnnotationType().toString()))) return true;
        var testCase = task.getElements().getTypeElement("junit.framework.TestCase");
        return testCase != null && method.getSimpleName().toString().startsWith("test")
                && method.getReturnType().getKind() == TypeKind.VOID && method.getParameters().isEmpty()
                && method.getModifiers().contains(Modifier.PUBLIC)
                && task.getTypes().isSubtype(method.getEnclosingElement().asType(), testCase.asType());
    }

    private void graph(Iterable<? extends CompilationUnitTree> units) throws Exception {
        record Edge(ExecutableElement caller, ExecutableElement callee, long line) {}
        var edges = new ArrayList<Edge>();
        for (var unit : units) {
            var path = Path.of("").toAbsolutePath().relativize(Path.of(unit.getSourceFile().toUri()));
            var source = unit.getSourceFile().getCharContent(true).toString();
            var positions = trees.getSourcePositions();
            new TreePathScanner<Void, ExecutableElement>() {
                @Override public Void visitClass(ClassTree tree, ExecutableElement caller) {
                    // A nested class has its own initializer context. A lambda keeps its enclosing method.
                    return super.visitClass(tree, null);
                }

                @Override public Void visitMethod(MethodTree tree, ExecutableElement caller) {
                    if (tree.getReturnType() == null) return super.visitMethod(tree, null);
                    var method = (ExecutableElement) trees.getElement(getCurrentPath());
                    String name = tree.getName().toString();
                    int end = (int) positions.getEndPosition(unit, tree);
                    int from = (int) positions.getEndPosition(unit, tree.getReturnType());
                    if (from < 0 || end < 0) return null; // Generated methods lack a declaration token.
                    var match = Pattern.compile("\\b" + Pattern.quote(name) + "\\s*\\(")
                            .matcher(source).region(from, end);
                    if (!match.find()) throw new IllegalStateException("No name for " + method + " in " + path);
                    String id = path + ":" + unit.getLineMap().getLineNumber(match.start());
                    boolean entry = path.startsWith("src/test/java") && test(method);
                    declarations.put(method, new Declaration(id, name + "\t" + entry));
                    return super.visitMethod(tree, method);
                }

                @Override public Void visitMethodInvocation(MethodInvocationTree tree, ExecutableElement caller) {
                    if (caller != null && trees.getElement(getCurrentPath()) instanceof ExecutableElement callee
                            && callee.getKind() == ElementKind.METHOD) {
                        String name = callee.getSimpleName().toString();
                        int token = (int) positions.getEndPosition(unit, tree.getMethodSelect()) - name.length();
                        if (token < 0 || !source.startsWith(name, token)) {
                            throw new IllegalStateException("Cannot locate " + callee + " in " + path);
                        }
                        edges.add(new Edge(caller, callee, unit.getLineMap().getLineNumber(token)));
                    }
                    return super.visitMethodInvocation(tree, caller);
                }
            }.scan(unit, null);
        }
        for (var d : declarations.values()) System.out.println("D\t" + d.id + "\t" + d.details);
        for (var edge : edges) {
            var target = declarations.get(edge.callee());
            if (target != null) System.out.printf("C\t%s\t%s\t%d%n",
                    declarations.get(edge.caller()).id, target.id, edge.line());
        }
    }

    private boolean eligible(ExecutableElement method, MethodTree tree) {
        var flags = method.getModifiers();
        return tree.getReturnType() != null && tree.getBody() != null && flags.contains(Modifier.PUBLIC)
                && (flags.contains(Modifier.STATIC) || flags.contains(Modifier.FINAL)
                    || method.getEnclosingElement().getModifiers().contains(Modifier.FINAL))
                && !task.getElements().isDeprecated(method)
                && tree.getModifiers().getAnnotations().stream()
                       .noneMatch(a -> a.getAnnotationType().toString().endsWith("Override"));
    }

    private String suffix(ExecutableElement method) {
        return method.getParameters().stream().map(p -> {
            String type = task.getTypes().erasure(p.asType()).toString().replace("[]", "Array");
            String simple = type.substring(type.lastIndexOf('.') + 1);
            return Character.toUpperCase(simple.charAt(0)) + simple.substring(1);
        }).collect(Collectors.joining("And"));
    }

    private void scan(CompilationUnitTree unit) throws Exception {
        var path = Path.of("").toAbsolutePath().relativize(Path.of(unit.getSourceFile().toUri()));
        var source = unit.getSourceFile().getCharContent(true).toString();
        var positions = trees.getSourcePositions();
        new TreePathScanner<Void, Void>() {
            @Override public Void visitMethod(MethodTree tree, Void unused) {
                if (path.startsWith("src/main/java")
                        && trees.getElement(getCurrentPath()) instanceof ExecutableElement method
                        && eligible(method, tree)) {
                    String name = tree.getName().toString();
                    int start = (int) positions.getStartPosition(unit, tree);
                    int end = (int) positions.getEndPosition(unit, tree);
                    int from = (int) positions.getEndPosition(unit, tree.getReturnType());
                    var match = Pattern.compile("\\b" + Pattern.quote(name) + "\\s*\\(")
                            .matcher(source).region(from, end);
                    if (!match.find()) throw new IllegalStateException("No name for " + method + " in " + path);
                    int token = match.start();
                    String id = path + "\t" + unit.getLineMap().getLineNumber(token) + "\t" + name;
                    // javac offsets count UTF-16 units. Python slices count Unicode code points.
                    String details = String.join("\t", method.getEnclosingElement().toString(),
                            "" + source.codePointCount(0, start), "" + source.codePointCount(0, token),
                            "" + source.codePointCount(0, end), "" + tree.getParameters().size(), suffix(method));
                    declarations.put(method, new Declaration(id, details));
                }
                return super.visitMethod(tree, unused);
            }

            @Override public Void visitMethodInvocation(MethodInvocationTree tree, Void unused) {
                if (path.startsWith("src/test/java")
                        && trees.getElement(getCurrentPath()) instanceof ExecutableElement method
                        && method.getKind() == ElementKind.METHOD) {
                    String name = method.getSimpleName().toString();
                    var select = tree.getMethodSelect();
                    int token = (int) positions.getEndPosition(unit, select) - name.length();
                    if (token < 0 || !source.startsWith(name, token)) {
                        throw new IllegalStateException("Cannot locate " + method + " in " + path);
                    }
                    int column = source.codePointCount(source.lastIndexOf('\n', token) + 1, token) + 1;
                    calls.add(new Call(method, path + "\t" + unit.getLineMap().getLineNumber(token)
                            + "\t" + column + "\t" + (select instanceof MemberSelectTree)));
                }
                return super.visitMethodInvocation(tree, unused);
            }
        }.scan(unit, null);
    }

    private void print() {
        for (var d : declarations.values()) System.out.println("D\t" + d.id + "\t" + d.details);
        for (var call : calls) {
            var declaration = declarations.get(call.method);
            if (declaration != null) System.out.println("U\t" + declaration.id + "\t" + call.location);
        }
    }
}
