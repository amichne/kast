import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.jetbrains.kotlin.cli.common.CLIConfigurationKeys;
import org.jetbrains.kotlin.cli.common.config.ContentRootsKt;
import org.jetbrains.kotlin.cli.common.messages.MessageCollector;
import org.jetbrains.kotlin.cli.jvm.compiler.EnvironmentConfigFiles;
import org.jetbrains.kotlin.cli.jvm.compiler.KotlinCoreEnvironment;
import org.jetbrains.kotlin.cli.jvm.compiler.KotlinToJVMBytecodeCompiler;
import org.jetbrains.kotlin.cli.jvm.config.JvmContentRootsKt;
import org.jetbrains.kotlin.com.intellij.openapi.util.Disposer;
import org.jetbrains.kotlin.com.intellij.psi.util.PsiTreeUtil;
import org.jetbrains.kotlin.config.AnalysisFlags;
import org.jetbrains.kotlin.config.ApiVersion;
import org.jetbrains.kotlin.config.CommonConfigurationKeys;
import org.jetbrains.kotlin.config.CompilerConfiguration;
import org.jetbrains.kotlin.config.JVMConfigurationKeys;
import org.jetbrains.kotlin.config.JvmAnalysisFlags;
import org.jetbrains.kotlin.config.JvmDefaultMode;
import org.jetbrains.kotlin.config.JvmTarget;
import org.jetbrains.kotlin.config.LanguageVersion;
import org.jetbrains.kotlin.config.LanguageVersionSettingsImpl;
import org.jetbrains.kotlin.diagnostics.Severity;
import org.jetbrains.kotlin.psi.KtCallExpression;
import org.jetbrains.kotlin.psi.KtNamedFunction;
import org.jetbrains.kotlin.psi.KtReferenceExpression;
import org.jetbrains.kotlin.resolve.BindingContext;
import org.jetbrains.kotlin.resolve.DescriptorToSourceUtils;
import org.jetbrains.kotlin.resolve.calls.callUtil.CallUtilKt;

/** Ask the Kotlin compiler for the edges of the unmodified source graph, never a Kast response. */
class ImpactGraph {
    private static String location(KtNamedFunction function) {
        var file = function.getContainingKtFile();
        var identifier = function.getNameIdentifier();
        int line = file.getViewProvider().getDocument().getLineNumber(identifier.getTextOffset()) + 1;
        var path = Path.of("").toAbsolutePath().relativize(Path.of(file.getVirtualFilePath()));
        return path + ":" + line;
    }

    private static CompilerConfiguration configure(Path classpath, boolean core) throws Exception {
        var config = new CompilerConfiguration();
        config.put(CommonConfigurationKeys.MODULE_NAME, "analysis");
        config.put(CLIConfigurationKeys.MESSAGE_COLLECTOR_KEY, MessageCollector.Companion.getNONE());
        config.put(JVMConfigurationKeys.JDK_HOME, new File(System.getProperty("java.home")));
        config.put(JVMConfigurationKeys.JVM_TARGET, JvmTarget.JVM_17);
        config.put(CommonConfigurationKeys.LANGUAGE_VERSION_SETTINGS,
                new LanguageVersionSettingsImpl(core ? LanguageVersion.KOTLIN_1_9 : LanguageVersion.KOTLIN_1_8,
                        core ? ApiVersion.KOTLIN_1_9 : ApiVersion.KOTLIN_1_8,
                        Map.of(JvmAnalysisFlags.getJvmDefaultMode(), JvmDefaultMode.ALL_INCOMPATIBLE,
                               AnalysisFlags.getOptIn(), core ? List.of() : List.of("com.squareup.kotlinpoet.DelicateKotlinPoetApi"))));
        // Exclude all class output directories, including any compatibility versions from the builder study.
        for (String path : Files.readString(classpath).split(File.pathSeparator)) {
            if (path.endsWith(".jar")) JvmContentRootsKt.addJvmClasspathRoot(config, new File(path));
        }
        JvmContentRootsKt.configureJdkClasspathRoots(config);
        String source = core ? "kotlin" : "java";
        for (String folder : List.of("src/main/" + source, "src/test/" + source)) {
            ContentRootsKt.addKotlinSourceRoot(config, Path.of(folder).toAbsolutePath().toString());
            JvmContentRootsKt.addJavaSourceRoot(config, Path.of(folder).toFile());
        }
        return config;
    }

    public static void main(String[] args) throws Exception {
        var disposable = Disposer.newDisposable();
        try {
            boolean core = Arrays.asList(args).contains("--core");
            boolean includeInvokes = Arrays.asList(args).contains("--include-invokes");
            var env = KotlinCoreEnvironment.createForProduction(disposable, configure(Path.of(args[0]), core),
                    EnvironmentConfigFiles.JVM_CONFIG_FILES);
            // A separate execution check uses only syntax to insert probes in a disposable copy.
            if (Arrays.asList(args).contains("--bodies")) {
                for (var file : env.getSourceFiles()) {
                    for (var method : PsiTreeUtil.findChildrenOfType(file, KtNamedFunction.class)) {
                        if (method.getNameIdentifier() == null) continue;
                        var body = method.getBodyExpression();
                        if (body == null) System.out.printf("%s\tabstract\t0\t0%n", location(method));
                        else System.out.printf("%s\t%s\t%d\t%d%n", location(method),
                                method.hasBlockBody() ? "block" : "expression",
                                body.getTextRange().getStartOffset(), body.getTextRange().getEndOffset());
                    }
                }
                return;
            }
            var result = KotlinToJVMBytecodeCompiler.INSTANCE.analyze(env);
            if (result == null) throw new IllegalStateException("Kotlin analysis failed");
            var binding = result.getBindingContext();
            for (var d : binding.getDiagnostics().all()) {
                if (d.getSeverity() == Severity.ERROR) throw new IllegalStateException(d.getFactoryName());
            }
            for (var file : env.getSourceFiles()) {
                for (var method : PsiTreeUtil.findChildrenOfType(file, KtNamedFunction.class)) {
                    if (method.getNameIdentifier() == null) continue;
                    boolean test = method.getAnnotationEntries().stream().anyMatch(a ->
                            a.getShortName() != null && a.getShortName().asString().equals("Test"));
                    System.out.printf("D\t%s\t%s\t%s%n", location(method), method.getName(), test);
                }
                for (var call : PsiTreeUtil.findChildrenOfType(file, KtCallExpression.class)) {
                    var caller = PsiTreeUtil.getParentOfType(call, KtNamedFunction.class);
                    if (caller == null || caller.getNameIdentifier() == null) continue;
                    if (!(call.getCalleeExpression() instanceof KtReferenceExpression ref)) continue;
                    var target = binding.get(BindingContext.REFERENCE_TARGET, ref);
                    if (includeInvokes) {
                        // In Foo(), the name Foo can resolve to an object while the call resolves to invoke.
                        var resolved = CallUtilKt.getResolvedCall(call, binding);
                        if (resolved != null && resolved.getResultingDescriptor().getName().asString().equals("invoke")
                                && DescriptorToSourceUtils.descriptorToDeclaration(resolved.getResultingDescriptor())
                                instanceof KtNamedFunction invoked
                                && (target == null || DescriptorToSourceUtils.descriptorToDeclaration(target) != invoked)) {
                            int line = file.getViewProvider().getDocument().getLineNumber(ref.getTextOffset()) + 1;
                            System.out.printf("I\t%s\t%s\t%d%n", location(caller), location(invoked), line);
                        }
                    }
                    if (target != null && DescriptorToSourceUtils.descriptorToDeclaration(target)
                            instanceof KtNamedFunction callee && callee.getNameIdentifier() != null) {
                        int line = file.getViewProvider().getDocument().getLineNumber(ref.getTextOffset()) + 1;
                        System.out.printf("C\t%s\t%s\t%d%n", location(caller), location(callee), line);
                    }
                }
            }
        } finally {
            Disposer.dispose(disposable);
        }
    }
}
