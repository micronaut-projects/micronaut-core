package io.micronaut.kotlin.processing.beans.imports

import io.micronaut.annotation.processing.test.AbstractKotlinCompilerSpec
import io.micronaut.core.beans.BeanIntrospector
import io.micronaut.kotlin.processing.beans.imports.library.DeprecatedBean
import io.micronaut.kotlin.processing.beans.imports.library.PlainBean
import io.micronaut.kotlin.processing.beans.imports.library.QualifiedBean
import junit.framework.TestResult
import org.atinject.tck.Tck
import org.atinject.tck.auto.Car
import spock.lang.Issue

@Issue("https://github.com/micronaut-projects/micronaut-core/issues/11952")
class ImportSpec extends AbstractKotlinCompilerSpec {

    private static final String LIBRARY = 'io.micronaut.kotlin.processing.beans.imports.library'

    void "test the JSR-330 TCK passes with its packages imported by #importer"() {
        given:
        def context = buildContext("""
package ktck

import io.micronaut.context.annotation.*

$importer
class Imports
""", true)
        def result = new TestResult()

        when:
        Tck.testsFor(context.getBean(Car), false, true).run(result)

        then:
        result.runCount() > 0
        (result.failures().toList() + result.errors().toList())*.toString() == []

        cleanup:
        context.close()

        where:
        importer << [
            '@Import(packages = ["org.atinject.tck.auto", "org.atinject.tck.auto.accessories"], annotated = ["*"])',
            '@ClassImport(packages = ["org.atinject.tck.auto", "org.atinject.tck.auto.accessories"], annotate = [Bean::class])'
        ]
    }

    void "test @Import of a package imports the classes with a scope or a qualifier by default"() {
        given:
        def context = buildContext("""
package kimportdefault

import io.micronaut.context.annotation.Import

@Import(packages = ["$LIBRARY"], classes = [${LIBRARY}.PlainBean::class])
class Imports
""")

        expect:
        context.getBean(QualifiedBean).plain.name == 'plain'
        context.containsBean(QualifiedBean.Nested)
        !context.containsBean(DeprecatedBean)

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
}
