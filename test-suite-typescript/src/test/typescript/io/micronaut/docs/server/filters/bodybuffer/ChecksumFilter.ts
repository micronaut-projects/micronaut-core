import { Requires } from "java:io.micronaut.context.annotation";
// tag::imports[]
import { HttpRequest, HttpResponse } from "java:io.micronaut.http";
import { RequestFilter, ServerFilter } from "java:io.micronaut.http.annotation";
import { AsyncRequestBody } from "java:io.micronaut.http.body";
import { PreMatching } from "java:io.micronaut.http.server.annotation";
import { MessageDigest } from "java:java.security";
import { HexFormat } from "java:java.util";
import type { bytes } from "micronaut";
// end::imports[]

@Requires({ property: "spec.name", value: "ChecksumFilterSpec" })
// tag::clazz[]
@ServerFilter("/checksum")
export class ChecksumFilter {
    @RequestFilter
    @PreMatching
    async verify(request: HttpRequest<any>): Promise<HttpResponse<any> | null> {
        const expected = request.getHeaders().get("X-Content-SHA256");
        const body = await AsyncRequestBody.of(request) // <1>
            .copy()
            .bytes(1024 * 1024); // <2>
        return sha256(body) === expected
            ? null // <3>
            : HttpResponse.badRequest("Checksum mismatch"); // <4>
    }
}

function sha256(body: bytes): string {
    return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(body));
}
// end::clazz[]
