import { Controller, Get, Header, QueryValue } from "java:io.micronaut.http.annotation";

@Controller
export class ClientBindController {

    @Get("/client/bind")
    test(@Header("X-Metadata-Version") version: string): string {
        return version;
    }

    @Get("/client/authorized-resource{?name}")
    authorized(@QueryValue name: string | null): string {
        return "Hello, " + name;
    }
}
