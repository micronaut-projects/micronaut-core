import { Requires } from "java:io.micronaut.context.annotation";
import { MediaType } from "java:io.micronaut.http";
import { Controller, Post } from "java:io.micronaut.http.annotation";
import { Files } from "java:java.nio.file";
// indented as the method below, so that the page shows both at the same depth
    // tag::bytes[]
    import type { bytes } from "micronaut";

    // end::bytes[]

@Requires({ property: "spec.name", value: "JavaImportsTest" })
@Controller("/javaimports")
export class BytesController {
    // tag::bytes[]
    @Post({ value: "/bytes", consumes: MediaType.MULTIPART_FORM_DATA, produces: MediaType.TEXT_PLAIN })
    uploadBytes(file: bytes, fileName: string): string {
        Files.write(Files.createTempFile(fileName, ".upload"), file);
        return file.length + " bytes";
    }
    // end::bytes[]
}
