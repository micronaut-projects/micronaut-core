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
import io.micronaut.core.util.StringUtils;
import io.micronaut.core.util.SupplierUtil;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.processing.ProcessingException;
import io.micronaut.inject.visitor.VisitorContext;
import io.micronaut.python.compiler.PythonBytecodeCompiler;
import io.micronaut.python.processing.util.PythonJavaTypes;
import io.micronaut.python.processing.util.PythonKeywords;
import io.micronaut.python.processing.model.ClassDef;
import io.micronaut.python.processing.model.DecoratorDef;
import io.micronaut.python.processing.model.ScriptDef;
import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.HostAccess;
import org.graalvm.polyglot.Source;
import org.graalvm.polyglot.Value;
import org.graalvm.python.embedding.GraalPyResources;
import org.graalvm.python.embedding.VirtualFileSystem;
import org.intellij.lang.annotations.Language;
import org.jetbrains.annotations.NotNull;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.Collections;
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
    private final Context context;
    private final Value runtimeAstCompiler;
    private final IdentityHashMap<TransformResult, RuntimeArtifact> runtimeArtifacts = new IdentityHashMap<>();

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
        this.context = buildTolerantly(classLoader, incremental);
        context.initialize(PYTHON);
        context.eval(COMPILE_RUNTIME_AST_SOURCE);
        runtimeAstCompiler = context.getBindings(PYTHON).getMember("_mn_compile_runtime_ast");
    }

    /**
     * The GraalPy context the processor sources run in; used by tests that execute Python-level unit tests.
     *
     * @return The context
     */
    Context context() {
        return context;
    }

    private static Context.Builder newContextBuilder(ClassLoader classLoader) {
        return GraalPyResources.contextBuilder(VirtualFileSystem.newBuilder()
                .resourceDirectory(INJECT_RESOURCES)
                .resourceLoadingClass(PythonAstParser.class)
                .build())
            // Future hardening should constrain host access to the required Micronaut API surface.
            .allowHostAccess(HostAccess.ALL)
            .hostClassLoader(classLoader)
            .allowHostClassLookup(name -> name.startsWith("io.micronaut"));
    }

    /**
     * Builds the context, retrying without the optimizing-runtime tuning options if the runtime does
     * not recognise them.
     *
     * @param contextBuilder The builder, already carrying the tuning options when incremental
     * @param incremental    Whether the tuning options were applied
     * @param classLoader    The host class loader, needed to rebuild from scratch
     * @return The context
     */
    private static Context buildTolerantly(ClassLoader classLoader, boolean incremental) {
        Context.Builder contextBuilder = newContextBuilder(classLoader);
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
            return newContextBuilder(classLoader).build();
        }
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
        bindings.putMember("src", sources);
        bindings.putMember("package_name", packageName != null ? packageName : "");
        bindings.putMember("visitor_context", visitorContext);
        bindings.putMember("file_name", "Unknown");
        bindings.putMember("src_root", "");
        context.eval(PROCESSOR_SOURCE);
        return new PythonEnvironment(
            classes,
            scripts,
            decorators,
            context
        );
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
        ScriptDef scriptDef = script.withModuleClassNames(moduleClassNames);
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
     */
    ParsedModel parseModel(List<Source> sources, List<String> srcDirs, VisitorContext visitorContext) {
        Map<String, DecoratorDef> decorators = new LinkedHashMap<>();
        Map<String, ClassDef> classes = new LinkedHashMap<>();
        Map<String, ScriptDef> scripts = new LinkedHashMap<>();

        // Every top-level class and every script generates a Java class, so two definitions of one
        // Java type name in different sources would silently overwrite each other; they are keyed by
        // that name here and resolved once all sources are parsed (see resolveDefinition)
        Map<String, List<Definition>> definitions = new LinkedHashMap<>();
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

        for (Source source : sources) {
            String path = source.getPath();
            currentSource[0] = path != null ? path : source.getName();
            boolean processed = false;
            for (String srcDir : srcDirs) {
                moduleClassNames.clear();
                if (path == null) {
                    String packageName = getPackageNameOfSource(srcDir, source);
                    bindings.putMember("src", source.getCharacters());
                    bindings.putMember("package_name", packageName);
                    String fileName = source.getName();
                    bindings.putMember("file_name", fileName == null || fileName.isBlank() ? "Unnamed" : fileName);
                    bindings.putMember("visitor_context", visitorContext);
                    bindings.putMember("src_root", srcDir);
                    context.eval(PROCESSOR_SOURCE);
                    processed = true;
                } else if (isWithinSourceDir(srcDir, path)) {
                    String packageName = getPackageNameOfSource(srcDir, source);
                    bindings.putMember("src", source.getCharacters());
                    bindings.putMember("package_name", packageName);
                    bindings.putMember("file_name", source.getName());
                    bindings.putMember("visitor_context", visitorContext);
                    bindings.putMember("src_root", srcDir);
                    context.eval(PROCESSOR_SOURCE);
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
            new PythonEnvironment(classes, scripts, decorators, shadowedTypes, context),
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
        String normalizedSrcDir = normalizePath(srcDir);
        String normalizedPath = normalizePath(path);
        return normalizedPath.startsWith(normalizedSrcDir) || normalizedPath.startsWith("/private" + normalizedSrcDir);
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
            for (String srcDir : srcDirs) {
                if (isWithinSourceDir(srcDir, path)) {
                    return srcDir;
                }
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
        runtimeArtifacts.clear();
        Value bindings = context.getBindings(PYTHON);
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
        List<TransformResult> results = new ArrayList<>();
        for (Source source : pythonSource) {
            bindings.putMember("src", source.getCharacters());
            String sourceRoot = sourceRootOf(srcDirs, source);
            bindings.putMember("source_root", sourceRoot);
            bindings.putMember("package_name", sourceRoot.isEmpty() ? "" : getPackageNameOfSource(sourceRoot, source));

            Value result;
            try {
                result = context.eval(TRANSFORM_SOURCE);
            } catch (Exception e) {
                StringWriter stack = new StringWriter();
                e.printStackTrace(new PrintWriter(stack));
                throw new ProcessingException(null, "Error processing Python source [" + source.getName() + "]: " + e.getMessage() + System.lineSeparator() + stack, e);
            }
            Map map = result.as(Map.class);
            String code = map.containsKey("code") ? map.get("code").toString() : null;
            Value runtimeCodeFactory = result.getHashValue("runtimeCode");
            Supplier<String> runtimeCode = runtimeCodeFactory != null && runtimeCodeFactory.canExecute()
                ? SupplierUtil.memoized(() -> runtimeCodeFactory.execute().asString())
                : () -> code;
            Map<String, String> decorators = map.containsKey("decorators") ? (Map<String, String>) map.get("decorators") : null;
            Map<String, java.util.List<Map<String, String>>> javaClassImports =
                map.containsKey("javaClassImports") ? (Map<String, java.util.List<Map<String, String>>>) map.get("javaClassImports") : null;
            java.util.List<String> exportedTypes = map.containsKey("exportedTypes") ? (java.util.List<String>) map.get("exportedTypes") : new ArrayList<>();
            java.util.List<String> allClassNames = map.containsKey("allClassNames") ? (java.util.List<String>) map.get("allClassNames") : new ArrayList<>();
            java.util.List<String> validationErrors = map.containsKey("validationErrors") ? (java.util.List<String>) map.get("validationErrors") : new ArrayList<>();
            java.util.List<String> validationWarnings = map.containsKey("validationWarnings") ? (java.util.List<String>) map.get("validationWarnings") : new ArrayList<>();
            TransformResult transformResult = new TransformResult(
                source,
                code,
                runtimeCode,
                decorators,
                javaClassImports,
                exportedTypes,
                allClassNames,
                validationErrors,
                validationWarnings
            );
            results.add(transformResult);
            runtimeArtifacts.put(
                transformResult,
                new RuntimeArtifact(
                    result.getHashValue("runtimeTree"),
                    result.getHashValue("runtimeRequired").asBoolean()
                )
            );
        }
        return results;
    }

    PythonBytecodeCompiler.Result compileRuntimeBytecode(TransformResult transformResult,
                                                         String filename) {
        RuntimeArtifact artifact = runtimeArtifacts.get(transformResult);
        if (artifact == null) {
            throw new IllegalArgumentException("Unknown Python transform result");
        }
        Value result = runtimeAstCompiler.execute(
            artifact.tree(),
            transformResult.originalSource().getCharacters().toString(),
            filename
        );
        return new PythonBytecodeCompiler.Result(
            result.getArrayElement(0).asString(),
            result.getArrayElement(1).as(byte[].class)
        );
    }

    boolean requiresRuntimeBytecode(TransformResult transformResult) {
        RuntimeArtifact artifact = runtimeArtifacts.get(transformResult);
        return artifact != null && artifact.required();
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

        // Then parse the transformed code
        return parse(transformedCode.code(), packageName);
    }

    private static @Language("python") String getSource() {
        return """
            import ast
            import java
            from micronaut_processor import MicronautAstVisitor

            tree = ast.parse(src)
            MicronautAstVisitor(callback, package_name, file_name, visitor_context, src_root).visit(tree)
            """;
    }

    private static @Language("python") String getTransformSource() {
        return """
            import ast
            from micronaut_transformer import MicronautRuntimeTransformer, MicronautTransformer, ast_equal, unparse

            tree = ast.parse(src)
            transformer = MicronautTransformer(callback_get_class_element, callback_get_class_elements, False, package_name, source_root, python_source_dirs=python_source_dirs)
            transformed_tree = transformer.visit(tree)
            # The diagnostic runtime source is only read by tests and error reports, so it is
            # produced on demand instead of costing a parse, a transformer pass and an unparse per file.
            def diagnostic_runtime_code(source=src, package_name=package_name, source_root=source_root):
                diagnostic_runtime_transformer = MicronautTransformer(callback_get_class_element, callback_get_class_elements, True, package_name, source_root)
                return unparse(diagnostic_runtime_transformer.visit(ast.parse(source)))
            executable_runtime_tree = ast.parse(src)
            # Transformers mutate in place, so a pristine parse (cheaper than a deep copy) is kept for
            # the change check; ast_equal stops at the first difference instead of serialising both trees.
            pristine_runtime_tree = ast.parse(src)
            missing_decorator_code = transformer.get_missing_runtime_decorator_code(executable_runtime_tree)
            runtime_transformer = MicronautRuntimeTransformer(
                callback_get_class_element,
                callback_get_class_elements,
                missing_decorator_code,
                package_name,
                source_root
            )
            transformed_runtime_tree = runtime_transformer.visit(executable_runtime_tree)
            ast.fix_missing_locations(transformed_runtime_tree)
            {
                "code": unparse(transformed_tree),
                "runtimeCode": diagnostic_runtime_code,
                "runtimeTree": transformed_runtime_tree,
                "runtimeRequired": not ast_equal(pristine_runtime_tree, transformed_runtime_tree),
                "decorators": transformer.get_generated_decorator_code(),
                "javaClassImports": transformer.get_java_class_imports(),
                "exportedTypes": transformer.get_exported_types(),
                "allClassNames": transformer.all_class_names,
                "validationErrors": transformer.validation_errors,
                "validationWarnings": transformer.validation_warnings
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

    public void close() {
        runtimeArtifacts.clear();
        this.context.close();
    }

    private record RuntimeArtifact(Value tree, boolean required) {
    }

    /**
     * A source definition of a generated Java type.
     *
     * @param source  The defining source
     * @param element The class or script definition
     */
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
     * @param code             The transformed code
     * @param runtimeCodeSupplier Produces the runtime code for diagnostics on demand
     * @param decorators       The decorators
     * @param javaClassImports The Java class imports
     * @param exportedTypes    The types that have Micronaut decorators
     * @param allClassNames    All class names defined in the source
     * @param validationErrors Validation errors found while transforming the source
     * @param validationWarnings Diagnostics found while transforming the source that do not fail the compilation
     */
    @Experimental
    public record TransformResult(
        Source originalSource,
        String code,
        Supplier<String> runtimeCodeSupplier,
        Map<String, String> decorators,
        Map<String, java.util.List<Map<String, String>>> javaClassImports,
        java.util.List<String> exportedTypes,
        java.util.List<String> allClassNames,
        java.util.List<String> validationErrors,
        java.util.List<String> validationWarnings) {

        /**
         * A result without warnings.
         *
         * @param originalSource   The original source
         * @param code             The transformed code
         * @param runtimeCodeSupplier Produces the runtime code for diagnostics on demand
         * @param decorators       The decorators
         * @param javaClassImports The Java class imports
         * @param exportedTypes    The types that have Micronaut decorators
         * @param allClassNames    All class names defined in the source
         * @param validationErrors Validation errors found while transforming the source
         */
        public TransformResult(Source originalSource,
                               String code,
                               Supplier<String> runtimeCodeSupplier,
                               Map<String, String> decorators,
                               Map<String, java.util.List<Map<String, String>>> javaClassImports,
                               java.util.List<String> exportedTypes,
                               java.util.List<String> allClassNames,
                               java.util.List<String> validationErrors) {
            this(originalSource, code, runtimeCodeSupplier, decorators, javaClassImports, exportedTypes, allClassNames, validationErrors, java.util.List.of());
        }

        public Source transformedSource() {
            return sourceWithContent(code);
        }

        /**
         * The runtime source rendered for diagnostics. It is computed on first access.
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
}
