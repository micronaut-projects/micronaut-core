import { Requires } from "java:io.micronaut.context.annotation";

//tag::imports[]
import { OneObject } from "java:io.micronaut.context.typescript";
import { MediaType } from "java:io.micronaut.http";
import { Body } from "java:io.micronaut.http.annotation";
import { Delete, Endpoint, Read, Sensitive, Write } from "java:io.micronaut.management.endpoint.annotation";
//end::imports[]

@Requires({ property: "spec.name", value: "AlertsEndpointSpec" })
//tag::clazz[]
@Endpoint({ id: "alerts", defaultSensitive: false }) // <1>
@OneObject
export class AlertsEndpoint {

    #alerts: string[] = [];

    @Read
    getAlerts(): string[] {
        return this.#alerts;
    }

    @Delete
    @Sensitive(true)  // <2>
    clearAlerts(): void {
        this.#alerts = [];
    }

    @Write({ consumes: MediaType.TEXT_PLAIN })
    @Sensitive({ property: "add.sensitive", defaultValue: true }) // <3>
    addAlert(@Body alert: string): void {
        this.#alerts.push(alert);
    }
}
//end::clazz[]
