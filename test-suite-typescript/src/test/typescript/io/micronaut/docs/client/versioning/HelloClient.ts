// tag::imports[]
import { Version } from "java:io.micronaut.core.version.annotation";
import { Get } from "java:io.micronaut.http.annotation";
import { Client } from "java:io.micronaut.http.client.annotation";
import { provided } from "micronaut";
// end::imports[]

// tag::clazz[]
@Client("/hello")
@Version("1") // <1>
export class HelloClient {
    @Get("/greeting/{name}")
    sayHello(name: string): Promise<string> {
        return provided();
    }

    @Version("2")
    @Get("/greeting/{name}")
    sayHelloTwo(name: string): Promise<string> { // <2>
        return provided();
    }
}
// end::clazz[]
