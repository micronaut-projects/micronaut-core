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

/**
 * A test written in TypeScript has its object on an event loop of the application it runs in, so the build refuses what
 * would have JUnit create the object earlier, or Micronaut Test replace the application under it.
 */
class TestLifecycleValidationSpec extends AbstractTypeScriptTypeElementSpec {

    private List<String> test(String annotation) {
        return buildErrors("app", """
import { Test, TestInstance } from "java:org.junit.jupiter.api";
import { ApplicationTest, RebuiltTest, SharedTest } from "java:io.micronaut.typescript.annotation.processing.test.fixture";

$annotation
export class FooTest {

    @Test()
    works(): void { }
}
""")
    }

    void "one object for all tests is refused, also by an annotation that carries the one that says so"() {
        expect:
        test(annotation).any { it.contains("cannot have one object for all its tests") }

        where:
        annotation << ['@TestInstance(TestInstance.Lifecycle.PER_CLASS)', '@SharedTest()']
    }

    void "a context that is built again before each test is refused, also by an annotation that carries the one that says so"() {
        expect:
        test(annotation).any { it.contains("cannot have its context built again") }

        where:
        annotation << ['@ApplicationTest({ rebuildContext: true })', '@RebuiltTest()']
    }

    void "a test with an object for each of its tests is not refused"() {
        expect:
        test(annotation) == []

        where:
        annotation << ['', '@ApplicationTest()', '@TestInstance(TestInstance.Lifecycle.PER_METHOD)', '@SharedTest()\n@TestInstance(TestInstance.Lifecycle.PER_METHOD)',
                       '@ApplicationTest()\n@RebuiltTest()']
    }

    void "the setting of an annotation of another library is about a context of its own"() {
        given:
        java('''
package lib;

@org.junit.jupiter.api.Tag("lib")
@java.lang.annotation.Retention(java.lang.annotation.RetentionPolicy.RUNTIME)
public @interface LibraryTest {
    boolean rebuildContext() default false;
}
''')

        expect:
        buildErrors("app", '''
import { Test } from "java:org.junit.jupiter.api";
import { LibraryTest } from "java:lib";

@LibraryTest({ rebuildContext: true })
export class FooTest {

    @Test()
    works(): void { }
}
''') == []
    }

    void "a method is no test for an annotation that JUnit does not call it for"() {
        expect: "so the class is no test, and what it asks JUnit for is not checked"
        buildErrors("app", '''
import { TaggedMethod, SharedTest } from "java:io.micronaut.typescript.annotation.processing.test.fixture";

@SharedTest()
export class Foo {

    @TaggedMethod()
    helps(): void { }
}
''') == []
    }
}
