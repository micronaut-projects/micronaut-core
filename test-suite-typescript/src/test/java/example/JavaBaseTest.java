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
package example;

import org.junit.jupiter.api.BeforeEach;

/**
 * A Java class with a method JUnit calls, which a test written in TypeScript extends.
 */
public abstract class JavaBaseTest {

    protected String prepared = "not prepared";

    @BeforeEach
    void prepareInJava() {
        prepared = "prepared in Java";
    }

    protected String shout(String text) {
        return text.toUpperCase(java.util.Locale.ROOT) + " " + suffix();
    }

    protected abstract String suffix();
}
