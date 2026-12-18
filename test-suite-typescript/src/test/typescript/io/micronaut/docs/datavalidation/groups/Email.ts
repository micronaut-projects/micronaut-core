//tag::clazz[]
import { Introspected } from "java:io.micronaut.core.annotation";
import { NotBlank } from "java:jakarta.validation.constraints";
import { FinalValidation } from "./FinalValidation";

@Introspected
export class Email {
    @NotBlank // <1>
    subject: string = "";

    @NotBlank({ groups: FinalValidation }) // <2>
    recipient: string = "";
}
//end::clazz[]
