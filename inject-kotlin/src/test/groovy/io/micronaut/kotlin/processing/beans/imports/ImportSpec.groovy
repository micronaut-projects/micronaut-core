package io.micronaut.kotlin.processing.beans.imports

import io.micronaut.annotation.processing.test.AbstractKotlinCompilerSpec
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

    void "test the JSR-330 TCK passes with its packages imported"() {
        given:
        def context = buildContext('''
package ktck

import io.micronaut.context.annotation.Import

@Import(packages = ["org.atinject.tck.auto", "org.atinject.tck.auto.accessories"], annotated = ["*"])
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

    void "test the methods of a Java supertype are injected before the fields of its Java subtype"() {
        given:
        def context = buildContext("""
package korder

import io.micronaut.context.annotation.Import
import jakarta.inject.Singleton

@Import(classes = [${LIBRARY}.PlainBean::class])
@Singleton
class Bean : ${LIBRARY}.InjectedSubtype()
""")

        when:
        def bean = getBean(context, 'korder.Bean')

        then:
        bean.subtypeField != null
        bean.methodInjected
        !bean.fieldInjectedBeforeMethod

        cleanup:
        context.close()
    }
}
