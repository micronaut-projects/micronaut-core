package io.micronaut.python.annotation.processing.test

import io.micronaut.python.compiler.PyronautCompiler
import io.micronaut.python.processing.diagnostic.PythonDiagnostic
import io.micronaut.python.processing.typecheck.TypeCheckMode
import spock.lang.Specification

class TypeCheckJavaReceiverSpec extends Specification {

    private static List<PythonDiagnostic> check(String source, TypeCheckMode mode = TypeCheckMode.ERROR) {
        List<PythonDiagnostic> diagnostics = []
        try {
            PyronautCompiler.builder()
                .pythonCode(source)
                .typeCheck(mode)
                .pythonDiagnosticCallback { diagnostics.add(it) }
                .build()
                .buildClassLoader()
        } catch (RuntimeException ignored) {
            // the diagnostics of a failing compilation are what the tests read
        }
        return diagnostics
    }

    void "a method that does not exist on a Java receiver is reported with the name it most likely meant"() {
        when:
        def diagnostics = check('''
from jakarta.inject import Singleton
from java.util import ArrayList

@Singleton
class Service:
    def run(self, name: str) -> int:
        values = ArrayList()
        values.ad(name)
        values.add_all(values)
        return values.size()
''')

        then:
        diagnostics*.rule() == ['unknown-method']
        diagnostics[0].message() == 'Java type [java.util.ArrayList] has no method named [ad]; did you mean [add]?'
        diagnostics[0].span().line() == 9
        diagnostics[0].span().column() == 9
    }

    void "an overload must accept the arguments the checker can type"() {
        when:
        def diagnostics = check('''
from jakarta.inject import Singleton
from java.util import ArrayList

@Singleton
class Service:
    def run(self) -> str:
        values = ArrayList()
        values.add("a", "b", "c")
        values.add("a")
        values.add(0, "b")
        values.add(True, 1, 2)
        return "x".join(values)
''')

        then:
        diagnostics*.rule() == ['no-matching-overload', 'no-matching-overload']
        diagnostics[0].message().startsWith('no overload of [ArrayList.add] accepts (str, str, str); candidates: ')
        diagnostics[1].message().startsWith('no overload of [ArrayList.add] accepts (bool, int, int); candidates: ')
    }

    void "attribute reads on Java receivers must name a field, a nested type, an enum constant or a method"() {
        when:
        def diagnostics = check('''
from jakarta.inject import Singleton
from micronaut.http import HttpStatus
from java.util import Locale
from java.lang import Integer

@Singleton
class Service:
    def run(self) -> str:
        status = HttpStatus.CREATE
        fine = HttpStatus.CREATED
        maximum = Integer.MAX_VALUE
        wrong = Integer.MAX_VAL
        language = Locale.ROOT.language
        return fine.getReason() + language
''')

        then:
        diagnostics*.rule() == ['unknown-attribute', 'unknown-attribute']
        diagnostics[0].message() == 'Java type [io.micronaut.http.HttpStatus] has no member named [CREATE]; did you mean [CREATED]?'
        diagnostics[1].message() == 'Java type [java.lang.Integer] has no member named [MAX_VAL]; did you mean [MAX_VALUE]?'
    }

    void "instance aliases retain overload checks and getter return types"() {
        when:
        def diagnostics = check('''
from jakarta.inject import Singleton
from java.util import Locale
from micronaut.http import HttpRequest

@Singleton
class Service:
    def run(self) -> str:
        request = HttpRequest.GET("/")
        request.basic_auth("user", "password")
        request.basic_auth("user")
        language = Locale.ROOT.language
        country = Locale.ROOT.get_country()
        request.get_uri()
        return language.upper() + country.lower()
''')

        then:
        diagnostics*.rule() == ['no-matching-overload']
        diagnostics[0].message().startsWith('no overload of [MutableHttpRequest.basicAuth] accepts (str); candidates: ')
    }

    void "instance aliases preserve real members and reject ambiguous or static names"() {
        when:
        def diagnostics = check('''
from jakarta.inject import Singleton
from io.micronaut.python.compiler import InstanceAliasFixture

@Singleton
class Service:
    def run(self) -> bool:
        fixture = InstanceAliasFixture()
        fixture.get_http_status().add("ok")
        fixture.http_status.addd("wrong")
        fixture.literal_value(1)
        fixture.get_url()
        fixture.url
        fixture.static_value
        fixture.get_static_value()
        fixture.mixed_value("x")
        InstanceAliasFixture.get_http_status()
        return fixture.ready
''')

        then:
        diagnostics*.rule() == ['unknown-method', 'no-matching-overload', 'unknown-method',
                               'unknown-attribute', 'unknown-attribute', 'unknown-method',
                               'unknown-method', 'unknown-method']
        diagnostics[0].message().startsWith('Java type [java.util.StringJoiner] has no method named [addd]')
        diagnostics[1].message().startsWith('no overload of [InstanceAliasFixture.literal_value] accepts (int)')
    }

    void "constructors are checked and abstract types cannot be instantiated"() {
        when:
        def diagnostics = check('''
from jakarta.inject import Singleton
from java.util import ArrayList, List
from java.io import InputStream
from java.lang import StringBuilder

@Singleton
class Service:
    def run(self) -> str:
        fine = StringBuilder("x")
        sized = StringBuilder(16)
        wrong = StringBuilder(True)
        values = List()
        stream = InputStream()
        return fine.toString()
''')

        then:
        diagnostics*.rule() == ['unknown-constructor', 'abstract-instantiation', 'abstract-instantiation']
        diagnostics[0].message().startsWith('no constructor of [java.lang.StringBuilder] accepts (bool); candidates: ')
        diagnostics[1].message() == '[java.util.List] is an interface and cannot be instantiated'
        diagnostics[2].message() == '[java.io.InputStream] is abstract and cannot be instantiated'
    }

    void "the checker follows values through locals, parameters, fields and return types"() {
        when:
        def diagnostics = check('''
from jakarta.inject import Singleton
from java.time import LocalDate
from java.util import Locale, StringJoiner

@Singleton
class Service:
    def run(self, text: StringJoiner, when: LocalDate, tag: str) -> str:
        longer = text.add("x")
        longer.addd("y")
        when.plusWeek(1)
        when.isoformat()
        display = Locale.ROOT.getDisplayName()
        display.trimmed()
        tag.upper()
        return display
''')

        then: "a Java String is a Python str and a LocalDate a datetime at run time, so their methods are never judged"
        diagnostics*.rule() == ['unknown-method']
        diagnostics[0].message() == 'Java type [java.util.StringJoiner] has no method named [addd]; did you mean [add]?'
    }

    void "class receivers offer static members, arrays take lists, and types without constructors are reported"() {
        when:
        def diagnostics = check('''
import java
from jakarta.inject import Singleton
from java.util import Arrays, ArrayList, AbstractMap
from java.lang import System, Integer
from micronaut.http import HttpStatus

@Singleton
class Service:
    def run(self) -> str:
        sorted_values = Arrays.asList("b", "a")
        Arrays.sort([3, 1, 2])
        Integer.parseInt("1")
        ArrayList.add("x")
        Integer.MAX_VALUE
        clock = System()
        status = HttpStatus()
        HttpStatus.values()
        HttpStatus.valueOf("OK").name()
        HttpStatus.OK.ordinal()
        HttpStatus.name()
        HttpStatus.valueOf("OK").getCod()
        callback = ArrayList.add
        AbstractMap.SimpleEntry("k", 1, 2)
        java.util.ArrayList(1, 2, 3)
        return System.lineSeparator()
''')

        then:
        diagnostics*.rule() == ['static-access', 'unknown-constructor', 'unknown-constructor', 'static-access', 'unknown-method', 'static-access', 'unknown-constructor', 'unknown-constructor']
        diagnostics[0].message() == '[ArrayList.add] is an instance method; call it on an instance of [java.util.ArrayList]'
        diagnostics[1].message() == '[java.lang.System] is a type without an accessible constructor and cannot be instantiated'
        diagnostics[2].message() == '[io.micronaut.http.HttpStatus] is an enum and cannot be instantiated'
        diagnostics[3].message().startsWith('[HttpStatus.name] is an instance method; call it on a')
        diagnostics[4].message() == 'Java type [io.micronaut.http.HttpStatus] has no method named [getCod]; did you mean [getCode]?'
        diagnostics[5].message() == '[ArrayList.add] is an instance method; read it on an instance of [java.util.ArrayList]'
        diagnostics[6].message().startsWith('no constructor of [java.util.AbstractMap$SimpleEntry] accepts (str, int, int)')
        diagnostics[7].message().startsWith('no constructor of [java.util.ArrayList] accepts (int, int, int)')
    }

    void "anything the checker cannot type is left alone"() {
        expect:
        check('''
from jakarta.inject import Singleton
from java.util import ArrayList, HashMap, List
import requests

@Singleton
class Service:
    def run(self, payload, values: ArrayList, parameters: HashMap, registry: List) -> str:
        payload.whatever()
        registry.whatever_the_implementation_offers()
        registry.add("x")
        response = requests.get("http://example.com")
        response.no_such_thing()
        values = payload.something()
        values.nothing_known_here()
        for item in [1, 2]:
            item.anything()
        for name, value in parameters.items():
            value.setValue(1)
        parameters.get("x").setValue(2)
        parameters.keys()
        return "x"
''').isEmpty()
    }

    void "a Java char is a one-character str"() {
        expect:
        check('''
from jakarta.inject import Singleton
from java.lang import Character, Integer

@Singleton
class Service:
    def run(self) -> int:
        digit = Character.forDigit(1, 10)
        digit.upper()
        return Integer.parseInt(Character.forDigit(2, 10))
''').isEmpty()
    }

    void "a name a loop rebinds later is unknown at the top of the loop and after it"() {
        expect:
        check('''
from jakarta.inject import Singleton
from java.util import ArrayList, HashMap

@Singleton
class Service:
    def run(self) -> None:
        items = HashMap()
        for i in range(3):
            if i > 0:
                items.add("x")
            items = ArrayList()
        items.add("y")
        count = 0
        while count < 2:
            if count > 0:
                items.add("z")
            items = ArrayList()
            count += 1
''').isEmpty()
    }

    void "a name a loop rebinds to the same type keeps it"() {
        when:
        def diagnostics = check('''
from jakarta.inject import Singleton
from java.util import ArrayList

@Singleton
class Service:
    def run(self) -> None:
        values = ArrayList()
        for i in range(3):
            values.ensureCapacity(i)
            values = ArrayList(values)
        values.no_such_method()
''')

        then:
        diagnostics*.rule() == ['unknown-method']
        diagnostics[0].span().line() == 12
    }

    void "a static method takes no implicit class parameter"() {
        expect:
        check('''
from jakarta.inject import Singleton

@Singleton
class Service:
    @staticmethod
    def fill(cls, value):
        cls.append(value)

    @classmethod
    def build(cls) -> "Service":
        return cls()
''').isEmpty()
    }

    void "a lambda captures a local the function rebinds as unknown, and one it never rebinds with its type"() {
        when:
        def diagnostics = check('''
from jakarta.inject import Singleton
from java.util import ArrayList, HashMap

@Singleton
class Service:
    def run(self) -> int:
        x = ArrayList()
        entries = lambda: x.entrySet()
        x = HashMap()
        fixed = ArrayList()
        sizes = lambda: fixed.sizes()
        return len(entries()) + sizes()
''')

        then:
        diagnostics*.rule() == ['unknown-method']
        diagnostics[0].message().contains('[sizes]')
        diagnostics[0].span().line() == 12
    }

    void "a later generator of a comprehension binds its element type"() {
        when:
        def diagnostics = check('''
from jakarta.inject import Singleton
from java.util import ArrayList

@Singleton
class Service:
    def run(self, outer: list[str]) -> list:
        lists: list[ArrayList] = [ArrayList()]
        return [item.sizee() for name in outer for item in lists]
''')

        then:
        diagnostics*.rule() == ['unknown-method']
        diagnostics[0].message().contains('[sizee]')
    }

    void "a lambda called from a match arm sees the capture the pattern rebinds as unknown"() {
        when:
        def diagnostics = check('''
from jakarta.inject import Singleton
from java.util import ArrayList, HashMap

@Singleton
class Service:
    def run(self, value: HashMap) -> int:
        x = ArrayList()
        read = lambda: x.entrySet()
        fixed = ArrayList()
        sizes = lambda: fixed.sizes()
        match value:
            case x:
                return len(read()) + sizes()
        return 0
''')

        then:
        diagnostics*.rule() == ['unknown-method']
        diagnostics[0].message().contains('[sizes]')
        diagnostics[0].span().line() == 11
    }

    void "a generator expression checks its later clauses without the types of the captures at creation"() {
        when:
        def diagnostics = check('''
from jakarta.inject import Singleton
from java.util import ArrayList, HashMap

@Singleton
class Service:
    def run(self, lists: list[ArrayList], maps: set[HashMap]) -> int:
        items = lists
        entries = (x.entrySet() for _ in [1] for x in items)
        first = (x.sizee() for x in items)
        items = maps
        return len(next(entries)) + next(first)
''')

        then:
        diagnostics*.rule() == ['unknown-method']
        diagnostics[0].message().contains('[sizee]')
        diagnostics[0].span().line() == 10
    }

    void "an assignment expression in a lambda binds a name of the lambda"() {
        when:
        def diagnostics = check('''
from jakarta.inject import Singleton
from java.util import ArrayList, HashMap

@Singleton
class Service:
    def run(self) -> int:
        x = ArrayList()
        read = lambda: ((x := HashMap()), x.entrySet())[1]
        x.sizee()
        return len(read())
''')

        then:
        diagnostics*.rule() == ['unknown-method']
        diagnostics[0].message().contains('[sizee]')
        diagnostics[0].span().line() == 10
    }

    void "a nonlocal declaration rebinds the name of the nearest enclosing function that binds it"() {
        when:
        def diagnostics = check('''
from jakarta.inject import Singleton
from java.util import ArrayList, HashMap

@Singleton
class Service:
    def run(self) -> int:
        x = ArrayList()
        read = lambda: x.sizee()
        def f(x):
            def g():
                nonlocal x
                x = HashMap()
            return g
        return read()
''')

        then:
        diagnostics*.rule() == ['unknown-method']
        diagnostics[0].message().contains('[sizee]')
        diagnostics[0].span().line() == 9
    }

    void "an assignment expression in a comprehension of the type the name holds keeps it"() {
        when:
        def diagnostics = check('''
from jakarta.inject import Singleton
from java.util import ArrayList

@Singleton
class Service:
    def run(self, items: list[str]) -> int:
        x = ArrayList()
        made = [(x := ArrayList()) for _ in items]
        x.sizee()
        return len(made)
''')

        then:
        diagnostics*.rule() == ['unknown-method']
        diagnostics[0].message().contains('[sizee]')
        diagnostics[0].span().line() == 10
    }

    void "an assignment expression in a comprehension of another type leaves the name unknown"() {
        expect:
        check('''
from jakarta.inject import Singleton
from java.util import ArrayList, HashMap

@Singleton
class Service:
    def run(self, items: list[str]) -> int:
        x = ArrayList()
        made = [(x := HashMap()) for _ in items]
        x.sizee()
        return len(made)
''').isEmpty()
    }

    void "a list of other elements a name may be assigned leaves its elements unknown, one it is assigned replaces them"() {
        when:
        def diagnostics = check('''
from jakarta.inject import Singleton
from java.util import ArrayList, HashMap

@Singleton
class Service:
    def run(self, lists: list[ArrayList], maps: list[HashMap], cond: bool) -> int:
        xs = lists
        made = [(xs := maps) for _ in []]
        grown = [item.ensureCapacity(1) for item in xs]
        ys = lists
        ys = maps
        regrown = [other.ensureCapacity(1) for other in ys]
        zs = lists
        if cond:
            zs = maps
        branched = [entry.ensureCapacity(1) for entry in zs]
        ws = lists
        for _ in made:
            looped = [value.ensureCapacity(1) for value in ws]
            ws = maps
        return len(made) + len(grown) + len(regrown) + len(branched)
''')

        then:
        diagnostics*.rule() == ['unknown-method']
        diagnostics[0].message().contains('[ensureCapacity]')
        diagnostics[0].span().line() == 13
    }

    void "an assignment expression a comparison chain or an earlier with item may skip leaves the elements unknown"() {
        when:
        def diagnostics = check('''
from jakarta.inject import Singleton
from java.util import ArrayList, HashMap

def context(*values):
    return None

@Singleton
class Service:
    def run(self, lists: list[ArrayList], maps: list[HashMap]) -> int:
        xs = lists
        skipped = 1 < 0 < len(xs := maps)
        grown = [item.ensureCapacity(1) for item in xs]
        ys = lists
        with context(ValueError), context(), context(ys := maps):
            pass
        regrown = [other.ensureCapacity(1) for other in ys]
        zs = lists
        first = len(zs := maps) < 0 < 1
        ws = lists
        with context(ws := maps):
            pass
        mapped = [entry.ensureCapacity(1) for entry in zs] + [value.ensureCapacity(1) for value in ws]
        return len(grown) + len(regrown) + len(mapped)
''')

        then:
        diagnostics*.rule() == ['unknown-method', 'unknown-method']
        diagnostics*.span()*.line() == [23, 23]
    }

    void "a name assigned lists of the same elements keeps their type"() {
        when:
        def diagnostics = check('''
from jakarta.inject import Singleton
from java.util import ArrayList

@Singleton
class Service:
    def run(self, lists: list[ArrayList], more: list[ArrayList]) -> int:
        xs = lists
        made = [(xs := more) for _ in []]
        sized = [item.sizee() for item in xs]
        ys = lists
        ys = more
        resized = [other.sizes() for other in ys]
        return len(made) + len(sized) + len(resized)
''')

        then:
        diagnostics*.rule() == ['unknown-method', 'unknown-method']
        diagnostics*.span()*.line() == [10, 13]
    }
}
