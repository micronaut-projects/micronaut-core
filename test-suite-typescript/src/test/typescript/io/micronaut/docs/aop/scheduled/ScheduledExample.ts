import { Scheduled } from "java:io.micronaut.scheduling.annotation";
import { Singleton } from "java:jakarta.inject";

@Singleton
export class ScheduledExample {

    // tag::fixedRate[]
    @Scheduled({ fixedRate: "5m" })
    everyFiveMinutes(): void {
        console.log("Executing everyFiveMinutes()");
    }
    // end::fixedRate[]

    // tag::fixedDelay[]
    @Scheduled({ fixedDelay: "5m" })
    fiveMinutesAfterLastExecution(): void {
        console.log("Executing fiveMinutesAfterLastExecution()");
    }
    // end::fixedDelay[]

    // tag::cron[]
    @Scheduled({ cron: "0 15 10 ? * MON" })
    everyMondayAtTenFifteenAm(): void {
        console.log("Executing everyMondayAtTenFifteenAm()");
    }
    // end::cron[]

    // tag::initialDelay[]
    @Scheduled({ initialDelay: "1m" })
    onceOneMinuteAfterStartup(): void {
        console.log("Executing onceOneMinuteAfterStartup()");
    }
    // end::initialDelay[]

    // tag::configured[]
    @Scheduled({ fixedRate: "${my.task.rate:5m}",
            initialDelay: "${my.task.delay:1m}" })
    configuredTask(): void {
        console.log("Executing configuredTask()");
    }
    // end::configured[]
}
