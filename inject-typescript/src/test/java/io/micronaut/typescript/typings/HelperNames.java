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
package io.micronaut.typescript.typings;

import java.util.List;

/**
 * A class with a nested type of the name of a helper type, as {@code ClassTypeDef.JavaClass} of sourcegen.
 */
public class HelperNames {

    /**
     * @return A list, which is the helper type JavaList
     */
    public List<String> names() {
        return List.of();
    }

    /**
     * A nested type of the name of the helper type.
     */
    public static class JavaList {
    }
}
