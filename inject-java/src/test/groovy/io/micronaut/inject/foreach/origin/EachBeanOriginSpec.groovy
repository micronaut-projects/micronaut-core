package io.micronaut.inject.foreach.origin

import io.micronaut.context.ApplicationContext
import io.micronaut.context.RuntimeBeanDefinition
import io.micronaut.core.type.Argument
import io.micronaut.inject.BeanDefinition
import io.micronaut.inject.qualifiers.EachBeanPrimaryQualifier
import io.micronaut.inject.qualifiers.EachBeanQualifier
import io.micronaut.inject.qualifiers.PrimaryQualifier
import io.micronaut.inject.qualifiers.Qualifiers
import spock.lang.Specification

import java.util.function.Supplier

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

    void "each bean uses its own origin with two primary runtime beans"() {
        given:
        ApplicationContext context = run('none', null)
        ['first', 'second'].each { name ->
            context.registerBeanDefinition(RuntimeBeanDefinition.builder(Db, { { -> name } as Db } as Supplier)
                    .qualifier(PrimaryQualifier.instance()).singleton(true).build())
        }

        expect:
        names(context, DbOperations) == ['first', 'second']
        names(context, DbTransactions) == ['first', 'second']
        names(context, DbSession) == ['first', 'second']

        cleanup:
        context.close()
    }

    void "the active beans of an unnamed primary origin do not include another primary origin"() {
        given:
        ApplicationContext context = run('two-primaries', null)
        names(context, Db)

        expect:
        context.getBeanDefinitions(DbOperations).every { BeanDefinition<DbOperations> definition ->
            def qualifier = definition.declaredQualifier
            [
                    qualifier,
                    Qualifiers.byQualifiers(qualifier, PrimaryQualifier.instance()),
                    Qualifiers.byQualifiers(PrimaryQualifier.instance(), Qualifiers.byQualifiers(qualifier, PrimaryQualifier.instance()))
            ].every {
                context.getActiveBeanRegistrations(it)*.bean.findAll { it instanceof Db }*.name() == [context.getBean(definition).name()]
            }
        }

        cleanup:
        context.close()
    }

    void "a composite qualifier applies its parts in order to the active beans"() {
        given:
        ApplicationContext context = run('unqualified', null)
        BeanDefinition<Db> originDefinition = context.getBeanDefinition(Db)
        def origin = new EachBeanQualifier(originDefinition)
        def derived = RuntimeBeanDefinition.builder(DbDialect, { new DbDialect(context.getBean(Db), null) } as Supplier)
                .qualifier(origin).singleton(true).build()
        context.registerBeanDefinition(derived)
        context.getBean(Db)
        context.getBean(derived)

        expect:
        context.getActiveBeanRegistrations(origin)*.bean == [context.getBean(Db)]
        context.getActiveBeanRegistrations(Qualifiers.byQualifiers(origin, Qualifiers.byType(DbDialect))).empty
        context.getActiveBeanRegistrations(Qualifiers.byQualifiers(Qualifiers.byType(DbDialect), origin))*.bean == [context.getBean(derived)]

        and: "each other part sees a bean as one of its own type"
        def holder = RuntimeBeanDefinition.builder(Argument.of(List, String), { ['held'] } as Supplier).qualifier(origin).singleton(true).build()
        context.registerBeanDefinition(holder)
        context.getBean(holder) == ['held']
        context.getActiveBeanRegistrations(Qualifiers.byQualifiers(Qualifiers.byTypeArguments(String), Qualifiers.byType(List), origin))*.bean == [['held']]
        context.getActiveBeanRegistrations(Qualifiers.byQualifiers(Qualifiers.byTypeArguments(Integer), Qualifiers.byType(List), origin)).empty

        cleanup:
        context.close()
    }

    void "a composite qualifier compares the active beans of an origin to find the closest type argument"() {
        given:
        ApplicationContext context = run('unqualified', null)
        def origin = new EachBeanQualifier(context.getBeanDefinition(Db))
        [Integer, Number].each { Class<?> type ->
            def list = RuntimeBeanDefinition.builder(Argument.of(List, type), { [type.simpleName] } as Supplier)
                    .qualifier(origin).singleton(true).build()
            context.registerBeanDefinition(list)
            context.getBean(list)
        }

        expect:
        context.getActiveBeanRegistrations(Qualifiers.byQualifiers(Qualifiers.byType(List), origin))*.bean as Set == [['Integer'], ['Number']] as Set
        context.getActiveBeanRegistrations(Qualifiers.byQualifiers(Qualifiers.byType(List), origin, Qualifiers.byTypeArgumentsClosest(Integer)))*.bean == [['Integer']]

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
        context.getBeanDefinition(DbOperations).declaredQualifier == PrimaryQualifier.instance()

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

    void "a lookup of every type by the qualifier of an unqualified origin selects only the origin"() {
        given:
        ApplicationContext context = run('unqualified', null)
        BeanDefinition<Db> origin = context.getBeanDefinition(Db)

        expect:
        context.getBeanDefinitions(new EachBeanQualifier<Object>(origin)).toList() == [origin]

        cleanup:
        context.close()
    }

    void "a bean of any qualifier is not derived from an origin"() {
        given:
        ApplicationContext context = run('unqualified', null)
        BeanDefinition<Db> origin = context.getBeanDefinition(Db)
        context.registerBeanDefinition(RuntimeBeanDefinition.builder(HasName, { { -> 'any' } as HasName } as Supplier).qualifier(Qualifiers.any()).build())

        expect:
        context.getBeanDefinitions(HasName, new EachBeanQualifier<HasName>(origin)).toList() == [origin]
        !new EachBeanQualifier<HasName>(origin).doesQualify(HasName, context.getBeanDefinitions(HasName).find { it.declaredQualifier == Qualifiers.any() })

        cleanup:
        context.close()
    }

    void "a runtime bean with the qualifier of an unnamed primary origin is primary, and one of any qualifier is not"() {
        given:
        ApplicationContext context = run('two-primaries', null)
        def qualifier = context.getBeanDefinitions(DbOperations).first().declaredQualifier

        expect:
        qualifier instanceof EachBeanPrimaryQualifier
        RuntimeBeanDefinition.builder(String, { 'a' } as Supplier).qualifier(qualifier).build().primary
        !RuntimeBeanDefinition.builder(String, { 'a' } as Supplier).qualifier(Qualifiers.any()).build().primary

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
