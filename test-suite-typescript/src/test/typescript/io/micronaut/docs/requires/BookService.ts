import { Book } from "./Book";

export interface BookService {
    findBook(title: string): Book | null;
}
