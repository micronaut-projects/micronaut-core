/*
 * Copyright 2017-2026 original authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.micronaut.python.annotation.processing.test

import io.micronaut.context.ApplicationContext
import io.micronaut.python.annotation.processing.test.collections.Greeter
import spock.lang.IgnoreIf

/**
 * A list of Python beans injected at a Java interface they implement is a list of Python objects to Python, and a
 * list of that interface to the Java code Python hands it to.
 */
class InjectedCollectionElementsSpec extends AbstractPythonTypeElementSpec {

    private static final String GREETERS = '''
from typing import Annotated

from jakarta.inject import Inject, Singleton
from micronaut.context.annotation import Executable
from micronaut.python.annotation.processing.test.collections import Greeter, GreeterRelay


@Singleton
class HiGreeter(Greeter):
    def greet(self, name: str) -> str:
        return "hi " + name


@Singleton
class HelloGreeter(Greeter):
    def greet(self, name: str) -> str:
        return "hello " + name

'''

    // Compiled under -Dmicronaut.python.compile.static=all, the body reading the attribute fails javac with
    // List<Object> for List<Greeter> until core#14654 converts a generic attribute at its type arguments.
    @IgnoreIf({ System.getProperty('micronaut.python.compile.static') == 'all' })
    void "an injected list of Python beans at a Java interface is handed to Java as that interface"() {
        given:
        ApplicationContext ctx = buildContext(GREETERS + '''

@Singleton
class Relays:
    injected: Annotated[list[Greeter], Inject]

    def __init__(self, greeters: list[Greeter]):
        self.greeters = greeters

    @Executable
    def first(self, name: str) -> str:
        return GreeterRelay.relayFirst(self.greeters, name)

    @Executable
    def every(self, name: str) -> str:
        return GreeterRelay.relayAll(self.greeters, name)

    @Executable
    def injected_every(self, name: str) -> str:
        return GreeterRelay.relayAll(self.injected, name)

    @Executable
    def in_python(self, name: str) -> str:
        return ",".join(sorted(type(greeter).__name__ + ":" + greeter.greet(name) for greeter in self.greeters)) + ":" + str(len(self.greeters))
''', true)
        def relays = getBean(ctx, 'python.Relays')

        expect: "Java calls each element as the interface"
        relays.first('Ann') in ['hi Ann', 'hello Ann']
        relays.every('Ann') == 'hello Ann,hi Ann'
        relays.injected_every('Ann') == 'hello Ann,hi Ann'

        and: "Python sees its own objects"
        relays.in_python('Ann') == 'HelloGreeter:hello Ann,HiGreeter:hi Ann:2'

        cleanup:
        ctx?.close()
    }

    // Compiled under -Dmicronaut.python.compile.static=all, the body reading the attribute fails javac with
    // List<Object> for List<Greeter> until core#14654 converts a generic attribute at its type arguments.
    @IgnoreIf({ System.getProperty('micronaut.python.compile.static') == 'all' })
    void "an injected map of Python beans at a Java interface is handed to Java as that interface"() {
        given:
        ApplicationContext ctx = buildContext(GREETERS + '''

@Singleton
class MapRelays:

    def __init__(self, by_name: dict[str, Greeter]):
        self.by_name = by_name

    @Executable
    def every(self, name: str) -> str:
        return GreeterRelay.relayMap(self.by_name, name)

    @Executable
    def values(self, name: str) -> str:
        return GreeterRelay.relayAll(self.by_name.values(), name)

    @Executable
    def in_python(self) -> str:
        return ",".join(sorted(type(greeter).__name__ for greeter in self.by_name.values())) + ":" + str(len(self.by_name))
''', true)
        def relays = getBean(ctx, 'python.MapRelays')

        expect:
        relays.every('Ann') == 'hello Ann,hi Ann'
        relays.values('Ann') == 'hello Ann,hi Ann'
        relays.in_python() == 'HelloGreeter,HiGreeter:2'

        cleanup:
        ctx?.close()
    }

    void "a list of Python beans passed by Java to a Python method is handed back to Java as the interface"() {
        given:
        ApplicationContext ctx = buildContext(GREETERS + '''

@Singleton
class Forwarder:

    @Executable
    def forward(self, greeters: list[Greeter], name: str) -> str:
        return GreeterRelay.relayAll(greeters, name) + ":" + ",".join(sorted(type(greeter).__name__ for greeter in greeters))
''', true)
        def forwarder = getBean(ctx, 'python.Forwarder')
        List<Greeter> greeters = new ArrayList<>(ctx.getBeansOfType(Greeter))

        expect:
        forwarder.forward(greeters, 'Ann') == 'hello Ann,hi Ann:HelloGreeter,HiGreeter'

        cleanup:
        ctx?.close()
    }

    void "a Java map of Python beans whose keys Python would merge keeps every entry"() {
        given:
        ApplicationContext ctx = buildContext(GREETERS + '''

@Singleton
class Counter:

    @Executable
    def count(self, greeters: dict[object, Greeter]) -> int:
        return len(greeters)
''', true)
        def counter = getBean(ctx, 'python.Counter')
        List<Greeter> greeters = new ArrayList<>(ctx.getBeansOfType(Greeter))
        Map<Object, Greeter> byKey = new HashMap<>()
        byKey.put(Integer.valueOf(1), greeters[0])
        byKey.put(Long.valueOf(1), greeters[1])

        expect: "Integer 1 and Long 1 are one key in a Python dict, so the map stays a Java map"
        counter.count(byKey) == 2

        cleanup:
        ctx?.close()
    }

    void "a Java map of Python beans keyed by a list of Python beans stays a Java map"() {
        given:
        ApplicationContext ctx = buildContext(GREETERS + '''

@Singleton
class Counter:

    @Executable
    def count(self, greeters: dict[object, Greeter]) -> int:
        return len(greeters)
''', true)
        def counter = getBean(ctx, 'python.Counter')
        List<Greeter> greeters = new ArrayList<>(ctx.getBeansOfType(Greeter))
        Map<Object, Greeter> byKey = new HashMap<>()
        byKey.put(new ArrayList<>(greeters), greeters[0])

        expect: "the key becomes a Python list, which a Python dict cannot hold"
        counter.count(byKey) == 1

        cleanup:
        ctx?.close()
    }
}
