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

    private static final String FILES = TYPES + '''
@Controller("/forms")
class FormController {
    @Post("/login")
    @Consumes("application/x-www-form-urlencoded")
    void login(String name, @Nullable Integer code) {
    }

    @Post("/author")
    @Consumes("application/x-www-form-urlencoded")
    Author author(@Body Author author) {
        return author;
    }

    @Post("/upload")
    @Consumes("multipart/form-data")
    String upload(String title, io.micronaut.http.multipart.CompletedFileUpload cover,
                  org.reactivestreams.Publisher<io.micronaut.http.multipart.CompletedFileUpload> pages, byte[] raw) {
        return title;
    }

    @Post("/shout")
    @Consumes("text/plain")
    String shout(@Body String text) {
        return text;
    }

    @Post("/reverse")
    @Consumes("application/octet-stream")
    @Produces("application/octet-stream")
    byte[] reverse(@Body byte[] bytes) {
        return bytes;
    }

    @Get("/file")
    @Produces("application/pdf")
    java.io.InputStream file() {
        return null;
    }

    @Get("/authors")
    @Produces("application/x-json-stream")
    org.reactivestreams.Publisher<Author> authors(@QueryValue String options) {
        return null;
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
    format: Format;
    rating: number | null;
}
''')

        and: "the routes of a controller are the functions of an object named after it"
        client.contains("export const book = {")

        and: "a path variable is part of the path, and a result that may be missing is null for 404"
        client.contains('''\
    /** GET /books/{title} */
    find(title: string, options?: CallOptions): Promise<Book | null> {
        return request("GET", `/books/${encodeURIComponent(String(title))}`, undefined, undefined, "json", true, options);
    }''')

        and: "the query of a template, and a query value by the name the server gives it"
        client.contains('''\
    search(query: string, page: number | null, options?: CallOptions): Promise<Book[]> {
        return request("GET", `/books/search`, { query, page }, undefined, "json", false, options);
    }''')
        client.contains('''\
    byAuthor(author: string, options?: CallOptions): Promise<Book[]> {
        return request("GET", `/books/by-author`, { "author-name": author }, undefined, "json", false, options);
    }''')

        and: "a body, and the parameters the server reads from the body where none is marked as it"
        client.contains('''\
    save(book: Book, options?: CallOptions): Promise<Book> {
        return request("POST", `/books`, undefined, book, "json", false, options);
    }''')
        client.contains('''\
    rate(title: string, rating: number, comment: string, options?: CallOptions): Promise<Book> {
        return request("PUT", `/books/${encodeURIComponent(String(title))}/rating`, undefined, { rating, comment }, "json", false, options);
    }''')

        and: "nothing to read, text, and a map"
        client.contains('''\
    remove(title: string, options?: CallOptions): Promise<void> {
        return request("DELETE", `/books/${encodeURIComponent(String(title))}`, undefined, undefined, "none", false, options);
    }''')
        client.contains('''\
    label(title: string, options?: CallOptions): Promise<string> {
        return request("GET", `/books/${encodeURIComponent(String(title))}/label`, undefined, undefined, "text", false, options);
    }''')
        client.contains("    stats(options?: CallOptions): Promise<Record<string, number>> {")

        and: "a string is read as text even where the route says JSON, since Micronaut writes it as it is"
        client.contains('''\
    summary(title: string, options?: CallOptions): Promise<string> {
        return request("GET", `/books/${encodeURIComponent(String(title))}/summary`, undefined, undefined, "text", false, options);
    }''')

        and: "a route that publishes server-sent events is something to iterate, with what an event carries read as JSON or as text"
        client.contains('''\
    /** GET /books/arrivals, as server-sent events */
    arrivals(since: string | null, options?: EventOptions): AsyncGenerator<ServerEvent<Book>, void, undefined> {
        return events("GET", `/books/arrivals`, { since }, undefined, "json", options);
    }''')
        client.contains('''\
    ticks(options?: EventOptions): AsyncGenerator<ServerEvent<string>, void, undefined> {
        return events("GET", `/books/ticks`, undefined, undefined, "text", options);
    }''')

        and: "what a route asks of who calls it is said where a developer reads it"
        client.contains("    /** GET /books/sales. Secured: ADMIN, SALES */\n    sales(options?: CallOptions): Promise<Record<string, number>> {")

        and: "a handler of errors is no route"
        !client.contains("failed(")

        and: "the part that sends a request comes with it"
        client.contains("export function configure(options: ClientOptions): void {")
        client.contains("unauthorized?: () => boolean | Promise<boolean>;")
        client.contains("export class HttpError extends Error {")
    }

    void "a route that answers with a page gives the client the type of what the page is rendered from, and no function"() {
        when:
        String client = client(TYPES + '''
@Introspected
record Shelf(String name, List<Author> authors) {
}

@Controller("/")
class BookController {
    @Get("/")
    @io.micronaut.views.View("ShelfPage")
    Shelf page() {
        return null;
    }

    @Get("/names")
    List<String> names() {
        return List.of();
    }
}
''')

        then: "the page has the type of its props"
        client.contains('''\
export interface Shelf {
    name: string;
    authors: Author[];
}
''')

        and: "the route of the page is nothing to call, and the other route is"
        !client.contains("page(")
        !client.contains("Promise<Shelf>")
        client.contains("names(options?: CallOptions): Promise<string[]>")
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

    void "a class hierarchy, a generic class, a class written as a value, and one written into another"() {
        when:
        String client = client('''
package books;

import com.fasterxml.jackson.annotation.*;
import io.micronaut.core.annotation.Introspected;
import io.micronaut.core.annotation.Nullable;
import io.micronaut.http.annotation.*;
import java.util.List;

@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "kind")
@JsonSubTypes({
    @JsonSubTypes.Type(value = Paper.class, name = "paper"),
    @JsonSubTypes.Type(Audio.class)
})
interface Edition {
}

@Introspected
record Paper(int pages) implements Edition {
}

@Introspected
@JsonTypeName("audio-book")
record Audio(double hours, Duration length) implements Edition {
}

@Introspected
record Duration(int seconds) {
    @JsonValue
    String text() {
        return seconds + "s";
    }
}

@Introspected
record Page<T>(List<T> items, @Nullable T first, @Nullable Page<T> next) {
}

@Introspected
record Size(int width, int height) {
}

@Introspected
record Cover(String title, @JsonUnwrapped(prefix = "cover_") Size size, Binding binding) {
}

enum Binding {
    @JsonProperty("hard") HARD, SOFT
}

@Controller("/books")
class BookController {
    @Get("/editions")
    List<Edition> editions() {
        return null;
    }

    @Get("/titles")
    Page<String> titles() {
        return null;
    }

    @Get("/pages")
    Page<Cover> pages() {
        return null;
    }
}
''')

        then: "a union of the subclasses, each with the property that tells it from the others"
        client.contains("export type Edition = Paper | Audio;\n")
        client.contains('''\
export interface Paper {
    kind: "paper";
    pages: number;
}
''')
        client.contains('''\
export interface Audio {
    kind: "audio-book";
    hours: number;
    length: string;
}
''')
        client.contains("editions(options?: CallOptions): Promise<Edition[]> {")

        and: "a generic class with its type variable, named with what it is used with"
        client.contains('''\
export interface Page<T> {
    items: T[];
    first: T | null;
    next: Page<T> | null;
}
''')
        client.contains("titles(options?: CallOptions): Promise<Page<string>> {")
        client.contains("pages(options?: CallOptions): Promise<Page<Cover>> {")

        and: "the properties of an object written into another, and a constant by the name JSON has for it"
        client.contains('''\
export interface Cover {
    title: string;
    cover_width: number;
    cover_height: number;
    binding: Binding;
}
''')
        client.contains('export type Binding = "hard" | "SOFT";')
    }

    void "a WebSocket is a function that opens it"() {
        expect:
        client(LOANS + '''
@io.micronaut.core.annotation.Introspected
record Said(String text) {
}

@io.micronaut.websocket.annotation.ServerWebSocket("/chat/{topic}/{user}")
class ChatServerWebSocket {
    @io.micronaut.websocket.annotation.OnOpen
    void open(String topic, String user, io.micronaut.websocket.WebSocketSession session) {
    }

    @io.micronaut.websocket.annotation.OnMessage
    void message(String topic, Said said, io.micronaut.websocket.WebSocketSession session) {
    }
}
''').contains('''\
/** The routes of ChatServerWebSocket. */
export const chat = {
    /** WebSocket /chat/{topic}/{user} */
    connect(topic: string, user: string): Socket<Said> {
        return connect(`/chat/${encodeURIComponent(topic)}/${encodeURIComponent(user)}`);
    }
};
''')
    }

    void "an option names controllers of libraries whose routes are in the client"() {
        when: "a controller on the class path, by its name, beside one that is compiled"
        String client = client(LOANS, ["-A" + BrowserClientVisitor.INCLUDE_OPTION + "=" + LibraryController.name])

        then:
        client.contains("export const loan = {")
        client.contains('''\
/** The routes of LibraryController. */
export const library = {
    /** GET /library/{title} */
    find(title: string, options?: CallOptions): Promise<string> {
''')

        when: "and by its package"
        client = this.client(LOANS, ["-A" + BrowserClientVisitor.INCLUDE_OPTION + "=" + LibraryController.package.name + ".*"])

        then:
        client.contains("export const library = {")
    }

    private static final String LOANS = '''
package books;

import io.micronaut.http.annotation.*;

@Controller("/loans")
class LoanController {
    @Get("/{id}")
    String find(String id) {
        return id;
    }
}
'''

    void "an option says how the application names properties in JSON"() {
        when:
        String client = client('''
package books;

import io.micronaut.core.annotation.Introspected;
import io.micronaut.http.annotation.*;

@Introspected
record Loan(String bookTitle, int daysLeft) {
}

@Controller("/books")
class BookController {
    @Get("/loan")
    Loan loan() {
        return null;
    }
}
''', ["-A" + BrowserClientVisitor.NAMING_OPTION + "=SNAKE_CASE"])

        then:
        client.contains('''\
export interface Loan {
    book_title: string;
    days_left: number;
}
''')
    }

    void "a route takes a form, a form with files, text and bytes, and returns bytes and a stream of JSON"() {
        when:
        String client = client(FILES)

        then: "a form, of the parameters and of an object"
        client.contains('''\
    login(name: string, code: number | null, options?: CallOptions): Promise<void> {
        return request("POST", `/forms/login`, undefined, form({ name, code }), "none", false, options);
    }''')
        client.contains('''\
    author(author: Author, options?: CallOptions): Promise<Author> {
        return request("POST", `/forms/author`, undefined, form(author), "json", false, options);
    }''')

        and: "files among the parts of a form"
        client.contains('''\
    upload(title: string, cover: Blob, pages: Blob[], raw: Blob, options?: CallOptions): Promise<string> {
        return request("POST", `/forms/upload`, undefined, multipart({ title, cover, pages, raw }), "text", false, options);
    }''')

        and: "text and bytes as a body, and bytes as a result"
        client.contains('''\
    shout(text: string, options?: CallOptions): Promise<string> {
        return request("POST", `/forms/shout`, undefined, plain(text, "text/plain"), "text", false, options);
    }''')
        client.contains('''\
    reverse(bytes: Blob, options?: CallOptions): Promise<Blob> {
        return request("POST", `/forms/reverse`, undefined, bytes, "blob", false, options);
    }''')
        client.contains("    file(options?: CallOptions): Promise<Blob> {")

        and: "a stream of JSON, and a parameter of the name the options have otherwise"
        client.contains('''\
    /** GET /forms/authors, as a stream of JSON */
    authors(options: string, _options?: CallOptions): AsyncGenerator<Author, void, undefined> {
        return values("GET", `/forms/authors`, { options }, undefined, _options);
    }''')

        and: "the routes of a controller whose name the client has for itself"
        client.contains("export const formRoutes = {")
    }

    @Requires({ System.getProperty("micronaut.typescript.tsc") })
    void "a page uploads files and reads bytes with the client"() {
        given:
        Files.writeString(directory.resolve("tsconfig.json"), '''
{ "compilerOptions": { "target": "es2023", "module": "esnext", "moduleResolution": "bundler", "strict": true,
  "noEmit": true, "lib": ["es2023", "dom"], "types": [] }, "include": ["*.ts"] }
''')
        Files.writeString(directory.resolve("server.ts"), client(FILES))
        Files.writeString(directory.resolve("page.ts"), '''
import { configure, formRoutes } from "./server";

configure({ timeout: 5000 });

export async function send(input: HTMLInputElement, stop: AbortSignal): Promise<number> {
    const files = Array.from(input.files ?? []);
    await formRoutes.upload("Dune", files[0], files, new Blob(["raw"]), { signal: stop, headers: { "X-Trace": "1" }, timeout: 60000 });
    const reversed = await formRoutes.reverse(new Blob(["abc"]));
    for await (const author of formRoutes.authors("all")) {
        console.log(author.name);
    }
    return reversed.size;
}
''')

        expect:
        compile() == []
    }

    void "the client is also written to the directory an option names"() {
        when:
        client(CONTROLLER, ["-A" + BrowserClientVisitor.DIRECTORY_OPTION + "=" + directory.resolve("frontend/src")])

        then:
        Files.readString(directory.resolve("frontend/src/server.ts")).contains("export const book = {")

        when: "it is written again as it was"
        Path written = directory.resolve("frontend/src/server.ts")
        java.nio.file.attribute.FileTime before = java.nio.file.attribute.FileTime.fromMillis(1_000_000_000_000L)
        Files.setLastModifiedTime(written, before)
        client(CONTROLLER, ["-A" + BrowserClientVisitor.DIRECTORY_OPTION + "=" + directory.resolve("frontend/src")])

        then: "the file is left as it is, so that what watches the sources of the front end sees no change"
        Files.getLastModifiedTime(written) == before
    }

    private static final String NAMES = '''
package books;

import io.micronaut.http.annotation.*;
import java.util.List;

@Controller("/users")
class UserController {
    @Get("/{user-id}")
    String find(@PathVariable("user-id") String userId) {
        return userId;
    }

    @Get("/search")
    List<String> search(String in, @QueryValue("the \\"name\\"") String function) {
        return List.of();
    }

    @Post("/{id}/notes")
    String note(String id, String delete, String request) {
        return id;
    }

    @Get("/list")
    List<String> list() {
        return List.of();
    }

    @Get("/list/{page}")
    List<String> list(int page) {
        return List.of();
    }

    @Get("/counts")
    Counts counts() {
        return null;
    }
}

class Counts extends java.util.HashMap<String, Integer> {
}
'''

    void "the names the server binds a route from are names of TypeScript in the client, and overloads are functions of their own"() {
        when:
        String client = client(NAMES)

        then: "a variable of the path that is no name of TypeScript"
        client.contains("find(userId: string, options?: CallOptions): Promise<string> {")
        client.contains('`/users/${encodeURIComponent(String(userId))}`')

        and: "parameters named as words JavaScript keeps, and as a function of the client, with what the server knows them by"
        client.contains("search(in_: string, function_: string, options?: CallOptions): Promise<string[]> {")
        client.contains('{ in: in_, "the \\"name\\"": function_ }')
        client.contains("note(id: string, delete_: string, request_: string, options?: CallOptions): Promise<string> {")
        client.contains('{ delete: delete_, request: request_ }')

        and: "the overloads of a method"
        client.contains("    list(options?: CallOptions): Promise<string[]> {")
        client.contains("    list2(page: number, options?: CallOptions): Promise<string[]> {")

        and: "a map of a class of its own has the values the class gives the map"
        client.contains("counts(options?: CallOptions): Promise<Record<string, number>> {")
    }

    @Requires({ System.getProperty("micronaut.typescript.tsc") })
    void "a page compiles against a client of such names"() {
        given:
        Files.writeString(directory.resolve("tsconfig.json"), '''
{ "compilerOptions": { "target": "es2023", "module": "esnext", "moduleResolution": "bundler", "strict": true,
  "noEmit": true, "lib": ["es2023", "dom"], "types": [] }, "include": ["*.ts"] }
''')
        Files.writeString(directory.resolve("server.ts"), client(NAMES))
        Files.writeString(directory.resolve("page.ts"), '''
import { user } from "./server";

export async function names(): Promise<string> {
    const found = await user.find("u-1");
    const searched = await user.search("x", "y");
    await user.note("1", "d", "r");
    const all = [...await user.list(), ...await user.list2(2)];
    const counts = await user.counts();
    return found + searched.length + all.length + Object.keys(counts).length;
}
''')

        expect:
        compile() == []
    }

    void "a WebSocket met before any controller has the subtypes of what it is sent"() {
        expect:
        client('''
package books;

import io.micronaut.core.annotation.Introspected;
import io.micronaut.http.annotation.*;

@com.fasterxml.jackson.annotation.JsonTypeInfo(use = com.fasterxml.jackson.annotation.JsonTypeInfo.Id.NAME, property = "kind")
@com.fasterxml.jackson.annotation.JsonSubTypes({@com.fasterxml.jackson.annotation.JsonSubTypes.Type(value = Circle.class, name = "circle")})
interface Shape {
}

@Introspected
record Circle(double radius) implements Shape {
}

@io.micronaut.websocket.annotation.ServerWebSocket("/draw")
class DrawServerWebSocket {
    @io.micronaut.websocket.annotation.OnMessage
    void message(Shape shape, io.micronaut.websocket.WebSocketSession session) {
    }
}

@Controller("/books")
class BookController {
    @Get("/")
    String index() {
        return "";
    }
}
''').contains("export type Shape = Circle;")
    }

    void "an application whose routes are pages alone has the types of the pages"() {
        expect:
        client(TYPES + '''
@Introspected
record Shelf(String name) {
}

@Controller("/")
class BookController {
    @Get("/")
    @io.micronaut.views.View("ShelfPage")
    Shelf page() {
        return null;
    }
}
''').contains("export interface Shelf {")
    }

    void "letters in capitals that follow each other are one word, as Micronaut Serialization and Jackson write them"() {
        when:
        String client = client('''
package books;

import io.micronaut.core.annotation.Introspected;
import io.micronaut.http.annotation.*;

@Introspected
record Link(String pageURL, String urlParser) {
}

@Introspected
@tools.jackson.databind.annotation.JsonNaming(tools.jackson.databind.PropertyNamingStrategies.KebabCaseStrategy.class)
record Page(String pageURLText) {
}

@Controller("/books")
class BookController {
    @Get("/link")
    Link link() {
        return null;
    }

    @Get("/page")
    Page page() {
        return null;
    }
}
''', ["-A" + BrowserClientVisitor.NAMING_OPTION + "=SNAKE_CASE"])

        then:
        client.contains("    page_url: string;\n    url_parser: string;\n")
        // the kebab case of Jackson takes the last of the capitals for the start of the next word
        client.contains('    "page-url-text": string;\n')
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
