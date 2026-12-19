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
package io.micronaut.retry.intercept

import io.micronaut.annotation.processing.test.AbstractTypeElementSpec
import spock.lang.Unroll

class TimeLimitVisitorSpec extends AbstractTypeElementSpec {

    @Unroll
    void "a method with a time limit that returns #type does not compile"() {
        when:
        buildBeanDefinition('test.Limited', """
package test;

import io.micronaut.retry.annotation.TimeLimit;
import jakarta.inject.Singleton;

@Singleton
class Limited {
    @TimeLimit("1s")
    $type answer() {
        $body
    }
}
""")

        then:
        RuntimeException e = thrown()
        e.message.contains("A method with a @TimeLimit returns a CompletionStage or a reactive type, or is a function that suspends")

        where:
        type   | body
        "void" | ""
        "int"  | "return 1;"
    }

    void "a method with an annotation that has a time limit and that returns nothing does not compile"() {
        when:
        buildBeanDefinition('test.Limited', """
package test;

import io.micronaut.retry.annotation.TimeLimit;
import jakarta.inject.Singleton;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;

@Singleton
class Limited {
    @Soon
    void answer() {
    }
}

@Retention(RetentionPolicy.RUNTIME)
@TimeLimit("1s")
@interface Soon {
}
""")

        then:
        RuntimeException e = thrown()
        e.message.contains("A method with a @TimeLimit returns a CompletionStage or a reactive type, or is a function that suspends")
    }

    void "the methods of a class with a time limit are checked when they are called"() {
        expect:
        buildBeanDefinition('test.Limited', """
package test;

import io.micronaut.retry.annotation.TimeLimit;
import jakarta.inject.Singleton;
import java.util.concurrent.CompletableFuture;

@Singleton
@TimeLimit("1s")
class Limited {
    CompletableFuture<String> answer() {
        prepare();
        return CompletableFuture.completedFuture("x");
    }

    private void prepare() {
    }

    static void reset() {
    }

    @jakarta.annotation.PostConstruct
    void start() {
    }
}
""") != null
    }

    @Unroll
    void "a method with a time limit that returns #type compiles"() {
        expect:
        buildBeanDefinition('test.Limited', """
package test;

import io.micronaut.retry.annotation.TimeLimit;
import jakarta.inject.Singleton;

@Singleton
class Limited {
    @TimeLimit("1s")
    $type answer() {
        return null;
    }
}
""") != null

        where:
        type << [
            "java.util.concurrent.CompletableFuture<String>",
            "java.util.concurrent.CompletionStage<Void>",
            "org.reactivestreams.Publisher<String>",
            // whether a type is a reactive one is known to the application: a call of the method says so
            "String"
        ]
    }
}
