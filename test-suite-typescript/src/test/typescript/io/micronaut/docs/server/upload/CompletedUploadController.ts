// tag::class[]
import { HttpResponse, MediaType } from "java:io.micronaut.http";
import { Controller, Post } from "java:io.micronaut.http.annotation";
import { CompletedFileUpload } from "java:io.micronaut.http.multipart";
import { TaskExecutors } from "java:io.micronaut.scheduling";
import { ExecuteOn } from "java:io.micronaut.scheduling.annotation";
import { File, IOException } from "java:java.io";
import { Files, Paths } from "java:java.nio.file";

@Controller("/upload")
export class CompletedUploadController {

    @Post({ value: "/completed", consumes: MediaType.MULTIPART_FORM_DATA, produces: MediaType.TEXT_PLAIN }) // <1>
    @ExecuteOn(TaskExecutors.BLOCKING)
    uploadCompleted(file: CompletedFileUpload): HttpResponse<string> { // <2>
        try {
            const tempFile = File.createTempFile(file.getFilename(), "temp"); //<3>
            const path = Paths.get(tempFile.getAbsolutePath());
            Files.write(path, file.getBytes()); //<3>
            return HttpResponse.ok("Uploaded");
        } catch (e) {
            if (e instanceof IOException) {
                return HttpResponse.badRequest("Upload Failed");
            }
            throw e;
        } finally {
            file.close();
        }
    }
}
// end::class[]
