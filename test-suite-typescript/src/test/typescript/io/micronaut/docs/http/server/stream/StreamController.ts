import { IOUtils } from "java:io.micronaut.core.io";
import { MediaType } from "java:io.micronaut.http";
import { Body, Controller, Get, Post } from "java:io.micronaut.http.annotation";
import { TaskExecutors } from "java:io.micronaut.scheduling";
import { ExecuteOn } from "java:io.micronaut.scheduling.annotation";
import { BufferedReader, ByteArrayInputStream, InputStream, InputStreamReader } from "java:java.io";

@Controller("/stream")
export class StreamController {

    // tag::write[]
    @Get({ value: "/write", produces: MediaType.TEXT_PLAIN })
    write(): InputStream {
        const bytes = new TextEncoder().encode("test");
        return new ByteArrayInputStream(bytes); // <1>
    }
    // end::write[]

    // tag::read[]
    @Post({ value: "/read", processes: MediaType.TEXT_PLAIN })
    @ExecuteOn(TaskExecutors.IO) // <1>
    read(@Body inputStream: InputStream): string { // <2>
        return IOUtils.readText(new BufferedReader(new InputStreamReader(inputStream))); // <3>
    }
    // end::read[]
}
