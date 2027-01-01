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
import io.micronaut.inject.annotation.AnnotationMapper
import io.micronaut.inject.annotation.AnnotationRemapper
import io.micronaut.inject.annotation.AnnotationTransformer
import io.micronaut.inject.visitor.TypeElementVisitor
import io.micronaut.inject.writer.BeanDefinitionVisitor
import io.micronaut.inject.writer.BeanDefinitionWriter
import io.micronaut.typescript.compiler.TypeScriptCompiler
import io.micronaut.typescript.processing.TypeScriptBeanDefinitionProcessor
import io.micronaut.typescript.processing.TypeScriptProcessingExtensions
import io.micronaut.annotation.processing.test.JavaParser
import javax.annotation.processing.Processor
import io.micronaut.typescript.typings.JavaApiTypings
import io.micronaut.typescript.typings.NodeTypings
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
// inherited: the specifications that extend this one are skipped without a compiler
@Requires(value = { System.getProperty("micronaut.typescript.tsc") }, inherited = true)
abstract class AbstractTypeScriptTypeElementSpec extends AbstractTypeElementSpec {

    /**
     * The packages of the JDK whose public types the declarations of the Java API include, beside the jars of the
     * class path.
     */
    private static final List<String> JDK_PACKAGES = ["java.io", "java.lang", "java.lang.annotation", "java.math", "java.net", "java.nio.charset", "java.nio.file",
        "java.security", "java.time", "java.time.temporal", "java.util", "java.util.concurrent", "java.util.concurrent.atomic", "java.util.function",
        "java.util.regex", "java.util.stream"]

    // The Java compiler needs a source to start on: the Java types of the TypeScript ones are written while it runs
    private static final String TRIGGER = "typescript.Sources"
    private static final String TRIGGER_SOURCE = "package typescript; final class Sources { }"

    // the beans of the runtime module that a context of TypeScript beans needs
    private static final List<String> RUNTIME_BEANS = ["JsRuntime", "JsBeanBinder", "JsConfiguration", "DefaultJsEventLoopExecutors"]

    // where a compilation in memory writes its classes and resources, before their paths
    private static final String CLASS_OUTPUT_PREFIX = "/CLASS_OUTPUT/"
    private static final String CLASS_FILE_SUFFIX = ".class"
    // the directory of a project with the declarations of the Java types
    private static final String TYPES_PATH = ".micronaut/types"
    private static final String CLASS_PATH_PROPERTY = "java.class.path"
    private static final Object COMPILER_LOCK = new Object()

    private static TypeScriptCompiler compiler

    // where the declarations of the Java types are
    private static Path typesDirectory

    // the functional interfaces the declarations of the Java types offer a function for
    private static Map<String, JavaApiTypings.FunctionType> functionTypes = [:]

    // and those of the Java sources of the feature
    private Map<String, JavaApiTypings.FunctionType> declaredFunctions = [:]

    // what the TypeScript compiler made of the sources of the compilation that is running
    private TypeScriptCompiler.Result compiled = new TypeScriptCompiler.Result([], [:])

    // receives the element of every TypeScript class of the compilation that is running
    private Consumer<ClassElement> classElements

    // the processing of the compilation that ran last
    private TypeScriptBeanDefinitionProcessor processor

    // the options the processors of the next compilation are given, by their name
    private Map<String, String> processorOptions = [:]

    // what the compilation that ran last warned about, and everything it said
    private List<String> warnings = []
    private List<Diagnostic<? extends JavaFileObject>> diagnostics = []

    // what the compilation that ran last wrote
    private List<JavaFileObject> written = []

    // the Java sources the TypeScript of a feature is compiled beside, the classes of each call of java(...), and
    // what was declared for them: a declaration that one of them replaced has what it said before kept, to be
    // written back where the feature ends
    private List<Path> javaClasses = []
    private Map<Path, String> javaDeclarations = [:]
    private List<JavaFileObject> javaWritten = []

    // a directory of classes the next compilation is compiled against, beside the class path of the tests
    private Path libraryClasses

    private static List<Path> apiClasspath() {
        return System.getProperty(CLASS_PATH_PROPERTY).split(File.pathSeparator)
            .collect { Path.of(it) }
            .findAll {
                String name = it.fileName.toString()
                name.endsWith(".jar") && (name.startsWith("micronaut-") || name.startsWith("jakarta.") || name.startsWith("jackson-annotations") || name.startsWith("swagger-annotations") || name.startsWith("junit-jupiter-api") || name.startsWith("reactor-core") || name.startsWith("reactive-streams"))
            }
    }

    private static List<byte[]> jdkClasses() {
        java.nio.file.FileSystem modules = java.nio.file.FileSystems.getFileSystem(URI.create("jrt:/"))
        return JDK_PACKAGES.collectMany { String name ->
            Files.list(modules.getPath("/modules/java.base/" + name.replace('.', '/'))).withCloseable { files ->
                // not a preview API, which the Java types written for a source cannot name, nor what the declarations leave out
                files.filter { it.toString().endsWith(CLASS_FILE_SUFFIX) && !it.fileName.toString().startsWith("StructuredTaskScope") && it.toString() != "/modules/java.base/java/lang/annotation/Annotation.class" }.sorted().toList().collect { Files.readAllBytes(it) }
            }
        }
    }

    /**
     * @return The compiler all specifications of a JVM share, in a project whose declarations describe the Micronaut
     * and Jakarta API of the test class path
     */
    protected static TypeScriptCompiler compiler() {
        synchronized (COMPILER_LOCK) {
            if (compiler == null) {
                compiler = startCompiler()
            }
            return compiler
        }
    }

    // the Java classes a specification wrote for its TypeScript to use: those of a package named fixture
    private static List<byte[]> fixtureClasses() {
        return System.getProperty(CLASS_PATH_PROPERTY).split(File.pathSeparator).collect { Path.of(it) }.findAll { Files.isDirectory(it) }.collectMany { Path directory ->
            Files.walk(directory).withCloseable { files ->
                files.filter { it.toString().endsWith(CLASS_FILE_SUFFIX) && it.toString().contains("/fixture/") }.toList().collect { Files.readAllBytes(it) }
            }
        }
    }

    // starts the compiler in a project of its own, with the declarations of the Java API and of Node.js
    private static TypeScriptCompiler startCompiler() {
        Path project = Files.createTempDirectory("micronaut-typescript-test").toRealPath()
        List<Path> classpath = apiClasspath()
        typesDirectory = project.resolve(TYPES_PATH)
        List<byte[]> jdk = jdkClasses()
        jdk.addAll(fixtureClasses())
        JavaApiTypings.Result declared = JavaApiTypings.generate(classpath, jdk, { String name -> name.startsWith("io.micronaut") || name.startsWith("jakarta.") || name.startsWith("com.fasterxml.jackson.annotation") || name.startsWith("io.swagger.v3.oas.annotations") || name.startsWith("org.junit.jupiter.") || name == "reactor.core.publisher" || name.startsWith("java.") }, [:])
        declared.writeTo(project.resolve(TYPES_PATH))
        functionTypes = declared.functions()
        // npm packages a specification imports are resolved where a project has them, for their declarations
        String nodeModules = System.getProperty("micronaut.typescript.node-modules")
        if (nodeModules) {
            Files.createSymbolicLink(project.resolve("node_modules"), Path.of(nodeModules).toRealPath())
            if (Files.isDirectory(Path.of(nodeModules, "vitest"))) {
                JavaApiTypings.writeTestModule(project.resolve(TYPES_PATH))
            }
        }
        // what the run time has of Node.js
        NodeTypings.writeTo(project.resolve(TYPES_PATH), nodeModules ? Path.of(nodeModules) : null)
        TypeScriptCompiler started = TypeScriptCompiler.start(Path.of(System.getProperty("micronaut.typescript.tsc")), project)
        // the project goes with the compiler: the node_modules link in it is deleted, not what it links to
        Runtime.runtime.addShutdownHook(new Thread({
            started.close()
            Files.deleteIfExists(project.resolve("node_modules"))
            project.toFile().deleteDir()
        }))
        return started
    }

    def cleanup() {
        // a declaration a feature wrote is deleted, and one it replaced has what it said before again
        javaDeclarations.each { Path file, String before ->
            if (before == null) {
                Files.deleteIfExists(file)
            } else {
                Files.writeString(file, before)
            }
        }
        javaDeclarations = [:]
        javaWritten = []
        javaClasses.each { it.toFile().deleteDir() }
        javaClasses = []
        declaredFunctions = [:]
        processorOptions = [:]
        // nothing of the compilation that ran last is seen by the next feature
        compiled = new TypeScriptCompiler.Result([], [:])
        classElements = null
        processor = null
        warnings = []
        diagnostics = []
        written = []
    }

    /**
     * Compiles Java sources that the TypeScript of the feature imports from, by their packages: annotations with a
     * retention, an interface to implement, a listener. The classes and the bean definitions of them are part of what
     * the compilations and the contexts of the feature have.
     *
     * @param sources The sources, each with its package
     */
    protected void java(@Language("java") String... sources) {
        List<JavaFileObject> files = sources.collect { String source ->
            def packageName = source =~ /(?m)^\s*package\s+([\w.]+)\s*;/
            def typeName = source =~ /(?m)^\s*(?:(?:public|abstract|final|sealed|non-sealed)\s+)*(?:class|@?interface|enum|record)\s+(\w+)/
            assert packageName.find() && typeName.find(): "A Java source has a package and a type: " + source
            def publicName = source =~ /(?m)^\s*public\s+(?:(?:abstract|final|sealed|non-sealed)\s+)*(?:class|@?interface|enum|record)\s+(\w+)/
            return JavaFileObjects.forSourceString(packageName.group(1) + "." + (publicName.find() ? publicName.group(1) : typeName.group(1)), source)
        }
        // the classes of each call have a directory of their own, and each is on the class path after it
        Path classes = Files.createTempDirectory("micronaut-typescript-java")
        javaClasses << classes
        AbstractAnnotationMetadataBuilder.clearMutated()
        Set<String> packages = []
        try (def parser = super.newJavaParser()) {
            parser.generate(files as JavaFileObject[]).each { JavaFileObject file ->
                if (file.name.startsWith(CLASS_OUTPUT_PREFIX)) {
                    copyJavaOutput(file, classes, packages)
                    javaWritten << file
                }
            }
        }
        compiler()
        JavaApiTypings.Result declared = JavaApiTypings.generate(javaClasses + apiClasspath(), [], { String name -> name in packages }, [:])
        declared.files().each { String path, String text ->
            if (packages.any { path == "java/" + it + ".d.ts" }) {
                Path file = typesDirectory.resolve(path)
                if (!javaDeclarations.containsKey(file)) {
                    // what the declarations of the class path said of the package, which the next feature has again
                    javaDeclarations[file] = Files.exists(file) ? Files.readString(file) : null
                }
                Files.writeString(file, text)
            }
        }
        declaredFunctions = declaredFunctions + declared.functions()
    }

    /**
     * Takes a class of {@link #java} off the class path the TypeScript of the feature is compiled against, as a type is
     * missing there that a library uses and does not hand to those that use the library. A context still has the class.
     *
     * @param className The qualified name of the class
     */
    protected void missingFromClassPath(String className) {
        String file = className.replace('.', '/') + CLASS_FILE_SUFFIX
        assert javaClasses.findAll { Files.deleteIfExists(it.resolve(file)) }: "No Java class of the feature: " + className
    }

    // copies what a compilation of java(...) wrote to the directory of its classes, and adds the package of a class
    private static void copyJavaOutput(JavaFileObject file, Path classes, Set<String> packages) {
        String name = file.name.substring(CLASS_OUTPUT_PREFIX.length())
        Path target = classes.resolve(name)
        Files.createDirectories(target.parent)
        file.openInputStream().withCloseable { Files.copy(it, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING) }
        if (name.endsWith(CLASS_FILE_SUFFIX) && name.contains("/")) {
            packages << name.substring(0, name.lastIndexOf('/')).replace('/', '.')
        }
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
        return new JavaFileObjectClassLoader(files.toList() + javaWritten)
    }

    @Override
    protected BeanDefinition buildBeanDefinition(String packageName, String className, String typeScript) {
        ClassLoader classLoader = buildTypeScriptClassLoader(packageName, typeScript)
        try {
            return (BeanDefinition) classLoader.loadClass(definitionName(packageName, className)).getDeclaredConstructor().newInstance()
        } catch (ClassNotFoundException e) {
            return null
        }
    }

    /**
     * @param sources The sources by their path, such as {@code app/orders.ts}: the directory is the Java package
     * @param className The qualified name of the TypeScript class
     * @return The bean definition of the class, or null if it has none
     */
    protected BeanDefinition buildBeanDefinition(Map<String, String> sources, String className) {
        return loadDefinition(new JavaFileObjectClassLoader(compile(sources).toList() + javaWritten), definitionName(className))
    }

    /**
     * @param packageName The Java package of the types the source declares
     * @param className The name of a TypeScript class that has advice
     * @param typeScript The source
     * @return The bean definition of the type advice is put in, or null if the class has none
     */
    protected BeanDefinition buildInterceptedBeanDefinition(String packageName, String className, String typeScript) {
        return loadDefinition(buildTypeScriptClassLoader(packageName, typeScript),
            packageName + '.$' + className + BeanDefinitionWriter.CLASS_SUFFIX + BeanDefinitionVisitor.PROXY_SUFFIX + BeanDefinitionWriter.CLASS_SUFFIX)
    }

    /**
     * @param packageName The Java package of the types the source declares
     * @param className The name of an abstract TypeScript class that introduction advice implements
     * @param typeScript The source
     * @return The bean definition of the type that implements it, or null if there is none
     */
    protected BeanDefinition buildIntroducedBeanDefinition(String packageName, String className, String typeScript) {
        return loadDefinition(buildTypeScriptClassLoader(packageName, typeScript),
            packageName + '.$' + className + BeanDefinitionVisitor.PROXY_SUFFIX + BeanDefinitionWriter.CLASS_SUFFIX)
    }

    /**
     * @param packageName The Java package of the types the source declares
     * @param typeScript The source
     * @return The bean definitions the compilation wrote, by the simple names of their classes: those of a factory, of
     * an adapter and of a visitor have names of their own
     */
    protected Map<String, BeanDefinition> buildBeanDefinitions(String packageName, String typeScript) {
        ClassLoader classLoader = buildTypeScriptClassLoader(packageName, typeScript)
        return written
            .findAll { it.kind == JavaFileObject.Kind.CLASS && it.name.endsWith(BeanDefinitionWriter.CLASS_SUFFIX + CLASS_FILE_SUFFIX) }
            .collectEntries {
                Class<?> type = classLoader.loadClass(it.name.substring(CLASS_OUTPUT_PREFIX.length()).replace('/', '.') - CLASS_FILE_SUFFIX)
                [type.simpleName, type.getDeclaredConstructor().newInstance()]
            }
    }

    /**
     * @param packageName The Java package of the types the source declares
     * @param typeScript The source
     * @return The errors the build reports, as messages that name the source and the line
     */
    protected List<String> buildErrors(String packageName, String typeScript) {
        try {
            compile(packageName, typeScript)
            return []
        } catch (io.micronaut.typescript.compiler.TypeScriptCompilationException e) {
            return e.errors
        } catch (RuntimeException e) {
            List<String> errors = diagnostics.findAll { it.kind == Diagnostic.Kind.ERROR }.collect { it.getMessage(Locale.ENGLISH) }
            if (errors.empty) {
                throw e
            }
            return errors
        }
    }

    /**
     * @param packageName The Java package of the types the source declares
     * @param typeScript The source
     * @return What the compilation wrote, by its path below the output
     */
    protected Map<String, byte[]> buildOutput(String packageName, String typeScript) {
        compile(packageName, typeScript)
        return written.findAll { it.name.startsWith(CLASS_OUTPUT_PREFIX) }
            .collectEntries { [it.name.substring(CLASS_OUTPUT_PREFIX.length()), it.openInputStream().withCloseable { stream -> stream.readAllBytes() }] }
    }

    /**
     * @param context A context built from TypeScript sources
     * @param className The qualified name of a class whose objects are data
     * @return Its introspection
     */
    protected BeanIntrospection getIntrospection(ApplicationContext context, String className) {
        int dot = className.lastIndexOf('.')
        return (BeanIntrospection) context.classLoader.loadClass(className.substring(0, dot) + '.$' + className.substring(dot + 1) + '$Introspection').getDeclaredConstructor().newInstance()
    }

    /**
     * Sets the options the processors of the compilations of the feature are given.
     *
     * @param options The options by their names
     */
    protected void processorOptions(Map<String, String> options) {
        processorOptions = options
    }

    private static BeanDefinition loadDefinition(ClassLoader classLoader, String name) {
        try {
            return (BeanDefinition) classLoader.loadClass(name).getDeclaredConstructor().newInstance()
        } catch (ClassNotFoundException e) {
            return null
        }
    }

    private static String definitionName(String className) {
        int dot = className.lastIndexOf('.')
        return dot < 0 ? '$' + className + BeanDefinitionWriter.CLASS_SUFFIX : definitionName(className.substring(0, dot), className.substring(dot + 1))
    }

    /**
     * @param packageName The Java package of the types the source declares
     * @param className The name of the TypeScript class
     * @param typeScript The source
     * @return The reference of the bean definition of the class
     */
    protected BeanDefinitionReference buildBeanDefinitionReference(String packageName, String className, String typeScript) {
        ClassLoader classLoader = buildTypeScriptClassLoader(packageName, typeScript)
        return (BeanDefinitionReference) classLoader.loadClass(definitionName(packageName, className)).getDeclaredConstructor().newInstance()
    }

    /**
     * @param packageName The Java package of the types the source declares
     * @param className The name of a TypeScript class whose objects are data
     * @param typeScript The source
     * @return The introspection of the Java type of the class
     */
    protected BeanIntrospection buildBeanIntrospection(String packageName, String className, String typeScript) {
        ClassLoader classLoader = buildTypeScriptClassLoader(packageName, typeScript)
        return (BeanIntrospection) classLoader.loadClass(packageName + '.$' + className + '$Introspection').getDeclaredConstructor().newInstance()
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
        List<JavaFileObject> before = libraryCompiled ? compileLibrary(library, classes) : []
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

    // Compiles the sources compiled before, and copies the classes and resources the compilation wrote to a
    // directory, which the next compilation has on its class path. Returns what the compilation wrote.
    private List<JavaFileObject> compileLibrary(Map<String, String> library, Path classes) {
        List<JavaFileObject> before = []
        compiled = compiler().compile(library)
        AbstractAnnotationMetadataBuilder.clearMutated()
        // what the compilation wrote, but the class that only triggers it: by its whole path, as a library may
        // have a class of the same simple name in a package of its own
        String trigger = CLASS_OUTPUT_PREFIX + TRIGGER.replace('.', '/') + CLASS_FILE_SUFFIX
        try (def parser = newJavaParser()) {
            parser.generate(JavaFileObjects.forSourceString(TRIGGER, TRIGGER_SOURCE))
                .findAll { JavaFileObject file -> file.name.startsWith(CLASS_OUTPUT_PREFIX) && file.name != trigger }
                .each { JavaFileObject file ->
                    copyClassOutput(file, classes)
                    before << file
                }
        }
        return before
    }

    // copies a class or a resource a compilation wrote to the directory of the classes
    private static void copyClassOutput(JavaFileObject file, Path classes) {
        Path target = classes.resolve(file.name.substring(CLASS_OUTPUT_PREFIX.length()))
        Files.createDirectories(target.parent)
        file.openInputStream().withCloseable { Files.copy(it, target) }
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
        return buildClassElement([(sourcePath(packageName)): typeScript], simpleName, closure)
    }

    /**
     * @param sources The sources by their path
     * @param simpleName The name of the class
     * @param closure Receives the element
     * @return What the closure returns
     */
    protected <T> T buildClassElement(Map<String, String> sources, String simpleName, Closure<T> closure) {
        T result = null
        classElements = { ClassElement element ->
            if (element.simpleName == simpleName) {
                result = closure.call(element)
            }
        } as Consumer<ClassElement>
        try {
            compile(sources)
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
        return startContext(compile(["app/source.ts": typeScript]).toList() + javaWritten, properties, includeAllBeans)
    }

    /**
     * Builds a context of the beans of several TypeScript sources.
     *
     * @param sources The sources by their path, such as {@code app/orders.ts}: the directory is the Java package
     * @param properties The configuration
     * @param includeAllBeans Whether the context also has every bean of the class path, a server among them
     * @return The context. Should be shutdown after use
     */
    ApplicationContext buildContext(Map<String, String> sources, Map<String, Object> properties = [:], boolean includeAllBeans = false) {
        return startContext(compile(sources).toList() + javaWritten, properties, includeAllBeans)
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
        return startContext(compileBoth(sources, library, true).flatten() as List<JavaFileObject>, properties, includeAllBeans)
    }

    private ApplicationContext startContext(List<JavaFileObject> written, Map<String, Object> properties, boolean includeAllBeans) {
        ClassLoader classLoader = new JavaFileObjectClassLoader(written)
        ApplicationContextBuilder builder = ApplicationContext.builder()
        builder.classLoader(classLoader)
        builder.environments("test")
        builder.properties(properties)
        configureContext(builder)
        builder.beanDefinitionsProvider {
            List<BeanDefinitionReference> references = written
                .findAll { it.kind == JavaFileObject.Kind.CLASS && it.name.endsWith(BeanDefinitionWriter.CLASS_SUFFIX + CLASS_FILE_SUFFIX) }
                .collect { (BeanDefinitionReference) classLoader.loadClass(it.name.substring(CLASS_OUTPUT_PREFIX.length()).replace('/', '.') - CLASS_FILE_SUFFIX).getDeclaredConstructor().newInstance() }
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
            references.add((BeanDefinitionReference) Class.forName(definitionName(JsRuntime.packageName, name)).getDeclaredConstructor().newInstance())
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
        List<Path> library = ([libraryClasses] + javaClasses).findAll { it != null }
        Map<String, JavaApiTypings.FunctionType> functions = functionTypes + declaredFunctions
        TypeScriptProcessingExtensions extensions = localExtensions()
        String testClasspath = System.getProperty(CLASS_PATH_PROPERTY)
        return new JavaParser() {
            @Override
            protected Set<String> getCompilerOptions() {
                Set<String> compilerOptions = new LinkedHashSet<>(super.getCompilerOptions())
                options.each { String name, String value -> compilerOptions.add("-A" + name + "=" + value) }
                if (library) {
                    compilerOptions.add("-classpath")
                    compilerOptions.add(([testClasspath] + library).join(File.pathSeparator))
                }
                return compilerOptions
            }

            @Override
            protected List<Processor> getAnnotationProcessors() {
                List<Processor> processors = super.getAnnotationProcessors()
                processor = new TypeScriptBeanDefinitionProcessor(current, callback).functionTypes(functions).extensions(extensions)
                processors.add(processor)
                return processors
            }
        }
    }

    // the visitors, mappers, transformers and remappers a specification overrides the methods of the Java harness for
    private TypeScriptProcessingExtensions localExtensions() {
        def spec = this
        return new TypeScriptProcessingExtensions() {
            @Override
            Collection<TypeElementVisitor<?, ?>> visitors() {
                return spec.getLocalTypeElementVisitors() as Collection<TypeElementVisitor<?, ?>>
            }

            @Override
            List<AnnotationMapper<?>> mappers(String annotation) {
                return spec.getLocalAnnotationMappers(annotation) as List<AnnotationMapper<?>>
            }

            @Override
            List<AnnotationTransformer<?>> transformers(String annotation) {
                return spec.getLocalAnnotationTransformers(annotation) as List<AnnotationTransformer<?>>
            }

            @Override
            List<AnnotationRemapper> remappers(String packageName) {
                return spec.getLocalAnnotationRemappers(packageName)
            }
        }
    }

    private static String sourcePath(String packageName) {
        return packageName ? packageName.replace('.', '/') + "/source.ts" : "source.ts"
    }

    private Iterable<? extends JavaFileObject> compile(String packageName, String typeScript) {
        return compile([(sourcePath(packageName)): typeScript])
    }

    private Iterable<? extends JavaFileObject> compile(Map<String, String> sources) {
        TypeScriptCompiler.Result result = compiler().compile(sources)
        compiled = result
        AbstractAnnotationMetadataBuilder.clearMutated()
        try (def parser = newJavaParser()) {
            try {
                written = parser.generate(JavaFileObjects.forSourceString(TRIGGER, TRIGGER_SOURCE)).toList()
                return written
            } finally {
                diagnostics = parser.diagnosticCollector.diagnostics.toList()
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
