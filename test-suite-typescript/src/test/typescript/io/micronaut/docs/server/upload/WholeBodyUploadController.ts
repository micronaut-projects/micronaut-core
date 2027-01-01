// tag::class[]
import { MediaType } from "java:io.micronaut.http";
import { Body, Controller, Post } from "java:io.micronaut.http.annotation";
import { CompletedFileUpload } from "java:io.micronaut.http.multipart";
import { MultipartBody } from "java:io.micronaut.http.server.multipart";

@Controller("/upload")
export class WholeBodyUploadController {

    @Post({ value: "/whole-body", consumes: MediaType.MULTIPART_FORM_DATA, produces: MediaType.TEXT_PLAIN }) // <1>
    async uploadBytes(@Body body: MultipartBody): Promise<string> { // <2>
        for await (const completedPart of body) {
            const partName = completedPart.getName();
            if (completedPart instanceof CompletedFileUpload) {
                const originalFileName = completedPart.getFilename();
            }
            completedPart.close();
        }
        return "Uploaded";
    }
}
// end::class[]
