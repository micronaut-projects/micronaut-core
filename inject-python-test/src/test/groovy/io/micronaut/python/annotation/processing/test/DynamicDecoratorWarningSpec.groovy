package io.micronaut.python.annotation.processing.test

import io.micronaut.python.compiler.PyronautCompiler
import io.micronaut.python.processing.diagnostic.PythonDiagnostic

/**
 * A route or bean decorator applied while the code runs is never seen by the compiler, so its registration is
 * ignored; the compiler says so rather than leaving a route that answers 404.
 */
class DynamicDecoratorWarningSpec extends AbstractPythonTypeElementSpec {

    private static List<PythonDiagnostic> warnings(String source) {
        List<PythonDiagnostic> diagnostics = []
        PyronautCompiler.builder()
            .pythonCode(source)
            .pythonDiagnosticCallback { diagnostics.add(it) }
            .build()
            .buildClassLoader()
        return diagnostics.findAll { it.rule() == 'dynamic-decorator' }
    }

    void "a decorator called as a function in a loop is reported"() {
        when:
        def found = warnings('''
from micronaut.http.annotation import Controller, Get

def handler():
    return "x"

for name in ("a", "b"):
    Get(f"/items/{name}")(handler)
''')

        then:
        found.size() == 1
        found[0].kind() == PythonDiagnostic.Kind.WARNING
        found[0].message() == 'The decorator [Get] is called as a function, so it is applied when the code runs and ' +
            'the compiler does not see it: the registration is ignored. Apply it with @ to a function or class ' +
            'defined at module level or in a class body'
        found[0].span() != null
    }

    void "a decorated definition inside a function or a loop is reported"() {
        when:
        def found = warnings('''
from micronaut.http.annotation import Controller, Get
from jakarta.inject import Singleton

def register():
    @Controller("/later")
    class LaterController:
        @Get("/")
        def index(self) -> str:
            return "x"

for index in range(2):
    @Singleton
    class Service:
        pass
''')

        then:
        found*.message().collect { it.substring(0, it.indexOf(', so')) } as Set == [
            'The decorator [Controller] is applied to [LaterController] inside the function [register]',
            'The decorator [Get] is applied to [index] inside the function [register]',
            'The decorator [Singleton] is applied to [Service] inside a loop',
        ] as Set
    }

    void "a name bound in an enclosing function is not the imported decorator"() {
        expect:
        warnings('''
from micronaut.http.annotation import Get

def apply(Get, handler):
    return Get()(handler)

def rebind(handler):
    Get = lambda: (lambda h: h)
    return Get()(handler)

apply_lambda = lambda Get, handler: Get()(handler)
''').isEmpty()
    }

    void "a decorated function inside a controller method is reported and is not a route of the controller"() {
        given:
        def source = '''
from micronaut.http.annotation import Controller, Get

@Controller("/items")
class ItemController:
    @Get("/")
    def index(self) -> str:
        @Get("/nested")
        def nested() -> str:
            return "nested"
        return "index"
'''

        when:
        def found = warnings(source)
        def context = buildContext(source)
        def definition = getBeanDefinition(context, "python.ItemController")

        then:
        found*.message().collect { it.substring(0, it.indexOf(', so')) } == [
            'The decorator [Get] is applied to [nested] inside the function [index]',
        ]
        definition.findMethod("index").isPresent()
        !definition.findMethod("nested").isPresent()
        !context.classLoader.loadClass("python.ItemController").declaredMethods*.name.contains("nested")

        cleanup:
        context?.close()
    }

    void "a decorated definition inside a conditional, try or with block is reported"() {
        when:
        def found = warnings('''
import contextlib
from typing import TYPE_CHECKING
from micronaut.http.annotation import Controller, Get
from jakarta.inject import Singleton

enabled = True

if enabled:
    @Controller("/maybe")
    class MaybeController:
        @Get("/")
        def index(self) -> str:
            return "x"

try:
    @Singleton
    class Guarded:
        pass
except ImportError:
    pass

with contextlib.nullcontext():
    @Singleton
    class Managed:
        pass

if TYPE_CHECKING:
    @Singleton
    class OnlyChecked:
        pass
else:
    @Singleton
    class AtRunTime:
        pass
''')

        then:
        found*.message().collect { it.substring(0, it.indexOf(', so')) } as Set == [
            'The decorator [Controller] is applied to [MaybeController] inside a conditional block',
            'The decorator [Get] is applied to [index] inside a conditional block',
            'The decorator [Singleton] is applied to [Guarded] inside a try block',
            'The decorator [Singleton] is applied to [Managed] inside a with block',
            'The decorator [Singleton] is applied to [AtRunTime] inside a conditional block',
        ] as Set
    }

    void "decorators applied statically and plain Python decorators are not reported"() {
        expect:
        warnings('''
from functools import lru_cache
from micronaut.http.annotation import Controller, Get

@Controller("/books")
class BookController:
    @Get("/")
    def index(self) -> str:
        return self.helper()

    def helper(self) -> str:
        @lru_cache(maxsize=1)
        def cached():
            return "x"
        return lru_cache(maxsize=2)(cached)()
''').isEmpty()
    }
}
