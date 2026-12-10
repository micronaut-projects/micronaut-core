package io.micronaut.python.annotation.processing.test

import io.micronaut.context.ApplicationContext
import io.micronaut.context.python.PythonContextRuntime
import io.micronaut.http.client.HttpClient
import io.micronaut.runtime.server.EmbeddedServer
import io.micronaut.python.annotation.processing.test.AbstractPythonTypeElementSpec

import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class PooledClassSpec extends AbstractPythonTypeElementSpec {

    void "pooled class rotates directly and injects into target context"() {
        given:
        def python = '''
from jakarta.inject import Singleton as S
from micronaut.http.annotation import Controller, Get
from micronaut.context.python.scope import ContextPooled

@ContextPooled
@S
class CtxReader:

    def get_ctx_id(self) -> str:
        import time
        time.sleep(0.1)
        import builtins
        g = globals()
        return g.get("__MN_CTX_ID__") or builtins.__dict__.get("__MN_CTX_ID__") or "unknown"
    def get_map(self) -> dict[str, str]:
        return { 'k': 'v' }
    def get_list(self) -> list[str]:
        return ['a','b']

@Controller("/classpool")
class PoolController:
    def __init__(self, reader: CtxReader):
        self.reader = reader

    @Get("/ctx")
    def ctx(self) -> str:
        return self.reader.get_ctx_id()

    @Get("/map")
    def m(self) -> dict[str, str]:
        return self.reader.get_map()

    @Get("/list")
    def l(self) -> list[str]:
        return self.reader.get_list()
        '''
        def previousContextIdProperty = System.getProperty("micronaut.python.context-id.enabled")
        System.setProperty("micronaut.python.context-id.enabled", "true")
        Map<String, Object> props = ["micronaut.python.pool.size": 4]
        ApplicationContext context = buildContext(python, true, props)
        def readerClass = context.classLoader.loadClass("python.CtxReader")
        def reader = context.getBean(readerClass)
        def server = context.getBean(EmbeddedServer)
        server.start()
        def client = context.createBean(HttpClient, server.URL)
        def executor = Executors.newFixedThreadPool(4)
        warmPool(context, executor, 4)

        when:
        def getCtxId = readerClass.getMethod("get_ctx_id")
        def ids = (1..4).collect {
            executor.submit { getCtxId.invoke(reader) }
        }.collect {
            it.get(5, TimeUnit.SECONDS)
        }.toSet()

        then:
        ids.size() >= 2

        when:
        def responseIds = (1..4).collect { client.toBlocking().retrieve("/classpool/ctx") }.toSet()

        then:
        responseIds.size() == 1

        when:
        def mapJson = client.toBlocking().retrieve("/classpool/map")
        def listJson = client.toBlocking().retrieve("/classpool/list")

        then:
        mapJson == '{"k":"v"}'
        listJson == '["a","b"]'

        cleanup:
        executor?.shutdownNow()
        client?.close()
        context?.close()
        if (previousContextIdProperty == null) {
            System.clearProperty("micronaut.python.context-id.enabled")
        } else {
            System.setProperty("micronaut.python.context-id.enabled", previousContextIdProperty)
        }
    }

    void "pooled class without constructor arguments is called on an instance when #mode"() {
        given: "no pool to create an instance per context, so the primary context needs its own"
        def python = '''
from jakarta.inject import Singleton as S
from micronaut.http.annotation import Controller, Get
from micronaut.context.python.scope import ContextPooled

@ContextPooled
@S
class Counter:
    def __init__(self):
        self.count = 0

    def increment(self) -> int:
        self.count += 1
        return self.count

    async def label(self) -> str:
        return "counter"

@Controller("/primarypool")
class CounterController:
    def __init__(self, counter: Counter):
        self.counter = counter

    @Get("/increment")
    def increment(self) -> int:
        return self.counter.increment()
'''
        ApplicationContext context = buildContext(python, true, properties)
        if (reuse) {
            PythonContextRuntime.setReuseContext(true)
        }
        def counterClass = context.classLoader.loadClass("python.Counter")
        def counter = context.getBean(counterClass)
        def server = context.getBean(EmbeddedServer)
        server.start()
        def client = context.createBean(HttpClient, server.URL)

        when: "methods run on one instance, so its state carries from call to call"
        def first = counter.increment()
        def second = counter.increment()
        def overHttp = client.toBlocking().retrieve("/primarypool/increment")
        def label = counter.label().toCompletableFuture().get(5, TimeUnit.SECONDS)

        then:
        first == 1
        second == 2
        overHttp == "3"
        label == "counter"

        cleanup:
        client?.close()
        if (reuse) {
            // before the close: this application created the context, and releases it only when not reused
            PythonContextRuntime.setReuseContext(false)
        }
        context?.close()

        where:
        mode                    | properties                              | reuse
        "the pool is disabled"  | ["micronaut.python.pool.enabled": false] | false
        "the context is reused" | [:]                                     | true
    }

    void "pooled class with constructor arguments compiles"() {
        given: "the arguments are not Python beans pinned to one context"
        def python = '''
from micronaut.context.python.scope import ContextPooled

@ContextPooled
class WithArgs:
    def __init__(self, a: int):
        self.a = a

    def value(self) -> int:
        return self.a
'''
        when:
        def context = buildContext(python, false)

        then: "no longer rejected -- each context constructs its own instance with these arguments"
        context != null

        cleanup:
        context?.close()
    }

    void "pooled class depending on a pooled Python bean compiles"() {
        given:
        def python = '''
from micronaut.context.python.scope import ContextPooled

@ContextPooled
class Dependency:
    def name(self) -> str:
        return "dependency"

@ContextPooled
class Holder:
    def __init__(self, dependency: Dependency):
        self.dependency = dependency
'''
        when:
        def context = buildContext(python, false)

        then: "a pooled dependency exists in every context, so there is nothing to warn about"
        context != null

        cleanup:
        context?.close()
    }

    void "pooled class with a pooled dependency works at runtime across contexts"() {
        given: "both pooled, so each context has its own instance of each"
        def python = '''
from micronaut.context.python.scope import ContextPooled

@ContextPooled
class Greeter:
    def greeting(self) -> str:
        return "hello"

@ContextPooled
class Greeting:
    def __init__(self, greeter: Greeter):
        self.greeter = greeter

    def greet(self, name: str) -> str:
        return self.greeter.greeting() + " " + name
'''
        Map<String, Object> props = ["micronaut.python.pool.size": 4]
        def context = buildContext(python, true, props)

        when: "the bean is used repeatedly, so more than one pooled context serves it"
        def greetingClass = context.classLoader.loadClass("python.Greeting")
        def bean = context.getBean(greetingClass)
        def results = (1..40).collect { bean.greet("world") }

        then: "every call sees a correctly constructed instance, whichever context served it"
        results.every { it == "hello world" }

        cleanup:
        context?.close()
    }

    void "pooled class implementing Java interfaces is injected and looked up by them"() {
        given:
        def python = '''
from java.util.function import Supplier
from jakarta.inject import Singleton
from micronaut.context.python.scope import ContextPooled
from io.micronaut.python.annotation.processing.test import PooledGreeting

@ContextPooled
@Singleton
class PooledGreeter(PooledGreeting, Supplier[str]):
    def greet(self, name: str) -> str:
        return "Hello " + name

    def get(self) -> str:
        return "supplied"

@Singleton
class GreetingUser:
    def __init__(self, greeting: PooledGreeting):
        self.greeting = greeting

    def welcome(self, name: str) -> str:
        return self.greeting.politely(name)
'''
        Map<String, Object> props = ["micronaut.python.pool.size": 2]
        def context = buildContext(python, true, props)

        when:
        def greeterClass = context.classLoader.loadClass("python.PooledGreeter")
        def userClass = context.classLoader.loadClass("python.GreetingUser")
        PooledGreeting greeting = context.getBean(PooledGreeting)
        def user = context.getBean(userClass)

        then: "the interface's methods go through the pool, its default method keeps its Java body"
        greeterClass.isInstance(greeting)
        PooledGreeting.isAssignableFrom(greeterClass)
        java.util.function.Supplier.isAssignableFrom(greeterClass)
        (1..10).every { greeting.greet("Ann") == "Hello Ann" }
        greeting.politely("Ann") == "Please, Hello Ann"
        ((java.util.function.Supplier) greeting).get() == "supplied"
        userClass.getMethod("welcome", String).invoke(user, "Bob") == "Please, Hello Bob"

        cleanup:
        context?.close()
    }

    void "pooled class implementing a Java interface with a private helper keeps the helper's Java body"() {
        given:
        def context = buildContext('''
from jakarta.inject import Singleton
from micronaut.context.python.scope import ContextPooled
from io.micronaut.python.annotation.processing.test import PooledHelperGreeting

@ContextPooled
@Singleton
class HelpedGreeter(PooledHelperGreeting):
    def greet(self, name: str) -> str:
        return "hello " + name
''', true, ["micronaut.python.pool.size": 2])

        expect:
        context.getBean(PooledHelperGreeting).loudly("ann") == "HELLO ANN"

        cleanup:
        context?.close()
    }

    void "pooled Comparator needs no equals: the stub inherits Object's"() {
        given:
        def context = buildContext('''
from java.util import Comparator
from jakarta.inject import Singleton
from micronaut.context.python.scope import ContextPooled

@ContextPooled
@Singleton
class ByLength(Comparator[str]):
    def compare(self, left: str, right: str) -> int:
        return len(left) - len(right)
''', true, ["micronaut.python.pool.size": 2])
        def comparator = (Comparator) context.getBean(context.classLoader.loadClass("python.ByLength"))

        expect:
        ["ccc", "a", "bb"].sort(false, comparator) == ["a", "bb", "ccc"]

        cleanup:
        context?.close()
    }

    void "pooled class missing an interface's equals(Object[]) is reported, as it is not Object's equals"() {
        when:
        buildContext('''
from jakarta.inject import Singleton
from micronaut.context.python.scope import ContextPooled
from io.micronaut.python.annotation.processing.test import ArrayEquality

@ContextPooled
@Singleton
class NoArrayEquals(ArrayEquality):
    pass
''', true, ["micronaut.python.pool.size": 2])

        then:
        def e = thrown(RuntimeException)
        e.message.contains("The pooled class [NoArrayEquals] implements the Java interface [io.micronaut.python.annotation.processing.test.ArrayEquality] but has no method [equals] for it.")
    }

    void "pooled class listing an interface and its parent needs no method the child gives a default body"() {
        given:
        def context = buildContext('''
from jakarta.inject import Singleton
from micronaut.context.python.scope import ContextPooled
from io.micronaut.python.annotation.processing.test import AbstractGreeting, DefaultGreeting

@ContextPooled
@Singleton
class InheritsGreeting(DefaultGreeting, AbstractGreeting):
    def name(self) -> str:
        return "inherits"
''', true, ["micronaut.python.pool.size": 2])
        def bean = context.getBean(context.classLoader.loadClass("python.InheritsGreeting"))

        expect:
        ((AbstractGreeting) bean).greet() == "default greeting"

        cleanup:
        context?.close()
    }

    void "pooled class listing a sibling inheriting the abstract method and the interface giving it a default body inherits the default, in either order"() {
        given:
        def context = buildContext("""
from jakarta.inject import Singleton
from micronaut.context.python.scope import ContextPooled
from io.micronaut.python.annotation.processing.test import AliasGreeting, DefaultGreeting

@ContextPooled
@Singleton
class AliasFirst(AliasGreeting, DefaultGreeting):
    def name(self) -> str:
        return "alias first"

@ContextPooled
@Singleton
class DefaultFirst(DefaultGreeting, AliasGreeting):
    def name(self) -> str:
        return "default first"
""", true, ["micronaut.python.pool.size": 2])
        def aliasFirst = context.getBean(context.classLoader.loadClass("python.AliasFirst"))
        def defaultFirst = context.getBean(context.classLoader.loadClass("python.DefaultFirst"))

        expect:
        ((AliasGreeting) aliasFirst).greet() == "default greeting"
        ((AliasGreeting) defaultFirst).greet() == "default greeting"

        cleanup:
        context?.close()
    }

    void "pooled class listing a specialized sibling and a generic interface giving the method a default body inherits the default"() {
        given:
        def context = buildContext("""
from jakarta.inject import Singleton
from micronaut.context.python.scope import ContextPooled
from io.micronaut.python.annotation.processing.test import StringGreeting, DefaultGenericGreeting

@ContextPooled
@Singleton
class SpecializedFirst(StringGreeting, DefaultGenericGreeting[str]):
    def name(self) -> str:
        return "specialized first"
""", true, ["micronaut.python.pool.size": 2])
        def bean = context.getBean(context.classLoader.loadClass("python.SpecializedFirst"))

        expect:
        ((StringGreeting) bean).greet("there") == "default there"

        cleanup:
        context?.close()
    }

    void "pooled class listing an interface declaring the method again and a sibling giving it a default body is reported, as in Java"() {
        when:
        buildContext('''
from jakarta.inject import Singleton
from micronaut.context.python.scope import ContextPooled
from io.micronaut.python.annotation.processing.test import RedeclaredGreeting, DefaultGreeting

@ContextPooled
@Singleton
class RedeclaredFirst(RedeclaredGreeting, DefaultGreeting):
    def name(self) -> str:
        return "redeclared"
''', true, ["micronaut.python.pool.size": 2])

        then:
        def e = thrown(RuntimeException)
        e.message.contains("The pooled class [RedeclaredFirst] implements the Java interface [io.micronaut.python.annotation.processing.test.RedeclaredGreeting] but has no method [greet] for it.")
    }

    void "pooled class with introduction advice compiles without the methods of the introduced interface"() {
        given:
        def context = buildContext('''
from micronaut.aop import InterceptorBean, Introduction, MethodInvocationContext
from micronaut.context.annotation import Executable
from micronaut.context.python.scope import ContextPooled
from jakarta.inject import Singleton
import java

MethodInterceptor = java.type("io.micronaut.aop.MethodInterceptor")

@Introduction(interfaces="java.lang.Runnable")
def RunnableAdvice(cls):
    return cls

@InterceptorBean(RunnableAdvice)
@Singleton
class RunnableAdviceInterceptor(MethodInterceptor):
    runs: int = 0

    def intercept(self, context: MethodInvocationContext):
        if context.getMethodName() == "run":
            self.runs += 1
            return None
        return context.proceed()

@RunnableAdvice
@ContextPooled
@Singleton
class PooledRunnableBean:
    @Executable
    def get_foo(self) -> str:
        return "good"
''', true, ["micronaut.python.pool.size": 2])
        def bean = context.getBean(context.classLoader.loadClass("python.PooledRunnableBean"))

        expect: "the interface of @Introduction advice is the proxy's to implement, not the pooled stub's"
        bean.get_foo() == "good"

        cleanup:
        context?.close()
    }

    void "pooled class declaring Runnable and given it by introduction advice keeps its own run"() {
        given:
        def context = buildContext('''
from java.lang import Runnable, System
from micronaut.aop import InterceptorBean, Introduction, MethodInvocationContext
from micronaut.context.python.scope import ContextPooled
from jakarta.inject import Singleton
import java

MethodInterceptor = java.type("io.micronaut.aop.MethodInterceptor")

@Introduction(interfaces="java.lang.Runnable")
def RunnableAdvice(cls):
    return cls

@InterceptorBean(RunnableAdvice)
@Singleton
class RunnableAdviceInterceptor(MethodInterceptor):
    def intercept(self, context: MethodInvocationContext):
        return context.proceed()

@RunnableAdvice
@ContextPooled
@Singleton
class DeclaredRunnable(Runnable):
    def run(self):
        System.setProperty("python.pooled.declared.run", "ran")
''', true, ["micronaut.python.pool.size": 2])
        System.clearProperty("python.pooled.declared.run")
        def bean = context.getBean(context.classLoader.loadClass("python.DeclaredRunnable"))

        when: "the interface the class declares is its own, whatever the advice introduces"
        ((Runnable) bean).run()

        then:
        System.getProperty("python.pooled.declared.run") == "ran"

        cleanup:
        System.clearProperty("python.pooled.declared.run")
        context?.close()
    }

    void "pooled class declaring Supplier[str] and given Supplier by introduction advice bridges get at String"() {
        given:
        def context = buildContext('''
from java.util.function import Supplier
from micronaut.aop import InterceptorBean, Introduction, MethodInvocationContext
from micronaut.context.python.scope import ContextPooled
from jakarta.inject import Singleton
import java

MethodInterceptor = java.type("io.micronaut.aop.MethodInterceptor")

@Introduction(interfaces="java.util.function.Supplier")
def SupplierAdvice(cls):
    return cls

@InterceptorBean(SupplierAdvice)
@Singleton
class SupplierAdviceInterceptor(MethodInterceptor):
    def intercept(self, context: MethodInvocationContext):
        return context.proceed()

@SupplierAdvice
@ContextPooled
@Singleton
class DeclaredSupplier(Supplier[str]):
    def get(self) -> str:
        return "declared"
''', true, ["micronaut.python.pool.size": 2])
        def type = context.classLoader.loadClass("python.DeclaredSupplier")
        def bean = context.getBean(type)

        expect: "the Supplier[str] the class declares wins over the raw Supplier the advice introduces"
        type.getMethod("get").returnType == String
        type.genericInterfaces*.typeName.contains("java.util.function.Supplier<java.lang.String>")
        ((java.util.function.Supplier) bean).get() == "declared"

        cleanup:
        context?.close()
    }

    void "pooled class implementing an interface and a parameterized one with covariant get returns the resolved type in either order"() {
        given:
        def context = buildContext('''
from java.util.function import Supplier
from jakarta.inject import Singleton
from micronaut.context.python.scope import ContextPooled
from io.micronaut.python.annotation.processing.test import ObjectSource

@ContextPooled
@Singleton
class ObjectFirst(ObjectSource, Supplier[str]):
    def get(self) -> str:
        return "object first"

@ContextPooled
@Singleton
class SupplierFirst(Supplier[str], ObjectSource):
    def get(self) -> str:
        return "supplier first"
''', true, ["micronaut.python.pool.size": 2])
        def objectFirst = context.getBean(context.classLoader.loadClass("python.ObjectFirst"))
        def supplierFirst = context.getBean(context.classLoader.loadClass("python.SupplierFirst"))

        expect: "the bridge returns the String the Supplier[str] resolves, which overrides ObjectSource's Object get()"
        objectFirst.getClass().getMethod("get").returnType == String
        supplierFirst.getClass().getMethod("get").returnType == String
        ((java.util.function.Supplier) objectFirst).get() == "object first"
        ((ObjectSource) objectFirst).get() == "object first"
        ((java.util.function.Supplier) supplierFirst).get() == "supplier first"
        ((ObjectSource) supplierFirst).get() == "supplier first"

        cleanup:
        context?.close()
    }

    void "pooled class implementing two interfaces with covariant get returns the narrower type in either order"() {
        given:
        def context = buildContext('''
from jakarta.inject import Singleton
from micronaut.context.python.scope import ContextPooled
from io.micronaut.python.annotation.processing.test import ObjectSource, TextSource

@ContextPooled
@Singleton
class WideFirst(ObjectSource, TextSource):
    def get(self) -> str:
        return "wide first"

@ContextPooled
@Singleton
class NarrowFirst(TextSource, ObjectSource):
    def get(self) -> str:
        return "narrow first"
''', true, ["micronaut.python.pool.size": 2])
        def wide = context.getBean(context.classLoader.loadClass("python.WideFirst"))
        def narrow = context.getBean(context.classLoader.loadClass("python.NarrowFirst"))

        expect:
        ((TextSource) wide).get() == "wide first"
        ((ObjectSource) wide).get() == "wide first"
        ((TextSource) narrow).get() == "narrow first"
        ((ObjectSource) narrow).get() == "narrow first"

        cleanup:
        context?.close()
    }

    void "pooled class implementing an interface returning Object and one returning Object[] returns the array in either order"() {
        given:
        def context = buildContext('''
from jakarta.inject import Singleton
from micronaut.context.python.scope import ContextPooled
from io.micronaut.python.annotation.processing.test import ObjectSource, ObjectArraySource

@ContextPooled
@Singleton
class ObjectFirst(ObjectSource, ObjectArraySource):
    def get(self):
        return ["object first"]

@ContextPooled
@Singleton
class ArrayFirst(ObjectArraySource, ObjectSource):
    def get(self):
        return ["array first"]
''', true, ["micronaut.python.pool.size": 2])
        def objectFirst = context.getBean(context.classLoader.loadClass("python.ObjectFirst"))
        def arrayFirst = context.getBean(context.classLoader.loadClass("python.ArrayFirst"))

        expect:
        ((ObjectArraySource) objectFirst).get() as List == ["object first"]
        ((ObjectSource) objectFirst).get() instanceof Object[]
        ((ObjectArraySource) arrayFirst).get() as List == ["array first"]
        ((ObjectSource) arrayFirst).get() instanceof Object[]

        cleanup:
        context?.close()
    }

    void "pooled class implementing a Java interface with unhinted methods takes the interface's signatures"() {
        given:
        def python = '''
from jakarta.inject import Singleton
from micronaut.context.python.scope import ContextPooled
from io.micronaut.python.annotation.processing.test import PooledGreeting

@ContextPooled
@Singleton
class LooseGreeter(PooledGreeting):
    def greet(self, name):
        return "Hi " + name
'''
        def context = buildContext(python, true, ["micronaut.python.pool.size": 2])

        expect:
        context.getBean(PooledGreeting).politely("Ann") == "Please, Hi Ann"

        cleanup:
        context?.close()
    }

    void "pooled class implementing a parameterized Java interface with a narrower hinted parameter"() {
        given:
        def context = buildContext('''
from java.util.function import Consumer
from java.lang import System
from jakarta.inject import Singleton
from micronaut.context.python.scope import ContextPooled

@ContextPooled
@Singleton
class Sink(Consumer[str]):
    def accept(self, value: str):
        System.setProperty("python.pooled.sink", value.upper())
''', true, ["micronaut.python.pool.size": 2])
        System.clearProperty("python.pooled.sink")

        when:
        ((java.util.function.Consumer) context.getBean(context.classLoader.loadClass("python.Sink"))).accept("ann")

        then:
        System.getProperty("python.pooled.sink") == "ANN"

        cleanup:
        System.clearProperty("python.pooled.sink")
        context?.close()
    }

    void "pooled class implementing a generic Java interface returns the interface's boxed type"() {
        given:
        def context = buildContext('''
from java.util.function import Supplier
from jakarta.inject import Singleton
from micronaut.context.python.scope import ContextPooled

@ContextPooled
@Singleton
class Counter(Supplier[int]):
    def get(self) -> int:
        return 42
''', true, ["micronaut.python.pool.size": 2])

        expect:
        ((java.util.function.Supplier) context.getBean(context.classLoader.loadClass("python.Counter"))).get() == 42L

        cleanup:
        context?.close()
    }

    void "pooled class implementing a fixed-arity Java method with *args"() {
        given:
        def context = buildContext('''
from java.util.function import BiConsumer
from java.lang import System
from jakarta.inject import Singleton
from micronaut.context.python.scope import ContextPooled

@ContextPooled
@Singleton
class Joiner(BiConsumer[str, str]):
    def accept(self, *values):
        System.setProperty("python.pooled.joined", "+".join(values))
''', true, ["micronaut.python.pool.size": 2])
        System.clearProperty("python.pooled.joined")

        when:
        ((java.util.function.BiConsumer) context.getBean(context.classLoader.loadClass("python.Joiner"))).accept("a", "b")

        then:
        System.getProperty("python.pooled.joined") == "a+b"

        cleanup:
        System.clearProperty("python.pooled.joined")
        context?.close()
    }

    void "pooled class implementing overloads of one arity with one Python method"() {
        given:
        def context = buildContext('''
from jakarta.inject import Singleton
from micronaut.context.python.scope import ContextPooled
from io.micronaut.python.annotation.processing.test import PooledParser

@ContextPooled
@Singleton
class LengthParser(PooledParser):
    def parse(self, value):
        return len(value)
''', true, ["micronaut.python.pool.size": 2])
        PooledParser parser = context.getBean(PooledParser)

        expect:
        parser.parse("abc") == 3L
        parser.parse("abcd".bytes) == 4L

        cleanup:
        context?.close()
    }

    void "pooled class implementing a Java method with a Python method taking defaulted extra parameters"() {
        given:
        def context = buildContext('''
from jakarta.inject import Singleton
from micronaut.context.python.scope import ContextPooled
from io.micronaut.python.annotation.processing.test import PooledGreeting

@ContextPooled
@Singleton
class Exclaiming(PooledGreeting):
    def greet(self, name: str, punctuation: str = "!") -> str:
        return "Hello " + name + punctuation
''', true, ["micronaut.python.pool.size": 2])

        expect:
        context.getBean(PooledGreeting).greet("Ann") == "Hello Ann!"

        cleanup:
        context?.close()
    }

    void "an async def implementing a void Java method runs its coroutine, pooled or not"() {
        given:
        def python = '''
import asyncio
from java.lang import Runnable, System
from jakarta.inject import Singleton
from micronaut.context.python.scope import ContextPooled

@Singleton
class PlainJob(Runnable):
    async def run(self):
        await asyncio.sleep(0)
        System.setProperty("python.async.void.plain", "ran")

@ContextPooled
@Singleton
class PooledJob(Runnable):
    async def run(self):
        await asyncio.sleep(0)
        System.setProperty("python.async.void.pooled", "ran")
'''
        System.clearProperty("python.async.void.plain")
        System.clearProperty("python.async.void.pooled")
        def context = buildContext(python, true, ["micronaut.python.pool.size": 2])

        when: "the Java caller of the void method does not wait for the coroutine, which runs to its end"
        ((Runnable) context.getBean(context.classLoader.loadClass("python.PlainJob"))).run()
        ((Runnable) context.getBean(context.classLoader.loadClass("python.PooledJob"))).run()
        long deadline = System.currentTimeMillis() + 10_000
        while ((System.getProperty("python.async.void.plain") == null || System.getProperty("python.async.void.pooled") == null)
            && System.currentTimeMillis() < deadline) {
            Thread.sleep(20)
        }

        then:
        System.getProperty("python.async.void.plain") == "ran"
        System.getProperty("python.async.void.pooled") == "ran"

        cleanup:
        System.clearProperty("python.async.void.plain")
        System.clearProperty("python.async.void.pooled")
        context?.close()
    }

    void "pooled class extending a Python class inherits its methods"() {
        given: "the base is not pooled and its stub has no constructor without arguments to call implicitly"
        def python = '''
from jakarta.inject import Singleton
from micronaut.context.annotation import Executable
from micronaut.context.python.scope import ContextPooled

@Singleton
class Base:
    def __init__(self, prefix: str = "base"):
        self.prefix = prefix

    @Executable
    def describe(self) -> str:
        return self.prefix + ":" + type(self).__name__

@ContextPooled
class PooledChild(Base):
    def __init__(self):
        super().__init__("child")

    @Executable
    def own(self) -> str:
        return "own:" + self.describe()
'''
        Map<String, Object> props = ["micronaut.python.pool.size": 2]
        def context = buildContext(python, true, props)

        when:
        def baseClass = context.classLoader.loadClass("python.Base")
        def childClass = context.classLoader.loadClass("python.PooledChild")
        def child = context.getBean(childClass)

        then: "the inherited bridge method reaches the pooled object, not an object of the base"
        baseClass.isInstance(child)
        (1..10).every { baseClass.getMethod("describe").invoke(child) == "child:PooledChild" }
        (1..10).every { childClass.getMethod("own").invoke(child) == "own:child:PooledChild" }

        cleanup:
        context?.close()
    }

    void "pooled class extending a Serdeable dataclass is constructed"() {
        given: "the base is introspected and its stub reads the properties of the value it wraps; the pooled class excludes them, as it has none of its own"
        def python = '''
from dataclasses import dataclass
from micronaut.context.annotation import BeanProperties, Executable
from micronaut.context.python.scope import ContextPooled
from micronaut.python.compiler import Serdeable

@Serdeable
@dataclass
class Settings:
    name: str = "base"
    retries: int = 3

    @Executable
    def describe(self) -> str:
        return self.name + ":" + str(self.retries) + ":" + type(self).__name__

@ContextPooled
@BeanProperties(excludes=["name", "retries"])
class PooledSettings(Settings):
    def __init__(self):
        super().__init__("pooled", 5)

    @Executable
    def own(self) -> str:
        return "own:" + self.describe()
'''
        Map<String, Object> props = ["micronaut.python.pool.size": 2]
        def context = buildContext(python, true, props)

        when:
        def baseClass = context.classLoader.loadClass("python.Settings")
        def childClass = context.classLoader.loadClass("python.PooledSettings")
        def child = context.getBean(childClass)

        then: "the inherited bridge method reaches the pooled object"
        baseClass.isInstance(child)
        (1..10).every { baseClass.getMethod("describe").invoke(child) == "pooled:5:PooledSettings" }
        (1..10).every { childClass.getMethod("own").invoke(child) == "own:pooled:5:PooledSettings" }

        cleanup:
        context?.close()
    }

    void "pooled class inheriting the properties of a Serdeable dataclass is rejected"() {
        when:
        buildContext('''
from dataclasses import dataclass
from micronaut.context.python.scope import ContextPooled
from micronaut.python.compiler import Serdeable

@Serdeable
@dataclass
class Settings:
    name: str = "base"

@ContextPooled
class PooledSettings(Settings):
    pass
''', true, ["micronaut.python.pool.size": 2])

        then:
        def e = thrown(RuntimeException)
        e.message.contains("@Pooled does not support introspected bean properties on Python classes.")
        e.message.contains("PooledSettings")
    }

    void "pooled class bridges inherited methods so a context-bound argument is converted under the lease of the call"() {
        given: "the inherited method takes a wrapper of a Python object of whichever context created it"
        def python = '''
from dataclasses import dataclass
from jakarta.inject import Singleton
from micronaut.context.annotation import Executable
from micronaut.context.python.scope import ContextPooled
from micronaut.python.compiler import Serdeable

@Serdeable
@dataclass
class Item:
    name: str = ""

@Singleton
class Base:
    @Executable
    def make(self, name: str) -> Item:
        return Item(name)

    @Executable
    def describe(self, item: Item) -> str:
        import time
        time.sleep(0.01)
        return item.name + ":" + type(self).__name__

@ContextPooled
class PooledChild(Base):
    pass
'''
        Map<String, Object> props = ["micronaut.python.pool.size": 2]
        def context = buildContext(python, true, props)
        def executor = Executors.newFixedThreadPool(4)
        warmPool(context, executor, 2)

        when:
        def baseClass = context.classLoader.loadClass("python.Base")
        def itemClass = context.classLoader.loadClass("python.Item")
        def childClass = context.classLoader.loadClass("python.PooledChild")
        def child = context.getBean(childClass)
        def make = baseClass.getMethod("make", String)
        def describe = baseClass.getMethod("describe", itemClass)
        def results = (1..40).collect { i ->
            executor.submit {
                def item = make.invoke(child, "item" + i)
                describe.invoke(child, item)
            }
        }.collect { it.get(30, TimeUnit.SECONDS) }

        then: "the pooled class declares bridges for the inherited methods, which run on the pooled object"
        childClass.getDeclaredMethod("make", String) != null
        childClass.getDeclaredMethod("describe", itemClass) != null
        results == (1..40).collect { "item" + it + ":PooledChild" }

        cleanup:
        executor?.shutdownNow()
        context?.close()
    }

    void "pooled class bridges inherited methods so a slotted context-bound argument is converted without waiting for the context of another call"() {
        given: "the argument is a slotted dataclass, which cannot keep the back-reference of a handed-over object"
        def python = '''
from dataclasses import dataclass
from jakarta.inject import Singleton
from micronaut.context.annotation import Executable
from micronaut.context.python.scope import ContextPooled
from micronaut.python.compiler import Serdeable

@Serdeable
@dataclass(slots=True)
class Item:
    name: str = ""

@Singleton
class Base:
    @Executable
    def make(self, name: str) -> Item:
        return Item(name)

    @Executable
    def describe(self, item: Item) -> str:
        import time
        time.sleep(0.01)
        return item.name + ":" + type(self).__name__

@ContextPooled
class PooledChild(Base):
    pass
'''
        Map<String, Object> props = ["micronaut.python.pool.size": 2]
        def context = buildContext(python, true, props)
        def executor = Executors.newFixedThreadPool(4)
        warmPool(context, executor, 2)

        when:
        def baseClass = context.classLoader.loadClass("python.Base")
        def itemClass = context.classLoader.loadClass("python.Item")
        def childClass = context.classLoader.loadClass("python.PooledChild")
        def child = context.getBean(childClass)
        def make = baseClass.getMethod("make", String)
        def describe = baseClass.getMethod("describe", itemClass)
        def results = (1..40).collect { i ->
            executor.submit {
                def item = make.invoke(child, "item" + i)
                describe.invoke(child, item)
            }
        }.collect { it.get(30, TimeUnit.SECONDS) }

        then: "the pooled class declares bridges for the inherited methods, which run on the pooled object"
        childClass.getDeclaredMethod("make", String) != null
        childClass.getDeclaredMethod("describe", itemClass) != null
        results == (1..40).collect { "item" + it + ":PooledChild" }

        cleanup:
        executor?.shutdownNow()
        context?.close()
    }

    void "pooled class extending an introspected class with a computed property and a required dependency is constructed"() {
        given: "the stub of the base has no constructor without arguments, and the pooled class excludes the property"
        def python = '''
from micronaut.context.annotation import BeanProperties, Executable
from micronaut.context.python.scope import ContextPooled
from micronaut.core.annotation import Introspected

@ContextPooled
class Greeter:
    def greeting(self) -> str:
        return "hello"

@Introspected
class Base:
    def __init__(self, greeter: Greeter):
        self._greeter = greeter

    @property
    def label(self) -> str:
        return self._greeter.greeting() + ":" + type(self).__name__

    @Executable
    def describe(self) -> str:
        return self.label

@ContextPooled
@BeanProperties(excludes=["label"])
class PooledChild(Base):
    def __init__(self, greeter: Greeter):
        super().__init__(greeter)

    @Executable
    def own(self) -> str:
        return "own:" + self.describe()
'''
        Map<String, Object> props = ["micronaut.python.pool.size": 2]
        def context = buildContext(python, true, props)

        when:
        def baseClass = context.classLoader.loadClass("python.Base")
        def childClass = context.classLoader.loadClass("python.PooledChild")
        def child = context.getBean(childClass)

        then:
        baseClass.isInstance(child)
        (1..10).every { baseClass.getMethod("describe").invoke(child) == "hello:PooledChild" }
        (1..10).every { childClass.getMethod("own").invoke(child) == "own:hello:PooledChild" }

        cleanup:
        context?.close()
    }

    void "pooled class spreads the varargs of inherited and declared methods as the bridge of the base class does"() {
        given: "a base declaring *args, keyword-only and **kwargs parameters, extended by pooled classes with and without constructor arguments"
        def python = '''
from jakarta.inject import Singleton
from micronaut.context.annotation import Executable
from micronaut.context.python.scope import ContextPooled

@ContextPooled
class Prefix:
    def value(self) -> str:
        return ">"

@Singleton
class Base:
    @Executable
    def count(self, label: str, *values: int) -> str:
        return label + ":" + str(len(values)) + ":" + str(sum(values)) + ":" + type(self).__name__

    @Executable
    def tag(self, label: str, *, suffix: str = "!", **options) -> str:
        return label + suffix + str(len(options))

@ContextPooled
class PooledChild(Base):
    @Executable
    def own(self, label: str, *values: str) -> str:
        return label + ":" + ",".join(values)

@ContextPooled
class PooledWithArgs(Base):
    def __init__(self, prefix: Prefix):
        self._prefix = prefix

    @Executable
    def own(self, label: str, *values: str) -> str:
        return self._prefix.value() + label + ":" + ",".join(values)
'''
        Map<String, Object> props = ["micronaut.python.pool.size": 2]
        def context = buildContext(python, true, props)

        when:
        def baseClass = context.classLoader.loadClass("python.Base")
        def count = baseClass.methods.find { it.name == "count" }
        def tag = baseClass.methods.find { it.name == "tag" }
        def values = [2, 3].asType(count.parameterTypes[1])
        def noValues = [].asType(count.parameterTypes[1])
        def plain = context.getBeansOfType(baseClass).find { it.getClass() == baseClass }
        def beans = ["PooledChild", "PooledWithArgs"].collect { context.getBean(context.classLoader.loadClass("python." + it)) }

        then: "the plain stub spreads the trailing array into *args"
        count.invoke(plain, "n", values) == "n:2:5:Base"
        tag.invoke(plain, "t") == "t!0"

        and: "so do the pooled bridges of the inherited method, called through a reference of the base type"
        beans.every { bean ->
            (1..10).every {
                count.invoke(bean, "n", values) == "n:2:5:" + bean.getClass().simpleName
                    && count.invoke(bean, "n", noValues) == "n:0:0:" + bean.getClass().simpleName
                    && tag.invoke(bean, "t") == "t!0"
            }
        }

        and: "and the pooled bridges of methods the pooled classes declare"
        beans[0].getClass().methods.find { it.name == "own" }.invoke(beans[0], "o", ["a", "b"] as String[]) == "o:a,b"
        beans[1].getClass().methods.find { it.name == "own" }.invoke(beans[1], "o", ["a", "b"] as String[]) == ">o:a,b"

        cleanup:
        context?.close()
    }
}
