/** How the client reaches the server. */
export interface ClientOptions {
    /** What every path is appended to, such as `https://api.example.com`. The page's own origin when left out. */
    baseUrl?: string;
    /** Headers sent with every request. */
    headers?: Record<string, string>;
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

async function request<T>(method: string, path: string, query: Record<string, unknown> | undefined, body: unknown,
                          result: "json" | "text" | "none", nullable: boolean): Promise<T> {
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
    const headers: Record<string, string> = { ...(clientOptions.headers ?? {}) };
    if (result === "json") {
        headers["Accept"] = "application/json";
    }
    const init: RequestInit = { method, headers };
    if (body !== undefined) {
        headers["Content-Type"] = "application/json";
        init.body = JSON.stringify(body);
    }
    const response = await (clientOptions.fetch ?? fetch)(url, init);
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
