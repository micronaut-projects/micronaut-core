import { Body, Controller, Get, Post, QueryValue } from "java:io.micronaut.http.annotation";
// tag::routes[]
import { Checked } from "micronaut";
import { z } from "zod";

export const Draft = z.object({
    title: z.string().min(1),
    language: z.string().length(2).default("en"), // <1>
});
export type Draft = z.infer<typeof Draft>;

const Limit = z.coerce.number().int().min(1).max(50).default(10); // <2>

@Controller("/drafts")
export class DraftController {

    @Post("/")
    save(@Body @Checked(Draft) draft: Draft): Draft {
        return draft;
    }

    @Get("/")
    list(@QueryValue @Checked(Limit) limit: number): string {
        return `at most ${limit}`;
    }
}
// end::routes[]
