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
package io.micronaut.typescript.annotation.processing.test.fixture;

import java.util.Arrays;
import java.util.Collection;
import java.util.List;

/**
 * A Java class for a class written in TypeScript to extend, whose methods with varargs have overloads that take as many
 * arguments as a call may give.
 */
public class Crate {

    /**
     * Something in a crate.
     *
     * @param title What it is called
     */
    public record Item(String title) {
    }

    public static Item item(String title) {
        return new Item(title);
    }

    public static List<Item> items(String... titles) {
        return Arrays.stream(titles).map(Item::new).toList();
    }

    public static String[] texts() {
        return new String[] {"x", "y", "z"};
    }

    public String add(Item... items) {
        return items.length + " by one: " + String.join(", ", Arrays.stream(items).map(Item::title).toList());
    }

    public String add(Collection<Item> items) {
        return items.size() + " together: " + String.join(", ", items.stream().map(Item::title).toList());
    }

    protected String label(String crate, int... numbers) {
        return crate + " numbers " + Arrays.toString(numbers);
    }

    protected String label(String crate, Item item) {
        return crate + " item " + item.title();
    }

    @SafeVarargs
    public final <T> T firstOf(List<T>... values) {
        return values[0].get(0);
    }

    public String firstOf(String value) {
        return "text " + value;
    }

    @SafeVarargs
    public final <T extends Item> T last(T... items) {
        return items[items.length - 1];
    }

    public Item last(Collection<Item> items) {
        return new Item(items.size() + " items");
    }

    public String pair(Object left, String right) {
        return "pair";
    }

    public String pair(String left, Object... others) {
        return "left and " + others.length;
    }

    public String count(long number) {
        return "long " + number;
    }

    public String count(int... numbers) {
        return "ints " + numbers.length;
    }

    /**
     * @param any Anything, which Java takes this overload for wherever it is one argument
     * @return What it was given
     */
    public String describe(Object any) {
        return "any " + any;
    }

    public String describe(Integer number) {
        return "number " + number;
    }

    public String describe(String... texts) {
        return texts.length + " texts";
    }
}
