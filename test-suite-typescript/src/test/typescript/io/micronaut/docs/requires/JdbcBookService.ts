import { Requires } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";
import { SQLException } from "java:java.sql";
import { DataSource } from "java:javax.sql";
import { Book } from "./Book";
import { BookService } from "./BookService";

// tag::requires[]
@Singleton
@Requires({ beans: DataSource })
@Requires({ property: "datasource.url" })
export class JdbcBookService implements BookService {

    readonly dataSource: DataSource;

    constructor(dataSource: DataSource) {
        this.dataSource = dataSource;
    }

// end::requires[]

    findBook(title: string): Book | null {
        try {
            const connection = this.dataSource.getConnection();
            try {
                const ps = connection.prepareStatement("select * from books where title = ?");
                ps.setString(1, title);
                const rs = ps.executeQuery();
                if (rs.next()) {
                    return new Book(rs.getString("title"));
                }
            } finally {
                connection.close();
            }
        } catch (e) {
            if (e instanceof SQLException) {
                return null;
            }
            throw e;
        }
        return null;
    }
}
