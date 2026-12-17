package io.micronaut.inject.requires

import io.micronaut.annotation.processing.test.AbstractTypeElementSpec
import io.micronaut.context.ApplicationContext
import io.micronaut.context.condition.Condition
import io.micronaut.context.condition.ConditionContext

import java.util.concurrent.atomic.AtomicInteger

class DisabledBeanTrackingSpec extends AbstractTypeElementSpec {

    void "scanning all bean definitions repeatedly does not track a disabled bean again"() {
        given:
        FailingCondition.EVALUATIONS.set(0)
        ApplicationContext context = buildContext('''
package test;

import io.micronaut.context.annotation.*;

@jakarta.inject.Singleton
class Present {
}

@Requires(missingBeans = Present.class)
@jakarta.inject.Singleton
class DisabledByMissingBeans {
}

@Requires(condition = io.micronaut.inject.requires.FailingCondition.class)
@jakarta.inject.Singleton
class DisabledByCondition {
}
''')

        when: "the definitions are scanned once"
        def definitions = context.getAllBeanDefinitions()
        def disabled = context.getDisabledBeans().findAll { it.beanType.name.startsWith('test.') }
        int evaluations = FailingCondition.EVALUATIONS.get()

        then: "each disabled bean is tracked once"
        !definitions.any { it.beanType.name.startsWith('test.Disabled') }
        disabled*.beanType*.simpleName.sort() == ['DisabledByCondition', 'DisabledByMissingBeans']
        evaluations == 1

        when: "the definitions are scanned again, as a periodic health check does"
        int total = context.getDisabledBeans().size()
        100.times { context.getAllBeanDefinitions() }

        then: "nothing more is tracked and the failed conditions are not evaluated again"
        context.getDisabledBeans().size() == total
        FailingCondition.EVALUATIONS.get() == evaluations

        cleanup:
        context.close()
    }

    void "a disabled definition whose conditions are evaluated directly is tracked once"() {
        given:
        ApplicationContext context = buildContext('''
package test;

import io.micronaut.context.annotation.*;

@Requires(condition = io.micronaut.inject.requires.FailingCondition.class)
@jakarta.inject.Singleton
class DisabledByCondition {
}
''')
        def definition = context.getBeanDefinitionReferences()
            .find { it.beanType.name == 'test.DisabledByCondition' }
            .load(context)

        when:
        boolean enabled = definition.isEnabled(context)
        int total = context.getDisabledBeans().size()
        100.times { definition.isEnabled(context) }

        then:
        !enabled
        context.getDisabledBeans().count { it.beanType.name == 'test.DisabledByCondition' } == 1
        context.getDisabledBeans().size() == total

        cleanup:
        context.close()
    }
}

class FailingCondition implements Condition {
    static final AtomicInteger EVALUATIONS = new AtomicInteger()

    @Override
    boolean matches(ConditionContext context) {
        EVALUATIONS.incrementAndGet()
        context.fail("always fails")
        return false
    }
}
