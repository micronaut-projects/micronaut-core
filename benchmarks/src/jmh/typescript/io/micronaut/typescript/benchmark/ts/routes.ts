// The routes of HttpArena's baseline and JSON profiles in TypeScript: the same contract as JavaBenchmarkController,
// written as a TypeScript application writes it. The dataset is read by the Java bean once and copied into objects
// of TypeScript at the creation of each loop's object, so a request reads and allocates TypeScript objects only.
import { Requires } from "java:io.micronaut.context.annotation";
import { MediaType } from "java:io.micronaut.http";
import { Body, Controller, Get, PathVariable, Post, QueryValue } from "java:io.micronaut.http.annotation";
import { Serdeable } from "java:io.micronaut.serde.annotation";
import type { bytes, int, long } from "micronaut";
import { Dataset, FlatItems, FlatJsonBytes, FlatSerdeItems, ItemsResponse as JavaItemsResponse, PricedItem as JavaPricedItem } from "java:io.micronaut.typescript.benchmark";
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

// only in the context of JsonRouteBenchmark, among the benchmarks of this module
@Requires({ property: "spec.name", value: "JsonRouteBenchmark" })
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
        return new JavaItemsResponse(items, n);
    }

    // an experiment, not part of HttpArena: the response written as JSON by functions of the kind the build could
    // write for each data class, which know the properties, and handed to Java as one string
    @Get({ value: "/json-written/{count}", produces: MediaType.APPLICATION_JSON })
    jsonWritten(@PathVariable count: string, @QueryValue({ value: "m", defaultValue: "1" }) m: string): string {
        return writeItemsResponse(this.json(count, m));
    }

    // an experiment: the objects of TypeScript as the route makes them, and one call into Java for each item with
    // its tags and its rating among the arguments, which is what a copy that crosses once for an object would do
    @Get({ value: "/json-flat/{count}", produces: MediaType.APPLICATION_JSON })
    jsonFlat(@PathVariable count: string, @QueryValue({ value: "m", defaultValue: "1" }) m: string): JavaItemsResponse {
        const list = this.json(count, m).items;
        const flat = new FlatItems(list.length);
        for (let k = 0; k < list.length; k++) {
            const item = list[k];
            const tags = item.tags;
            const rating = item.rating;
            flat.item3(item.id, item.name, item.category, item.price, item.quantity, item.active, tags[0], tags[1], tags[2],
                rating.score, rating.count, item.total);
        }
        return flat.done();
    }

    // an experiment: the response written as bytes into a buffer the loop keeps, with the names of the properties
    // as bytes that were made once, and handed to Java as bytes
    @Get({ value: "/json-bytes/{count}", produces: MediaType.APPLICATION_JSON })
    jsonBytes(@PathVariable count: string, @QueryValue({ value: "m", defaultValue: "1" }) m: string): bytes {
        const response = this.json(count, m);
        let p = put(0, K_ITEMS);
        const list = response.items;
        for (let k = 0; k < list.length; k++) {
            if (k > 0) {
                BUFFER[p++] = 44;
            }
            p = putPricedItem(p, list[k]);
        }
        p = put(p, K_COUNT);
        p = putInt(p, response.count);
        BUFFER[p++] = 125;
        return BUFFER.subarray(0, p) as unknown as bytes;
    }

    // an experiment: the same, with the parts collected in an array and joined once
    @Get({ value: "/json-joined/{count}", produces: MediaType.APPLICATION_JSON })
    jsonJoined(@PathVariable count: string, @QueryValue({ value: "m", defaultValue: "1" }) m: string): string {
        const parts: string[] = [];
        joinItemsResponse(this.json(count, m), parts);
        return parts.join("");
    }

    // an experiment: flat JS-to-Java transfer into columnar arrays + direct-to-Serde Serializer (zero intermediate DTOs)
    @Get({ value: "/json-flat-serde/{count}", produces: MediaType.APPLICATION_JSON })
    jsonFlatSerde(@PathVariable count: string, @QueryValue({ value: "m", defaultValue: "1" }) m: string): FlatSerdeItems {
        const list = this.json(count, m).items;
        const flat = new FlatSerdeItems(list.length);
        for (let k = 0; k < list.length; k++) {
            const item = list[k];
            const tags = item.tags;
            const rating = item.rating;
            flat.item(item.id, item.name, item.category, item.price, item.quantity, item.active,
                tags.length, tags[0] ?? "", tags[1] ?? "", tags[2] ?? "",
                rating.score, rating.count, item.total);
        }
        return flat;
    }

    // an experiment: flat JS-to-Java transfer writing UTF-8 JSON bytes directly in Java (zero DTOs, single pass)
    @Get({ value: "/json-flat-direct/{count}", produces: MediaType.APPLICATION_JSON })
    jsonFlatDirect(@PathVariable count: string, @QueryValue({ value: "m", defaultValue: "1" }) m: string): bytes {
        const list = this.json(count, m).items;
        const writer = new FlatJsonBytes(list.length);
        for (let k = 0; k < list.length; k++) {
            const item = list[k];
            const tags = item.tags;
            const rating = item.rating;
            writer.item(item.id, item.name, item.category, item.price, item.quantity, item.active,
                tags.length, tags[0] ?? "", tags[1] ?? "", tags[2] ?? "",
                rating.score, rating.count, item.total);
        }
        return writer.done();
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

// What a string needs before it is written between quotes: nothing, unless it has a quote, a backslash or a
// control character
const ESCAPED = /["\\\u0000-\u001f]/;

function writeString(value: string): string {
    return ESCAPED.test(value) ? JSON.stringify(value) : '"' + value + '"';
}

function writeRating(rating: Rating): string {
    return '{"score":' + rating.score + ',"count":' + rating.count + "}";
}

function writePricedItem(item: PricedItem): string {
    let tags = "[";
    const list = item.tags;
    for (let k = 0; k < list.length; k++) {
        tags += k === 0 ? writeString(list[k]) : "," + writeString(list[k]);
    }
    return '{"id":' + item.id + ',"name":' + writeString(item.name) + ',"category":' + writeString(item.category)
        + ',"price":' + item.price + ',"quantity":' + item.quantity + ',"active":' + item.active + ',"tags":' + tags
        + '],"rating":' + writeRating(item.rating) + ',"total":' + item.total + "}";
}

function writeItemsResponse(response: ItemsResponse): string {
    let items = "[";
    const list = response.items;
    for (let k = 0; k < list.length; k++) {
        items += k === 0 ? writePricedItem(list[k]) : "," + writePricedItem(list[k]);
    }
    return '{"items":' + items + '],"count":' + response.count + "}";
}

function joinPricedItem(item: PricedItem, parts: string[]): void {
    parts.push('{"id":', String(item.id), ',"name":', writeString(item.name), ',"category":', writeString(item.category),
        ',"price":', String(item.price), ',"quantity":', String(item.quantity), item.active ? ',"active":true,"tags":[' : ',"active":false,"tags":[');
    const list = item.tags;
    for (let k = 0; k < list.length; k++) {
        if (k > 0) {
            parts.push(",");
        }
        parts.push(writeString(list[k]));
    }
    parts.push('],"rating":{"score":', String(item.rating.score), ',"count":', String(item.rating.count), '},"total":', String(item.total), "}");
}

function joinItemsResponse(response: ItemsResponse, parts: string[]): void {
    parts.push('{"items":[');
    const list = response.items;
    for (let k = 0; k < list.length; k++) {
        if (k > 0) {
            parts.push(",");
        }
        joinPricedItem(list[k], parts);
    }
    parts.push('],"count":', String(response.count), "}");
}

// The bytes experiment. One buffer for the loop, which a response is written into from its start, and the bytes of
// what is the same in every response.
let BUFFER = new Uint8Array(1 << 16);
const ENCODER = new TextEncoder();
const K_ITEMS = ENCODER.encode('{"items":[');
const K_COUNT = ENCODER.encode('],"count":');
const K_ID = ENCODER.encode('{"id":');
const K_NAME = ENCODER.encode(',"name":');
const K_CATEGORY = ENCODER.encode(',"category":');
const K_PRICE = ENCODER.encode(',"price":');
const K_QUANTITY = ENCODER.encode(',"quantity":');
const K_ACTIVE_TRUE = ENCODER.encode(',"active":true,"tags":[');
const K_ACTIVE_FALSE = ENCODER.encode(',"active":false,"tags":[');
const K_RATING = ENCODER.encode('],"rating":{"score":');
const K_RATING_COUNT = ENCODER.encode(',"count":');
const K_TOTAL = ENCODER.encode('},"total":');

function room(p: number, more: number): void {
    if (p + more > BUFFER.length) {
        const larger = new Uint8Array(Math.max(BUFFER.length * 2, p + more));
        larger.set(BUFFER.subarray(0, p));
        BUFFER = larger;
    }
}

function put(p: number, bytes: Uint8Array): number {
    // a loop, and not BUFFER.set: the engine copies a typed array into another a byte at a time by a slow path
    const buffer = BUFFER;
    const n = bytes.length;
    for (let i = 0; i < n; i++) {
        buffer[p + i] = bytes[i];
    }
    return p + n;
}

// a whole number that a double holds exactly. A value that came from Java as a long is made a number of JavaScript
// first: the engine compares and divides a long by slow paths.
function putInt(p: number, value: number): number {
    const buffer = BUFFER;
    let v = +value;
    if (v < 0) {
        buffer[p++] = 45;
        v = -v;
    }
    if (v >= 2147483648) {
        return put(p, ENCODER.encode(String(v)));
    }
    let t = v | 0;
    if (t < 10) {
        buffer[p++] = 48 + t;
        return p;
    }
    const digits = t < 100 ? 2 : t < 1000 ? 3 : t < 10000 ? 4 : t < 100000 ? 5 : t < 1000000 ? 6 : t < 10000000 ? 7 : t < 100000000 ? 8 : t < 1000000000 ? 9 : 10;
    let q = p + digits;
    while (q > p) {
        const next = (t / 10) | 0;
        buffer[--q] = 48 + (t - next * 10);
        t = next;
    }
    return p + digits;
}

function putString(p: number, value: string): number {
    const n = value.length;
    room(p, n * 6 + 2);
    const buffer = BUFFER;
    buffer[p++] = 34;
    for (let i = 0; i < n; i++) {
        const c = value.charCodeAt(i);
        if (c >= 0x20 && c < 0x7f && c !== 34 && c !== 92) {
            buffer[p++] = c;
        } else {
            // anything else is written by the engine: escapes, and what is not ASCII
            return put(p - 1 - i, ENCODER.encode(JSON.stringify(value)));
        }
    }
    buffer[p++] = 34;
    return p;
}

function putPricedItem(p: number, item: PricedItem): number {
    room(p, 256);
    p = put(p, K_ID);
    p = putInt(p, item.id);
    p = put(p, K_NAME);
    p = putString(p, item.name);
    p = put(p, K_CATEGORY);
    p = putString(p, item.category);
    room(p, 256);
    p = put(p, K_PRICE);
    p = putInt(p, item.price);
    p = put(p, K_QUANTITY);
    p = putInt(p, item.quantity);
    p = put(p, item.active ? K_ACTIVE_TRUE : K_ACTIVE_FALSE);
    const tags = item.tags;
    for (let k = 0; k < tags.length; k++) {
        if (k > 0) {
            BUFFER[p++] = 44;
        }
        p = putString(p, tags[k]);
    }
    room(p, 128);
    p = put(p, K_RATING);
    p = putInt(p, item.rating.score);
    p = put(p, K_RATING_COUNT);
    p = putInt(p, item.rating.count);
    p = put(p, K_TOTAL);
    p = putInt(p, item.total);
    BUFFER[p++] = 125;
    return p;
}
