// tag::class[]
import { HttpResponse, MediaType } from "java:io.micronaut.http";
import { Controller, Post } from "java:io.micronaut.http.annotation";
import { File, IOException } from "java:java.io";
import { Files, Paths } from "java:java.nio.file";
import type { bytes } from "micronaut";

@Controller("/upload")
export class BytesUploadController {

    @Post({ value: "/bytes", consumes: MediaType.MULTIPART_FORM_DATA, produces: MediaType.TEXT_PLAIN }) // <1>
    uploadBytes(file: bytes, fileName: string): HttpResponse<string> { // <2>
        try {
            const tempFile = File.createTempFile(fileName, "temp");
            const path = Paths.get(tempFile.getAbsolutePath());
            Files.write(path, file); // <3>
            return HttpResponse.ok("Uploaded");
        } catch (e) {
            if (e instanceof IOException) {
                return HttpResponse.badRequest("Upload Failed");
            }
            throw e;
        }
    }
}
// end::class[]
