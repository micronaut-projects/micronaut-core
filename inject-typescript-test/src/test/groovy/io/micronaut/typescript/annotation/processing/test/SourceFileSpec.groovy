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
import io.micronaut.inject.ast.ClassElement
import io.micronaut.inject.visitor.TypeElementVisitor
import io.micronaut.inject.visitor.VisitorContext

/**
 * Several source files in one package, and the options a compilation is given.
 */
class SourceFileSpec extends AbstractTypeScriptTypeElementSpec {

    private TypeElementVisitor<?, ?> visitor

    @Override
    protected Collection<TypeElementVisitor> getLocalTypeElementVisitors() {
        return visitor == null ? [] : [visitor]
    }

    void "two files of a directory that export a class of one name are refused"() {
        when:
        buildContext(["app/one.ts": '''
import { Singleton } from "java:jakarta.inject";

@Singleton
export class Same {
    one(): string {
        return "one";
    }
}
''', "app/two.ts": '''
import { Singleton } from "java:jakarta.inject";

@Singleton
export class Same {
    two(): string {
        return "two";
    }
}
'''])

        then:
        RuntimeException e = thrown()
        e.message.contains("app.Same")
    }

    void "classes of one name that their modules keep to themselves are no conflict"() {
        given:
        ApplicationContext context = buildContext(["app/one.ts": '''
import { Singleton } from "java:jakarta.inject";

class Helper {
    name(): string {
        return "one";
    }
}

@Singleton
export class One {
    private readonly helper = new Helper();

    name(): string {
        return this.helper.name();
    }
}
''', "app/two.ts": '''
import { Singleton } from "java:jakarta.inject";

class Helper {
    other(): string {
        return "two";
    }
}

@Singleton
export class Two {
    private readonly helper = new Helper();

    name(): string {
        return this.helper.other();
    }
}
'''])

        expect:
        getBean(context, "app.One").name() == "one"
        getBean(context, "app.Two").name() == "two"

        cleanup:
        context.close()
    }

    void "the options of the compilation and the system properties of Micronaut are those a visitor reads"() {
        given:
        Map<String, String> options = null
        visitor = new TypeElementVisitor<Object, Object>() {
            @Override
            void visitClass(ClassElement element, VisitorContext visitorContext) {
                options = visitorContext.options
            }
        }
        System.setProperty("micronaut.test.option", "from a property")
        processorOptions(["micronaut.processing.group": "example", "micronaut.processing.module": "shop"])
        buildOutput("app", "export class Visited {\n}\n")

        expect:
        options["micronaut.processing.group"] == "example"
        options["micronaut.processing.module"] == "shop"
        options["micronaut.test.option"] == "from a property"

        cleanup:
        System.clearProperty("micronaut.test.option")
    }
}
