//tag::clazz[]
import { Serdeable } from "java:io.micronaut.serde.annotation";
import { NotBlank } from "java:jakarta.validation.constraints";

@Serdeable
export class Email {
    @NotBlank // <1>
    subject: string = "";

    @NotBlank // <1>
    recipient: string = "";
}
//end::clazz[]
