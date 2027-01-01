import { Requires } from "java:io.micronaut.context.annotation";
// tag::imports[]
import { HttpRequest, HttpStatus, MediaType } from "java:io.micronaut.http";
import { Body, Controller, Get, Post, Status } from "java:io.micronaut.http.annotation";
import { HttpClient } from "java:io.micronaut.http.client";
import { Client } from "java:io.micronaut.http.client.annotation";
// end::imports[]
import { Message } from "./Message";

@Requires({ property: "spec.name", value: "HelloControllerSpec" })
@Controller("/")
export class HelloController {

    constructor(@Client("/endpoint") private readonly httpClient: HttpClient) {
    }

    // tag::nonblocking[]
    @Get("/hello/{name}")
    async hello(name: string): Promise<string | null> { // <1>
        return await this.httpClient.retrieve(HttpRequest.GET("/hello/" + name)); // <2>
    }
    // end::nonblocking[]

    @Get("/endpoint/hello/{name}")
    helloEndpoint(name: string): string {
        return "Hello " + name;
    }

    // tag::json[]
    @Get("/greet/{name}")
    greet(name: string): Message {
        return new Message("Hello " + name);
    }
    // end::json[]

    @Post("/greet")
    @Status(HttpStatus.CREATED)
    echo(@Body message: Message): Message {
        return message;
    }

    @Post({ value: "/hello", consumes: MediaType.TEXT_PLAIN, produces: MediaType.TEXT_PLAIN })
    @Status(HttpStatus.CREATED)
    echoHello(@Body message: string): string {
        return message;
    }
}
