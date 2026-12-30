package io.micronaut.kotlin.processing.beans

import com.google.devtools.ksp.processing.Dependencies
import com.google.devtools.ksp.processing.Resolver
import com.google.devtools.ksp.processing.SymbolProcessor
import com.google.devtools.ksp.processing.SymbolProcessorEnvironment
import com.google.devtools.ksp.processing.SymbolProcessorProvider
import com.google.devtools.ksp.symbol.KSAnnotated
import io.micronaut.annotation.processing.test.AbstractKotlinCompilerSpec
import io.micronaut.annotation.processing.test.KotlinCompiler
import io.micronaut.context.ApplicationContext
import spock.lang.Issue
import spock.lang.Unroll

@Issue("https://github.com/micronaut-projects/micronaut-core/issues/14781")
class GeneratedTypeInjectionSpec extends AbstractKotlinCompilerSpec {

    private static final String GENERATED_SERVICE = '''
package demo

@jakarta.inject.Singleton
class GeneratedService
'''

    @Unroll
    void "test a bean is injected with a type another processor generates: #description"() {
        given:
        def context = startContext("package demo\n$source", [[GeneratedService: GENERATED_SERVICE]])

        when:
        def consumer = getBean(context, 'demo.Consumer')
        def service = getBean(context, 'demo.GeneratedService')

        then:
        service.is(consumer.injected())

        cleanup:
        context.close()

        where:
        description               | source
        'constructor'             | '''
@jakarta.inject.Singleton
class Consumer(private val service: GeneratedService) {
    fun injected(): Any = service
}
'''
        'type argument'           | '''
@jakarta.inject.Singleton
class Consumer(private val service: jakarta.inject.Provider<GeneratedService>) {
    fun injected(): Any = service.get()
}
'''
        'type alias'              | '''
typealias Alias = GeneratedService

@jakarta.inject.Singleton
class Consumer(private val service: Alias) {
    fun injected(): Any = service
}
'''
        'property'                | '''
@jakarta.inject.Singleton
class Consumer {
    @jakarta.inject.Inject
    lateinit var service: GeneratedService
    fun injected(): Any = service
}
'''
        'method'                  | '''
@jakarta.inject.Singleton
class Consumer {
    private var service: Any? = null
    @jakarta.inject.Inject
    fun inject(service: GeneratedService) {
        this.service = service
    }
    fun injected(): Any? = service
}
'''
        'property of a super type' | '''
abstract class Base {
    @jakarta.inject.Inject
    lateinit var service: GeneratedService
}

@jakarta.inject.Singleton
class Consumer : Base() {
    fun injected(): Any = service
}
'''
        'property of an aliased super type' | '''
abstract class Base {
    @jakarta.inject.Inject
    lateinit var service: GeneratedService
}

typealias Parent = Base

@jakarta.inject.Singleton
class Consumer : Parent() {
    fun injected(): Any = service
}
'''
        'method of an aliased interface' | '''
interface Base {
    @jakarta.inject.Inject
    fun inject(service: GeneratedService) {
        injectedService = service
    }
    var injectedService: Any?
}

typealias Parent = Base

@jakarta.inject.Singleton
class Consumer : Parent {
    override var injectedService: Any? = null
    fun injected(): Any? = injectedService
}
'''
        'factory method'          | '''
class Consumer(private val service: Any) {
    fun injected(): Any = service
}

@io.micronaut.context.annotation.Factory
class ConsumerFactory {
    @jakarta.inject.Singleton
    fun consumer(service: GeneratedService) = Consumer(service)
}
'''
    }

    void "test a nested bean is injected with a type another processor generates"() {
        given:
        def context = startContext('''
package demo

class Outer {
    @jakarta.inject.Singleton
    class Consumer(private val service: GeneratedService) {
        fun injected(): Any = service
    }
}
''', [[GeneratedService: GENERATED_SERVICE]])

        expect:
        getBean(context, 'demo.GeneratedService').is(getBean(context, 'demo.Outer$Consumer').injected())

        cleanup:
        context.close()
    }

    void "test an executable method extends a type another processor generates"() {
        given:
        def context = startContext('''
package demo

@jakarta.inject.Singleton
class Consumer {
    @io.micronaut.context.annotation.Executable
    fun GeneratedService.ping(): Any = this
}
''', [[GeneratedService: GENERATED_SERVICE]])

        when:
        def service = getBean(context, 'demo.GeneratedService')
        def method = getBeanDefinition(context, 'demo.Consumer').getRequiredMethod('ping', service.getClass())

        then:
        method.invoke(getBean(context, 'demo.Consumer'), service).is(service)

        cleanup:
        context.close()
    }

    void "test a bean is deferred until the round that generates the last of its types"() {
        given:
        def context = startContext('''
package demo

@jakarta.inject.Singleton
class Consumer(val first: GeneratedFirst, val second: GeneratedSecond)

@jakarta.inject.Singleton
class Independent
''', [
                [GeneratedFirst: 'package demo\n\n@jakarta.inject.Singleton\nclass GeneratedFirst(val second: GeneratedSecond)\n'],
                [GeneratedSecond: 'package demo\n\n@jakarta.inject.Singleton\nclass GeneratedSecond\n']
        ])

        when:
        def consumer = getBean(context, 'demo.Consumer')

        then:
        consumer.first.is(getBean(context, 'demo.GeneratedFirst'))
        consumer.second.is(getBean(context, 'demo.GeneratedSecond'))
        consumer.first.second.is(consumer.second)
        getBean(context, 'demo.Independent') != null

        cleanup:
        context.close()
    }

    void "test a bean that does not need the missing type is still written"() {
        given:"a type that is generated once every round is over"
        def context = startContext('''
package demo

@jakarta.inject.Singleton
class Consumer {
    private var late: GeneratedLate? = null
}
''', [], [GeneratedLate: 'package demo\n\nclass GeneratedLate\n'])

        expect:
        getBean(context, 'demo.Consumer') != null

        cleanup:
        context.close()
    }

    void "test a type that no processor generates fails the compilation"() {
        when:
        startContext('''
package demo

@jakarta.inject.Singleton
class Consumer(val service: MissingService)
''', [])

        then:
        def e = thrown(RuntimeException)
        e.message.contains('MissingService')
    }

    /**
     * @param rounds the sources to generate in each round, by file name
     * @param last the sources to generate once every round is over, by file name
     */
    private static ApplicationContext startContext(String source, List<Map<String, String>> rounds, Map<String, String> last = [:]) {
        def classLoader = KotlinCompiler.buildClassLoader('demo.Consumer', source, [generatingProcessor(rounds, last)])
        return ApplicationContext.builder().classLoader(classLoader).start()
    }

    private static SymbolProcessorProvider generatingProcessor(List<Map<String, String>> rounds, Map<String, String> last) {
        return { SymbolProcessorEnvironment environment ->
            def remaining = rounds.iterator()
            def generate = { Map<String, String> sources ->
                sources.each { name, content ->
                    environment.codeGenerator.createNewFile(new Dependencies(false), 'demo', name, 'kt').withWriter {
                        it.write(content)
                    }
                }
            }
            return new SymbolProcessor() {
                @Override
                List<KSAnnotated> process(Resolver resolver) {
                    if (remaining.hasNext()) {
                        generate(remaining.next())
                    }
                    return []
                }

                @Override
                void finish() {
                    generate(last)
                }

                @Override
                void onError() {
                }
            }
        } as SymbolProcessorProvider
    }
}
