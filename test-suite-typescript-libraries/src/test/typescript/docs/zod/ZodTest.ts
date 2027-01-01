import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { EmbeddedServer } from "java:io.micronaut.runtime.server";
import { Assertions, Test } from "java:org.junit.jupiter.api";

@MicronautTest
export class ZodTest {
    constructor(private readonly server: EmbeddedServer) {}

    @Test
    async aBodyIsWhatTheSchemaAnswersWith(): Promise<void> {
        const saved = await this.save({ title: "Dune", unknown: true });
        Assertions.assertEquals(200, saved.status);
        Assertions.assertEquals('{"title":"Dune","language":"en"}', await saved.text());
    }

    @Test
    async aBodyTheSchemaRefusesIsABadRequest(): Promise<void> {
        const refused = await this.save({ title: "", language: "english" });
        Assertions.assertEquals(400, refused.status);
        const { _embedded: { errors } } = await refused.json() as { _embedded: { errors: { path: string }[] } };
        Assertions.assertEquals("draft.title,draft.language", errors.map((error) => error.path).join(","));
    }

    @Test
    async aQueryValueIsConverted(): Promise<void> {
        const list = async (query: string) => {
            const response = await fetch(`${this.server.getURL()}/drafts${query}`);
            return response.ok ? await response.text() : String(response.status);
        };
        Assertions.assertEquals("at most 10", await list(""));
        Assertions.assertEquals("at most 5", await list("?limit=5"));
        Assertions.assertEquals("400", await list("?limit=500"));
    }

    private save(draft: unknown): Promise<Response> {
        return fetch(`${this.server.getURL()}/drafts`, {
            method: "POST",
            headers: { "content-type": "application/json" },
            body: JSON.stringify(draft),
        });
    }
}
