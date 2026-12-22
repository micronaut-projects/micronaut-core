import dataclasses
from dataclasses import dataclass
from enum import Enum
from typing import Annotated, Optional, Protocol

from micronaut.context.annotation import Requires
from micronaut.core.annotation import Introspected, ReflectiveAccess
from micronaut.context.python.scope import ContextPooled
from micronaut.data.annotation import GeneratedValue, Id, MappedEntity
from micronaut.data.jdbc.annotation import JdbcRepository
from micronaut.data.model.query.builder.sql import Dialect
from micronaut.data.repository import CrudRepository
from micronaut.http.annotation import Controller, Get
from micronaut.json import JsonMapper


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


# a value with a collection, which can change in place
@ReflectiveAccess
@Introspected
@dataclass
class Shelf:
    name: str
    tags: list[str]


# a value with an attribute a Java Optional is assigned to
@ReflectiveAccess
@Introspected
@dataclass
class Loan:
    reader: str
    book: ShelvedBook | None


# a DTO projection of the entity
@Introspected
@dataclass
class ShelvedBookSummary:
    title: str
    pages: int


@Requires(property="spec.name", value="HandedOverEntitySpec")
@JdbcRepository(dialect=Dialect.H2)
class ShelvedBookRepository(CrudRepository[ShelvedBook, int], Protocol):
    def findByTitle(self, title: str) -> ShelvedBook: ...

    def findByPagesGreaterThan(self, pages: int) -> list[ShelvedBookSummary]: ...


def _projection(repository) -> str:
    summaries = repository.findByPagesGreaterThan(0)
    return "|".join([
        ",".join(sorted({type(s).__name__ for s in summaries})),
        str(all(isinstance(s, ShelvedBookSummary) for s in summaries)),
        str(sorted(dataclasses.asdict(s)["title"] for s in summaries)),
        str(sum(s.pages for s in summaries)),
    ])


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
    # a list that fails beyond 64 reads, the first batch: a hand-over of all of it fails, cheaply
    many = java.type("micronaut.docs.data.CountingList")(repository.findAll().get(0), 128, 64)
    first = next(iter(many))
    return f"{type(first).__name__}|{many.getReads() <= 64}"


def _write_back(repository) -> str:
    books = repository.findAll()
    first = books[0]
    original = first.pages
    first.pages = original + 1
    # Java sets the value the copy was made with back on the wrapper
    books.get(0).setPages(original)
    return str(books[0].pages - original)


def _two_properties(repository) -> str:
    books = repository.findAll()
    book = books[0]
    original = book.pages
    # Java sets one property on the wrapper, then Python writes another on the copy
    books.get(0).setPages(original + 99)
    book.title = book.title + "*"
    return str(books[0].pages - original)


def _python_then_java(repository) -> str:
    books = repository.findAll()
    book = books[0]
    original = book.pages
    # Python writes a property on the copy, which a pooled context no longer reuses, then Java sets the same
    # property on the wrapper
    book.pages = original + 1
    fresh = books[0] is not book
    books.get(0).setPages(original + 2)
    return f"{books[0].pages - original}|{fresh}"


def _mutable(mapper) -> str:
    import java
    shelves = java.type("java.util.ArrayList")()
    shelves.add(mapper.readValue('{"name":"a","tags":["t"]}', Shelf))
    before = len(shelves[0].tags)
    # Java appends to the list the wrapper holds, which stays the same list
    java.type("micronaut.docs.data.HandOverProbes").append(shelves.get(0), "tags", "u")
    return f"{before}|{len(shelves[0].tags)}"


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


def _unchanged(repository) -> str:
    import copy
    import json
    import pickle
    book = next(b for b in repository.findAll() if b.title == "A")
    equal = ShelvedBook(book.id, book.title, book.pages, book.status)
    # the object keeps its own attributes only: it compares, serializes and copies as one Python made
    return "|".join([
        str(vars(book) == vars(equal)),
        json.dumps({k: v for k, v in vars(book).items() if k != "status"}, sort_keys=True),
        str(pickle.loads(pickle.dumps(book)) == equal),
        str(vars(copy.copy(book)) == vars(equal)),
    ])


def _collected(repository) -> str:
    import gc
    import time
    import java
    references = java.type("java.lang.ref.WeakReference")
    system = java.type("java.lang.System")
    books = repository.findAll()
    index = next(i for i, b in enumerate(books) if b.title == "A")
    book = books[index]
    wrapper = references(books.get(index))
    del books
    for _ in range(100):
        gc.collect()
        system.gc()
        if wrapper.get() is None:
            break
        time.sleep(0.02)
    # Python still holds the object, which does not keep its wrapper: a write reaches no wrapper, and Java wraps
    # the object anew to save it
    book.pages += 7
    repository.update(book)
    return f"{wrapper.get() is None}|{repository.findById(book.id).orElse(None).pages}"


# A route that runs in the context the entities' Python objects were created in, and one that runs in a
# pooled context, which is handed copies of those objects
@Requires(property="spec.name", value="HandedOverEntitySpec")
@Controller("/handed-over")
class HandedOverController:
    def __init__(self, books: ShelvedBookRepository, mapper: JsonMapper):
        self.books = books
        self.mapper = mapper

    @Get("/optional/{bookId}")
    def optional(self, bookId: int) -> str:
        return _optional(self.books, bookId)

    # the Java Optional of a repository method, returned as it is: its value, or a 404 when it is empty
    @Get("/found/{bookId}")
    def found(self, bookId: int) -> ShelvedBook | None:
        return self.books.findById(bookId)

    @Get("/found-optional/{bookId}")
    def found_optional(self, bookId: int) -> Optional[ShelvedBook]:
        return self.books.findById(bookId)

    @Get("/found-unhinted/{bookId}")
    def found_unhinted(self, bookId: int):
        return self.books.findById(bookId)

    @Get("/loan/{bookId}")
    def loan(self, bookId: int) -> Loan:
        return Loan("R", self.books.findById(bookId))

    @Get("/describe")
    def describe(self) -> str:
        return _describe(self.books.findAll())

    @Get("/async-describe")
    async def async_describe(self) -> str:
        return _describe(self.books.findAll())

    @Get("/projection")
    def projection(self) -> str:
        return _projection(self.books)

    @Get("/async-projection")
    async def async_projection(self) -> str:
        return _projection(self.books)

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

    @Get("/write-back")
    def write_back(self) -> str:
        return _write_back(self.books)

    @Get("/mutable")
    def mutable(self) -> str:
        return _mutable(self.mapper)

    @Get("/python-then-java")
    def python_then_java(self) -> str:
        return _python_then_java(self.books)

    @Get("/two-properties")
    def two_properties(self) -> str:
        return _two_properties(self.books)

    @Get("/kept")
    def kept(self) -> str:
        return _kept(self.books)

    @Get("/unchanged")
    def unchanged(self) -> str:
        return _unchanged(self.books)

    @Get("/collected")
    def collected(self) -> str:
        return _collected(self.books)


@Requires(property="spec.name", value="HandedOverEntitySpec")
@Controller("/handed-over-pooled")
@ContextPooled
class PooledHandedOverController:
    def __init__(self, books: ShelvedBookRepository, mapper: JsonMapper):
        self.books = books
        self.mapper = mapper

    @Get("/optional/{bookId}")
    def optional(self, bookId: int) -> str:
        return _optional(self.books, bookId)

    # the Java Optional of a repository method, returned as it is: its value, or a 404 when it is empty
    @Get("/found/{bookId}")
    def found(self, bookId: int) -> ShelvedBook | None:
        return self.books.findById(bookId)

    @Get("/found-optional/{bookId}")
    def found_optional(self, bookId: int) -> Optional[ShelvedBook]:
        return self.books.findById(bookId)

    @Get("/found-unhinted/{bookId}")
    def found_unhinted(self, bookId: int):
        return self.books.findById(bookId)

    @Get("/loan/{bookId}")
    def loan(self, bookId: int) -> Loan:
        return Loan("R", self.books.findById(bookId))

    @Get("/describe")
    def describe(self) -> str:
        return _describe(self.books.findAll())

    @Get("/async-describe")
    async def async_describe(self) -> str:
        return _describe(self.books.findAll())

    @Get("/projection")
    def projection(self) -> str:
        return _projection(self.books)

    @Get("/async-projection")
    async def async_projection(self) -> str:
        return _projection(self.books)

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

    @Get("/write-back")
    def write_back(self) -> str:
        return _write_back(self.books)

    @Get("/mutable")
    def mutable(self) -> str:
        return _mutable(self.mapper)

    @Get("/python-then-java")
    def python_then_java(self) -> str:
        return _python_then_java(self.books)

    @Get("/two-properties")
    def two_properties(self) -> str:
        return _two_properties(self.books)

    @Get("/kept")
    def kept(self) -> str:
        return _kept(self.books)

    @Get("/unchanged")
    def unchanged(self) -> str:
        return _unchanged(self.books)

    @Get("/collected")
    def collected(self) -> str:
        return _collected(self.books)
