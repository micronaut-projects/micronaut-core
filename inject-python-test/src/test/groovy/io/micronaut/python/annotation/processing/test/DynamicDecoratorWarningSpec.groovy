package io.micronaut.python.annotation.processing.test

import io.micronaut.python.compiler.PyronautCompiler
import io.micronaut.python.processing.diagnostic.PythonDiagnostic
import spock.lang.Timeout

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

    void "an assignment expression in the target of an annotated variable without a value rebinds the decorator"() {
        expect:
        warnings('''
from micronaut.http.annotation import Get

ordinary = lambda path: (lambda handler: handler)
data = {}

def handler():
    return "x"

data[(Get := ordinary)]: int
Get("/x")(handler)
''').isEmpty()
    }

    void "a generator expression the target of an annotated variable without a value drops does not rebind the decorator"() {
        expect:
        warnings('''
from micronaut.http.annotation import Get

ordinary = lambda path: (lambda handler: handler)
data = {}

def handler():
    return "x"

data[((Get := ordinary) for _ in (1,))]: int
Get("/x")(handler)
''').size() == 1
    }

    void "an assignment expression in the target of an annotated variable without a value rebinds the decorator for the module's functions"() {
        expect:
        warnings('''
from micronaut.http.annotation import Get

ordinary = lambda path: (lambda handler: handler)
data = {}

data[(Get := ordinary)]: int

def register(handler):
    return Get("/x")(handler)
''').isEmpty()
    }

    void "the annotation of a variable in a function is never evaluated"() {
        given:
        def source = '''
from micronaut.http.annotation import Get

def handler():
    return "x"

def register():
    field: Get("/unused")(handler)
    other: Get("/unused")(handler) = 1
    Get("/real")(handler)
'''

        expect:
        warnings(source)*.span()*.line() == [lineOf(source, 'Get("/real")')]
    }

    void "an annotation a module postpones is never evaluated"() {
        given:
        def source = '''
from __future__ import annotations
from micronaut.http.annotation import Get

def handler():
    return "x"

field: Get("/unused")(handler)

class Holder:
    other: Get("/unused")(handler)

def route(value: Get("/unused")(handler)) -> Get("/unused")(handler):
    return value

Get("/real")(handler)
'''

        expect:
        warnings(source)*.span()*.line() == [lineOf(source, 'Get("/real")')]
    }

    void "an annotation is postponed where a module imports annotations from a module of its own named __future__"() {
        given:
        def source = '''
from .__future__ import annotations
from micronaut.http.annotation import Get

def handler():
    return "x"

field: Get("/unused")(handler)
Get("/real")(handler)
'''

        expect:
        // the compiler reads the module's name alone, as GraalPy and CPython do
        warnings(source)*.span()*.line() == [lineOf(source, 'Get("/real")')]
    }

    void "a generator expression a slice in the target of an annotated variable without a value drops does not rebind the decorator"() {
        expect:
        warnings('''
from micronaut.http.annotation import Get

ordinary = lambda path: (lambda handler: handler)
data = {}

data[((Get := ordinary) for _ in (1,)):]: int

def register(handler):
    return Get("/x")(handler)

def handler():
    return "x"

Get("/y")(handler)
''').size() == 2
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

    void "the imported decorator is reported where only a comprehension, a default, a nested global or a local import names it"() {
        when:
        def found = warnings('''
from micronaut.http.annotation import Get

def handler():
    return "x"

def local_import(handler):
    from micronaut.http.annotation import Get
    Get("/local")(handler)

def local_import_alias(handler):
    from micronaut.http.annotation import Get as LocalGet
    LocalGet("/alias")(handler)

def after_comprehension(handlers):
    names = [Get for Get in handlers]
    Get("/comprehension")(handler)

def default_value(Get=Get("/default")(handler)):
    return Get

def outer(Get):
    def inner():
        global Get
        Get("/global")(handler)
    return inner
''')

        then:
        found.size() == 5
        found.every { it.message().startsWith('The decorator [') && it.message().contains('] is called as a function') }
        found*.message().collect { it.substring(it.indexOf('[') + 1, it.indexOf(']')) } as Set == ['LocalGet', 'Get'] as Set
    }

    void "a name imported in a function is the decorator only from its import on"() {
        given:
        def source = '''
from micronaut.http.annotation import Controller

def handler():
    return "x"

def register(factories):
    from functools import partial as route
    route(print)(handler)
    from micronaut.http.annotation import Get as route
    route("/after")(handler)
    route = factories[0]
    route("/rebound")(handler)
'''

        when:
        def found = warnings(source)

        then:
        found*.span()*.line() == [lineOf(source, 'route("/after")')]
        found[0].message().startsWith('The decorator [route] is called as a function')
    }

    void "a branch, a closure and an annotation give a name the value Python gives it"() {
        given:
        def source = '''
def handler():
    return "x"

def branches(route, enabled):
    if enabled:
        from micronaut.http.annotation import Get as route
        route("/if")(handler)
    else:
        route(print)(handler)
    route("/after-if")(handler)

def loop(route, items):
    for item in items:
        route(item)(handler)
        from micronaut.http.annotation import Get as route

def closure():
    def register():
        route("/closure")(handler)
    from micronaut.http.annotation import Get as route
    return register

def annotated():
    from micronaut.http.annotation import Get as route
    route: object
    route("/annotated")(handler)
'''

        when:
        def found = warnings(source)

        then:
        found*.span()*.line() as Set == [
            lineOf(source, 'route("/if")'),
            lineOf(source, 'route("/closure")'),
            lineOf(source, 'route("/annotated")'),
        ] as Set
        found.size() == 3
    }

    void "a path that leaves a block does not give a name its value after the block"() {
        given:
        def source = '''
def handler():
    return "x"

def returned(route, enabled):
    if enabled:
        from micronaut.http.annotation import Get as route
    else:
        return None
    route("/if-returned")(handler)

def exhaustive(route, value):
    match value:
        case 1:
            from micronaut.http.annotation import Get as route
        case _:
            from micronaut.http.annotation import Get as route
    route("/exhaustive")(handler)

def captured(value):
    from micronaut.http.annotation import Get as route
    match value:
        case route:
            route(print)(handler)

def broken(route, items):
    for item in items:
        break
    else:
        from micronaut.http.annotation import Get as route
    route(print)(handler)

def raised(factory, check):
    from micronaut.http.annotation import Get as route
    try:
        route = factory
        check()
        from micronaut.http.annotation import Get as route
    except ValueError:
        route(print)(handler)
'''

        when:
        def found = warnings(source)

        then:
        found*.span()*.line() as Set == [
            lineOf(source, 'route("/if-returned")'),
            lineOf(source, 'route("/exhaustive")'),
        ] as Set
        found.size() == 2
    }

    void "a path reaches a statement with the values a finally block, a failed guard or a suppressed exception leave"() {
        given:
        def source = '''
import contextlib

def handler():
    return "x"

def looped(items, factory):
    from micronaut.http.annotation import Get as route
    for item in items:
        route("/looped")(handler)
        route = factory
        break

def guarded(value, enabled):
    from micronaut.http.annotation import Get as route
    match value:
        case route if enabled:
            pass
        case _:
            route(print)(handler)

def returned():
    try:
        from micronaut.http.annotation import Get as route
        return None
    finally:
        route("/finally")(handler)

def suppressed(enabled):
    from micronaut.http.annotation import Get as route
    if enabled:
        with contextlib.suppress(ValueError):
            raise ValueError()
    else:
        return None
    route("/suppressed")(handler)
'''

        when:
        def found = warnings(source)

        then:
        found*.span()*.line() as Set == [
            lineOf(source, 'route("/looped")'),
            lineOf(source, 'route("/finally")'),
            lineOf(source, 'route("/suppressed")'),
        ] as Set
        found.size() == 3
    }

    void "a path goes on with the last value it gives a name"() {
        given:
        def source = '''
def handler():
    return "x"

def relooped(items, factory):
    from micronaut.http.annotation import Get as route
    for item in items:
        route("/relooped")(handler)
        route = factory
        from micronaut.http.annotation import Get as route

def finished(route, enabled, again):
    try:
        if enabled:
            return None
        from micronaut.http.annotation import Get as route
    finally:
        if again:
            from micronaut.http.annotation import Get as route
    route("/after-finally")(handler)

def managed(route, enabled, manager):
    if enabled:
        with manager():
            return
    else:
        from micronaut.http.annotation import Get as route
    route("/after-with")(handler)

def continued(items):
    for item in items:
        if item:
            route("/continued")(handler)
        from micronaut.http.annotation import Get as route
        continue

def matched(route, value):
    try:
        pass
    finally:
        match value:
            case _:
                from micronaut.http.annotation import Get as route
    route("/matched")(handler)

def probed():
    first = True
    while first or route("/probe")(handler):
        from micronaut.http.annotation import Get as route
        first = False
'''

        when:
        def found = warnings(source)

        then:
        found*.span()*.line() as Set == [
            lineOf(source, 'route("/relooped")'),
            lineOf(source, 'route("/after-finally")'),
            lineOf(source, 'route("/after-with")'),
            lineOf(source, 'route("/continued")'),
            lineOf(source, 'route("/matched")'),
            lineOf(source, 'route("/probe")'),
        ] as Set
        found.size() == 6
    }

    void "module-level code binds a name in statement order, and a function sees what every binding gives it"() {
        given:
        def source = '''
from micronaut.http.annotation import Get, Post
from micronaut.http.annotation import Get as route

def handler():
    return "x"

def factory(*args):
    return lambda h: h

Get("/before")(handler)
Get = factory
Get("/rebound")(handler)

class Body:
    rebound = Get("/class-body")(handler)

def later():
    return Get("/in-function")(handler)

Post("/post")(handler)
Post = factory
Post("/post-rebound")(handler)

route("/walrus-before")(handler)
[(route := factory) for _ in (1,)]
route("/walrus-after")(handler)

def register(factory):
    from micronaut.http.annotation import Get as local
    local("/local-before")(handler)
    [(local := factory) for _ in (1,)]
    local("/local-after")(handler)
'''

        when:
        def found = warnings(source)

        then:
        found*.span()*.line() as Set == [
            lineOf(source, 'Get("/before")'),
            lineOf(source, 'Post("/post")'),
            lineOf(source, 'route("/walrus-before")'),
            lineOf(source, 'local("/local-before")'),
        ] as Set
        found.size() == 4
    }

    void "a module binds a name to what an import, a guarded block, a lambda and a default give it"() {
        given:
        def source = '''
from typing import TYPE_CHECKING
from micronaut.http.annotation import Get, Post, Put, Delete, Patch, Head, Options

def handler():
    return "x"

def factory(*args):
    return lambda h: h

Get("/get-before")(handler)
from functools import lru_cache as Get
Get()(handler)  # cache

def cached():
    return Get()(handler)  # cached

Post("/post-before")(handler)
[(lambda: (Post := factory)) for _ in (1,)]
Post("/post-lambda")(handler)

Put = factory

def rebound():
    global Put
    return Put("/put-global")(handler)

def unchanged():
    global Delete
    return Delete("/delete-global")(handler)

if TYPE_CHECKING:
    Patch = factory

def checked():
    return Patch("/patch-checked")(handler)

def guarded():
    if TYPE_CHECKING:
        global Options
    Options("/options-guarded")(handler)
    Options = factory

def setup(arg=(Head := factory)):
    pass

Head("/head-module")(handler)

def after_setup():
    return Head("/head-function")(handler)
'''

        when:
        def found = warnings(source)

        then:
        found*.span()*.line() as Set == [
            lineOf(source, 'Get("/get-before")'),
            lineOf(source, 'Post("/post-before")'),
            lineOf(source, 'Post("/post-lambda")'),
            lineOf(source, 'Delete("/delete-global")'),
            lineOf(source, 'Patch("/patch-checked")'),
            lineOf(source, 'Options("/options-guarded")'),
        ] as Set
        found.size() == 6
    }

    void "an import binds the name it imports, resolved against the package where it is relative"() {
        given:
        def source = '''
from micronaut.http.annotation import Get, Post
from helpers import Get as other

def handler():
    return "x"

other("/other")(handler)
Get("/get")(handler)
Post("/post-before")(handler)
from .helpers import wrap as Post
Post("/post-relative")(handler)

def later():
    return Post("/post-later")(handler)

def local():
    from micronaut.http.annotation import Put as put
    put("/put-before")(handler)
    from .helpers import wrap as put
    put("/put-after")(handler)
'''

        when:
        def found = warnings(source)

        then:
        found*.span()*.line() as Set == [
            lineOf(source, 'Get("/get")'),
            lineOf(source, 'Post("/post-before")'),
            lineOf(source, 'put("/put-before")'),
        ] as Set
        found.size() == 3
    }

    void "an import of a name from a module of the project is only the annotation the module binds it to"() {
        given:
        def sourceDir = File.createTempDir("dynamic-decorator-sibling", "")
        def packageDir = new File(sourceDir, "app")
        packageDir.mkdirs()
        new File(packageDir, "markers.py").text = '''\
from typing import Callable
from micronaut.core.bind.annotation import Bindable

@Bindable
def Mark():
    def decorator(target):
        return target
    return decorator

# neither binds the name again
Mark.__doc__ = "a mark"
Mark: Callable
'''
        // a module of the same package binds the same name to an ordinary function
        new File(packageDir, "helpers.py").text = '''\
def Mark():
    def decorator(target):
        return target
    return decorator
'''
        // the module declares an annotation Mark of its own, named app.Mark as the one markers.py declares
        // an ordinary decorator does not make a function an annotation
        new File(packageDir, "cached.py").text = '''\
from functools import lru_cache

@lru_cache
def Mark():
    def decorator(target):
        return target
    return decorator
'''
        // the module rebinds the annotation's name in a block, so importing the name gives what it rebinds it to
        new File(packageDir, "rebound.py").text = '''\
from micronaut.core.bind.annotation import Bindable

@Bindable
def Mark():
    def decorator(target):
        return target
    return decorator

if True:
    Mark = lambda: (lambda target: target)
'''
        // a module re-exports the annotation of markers.py: its last import of the name wins
        new File(packageDir, "exports.py").text = '''\
from .helpers import Mark
from .markers import Mark
'''
        // a star import of a module that exports an ordinary Mark replaces the annotation imported before it
        new File(packageDir, "overwritten.py").text = '''\
from .markers import Mark
from .helpers import *
'''
        // a flag of the project named TYPE_CHECKING is not typing's: the block runs and rebinds the name
        new File(packageDir, "config.py").text = '''\
TYPE_CHECKING = True
'''
        // typing's flag read by a star import of typing is typing's: the block does not run
        new File(packageDir, "starguarded.py").text = '''\
from typing import *
from micronaut.core.bind.annotation import Bindable

@Bindable
def Mark():
    def decorator(target):
        return target
    return decorator

if TYPE_CHECKING:
    Mark = lambda: (lambda target: target)
'''
        // typing's flag rebound before the block is not typing's any more: the block runs
        new File(packageDir, "reassigned.py").text = '''\
from typing import TYPE_CHECKING as CHECK
from micronaut.core.bind.annotation import Bindable

@Bindable
def Mark():
    def decorator(target):
        return target
    return decorator

CHECK = True
if CHECK:
    Mark = lambda: (lambda target: target)
'''
        // an __all__ the module builds is not read: what a star import of it binds is not known
        new File(packageDir, "listed.py").text = '''\
__all__ = []
__all__ += ["Mark"]

def Mark():
    return lambda target: target
'''
        new File(packageDir, "relisted.py").text = '''\
from .markers import Mark
from .listed import *
'''
        // a private name listed in __all__ is one a star import binds
        new File(packageDir, "privates.py").text = '''\
from .markers import Mark as _Mark

__all__ = ["_Mark"]
'''
        new File(packageDir, "privexport.py").text = '''\
from .privates import *
'''
        // an annotation a module postpones does not change its __all__: a star import of it binds the annotation
        new File(packageDir, "postponedlist.py").text = '''\
from __future__ import annotations
from .markers import Mark

__all__ = ["Mark"]

field: __all__.clear()

class Holder:
    field: __all__.clear()
'''
        new File(packageDir, "postponedexport.py").text = '''\
from .postponedlist import *
'''
        // but the annotation of a parameter is evaluated where the def runs: what a star import binds is not known
        new File(packageDir, "annotatedlist.py").text = '''\
from .markers import Mark

__all__ = ["Mark"]

def clear(arg: __all__.clear()):
    pass
'''
        new File(packageDir, "annotatedexport.py").text = '''\
Mark = lambda: (lambda target: target)
from .annotatedlist import *
'''
        // while one that only reads an item of it leaves the list known: a star import binds the annotation
        new File(packageDir, "annotatedreads.py").text = '''\
from typing import Annotated
from .markers import Mark

__all__ = ["Mark"]

field: Annotated[str, __all__[0]]

def read() -> Annotated[str, __all__[0]]:
    return ""
'''
        new File(packageDir, "annotatedreadexport.py").text = '''\
from .annotatedreads import *
'''
        // the annotation of a function's own variable is never evaluated: the list stays known
        new File(packageDir, "locallist.py").text = '''\
from .markers import Mark

__all__ = ["Mark"]

def local():
    field: __all__.clear()
'''
        new File(packageDir, "localexport.py").text = '''\
from .locallist import *
'''
        // an __all__ assigned with an annotation lists what it is assigned
        new File(packageDir, "typedlist.py").text = '''\
from .markers import Mark

__all__: list[str] = ["Mark"]
'''
        // as does one declared with an annotation before it is assigned
        new File(packageDir, "declaredlist.py").text = '''\
from .markers import Mark

__all__: list[str]
__all__ = ["Mark"]
'''
        new File(packageDir, "declaredexport.py").text = '''\
from .declaredlist import *
'''
        // but a case that captures __all__ binds it to what it matches: what a star import binds is not known
        new File(packageDir, "matchedlist.py").text = '''\
from .markers import Mark

__all__: list[str]
__all__ = ["Mark"]

match {"exports": []}:
    case {"exports": __all__}:
        pass
'''
        new File(packageDir, "matchedexport.py").text = '''\
Mark = lambda: (lambda target: target)
from .matchedlist import *
'''
        // while one assigned after the capture is what it lists
        new File(packageDir, "capturedlist.py").text = '''\
from .markers import Mark

match {"exports": []}:
    case {"exports": __all__}:
        pass

__all__ = ["Mark"]
'''
        new File(packageDir, "capturedexport.py").text = '''\
from .capturedlist import *
'''
        // and the name of a handled exception is deleted as the handler ends: a star import binds the public names
        new File(packageDir, "handlerlist.py").text = '''\
from .markers import Mark

try:
    raise ValueError()
except ValueError as __all__:
    pass
'''
        new File(packageDir, "handlerexport.py").text = '''\
from .handlerlist import *
'''
        // a star import after the assignment may bind __all__ again: what a star import of the module binds is not known
        new File(packageDir, "listsall.py").text = '''\
__all__ = ["__all__"]
'''
        new File(packageDir, "starafterlist.py").text = '''\
from .markers import Mark

__all__ = []
__all__ = ["Mark"]
from .listsall import *
'''
        new File(packageDir, "starafterexport.py").text = '''\
Mark = lambda: (lambda target: target)
from .starafterlist import *
'''
        // while one of a module of the project that leaves __all__ out keeps the list
        new File(packageDir, "emptylist.py").text = '''\
__all__ = []
'''
        new File(packageDir, "keptafterlist.py").text = '''\
from .markers import Mark

__all__ = ["Mark"]
from .emptylist import *
'''
        new File(packageDir, "keptafterexport.py").text = '''\
from .keptafterlist import *
'''
        // and a module without __all__ of its own has the one a star import binds
        new File(packageDir, "inheritedlist.py").text = '''\
from .markers import Mark
from .listsall import *
'''
        new File(packageDir, "inheritedexport.py").text = '''\
Mark = lambda: (lambda target: target)
from .inheritedlist import *
'''
        // a star import of typing, whose names leave __all__ out, binds none: a star import of the module binds Mark
        new File(packageDir, "typingfacade.py").text = '''\
from typing import *
from .markers import Mark
'''
        new File(packageDir, "typingfacadeexport.py").text = '''\
from .typingfacade import *
'''
        // and one after an import of the annotation leaves it, as typing does not list it
        new File(packageDir, "typingafter.py").text = '''\
from .markers import Mark
from typing import *
'''
        new File(packageDir, "typedexport.py").text = '''\
from .typedlist import *
'''
        // a function's own TYPE_CHECKING is not the module's: the module's block still only type checkers read
        new File(packageDir, "shadowed.py").text = '''\
from typing import TYPE_CHECKING
from .markers import Mark

def local():
    TYPE_CHECKING = False
    return TYPE_CHECKING

if TYPE_CHECKING:
    Mark = lambda: (lambda target: target)
'''
        // a default of a def runs where it is defined: its assignment expression rebinds the name
        new File(packageDir, "defaulted.py").text = '''\
from .markers import Mark

def helper(value=(Mark := (lambda: (lambda target: target)))):
    return value
'''
        // a star import in a block that may run may replace the annotation imported before it
        new File(packageDir, "maybe.py").text = '''\
import os
from .markers import Mark

if os.environ.get("ENABLED"):
    from .helpers import *
'''
        // a star import may rebind an alias of typing's flag: the block then runs
        new File(packageDir, "flags.py").text = '''\
CHECK = True
'''
        new File(packageDir, "aliased.py").text = '''\
from typing import TYPE_CHECKING as CHECK
from .markers import Mark
from .flags import *

if CHECK:
    Mark = lambda: (lambda target: target)
'''
        // an __all__ imported from another module is not read: what a star import binds is not known
        new File(packageDir, "names.py").text = '''\
__all__ = ["helper"]
'''
        new File(packageDir, "listing.py").text = '''\
from .names import __all__
from .markers import Mark

def helper():
    return None
'''
        new File(packageDir, "relisting.py").text = '''\
def Mark():
    return lambda target: target

from .listing import *
'''
        // typing's flag imported after a star import is typing's where the if reads it: the block does not run
        new File(packageDir, "ordered.py").text = '''\
from .flags import *
from typing import TYPE_CHECKING as CHECK
from .markers import Mark

if CHECK:
    Mark = lambda: (lambda target: target)
'''
        // a star import in a block of a module whose __all__ leaves the name out does not rebind it
        new File(packageDir, "only_helper.py").text = '''\
__all__ = ["helper"]

def helper():
    return None

def Mark():
    return lambda target: target
'''
        new File(packageDir, "conditional.py").text = '''\
import os
from .markers import Mark

if os.environ.get("ENABLED"):
    from .only_helper import *
'''
        // an __all__ a function imports is the function's: the module lists none, and a star import of it binds Mark
        new File(packageDir, "public.py").text = '''\
from .markers import Mark

def names():
    from .names import __all__
    return __all__
'''
        new File(packageDir, "pubstar.py").text = '''\
from .public import *
'''
        // an __all__ a function changes is not read: what a star import of the module binds is not known
        new File(packageDir, "removing.py").text = '''\
from .markers import Mark

__all__ = ["Mark"]

def forget():
    __all__.remove("Mark")

forget()
'''
        new File(packageDir, "unlisted.py").text = '''\
def Mark():
    return lambda target: target

from .removing import *
'''
        // a class body that changes __all__ before it binds its own changes the module's
        new File(packageDir, "classremoving.py").text = '''\
from .markers import Mark

__all__ = ["Mark"]

class Forget:
    __all__.remove("Mark")
    __all__ = []
'''
        new File(packageDir, "classunlisted.py").text = '''\
def Mark():
    return lambda target: target

from .classremoving import *
'''
        // a function that changes the list by another name changes the module's
        new File(packageDir, "aliasremoving.py").text = '''\
from .markers import Mark

__all__ = ["Mark"]

def forget():
    exports = __all__
    exports.remove("Mark")
'''
        new File(packageDir, "aliasunlisted.py").text = '''\
def Mark():
    return lambda target: target

from .aliasremoving import *
'''
        // a tuple the module lists is what it lists, whatever its functions do with it
        new File(packageDir, "tuplelisted.py").text = '''\
from .markers import Mark

__all__ = ("Mark",)

def exports():
    return __all__
'''
        new File(packageDir, "tuplestar.py").text = '''\
def Mark():
    return lambda target: target

from .tuplelisted import *
'''
        // a tuple rebound to a list by an assignment expression of a comprehension of the module's is no longer one
        new File(packageDir, "tuplerebound.py").text = '''\
from .markers import Mark

__all__ = ("Mark",)
[(__all__ := ["Mark"]) for _ in (1,)]

def forget():
    __all__.clear()

forget()
'''
        new File(packageDir, "reboundstar.py").text = '''\
def Mark():
    return lambda target: target

from .tuplerebound import *
'''
        // and one rebound by a default of a function, which the module evaluates
        new File(packageDir, "defaultrebound.py").text = '''\
from .markers import Mark

__all__ = ("Mark",)

def emptied(names=[(__all__ := []) for _ in (1,)]):
    return names
'''
        new File(packageDir, "defaultstar.py").text = '''\
def Mark():
    return lambda target: target

from .defaultrebound import *
'''
        // but not one only type checkers read
        new File(packageDir, "guardedrebound.py").text = '''\
from typing import TYPE_CHECKING
from .markers import Mark

__all__ = ("Mark",)

if TYPE_CHECKING:
    def emptied(names=[(__all__ := ()) for _ in (1,)]):
        return names
    __all__ += ("TypeOnly",)
'''
        new File(packageDir, "guardedstar.py").text = '''\
def Mark():
    return lambda target: target

from .guardedrebound import *
'''
        // and one the else of such an if lists, or that a function changes only where type checkers read it
        new File(packageDir, "elselisted.py").text = '''\
from typing import TYPE_CHECKING
from .markers import Mark

if TYPE_CHECKING:
    __all__ = ["Other"]
else:
    __all__ = ["Mark"]

def forget():
    if TYPE_CHECKING:
        __all__.clear()
'''
        new File(packageDir, "elsestar.py").text = '''\
def Mark():
    return lambda target: target

from .elselisted import *
'''
        // but not where the module sets the flag, and the if runs
        new File(packageDir, "flagset.py").text = '''\
import typing
from .markers import Mark

typing.TYPE_CHECKING = True
if typing.TYPE_CHECKING:
    __all__ = ["Other"]
else:
    __all__ = ["Mark"]
typing.TYPE_CHECKING = False

def Other():
    return lambda target: target
'''
        new File(packageDir, "flagstar.py").text = '''\
def Mark():
    return lambda target: target

from .flagset import *
'''
        // while the name imported before the flag is set keeps what it was
        new File(packageDir, "copiedflag.py").text = '''\
import typing
from typing import TYPE_CHECKING
from .markers import Mark

typing.TYPE_CHECKING = True
if TYPE_CHECKING:
    __all__ = ["Other"]
else:
    __all__ = ["Mark"]
typing.TYPE_CHECKING = False
'''
        new File(packageDir, "copiedstar.py").text = '''\
def Mark():
    return lambda target: target

from .copiedflag import *
'''
        // a name a function of the module binds with global is not known to be the annotation it imported
        new File(packageDir, "setupbound.py").text = '''\
from .markers import Mark

def setup():
    global Mark
    Mark = lambda: (lambda target: target)

setup()
'''
        // as is one a class body binds with global, which runs where the class is defined
        new File(packageDir, "classbound.py").text = '''\
from .markers import Mark

class Setup:
    global Mark
    Mark = lambda: (lambda target: target)
'''
        // until a later statement of the module binds it again
        new File(packageDir, "classreimported.py").text = '''\
from .markers import Mark

class Setup:
    global Mark
    Mark = lambda: (lambda target: target)

from .markers import Mark
'''
        // or that a class in a block may set, which a later import binds again on both paths
        new File(packageDir, "blockclass.py").text = '''\
import os
from .markers import Mark

if os.environ.get("SETUP"):
    class Setup:
        global Mark
        Mark = lambda: (lambda target: target)

from .markers import Mark
'''
        new File(packageDir, "blockonly.py").text = '''\
import os
from .markers import Mark

if os.environ.get("SETUP"):
    class Setup:
        global Mark
        Mark = lambda: (lambda target: target)
'''
        // and a class body that imports the same annotation again with global keeps it
        new File(packageDir, "classimport.py").text = '''\
from .markers import Mark

class Setup:
    global Mark
    from .markers import Mark
'''
        // read in order: an annotation of a def after the import rebinds it, an assignment before it does not
        new File(packageDir, "classwalrus.py").text = '''\
from .markers import Mark

replacement = lambda: (lambda target: target)

class Setup:
    global Mark
    from .markers import Mark
    def f(x: (Mark := replacement)):
        pass
'''
        new File(packageDir, "classordered.py").text = '''\
from .markers import Mark

class Setup:
    global Mark
    Mark = None
    from .markers import Mark
'''
        // and a private name the class body declares global is the class's, not the module's
        new File(packageDir, "classprivate.py").text = '''\
__Mark = lambda: (lambda target: target)

class Setup:
    global __Mark
    from .markers import Mark as __Mark
'''
        // as is the name it imports from another module
        new File(packageDir, "privatemarkers.py").text = '''\
from .markers import Mark as __Mark

_Setup__Mark = lambda: (lambda target: target)
'''
        // and so is the module it imports from
        new File(packageDir, "__markers.py").text = '''\
from .markers import Mark as _Setup__Mark
'''
        new File(packageDir, "_Setup__markers.py").text = '''\
_Setup__Mark = lambda: (lambda target: target)
'''
        new File(packageDir, "classmodule.py").text = '''\
class Setup:
    global __Route
    from .__markers import __Mark as __Route
'''
        new File(packageDir, "classmangled.py").text = '''\
class Setup:
    global __Route
    from .privatemarkers import __Mark as __Route
'''
        // and an annotation of a def of the module that sets it is a binding too
        new File(packageDir, "annotationbound.py").text = '''\
from .markers import Mark

ordinary = lambda: (lambda target: target)

def f(x: (Mark := ordinary)):
    pass
'''
        new File(packageDir, "annotationblock.py").text = '''\
import os
from .markers import Mark

ordinary = lambda: (lambda target: target)

if os.environ.get("SETUP"):
    def f(x: (Mark := ordinary)):
        pass
'''
        // as is the annotation of a variable of the module, with no value assigned
        new File(packageDir, "annotationfield.py").text = '''\
from .markers import Mark

ordinary = lambda: (lambda target: target)

field: (Mark := ordinary)
'''
        new File(packageDir, "annotationtarget.py").text = '''\
from .markers import Mark

ordinary = lambda: (lambda target: target)
data = {}

data[(Mark := ordinary)]: int
'''
        // while a generator expression there is created and dropped without running its body
        new File(packageDir, "annotationgenerator.py").text = '''\
from .markers import Mark

ordinary = lambda: (lambda target: target)
data = {}

data[((Mark := ordinary) for _ in (1,))]: int
'''
        // but one a call there consumes runs its body
        new File(packageDir, "annotationconsumed.py").text = '''\
from .markers import Mark

ordinary = lambda: (lambda target: target)
data = {}

data[tuple((Mark := ordinary) for _ in (1,))]: int
'''
        // as does one a list unpacks, while one a list holds is dropped with it, and so is the annotation of the target
        new File(packageDir, "annotationlist.py").text = '''\
from .markers import Mark

ordinary = lambda: (lambda target: target)
data = {}

data[[((Mark := ordinary) for _ in (1,))]]: int
'''
        new File(packageDir, "annotationstarred.py").text = '''\
from .markers import Mark

ordinary = lambda: (lambda target: target)
data = {}

data[[*((Mark := ordinary) for _ in (1,))]]: int
'''
        new File(packageDir, "annotationdict.py").text = '''\
from .markers import Mark

ordinary = lambda: (lambda target: target)
data = {}

data[{'unused': ((Mark := ordinary) for _ in (1,))}]: int
'''
        new File(packageDir, "annotationunpacked.py").text = '''\
from .markers import Mark

ordinary = lambda: (lambda target: target)
data = {}

data[{**dict.fromkeys((Mark := ordinary) for _ in (1,))}]: int
'''
        new File(packageDir, "annotationcopied.py").text = '''\
from .markers import Mark

ordinary = lambda: (lambda target: target)
data = {}

data[{**{'x': ((Mark := ordinary) for _ in (1,))}}]: int
'''
        new File(packageDir, "annotationdropped.py").text = '''\
from .markers import Mark

ordinary = lambda: (lambda target: target)
data = {}

data[0]: ((Mark := ordinary) for _ in (1,))
'''
        // while one only type checkers read is never defined
        new File(packageDir, "guardedsetup.py").text = '''\
from typing import TYPE_CHECKING
from .markers import Mark

if TYPE_CHECKING:
    def setup():
        global Mark
        Mark = None
'''
        new File(packageDir, "guardedwrite.py").text = '''\
from typing import TYPE_CHECKING
from .markers import Mark

def setup():
    global Mark
    if TYPE_CHECKING:
        Mark = None

setup()
'''
        // as does a flag a star import of typing binds
        new File(packageDir, "guardedstarwrite.py").text = '''\
from .markers import Mark
from typing import *

def setup():
    global Mark
    if TYPE_CHECKING:
        Mark = None

setup()
'''
        // and one an import of it by name binds too, to the same value
        new File(packageDir, "guardedbothwrite.py").text = '''\
from typing import TYPE_CHECKING
from .markers import Mark
from typing import *

def setup():
    global Mark
    if TYPE_CHECKING:
        Mark = None

setup()
'''
        // while a function that binds the flag itself, in the annotation of a def of its own, reads its own
        new File(packageDir, "guardedstarshadow.py").text = '''\
from .markers import Mark
from typing import *

def setup():
    global Mark
    def inner(arg: (TYPE_CHECKING := True)):
        pass
    if TYPE_CHECKING:
        Mark = lambda: (lambda target: target)

setup()
'''
        new File(packageDir, "localguard.py").text = '''\
from .markers import Mark

def setup():
    from typing import TYPE_CHECKING
    global Mark
    if TYPE_CHECKING:
        Mark = None

setup()
'''
        // and one a nested function shadows keeps its import's value for the nonlocal of a function inside that one
        new File(packageDir, "shadowedflag.py").text = '''\
from .markers import Mark

def setup():
    from typing import TYPE_CHECKING as flag

    def helper():
        flag = False

        def enable():
            nonlocal flag
            flag = True

        enable()

    helper()
    global Mark
    if flag:
        Mark = None

setup()
'''
        // while a flag a nested function sets through nonlocal is not known to be false
        new File(packageDir, "nonlocalflag.py").text = '''\
from .markers import Mark

def setup():
    from typing import TYPE_CHECKING as flag

    def enable():
        nonlocal flag
        flag = True

    enable()
    global Mark
    if flag:
        Mark = lambda: (lambda target: target)

setup()
'''
        // and so is one a class body sets through nonlocal
        new File(packageDir, "classflag.py").text = '''\
from .markers import Mark

def setup():
    from typing import TYPE_CHECKING as flag

    class Enable:
        nonlocal flag
        flag = True

    global Mark
    if flag:
        Mark = lambda: (lambda target: target)

setup()
'''
        // while a class body that only reads the flag through nonlocal leaves it a guard
        new File(packageDir, "readflag.py").text = '''\
from .markers import Mark

def setup():
    from typing import TYPE_CHECKING as flag

    class Enable:
        nonlocal flag
        enabled = flag

    global Mark
    if flag:
        Mark = lambda: (lambda target: target)

setup()
'''
        // a class whose own __all__ a finally binds again after a handler deleted it has its own after it
        new File(packageDir, "finallybound.py").text = '''\
from .markers import Mark

__all__ = ["Mark"]

class Own:
    try:
        raise ValueError()
    except ValueError as __all__:
        pass
    finally:
        __all__ = []
    __all__.clear()
'''
        new File(packageDir, "finallystar.py").text = '''\
def Mark():
    return lambda target: target

from .finallybound import *
'''
        // a class whose own __all__ a handler of an exception named so deletes changes the module's after it
        new File(packageDir, "handlerdeleted.py").text = '''\
from .markers import Mark

__all__ = ["Mark"]

class Forget:
    __all__ = []
    try:
        raise ValueError()
    except ValueError as __all__:
        pass
    __all__.clear()
'''
        new File(packageDir, "handlerstar.py").text = '''\
def Mark():
    return lambda target: target

from .handlerdeleted import *
'''
        // a class that binds __all__ in both branches of an if has its own after it
        new File(packageDir, "bothbound.py").text = '''\
import os
from .markers import Mark

__all__ = ["Mark"]

class Own:
    if os.environ.get("ENABLED"):
        __all__ = []
    else:
        __all__ = ["Other"]
    __all__.clear()
'''
        new File(packageDir, "bothboundstar.py").text = '''\
def Mark():
    return lambda target: target

from .bothbound import *
'''
        // a class that binds __all__ in a branch that may not run may change the module's after it
        new File(packageDir, "maybebound.py").text = '''\
import os
from .markers import Mark

__all__ = ["Mark"]

class Forget:
    if os.environ.get("ENABLED"):
        __all__ = []
    __all__.remove("Mark")
'''
        new File(packageDir, "maybeunlisted.py").text = '''\
def Mark():
    return lambda target: target

from .maybebound import *
'''
        // an __all__ a lambda, a class body or a comprehension binds is its own: the module's list is read
        new File(packageDir, "locallisted.py").text = '''\
from .markers import Mark

__all__ = ["Mark"]

add = lambda __all__: __all__.append("x")
walrus = lambda: ((__all__ := []), __all__.append("x"))

def outer():
    def inner():
        __all__ = []
        __all__.append("z")
    return inner

class Holder:
    __all__ = []
    __all__.append("y")

counted = [__all__.count(n) for __all__ in (["a"],) for n in __all__]
'''
        new File(packageDir, "localstar.py").text = '''\
def Mark():
    return lambda target: target

from .locallisted import *
'''
        // typing's flag imported in a branch is typing's in the rest of the branch: the block there does not run
        new File(packageDir, "branched.py").text = '''\
import os
from .markers import Mark

if os.environ.get("ENABLED"):
    from typing import TYPE_CHECKING
    if TYPE_CHECKING:
        Mark = lambda: (lambda target: target)
'''
        // after an if whose branches both import typing's flag, it is typing's flag
        new File(packageDir, "bothbranches.py").text = '''\
import sys
from .markers import Mark

if sys.version_info >= (3, 11):
    from typing import TYPE_CHECKING
else:
    from typing_extensions import TYPE_CHECKING
if TYPE_CHECKING:
    Mark = lambda: (lambda target: target)

def setup():
    global Mark
    if TYPE_CHECKING:
        Mark = lambda: (lambda target: target)

setup()
'''
        // as does typing or typing_extensions imported under one name in each branch
        new File(packageDir, "bothmodules.py").text = '''\
import sys
from .markers import Mark

if sys.version_info >= (3, 11):
    import typing as t
else:
    import typing_extensions as t

def setup():
    global Mark
    if t.TYPE_CHECKING:
        Mark = lambda: (lambda target: target)

setup()
'''
        // but a name bound to the flag and to the module holds either: a test of it may pass
        new File(packageDir, "gatemixed.py").text = '''\
from typing import TYPE_CHECKING as gate
import typing as gate
from .markers import Mark

def setup():
    global Mark
    if gate:
        Mark = lambda: (lambda target: target)

setup()
'''
        // unless the module binds it the other way only in an if on the flag, which does not run
        new File(packageDir, "gateunreached.py").text = '''\
from typing import TYPE_CHECKING as gate
if gate:
    import typing as gate
from .markers import Mark

def setup():
    global Mark
    if gate:
        Mark = lambda: (lambda target: target)

setup()
'''
        // while one that an annotation sets runs, and what binds another flag in it counts
        new File(packageDir, "gatereached.py").text = '''\
from typing import TYPE_CHECKING as first
from typing import TYPE_CHECKING as second
from .markers import Mark

def configure(value: (first := True)):
    pass

if first:
    second = True

def setup():
    global Mark
    if second:
        Mark = lambda: (lambda target: target)

setup()
'''
        // but a name typing's flag is imported as only where type checkers read is the module's own
        new File(packageDir, "gateassigned.py").text = '''\
from typing import TYPE_CHECKING
from .markers import Mark
if TYPE_CHECKING:
    from typing import TYPE_CHECKING as gate
gate = True

def setup():
    global Mark
    if gate:
        Mark = lambda: (lambda target: target)

setup()
'''
        // and one imported in an if on a flag that the module sets is the flag again
        new File(packageDir, "gatelater.py").text = '''\
from typing import TYPE_CHECKING as first
from .markers import Mark
first = True
if first:
    from typing import TYPE_CHECKING as gate

def setup():
    global Mark
    if gate:
        Mark = lambda: (lambda target: target)

setup()
'''
        // while a name typing is imported as, where type checkers read its flag imported as the name, is the module
        new File(packageDir, "gatemodule.py").text = '''\
from typing import TYPE_CHECKING
import typing as gate
from .markers import Mark
if TYPE_CHECKING:
    from typing import TYPE_CHECKING as gate

def setup():
    global Mark
    if gate:
        Mark = lambda: (lambda target: target)

setup()
'''
        // and the flag imported as a name of the builtins, where type checkers read it, leaves the builtin, which is true
        new File(packageDir, "gatebuiltin.py").text = '''\
from typing import TYPE_CHECKING
from .markers import Mark
if TYPE_CHECKING:
    from typing import TYPE_CHECKING as bool
if bool:
    gate = True
else:
    from typing import TYPE_CHECKING as gate

def setup():
    global Mark
    if gate:
        Mark = lambda: (lambda target: target)

setup()
'''
        // unless the imports the module opens with bind it, before any of its code reads the builtin
        new File(packageDir, "builtinflag.py").text = '''\
from typing import TYPE_CHECKING as bool
from .markers import Mark

def setup():
    global Mark
    if bool:
        Mark = lambda: (lambda target: target)

setup()
'''
        new File(packageDir, "builtinmodule.py").text = '''\
"""A module whose version comes before its imports."""
__version__ = "1"
__version_info__ = (1, (0, "final"))
import typing as bool
from .markers import Mark

def setup():
    global Mark
    if bool.TYPE_CHECKING:
        Mark = lambda: (lambda target: target)

setup()
'''
        // and not after the branch, which may not have run: there it is the project's flag
        new File(packageDir, "afterbranch.py").text = '''\
import os
from .config import *
from .markers import Mark

if os.environ.get("ENABLED"):
    from typing import TYPE_CHECKING
if TYPE_CHECKING:
    Mark = lambda: (lambda target: target)
'''
        new File(packageDir, "flagged.py").text = '''\
from micronaut.core.bind.annotation import Bindable
from app import config

@Bindable
def Mark():
    def decorator(target):
        return target
    return decorator

if config.TYPE_CHECKING:
    Mark = lambda: (lambda target: target)
'''
        // a star import of an ordinary function of the same name says nothing of an annotation
        new File(packageDir, "starred.py").text = '''\
from .helpers import *
'''
        // a block that only type checkers read does not rebind the annotation
        new File(packageDir, "guarded.py").text = '''\
import typing as t
from typing import TYPE_CHECKING, Callable
from micronaut.core.bind.annotation import Bindable

@Bindable
def Mark():
    def decorator(target):
        return target
    return decorator

if TYPE_CHECKING:
    Mark: Callable = lambda: (lambda target: target)

if t.TYPE_CHECKING:
    class Mark:
        pass
'''
        def routes = '''\
from micronaut.core.bind.annotation import Bindable
from micronaut.http.annotation import Get
from .markers import Mark as route
from .helpers import Mark as wrap
from app.markers import Mark as marked
from app.helpers import Mark as plain
from .cached import Mark as cached
from .rebound import Mark as rebound
from app.exports import Mark as exported
from .guarded import Mark as guarded
from .starred import Mark as starred
from .overwritten import Mark as overwritten
from .flagged import Mark as flagged
from .starguarded import Mark as starguarded
from .reassigned import Mark as reassigned
from .relisted import Mark as relisted
from .privexport import _Mark as private
from .postponedexport import Mark as postponedexport
from .annotatedexport import Mark as annotatedexport
from .annotatedreadexport import Mark as annotatedread
from .localexport import Mark as localexport
from .typedexport import Mark as typedexport
from .declaredexport import Mark as declaredexport
from .matchedexport import Mark as matchedexport
from .capturedexport import Mark as capturedexport
from .handlerexport import Mark as handlerexport
from .starafterexport import Mark as starafterexport
from .keptafterexport import Mark as keptafterexport
from .inheritedexport import Mark as inheritedexport
from .typingfacadeexport import Mark as typingfacade
from .typingafter import Mark as typingafter
from .shadowed import Mark as shadowed
from .defaulted import Mark as defaulted
from .maybe import Mark as maybe
from .aliased import Mark as aliased
from .relisting import Mark as relisting
from .ordered import Mark as ordered
from .conditional import Mark as conditional
from .pubstar import Mark as pub
from .unlisted import Mark as unlisted
from .classunlisted import Mark as classunlisted
from .branched import Mark as branched
from .bothbranches import Mark as bothbranches
from .bothmodules import Mark as bothmodules
from .gatemixed import Mark as gatemixed
from .gateunreached import Mark as gateunreached
from .gatereached import Mark as gatereached
from .gateassigned import Mark as gateassigned
from .gatelater import Mark as gatelater
from .gatemodule import Mark as gatemodule
from .gatebuiltin import Mark as gatebuiltin
from .builtinflag import Mark as builtinflag
from .builtinmodule import Mark as builtinmodule
from .aliasunlisted import Mark as aliasunlisted
from .maybeunlisted import Mark as maybeunlisted
from .tuplestar import Mark as tuplestar
from .bothboundstar import Mark as bothboundstar
from .reboundstar import Mark as reboundstar
from .handlerstar import Mark as handlerstar
from .defaultstar import Mark as defaultstar
from .finallystar import Mark as finallystar
from .guardedstar import Mark as guardedstar
from .elsestar import Mark as elsestar
from .flagstar import Mark as flagstar
from .copiedstar import Mark as copiedstar
from .setupbound import Mark as setupmark
from .classbound import Mark as classbound
from .classreimported import Mark as classreimported
from .blockclass import Mark as blockclass
from .blockonly import Mark as blockonly
from .classimport import Mark as classimport
from .classwalrus import Mark as classwalrus
from .classordered import Mark as classordered
from .classprivate import __Mark as classprivate
from .privatemarkers import __Mark as privatemark
from .classmangled import _Setup__Route as classmangled
from .classmodule import _Setup__Route as classmodule
from .annotationbound import Mark as annotationbound
from .annotationblock import Mark as annotationblock
from .annotationfield import Mark as annotationfield
from .annotationtarget import Mark as annotationtarget
from .annotationgenerator import Mark as annotationgenerator
from .annotationconsumed import Mark as annotationconsumed
from .annotationlist import Mark as annotationlist
from .annotationstarred import Mark as annotationstarred
from .annotationdict import Mark as annotationdict
from .annotationunpacked import Mark as annotationunpacked
from .annotationcopied import Mark as annotationcopied
from .annotationdropped import Mark as annotationdropped
from .guardedsetup import Mark as guardedsetup
from .guardedwrite import Mark as guardedwrite
from .guardedstarwrite import Mark as guardedstarwrite
from .guardedbothwrite import Mark as guardedbothwrite
from .guardedstarshadow import Mark as guardedstarshadow
from .localguard import Mark as localguard
from .nonlocalflag import Mark as nonlocalflag
from .shadowedflag import Mark as shadowedflag
from .classflag import Mark as classflag
from .readflag import Mark as readflag
from .afterbranch import Mark as afterbranch
from .localstar import Mark as localstar

@Bindable
def Mark():
    def decorator(target):
        return target
    return decorator

def handler():
    return "x"

Get("/get")(handler)  # get
route()(handler)  # route
wrap()(handler)
marked()(handler)  # marked
plain()(handler)
cached()(handler)
rebound()(handler)
exported()(handler)  # exported
guarded()(handler)  # guarded
starred()(handler)
overwritten()(handler)
flagged()(handler)
starguarded()(handler)  # star guarded
reassigned()(handler)
relisted()(handler)
private()(handler)  # private
shadowed()(handler)  # shadowed
defaulted()(handler)
maybe()(handler)
aliased()(handler)
relisting()(handler)
ordered()(handler)  # ordered guard
conditional()(handler)  # conditional listed
pub()(handler)  # public star
unlisted()(handler)
classunlisted()(handler)
branched()(handler)  # branched guard
bothbranches()(handler)  # both branches guard
bothmodules()(handler)  # both modules guard
gatemixed()(handler)
gateunreached()(handler)  # gate unreached
gatereached()(handler)
gateassigned()(handler)
gatelater()(handler)  # gate later
gatemodule()(handler)
gatebuiltin()(handler)
builtinflag()(handler)  # builtin flag
builtinmodule()(handler)  # builtin module
aliasunlisted()(handler)
maybeunlisted()(handler)
tuplestar()(handler)  # tuple listed
bothboundstar()(handler)  # both bound
reboundstar()(handler)
handlerstar()(handler)
defaultstar()(handler)
finallystar()(handler)  # finally bound
guardedstar()(handler)  # guarded rebinding
elsestar()(handler)  # else listed
flagstar()(handler)
copiedstar()(handler)  # copied flag
setupmark()(handler)
classbound()(handler)
classreimported()(handler)  # class reimported
blockclass()(handler)  # block class
blockonly()(handler)
classimport()(handler)  # class import
classwalrus()(handler)
classordered()(handler)  # class ordered
classprivate()(handler)
privatemark()(handler)  # private mark
classmangled()(handler)
classmodule()(handler)
annotationbound()(handler)
annotationblock()(handler)
annotationfield()(handler)
annotationtarget()(handler)
annotationgenerator()(handler)  # annotation generator
annotationconsumed()(handler)
annotationlist()(handler)  # annotation list
annotationstarred()(handler)
annotationdict()(handler)  # annotation dict
annotationunpacked()(handler)
annotationcopied()(handler)  # annotation copied
postponedexport()(handler)  # postponed export
annotatedexport()(handler)
annotatedread()(handler)  # annotated read
localexport()(handler)  # local annotation
typedexport()(handler)  # typed list
declaredexport()(handler)  # declared list
matchedexport()(handler)
capturedexport()(handler)  # captured list
handlerexport()(handler)  # handler list
starafterexport()(handler)
keptafterexport()(handler)  # kept list
inheritedexport()(handler)
typingfacade()(handler)  # typing facade
typingafter()(handler)  # typing after
annotationdropped()(handler)  # annotation dropped
guardedsetup()(handler)  # guarded setup
guardedwrite()(handler)  # guarded write
guardedstarwrite()(handler)  # guarded star write
guardedbothwrite()(handler)  # guarded both write
guardedstarshadow()(handler)
localguard()(handler)  # local guard
nonlocalflag()(handler)
shadowedflag()(handler)  # shadowed flag
classflag()(handler)
readflag()(handler)  # read flag
afterbranch()(handler)
localstar()(handler)  # local all

def later():
    wrap()(handler)
    plain()(handler)
    route()(handler)  # later route

def looped():
    from .markers import Mark as again
    again()(handler)  # before loop
    for _ in range(2):
        again()(handler)  # in loop
        from .markers import Mark as again
'''
        new File(packageDir, "routes.py").text = routes

        when:
        List<PythonDiagnostic> diagnostics = []
        PyronautCompiler.builder()
            .pythonSrc(sourceDir.absolutePath)
            .pythonDiagnosticCallback { diagnostics.add(it) }
            .build()
            .buildClassLoader()
        def found = diagnostics.findAll { it.rule() == 'dynamic-decorator' && it.span()?.path()?.endsWith("routes.py") }

        then:
        found*.span()*.line() as Set == [
            lineOf(routes, '# get'),
            lineOf(routes, '# route'),
            lineOf(routes, '# marked'),
            lineOf(routes, '# exported'),
            lineOf(routes, '# guarded'),
            lineOf(routes, '# star guarded'),
            lineOf(routes, '# private'),
            lineOf(routes, '# shadowed'),
            lineOf(routes, '# ordered guard'),
            lineOf(routes, '# conditional listed'),
            lineOf(routes, '# public star'),
            lineOf(routes, '# branched guard'),
            lineOf(routes, '# both branches guard'),
            lineOf(routes, '# tuple listed'),
            lineOf(routes, '# both bound'),
            lineOf(routes, '# finally bound'),
            lineOf(routes, '# guarded rebinding'),
            lineOf(routes, '# else listed'),
            lineOf(routes, '# copied flag'),
            lineOf(routes, '# class reimported'),
            lineOf(routes, '# block class'),
            lineOf(routes, '# class import'),
            lineOf(routes, '# class ordered'),
            lineOf(routes, '# private mark'),
            lineOf(routes, '# annotation generator'),
            lineOf(routes, '# annotation list'),
            lineOf(routes, '# annotation dict'),
            lineOf(routes, '# annotation copied'),
            lineOf(routes, '# postponed export'),
            lineOf(routes, '# annotated read'),
            lineOf(routes, '# local annotation'),
            lineOf(routes, '# typed list'),
            lineOf(routes, '# declared list'),
            lineOf(routes, '# captured list'),
            lineOf(routes, '# handler list'),
            lineOf(routes, '# kept list'),
            lineOf(routes, '# typing facade'),
            lineOf(routes, '# typing after'),
            lineOf(routes, '# guarded star write'),
            lineOf(routes, '# guarded both write'),
            lineOf(routes, '# both modules guard'),
            lineOf(routes, '# gate unreached'),
            lineOf(routes, '# gate later'),
            lineOf(routes, '# builtin flag'),
            lineOf(routes, '# builtin module'),
            lineOf(routes, '# annotation dropped'),
            lineOf(routes, '# guarded setup'),
            lineOf(routes, '# guarded write'),
            lineOf(routes, '# local guard'),
            lineOf(routes, '# shadowed flag'),
            lineOf(routes, '# read flag'),
            lineOf(routes, '# local all'),
            lineOf(routes, '# later route'),
            lineOf(routes, '# before loop'),
            lineOf(routes, '# in loop'),
        ] as Set
        found.size() == 55

        cleanup:
        sourceDir?.deleteDir()
    }

    @Timeout(60)
    void "a class body binds a name in statement order, and its methods see the module's name"() {
        given:
        def source = '''
from functools import lru_cache
from micronaut.http.annotation import Get

def handler():
    return "x"

class Cache:
    before = Get()(handler)  # before
    Get = lru_cache
    cached = Get()(handler)
    listed = [Get()(handler) for _ in range(1)]  # listed

    def method(self):
        return Get()(handler)  # method

    def shadowed(self, Get):
        return Get()(handler)

    class Nested:
        nested = Get()(handler)  # nested

Route = lru_cache

def build():
    from micronaut.http.annotation import Get as Route
    class Local:
        # Python looks a name the class body binds up in the module, where it is lru_cache, not in build
        early = Route()(handler)  # early
        Route = lru_cache
        late = Route()(handler)

        def method(self):
            return Route()(handler)  # local method
    return Local
'''

        when:
        def found = warnings(source)

        then:
        found*.span()*.line() as Set == ['# before', '# listed', '# method', '# nested', '# local method']
            .collect { lineOf(source, it) } as Set
        found.every { it.message().contains('is called as a function') }
    }

    void "nested loops are read once each"() {
        given:
        def depth = 40
        def source = new StringBuilder('def handler():\n    return "x"\n\ndef nested(items):\n')
        depth.times { level -> source << '    ' * (level + 1) << "for item${level} in items:\n" }
        source << '    ' * (depth + 1) << 'handler()\n'

        expect:
        warnings(source.toString()).isEmpty()
    }

    private static int lineOf(String source, String text) {
        return source.readLines().findIndexOf { it.contains(text) } + 1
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
