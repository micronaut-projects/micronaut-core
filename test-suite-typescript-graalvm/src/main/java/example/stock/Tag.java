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
package example.stock;

/**
 * A Java class that TypeScript creates an object of, and reads a constant of.
 */
public final class Tag {

    /**
     * The tag of a book that has none.
     */
    public static final Tag NONE = new Tag("none");

    private final String name;

    /**
     * @param name The name of the tag
     */
    public Tag(String name) {
        this.name = name;
    }

    /**
     * @return The name of the tag
     */
    public String name() {
        return name;
    }
}
