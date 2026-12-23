package io.micronaut.inject.visitor.rounds

import io.micronaut.annotation.processing.TypeElementVisitorProcessor
import io.micronaut.inject.ast.ClassElement
import io.micronaut.inject.ast.Element
import io.micronaut.inject.ast.ElementQuery
import io.micronaut.inject.ast.MethodElement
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

    void "a factory registered from finishCompilation and from finish produces its beans in both"() {
        when:
        Map<String, List<String>> files = compile(new FactoryVisitor(['Factory'], ['Factory']), true)

        then:
        definitions(files) == [
                '$Factory$Factory0$Definition': [],
                '$Factory$Create0$Definition' : [],
                '$Factory$Factory1$Definition': ['registerbean.Factory'],
                '$Factory$Create1$Definition' : ['registerbean.Factory']
        ]
        serviceEntries(files) == definitions(files)
    }

    void "the beans a factory registered for another class produces follow from both classes"() {
        when:
        Map<String, List<String>> files = compile(new FactoryVisitor([], ['A']), gradle)

        then:"the definition of the product would otherwise outlive the class the factory is registered for"
        definitions(files) == [
                '$A$Factory0$Definition'     : factoryOrigins,
                '$Factory$Create0$Definition': productOrigins
        ]
        serviceEntries(files) == definitions(files)

        where:
        gradle | factoryOrigins                             | productOrigins
        true   | []                                         | []
        false  | ['registerbean.A', 'registerbean.Factory'] | ['registerbean.Factory', 'registerbean.A']
    }

    void "a bean registered for methods of the same name of several classes follows from every class"() {
        when:
        Map<String, List<String>> files = compile(new MethodOriginsVisitor(['A', 'B']), gradle)

        then:
        definitions(files) == ['$A$RegisteredRecord0$Definition': origins]
        serviceEntries(files) == definitions(files)

        where:
        gradle | origins
        true   | []
        false  | ['registerbean.A', 'registerbean.B']
    }

    void "a bean registered for parameters of the same name of several classes follows from every class"() {
        when:"the parameter of the other class comes before the one of the class the bean is named after"
        Map<String, List<String>> files = compile(new ParameterOriginsVisitor(['A', 'B', 'A']), gradle)

        then:
        definitions(files) == ['$A$RegisteredRecord0$Definition': origins]
        serviceEntries(files) == definitions(files)

        where:
        gradle | origins
        true   | []
        false  | ['registerbean.A', 'registerbean.B', 'registerbean.A']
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
    static void create(String id) {
    }

    static class Nested {
    }
}
""")
        }
        files.add(Files.writeString(sourceDir.resolve('Factory.java'), '''
package registerbean;

public class Factory {
    public Product create() {
        return new Product();
    }

    public static class Product {
    }
}
'''))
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

        protected void register(VisitorContext context, List<String> origins) {
            if (origins) {
                ClassElement beanType = context.getRequiredClassElement(RegisteredRecord.name, context.elementAnnotationMetadataFactory)
                context.registerBean(beanType, classes(context, origins))
            }
        }

        protected static ClassElement[] classes(VisitorContext context, List<String> names) {
            return names.collect { context.getClassElement('registerbean.' + it).orElseThrow() } as ClassElement[]
        }
    }

    /**
     * Registers the factory, with the beans it produces, instead of a class that produces none.
     */
    static class FactoryVisitor extends FinalRoundVisitor {

        FactoryVisitor(List<String> compilationOrigins, List<String> finishOrigins) {
            super(compilationOrigins, finishOrigins)
        }

        @Override
        protected void register(VisitorContext context, List<String> origins) {
            if (origins) {
                context.registerBean(context.getClassElement('registerbean.Factory').orElseThrow(), classes(context, origins))
                        .produceBeans(ElementQuery.ALL_METHODS.onlyInstance().onlyDeclared())
            }
        }
    }

    /**
     * Registers a bean from {@code finish} for the method {@code create} of each class.
     */
    static class MethodOriginsVisitor extends FinalRoundVisitor {

        MethodOriginsVisitor(List<String> finishOrigins) {
            super([], finishOrigins)
        }

        @Override
        protected void register(VisitorContext context, List<String> origins) {
            if (origins) {
                ClassElement beanType = context.getRequiredClassElement(RegisteredRecord.name, context.elementAnnotationMetadataFactory)
                context.registerBean(beanType, classes(context, origins).collect {
                    it.getEnclosedElement(ElementQuery.ALL_METHODS.onlyDeclared().named('create')).orElseThrow()
                } as MethodElement[])
            }
        }
    }

    /**
     * Registers a bean from {@code finish} for the first class, followed by the parameter {@code id} of the method
     * {@code create} of each of the other ones.
     */
    static class ParameterOriginsVisitor extends FinalRoundVisitor {

        ParameterOriginsVisitor(List<String> finishOrigins) {
            super([], finishOrigins)
        }

        @Override
        protected void register(VisitorContext context, List<String> origins) {
            if (origins) {
                ClassElement beanType = context.getRequiredClassElement(RegisteredRecord.name, context.elementAnnotationMetadataFactory)
                ClassElement[] classes = classes(context, origins)
                List<Element> elements = [classes.head()]
                elements.addAll(classes.tail().collect {
                    it.getEnclosedElement(ElementQuery.ALL_METHODS.onlyDeclared().named('create')).orElseThrow().parameters[0]
                })
                context.registerBean(beanType, elements as Element[])
            }
        }
    }
}
