import { Requires } from "java:io.micronaut.context.annotation";
// tag::imports[]
import { MediaType } from "java:io.micronaut.http";
import { Controller, Part, Post } from "java:io.micronaut.http.annotation";
import { FileUpload, FormData, FormPart, FormParts } from "java:io.micronaut.http.form";
import { Files } from "java:java.nio.file";
import { UUID } from "java:java.util";
// end::imports[]

@Requires({ property: "spec.name", value: "ProfileControllerTest" })
// tag::class[]
@Controller({ value: "/profile", consumes: MediaType.MULTIPART_FORM_DATA })
export class ProfileController {

    private readonly uploads = Files.createTempDirectory("uploads");
// end::class[]

    // tag::formData[]
    @Post("/form")
    async form(form: FormData): Promise<string> { // <1>
        const name = form.getString("name"); // <2>
        const age = form.getInt("age", 18); // <3>
        const avatar = form.getFile("avatar"); // <4>
        const bytes = await avatar.bytes(64 * 1024); // <5>
        return `${name} (${age}) sent ${avatar.fileName()} of ${bytes.length} bytes`;
    }
    // end::formData[]

    // tag::arguments[]
    @Post("/arguments")
    async arguments(name: string, // <1>
                    @Part("avatar") picture: FileUpload, // <2>
                    cover: FileUpload | null, // <3>
                    documents: FileUpload[]): Promise<string> { // <4>
        const destination = this.uploads.resolve(UUID.randomUUID().toString());
        await picture.transferTo(destination); // <5>
        return `${name} sent ${picture.fileName()}`
            + (cover === null ? " without a cover" : ` with ${cover.fileName()}`)
            + ` and ${documents.length} documents`;
    }
    // end::arguments[]

    // tag::formPart[]
    @Post("/video")
    async video(title: string, // <1>
                video: FormPart): Promise<string> { // <2>
        const destination = this.uploads.resolve(UUID.randomUUID().toString());
        await video.transferTo(destination); // <3>
        return `${title} stored ${video.fileName()}`;
    }
    // end::formPart[]

    // tag::formParts[]
    @Post("/parts")
    async parts(parts: FormParts): Promise<string> { // <1>
        const summary: string[] = [];
        await parts.forEach(async part => { // <2>
            if (part.isFile()) {
                const destination = this.uploads.resolve(UUID.randomUUID().toString());
                await part.transferTo(destination); // <3>
                summary.push(`${part.name()} stored, `);
            } else {
                const value = await part.text(1024); // <4>
                summary.push(`${part.name()}=${value}, `);
            }
        });
        return summary.join(""); // <5>
    }
    // end::formParts[]

// tag::endclass[]
}
// end::endclass[]
