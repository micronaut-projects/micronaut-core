//tag::endpointImport[]
import { Endpoint } from "java:io.micronaut.management.endpoint.annotation";
//end::endpointImport[]

//tag::readImport[]
import { Read } from "java:io.micronaut.management.endpoint.annotation";
//end::readImport[]

//tag::mediaTypeImport[]
import { MediaType } from "java:io.micronaut.http";
import { Selector } from "java:io.micronaut.management.endpoint.annotation";
//end::mediaTypeImport[]

//tag::writeImport[]
import { Write } from "java:io.micronaut.management.endpoint.annotation";
//end::writeImport[]

import { OneObject } from "java:io.micronaut.context.typescript";
import { PostConstruct } from "java:jakarta.annotation";
import { Date } from "java:java.util";

//tag::endpointClassBegin[]
@Endpoint({
    id: "date",
    prefix: "custom",
    defaultEnabled: true,
    defaultSensitive: false
})
@OneObject
export class CurrentDateEndpoint {
//end::endpointClassBegin[]

    //tag::methodSummary[]
    //.. endpoint methods
    //end::methodSummary[]

    //tag::currentDate[]
    #currentDate = new Date();
    //end::currentDate[]

    @PostConstruct
    init(): void {
        this.#currentDate = new Date();
    }

    //tag::simpleRead[]
    @Read
    currentDate(): Date {
        return this.#currentDate;
    }
    //end::simpleRead[]

    //tag::readArg[]
    @Read({ produces: MediaType.TEXT_PLAIN }) //<1>
    currentDatePrefix(@Selector prefix: string): string {
        return prefix + ": " + this.#currentDate;
    }
    //end::readArg[]

    //tag::simpleWrite[]
    @Write
    reset(): string {
        this.#currentDate = new Date();

        return "Current date reset";
    }
    //end::simpleWrite[]
//tag::endpointClassEnd[]
}
//end::endpointClassEnd[]
