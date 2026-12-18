import { Requires } from "java:io.micronaut.context.annotation";

//tag::imports[]
import { HttpStatus, MediaType } from "java:io.micronaut.http";
import { Consumes, Controller, Post } from "java:io.micronaut.http.annotation";
import { HttpStatusException } from "java:io.micronaut.http.exceptions";
import { CompletedFileUpload, PartData, StreamingFileUpload } from "java:io.micronaut.http.multipart";
import { TaskExecutors } from "java:io.micronaut.scheduling";
import { ExecuteOn } from "java:io.micronaut.scheduling.annotation";
import { Files } from "java:java.nio.file";
import type { bytes, int } from "micronaut";
//end::imports[]

@Requires({ property: "spec.name", value: "FormControllerTest" })
//tag::class[]
@Controller("/form")
export class FormController {
//end::class[]

    //tag::String[]
    @Consumes(MediaType.MULTIPART_FORM_DATA)
    @Post("/string")
    setUserName(userId: int, userName: string): string {
        if (!/^[a-z]+$/.test(userName)) {
            throw new HttpStatusException(HttpStatus.BAD_REQUEST, "Invalid username");
        }
        return `New user name for user ID ${userId}: ${userName}`;
    }
    //end::String[]

//tag::CompletedFileUpload[]
    @Consumes(MediaType.MULTIPART_FORM_DATA)
    @Post("/file-upload")
    @ExecuteOn(TaskExecutors.BLOCKING) // <1>
    fileUpload(userId: int, avatar: CompletedFileUpload): string {
        const tmp = Files.createTempFile("avatar" + userId, ".tmp");
        try {
            avatar.transferTo(tmp); // <2>

            return `Uploaded avatar for user ${userId}: ${Files.size(tmp)} bytes`;
        } finally {
            Files.delete(tmp);
        }
    }
//end::CompletedFileUpload[]

//tag::StreamingFileUpload[]
    @Consumes(MediaType.MULTIPART_FORM_DATA)
    @Post("/file-upload-streaming")
    @ExecuteOn(TaskExecutors.BLOCKING) // <1>
    streamingFileUpload(userId: int, avatar: StreamingFileUpload): string {
        const stream = avatar.asInputStream(); // <2>
        try {
            const count = stream.readAllBytes().length; // <3>
            return `Streamed avatar for user ${userId}: ${count} bytes`;
        } finally {
            stream.close();
        }
    }
//end::StreamingFileUpload[]

//tag::PublisherCompletedFileUpload[]
    @Consumes(MediaType.MULTIPART_FORM_DATA)
    @Post("/file-upload-completed-publisher")
    async fileUploadCompletedPublisher(userId: int, avatar: AsyncIterable<CompletedFileUpload>): Promise<string | null> {
        for await (const cfu of avatar) { // <1>
            return `Uploaded avatar for user ${userId}: ${cfu.getSize()} bytes`;
        }
        return null;
    }
//end::PublisherCompletedFileUpload[]

//tag::PublisherStreamingFileUpload[]
    @Consumes(MediaType.MULTIPART_FORM_DATA)
    @Post("/file-upload-streaming-publisher")
    async fileUploadStreamingPublisher(userId: int, avatar: AsyncIterable<StreamingFileUpload>): Promise<string | null> {
        const tmp = Files.createTempFile("upload", ".tmp"); // <1>
        try {
            for await (const sfu of avatar) {
                for await (const transferred of sfu.transferTo(tmp)) {
                }
                return `Streamed avatar for user ${userId}: ${Files.size(tmp)} bytes`; // <1>
            }
            return null;
        } finally {
            Files.deleteIfExists(tmp); // <1>
        }
    }
//end::PublisherStreamingFileUpload[]

//tag::PublisherPublisherBytes[]
    @Consumes(MediaType.MULTIPART_FORM_DATA)
    @Post("/publisher-publisher")
    async publisherPublisher(userId: int, avatar: AsyncIterable<AsyncIterable<bytes>>): Promise<string> {
        const lengths: number[] = [];
        for await (const p of avatar) {
            let length = 0;
            for await (const arr of p) {
                length += arr.length;
            }
            lengths.push(length);
        }
        return `Streamed avatars for user ${userId}: [${lengths.join(", ")}] bytes`;
    }
//end::PublisherPublisherBytes[]

//tag::PublisherPartData[]
    @Consumes(MediaType.MULTIPART_FORM_DATA)
    @Post("/publisher-part-data")
    async publisherPartData(userId: int, avatar: AsyncIterable<PartData>): Promise<string> {
        let lengths = 0;
        for await (const part of avatar) {
            try {
                lengths += part.getBytes().length;
            } finally {
                part.close();
            }
        }
        return `Streamed avatars for user ${userId}: ${lengths} bytes`;
    }
//end::PublisherPartData[]

//tag::endclass[]
}
//end::endclass[]
