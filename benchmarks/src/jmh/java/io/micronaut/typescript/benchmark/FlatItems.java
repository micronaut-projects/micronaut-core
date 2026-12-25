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
package io.micronaut.typescript.benchmark;

import java.util.ArrayList;
import java.util.List;

/**
 * An experiment, not part of HttpArena: the response made by one call into Java for each item, with what the item
 * holds, its tags and its rating, among the arguments of the call. It measures what a copy would cost that crosses
 * from JavaScript once for an object and what it holds.
 */
public final class FlatItems {

    private final List<PricedItem> items;

    /**
     * @param size How many items there will be
     */
    public FlatItems(int size) {
        this.items = new ArrayList<>(size);
    }

    /**
     * Adds an item with three tags.
     *
     * @param id Its id
     * @param name Its name
     * @param category Its category
     * @param price Its price
     * @param quantity Its quantity
     * @param active Whether it is active
     * @param tag0 The first tag
     * @param tag1 The second tag
     * @param tag2 The third tag
     * @param score The score of its rating
     * @param count The count of its rating
     * @param total Its total
     */
    public void item3(long id, String name, String category, long price, long quantity, boolean active, String tag0, String tag1, String tag2,
                      long score, long count, long total) {
        List<String> tags = new ArrayList<>(3);
        tags.add(tag0);
        tags.add(tag1);
        tags.add(tag2);
        items.add(new PricedItem(id, name, category, price, quantity, active, tags, new Rating(score, count), total));
    }

    /**
     * @return The response
     */
    public ItemsResponse done() {
        return new ItemsResponse(items, items.size());
    }
}
