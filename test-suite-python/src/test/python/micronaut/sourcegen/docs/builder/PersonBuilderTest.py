import java
from micronaut.test.extensions.junit5.annotation import MicronautTest
from org.junit.jupiter.api import Test


@MicronautTest(startApplication=False)
class PersonBuilderTest:

    # tag::test[]
    @Test
    def builds_person(self) -> None:
        # generated during the compilation, so there is no Python module to import it from
        PersonBuilder = java.type("micronaut.sourcegen.docs.builder.PersonBuilder")
        person = PersonBuilder.builder() \
            .id(123) \
            .name("Cédric") \
            .data(bytes([1, 2, 3])) \
            .build()
        assert person.name == "Cédric"
        assert list(person.data) == [1, 2, 3]
        assert person.id == 123
    # end::test[]
