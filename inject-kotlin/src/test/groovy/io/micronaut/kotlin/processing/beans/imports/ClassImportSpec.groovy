package io.micronaut.kotlin.processing.beans.imports

import com.google.devtools.ksp.processing.Dependencies
import com.google.devtools.ksp.processing.Resolver
import com.google.devtools.ksp.processing.SymbolProcessor
import com.google.devtools.ksp.processing.SymbolProcessorEnvironment
import com.google.devtools.ksp.processing.SymbolProcessorProvider
import io.micronaut.annotation.processing.test.AbstractKotlinCompilerSpec
import io.micronaut.annotation.processing.test.KotlinCompiler
import io.micronaut.context.annotation.Bean
import io.micronaut.core.annotation.Introspected
import io.micronaut.core.beans.BeanIntrospector
import io.micronaut.inject.ast.ClassElement
import io.micronaut.inject.visitor.TypeElementVisitor
import io.micronaut.inject.visitor.VisitorContext
import io.micronaut.kotlin.processing.beans.imports.library.DeprecatedBean
import io.micronaut.kotlin.processing.beans.imports.library.FieldBean
import io.micronaut.kotlin.processing.beans.imports.library.PlainBean
import io.micronaut.kotlin.processing.beans.imports.library.QualifiedBean
import io.micronaut.kotlin.processing.visitor.TypeElementSymbolProcessor
import junit.framework.TestResult
import org.atinject.tck.Tck
import org.atinject.tck.auto.Car
import spock.lang.Issue

@Issue("https://github.com/micronaut-projects/micronaut-core/issues/11952")
class ClassImportSpec extends AbstractKotlinCompilerSpec {

    private static final String LIBRARY = 'io.micronaut.kotlin.processing.beans.imports.library'

    void "test the JSR-330 TCK passes with its packages imported"() {
        given:
        def context = buildContext('''
package ktck

import io.micronaut.context.annotation.Bean
import io.micronaut.context.annotation.ClassImport

@ClassImport(packages = ["org.atinject.tck.auto", "org.atinject.tck.auto.accessories"], annotate = [Bean::class])
class Imports
''', true)
        def result = new TestResult()

        when:
        Tck.testsFor(context.getBean(Car), false, true).run(result)

        then:
        result.runCount() > 0
        (result.failures().toList() + result.errors().toList())*.toString() == []

        cleanup:
        context.close()
    }

    void "test repeated @ClassImport runs the visitors on compiled classes with the annotations of each import"() {
        given:
        def context = buildContext("""
package kclassimport

import io.micronaut.context.annotation.ClassImport
import io.micronaut.core.annotation.Introspected
import jakarta.inject.Singleton

class Outer {
    @ClassImport(classes = [${LIBRARY}.PlainBean::class], annotate = [Introspected::class, Singleton::class])
    @ClassImport(packages = ["$LIBRARY"], excludedAnnotations = [Deprecated::class, java.lang.Deprecated::class], annotateNames = ["io.micronaut.context.annotation.Bean"])
    class Imports
}
""")
        def introspection = BeanIntrospector.forClassLoader(context.classLoader).findIntrospection(PlainBean)

        expect:
        introspection.present
        introspection.get().getRequiredProperty('name', String).get(new PlainBean()) == 'plain'
        context.getBeanDefinition(PlainBean).singleton
        context.getBean(QualifiedBean).plain.is(context.getBean(PlainBean))
        context.containsBean(QualifiedBean.Nested)
        !context.containsBean(DeprecatedBean)

        cleanup:
        context.close()
    }

    void "test @ClassImport of a class annotated with @Import adds the beans that class imports"() {
        given:
        def context = buildContext("""
package knested

import io.micronaut.context.annotation.ClassImport

@ClassImport(classes = [${LIBRARY}.configuration.LibraryConfiguration::class])
class Imports
""")

        expect:
        context.getBean(DeprecatedBean)

        cleanup:
        context.close()
    }

    void "test @ClassImport on a class annotated with @#annotation is ignored"() {
        given:
        def context = buildContext("""
package kskipped

import io.micronaut.context.annotation.ClassImport
import io.micronaut.core.annotation.Introspected
import jakarta.inject.Singleton

class Outer {
    @io.micronaut.core.annotation.$annotation
    @ClassImport(classes = [${LIBRARY}.PlainBean::class], annotate = [Introspected::class, Singleton::class])
    class Imports
}
""")

        expect:
        !context.containsBean(PlainBean)
        !BeanIntrospector.forClassLoader(context.classLoader).findIntrospection(PlainBean).present

        cleanup:
        context.close()

        where:
        annotation << ['Generated', 'Vetoed']
    }

    void "test @ClassImport of a class introspected by field access finds its public fields"() {
        given:
        def classLoader = KotlinCompiler.buildClassLoader("Imports", """
package kfields

import io.micronaut.context.annotation.ClassImport

@ClassImport(classes = [${LIBRARY}.FieldBean::class])
class Imports
""")
        def introspection = BeanIntrospector.forClassLoader(classLoader).findIntrospection(FieldBean).get()

        expect:
        introspection.getRequiredProperty('value', String).get(new FieldBean()) == 'field'
    }

    void "test a class generated in a later round imports a class again to add #second.simpleName to #first.simpleName"() {
        when:
        def classLoader = KotlinCompiler.buildClassLoader('First', importer('First', first), [generating(importer('Second', second))])

        then:
        BeanIntrospector.forClassLoader(classLoader).findIntrospection(PlainBean).present
        classLoader.loadClass(PlainBean.package.name + '.$PlainBean$Definition')

        where:
        first        | second
        Bean         | Introspected
        Introspected | Bean
    }

    void "test a visitor of every class writes one file for a class imported in two rounds"() {
        when:
        def classLoader = KotlinCompiler.buildClassLoader('First', importer('First', Bean), [
                generating(importer('Second', Introspected)),
                { SymbolProcessorEnvironment environment ->
                    new TypeElementSymbolProcessor(environment) {
                        @Override
                        protected Collection<TypeElementVisitor<?, ?>> findTypeElementVisitors() {
                            return [new WritingVisitor()]
                        }
                    }
                } as SymbolProcessorProvider
        ])

        then:
        classLoader.getResource('written/PlainBean.class') != null
        BeanIntrospector.forClassLoader(classLoader).findIntrospection(PlainBean).present
    }

    void "test @ClassImport of an unknown class fails the compilation"() {
        when:
        buildContext('''
package kunknown

import io.micronaut.context.annotation.ClassImport

@ClassImport(classNames = ["does.not.Exist"])
class Imports
''')

        then:
        def e = thrown(RuntimeException)
        e.message.contains('Cannot access class [does.not.Exist]')
    }

    private static String importer(String name, Class<?> annotation) {
        return """
package krounds

@io.micronaut.context.annotation.ClassImport(classes = [${LIBRARY}.PlainBean::class], annotate = [${annotation.name}::class])
class $name
"""
    }

    /**
     * A processor that generates the source in the first round.
     */
    private static SymbolProcessorProvider generating(String source) {
        return { SymbolProcessorEnvironment environment ->
            boolean generated = false
            return { Resolver resolver ->
                if (!generated) {
                    generated = true
                    environment.codeGenerator.createNewFile(new Dependencies(false), 'krounds', 'Second', 'kt')
                            .withCloseable { it << source }
                }
                return []
            } as SymbolProcessor
        } as SymbolProcessorProvider
    }

    /**
     * Writes a file for each imported class it visits.
     */
    private static class WritingVisitor implements TypeElementVisitor<Object, Object> {

        @Override
        void visitClass(ClassElement element, VisitorContext context) {
            if (element.name == PlainBean.name) {
                context.visitClass('written.PlainBean', element).close()
            }
        }

        @Override
        TypeElementVisitor.VisitorKind getVisitorKind() {
            return TypeElementVisitor.VisitorKind.ISOLATING
        }
    }
}
