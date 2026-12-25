import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { EmbeddedServer } from "java:io.micronaut.runtime.server";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { Timeout } from "java:org.junit.jupiter.api";

// What TypeScript fetches is sent by the HTTP client of Micronaut.
@MicronautTest
@Timeout(60)
export class FetchTest {
    private readonly base: string;

    constructor(private readonly server: EmbeddedServer) {
        this.base = server.getURL().toString();
    }

    @Test
    async readsJsonAndText(): Promise<void> {
        const response = await fetch(`${this.base}/books/Dune`);
        Assertions.assertTrue(response.ok && response.status === 200);
        Assertions.assertEquals(`${this.base}/books/Dune`, response.url);
        Assertions.assertTrue((response.headers.get("content-type") ?? "").startsWith("application/json"));
        const copy = response.clone();
        Assertions.assertEquals("Dune", (await response.json() as { title: string }).title);
        Assertions.assertTrue((await copy.text()).includes("412"));
        Assertions.assertTrue(response.bodyUsed);
        const missing = await fetch(`${this.base}/books/Ulysses`);
        Assertions.assertTrue(!missing.ok && missing.status === 404);
        Assertions.assertTrue((await missing.text()).includes("no book called Ulysses"));
    }

    @Test
    async sendsBodiesOfEveryKind(): Promise<void> {
        const post = async (path: string, body: BodyInit, headers: HeadersInit = {}) => (await fetch(`${this.base}/letters${path}`, { method: "POST", body, headers })).text();
        Assertions.assertEquals("abab", await post("/form", new URLSearchParams({ name: "ab", times: "2" })));
        Assertions.assertEquals("LOUD", await post("/shout", "loud"));
        Assertions.assertEquals("cba", await post("/reverse", new Blob(["abc"], { type: "application/octet-stream" })));
        Assertions.assertEquals("fed", await post("/reverse", new TextEncoder().encode("def"), { "Content-Type": "application/octet-stream" }));
        Assertions.assertEquals("ihg", await post("/reverse", new ReadableStream({
            start(controller) {
                controller.enqueue(new TextEncoder().encode("gh"));
                controller.enqueue(new TextEncoder().encode("i"));
                controller.close();
            }
        }),
            { "Content-Type": "application/octet-stream" }));
        const form = new FormData();
        form.append("title", "Dune");
        form.append("cover", new File(["sand"], "cover.txt", { type: "text/plain" }));
        Assertions.assertEquals("Dune: cover.txt sand", await post("/upload", form));
    }

    @Test
    async sendsHeadersAndRequests(): Promise<void> {
        const request = new Request(`${this.base}/letters/traced`, { headers: { "X-Trace": "request" } });
        Assertions.assertEquals("request", await (await fetch(request.clone())).text());
        Assertions.assertEquals("call", await (await fetch(request, { headers: { "X-Trace": "call" } })).text());
    }

    @Test
    async readsAStreamAsItArrives(): Promise<void> {
        const response = await fetch(`${this.base}/ticker/forever`, { headers: { Accept: "text/event-stream" } });
        const decoder = new TextDecoder();
        let received = "";
        for await (const part of response.body as unknown as AsyncIterable<Uint8Array>) {
            received += decoder.decode(part, { stream: true });
            if (received.includes("tick 3")) {
                // leaving the loop ends the request
                break;
            }
        }
        Assertions.assertTrue(received.includes("tick 1") && received.includes("tick 2"));
    }

    @Test
    async endsWhereItIsAborted(): Promise<void> {
        const failed = async (run: () => Promise<unknown>) => {
            try {
                await run();
                return "answered";
            } catch (e) {
                return (e as Error).name;
            }
        };
        const controller = new AbortController();
        setTimeout(() => controller.abort(), 50);
        Assertions.assertEquals("AbortError", await failed(() => fetch(`${this.base}/letters/slow`, { signal: controller.signal })));
        Assertions.assertEquals("TimeoutError", await failed(() => fetch(`${this.base}/letters/slow`, { signal: AbortSignal.timeout(50) })));
        Assertions.assertEquals("AbortError", await failed(() => fetch(`${this.base}/letters/slow`, { signal: AbortSignal.abort() })));
        Assertions.assertEquals("TypeError", await failed(() => fetch("http://localhost:1/nothing")));
        Assertions.assertEquals("TypeError", await failed(() => fetch("/relative")));
        Assertions.assertEquals("TypeError", await failed(() => fetch("ftp://example.com/file")));
        const reading = new AbortController();
        const response = await fetch(`${this.base}/ticker/forever`, { signal: reading.signal });
        setTimeout(() => reading.abort(), 50);
        Assertions.assertEquals("AbortError", await failed(() => response.text()));
    }
}
