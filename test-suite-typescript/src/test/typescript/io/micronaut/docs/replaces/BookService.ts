import { Book } from "../requires/Book";

export interface BookService {
    findBook(title: string): Book | null;
}
