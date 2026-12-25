//tag::imports[]
import { Writable } from "java:io.micronaut.core.io";
import { MediaType } from "java:io.micronaut.http";
import { Controller, Get } from "java:io.micronaut.http.annotation";
//end::imports[]

//tag::clazz[]
@Controller("/template")
export class TemplateController {
    private readonly template = "Dear $firstName $lastName. Nice to meet you."; // <1>

    @Get({ value: "/welcome", produces: MediaType.TEXT_PLAIN })
    render(): Writable { // <2>
        return new Letter(this.template, { // <3>
            firstName: "Fred",
            lastName: "Flintstone"
        });
    }
}

export class Letter implements Writable.Required {
    constructor(private readonly template: string, private readonly model: Record<string, string>) {
    }

    writeTo(out: any): void {
        out.write(this.template.replace(/\$(\w+)/g, (_, name) => this.model[name]));
    }
}
//end::clazz[]
