// tag::test[]
import { describe, expect, it } from "vitest";
import { inject } from "micronaut/test"; // <1>
import { Book, BookNotFound, Library } from "./books";
import { BookClient, StrictBookClient } from "./clients";

describe("the library", () => {
    it("finds a book", () => {
        const library = inject(Library); // <2>
        expect(library.find("Dune").label()).toBe("Dune (412)");
    });

    it("says which book it does not have", () => {
        expect(() => inject(Library).find("Ulysses")).toThrow(BookNotFound);
    });

    it("answers over HTTP", async () => { // <3>
        const book = await inject(BookClient).find("Dune");
        expect(book).toBeInstanceOf(Book);
        expect(book?.label()).toBe("Dune (412)");
    });
});
// end::test[]

describe("the library over HTTP", () => {
    it("answers 404 for a book it does not have", async () => {
        expect(await inject(BookClient).find("Ulysses")).toBeNull();
        expect(await inject(StrictBookClient).find("Ulysses")).toBeNull();
    });

    it("returns a shelf as a plain object of books", async () => {
        const shelf = await inject(BookClient).shelf("classics");
        expect(shelf.name).toBe("classics");
        expect(shelf.books.map((book) => book.label())).toEqual(["Dune (412)", "Emma (474)"]);
        expect(Object.getPrototypeOf(shelf)).toBe(Object.prototype);
    });

    it("finds a book later", async () => {
        await expect(inject(Library).findLater("Emma")).resolves.toBeInstanceOf(Book);
        await expect(inject(Library).findLater("Ulysses")).rejects.toThrow("no book called Ulysses");
    });
});
