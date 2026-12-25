import { Requires } from "java:io.micronaut.context.annotation";
// tag::upload[]
import { HttpResponse, MediaType } from "java:io.micronaut.http";
import { Controller, Post } from "java:io.micronaut.http.annotation";
import { CompletedFileUpload } from "java:io.micronaut.http.multipart";
import { TaskExecutors } from "java:io.micronaut.scheduling";
import { ExecuteOn } from "java:io.micronaut.scheduling.annotation";
import { File } from "java:java.io";
import { Files, Paths } from "java:java.nio.file";

// end::upload[]
@Requires({ property: "spec.name", value: "AsyncTest" })
// tag::upload[]
@Controller("/uploads")
export class CompletedUploadController {

    @Post({ value: "/completed", consumes: MediaType.MULTIPART_FORM_DATA, produces: MediaType.TEXT_PLAIN })
    @ExecuteOn(TaskExecutors.BLOCKING) // <1>
    uploadCompleted(file: CompletedFileUpload): HttpResponse<string> {
        const tempFile = File.createTempFile(file.getFilename(), "temp");
        Files.write(Paths.get(tempFile.getAbsolutePath()), file.getBytes()); // <2>
        return HttpResponse.ok("Uploaded");
    }
}
// end::upload[]
