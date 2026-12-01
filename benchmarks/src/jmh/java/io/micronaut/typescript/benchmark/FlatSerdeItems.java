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

import io.micronaut.core.type.Argument;
import io.micronaut.serde.Encoder;
import io.micronaut.serde.Serializer;
import io.micronaut.serde.annotation.Serdeable;
import jakarta.inject.Singleton;

import java.io.IOException;

/**
 * Experiment: flat JS-to-Java transfer into columnar primitive and String arrays paired with a direct-to-Serde
 * {@link Serializer}. Eliminates all intermediate {@link PricedItem}, {@link Rating}, and {@code ArrayList} DTO
 * allocations without incurring {@code ByteBuffer} interop or {@code strs.join}/{@code substring} overhead.
 */
@Serdeable.Serializable(using = FlatSerdeItems.FlatSerializer.class)
public final class FlatSerdeItems {

    private final long[] longs;
    private final String[] strings;
    private final int[] tagCounts;
    private final boolean[] active;
    private int count;

    /**
     * @param size Expected number of items
     */
    public FlatSerdeItems(int size) {
        this.longs = new long[size * 6];
        this.strings = new String[size * 5];
        this.tagCounts = new int[size];
        this.active = new boolean[size];
    }

    /**
     * Appends one item with up to three tags directly into columnar arrays.
     *
     * @param id Item id
     * @param name Item name
     * @param category Item category
     * @param price Item price
     * @param quantity Item quantity
     * @param isActive Whether the item is active
     * @param tagCount Number of tags
     * @param tag0 First tag
     * @param tag1 Second tag
     * @param tag2 Third tag
     * @param score Rating score
     * @param ratingCount Rating count
     * @param total Computed total
     */
    public void item(long id, String name, String category, long price, long quantity, boolean isActive,
                     int tagCount, String tag0, String tag1, String tag2, long score, long ratingCount, long total) {
        int i = count++;
        int l = i * 6;
        longs[l] = id;
        longs[l + 1] = price;
        longs[l + 2] = quantity;
        longs[l + 3] = score;
        longs[l + 4] = ratingCount;
        longs[l + 5] = total;
        int s = i * 5;
        strings[s] = name;
        strings[s + 1] = category;
        strings[s + 2] = tag0;
        strings[s + 3] = tag1;
        strings[s + 4] = tag2;
        tagCounts[i] = tagCount;
        active[i] = isActive;
    }

    /**
     * Direct-to-Serde serializer streaming columnar arrays directly into {@link Encoder}.
     */
    @Singleton
    public static final class FlatSerializer implements Serializer<FlatSerdeItems> {

        private static final Argument<Object> OBJECT = Argument.OBJECT_ARGUMENT;

        @Override
        public void serialize(Encoder encoder, EncoderContext context, Argument<? extends FlatSerdeItems> type, FlatSerdeItems value) throws IOException {
            long[] longs = value.longs;
            String[] strings = value.strings;
            int[] tagCounts = value.tagCounts;
            boolean[] active = value.active;
            int count = value.count;
            try (Encoder root = encoder.encodeObject(type)) {
                root.encodeKey("items");
                try (Encoder items = root.encodeArray(OBJECT)) {
                    for (int i = 0, l = 0, s = 0; i < count; i++, l += 6, s += 5) {
                        try (Encoder item = items.encodeObject(OBJECT)) {
                            item.encodeKey("id");
                            item.encodeLong(longs[l]);
                            item.encodeKey("name");
                            item.encodeString(strings[s]);
                            item.encodeKey("category");
                            item.encodeString(strings[s + 1]);
                            item.encodeKey("price");
                            item.encodeLong(longs[l + 1]);
                            item.encodeKey("quantity");
                            item.encodeLong(longs[l + 2]);
                            item.encodeKey("active");
                            item.encodeBoolean(active[i]);
                            item.encodeKey("tags");
                            int tn = tagCounts[i];
                            try (Encoder tags = item.encodeArray(OBJECT)) {
                                if (tn > 0) {
                                    tags.encodeString(strings[s + 2]);
                                    if (tn > 1) {
                                        tags.encodeString(strings[s + 3]);
                                        if (tn > 2) {
                                            tags.encodeString(strings[s + 4]);
                                        }
                                    }
                                }
                            }
                            item.encodeKey("rating");
                            try (Encoder rating = item.encodeObject(OBJECT)) {
                                rating.encodeKey("score");
                                rating.encodeLong(longs[l + 3]);
                                rating.encodeKey("count");
                                rating.encodeLong(longs[l + 4]);
                            }
                            item.encodeKey("total");
                            item.encodeLong(longs[l + 5]);
                        }
                    }
                }
                root.encodeKey("count");
                root.encodeInt(count);
            }
        }
    }
}
