import { ApplicationContext } from "java:io.micronaut.context";
import { Property, Requires } from "java:io.micronaut.context.annotation";
import { HttpRequest, HttpResponse } from "java:io.micronaut.http";
import { Controller, Get, Post } from "java:io.micronaut.http.annotation";
import { HttpClient } from "java:io.micronaut.http.client";
import { Client } from "java:io.micronaut.http.client.annotation";
import { Refreshable } from "java:io.micronaut.runtime.context.scope";
import { RefreshEvent } from "java:io.micronaut.runtime.context.scope.refresh";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { PostConstruct } from "java:jakarta.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";

// tag::weatherService[]
@Refreshable // <1>
export class WeatherService {
    private forecast!: string;

    @PostConstruct
    init(): void {
        this.forecast = "Scattered Clouds " + new Date().toISOString(); // <2>
    }

    latestForecast(): string {
        return this.forecast;
    }
}
// end::weatherService[]

@Requires({ property: "spec.name", value: "RefreshEventSpec" })
@Controller("/weather")
export class WeatherController {
    @Inject
    private weatherService!: WeatherService;
    @Inject
    private applicationContext!: ApplicationContext;

    @Get("/forecast")
    index(): HttpResponse<Map<string, string>> {
        const map = new Map<string, string>();
        map.set("forecast", this.weatherService.latestForecast());
        return HttpResponse.ok(map);
    }

    @Post("/evict")
    evict(): HttpResponse<Map<string, string>> {
        // tag::publishEvent[]
        this.applicationContext.publishEvent(new RefreshEvent());
        // end::publishEvent[]
        const map = new Map<string, string>();
        map.set("msg", "OK");
        return HttpResponse.ok(map);
    }
}

@Property({ name: "spec.name", value: "RefreshEventSpec" })
@MicronautTest
export class RefreshEventSpec {

    @Inject
    @Client("/")
    private client!: HttpClient;

    @Test
    async publishingARefreshEventDestroysBeanWithRefreshableScope(): Promise<void> {
        const firstResponse = await this.fetchForecast();

        Assertions.assertTrue(firstResponse!.includes("{\"forecast\":\"Scattered Clouds"));

        const secondResponse = await this.fetchForecast();

        Assertions.assertEquals(firstResponse, secondResponse);

        const response = await this.evictForecast();

        Assertions.assertEquals("{\"msg\":\"OK\"}", response);

        let thirdResponse = await this.fetchForecast();
        const deadline = Date.now() + 5000;
        while (thirdResponse === secondResponse && Date.now() < deadline) {
            await new Promise(resolve => setTimeout(resolve, 100));
            thirdResponse = await this.fetchForecast();
        }

        Assertions.assertNotEquals(thirdResponse, secondResponse);
        Assertions.assertTrue(thirdResponse!.includes("\"forecast\":\"Scattered Clouds"));
    }

    private fetchForecast() {
        return this.client.retrieve(HttpRequest.GET("/weather/forecast"));
    }

    private evictForecast() {
        return this.client.retrieve(HttpRequest.POST("/weather/evict", new Map<string, string>()));
    }
}
