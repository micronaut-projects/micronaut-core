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
package io.micronaut.typescript.processing;

import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;

class EmittedJavaImportsTest {

    @Test
    void theNamesTheJavaScriptImportsAreKept() {
        String javaScript = """
            import { Controller, Get as Route } from "java:io.micronaut.http.annotation";
            import {
                HttpResponse,
                type MediaType
            } from 'java:io.micronaut.http';
            import { helper } from "./helper.js";
            export class Books {
            }
            """;
        assertEquals(Set.of("io.micronaut.http.annotation Controller", "io.micronaut.http.annotation Get", "io.micronaut.http HttpResponse"),
            TypeScriptBeanDefinitionProcessor.emittedJavaImports(javaScript));
    }

    @Test
    void aPackageReferredToOtherwiseKeepsEveryName() {
        String javaScript = """
            import * as inject from "java:jakarta.inject";
            export { Duration } from "java:java.time";
            import { Optional } from "java:java.util";
            """;
        assertEquals(Set.of("jakarta.inject *", "java.time *", "java.util Optional"),
            TypeScriptBeanDefinitionProcessor.emittedJavaImports(javaScript));
    }

    @Test
    void whatACommentOrAStringSaysIsNoImport() {
        String javaScript = """
            // import { Hidden } from "java:io.micronaut.hidden";
            /* export { Duration } from "java:java.time"; */
            const text = 'import { Quoted } from "java:io.micronaut.quoted"';
            const pattern = /from "java:io.micronaut.matched"/;
            const specifier = "java:io.micronaut.named";
            import { Optional } from "java:java.util";
            const later = await import("java:java.time");
            """;
        assertEquals(Set.of("java.util Optional", "java.time *"), TypeScriptBeanDefinitionProcessor.emittedJavaImports(javaScript));
    }

    @Test
    void aModuleThatImportsNothingFromJavaKeepsNothing() {
        assertEquals(Set.of(), TypeScriptBeanDefinitionProcessor.emittedJavaImports("export const answer = 42;\n"));
    }
}
