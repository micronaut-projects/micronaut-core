// Every step was run on Node.js 26 too, whose result is fetch-steps.json, but for how a blob is cut into chunks and the order
// of the properties of what a reader reads.
export class Steps {
    async run() {
        const out = {};
        const step = async (name, run) => {
            try {
                out[name] = await run();
            } catch (e) {
                out[name] = "!" + e.name;
            }
        };
        const read = async (stream) => {
            const parts = [];
            for await (const part of stream) {
                parts.push(typeof part === "string" ? part : new TextDecoder().decode(part));
            }
            return parts;
        };
        await step("blob", async () => {
            const blob = new Blob(["a€", new Uint8Array([98, 99]), new Blob(["d"])], { type: "Text/Plain" });
            return [blob.size, blob.type, await blob.text(), await blob.slice(1, 4).text(), blob.slice(-1, undefined, "x/y").type,
                (await blob.arrayBuffer()).byteLength, await read(blob.stream()), String(blob)];
        });
        await step("file", async () => {
            const file = new File(["x"], "n.txt", { type: "a/b", lastModified: 5 });
            return [file.name, file.lastModified, file.type, file.size, file instanceof Blob, String(file)];
        });
        await step("no name", () => new File(["x"]));
        await step("form", async () => {
            const form = new FormData();
            form.append("a", 1);
            form.append("b", "two");
            form.append("a", "three");
            form.set("b", new Blob(["x"], { type: "t/p" }), "f.txt");
            form.append("c", new Blob(["y"]));
            form.delete("zz");
            return [form.get("a"), form.getAll("a"), form.has("c"), form.get("none"), form.get("b").name, form.get("c").name, [...form.keys()],
                form.get("b") instanceof File, String(form)];
        });
        await step("form file", () => new FormData().append("a", "text", "name"));
        await step("response", async () => {
            const response = new Response("héllo", { status: 201, statusText: "Made", headers: { "X-A": "1" } });
            const clone = response.clone();
            return [response.status, response.ok, response.statusText, response.headers.get("content-type"), response.type, response.url, response.redirected,
                response.bodyUsed, await response.text(), response.bodyUsed, await clone.text(), String(response)];
        });
        await step("read twice", async () => {
            const response = new Response("x");
            await response.text();
            return response.text();
        });
        await step("clone read", async () => {
            const response = new Response("x");
            await response.text();
            return response.clone();
        });
        await step("null body", async () => {
            const response = new Response();
            return [response.body, response.status, await response.text(), response.bodyUsed, response.headers.get("content-type")];
        });
        await step("json", async () => {
            const response = Response.json({ a: [1] }, { status: 400 });
            return [response.headers.get("content-type"), response.ok, await response.json()];
        });
        await step("bad json", () => new Response("{").json());
        await step("redirect", () => {
            const response = Response.redirect("https://a.b/c", 307);
            return [response.status, response.headers.get("location")];
        });
        await step("bad redirect", () => Response.redirect("https://a.b/c", 200));
        await step("error", () => [Response.error().type, Response.error().status]);
        await step("bad status", () => new Response("", { status: 99 }));
        await step("body of 204", () => new Response("x", { status: 204 }));
        await step("types", async () => [new Response(new URLSearchParams({ a: "1 2" })).headers.get("content-type"),
            new Response(new Blob(["x"], { type: "q/r" })).headers.get("content-type"), new Response(new Uint8Array(2)).headers.get("content-type"),
            new Response(new FormData()).headers.get("content-type").replace(/=.*/, "")]);
        await step("multipart", async () => {
            const form = new FormData();
            form.append("a\"b", "x\ny");
            form.append("f", new File(["data"], "n\".txt", { type: "t/p" }));
            const response = new Response(form);
            const boundary = response.headers.get("content-type").replace(/.*boundary=/, "");
            return (await response.text()).replaceAll(boundary, "B");
        });
        await step("form data", async () => [...await new Response(new URLSearchParams("a=1&b=2&a=3")).formData()]);
        await step("bytes", async () => [...await new Response(new Uint16Array([1, 2])).bytes()]);
        await step("bom", async () => (await new Response(new Uint8Array([0xef, 0xbb, 0xbf, 65])).text()).length);
        await step("stream body", async () => {
            const response = new Response(new ReadableStream({
                start(controller) {
                    controller.enqueue(new Uint8Array([97]));
                    controller.enqueue(new Uint8Array([98]));
                    controller.close();
                }
            }));
            const clone = response.clone();
            return [await response.text(), await clone.text()];
        });
        await step("text in a stream", () => new Response(ReadableStream.from(["a"])).text());
        await step("request", async () => {
            const request = new Request("https://a.b/c?d#e", { method: "post", headers: { "X-A": "1" }, body: "data" });
            const changed = new Request(request, { method: "PUT", headers: { "X-B": "2" } });
            return [request.url, request.method, request.headers.get("x-a"), request.headers.get("content-type"), changed.method, changed.headers.get("x-a"),
                changed.headers.get("x-b"), await changed.text(), request.bodyUsed, request.redirect, String(request)];
        });
        await step("get body", () => new Request("https://a.b", { body: "x" }));
        await step("relative", () => new Request("/a"));
        await step("credentials", () => new Request("https://u:p@a.b"));
        await step("method", () => [new Request("https://a.b", { method: "patch" }).method, new Request("https://a.b", { method: "delete" }).method]);
        await step("trace", () => new Request("https://a.b", { method: "TRACE" }));
        await step("signal", () => {
            const controller = new AbortController();
            const request = new Request("https://a.b", { signal: controller.signal });
            controller.abort();
            return [request.signal.aborted, new Request("https://a.b").signal.aborted];
        });
        await step("streams", async () => {
            let count = 0;
            const stream = new ReadableStream({
                pull(controller) {
                    controller.enqueue(String(++count));
                    if (count === 3) {
                        controller.close();
                    }
                }
            });
            const reader = stream.getReader();
            const locked = stream.locked;
            const first = await reader.read();
            reader.releaseLock();
            return [locked, first, stream.locked, await read(stream), String(stream)];
        });
        await step("two readers", () => {
            const stream = new ReadableStream();
            stream.getReader();
            stream.getReader();
        });
        await step("failed stream", async () => {
            const reader = new ReadableStream({ pull() { throw new RangeError("no"); } }).getReader();
            return reader.read();
        });
        await step("cancelled", async () => {
            let reason;
            const stream = new ReadableStream({ cancel(given) { reason = given; } });
            const reader = stream.getReader();
            await reader.cancel("why");
            return [reason, await reader.read(), await reader.closed];
        });
        await step("left", async () => {
            let left = false;
            for await (const value of new ReadableStream({ pull(c) { c.enqueue(1); }, cancel() { left = true; } })) {
                break;
            }
            return left;
        });
        await step("tee", async () => {
            const [one, other] = ReadableStream.from(["a", "b"]).tee();
            return [await read(one), await read(other)];
        });
        await step("enqueue closed", () => new ReadableStream({ start(c) { c.close(); c.enqueue(1); } }));
        await step("desired", () => {
            const sizes = [];
            new ReadableStream({ start(c) { sizes.push(c.desiredSize); c.enqueue(1); sizes.push(c.desiredSize); c.close(); sizes.push(c.desiredSize); } }, { highWaterMark: 3 });
            return sizes;
        });
        await step("released read", async () => {
            const reader = new ReadableStream().getReader();
            const pending = reader.read();
            reader.releaseLock();
            return pending;
        });
        await step("any", async () => {
            const one = new AbortController();
            const both = AbortSignal.any([one.signal, AbortSignal.timeout(5000)]);
            one.abort("stop");
            return [both.aborted, both.reason, AbortSignal.any([]).aborted, AbortSignal.any([AbortSignal.abort("x")]).reason];
        });
        await step("decoder", () => {
            const decoder = new TextDecoder();
            const parts = [[0xe2, 0x82], [0xac, 0x41], [0xf0, 0x9f], [0x98, 0x80]].map((bytes) => decoder.decode(new Uint8Array(bytes), { stream: true }));
            return [parts, decoder.decode(), new TextDecoder().decode(new Uint8Array([0xef, 0xbb, 0xbf, 0x41])),
                new TextDecoder("utf-8", { ignoreBOM: true }).decode(new Uint8Array([0xef, 0xbb, 0xbf, 0x41])).length, decoder.fatal, decoder.ignoreBOM];
        });
        await step("fatal", () => new TextDecoder("utf-8", { fatal: true }).decode(new Uint8Array([0xff])));
        await step("incomplete", () => {
            const decoder = new TextDecoder();
            return [decoder.decode(new Uint8Array([0xe2, 0x82]), { stream: true }), decoder.decode()];
        });
        return JSON.stringify(out);
    }
}
