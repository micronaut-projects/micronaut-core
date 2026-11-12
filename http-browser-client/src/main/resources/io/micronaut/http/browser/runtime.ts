/** How the client reaches the server. */
export interface ClientOptions {
    /** What every path is appended to, such as `https://api.example.com`. The page's own origin when left out. */
    baseUrl?: string;
    /**
     * Headers sent with every request, or a function that returns them, asked before each request: where a token
     * can change, or has to be fetched.
     */
    headers?: Record<string, string> | (() => Record<string, string> | Promise<Record<string, string>>);
    /**
     * Whether cookies and other credentials are sent: `include` sends them to another origin too. What `fetch`
     * does by default when left out, which is to send them to the page's own origin only.
     */
    credentials?: RequestCredentials;
    /**
     * Called when the server answers 401. Where it returns true, after signing in again or renewing a token, the
     * request is sent once more.
     */
    unauthorized?: () => boolean | Promise<boolean>;
    /** The function that sends a request, where it is not the `fetch` of the platform. */
    fetch?: typeof fetch;
}

let clientOptions: ClientOptions = {};

/** Sets how the client reaches the server. What is not named stays as it was. */
export function configure(options: ClientOptions): void {
    clientOptions = { ...clientOptions, ...options };
}

/** The server answered with a status that is not a success. */
export class HttpError extends Error {
    status: number;
    body: string;

    constructor(status: number, body: string) {
        super(`The server answered ${status}`);
        this.name = "HttpError";
        this.status = status;
        this.body = body;
    }
}

/** One event of a stream of server-sent events. */
export interface ServerEvent<T> {
    /** What the event carries. */
    data: T;
    /** The name the server gave the event, if it gave one. */
    event: string | null;
    /** The id the server gave the event, if it gave one. */
    id: string | null;
}

async function send(method: string, path: string, query: Record<string, unknown> | undefined, body: unknown,
                    accept: string | undefined, signal: AbortSignal | undefined): Promise<Response> {
    const response = await sendOnce(method, path, query, body, accept, signal);
    if (response.status === 401 && clientOptions.unauthorized !== undefined && await clientOptions.unauthorized()) {
        return sendOnce(method, path, query, body, accept, signal);
    }
    return response;
}

async function sendOnce(method: string, path: string, query: Record<string, unknown> | undefined, body: unknown,
                        accept: string | undefined, signal: AbortSignal | undefined): Promise<Response> {
    let url = (clientOptions.baseUrl ?? "") + path;
    if (query !== undefined) {
        const parameters = new URLSearchParams();
        for (const [name, value] of Object.entries(query)) {
            if (value === null || value === undefined) {
                continue;
            }
            for (const item of Array.isArray(value) ? value : [value]) {
                parameters.append(name, String(item));
            }
        }
        const text = parameters.toString();
        if (text !== "") {
            url += (url.includes("?") ? "&" : "?") + text;
        }
    }
    const configured = typeof clientOptions.headers === "function" ? await clientOptions.headers() : clientOptions.headers;
    const headers: Record<string, string> = { ...(configured ?? {}) };
    if (accept !== undefined) {
        headers["Accept"] = accept;
    }
    const init: RequestInit = { method, headers, signal };
    if (clientOptions.credentials !== undefined) {
        init.credentials = clientOptions.credentials;
    }
    if (body !== undefined) {
        headers["Content-Type"] = "application/json";
        init.body = JSON.stringify(body);
    }
    return (clientOptions.fetch ?? fetch)(url, init);
}

async function request<T>(method: string, path: string, query: Record<string, unknown> | undefined, body: unknown,
                          result: "json" | "text" | "none", nullable: boolean): Promise<T> {
    const response = await send(method, path, query, body, result === "json" ? "application/json" : undefined, undefined);
    if (response.status === 404 && nullable) {
        return null as T;
    }
    if (!response.ok) {
        throw new HttpError(response.status, await response.text());
    }
    if (result === "none" || response.status === 204) {
        return undefined as T;
    }
    return (result === "text" ? await response.text() : await response.json()) as T;
}

// Reads a stream of server-sent events as the server sends them. It is read with `fetch` and not with an
// `EventSource`, so that the headers of the client are sent with it. Leaving the loop that reads it, by `break` or
// by an error, ends the request.
async function* events<T>(method: string, path: string, query: Record<string, unknown> | undefined,
                          data: "json" | "text"): AsyncGenerator<ServerEvent<T>, void, undefined> {
    const ended = new AbortController();
    try {
        const response = await send(method, path, query, undefined, "text/event-stream", ended.signal);
        if (!response.ok) {
            throw new HttpError(response.status, await response.text());
        }
        if (response.body === null) {
            return;
        }
        const reader = response.body.getReader();
        const decoder = new TextDecoder();
        let received = "";
        while (true) {
            const { done, value } = await reader.read();
            if (done) {
                break;
            }
            received += decoder.decode(value, { stream: true });
            // an empty line ends an event
            let end = received.search(/\r?\n\r?\n/);
            while (end >= 0) {
                const block = received.slice(0, end);
                received = received.slice(end).replace(/^\r?\n\r?\n/, "");
                const lines: string[] = [];
                let event: string | null = null;
                let id: string | null = null;
                for (const line of block.split(/\r?\n/)) {
                    const colon = line.indexOf(":");
                    // a line that starts with a colon is a comment
                    if (colon === 0) {
                        continue;
                    }
                    const field = colon < 0 ? line : line.slice(0, colon);
                    const text = colon < 0 ? "" : line.slice(colon + 1).replace(/^ /, "");
                    if (field === "data") {
                        lines.push(text);
                    } else if (field === "event") {
                        event = text;
                    } else if (field === "id") {
                        id = text;
                    }
                }
                if (lines.length > 0) {
                    const text = lines.join("\n");
                    yield { data: (data === "json" ? JSON.parse(text) : text) as T, event, id };
                }
                end = received.search(/\r?\n\r?\n/);
            }
        }
    } finally {
        ended.abort();
    }
}
