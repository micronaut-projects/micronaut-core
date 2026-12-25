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
import io.micronaut.typescript.annotation.processing.test.fixture.Recorder
import spock.lang.PendingFeature

/**
 * A mixin, as TypeScript writes one: a bean that extends the class a function returns.
 */
class ClassMixinSpec extends AbstractTypeScriptTypeElementSpec {

    private static String source(String field) {
        return """
import { Around, InterceptorBean } from "java:io.micronaut.aop";
import type { MethodInterceptor, MethodInvocationContext } from "java:io.micronaut.aop";
import { Inject, Singleton } from "java:jakarta.inject";
import type { Recorder } from "java:io.micronaut.typescript.annotation.processing.test.fixture";
import { annotation } from "micronaut";

export const Tx = annotation(Around);

@Singleton
@InterceptorBean(Tx)
export class TxInterceptor implements MethodInterceptor.Required<any, any> {
    intercept(context: MethodInvocationContext<any, any>): any {
        return `tx(\${context.proceed()})`;
    }
}

type Constructor<T> = abstract new (...args: any[]) => T;

export class Base {
    @Inject
    $field recorder!: Recorder;

    base(): string {
        return "base";
    }
}

function Stamped<T extends Constructor<Base>>(Extended: T) {
    abstract class StampedClass extends Extended {
        stamp(): string {
            return "stamped " + this.base();
        }
    }
    return StampedClass;
}

@Singleton
@Tx
export class Report extends Stamped(Base) {
    own(): string {
        return "own " + this.stamp();
    }

    injected(): string {
        return this.recorder === undefined ? "nothing" : "injected";
    }
}
"""
    }

    void "a bean runs the methods of the mixin it extends"() {
        given:
        ApplicationContext context = buildContext(source(""))

        expect:
        getBean(context, "app.Report").own() == "tx(own stamped base)"

        cleanup:
        context.close()
    }

    @PendingFeature(reason = "The class a function returns is no type of the model, so the Java type of a bean that extends it has no superclass, and nothing of what is inherited")
    void "the Java type of a bean has the methods and the injected fields of the mixin"() {
        given:
        ApplicationContext context = buildContext(source(""))
        context.registerSingleton(Recorder, new Recorder())
        def report = getBean(context, "app.Report")

        expect:
        report.injected() == "tx(injected)"
        report.stamp() == "tx(stamped base)"
        report.base() == "tx(base)"

        cleanup:
        context.close()
    }

    void "what keeps the compiler from writing a mixin is said"() {
        expect:
        buildErrors("app", source("protected")).any { it.contains("TS4094") && it.contains("recorder") }
    }
}
