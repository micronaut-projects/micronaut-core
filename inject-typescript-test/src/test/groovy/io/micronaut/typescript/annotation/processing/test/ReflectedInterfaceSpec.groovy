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

import jakarta.inject.Named

/**
 * An abstract class whose methods a framework implements from its Java type, and reads by reflection there, is a Java
 * interface that carries the annotations of the source: what {@code @AllowsReflection} asks of a compiler.
 */
class ReflectedInterfaceSpec extends AbstractTypeScriptTypeElementSpec {

    void "an abstract class that a framework reads by reflection is a Java interface with its annotations"() {
        when:
        ClassLoader loader = buildTypeScriptClassLoader("app", '''
import { AllowsReflection } from "java:io.micronaut.core.annotation";
import { Named } from "java:jakarta.inject";
import { provided } from "micronaut";

@AllowsReflection
@Named("friend")
export abstract class Friend {
    @Named("chat")
    chat(@Named("message") message: string, times: number): string {
        return provided();
    }
}

@Named("plain")
export abstract class Plain {
    @Named("chat")
    chat(message: string): string {
        return provided();
    }
}
''')
        Class<?> friend = loader.loadClass("app.Friend")
        def chat = friend.getMethod("chat", String, double)

        then: "an interface, since a proxy of the JDK implements nothing else"
        friend.isInterface()

        and: "with the annotations of the class, of the method and of its parameters"
        friend.getAnnotation(Named).value() == "friend"
        chat.getAnnotation(Named).value() == "chat"
        chat.parameters[0].getAnnotation(Named).value() == "message"
        chat.parameters[1].annotations.length == 0

        and: "a class without the hint is the class it was, without them"
        !loader.loadClass("app.Plain").isInterface()
        loader.loadClass("app.Plain").getAnnotation(Named) == null
    }

    void "a class that has state or a method of its own stays a class, whatever it is marked"() {
        when:
        ClassLoader loader = buildTypeScriptClassLoader("app", '''
import { AllowsReflection } from "java:io.micronaut.core.annotation";
import { provided } from "micronaut";

@AllowsReflection
export abstract class Counting {
    private calls = 0;

    chat(message: string): string {
        return provided();
    }

    count(): number {
        return this.calls;
    }
}
''')

        then:
        !loader.loadClass("app.Counting").isInterface()
    }
}
