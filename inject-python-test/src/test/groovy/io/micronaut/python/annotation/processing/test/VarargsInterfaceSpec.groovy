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
import io.micronaut.python.processing.staticcompile.StaticCompilationMode

/**
 * A Java varargs method implemented by a Python method declaring {@code *args}: the trailing array the
 * Java caller passes arrives as the separate positional arguments {@code *args} collects, pooled or not,
 * compiled or not.
 */
class VarargsInterfaceSpec extends AbstractPythonTypeElementSpec {

    StaticCompilationMode mode = StaticCompilationMode.OFF

    @Override
    protected void configureCompiler(PyronautCompiler.Builder compilerBuilder) {
        compilerBuilder.staticCompilation(mode)
    }

    void "a Java varargs method implemented with *args receives each trailing value (pooled: #pooled, hinted: #hinted, static compilation: #staticMode)"() {
        given:
        mode = staticMode
        String signature = hinted ? 'self, prefix: str, *parts: str) -> str' : 'self, prefix, *parts)'
        def context = buildContext("""
from jakarta.inject import Singleton
from micronaut.context.python.scope import ContextPooled
from io.micronaut.python.annotation.processing.test import VarargsJoining

${pooled ? '@ContextPooled' : ''}
@Singleton
class Joiner(VarargsJoining):
    def join(${signature}:
        return prefix + ":" + str(len(parts)) + ":" + ",".join(parts)
""", true, ["micronaut.python.pool.size": 2])
        VarargsJoining joining = context.getBean(VarargsJoining)

        expect:
        joining.join("p", "a", "b") == "p:2:a,b"
        joining.join("p") == "p:0:"
        joining.join("p", "a") == "p:1:a"

        cleanup:
        context?.close()

        where:
        pooled | hinted | staticMode
        true   | false  | StaticCompilationMode.OFF
        true   | true   | StaticCompilationMode.OFF
        false  | false  | StaticCompilationMode.OFF
        false  | true   | StaticCompilationMode.OFF
        true   | true   | StaticCompilationMode.ALL
        false  | true   | StaticCompilationMode.ALL
    }

    void "a Java varargs method implemented by def join(#signature) receives the arguments a Python caller passes (pooled: #pooled)"() {
        given:
        def context = buildContext("""
from jakarta.inject import Singleton
from micronaut.context.python.scope import ContextPooled
from io.micronaut.python.annotation.processing.test import VarargsJoining

${pooled ? '@ContextPooled' : ''}
@Singleton
class Joiner(VarargsJoining):
    def join(${signature}):
        return ${body}
""", true, ["micronaut.python.pool.size": 2])
        VarargsJoining joining = context.getBean(VarargsJoining)

        expect: 'the fixed Java parameters, then the varargs elements, fill the Python parameters in order'
        joining.join("p", "a", "b") == both
        joining.join("p", "a") == one
        joining.join("p") == none

        cleanup:
        context?.close()

        where:
        [pooled, signature, body, both, one, none] << [[true, false], [
            ['self, *values', 'str(len(values)) + ":" + ",".join(values)', '3:p,a,b', '2:p,a', '1:p'],
            ['self, prefix, *values', 'prefix + ":" + ",".join(values)', 'p:a,b', 'p:a', 'p:'],
            ['self, prefix, first=None, *rest', 'prefix + ":" + str(first) + ":" + ",".join(rest)', 'p:a:b', 'p:a:', 'p:None:'],
            ['self, prefix, *parts, sep="-"', 'prefix + ":" + sep.join(parts)', 'p:a-b', 'p:a', 'p:'],
        ]].combinations().collect { [it[0]] + it[1] }
    }

    void "a Python parameter the varargs elements do not fill raises as a Python call would (pooled: #pooled)"() {
        given:
        def context = buildContext("""
from jakarta.inject import Singleton
from micronaut.context.python.scope import ContextPooled
from io.micronaut.python.annotation.processing.test import VarargsJoining

${pooled ? '@ContextPooled' : ''}
@Singleton
class Joiner(VarargsJoining):
    def join(self, prefix, first, *rest):
        return prefix + ":" + first + ":" + ",".join(rest)
""", true, ["micronaut.python.pool.size": 2])
        VarargsJoining joining = context.getBean(VarargsJoining)

        expect:
        joining.join("p", "a", "b", "c") == "p:a:b,c"
        joining.join("p", "a") == "p:a:"

        when: 'no varargs element fills first'
        joining.join("p")

        then:
        def e = thrown(RuntimeException)
        e.message.contains("first")

        cleanup:
        context?.close()

        where:
        pooled << [true, false]
    }

    void "a Python method requiring more parameters than the Java varargs method declares implements it (pooled: #pooled)"() {
        given:
        def context = buildContext("""
from jakarta.inject import Singleton
from micronaut.context.python.scope import ContextPooled
from io.micronaut.python.annotation.processing.test import VarargsJoining

${pooled ? '@ContextPooled' : ''}
@Singleton
class Joiner(VarargsJoining):
    def join(self, prefix, first, second, *rest):
        return prefix + ":" + first + ":" + second + ":" + ",".join(rest)
""", true, ["micronaut.python.pool.size": 2])
        VarargsJoining joining = context.getBean(VarargsJoining)

        expect: 'join("p", "a", "b") supplies the three arguments the Python method requires'
        joining.join("p", "a", "b") == "p:a:b:"
        joining.join("p", "a", "b", "c", "d") == "p:a:b:c,d"

        when: 'a call too short for it'
        joining.join("p", "a")

        then: 'it raises as a Python call missing an argument does'
        def e = thrown(RuntimeException)
        e.message.contains("second")

        cleanup:
        context?.close()

        where:
        pooled << [true, false]
    }

    void "a fixed-arity Java method taking a single reference array passes it as one argument to *args (pooled: #pooled)"() {
        given:
        def context = buildContext("""
from jakarta.inject import Singleton
from micronaut.context.python.scope import ContextPooled
from io.micronaut.python.annotation.processing.test import ArraySending

${pooled ? '@ContextPooled' : ''}
@Singleton
class Sender(ArraySending):
    def send(self, *args):
        return str(len(args)) + ":" + ",".join(str(len(arg)) for arg in args)
""", true, ["micronaut.python.pool.size": 2])
        ArraySending sending = context.getBean(ArraySending)

        expect: 'args holds exactly the one array, empty or not'
        sending.send(new String[0]) == "1:0"
        sending.send(["a", "b"] as String[]) == "1:2"

        cleanup:
        context?.close()

        where:
        pooled << [true, false]
    }

    void "a generic Java method taking an array of its type variable is bridged by a pooled class with its erased array signature"() {
        given:
        def context = buildContext("""
from jakarta.inject import Singleton
from micronaut.context.python.scope import ContextPooled
from io.micronaut.python.annotation.processing.test import GenericArraySending

@ContextPooled
@Singleton
class Sender(GenericArraySending):
    def send(self, payload):
        return str(len(payload)) + ":" + ",".join(str(item) for item in payload)
""", true, ["micronaut.python.pool.size": 2])
        GenericArraySending sending = context.getBean(GenericArraySending)

        expect: 'the bridge overrides send(Object[]), as javac erases <T> send(T[])'
        sending.send(["a", "b"] as String[]) == "2:a,b"
        sending.send(new Integer[0]) == "0:"

        cleanup:
        context?.close()
    }

    void "a Java method returning an array of a type variable the Python class resolves is bridged by a pooled class returning that array"() {
        given:
        def context = buildContext("""
from jakarta.inject import Singleton
from micronaut.context.python.scope import ContextPooled
from io.micronaut.python.annotation.processing.test import ArraySource

@ContextPooled
@Singleton
class Names(ArraySource[str]):
    def values(self):
        return ["a", "b"]
""", true, ["micronaut.python.pool.size": 2])
        ArraySource<String> source = context.getBean(ArraySource)

        expect: 'the T[] of an ArraySource[str] is a String[]'
        source.getClass().getMethod("values").returnType == String[].class
        String[] values = source.values()
        values as List == ["a", "b"]

        cleanup:
        context?.close()
    }

    void "an inherited Java method returning an array of a type variable resolved to an array is bridged by a pooled class returning both dimensions"() {
        given:
        def context = buildContext("""
from jakarta.inject import Singleton
from micronaut.context.python.scope import ContextPooled
from io.micronaut.python.annotation.processing.test import ArrayRows

@ContextPooled
@Singleton
class Table(ArrayRows):
    def values(self):
        return [["a", "b"], ["c"]]
""", true, ["micronaut.python.pool.size": 2])
        ArrayRows rows = context.getBean(ArrayRows)

        expect: 'the T[] of an ArraySource<String[]> is a String[][]'
        rows.getClass().getMethod("values").returnType == String[][].class
        String[][] values = rows.values()
        values.collect { it as List } == [["a", "b"], ["c"]]

        cleanup:
        context?.close()
    }

    void "a generic Java method returning one of the arrays of its type variable it was given returns an array of that array's class"() {
        given:
        def context = buildContext("""
from jakarta.inject import Singleton
from micronaut.context.python.scope import ContextPooled
from io.micronaut.python.annotation.processing.test import GenericArrayPicking

@ContextPooled
@Singleton
class Picker(GenericArrayPicking):
    def second(self, left, right):
        return right
""", true, ["micronaut.python.pool.size": 2])
        GenericArrayPicking picking = context.getBean(GenericArrayPicking)
        Double[] right = [2.5d] as Double[]

        expect: 'the right comes back as the Double[] it is, which a caller choosing T = Number and one choosing Comparable<?> assign alike'
        Number[] numbers = GenericArrayCopyingCaller.secondNumbers(picking, [1] as Integer[], right)
        numbers.is(right)
        Comparable<?>[] comparables = GenericArrayCopyingCaller.secondComparables(picking, [1] as Integer[], right)
        comparables.is(right)

        and: 'a Double[] holding only null is the right, not taken for the Integer[] its null would fit: a Double can be written into it'
        Double[] nulls = [null] as Double[]
        Number[] written = GenericArrayCopyingCaller.secondNumbersWritten(picking, [1] as Integer[], nulls, 3.5d)
        written.is(nulls)
        written as List == [3.5d]

        and: 'nor for an Integer[] holding only null beside it, which holds the very same elements'
        Double[] moreNulls = [null] as Double[]
        Number[] alsoWritten = GenericArrayCopyingCaller.secondNumbersWritten(picking, [null] as Integer[], moreNulls, 4.5d)
        alsoWritten.is(moreNulls)
        alsoWritten as List == [4.5d]

        cleanup:
        context?.close()
    }

    void "a generic Java method returning an array it was given after Python wrote to it returns that array holding what Python wrote"() {
        given:
        def context = buildContext("""
from jakarta.inject import Singleton
from micronaut.context.python.scope import ContextPooled
from io.micronaut.python.annotation.processing.test import GenericArrayPicking

@ContextPooled
@Singleton
class Picker(GenericArrayPicking):
    def second(self, left, right):
        right[0] = right[1]
        return right
""", true, ["micronaut.python.pool.size": 2])
        GenericArrayPicking picking = context.getBean(GenericArrayPicking)
        Double[] right = [2.5d, 3.5d] as Double[]

        expect: 'the Double[] passed, holding the element Python assigned'
        Number[] picked = GenericArrayCopyingCaller.secondNumbers(picking, [1] as Integer[], right)
        picked.is(right)
        picked as List == [3.5d, 3.5d]

        cleanup:
        context?.close()
    }

    void "a generic Java method returning an array it was given keeps the elements Python did not assign, a nested array among them"() {
        given:
        def context = buildContext("""
from jakarta.inject import Singleton
from micronaut.context.python.scope import ContextPooled
from io.micronaut.python.annotation.processing.test import GenericArrayCopying

@ContextPooled
@Singleton
class Copier(GenericArrayCopying):
    def copy(self, input):
        if len(input) == 2 and input[1] is None:
            input[1] = input[0]
        elif len(input) > 3:
            input[0][0] = "cleared"
            input[0] = None
        elif len(input) > 2:
            input[2][0] = "changed"
        elif len(input) > 1:
            input[1] = "assigned"
        return input
""", true, ["micronaut.python.pool.size": 2])
        GenericArrayCopying copying = context.getBean(GenericArrayCopying)
        String[] inner = ["x"] as String[]
        Object[] items = [inner] as Object[]
        Object[] both = [inner, "left"] as Object[]
        String[] written = ["before"] as String[]
        Object[] nestedWrite = [inner, "left", written] as Object[]

        when:
        Object[] returned = copying.copy(items)
        Object[] assigned = copying.copy(both)
        Object[] nestedReturned = copying.copy(nestedWrite)
        String[] held = ["held"] as String[]
        Object[] cleared = [held, "a", "b", "c"] as Object[]
        Object[] clearedReturned = copying.copy(cleared)
        String[] aliased = ["aliased"] as String[]
        Object[] alias = [aliased, null] as Object[]
        Object[] aliasReturned = copying.copy(alias)

        then: 'the array passed, its nested String[] the same object, not the Object[] copy Python saw'
        returned.is(items)
        items[0].is(inner)
        inner.getClass() == String[].class
        inner as List == ["x"]

        and: 'beside the slot Python assigned'
        assigned.is(both)
        both[0].is(inner)
        both[1] == "assigned"

        and: 'what Python assigned inside a nested array reaches that array, which stays the same String[]'
        nestedReturned.is(nestedWrite)
        nestedWrite[2].is(written)
        written.getClass() == String[].class
        written as List == ["changed"]
        nestedWrite[0].is(inner)
        inner as List == ["x"]

        and: 'a write inside a nested array reaches it though Python cleared its slot afterwards'
        clearedReturned.is(cleared)
        cleared[0] == null
        held as List == ["cleared"]

        when: 'an array holding itself makes the round trip'
        Object[] selfReferencing = new Object[1]
        selfReferencing[0] = selfReferencing
        Object[] selfReturned = copying.copy(selfReferencing)

        then: 'it comes back as itself, still holding itself'
        selfReturned.is(selfReferencing)
        selfReferencing[0].is(selfReferencing)

        and: 'a nested array Python assigned to another slot is written there as the array itself, not its Object[] copy'
        aliasReturned.is(alias)
        alias[0].is(aliased)
        alias[1].is(aliased)

        cleanup:
        context?.close()
    }

    void "a nested array of one argument Python assigns into another it returns is written there as that array itself"() {
        given:
        def context = buildContext("""
from jakarta.inject import Singleton
from micronaut.context.python.scope import ContextPooled
from io.micronaut.python.annotation.processing.test import GenericArrayPicking

@ContextPooled
@Singleton
class Picker(GenericArrayPicking):
    def second(self, left, right):
        if left is right:
            left[0] = "first"
            right[0] = "last"
            return right
        right[0] = left[0]
        right[0][0] = "changed"
        return right
""", true, ["micronaut.python.pool.size": 2])
        GenericArrayPicking picking = context.getBean(GenericArrayPicking)
        String[] inner = ["x"] as String[]
        Object[] left = [inner] as Object[]
        Object[] right = [null] as Object[]

        when:
        Object[] picked = picking.second(left, right)

        then: 'the right, its slot holding the String[] the left holds, not the Object[] copy Python saw'
        picked.is(right)
        right[0].is(left[0])
        right[0].is(inner)

        and: 'holding what Python then assigned to it through the right'
        inner.getClass() == String[].class
        inner as List == ["changed"]

        when: 'the same array is passed as both arguments'
        Object[] items = ["start"] as Object[]
        Object[] same = picking.second(items, items)

        then: 'Python sees one object, as Java does, and the array holds the last write'
        same.is(items)
        items as List == ["last"]

        cleanup:
        context?.close()
    }

    void "a generic Java method whose array parameter is named as a local of the bridge is bridged by a pooled class"() {
        given:
        def context = buildContext("""
from jakarta.inject import Singleton
from micronaut.context.python.scope import ContextPooled
from io.micronaut.python.annotation.processing.test import GenericArrayNaming

@ContextPooled
@Singleton
class Namer(GenericArrayNaming):
    def copy(self, pythonValue):
        return list(pythonValue)
""", true, ["micronaut.python.pool.size": 2])
        GenericArrayNaming naming = context.getBean(GenericArrayNaming)

        expect: 'the stub compiles, its local named apart from the parameter'
        naming.copy(["a"] as String[]) as List == ["a"]

        cleanup:
        context?.close()
    }

    void "a generic Java method returning an array of its type variable is bridged by a pooled class returning the erased array"() {
        given:
        def context = buildContext("""
from jakarta.inject import Singleton
from micronaut.context.python.scope import ContextPooled
from io.micronaut.python.annotation.processing.test import GenericArrayCopying

@ContextPooled
@Singleton
class Copier(GenericArrayCopying):
    def copy(self, input):
        return list(input)
""", true, ["micronaut.python.pool.size": 2])
        GenericArrayCopying copying = context.getBean(GenericArrayCopying)
        Object[] input = ["a", "b"] as Object[]

        expect: 'the bridge overrides Object[] copy(Object[]), as javac erases <T> T[] copy(T[]), and a fresh Python list is returned as that array'
        copying.getClass().getMethod("copy", Object[].class).returnType == Object[].class
        copying.getClass().getMethod("copy", Object[].class).declaringClass == copying.getClass()
        Object[] copied = copying.copy(input)
        copied.getClass() == Object[].class
        copied as List == ["a", "b"]

        and: 'a Java caller passing a String[] assigns the result to a String[]'
        String[] strings = GenericArrayCopyingCaller.copyStrings(copying, ["c", "d"] as String[])
        strings.getClass() == String[].class
        strings as List == ["c", "d"]

        cleanup:
        context?.close()
    }

    void "overloads of a generic Java method on the dimensions of an array of its type variable are both bridged by a pooled class"() {
        given:
        def context = buildContext("""
from jakarta.inject import Singleton
from micronaut.context.python.scope import ContextPooled
from io.micronaut.python.annotation.processing.test import GenericNestedArraySending

@ContextPooled
@Singleton
class Sender(GenericNestedArraySending):
    def send(self, payload):
        return str(len(payload))
""", true, ["micronaut.python.pool.size": 2])
        GenericNestedArraySending sending = context.getBean(GenericNestedArraySending)

        expect: 'the bridge overrides send(Object[]) and send(Object[][]), as javac erases the two'
        sending.send(["a", "b"] as String[]) == "2"
        sending.send([["a"] as String[]] as String[][]) == "1"
        sending.getClass().getMethod("send", Object[].class).declaringClass == sending.getClass()
        sending.getClass().getMethod("send", Object[][].class).declaringClass == sending.getClass()

        cleanup:
        context?.close()
    }

    void "a fixed-arity Java method taking an array passes the array as one argument to *args (pooled: #pooled)"() {
        given:
        def context = buildContext("""
from jakarta.inject import Singleton
from micronaut.context.python.scope import ContextPooled
from io.micronaut.python.annotation.processing.test import PayloadSending

${pooled ? '@ContextPooled' : ''}
@Singleton
class Sender(PayloadSending):
    def send(self, topic, *args):
        return topic + ":" + str(len(args)) + ":" + ",".join(str(len(arg)) for arg in args)
""", true, ["micronaut.python.pool.size": 2])
        PayloadSending sending = context.getBean(PayloadSending)

        expect: 'args holds exactly the one payload, empty or not'
        sending.send("t", new byte[0]) == "t:1:0"
        sending.send("t", [1, 2, 3] as byte[]) == "t:1:3"

        cleanup:
        context?.close()

        where:
        pooled << [true, false]
    }
}
