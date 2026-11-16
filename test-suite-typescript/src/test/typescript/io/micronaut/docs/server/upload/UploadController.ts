// tag::class[]
import { HttpResponse, HttpStatus, MediaType } from "java:io.micronaut.http";
import { Controller, Post } from "java:io.micronaut.http.annotation";
import { StreamingFileUpload } from "java:io.micronaut.http.multipart";
import { ByteArrayOutputStream, File } from "java:java.io";

@Controller("/upload")
export class UploadController {
// end::class[]

    // tag::file[]
    @Post({ value: "/", consumes: MediaType.MULTIPART_FORM_DATA, produces: MediaType.TEXT_PLAIN }) // <1>
    async upload(file: StreamingFileUpload): Promise<HttpResponse<string>> { // <2>

        const tempFile = File.createTempFile(file.getFilename(), "temp");
        const uploadPublisher = file.transferTo(tempFile); // <3>

        try {
            for await (const transferred of uploadPublisher) { // <4>
            }
            return HttpResponse.ok("Uploaded");
        } catch (e) {
            return HttpResponse.status<string>(HttpStatus.CONFLICT).body("Upload Failed");
        }
    }
    // end::file[]

    // tag::outputStream[]
    @Post({ value: "/outputStream", consumes: MediaType.MULTIPART_FORM_DATA, produces: MediaType.TEXT_PLAIN }) // <1>
    async uploadOutputStream(file: StreamingFileUpload): Promise<HttpResponse<string>> { // <2>

        const outputStream = new ByteArrayOutputStream(); // <3>

        const uploadPublisher = file.transferTo(outputStream); // <4>

        try {
            for await (const transferred of uploadPublisher) { // <5>
            }
            return HttpResponse.ok("Uploaded");
        } catch (e) {
            return HttpResponse.status<string>(HttpStatus.CONFLICT).body("Upload Failed");
        }
    }
    // end::outputStream[]

// tag::endclass[]
}
// end::endclass[]
