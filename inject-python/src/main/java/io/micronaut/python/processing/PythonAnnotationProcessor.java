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
import io.micronaut.annotation.processing.AbstractInjectAnnotationProcessor;
import io.micronaut.core.naming.NameUtils;
import io.micronaut.core.util.StringUtils;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.processing.ProcessingException;
import io.micronaut.inject.utils.JsonWriter;
import io.micronaut.python.processing.beans.PythonBeanDefinitionProcessor;
import io.micronaut.python.imports.PythonImportMappingException;
import io.micronaut.python.imports.PythonImportMappings;
import io.micronaut.python.imports.ResolvedModule;
import io.micronaut.python.processing.diagnostic.PythonDiagnostic;
import io.micronaut.python.processing.diagnostic.PythonDiagnostics;
import io.micronaut.python.processing.model.ClassDef;
import io.micronaut.python.processing.model.ScriptDef;
import io.micronaut.python.processing.staticcompile.StaticCompilationConfiguration;
import io.micronaut.python.processing.staticcompile.StaticCompilationDecision;
import io.micronaut.python.processing.staticcompile.StaticCompilationMode;
import io.micronaut.python.processing.staticcompile.StaticCompilationPlan;
import io.micronaut.python.processing.staticcompile.StaticCompilationReport;
import io.micronaut.python.processing.typecheck.JavaInstanceAliases;
import io.micronaut.python.processing.typecheck.TypeCheckConfiguration;
import io.micronaut.python.processing.typecheck.TypeCheckMode;
import io.micronaut.python.processing.util.PythonAnnotationTypes;
import io.micronaut.python.processing.util.VisitorContextClassIndex;
import io.micronaut.python.processing.util.PythonKeywords;
import io.micronaut.python.processing.visitor.PythonTypeElementVisitorProcessor;
import io.micronaut.python.compiler.CompilationProfiler;
import io.micronaut.python.compiler.PythonBytecodeCompiler;
import org.graalvm.polyglot.Source;
import org.jetbrains.annotations.NotNull;
import org.jspecify.annotations.Nullable;

import javax.annotation.processing.ProcessingEnvironment;
import javax.annotation.processing.RoundEnvironment;
import javax.annotation.processing.SupportedAnnotationTypes;
import javax.annotation.processing.SupportedOptions;
import javax.lang.model.element.AnnotationMirror;
import javax.lang.model.element.AnnotationValue;
import javax.lang.model.element.Element;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.TypeElement;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.stream.Collectors;

/**
 * Annotation processor for {@code io.micronaut.context.python.annotation.PythonApplication} that enables Python AST processing
 * during Java compilation.
 *
 * <p>The {@link SupportedOptions} declaration is what makes those options configurable by a build
 * tool rather than only by a hand-written {@code -A} flag: a tool that reads an option out of an
 * application's own configuration has to know which options exist, and it discovers them by asking
 * each registered processor. The options below are declared by this processor's
 * {@link io.micronaut.inject.visitor.TypeElementVisitor}s, which a tool enumerating processors
 * never sees; {@code TypeElementVisitorProcessor} aggregates its visitors' options for the same
 * reason, and this processor loads its visitors too late in a round to do that dynamically. The
 * options the processor reads itself (the source root, the bytecode cache, type checking and
 * static compilation) are added by {@link #getSupportedOptions()}, which advertises both.
 *
 * @author Micronaut
 * @since 5.2.0
 */
@SupportedAnnotationTypes(PythonAnnotationProcessor.PYTHON_APPLICATION_ANNOTATION)
@SupportedOptions({
    PythonClassExclusions.OPTION,
    PythonReflectionGate.OPTION,
    PythonReflectionGate.WARNINGS_OPTION,
    PythonPooledStubGenerator.IGNORE_OPTION
})
@Experimental
public class PythonAnnotationProcessor extends AbstractInjectAnnotationProcessor implements AutoCloseable {
    public static final String APPLICATION_PATH = "GRAALPY-VFS/micronaut-application/";
    public static final String APPLICATION_SRC_PATH = "GRAALPY-VFS/micronaut-application/src/";
    /**
     * The compiler option naming the directory that relative {@code @PythonApplication(src = ...)}
     * directories are resolved against. Without it they resolve against the working directory.
     */
    public static final String SOURCE_ROOT_OPTION = "micronaut.python.source.root";
    /**
     * The compiler option that sets whether every generated Python resource gets a GraalPy bytecode cache, {@code true} or
     * {@code false}, as {@link #setCompilePythonBytecode(boolean)} does. A tool that compiles a project again in process,
     * such as development mode, passes the setting of the build that compiled it first, so that both write the same
     * resources and file list.
     *
     * @since 5.3.0
     */
    public static final String BYTECODE_OPTION = "micronaut.python.bytecode";
    /**
     * The compiler option naming the directories pytest is installed in (path separated), set when processing test
     * sources: the asserts of {@code test_*.py}, {@code *_test.py} and {@code conftest.py} are then rewritten as pytest
     * rewrites them, in their runtime bytecode, which keeps the runtime transformations. Pytest runs with
     * {@code --assert=plain}. Unset, or when pytest does not import from the directories, asserts are left alone, as
     * are those of modules matched only by a custom {@code python_files} setting.
     * @since 5.3.0
     */
    public static final String PYTEST_PATH_OPTION = PytestAssertionRewriting.OPTION;
    public static final String APPLICATION_LAUNCHER_PATH = APPLICATION_SRC_PATH + "__main__.py";
    /**
     * The prefix of the modules through which a compilation contributes members to a package (or, at
     * the root of the sources, to the launcher). The main and the test sources of a project, or an
     * application and a library, are compiled separately into virtual file system roots that share
     * one namespace at run time, where a file present in several roots is served from one of them.
     * A package initialiser therefore carries no members itself: every compilation writes them to
     * a module named after a hash of its content, and the initialiser, identical in every root,
     * merges the modules it finds.
     */
    public static final String PACKAGE_MEMBERS_MODULE_PREFIX = "__micronaut_members_";
    /**
     * The prefix of the manifests naming the Java packages, types and annotations a compilation's
     * Python sources import, which the runtime serves as modules without generated files.
     */
    public static final String JAVA_IMPORTS_MANIFEST_PREFIX = "__micronaut_java_imports_";
    static final String PYTHON_APPLICATION_ANNOTATION = "io.micronaut.context.python.annotation.PythonApplication";
    static final String LAUNCHER_SOURCE = """
        # Generated by the Python compiler. A compilation contributes the classes of its top-level
        # modules through a module named __micronaut_members_<hash>; this launcher runs the code of
        # the modules of every compilation on the class path from the source directory of the virtual
        # file system, mounted where the runtime evaluates this launcher. The code runs here rather
        # than being imported, which keeps the import machinery off the stack of the application
        # modules it imports (see the package initialisers).
        import os as __micronaut_os
        from importlib.machinery import SourceFileLoader as __micronaut_SourceFileLoader

        __micronaut_src = __micronaut_os.path.dirname(__file__)
        for __micronaut_file in sorted(__micronaut_os.listdir(__micronaut_src)):
            if __micronaut_file.startswith('__micronaut_members_') and __micronaut_file.endswith('.py'):
                __micronaut_namespace = {'__name__': __micronaut_file[:-3], '__file__': __micronaut_os.path.join(__micronaut_src, __micronaut_file)}
                exec(__micronaut_SourceFileLoader(__micronaut_namespace['__name__'], __micronaut_namespace['__file__']).get_code(__micronaut_namespace['__name__']), __micronaut_namespace)
                globals().update({member: __micronaut_namespace[member] for member in __micronaut_namespace['__all__']})
        globals().pop('__micronaut_namespace', None)
        del __micronaut_file, __micronaut_src, __micronaut_os, __micronaut_SourceFileLoader
        """;
    private static final String PYTHON_LANGUAGE = "python";
    private static final String PACKAGE_INITIALISER = "__init__.py";
    /** The kinds of the members the Java imports manifest records. */
    private static final String KIND_CLASS = "class";
    private static final String KIND_INTERFACE = "interface";
    private static final String KIND_ANNOTATION = "annotation";
    /** The flag of an annotation member whose value member holds a class. */
    private static final String CLASS_VALUE_FLAG = "class-value";
    /**
     * The resource, relative to {@code META-INF}, that records the Python names of the instance methods of the
     * Java types a compilation references (read by {@code io.micronaut.context.python.PythonJavaInstanceMembers}).
     */
    private static final String JAVA_INSTANCE_MEMBERS_RESOURCE = "pyronaut/java-instance-members.tsv";
    /** The kinds of the instance member names the resource records. */
    private static final String KIND_PROPERTY = "property";
    private static final String KIND_METHOD = "method";
    private static final String KIND_BLOCKED = "blocked";
    /** The key of the imported class in the Java class imports of a transformed source. */
    private static final String IMPORT_CLASS_NAME = "class_name";
    private static final String JAVA_IMPORTS_MANIFEST_HEADER = """
        # Generated by the Python compiler: the Java packages, types and annotations the Python sources of this
        # compilation import, by Python module name. The runtime serves them as modules from this manifest and
        # the manifests of the other compilations on the class path; no Python module is generated for them.
        # DATACLASSES holds the Java wrappers generated for Python dataclasses with the Python class of each.
        """;
    private static final String FACADE_MODULE_SOURCE_HEADER = """
        # Generated by the Python compiler from the curated module mappings (io.micronaut.python.imports): every
        # name stands for the Java type, static method or constant at a path of a Java package module, and
        # resolves on first use through the Java import finder, as a direct import of the package would.
        import importlib as _importlib

        """;
    private static final String FACADE_MODULE_SOURCE_FOOTER = """


        def __getattr__(name):
            target = _MEMBERS.get(name)
            if target is None:
                raise AttributeError(f"module {__name__!r} has no attribute {name!r}")
            value = _importlib.import_module(target[0])
            for attribute in target[1].split('.') if target[1] else ():
                value = getattr(value, attribute)
            globals()[name] = value
            return value


        def __dir__():
            return list(__all__)
        """;
    private static final String RELATIVE_IMPORT_PREFIX = "from .";
    private static final String IMPORT_SEPARATOR = " import ";
    private static final String PACKAGE_INIT_SOURCE = """
        # Generated by the Python compiler. A compilation contributes the members of this package
        # through a module named __micronaut_members_<hash>; this initialiser merges the modules of
        # every compilation on the class path, so the source roots that share a package do not
        # shadow each other. The code of a members module runs here in a namespace of its own rather
        # than being imported: GraalPy keeps dozens of Java frames per Python frame, so the frames
        # this initialiser adds to every package level decide whether a deep package tree bootstraps
        # within the thread stack. A package that shares its name with a Java package (application
        # modules under micronaut/context next to io.micronaut.context) serves the Java members
        # through micronaut_java_imports, which serves the packages without Python modules entirely.
        import importlib as __micronaut_importlib
        import os as __micronaut_os
        import sys as __micronaut_sys
        from importlib.machinery import SourceFileLoader as __micronaut_SourceFileLoader
        import micronaut_java_imports as __micronaut_java_imports

        # the members modules next to this initialiser, by name
        __micronaut_contributions = dict(sorted(
            (file[:-3], directory + '/' + file)
            for directory in __path__
            for file in __micronaut_os.listdir(directory)
            if file.startswith('__micronaut_members_') and file.endswith('.py')
        ))
        # the namespace of each contribution merged so far, partial while its code runs
        __micronaut_namespaces = {}
        __all__ = []


        def __micronaut_merge_members(contribution):
            namespace = {'__name__': __name__ + '.' + contribution, '__package__': __name__, '__file__': __micronaut_contributions[contribution]}
            __micronaut_namespaces[contribution] = namespace
            exec(__micronaut_SourceFileLoader(namespace['__name__'], namespace['__file__']).get_code(namespace['__name__']), namespace)
            # a module still being imported (a member of it imports this package) has no members yet;
            # they are merged when its import completes
            for name in namespace.get('__all__', ()):
                # the first module defining a name wins
                if name in __all__:
                    continue
                globals()[name] = namespace[name]
                __all__.append(name)


        def __getattr__(name):
            # a module of this package importing a member from the package while the package initialises:
            # a contribution whose code runs may have bound the member already, or names the module defining
            # it (its member map is bound before its imports run, so a sibling is served whichever module the
            # contribution imports first); otherwise the remaining contributions are merged until one defines
            # the member. A subpackage is left to the import system, which imports it itself.
            if '__micronaut_namespaces' in globals() and not name.startswith('__') and not any(__micronaut_os.path.isdir(directory + '/' + name) for directory in __path__):
                for contribution in __micronaut_contributions:
                    namespace = __micronaut_namespaces.get(contribution)
                    if namespace is None:
                        continue
                    if name in namespace:
                        return namespace[name]
                    module_name = namespace.get('__micronaut_member_modules__', {}).get(name)
                    if module_name is not None:
                        return getattr(__micronaut_importlib.import_module(__name__ + '.' + module_name), name)
                for contribution in __micronaut_contributions:
                    if contribution not in __micronaut_namespaces:
                        __micronaut_merge_members(contribution)
                    if name in __all__:
                        return globals()[name]
            if not name.startswith('__'):
                # a Java class, annotation or sub-package of the Java package of the same name, bound on
                # this package so it resolves once and keeps its identity
                value = __micronaut_java_imports.__micronaut_java_package_attribute(__micronaut_sys.modules[__name__], name)
                if value is not None:
                    return value
            raise AttributeError(f"module '{__name__}' has no attribute '{name}'")


        try:
            for __micronaut_contribution in __micronaut_contributions:
                if __micronaut_contribution not in __micronaut_namespaces:
                    __micronaut_merge_members(__micronaut_contribution)
        finally:
            del __micronaut_merge_members, __micronaut_namespaces, __micronaut_contributions
            del __micronaut_os, __micronaut_SourceFileLoader
        globals().pop('__micronaut_contribution', None)
        # a package of the same name as a Java package exports the Java members too (from pkg import *,
        # dir()) and keeps a Java type on its name when the type's module is imported
        __micronaut_java_imports.__micronaut_java_package_initialised(__micronaut_sys.modules[__name__])
        # __micronaut_sys and __micronaut_java_imports outlive the initialiser: __getattr__ binds a Java
        # member on this module through them


        def __dir__():
            return sorted({*globals(), *__all__})
        """;
    private PythonAstParser parser;
    private Consumer<ClassElement> classElementCallback;
    private Consumer<PythonDiagnostic> diagnosticCallback;
    private Consumer<StaticCompilationDecision> staticDecisionCallback;
    private boolean experimentalNoteGiven;
    // the sources whose bytecode is compiled once the static compilation plan has rewritten their runtime trees
    private final List<PendingBytecode> pendingBytecode = new ArrayList<>();
    // the static compilation report directories written by this compilation, so elements sharing one keep each other's decisions
    private final Set<Path> reportDirectories = new HashSet<>();
    private List<PythonSourceVisitor> pythonSourceVisitors = List.of();
    private ClassLoader classLoader;
    private boolean compilePythonBytecode;
    private PythonBytecodeCompiler bytecodeCompiler;
    private Set<String> incrementalSources;
    // the source path each generated Java type is built from, as the parser resolved it
    private final Map<String, String> generatedTypeSources = new LinkedHashMap<>();
    private boolean processAggregatingVisitors = true;
    private Path outputDirectory;
    private PythonProcessingSession processingSession;
    private @Nullable CompilationProfiler profiler;
    private final Set<String> writtenVfsPaths = new LinkedHashSet<>();
    // the packages (relative directories ending in '/') whose source __init__.py only marks the package
    private final Set<String> markedPackages = new TreeSet<>();

    /**
     * Set the callback to be invoked for each class element created during processing.
     * This is primarily used for testing purposes.
     *
     * @param callback The callback function
     */
    public void setClassElementCallback(Consumer<ClassElement> callback) {
        this.classElementCallback = callback;
    }

    /**
     * Set the callback to be invoked for each problem found in the Python sources, before it is
     * reported through the messager.
     *
     * @param callback The callback function
     * @since 5.3.0
     */
    public void setDiagnosticCallback(Consumer<PythonDiagnostic> callback) {
        this.diagnosticCallback = callback;
    }

    /**
     * Set the callback to be invoked for each static compilation decision, before the report is written.
     *
     * @param callback The callback function
     * @since 5.3.0
     */
    public void setStaticCompilationDecisionCallback(Consumer<StaticCompilationDecision> callback) {
        this.staticDecisionCallback = callback;
    }

    @Override
    public Set<String> getSupportedOptions() {
        Set<String> options = new HashSet<>(super.getSupportedOptions());
        options.add(SOURCE_ROOT_OPTION);
        options.add(BYTECODE_OPTION);
        options.add(PYTEST_PATH_OPTION);
        options.add(TypeCheckMode.OPTION);
        options.add(TypeCheckMode.ANNOTATIONS_OPTION);
        options.add(StaticCompilationMode.OPTION);
        options.add(StaticCompilationMode.REPORT_OPTION);
        options.add(StaticCompilationMode.STRICT_OPTION);
        options.add(StaticCompilationMode.ANNOTATIONS_OPTION);
        options.add(StaticCompilationMode.TRACE_OPTION);
        return options;
    }

    /**
     * The static compilation requested through the processor options.
     */
    private StaticCompilationConfiguration staticCompilationConfiguration() {
        Map<String, String> options = processingEnv.getOptions();
        StaticCompilationMode mode;
        try {
            mode = StaticCompilationMode.fromOption(options.get(StaticCompilationMode.OPTION));
        } catch (IllegalArgumentException e) {
            throw new ProcessingException(null, e.getMessage());
        }
        String report = options.get(StaticCompilationMode.REPORT_OPTION);
        boolean strict = Boolean.parseBoolean(options.get(StaticCompilationMode.STRICT_OPTION));
        return new StaticCompilationConfiguration(
            mode,
            report == null || report.isBlank() ? null : Path.of(report.trim()),
            strict,
            optionList(options.get(StaticCompilationMode.ANNOTATIONS_OPTION)),
            Boolean.parseBoolean(options.get(StaticCompilationMode.TRACE_OPTION))
        );
    }

    private static List<String> optionList(String value) {
        return value == null ? List.of() : Arrays.stream(value.split(","))
            .map(String::trim)
            .filter(name -> !name.isEmpty())
            .toList();
    }

    /**
     * The type checking requested through the processor options.
     */
    private TypeCheckConfiguration typeCheckConfiguration() {
        Map<String, String> options = processingEnv.getOptions();
        TypeCheckMode mode;
        try {
            mode = TypeCheckMode.fromOption(options.get(TypeCheckMode.OPTION));
        } catch (IllegalArgumentException e) {
            throw new ProcessingException(null, e.getMessage());
        }
        String annotations = options.get(TypeCheckMode.ANNOTATIONS_OPTION);
        List<String> annotationNames = annotations == null ? List.of() : Arrays.stream(annotations.split(","))
            .map(String::trim)
            .filter(name -> !name.isEmpty())
            .toList();
        return new TypeCheckConfiguration(mode, annotationNames);
    }

    /**
     * Sets visitors for Python source metadata in this compilation.
     *
     * @param pythonSourceVisitors the visitors
     */
    public void setPythonSourceVisitors(List<PythonSourceVisitor> pythonSourceVisitors) {
        this.pythonSourceVisitors = List.copyOf(pythonSourceVisitors);
    }

    /**
     * Set whether generated Python VFS resources should include optional GraalPy bytecode caches.
     * Application sources that require runtime compatibility transformations may include a cache
     * regardless of this setting so that the original source remains available for debugging.
     *
     * @param compilePythonBytecode Whether optional bytecode caches should be emitted
     * @since 5.2.0
     */
    public void setCompilePythonBytecode(boolean compilePythonBytecode) {
        this.compilePythonBytecode = compilePythonBytecode;
    }

    /**
     * Restricts isolating visitors and bean generation to affected Python sources.
     *
     * @param incrementalSources The affected absolute source paths, or {@code null} for all sources
     */
    @Internal
    public void setIncrementalSources(Set<String> incrementalSources) {
        this.incrementalSources = incrementalSources == null ? null : Set.copyOf(incrementalSources);
    }

    /**
     * The path of the Python source each Java type the processing generates is built from, keyed by the
     * qualified name of the type: the classes, and the modules that have a Java class of their own. Incremental
     * compilation records each type's class files as outputs of that source, rather than of the source its text
     * scan predicts declares the type.
     *
     * @return The source paths of the generated types, for every source the processing parsed
     */
    @Internal
    public Map<String, String> generatedTypeSources() {
        return Collections.unmodifiableMap(generatedTypeSources);
    }

    /**
     * Sets whether aggregating Python type visitors should run.
     *
     * @param processAggregatingVisitors Whether aggregating visitors should run
     */
    @Internal
    public void setProcessAggregatingVisitors(boolean processAggregatingVisitors) {
        this.processAggregatingVisitors = processAggregatingVisitors;
    }

    /**
     * Sets the class output directory used to reuse unchanged generated Python resources.
     *
     * @param outputDirectory The class output directory, or {@code null} for in-memory compilation
     */
    @Internal
    public void setOutputDirectory(Path outputDirectory) {
        this.outputDirectory = outputDirectory;
    }

    /**
     * Sets the profiler of the compilation, or null when it is not profiled.
     *
     * @param profiler The profiler
     */
    @Internal
    public void setProfiler(@Nullable CompilationProfiler profiler) {
        this.profiler = profiler;
    }

    /**
     * Sets a session that owns the GraalPy context across compiler invocations.
     *
     * @param processingSession The reusable processing session
     */
    @Internal
    public void setProcessingSession(PythonProcessingSession processingSession) {
        this.processingSession = processingSession;
    }

    @Override
    public synchronized void init(ProcessingEnvironment processingEnv) {
        super.init(processingEnv);
        String bytecode = processingEnv.getOptions().get(BYTECODE_OPTION);
        if (bytecode != null) {
            compilePythonBytecode = Boolean.parseBoolean(bytecode.trim());
        }
        if (classLoader == null) {
            classLoader = Thread.currentThread().getContextClassLoader();
            if (classLoader == null) {
                classLoader = PythonAnnotationProcessor.class.getClassLoader();
            }
        }
    }

    @Override
    public void close() throws Exception {
        if (parser != null && processingSession == null) {
            parser.close();
        }
        if (bytecodeCompiler != null) {
            bytecodeCompiler.close();
        }
    }

    @Override
    public boolean process(Set<? extends TypeElement> annotations, RoundEnvironment roundEnv) {
        javaVisitorContext.newRound();
        if (roundEnv.processingOver()) {
            if (parser != null && processingSession == null) {
                parser.close();
            }
            return false;
        }
        if (annotations.isEmpty()) {
            return false;
        }

        for (TypeElement annotation : annotations) {
            if (PYTHON_APPLICATION_ANNOTATION.equals(annotation.getQualifiedName().toString())) {
                processPythonApplications(roundEnv);
            }
        }
        return false;
    }

    private void processPythonApplications(RoundEnvironment roundEnv) {
        TypeElement pythonApplication = processingEnv.getElementUtils().getTypeElement(PYTHON_APPLICATION_ANNOTATION);
        if (pythonApplication == null) {
            return;
        }
        Set<? extends Element> elements = roundEnv.getElementsAnnotatedWith(pythonApplication);

        for (Element element : elements) {
            if (element instanceof TypeElement typeElement) {
                PythonApplicationValues values = readPythonApplicationValues(element).orElse(null);
                if (values != null) {
                    initializeParser();
                    processAnnotation(typeElement, values);
                }
            }
        }
    }

    private void initializeParser() {
        if (parser == null) {
            try (var _ = CompilationProfiler.span(profiler, "python.graalpy-context")) {
                parser = processingSession == null
                    ? new PythonAstParser(classLoader, incrementalSources != null)
                    : processingSession.parser(classLoader, incrementalSources != null);
            }
        }
        parser.pytestRoots(PytestAssertionRewriting.roots(processingEnv.getOptions().get(PYTEST_PATH_OPTION)));
    }

    private void processAnnotation(TypeElement element, PythonApplicationValues values) {
        long started = PipelineTimings.start();
        try {
            processAnnotationTimed(element, values);
        } finally {
            PipelineTimings.stop(PipelineTimings.PROCESSOR, started);
        }
    }

    private void processAnnotationTimed(TypeElement element, PythonApplicationValues values) {
        writtenVfsPaths.clear();
        pendingBytecode.clear();
        markedPackages.clear();
        try {
            ClassElement originatingElement = javaVisitorContext.getRequiredClassElement(
                element.getQualifiedName().toString(),
                javaVisitorContext.getElementAnnotationMetadataFactory()
            );
            PythonEnvironment environment = null;
            // Transform the code for processing (to detect Micronaut annotations)
            List<PythonAstParser.TransformResult> transformedList;
            try (var _ = CompilationProfiler.span(profiler, "python.transform")) {
                transformedList = applyASTTransforms(values, originatingElement);
            }
            CompilationProfiler.increment(profiler, "python.transformed-sources", transformedList.size());
            // Extract decorators from the code
            if (transformedList.isEmpty()) {
                // a source set holding only package markers still contributes their packages
                if (!markedPackages.isEmpty() && StringUtils.isEmpty(values.code()) && (incrementalSources == null || processAggregatingVisitors)) {
                    StringBuilder filesList = new StringBuilder();
                    try (var _ = CompilationProfiler.span(profiler, "python.vfs")) {
                        writeMarkedPackageInitialisers(filesList, new HashSet<>(), originatingElement);
                    }
                    try (var _ = CompilationProfiler.span(profiler, "python.manifest")) {
                        writeFilesList(filesList, originatingElement);
                    }
                }
                return;
            }
            try (var _ = CompilationProfiler.span(profiler, "python.source-visitors")) {
                processPythonSourceVisitors(transformedList, values);
            }
            reportDiagnostics(
                transformedList.stream().flatMap(transformResult -> transformResult.validationErrors().stream()).toList(),
                transformedList,
                element,
                originatingElement
            );

            // Then parse the transformed code
            String[] srcDirs = values.src();
            boolean hasSrcDirs = srcDirs != null && srcDirs.length != 0;
            if (hasSrcDirs) {
                environment = parseModel(transformedList, srcDirs, originatingElement);
                reportDiagnostics(environment.diagnostics(), transformedList, element, originatingElement);
            }

            StringBuilder filesList = new StringBuilder();
            Set<String> initialisedPackages = new HashSet<>();
            boolean processSharedOutputs = incrementalSources == null || processAggregatingVisitors;
            try (var _ = CompilationProfiler.span(profiler, "python.vfs")) {
                if (StringUtils.isNotEmpty(values.code())) {
                    PythonAstParser.TransformResult transformResult = transformedList.get(0);
                    String mainPy = transformResult.originalSource().getCharacters().toString();
                    writeApplicationPythonToVfs(
                        filesList,
                        APPLICATION_LAUNCHER_PATH,
                        mainPy,
                        transformResult,
                        originatingElement
                    );
                } else {
                    if (hasSrcDirs) {
                        // source mode, so we need to write out each source to META-INF
                        Map<PathEntry, List<String>> allModules = new LinkedHashMap<>();
                        for (PythonAstParser.TransformResult transformResult : transformedList) {
                            Source source = transformResult.originalSource();
                            // a source outside every source directory was already rejected by the parser
                            for (String configuredSrcDir : srcDirs) {
                                String srcDir = normalizeResourcePath(configuredSrcDir);
                                String path = normalizeResourcePath(source.getPath());
                                int i = path.indexOf(srcDir);
                                if (i == -1) {
                                    continue;
                                }
                                if (i > 0) {
                                    path = path.substring(i + srcDir.length() + 1);
                                }

                                if (!srcDir.isEmpty() && path.startsWith(srcDir)) {
                                    path = path.substring(srcDir.length() + 1);
                                }
                                String targetSource = APPLICATION_SRC_PATH + path;
                                List<String> classNames = importedClassNames(transformResult, environment);
                                if (processSharedOutputs && !classNames.isEmpty()) {
                                    // has classes
                                    int parentIndex = path.lastIndexOf('/');
                                    if (parentIndex > -1) {
                                        String parentPath = path.substring(0, parentIndex + 1);
                                        allModules.computeIfAbsent(new PathEntry(parentPath, path.substring(parentIndex)), k -> new ArrayList<>())
                                            .addAll(classNames);
                                    } else {
                                        allModules.computeIfAbsent(new PathEntry("", path), k -> new ArrayList<>())
                                            .addAll(classNames);
                                    }
                                }
                                if (isAffectedSource(source)) {
                                    writeApplicationPythonToVfs(
                                        filesList,
                                        targetSource,
                                        source.getCharacters().toString(),
                                        transformResult,
                                        originatingElement
                                    );
                                }
                            }
                        }

                        if (processSharedOutputs) {
                            TreeSet<String> byParent = allModules.keySet().stream().map(pe -> pe.parent)
                                .collect(Collectors.toCollection(TreeSet::new));
                            for (String parent : byParent) {
                                // the root contributes to the launcher (__main__.py), a package to its initialiser
                                boolean root = StringUtils.isEmpty(parent);
                                StringBuilder membersContent = new StringBuilder();
                                List<Map.Entry<PathEntry, List<String>>> entries = allModules.entrySet().stream()
                                    .filter(entry -> entry.getKey().parent.equals(parent))
                                    .toList();
                                List<String> members = new ArrayList<>();
                                // the module defining each member, bound before the imports so the package initialiser
                                // can serve a sibling to a module importing it from the package while this module imports
                                StringBuilder memberModules = new StringBuilder("__micronaut_member_modules__ = {");
                                for (Map.Entry<PathEntry, List<String>> entry : entries) {
                                    List<String> types = entry.getValue();
                                    String moduleName = NameUtils.filename(entry.getKey().filename);
                                    for (String type : types) {
                                        membersContent.append(root ? "from " : RELATIVE_IMPORT_PREFIX).append(moduleName).append(IMPORT_SEPARATOR).append(type).append('\n');
                                        if (!members.isEmpty()) {
                                            memberModules.append(", ");
                                        }
                                        memberModules.append('"').append(type).append("\": \"").append(moduleName).append('"');
                                        members.add(type);
                                    }
                                }
                                membersContent.insert(0, memberModules.append("}\n").toString());
                                writePackageMembers(filesList, APPLICATION_SRC_PATH + parent, root, new PackageContribution(membersContent, members), initialisedPackages, originatingElement);
                            }
                            writeMarkedPackageInitialisers(filesList, initialisedPackages, originatingElement);
                        }
                    }
                }
            }

            // Create processing environment and visitor context
            PythonProcessingEnvironment processingEnvironment =
                new PythonProcessingEnvironment(environment, javaVisitorContext, element);

            // Every class of the compilation is modelled and registered: check the Python code against
            // the Java types it uses, and stop before any stub is generated when the check fails
            reportDiagnostics(parser.typeCheck(processingEnvironment.visitorContext()), transformedList, element, originatingElement);
            planStaticCompilation(processingEnvironment, transformedList, element, originatingElement);
            compilePendingBytecode(processingEnvironment, originatingElement);

            Map<String, String> allDecorators = new LinkedHashMap<>();
            Map<String, List<Map<String, String>>> allImports = new LinkedHashMap<>();
            Set<String> allFacades = new TreeSet<>();
            for (PythonAstParser.TransformResult transformResult : transformedList) {
                allFacades.addAll(transformResult.facades());

                Map<String, String> decorators = transformResult.decorators();
                if (profiler != null) {
                    // the decorator source every source renders for each imported annotation: the merged
                    // map below keeps one per annotation
                    profiler.count("python.decorator-entries", decorators.size());
                    profiler.count("python.decorator-chars", decorators.values().stream().mapToLong(String::length).sum());
                }
                allDecorators.putAll(decorators);

                Map<String, List<Map<String, String>>> javaClassImports = transformResult.javaClassImports();
                javaClassImports.forEach((pkg, imports) -> {
                    allImports.computeIfAbsent(pkg, (k) -> new ArrayList<>())
                        .addAll(imports);
                });

            }
            if (processSharedOutputs) {
                try (var _ = CompilationProfiler.span(profiler, "python.manifest")) {
                    List<ResolvedModule> facades = resolveFacades(allFacades, originatingElement);
                    writeJavaImportsManifest(filesList, allDecorators, allImports, facades,
                        collectDataclasses(processingEnvironment), originatingElement);
                    writeJavaInstanceMembers(collectJavaInstanceMembers(allImports, facades, processingEnvironment), originatingElement);
                    writeFacadeModules(filesList, facades, originatingElement);
                    writeFilesList(filesList, originatingElement);
                }
                try (var _ = CompilationProfiler.span(profiler, "python.functional-interfaces")) {
                    generateFunctionalInterfaceProvider(allImports, processingEnvironment, originatingElement);
                }
            }
            CompilationProfiler.increment(profiler, "python.unique-decorators", allDecorators.size());

            // Run type element visitor processing
            ClassLoader effectiveClassLoader = this.classLoader != null
                ? this.classLoader : PythonAnnotationProcessor.class.getClassLoader();
            Predicate<ClassElement> affectedElements = affectedElements(transformedList, srcDirs);
            if (processAggregatingVisitors) {
                try (var _ = CompilationProfiler.span(profiler, "python.visitors.aggregating")) {
                    PythonTypeElementVisitorProcessor aggregatingVisitors =
                        new PythonTypeElementVisitorProcessor(effectiveClassLoader, io.micronaut.inject.visitor.TypeElementVisitor.VisitorKind.AGGREGATING);
                    aggregatingVisitors.init(processingEnvironment);
                    aggregatingVisitors.process(
                        processingEnvironment,
                        element1 -> true,
                        incrementalSources == null,
                        false
                    );
                }
            }
            try (var _ = CompilationProfiler.span(profiler, "python.visitors.isolating")) {
                PythonTypeElementVisitorProcessor isolatingVisitors =
                    new PythonTypeElementVisitorProcessor(effectiveClassLoader, io.micronaut.inject.visitor.TypeElementVisitor.VisitorKind.ISOLATING);
                isolatingVisitors.init(processingEnvironment);
                isolatingVisitors.process(
                    processingEnvironment,
                    affectedElements,
                    incrementalSources != null,
                    true
                );
            }

            // Process bean definitions for Python classes
            try (var _ = CompilationProfiler.span(profiler, "python.bean-definitions")) {
                var beanDefinitionProcessor = new PythonBeanDefinitionProcessor();
                beanDefinitionProcessor.processBeanDefinitions(processingEnvironment, affectedElements);
            }
            if (profiler != null) {
                profiler.count("python.classes", environment.classes().size());
                profiler.count("python.decorators", environment.decorators().size());
            }

            // Invoke callback for each class element if callback is set
            if (classElementCallback != null) {
                processingEnvironment.classes().values().forEach(classElementCallback);
            }

            // The visitor context is now ready for use by Micronaut's type visitors
            note("Successfully processed Python environment with " +
                environment.classes().size() + " classes and " +
                environment.decorators().size() + " decorators");

        } catch (io.micronaut.python.compiler.PyronautCompilerException e) {
            throw e;
        } catch (ProcessingException e) {
            String ls = System.lineSeparator();
            io.micronaut.inject.ast.Element el = e.getElement();
            // the message is not a format string: a Python message may well contain a percent sign
            if (el != null) {
                String description = el.getDescription(true);
                error("%s", e.getMessage() + ls + ls + " -> " + description + ls + ls);
            } else {
                error("%s", e.getMessage());
            }
        } catch (Exception e) {
            StringWriter sw = new StringWriter();
            PrintWriter pw = new PrintWriter(sw);
            e.printStackTrace(pw);
            String stacktrace = sw.toString();
            error("Failed Trace: %s", stacktrace);
            error("Fatal error processing Python code: %s", e.getMessage());
        }
    }

    private boolean isAffectedSource(Source source) {
        if (incrementalSources == null) {
            return true;
        }
        String path = source.getPath();
        if (path == null) {
            return false;
        }
        Path sourcePath = Path.of(path).toAbsolutePath().normalize();
        if (incrementalSources.contains(sourcePath.toString())) {
            return true;
        }
        for (String incrementalSource : incrementalSources) {
            try {
                if (Files.isSameFile(sourcePath, Path.of(incrementalSource))) {
                    return true;
                }
            } catch (IOException ignored) {
                // A missing source cannot be an affected source being processed.
            }
        }
        return false;
    }

    private Predicate<ClassElement> affectedElements(List<PythonAstParser.TransformResult> transformedList,
                                                     String[] srcDirs) {
        if (incrementalSources == null) {
            return ignored -> true;
        }
        Set<String> names = new LinkedHashSet<>();
        for (PythonAstParser.TransformResult transformed : transformedList) {
            Source source = transformed.originalSource();
            if (!isAffectedSource(source)) {
                continue;
            }
            String packageName = PYTHON_LANGUAGE;
            for (String srcDir : srcDirs) {
                if (source.getPath() != null && PythonAstParser.isWithinSourceDir(srcDir, source.getPath())) {
                    packageName = PythonAstParser.getPackageNameOfSource(srcDir, source);
                    break;
                }
            }
            for (String className : transformed.allClassNames()) {
                names.add(packageName + '.' + className);
            }
            String sourceName = source.getName();
            if (sourceName.endsWith(".py")) {
                sourceName = sourceName.substring(0, sourceName.length() - ".py".length());
            }
            if (!sourceName.isEmpty()) {
                // the Java class of the module, named as the parser names it (widget.py defining Widget is WidgetModule)
                names.add(packageName + '.' + ScriptDef.toJavaClassName(sourceName, transformed.allClassNames()));
            }
        }
        return element -> names.contains(element.getName());
    }

    /**
     * Builds the model of the transformed sources.
     */
    private PythonEnvironment parseModel(List<PythonAstParser.TransformResult> transformedList,
                                         String[] srcDirs,
                                         ClassElement originatingElement) {
        try (var _ = CompilationProfiler.span(profiler, "python.model")) {
            PythonAstParser.ParsedModel model = parser.parseTransformedModel(
                transformedList,
                Arrays.asList(srcDirs),
                javaVisitorContext,
                typeCheckConfiguration(),
                staticCompilationConfiguration()
            );
            PythonEnvironment environment = model.environment();
            Map<String, ClassDef> retained = PythonClassExclusions.retain(
                environment.classes(),
                processingEnv.getOptions().get(PythonClassExclusions.OPTION)
            );
            Set<String> excludedTypes = new HashSet<>(environment.classes().keySet());
            excludedTypes.removeAll(retained.keySet());
            generatedTypeSources.putAll(generatedTypeSources(transformedList, model.typeSources(), excludedTypes));
            if (retained.size() == environment.classes().size()) {
                return environment;
            }
            // the problems found in the excluded classes' sources are reported all the same
            return new PythonEnvironment(
                retained,
                environment.scripts(),
                environment.decorators(),
                environment.shadowedTypes(),
                environment.diagnostics(),
                environment.context()
            );
        } catch (ProcessingException e) {
            throw e;
        } catch (Exception e) {
            throw new ProcessingException(originatingElement, "Error parsing transformed python code: " + (e.getMessage() != null ? e.getMessage() : e.toString()));
        }
    }

    /**
     * The source each generated Java type is built from, by the path of the original source file: a transformed
     * source can report its path percent-encoded ({@code %C3%A9clair.py} for {@code éclair.py}), while incremental
     * compilation keys a source by its file. A class left out of the generation is not a generated type.
     *
     * @param transformedList The transformed sources the parser was handed
     * @param typeSources The source of each generated type, by the path the parsed source reports
     * @param excludedTypes The classes left out of the generation
     * @return The source of each generated type, by the path of its file
     */
    static Map<String, String> generatedTypeSources(List<PythonAstParser.TransformResult> transformedList,
                                                    Map<String, String> typeSources,
                                                    Set<String> excludedTypes) {
        Map<String, String> originalPaths = new HashMap<>();
        for (PythonAstParser.TransformResult transformed : transformedList) {
            originalPaths.put(sourcePath(transformed.transformedSource()), sourcePath(transformed.originalSource()));
        }
        Map<String, String> generated = new LinkedHashMap<>();
        typeSources.forEach((type, source) -> {
            if (!excludedTypes.contains(type)) {
                generated.put(type, originalPaths.getOrDefault(source, source));
            }
        });
        return generated;
    }

    /**
     * The path of a source as the parser records it: its file, or its name when it has none.
     */
    private static String sourcePath(Source source) {
        String path = source.getPath();
        return path != null ? path : source.getName();
    }

    /**
     * Decides which function bodies could be compiled statically, hands every decision to the
     * callback, writes the report when a directory is configured, and reports the explicit
     * switches that cannot be honoured.
     */
    private void planStaticCompilation(PythonProcessingEnvironment processingEnvironment,
                                       List<PythonAstParser.TransformResult> transformedList,
                                       TypeElement element,
                                       ClassElement originatingElement) {
        StaticCompilationConfiguration configuration = staticCompilationConfiguration();
        StaticCompilationPlan plan = parser.staticPlan(processingEnvironment.visitorContext()).withTrace(configuration.trace());
        processingEnvironment.staticCompilationPlan().set(plan);
        // a module without a generated class gets one for the functions it compiles into static methods
        for (ScriptDef script : parser.staticScripts()) {
            processingEnvironment.addScript(script);
            if (script.span() != null) {
                // its class is built from the module, which incremental compilation records as the owner of its class files
                String simpleName = script.javaSimpleName();
                String typeName = StringUtils.isEmpty(script.packageName()) ? simpleName : script.packageName() + '.' + simpleName;
                generatedTypeSources.putIfAbsent(typeName, script.span().path());
            }
        }
        boolean planned = configuration.mode() != StaticCompilationMode.OFF || !plan.decisions().isEmpty();
        if (!planned && plan.diagnostics().isEmpty()) {
            return;
        }
        // in mode off a CompileStatic text records every function, EXCLUDED: the note is for a compilation that compiles
        boolean compiles = configuration.mode() != StaticCompilationMode.OFF
            || plan.decisions().stream().anyMatch(decision -> decision.outcome() == StaticCompilationDecision.Outcome.COMPILED);
        if (compiles && !experimentalNoteGiven) {
            // once per compilation, whatever the number of rounds and applications
            experimentalNoteGiven = true;
            note("Static compilation of Python is experimental and in use (%s): the compiled bodies run as Java, with Python semantics reproduced by the compiler. %s; @CompileStatic(False) keeps a function in Python.",
                configuration.mode() == StaticCompilationMode.OFF ? "switched on by CompileStatic" : "mode " + configuration.mode().optionValue(),
                configuration.reportDirectory() != null
                    ? "Review the decisions in " + configuration.reportDirectory()
                    : "Set " + StaticCompilationMode.REPORT_OPTION + " to write the report of the decisions");
        }
        if (staticDecisionCallback != null) {
            plan.decisions().forEach(staticDecisionCallback);
        }
        if (planned && configuration.reportDirectory() != null) {
            // an incremental build planned the affected sources: the ones it was given and the ones
            // it transformed, so a source whose functions are gone loses its previous decisions
            Set<String> plannedSources = null;
            if (incrementalSources != null) {
                plannedSources = new HashSet<>(incrementalSources);
                for (PythonAstParser.TransformResult transformResult : transformedList) {
                    plannedSources.add(PythonAstParser.sourcePathOf(transformResult.originalSource()));
                }
                for (StaticCompilationDecision decision : plan.decisions()) {
                    if (decision.sourcePath() != null) {
                        plannedSources.add(decision.sourcePath());
                    }
                }
            }
            boolean incremental = plannedSources != null;
            Path reportDirectory = configuration.reportDirectory().toAbsolutePath().normalize();
            if (!reportDirectories.add(reportDirectory) && plannedSources == null) {
                // an earlier element of this compilation wrote to the same directory: keep its decisions
                plannedSources = new HashSet<>();
                for (PythonAstParser.TransformResult transformResult : transformedList) {
                    plannedSources.add(PythonAstParser.sourcePathOf(transformResult.originalSource()));
                }
                for (StaticCompilationDecision decision : plan.decisions()) {
                    if (decision.sourcePath() != null) {
                        plannedSources.add(decision.sourcePath());
                    }
                }
            }
            try {
                StaticCompilationReport.write(reportDirectory, configuration.mode(), plan.decisions(), plannedSources, incremental);
            } catch (UncheckedIOException e) {
                IOException cause = e.getCause();
                throw new ProcessingException(originatingElement, "Cannot write the static compilation report to the directory ["
                    + reportDirectory + "] given by the option " + StaticCompilationMode.REPORT_OPTION + ": "
                    + (cause.getMessage() != null ? cause.getMessage() : cause.toString()));
            }
        }
        reportDiagnostics(plan.diagnostics(), transformedList, element, originatingElement);
    }

    /**
     * Reports every problem found in the Python sources, rendered with its location and an excerpt of
     * the source, and fails the processing when any of them is an error. Every problem is reported,
     * not only the first one, so a build shows all of them at once.
     */
    private void reportDiagnostics(List<PythonDiagnostic> diagnostics,
                                   List<PythonAstParser.TransformResult> transformedList,
                                   TypeElement element,
                                   ClassElement originatingElement) {
        if (diagnostics.isEmpty()) {
            return;
        }
        Map<String, CharSequence> sources = new HashMap<>();
        for (PythonAstParser.TransformResult transformResult : transformedList) {
            Source source = transformResult.originalSource();
            sources.put(PythonAstParser.sourcePathOf(source), source.getCharacters());
        }
        int errors = 0;
        for (PythonDiagnostic diagnostic : diagnostics) {
            if (diagnosticCallback != null) {
                diagnosticCallback.accept(diagnostic);
            }
            String rendered = PythonDiagnostics.render(diagnostic, sources::get);
            if (diagnostic.isError()) {
                errors++;
                error(element, "%s", rendered);
            } else {
                warning(element, "%s", rendered);
            }
        }
        if (errors > 0) {
            throw new ProcessingException(originatingElement, "Python processing found " + errors + (errors == 1 ? " error" : " errors"));
        }
    }

    private void processPythonSourceVisitors(List<PythonAstParser.TransformResult> transformedList,
                                             PythonApplicationValues values) {
        if (pythonSourceVisitors.isEmpty()) {
            return;
        }
        for (PythonAstParser.TransformResult transformed : transformedList) {
            Source source = transformed.originalSource();
            String packageName = "";
            for (String srcDir : values.src()) {
                if (source.getPath() == null || PythonAstParser.isWithinSourceDir(srcDir, source.getPath())) {
                    packageName = PythonAstParser.getPackageNameOfSource(srcDir, source);
                    break;
                }
            }
            PythonSource pythonSource = new PythonSource(source.getName(), packageName, parser.extractCalls(source));
            for (PythonSourceVisitor visitor : pythonSourceVisitors) {
                visitor.visit(pythonSource, javaVisitorContext);
            }
        }
        for (PythonSourceVisitor visitor : pythonSourceVisitors) {
            visitor.finish(javaVisitorContext);
        }
    }

    private List<PythonAstParser.TransformResult> applyASTTransforms(PythonApplicationValues values, ClassElement originatingElement) {
        // Process inline code if provided
        String code = values.code();
        if (!code.isEmpty()) {
            // Transform the source code first
            try {
                return parser.transform(javaVisitorContext, Source.create(PYTHON_LANGUAGE, code));
            } catch (Exception e) {
                throw new ProcessingException(originatingElement, "Error transforming python code: " + e.getMessage(), e);
            }

        } else {
            // Process directory scanning if provided
            String[] srcDirs = values.src();
            List<Source> sources = new ArrayList<>();
            if (srcDirs != null) {
                for (var srcDir : srcDirs) {
                    Path directory = Paths.get(srcDir);
                    if (Files.isDirectory(directory)) {
                        // the sources of a directory in the order of their paths, not the order the file system lists them
                        // in, which differs between file systems: the modules of a compilation are checked, planned and
                        // generated in this order, so the same sources give the same output everywhere
                        Map<String, Path> files = new TreeMap<>();
                        try {
                            Files.walkFileTree(directory, new SimpleFileVisitor<>() {
                                @Override
                                public @NotNull FileVisitResult preVisitDirectory(@NotNull Path dir,
                                                                                  @NotNull BasicFileAttributes attrs)
                                    throws IOException {
                                    if (Files.isHidden(dir) || dir.toFile().getName().startsWith(".")) {
                                        return FileVisitResult.SKIP_SUBTREE;
                                    }
                                    return super.preVisitDirectory(dir, attrs);
                                }

                                @Override
                                public @NotNull FileVisitResult visitFile(@NotNull Path file,
                                                                          @NotNull BasicFileAttributes attrs)
                                    throws IOException {
                                    if (file.toString().endsWith(".py")) {
                                        var relative = directory.relativize(file).toString().replace(file.getFileSystem().getSeparator(), "/");
                                        if (relative.equals("setup.py")) {
                                            // temporary workaround
                                            return FileVisitResult.CONTINUE;
                                        }
                                        if (PACKAGE_INITIALISER.equals(file.getFileName().toString())) {
                                            // the compiler generates the initialiser of every package, which merges the
                                            // classes each compilation contributes to it; an initialiser holding nothing
                                            // but a docstring only marks the package and is left to the generated one
                                            String problem = parser.packageMarkerProblem(Files.readAllBytes(file), relative);
                                            if (problem != null) {
                                                throw new ProcessingException(originatingElement, customPackageInitialiserMessage(relative, problem));
                                            }
                                            int parentEnd = relative.lastIndexOf('/');
                                            if (parentEnd > 0) {
                                                markedPackages.add(relative.substring(0, parentEnd + 1));
                                            }
                                            return FileVisitResult.CONTINUE;
                                        }
                                        files.put(relative, file);
                                    }
                                    return FileVisitResult.CONTINUE;
                                }
                            });
                            for (Path file : files.values()) {
                                sources.add(Source.newBuilder(PYTHON_LANGUAGE, file.toFile()).build());
                            }
                        } catch (IOException e) {
                            throw new ProcessingException(originatingElement, "Error processing python code in directory [" + directory + "]: " + e.getMessage());
                        }
                    } else {
                        throw new ProcessingException(originatingElement, "Source directory does not exist: " + srcDir);
                    }
                }
            } else {
                throw new ProcessingException(originatingElement, "Source directories are not set.");
            }
            return parser.transform(
                javaVisitorContext,
                Arrays.asList(srcDirs),
                selectTransformSources(sources).toArray(new Source[0])
            );
        }
    }

    /**
     * The failure for a package {@code __init__.py} with code of its own, which would replace the
     * initialiser the compiler generates for the package.
     *
     * @param relative The path of the initialiser relative to its source directory
     * @param problem Why the initialiser does not only mark its package ({@code "contains code"} or a syntax error)
     * @return The message
     */
    static String customPackageInitialiserMessage(String relative, String problem) {
        return "Custom __init__.py files are not supported in Pyronaut applications: [" + relative + "] " + problem + ". " +
            "Micronaut generates the __init__.py of every package, which already exports each top-level class of the package's modules " +
            "(from pkg import Class works without an initialiser). An __init__.py that is empty or holds only a docstring, pass or from __future__ imports is accepted. " +
            "Move the code of [" + relative + "] into a module of the package, for example functions and constants into a module " +
            "imported by name, and package start-up work into a bean.";
    }

    final List<Source> selectTransformSources(List<Source> sources) {
        if (incrementalSources == null || processAggregatingVisitors) {
            return sources;
        }
        return sources.stream().filter(this::isAffectedSource).toList();
    }

    private Optional<PythonApplicationValues> readPythonApplicationValues(Element element) {
        AnnotationMirror mirror = getAnnotationMirror(element, PYTHON_APPLICATION_ANNOTATION);
        if (mirror == null) {
            return Optional.empty();
        }

        Map<String, AnnotationValue> values = new LinkedHashMap<>();
        for (Map.Entry<? extends ExecutableElement, ? extends AnnotationValue> e : processingEnv.getElementUtils().getElementValuesWithDefaults(mirror).entrySet()) {
            values.put(e.getKey().getSimpleName().toString(), e.getValue());
        }

        String code = getString(values.get("code"));
        String[] src = resolveSourceDirectories(getStringArray(values.get("src")));
        return Optional.of(new PythonApplicationValues(code, src));
    }

    /**
     * Resolves the configured source directories against the {@link #SOURCE_ROOT_OPTION} directory, or the
     * working directory when the option is absent. A build tool can then compile a relative directory into
     * the {@code @PythonApplication} annotation, which keeps the compiled output free of absolute paths,
     * while the processor keeps matching the absolute paths of the parsed sources against absolute roots.
     *
     * @param src The configured source directories
     * @return The absolute source directories
     */
    private String[] resolveSourceDirectories(String[] src) {
        if (src == null) {
            return null;
        }
        String root = processingEnv.getOptions().get(SOURCE_ROOT_OPTION);
        Path base = root == null || root.isBlank() ? Paths.get("") : Paths.get(root);
        String[] resolved = new String[src.length];
        for (int i = 0; i < src.length; i++) {
            String directory = src[i];
            resolved[i] = directory == null || directory.isBlank()
                ? directory
                : base.resolve(directory).toAbsolutePath().normalize().toString();
        }
        return resolved;
    }

    private static AnnotationMirror getAnnotationMirror(Element element, String annotationFqcn) {
        for (AnnotationMirror am : element.getAnnotationMirrors()) {
            Element annotationElement = am.getAnnotationType().asElement();
            if (annotationElement instanceof TypeElement te && annotationFqcn.equals(te.getQualifiedName().toString())) {
                return am;
            }
        }
        return null;
    }

    private static String getString(AnnotationValue value) {
        if (value == null) {
            return "";
        }
        Object v = value.getValue();
        return v instanceof String s ? s : String.valueOf(v);
    }

    private static String[] getStringArray(AnnotationValue value) {
        if (value == null) {
            return null;
        }
        Object v = value.getValue();
        if (v instanceof List<?> list) {
            List<String> out = new ArrayList<>(list.size());
            for (Object o : list) {
                if (o instanceof AnnotationValue av) {
                    Object vv = av.getValue();
                    if (vv instanceof String s) {
                        out.add(s);
                    }
                }
            }
            return out.toArray(String[]::new);
        }
        if (v instanceof String s) {
            return new String[]{s};
        }
        return null;
    }

    private void writePythonToVfs(StringBuilder filesList,
                                  String filePath,
                                  String content,
                                  ClassElement originatingElement) {
        boolean unchanged = writePythonSourceToVfs(filesList, filePath, content, originatingElement);

        if (!compilePythonBytecode || unchanged) {
            return;
        }
        try (var _ = CompilationProfiler.span(profiler, "python.bytecode")) {
            PythonBytecodeCompiler.Result result = bytecodeCompiler().compile(content, filePath);
            writePythonBytecodeToVfs(filesList, filePath, result, originatingElement);
        } catch (ProcessingException e) {
            throw e;
        } catch (Exception e) {
            throw new ProcessingException(originatingElement, "Failed to compile Python bytecode for [" + filePath + "]: " + e.getMessage(), e);
        }
    }

    private void writeApplicationPythonToVfs(StringBuilder filesList,
                                             String filePath,
                                             String content,
                                             PythonAstParser.TransformResult transformResult,
                                             ClassElement originatingElement) {
        writePythonSourceToVfs(filesList, filePath, content, originatingElement);
        // the bytecode is compiled from the runtime tree once the static compilation plan has
        // rewritten the compiled functions of the tree to delegate to their Java bodies
        pendingBytecode.add(new PendingBytecode(filesList, filePath, transformResult));
    }

    /**
     * Rewrites the compiled functions of every runtime tree to delegate to their Java bodies, then
     * compiles the bytecode of the sources that need it.
     */
    private void compilePendingBytecode(PythonProcessingEnvironment processingEnvironment, ClassElement originatingElement) {
        long started = PipelineTimings.start();
        try {
            compilePendingBytecodeTimed(processingEnvironment, originatingElement);
        } finally {
            PipelineTimings.stop(PipelineTimings.BYTECODE, started);
        }
    }

    private void compilePendingBytecodeTimed(PythonProcessingEnvironment processingEnvironment, ClassElement originatingElement) {
        StaticCompilationPlan plan = processingEnvironment.staticCompilationPlan().get();
        for (PendingBytecode pending : pendingBytecode) {
            if (plan != null && !plan.bodies().isEmpty()) {
                parser.applyStaticDelegation(pending.transformResult(), plan);
            }
            if (!compilePythonBytecode && !parser.requiresRuntimeBytecode(pending.transformResult())) {
                continue;
            }
            try (var _ = CompilationProfiler.span(profiler, "python.bytecode")) {
                PythonBytecodeCompiler.Result result = parser.compileRuntimeBytecode(
                    pending.transformResult(),
                    runtimeFilename(pending.filePath())
                );
                writePythonBytecodeToVfs(pending.filesList(), pending.filePath(), result, originatingElement);
            } catch (ProcessingException e) {
                throw e;
            } catch (Exception e) {
                throw new ProcessingException(originatingElement, "Failed to compile mapped Python bytecode for [" + pending.filePath() + "]: " + e.getMessage(), e);
            }
        }
        pendingBytecode.clear();
    }

    private boolean writePythonSourceToVfs(StringBuilder filesList,
                                           String filePath,
                                           String content,
                                           ClassElement originatingElement) {
        if (!writtenVfsPaths.add(filePath)) {
            // Surfaced here instead of as the opaque "Output stream or writer has already been opened" IOException
            throw new ProcessingException(
                originatingElement,
                "Python source [" + (filePath.startsWith(APPLICATION_SRC_PATH) ? filePath.substring(APPLICATION_SRC_PATH.length()) : filePath)
                    + "] is written twice: an application "
                    + "module and a module generated for an imported Java package or annotation map to the same file; rename the application module."
            );
        }
        boolean unchanged = writeMetaInfFile(filePath, content, originatingElement);
        filesList.append("/META-INF/").append(filePath).append('\n');
        return unchanged;
    }

    /**
     * Writes a file under {@code META-INF}, leaving one whose content is unchanged untouched.
     *
     * @return Whether the content is unchanged
     */
    private boolean writeMetaInfFile(String filePath, String content, ClassElement originatingElement) {
        var generatedFile = javaVisitorContext.visitMetaInfFile(filePath, originatingElement).orElse(null);
        if (generatedFile == null) {
            return false;
        }
        try {
            boolean unchanged = false;
            if (outputDirectory != null) {
                Path existingFile = outputDirectory.resolve("META-INF").resolve(filePath);
                unchanged = Files.isRegularFile(existingFile) && content.equals(Files.readString(existingFile));
            }
            if (unchanged) {
                generatedFile.getTextContent();
            } else {
                try (var writer = generatedFile.openWriter()) {
                    writer.write(content);
                }
            }
            return unchanged;
        } catch (IOException e) {
            throw new ProcessingException(originatingElement, "Failed to write [" + filePath + "]: " + e.getMessage(), e);
        }
    }

    private PythonBytecodeCompiler bytecodeCompiler() {
        if (bytecodeCompiler == null) {
            bytecodeCompiler = parser.bytecodeCompiler();
        }
        return bytecodeCompiler;
    }

    private void writePythonBytecodeToVfs(StringBuilder filesList,
                                          String sourcePath,
                                          PythonBytecodeCompiler.Result result,
                                          ClassElement originatingElement) {
        String bytecodePath = cacheFilePath(sourcePath, result.cachePath());
        boolean unchanged = false;
        if (outputDirectory != null) {
            Path existingFile = outputDirectory.resolve("META-INF").resolve(bytecodePath);
            try {
                unchanged = Files.isRegularFile(existingFile) && Arrays.equals(result.bytes(), Files.readAllBytes(existingFile));
            } catch (IOException e) {
                throw new ProcessingException(originatingElement, "Failed to read Python bytecode from [" + bytecodePath + "]: " + e.getMessage(), e);
            }
        }
        boolean bytecodeUnchanged = unchanged;
        javaVisitorContext.visitMetaInfFile(bytecodePath, originatingElement)
            .ifPresent(bytecodeFile -> {
                try {
                    if (bytecodeUnchanged) {
                        // Opening the existing output records it for incremental compilation.
                        bytecodeFile.openInputStream().close();
                    } else {
                        try (var output = bytecodeFile.openOutputStream()) {
                            output.write(result.bytes());
                        }
                    }
                } catch (IOException e) {
                    throw new ProcessingException(originatingElement, "Failed to write Python bytecode to [" + bytecodePath + "]: " + e.getMessage(), e);
                }
            });
        filesList.append("/META-INF/").append(bytecodePath).append('\n');
    }

    private static String runtimeFilename(String filePath) {
        String relativePath = filePath.substring(APPLICATION_PATH.length());
        return "/graalpy_vfs/" + relativePath;
    }

    /**
     * The docstring line of a curated module.
     *
     * @param documentation The documentation of the module
     * @return The docstring statement, with its line break
     */
    static String facadeDocstring(String documentation) {
        // every quote is escaped: a quote that ends the documentation would otherwise run into the closing quotes
        return "\"\"\"" + documentation.replace("\\", "\\\\").replace("\"", "\\\"") + "\"\"\"\n";
    }

    static String normalizeResourcePath(String path) {
        return path.replace('\\', '/');
    }

    static String cacheFilePath(String sourcePath, String cachePath) {
        cachePath = normalizeResourcePath(cachePath);
        int sourceSeparator = sourcePath.lastIndexOf('/');
        int cacheSeparator = cachePath.lastIndexOf('/');
        String parent = sourceSeparator == -1 ? "" : sourcePath.substring(0, sourceSeparator + 1);
        String cacheFile = cacheSeparator == -1 ? cachePath : cachePath.substring(cacheSeparator + 1);
        return parent + "__pycache__/" + cacheFile;
    }

    /**
     * Writes the members a compilation contributes to a package, or to the launcher at the root of
     * the sources, and the initialiser (or launcher) merging the contributions of every compilation.
     *
     * @param filesList The virtual file system file list
     * @param directory The directory of the package (or the sources root) in the virtual file system
     * @param root Whether the directory is the root of the sources, whose members the launcher imports
     * @param contribution The members this compilation contributes
     * @param initialisedPackages The initialisers and members modules already written by this compilation
     * @param originatingElement The originating element
     */
    private void writePackageMembers(StringBuilder filesList,
                                     String directory,
                                     boolean root,
                                     PackageContribution contribution,
                                     Set<String> initialisedPackages,
                                     ClassElement originatingElement) {
        String content = contribution.content().append("\n__all__ = ").append(toListOfString(contribution.members())).append('\n').toString();
        String membersPath = directory + PACKAGE_MEMBERS_MODULE_PREFIX + contentHash(content) + ".py";
        if (initialisedPackages.add(membersPath)) {
            writePythonToVfs(filesList, membersPath, content, originatingElement);
        }
        String initialiserPath = directory + (root ? "__main__.py" : PACKAGE_INITIALISER);
        if (initialisedPackages.add(initialiserPath)) {
            writePythonToVfs(filesList, initialiserPath, root ? LAUNCHER_SOURCE : PACKAGE_INIT_SOURCE, originatingElement);
        }
    }

    /**
     * Writes the initialiser of each package marked by its own {@code __init__.py}, which stays a package
     * without a module exporting a class (only functions, only subpackages, or nothing else at all).
     *
     * @param filesList The virtual file system file list
     * @param initialisedPackages The initialisers and members modules already written by this compilation
     * @param originatingElement The originating element
     */
    private void writeMarkedPackageInitialisers(StringBuilder filesList,
                                                Set<String> initialisedPackages,
                                                ClassElement originatingElement) {
        for (String markedPackage : markedPackages) {
            String initialiserPath = APPLICATION_SRC_PATH + markedPackage + PACKAGE_INITIALISER;
            if (initialisedPackages.add(initialiserPath)) {
                writePythonToVfs(filesList, initialiserPath, PACKAGE_INIT_SOURCE, originatingElement);
            }
        }
    }

    private static String contentHash(String content) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(content.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest, 0, 8);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Writes the manifest of the Java packages, types and annotations the Python sources import.
     *
     * <p>No Python module is generated for a Java package. The runtime module installs a meta path
     * finder that serves the packages and types named in the manifests of every compilation on the
     * class path as modules: their members resolve on first access to the host class, to the decorator
     * standing for an annotation type, or to a facade for a type absent from the runtime class path.
     * The manifest is a Python module of three dict literals, run by the runtime like the members modules
     * (with the bytecode cache the compiler may emit). It records, by Python module name (the Java name without the {@code io.} prefix, with
     * the segments that are Python keywords suffixed by an underscore): the packages, the types whose
     * nested types are imported through them ({@code from a.b.Outer import Inner}), and the members
     * imported from each module with their binary name and kind ({@code class}, {@code interface} or
     * {@code annotation}, the latter followed by {@code class-value} when the value member holds a
     * class), which is what a star import binds and what decides the facade of a missing type and the
     * bare application of a missing annotation.</p>
     *
     * <p>A fourth dict literal, {@code DATACLASSES}, written when there is any, records the binary names of the
     * Java wrappers generated for Python dataclasses (and their subclasses), each with the package and dotted
     * name of its Python class: the runtime gives the type of the wrapper the dataclass attributes of that
     * class, which {@code dataclasses} looks up on {@code type(value)}.</p>
     */
    private void writeJavaImportsManifest(StringBuilder filesList,
                                          @Nullable Map<String, String> decorators,
                                          @Nullable Map<String, List<Map<String, String>>> javaClassImports,
                                          List<ResolvedModule> facades,
                                          Map<String, List<String>> dataclasses,
                                          ClassElement originatingElement) {
        // Python module name -> Java package name
        Map<String, String> packages = new TreeMap<>();
        // Python module name -> binary name of the Java type the module stands for
        Map<String, String> types = new TreeMap<>();
        // Python module name -> simple name -> binary name and kind
        Map<String, Map<String, String[]>> members = new TreeMap<>();

        if (decorators != null) {
            for (String annotationName : decorators.keySet()) {
                registerEnclosingModules(annotationName, packages, types);
                // an annotation whose value member holds a class is applied bare to a class legitimately
                // (@Ann(Target)); recorded here because the annotation may be absent at run time
                String valueType = PythonAnnotationTypes.valueMemberTypeName(javaVisitorContext.getClassElement(annotationName).orElse(null));
                boolean classValued = valueType != null && valueType.startsWith("java.lang.Class");
                registerMember(members, toPythonModuleName(annotationName), annotationName,
                    classValued ? new String[] {KIND_ANNOTATION, CLASS_VALUE_FLAG} : new String[] {KIND_ANNOTATION});
            }
        }
        if (javaClassImports != null) {
            javaClassImports.forEach((moduleName, imports) -> {
                String pythonModuleName = toPythonImportName(moduleName);
                if (imports.isEmpty()) {
                    // a package imported as a module (import a.b as p) without a class import of its own
                    registerPackages(PythonKeywords.toJavaDottedName(moduleName), packages);
                }
                for (Map<String, String> importInfo : imports) {
                    String className = importInfo.get(IMPORT_CLASS_NAME);
                    String kind = Boolean.parseBoolean(importInfo.get(KIND_INTERFACE)) ? KIND_INTERFACE : KIND_CLASS;
                    registerEnclosingModules(className, packages, types);
                    if (toPythonModuleName(className).equals(pythonModuleName)) {
                        // from a.b.Outer import Outer: the module of the type exports the type itself, and
                        // its package knows the type as a member
                        types.putIfAbsent(pythonModuleName, className);
                        registerMember(members, pythonModuleName, className, new String[] {kind});
                    } else {
                        members.computeIfAbsent(pythonModuleName, k -> new TreeMap<>())
                            .putIfAbsent(importInfo.get("variable"), new String[] {className, kind});
                    }
                }
            });
        }
        // the Java types a facade module imports its members from, served like any other Java import
        for (ResolvedModule facade : facades) {
            for (ResolvedModule.Member member : facade.members().values()) {
                if (member.kind() != ResolvedModule.Kind.MODULE) {
                    registerEnclosingModules(member.binaryName(), packages, types);
                    registerMember(members, toPythonModuleName(member.binaryName()), member.binaryName(), memberKind(member.binaryName()));
                }
            }
        }
        if (packages.isEmpty() && types.isEmpty() && dataclasses.isEmpty()) {
            return;
        }
        // a type only nested types are imported through (from a.b.Outer import Inner) is a member of its
        // package as well, so the package binds it and knows its kind when the class is missing at run time
        for (Map.Entry<String, String> type : types.entrySet()) {
            int lastDot = type.getKey().lastIndexOf('.');
            if (lastDot <= 0) {
                continue;
            }
            Map<String, String[]> parentMembers = members.computeIfAbsent(type.getKey().substring(0, lastDot), k -> new TreeMap<>());
            String simpleName = type.getKey().substring(lastDot + 1);
            if (!parentMembers.containsKey(simpleName)) {
                ClassElement element = javaVisitorContext.getClassElement(type.getValue()).orElse(null);
                String kind = KIND_CLASS;
                if (PythonAnnotationTypes.isAnnotationType(element)) {
                    kind = KIND_ANNOTATION;
                } else if (element != null && element.isInterface()) {
                    kind = KIND_INTERFACE;
                }
                parentMembers.put(simpleName, new String[] {type.getValue(), kind});
            }
        }
        for (Map.Entry<String, Map<String, String[]>> module : members.entrySet()) {
            for (Map.Entry<String, String[]> member : module.getValue().entrySet()) {
                // an application module named like a Java type imported from its package would be what the
                // import binds instead of the type
                String modulePath = String.join("/", module.getKey().split("\\.")) + '/' + member.getKey() + ".py";
                if (writtenVfsPaths.contains(APPLICATION_SRC_PATH + modulePath)) {
                    throw new ProcessingException(originatingElement, "Python source [" + modulePath + "] is named like the Java type ["
                        + member.getValue()[0] + "] imported from its package; rename the module.");
                }
            }
        }

        // three dict literals in JSON syntax, which both Python and the test readers parse
        StringBuilder source = new StringBuilder(JAVA_IMPORTS_MANIFEST_HEADER);
        source.append("PACKAGES = ").append(JsonWriter.indented("    ").value(packages)).append('\n');
        source.append("TYPES = ").append(JsonWriter.indented("    ").value(types)).append('\n');
        JsonWriter membersJson = JsonWriter.indented("    ").beginObject();
        for (Map.Entry<String, Map<String, String[]>> module : members.entrySet()) {
            membersJson.name(module.getKey()).beginObject();
            for (Map.Entry<String, String[]> member : module.getValue().entrySet()) {
                membersJson.name(member.getKey()).beginArray().values(Arrays.asList(member.getValue())).endArray();
            }
            membersJson.endObject();
        }
        source.append("MEMBERS = ").append(membersJson.endObject()).append('\n');
        if (!dataclasses.isEmpty()) {
            JsonWriter dataclassJson = JsonWriter.indented("    ").beginObject();
            dataclasses.forEach((wrapper, pythonClass) -> dataclassJson.name(wrapper).beginArray().values(pythonClass).endArray());
            source.append("DATACLASSES = ").append(dataclassJson.endObject()).append('\n');
        }
        String content = source.toString();
        writePythonToVfs(filesList, APPLICATION_SRC_PATH + JAVA_IMPORTS_MANIFEST_PREFIX + contentHash(content) + ".py", content, originatingElement);
    }

    /**
     * Writes the Python names of the instance methods of the Java types the sources reference
     * ({@link JavaInstanceAliases}) to {@code META-INF/} {@value #JAVA_INSTANCE_MEMBERS_RESOURCE}, one line per
     * name: the binary name of the type, the Python name, the Java method and {@code property}, {@code method}
     * or {@code blocked} (an ambiguous name, with no method). The runtime reads them once per class loader and
     * shares them across its contexts, rather than loading them into each one; the file is written, empty if
     * need be, by every compilation, so it never describes a previous one.
     */
    private void writeJavaInstanceMembers(Map<String, Map<String, JavaInstanceAliases.Alias>> instanceMembers,
                                          ClassElement originatingElement) {
        StringBuilder content = new StringBuilder();
        instanceMembers.forEach((type, aliases) -> aliases.forEach((name, alias) -> content
            .append(type).append('\t').append(name).append('\t').append(alias.target()).append('\t')
            .append(instanceMemberKind(alias)).append('\n')));
        writeMetaInfFile(JAVA_INSTANCE_MEMBERS_RESOURCE, content.toString(), originatingElement);
    }

    private static String instanceMemberKind(JavaInstanceAliases.Alias alias) {
        if (alias.isBlocked()) {
            return KIND_BLOCKED;
        }
        return alias.property() ? KIND_PROPERTY : KIND_METHOD;
    }

    /**
     * The kind the Java imports manifest records for a Java type, with the flag of an annotation whose value
     * member holds a class.
     */
    private String[] memberKind(String binaryName) {
        ClassElement element = javaVisitorContext.getClassElement(binaryName)
            .or(() -> javaVisitorContext.getClassElement(binaryName.replace('$', '.')))
            .orElse(null);
        if (PythonAnnotationTypes.isAnnotationType(element)) {
            String valueType = PythonAnnotationTypes.valueMemberTypeName(element);
            return valueType != null && valueType.startsWith("java.lang.Class")
                ? new String[] {KIND_ANNOTATION, CLASS_VALUE_FLAG}
                : new String[] {KIND_ANNOTATION};
        }
        return element != null && element.isInterface() ? new String[] {KIND_INTERFACE} : new String[] {KIND_CLASS};
    }

    /**
     * Resolves the curated Python modules (facades) the sources import, with the mappers of the parser.
     */
    private List<ResolvedModule> resolveFacades(Set<String> facadeNames, ClassElement originatingElement) {
        if (facadeNames.isEmpty() || parser == null) {
            return List.of();
        }
        PythonImportMappings.Resolver resolver = parser.importMappings().resolver(new VisitorContextClassIndex(javaVisitorContext));
        List<ResolvedModule> facades = new ArrayList<>();
        for (String facadeName : facadeNames) {
            try {
                resolver.resolve(facadeName).filter(ResolvedModule::active).ifPresent(facades::add);
            } catch (PythonImportMappingException e) {
                throw new ProcessingException(originatingElement, e.getMessage());
            }
        }
        return facades;
    }

    /**
     * Writes a Python module for every curated module (facade) the sources import, such as
     * {@code pyronaut/http/__init__.py}: a table of what each name stands for, decided here at compile time, and
     * a module {@code __getattr__} (PEP 562) that imports a name from its Java package on first use, through the
     * Java import finder as a direct import would. The packages enclosing a facade get no initialiser, so they
     * are namespace packages that other libraries can contribute modules to.
     */
    private void writeFacadeModules(StringBuilder filesList, List<ResolvedModule> facades, ClassElement originatingElement) {
        for (ResolvedModule facade : facades) {
            StringBuilder source = new StringBuilder();
            String documentation = facade.documentation() != null ? facade.documentation().strip() : "Curated module " + facade.module() + ".";
            source.append(facadeDocstring(documentation));
            source.append(FACADE_MODULE_SOURCE_HEADER);
            JsonWriter table = JsonWriter.indented("    ").beginObject();
            List<String> names = new ArrayList<>();
            for (ResolvedModule.Member member : facade.members().values()) {
                names.add(member.name());
                table.name(member.name()).beginArray();
                if (member.kind() == ResolvedModule.Kind.MODULE) {
                    table.values(List.of(member.binaryName(), ""));
                } else {
                    String typeModule = toPythonModuleName(member.binaryName());
                    String outer = member.binaryName().split("\\$")[0];
                    String packageModule = toPythonImportName(outer.substring(0, outer.lastIndexOf('.')));
                    String path = typeModule.substring(packageModule.length() + 1);
                    if (member.memberName() != null) {
                        path += '.' + member.memberName();
                    }
                    table.values(List.of(packageModule, path));
                }
                table.endArray();
            }
            source.append("_MEMBERS = ").append(table.endObject()).append('\n');
            source.append("__all__ = ").append(JsonWriter.indented("    ").beginArray().values(names).endArray()).append('\n');
            source.append(FACADE_MODULE_SOURCE_FOOTER);
            writePythonToVfs(filesList, APPLICATION_SRC_PATH + facade.module().replace('.', '/') + "/__init__.py", source.toString(), originatingElement);
        }
    }

    /**
     * Collects the Java wrappers of the Python dataclasses of the compilation, inherited and nested ones included,
     * with the package and dotted name of each one's Python class, which the Java imports manifest records.
     */
    private static Map<String, List<String>> collectDataclasses(PythonProcessingEnvironment processingEnvironment) {
        Map<String, List<String>> dataclasses = new TreeMap<>();
        if (processingEnvironment.environment() == null) {
            return dataclasses;
        }
        for (ClassElement element : processingEnvironment.classes().values()) {
            if (!element.isInterface() && PythonStubGenerator.isPythonDataclassType(element)) {
                dataclasses.putIfAbsent(element.getName(), PythonStubGenerator.pythonClassPath(element));
            }
        }
        return dataclasses;
    }

    /**
     * Collects the Python names of the instance methods of the Java types the Python sources reference, which the
     * Java imports manifest records for the runtime (see {@link PythonJavaInstanceMembersCollector}).
     */
    private Map<String, Map<String, JavaInstanceAliases.Alias>> collectJavaInstanceMembers(Map<String, List<Map<String, String>>> javaClassImports,
                                                                                           List<ResolvedModule> facades,
                                                                                           PythonProcessingEnvironment processingEnvironment) {
        PythonJavaInstanceMembersCollector collector = new PythonJavaInstanceMembersCollector(javaVisitorContext);
        if (parser != null) {
            parser.javaInstanceAliasTypes().forEach(collector::referenceAliasReceiver);
        }
        for (List<Map<String, String>> imports : javaClassImports.values()) {
            for (Map<String, String> importInfo : imports) {
                String className = importInfo.get(IMPORT_CLASS_NAME);
                if (className != null) {
                    collector.referenceImport(className);
                }
            }
        }
        // a facade member is a Java type, or a static method or constant of one: its type is referenced like an
        // imported type, so the values its static methods return are covered too
        for (ResolvedModule facade : facades) {
            for (ResolvedModule.Member member : facade.members().values()) {
                if (member.kind() != ResolvedModule.Kind.MODULE) {
                    collector.referenceImport(member.binaryName());
                }
            }
        }
        if (processingEnvironment.environment() != null) {
            processingEnvironment.classes().values().forEach(collector::referencePythonType);
            processingEnvironment.scripts().values().forEach(collector::referencePythonType);
        }
        return collector.members();
    }

    /**
     * Generates the provider of the functional interfaces found in the Java types the Python sources
     * reference (see {@link PythonFunctionalInterfaceProviderGenerator}).
     */
    private void generateFunctionalInterfaceProvider(Map<String, List<Map<String, String>>> javaClassImports,
                                                     PythonProcessingEnvironment processingEnvironment,
                                                     ClassElement originatingElement) {
        PythonFunctionalInterfaceProviderGenerator generator = new PythonFunctionalInterfaceProviderGenerator(javaVisitorContext);
        for (List<Map<String, String>> imports : javaClassImports.values()) {
            for (Map<String, String> importInfo : imports) {
                String className = importInfo.get(IMPORT_CLASS_NAME);
                if (className != null) {
                    generator.referenceImport(className);
                }
            }
        }
        if (processingEnvironment.environment() != null) {
            processingEnvironment.classes().values().forEach(generator::referencePythonType);
            processingEnvironment.scripts().values().forEach(generator::referencePythonType);
        }
        String className = generator.generate(originatingElement);
        if (className != null && profiler != null) {
            profiler.count("python.functional-interfaces", generator.entries().size());
        }
    }

    /**
     * Writes the list of the files of the virtual file system, which GraalPy mounts from it.
     */
    private void writeFilesList(StringBuilder filesList, ClassElement originatingElement) {
        javaVisitorContext.visitMetaInfFile(APPLICATION_PATH + "fileslist.txt", originatingElement)
            .ifPresent(generatedFile -> {
                try (var writer = generatedFile.openWriter()) {
                    List<String> entries = filesList.toString().lines().distinct().sorted().toList();
                    if (!entries.isEmpty()) {
                        writer.write(String.join("\n", entries));
                        writer.write('\n');
                    }
                } catch (IOException e) {
                    throw new ProcessingException(originatingElement, "Failed to write fileslist.txt to VFS");
                }
            });
    }

    /**
     * Records a type as a member of the module its Python name is imported from: its package, or the
     * type enclosing it ({@code a.b.Outer} for {@code a.b.Outer$Inner}).
     */
    private static void registerMember(Map<String, Map<String, String[]>> members, String pythonModuleName, String binaryName, String[] kindAndFlags) {
        int lastDot = pythonModuleName.lastIndexOf('.');
        if (lastDot > 0) {
            String[] member = new String[kindAndFlags.length + 1];
            member[0] = binaryName;
            System.arraycopy(kindAndFlags, 0, member, 1, kindAndFlags.length);
            members.computeIfAbsent(pythonModuleName.substring(0, lastDot), k -> new TreeMap<>())
                .putIfAbsent(pythonModuleName.substring(lastDot + 1), member);
        }
    }

    /**
     * Records the modules a Java type is reached through: the packages enclosing it, each a module of
     * its own so {@code import a.b} and {@code a.b.c.Type} resolve, and for a nested type every type on
     * the way to it ({@code a.b.Outer} and {@code a.b.Outer$Mid} for {@code a.b.Outer$Mid$Inner}).
     */
    private static void registerEnclosingModules(String binaryName, Map<String, String> packages, Map<String, String> types) {
        int dollar = binaryName.indexOf('$');
        String topLevelName = dollar > 0 ? binaryName.substring(0, dollar) : binaryName;
        int lastDot = topLevelName.lastIndexOf('.');
        if (lastDot > 0) {
            registerPackages(topLevelName.substring(0, lastDot), packages);
        }
        int separator = dollar;
        while (separator > 0) {
            String enclosingName = binaryName.substring(0, separator);
            types.putIfAbsent(toPythonModuleName(enclosingName), enclosingName);
            separator = binaryName.indexOf('$', separator + 1);
        }
    }

    /**
     * Records a Java package and the packages enclosing it, each a module of its own so that
     * {@code import a.b} and {@code a.b.c.Type} resolve.
     */
    private static void registerPackages(String javaPackageName, Map<String, String> packages) {
        String[] parts = javaPackageName.split("\\.");
        // the top-level io is Python's io module: a Java io.* package is reached without it
        int first = parts[0].equals("io") && parts.length > 1 ? 2 : 1;
        for (int i = first; i <= parts.length; i++) {
            String packageName = String.join(".", Arrays.copyOf(parts, i));
            packages.putIfAbsent(toPythonImportName(packageName), packageName);
        }
    }

    /**
     * The top-level classes of a source the package initializer imports: all of them except those
     * another module's definition of the same generated Java type replaces (see {@link PythonEnvironment#shadowedTypes()}).
     */
    private static List<String> importedClassNames(PythonAstParser.TransformResult transformResult, @Nullable PythonEnvironment environment) {
        List<String> classNames = transformResult.allClassNames();
        String path = transformResult.originalSource().getPath();
        List<String> shadowed = environment == null || path == null ? List.of() : environment.shadowedTypes().getOrDefault(path, List.of());
        if (shadowed.isEmpty()) {
            return classNames;
        }
        return classNames.stream().filter(name -> !shadowed.contains(name)).toList();
    }

    /**
     * The Python module of a Java type: its binary name with nested types as sub-modules
     * ({@code a.b.Outer$Inner} is {@code a.b.Outer.Inner}), keyword-safe and without the
     * {@code io.} prefix.
     */
    private static String toPythonModuleName(String binaryName) {
        return toPythonImportName(binaryName.replace('$', '.'));
    }

    private static @NotNull String toListOfString(List<String> allNames) {
        return new JsonWriter().beginArray().values(allNames).endArray().toString();
    }

    private static String toPythonImportName(String qualifiedName) {
        String name = qualifiedName.startsWith("io.") ? qualifiedName.substring(3) : qualifiedName;
        return Arrays.stream(name.split("\\."))
            .map(PythonKeywords::toPythonName)
            .collect(Collectors.joining("."));
    }

    /**
     * Sets the class loader used for in-memory compiler execution.
     *
     * @param classLoader The class loader
     */
    public void setClassLoader(ClassLoader classLoader) {
        this.classLoader = classLoader;
    }

    /**
     * The members a compilation contributes to a package (or, at the root of the sources, to the
     * launcher): the Python source binding them and their names.
     *
     * @param content The Python source binding the members
     * @param members The names of the members
     */
    private record PackageContribution(StringBuilder content, List<String> members) {
    }

    record PathEntry(String parent, String filename) {
    }

    private record PythonApplicationValues(String code, String[] src) {
    }

    /**
     * A source written to the VFS whose bytecode is still to be compiled.
     *
     * @param filesList       The VFS file list the bytecode entry is added to
     * @param filePath        The VFS path of the source
     * @param transformResult The transformed source
     */
    private record PendingBytecode(StringBuilder filesList, String filePath, PythonAstParser.TransformResult transformResult) {
    }
}
