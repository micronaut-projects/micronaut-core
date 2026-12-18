// tag::eachProperty[]
import { EachProperty, Parameter } from "java:io.micronaut.context.annotation";
import { URI } from "java:java.net";

@EachProperty("test.datasource") // <1>
export class DataSourceConfiguration {

    url: URI = new URI("localhost"); // <3>

    constructor(@Parameter readonly name: string) { // <2>
    }
}
// end::eachProperty[]
