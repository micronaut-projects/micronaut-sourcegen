# tag::clazz[]
from dataclasses import dataclass

from micronaut.sourcegen.annotations import SuperBuilder

from .Animal import Animal


@SuperBuilder
@dataclass
class Cat(Animal):
    meowLevel: int = 0
    bread: str | None = None
# end::clazz[]
