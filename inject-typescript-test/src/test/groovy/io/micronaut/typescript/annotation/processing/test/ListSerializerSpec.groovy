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

import io.micronaut.context.ApplicationContext
import io.micronaut.core.type.Argument
import io.micronaut.json.JsonMapper

/**
 * Which data classes the build writes the serializer of a list of. What the serializer writes is compared with what
 * Micronaut Serialization writes in the {@code ListSerializerTest} of the TypeScript test suite, whose sources the
 * processor of Micronaut Serialization compiles too.
 */
class ListSerializerSpec extends AbstractTypeScriptTypeElementSpec {

    void "a list of a data class of numbers, booleans, strings, lists of strings and such objects has a serializer"() {
        given:
        ClassLoader classes = buildTypeScriptClassLoader("app", '''\
import { Introspected } from "java:io.micronaut.core.annotation";
import { Serdeable } from "java:io.micronaut.serde.annotation";
import { SnakeCaseStrategy } from "java:io.micronaut.serde.config.naming";
import { JsonInclude, JsonProperty } from "java:com.fasterxml.jackson.annotation";
import { Schema } from "java:io.swagger.v3.oas.annotations.media";
import { Serializable } from "java:java.io";
import { NotBlank, Size } from "java:jakarta.validation.constraints";
import type { int, long } from "micronaut";

@Serdeable
export class Rating {
    constructor(readonly score: long, readonly count: int) {
    }
}

@Serdeable
export class Item {
    constructor(readonly id: long, readonly name: string, readonly price: number, readonly active: boolean, readonly tags: string[], readonly rating: Rating | null) {
    }
}

@Serdeable
export class Described {
    constructor(@Schema({ description: "What it is called" }) @NotBlank @Size({ max: 10 }) readonly name: string) {
    }
}

@Serdeable
export class Extended extends Rating {
    constructor(score: long, count: int, readonly by: string) {
        super(score, count);
    }
}

@Serdeable
export class Implementing implements Serializable {
    constructor(readonly score: long) {
    }
}

@Serdeable
export class Deep {
    constructor(readonly item: Item) {
    }
}

@Serdeable
export class Deeper {
    constructor(readonly deep: Deep) {
    }
}

@Serdeable
export class Renamed {
    constructor(@JsonProperty("called") readonly name: string) {
    }
}

@Serdeable
export class HoldsRenamed {
    constructor(readonly renamed: Renamed) {
    }
}

@JsonInclude(JsonInclude.Include.ALWAYS)
@Serdeable
export class Included {
    constructor(readonly name: string | null) {
    }
}

@Serdeable({ naming: SnakeCaseStrategy })
export class Named {
    constructor(readonly firstName: string) {
    }
}

@Serdeable.Serializable
export class OnlyWritten {
    constructor(readonly name: string) {
    }
}

@Introspected
export class Plain {
    constructor(readonly name: string) {
    }
}

@Serdeable
export class Listing {
    constructor(readonly items: Item[]) {
    }
}

@Serdeable
export class Mapped {
    constructor(readonly names: Map<string, string>) {
    }
}

@Serdeable
export class Dated {
    constructor(readonly at: Date) {
    }
}

@Serdeable
export class Generic<T> {
    constructor(readonly value: T) {
    }
}

@Serdeable
export class Assigned {
    note: string | null = null;

    constructor(readonly name: string) {
    }
}

@Serdeable
export class Computed {
    constructor(readonly first: string, readonly last: string) {
    }

    get full(): string {
        return `${this.first} ${this.last}`;
    }
}
''')

        expect:
        classes.loadClass("app." + type)
        serializer == isWritten(classes, "app." + type + "SerdeListSerializer")

        where:
        type           || serializer
        "Item"         || true
        "Rating"       || true
        "Described"    || true
        "Deep"         || true
        // four objects deep
        "Deeper"       || false
        // an annotation says how it is serialized, or how what it holds is
        "Renamed"      || false
        "HoldsRenamed" || false
        "Included"     || false
        "Named"        || false
        // Micronaut Serialization is not asked for it, or for more of it than a serializer
        "OnlyWritten"  || false
        "Plain"        || false
        // a property of another type
        "Listing"      || false
        "Mapped"       || false
        "Dated"        || false
        "Generic"      || false
        // there may be a serializer of what it extends or implements
        "Extended"     || false
        "Implementing" || false
        // a property the constructor is not given
        "Assigned"     || false
        // the introspection has no property for what an accessor computes
        "Computed"     || true
    }

    void "a type in package #packageName, whose name starts as a variable of the serializer is called, has a serializer"() {
        given:
        ClassLoader classes = buildTypeScriptClassLoader(packageName, '''\
import { Serdeable } from "java:io.micronaut.serde.annotation";

@Serdeable
export class Item {
    constructor(readonly name: string) {
    }
}
''')

        expect:
        classes.loadClass(packageName + ".Item")
        isWritten(classes, packageName + ".ItemSerdeListSerializer")

        where:
        packageName << ["values", "type.items", "value0", "io.items", "app.values"]
    }

    void "a type that is called as one the serializer names has a serializer: #name"() {
        given:
        ClassLoader classes = buildTypeScriptClassLoader("app", """\
import { Serdeable } from "java:io.micronaut.serde.annotation";

@Serdeable
export class $name {
    constructor(readonly name: string, readonly tags: string[]) {
    }
}

@Serdeable
export class Holder {
    constructor(readonly held: $name, readonly tags: string[]) {
    }
}
""")

        expect:
        serializer == isWritten(classes, "app." + name + "SerdeListSerializer")
        serializer == isWritten(classes, "app.HolderSerdeListSerializer")

        where:
        name             || serializer
        "Encoder"        || true
        "Argument"       || true
        "Serializer"     || true
        "Throwable"      || true
        "List"           || true
        // one the serializer inherits from its interface
        "EncoderContext" || false
    }

    void "a property whose name is no more than text to Java has its name written"() {
        given:
        ClassLoader classes = buildTypeScriptClassLoader("app", '''\
import { Serdeable } from "java:io.micronaut.serde.annotation";

@Serdeable
export class Item {
    constructor(readonly at: string, readonly value: string, readonly index_1: string) {
    }
}

@Serdeable
export class Dollar {
    constructor(readonly $ref: string) {
    }
}
''')

        expect:
        isWritten(classes, "app.ItemSerdeListSerializer")
        // the source generator reads the dollar sign as its own
        !isWritten(classes, "app.DollarSerdeListSerializer")
    }

    void "a list is left to Micronaut Serialization where its processor wrote no serializer of the element"() {
        given:
        ApplicationContext context = buildContext('''\
import { Serdeable } from "java:io.micronaut.serde.annotation";
import type { int } from "micronaut";

@Serdeable
export class Item {
    constructor(readonly name: string | null, readonly size: int, readonly tags: string[]) {
    }
}
''', [:], true)
        CompiledIntrospections.register(context)
        Class<?> item = context.classLoader.loadClass("app.Item")
        List<?> items = [item.newInstance("a", 1, ["x"]), item.newInstance(null, 0, []), null]

        expect:
        isWritten(context.classLoader, "app.ItemSerdeListSerializer")
        new String(context.getBean(JsonMapper).writeValueAsBytes(Argument.listOf(item), items)) == '[{"name":"a","size":1,"tags":["x"]},{"size":0},null]'

        cleanup:
        context?.close()
    }

    private static boolean isWritten(ClassLoader classes, String name) {
        try {
            classes.loadClass(name)
            return true
        } catch (ClassNotFoundException ignored) {
            return false
        }
    }
}
