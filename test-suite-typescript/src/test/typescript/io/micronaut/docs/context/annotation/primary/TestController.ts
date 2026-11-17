import { Requires } from "java:io.micronaut.context.annotation";
import { Controller, Get } from "java:io.micronaut.http.annotation";
import { ColorPicker } from "./ColorPicker";

@Requires({ property: "spec.name", value: "primaryspec" })
// tag::clazz[]
@Controller("/testPrimary")
export class TestController {

    protected readonly colorPicker: ColorPicker;

    constructor(colorPicker: ColorPicker) { // <1>
        this.colorPicker = colorPicker;
    }

    @Get
    index(): string {
        return this.colorPicker.color();
    }
}
// end::clazz[]
