package io.micronaut.python.annotation.processing.test

import io.micronaut.context.ApplicationContext
import io.micronaut.context.python.PythonStatic
import io.micronaut.http.HttpStatus
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.python.annotation.processing.test.collections.RowsRegistry
import io.micronaut.python.compiler.PyronautCompiler
import io.micronaut.python.processing.staticcompile.StaticCompilationDecision
import io.micronaut.python.processing.staticcompile.StaticCompilationMode
import io.micronaut.runtime.server.EmbeddedServer

/**
 * The routes of a module are compiled into the module's generated class: a pooled route runs as
 * Java without leasing a Python context, calling the injected beans of the module through their
 * generated classes.
 */
class StaticCompilationScriptSpec extends AbstractPythonTypeElementSpec {
    List<StaticCompilationDecision> decisions = []

    @Override
    protected void configureCompiler(PyronautCompiler.Builder compilerBuilder) {
        compilerBuilder.staticCompilation(StaticCompilationMode.ALL)
            .options(["-A${StaticCompilationMode.TRACE_OPTION}=true".toString()])
            .staticCompilationDecisionCallback { decisions << it }
    }

    void "the routes of a pooled module run as Java through the injected beans of the module"() {
        given:
        PythonStatic.resetEntries()
        ApplicationContext context = buildContext('''
from typing import Annotated
from jakarta.inject import Inject, Singleton
from micronaut.http.annotation import Get

@Singleton
class Greeter:
    def greet(self, name: str) -> str:
        return "Hello " + name

    def _quietly(self, name: str) -> str:
        return name.lower()

greeter: Annotated[Greeter, Inject]

@Get("/routes/hello/{name}")
def hello(name: str) -> str:
    return greeter.greet(name) + "!"

@Get("/routes/quiet/{name}")
def quiet(name: str) -> str:
    return greeter._quietly(name)

def plain(name: str) -> str:
    return name
''', true)
        def server = context.getBean(EmbeddedServer)
        server.start()
        def client = context.createBean(HttpClient, server.URL)

        expect:
        decisions.find { it.qualifiedName() == 'hello' }.outcome() == StaticCompilationDecision.Outcome.COMPILED
        decisions.find { it.qualifiedName() == 'Greeter.greet' }.outcome() == StaticCompilationDecision.Outcome.COMPILED
        decisions.find { it.qualifiedName() == 'quiet' }.outcome() == StaticCompilationDecision.Outcome.SKIPPED
        decisions.find { it.qualifiedName() == 'quiet' }.reasons()*.rule() == ['pooled-module']
        decisions.find { it.qualifiedName() == 'plain' }.outcome() == StaticCompilationDecision.Outcome.COMPILED  // a static method of the generated class, reading no injected bean

        when:
        def hello = client.toBlocking().retrieve("/routes/hello/Ann")
        def quiet = client.toBlocking().retrieve("/routes/quiet/Ann")

        then: "the compiled route and the compiled method of the injected bean ran as Java; the skipped route ran as Python"
        hello == "Hello Ann!"
        quiet == "ann"
        PythonStatic.entries('python.Script#hello') == 1
        PythonStatic.entries('python.Greeter#greet') == 1

        cleanup:
        client?.close()
        context?.close()
    }

    void "a pooled route raises a python exception class as java, which its exception handler handles"() {
        given:
        PythonStatic.resetEntries()
        ApplicationContext context = buildContext('''
from jakarta.inject import Singleton
from micronaut.http import HttpRequest, HttpResponse
from micronaut.http.annotation import Get, Produces
from micronaut.http.server.exceptions import ExceptionHandler


class Missing(Exception):
    pass


@Singleton
@Produces("text/plain")
class MissingHandler(ExceptionHandler[Missing, HttpResponse]):
    def handle(self, request: HttpRequest, exception: Missing) -> HttpResponse:
        return HttpResponse.ok(f"missing {exception}")


@Get("/routes/find/{name}")
def find(name: str) -> str:
    if name == "x":
        raise Missing(name)
    return name
''', true)
        def server = context.getBean(EmbeddedServer)
        server.start()
        def client = context.createBean(HttpClient, server.URL)

        expect:
        decisions.find { it.qualifiedName() == 'find' }.outcome() == StaticCompilationDecision.Outcome.COMPILED

        when:
        def found = client.toBlocking().retrieve("/routes/find/a")
        def missing = client.toBlocking().retrieve("/routes/find/x")

        then: "the compiled route ran as Java and threw the generated class, which the handler declared for the Python class matched"
        found == "a"
        // the exception is created lazily, with the message of the Python exception
        missing == "missing x"
        PythonStatic.entries('python.Script#find') == 2

        cleanup:
        client?.close()
        context?.close()
    }

    static final String CONTROLLER_MODULE = '''
from typing import Annotated
from jakarta.inject import Inject, Singleton
from micronaut.http.annotation import Controller, Get

Controller("/ctl")
{scope}

@Singleton
class Greeter:
    def greet(self, name: str) -> str:
        return "Hello " + name

    def _quietly(self, name: str) -> str:
        return name.lower()

greeter: Annotated[Greeter, Inject]

@Get("/hello/{name}")
def hello(name: str) -> str:
    return greeter.greet(name) + "!"

@Get("/quiet/{name}")
def quiet(name: str) -> str:
    return greeter._quietly(name)
'''

    void "a controller module declaring no scope is pooled: a route reaching a python object stays in python"() {
        given: "@Controller is no scope: the module is pooled, as one without a module-level annotation is"
        PythonStatic.resetEntries()
        ApplicationContext context = buildContext(CONTROLLER_MODULE.replace('{scope}', ''), true)
        def server = context.getBean(EmbeddedServer)
        server.start()
        def client = context.createBean(HttpClient, server.URL)

        expect:
        decisions.find { it.qualifiedName() == 'hello' }.outcome() == StaticCompilationDecision.Outcome.COMPILED
        decisions.find { it.qualifiedName() == 'quiet' }.outcome() == StaticCompilationDecision.Outcome.SKIPPED
        decisions.find { it.qualifiedName() == 'quiet' }.reasons()*.rule() == ['pooled-module']

        when:
        def hello = client.toBlocking().retrieve("/ctl/hello/Ann")
        def quiet = client.toBlocking().retrieve("/ctl/quiet/Ann")

        then:
        hello == "Hello Ann!"
        quiet == "ann"
        PythonStatic.entries('python.Script#hello') == 1
        PythonStatic.entries('python.Script#quiet') == 0

        cleanup:
        client?.close()
        context?.close()
    }

    void "a controller module declaring a scope is not pooled: a route reaching a python object is compiled"() {
        given:
        PythonStatic.resetEntries()
        ApplicationContext context = buildContext(CONTROLLER_MODULE.replace('{scope}', 'Singleton()'), true)
        def server = context.getBean(EmbeddedServer)
        server.start()
        def client = context.createBean(HttpClient, server.URL)

        expect:
        decisions.find { it.qualifiedName() == 'quiet' }.outcome() == StaticCompilationDecision.Outcome.COMPILED

        when:
        def quiet = client.toBlocking().retrieve("/ctl/quiet/Ann")

        then:
        quiet == "ann"
        PythonStatic.entries('python.Script#quiet') == 1

        cleanup:
        client?.close()
        context?.close()
    }

    void "a plain function of a scoped module reading an injected bean stays in python: the bean holds the injected field"() {
        given: "the plain function is a static Java method of the generated class, which has no bean to read the field of"
        PythonStatic.resetEntries()
        ApplicationContext context = buildContext(CONTROLLER_MODULE.replace('{scope}', 'Singleton()') + '''
def shout(name: str) -> str:
    return greeter.greet(name).upper()

@Get("/shout/{name}")
def shouted(name: str) -> str:
    return shout(name)
''', true)
        def server = context.getBean(EmbeddedServer)
        server.start()
        def client = context.createBean(HttpClient, server.URL)

        expect:
        decisions.find { it.qualifiedName() == 'shout' }.outcome() == StaticCompilationDecision.Outcome.SKIPPED
        decisions.find { it.qualifiedName() == 'shout' }.reasons()*.rule() == ['unknown-type']
        decisions.find { it.qualifiedName() == 'shout' }.reasons()[0].message().contains("the injected [greeter] is held by the module's bean")

        when:
        def shouted = client.toBlocking().retrieve("/ctl/shout/Ann")

        then:
        shouted == "HELLO ANN"

        cleanup:
        client?.close()
        context?.close()
    }

    void "a compiled route reaching a Python bean through Java stays off the event loop"() {
        given:
        ApplicationContext context = buildContext('''
from jakarta.inject import Singleton
from micronaut.http.annotation import Controller, Get
from java.util import Objects
from io.micronaut.python.annotation.processing.test import PooledGreeting
from micronaut.aop import Around, InterceptorBean, MethodInvocationContext
import java

MethodInterceptor = java.type("io.micronaut.aop.MethodInterceptor")

@Around
def Logged(target):
    return target

@Singleton
@InterceptorBean(Logged)
class LoggingInterceptor(MethodInterceptor):
    def intercept(self, context: MethodInvocationContext):
        return context.proceed()

@Singleton
class PyGreeting(PooledGreeting):
    def greet(self, name: str) -> str:
        return "hi " + name

@Singleton
class Note:
    def text(self) -> str:
        return "note"

@Controller("/safety")
class SafetyController:
    def __init__(self, greeting: PooledGreeting, note: Note):
        self.greeting = greeting
        self.note = note

    @Get("/plain/{name}")
    def plain(self, name: str) -> str:
        return name + "!"

    @Get("/via/{name}")
    def via(self, name: str) -> str:
        return self.greeting.greet(name)

    @Get("/logged/{name}")
    @Logged
    def logged(self, name: str) -> str:
        return name + "?"

    @Get("/hashed/{name}")
    def hashed(self, name: str) -> int:
        return Objects.hashCode(self.note) + len(name)
''', true)
        def controller = context.classLoader.loadClass("python.SafetyController")
        def definition = context.getBeanDefinition(controller)
        def safe = { String method -> definition.findMethod(method, String).get().hasAnnotation("io.micronaut.context.python.annotation.EventLoopSafe") }

        expect: "the Java interface is implemented by a Python bean of the compilation, the Java method may hash the Python object, the interceptor chain may run a Python interceptor"
        ['plain', 'via', 'hashed', 'logged'].every { name ->
            def decision = decisions.find { it.qualifiedName() == "SafetyController.$name" }
            assert decision.outcome() == StaticCompilationDecision.Outcome.COMPILED : "$name: ${decision.reasons()*.message()}"
            true
        }
        safe('plain')
        !safe('via')
        !safe('hashed')
        !safe('logged')

        cleanup:
        context?.close()
    }

    void "a compiled route handing a Python object to a Java helper or constructor stays off the event loop"() {
        given:
        ApplicationContext context = buildContext('''
from jakarta.inject import Singleton
from micronaut.http.annotation import Controller, Get
from io.micronaut.python.annotation.processing.test import GreetingRelay, GreetingRenderer, PooledGreeting

@Singleton
class PyGreeting(PooledGreeting):
    def greet(self, name: str) -> str:
        return "hi " + name

@Singleton
class Note:
    def text(self) -> str:
        return "note"

class LoudRenderer(GreetingRenderer):
    def text(self) -> str:
        return "loud"

@Controller("/relay")
class RelayController:
    def __init__(self, greeting: PooledGreeting, greetings: list[PooledGreeting], note: Note):
        self.greeting = greeting
        self.greetings = greetings
        self.note = note

    @Get("/plain/{name}")
    def plain(self, name: str) -> str:
        return GreetingRelay(name).text()

    @Get("/helper/{name}")
    def helper(self, name: str) -> str:
        return GreetingRelay.relay(self.greeting, name)

    @Get("/elements/{name}")
    def elements(self, name: str) -> str:
        return GreetingRelay.relayFirst(self.greetings, name)

    @Get("/registered/{name}")
    def registered(self, name: str) -> str:
        return GreetingRelay.relayFirst(GreetingRelay.registered(), name)

    @Get("/constructed/{name}")
    def constructed(self, name: str) -> str:
        return GreetingRelay(self.note).text() + name

    @Get("/hashed/{name}")
    def hashed(self, name: str) -> str:
        return str(len(set(GreetingRelay.registered()))) + name

    @Get("/rendered/{name}")
    def rendered(self, name: str) -> str:
        renderer = GreetingRenderer(name)
        return name

    @Get("/rendered-note/{name}")
    def renderedNote(self, name: str) -> str:
        renderer = GreetingRenderer(self.note)
        return name
''', true)
        def controller = context.classLoader.loadClass("python.RelayController")
        def definition = context.getBeanDefinition(controller)
        def safe = { String method -> definition.findMethod(method, String).get().hasAnnotation("io.micronaut.context.python.annotation.EventLoopSafe") }

        expect: "a static helper takes the Java interface a Python bean of the compilation implements, or a list of it, whatever the list comes from; a constructor may render the Python object; a set hashes its elements"
        ['plain', 'helper', 'elements', 'registered', 'constructed', 'hashed', 'rendered', 'renderedNote'].every { name ->
            def decision = decisions.find { it.qualifiedName() == "RelayController.$name" }
            assert decision.outcome() == StaticCompilationDecision.Outcome.COMPILED : "$name: ${decision.reasons()*.message()}"
            true
        }
        safe('plain')
        !safe('helper')
        !safe('elements')
        !safe('registered')
        !safe('constructed')
        !safe('hashed')

        and: "the constructor of a Java class a Python class extends is Java's, which may render what it is handed"
        safe('rendered')
        !safe('renderedNote')

        cleanup:
        context?.close()
    }

    void "a compiled route handing a nested list attribute to Java converts the inner elements at their type"() {
        given:
        PythonStatic.resetEntries()
        ApplicationContext context = buildContext('''
from typing import Any
from java.time import DayOfWeek
from jakarta.inject import Singleton
from micronaut.http.annotation import Controller, Get
from io.micronaut.python.annotation.processing.test import GreetingRelay

@Singleton
class DaySource:
    week: list[list[DayOfWeek]]

    def __init__(self):
        names: Any = [["THURSDAY"]]
        self.week = names

    def days(self) -> list[list[DayOfWeek]]:
        # the bare except keeps the method in Python: its list crosses to Java as a Python list
        try:
            names: Any = [["WEDNESDAY"]]
        except:
            names = []
        return names

class Week:
    def __init__(self, days: list[list[DayOfWeek]]):
        self.days = days

    def first(self) -> str:
        return GreetingRelay.firstDay(self.days)

@Controller("/days")
class DaysController:
    days: list[list[DayOfWeek]]
    week: Week

    def __init__(self, source: DaySource):
        names: Any = [["TUESDAY"]]
        self.days = names
        self.source = source
        friday: Any = [["FRIDAY"]]
        self.week = Week(friday)

    @Get("/first")
    def first(self) -> str:
        return GreetingRelay.firstDay(self.days)

    @Get("/sourced")
    def sourced(self) -> str:
        return GreetingRelay.firstDay(self.source.days())

    @Get("/held")
    def held(self) -> str:
        return GreetingRelay.firstDay(self.source.week)

    @Get("/weekly")
    def weekly(self) -> str:
        return self.week.first()
''', true)
        def server = context.getBean(EmbeddedServer)
        server.start()
        def client = context.createBean(HttpClient, server.URL)

        expect:
        ['DaysController.first', 'DaysController.sourced', 'DaysController.held', 'DaysController.weekly', 'Week.first'].every { name ->
            def decision = decisions.find { it.qualifiedName() == name }
            assert decision.outcome() == StaticCompilationDecision.Outcome.COMPILED : "$name: ${decision.reasons()*.message()}"
            true
        }
        decisions.find { it.qualifiedName() == 'DaySource.days' }.outcome() != StaticCompilationDecision.Outcome.COMPILED

        when: "the elements of the inner list are converted to the DayOfWeek the IR names, not left as Python strings"
        def responses = ['first', 'sourced', 'held', 'weekly'].collectEntries { name ->
            try {
                [(name): client.toBlocking().retrieve("/days/$name")]
            } catch (HttpClientResponseException e) {
                [(name): e.status]
            }
        }

        then: "a property of self, the result of a Python method, a property of another bean and an attribute the IR alone types"
        responses == [first: "TUESDAY", sourced: "WEDNESDAY", held: "THURSDAY", weekly: "FRIDAY"]
        ['first', 'sourced', 'held', 'weekly'].every { PythonStatic.entries("python.DaysController#$it") == 1 }
        PythonStatic.entries('python.Week#first') == 1

        cleanup:
        client?.close()
        context?.close()
    }

    void "a compiled route handing back a Java list of lists that went through Python hands back the same list"() {
        given:
        RowsRegistry.rows().clear()
        ApplicationContext context = buildContext('''
from micronaut.http.annotation import Controller, Get
from io.micronaut.python.annotation.processing.test.collections import RowsRegistry

@Controller("/rows")
class RowsController:
    rows: list[list[str]]

    def __init__(self):
        self.rows = RowsRegistry.rows()

    @Get("/same")
    def same(self) -> str:
        return RowsRegistry.describe(self.rows)
''', true)
        def server = context.getBean(EmbeddedServer)
        server.start()
        def client = context.createBean(HttpClient, server.URL)

        expect:
        decisions.find { it.qualifiedName() == 'RowsController.same' }.outcome() == StaticCompilationDecision.Outcome.COMPILED
        client.toBlocking().retrieve("/rows/same") == "same"

        cleanup:
        client?.close()
        context?.close()
    }

    void "an advised module route is not compiled: its validation and its interceptors run"() {
        given:
        PythonStatic.resetEntries()
        ApplicationContext context = buildContext('''
from typing import Annotated
from jakarta.inject import Singleton
from jakarta.validation.constraints import NotBlank
from micronaut.aop import Around, InterceptorBean, MethodInvocationContext
from micronaut.http.annotation import Get
import java

MethodInterceptor = java.type("io.micronaut.aop.MethodInterceptor")

@Around
def Logged(target):
    return target

@Singleton
@InterceptorBean(Logged)
class LoggingInterceptor(MethodInterceptor):
    def intercept(self, context: MethodInvocationContext):
        return "logged " + str(context.proceed())

@Get("/advised/checked/{name}")
def checked(name: Annotated[str, NotBlank]) -> str:
    return name + "!"

@Get("/advised/logged/{name}")
@Logged
def logged(name: str) -> str:
    return name + "!"
''', true)
        def server = context.getBean(EmbeddedServer)
        server.start()
        def client = context.createBean(HttpClient, server.URL)

        expect: "the generated class of a module runs no compiled advice, so the functions stay in python"
        ['checked', 'logged'].every { name ->
            def decision = decisions.find { it.qualifiedName() == name }
            decision.outcome() == StaticCompilationDecision.Outcome.NOT_CANDIDATE && decision.reasons()*.rule() == ['intercepted-method']
        }

        when:
        def checked = client.toBlocking().retrieve("/advised/checked/Ann")
        def logged = client.toBlocking().retrieve("/advised/logged/Ann")

        then:
        checked == "Ann!"
        logged == "logged Ann!"

        when: "the constraint is violated"
        client.toBlocking().retrieve("/advised/checked/%20")

        then:
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.BAD_REQUEST

        cleanup:
        client?.close()
        context?.close()
    }

    void "a compiled route whose parameter is named value or element calls Python methods with it"() {
        given:
        ApplicationContext context = buildContext('''
from micronaut.http.annotation import Controller, Get


class Shouter:
    def shout(self, text: str) -> str:
        return text + "!"


@Controller("/named")
class NamedController:
    shouter: Shouter

    def __init__(self):
        self.shouter = Shouter()

    def suffix(self, text: str) -> str:
        return text + "?"

    @Get("/value/{value}")
    def value(self, value: str) -> str:
        return self.suffix(value) + self.shouter.shout(value)

    @Get("/element/{element}")
    def element(self, element: str) -> str:
        return self.suffix(element) + self.shouter.shout(element)
''', true)
        def server = context.getBean(EmbeddedServer)
        server.start()
        def client = context.createBean(HttpClient, server.URL)

        expect: "the converter of the Python call's result names its parameter as no Python parameter can be named"
        decisions.find { it.qualifiedName() == 'NamedController.value' }.outcome() == StaticCompilationDecision.Outcome.COMPILED
        decisions.find { it.qualifiedName() == 'NamedController.element' }.outcome() == StaticCompilationDecision.Outcome.COMPILED
        client.toBlocking().retrieve("/named/value/a") == "a?a!"
        client.toBlocking().retrieve("/named/element/b") == "b?b!"

        cleanup:
        client?.close()
        context?.close()
    }
}
