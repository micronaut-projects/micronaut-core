import dataclasses
from dataclasses import dataclass
from enum import Enum
from typing import Annotated, Protocol

from micronaut.context.annotation import Requires
from micronaut.context.python.scope import ContextPooled
from micronaut.data.annotation import GeneratedValue, Id, MappedEntity
from micronaut.data.jdbc.annotation import JdbcRepository
from micronaut.data.model.query.builder.sql import Dialect
from micronaut.data.repository import CrudRepository
from micronaut.http.annotation import Controller, Get


class ShelfStatus(Enum):
    TO_READ = "to_read"
    DONE = "done"


@MappedEntity("shelved_books")
@dataclass
class ShelvedBook:
    id: Annotated[int | None, Id, GeneratedValue]
    title: str
    pages: int
    status: ShelfStatus


@Requires(property="spec.name", value="HandedOverEntitySpec")
@JdbcRepository(dialect=Dialect.H2)
class ShelvedBookRepository(CrudRepository[ShelvedBook, int], Protocol):
    def findByTitle(self, title: str) -> ShelvedBook: ...


def _describe(books) -> str:
    iterated = [b for b in books]
    first, sliced = books[0], books[0:2]
    return "|".join([
        ",".join(sorted({type(b).__name__ for b in iterated} | {type(first).__name__} | {type(b).__name__ for b in sliced})),
        str(all(isinstance(b, ShelvedBook) for b in iterated)),
        str(sorted(dataclasses.asdict(b)["title"] for b in iterated)),
        str(sum(1 for b in books if b.status == ShelfStatus.DONE)),
        str(sum(1 for b in books if b.status is ShelfStatus.DONE)),
    ])


def _edit_all(repository) -> str:
    books = repository.findAll()
    for b in books:
        b.title = b.title + "!"
        b.pages += 1
    repository.updateAll(books)
    return str(sorted((b.title, b.pages) for b in repository.findAll()))


def _optional(repository, book_id: int) -> str:
    found = repository.findById(book_id)
    book = found.orElse(None)
    same = found.get()
    thrown = found.orElseThrow()
    got = found.orElseGet(lambda: None)
    seen = []
    found.ifPresent(seen.append)
    book.title = book.title + "?"
    # the JavaBean accessors of the wrapper still answer on the Python object
    aliases = book.getPages() == book.pages
    book.setPages(book.pages + 100)
    repository.update(book)
    missing = repository.findById(-1)
    return "|".join([
        ",".join(sorted({type(b).__name__ for b in (book, same, thrown, got, seen[0])})),
        str(dataclasses.asdict(book)["pages"]),
        repository.findById(book_id).orElse(None).title,
        str(aliases and repository.findById(book_id).orElse(None).pages == book.pages),
        str(missing.orElse(None) is None),
        str(missing.orElseGet(lambda: "empty")),
    ])


def _direct(repository) -> str:
    saved = repository.save(ShelvedBook(None, "D", 40, ShelfStatus.TO_READ))
    found = repository.findByTitle("D")
    found.pages += 1
    found.status = ShelfStatus.DONE
    updated = repository.update(found)
    again = repository.findByTitle("D")
    return "|".join([
        ",".join(sorted({type(b).__name__ for b in (saved, found, updated, again)})),
        str(saved.id is not None and saved.id == again.id),
        str(dataclasses.asdict(again)["pages"]),
        str(again.status is ShelfStatus.DONE),
        str(again.getPages() == again.pages),
    ])


def _refresh(repository) -> str:
    books = repository.findAll()
    before = books[0].pages
    # through the Java wrapper the list holds, not the handed-over object
    books.get(0).setPages(before + 1000)
    return str(books[0].pages - before)


def _early_exit(repository) -> str:
    import java
    # a list Java holds in constant space: handing all of it over would exhaust the heap
    many = java.type("java.util.Collections").nCopies(200_000_000, repository.findAll().get(0))
    first = next(iter(many))
    return type(first).__name__


def _kept(repository) -> str:
    import gc
    import time
    import java
    references = java.type("java.lang.ref.WeakReference")
    system = java.type("java.lang.System")
    books = repository.findAll()
    # a loop over the same list reads the same objects again
    same = [b for b in books][0] is [b for b in books][0]
    wrapper = references(books.get(0))
    del books
    for _ in range(100):
        gc.collect()
        system.gc()
        if wrapper.get() is None:
            break
        time.sleep(0.02)
    # the objects handed over do not keep the wrappers of a result that is no longer used
    return f"{same}|{wrapper.get() is None}"


# A route that runs in the context the entities' Python objects were created in, and one that runs in a
# pooled context, which is handed copies of those objects
@Requires(property="spec.name", value="HandedOverEntitySpec")
@Controller("/handed-over")
class HandedOverController:
    def __init__(self, books: ShelvedBookRepository):
        self.books = books

    @Get("/optional/{bookId}")
    def optional(self, bookId: int) -> str:
        return _optional(self.books, bookId)

    @Get("/describe")
    def describe(self) -> str:
        return _describe(self.books.findAll())

    @Get("/edit-all")
    def edit_all(self) -> str:
        return _edit_all(self.books)

    @Get("/direct")
    def direct(self) -> str:
        return _direct(self.books)

    @Get("/refresh")
    def refresh(self) -> str:
        return _refresh(self.books)

    @Get("/early-exit")
    def early_exit(self) -> str:
        return _early_exit(self.books)

    @Get("/kept")
    def kept(self) -> str:
        return _kept(self.books)


@Requires(property="spec.name", value="HandedOverEntitySpec")
@Controller("/handed-over-pooled")
@ContextPooled
class PooledHandedOverController:
    def __init__(self, books: ShelvedBookRepository):
        self.books = books

    @Get("/optional/{bookId}")
    def optional(self, bookId: int) -> str:
        return _optional(self.books, bookId)

    @Get("/describe")
    def describe(self) -> str:
        return _describe(self.books.findAll())

    @Get("/edit-all")
    def edit_all(self) -> str:
        return _edit_all(self.books)

    @Get("/direct")
    def direct(self) -> str:
        return _direct(self.books)

    @Get("/refresh")
    def refresh(self) -> str:
        return _refresh(self.books)

    @Get("/early-exit")
    def early_exit(self) -> str:
        return _early_exit(self.books)

    @Get("/kept")
    def kept(self) -> str:
        return _kept(self.books)
