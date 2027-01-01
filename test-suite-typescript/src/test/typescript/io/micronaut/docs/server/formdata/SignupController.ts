import { Requires } from "java:io.micronaut.context.annotation";
// tag::imports[]
import { MediaType } from "java:io.micronaut.http";
import { Controller, Post } from "java:io.micronaut.http.annotation";
import { FileUpload } from "java:io.micronaut.http.form";
// end::imports[]

@Requires({ property: "spec.name", value: "ProfileControllerTest" })
// tag::class[]
@Controller("/signup")
export class SignupController {
    @Post({ consumes: MediaType.MULTIPART_FORM_DATA })
    async signup(name: string, avatar: FileUpload): Promise<string> { // <1>
        const bytes = await avatar.bytes(64 * 1024);
        return `Welcome ${name}, your avatar has ${bytes.length} bytes`;
    }
}
// end::class[]
