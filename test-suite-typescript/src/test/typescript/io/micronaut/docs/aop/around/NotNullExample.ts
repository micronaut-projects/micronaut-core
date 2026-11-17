// tag::example[]
import { Singleton } from "java:jakarta.inject";
import { NotNull } from "./NotNull";

@Singleton
export class NotNullExample {

    @NotNull
    doWork(taskName: string | null): void {
        console.log("Doing job: " + taskName);
    }
}
// end::example[]
