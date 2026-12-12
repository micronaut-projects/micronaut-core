import { OneObject } from "java:io.micronaut.context.typescript";
import { Bulkhead, TimeLimit } from "java:io.micronaut.retry.annotation";
import { Singleton } from "java:jakarta.inject";

// The work on a report ends when the test says so: Java's example keeps a future for each, and this a promise.
// The service keeps that work, so it is one object: a call that waited for a place goes on with a thread of the
// blocking executor, which a bean with an object on every loop would answer on whichever loop is next.
@Singleton
@OneObject
export class ReportService {

    private readonly work = new Map<string, (done: string) => void>();

    // tag::bulkhead[]
    @Bulkhead({ maxConcurrent: "2" }) // <1>
    async render(report: string): Promise<string> { // <2>
        // ...
    // end::bulkhead[]
        return this.started(report);
    }

    // tag::named[]
    @Bulkhead({ name: "archive", maxConcurrent: "1", maxWait: "5s" }) // <1>
    async store(report: string): Promise<string> {
        // ...
    // end::named[]
        return this.started(report);
    }

    // tag::named[]

    @Bulkhead({ name: "archive", maxConcurrent: "1", maxWait: "5s" }) // <2>
    async load(report: string): Promise<string> {
        // ...
    // end::named[]
        return this.started(report);
    }

    // tag::limit[]
    @TimeLimit("200ms") // <1>
    async export(report: string): Promise<string> { // <2>
        // ...
    // end::limit[]
        return this.started(report);
    }

    // A method that is not async answers on its thread, which a time limit refuses
    @TimeLimit("200ms")
    title(report: string): string {
        return report;
    }

    isStarted(report: string): boolean {
        return this.work.has(report);
    }

    finish(report: string): void {
        this.work.get(report)!(report + " done");
    }

    private started(report: string): Promise<string> {
        return new Promise(resolve => this.work.set(report, resolve));
    }
}
