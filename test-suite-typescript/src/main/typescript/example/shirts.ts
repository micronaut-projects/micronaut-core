import { Controller, Get } from "java:io.micronaut.http.annotation";
import { Serdeable } from "java:io.micronaut.serde.annotation";

// Enums whose members are not their names in JavaScript, and a route that takes and returns them

export enum Fit {
    SLIM = "slim",
    LOOSE = "loose-fit"
}

export enum Grade {
    FIRST = 1,
    SECOND
}

export type Cut = "regular" | "extra-long";

@Serdeable
export class Shirt {
    constructor(readonly fit: Fit, readonly grade: Grade) {
    }
}

@Controller("/shirts")
export class ShirtController {
    @Get("/{fit}/{grade}")
    find(fit: Fit, grade: Grade): Shirt {
        return new Shirt(fit, grade);
    }

    @Get("/cuts/{cut}")
    longer(cut: Cut): Cut[] {
        return cut === "regular" ? ["regular", "extra-long"] : ["extra-long"];
    }
}
