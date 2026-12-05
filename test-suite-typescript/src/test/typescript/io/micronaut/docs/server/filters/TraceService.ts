// tag::imports[]
import { HttpRequest } from "java:io.micronaut.http";
import { Singleton } from "java:jakarta.inject";
// end::imports[]

// tag::class[]
@Singleton
export class TraceService {
    async trace(request: HttpRequest<any>): Promise<boolean> { // <1>
        console.debug(`Tracing request: ${request.getUri()}`);
        // trace logic here, potentially performing I/O <2>
        return true; // <3>
    }
}
// end::class[]
