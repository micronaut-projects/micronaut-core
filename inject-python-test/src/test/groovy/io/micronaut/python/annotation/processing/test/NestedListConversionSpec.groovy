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
import io.micronaut.python.annotation.processing.test.collections.RowsRegistry

/**
 * A list of lists a bridged Python method returns: its inner lists are converted at their own element type,
 * and a Java list that went through Python comes back as the same list.
 */
class NestedListConversionSpec extends AbstractPythonTypeElementSpec {

    void "a Java list of lists returned by a bridged Python method is the Java list itself"() {
        given:
        ApplicationContext ctx = buildContext('''
from jakarta.inject import Singleton
from micronaut.context.annotation import Executable
from micronaut.python.annotation.processing.test.collections import RowsRegistry


@Singleton
class RowsService:

    @Executable
    def held(self) -> list[list[str]]:
        return RowsRegistry.rows()
''', true)
        def service = getBean(ctx, 'python.RowsService')
        RowsRegistry.rows().clear()
        RowsRegistry.rows().add(new ArrayList<>(['a']))

        when:
        List<List<String>> held = service.held()
        held.add(new ArrayList<>(['added']))

        then: "the result is the registry's list: a row added through it reaches the registry"
        held.is(RowsRegistry.rows())
        RowsRegistry.rows() == [['a'], ['added']]

        cleanup:
        RowsRegistry.rows().clear()
        ctx?.close()
    }

    void "a Python parameter named like a generated element converter does not clash with it"() {
        given:
        ApplicationContext ctx = buildContext('''
from jakarta.inject import Singleton
from micronaut.context.annotation import Executable


@Singleton
class RowsService:

    @Executable
    def rows(self, nestedElement1: str, element: str) -> list[list[list[str]]]:
        return [[[nestedElement1, element]], [["c"]]]
''', true)
        def service = getBean(ctx, 'python.RowsService')

        expect:
        service.rows('a', 'b') == [[['a', 'b']], [['c']]]

        cleanup:
        ctx?.close()
    }

    void "a Python parameter named element does not clash with the converter of generated wrapper elements"() {
        given:
        ApplicationContext ctx = buildContext('''
from jakarta.inject import Singleton
from micronaut.context.annotation import Executable


class Row:
    def __init__(self, name: str):
        self.name = name

    def get_name(self) -> str:
        return self.name


@Singleton
class RowsService:

    @Executable
    def wrapped(self, element: str) -> list[Row]:
        return [Row(element), Row(element + "!")]
''', true)
        def service = getBean(ctx, 'python.RowsService')

        expect:
        service.wrapped('a')*.get_name() == ['a', 'a!']

        cleanup:
        ctx?.close()
    }

    void "a Python parameter named like the reserved converter parameter does not clash with it"() {
        given:
        ApplicationContext ctx = buildContext('''
from jakarta.inject import Singleton
from micronaut.context.annotation import Executable


class Row:
    def __init__(self, name: str):
        self.name = name

    def get_name(self) -> str:
        return self.name


@Singleton
class RowsService:

    @Executable
    def wrapped(self, __mnValue: str) -> list[Row]:
        return [Row(__mnValue), Row(__mnValue + "!")]
''', true)
        def service = getBean(ctx, 'python.RowsService')

        expect:
        service.wrapped('a')*.get_name() == ['a', 'a!']

        cleanup:
        ctx?.close()
    }
}
