import { PostConstruct, PreDestroy } from "java:jakarta.annotation";
import { Singleton } from "java:jakarta.inject";
import { OneObject } from "java:io.micronaut.context.typescript";
import { HttpRequest, MutableHttpResponse } from "java:io.micronaut.http";
import { Controller, Get, QueryValue, RequestFilter, ResponseFilter, ServerFilter } from "java:io.micronaut.http.annotation";
import { ServerRequestContext } from "java:io.micronaut.http.context";
import { RequestAware, RequestScope } from "java:io.micronaut.runtime.http.scope";
import { TaskExecutors } from "java:io.micronaut.scheduling";
import { ExecuteOn } from "java:io.micronaut.scheduling.annotation";

/** What the requests that ended left, kept by one object whichever event loop served them. */
@Singleton
@OneObject
export class Ended {
    private readonly lines: string[] = [];
    private made = 0;

    next(): number {
        return ++this.made;
    }

    add(line: string): void {
        this.lines.push(line);
    }

    all(): string[] {
        return [...this.lines];
    }
}

// tag::scope[]
@RequestScope // <1>
export class Visit {
    private readonly notes: string[] = [];
    private tenant = "nobody";
    private readonly number: number;

    constructor(private readonly ended: Ended) {
        this.number = ended.next();
    }

    @PostConstruct
    begin(): void { // <2>
        const request = ServerRequestContext.currentRequest().orElseThrow();
        this.tenant = request.getHeaders().get("x-tenant") ?? "nobody";
    }

    note(text: string): void {
        this.notes.push(text);
    }

    @PreDestroy
    end(): void { // <3>
        this.ended.add(`${this.tenant}: ${this.notes.join(", ")}`);
    }
    // end::scope[]

    who(): string {
        return this.tenant;
    }

    id(): number {
        return this.number;
    }

    noted(): string[] {
        return [...this.notes];
    }
// tag::scope[]
}
// end::scope[]

// tag::aware[]
@RequestScope
export class Caller implements RequestAware {
    private agent = "unknown";

    setRequest(request: HttpRequest<any>): void { // <1>
        this.agent = request.getHeaders().get("user-agent") ?? "unknown";
    }
    // end::aware[]

    browser(): string {
        return this.agent;
    }
// tag::aware[]
}
// end::aware[]

// tag::using[]
@Singleton
export class Prices {
    constructor(private readonly visit: Visit) { // <1>
    }

    async of(article: string, wait: number): Promise<string> {
        this.visit.note(`asked for ${article}`);
        await new Promise((resolve) => setTimeout(resolve, wait));
        this.visit.note(`priced ${article}`); // <2>
        return `${article} for ${this.visit.who()}`;
    }
}
// end::using[]

@ServerFilter("/visits/**")
export class VisitFilter {
    constructor(private readonly visit: Visit) {
    }

    @RequestFilter
    came(request: HttpRequest<any>): void {
        this.visit.note(`came for ${request.getPath()}`);
    }

    @ResponseFilter
    went(response: MutableHttpResponse<any>): void {
        response.header("x-visit", String(this.visit.id()));
        response.header("x-notes", this.visit.noted().join("; "));
    }
}

@Controller("/visits")
export class VisitController {
    constructor(private readonly visit: Visit, private readonly prices: Prices, private readonly ended: Ended, private readonly caller: Caller) {
    }

    @Get("/who")
    who(): string {
        return this.visit.who();
    }

    @Get("/price/{article}")
    async price(article: string, @QueryValue({ defaultValue: "5" }) wait: number): Promise<string> {
        const before = this.visit.id();
        const price = await this.prices.of(article, wait);
        this.visit.note(before === this.visit.id() ? "same visit" : "another visit");
        return price;
    }

    // tag::worker[]
    @Get("/stock/{article}")
    @ExecuteOn(TaskExecutors.BLOCKING) // <1>
    stock(article: string): string {
        this.visit.note(`counted ${article}`);
        return `${article} for ${this.visit.who()}, visit ${this.visit.id()}`;
    }
    // end::worker[]

    @Get("/agent")
    agent(): string {
        return this.caller.browser();
    }

    @Get("/ended")
    left(): string[] {
        return this.ended.all();
    }
}
