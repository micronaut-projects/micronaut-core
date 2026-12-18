//tag::class[]

import { MutableHttpRequest } from "java:io.micronaut.http";
import { ClientFilter, RequestFilter } from "java:io.micronaut.http.annotation";
import { Singleton } from "java:jakarta.inject";
import { BasicAuth } from "./BasicAuth";

@BasicAuth // <1>
@Singleton // <2>
@ClientFilter
export class BasicAuthClientFilter {

    @RequestFilter
    filter(request: MutableHttpRequest<any>): void {
        request.basicAuth("user", "pass");
    }
}
//end::class[]
