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

import io.micronaut.context.annotation.Requires;
import io.micronaut.http.MediaType;
import io.micronaut.http.annotation.Body;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Get;
import io.micronaut.http.annotation.PathVariable;
import io.micronaut.http.annotation.Post;
import io.micronaut.http.annotation.QueryValue;
import org.jspecify.annotations.Nullable;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * The routes of HttpArena's baseline and JSON profiles in Java, as the {@code micronaut-production} entry of HttpArena
 * writes them (MIT licence, github.com/MDA2AV/HttpArena).
 */
@Requires(property = "spec.name", value = JsonRouteBenchmark.SPEC_NAME)
@Requires(property = "bench.lang", value = "java")
@Controller
final class JavaBenchmarkController {

    private final Dataset dataset;

    JavaBenchmarkController(Dataset dataset) {
        this.dataset = dataset;
    }

    @Get(value = "/baseline11", produces = MediaType.TEXT_PLAIN)
    String baselineGet(@QueryValue @Nullable String a, @QueryValue @Nullable String b) {
        return Long.toString(parseLong(a, 0) + parseLong(b, 0));
    }

    @Post(value = "/baseline11", consumes = MediaType.ALL, produces = MediaType.TEXT_PLAIN)
    String baselinePost(@QueryValue @Nullable String a, @QueryValue @Nullable String b, @Body byte @Nullable [] body) {
        long sum = parseLong(a, 0) + parseLong(b, 0);
        if (body != null && body.length > 0) {
            sum += parseLong(new String(body, StandardCharsets.UTF_8), 0);
        }
        return Long.toString(sum);
    }

    @Get(value = "/json/{count}", produces = MediaType.APPLICATION_JSON)
    ItemsResponse json(@PathVariable String count, @QueryValue(value = "m", defaultValue = "1") String m) {
        List<Item> source = dataset.items();
        int n = (int) Math.max(0, Math.min(parseLong(count, 0), source.size()));
        long multiplier = parseLong(m, 1);
        List<PricedItem> items = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            Item item = source.get(i);
            items.add(new PricedItem(item.id(), item.name(), item.category(), item.price(), item.quantity(), item.active(),
                item.tags(), item.rating(), item.price() * item.quantity() * multiplier));
        }
        return new ItemsResponse(items, n);
    }

    private static long parseLong(@Nullable String value, long fallback) {
        if (value == null) {
            return fallback;
        }
        try {
            return Long.parseLong(value.trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }
}
