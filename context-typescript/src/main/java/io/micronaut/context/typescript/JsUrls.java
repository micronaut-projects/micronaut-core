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
package io.micronaut.context.typescript;

import io.micronaut.core.annotation.Internal;

/**
 * {@code URL} and {@code URLSearchParams}, which GraalJS leaves to whoever embeds it. They follow the URL standard
 * for what an application meets: the special schemes and others, a reference resolved against a base, dot segments,
 * default ports, percent-encoding, an IPv4 address in any of the forms the standard reads, and parameters that change
 * the URL they belong to. A host of another script is made ASCII by {@link java.net.IDN}, whose mapping is that of
 * IDNA2003 and not quite that of the standard's.
 */
@Internal
final class JsUrls {

    /**
     * A function that defines the two classes on the global object where they are missing. It takes what makes a
     * host of another script ASCII. It needs {@code TextEncoder} and {@code TextDecoder}, which {@link JsWebApis}
     * defines first.
     */
    static final String SOURCE = """
        (function (toAscii) {
            // URL and URLSearchParams as the URL standard has them for the URLs an application meets: the special
            // schemes, a base a reference is resolved against, a host of another script through the host's IDNA,
            // an IPv4 address in any of the forms the standard reads, and parameters linked to their URL
            const makeUrls = (toAscii) => {
                const utf8 = new TextEncoder();
                const text = new TextDecoder();
                const wellFormed = (value) => String(value).replace(/[\\uD800-\\uDBFF](?![\\uDC00-\\uDFFF])|(?<![\\uD800-\\uDBFF])[\\uDC00-\\uDFFF]/g, "�");
                const hex = (byte) => "%" + (byte < 16 ? "0" : "") + byte.toString(16).toUpperCase();
                // percent-encodes the characters of a set, and every one that is not ASCII, as UTF-8
                const encode = (value, set) => {
                    let out = "";
                    for (const character of wellFormed(value)) {
                        const code = character.codePointAt(0);
                        if (code <= 0x1F || code > 0x7E || set.includes(character)) {
                            for (const byte of utf8.encode(character)) {
                                out += hex(byte);
                            }
                        } else {
                            out += character;
                        }
                    }
                    return out;
                };
                // reads %XX as a byte, and leaves a % that starts no such pair as it is
                const decodeBytes = (value) => {
                    const bytes = [];
                    for (let i = 0; i < value.length; i++) {
                        const character = value[i];
                        if (character === "%" && /^[0-9A-Fa-f]{2}$/.test(value.substr(i + 1, 2))) {
                            bytes.push(parseInt(value.substr(i + 1, 2), 16));
                            i += 2;
                        } else {
                            const code = value.codePointAt(i);
                            if (code > 0xFFFF) {
                                i++;
                            }
                            bytes.push(...utf8.encode(String.fromCodePoint(code)));
                        }
                    }
                    return text.decode(new Uint8Array(bytes));
                };
                const FRAGMENT = " \\"<>`";
                const QUERY = " \\"#<>";
                const SPECIAL_QUERY = QUERY + "'";
                const PATH = QUERY + "?^`{}";
                const USERINFO = PATH + "/:;=@[\\\\]|";
                const FORBIDDEN_HOST = /[\\u0000\\t\\n\\r #/:<>?@[\\\\\\]^|%]/;
                const SPECIAL = { "ftp:": "21", "file:": "", "http:": "80", "https:": "443", "ws:": "80", "wss:": "443" };
                const invalid = (input) => new TypeError("Invalid URL: " + input);

                const formEncode = (value) => encode(value, " !\\"#$%&'()+,/:;<=>?@[\\\\]^`{|}~").replace(/%20/g, "+");
                const formDecode = (value) => decodeBytes(value.replace(/\\+/g, " "));
                const parseForm = (query) => query.split("&").filter((pair) => pair.length > 0).map((pair) => {
                    const equals = pair.indexOf("=");
                    return equals < 0 ? [formDecode(pair), ""] : [formDecode(pair.slice(0, equals)), formDecode(pair.slice(equals + 1))];
                });

                let listOf;
                let link;
                class URLSearchParams {
                    #list = [];
                    #url = null;

                    static {
                        listOf = (params, list) => {
                            params.#list = list;
                        };
                        link = (params, url) => {
                            params.#url = url;
                        };
                    }

                    constructor(init = "") {
                        if (init instanceof URLSearchParams) {
                            this.#list = init.#list.map(([name, value]) => [name, value]);
                        } else if (typeof init === "object" && init !== null) {
                            if (typeof init[Symbol.iterator] === "function") {
                                for (const pair of init) {
                                    const entry = [...pair];
                                    if (entry.length !== 2) {
                                        throw new TypeError("Each pair of URLSearchParams has a name and a value");
                                    }
                                    this.#list.push([wellFormed(entry[0]), wellFormed(entry[1])]);
                                }
                            } else {
                                for (const name of Object.keys(init)) {
                                    this.#list.push([wellFormed(name), wellFormed(init[name])]);
                                }
                            }
                        } else {
                            const query = wellFormed(init);
                            this.#list = parseForm(query.startsWith("?") ? query.slice(1) : query);
                        }
                    }

                    #update() {
                        if (this.#url !== null) {
                            const serialized = this.toString();
                            // an empty list leaves no ? behind
                            this.#url.search = serialized;
                        }
                    }

                    get size() {
                        return this.#list.length;
                    }

                    append(name, value) {
                        this.#list.push([wellFormed(name), wellFormed(value)]);
                        this.#update();
                    }

                    delete(name, value) {
                        const key = wellFormed(name);
                        const only = value === undefined ? undefined : wellFormed(value);
                        this.#list = this.#list.filter(([n, v]) => n !== key || (only !== undefined && v !== only));
                        this.#update();
                    }

                    get(name) {
                        const key = wellFormed(name);
                        const found = this.#list.find(([n]) => n === key);
                        return found === undefined ? null : found[1];
                    }

                    getAll(name) {
                        const key = wellFormed(name);
                        return this.#list.filter(([n]) => n === key).map(([, v]) => v);
                    }

                    has(name, value) {
                        const key = wellFormed(name);
                        const only = value === undefined ? undefined : wellFormed(value);
                        return this.#list.some(([n, v]) => n === key && (only === undefined || v === only));
                    }

                    set(name, value) {
                        const key = wellFormed(name);
                        const index = this.#list.findIndex(([n]) => n === key);
                        if (index < 0) {
                            this.#list.push([key, wellFormed(value)]);
                        } else {
                            this.#list[index] = [key, wellFormed(value)];
                            this.#list = this.#list.filter(([n], i) => n !== key || i <= index);
                        }
                        this.#update();
                    }

                    sort() {
                        // by the code units of the names, keeping the order of equal ones
                        this.#list = this.#list.map((entry, index) => [entry, index])
                            .sort(([a, i], [b, j]) => (a[0] < b[0] ? -1 : a[0] > b[0] ? 1 : i - j))
                            .map(([entry]) => entry);
                        this.#update();
                    }

                    forEach(callback, thisArg) {
                        for (const [name, value] of this.#list) {
                            callback.call(thisArg, value, name, this);
                        }
                    }

                    *entries() {
                        for (const [name, value] of this.#list) {
                            yield [name, value];
                        }
                    }

                    *keys() {
                        for (const [name] of this.#list) {
                            yield name;
                        }
                    }

                    *values() {
                        for (const [, value] of this.#list) {
                            yield value;
                        }
                    }

                    [Symbol.iterator]() {
                        return this.entries();
                    }

                    toString() {
                        return this.#list.map(([name, value]) => formEncode(name) + "=" + formEncode(value)).join("&");
                    }

                    get [Symbol.toStringTag]() {
                        return "URLSearchParams";
                    }
                }

                // the path without its dot segments, as a list of segments
                const segments = (path, special) => {
                    const out = [];
                    const parts = path.split("/");
                    for (let i = 0; i < parts.length; i++) {
                        const part = parts[i];
                        const lower = part.toLowerCase();
                        const last = i === parts.length - 1;
                        if (lower === ".." || lower === ".%2e" || lower === "%2e." || lower === "%2e%2e") {
                            if (out.length > 0 && !(special === "file:" && out.length === 1 && /^[A-Za-z]:$/.test(out[0]))) {
                                out.pop();
                            }
                            if (last) {
                                out.push("");
                            }
                        } else if (lower === "." || lower === "%2e") {
                            if (last) {
                                out.push("");
                            }
                        } else {
                            out.push(part);
                        }
                    }
                    return out;
                };

                const parseHost = (host, special, input) => {
                    if (host.startsWith("[")) {
                        if (!host.endsWith("]") || !/^\\[[0-9A-Fa-f:.]+]$/.test(host)) {
                            throw invalid(input);
                        }
                        return host.toLowerCase();
                    }
                    if (!special) {
                        if (/[\\u0000\\t\\n\\r #/:<>?@[\\\\\\]^|]/.test(host)) {
                            throw invalid(input);
                        }
                        return encode(host, "");
                    }
                    let name = decodeBytes(host);
                    if (/[^\\u0000-\\u007F]/.test(name)) {
                        try {
                            name = toAscii(name);
                        } catch (e) {
                            throw invalid(input);
                        }
                    }
                    name = name.toLowerCase();
                    if (name === "" || FORBIDDEN_HOST.test(name)) {
                        throw invalid(input);
                    }
                    return ipv4(name, input);
                };

                // a host whose last label is a number is an IPv4 address, each part decimal, octal or hexadecimal
                const number = (part) => /^0[xX][0-9A-Fa-f]*$/.test(part) ? (part.length === 2 ? 0 : parseInt(part.slice(2), 16))
                    : /^0[0-9]/.test(part) ? (/^0[0-7]+$/.test(part) ? parseInt(part.slice(1), 8) : NaN) : /^[0-9]+$/.test(part) ? Number(part) : NaN;
                const ipv4 = (name, input) => {
                    const parts = name.split(".");
                    if (parts.length > 1 && parts[parts.length - 1] === "") {
                        parts.pop();
                    }
                    const last = parts[parts.length - 1];
                    if (!/^(0[xX][0-9A-Fa-f]*|[0-9]+)$/.test(last)) {
                        return name;
                    }
                    const numbers = parts.map(number);
                    if (parts.length > 4 || numbers.some(Number.isNaN) || numbers.slice(0, -1).some((value) => value > 255)
                        || numbers[numbers.length - 1] >= 256 ** (5 - numbers.length)) {
                        throw invalid(input);
                    }
                    let address = numbers[numbers.length - 1];
                    numbers.slice(0, -1).forEach((value, i) => {
                        address += value * 256 ** (3 - i);
                    });
                    return [24, 16, 8, 0].map((shift) => Math.floor(address / 2 ** shift) % 256).join(".");
                };

                // the parts of an absolute URL, or of a reference resolved against the parts of its base
                const parse = (input, base) => {
                    let rest = String(input).replace(/^[\\u0000- ]+|[\\u0000- ]+$/g, "").replace(/[\\t\\n\\r]/g, "");
                    const url = { protocol: "", username: "", password: "", hostname: null, port: "", path: [], opaque: null, query: null, fragment: null };
                    const hash = rest.indexOf("#");
                    if (hash >= 0) {
                        url.fragment = encode(rest.slice(hash + 1), FRAGMENT);
                        rest = rest.slice(0, hash);
                    }
                    const scheme = /^([A-Za-z][A-Za-z0-9+.-]*):/.exec(rest);
                    if (scheme) {
                        url.protocol = scheme[1].toLowerCase() + ":";
                        rest = rest.slice(scheme[0].length);
                    } else if (base === undefined) {
                        throw invalid(input);
                    } else {
                        url.protocol = base.protocol;
                    }
                    const special = Object.hasOwn(SPECIAL, url.protocol);
                    const question = rest.indexOf("?");
                    let query = null;
                    if (question >= 0) {
                        query = rest.slice(question + 1);
                        rest = rest.slice(0, question);
                    }
                    if (special) {
                        rest = rest.replace(/\\\\/g, "/");
                    }
                    const relative = !scheme || (special && base !== undefined && base.protocol === url.protocol && !rest.startsWith("/"));
                    if (relative) {
                        if (base === undefined || base.opaque !== null) {
                            if (base !== undefined && base.opaque !== null && rest === "" && query === null && !scheme) {
                                // a fragment, or nothing, against a URL with an opaque path
                                Object.assign(url, { opaque: base.opaque, query: base.query });
                                return url;
                            }
                            throw invalid(input);
                        }
                        if (rest.startsWith("//")) {
                            return authority(url, rest.slice(2), query, special, input);
                        }
                        Object.assign(url, { username: base.username, password: base.password, hostname: base.hostname, port: base.port });
                        if (rest === "") {
                            url.path = base.path.slice();
                            url.query = query === null ? base.query : encode(query, special ? SPECIAL_QUERY : QUERY);
                            return url;
                        }
                        const merged = rest.startsWith("/") ? rest : "/" + base.path.slice(0, -1).concat([""]).join("/") + rest;
                        url.path = segments(merged.slice(1), special ? url.protocol : null).map((segment) => encode(segment, PATH));
                        url.query = query === null ? null : encode(query, special ? SPECIAL_QUERY : QUERY);
                        return url;
                    }
                    if (special && url.protocol !== "file:") {
                        return authority(url, rest.replace(/^\\/*/, ""), query, special, input);
                    }
                    if (rest.startsWith("//")) {
                        return authority(url, rest.slice(2), query, special, input);
                    }
                    if (url.protocol === "file:") {
                        url.hostname = "";
                        url.path = segments(rest.replace(/^\\/*/, ""), url.protocol).map((segment) => encode(segment, PATH));
                    } else if (rest.startsWith("/")) {
                        url.path = segments(rest.slice(1), null).map((segment) => encode(segment, PATH));
                    } else {
                        url.opaque = encode(rest, "");
                    }
                    url.query = query === null ? null : encode(query, special ? SPECIAL_QUERY : QUERY);
                    return url;
                };

                const authority = (url, rest, query, special, input) => {
                    const slash = rest.indexOf("/");
                    let auth = slash < 0 ? rest : rest.slice(0, slash);
                    const path = slash < 0 ? "" : rest.slice(slash + 1);
                    const at = auth.lastIndexOf("@");
                    if (at >= 0) {
                        const userinfo = auth.slice(0, at);
                        const colon = userinfo.indexOf(":");
                        url.username = encode(colon < 0 ? userinfo : userinfo.slice(0, colon), USERINFO);
                        url.password = colon < 0 ? "" : encode(userinfo.slice(colon + 1), USERINFO);
                        auth = auth.slice(at + 1);
                    }
                    const port = /:([^:\\]]*)$/.exec(auth);
                    let host = port ? auth.slice(0, port.index) : auth;
                    if (port && port[1] !== "") {
                        if (!/^[0-9]+$/.test(port[1]) || Number(port[1]) > 65535) {
                            throw invalid(input);
                        }
                        const number = String(Number(port[1]));
                        url.port = special && SPECIAL[url.protocol] === number ? "" : number;
                    }
                    if (host === "" && (special && url.protocol !== "file:" || url.username !== "" || url.password !== "" || url.port !== "")) {
                        throw invalid(input);
                    }
                    url.hostname = host === "" ? "" : parseHost(host, special, input);
                    if (url.protocol === "file:" && url.hostname === "localhost") {
                        url.hostname = "";
                    }
                    url.path = path === "" && !special && slash < 0 ? [] : segments(path, special ? url.protocol : null).map((segment) => encode(segment, PATH));
                    url.query = query === null ? null : encode(query, special ? SPECIAL_QUERY : QUERY);
                    return url;
                };

                const pathname = (url) => url.opaque !== null ? url.opaque
                    : (url.hostname === null && url.path.length > 1 && url.path[0] === "" ? "/." : "") + (url.path.length === 0 && url.hostname !== null && !Object.hasOwn(SPECIAL, url.protocol) ? "" : "/" + url.path.join("/"));

                const serialize = (url, fragment = true) => {
                    let out = url.protocol;
                    if (url.hostname !== null) {
                        out += "//";
                        if (url.username !== "" || url.password !== "") {
                            out += url.username + (url.password !== "" ? ":" + url.password : "") + "@";
                        }
                        out += url.hostname + (url.port !== "" ? ":" + url.port : "");
                    }
                    out += pathname(url);
                    if (url.query !== null) {
                        out += "?" + url.query;
                    }
                    if (fragment && url.fragment !== null) {
                        out += "#" + url.fragment;
                    }
                    return out;
                };

                class URL {
                    #url;
                    #params = null;

                    constructor(input, base) {
                        const parsedBase = base === undefined ? undefined : parse(String(base));
                        this.#url = parse(String(input), parsedBase);
                    }

                    static canParse(input, base) {
                        try {
                            new URL(input, base);
                            return true;
                        } catch (e) {
                            return false;
                        }
                    }

                    static parse(input, base) {
                        try {
                            return new URL(input, base);
                        } catch (e) {
                            return null;
                        }
                    }

                    #refresh() {
                        if (this.#params !== null) {
                            listOf(this.#params, this.#url.query === null ? [] : parseForm(this.#url.query));
                        }
                    }

                    get href() {
                        return serialize(this.#url);
                    }

                    set href(value) {
                        this.#url = parse(String(value));
                        this.#refresh();
                    }

                    get origin() {
                        const url = this.#url;
                        if (url.protocol === "blob:" && url.opaque !== null) {
                            // the origin of the URL a blob URL names, where that has one
                            const inner = URL.parse(url.opaque);
                            return inner !== null && (inner.protocol === "http:" || inner.protocol === "https:") ? inner.origin : "null";
                        }
                        return Object.hasOwn(SPECIAL, url.protocol) && url.protocol !== "file:"
                            ? url.protocol + "//" + url.hostname + (url.port !== "" ? ":" + url.port : "") : "null";
                    }

                    get protocol() {
                        return this.#url.protocol;
                    }

                    set protocol(value) {
                        const scheme = /^([A-Za-z][A-Za-z0-9+.-]*)/.exec(String(value));
                        if (scheme) {
                            const protocol = scheme[1].toLowerCase() + ":";
                            if (Object.hasOwn(SPECIAL, protocol) === Object.hasOwn(SPECIAL, this.#url.protocol) && protocol !== "file:" && this.#url.protocol !== "file:") {
                                this.#url.protocol = protocol;
                                if (SPECIAL[protocol] === this.#url.port) {
                                    this.#url.port = "";
                                }
                            }
                        }
                    }

                    get username() {
                        return this.#url.username;
                    }

                    set username(value) {
                        if (this.#url.hostname !== null && this.#url.hostname !== "") {
                            this.#url.username = encode(value, USERINFO);
                        }
                    }

                    get password() {
                        return this.#url.password;
                    }

                    set password(value) {
                        if (this.#url.hostname !== null && this.#url.hostname !== "") {
                            this.#url.password = encode(value, USERINFO);
                        }
                    }

                    get host() {
                        const url = this.#url;
                        return url.hostname === null ? "" : url.hostname + (url.port !== "" ? ":" + url.port : "");
                    }

                    set host(value) {
                        if (this.#url.opaque === null) {
                            try {
                                const parsed = parse(this.#url.protocol + "//" + String(value));
                                Object.assign(this.#url, { hostname: parsed.hostname, port: parsed.port });
                            } catch (e) {
                                // an invalid host leaves the URL as it was
                            }
                        }
                    }

                    get hostname() {
                        return this.#url.hostname === null ? "" : this.#url.hostname;
                    }

                    set hostname(value) {
                        if (this.#url.opaque === null) {
                            try {
                                this.#url.hostname = parse(this.#url.protocol + "//" + String(value).replace(/:.*$/, "")).hostname;
                            } catch (e) {
                                // an invalid host leaves the URL as it was
                            }
                        }
                    }

                    get port() {
                        return this.#url.port;
                    }

                    set port(value) {
                        const digits = /^[0-9]*/.exec(String(value))[0];
                        if (this.#url.hostname !== null && this.#url.hostname !== "" && this.#url.protocol !== "file:" && (digits !== "" || String(value) === "")) {
                            if (digits === "") {
                                this.#url.port = "";
                            } else if (Number(digits) <= 65535) {
                                const number = String(Number(digits));
                                this.#url.port = SPECIAL[this.#url.protocol] === number ? "" : number;
                            }
                        }
                    }

                    get pathname() {
                        return pathname(this.#url);
                    }

                    set pathname(value) {
                        if (this.#url.opaque === null) {
                            const special = Object.hasOwn(SPECIAL, this.#url.protocol);
                            let path = String(value);
                            if (special) {
                                path = path.replace(/\\\\/g, "/");
                            }
                            this.#url.path = segments(path.replace(/^\\//, ""), special ? this.#url.protocol : null).map((segment) => encode(segment, PATH + "?#"));
                        }
                    }

                    get search() {
                        const query = this.#url.query;
                        return query === null || query === "" ? "" : "?" + query;
                    }

                    set search(value) {
                        const query = String(value);
                        const special = Object.hasOwn(SPECIAL, this.#url.protocol);
                        this.#url.query = query === "" ? null : encode(query.startsWith("?") ? query.slice(1) : query, special ? SPECIAL_QUERY : QUERY);
                        this.#refresh();
                    }

                    get searchParams() {
                        if (this.#params === null) {
                            this.#params = new URLSearchParams(this.#url.query === null ? "" : this.#url.query);
                            link(this.#params, this);
                        }
                        return this.#params;
                    }

                    get hash() {
                        const fragment = this.#url.fragment;
                        return fragment === null || fragment === "" ? "" : "#" + fragment;
                    }

                    set hash(value) {
                        const fragment = String(value);
                        this.#url.fragment = fragment === "" ? null : encode(fragment.startsWith("#") ? fragment.slice(1) : fragment, FRAGMENT);
                    }

                    toString() {
                        return this.href;
                    }

                    toJSON() {
                        return this.href;
                    }

                    get [Symbol.toStringTag]() {
                        return "URL";
                    }
                }
                return { URL, URLSearchParams };
            };
            if (typeof globalThis.URL === "undefined" || typeof globalThis.URLSearchParams === "undefined") {
                const urls = makeUrls(toAscii);
                if (typeof globalThis.URL === "undefined") {
                    globalThis.URL = urls.URL;
                }
                if (typeof globalThis.URLSearchParams === "undefined") {
                    globalThis.URLSearchParams = urls.URLSearchParams;
                }
            }
        })
        """;

    private JsUrls() {
    }
}
