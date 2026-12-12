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

/**
 * A type that TypeScript declares with a class of a Java collection, and not with the interface, and the values
 * Micronaut tells by their element type: an array of bytes is no byte, and an array of strings no string.
 */
class JavaCollectionClassSpec extends AbstractTypeScriptTypeElementSpec {

    void "a class of a collection is what the copy is an object of, or the Java object JavaScript has"() {
        given:
        ApplicationContext context = buildContext('''\
import { Introspected } from "java:io.micronaut.core.annotation";
import { Singleton } from "java:jakarta.inject";
import { ArrayList, HashMap, LinkedHashSet, TreeMap } from "java:java.util";
import type { int } from "micronaut";

@Introspected
export class Tagged {
    constructor(readonly tags: ArrayList<string>, readonly counts: HashMap<string, int>, readonly seen: LinkedHashSet<string> | null) {
    }
}

@Singleton
export class Collections {
    tagged(): Tagged {
        const tags = new ArrayList<string>();
        tags.add("b");
        tags.add("a");
        const counts = new HashMap<string, int>();
        counts.put("b", 2);
        return new Tagged(tags, counts, null);
    }

    sorted(): TreeMap<string, int> {
        const sorted = new TreeMap<string, int>();
        sorted.put("b", 2);
        sorted.put("a", 1);
        return sorted;
    }
}
''')
        def collections = getBean(context, "app.Collections")

        when: "a data class with an ArrayList of strings is copied"
        def tagged = collections.tagged()

        then: "the properties are of the classes they are declared with"
        tagged.tags instanceof ArrayList
        tagged.tags == ["b", "a"]
        tagged.counts instanceof HashMap
        tagged.counts == [b: 2]
        tagged.seen == null

        and: "a TreeMap JavaScript made is the TreeMap, not a copy of another class"
        collections.sorted() instanceof TreeMap
        collections.sorted() == [a: 1, b: 2]

        cleanup:
        context?.close()
    }

    void "the default of a parameter of bytes is used where Java gives none"() {
        given:
        ApplicationContext context = buildContext('''\
import { Singleton } from "java:jakarta.inject";
import type { bytes } from "micronaut";

@Singleton
export class Sizes {
    size(raw: bytes = [1, 2, 3]): number {
        return raw.length;
    }

    echo(raw: bytes): bytes {
        return raw;
    }
}
''')
        def sizes = getBean(context, "app.Sizes")

        expect: "an array is no primitive value that has no default"
        sizes.size(null) == 3
        sizes.size([1] as byte[]) == 1

        and: "bytes are converted as they return, as anything but a value is"
        sizes.echo([4, 5] as byte[]) == [4, 5] as byte[]

        cleanup:
        context?.close()
    }
}
