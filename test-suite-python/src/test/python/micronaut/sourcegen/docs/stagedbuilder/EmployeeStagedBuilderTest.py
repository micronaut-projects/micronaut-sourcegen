import java
from micronaut.test.extensions.junit5.annotation import MicronautTest
from org.junit.jupiter.api import Test


@MicronautTest(startApplication=False)
class EmployeeStagedBuilderTest:

    # tag::test[]
    @Test
    def builds_employee(self) -> None:
        # generated during the compilation, so there is no Python module to import it from
        EmployeeStagedBuilder = java.type("micronaut.sourcegen.docs.stagedbuilder.EmployeeStagedBuilder")
        employee = EmployeeStagedBuilder.builder() \
            .name("Billy Bounce") \
            .age(33) \
            .employed(False) \
            .nickname("Billy") \
            .build()
        assert employee.name == "Billy Bounce"
        assert employee.age == 33
        assert employee.employed is False
        assert employee.nickname == "Billy"
    # end::test[]

    @Test
    def builds_employee_without_the_optional_properties(self) -> None:
        # generated during the compilation, so there is no Python module to import it from
        EmployeeStagedBuilder = java.type("micronaut.sourcegen.docs.stagedbuilder.EmployeeStagedBuilder")
        employee = EmployeeStagedBuilder.builder() \
            .name("Billy Bounce") \
            .age(33) \
            .employed(True) \
            .build()
        assert employee.name == "Billy Bounce"
        assert employee.nickname is None
