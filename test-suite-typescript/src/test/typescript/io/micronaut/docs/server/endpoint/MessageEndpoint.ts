//tag::endpointImport[]
import { Requires } from "java:io.micronaut.context.annotation";
import { Endpoint } from "java:io.micronaut.management.endpoint.annotation";
//end::endpointImport[]

//tag::mediaTypeImport[]
import { MediaType } from "java:io.micronaut.http";
//end::mediaTypeImport[]

//tag::writeImport[]
import { Write } from "java:io.micronaut.management.endpoint.annotation";
//end::writeImport[]

//tag::deleteImport[]
import { Delete } from "java:io.micronaut.management.endpoint.annotation";
//end::deleteImport[]

import { OneObject } from "java:io.micronaut.context.typescript";
import { Read } from "java:io.micronaut.management.endpoint.annotation";
import { PostConstruct } from "java:jakarta.annotation";

@Requires({ property: "spec.name", value: "MessageEndpointSpec" })
//tag::endpointClassBegin[]
@Endpoint({ id: "message", defaultSensitive: false })
@OneObject
export class MessageEndpoint {
//end::endpointClassBegin[]

    //tag::message[]
    message: string | null = null;
    //end::message[]

    @PostConstruct
    init(): void {
        this.message = "default message";
    }

    @Read
    read(): string | null {
        return this.message;
    }

    //tag::writeArg[]
    @Write({ consumes: MediaType.APPLICATION_FORM_URLENCODED, produces: MediaType.TEXT_PLAIN })
    updateMessage(newMessage: string): string {
        this.message = newMessage;

        return "Message updated";
    }
    //end::writeArg[]

    //tag::simpleDelete[]
    @Delete
    deleteMessage(): string {
        this.message = null;

        return "Message deleted";
    }
    //end::simpleDelete[]

//tag::endpointClassEnd[]
}
//end::endpointClassEnd[]
