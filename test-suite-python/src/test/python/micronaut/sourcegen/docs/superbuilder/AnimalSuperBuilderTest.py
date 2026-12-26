import java
from micronaut.test.extensions.junit5.annotation import MicronautTest
from org.junit.jupiter.api import Test


@MicronautTest(startApplication=False)
class AnimalSuperBuilderTest:

    # tag::test[]
    @Test
    def test_cat(self) -> None:
        # generated during the compilation, so there is no Python module to import it from
        CatSuperBuilder = java.type("micronaut.sourcegen.docs.superbuilder.CatSuperBuilder")
        cat = CatSuperBuilder.builder() \
            .name("MrPurr") \
            .age(2) \
            .bread("British") \
            .meowLevel(100) \
            .color("Red") \
            .build()

        assert cat.name == "MrPurr"
        assert cat.age == 2
        assert cat.bread == "British"
        assert cat.meowLevel == 100
        assert cat.color == "Red"

    @Test
    def test_dog(self) -> None:
        # generated during the compilation, so there is no Python module to import it from
        DogSuperBuilder = java.type("micronaut.sourcegen.docs.superbuilder.DogSuperBuilder")
        dog = DogSuperBuilder.builder() \
            .name("MrDog") \
            .age(3) \
            .bread("JackR") \
            .barkLevel(20) \
            .color("Blue") \
            .big(True) \
            .build()

        assert dog.name == "MrDog"
        assert dog.age == 3
        assert dog.bread == "JackR"
        assert dog.barkLevel == 20
        assert dog.color == "Blue"
        assert dog.big is True
    # end::test[]
