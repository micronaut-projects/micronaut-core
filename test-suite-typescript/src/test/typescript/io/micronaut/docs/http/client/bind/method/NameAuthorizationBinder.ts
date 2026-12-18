import { MethodInvocationContext } from "java:io.micronaut.aop";
import { MutableHttpRequest } from "java:io.micronaut.http";
import { AnnotatedClientRequestBinder, ClientRequestUriContext } from "java:io.micronaut.http.client.bind";
import { Singleton } from "java:jakarta.inject";
import type { JavaClass } from "micronaut";
import { NameAuthorization } from "./NameAuthorization";

//tag::clazz[]
@Singleton // <1>
export class NameAuthorizationBinder implements AnnotatedClientRequestBinder<typeof NameAuthorization> { // <2>

    getAnnotationType(): JavaClass<typeof NameAuthorization> {
        return NameAuthorization;
    }

    bind( // <3>
            context: MethodInvocationContext<any, any>,
            uriContext: ClientRequestUriContext,
            request: MutableHttpRequest<any>): void {
        context.getValue(NameAuthorization)
            .ifPresent(name => uriContext.addQueryParameter("name", String(name)));
    }
}
//end::clazz[]
