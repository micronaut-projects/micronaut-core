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
package io.micronaut.python.annotation.processing.test.collections;

import java.util.ArrayList;
import java.util.List;

/**
 * A Java list of lists Python reads from Java and hands back: it comes back as the same list.
 */
public final class RowsRegistry {

    private static final List<List<String>> ROWS = new ArrayList<>();

    private RowsRegistry() {
    }

    /**
     * @return The rows, which Python receives as the Java list itself
     */
    public static List<List<String>> rows() {
        return ROWS;
    }

    /**
     * @param rows The rows handed back by Python
     * @return Whether they are the registry's own list
     */
    public static String describe(List<List<String>> rows) {
        return rows == ROWS ? "same" : "copy";
    }
}
