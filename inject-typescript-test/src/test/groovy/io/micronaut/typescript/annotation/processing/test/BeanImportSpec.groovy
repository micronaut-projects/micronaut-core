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
 * Classes of Java that a TypeScript class makes beans of.
 */
class BeanImportSpec extends AbstractTypeScriptTypeElementSpec {

    // the classes of Java, which no build has made beans
    private static final String PACKAGE = "io.micronaut.typescript.annotation.processing.test.fixture.imported"

    void "a class of Java is a bean as a TypeScript class imports it, by #members"() {
        given:
        ApplicationContext context = buildContext('''
import { First, Second, Third } from "java:io.micronaut.typescript.annotation.processing.test.fixture.imported";
import { Import } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";

@Import(MEMBERS)
export class Application {
}

@Singleton
export class Reader {
    constructor(private readonly first: First) {
    }

    read(): string {
        return `${this.first.isClosed()} ${this.first.getSecond().getThird() instanceof Third}`;
    }
}
'''.replace("MEMBERS", members))
        Class<?> first = context.classLoader.loadClass(PACKAGE + ".First")
        Class<?> second = context.classLoader.loadClass(PACKAGE + ".Second")

        expect:
        context.containsBean(first)
        context.containsBean(context.classLoader.loadClass(PACKAGE + ".Third"))
        context.getBeanDefinition(first).injectedFields.size() == 1
        context.getBeanDefinition(first).preDestroyMethods.size() == 1
        context.getBeanDefinition(second).constructor.arguments.length == 1
        getBean(context, "app.Reader").read() == "false true"

        cleanup:
        context.close()

        where:
        members << ["{ classes: [First, Second, Third] }", '{ packages: ["io.micronaut.typescript.annotation.processing.test.fixture.imported"] }']
    }

    void "a class of Java whose constructor takes bytes is a bean that is given those of TypeScript"() {
        given:
        java('''
package beside;

import jakarta.inject.Named;
import java.nio.charset.StandardCharsets;

public class ByteConstructor {

    private final byte[] bytes;

    public ByteConstructor(@Named("some-bytes") byte[] bytes) {
        this.bytes = bytes;
    }

    @Override
    public String toString() {
        return new String(bytes, StandardCharsets.UTF_8);
    }
}
''')
        ApplicationContext context = buildContext('''
import { ByteConstructor } from "java:beside";
import { Bean, Factory, Import } from "java:io.micronaut.context.annotation";
import { Named } from "java:jakarta.inject";
import type { bytes } from "micronaut";

@Import({ classes: [ByteConstructor] })
export class Application {
}

@Factory
export class BytesFactory {
    @Bean
    @Named("some-bytes")
    myBytes(): bytes {
        return new TextEncoder().encode("test");
    }
}
''')

        expect:
        getBean(context, "beside.ByteConstructor").toString() == "test"

        cleanup:
        context.close()
    }

    void "an imported class of Java whose constructor is private is created by reflection"() {
        given:
        ApplicationContext context = buildContext('''
import { Import } from "java:io.micronaut.context.annotation";
import { PrivateConstructor } from "java:io.micronaut.typescript.annotation.processing.test.fixture.imported";

@Import({ classes: [PrivateConstructor] })
export class Application {
}
''')

        expect:
        getBean(context, PACKAGE + ".PrivateConstructor") != null

        cleanup:
        context.close()
    }

    void "an imported class is injected as the generic interface it implements"() {
        given:
        java('''
package beside;

public interface GenericInterface<T> {
}
''', '''
package beside;

public class ImportedGeneric implements GenericInterface<Object> {
}
''', '''
package beside;

public class ImportedOther implements OtherInterface {
}
''', '''
package beside;

public interface OtherInterface extends GenericInterface<String> {
}
''')
        ApplicationContext context = buildContext('''
import { GenericInterface, ImportedGeneric, ImportedOther } from "java:beside";
import { Import } from "java:io.micronaut.context.annotation";
import { Inject, Singleton } from "java:jakarta.inject";

@Import({ classes: [ImportedGeneric, ImportedOther] })
export class Application {
}

@Singleton
export class GenericConsumer {
    @Inject text!: GenericInterface<string>;

    read(): boolean {
        return this.text instanceof ImportedOther;
    }
}
''')
        def consumer = getBean(context, "app.GenericConsumer")

        expect:
        consumer.read()
        consumer.text.class.name == "beside.ImportedOther"
        getBeanDefinition(context, "beside.ImportedGeneric").getTypeArguments("beside.GenericInterface")*.type == [Object]
        getBeanDefinition(context, "beside.ImportedOther").getTypeArguments("beside.GenericInterface")*.type == [String]

        cleanup:
        context.close()
    }

    void "a class of Java is processed as a class of the application is, as a TypeScript class asks for"() {
        given:
        ApplicationContext context = buildContext('''
import { Advised, First, Third } from "java:PACKAGE";
import { ClassImport } from "java:io.micronaut.context.annotation";
import { Introspected } from "java:io.micronaut.core.annotation";
import { Singleton } from "java:jakarta.inject";

@ClassImport({ classes: [Third, Advised], annotate: [Singleton] })
@ClassImport({ classes: [First], annotate: [Introspected] })
export class Application {
}

@Singleton
export class Reader {
    constructor(private readonly advised: Advised) {
    }

    read(name: string): string {
        return this.advised.constrained(name);
    }
}
'''.replace("PACKAGE", PACKAGE))
        Class<?> third = context.classLoader.loadClass(PACKAGE + ".Third")

        expect: "that it is annotated with what the import says"
        context.getBean(third).is(context.getBean(third))
        getBean(context, "app.Reader").read("read") == "read"

        and: "and visited, as a class with constraints is"
        getBeanDefinition(context, PACKAGE + ".Advised").getRequiredMethod("constrained", String).hasAnnotation("io.micronaut.validation.Validated")
        context.classLoader.loadClass('app.$' + PACKAGE.replace(".", "_") + '_First$Introspection') != null

        cleanup:
        context.close()
    }
}
