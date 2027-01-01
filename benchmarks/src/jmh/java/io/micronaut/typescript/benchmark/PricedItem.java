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

import io.micronaut.serde.annotation.Serdeable;

import java.util.List;

/**
 * An item with its total, in the order of fields the JSON profile asks for.
 *
 * @param id The id
 * @param name The name
 * @param category The category
 * @param price The price
 * @param quantity The quantity
 * @param active Whether it is active
 * @param tags The tags
 * @param rating The rating
 * @param total The price times the quantity times the multiplier
 */
@Serdeable
public record PricedItem(long id, String name, String category, long price, long quantity, boolean active, List<String> tags, Rating rating, long total) {
}
