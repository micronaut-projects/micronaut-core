// tag::imports[]
import { ExecutionHandleLocator } from "java:io.micronaut.context";
import { DefaultRouteBuilder, RouteBuilder } from "java:io.micronaut.web.router";
import { Inject, Singleton } from "java:jakarta.inject";
import { Integer } from "java:java.lang";
import { IssuesController } from "./IssuesController";
// end::imports[]

// tag::class[]
@Singleton
export class MyRoutes extends DefaultRouteBuilder { // <1>

    constructor(executionHandleLocator: ExecutionHandleLocator,
                uriNamingStrategy: RouteBuilder.UriNamingStrategy) {
        super(executionHandleLocator, uriNamingStrategy);
    }

    @Inject
    issuesRoutes(issuesController: IssuesController): void { // <2>
        this.GET("/issues/show/{number}", issuesController, "issue", Integer.TYPE); // <3>
    }
}
// end::class[]
