var __decorate = (this && this.__decorate) || function (decorators, target, key, desc) {
    var c = arguments.length, r = c < 3 ? target : desc === null ? desc = Object.getOwnPropertyDescriptor(target, key) : desc, d;
    if (typeof Reflect === "object" && typeof Reflect.decorate === "function") r = Reflect.decorate(decorators, target, key, desc);
    else for (var i = decorators.length - 1; i >= 0; i--) if (d = decorators[i]) r = (c < 3 ? d(r) : c > 3 ? d(target, key, r) : d(target, key)) || r;
    return c > 3 && r && Object.defineProperty(target, key, r), r;
};
var __param = (this && this.__param) || function (paramIndex, decorator) {
    return function (target, key) { decorator(target, key, paramIndex); }
};
import { Singleton, Named } from "java:jakarta.inject";
import { Controller, Get, PathVariable } from "java:io.micronaut.http.annotation";
// Module state: every context that loads this module has its own copy
let served = 0;
export function servedCount() {
    return served;
}
let BookService = class BookService {
    books;
    audit;
    constructor(books, audit) {
        this.books = books;
        this.audit = audit;
    }
    find(id) {
        return this.books.findById(id);
    }
    async title(id) {
        const book = await this.books.findById(id);
        this.audit.push(`title ${id}`);
        return book ? book.title.toUpperCase() : "none";
    }
    async slowTitle(id, delay) {
        await new Promise(resolve => setTimeout(resolve, delay.toMillis()));
        return this.title(id);
    }
};
BookService = __decorate([
    Singleton,
    __param(1, Named("audit"))
], BookService);
export { BookService };
let BookController = class BookController {
    service;
    constructor(service) {
        this.service = service;
    }
    show(id) {
        served++;
        return this.service.find(id);
    }
    title(id) {
        served++;
        return this.service.title(id);
    }
};
__decorate([
    Get("/{id}"),
    __param(0, PathVariable)
], BookController.prototype, "show", null);
__decorate([
    Get("/{id}/title"),
    __param(0, PathVariable)
], BookController.prototype, "title", null);
BookController = __decorate([
    Controller("/books")
], BookController);
export { BookController };
//# sourceMappingURL=books.js.map