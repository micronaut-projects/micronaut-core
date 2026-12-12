import { HttpHeaders, HttpResponse, MediaType } from "java:io.micronaut.http";
import { Controller, Get } from "java:io.micronaut.http.annotation";

@Controller("/download")
export class DownloadController {
    // tag::class[]
    @Get("/csv")
    downloadCsv(): HttpResponse<AsyncIterable<string>> {
        async function* data() {
            yield "data1,data2";
            yield "data3,data4";
        }
        return HttpResponse.ok(data())
            .header(HttpHeaders.CONTENT_DISPOSITION, 'attachment; filename="data.csv"')
            .contentType(MediaType.TEXT_PLAIN_TYPE);
    }
    // end::class[]
}
