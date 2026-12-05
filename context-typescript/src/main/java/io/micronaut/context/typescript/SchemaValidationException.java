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
package io.micronaut.context.typescript;

import io.micronaut.core.annotation.Experimental;

import java.io.Serializable;
import java.util.List;
import java.util.stream.Collectors;

/**
 * Thrown where a schema of TypeScript refuses what a parameter marked {@link Checked} was given. It is thrown on the
 * event loop before the method runs, to Java and to TypeScript alike.
 *
 * @since 5.4.0
 */
@Experimental
public final class SchemaValidationException extends RuntimeException {

    private final List<Issue> issues;

    /**
     * @param method The class and the method that was called, as {@code OrderController.add}
     * @param issues What the schema found
     */
    public SchemaValidationException(String method, List<Issue> issues) {
        super(method + ": " + issues.stream().map(Issue::toString).collect(Collectors.joining("; ")));
        this.issues = List.copyOf(issues);
    }

    /**
     * @return What the schema found, in the order it reported it
     */
    public List<Issue> getIssues() {
        return issues;
    }

    /**
     * One thing a schema found.
     *
     * @param path Where: the name of the parameter, then the path the schema gives within the value, as
     *     {@code draft.lines[0].sku}
     * @param message What the schema says of it
     */
    public record Issue(String path, String message) implements Serializable {

        @Override
        public String toString() {
            return path.isEmpty() ? message : path + ": " + message;
        }
    }
}
