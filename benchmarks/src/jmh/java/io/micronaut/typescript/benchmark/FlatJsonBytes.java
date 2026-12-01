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

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * Experiment: flat JS-to-Java transfer that writes UTF-8 JSON bytes directly in Java during each flat item call,
 * avoiding both intermediate DTO allocations and a second serialization pass.
 */
public final class FlatJsonBytes {

    private static final byte[] K_ITEMS = "{\"items\":[".getBytes(StandardCharsets.UTF_8);
    private static final byte[] K_ID = "{\"id\":".getBytes(StandardCharsets.UTF_8);
    private static final byte[] K_NAME = ",\"name\":".getBytes(StandardCharsets.UTF_8);
    private static final byte[] K_CATEGORY = ",\"category\":".getBytes(StandardCharsets.UTF_8);
    private static final byte[] K_PRICE = ",\"price\":".getBytes(StandardCharsets.UTF_8);
    private static final byte[] K_QUANTITY = ",\"quantity\":".getBytes(StandardCharsets.UTF_8);
    private static final byte[] K_ACTIVE_TRUE = ",\"active\":true,\"tags\":[".getBytes(StandardCharsets.UTF_8);
    private static final byte[] K_ACTIVE_FALSE = ",\"active\":false,\"tags\":[".getBytes(StandardCharsets.UTF_8);
    private static final byte[] K_RATING = "],\"rating\":{\"score\":".getBytes(StandardCharsets.UTF_8);
    private static final byte[] K_RATING_COUNT = ",\"count\":".getBytes(StandardCharsets.UTF_8);
    private static final byte[] K_TOTAL = "},\"total\":".getBytes(StandardCharsets.UTF_8);
    private static final byte[] K_COUNT = "],\"count\":".getBytes(StandardCharsets.UTF_8);

    private byte[] buffer;
    private int pos;
    private int count;

    /**
     * @param size Expected number of items
     */
    public FlatJsonBytes(int size) {
        this.buffer = new byte[Math.max(256, size * 220 + 64)];
        putBytes(K_ITEMS);
    }

    /**
     * Writes one item with up to three tags straight into the UTF-8 JSON byte buffer.
     *
     * @param id Item id
     * @param name Item name
     * @param category Item category
     * @param price Item price
     * @param quantity Item quantity
     * @param active Whether the item is active
     * @param tagCount Number of tags
     * @param tag0 First tag
     * @param tag1 Second tag
     * @param tag2 Third tag
     * @param score Rating score
     * @param ratingCount Rating count
     * @param total Computed total
     */
    public void item(long id, String name, String category, long price, long quantity, boolean active,
                     int tagCount, String tag0, String tag1, String tag2, long score, long ratingCount, long total) {
        if (count++ > 0) {
            ensure(1);
            buffer[pos++] = ',';
        }
        ensure(256);
        putBytesFast(K_ID);
        putLongFast(id);
        putBytesFast(K_NAME);
        putString(name);
        putBytesFast(K_CATEGORY);
        putString(category);
        ensure(256);
        putBytesFast(K_PRICE);
        putLongFast(price);
        putBytesFast(K_QUANTITY);
        putLongFast(quantity);
        putBytesFast(active ? K_ACTIVE_TRUE : K_ACTIVE_FALSE);
        if (tagCount > 0) {
            putString(tag0);
            if (tagCount > 1) {
                ensure(1);
                buffer[pos++] = ',';
                putString(tag1);
                if (tagCount > 2) {
                    ensure(1);
                    buffer[pos++] = ',';
                    putString(tag2);
                }
            }
        }
        ensure(128);
        putBytesFast(K_RATING);
        putLongFast(score);
        putBytesFast(K_RATING_COUNT);
        putLongFast(ratingCount);
        putBytesFast(K_TOTAL);
        putLongFast(total);
        buffer[pos++] = '}';
    }

    /**
     * @return The completed UTF-8 JSON payload
     */
    public byte[] done() {
        ensure(64);
        putBytesFast(K_COUNT);
        putLongFast(count);
        buffer[pos++] = '}';
        return Arrays.copyOf(buffer, pos);
    }

    private void ensure(int needed) {
        if (pos + needed > buffer.length) {
            buffer = Arrays.copyOf(buffer, Math.max(buffer.length * 2, pos + needed));
        }
    }

    private void putBytes(byte[] src) {
        ensure(src.length);
        putBytesFast(src);
    }

    private void putBytesFast(byte[] src) {
        System.arraycopy(src, 0, buffer, pos, src.length);
        pos += src.length;
    }

    private void putString(String value) {
        int len = value.length();
        ensure(len * 6 + 2);
        byte[] buf = buffer;
        int p = pos;
        buf[p++] = '"';
        for (int i = 0; i < len; i++) {
            char c = value.charAt(i);
            if (c >= 0x20 && c < 0x7f && c != '"' && c != '\\') {
                buf[p++] = (byte) c;
            } else {
                pos = p;
                putEscapedRest(value, i);
                return;
            }
        }
        buf[p++] = '"';
        pos = p;
    }

    private void putEscapedRest(String value, int from) {
        int len = value.length();
        for (int i = from; i < len; i++) {
            char c = value.charAt(i);
            if (c == '"') {
                buffer[pos++] = '\\';
                buffer[pos++] = '"';
            } else if (c == '\\') {
                buffer[pos++] = '\\';
                buffer[pos++] = '\\';
            } else if (c < 0x20) {
                byte[] esc = String.format("\\u%04x", (int) c).getBytes(StandardCharsets.US_ASCII);
                putBytesFast(esc);
            } else if (c < 0x7f) {
                buffer[pos++] = (byte) c;
            } else {
                byte[] utf8 = value.substring(i, i + 1).getBytes(StandardCharsets.UTF_8);
                putBytesFast(utf8);
            }
        }
        buffer[pos++] = '"';
    }

    private void putLongFast(long value) {
        byte[] buf = buffer;
        if (value == 0) {
            buf[pos++] = '0';
            return;
        }
        if (value < 0) {
            if (value == Long.MIN_VALUE) {
                putBytesFast("-9223372036854775808".getBytes(StandardCharsets.US_ASCII));
                return;
            }
            buf[pos++] = '-';
            value = -value;
        }
        int digits = longDigits(value);
        int q = pos + digits;
        pos = q;
        while (value >= 10) {
            long next = value / 10;
            buf[--q] = (byte) ('0' + (value - next * 10));
            value = next;
        }
        buf[--q] = (byte) ('0' + value);
    }

    private static int longDigits(long v) {
        long p = 10;
        for (int i = 1; i < 19; i++) {
            if (v < p) {
                return i;
            }
            p *= 10;
        }
        return 19;
    }
}
