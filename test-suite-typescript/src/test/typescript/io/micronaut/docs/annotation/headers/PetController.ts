import { HttpResponse } from "java:io.micronaut.http";
import { Controller, Get, Header } from "java:io.micronaut.http.annotation";
import { Pet } from "../Pet";

@Controller("/pets")
export class PetController {

    @Get("/{name}")
    get(name: string, @Header("X-Pet-Client") clientId: string): HttpResponse<Pet> {
        const pet = new Pet(name, Number.parseInt(clientId));
        return HttpResponse.ok(pet)
                           .header("X-Pet-Client", clientId);
    }
}
