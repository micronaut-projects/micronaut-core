import { Requires } from "java:io.micronaut.context.annotation";
import { Throwable } from "java:java.lang";
import { Singleton } from "java:jakarta.inject";

// A report that is written later: the test completes it, and the route cancels it.
export class Report {
    readonly text: Promise<string>;
    cancelled = false;
    // how often the report was asked for: the test asks first, the route after it
    requests = 0;
    private resolve!: (text: string) => void;
    private reject!: (reason: Error) => void;

    constructor() {
        this.text = new Promise<string>((resolve, reject) => {
            this.resolve = resolve;
            this.reject = reject;
        });
    }

    complete(text: string): void {
        this.resolve(text);
    }

    cancel(): void {
        this.cancelled = true;
        this.reject(new Error("cancelled"));
    }
}

// What became of a response: the failure, or null
class Outcome {
    readonly failure: Promise<Throwable | null>;
    complete!: (failure: Throwable | null) => void;

    constructor() {
        this.failure = new Promise<Throwable | null>(resolve => {
            this.complete = resolve;
        });
    }
}

@Requires({ property: "spec.name", value: "ReportRoutesTest" })
@Singleton
export class Reports {
    private readonly pending = new Map<string, Report>();
    private readonly outcomes = new Map<string, Outcome>();

    generate(id: string): Report {
        let report = this.pending.get(id);
        if (report === undefined) {
            report = new Report();
            this.pending.set(id, report);
        }
        report.requests++;
        return report;
    }

    completed(id: string, failure: Throwable | null): void {
        this.outcomeOf(id).complete(failure);
    }

    outcome(id: string): Promise<Throwable | null> {
        return this.outcomeOf(id).failure;
    }

    private outcomeOf(id: string): Outcome {
        let outcome = this.outcomes.get(id);
        if (outcome === undefined) {
            outcome = new Outcome();
            this.outcomes.set(id, outcome);
        }
        return outcome;
    }
}
