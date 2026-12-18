package example.netty;

import io.micronaut.context.annotation.Factory;
import io.micronaut.context.annotation.Requires;
import jakarta.inject.Singleton;
import org.zalando.logbook.HttpRequest;
import org.zalando.logbook.HttpResponse;
import org.zalando.logbook.Logbook;
import org.zalando.logbook.Strategy;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * A logbook that keeps what it is given, for the test of the customizers of the guide.
 */
@Factory
@Requires(property = "spec.name", value = "LogbookNettyCustomizerTest")
public class LogbookFactory {

    @Singleton
    Entries entries() {
        return new Entries(new CopyOnWriteArrayList<>());
    }

    @Singleton
    Logbook logbook(Entries entries) {
        return new Logbook() {
            @Override
            public RequestWritingStage process(HttpRequest request) {
                entries.lines().add("request " + request.getMethod() + " " + request.getPath());
                return new RequestWritingStage() {
                    @Override
                    public ResponseProcessingStage write() {
                        return this;
                    }

                    @Override
                    public ResponseWritingStage process(HttpResponse response) throws IOException {
                        entries.lines().add("response " + response.getStatus());
                        return () -> {
                        };
                    }
                };
            }

            @Override
            public RequestWritingStage process(HttpRequest request, Strategy strategy) {
                return process(request);
            }
        };
    }

    /**
     * @param lines What was logged
     */
    public record Entries(List<String> lines) {
    }
}
