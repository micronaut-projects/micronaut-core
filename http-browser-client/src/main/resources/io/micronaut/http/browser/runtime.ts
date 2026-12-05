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
    /** The milliseconds a request may take, its answer included. No limit when left out, nor for a stream. */
    timeout?: number;
    /** The function that sends a request, where it is not the `fetch` of the platform. */
    fetch?: typeof fetch;
}

/** What one call asks for, beside what the route takes. */
export interface CallOptions {
    /** Headers sent with this request, over those of the client. */
    headers?: Record<string, string>;
    /** Ends the request when it is aborted. */
    signal?: AbortSignal;
    /** The milliseconds this request may take, in place of the limit of the client. A stream has none. */
    timeout?: number;
}

/** What a call that reads server-sent events asks for. */
export interface EventOptions extends CallOptions {
    /** The id of the last event that was read, for a route that goes on from there. */
    lastEventId?: string;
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
                    accept: string | undefined, options: CallOptions | undefined, signal: AbortSignal | undefined): Promise<Response> {
    const response = await sendOnce(method, path, query, body, accept, options, signal);
    if (response.status === 401 && clientOptions.unauthorized !== undefined && await clientOptions.unauthorized()) {
        return sendOnce(method, path, query, body, accept, options, signal);
    }
    return response;
}

async function sendOnce(method: string, path: string, query: Record<string, unknown> | undefined, body: unknown,
                        accept: string | undefined, options: CallOptions | undefined, signal: AbortSignal | undefined): Promise<Response> {
    let url = (clientOptions.baseUrl ?? "") + path;
    if (query !== undefined) {
        const text = form(query).toString();
        if (text !== "") {
            url += (url.includes("?") ? "&" : "?") + text;
        }
    }
    const configured = typeof clientOptions.headers === "function" ? await clientOptions.headers() : clientOptions.headers;
    const headers: Record<string, string> = { ...(configured ?? {}), ...(options?.headers ?? {}) };
    if (accept !== undefined) {
        headers["Accept"] = accept;
    }
    const init: RequestInit = { method, headers, signal };
    if (clientOptions.credentials !== undefined) {
        init.credentials = clientOptions.credentials;
    }
    if (body instanceof URLSearchParams || body instanceof FormData || body instanceof Blob) {
        // the platform sets the content type of these, and the boundary between parts
        init.body = body;
    } else if (body !== undefined) {
        headers["Content-Type"] = "application/json";
        init.body = JSON.stringify(body);
    }
    return (clientOptions.fetch ?? fetch)(url, init);
}

// What ends a request: the signal of the call, the end of what reads a stream, and the time it may take
function ending(options: CallOptions | undefined, ended: AbortSignal | undefined): AbortSignal | undefined {
    const timeout = ended === undefined ? options?.timeout ?? clientOptions.timeout : undefined;
    const signals: AbortSignal[] = [];
    for (const signal of [options?.signal, ended, timeout === undefined ? undefined : AbortSignal.timeout(timeout)]) {
        if (signal !== undefined) {
            signals.push(signal);
        }
    }
    return signals.length < 2 ? signals[0] : AbortSignal.any(signals);
}

// Values as a form or a query has them: a list is the value several times, and what is missing is left out
function form(values: object): URLSearchParams {
    const parameters = new URLSearchParams();
    for (const [name, value] of Object.entries(values)) {
        if (value === null || value === undefined) {
            continue;
        }
        for (const item of Array.isArray(value) ? value : [value]) {
            parameters.append(name, String(item));
        }
    }
    return parameters;
}

// Values and files as the parts of a form
function multipart(values: object): FormData {
    const parts = new FormData();
    for (const [name, value] of Object.entries(values)) {
        if (value === null || value === undefined) {
            continue;
        }
        for (const item of Array.isArray(value) ? value : [value]) {
            parts.append(name, item instanceof Blob ? item : String(item));
        }
    }
    return parts;
}

// A text as a body of its own, with its content type
function plain(text: string, type: string): Blob {
    return new Blob([text], { type });
}

async function request<T>(method: string, path: string, query: Record<string, unknown> | undefined, body: unknown,
                          result: "json" | "text" | "blob" | "none", nullable: boolean, options?: CallOptions): Promise<T> {
    const response = await send(method, path, query, body, result === "json" ? "application/json" : undefined, options, ending(options, undefined));
    if (response.status === 404 && nullable) {
        return null as T;
    }
    if (!response.ok) {
        throw new HttpError(response.status, await response.text());
    }
    if (result === "none" || response.status === 204) {
        return undefined as T;
    }
    return (result === "text" ? await response.text() : result === "blob" ? await response.blob() : await response.json()) as T;
}

// Reads the text of a response as the server sends it. Leaving the loop that reads it, by `break` or by an error,
// ends the request.
async function* texts(method: string, path: string, query: Record<string, unknown> | undefined, body: unknown,
                      accept: string, options: CallOptions | undefined): AsyncGenerator<string, void, undefined> {
    const ended = new AbortController();
    try {
        const response = await send(method, path, query, body, accept, options, ending(options, ended.signal));
        if (!response.ok) {
            throw new HttpError(response.status, await response.text());
        }
        if (response.body === null) {
            return;
        }
        const reader = response.body.getReader();
        const decoder = new TextDecoder();
        while (true) {
            const { done, value } = await reader.read();
            if (done) {
                // what the decoder holds of a character that the last bytes did not end
                const rest = decoder.decode();
                if (rest !== "") {
                    yield rest;
                }
                break;
            }
            yield decoder.decode(value, { stream: true });
        }
    } finally {
        ended.abort();
    }
}

// Reads a stream of server-sent events as the server sends them. It is read with `fetch` and not with an
// `EventSource`, so that the headers of the client are sent with it.
async function* events<T>(method: string, path: string, query: Record<string, unknown> | undefined, body: unknown,
                          data: "json" | "text", options?: EventOptions): AsyncGenerator<ServerEvent<T>, void, undefined> {
    const resumed = options?.lastEventId === undefined ? options
        : { ...options, headers: { ...(options.headers ?? {}), "Last-Event-ID": options.lastEventId } };
    let received = "";
    for await (const text of texts(method, path, query, body, "text/event-stream", resumed)) {
        received += text;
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
                const value = colon < 0 ? "" : line.slice(colon + 1).replace(/^ /, "");
                if (field === "data") {
                    lines.push(value);
                } else if (field === "event") {
                    event = value;
                } else if (field === "id") {
                    id = value;
                }
            }
            if (lines.length > 0) {
                const carried = lines.join("\n");
                yield { data: (data === "json" ? JSON.parse(carried) : carried) as T, event, id };
            }
            end = received.search(/\r?\n\r?\n/);
        }
    }
}

// Reads a stream of JSON values that follow each other, whatever is between them, each as soon as it is complete
async function* values<T>(method: string, path: string, query: Record<string, unknown> | undefined, body: unknown,
                          options?: CallOptions): AsyncGenerator<T, void, undefined> {
    let received = "";
    let start = -1;
    let index = 0;
    let depth = 0;
    let quoted = false;
    let escaped = false;
    for await (const text of texts(method, path, query, body, "application/x-json-stream", options)) {
        received += text;
        for (; index < received.length; index++) {
            const c = received.charAt(index);
            let end = -1;
            if (quoted) {
                if (escaped) {
                    escaped = false;
                } else if (c === "\\") {
                    escaped = true;
                } else if (c === "\"") {
                    quoted = false;
                    end = depth === 0 ? index + 1 : -1;
                }
            } else if (c === "\"") {
                quoted = true;
                start = start < 0 ? index : start;
            } else if (c === "{" || c === "[") {
                start = start < 0 ? index : start;
                depth++;
            } else if (c === "}" || c === "]") {
                end = --depth === 0 ? index + 1 : -1;
            } else if (depth === 0 && /[\s,]/.test(c)) {
                // the end of a number, or of a word
                end = start < 0 ? -1 : index;
            } else if (start < 0) {
                start = index;
            }
            if (end >= 0) {
                yield JSON.parse(received.slice(start, end)) as T;
                received = received.slice(end);
                start = -1;
                index = -1;
            }
        }
    }
    if (start >= 0) {
        yield JSON.parse(received.slice(start)) as T;
    }
}

/** A WebSocket of the application. */
export interface Socket<S> {
    /** Settles when the socket is open, or fails where it cannot be opened. */
    readonly opened: Promise<void>;
    /** Sends a message once the socket is open: a text as it is, bytes, and anything else as JSON. */
    send(message: S): Promise<void>;
    /** The messages the server sends, until the socket is closed. Leaving the loop that reads them closes it. */
    messages(): AsyncGenerator<string | Blob, void, undefined>;
    /** Closes the socket. */
    close(code?: number, reason?: string): void;
}

// Opens a WebSocket, whose messages are kept until something reads them
function connect<S>(path: string): Socket<S> {
    const url = new URL((clientOptions.baseUrl ?? "") + path, typeof location === "undefined" ? undefined : location.href);
    url.protocol = url.protocol === "https:" ? "wss:" : "ws:";
    const socket = new WebSocket(url);
    // the messages that arrived, of which those before the first are read
    let received: (string | Blob)[] = [];
    let first = 0;
    let arrived: (() => void) | undefined;
    const wake = () => {
        const waiting = arrived;
        arrived = undefined;
        waiting?.();
    };
    let closed = false;
    const opened = new Promise<void>((resolve, reject) => {
        socket.addEventListener("open", () => resolve());
        socket.addEventListener("error", () => reject(new Error(`The socket ${url.pathname} failed`)));
        socket.addEventListener("close", () => reject(new Error(`The socket ${url.pathname} is closed`)));
    });
    // whoever does not ask whether it opened is told by what it sends
    opened.catch(() => undefined);
    socket.addEventListener("message", (event: MessageEvent) => {
        received.push(event.data);
        wake();
    });
    socket.addEventListener("close", () => {
        closed = true;
        wake();
    });
    return {
        opened,
        async send(message: S): Promise<void> {
            await opened;
            socket.send(typeof message === "string" || message instanceof Blob ? message : JSON.stringify(message));
        },
        async *messages(): AsyncGenerator<string | Blob, void, undefined> {
            try {
                while (true) {
                    if (first < received.length) {
                        const next = received[first++];
                        // the messages that were read are let go of once they are half of what is kept
                        if (first > 64 && first * 2 > received.length) {
                            received = received.slice(first);
                            first = 0;
                        }
                        yield next;
                    } else if (closed) {
                        return;
                    } else {
                        await new Promise<void>((resolve) => {
                            arrived = resolve;
                        });
                    }
                }
            } finally {
                socket.close();
            }
        },
        close(code?: number, reason?: string): void {
            socket.close(code, reason);
        }
    };
}
