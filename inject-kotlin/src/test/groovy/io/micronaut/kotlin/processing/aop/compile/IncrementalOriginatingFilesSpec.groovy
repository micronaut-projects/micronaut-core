package io.micronaut.kotlin.processing.aop.compile

import com.google.devtools.ksp.processing.CodeGenerator
import com.google.devtools.ksp.processing.Dependencies
import com.google.devtools.ksp.processing.SymbolProcessor
import com.google.devtools.ksp.processing.SymbolProcessorEnvironment
import com.google.devtools.ksp.processing.SymbolProcessorProvider
import com.tschuchort.compiletesting.KotlinCompilation
import com.tschuchort.compiletesting.KspKt
import com.tschuchort.compiletesting.Ksp2Kt
import com.tschuchort.compiletesting.Ksp2PrecursorTool
import com.tschuchort.compiletesting.SourceFile
import io.micronaut.core.type.TypeHierarchy
import io.micronaut.inject.ast.ClassElement
import io.micronaut.inject.ast.Element
import io.micronaut.inject.ast.MethodElement
import io.micronaut.inject.visitor.TypeElementVisitor
import io.micronaut.inject.visitor.VisitorContext
import io.micronaut.kotlin.processing.beans.BeanDefinitionProcessor
import io.micronaut.kotlin.processing.visitor.TypeElementSymbolProcessor
import groovy.transform.Immutable
import spock.lang.Specification
import spock.lang.TempDir

/**
 * KSP only keeps an output across incremental runs while one of its originating files is unchanged, so every output
 * of a bean must name the file that declares it. KSP deletes an aggregating output after any change, and processes
 * again only the changed files and the files associated with the output, so an aggregating output must name the files
 * of its originating elements too, or its visitor never sees them again to write it anew.
 */
class IncrementalOriginatingFilesSpec extends Specification {

    private static final Map<String, String> API_SOURCES = [
        'ApiA.kt': 'package names\n\nclass ApiA {\n    fun apiMethod() = 1\n}\n',
        'ApiB.kt': 'package names\n\nclass ApiB\n',
        'Other.kt': 'package names\n\nclass Other\n'
    ]

    private static final Map<String, String> METHOD_SOURCES = API_SOURCES + ['Gen.kt': 'package names\n\nclass Gen\n']

    @TempDir
    File workingDir

    void "the bean definition of an around advice proxy of a library type originates from the declaring file"() {
        given:
        def outputs = compile('SupplierFactory.kt', '''
package test

import io.micronaut.context.annotation.Factory
import io.micronaut.kotlin.processing.aop.simple.Mutating
import jakarta.inject.Singleton
import java.util.function.Supplier

@Factory
class SupplierFactory {
    @Singleton
    @Mutating("name")
    fun supplier(): Supplier<String> = Supplier { "value" }
}
''')

        expect:
        outputs.keySet().count { it.contains('$Intercepted$Definition') } == 2
        outputs.findAll { it.value.aggregating || !it.value.originatingFiles.contains('SupplierFactory.kt') } == [:]
    }

    void "the adapter of an event listener originates from the declaring file"() {
        given:
        def outputs = compile('StartupListener.kt', '''
package test

import io.micronaut.context.event.StartupEvent
import io.micronaut.runtime.event.annotation.EventListener
import jakarta.inject.Singleton

@Singleton
class StartupListener {
    @EventListener
    fun onStartup(event: StartupEvent) {
    }
}
''')

        expect:
        outputs.keySet().count { it.contains('$ApplicationEventListener$onStartup1$Intercepted') } == 4
        outputs.findAll { it.value.aggregating || !it.value.originatingFiles.contains('StartupListener.kt') } == [:]
    }

    void "what is generated for a class imported with @ClassImport originates from the importing file"() {
        given:
        def sources = ['Imports.kt': '''
package test

import io.micronaut.context.annotation.Bean
import io.micronaut.context.annotation.ClassImport
import io.micronaut.core.annotation.Introspected
import io.micronaut.kotlin.processing.beans.imports.library.PlainBean

@ClassImport(classes = [PlainBean::class], annotate = [Bean::class, Introspected::class])
class Imports
''']
        def definitions = compile(sources) { SymbolProcessorEnvironment environment -> new BeanDefinitionProcessor(environment) }
        def introspections = compileVisitors(sources).findAll { it.key.contains('PlainBean') }

        expect:
        definitions.keySet().any { it.endsWith('$PlainBean$Definition.class') }
        introspections.keySet().any { it.contains('PlainBean$Introspection') }
        (definitions + introspections).findAll { it.value.aggregating || it.value.originatingFiles != ['Imports.kt'] } == [:]
    }

    void "what is generated for a class imported by two files is written again from the second when the first is removed by #processor.simpleName"() {
        given:
        def source = { String name -> """
package test

import io.micronaut.context.annotation.Bean
import io.micronaut.context.annotation.ClassImport
import io.micronaut.core.annotation.Introspected
import io.micronaut.kotlin.processing.beans.imports.library.PlainBean

@ClassImport(classes = [PlainBean::class], annotate = [Bean::class, Introspected::class])
class $name
""".toString() }
        def create = { SymbolProcessorEnvironment environment -> processor.newInstance(environment) }
        def generated = {
            def names = []
            new File(workingDir, 'ksp').eachFileRecurse { if (it.file && it.name.contains(output)) { names << it.name } }
            names.toSet()
        }

        when:
        def outputs = compile(['A.kt': source('A'), 'B.kt': source('B')], create, incremental([]))
        def names = generated()

        then:
        names.any { it.endsWith('.class') }
        outputs.findAll { it.key.contains(output) }.every { it.value.originatingFiles as Set == ['A.kt', 'B.kt'] as Set }

        when:
        new File(workingDir, 'sources/A.kt').delete()
        def outputsWithoutA = compile(['B.kt': source('B')], create, incremental([], ['A.kt'])).findAll { it.key.contains(output) }

        then:
        generated() == names
        outputsWithoutA.keySet() == outputs.keySet().findAll { it.contains(output) }
        outputsWithoutA.every { it.value.originatingFiles == ['B.kt'] }

        where:
        processor                  | output
        BeanDefinitionProcessor    | 'PlainBean$Definition'
        TypeElementSymbolProcessor | 'PlainBean$Introspection'
    }

    void "each file recording a type owns its record and the service entry of the record"() {
        given:
        def outputs = compileVisitors([
            'First.kt': '''
package owners

import io.micronaut.core.annotation.TypeHierarchyImport

@TypeHierarchyImport(classes = [java.util.ArrayList::class, Shared::class])
class First
''',
            'Second.kt': '''
package owners

import io.micronaut.core.annotation.TypeHierarchyImport

@TypeHierarchyImport(classes = [java.util.ArrayList::class, Shared::class])
class Second
''',
            'Shared.kt': '''
package owners

class Shared : java.util.function.Supplier<String> {
    override fun get(): String = ""
}
'''])
        def serviceDir = 'META-INF.micronaut.' + TypeHierarchy.name + File.separator
        def records = outputs.findAll { it.key.contains('$TypeHierarchy') }

        expect: "a class and its service entry per record, both from the file of the class that recorded the type, so that changing one file keeps the record of the other"
        records.keySet() == ['owners.$$java.util.$ArrayList$TypeHierarchy$$First', 'owners.$Shared$TypeHierarchy$$First',
                             'owners.$$java.util.$ArrayList$TypeHierarchy$$Second', 'owners.$Shared$TypeHierarchy$$Second']
            .collectMany { [it + '.class', serviceDir + it + '.'] } as Set
        records.every { !it.value.aggregating && it.value.originatingFiles == [it.key.contains('$$First') ? 'First.kt' : 'Second.kt'] }
    }

    void "a file visited again from a second file is written again from both files when only the second one changes"() {
        when:
        compileIncrementally(['A.kt': 'package names\n\nclass A\n', 'B.kt': 'package names\n\nclass B\n'], [])
        compileIncrementally(['A.kt': 'package names\n\nclass A\n', 'B.kt': 'package names\n\nclass C\n'], ['B.kt'])

        then:
        new File(workingDir, 'ksp/sources/resources/names.txt').text == 'A,C'
    }

    void "an aggregating output written once every round is over names the files of its originating classes"() {
        when:
        def outputs = compileVisitor(API_SOURCES, new ApiNamesVisitor())

        then:
        outputs['.api-names.txt'].aggregating
        outputs['.api-names.txt'].originatingFiles.sort(false) == ['ApiA.kt', 'ApiB.kt']
    }

    void "an aggregating output is written again from its unchanged originating files when another file changes"() {
        when:
        compileIncrementally(API_SOURCES, [], new ApiNamesVisitor())
        compileIncrementally(API_SOURCES + ['Other.kt': 'package names\n\nclass Other {\n    fun changed() = 1\n}\n'], ['Other.kt'], new ApiNamesVisitor())

        then:
        new File(workingDir, 'ksp/sources/resources/api-names.txt').text == 'ApiA,ApiB'
    }

    void "an aggregating output is written again from its unchanged originating files when only the classpath changes"() {
        when:
        compileIncrementally(API_SOURCES, [], new ApiNamesVisitor())
        compileIncrementally(API_SOURCES, [], new ApiNamesVisitor(), ['java.util.ArrayList'])

        then:
        new File(workingDir, 'ksp/sources/resources/api-names.txt').text == 'ApiA,ApiB'
    }

    void "an aggregating output written once every round is over names the file of a method kept from an earlier round"() {
        when:"the visitor generates a Kotlin source in the first round, so that KSP runs a second one before finish()"
        def outputs = compileVisitor(METHOD_SOURCES, new ApiMethodsVisitor())

        then:
        outputs['names.ApiGenerated.kt'] != null
        outputs['.api-methods.txt'].aggregating
        outputs['.api-methods.txt'].originatingFiles == ['ApiA.kt']
    }

    void "an aggregating output from a method kept from an earlier round is written again when another file changes"() {
        when:
        compileIncrementally(METHOD_SOURCES, [], new ApiMethodsVisitor())
        compileIncrementally(METHOD_SOURCES + ['Other.kt': 'package names\n\nclass Other {\n    fun changed() = 1\n}\n'], ['Other.kt'], new ApiMethodsVisitor())

        then:
        new File(workingDir, 'ksp/sources/resources/api-methods.txt').text == 'apiMethod'
    }

    void "a file visited by two paths to the same package and name is created once"() {
        when:
        def outputs = compileVisitor(['Test.kt': 'package names\n\nclass Test\n'], new NamesVisitor(['foo.bar/names.txt', 'foo/bar/names.txt']))

        then:
        outputs.keySet() == ['foo.bar.names.txt'] as Set
    }

    private static Map<String, Output> compile(String fileName, String source) {
        return compile([(fileName): source]) { SymbolProcessorEnvironment environment -> new BeanDefinitionProcessor(environment) }
    }

    private static Map<String, Output> compileVisitors(Map<String, String> sources) {
        return compile(sources) { SymbolProcessorEnvironment environment -> new TypeElementSymbolProcessor(environment) }
    }

    private Map<String, Output> compileIncrementally(Map<String, String> sources, List<String> modifiedSources,
                                                     TypeElementVisitor<?, ?> visitor = new NamesVisitor(['names.txt']),
                                                     List<String> changedClasses = []) {
        return compileVisitor(sources, visitor, incremental(modifiedSources, [], changedClasses))
    }

    private Closure<?> incremental(List<String> modifiedSources, List<String> removedSources = [], List<String> changedClasses = []) {
        return { KotlinCompilation compilation ->
            compilation.workingDir = workingDir
            KspKt.setKspIncremental(compilation, true)
            // the compilation clears the caches of KSP before every run
            (compilation.precursorTools['ksp2'] as Ksp2PrecursorTool).onBuilder = { builder ->
                builder.cachesDir = new File(workingDir, 'caches')
                builder.modifiedSources = modifiedSources.collect { new File(workingDir, "sources/$it") }
                builder.removedSources = removedSources.collect { new File(workingDir, "sources/$it") }
                builder.changedClasses = changedClasses
            }
        }
    }

    private static Map<String, Output> compileVisitor(Map<String, String> sources, TypeElementVisitor<?, ?> visitor, Closure<?> configure = {}) {
        return compile(sources, { SymbolProcessorEnvironment environment ->
            new TypeElementSymbolProcessor(environment) {
                @Override
                protected Collection<TypeElementVisitor<?, ?>> findTypeElementVisitors() {
                    return [visitor]
                }
            }
        }, configure)
    }

    private static Map<String, Output> compile(Map<String, String> sources, Closure<SymbolProcessor> processor, Closure<?> configure = {}) {
        Map<String, Output> outputs = [:]
        def compilation = new KotlinCompilation()
        Ksp2Kt.useKsp2(compilation)
        compilation.languageVersion = '2.4'
        compilation.kotlincArguments = ['-Xsuppress-version-warnings', '-Xannotation-default-target=first-only']
        compilation.classpaths = System.getProperty('java.class.path').split(File.pathSeparator)
            .findAll { !it.isEmpty() }
            .collect { new File(it) }
            .findAll { !it.name.startsWith('kotlin-compiler-embeddable-') && !it.name.startsWith('symbol-processing-aa-embeddable-') }
        compilation.sources = sources.collect { SourceFile.@Companion.kotlin(it.key, it.value, true) }
        KspKt.setSymbolProcessorProviders(compilation, [new RecordingProcessorProvider(outputs, processor)] as List<SymbolProcessorProvider>)
        configure(compilation)
        def result = compilation.compile()
        assert result.exitCode == KotlinCompilation.ExitCode.OK: result.messages
        return outputs
    }

    /**
     * The dependencies of a generated file, read while its originating files are still valid.
     */
    @Immutable
    private static class Output {
        boolean aggregating
        List<String> originatingFiles

        static Output of(Dependencies dependencies) {
            new Output(dependencies.aggregating, dependencies.originatingFiles*.fileName)
        }
    }

    private static class RecordingProcessorProvider implements SymbolProcessorProvider {
        private final Map<String, Output> outputs
        private final Closure<SymbolProcessor> processor

        RecordingProcessorProvider(Map<String, Output> outputs, Closure<SymbolProcessor> processor) {
            this.outputs = outputs
            this.processor = processor
        }

        @Override
        SymbolProcessor create(SymbolProcessorEnvironment environment) {
            def codeGenerator = new RecordingCodeGenerator(environment.codeGenerator, outputs)
            return processor.call(new SymbolProcessorEnvironment(
                environment.options,
                environment.kotlinVersion,
                codeGenerator,
                environment.logger,
                environment.apiVersion,
                environment.compilerVersion,
                environment.platforms,
                environment.kspVersion
            ))
        }
    }

    private static class RecordingCodeGenerator implements CodeGenerator {
        @Delegate
        private final CodeGenerator delegate
        private final Map<String, Output> outputs

        RecordingCodeGenerator(CodeGenerator delegate, Map<String, Output> outputs) {
            this.delegate = delegate
            this.outputs = outputs
        }

        @Override
        OutputStream createNewFile(Dependencies dependencies, String packageName, String fileName, String extensionName) {
            outputs["$packageName.$fileName.$extensionName".toString()] = Output.of(dependencies)
            return delegate.createNewFile(dependencies, packageName, fileName, extensionName)
        }

        @Override
        OutputStream createNewFileByPath(Dependencies dependencies, String path, String extensionName) {
            outputs["$path.$extensionName".toString()] = Output.of(dependencies)
            return delegate.createNewFileByPath(dependencies, path, extensionName)
        }
    }

    /**
     * An aggregating visitor writing, once every round is over, the names of the classes whose names start with
     * {@code Api}, from those classes.
     */
    private static class ApiNamesVisitor implements TypeElementVisitor<Object, Object> {
        private final List<ClassElement> apis = []

        @Override
        void visitClass(ClassElement element, VisitorContext context) {
            if (element.simpleName.startsWith('Api')) {
                apis << element
            }
        }

        @Override
        void finish(VisitorContext context) {
            if (apis.isEmpty()) {
                return
            }
            context.visitGeneratedFile('api-names.txt', apis as Element[]).orElseThrow().openWriter().withWriter {
                it.write(apis*.simpleName.sort().join(','))
            }
        }

        @Override
        TypeElementVisitor.VisitorKind getVisitorKind() {
            return TypeElementVisitor.VisitorKind.AGGREGATING
        }
    }

    /**
     * An aggregating visitor writing, once every round is over, the names of the methods whose names start with
     * {@code api}, from those methods only. It generates a Kotlin source from {@code Gen} in the first round, so that
     * the methods it keeps come from an earlier round than the one before {@code finish()}.
     */
    private static class ApiMethodsVisitor implements TypeElementVisitor<Object, Object> {
        private final List<MethodElement> methods = []
        private final Set<String> names = new TreeSet<>()
        private boolean generated

        @Override
        void visitClass(ClassElement element, VisitorContext context) {
            if (!generated && element.simpleName == 'Gen') {
                generated = true
                context.visitGeneratedSourceFile('names', 'ApiGenerated', element).orElseThrow().openWriter().withWriter {
                    it.write('package names\n\nclass ApiGenerated\n')
                }
            }
        }

        @Override
        void visitMethod(MethodElement element, VisitorContext context) {
            if (element.name.startsWith('api')) {
                methods << element
                names << element.name
            }
        }

        @Override
        void finish(VisitorContext context) {
            if (methods.isEmpty()) {
                return
            }
            context.visitGeneratedFile('api-methods.txt', methods as Element[]).orElseThrow().openWriter().withWriter {
                it.write(names.join(','))
            }
        }

        @Override
        TypeElementVisitor.VisitorKind getVisitorKind() {
            return TypeElementVisitor.VisitorKind.AGGREGATING
        }
    }

    /**
     * Writes the names of the classes visited so far to each of its paths, from the class it visits.
     */
    private static class NamesVisitor implements TypeElementVisitor<Object, Object> {
        private final List<String> paths
        private final Set<String> names = new TreeSet<>()

        NamesVisitor(List<String> paths) {
            this.paths = paths
        }

        @Override
        void visitClass(ClassElement element, VisitorContext context) {
            names << element.simpleName
            for (String path : paths) {
                context.visitGeneratedFile(path, element).orElseThrow().openWriter().withWriter { it.write(names.join(',')) }
            }
        }

        @Override
        TypeElementVisitor.VisitorKind getVisitorKind() {
            return TypeElementVisitor.VisitorKind.ISOLATING
        }
    }
}
