import { Controller, Get } from "java:io.micronaut.http.annotation";

@Controller("/example/hello")
export class HelloController {
    @Get("/{name}")
    hello(name: string): string {
        return `Hello ${name} from TypeScript`;
    }
}
