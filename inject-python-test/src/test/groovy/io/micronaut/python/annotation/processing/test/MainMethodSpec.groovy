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

import io.micronaut.python.compiler.PyronautCompiler
import spock.lang.Specification

import java.lang.reflect.Method
import java.lang.reflect.Modifier

/**
 * The Java {@code main} methods of a Python class.
 */
class MainMethodSpec extends Specification {

    void "a static main taking a list of strings is a Java main method: #declaration"() {
        given:
        Class<?> type = buildClass("""
class Application:

    @staticmethod
    $declaration
        pass
""")

        when:
        def main = type.getMethod('main', String[])

        then:
        Modifier.isStatic(main.modifiers)
        main.returnType == void

        and: 'the method that takes the list stays'
        Modifier.isStatic(type.getMethod('main', List).modifiers)
        mainMethods(type).size() == 2

        where:
        declaration << [
            'def main(args: list[str]) -> None:',
            'def main(args: list[str]):',
            'def main(args: list[str], *, profile: str = "none") -> None:'
        ]
    }

    void "a dataclass and a bean have a Java main method too: #annotation"() {
        given:
        Class<?> type = buildClass("""
from dataclasses import dataclass
from jakarta.inject import Singleton

$annotation
class Application:

    @staticmethod
    def main(args: list[str]) -> None:
        pass
""")

        expect:
        mainMethods(type).size() == 2

        where:
        annotation << ['@dataclass', '@Singleton']
    }

    void "another main stays as it is: #declaration"() {
        given:
        Class<?> type = buildClass("""
from typing import Any

class Application:

    $declaration
        ${declaration.endsWith('None:') ? 'pass' : 'return 1'}
""")

        expect:
        mainMethods(type).size() == 1
        !mainMethods(type).any { it.parameterTypes == [String[]] as Class[] }

        where:
        declaration << [
            '@staticmethod\n    def main() -> None:',
            '@staticmethod\n    def main(args: list[int]) -> None:',
            '@staticmethod\n    def main(args: str) -> None:',
            '@staticmethod\n    def main(args: list[str], more: str) -> None:',
            '@staticmethod\n    def main(args: list[str], *, profile: str) -> None:',
            '@staticmethod\n    def main(self, args: list[str]) -> None:',
            '@staticmethod\n    def main(cls, args: list[str]) -> None:',
            '@staticmethod\n    def main(args: list[str]) -> int:',
            '@staticmethod\n    def main(args: list[str]):',
            '@staticmethod\n    def main(args: list[str]) -> object:',
            '@staticmethod\n    def main(args: list[str]) -> Any:',
            '@staticmethod\n    async def main(args: list[str]) -> None:',
            'def main(self, args: list[str]) -> None:'
        ]
    }

    void "a main that yields is not a Java main method, since a call does not run its body: #declaration #statement"() {
        given:
        Class<?> type = buildClass("""
class Application:

    @staticmethod
    $declaration
        $statement
""")

        expect:
        mainMethods(type).size() == 1
        !mainMethods(type).any { it.parameterTypes == [String[]] as Class[] }

        where:
        declaration                          | statement
        'def main(args: list[str]):'         | 'yield 1'
        'def main(args: list[str]):'         | 'yield from args'
        'def main(args: list[str]) -> None:' | 'yield 1'
        'def main(args: list[str]):'         | 'def inner(value=(yield 1)): pass'
        'def main(args: list[str]):'         | 'def inner(*, value=(yield 1)): pass'
        'def main(args: list[str]):'         | 'def inner(value: (yield 1)): pass'
        'def main(args: list[str]):'         | 'def inner() -> (yield 1): pass'
        'def main(args: list[str]):'         | 'inner = lambda value=(yield 1): value'
        'def main(args: list[str]):'         | 'class Inner((yield 1)): pass'
        'def main(args: list[str]):'         | '@(yield 1)\n        def inner(): pass'
    }

    void "a main with a generator inside it is a Java main method"() {
        given:
        Class<?> type = buildClass("""
class Application:

    @staticmethod
    def main(args: list[str]):
        def numbers(first: int = 1, *, last: int) -> object:
            yield first
        more = lambda: (yield 2)
        print(list(numbers(last=3)), list(more()))
""")

        expect:
        mainMethods(type).size() == 2
    }

    private static Class<?> buildClass(String source) {
        PyronautCompiler.builder().pythonCode(source).build().buildClassLoader().loadClass('python.Application')
    }

    private static List<Method> mainMethods(Class<?> type) {
        type.declaredMethods.findAll { it.name == 'main' && !it.synthetic }
    }
}
