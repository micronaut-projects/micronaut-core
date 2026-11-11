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
import io.micronaut.inject.BeanDefinition
import io.micronaut.inject.ast.ClassElement
import java.util.function.Consumer
import io.micronaut.inject.BeanDefinitionReference
import io.micronaut.inject.annotation.AbstractAnnotationMetadataBuilder
import io.micronaut.inject.writer.BeanDefinitionWriter
import io.micronaut.typescript.compiler.TypeScriptCompiler
import io.micronaut.typescript.compiler.TypeScriptModel
import io.micronaut.typescript.processing.TypeScriptBeanDefinitionProcessor
import io.micronaut.annotation.processing.test.JavaParser
import javax.annotation.processing.Processor
import io.micronaut.typescript.typings.JavaApiTypings
import spock.lang.Requires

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
    private static final List<String> JDK_CLASSES = ["java.lang.Runnable", "java.util.function.Function"]

    // The Java compiler needs a source to start on: the Java types of the TypeScript ones are written while it runs
    private static final String TRIGGER = "typescript.Sources"
    private static final String TRIGGER_SOURCE = "package typescript; final class Sources { }"

    private static TypeScriptCompiler compiler

    // the sources of the compilation that is running
    private List<TypeScriptModel.Module> modules = []

    // receives the element of every TypeScript class of the compilation that is running
    private Consumer<ClassElement> classElements

    // the processing of the compilation that ran last
    private TypeScriptBeanDefinitionProcessor processor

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
            JavaApiTypings.generate(classpath, jdk, { String name -> name.startsWith("io.micronaut") || name.startsWith("jakarta.") || name.startsWith("java.") }, [:])
                .writeTo(project.resolve(".micronaut/types"))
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
        JavaFiles files = new JavaFiles()
        TypeScriptCompiler.Result result = compiler().compile(["app/source.ts": typeScript])
        files.add(TRIGGER, TRIGGER_SOURCE)
        modules = result.modules()
        return buildContext(files)
    }

    /**
     * @return A Java compiler that also runs the TypeScript processing of the sources being compiled
     */
    @Override
    protected JavaParser newJavaParser() {
        List<TypeScriptModel.Module> current = modules
        Consumer<ClassElement> callback = classElements
        return new JavaParser() {
            @Override
            protected List<Processor> getAnnotationProcessors() {
                List<Processor> processors = super.getAnnotationProcessors()
                processor = new TypeScriptBeanDefinitionProcessor(current, callback)
                processors.add(processor)
                return processors
            }
        }
    }

    private Iterable<? extends JavaFileObject> compile(String packageName, String typeScript) {
        TypeScriptCompiler.Result result = compiler().compile([(packageName.replace('.', '/') + "/source.ts"): typeScript])
        modules = result.modules()
        AbstractAnnotationMetadataBuilder.clearMutated()
        try (def parser = newJavaParser()) {
            return parser.generate(JavaFileObjects.forSourceString(TRIGGER, TRIGGER_SOURCE))
        }
    }

    private static String definitionName(String packageName, String className) {
        return packageName + '.$' + className + BeanDefinitionWriter.CLASS_SUFFIX
    }
}
