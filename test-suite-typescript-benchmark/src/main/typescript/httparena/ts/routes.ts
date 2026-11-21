// The routes of HttpArena's baseline and JSON profiles in TypeScript: the same contract as JavaBenchmarkController,
// written as a TypeScript application writes it. The dataset is read by the Java bean once and copied into objects
// of TypeScript at the creation of each loop's object, so a request reads and allocates TypeScript objects only.
import { Requires } from "java:io.micronaut.context.annotation";
import { MediaType } from "java:io.micronaut.http";
import { Body, Controller, Get, PathVariable, Post, QueryValue } from "java:io.micronaut.http.annotation";
import { Serdeable } from "java:io.micronaut.serde.annotation";
import type { bytes, int, JavaList, long } from "micronaut";
import { Dataset, ItemsResponse as JavaItemsResponse, PricedItem as JavaPricedItem } from "java:httparena";
import { ArrayList } from "java:java.util";

@Serdeable
export class Rating {
    constructor(readonly score: long, readonly count: long) {
    }
}

@Serdeable
export class PricedItem {
    constructor(
        readonly id: long,
        readonly name: string,
        readonly category: string,
        readonly price: long,
        readonly quantity: long,
        readonly active: boolean,
        readonly tags: string[],
        readonly rating: Rating,
        readonly total: long) {
    }
}

@Serdeable
export class ItemsResponse {
    constructor(readonly items: PricedItem[], readonly count: int) {
    }
}

interface Item {
    id: long;
    name: string;
    category: string;
    price: long;
    quantity: long;
    active: boolean;
    tags: string[];
    rating: Rating;
}

@Requires({ property: "bench.lang", value: "typescript" })
@Controller
export class TsBenchmarkController {
    private readonly items: Item[];
    private readonly javaItems: ReturnType<Dataset["items"]> extends Iterable<infer T> ? T[] : never;

    constructor(dataset: Dataset) {
        this.items = [];
        this.javaItems = [...dataset.items()];
        for (const item of dataset.items()) {
            const rating = item.rating();
            const tags: string[] = [];
            for (const tag of item.tags()) {
                tags.push(String(tag));
            }
            this.items.push({
                id: item.id(), name: String(item.name()), category: String(item.category()), price: item.price(),
                quantity: item.quantity(), active: item.active(), tags, rating: new Rating(rating.score(), rating.count())
            });
        }
    }

    @Get({ value: "/baseline11", produces: MediaType.TEXT_PLAIN })
    baselineGet(@QueryValue a: string | null, @QueryValue b: string | null): string {
        return String(parseLong(a, 0) + parseLong(b, 0));
    }

    @Post({ value: "/baseline11", consumes: MediaType.ALL, produces: MediaType.TEXT_PLAIN })
    baselinePost(@QueryValue a: string | null, @QueryValue b: string | null, @Body body: bytes | null): string {
        let sum = parseLong(a, 0) + parseLong(b, 0);
        if (body !== null && body.length > 0) {
            sum += parseBytes(body, 0);
        }
        return String(sum);
    }

    @Get({ value: "/json/{count}", produces: MediaType.APPLICATION_JSON })
    json(@PathVariable count: string, @QueryValue({ value: "m", defaultValue: "1" }) m: string): ItemsResponse {
        const source = this.items;
        const n = Math.max(0, Math.min(parseLong(count, 0), source.length));
        const multiplier = parseLong(m, 1);
        const items: PricedItem[] = new Array(n);
        for (let i = 0; i < n; i++) {
            const item = source[i];
            items[i] = new PricedItem(item.id, item.name, item.category, item.price, item.quantity, item.active,
                item.tags, item.rating, item.price * item.quantity * multiplier);
        }
        return new ItemsResponse(items, n);
    }

    // an experiment, not part of HttpArena: the same response serialized by JavaScript, handed to Java as a string
    @Get({ value: "/json-stringify/{count}", produces: MediaType.APPLICATION_JSON })
    jsonStringify(@PathVariable count: string, @QueryValue({ value: "m", defaultValue: "1" }) m: string): string {
        return JSON.stringify(this.json(count, m));
    }

    // an experiment, not part of HttpArena: the response built by JavaScript as the Java records, which serde writes
    // without a conversion
    @Get({ value: "/json-java/{count}", produces: MediaType.APPLICATION_JSON })
    jsonJava(@PathVariable count: string, @QueryValue({ value: "m", defaultValue: "1" }) m: string): JavaItemsResponse {
        const source = this.javaItems;
        const n = Math.max(0, Math.min(parseLong(count, 0), source.length));
        const multiplier = parseLong(m, 1);
        const items = new ArrayList<JavaPricedItem>(n);
        for (let i = 0; i < n; i++) {
            const item = source[i];
            items.add(new JavaPricedItem(item.id(), item.name(), item.category(), item.price(), item.quantity(), item.active(),
                item.tags(), item.rating(), item.price() * item.quantity() * multiplier));
        }
        // an ArrayList of Java is not the JavaList the declarations name (BL101)
        return new JavaItemsResponse(items as unknown as JavaList<JavaPricedItem>, n);
    }
}

// Long.parseLong of a trimmed value, or the fallback for anything that is not an integer
function parseLong(value: string | null, fallback: number): number {
    if (value === null) {
        return fallback;
    }
    const text = value.trim();
    return /^[+-]?\d+$/.test(text) ? Number(text) : fallback;
}

// the same for the bytes of a body, as Java reads them as a string of UTF-8
function parseBytes(body: bytes, fallback: number): number {
    let start = 0;
    let end = body.length;
    while (start < end && body[start] <= 32) {
        start++;
    }
    while (end > start && body[end - 1] <= 32) {
        end--;
    }
    let sign = 1;
    if (start < end && (body[start] === 45 || body[start] === 43)) {
        sign = body[start] === 45 ? -1 : 1;
        start++;
    }
    if (start === end) {
        return fallback;
    }
    let result = 0;
    for (let i = start; i < end; i++) {
        const digit = body[i] - 48;
        if (digit < 0 || digit > 9) {
            return fallback;
        }
        result = result * 10 + digit;
    }
    return sign * result;
}
