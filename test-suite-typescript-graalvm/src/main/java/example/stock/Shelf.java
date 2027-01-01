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
 * Where the copies of a book are. TypeScript does not import the type: it is what a method of {@link Stock} returns.
 *
 * @param letter The letter of the shelf
 * @param row The row of the shelf
 */
public record Shelf(String letter, int row) {

    /**
     * @return The shelf in words
     */
    public String describe() {
        return "shelf " + letter + row;
    }
}
