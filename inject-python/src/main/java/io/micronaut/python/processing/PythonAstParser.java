/*
 * Copyright 2017-2025 original authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.micronaut.python.processing;

import io.micronaut.core.annotation.Experimental;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.annotation.Nullable;
import io.micronaut.core.util.StringUtils;
import io.micronaut.core.util.SupplierUtil;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.processing.ProcessingException;
import io.micronaut.inject.visitor.VisitorContext;
import io.micronaut.python.compiler.PythonBytecodeCompiler;
import io.micronaut.python.imports.PythonImportMappingException;
import io.micronaut.python.imports.PythonImportMappings;
import io.micronaut.python.processing.diagnostic.PythonDiagnostic;
import io.micronaut.python.processing.diagnostic.PythonDiagnostics;
import io.micronaut.python.processing.staticcompile.Ir;
import io.micronaut.python.processing.staticcompile.StaticCompilationConfiguration;
import io.micronaut.python.processing.staticcompile.StaticCompilationPlan;
import io.micronaut.python.processing.staticcompile.StaticDelegation;
import io.micronaut.python.processing.typecheck.TypeCheckConfiguration;
import io.micronaut.python.processing.util.PythonJavaTypes;
import io.micronaut.python.processing.util.PythonKeywords;
import io.micronaut.python.processing.util.VisitorContextClassIndex;
import io.micronaut.python.processing.model.ClassDef;
import io.micronaut.python.processing.model.DecoratorDef;
import io.micronaut.python.processing.model.ScriptDef;
import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.Engine;
import org.graalvm.polyglot.HostAccess;
import org.graalvm.polyglot.PolyglotAccess;
import org.graalvm.polyglot.Source;
import org.graalvm.polyglot.Value;
import org.graalvm.polyglot.io.IOAccess;
import org.graalvm.python.embedding.GraalPyResources;
import org.graalvm.python.embedding.VirtualFileSystem;
import org.intellij.lang.annotations.Language;
import org.jetbrains.annotations.NotNull;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Parses Python source files into the internal Python processing model.
 */
@Experimental
public final class PythonAstParser {
    /**
     * A system property naming a file: when set, the Truffle CPU sampler profiles the Python side
     * of the pipeline and writes a histogram of the Python functions to the file when the context
     * closes. A development aid for the benchmarks; off otherwise, and ignored with a warning when
     * the Truffle tools ({@code org.graalvm.polyglot:tools}) are not on the class path.
     */
    public static final String CPU_SAMPLER_PROPERTY = "micronaut.python.cpusampler";

    public static final String PYTHON = "python";
    public static final String INJECT_RESOURCES = "GRAALPY-VFS/io.micronaut/micronaut-inject-python";
    private static final Source COMPILE_RUNTIME_AST_SOURCE = Source.newBuilder(PYTHON, """
        import importlib.util as _mn_runtime_importlib_util
        import marshal as _mn_runtime_marshal
        import struct as _mn_runtime_struct

        def _mn_compile_runtime_ast(tree, source, filename):
            code = compile(tree, filename, 'exec')
            header = (
                _mn_runtime_importlib_util.MAGIC_NUMBER
                + _mn_runtime_struct.pack('<I', 0x03)
                + _mn_runtime_importlib_util.source_hash(source.encode('utf-8'))
            )
            return (
                _mn_runtime_importlib_util.cache_from_source(filename),
                header + _mn_runtime_marshal.dumps(code)
            )
        """, "micronaut-runtime-ast-compiler.py").cached(true).buildLiteral();
    private static final Source PACKAGE_MARKER_SOURCE = Source.newBuilder(PYTHON, """
        import ast as _mn_marker_ast

        def _mn_package_marker_problem(source, filename):
            # the bytes of the file (passed as a latin-1 string), decoded by Python itself so a coding
            # declaration is honoured; compiling (without running) also rejects an unknown or misplaced
            # __future__ feature, which parsing alone accepts
            source = source.encode('latin-1')
            try:
                compile(source, filename, 'exec', dont_inherit=True)
                body = _mn_marker_ast.parse(source, filename).body
            except SyntaxError as error:
                return 'is not valid Python: ' + str(error.msg) + ' (line ' + str(error.lineno) + ')'
            first = body[0] if body else None
            if (isinstance(first, _mn_marker_ast.Expr) and isinstance(first.value, _mn_marker_ast.Constant)
                    and isinstance(first.value.value, str)):
                body = body[1:]
            # `pass` and `from __future__ import ...` change nothing a generated initialiser needs
            if all(isinstance(statement, _mn_marker_ast.Pass)
                   or (isinstance(statement, _mn_marker_ast.ImportFrom) and statement.module == '__future__'
                       and statement.level == 0)
                   for statement in body):
                return None
            return 'contains code'
        """, "micronaut-package-marker.py").cached(true).buildLiteral();
    // The driver snippets read their inputs from the context bindings, so one cached Source serves
    // every file: GraalPy parses a cached Source once per context instead of once per evaluation.
    private static final Source PROCESSOR_SOURCE = Source.newBuilder(PYTHON, getSource(), "micronaut-processor-driver.py").cached(true).buildLiteral();
    private static final Source CALL_EXTRACTION_SOURCE = Source.newBuilder(PYTHON, getCallExtractionSource(), "micronaut-call-extraction.py").cached(true).buildLiteral();
    private static final Source TRANSFORM_SOURCE = Source.newBuilder(PYTHON, getTransformSource(), "micronaut-transform-driver.py").cached(true).buildLiteral();

    /**
     * The run time strips a leading {@code io.} from every Java package when it derives the Python
     * module name, so {@code io.swagger.v3.oas.annotations} is imported as
     * {@code swagger.v3.oas.annotations}. Compile-time lookups therefore have to try the prefixed
     * name as well, for any library and not only {@code io.micronaut}.
     */
    private static final String JAVA_IO_PACKAGE_PREFIX = "io.";
    // the caches the modules of one compilation share: made afresh per transform and per parse, since
    // the class elements they hold belong to one javac task
    private static final Source TRANSFORM_CACHES_SOURCE = Source.newBuilder(PYTHON, "_mn_transform_caches = {}", "micronaut-transform-caches.py").cached(true).buildLiteral();
    private static final Source PROCESSOR_CACHES_SOURCE = Source.newBuilder(PYTHON, "_mn_processor_caches = {}", "micronaut-processor-caches.py").cached(true).buildLiteral();
    private static final String VISITOR_CONTEXT_MEMBER = "visitor_context";
    private static final Source TYPE_CHECKER_SOURCE = Source.newBuilder(PYTHON, """
        if type_check_enabled:
            from micronaut_typecheck import TypeChecker
            type_checker = TypeChecker(type_check_mode, list(type_check_annotations))
        else:
            type_checker = None
        if static_compile_enabled:
            from micronaut_static import StaticPlanner
            static_planner = StaticPlanner(static_compile_mode, list(static_compile_annotations), static_compile_strict)
        else:
            static_planner = None
        """, "micronaut-typecheck-init.py").cached(true).buildLiteral();
    private static final Source TYPE_CHECK_SOURCE = Source.newBuilder(PYTHON, """
        diagnostics = [] if type_checker is None else type_checker.check(visitor_context)
        java_instance_alias_types = [] if type_checker is None else sorted(type_checker._java_alias_types)
        """, "micronaut-typecheck-driver.py").cached(true).buildLiteral();
    private static final Source DELEGATION_SOURCE = Source.newBuilder(PYTHON, """
        from micronaut_static import apply_delegation
        delegated = apply_delegation(runtime_tree, list(delegation_targets))
        """, "micronaut-static-delegation-driver.py").cached(true).buildLiteral();
    private static final Source STATIC_PLAN_SOURCE = Source.newBuilder(PYTHON, """
        static_decisions = [] if static_planner is None else static_planner.plan(type_checker, visitor_context)
        static_bodies = [] if static_planner is None else list(static_planner.bodies)
        static_diagnostics = [] if static_planner is None else list(static_planner.diagnostics)
        static_scripts = [] if static_planner is None else list(static_planner.scripts)
        """, "micronaut-static-plan-driver.py").cached(true).buildLiteral();
    private final VirtualFileSystem fileSystem;
    private final Context context;
    private final Value runtimeAstCompiler;
    private PythonImportMappings importMappings;
    private List<Path> pytestRoots = List.of();
    // The globals the pytest assertion rewriting defines, once a compilation needs them. They stay through
    // resetCompilationState(), with the pytest each environment imported.
    private Set<String> pytestRewriteGlobals = Set.of();
    // The trees of the last transform(), kept so the model and the runtime bytecode come from them
    // without a second parse. They hold one AST per source until the next transform() or close().
    private final IdentityHashMap<TransformResult, TransformArtifacts> transformArtifacts = new IdentityHashMap<>();
    // The globals the parser itself defines; every other global is the state of a compilation, which
    // resetCompilationState() releases.
    private final Set<String> parserGlobals;

    public PythonAstParser() {
        this(PythonAstParser.class.getClassLoader());
    }

    PythonAstParser(ClassLoader classLoader) {
        this(classLoader, false);
    }

    PythonAstParser(ClassLoader classLoader, boolean incremental) {
        // Each parser owns its engine. A JVM-wide shared engine was tried to keep compiled code warm
        // across compilations, but an engine pins every context created on it until that context is
        // closed, and the optimizing runtime keeps compiled code per engine: the compile-time test
        // suite, which creates hundreds of parsers in one JVM, ran out of heap on GraalVM CE.
        ClassLoader effectiveClassLoader = classLoader != null ? classLoader : PythonAstParser.class.getClassLoader();
        this.importMappings = PythonImportMappings.load(effectiveClassLoader);
        long started = PipelineTimings.start();
        this.fileSystem = buildFileSystem();
        try {
            this.context = buildWithParserLoader(effectiveClassLoader, fileSystem, incremental);
        } catch (RuntimeException e) {
            closeFileSystem(fileSystem);
            throw e;
        }
        try {
            context.initialize(PYTHON);
            context.eval(COMPILE_RUNTIME_AST_SOURCE);
            Value bindings = context.getBindings(PYTHON);
            // Dependency application sources are not mounted in the processor's Python environment.
            bindings.putMember("callback_is_dependency_python_module", (Function<String, Boolean>) name -> {
                String resource = "META-INF/" + PythonAnnotationProcessor.APPLICATION_SRC_PATH + name.replace('.', '/');
                return effectiveClassLoader.getResource(resource + ".py") != null
                    || effectiveClassLoader.getResource(resource + "/__init__.py") != null;
            });
            runtimeAstCompiler = bindings.getMember("_mn_compile_runtime_ast");
            parserGlobals = Set.copyOf(bindings.getMemberKeys());
        } catch (RuntimeException e) {
            close();
            throw e;
        }
        PipelineTimings.stop(PipelineTimings.CONTEXT, started);
    }

    /**
     * The curated Python modules (facades) the sources may import, by default those of the
     * {@link io.micronaut.python.imports.PythonImportMapper mappers} the parser's class loader provides.
     *
     * @return The mappings
     */
    public PythonImportMappings importMappings() {
        return importMappings;
    }

    /**
     * Replaces the curated Python modules (facades) the sources may import.
     *
     * @param importMappings The mappings
     */
    public void importMappings(PythonImportMappings importMappings) {
        this.importMappings = importMappings;
    }

    /**
     * Sets the directories pytest is imported from to rewrite the {@code assert} statements of the
     * test modules in their runtime bytecode, none to leave them as they are (see
     * {@link PytestAssertionRewriting}).
     *
     * @param roots The directories pytest is installed in
     * @since 5.3.0
     */
    public void pytestRoots(List<Path> roots) {
        this.pytestRoots = List.copyOf(roots);
    }

    /**
     * The GraalPy context the processor sources run in; used by tests that execute Python-level unit tests.
     *
     * @return The context
     */
    Context context() {
        return context;
    }

    /**
     * Builds the file system of the parser with no context class loader on the calling thread. A file system that
     * extracts files registers a JVM shutdown hook to delete them, a thread created here that would otherwise
     * inherit the caller's context class loader, which during a compilation is the annotation processor loader,
     * and keep it, every processor class and their static caches reachable until the JVM exits;
     * {@link VirtualFileSystem#close()} deletes the files but leaves the hook.
     *
     * @return The file system
     */
    private static VirtualFileSystem buildFileSystem() {
        Thread thread = Thread.currentThread();
        ClassLoader previous = thread.getContextClassLoader();
        thread.setContextClassLoader(null);
        try {
            return VirtualFileSystem.newBuilder()
                .resourceDirectory(INJECT_RESOURCES)
                .resourceLoadingClass(PythonAstParser.class)
                .build();
        } finally {
            thread.setContextClassLoader(previous);
        }
    }

    /**
     * Builds the context with the parser's own loader as the context class loader. The first context of the JVM
     * initializes the polyglot runtime, which registers JVM-wide shutdown hooks on this thread, and during a
     * compilation the context class loader is the annotation processor loader of that compilation alone.
     *
     * @param classLoader The host class loader
     * @param fileSystem The file system of the parser
     * @param incremental Whether to tune the context for incremental processing
     * @return The context
     */
    private static Context buildWithParserLoader(ClassLoader classLoader, VirtualFileSystem fileSystem, boolean incremental) {
        Thread thread = Thread.currentThread();
        ClassLoader previous = thread.getContextClassLoader();
        thread.setContextClassLoader(PythonAstParser.class.getClassLoader());
        try {
            return buildTolerantly(classLoader, fileSystem, incremental);
        } finally {
            thread.setContextClassLoader(previous);
        }
    }

    private static void closeFileSystem(VirtualFileSystem fileSystem) {
        try {
            fileSystem.close();
        } catch (IOException e) {
            // only the extracted files are left behind, and the shutdown hook deletes them
        }
    }

    private static Context.Builder newContextBuilder(ClassLoader classLoader, VirtualFileSystem fileSystem) {
        // The settings GraalPyResources.contextBuilder(vfs) applied before it was deprecated
        Context.Builder builder = Context.newBuilder()
            .allowExperimentalOptions(false)
            .allowAllAccess(false)
            .allowCreateThread(true)
            .allowNativeAccess(true)
            .allowPolyglotAccess(PolyglotAccess.ALL)
            .apply(GraalPyResources.forVirtualFileSystem(fileSystem))
            .extendIO(IOAccess.NONE, io -> io.allowHostSocketAccess(true))
            // Future hardening should constrain host access to the required Micronaut API surface.
            .allowHostAccess(HostAccess.ALL)
            .hostClassLoader(classLoader)
            .allowHostClassLookup(name -> name.startsWith("io.micronaut"));
        String samplerOutput = System.getProperty(CPU_SAMPLER_PROPERTY);
        if (samplerOutput != null && !samplerOutput.isEmpty() && CpuSampler.AVAILABLE) {
            builder.option("cpusampler", "true")
                .option("cpusampler.Output", "histogram")
                .option("cpusampler.OutputFile", samplerOutput);
        }
        return builder;
    }

    /**
     * Builds the context, retrying without the optimizing-runtime tuning options if the runtime does
     * not recognise them.
     *
     * @param classLoader The host class loader, needed to rebuild from scratch
     * @param fileSystem  The file system of the parser
     * @param incremental Whether the tuning options were applied
     * @return The context
     */
    private static Context buildTolerantly(ClassLoader classLoader, VirtualFileSystem fileSystem, boolean incremental) {
        Context.Builder contextBuilder = newContextBuilder(classLoader, fileSystem);
        if (incremental) {
            // Incremental processing is a short-lived workload. Tune GraalPy for startup latency
            // and avoid paying for a core-count-based compiler thread pool.
            contextBuilder.allowExperimentalOptions(true)
                .option("engine.Mode", "latency")
                .option("engine.CompilerThreads", "1");
        }
        // Both of those options exist only on the optimizing Truffle runtime. On the fallback
        // runtime - any JVM without JVMCI, which includes stock OpenJDK and a GraalVM CE not started
        // with -XX:+EnableJVMCI - build() throws IllegalArgumentException and Pyronaut cannot compile
        // Python at all. Tuning is not worth failing the build over, so fall back without them.
        try {
            return contextBuilder.build();
        } catch (IllegalArgumentException e) {
            if (!incremental) {
                throw e;
            }
            return newContextBuilder(classLoader, fileSystem).build();
        }
    }

    /**
     * Checks whether the given package {@code __init__.py} only marks its directory as a package:
     * it holds no statement other than an optional docstring, {@code pass} and {@code from __future__}
     * imports (blank lines and comments aside). The compiler generates the initialiser of every package
     * itself, so such a file has nothing to add (its docstring is discarded).
     *
     * <p>The file is decoded by Python, honouring a coding declaration, and compiled without being run,
     * so an unknown or misplaced {@code __future__} feature is a syntax error.</p>
     *
     * @param source The bytes of the initialiser
     * @param fileName The name of the initialiser reported by a syntax error
     * @return {@code null} when the initialiser only marks its package, otherwise why it does not
     * ({@code "contains code"} or {@code "is not valid Python: ..."})
     */
    @Nullable String packageMarkerProblem(byte[] source, String fileName) {
        Value problem = context.getBindings(PYTHON).getMember("_mn_package_marker_problem");
        if (problem == null) {
            context.eval(PACKAGE_MARKER_SOURCE);
            problem = context.getBindings(PYTHON).getMember("_mn_package_marker_problem");
        }
        Value result = problem.execute(new String(source, StandardCharsets.ISO_8859_1), fileName);
        return result.isNull() ? null : result.asString();
    }

    PythonBytecodeCompiler bytecodeCompiler() {
        return new PythonBytecodeCompiler(context);
    }

    public PythonEnvironment parse(@Language("python") String sources) {
        return parse(sources, "");
    }

    public PythonEnvironment parse(@Language("python") String sources, String packageName) {
        return parse(sources, packageName, null);
    }

    public PythonEnvironment parse(@Language("python") String sources, String packageName, VisitorContext visitorContext) {
        return requireNoErrors(parse(sources, null, packageName, visitorContext));
    }

    /**
     * The environment, once it is known to carry no error: the convenience entry points fail on the first problem
     * a source has, as the processor did before it reported every problem as a {@link PythonDiagnostic}.
     * {@link #parseTransformed(List, List, VisitorContext)} hands the diagnostics to its caller instead, which
     * renders them with an excerpt of their sources.
     */
    private static PythonEnvironment requireNoErrors(PythonEnvironment environment) {
        List<PythonDiagnostic> errors = environment.diagnostics().stream()
            .filter(diagnostic -> diagnostic.kind() == PythonDiagnostic.Kind.ERROR)
            .toList();
        if (!errors.isEmpty()) {
            environment.close();
            throw new IllegalArgumentException(errors.stream()
                .map(PythonDiagnostics::render)
                .collect(java.util.stream.Collectors.joining(System.lineSeparator())));
        }
        return environment;
    }

    private PythonEnvironment parse(CharSequence sources, @Nullable Value tree, String packageName, VisitorContext visitorContext) {
        context.eval(PROCESSOR_CACHES_SOURCE);
        Map<String, DecoratorDef> decorators = new LinkedHashMap<>();
        Map<String, ClassDef> classes = new LinkedHashMap<>();
        Map<String, ScriptDef> scripts = new LinkedHashMap<>();
        Set<String> moduleClassNames = new LinkedHashSet<>();

        Value bindings = context.getBindings(PYTHON);
        bindings.putMember("callback", (Function<Object, Object>) o -> {
            if (o instanceof ClassDef classDef) {
                String qualifiedName = resolveQualifiedName(packageName, classDef);
                classes.put(qualifiedName, classDef);
                addModuleClassName(moduleClassNames, classDef);
            } else if (o instanceof ScriptDef script) {
                ScriptDef scriptDef = withModuleClassNames(script, moduleClassNames, script.name(), visitorContext);
                String qualifiedName = resolveScriptQualifiedName(packageName, scriptDef);
                scripts.put(qualifiedName, scriptDef);
            } else if (o instanceof DecoratorDef decoratorDef) {
                decorators.put(decoratorDef.annotationName(), decoratorDef);
            }
            return o;
        });
        initializeTypeChecker(null, null);
        List<PythonDiagnostic> diagnostics = evaluateProcessor(bindings, sources, tree, packageName != null ? packageName : "", "Unknown", "Unknown", "", visitorContext);
        return new PythonEnvironment(
            classes,
            scripts,
            decorators,
            Map.of(),
            diagnostics,
            context
        );
    }

    /**
     * Runs the processor over one source. The processor visits the tree the transformer produced
     * when there is one, so every definition keeps the position it has in the original source; the
     * source text is still bound because the positions of the tree refer to it.
     *
     * @return The problems the processor found in the source
     */
    @SuppressWarnings("unchecked")
    private List<PythonDiagnostic> evaluateProcessor(Value bindings,
                                                     CharSequence sources,
                                                     @Nullable Value tree,
                                                     String packageName,
                                                     String fileName,
                                                     String sourcePath,
                                                     String srcRoot,
                                                     VisitorContext visitorContext) {
        bindings.putMember("src", sources);
        bindings.putMember("has_parsed_tree", tree != null);
        bindings.putMember("parsed_tree", tree != null ? tree : "");
        bindings.putMember("package_name", packageName);
        bindings.putMember(VISITOR_CONTEXT_MEMBER, visitorContext);
        bindings.putMember("file_name", fileName);
        bindings.putMember("source_path", sourcePath);
        bindings.putMember("src_root", srcRoot);
        context.eval(PROCESSOR_SOURCE);
        Value diagnostics = bindings.getMember("diagnostics");
        return diagnostics == null ? List.of() : List.copyOf(diagnostics.as(List.class));
    }

    /**
     * The path a source is reported under: its path, or its name when it has none.
     *
     * @param source The source
     * @return The path
     */
    static String sourcePathOf(Source source) {
        if (source.getPath() != null) {
            return source.getPath();
        }
        String name = source.getName();
        return name == null || name.isBlank() ? "Unnamed" : name;
    }

    private static @NotNull String resolveQualifiedName(String packageName, ClassDef classDef) {
        return javaTypeName(packageName, classDef.name());
    }

    private static @NotNull String resolveScriptQualifiedName(String packageName, ScriptDef scriptDef) {
        // PythonEnvironment.scripts() is keyed by the script name (app.other_routes.py); only the
        // duplicate check of the generated types in parse(List, List, VisitorContext) uses the module's Java name
        return javaTypeName(packageName, scriptDef.name());
    }

    private static void addModuleClassName(Set<String> moduleClassNames, ClassDef classDef) {
        // a nested class is named Outer$Inner and never takes the Java name of its module
        if (!classDef.name().contains("$")) {
            moduleClassNames.add(classDef.name());
        }
    }

    /**
     * Attach the top-level classes of the module's source, which the processor reports before the
     * module, so the module's Java class is named consistently (see {@link ScriptDef#toJavaClassName(String, java.util.Collection)}).
     * A module defining a class named like it ({@code widget.py} defining {@code Widget}) is generated as
     * {@code WidgetModule}, which must not be taken by another class of the module as well.
     */
    private static ScriptDef withModuleClassNames(ScriptDef script, Set<String> moduleClassNames, String source, VisitorContext visitorContext) {
        ScriptDef scriptDef = script.withModuleClassNames(List.copyOf(moduleClassNames));
        String clashingClass = scriptDef.clashingClassName();
        if (clashingClass == null) {
            return scriptDef;
        }
        String javaName = javaTypeName(scriptDef.packageName(), scriptDef.javaSimpleName());
        if (moduleClassNames.contains(scriptDef.javaSimpleName())) {
            throw new ProcessingException(
                null,
                "Python module [" + source + "] defines the classes [" + clashingClass + "] and [" + scriptDef.javaSimpleName() + "]: "
                    + "a module defining a class named like it is generated as the Java class [" + javaName + "] so that the two "
                    + "Java names differ, but that name is taken by the class [" + scriptDef.javaSimpleName() + "] as well; "
                    + "rename one of the classes or the module"
            );
        }
        if (visitorContext != null) {
            visitorContext.info("Python module [" + source + "] is generated as the Java class [" + javaName
                + "] because it defines the class [" + clashingClass + "]", null);
        }
        return scriptDef;
    }

    /**
     * The name of the Java type generated for a Python definition; unlike {@code packageName + "." + name}
     * a definition of the root package is not prefixed with a dot.
     */
    private static @NotNull String javaTypeName(String packageName, String simpleName) {
        return StringUtils.isEmpty(packageName) ? simpleName : packageName + "." + simpleName;
    }

    /**
     * Parse the given sources located within the given source directory.
     *
     * @param sources The sources
     * @param srcDir  The source directory
     * @return The parsed environment
     */
    public PythonEnvironment parse(List<Source> sources, String srcDir) {
        return parse(sources, List.of(srcDir), null);
    }

    /**
     * Parse the given sources located within the given source directory.
     *
     * @param sources The sources
     * @param srcDirs  The source directories
     * @param visitorContext The visitor context for constant resolution
     * @return The parsed environment
     * @throws IllegalArgumentException When a source has an error, which the message renders
     */
    public PythonEnvironment parse(List<Source> sources, List<String> srcDirs, VisitorContext visitorContext) {
        return parseModel(sources, srcDirs, visitorContext).environment();
    }

    /**
     * Parse the given sources located within the given source directories, and report the source each generated
     * Java type is built from.
     *
     * @param sources The sources
     * @param srcDirs  The source directories
     * @param visitorContext The visitor context for constant resolution
     * @return The parsed environment and the sources of its generated types
     * @throws IllegalArgumentException When a source has an error, which the message renders
     */
    ParsedModel parseModel(List<Source> sources, List<String> srcDirs, VisitorContext visitorContext) {
        initializeTypeChecker(null, null);
        ParsedModel model = parseSources(sources.stream().map(source -> new ParsedSource(source, null)).toList(), srcDirs, visitorContext);
        requireNoErrors(model.environment());
        return model;
    }

    /**
     * Parse the transformed sources located within the given source directories. The processor
     * visits the trees produced by {@link #transform(VisitorContext, List, Source...)}, so the
     * definitions of the environment carry the positions they have in the original sources.
     *
     * @param transformed    The transformed sources, as returned by this parser
     * @param srcDirs        The source directories
     * @param visitorContext The visitor context for constant resolution
     * @return The parsed environment; the problems of the sources are its {@link PythonEnvironment#diagnostics()},
     * which the caller reports (the processor renders each with an excerpt of its source and fails on an error)
     * @since 5.3.0
     */
    public PythonEnvironment parseTransformed(List<TransformResult> transformed, List<String> srcDirs, VisitorContext visitorContext) {
        return parseTransformed(transformed, srcDirs, visitorContext, TypeCheckConfiguration.OFF);
    }

    /**
     * Parse the transformed sources located within the given source directories, collecting the
     * definitions for the type checker as configured. The check itself runs once every source is
     * modelled, see {@link #typeCheck(VisitorContext)}.
     *
     * @param transformed    The transformed sources, as returned by this parser
     * @param srcDirs        The source directories
     * @param visitorContext The visitor context for constant resolution
     * @param typeCheck      The type checking requested for the compilation
     * @return The parsed environment
     * @since 5.3.0
     */
    public PythonEnvironment parseTransformed(List<TransformResult> transformed,
                                              List<String> srcDirs,
                                              VisitorContext visitorContext,
                                              TypeCheckConfiguration typeCheck) {
        return parseTransformed(transformed, srcDirs, visitorContext, typeCheck, StaticCompilationConfiguration.OFF);
    }

    /**
     * Parse the transformed sources located within the given source directories, collecting the
     * definitions for the type checker and the static compilation planner as configured. The check
     * runs once every source is modelled, see {@link #typeCheck(VisitorContext)}, and the plan after
     * it, see {@link #staticPlan(VisitorContext)}.
     *
     * @param transformed       The transformed sources, as returned by this parser
     * @param srcDirs           The source directories
     * @param visitorContext    The visitor context for constant resolution
     * @param typeCheck         The type checking requested for the compilation
     * @param staticCompilation The static compilation requested for the compilation
     * @return The parsed environment
     * @since 5.3.0
     */
    public PythonEnvironment parseTransformed(List<TransformResult> transformed,
                                              List<String> srcDirs,
                                              VisitorContext visitorContext,
                                              TypeCheckConfiguration typeCheck,
                                              StaticCompilationConfiguration staticCompilation) {
        return parseTransformedModel(transformed, srcDirs, visitorContext, typeCheck, staticCompilation).environment();
    }

    /**
     * Parse the transformed sources as {@link #parseTransformed(List, List, VisitorContext, TypeCheckConfiguration, StaticCompilationConfiguration)}
     * does, and report the source each generated Java type is built from.
     *
     * @param transformed       The transformed sources, as returned by this parser
     * @param srcDirs           The source directories
     * @param visitorContext    The visitor context for constant resolution
     * @param typeCheck         The type checking requested for the compilation
     * @param staticCompilation The static compilation requested for the compilation
     * @return The parsed environment and the sources of its generated types
     */
    ParsedModel parseTransformedModel(List<TransformResult> transformed,
                                      List<String> srcDirs,
                                      VisitorContext visitorContext,
                                      TypeCheckConfiguration typeCheck,
                                      StaticCompilationConfiguration staticCompilation) {
        long started = PipelineTimings.start();
        try {
            return parseTransformedTimed(transformed, srcDirs, visitorContext, typeCheck, staticCompilation);
        } finally {
            PipelineTimings.stop(PipelineTimings.PARSE, started);
        }
    }

    private ParsedModel parseTransformedTimed(List<TransformResult> transformed,
                                                    List<String> srcDirs,
                                                    VisitorContext visitorContext,
                                                    TypeCheckConfiguration typeCheck,
                                                    StaticCompilationConfiguration staticCompilation) {
        List<ParsedSource> sources = new ArrayList<>(transformed.size());
        List<Source> originals = new ArrayList<>(transformed.size());
        for (TransformResult result : transformed) {
            sources.add(new ParsedSource(result.originalSource(), artifacts(result).tree()));
            originals.add(result.originalSource());
        }
        // the planner decides over the checker's records, so compiling anything needs the checker
        boolean planning = staticCompilation.isEnabledFor(originals);
        boolean checking = planning || typeCheck.isEnabledFor(originals);
        initializeTypeChecker(checking ? typeCheck : null, planning ? staticCompilation : null);
        return parseSources(sources, srcDirs, visitorContext);
    }

    /**
     * Creates the type checker the processor hands its definitions to and the planner deciding over
     * them, or removes them when nothing is checked or compiled so such a compilation costs nothing.
     */
    private void initializeTypeChecker(@Nullable TypeCheckConfiguration typeCheck, @Nullable StaticCompilationConfiguration staticCompilation) {
        Value bindings = context.getBindings(PYTHON);
        bindings.putMember("type_check_enabled", typeCheck != null);
        bindings.putMember("type_check_mode", typeCheck != null ? typeCheck.mode().optionValue() : "off");
        bindings.putMember("type_check_annotations", typeCheck != null ? typeCheck.annotationNames().toArray(String[]::new) : new String[0]);
        bindings.putMember("static_compile_enabled", staticCompilation != null);
        bindings.putMember("static_compile_mode", staticCompilation != null ? staticCompilation.mode().optionValue() : "off");
        bindings.putMember("static_compile_strict", staticCompilation != null && staticCompilation.strict());
        bindings.putMember("static_compile_annotations", staticCompilation != null ? staticCompilation.annotationNames().toArray(String[]::new) : new String[0]);
        context.eval(TYPE_CHECKER_SOURCE);
    }

    /**
     * Runs the type checker over the definitions collected by the last
     * {@link #parseTransformed(List, List, VisitorContext, TypeCheckConfiguration)}, once every
     * source of the compilation is modelled and its classes are registered with the given context.
     *
     * @param visitorContext The visitor context resolving the Java and Python classes of the compilation
     * @return The problems found, at the severity of the scope they were found in
     * @since 5.3.0
     */
    @SuppressWarnings("unchecked")
    public List<PythonDiagnostic> typeCheck(VisitorContext visitorContext) {
        Value bindings = context.getBindings(PYTHON);
        Value checker = bindings.getMember("type_checker");
        if (checker == null || checker.isNull()) {
            return List.of();
        }
        bindings.putMember(VISITOR_CONTEXT_MEMBER, visitorContext);
        long started = PipelineTimings.start();
        context.eval(TYPE_CHECK_SOURCE);
        PipelineTimings.stop(PipelineTimings.TYPE_CHECK, started);
        Value diagnostics = bindings.getMember("diagnostics");
        return diagnostics == null ? List.of() : List.copyOf(diagnostics.as(List.class));
    }

    /**
     * Runs the static compilation planner over the definitions collected by the last
     * {@link #parseTransformed(List, List, VisitorContext, TypeCheckConfiguration, StaticCompilationConfiguration)},
     * after {@link #typeCheck(VisitorContext)}, whose inference the planner decides on.
     *
     * @param visitorContext The visitor context resolving the Java and Python classes of the compilation
     * @return The plan: one decision per function, and the diagnostics for explicit switches not honoured
     * @since 5.3.0
     */
    @SuppressWarnings("unchecked")
    public StaticCompilationPlan staticPlan(VisitorContext visitorContext) {
        Value bindings = context.getBindings(PYTHON);
        Value planner = bindings.getMember("static_planner");
        if (planner == null || planner.isNull()) {
            return StaticCompilationPlan.EMPTY;
        }
        bindings.putMember(VISITOR_CONTEXT_MEMBER, visitorContext);
        long started = PipelineTimings.start();
        context.eval(STATIC_PLAN_SOURCE);
        PipelineTimings.stop(PipelineTimings.PLAN, started);
        Value decisions = bindings.getMember("static_decisions");
        Value bodies = bindings.getMember("static_bodies");
        Value diagnostics = bindings.getMember("static_diagnostics");
        return new StaticCompilationPlan(
            decisions == null ? List.of() : List.copyOf(decisions.as(List.class)),
            bodies == null ? Map.of() : StaticCompilationPlan.byKey(List.copyOf(bodies.as(List.class))),
            diagnostics == null ? List.of() : List.copyOf(diagnostics.as(List.class))
        );
    }

    /**
     * The scripts the static plan adds: a module without a generated class of its own gets one for
     * the plain functions it compiles into static methods. Valid after {@link #staticPlan(VisitorContext)}.
     *
     * @return The script definitions, in module order
     */
    public List<ScriptDef> staticScripts() {
        Value bindings = context.getBindings(PYTHON);
        Value planner = bindings.getMember("static_planner");
        if (planner == null || planner.isNull()) {
            return List.of();
        }
        Value scripts = bindings.getMember("static_scripts");
        if (scripts == null || scripts.isNull()) {
            return List.of();
        }
        List<ScriptDef> result = new ArrayList<>();
        for (long i = 0; i < scripts.getArraySize(); i++) {
            result.add(scripts.getArrayElement(i).as(ScriptDef.class));
        }
        return result;
    }

    /** The Java receiver types whose aliases the checker accepted, including deeper call chains. */
    @SuppressWarnings("unchecked")
    List<String> javaInstanceAliasTypes() {
        Value bindings = context.getBindings(PYTHON);
        Value checker = bindings.getMember("type_checker");
        Value types = bindings.getMember("java_instance_alias_types");
        return checker == null || checker.isNull() || types == null ? List.of() : List.copyOf(types.as(List.class));
    }

    private TransformArtifacts artifacts(TransformResult transformResult) {
        TransformArtifacts artifacts = transformArtifacts.get(transformResult);
        if (artifacts == null) {
            throw new IllegalArgumentException("Unknown Python transform result");
        }
        return artifacts;
    }

    private ParsedModel parseSources(List<ParsedSource> sources, List<String> srcDirs, VisitorContext visitorContext) {
        context.eval(PROCESSOR_CACHES_SOURCE);
        Map<String, DecoratorDef> decorators = new LinkedHashMap<>();
        Map<String, ClassDef> classes = new LinkedHashMap<>();
        Map<String, ScriptDef> scripts = new LinkedHashMap<>();

        // Every top-level class and every script generates a Java class, so two definitions of one
        // Java type name in different sources would silently overwrite each other; they are keyed by
        // that name here and resolved once all sources are parsed (see resolveDefinition)
        Map<String, List<Definition>> definitions = new LinkedHashMap<>();
        List<PythonDiagnostic> diagnostics = new ArrayList<>();
        String[] currentSource = new String[1];
        Set<String> moduleClassNames = new LinkedHashSet<>();
        Value bindings = context.getBindings(PYTHON);
        bindings.putMember("callback", (Function<Object, Object>) o -> {
            if (o instanceof ClassDef classDef) {
                String typeName = javaTypeName(classDef.packageName(), classDef.name());
                definitions.computeIfAbsent(typeName, k -> new ArrayList<>()).add(new Definition(currentSource[0], classDef));
                addModuleClassName(moduleClassNames, classDef);
            } else if (o instanceof ScriptDef script) {
                ScriptDef scriptDef = withModuleClassNames(script, moduleClassNames, currentSource[0], visitorContext);
                String typeName = javaTypeName(scriptDef.packageName(), scriptDef.javaSimpleName());
                definitions.computeIfAbsent(typeName, k -> new ArrayList<>()).add(new Definition(currentSource[0], scriptDef));
            } else if (o instanceof DecoratorDef decoratorDef) {
                decorators.put(decoratorDef.annotationName(), decoratorDef);
            }
            return o;
        });

        for (ParsedSource parsedSource : sources) {
            Source source = parsedSource.source();
            String path = source.getPath();
            currentSource[0] = path != null ? path : source.getName();
            boolean processed = false;
            if (path == null) {
                for (String srcDir : srcDirs) {
                    moduleClassNames.clear();
                    String packageName = getPackageNameOfSource(srcDir, source);
                    String fileName = source.getName();
                    String effectiveName = fileName == null || fileName.isBlank() ? "Unnamed" : fileName;
                    diagnostics.addAll(evaluateProcessor(bindings, source.getCharacters(), parsedSource.tree(), packageName, effectiveName, effectiveName, srcDir, visitorContext));
                    processed = true;
                }
            } else {
                // a source belongs to one root, so it is modelled once, in the package that root gives it
                String srcDir = sourceDirOf(srcDirs, path);
                if (srcDir != null) {
                    moduleClassNames.clear();
                    String packageName = getPackageNameOfSource(srcDir, source);
                    diagnostics.addAll(evaluateProcessor(bindings, source.getCharacters(), parsedSource.tree(), packageName, source.getName(), path, srcDir, visitorContext));
                    processed = true;
                }
            }
            if (!processed) {
                // Never skip a source quietly: its classes would be missing from the compiled application
                throw new ProcessingException(
                    null,
                    "Python source [" + currentSource[0] + "] is not located in any of the Python source directories " + srcDirs + " and cannot be processed"
                );
            }
        }
        Map<String, List<String>> shadowedTypes = new LinkedHashMap<>();
        // the source each generated Java type is built from, which incremental compilation records as its owner
        Map<String, String> typeSources = new LinkedHashMap<>();
        definitions.forEach((typeName, candidates) -> {
            String winningSource = resolveDefinition(typeName, candidates, decorators, visitorContext).source();
            for (Definition candidate : candidates) {
                if (!candidate.source().equals(winningSource)) {
                    if (candidate.element() instanceof ClassDef classDef) {
                        // the package initializer imports the winner only, so the runtime resolves the same definition
                        shadowedTypes.computeIfAbsent(candidate.source(), k -> new ArrayList<>()).add(classDef.name());
                    }
                } else if (candidate.element() instanceof ClassDef classDef) {
                    classes.put(resolveQualifiedName(classDef.packageName(), classDef), classDef);
                    typeSources.put(typeName, winningSource);
                } else if (candidate.element() instanceof ScriptDef scriptDef) {
                    scripts.put(resolveScriptQualifiedName(scriptDef.packageName(), scriptDef), scriptDef);
                    if (generatesClass(scriptDef)) {
                        typeSources.put(typeName, winningSource);
                    }
                }
            }
        });
        return new ParsedModel(
            new PythonEnvironment(classes, scripts, decorators, shadowedTypes, diagnostics, context),
            typeSources
        );
    }

    /**
     * Whether a module generates a Java class of its own: it has script functions, typed script attributes or
     * module annotations, as {@link PythonEnvironment#scripts()} keeps it.
     */
    private static boolean generatesClass(ScriptDef script) {
        return !script.functions().isEmpty()
            || !script.attributes().isEmpty()
            || !script.decorators().isEmpty();
    }

    /**
     * Pick the source a generated Java type is built from. Only a definition that yields a bean,
     * an introspection or another generated member (a class carrying Java annotations, a module with
     * functions or decorators) conflicts with another such definition of the same name; a plain
     * module-private class ({@code Helper}, {@code Config}) may be defined in several modules of a
     * package, in which case the annotated definition, or else the last one, provides the Java stub.
     */
    private static Definition resolveDefinition(String typeName, List<Definition> candidates, Map<String, DecoratorDef> decorators, VisitorContext visitorContext) {
        Definition winner = candidates.get(0);
        if (candidates.size() == 1) {
            return winner;
        }
        boolean winnerSignificant = winner.isSignificant(decorators, visitorContext);
        for (Definition candidate : candidates.subList(1, candidates.size())) {
            boolean significant = candidate.isSignificant(decorators, visitorContext);
            if (winner.conflictsWith(winnerSignificant, candidate, significant)) {
                throw new ProcessingException(
                    null,
                    "Duplicate Python type [" + typeName + "] defined in [" + candidate.source() + "] and [" + winner.source() + "]: "
                        + "an annotated top-level class or a module with functions generates a Java class named after it, so the two "
                        + "definitions would overwrite each other; rename one of them or move it to another package"
                );
            }
            boolean replace = significant || !winnerSignificant;
            if (!winner.source().equals(candidate.source())) {
                visitorContext.info("Python type [" + typeName + "] is defined in [" + winner.source() + "] and [" + candidate.source()
                    + "]; the generated Java type follows [" + (replace ? candidate : winner).source() + "]", null);
            }
            if (replace) {
                winner = candidate;
                winnerSignificant = significant;
            }
        }
        return winner;
    }

    static boolean isWithinSourceDir(String srcDir, String path) {
        if (srcDir == null || path == null) {
            return false;
        }
        // a whole directory: /proj/py does not contain /proj/py2/a.py
        String normalizedSrcDir = normalizePath(srcDir);
        if (!normalizedSrcDir.endsWith("/")) {
            normalizedSrcDir += "/";
        }
        String normalizedPath = normalizePath(path);
        return normalizedPath.startsWith(normalizedSrcDir) || normalizedPath.startsWith("/private" + normalizedSrcDir);
    }

    /**
     * Whether a directory met while walking a source directory is another of the source directories,
     * nested in it: that one owns its sources, so they are found once, when it is walked.
     *
     * @param srcDirs The source directories
     * @param walked The source directory being walked
     * @param directory The directory met
     * @return Whether the directory is another source directory
     */
    static boolean isNestedSourceDir(String[] srcDirs, java.nio.file.Path walked, java.nio.file.Path directory) {
        java.nio.file.Path normalized = directory.toAbsolutePath().normalize();
        if (normalized.equals(walked.toAbsolutePath().normalize())) {
            return false;
        }
        for (String srcDir : srcDirs) {
            if (java.nio.file.Path.of(srcDir).toAbsolutePath().normalize().equals(normalized)) {
                return true;
            }
        }
        return false;
    }

    /**
     * The source directory a source belongs to: the innermost of those that contain it, so a root
     * nested in another one gives its sources their package, and a source is never taken for one of
     * two roots at once.
     *
     * @param srcDirs The source directories
     * @param path The path of the source
     * @return The directory, or {@code null} when none contains the source
     */
    static @Nullable String sourceDirOf(Collection<String> srcDirs, String path) {
        String innermost = null;
        for (String srcDir : srcDirs) {
            if (isWithinSourceDir(srcDir, path) && (innermost == null || normalizePath(srcDir).length() > normalizePath(innermost).length())) {
                innermost = srcDir;
            }
        }
        return innermost;
    }

    private static String normalizePath(String path) {
        if (path == null) {
            return null;
        }
        String normalized = path.replace('\\', '/');
        return normalized.length() > 2 && normalized.charAt(0) == '/' && Character.isLetter(normalized.charAt(1)) && normalized.charAt(2) == ':'
            ? normalized.substring(1)
            : normalized;
    }

    private static String sourceRootOf(List<String> srcDirs, Source source) {
        String path = source.getPath();
        if (path != null) {
            String srcDir = sourceDirOf(srcDirs, path);
            if (srcDir != null) {
                return srcDir;
            }
        }
        return "";
    }

    public static String getPackageNameOfSource(String srcDir, Source source) {
        String path = normalizePath(source.getPath());
        srcDir = normalizePath(srcDir);
        String packageName = "python";
        if (StringUtils.isNotEmpty(srcDir) && StringUtils.isNotEmpty(path)) {
            int i = path.indexOf(srcDir);
            if (i > -1) {
                packageName = path.substring(i + srcDir.length() + 1);
            }

            if (packageName.indexOf('/') > -1) {
                String fileName = "/" + source.getName();
                if (packageName.endsWith(fileName)) {
                    packageName = packageName.substring(0, packageName.length() - fileName.length());
                } else if (packageName.endsWith(".py")) {
                    // the path of a source read from a URL is percent-encoded (%C3%A9clair.py for a file named eclair.py with an accented e),
                    // so its last segment is the file even when it differs from the decoded source name
                    packageName = packageName.substring(0, packageName.lastIndexOf('/'));
                }
                packageName = packageName.replace('/', '.');
            } else {
                return "python";
            }
        }
        return packageName;
    }

    public TransformResult transform(VisitorContext visitorContext, @Language("python") String sources) {
        Source pythonSource = Source.create(PYTHON, sources);
        return transform(visitorContext, pythonSource).get(0);
    }

    /**
     * Extracts call expressions from source without evaluating user code.
     *
     * @param source the Python source
     * @return discovered calls
     */
    /**
     * Extracts call metadata from Python source without executing it.
     * @param source Python source
     * @return discovered calls
     */
    public List<PythonCall> extractCalls(Source source) {
        List<PythonCall> calls = new ArrayList<>();
        Value bindings = context.getBindings(PYTHON);
        bindings.putMember("build_call_callback", (Function<Object, Object>) value -> {
            if (value instanceof PythonCall call) {
                calls.add(call);
            }
            return value;
        });
        bindings.putMember("src", source.getCharacters());
        context.eval(CALL_EXTRACTION_SOURCE);
        return calls;
    }

    private static boolean isJavaIoPackage(String name) {
        return name.startsWith(JAVA_IO_PACKAGE_PREFIX);
    }

    public @NotNull List<TransformResult> transform(VisitorContext visitorContext, Source... pythonSource) {
        return transform(visitorContext, List.of(), pythonSource);
    }

    /**
     * Transforms the given sources located within the given source directories. A source of a source
     * directory is transformed with its package known, so the transformer can resolve the imports of
     * sibling modules of that directory; a module found in one of the directories is a Python module,
     * never a Java import that has to resolve on the compile classpath.
     *
     * @param visitorContext The visitor context
     * @param srcDirs The source directories
     * @param pythonSource The sources
     * @return The transformed sources, in the order of the sources
     */
    public @NotNull List<TransformResult> transform(VisitorContext visitorContext, List<String> srcDirs, Source... pythonSource) {
        transformArtifacts.clear();
        Value bindings = context.getBindings(PYTHON);
        context.eval(TRANSFORM_CACHES_SOURCE);
        bindings.putMember("python_source_dirs", srcDirs.toArray(String[]::new));
        Map<String, ClassElement> classElementCache = new LinkedHashMap<>();
        Set<String> missingClassElements = new java.util.HashSet<>();
        Map<String, Object[]> packageClassElementsCache = new LinkedHashMap<>();
        bindings.putMember("callback_get_class_element", (Function<String, Object>) name -> {
            // Transform package names back from "micronaut." to "io.micronaut." for Java lookups
            name = normalizeKeywordSafePackageName(name);
            String javaName = name.startsWith("micronaut.") ? "io." + name : name;
            ClassElement cachedClassElement = classElementCache.get(javaName);
            if (cachedClassElement != null) {
                return cachedClassElement;
            }
            if (missingClassElements.contains(javaName)) {
                return null;
            }
            var classElement = visitorContext.getClassElement(javaName);
            if (classElement.isEmpty() && !javaName.equals(name)) {
                // a class generated from a Python source of a package under micronaut.* carries no io. prefix
                classElement = visitorContext.getClassElement(name).filter(PythonJavaTypes::isPythonClass);
            }
            if (classElement.isEmpty() && !isJavaIoPackage(javaName)) {
                // The run time strips a leading "io." from every Java package, not just io.micronaut,
                // so an import written the way the run time names it -- swagger.v3.oas.annotations for
                // io.swagger.v3.oas.annotations -- has to resolve here too.
                classElement = visitorContext.getClassElement(JAVA_IO_PACKAGE_PREFIX + javaName);
            }
            if (classElement.isPresent()) {
                classElementCache.put(javaName, classElement.get());
                return classElement.get();
            }
            missingClassElements.add(javaName);
            return null;
        });
        bindings.putMember("callback_get_class_elements", (Function<String, Object[]>) packageName -> {
            // Transform package names back from "micronaut." to "io.micronaut." for Java lookups
            packageName = normalizeKeywordSafePackageName(packageName);
            String javaPackageName = packageName.startsWith("micronaut.") ? "io." + packageName : packageName;
            return packageClassElementsCache.computeIfAbsent(
                javaPackageName,
                name -> {
                    Object[] elements = visitorContext.getClassElements(name, "*");
                    if ((elements == null || elements.length == 0) && !isJavaIoPackage(name)) {
                        // As above: io.swagger.v3.oas.annotations is imported as swagger.v3.oas.annotations.
                        elements = visitorContext.getClassElements(JAVA_IO_PACKAGE_PREFIX + name, "*");
                    }
                    return elements;
                }
            );
        });
        PythonImportMappings mappings = importMappings;
        PythonImportMappings.Resolver facadeResolver = mappings.isEmpty() ? null : mappings.resolver(new VisitorContextClassIndex(visitorContext));
        bindings.putMember("facade_module_names", mappings.modules().toArray(String[]::new));
        bindings.putMember("callback_get_facade", (Function<String, Object>) name -> {
            if (facadeResolver == null) {
                return null;
            }
            try {
                return facadeResolver.resolve(name).orElse(null);
            } catch (PythonImportMappingException e) {
                return e.getMessage();
            }
        });
        boolean rewriteAsserts = !pytestRoots.isEmpty();
        if (rewriteAsserts) {
            if (pytestRewriteGlobals.isEmpty()) {
                Set<String> before = Set.copyOf(bindings.getMemberKeys());
                context.eval(PytestAssertionRewriting.SOURCE);
                Set<String> defined = new HashSet<>(bindings.getMemberKeys());
                defined.removeAll(before);
                pytestRewriteGlobals = Set.copyOf(defined);
            }
            bindings.putMember("pytest_roots", pytestRoots.stream().map(Path::toString).toArray(String[]::new));
            bindings.putMember("pytest_environment", PytestAssertionRewriting.environment(pytestRoots));
            bindings.putMember("callback_read_pytest_source", PytestAssertionRewriting.reader(pytestRoots));
        }
        List<TransformResult> results = new ArrayList<>();
        for (Source source : pythonSource) {
            bindings.putMember("pytest_rewrite", rewriteAsserts && PytestAssertionRewriting.isTestModule(source));
            bindings.putMember("src", source.getCharacters());
            bindings.putMember("source_path", sourcePathOf(source));
            String sourceRoot = sourceRootOf(srcDirs, source);
            bindings.putMember("source_root", sourceRoot);
            bindings.putMember("package_name", sourceRoot.isEmpty() ? "" : getPackageNameOfSource(sourceRoot, source));

            Value result;
            long started = PipelineTimings.start();
            try {
                result = context.eval(TRANSFORM_SOURCE);
            } catch (Exception e) {
                StringWriter stack = new StringWriter();
                try (PrintWriter writer = new PrintWriter(stack)) {
                    e.printStackTrace(writer);
                }
                throw new ProcessingException(null, "Error processing Python source [" + source.getName() + "]: " + e.getMessage() + System.lineSeparator() + stack, e);
            } finally {
                PipelineTimings.stop(PipelineTimings.TRANSFORM, started);
            }
            Map map = result.as(Map.class);
            // The transformed source is only read by tests and error reports; the processor visits the
            // tree itself, so the text is rendered on demand instead of costing an unparse per file.
            Value codeFactory = result.getHashValue("code");
            Supplier<String> code = SupplierUtil.memoized(() -> codeFactory.execute().asString());
            Value runtimeCodeFactory = result.getHashValue("runtimeCode");
            Supplier<String> runtimeCode = runtimeCodeFactory != null && runtimeCodeFactory.canExecute()
                ? SupplierUtil.memoized(() -> runtimeCodeFactory.execute().asString())
                : code;
            Map<String, String> decorators = map.containsKey("decorators") ? (Map<String, String>) map.get("decorators") : null;
            Map<String, java.util.List<Map<String, String>>> javaClassImports =
                map.containsKey("javaClassImports") ? (Map<String, java.util.List<Map<String, String>>>) map.get("javaClassImports") : null;
            java.util.List<String> exportedTypes = map.containsKey("exportedTypes") ? (java.util.List<String>) map.get("exportedTypes") : new ArrayList<>();
            java.util.List<String> allClassNames = map.containsKey("allClassNames") ? (java.util.List<String>) map.get("allClassNames") : new ArrayList<>();
            java.util.List<PythonDiagnostic> validationErrors = map.containsKey("validationErrors") ? (java.util.List<PythonDiagnostic>) map.get("validationErrors") : new ArrayList<>();
            java.util.List<String> facades = map.containsKey("facades") ? List.copyOf((java.util.List<String>) map.get("facades")) : List.of();
            TransformResult transformResult = new TransformResult(
                source,
                code,
                runtimeCode,
                decorators,
                javaClassImports,
                exportedTypes,
                allClassNames,
                validationErrors,
                facades
            );
            results.add(transformResult);
            transformArtifacts.put(
                transformResult,
                new TransformArtifacts(
                    result.getHashValue("tree"),
                    result.getHashValue("runtimeTree"),
                    result.getHashValue("runtimeRequired").asBoolean()
                )
            );
        }
        return results;
    }

    /**
     * Rewrites the compiled functions of the runtime tree of a source to delegate to their Java
     * bodies when the Python object is bound to its stub, keeping the original body as the
     * fallback for objects created in Python, and for the calls whose Python result the Java body
     * would not give (see {@link StaticDelegation}). Only the bodies declared in this source are
     * delegated to: a body without a location is not, since nothing ties it to a source. A
     * rewritten tree needs runtime bytecode.
     *
     * @param transformResult The transformed source
     * @param plan            The static compilation plan
     * @return How many functions were rewritten
     * @since 5.3.0
     */
    public int applyStaticDelegation(TransformResult transformResult, StaticCompilationPlan plan) {
        TransformArtifacts artifacts = artifacts(transformResult);
        String sourcePath = sourcePathOf(transformResult.originalSource());
        List<String> targets = new ArrayList<>();
        for (Ir.CompiledBody body : plan.bodies().values()) {
            String target = delegationTarget(body, sourcePath);
            if (target != null) {
                targets.add(target);
            }
        }
        if (targets.isEmpty()) {
            return 0;
        }
        Value bindings = context.getBindings(PYTHON);
        bindings.putMember("runtime_tree", artifacts.runtimeTree());
        bindings.putMember("delegation_targets", targets.toArray(String[]::new));
        context.eval(DELEGATION_SOURCE);
        Value delegated = bindings.getMember("delegated");
        int count = delegated == null ? 0 : delegated.asInt();
        if (count > 0 && !artifacts.runtimeRequired()) {
            transformArtifacts.put(transformResult, new TransformArtifacts(artifacts.tree(), artifacts.runtimeTree(), true));
        }
        return count;
    }

    /**
     * The delegation target of a compiled body declared in the source, with the conversion of the
     * collection it returns for a Python caller, or null when Python callers keep the Python body.
     */
    private static @Nullable String delegationTarget(Ir.CompiledBody body, String sourcePath) {
        // the bodies declared in this source: a class of the same simple name in another source has its own
        if (body.span() == null || !body.span().path().equals(sourcePath)) {
            return null;
        }
        String target = StaticDelegation.target(body);
        // a collection the Java body builds becomes a Python one for a Python caller
        String conversion = target == null ? null : StaticDelegation.returnConversion(body);
        return conversion == null ? null : target + conversion;
    }

    PythonBytecodeCompiler.Result compileRuntimeBytecode(TransformResult transformResult,
                                                         String filename) {
        TransformArtifacts artifacts = artifacts(transformResult);
        Value result = runtimeAstCompiler.execute(
            artifacts.runtimeTree(),
            transformResult.originalSource().getCharacters().toString(),
            filename
        );
        return new PythonBytecodeCompiler.Result(
            result.getArrayElement(0).asString(),
            result.getArrayElement(1).as(byte[].class)
        );
    }

    boolean requiresRuntimeBytecode(TransformResult transformResult) {
        TransformArtifacts artifacts = transformArtifacts.get(transformResult);
        return artifacts != null && artifacts.runtimeRequired();
    }

    private static String normalizeKeywordSafePackageName(String name) {
        return PythonKeywords.toJavaDottedName(name);
    }

    public PythonEnvironment process(@Language("python") String sources, VisitorContext visitorContext) {
        return process(sources, "", visitorContext);
    }

    public PythonEnvironment process(@Language("python") String sources, String packageName, VisitorContext visitorContext) {
        // First transform the code
        TransformResult transformedCode = transform(visitorContext, sources);

        // Then process the transformed tree
        return requireNoErrors(parse(sources, artifacts(transformedCode).tree(), packageName, visitorContext));
    }

    private static @Language("python") String getSource() {
        return """
            import ast
            import java
            from micronaut_processor import MicronautAstVisitor

            tree = parsed_tree if has_parsed_tree else ast.parse(src)
            visitor = MicronautAstVisitor(
                callback, package_name, file_name, visitor_context, src_root,
                source_path=source_path, source_text=src, type_checker=type_checker, caches=_mn_processor_caches
            )
            visitor.visit(tree)
            diagnostics = visitor.diagnostics
            """;
    }

    private static @Language("python") String getTransformSource() {
        return """
            import ast
            import copy
            from micronaut_transformer import MicronautRuntimeTransformer, MicronautTransformer, _Diagnostic, unparse
            from micronaut_facades import FacadeImportRewriter, FacadeRegistry

            facades = FacadeRegistry(callback_get_facade, facade_module_names) if len(facade_module_names) > 0 else None
            tree = ast.parse(src)
            # the curated modules (facades) a module imports become the Java imports they stand for, which the
            # transformer and the processor resolve; the runtime source keeps them for the Java import finder
            facade_rewriter = FacadeImportRewriter(facades) if facades is not None else None
            if facade_rewriter is not None:
                tree = facade_rewriter.rewrite(tree)
            transformer = MicronautTransformer(
                callback_get_class_element, callback_get_class_elements, False, package_name, source_root,
                python_source_dirs=python_source_dirs, source_path=source_path, source_text=src,
                caches=_mn_transform_caches,
                callback_is_dependency_python_module=callback_is_dependency_python_module
            )
            transformed_tree = transformer.visit(tree)
            # The diagnostic runtime source is only read by tests and error reports, so it is
            # produced on demand instead of costing a parse, a transformer pass and an unparse per file.
            # It may be read after the compilation released its globals, so it binds what it uses.
            def diagnostic_runtime_code(source=src, package_name=package_name, source_root=source_root,
                                        get_class_element=callback_get_class_element,
                                        get_class_elements=callback_get_class_elements,
                                        source_dirs=python_source_dirs,
                                        is_dependency_python_module=callback_is_dependency_python_module,
                                        transformer_type=MicronautTransformer, parse=ast.parse, render=unparse):
                diagnostic_runtime_transformer = transformer_type(
                    get_class_element, get_class_elements, True, package_name, source_root,
                    python_source_dirs=source_dirs,
                    callback_is_dependency_python_module=is_dependency_python_module
                )
                return render(diagnostic_runtime_transformer.visit(parse(source)))
            executable_runtime_tree = ast.parse(src)
            missing_decorator_code = transformer.get_missing_runtime_decorator_code(executable_runtime_tree)
            runtime_transformer = MicronautRuntimeTransformer(
                callback_get_class_element,
                callback_get_class_elements,
                missing_decorator_code,
                package_name,
                source_root,
                facades=facades,
                caches=_mn_transform_caches,
                annotation_functions=transformer.annotation_functions,
                python_source_dirs=python_source_dirs
            )
            transformed_runtime_tree = runtime_transformer.visit(executable_runtime_tree)
            runtime_required = runtime_transformer.modified
            if runtime_required:
                ast.fix_missing_locations(transformed_runtime_tree)
            # pytest's import hook would compile the test module again, without the runtime transforms, so its
            # assertion rewriting is applied here and the bytecode carries both (see PytestAssertionRewriting)
            pytest_diagnostics = []
            if pytest_rewrite and any(isinstance(node, ast.Assert) for node in ast.walk(transformed_runtime_tree)):
                rewrite_asserts = _mn_pytest_rewrite_asserts(pytest_environment, pytest_roots, callback_read_pytest_source)
                if rewrite_asserts is not None:
                    # the rewriter edits the tree in place: on a failure a copy is discarded and the asserts stay plain
                    rewritten_tree = copy.deepcopy(transformed_runtime_tree)
                    try:
                        rewrite_asserts(rewritten_tree, str(src).encode('utf-8'), source_path, None)
                        transformed_runtime_tree = rewritten_tree
                        runtime_required = True
                    except Exception as error:
                        pytest_diagnostics.append(_Diagnostic.warning("pytest-assertion-rewrite",
                            "The assertions of this test module were left plain: pytest's assertion rewriting failed with "
                            + type(error).__name__ + ": " + str(error), None))
            {
                "tree": transformed_tree,
                "code": lambda tree=transformed_tree, render=unparse: render(tree),
                "runtimeCode": diagnostic_runtime_code,
                "runtimeTree": transformed_runtime_tree,
                "runtimeRequired": runtime_required,
                "decorators": transformer.get_generated_decorator_code(),
                "javaClassImports": transformer.get_java_class_imports(),
                "exportedTypes": transformer.get_exported_types(),
                "allClassNames": transformer.all_class_names,
                "validationErrors": transformer.validation_errors + pytest_diagnostics + ([_Diagnostic.error("facade-import", message, transformer._span_of(error_node) if error_node is not None else None) for message, error_node in zip(facade_rewriter.validation_errors, facade_rewriter.validation_error_nodes)] if facade_rewriter is not None else []),
                "facades": facade_rewriter.imported_facades if facade_rewriter is not None else []
            }
            """;
    }

    private static @Language("python") String getCallExtractionSource() {
        return """
            import ast
            import java
            PythonCall = java.type("io.micronaut.python.processing.PythonCall")

            def value(node):
                try:
                    return str(ast.literal_eval(node))
                except Exception:
                    return ast.unparse(node)

            class CallCollector(ast.NodeVisitor):
                def visit_Call(self, node):
                    name = node.func.id if isinstance(node.func, ast.Name) else node.func.attr if isinstance(node.func, ast.Attribute) else ""
                    arguments = [value(argument) for argument in node.args]
                    keywords = {keyword.arg: value(keyword.value) for keyword in node.keywords if keyword.arg is not None}
                    build_call_callback(PythonCall(name, arguments, keywords))
                    self.generic_visit(node)

            CallCollector().visit(ast.parse(src))
            """;
    }

    /**
     * Releases what the last compilation left in the context: the trees of its sources and every global the
     * drivers bound for it, among them the callbacks, the visitor context, the transformers and the visitor,
     * which hold the class elements of a javac task that has ended. The globals the parser defines when it is
     * created stay, and so do those of pytest's assertion rewriting, with the pytest it imported. A {@link TransformResult} of the compilation still renders its code afterwards, since the
     * functions it renders with keep what they need.
     */
    void resetCompilationState() {
        transformArtifacts.clear();
        Value bindings = context.getBindings(PYTHON);
        for (String name : Set.copyOf(bindings.getMemberKeys())) {
            if (!parserGlobals.contains(name) && !pytestRewriteGlobals.contains(name)) {
                bindings.removeMember(name);
            }
        }
    }

    public void close() {
        transformArtifacts.clear();
        try {
            this.context.close();
        } finally {
            closeFileSystem(fileSystem);
        }
    }

    /**
     * The trees a transformation produced.
     *
     * @param tree            The compile-time tree the processor visits
     * @param runtimeTree     The runtime tree the bytecode is compiled from
     * @param runtimeRequired Whether the runtime tree differs from the source
     */
    private record TransformArtifacts(Value tree, Value runtimeTree, boolean runtimeRequired) {
    }

    /**
     * A source to process.
     *
     * @param source The source
     * @param tree   The tree the transformer produced for it, when there is one
     */
    private record ParsedSource(Source source, @Nullable Value tree) {
    }

    /**
     * The model of parsed sources with the source each generated Java type is built from. Internal to the Python
     * processing, which reports the sources to incremental compilation as the owners of the types.
     *
     * @param environment The parsed environment
     * @param typeSources The path, as the parsed {@link Source} reports it, of the source each generated Java type is
     *                    built from, keyed by the qualified Java type name: the classes, and the modules that generate
     *                    a Java class of their own
     */
    @Internal
    record ParsedModel(PythonEnvironment environment, Map<String, String> typeSources) {
        ParsedModel {
            typeSources = Collections.unmodifiableMap(typeSources);
        }
    }

    /**
     * A source definition of a generated Java type.
     *
     * @param source  The defining source
     * @param element The class or script definition
     */
    private record Definition(String source, Object element) {

        /**
         * Whether the definition generates beans, introspections or bridged members: a class annotated
         * with a Java annotation or an annotation defined by the application, or a module with
         * functions or decorators. A module of assignments only and a plain class yield nothing that
         * another definition of the same name could not replace.
         */
        boolean isSignificant(Map<String, DecoratorDef> decorators, VisitorContext visitorContext) {
            if (element instanceof ScriptDef scriptDef) {
                return !scriptDef.functions().isEmpty() || !scriptDef.decorators().isEmpty();
            }
            ClassDef classDef = (ClassDef) element;
            return classDef.decorators().stream().anyMatch(decorator -> {
                String annotationName = decorator.annotationName();
                return decorators.containsKey(annotationName) || visitorContext.getClassElement(annotationName).isPresent();
            });
        }

        /**
         * Whether two definitions of one name overwrite each other: both are significant, or a
         * module with functions meets a class, whose stub would replace the module's Java class
         * regardless of its annotations.
         */
        boolean conflictsWith(boolean significant, Definition other, boolean otherSignificant) {
            if (source.equals(other.source)) {
                return false;
            }
            if (significant && otherSignificant) {
                return true;
            }
            boolean script = element instanceof ScriptDef;
            boolean otherScript = other.element instanceof ScriptDef;
            return script != otherScript && (script ? significant : otherSignificant);
        }
    }

    /**
     * The result of a transformation.
     *
     * @param originalSource   The original source
     * @param codeSupplier     Produces the transformed code for tests and diagnostics on demand
     * @param runtimeCodeSupplier Produces the runtime code for diagnostics on demand
     * @param decorators       The decorators
     * @param javaClassImports The Java class imports
     * @param exportedTypes    The types that have Micronaut decorators
     * @param allClassNames    All class names defined in the source
     * @param validationErrors The problems found while transforming the source, located in it
     * @param facades          The curated Python modules (facades) the source imports, nested ones included
     */
    @Experimental
    public record TransformResult(
        Source originalSource,
        Supplier<String> codeSupplier,
        Supplier<String> runtimeCodeSupplier,
        Map<String, String> decorators,
        Map<String, java.util.List<Map<String, String>>> javaClassImports,
        java.util.List<String> exportedTypes,
        java.util.List<String> allClassNames,
        java.util.List<PythonDiagnostic> validationErrors,
        java.util.List<String> facades) {

        /**
         * A transform result importing no curated Python module, whose transformed code is already rendered.
         *
         * @param originalSource      The original source
         * @param code                The transformed code
         * @param runtimeCodeSupplier Produces the runtime code for diagnostics on demand
         * @param decorators          The decorators
         * @param javaClassImports    The Java class imports
         * @param exportedTypes       The types that have Micronaut decorators
         * @param allClassNames       All class names defined in the source
         * @param validationErrors    The problems found while transforming the source, located in it
         */
        public TransformResult(Source originalSource,
                               String code,
                               Supplier<String> runtimeCodeSupplier,
                               Map<String, String> decorators,
                               Map<String, java.util.List<Map<String, String>>> javaClassImports,
                               java.util.List<String> exportedTypes,
                               java.util.List<String> allClassNames,
                               java.util.List<PythonDiagnostic> validationErrors) {
            this(originalSource, code, runtimeCodeSupplier, decorators, javaClassImports, exportedTypes, allClassNames, validationErrors, List.of());
        }

        /**
         * A transform result whose transformed code is already rendered.
         *
         * @param originalSource      The original source
         * @param code                The transformed source
         * @param runtimeCodeSupplier The diagnostic runtime source
         * @param decorators          The generated decorators, by annotation name
         * @param javaClassImports    The Java class imports, by module
         * @param exportedTypes       The exported types
         * @param allClassNames       The names of the classes of the source
         * @param validationErrors    The validation errors
         * @param facades             The curated Python modules (facades) the source imports
         */
        public TransformResult(Source originalSource,
                               String code,
                               Supplier<String> runtimeCodeSupplier,
                               Map<String, String> decorators,
                               Map<String, java.util.List<Map<String, String>>> javaClassImports,
                               java.util.List<String> exportedTypes,
                               java.util.List<String> allClassNames,
                               java.util.List<PythonDiagnostic> validationErrors,
                               java.util.List<String> facades) {
            this(originalSource, () -> code, runtimeCodeSupplier, decorators, javaClassImports, exportedTypes, allClassNames, validationErrors, facades);
        }

        /**
         * The transformed source rendered as text. It is computed on first access; the processor
         * itself visits the transformed tree. A result of {@link PythonAstParser#transform} renders
         * its text in the parser's context, so read it before the parser is closed.
         *
         * @return The transformed code
         */
        public String code() {
            return codeSupplier.get();
        }

        public Source transformedSource() {
            return sourceWithContent(code());
        }

        /**
         * The runtime source rendered for diagnostics. It is computed on first access, like
         * {@link #code()}, so read it before the parser is closed.
         *
         * @return The runtime code
         */
        public String runtimeCode() {
            return runtimeCodeSupplier.get();
        }

        public Source runtimeSource() {
            return sourceWithContent(runtimeCode());
        }

        private Source sourceWithContent(String content) {
            try {
                Source.Builder builder;
                if (originalSource.getURL() != null) {
                    builder = Source.newBuilder(originalSource.getLanguage(), originalSource.getURL());
                } else if (originalSource.getURI() != null && !originalSource.getURI().toString().startsWith("truffle:")) {
                    builder = Source.newBuilder(originalSource.getLanguage(), originalSource.getURI().toURL())
                        .uri(originalSource.getURI());
                } else {
                    builder = Source.newBuilder(originalSource.getLanguage(), originalSource.getCharacters(), originalSource.getName());
                }
                return builder
                    .name(originalSource.getName())
                    .content(content)
                    .build();
            } catch (IOException e) {
                throw new ProcessingException(null, "Unable to create transformed source for " + originalSource, e);
            }
        }
    }

    /**
     * Whether the Truffle CPU sampler can be enabled: its options are unknown to a context built
     * without the Truffle tools on the class path, which would fail the compilation. Asked once,
     * and only when {@link #CPU_SAMPLER_PROPERTY} is set.
     */
    private static final class CpuSampler {
        static final boolean AVAILABLE = isAvailable();

        private static boolean isAvailable() {
            boolean available;
            try (Engine engine = Engine.newBuilder().option("engine.WarnInterpreterOnly", "false").build()) {
                available = engine.getInstruments().containsKey("cpusampler");
            }
            if (!available) {
                System.getLogger(PythonAstParser.class.getName()).log(System.Logger.Level.WARNING,
                    "The system property " + CPU_SAMPLER_PROPERTY + " is ignored: the Truffle CPU sampler "
                        + "(org.graalvm.polyglot:tools) is not on the class path");
            }
            return available;
        }
    }
}
