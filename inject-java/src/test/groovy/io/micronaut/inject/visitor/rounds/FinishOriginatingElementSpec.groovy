package io.micronaut.inject.visitor.rounds

import io.micronaut.annotation.processing.TypeElementVisitorProcessor
import io.micronaut.inject.ast.ClassElement
import io.micronaut.inject.beanimport.naming.FilerRecordingProcessor
import io.micronaut.inject.visitor.ElementPostponedToNextRoundException
import io.micronaut.inject.visitor.TypeElementVisitor
import io.micronaut.inject.visitor.VisitorContext
import spock.lang.Specification
import spock.lang.TempDir

import javax.tools.Diagnostic
import javax.tools.DiagnosticCollector
import javax.tools.JavaFileObject
import javax.tools.StandardLocation
import javax.tools.ToolProvider
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path

/**
 * A bean registered from {@link TypeElementVisitor#finish(VisitorContext)} in the final round may follow from a single
 * class: its definition and service entry are then written with that class, so that Gradle stays incremental, unlike
 * those of a bean registered from {@link TypeElementVisitor#finishCompilation(VisitorContext)}.
 */
class FinishOriginatingElementSpec extends Specification {

    @TempDir
    Path tempDir

    void "a bean registered from finish in the final round is written with the class it follows from"() {
        when:
        Map<String, List<String>> files = compile(new FinalRoundVisitor(['A'], ['A']), gradle)

        then:"the beans are numbered in the order they were registered"
        definitions(files) == [
                '$A$RegisteredRecord0$Definition': compilationOrigins,
                '$A$RegisteredRecord1$Definition': ['registerbean.A']
        ]
        serviceEntries(files) == definitions(files)

        where:
        gradle | compilationOrigins
        true   | []
        false  | ['registerbean.A']
    }

    void "a bean registered from finish in the final round for several classes follows from the whole compilation"() {
        when:
        Map<String, List<String>> files = compile(new FinalRoundVisitor([], ['A', 'B']), gradle)

        then:"Gradle tracks a single class for each file, so it would miss a change of the other one"
        definitions(files) == ['$A$RegisteredRecord0$Definition': origins]
        serviceEntries(files) == definitions(files)

        where:
        gradle | origins
        true   | []
        false  | ['registerbean.A', 'registerbean.B']
    }

    void "a bean registered from finish in the final round for nested classes follows from their top level class"() {
        when:
        Map<String, List<String>> files = compile(new FinalRoundVisitor([], ['A', 'A$Nested']), true)

        then:
        definitions(files) == ['$A$RegisteredRecord0$Definition': ['registerbean.A']]
        serviceEntries(files) == definitions(files)
    }

    void "a bean registered while visiting a class postponed to the final round is written with that class"() {
        when:
        Map<String, List<String>> files = compile(new FinalRoundVisitor(['A'], ['A']) {
            private boolean postponed

            @Override
            void visitClass(ClassElement element, VisitorContext context) {
                if (element.name == 'registerbean.A') {
                    if (!postponed) {
                        postponed = true
                        throw new ElementPostponedToNextRoundException(element)
                    }
                    register(context, ['A'])
                }
            }
        }, true)

        then:"it is numbered before the beans registered once every round is over"
        definitions(files) == [
                '$A$RegisteredRecord0$Definition': ['registerbean.A'],
                '$A$RegisteredRecord1$Definition': [],
                '$A$RegisteredRecord2$Definition': ['registerbean.A']
        ]
        serviceEntries(files) == definitions(files)
    }

    private static Map<String, List<String>> definitions(Map<String, List<String>> files) {
        files.findAll { it.key.startsWith('registerbean/') }
                .collectEntries { path, types -> [(path - 'registerbean/' - '.class'): types] }
    }

    private static Map<String, List<String>> serviceEntries(Map<String, List<String>> files) {
        String prefix = 'META-INF/micronaut/io.micronaut.inject.BeanDefinitionReference/registerbean.'
        files.findAll { it.key.startsWith(prefix) }
                .collectEntries { path, types -> [(path - prefix): types] }
    }

    /**
     * @return For each generated file, the top level types of the originating elements given to the filer
     */
    private Map<String, List<String>> compile(TypeElementVisitor visitor, boolean gradle) {
        Path sourceDir = Files.createTempDirectory(tempDir, 'src')
        List<Path> files = ['A', 'B'].collect { name ->
            Files.writeString(sourceDir.resolve("${name}.java"), """
package registerbean;

public class $name {
    static class Nested {
    }
}
""")
        }
        def compiler = ToolProvider.systemJavaCompiler
        def diagnostics = new DiagnosticCollector<JavaFileObject>()
        compiler.getStandardFileManager(diagnostics, null, StandardCharsets.UTF_8).withCloseable { fileManager ->
            fileManager.setLocationFromPaths(StandardLocation.CLASS_OUTPUT, [Files.createTempDirectory(tempDir, 'classes')])
            def options = ['-proc:full', '-classpath', System.getProperty('java.class.path')]
            def task = compiler.getTask(null, fileManager, diagnostics, options, null, fileManager.getJavaFileObjectsFromPaths(files))
            Map<String, List<String>> originatingTypes = [:]
            def processor = new TypeElementVisitorProcessor() {
                @Override
                protected Collection<TypeElementVisitor> findTypeElementVisitors() {
                    return [visitor]
                }
            }
            task.setProcessors([new FilerRecordingProcessor(processor, originatingTypes, gradle)])
            assert task.call(): diagnostics.diagnostics.findAll { it.kind == Diagnostic.Kind.ERROR }.join('\n')
            return originatingTypes
        }
    }

    /**
     * Registers a bean from {@code finishCompilation}, and one from the call of {@code finish} that follows it, in the
     * final round, each for the given classes, or none without any.
     */
    static class FinalRoundVisitor implements TypeElementVisitor<Object, Object> {

        private final List<String> compilationOrigins
        private final List<String> finishOrigins
        private boolean compilationFinished

        FinalRoundVisitor(List<String> compilationOrigins, List<String> finishOrigins) {
            this.compilationOrigins = compilationOrigins
            this.finishOrigins = finishOrigins
        }

        @Override
        VisitorKind getVisitorKind() {
            return VisitorKind.ISOLATING
        }

        @Override
        void finishCompilation(VisitorContext context) {
            compilationFinished = true
            register(context, compilationOrigins)
        }

        @Override
        void finish(VisitorContext context) {
            if (compilationFinished) {
                register(context, finishOrigins)
            }
        }

        protected static void register(VisitorContext context, List<String> origins) {
            if (origins) {
                ClassElement beanType = context.getRequiredClassElement(RegisteredRecord.name, context.elementAnnotationMetadataFactory)
                context.registerBean(beanType, origins.collect { context.getClassElement('registerbean.' + it).orElseThrow() } as ClassElement[])
            }
        }
    }
}
