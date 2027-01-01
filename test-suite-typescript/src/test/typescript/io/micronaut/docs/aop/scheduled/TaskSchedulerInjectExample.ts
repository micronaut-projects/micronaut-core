import { TaskExecutors, TaskScheduler } from "java:io.micronaut.scheduling";
import { Inject, Named } from "java:jakarta.inject";

export class TaskSchedulerInjectExample {
    // tag::inject[]
    @Inject
    @Named(TaskExecutors.SCHEDULED)
    taskScheduler!: TaskScheduler;
    // end::inject[]
}
