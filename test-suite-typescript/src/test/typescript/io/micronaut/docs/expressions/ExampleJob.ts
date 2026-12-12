import { Requires } from "java:io.micronaut.context.annotation";
import { OneObject } from "java:io.micronaut.context.typescript";
//tag::imports[]
import { Scheduled } from "java:io.micronaut.scheduling.annotation";
import { Singleton } from "java:jakarta.inject";
//end::imports[]

@Requires({ property: "spec.name", value: "ExampleJobTest" })
//tag::clazz[]
@Singleton
@OneObject
export class ExampleJob {
    private jobRan = false;
    private paused = true;


    @Scheduled({
        fixedRate: "1s",
        condition: "#{!this.isPaused()}" }) // <1>
    run(): void {
        console.log("Job Running");
        this.jobRan = true;
    }

    isPaused(): boolean {
        return this.paused;
    } // <2>

    hasJobRun(): boolean {
        return this.jobRan;
    }

    unpause(): void {
        this.paused = false;
    }

    pause(): void {
        this.paused = true;
    }

}
//end::clazz[]
