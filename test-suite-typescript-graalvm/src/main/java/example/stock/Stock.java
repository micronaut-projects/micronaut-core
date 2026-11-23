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

import java.util.Optional;
import java.util.concurrent.CompletableFuture;

/**
 * A bean written in Java that a controller written in TypeScript is injected with and calls. Nothing in Java calls
 * these methods: a native image has them because the build of the TypeScript sources names them.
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

    /**
     * @param title The title of a book
     * @return Where its copies are, if there are any
     */
    public Optional<Shelf> find(String title) {
        return title.startsWith("D") ? Optional.of(shelf(title)) : Optional.empty();
    }

    /**
     * @param title The title of a book
     * @param pricing A function of TypeScript
     * @return What the function makes of the number of copies
     */
    public int price(String title, Pricing pricing) {
        return pricing.price(copies(title));
    }

    /**
     * @param tag An object TypeScript created
     * @return What it is labelled with
     */
    public String label(Tag tag) {
        return "tagged " + tag.name();
    }

    /**
     * @param title The title of a book
     * @return How many copies there are, later
     */
    public CompletableFuture<Integer> copiesLater(String title) {
        return CompletableFuture.supplyAsync(() -> copies(title));
    }

    /**
     * @param title The title of a book
     * @return Nothing
     */
    public String reserve(String title) {
        throw new IllegalStateException(title + " cannot be reserved");
    }
}
