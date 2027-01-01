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
package example;

import io.micronaut.runtime.server.EmbeddedServer;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Enumeration;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Spike V2: the client for the browser that the build writes from the controllers written in TypeScript, and a
 * script that calls the running application through it. Node stands in for a browser: it has the same
 * {@code fetch}, and runs the TypeScript of the client as it is.
 */
@MicronautTest
class BrowserClientTest {

    private static final String CLIENT = "META-INF/micronaut/http/browser-client.ts";

    // What a page would do: find a book, ask for one that is not there, read a shelf, and read text
    private static final String SCRIPT = """
        import { account, book, echo, hello, letters, ticker, configure, HttpError, type Book, type Shelf } from "./server.ts";

        configure({ baseUrl: process.argv[2] });

        const found: Book = await book.find("Dune");
        const shelf: Shelf = await book.shelf("classics");
        let missing = "found";
        try {
            await book.find("Ulysses");
        } catch (e) {
            missing = e instanceof HttpError ? `${e.status} ${JSON.parse(e.body).message}` : String(e);
        }
        const greeting: string = await hello.hello("Sam & Ada");

        console.log(JSON.stringify({ found, titles: shelf.books.map((each) => each.title), shelf: shelf.name, missing, greeting }));

        // a token that has expired: the server answers 401, the client is asked, renews it, and the call is sent again
        let token = "expired";
        let asked = 0;
        configure({
            headers: () => ({ Authorization: `Bearer ${token}` }),
            unauthorized: () => {
                asked++;
                token = "renewed";
                return true;
            }
        });
        const name = await account.name();
        // and where nothing can be done about it, the call fails with the status
        configure({ headers: {}, unauthorized: () => false });
        let refused = 0;
        try {
            await account.name();
        } catch (e) {
            refused = e instanceof HttpError ? e.status : -1;
        }
        // a property that JSON names otherwise than the class does: the client declares it by the name of JSON
        const profile = await account.profile();
        console.log(JSON.stringify({ name, asked, refused, displayName: profile.display_name, profile }));

        // server-sent events: read to the end, read as objects with a name and an id, and left after two
        const words: string[] = [];
        for await (const event of ticker.words("a stream of words")) {
            words.push(event.data);
        }
        const arrivals: string[] = [];
        for await (const event of ticker.arrivals()) {
            arrivals.push(`${event.event} ${event.id}: ${event.data.title} (${event.data.pages})`);
        }
        const ticks: string[] = [];
        for await (const event of ticker.forever()) {
            ticks.push(event.data);
            if (ticks.length === 2) {
                break;
            }
        }
        console.log(JSON.stringify({ words, arrivals, ticks }));

        // a form, a form with a file, text and bytes as bodies, bytes as a result, and a stream of JSON
        const form = await letters.form("ab", 2);
        const upload = await letters.upload("Dune", new File(["sand"], "cover.txt", { type: "text/plain" }));
        const shout = await letters.shout("a \\"quiet\\" word");
        const reversed = new TextDecoder().decode(await (await letters.reverse(new Blob(["abc"]))).arrayBuffer());
        const books: string[] = [];
        for await (const each of letters.books()) {
            books.push(`${each.title} ${each.pages}`);
        }
        // what one call asks for: a header, an end, a limit of time, and where a stream goes on
        configure({ headers: { "X-Trace": "client" } });
        const traced = [await letters.traced(), await letters.traced({ headers: { "X-Trace": "call" } })];
        const stop = new AbortController();
        setTimeout(() => stop.abort(), 50);
        const failed = async (call: Promise<string>) => call.then(() => "answered", (e) => e.name);
        const ended = [await failed(letters.slow({ signal: stop.signal })), await failed(letters.slow({ timeout: 50 }))];
        configure({ timeout: 50 });
        ended.push(await failed(letters.slow()));
        const numbered: string[] = [];
        for await (const event of letters.numbered({ lastEventId: "1" })) {
            numbered.push(`${event.id} ${event.data}`);
        }
        // a WebSocket: what is sent before it is open waits, and leaving the loop closes it
        const socket = echo.connect("ada & sam");
        await socket.send("one");
        await socket.send("two");
        const echoed: (string | Blob)[] = [];
        for await (const message of socket.messages()) {
            echoed.push(message);
            if (echoed.length === 2) {
                break;
            }
        }
        console.log(JSON.stringify({ echoed, form, upload, shout, reversed, books, traced, ended, numbered }));
        """;

    private final EmbeddedServer server;

    BrowserClientTest(EmbeddedServer server) {
        this.server = server;
    }

    @Test
    void theClientOfTheTypeScriptControllersIsWritten() throws IOException {
        String client = client();

        // a data class and an interface of the server are interfaces of their properties, without the methods
        assertTrue(client.contains("export interface Book {\n    title: string;\n    pages: number;\n}"), client);
        assertTrue(client.contains("export interface Shelf {\n    name: string;\n    books: Book[];\n}"), client);
        // a route of a controller written in TypeScript, with the path of its controller
        assertTrue(client.contains("    find(title: string, options?: CallOptions): Promise<Book> {"), client);
        assertTrue(client.contains("request(\"GET\", `/books/shelves/${encodeURIComponent(String(name))}`"), client);
        // the handler of an error is no route
        assertTrue(!client.contains("notFound("), client);
        // an enum is the values its members have in TypeScript, which is what JSON and a URL say
        assertTrue(client.contains("export interface Shirt {\n    fit: Fit;\n    grade: Grade;\n}"), client);
        assertTrue(client.contains("export type Fit = \"slim\" | \"loose-fit\";") && client.contains("export type Grade = 1 | 2;"), client);
        assertTrue(client.contains("    find(fit: Fit, grade: Grade, options?: CallOptions): Promise<Shirt> {"), client);
        assertTrue(!client.contains("interface Fit"), client);
        // and a union of string literals is that union again
        assertTrue(client.contains("    longer(cut: Cut, options?: CallOptions): Promise<Cut[]> {"), client);
    }

    @Test
    void aScriptCallsTheApplicationThroughTheClient(@TempDir Path directory) throws Exception {
        Assumptions.assumeTrue(hasNode(), "Node is not installed");
        Files.writeString(directory.resolve("server.ts"), client());
        Files.writeString(directory.resolve("call.ts"), SCRIPT);

        Process process = new ProcessBuilder("node", "call.ts", server.getURL().toString())
            .directory(directory.toFile())
            .redirectErrorStream(true)
            .start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8).strip();
        assertTrue(process.waitFor(60, TimeUnit.SECONDS), "Node did not end");

        String[] lines = output.split("\n");
        assertTrue(lines.length >= 4, output);
        assertEquals("{\"found\":{\"title\":\"Dune\",\"pages\":412},\"titles\":[\"Dune\",\"Emma\"],\"shelf\":\"classics\","
            + "\"missing\":\"404 no book called Ulysses\",\"greeting\":\"Hello Sam & Ada from TypeScript\"}", lines[lines.length - 4], output);
        // a header that changes between requests, and a request sent again after a 401 the page could answer
        assertEquals("{\"name\":\"Sam\",\"asked\":1,\"refused\":401,\"displayName\":\"Sam of Arrakis\","
            + "\"profile\":{\"display_name\":\"Sam of Arrakis\",\"visits\":3,\"first_name\":\"Sam\"}}", lines[lines.length - 3], output);
        // events arrive one by one, an object in an event is read as JSON, and leaving the loop ends an endless stream
        assertEquals("{\"words\":[\"a\",\"stream\",\"of\",\"words\"],\"arrivals\":[\"arrived Dune: Dune (412)\",\"arrived Emma: Emma (474)\"],"
            + "\"ticks\":[\"tick 1\",\"tick 2\"]}", lines[lines.length - 2], output);
        assertEquals("{\"echoed\":[\"ada & sam: one\",\"ada & sam: two\"],\"form\":\"abab\",\"upload\":\"Dune: cover.txt sand\",\"shout\":\"A \\\"QUIET\\\" WORD\",\"reversed\":\"cba\","
            + "\"books\":[\"Dune {1} 412\",\"\\\"Emma\\\" [2] 474\"],\"traced\":[\"client\",\"call\"],"
            + "\"ended\":[\"AbortError\",\"TimeoutError\",\"TimeoutError\"],\"numbered\":[\"2 letter 2\",\"3 letter 3\"]}", lines[lines.length - 1], output);
    }

    // The client of the application's own controllers: the one written beside the classes of the main sources
    private String client() throws IOException {
        Enumeration<URL> written = getClass().getClassLoader().getResources(CLIENT);
        while (written.hasMoreElements()) {
            URL candidate = written.nextElement();
            if (candidate.getPath().contains("/typescript/main/")) {
                try (InputStream stream = candidate.openStream()) {
                    return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
                }
            }
        }
        throw new IllegalStateException("The build wrote no client for the browser");
    }


    private static boolean hasNode() {
        try {
            return new ProcessBuilder("node", "--version").start().waitFor(30, TimeUnit.SECONDS);
        } catch (IOException | InterruptedException e) {
            return false;
        }
    }
}
