package io.micronaut.aop.requires

import io.micronaut.annotation.processing.test.AbstractTypeElementSpec
import io.micronaut.aop.Intercepted
import spock.lang.Unroll

/**
 * A bean that requires the absence of its own type and has intercepted methods is compiled to a
 * proxy and a target that both carry the requirement. Resolving it must not evaluate the
 * requirement of the one from the requirement of the other, forever.
 */
class RequiresMissingBeansProxySpec extends AbstractTypeElementSpec {

    @Unroll
    void 'test an intercepted bean that requires the absence of its own type is injected (proxyTarget = #proxyTarget)'() {
        given:
        def context = buildContext("""
package missingbeansproxy;

import io.micronaut.aop.Around;
import io.micronaut.aop.InterceptorBean;
import io.micronaut.aop.MethodInterceptor;
import io.micronaut.aop.MethodInvocationContext;
import io.micronaut.context.annotation.Requires;
import jakarta.inject.Singleton;
import java.lang.annotation.Retention;
import static java.lang.annotation.RetentionPolicy.RUNTIME;

@Around(proxyTarget = $proxyTarget)
@Retention(RUNTIME)
@interface Marked {
}

@Singleton
@InterceptorBean(Marked.class)
class MarkInterceptor implements MethodInterceptor<Object, Object> {
    @Override
    public Object intercept(MethodInvocationContext<Object, Object> context) {
        return "[x] " + context.proceed();
    }
}

interface ServiceOne {
    String hello();
}

@Singleton
@Requires(missingBeans = ServiceOne.class)
class ServiceOneImpl implements ServiceOne {
    @Marked
    @Override
    public String hello() {
        return "hello";
    }
}

@Singleton
class Consumer {
    final ServiceOne serviceOne;

    Consumer(ServiceOne serviceOne) {
        this.serviceOne = serviceOne;
    }
}
""")
        def consumer = getBean(context, 'missingbeansproxy.Consumer')

        expect:
        consumer.serviceOne instanceof Intercepted
        consumer.serviceOne.hello() == '[x] hello'

        cleanup:
        context.close()

        where:
        proxyTarget << [false, true]
    }
}
