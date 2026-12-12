import { Requires } from "java:io.micronaut.context.annotation";
import { MediaType } from "java:io.micronaut.http";
import { ContentDisposition, Controller, Get } from "java:io.micronaut.http.annotation";

@Requires({ property: "spec.name", value: "contentdisposition" })
@Controller("/content-disposition")
export class ContentDispositionController {
    //tag::attachment[]
    @ContentDisposition({ filename: "report.csv" })
    @Get({ value: "/report", produces: MediaType.TEXT_PLAIN })
    report(): string {
        return "name,amount\nwidget,42";
    }
    //end::attachment[]

    //tag::inline[]
    @ContentDisposition({ type: ContentDisposition.Type.INLINE })
    @Get({ value: "/preview", produces: MediaType.TEXT_PLAIN })
    preview(): string {
        return "This is displayed rather than downloaded";
    }
    //end::inline[]
}
