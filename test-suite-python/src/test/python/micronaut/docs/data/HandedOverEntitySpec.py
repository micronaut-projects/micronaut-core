import json
from typing import Annotated

import java
from jakarta.inject import Inject
from micronaut.context.annotation import Property
from micronaut.http import HttpRequest
from micronaut.http.client import HttpClient
from micronaut.http.client.annotation import Client
from micronaut.http.client.exceptions import HttpClientResponseException
from micronaut.test.extensions.junit5.annotation import MicronautTest
from org.junit.jupiter.api import Test

from .HandedOverEntityRepository import ShelfStatus, ShelvedBook, ShelvedBookRepository

HttpStatus = java.type("io.micronaut.http.HttpStatus")


# The entities of a Java collection that Python iterates or indexes, the content of a Java Optional, and the
# entity a repository method returns are handed over as their Python objects (plain attribute reads,
# dataclasses.asdict, isinstance), and the attributes Python writes on them reach the Java wrappers, so that
# saving the collection or the entity saves the writes.
# :test-suite-python:test --tests "*HandedOverEntitySpec*"
@MicronautTest(transactional=False)
@Property(name="spec.name", value="HandedOverEntitySpec")
@Property(name="micronaut.python.pool.enabled", value="true")
@Property(name="micronaut.python.pool.size", value="2")
@Property(name="datasources.default.url", value="jdbc:h2:mem:handedOver;LOCK_TIMEOUT=10000;DB_CLOSE_ON_EXIT=FALSE")
@Property(name="datasources.default.schema-generate", value="CREATE_DROP")
@Property(name="datasources.default.dialect", value="H2")
class HandedOverEntitySpec:
    books: Annotated[ShelvedBookRepository, Inject] = None
    client: Annotated[HttpClient, Inject, Client("/")] = None

    def _seed(self):
        self.books.deleteAll()
        self.books.save(ShelvedBook(None, "A", 10, ShelfStatus.DONE))
        self.books.save(ShelvedBook(None, "B", 20, ShelfStatus.TO_READ))
        self.books.save(ShelvedBook(None, "C", 30, ShelfStatus.DONE))

    def _check_describe(self, path):
        self._seed()
        for _ in range(3):
            description = self.client.toBlocking().retrieve(f"{path}/describe")
            assert description == "ShelvedBook|True|['A', 'B', 'C']|2|2", description

    def _check_async_describe(self, path):
        self._seed()
        for _ in range(3):
            description = self.client.toBlocking().retrieve(f"{path}/async-describe")
            assert description == "ShelvedBook|True|['A', 'B', 'C']|2|2", description

    def _check_projection(self, path, route):
        self._seed()
        for _ in range(3):
            projected = self.client.toBlocking().retrieve(f"{path}/{route}")
            assert projected == "ShelvedBookSummary|True|['A', 'B', 'C']|60", projected

    def _check_edit_all(self, path):
        self._seed()
        edited = self.client.toBlocking().retrieve(f"{path}/edit-all")
        assert edited == "[('A!', 11), ('B!', 21), ('C!', 31)]", edited

    def _check_direct(self, path):
        self._seed()
        described = self.client.toBlocking().retrieve(f"{path}/direct")
        assert described == "ShelvedBook|True|41|True|True", described

    def _check_refresh(self, path):
        self._seed()
        refreshed = self.client.toBlocking().retrieve(f"{path}/refresh")
        assert refreshed == "1000", refreshed

    def _check_early_exit(self, path):
        self._seed()
        first = self.client.toBlocking().retrieve(f"{path}/early-exit")
        assert first == "ShelvedBook|True", first

    def _check_kept(self, path):
        self._seed()
        kept = self.client.toBlocking().retrieve(f"{path}/kept")
        assert kept == "True|True", kept

    def _check_unchanged(self, path):
        self._seed()
        unchanged = self.client.toBlocking().retrieve(f"{path}/unchanged")
        assert unchanged == 'True|{"id": %d, "pages": 10, "title": "A"}|True|True' % self.books.findByTitle("A").id, unchanged

    def _check_collected(self, path):
        self._seed()
        collected = self.client.toBlocking().retrieve(f"{path}/collected")
        assert collected == "True|17", collected

    def _check_write_back(self, path):
        self._seed()
        written = self.client.toBlocking().retrieve(f"{path}/write-back")
        assert written == "0", written

    def _check_two_properties(self, path):
        self._seed()
        read = self.client.toBlocking().retrieve(f"{path}/two-properties")
        assert read == "99", read

    def _check_python_then_java(self, path):
        self._seed()
        read = self.client.toBlocking().retrieve(f"{path}/python-then-java")
        # a pooled context hands over a new copy after Python wrote on one; otherwise the object is the same
        assert read == f"2|{path.endswith('-pooled')}", read

    def _check_mutable(self, path):
        mutable = self.client.toBlocking().retrieve(f"{path}/mutable")
        assert mutable == "1|2", mutable

    def _check_optional(self, path):
        self._seed()
        book = self.books.findAll()[0]
        described = self.client.toBlocking().retrieve(f"{path}/optional/{book.id}")
        assert described == f"ShelvedBook|{book.pages + 100}|{book.title}?|True|True|empty", described

    def _status(self, uri):
        try:
            return self.client.toBlocking().exchange(HttpRequest.GET(uri)).getStatus()
        except HttpClientResponseException as e:
            return e.getResponse().getStatus()

    def _check_returned_optional(self, path):
        self._seed()
        book = self.books.findByTitle("A")
        missing = book.id + 1000
        # a route that returns the Java Optional of a repository method answers as a Java route does: the value
        # of a present Optional, and a 404 for an empty one, never an empty entity
        answered = []
        for route in ("found", "found-optional", "found-unhinted"):
            found = json.loads(self.client.toBlocking().retrieve(f"{path}/{route}/{book.id}"))
            answered.append((route, found.get("id"), found.get("title"), found.get("pages")))
            answered.append((route, self._status(f"{path}/{route}/{missing}").getCode()))
        # an attribute of a Python object a Java Optional is assigned to holds its value, or None
        loan = json.loads(self.client.toBlocking().retrieve(f"{path}/loan/{book.id}"))
        loaned = loan.get("book") or {}
        answered.append(("loan", loan.get("reader"), loaned.get("id"), loaned.get("title"), loaned.get("pages")))
        answered.append(("loan", json.loads(self.client.toBlocking().retrieve(f"{path}/loan/{missing}"))))
        expected = []
        for route in ("found", "found-optional", "found-unhinted"):
            expected.append((route, book.id, "A", 10))
            expected.append((route, 404))
        expected.append(("loan", "R", book.id, "A", 10))
        expected.append(("loan", {"reader": "R"}))
        assert answered == expected, answered

    @Test
    def aReturnedOptionalIsItsValueOrNotFound(self) -> None:
        self._check_returned_optional("/handed-over")

    @Test
    def aReturnedOptionalIsItsValueOrNotFoundInAPooledContext(self) -> None:
        self._check_returned_optional("/handed-over-pooled")

    @Test
    def optionalEntityIsAPythonObject(self) -> None:
        self._check_optional("/handed-over")

    @Test
    def optionalEntityIsAPythonObjectInAPooledContext(self) -> None:
        self._check_optional("/handed-over-pooled")

    @Test
    def iteratedEntitiesArePythonObjects(self) -> None:
        self._check_describe("/handed-over")

    @Test
    def iteratedEntitiesArePythonObjectsInAPooledContext(self) -> None:
        self._check_describe("/handed-over-pooled")

    @Test
    def entitiesIteratedInAnAsyncRouteArePythonObjects(self) -> None:
        self._check_async_describe("/handed-over")

    @Test
    def entitiesIteratedInAnAsyncRouteArePythonObjectsInAPooledContext(self) -> None:
        self._check_async_describe("/handed-over-pooled")

    @Test
    def projectedDtosArePythonObjects(self) -> None:
        self._check_projection("/handed-over", "projection")

    @Test
    def projectedDtosArePythonObjectsInAPooledContext(self) -> None:
        self._check_projection("/handed-over-pooled", "projection")

    @Test
    def projectedDtosArePythonObjectsInAnAsyncRoute(self) -> None:
        self._check_projection("/handed-over", "async-projection")

    @Test
    def projectedDtosArePythonObjectsInAnAsyncRouteInAPooledContext(self) -> None:
        self._check_projection("/handed-over-pooled", "async-projection")

    @Test
    def writesToIteratedEntitiesAreSaved(self) -> None:
        self._check_edit_all("/handed-over")

    @Test
    def writesToIteratedEntitiesAreSavedFromAPooledContext(self) -> None:
        self._check_edit_all("/handed-over-pooled")

    @Test
    def directlyReturnedEntityIsAPythonObject(self) -> None:
        self._check_direct("/handed-over")

    @Test
    def directlyReturnedEntityIsAPythonObjectInAPooledContext(self) -> None:
        self._check_direct("/handed-over-pooled")

    @Test
    def aJavaWriteToTheWrapperIsReadByTheNextHandOver(self) -> None:
        self._check_refresh("/handed-over")

    @Test
    def aJavaWriteToTheWrapperIsReadByTheNextHandOverInAPooledContext(self) -> None:
        self._check_refresh("/handed-over-pooled")

    @Test
    def aLoopThatStopsEarlyHandsOverFewElements(self) -> None:
        self._check_early_exit("/handed-over")

    @Test
    def aLoopThatStopsEarlyHandsOverFewElementsInAPooledContext(self) -> None:
        self._check_early_exit("/handed-over-pooled")

    @Test
    def handedOverObjectsDoNotKeepAnUnusedResult(self) -> None:
        self._check_kept("/handed-over")

    @Test
    def handedOverObjectsDoNotKeepAnUnusedResultInAPooledContext(self) -> None:
        self._check_kept("/handed-over-pooled")

    @Test
    def handedOverObjectsKeepTheirOwnAttributesOnly(self) -> None:
        self._check_unchanged("/handed-over")

    @Test
    def handedOverObjectsKeepTheirOwnAttributesOnlyInAPooledContext(self) -> None:
        self._check_unchanged("/handed-over-pooled")

    @Test
    def anObjectWhoseWrapperWasCollectedIsWrappedAnew(self) -> None:
        self._check_collected("/handed-over")

    @Test
    def anObjectWhoseWrapperWasCollectedIsWrappedAnewInAPooledContext(self) -> None:
        self._check_collected("/handed-over-pooled")

    @Test
    def aJavaWriteAfterAPythonWriteIsRead(self) -> None:
        self._check_write_back("/handed-over")

    @Test
    def aJavaWriteAfterAPythonWriteIsReadInAPooledContext(self) -> None:
        self._check_write_back("/handed-over-pooled")

    @Test
    def aCollectionJavaChangesInPlaceIsRead(self) -> None:
        self._check_mutable("/handed-over")

    @Test
    def aCollectionJavaChangesInPlaceIsReadInAPooledContext(self) -> None:
        self._check_mutable("/handed-over-pooled")

    @Test
    def aJavaWriteToOnePropertyAndAPythonWriteToAnotherAreRead(self) -> None:
        self._check_two_properties("/handed-over")

    @Test
    def aJavaWriteToOnePropertyAndAPythonWriteToAnotherAreReadInAPooledContext(self) -> None:
        self._check_two_properties("/handed-over-pooled")

    @Test
    def aJavaWriteAfterAPythonWriteToTheSamePropertyIsRead(self) -> None:
        self._check_python_then_java("/handed-over")

    @Test
    def aJavaWriteAfterAPythonWriteToTheSamePropertyIsReadInAPooledContext(self) -> None:
        self._check_python_then_java("/handed-over-pooled")
