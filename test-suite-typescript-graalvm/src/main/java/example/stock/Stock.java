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

import jakarta.inject.Singleton;

/**
 * A bean written in Java that a controller written in TypeScript is injected with and calls.
 */
@Singleton
public class Stock {

    /**
     * @param title The title of a book
     * @return How many copies there are
     */
    public int copies(String title) {
        return title.length();
    }

    /**
     * @param title The title of a book
     * @return Where its copies are, an object TypeScript calls a method of
     */
    public Shelf shelf(String title) {
        return new Shelf(title.substring(0, 1), 3);
    }
}
