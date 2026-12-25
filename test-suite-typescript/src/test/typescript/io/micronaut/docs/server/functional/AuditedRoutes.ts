// tag::imports[]
import { BeanContext } from "java:io.micronaut.context";
import { Executable, Requires } from "java:io.micronaut.context.annotation";
import { AnnotationValue } from "java:io.micronaut.core.annotation";
import { Version } from "java:io.micronaut.core.version.annotation";
import { HttpMethod, HttpResponse, MediaType, MutableHttpResponse } from "java:io.micronaut.http";
import { FilterMatcher, ResponseFilter, ServerFilter } from "java:io.micronaut.http.annotation";
import { TaskExecutors } from "java:io.micronaut.scheduling";
import { HttpRouteBuilder, HttpRoutes } from "java:io.micronaut.web.router.builder";
import { Singleton } from "java:jakarta.inject";
import { Long, Thread } from "java:java.lang";
import { annotation } from "micronaut";
import type { long } from "micronaut";
// end::imports[]

// tag::annotations[]
export const Audited = annotation(FilterMatcher); // <1>

@Audited
@ServerFilter("/**")
@Requires({ property: "spec.name", value: "AuditedRoutesTest" })
export class AuditFilter { // <2>
    @ResponseFilter
    audit(response: MutableHttpResponse<unknown>): void {
        response.header("X-Audited", "true");
    }
}

@Singleton
@Requires({ property: "spec.name", value: "AuditedRoutesTest" })
export class Payments {
    @Executable
    @Audited
    pay(amount: long): string { // <3>
        return "paid " + amount;
    }
}
// end::annotations[]

@Requires({ property: "spec.name", value: "AuditedRoutesTest" })
@Singleton
export class AuditedRoutes implements HttpRoutes.Required {

    constructor(private readonly beanContext: BeanContext, private readonly payments: Payments) {
    }

    routes(routes: HttpRouteBuilder): void {
        // tag::annotationRoutes[]
        routes.path("/admin", admin => {
            admin.executeOn(TaskExecutors.BLOCKING) // <1>
                .annotate(Audited) // <2>
                .annotate(Version, version => version.value("2"));
            admin.GET("/users", (request, pathVariables) =>
                HttpResponse.ok("users on " + Thread.currentThread().getName()).contentType(MediaType.TEXT_PLAIN_TYPE));
            admin.DELETE("/users/{id}", (request, pathVariables) =>
                HttpResponse.ok("deleted " + pathVariables.getLong("id")).contentType(MediaType.TEXT_PLAIN_TYPE));
        });
        routes.POST("/payments/{amount}")
            .annotationMetadata(this.beanContext.getBeanDefinition(Payments).getRequiredMethod("pay", Long.TYPE)) // <3>
            .handle((request, pathVariables) =>
                HttpResponse.ok(this.payments.pay(pathVariables.getLong("amount"))).contentType(MediaType.TEXT_PLAIN_TYPE));
        routes.POST("/refunds/{amount}")
            .annotate(Audited) // <4>
            .handle((request, pathVariables) =>
                HttpResponse.ok("refunded " + pathVariables.getLong("amount")).contentType(MediaType.TEXT_PLAIN_TYPE));
        routes.GET("/receipts/{id}")
            .annotate(AnnotationValue.builder(Version).value("1").build()) // <5>
            .handle((request, pathVariables) =>
                HttpResponse.ok("receipt v1 " + pathVariables.getLong("id")).contentType(MediaType.TEXT_PLAIN_TYPE));
        routes.GET("/receipts/{id}")
            .annotate(Version, version => version.value("2")) // <6>
            .annotate(Audited)
            .handle((request, pathVariables) =>
                HttpResponse.ok("receipt v2 " + pathVariables.getLong("id")).contentType(MediaType.TEXT_PLAIN_TYPE));
        routes.GET("/prices", (request, pathVariables) => HttpResponse.ok("prices").contentType(MediaType.TEXT_PLAIN_TYPE));
        // end::annotationRoutes[]

        routes.route(HttpMethod.GET, "/balance/{account}").handle((request, pathVariables) =>
            HttpResponse.ok("balance of " + pathVariables.getString("account")).contentType(MediaType.TEXT_PLAIN_TYPE));
    }
}
