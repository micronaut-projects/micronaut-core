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
import io.micronaut.context.python.ValueCoercible
import org.graalvm.polyglot.Context

class PythonEnumKindsEndToEndSpec extends AbstractPythonTypeElementSpec {

    void "the toString of a generated enum whose values are not strings is the value's string form"() {
        given:
        String py = '''
from enum import Enum, IntEnum, StrEnum


class Code(IntEnum):
    OK = 200
    FAIL = 500


class Ratio(Enum):
    HALF = 0.5


class Colour(StrEnum):
    RED = "red"


'''

        ApplicationContext ctx = buildContext(py, true)

        when:
        Class<?> codeClass = ctx.classLoader.loadClass('python.Code')
        Class<?> ratioClass = ctx.classLoader.loadClass('python.Ratio')
        Class<?> colourClass = ctx.classLoader.loadClass('python.Colour')
        def ok = Enum.valueOf((Class<Enum>) codeClass, "OK")

        then:
        codeClass.isEnum()
        ok.toString() == "200"
        String.valueOf(ok) == "200"
        "code: ${ok}".toString() == "code: 200"
        Enum.valueOf((Class<Enum>) ratioClass, "HALF").toString() == "0.5"
        Enum.valueOf((Class<Enum>) colourClass, "RED").toString() == "red"

        cleanup:
        ctx?.close()
    }

    void "a combination of Flag members returned by a Python method reaches Java"() {
        given:
        String py = '''
from enum import Flag, IntFlag
from jakarta.inject import Singleton


class Mode(Flag):
    READ = 1
    WRITE = 2


class Permission(IntFlag):
    EXECUTE = 1
    DELETE = 2


@Singleton
class Access:
    def mode(self) -> Mode:
        return Mode.READ | Mode.WRITE

    def permission(self) -> Permission:
        return Permission.EXECUTE | Permission.DELETE

    def accepts(self, mode: Mode) -> bool:
        return mode == Mode.READ | Mode.WRITE


'''

        ApplicationContext ctx = buildContext(py, true)

        when:
        Class<?> modeClass = ctx.classLoader.loadClass('python.Mode')
        Class<?> permissionClass = ctx.classLoader.loadClass('python.Permission')
        def access = ctx.getBean(ctx.classLoader.loadClass('python.Access'))
        def mode = access.mode()
        def permission = access.permission()
        Context polyglot = ctx.getBean(Context)
        polyglot.getBindings("python").putMember("mode", mode)

        then:
        !modeClass.isEnum()
        !permissionClass.isEnum()
        modeClass.isInstance(mode)
        ((ValueCoercible) mode).asPolyglotValue().getMember("value").asInt() == 3
        ((ValueCoercible) permission).asPolyglotValue().getMember("value").asInt() == 3
        polyglot.eval("python", "mode == Mode.READ | Mode.WRITE").asBoolean()
        access.accepts(mode)

        cleanup:
        ctx?.close()
    }
}
