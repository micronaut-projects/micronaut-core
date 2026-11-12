/*
 * Copyright 2017-2026 original authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.micronaut.http.browser

import io.micronaut.annotation.processing.test.AbstractTypeElementSpec
import spock.lang.Requires
import spock.lang.TempDir

import java.nio.file.Files
import java.nio.file.Path

/**
 * The client for the browser that the build writes from the routes of a controller.
 */
class BrowserClientVisitorSpec extends AbstractTypeElementSpec {

    private static final String TYPES = '''
package books;

import io.micronaut.core.annotation.Introspected;
import io.micronaut.core.annotation.Nullable;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.annotation.*;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

@Introspected
record Author(String name, @Nullable String born) {
}

enum Format {
    HARDBACK, PAPERBACK
}
'''

    private static final String CONTROLLER = TYPES + '''
@Introspected
record Book(String title, int pages, Author author, List<String> tags, Format format, Optional<Double> rating) {
}

@Controller("/books")
class BookController {
    @Get("/{title}")
    @Nullable
    Book find(String title) {
        return null;
    }

    @Get("/search{?query,page}")
    List<Book> search(String query, @Nullable Integer page) {
        return List.of();
    }

    @Get("/by-author")
    CompletableFuture<List<Book>> byAuthor(@QueryValue("author-name") String author, HttpRequest<?> request, @Header("X-Trace") String trace) {
        return CompletableFuture.completedFuture(List.of());
    }

    @Post
    Book save(@Body Book book) {
        return book;
    }

    @Put("/{title}/rating")
    HttpResponse<Book> rate(String title, double rating, String comment) {
        return HttpResponse.ok();
    }

    @Delete("/{title}")
    @Status(HttpStatus.NO_CONTENT)
    void remove(String title) {
    }

    @Get("/{title}/label")
    @Produces("text/plain")
    String label(String title) {
        return title;
    }

    @Get("/stats")
    Map<String, Integer> stats() {
        return Map.of();
    }

    @Get("/{title}/summary")
    String summary(String title) {
        return title;
    }

    @Get(value = "/arrivals", produces = "text/event-stream")
    org.reactivestreams.Publisher<io.micronaut.http.sse.Event<Book>> arrivals(@QueryValue @Nullable String since) {
        return reactor.core.publisher.Flux.empty();
    }

    @Get("/sales")
    @jakarta.annotation.security.RolesAllowed({"ADMIN", "SALES"})
    Map<String, Integer> sales() {
        return Map.of();
    }

    @Get(value = "/ticks", produces = "text/event-stream")
    reactor.core.publisher.Flux<String> ticks() {
        return reactor.core.publisher.Flux.empty();
    }

    @io.micronaut.http.annotation.Error(IllegalStateException.class)
    HttpResponse<String> failed(IllegalStateException e) {
        return HttpResponse.serverError(e.getMessage());
    }
}
'''

    // The same controller after a change: a property of the book has another name, and a book is found by a number
    private static final String CHANGED = TYPES + '''
@Introspected
record Book(String title, int pageCount, Author author, List<String> tags, Format format, Optional<Double> rating) {
}

@Controller("/books")
class BookController {
    @Get("/{id}")
    @Nullable
    Book find(long id) {
        return null;
    }
}
'''

    private static final String PAGE = '''
import { book, configure, HttpError, type Book } from "./server";

configure({ baseUrl: "https://example.com" });

export async function title(name: string): Promise<string> {
    const found: Book | null = await book.find(name);
    return found === null ? "none" : `${found.title} (${found.pages}) by ${found.author.name}`;
}

export async function failed(): Promise<number> {
    try {
        await book.stats();
        return 0;
    } catch (e) {
        return e instanceof HttpError ? e.status : -1;
    }
}
'''

    @TempDir
    Path directory

    void "a function is written for each route, and an interface for each type a route names"() {
        when:
        String client = client(CONTROLLER)

        then: "a class of the server is an interface of its properties, a nullable one says so, and an enum is its names"
        client.contains('''\
export interface Author {
    name: string;
    born: string | null;
}
''')
        client.contains('''\
export interface Book {
    title: string;
    pages: number;
    author: Author;
    tags: string[];
    format: "HARDBACK" | "PAPERBACK";
    rating: number | null;
}
''')

        and: "the routes of a controller are the functions of an object named after it"
        client.contains("export const book = {")

        and: "a path variable is part of the path, and a result that may be missing is null for 404"
        client.contains('''\
    /** GET /books/{title} */
    find(title: string): Promise<Book | null> {
        return request("GET", `/books/${encodeURIComponent(String(title))}`, undefined, undefined, "json", true);
    }''')

        and: "the query of a template, and a query value by the name the server gives it"
        client.contains('''\
    search(query: string, page: number | null): Promise<Book[]> {
        return request("GET", `/books/search`, { query, page }, undefined, "json", false);
    }''')
        client.contains('''\
    byAuthor(author: string): Promise<Book[]> {
        return request("GET", `/books/by-author`, { "author-name": author }, undefined, "json", false);
    }''')

        and: "a body, and the parameters the server reads from the body where none is marked as it"
        client.contains('''\
    save(book: Book): Promise<Book> {
        return request("POST", `/books`, undefined, book, "json", false);
    }''')
        client.contains('''\
    rate(title: string, rating: number, comment: string): Promise<Book> {
        return request("PUT", `/books/${encodeURIComponent(String(title))}/rating`, undefined, { rating, comment }, "json", false);
    }''')

        and: "nothing to read, text, and a map"
        client.contains('''\
    remove(title: string): Promise<void> {
        return request("DELETE", `/books/${encodeURIComponent(String(title))}`, undefined, undefined, "none", false);
    }''')
        client.contains('''\
    label(title: string): Promise<string> {
        return request("GET", `/books/${encodeURIComponent(String(title))}/label`, undefined, undefined, "text", false);
    }''')
        client.contains("    stats(): Promise<Record<string, number>> {")

        and: "a string is read as text even where the route says JSON, since Micronaut writes it as it is"
        client.contains('''\
    summary(title: string): Promise<string> {
        return request("GET", `/books/${encodeURIComponent(String(title))}/summary`, undefined, undefined, "text", false);
    }''')

        and: "a route that publishes server-sent events is something to iterate, with what an event carries read as JSON or as text"
        client.contains('''\
    /** GET /books/arrivals, as server-sent events */
    arrivals(since: string | null): AsyncGenerator<ServerEvent<Book>, void, undefined> {
        return events("GET", `/books/arrivals`, { since }, "json");
    }''')
        client.contains('''\
    ticks(): AsyncGenerator<ServerEvent<string>, void, undefined> {
        return events("GET", `/books/ticks`, undefined, "text");
    }''')

        and: "what a route asks of who calls it is said where a developer reads it"
        client.contains("    /** GET /books/sales. Secured: ADMIN, SALES */\n    sales(): Promise<Record<string, number>> {")

        and: "a handler of errors is no route"
        !client.contains("failed(")

        and: "the part that sends a request comes with it"
        client.contains("export function configure(options: ClientOptions): void {")
        client.contains("unauthorized?: () => boolean | Promise<boolean>;")
        client.contains("export class HttpError extends Error {")
    }

    void "a property has the name it has in JSON"() {
        when:
        String client = client('''
package books;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import io.micronaut.core.annotation.Introspected;
import io.micronaut.http.annotation.*;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

@Introspected
record Book(String title,
            @JsonProperty("page-count") int pageCount,
            @JsonIgnore String shelfMark) {
}

@Introspected
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
record Loan(String bookTitle, String dueOn, @JsonProperty("by") String borrowerName) {
}

@Controller("/books")
class BookController {
    @Get("/{title}")
    Book find(String title) {
        return null;
    }

    @Get("/{title}/loan")
    Loan loan(String title) {
        return null;
    }
}
''')

        then: "a name an annotation gives, quoted where it is no identifier, and a property that JSON leaves out"
        client.contains('''\
export interface Book {
    title: string;
    "page-count": number;
}
''')

        and: "the naming of a class, which a name given to one property goes before"
        client.contains('''\
export interface Loan {
    book_title: string;
    due_on: string;
    by: string;
}
''')
    }

    void "the client is also written to the directory an option names"() {
        when:
        client(CONTROLLER, ["-A" + BrowserClientVisitor.DIRECTORY_OPTION + "=" + directory.resolve("frontend/src")])

        then:
        Files.readString(directory.resolve("frontend/src/server.ts")).contains("export const book = {")
    }

    @Requires({ System.getProperty("micronaut.typescript.tsc") })
    void "a page compiles against the client, and no longer does when the controller changes under it"() {
        given:
        Files.writeString(directory.resolve("tsconfig.json"), '''
{ "compilerOptions": { "target": "es2023", "module": "esnext", "moduleResolution": "bundler", "strict": true,
  "noEmit": true, "lib": ["es2023", "dom"], "types": [] }, "include": ["*.ts"] }
''')
        Files.writeString(directory.resolve("page.ts"), PAGE)

        when: "the page is compiled against the client of the controller it was written for"
        Files.writeString(directory.resolve("server.ts"), client(CONTROLLER))
        List<String> errors = compile()

        then:
        errors == []

        when: "the controller changes: a property is renamed, a parameter has another type, and a route is gone"
        Files.writeString(directory.resolve("server.ts"), client(CHANGED))
        errors = compile()

        then: "each is an error in the page, at the line that relied on it"
        errors.size() == 3
        errors.any { it.contains("page.ts(7,") && it.contains("Argument of type 'string' is not assignable to parameter of type 'number'") }
        errors.any { it.contains("page.ts(8,") && it.contains("Property 'pages' does not exist on type 'Book'") }
        errors.any { it.contains("page.ts(13,") && it.contains("Property 'stats' does not exist") }
    }

    private String client(String source, List<String> options = []) {
        ClassLoader classLoader = options.empty ? buildClassLoader("books.BookController", source) : buildWithOptions(source, options)
        URL written = classLoader.getResources(BrowserClientVisitor.RESOURCE).toList().find { it.path.endsWith(BrowserClientVisitor.RESOURCE) }
        assert written != null: "No client was written"
        return written.text
    }

    private ClassLoader buildWithOptions(String source, List<String> options) {
        def files = newJavaParser(options).generate("books.BookController", source)
        return new io.micronaut.annotation.processing.test.JavaFileObjectClassLoader(files)
    }

    private io.micronaut.annotation.processing.test.JavaParser newJavaParser(List<String> options) {
        return new io.micronaut.annotation.processing.test.JavaParser() {
            @Override
            protected Set<String> getCompilerOptions() {
                Set<String> all = new LinkedHashSet<>(super.getCompilerOptions())
                all.addAll(options)
                return all
            }
        }
    }

    private List<String> compile() {
        Process process = new ProcessBuilder(System.getProperty("micronaut.typescript.tsc"), "-p", directory.toString(), "--pretty", "false")
            .redirectErrorStream(true)
            .start()
        String output = process.inputStream.text
        process.waitFor()
        return output.readLines().findAll { it.contains("error TS") }
    }
}
