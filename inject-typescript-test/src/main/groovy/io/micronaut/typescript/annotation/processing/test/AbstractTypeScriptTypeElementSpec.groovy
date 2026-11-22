/*
 * Copyright 2017-2026 original authors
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
package io.micronaut.typescript.annotation.processing.test

import io.micronaut.annotation.processing.test.AbstractTypeElementSpec
import io.micronaut.annotation.processing.test.JavaFileObjectClassLoader
import io.micronaut.annotation.processing.test.JavaFileObjects
import io.micronaut.context.ApplicationContext
import io.micronaut.context.ApplicationContextBuilder
import io.micronaut.context.typescript.JsEventLoopGroup
import io.micronaut.context.typescript.JsRuntime
import io.micronaut.core.beans.BeanIntrospection
import io.micronaut.inject.BeanDefinition
import io.micronaut.inject.ast.ClassElement
import org.intellij.lang.annotations.Language

import java.util.function.Consumer
import io.micronaut.inject.BeanDefinitionReference
import io.micronaut.inject.annotation.AbstractAnnotationMetadataBuilder
import io.micronaut.inject.writer.BeanDefinitionWriter
import io.micronaut.typescript.compiler.TypeScriptCompiler
import io.micronaut.typescript.processing.TypeScriptBeanDefinitionProcessor
import io.micronaut.annotation.processing.test.JavaParser
import javax.annotation.processing.Processor
import io.micronaut.typescript.typings.JavaApiTypings
import spock.lang.Requires

import javax.tools.Diagnostic
import javax.tools.JavaFileObject
import java.nio.file.Files
import java.nio.file.Path

/**
 * Base class for specifications that compile TypeScript sources given as text, the way
 * {@code AbstractPythonTypeElementSpec} does for Python and {@link AbstractTypeElementSpec} for Java.
 *
 * <p>A source is checked by the TypeScript compiler against declarations of the Java API on the test class path. Its
 * model becomes Micronaut's elements in an in-memory Java compilation, which writes and compiles the Java types
 * standing for the TypeScript ones and then the bean definitions. The specifications need
 * the compiler executable, named by the system property {@code micronaut.typescript.tsc}.</p>
 */
@Requires({ System.getProperty("micronaut.typescript.tsc") })
abstract class AbstractTypeScriptTypeElementSpec extends AbstractTypeElementSpec {

    /**
     * The classes of the JDK that the declarations of the Java API include, beside the jars of the class path.
     */
    private static final List<String> JDK_CLASSES = ["java.lang.Runnable", "java.util.function.Function",
        "java.lang.Throwable", "java.lang.Exception", "java.lang.RuntimeException", "java.lang.IllegalStateException",
        "java.lang.annotation.Repeatable",
        // the collections a source imports by name, which are the types the Java API returns
        "java.util.List", "java.util.Set", "java.util.Map", 'java.util.Map$Entry']

    // The Java compiler needs a source to start on: the Java types of the TypeScript ones are written while it runs
    private static final String TRIGGER = "typescript.Sources"
    private static final String TRIGGER_SOURCE = "package typescript; final class Sources { }"

    // the beans of the runtime module that a context of TypeScript beans needs
    private static final List<String> RUNTIME_BEANS = ["JsRuntime", "JsBeanBinder", "JsConfiguration", "DefaultJsEventLoopExecutors"]

    private static TypeScriptCompiler compiler

    // the functional interfaces the declarations of the Java types offer a function for
    private static Map<String, JavaApiTypings.FunctionType> functionTypes = [:]

    // what the TypeScript compiler made of the sources of the compilation that is running
    private TypeScriptCompiler.Result compiled = new TypeScriptCompiler.Result([], [:])

    // receives the element of every TypeScript class of the compilation that is running
    private Consumer<ClassElement> classElements

    // the processing of the compilation that ran last
    private TypeScriptBeanDefinitionProcessor processor

    // the options the processors of the next compilation are given, by their name
    private Map<String, String> processorOptions = [:]

    // what the compilation that ran last warned about
    private List<String> warnings = []

    // a directory of classes the next compilation is compiled against, beside the class path of the tests
    private Path libraryClasses

    /**
     * @return The compiler all specifications of a JVM share, in a project whose declarations describe the Micronaut
     * and Jakarta API of the test class path
     */
    protected static synchronized TypeScriptCompiler compiler() {
        if (compiler == null) {
            Path project = Files.createTempDirectory("micronaut-typescript-test").toRealPath()
            List<Path> classpath = System.getProperty("java.class.path").split(File.pathSeparator)
                .collect { Path.of(it) }
                .findAll {
                    String name = it.fileName.toString()
                    name.endsWith(".jar") && (name.startsWith("micronaut-") || name.startsWith("jakarta."))
                }
            List<byte[]> jdk = JDK_CLASSES.collect { ClassLoader.systemClassLoader.getResourceAsStream(it.replace('.', '/') + ".class").bytes }
            // the Java classes a specification wrote for its TypeScript to use: those of a package named fixture
            System.getProperty("java.class.path").split(File.pathSeparator).collect { Path.of(it) }.findAll { Files.isDirectory(it) }.each { Path directory ->
                Files.walk(directory).withCloseable { files ->
                    files.filter { it.toString().endsWith(".class") && it.toString().contains("/fixture/") }.forEach { jdk.add(Files.readAllBytes(it)) }
                }
            }
            JavaApiTypings.Result declared = JavaApiTypings.generate(classpath, jdk, { String name -> name.startsWith("io.micronaut") || name.startsWith("jakarta.") || name.startsWith("java.") }, [:])
            declared.writeTo(project.resolve(".micronaut/types"))
            functionTypes = declared.functions()
            // npm packages a specification imports are resolved where a project has them, for their declarations
            String nodeModules = System.getProperty("micronaut.typescript.node-modules")
            if (nodeModules) {
                Files.createSymbolicLink(project.resolve("node_modules"), Path.of(nodeModules).toRealPath())
                if (Files.isDirectory(Path.of(nodeModules, "vitest"))) {
                    JavaApiTypings.writeTestModule(project.resolve(".micronaut/types"))
                }
            }
            compiler = TypeScriptCompiler.start(Path.of(System.getProperty("micronaut.typescript.tsc")), project)
            Runtime.runtime.addShutdownHook(new Thread({ compiler.close() }))
        }
        return compiler
    }

    /**
     * Compiles a TypeScript source and the Java types generated for it.
     *
     * @param packageName The Java package of the types the source declares
     * @param typeScript The source
     * @return A class loader with the generated types and their bean definitions
     */
    protected ClassLoader buildTypeScriptClassLoader(String packageName, String typeScript) {
        Iterable<? extends JavaFileObject> files = compile(packageName, typeScript)
        return new JavaFileObjectClassLoader(files)
    }

    @Override
    protected BeanDefinition buildBeanDefinition(String packageName, String className, String typeScript) {
        ClassLoader classLoader = buildTypeScriptClassLoader(packageName, typeScript)
        try {
            return (BeanDefinition) classLoader.loadClass(definitionName(packageName, className)).newInstance()
        } catch (ClassNotFoundException e) {
            return null
        }
    }

    /**
     * @param packageName The Java package of the types the source declares
     * @param className The name of the TypeScript class
     * @param typeScript The source
     * @return The reference of the bean definition of the class
     */
    protected BeanDefinitionReference buildBeanDefinitionReference(String packageName, String className, String typeScript) {
        ClassLoader classLoader = buildTypeScriptClassLoader(packageName, typeScript)
        return (BeanDefinitionReference) classLoader.loadClass(definitionName(packageName, className)).newInstance()
    }

    /**
     * @param packageName The Java package of the types the source declares
     * @param className The name of a TypeScript class whose objects are data
     * @param typeScript The source
     * @return The introspection of the Java type of the class
     */
    protected BeanIntrospection buildBeanIntrospection(String packageName, String className, String typeScript) {
        ClassLoader classLoader = buildTypeScriptClassLoader(packageName, typeScript)
        return (BeanIntrospection) classLoader.loadClass(packageName + '.$' + className + '$Introspection').newInstance()
    }

    /**
     * Compiles a TypeScript source and returns the Java types that were written to stand for its types.
     *
     * @param packageName The Java package of the types the source declares
     * @param typeScript The source
     * @return The Java source of each type, by its qualified name
     */
    protected Map<String, String> buildStubSources(String packageName, String typeScript) {
        compile(packageName, typeScript)
        return processor.stubSources
    }

    /**
     * Compiles sources that import from sources compiled before them, as the tests of an application do from the
     * application, and returns the Java types that were written for them. The sources compiled before are compiled
     * first, and the sources against their classes.
     *
     * @param sources The sources by their path, such as {@code app/orders.ts}: the directory is the Java package
     * @param library The sources compiled before, by their path
     * @param libraryCompiled Whether the classes of the sources compiled before are on the class path
     * @return The Java source of each type that was written for the sources, by its qualified name
     */
    protected Map<String, String> buildStubSources(Map<String, String> sources, Map<String, String> library, boolean libraryCompiled = true) {
        compileBoth(sources, library, libraryCompiled)
        return processor.stubSources
    }

    // Compiles the sources compiled before, and then the sources against their classes. Returns what each
    // compilation wrote: the classes and the resources, the JavaScript among them.
    private List<List<JavaFileObject>> compileBoth(Map<String, String> sources, Map<String, String> library, boolean libraryCompiled) {
        Path classes = Files.createTempDirectory("micronaut-typescript-library")
        List<JavaFileObject> before = []
        if (libraryCompiled) {
            compiled = compiler().compile(library)
            AbstractAnnotationMetadataBuilder.clearMutated()
            try (def parser = newJavaParser()) {
                parser.generate(JavaFileObjects.forSourceString(TRIGGER, TRIGGER_SOURCE)).each { JavaFileObject file ->
                    String name = file.name
                    if (name.startsWith("/CLASS_OUTPUT/") && !name.endsWith("/" + TRIGGER.substring(TRIGGER.lastIndexOf('.') + 1) + ".class")) {
                        Path target = classes.resolve(name.substring("/CLASS_OUTPUT/".length()))
                        Files.createDirectories(target.parent)
                        file.openInputStream().withCloseable { Files.copy(it, target) }
                        before << file
                    }
                }
            }
        }
        compiled = compiler().compile(sources, library)
        AbstractAnnotationMetadataBuilder.clearMutated()
        libraryClasses = classes
        try (def parser = newJavaParser()) {
            return [before, parser.generate(JavaFileObjects.forSourceString(TRIGGER, TRIGGER_SOURCE)).toList()]
        } finally {
            libraryClasses = null
            classes.toFile().deleteDir()
        }
    }

    /**
     * Compiles a TypeScript source and returns what the build warned about.
     *
     * @param packageName The Java package of the types the source declares
     * @param typeScript The source
     * @param options The options the processors are given, by their name
     * @return The warnings
     */
    protected List<String> buildWarnings(String packageName, String typeScript, Map<String, String> options = [:]) {
        processorOptions = options
        try {
            compile(packageName, typeScript)
        } finally {
            processorOptions = [:]
        }
        return warnings
    }

    /**
     * Compiles a TypeScript source and hands the element of one of its classes to a closure, while the compilation
     * is running.
     *
     * @param packageName The Java package of the types the source declares
     * @param typeScript The source
     * @param simpleName The name of the class
     * @param closure Receives the element
     * @return What the closure returns
     */
    protected <T> T buildClassElement(String packageName, String typeScript, String simpleName, Closure<T> closure) {
        T result = null
        classElements = { ClassElement element ->
            if (element.simpleName == simpleName) {
                result = closure.call(element)
            }
        } as Consumer<ClassElement>
        try {
            compile(packageName, typeScript)
        } finally {
            classElements = null
        }
        return result
    }

    /**
     * Builds a context of the beans a TypeScript source declares, in the package {@code app}.
     *
     * @param typeScript The source
     * @return The context. Should be shutdown after use
     */
    @Override
    ApplicationContext buildContext(String typeScript) {
        return buildContext(typeScript, [:])
    }

    /**
     * Builds a configured context of the beans a TypeScript source declares, in the package {@code app}.
     *
     * @param typeScript The source
     * @param properties The configuration
     * @param includeAllBeans Whether the context also has every bean of the class path, a server among them
     * @return The context. Should be shutdown after use
     */
    ApplicationContext buildContext(@Language("typescript") String typeScript, Map<String, Object> properties, boolean includeAllBeans = false) {
        JavaFiles files = new JavaFiles()
        TypeScriptCompiler.Result result = compiler().compile(["app/source.ts": typeScript])
        files.add(TRIGGER, TRIGGER_SOURCE)
        compiled = result
        return buildContext(files, includeAllBeans, properties)
    }

    /**
     * Builds a context of the beans of sources that import from sources compiled before them, as the tests of an
     * application do from the application, and of the beans of those. The sources compiled before are compiled
     * first, and the sources against their classes; the context has what both compilations wrote.
     *
     * @param sources The sources by their path, such as {@code app/books.ts}: the directory is the Java package
     * @param library The sources compiled before, by their path
     * @param properties The configuration
     * @param includeAllBeans Whether the context also has every bean of the class path, a server among them
     * @return The context. Should be shutdown after use
     */
    ApplicationContext buildContext(Map<String, String> sources, Map<String, String> library, Map<String, Object> properties, boolean includeAllBeans = false) {
        List<JavaFileObject> written = compileBoth(sources, library, true).flatten() as List<JavaFileObject>
        ClassLoader classLoader = new JavaFileObjectClassLoader(written)
        ApplicationContextBuilder builder = ApplicationContext.builder()
        builder.classLoader(classLoader)
        builder.environments("test")
        builder.properties(properties)
        configureContext(builder)
        builder.beanDefinitionsProvider {
            List<BeanDefinitionReference> references = written
                .findAll { it.kind == JavaFileObject.Kind.CLASS && it.name.endsWith(BeanDefinitionWriter.CLASS_SUFFIX + ".class") }
                .collect { (BeanDefinitionReference) classLoader.loadClass(it.name.substring("/CLASS_OUTPUT/".length()).replace('/', '.') - '.class').newInstance() }
            return references + (includeAllBeans ? new io.micronaut.context.DefaultBeanDefinitionsProvider().provide(it) : getBuiltInBeanReferences())
        }
        return builder.build().start()
    }

    /**
     * The context of a specification has the beans the sources declare, and the ones that run TypeScript: the
     * runtime, which reads the modules the compilation wrote, and what binds a bean to its event loops.
     */
    @Override
    List<BeanDefinitionReference<?>> getBuiltInBeanReferences() {
        List<BeanDefinitionReference<?>> references = new ArrayList<>(super.getBuiltInBeanReferences())
        RUNTIME_BEANS.each { String name ->
            references.add((BeanDefinitionReference) Class.forName(definitionName(JsRuntime.packageName, name)).newInstance())
        }
        return references
    }

    /**
     * A context runs its TypeScript on two event loops of its own.
     */
    @Override
    protected void configureContext(ApplicationContextBuilder contextBuilder) {
        contextBuilder.properties(["micronaut.typescript.event-loops": 2])
    }

    /**
     * @param context A context built from TypeScript sources
     * @return Its event loops
     */
    protected JsEventLoopGroup eventLoops(ApplicationContext context) {
        return context.getBean(JsRuntime).group()
    }

    /**
     * @return A Java compiler that also runs the TypeScript processing of the sources being compiled
     */
    @Override
    protected JavaParser newJavaParser() {
        TypeScriptCompiler.Result current = compiled
        Consumer<ClassElement> callback = classElements
        Map<String, String> options = processorOptions
        Path library = libraryClasses
        return new JavaParser() {
            @Override
            protected Set<String> getCompilerOptions() {
                Set<String> compilerOptions = new LinkedHashSet<>(super.getCompilerOptions())
                options.each { String name, String value -> compilerOptions.add("-A" + name + "=" + value) }
                if (library != null) {
                    compilerOptions.add("-classpath")
                    compilerOptions.add(System.getProperty("java.class.path") + File.pathSeparator + library)
                }
                return compilerOptions
            }

            @Override
            protected List<Processor> getAnnotationProcessors() {
                List<Processor> processors = super.getAnnotationProcessors()
                processor = new TypeScriptBeanDefinitionProcessor(current, callback).functionTypes(functionTypes)
                processors.add(processor)
                return processors
            }
        }
    }

    private Iterable<? extends JavaFileObject> compile(String packageName, String typeScript) {
        TypeScriptCompiler.Result result = compiler().compile([(packageName.replace('.', '/') + "/source.ts"): typeScript])
        compiled = result
        AbstractAnnotationMetadataBuilder.clearMutated()
        try (def parser = newJavaParser()) {
            try {
                return parser.generate(JavaFileObjects.forSourceString(TRIGGER, TRIGGER_SOURCE))
            } finally {
                warnings = parser.diagnosticCollector.diagnostics
                    .findAll { it.kind == Diagnostic.Kind.WARNING || it.kind == Diagnostic.Kind.MANDATORY_WARNING }
                    .collect { it.getMessage(Locale.ENGLISH) }
            }
        }
    }

    private static String definitionName(String packageName, String className) {
        return packageName + '.$' + className + BeanDefinitionWriter.CLASS_SUFFIX
    }
}
