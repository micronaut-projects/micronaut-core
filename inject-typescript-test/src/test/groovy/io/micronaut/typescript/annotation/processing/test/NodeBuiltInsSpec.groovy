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
package io.micronaut.typescript.annotation.processing.test

import io.micronaut.typescript.typings.NodeTypings
import spock.lang.Specification

import java.lang.reflect.Method

/**
 * The modules of Node.js as the build lists them and as the run time does. The build warns of a file of an npm package
 * that needs a module the run time does not have, and cannot depend on the run time, so each keeps a list of its own.
 */
class NodeBuiltInsSpec extends Specification {

    static final Class<?> BUILD = Class.forName("io.micronaut.typescript.tool.NodeBuiltIns")
    static final Class<?> RUN_TIME = Class.forName("io.micronaut.context.typescript.JsNodeModules")

    void "the build and the run time list the same modules of Node.js"() {
        expect: "the modules that are not there"
        new TreeSet<String>(field(BUILD, "ABSENT") as Set<String>) == new TreeSet<String>((field(RUN_TIME, "ABSENT") as Map<String, String>).keySet())

        and: "what an application uses in the place of each, which the build says of a package and the run time of an import"
        new TreeMap<String, String>(field(BUILD, "INSTEAD") as Map<String, String>) == new TreeMap<String, String>(field(RUN_TIME, "ABSENT") as Map<String, String>)

        and: "the modules that are"
        new TreeSet<String>(NodeTypings.MODULES) == new TreeSet<String>((field(RUN_TIME, "PRESENT") as Map<String, String>).keySet())
    }

    void "the build takes #specifier for a module the run time does not have as the run time does: #absent"() {
        expect:
        method(BUILD, "isAbsent").invoke(null, specifier) == absent

        and: "to the run time a bare name is a module of Node.js where it knows the name, and a name with the scheme always is"
        (specifier.startsWith("node:")
            ? method(RUN_TIME, "isAbsent").invoke(null, specifier.substring(5))
            : method(RUN_TIME, "bare").invoke(null, specifier) != null && method(RUN_TIME, "isAbsent").invoke(null, specifier)) == absent

        where:
        specifier            | absent
        "fs"                 | true
        "fs/promises"        | true
        "node:fs"            | true
        "node:child_process" | true
        "node:sea"           | true
        "events"             | false
        "node:events"        | false
        "path/posix"         | false
        "node:assert/strict" | false
        "util/types"         | false
        "chai"               | false
        "@scope/fs"          | false
    }

    private static Object field(Class<?> type, String name) {
        def field = type.getDeclaredField(name)
        field.accessible = true
        return field.get(null)
    }

    private static Method method(Class<?> type, String name) {
        Method method = type.getDeclaredMethod(name, String)
        method.accessible = true
        return method
    }
}
