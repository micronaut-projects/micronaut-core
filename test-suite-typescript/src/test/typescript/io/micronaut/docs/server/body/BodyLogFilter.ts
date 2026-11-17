// tag::imports[]
import { Requires } from "java:io.micronaut.context.annotation";
import { ServerHttpRequest } from "java:io.micronaut.http";
import { RequestFilter, ServerFilter } from "java:io.micronaut.http.annotation";
import { ByteBody } from "java:io.micronaut.http.body";
import type { bytes } from "micronaut";
// end::imports[]

@Requires({ property: "spec.name", value: "BodyLogFilterSpec" })
// tag::clazz[]
@ServerFilter("/person")
export class BodyLogFilter {
    @RequestFilter
    logBody(request: ServerHttpRequest<unknown>): void { // <2>
        const ourCopy = // <4>
            request.byteBody()
                .split(ByteBody.SplitBackpressureMode.SLOWEST) // <3>
                .allowDiscard(); // <5>
        try {
            this.log(ourCopy.toByteArrayPublisher()); // <6>
        } finally {
            ourCopy.close();
        }
    }

    private async log(body: AsyncIterable<bytes>): Promise<void> {
        try {
            for await (const array of body) { // <8>
                const hex = Array.from(array, (b) => (b & 0xff).toString(16).padStart(2, "0")).join("");
                console.info(`Received body: ${hex}`);
            }
        } catch (e) {
            if (!(e instanceof ByteBody.BodyDiscardedException)) { // <7>
                throw e;
            }
        }
    }
}
// end::clazz[]
