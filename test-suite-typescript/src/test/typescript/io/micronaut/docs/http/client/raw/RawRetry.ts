// tag::imports[]
import { HttpRequest, HttpResponse } from "java:io.micronaut.http";
import { CloseableByteBody } from "java:io.micronaut.http.body";
import { AsyncRawHttpClient, RawRequestOptions } from "java:io.micronaut.http.client";
import { UnprocessedRequestException } from "java:io.micronaut.http.client.exceptions";
import { Duration } from "java:java.time";
import { CompletionException } from "java:java.util.concurrent";
// end::imports[]

// tag::class[]
export class RawRetry {
    private static readonly OPTIONS = RawRequestOptions.proxy().toBuilder()
        .readIdleTimeout(Duration.ofMinutes(5)) // <1>
        .returnUnsentBody(true) // <2>
        .build();

    constructor(private readonly primary: AsyncRawHttpClient,
                private readonly fallback: AsyncRawHttpClient) {
    }

    async exchange(request: HttpRequest<any>, body: CloseableByteBody): Promise<HttpResponse<any>> {
        try {
            return await this.primary.exchange(request, body, RawRetry.OPTIONS);
        } catch (error) {
            const cause = error instanceof CompletionException ? error.getCause() : error;
            if (cause instanceof UnprocessedRequestException) {
                const unsent = cause.takeUnsentBody(); // <3>
                if (unsent.isPresent()) {
                    return await this.fallback.exchange(request, unsent.get(), RawRetry.OPTIONS); // <4>
                }
            }
            throw cause;
        }
    }
}
// end::class[]
