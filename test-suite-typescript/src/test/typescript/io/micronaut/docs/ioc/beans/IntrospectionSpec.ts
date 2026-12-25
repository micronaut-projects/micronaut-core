import { BeanIntrospection, BeanWrapper } from "java:io.micronaut.core.beans";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Integer, String as JavaString } from "java:java.lang";
import { Clock } from "java:java.time";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { Business } from "./Business";
import { Delivery } from "./Delivery";
import { Greeter } from "./Greeter";
import { Manufacturer } from "./Manufacturer";
import { Person } from "./Person";
import { Shipment } from "./Shipment";
import { User } from "./User";
import { Vehicle } from "./Vehicle";

@MicronautTest
export class IntrospectionSpec {

    @Test
    testRetrieveInspection(): void {
        // tag::usage[]
        const introspection = BeanIntrospection.getIntrospection(Person); // <1>
        const person = introspection.instantiate("John"); // <2>

        const property = introspection.getProperty("name").orElseThrow(); // <3>
        property.set(person, "Fred"); // <4>
        const name = property.get(person); // <5>
        console.log("Hello " + name);
        // end::usage[]

        Assertions.assertEquals("Fred", name);
    }

    @Test
    testUser(): void {
        const introspection = BeanIntrospection.getIntrospection(User);
        const user = introspection.instantiate("Apple");
        const age = introspection.getProperty("age").orElseThrow();

        Assertions.assertEquals("Apple", introspection.getProperty("name").orElseThrow().get(user));
        Assertions.assertEquals(18, age.get(user));
        Assertions.assertEquals(2, introspection.getBeanProperties().size());
        age.set(user, 23);
        Assertions.assertEquals(23, age.get(user));
    }

    @Test
    testBeanWrapper(): void {
        // tag::wrapper[]
        const wrapper = BeanWrapper.getWrapper(new Person("Fred")); // <1>

        wrapper.setProperty("age", "20"); // <2>
        const newAge = wrapper.getRequiredProperty("age", Integer.TYPE); // <3>

        console.log("Person's age now " + newAge);
        // end::wrapper[]
        Assertions.assertEquals(20, newAge);
    }

    @Test
    testNullable(): void {
        const introspection = BeanIntrospection.getIntrospection(Manufacturer);
        const manufacturer = introspection.instantiate(null, "John");
        const property = introspection.getProperty("name").orElseThrow();
        Assertions.assertEquals("John", property.get(manufacturer));

        property.set(manufacturer, "Fred");
        const name = property.get(manufacturer);

        Assertions.assertEquals("Fred", name);
    }

    @Test
    testBusiness(): void {
        const introspection = BeanIntrospection.getIntrospection(Business);
        const business = introspection.instantiate("Apple");
        Assertions.assertEquals("Apple", introspection.getRequiredProperty("name", JavaString).get(business));
    }

    @Test
    testGreeter(): void {
        const introspection = BeanIntrospection.getIntrospection(Greeter);
        const greeter = introspection.instantiate();
        const clock = Clock.systemUTC();
        const property = introspection.getRequiredProperty("clock", Clock);
        property.set(greeter, clock);
        Assertions.assertEquals(1, introspection.getBeanProperties().size());
        Assertions.assertEquals(clock, property.get(greeter));
    }

    @Test
    testShipmentConstructors(): void {
        // tag::constructors[]
        const introspection = BeanIntrospection.getIntrospection(Shipment);

        const constructors = introspection.getConstructors(); // <1>

        const byItem = [...constructors]
            .find(constructor => constructor.getArguments().length === 1)!; // <2>

        const shipment = byItem.instantiate("book"); // <3>
        // end::constructors[]

        Assertions.assertEquals(2, constructors.size());
        Assertions.assertEquals(introspection.getConstructor().getArguments().length, constructors.get(0).getArguments().length);
        Assertions.assertEquals("book", introspection.getRequiredProperty("item", JavaString).get(shipment));
        Assertions.assertEquals(1, introspection.getRequiredProperty("quantity", Integer.TYPE).get(shipment));
    }

    @Test
    testVehicle(): void {
        const introspection = BeanIntrospection.getIntrospection(Vehicle);
        const vehicle = introspection.instantiate("Subaru", "WRX", 2);
        Assertions.assertEquals("Subaru", vehicle.make);
        Assertions.assertEquals("WRX", vehicle.model);
        Assertions.assertEquals(2, vehicle.axles);

        // only the constructor the introspection instantiates with is described
        Assertions.assertEquals(1, introspection.getConstructors().size());
        Assertions.assertEquals(3, introspection.getConstructor().getArguments().length);
    }

    @Test
    testDeliveryExecutableConstructor(): void {
        const introspection = BeanIntrospection.getIntrospection(Delivery);
        const constructors = introspection.getConstructors();

        Assertions.assertEquals(2, constructors.size());
        const delivery = [...constructors].find(constructor => constructor.getArguments().length === 1)!.instantiate("Main Street");
        Assertions.assertEquals("Main Street", introspection.getRequiredProperty("address", JavaString).get(delivery));
        const unknown = [...constructors].find(constructor => constructor.getArguments().length === 0)!.instantiate();
        Assertions.assertEquals("unknown", introspection.getRequiredProperty("address", JavaString).get(unknown));
    }
}
