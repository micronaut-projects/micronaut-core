package io.micronaut.inject.foreach.origin

import io.micronaut.context.ApplicationContext
import io.micronaut.inject.BeanDefinition
import io.micronaut.inject.qualifiers.PrimaryQualifier
import io.micronaut.inject.qualifiers.Qualifiers
import spock.lang.Specification

class EachBeanOriginSpec extends Specification {

    void "each bean uses its own origin with a #kind factory bean next to the configured '#configured'"() {
        given:
        ApplicationContext context = run(kind, configured)

        expect:
        names(context, Db) == ['configured', 'factory']
        names(context, DbOperations) == ['configured', 'factory']
        names(context, DbTransactions) == ['configured', 'factory']
        names(context, DbSession) == ['configured', 'factory']

        and: "the configured one is found by its name"
        context.getBean(DbOperations, Qualifiers.byName(configured)).name() == 'configured'
        context.getBean(DbSession, Qualifiers.byName(configured)).name() == 'configured'

        cleanup:
        context.close()

        where:
        [kind, configured] << [['primary-named', 'primary', 'named', 'unqualified'], ['default', 'other']].combinations()
    }

    void "the named factory bean of kind #kind is found by its name"() {
        given:
        ApplicationContext context = run(kind, 'default')

        expect:
        context.getBean(DbOperations, Qualifiers.byName('reports')).name() == 'factory'
        context.getBean(DbTransactions, Qualifiers.byName('reports')).name() == 'factory'
        context.getBean(DbSession, Qualifiers.byName('reports')).name() == 'factory'

        cleanup:
        context.close()

        where:
        kind << ['primary-named', 'named']
    }

    void "each bean uses its own origin with two unnamed primary beans"() {
        given:
        ApplicationContext context = run('two-primaries', null)

        expect:
        names(context, DbOperations) == ['factory', 'second']
        names(context, DbTransactions) == ['factory', 'second']
        names(context, DbSession) == ['factory', 'second']

        cleanup:
        context.close()
    }

    void "the each bean of the only unnamed primary bean is the primary one"() {
        given:
        ApplicationContext context = run('primary', 'other')

        when:
        DbOperations operations = context.getBean(DbOperations)

        then:
        operations.name() == 'factory'
        operations.is(context.getBean(DbOperations, PrimaryQualifier.instance()))
        context.getBeanDefinition(DbOperations).primary

        cleanup:
        context.close()
    }

    void "an unnamed primary bean next to '#configured' selects a primary bean that is not derived from it"() {
        given:
        ApplicationContext context = run('primary', configured)

        when:
        DbDialect dialect = context.getBeanDefinitions(DbDialect).collect { context.getBean(it) }.find { it.db().name() == 'factory' }

        then:
        dialect.dialect().is(context.getBean(Dialect))

        cleanup:
        context.close()

        where:
        configured << ['default', 'other', null]
    }

    void "the origin is preferred to the beans derived from it"() {
        given:
        ApplicationContext context = run('unqualified', null)

        expect:
        context.getBean(DbName).origin().is(context.getBean(Db))

        cleanup:
        context.close()
    }

    void "the interceptor of a bean that is not an each bean gets no qualifier"() {
        given:
        ApplicationContext context = run('named', null)

        expect:
        context.getBean(PlainSession).qualifier() == 'null'
        context.getBean(DbSession).qualifier() == "@Named('reports')"

        cleanup:
        context.close()
    }

    private static ApplicationContext run(String kind, String configured) {
        Map<String, Object> properties = ['spec.name': 'EachBeanOriginSpec', 'factory.kind': kind]
        if (configured != null) {
            properties["dbs.${configured}.url".toString()] = 'configured'
        }
        ApplicationContext.run(properties)
    }

    private static <T extends HasName> List<String> names(ApplicationContext context, Class<T> type) {
        context.getBeanDefinitions(type).collect { BeanDefinition<T> definition -> context.getBean(definition).name() }.sort()
    }
}
