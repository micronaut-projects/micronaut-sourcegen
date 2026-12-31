# tag::clazz[]
from dataclasses import dataclass, field
from typing import Annotated

import java
from micronaut.sourcegen.annotations import EqualsAndHashCode, ToString


@ToString
@EqualsAndHashCode
@dataclass(eq=False)
class Elephant:
    name: Annotated[str, EqualsAndHashCode.Exclude]
    age: int = 0
    hasSibling: bool = False
    values: Annotated[list[list[int]], ToString.Exclude] = field(default_factory=list)

    def __str__(self) -> str:
        # generated during the compilation, so there is no Python module to import it from
        return str(java.type("micronaut.sourcegen.docs.objects.ElephantObject").toString(self))

    def __eq__(self, other: object) -> bool:
        # generated during the compilation, so there is no Python module to import it from
        return bool(java.type("micronaut.sourcegen.docs.objects.ElephantObject").equals(self, other))

    def __hash__(self) -> int:
        # generated during the compilation, so there is no Python module to import it from
        return int(java.type("micronaut.sourcegen.docs.objects.ElephantObject").hashCode(self))
# end::clazz[]
