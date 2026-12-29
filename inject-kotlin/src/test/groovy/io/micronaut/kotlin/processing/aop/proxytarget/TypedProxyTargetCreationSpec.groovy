package io.micronaut.kotlin.processing.aop.proxytarget

import io.micronaut.annotation.processing.test.AbstractKotlinCompilerSpec
import io.micronaut.aop.Intercepted
import spock.lang.Issue

class TypedProxyTargetCreationSpec extends AbstractKotlinCompilerSpec {

    private static final String INTERCEPTOR = """
import io.micronaut.aop.Around
import io.micronaut.aop.InterceptorBean
import io.micronaut.aop.MethodInterceptor
import io.micronaut.aop.MethodInvocationContext
import io.micronaut.context.annotation.Bean
import io.micronaut.context.annotation.Factory
import jakarta.inject.Singleton

@Around
@Retention(AnnotationRetention.RUNTIME)
annotation class Shouting

@InterceptorBean(Shouting::class)
class ShoutingInterceptor : MethodInterceptor<Any, Any> {
    override fun intercept(context: MethodInvocationContext<Any, Any>): Any? =
        context.proceed().toString().uppercase()
}

interface Greeter {
    fun greet(name: String): String
}

interface Counter {
    fun count(): String
}

@Singleton
class Consumer(val greeter: Greeter)
"""

    @Issue('https://github.com/micronaut-projects/micronaut-core/issues/10035')
    void 'a proxied bean of a factory #member exposed as #types is injected by its interface'() {
        given:
        def context = buildContext("""
package typedproxy
$INTERCEPTOR
open class DefaultGreeter : Greeter, Counter {
    override fun greet(name: String) = "hello " + name
    override fun count() = "one"
}

@Factory
class GreeterFactory {
    @Singleton
    @Shouting
    @Bean(typed = [$types])
    $source
}
""")
        def greeterClass = context.classLoader.loadClass('typedproxy.Greeter')
        def counterClass = context.classLoader.loadClass('typedproxy.Counter')
        def targetClass = context.classLoader.loadClass('typedproxy.DefaultGreeter')

        when:
        def greeter = context.getBean(context.classLoader.loadClass('typedproxy.Consumer')).greeter

        then:
        greeter instanceof Intercepted
        greeter.greet('world') == 'HELLO WORLD'
        greeter.is(context.getBean(greeterClass))
        context.containsBean(targetClass) == exposesTarget
        context.containsBean(counterClass) == exposesCounter
        !exposesCounter || context.getBean(counterClass).is(greeter) && greeter.count() == 'ONE'

        cleanup:
        context?.close()

        where:
        member     | types                                   | exposesTarget | exposesCounter | source
        'method'   | 'Greeter::class'                        | false         | false          | 'fun greeter(): DefaultGreeter = DefaultGreeter()'
        'method'   | 'Greeter::class, Counter::class'        | false         | true           | 'fun greeter(): DefaultGreeter = DefaultGreeter()'
        'method'   | 'Greeter::class, DefaultGreeter::class' | true          | false          | 'fun greeter(): DefaultGreeter = DefaultGreeter()'
        'property' | 'Greeter::class'                        | false         | false          | 'val greeter: DefaultGreeter = DefaultGreeter()'
    }
}
