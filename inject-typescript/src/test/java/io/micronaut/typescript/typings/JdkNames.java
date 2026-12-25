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

import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

/**
 * A class of an API that names types of the JDK no source imports.
 */
public class JdkNames {

    /** A field of a type of the JDK. */
    public Duration timeout;

    /**
     * @return A stream, a type of the JDK
     */
    public Stream<String> names() {
        return Stream.empty();
    }

    /**
     * @param locales Types of the JDK inside a type argument
     */
    public void locales(List<Locale> locales) {
    }
}
