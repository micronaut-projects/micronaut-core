package io.micronaut.python.compiler

class GenerateToStringEqualsSpec extends GeneratedJavaSourceSpec {

    void "usage: assert snippet for Person"() {
        given:
        def pythonCode = '''\
from micronaut.core.annotation import Introspected
from dataclasses import dataclass

@Introspected
@dataclass
class Address:
    street: str
    zip: int

@Introspected
@dataclass
class Person:
    name: str
    age: int
    address: Address
'''

        expect:
        assertGeneratedSourceContains(pythonCode, """
  @JsonCreator
  public Person(@JsonProperty("name") String name, @JsonProperty("age") int age, @JsonProperty("address") Address address) {
    this.name = name;
    this.age = age;
    this.address = address;
  }

  public Person() {
  }

  @Override
  public Value asPolyglotValue() {
    if (this instanceof io.micronaut.aop.InterceptedProxy) {
      return PythonCoercion.interceptedTargetValue((InterceptedProxy) this);
    }
    if (this.graalpyInternalValue != null) {
      if (this.graalpyInternalValueSyncing) {
        return this.graalpyInternalValue;
      } else {
        this.graalpyInternalValueSyncing = true;
        PythonCoercion.putMember(this.graalpyInternalValue, "name", (Object) this.name);
        PythonCoercion.putMember(this.graalpyInternalValue, "age", (Object) this.age);
        if (this.graalpyInternalJavaOwned) {
          PythonCoercion.putMemberByReference(this.graalpyInternalValue, "address", (Object) this.address);
        } else {
          PythonCoercion.putMember(this.graalpyInternalValue, "address", PythonCoercion.coerceValue(this.address));
        }
        this.graalpyInternalValueSyncing = false;
        return this.graalpyInternalValue;
      }
    } else {
      this.graalpyInternalValue = PythonContextRuntime.newUninitializedInstance(Person.__PYTHON_CLASS_REFERENCE);
      this.graalpyInternalJavaOwned = true;
      this.graalpyInternalValueSyncing = true;
      PythonCoercion.putMember(this.graalpyInternalValue, "name", (Object) this.name);
      PythonCoercion.putMember(this.graalpyInternalValue, "age", (Object) this.age);
      PythonCoercion.putMemberByReference(this.graalpyInternalValue, "address", (Object) this.address);
      this.graalpyInternalValueSyncing = false;
      return this.graalpyInternalValue;
    }
  }

  @Override
  public Value asPolyglotValue(Context arg1) {
    return PythonCoercion.coercePooledValue(this, arg1);
  }

  @Override
  public Value reconstructPolyglotValue(Context arg1) {
    if (PythonCoercion.isValueInContext(this.graalpyInternalValue, arg1)) {
      PythonCoercion.rememberPooledValue(this, arg1, this.graalpyInternalValue);
      return this.asPolyglotValue();
    } else {
      if (this.graalpyInternalValue == null && PythonContextRuntime.isCurrentContext(arg1)) {
        Value targetValue = this.asPolyglotValue();
        PythonCoercion.rememberPooledValue(this, arg1, targetValue);
        return targetValue;
      } else {
        Value targetValue = PythonContextRuntime.newUninitializedInstance(arg1, Person.__PYTHON_CLASS_REFERENCE);
        PythonCoercion.rememberPooledValue(this, arg1, targetValue);
        PythonCoercion.putMembers(targetValue, new String[]{"name","age","address"}, new Object[]{PythonCoercion.coerceToContext(this.name, arg1, java.lang.String.class),PythonCoercion.coerceToContext(this.age, arg1, int.class),PythonCoercion.coerceToContext(this.address, arg1, python.Address.class)});
        return targetValue;
      }
    }
  }

  public static Person fromPolyglotValue(Value arg1) {
    Value content = PythonConversion.optionalContent(arg1);
    if (PythonConversion.isNone(content)) {
      return null;
    }
    Object hostObject = ValueCoercibles.hostObject(content, Person.class);
    if (hostObject != null) {
      return (Person) hostObject;
    }
    Object converted = PythonConversion.converted(content, Person.class);
    if (converted != null) {
      return (Person) converted;
    }
    Person subclassWrapper = PythonConversion.subclassWrapper(content, Person.class);
    if (subclassWrapper != null) {
      return subclassWrapper;
    }
    return (Person) PythonConversion.wrapOnce(content, (\$mnValue) -> new python.Person(\$mnValue));
  }

  public void setName(String arg1) {
    this.name = arg1;
  }

  public String getName() {
    return this.name;
  }

  public void setAge(int arg1) {
    this.age = arg1;
  }

  public int getAge() {
    return this.age;
  }

  public void setAddress(Address arg1) {
    this.address = arg1;
  }

  public Address getAddress() {
    return this.address;
  }

  @Override
  public String toString() {
    return new java.lang.StringBuilder("Person[").append("name=").append(this.name).append(", ").append("age=").append(this.age).append("]").toString();
  }
""")
    }

    void "toString omits collection and object graph properties"() {
        given:
        def pythonCode = '''\
from dataclasses import dataclass, field
from micronaut.core.annotation import Introspected

@Introspected
@dataclass
class Message:
    content: str
    room: "Room | None" = None

@Introspected
@dataclass
class Room:
    name: str
    messages: list[Message] = field(default_factory=list)
'''

        expect:
        assertGeneratedSourceContains(pythonCode, """
  @Override
  public String toString() {
    return new java.lang.StringBuilder("Message[").append("content=").append(this.content).append("]").toString();
  }
""")
        assertGeneratedSourceContains(pythonCode, """
  @Override
  public String toString() {
    return new java.lang.StringBuilder("Room[").append("name=").append(this.name).append("]").toString();
  }
""")
    }
}
