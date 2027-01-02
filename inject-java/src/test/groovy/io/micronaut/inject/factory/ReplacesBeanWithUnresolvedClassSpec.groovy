package io.micronaut.inject.factory

import io.micronaut.annotation.processing.test.AbstractTypeElementSpec
import spock.lang.Issue

class ReplacesBeanWithUnresolvedClassSpec extends AbstractTypeElementSpec {

    @Issue('https://github.com/micronaut-projects/micronaut-core/issues/10354')
    void "test a compiled bean whose members refer to a missing class can be extended and replaced"() {
        given:
        def context = buildContext('replacesmissing.Replacement', '''
package replacesmissing;

import io.micronaut.context.annotation.Import;
import io.micronaut.context.annotation.Replaces;
import io.micronaut.inject.test.ReplaceableBeanWithExternalClass;
import jakarta.inject.Singleton;

@Singleton
@Replaces(ReplaceableBeanWithExternalClass.class)
class Replacement extends ReplaceableBeanWithExternalClass {
}

@Import(classes = ReplaceableBeanWithExternalClass.class)
class Imports {
}

@Singleton
class Consumer {
    public final String beanType;
    public final boolean injected;

    Consumer(ReplaceableBeanWithExternalClass bean) {
        beanType = bean.getClass().getName();
        injected = bean.isInjected();
    }
}
''')

        when: 'Groovy cannot introspect the bean itself, because of the missing class'
        def consumer = getBean(context, 'replacesmissing.Consumer')

        then:
        consumer.beanType == 'replacesmissing.Replacement'
        consumer.injected

        cleanup:
        context.close()
    }

    void "test a bean is still skipped when an inherited injection point needs a missing class"() {
        when:
        def definition = buildBeanDefinition('replacesmissing.Skipped', '''
package replacesmissing;

import io.micronaut.inject.test.BeanInjectedWithExternalClass;
import jakarta.inject.Singleton;

@Singleton
class Skipped extends BeanInjectedWithExternalClass {
}
''')

        then:
        definition == null
    }
}
