// tag::imports[]
import { HttpRequest } from "java:io.micronaut.http";
import { Singleton } from "java:jakarta.inject";
// end::imports[]

// tag::class[]
@Singleton
export class TraceService {
    trace(request: HttpRequest<any>): void {
        console.debug(`Tracing request: ${request.getUri()}`);
        // trace logic here, potentially performing I/O <1>
    }
}
// end::class[]
