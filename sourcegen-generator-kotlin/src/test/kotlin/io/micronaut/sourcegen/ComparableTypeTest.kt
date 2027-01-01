/*
 * Copyright 2017-2026 original authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.micronaut.sourcegen

import io.micronaut.sourcegen.KotlinCompileAssertions.compile
import io.micronaut.sourcegen.KotlinCompileAssertions.invokeRun
import io.micronaut.sourcegen.KotlinCompileAssertions.outcomeOf
import io.micronaut.sourcegen.KotlinCompileAssertions.render
import io.micronaut.sourcegen.KotlinCompileAssertions.runMethod
import io.micronaut.sourcegen.model.ClassDef
import io.micronaut.sourcegen.model.ClassTypeDef
import io.micronaut.sourcegen.model.ExpressionDef
import io.micronaut.sourcegen.model.ExpressionDef.Constant
import io.micronaut.sourcegen.model.ExpressionDef.constant
import io.micronaut.sourcegen.model.ExpressionDef.nullValue
import io.micronaut.sourcegen.model.FieldDef
import io.micronaut.sourcegen.model.InterfaceDef
import io.micronaut.sourcegen.model.MethodDef
import io.micronaut.sourcegen.model.StatementDef
import io.micronaut.sourcegen.model.TypeDef
import io.micronaut.sourcegen.model.VariableDef
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import org.junit.jupiter.params.provider.ValueSource
import javax.lang.model.element.Modifier

/**
 * Programs of `Comparable` and `Cloneable`, which Kotlin maps to types of its own: its values are of those, and not of Java's. Every
 * program is compiled and run.
 */
class ComparableTypeTest {

    /** A text, a box, a constant and an array are of the types, wherever they are written. */
    @ParameterizedTest(name = "{0}")
    @MethodSource("uses")
    fun valueIsWritten(use: Use) {
        val long = TypeDef.of(Long::class.javaObjectType)
        val texts = TypeDef.STRING.array()
        for ((target, type, value) in listOf(
            Triple(COMPARABLE, TypeDef.STRING, "ab"), Triple(COMPARABLE, long, 5L), Triple(comparableOf(long), long, 5L),
            Triple(comparableOf(TypeDef.STRING), TypeDef.STRING, "ab"), Triple(CLONEABLE, texts, arrayOf("ab"))
        )) {
            assertSame(value, invokeRun(use.program(target, type) { it }, value), "$type as $target")
        }
        for ((target, constant) in listOf(COMPARABLE to constant("ab"), COMPARABLE to constant(5), comparableOf(long) to Constant(long, 5L))) {
            assertEquals(constant.value(), invokeRun(use.program(target, TypeDef.OBJECT) { constant }, "unused"), "$constant as $target")
        }
    }

    /** A parameter of each argument is of the type of the model's, in a signature. */
    @ParameterizedTest
    @MethodSource("signatures")
    fun signatureIsWritten(type: TypeDef, value: Any) {
        assertSame(value, runMethod("test.Signature", type, listOf(type), value) { _, (parameter) -> parameter.returning() })
        val list = listOf(value)
        val lists = TypeDef.parameterized(ClassTypeDef.of(List::class.java), type)
        assertSame(list, runMethod("test.Signature", lists, listOf(lists), list) { _, (parameter) -> parameter.returning() })
    }

    /** A variable that is comparable to itself is given a text. */
    @Test
    fun boundedVariableIsInferred() {
        val variable = TypeDef.TypeVariable("T", listOf(comparableOf(TypeDef.TypeVariable("T"))))
        val least = MethodDef.builder("least").addModifiers(Modifier.PUBLIC).addTypeVariable(variable).returns(variable).addParameter("first", variable).addParameter("second", variable)
            .build { _, (first, second) ->
                ExpressionDef.IfElse(first.invoke("compareTo", listOf<TypeDef>(TypeDef.OBJECT), TypeDef.Primitive.INT, listOf(second)).compare(ExpressionDef.ComparisonOperation.OpType.LESS_THAN, constant(0)),
                    first, second, variable).returning()
            }
        val definition = ClassDef.builder("test.Bounded").addModifiers(Modifier.PUBLIC).addMethod(least)
            .addMethod(MethodDef.builder("run").addModifiers(Modifier.PUBLIC).returns(TypeDef.OBJECT).addParameter("value", TypeDef.STRING)
                .build { self, (value) -> self.invoke(least, value, constant("b")).returning() }).build()
        assertEquals("a", invokeRun(definition, "a"))
        assertEquals("b", invokeRun(definition, "c"))
    }

    /** A class is comparable to its own type, which a method of a compiled class takes, and overrides one that has the types in its signature. */
    @Test
    fun classIsComparable() {
        val type = ClassTypeDef.of("test.Version")
        val number = TypeDef.STRING
        val compareTo = MethodDef.builder("compareTo").addModifiers(Modifier.PUBLIC).overrides().returns(TypeDef.Primitive.INT).addParameter("other", type)
            .build { self, (other) -> self.field("number", number).invoke("compareTo", listOf<TypeDef>(number), TypeDef.Primitive.INT, listOf(other.field("number", number))).returning() }
        val select = MethodDef.builder("select").addModifiers(Modifier.PUBLIC).overrides().returns(comparableOf(TypeDef.STRING))
            .addParameter("text", comparableOf(TypeDef.STRING)).addParameter("number", comparableOf(TypeDef.wildcardSubtypeOf(TypeDef.of(Number::class.java))))
            .addParameter("any", COMPARABLE).addParameter("array", CLONEABLE)
            .build { _, (text) -> text.returning() }
        val definition = ClassDef.builder(type.name).addModifiers(Modifier.PUBLIC).addSuperinterface(comparableOf(type)).addSuperinterface(TypeDef.of(JavaResults.Selector::class.java))
            .addField(FieldDef.builder("number", number).addModifiers(Modifier.PUBLIC).build()).addAllFieldsConstructor(Modifier.PUBLIC).addMethod(compareTo).addMethod(select).build()
        compile(definition).use { loader ->
            val versions = listOf("3", "1", "2").map { loader.loadClass(type.name).getConstructor(String::class.java).newInstance(it) }
            @Suppress("UNCHECKED_CAST")
            assertEquals(listOf(versions[1], versions[2], versions[0]), (versions as List<Comparable<Any>>).sorted())
            assertEquals("ab", (versions[0] as JavaResults.Selector).select("ab", 5, "b", arrayOf("c")))
        }
    }

    /** What can be null is compared as it is in Java, which fails where Kotlin's type takes no null. */
    @ParameterizedTest(name = "{0}")
    @MethodSource("arguments")
    fun nullableArgumentIsCompared(name: String, type: TypeDef, receiver: Any, value: Any, written: (ExpressionDef) -> ExpressionDef) {
        val compared = if (receiver is String) TypeDef.STRING else TypeDef.of(Int::class.javaObjectType)
        val receivers = listOf<Pair<TypeDef, (ExpressionDef) -> ExpressionDef>>(
            comparableOf(compared) to { it }, comparableOf(TypeDef.wildcardSupertypeOf(compared)) to { it }, TypeDef.OBJECT to { it.cast(comparableOf(compared)) }
        )
        for ((declared, comparable) in receivers) {
            val definition = ClassDef.builder("test.Compared").addModifiers(Modifier.PUBLIC).addMethod(MethodDef.builder("run").addModifiers(Modifier.PUBLIC)
                .returns(TypeDef.Primitive.INT).addParameter("receiver", declared).addParameter("value", type)
                .build { _, (first, second) -> compared(comparable(first), written(second)) }).build()
            assertEquals(-1, invokeRun(definition, receiver, value), "$name as $declared")
            assertEquals(NullPointerException::class.java, outcomeOf { invokeRun(definition, receiver, null) }, "$name as $declared")
        }
    }

    /** So is an argument of a method that a generated class or interface inherits, whether the generator knows it or not. */
    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun nullableArgumentOfAnInheritedMethodIsCompared(known: Boolean) {
        val parent = ClassTypeDef.of("test.Parent")
        val version = if (known) ClassTypeDef.of("test.Parent\$Version", true) else ClassTypeDef.of("test.Version")
        val compareTo = MethodDef.builder("compareTo").addModifiers(Modifier.PUBLIC).overrides().returns(TypeDef.Primitive.INT).addParameter("other", TypeDef.STRING)
            .build { _, _ -> constant(3).returning() }
        val run = MethodDef.builder("run").addModifiers(Modifier.PUBLIC).returns(TypeDef.Primitive.INT).addParameter("value", TypeDef.STRING.makeNullable())
            .build { self, (value) -> compared(self.cast(parent), value) }
        val modifiers = if (known) arrayOf(Modifier.PUBLIC, Modifier.STATIC) else arrayOf(Modifier.PUBLIC)
        val child = { ClassDef.builder(if (known) "Version" else version.name).addModifiers(*modifiers).addMethod(compareTo).addMethod(run) }
        val ofClass = child().superclass(parent).build()
        val ofInterface = child().addSuperinterface(parent).build()
        val abstractClass = ClassDef.builder(parent.name).addModifiers(Modifier.PUBLIC, Modifier.ABSTRACT).addSuperinterface(comparableOf(TypeDef.STRING))
        val itself = InterfaceDef.builder(parent.name).addModifiers(Modifier.PUBLIC).addSuperinterface(comparableOf(TypeDef.STRING))
        for (definitions in listOf(
            if (known) arrayOf(abstractClass.addInnerType(ofClass).build()) else arrayOf(abstractClass.build(), ofClass),
            if (known) arrayOf(itself.addInnerType(ofInterface).build()) else arrayOf(itself.build(), ofInterface)
        )) {
            compile(*definitions).use { loader ->
                val cls = loader.loadClass(version.name)
                val outcome = { value: String? -> outcomeOf { cls.getMethod("run", String::class.java).invoke(cls.getConstructor().newInstance(), value) } }
                assertEquals(listOf(3, NullPointerException::class.java), listOf(outcome("ab"), outcome(null)), "${definitions[0].javaClass}")
            }
        }
    }

    /** A class whose own method takes null is given it. */
    @Test
    fun nullIsComparedByAMethodThatTakesIt() {
        val compareTo = MethodDef.builder("compareTo").addModifiers(Modifier.PUBLIC).overrides().returns(TypeDef.Primitive.INT).addParameter("other", TypeDef.STRING.makeNullable())
            .build { _, (other) -> ExpressionDef.IfElse(other.isNull, constant(1), constant(2), TypeDef.Primitive.INT).returning() }
        val definition = ClassDef.builder("test.Version").addModifiers(Modifier.PUBLIC).addSuperinterface(comparableOf(TypeDef.STRING)).addMethod(compareTo)
            .addMethod(MethodDef.builder("run").addModifiers(Modifier.PUBLIC).returns(TypeDef.Primitive.INT).addParameter("value", TypeDef.STRING.makeNullable())
                .build { self, (value) -> self.invoke(compareTo, value).returning() }).build()
        assertEquals(listOf(2, 1), listOf("ab", null).map { invokeRun(definition, it) })
    }

    /** So is a comparable of a nullable type, where the model says so, and another method of the name. */
    @Test
    fun nullIsPassedWhereItIsTaken() {
        val nullable = TypeDef.STRING.makeNullable()
        val tolerant = object : Comparable<String?> {
            override fun compareTo(other: String?): Int = if (other == null) 1 else 2
        }
        for (type in listOf(comparableOf(nullable), comparableOf(TypeDef.wildcardSupertypeOf(nullable)))) {
            for (compose in listOf<(ExpressionDef) -> ExpressionDef>({ it }, { ExpressionDef.IfElse(it.isNull, nullValue(), it, nullable) }, { ExpressionDef.IfElse(it.isNonNull, it, nullValue(), TypeDef.OBJECT) })) {
                val definition = ClassDef.builder("test.Compared").addModifiers(Modifier.PUBLIC).addMethod(MethodDef.builder("run").addModifiers(Modifier.PUBLIC)
                    .returns(TypeDef.Primitive.INT).addParameter("receiver", type).addParameter("value", nullable)
                    .build { _, (receiver, value) -> compared(receiver, compose(value)) }).build()
                assertEquals(listOf(2, 1), listOf("ab", null).map { invokeRun(definition, tolerant, it) }, render(definition))
            }
        }
        val compareTo = MethodDef.builder("compareTo").addModifiers(Modifier.PUBLIC).returns(TypeDef.Primitive.INT).addParameter("other", nullable).addParameter("flag", TypeDef.Primitive.BOOLEAN)
            .build { _, (other) -> ExpressionDef.IfElse(other.isNull, constant(1), constant(2), TypeDef.Primitive.INT).returning() }
        val other = ClassDef.builder("test.Other").addModifiers(Modifier.PUBLIC).addMethod(compareTo).build()
        val caller = ClassDef.builder("test.Caller").addModifiers(Modifier.PUBLIC).addMethod(MethodDef.builder("run").addModifiers(Modifier.PUBLIC)
            .returns(TypeDef.Primitive.INT).addParameter("value", nullable).build { _, (value) ->
                ClassTypeDef.of(other.name).instantiate().invoke("compareTo", listOf(TypeDef.STRING, TypeDef.Primitive.BOOLEAN), TypeDef.Primitive.INT, listOf(value, constant(true))).returning()
            }).build()
        compile(caller, other).use { loader ->
            val cls = loader.loadClass(caller.name)
            assertEquals(listOf(2, 1), listOf("ab", null).map { cls.getMethod("run", String::class.java).invoke(cls.getConstructor().newInstance(), it) })
        }
    }

    /** Kotlin has a constructor of Java's type for a lambda and for a reference, which are of Kotlin's where they are written. */
    @ParameterizedTest(name = "{0}")
    @MethodSource("usesOfLambdas")
    fun lambdaIsComparable(use: Use) {
        val type = comparableOf(TypeDef.STRING)
        for ((target, value) in listOf<Pair<TypeDef, ExpressionDef>>(
            COMPARABLE to COMPARABLE.lambda.implement { _, _ -> constant(1).returning() },
            type to type.lambda.implement { _, (other) -> constant("ac").invoke("compareTo", listOf<TypeDef>(TypeDef.STRING), TypeDef.Primitive.INT, listOf(other)).returning() },
            type to type.methodReference(constant("ac"), String::class.java.getMethod("compareTo", String::class.java)),
            COMPARABLE to type.methodReference(constant("ac"), String::class.java.getMethod("compareTo", String::class.java))
        )) {
            @Suppress("UNCHECKED_CAST")
            assertEquals(1, (invokeRun(use.program(target, TypeDef.OBJECT) { value }, "unused") as Comparable<String>).compareTo("ab"), "$value as $target")
        }
    }

    /** Kotlin declares `clone` in its type, which a class overrides whether its model says so or not. */
    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun classIsCloned(overrides: Boolean) {
        val type = ClassTypeDef.of("test.Copy")
        val held = FieldDef.builder("held", TypeDef.OBJECT).addModifiers(Modifier.PUBLIC).build()
        for (visibility in listOf(Modifier.PUBLIC, Modifier.PROTECTED)) {
            for (returned in listOf(TypeDef.OBJECT, type)) {
                val method = MethodDef.builder("clone").addModifiers(visibility).returns(returned)
                if (overrides) method.overrides()
                val clone = method.build { self, _ -> self.superRef().invoke("clone", TypeDef.OBJECT).cast(returned).returning() }
                val definition = ClassDef.builder(type.name).addModifiers(Modifier.PUBLIC).addSuperinterface(CLONEABLE).addField(held)
                    .addMethod(clone).addMethod(MethodDef.builder("run").addModifiers(Modifier.PUBLIC).returns(TypeDef.OBJECT).addParameter("value", TypeDef.OBJECT)
                        .build { self, (value) -> StatementDef.multi(self.field(held).assign(value), self.invoke(clone).returning()) }).build()
                compile(definition).use { loader ->
                    val cls = loader.loadClass(type.name)
                    val original = cls.getConstructor().newInstance()
                    val copy = cls.getMethod("run", Any::class.java).invoke(original, "ab")
                    assertEquals(listOf(cls, false, "ab"), listOf(copy.javaClass, copy === original, cls.getMethod("getHeld").invoke(copy)))
                }
            }
        }
    }

    /** The `clone` of Kotlin gives no null, whatever the model says of the one that overrides it. */
    @Test
    fun cloneGivesNoNull() {
        for (returned in listOf(TypeDef.OBJECT, TypeDef.OBJECT.makeNullable(), TypeDef.STRING.makeNullable(), TypeDef.of(Integer::class.java))) {
            val held = FieldDef.builder("held", returned.makeNullable()).addModifiers(Modifier.PUBLIC).build()
            for (value in listOf<(ExpressionDef) -> ExpressionDef>({ it }, { nullValue() }, { ExpressionDef.IfElse(it.isNull, nullValue(), it, returned) })) {
                val clone = MethodDef.builder("clone").addModifiers(Modifier.PUBLIC).returns(returned).build { self, _ -> value(self.field(held)).returning() }
                val definition = ClassDef.builder("test.Copy").addModifiers(Modifier.PUBLIC).addSuperinterface(CLONEABLE).addField(held).addMethod(clone)
                    .addMethod(MethodDef.builder("run").addModifiers(Modifier.PUBLIC).returns(TypeDef.OBJECT).build { self, _ -> self.invoke(clone).returning() }).build()
                assertEquals(NullPointerException::class.java, outcomeOf { invokeRun(definition) }, render(definition))
            }
        }
    }

    /** A method named `clone` overrides none where its class has none, or where it has another signature. */
    @Test
    fun otherCloneIsDeclared() {
        val clone = { MethodDef.builder("clone").addModifiers(Modifier.PUBLIC).returns(TypeDef.OBJECT) }
        val copied = { builder: ClassDef.ClassDefBuilder, method: MethodDef, arguments: List<ExpressionDef> ->
            invokeRun(builder.addModifiers(Modifier.PUBLIC).addMethod(method).addMethod(MethodDef.builder("run").addModifiers(Modifier.PUBLIC).returns(TypeDef.OBJECT)
                .build { self, _ -> self.invoke(method, arguments).returning() }).build())
        }
        assertEquals("ab", copied(ClassDef.builder("test.Copy"), clone().build { _, _ -> constant("ab").returning() }, listOf()))
        val other = clone().addParameter("value", TypeDef.OBJECT).build { _, (value) -> value.returning() }
        assertEquals("ab", copied(ClassDef.builder("test.Copy").addSuperinterface(CLONEABLE), other, listOf(constant("ab"))))
    }

    /** A class overrides the method through a generated interface, one that declares it too, and through a compiled class. */
    @Test
    fun cloneIsInherited() {
        val clone = { MethodDef.builder("clone").addModifiers(Modifier.PUBLIC).returns(TypeDef.OBJECT) }
        val parent = { InterfaceDef.builder("test.Parent").addModifiers(Modifier.PUBLIC).addSuperinterface(CLONEABLE) }
        val copy = { ClassDef.builder("test.Copy").addModifiers(Modifier.PUBLIC).addMethod(clone().build { _, _ -> constant("ab").returning() }) }
        val list = TypeDef.parameterized(ClassTypeDef.of(ArrayList::class.java), TypeDef.STRING)
        for (definitions in listOf(
            listOf(copy().addSuperinterface(parent().build().asTypeDef()).build(), parent().build()),
            listOf(copy().addSuperinterface(parent().build().asTypeDef()).build(), parent().addMethod(clone().addModifiers(Modifier.ABSTRACT).build()).build()),
            listOf(copy().superclass(list).build())
        )) {
            compile(*definitions.toTypedArray()).use { loader ->
                val cls = loader.loadClass("test.Copy")
                assertEquals("ab", cls.getMethod("clone").invoke(cls.getConstructor().newInstance()))
            }
        }
    }

    /** The classes of the types are Java's, as is an array of them. */
    @Test
    fun classesAreJavas() {
        val classes = runMethod("test.Classes", TypeDef.of(Class::class.java).array(), listOf()) { _, _ ->
            TypeDef.of(Class::class.java).array().instantiate(constant(COMPARABLE), constant(CLONEABLE), constant(COMPARABLE.array())).returning()
        }
        assertArrayEquals(arrayOf(Comparable::class.java, Cloneable::class.java, arrayOf<Comparable<*>>().javaClass), classes as Array<*>)
    }

    /** A use of a value of a type: a program whose method `run` writes the value made of its parameter to the type, and returns it. */
    class Use(private val name: String, private val of: (ClassDef.ClassDefBuilder, VariableDef.This, TypeDef, ExpressionDef) -> StatementDef) {

        fun program(target: TypeDef, type: TypeDef, value: (ExpressionDef) -> ExpressionDef): ClassDef {
            val definition = ClassDef.builder("test.Written").addModifiers(Modifier.PUBLIC)
                .addField(FieldDef.builder("held", target.makeNullable()).addModifiers(Modifier.PUBLIC).build())
            val run = MethodDef.builder("run").addModifiers(Modifier.PUBLIC).returns(target).addParameter("value", type)
                .build { self, (parameter) -> of(definition, self, target, value(parameter)) }
            return definition.addMethod(run).build()
        }

        override fun toString(): String = name
    }

    companion object {

        private val COMPARABLE = ClassTypeDef.of(Comparable::class.java)
        private val CLONEABLE = ClassTypeDef.of(Cloneable::class.java)

        private fun comparableOf(type: TypeDef): ClassTypeDef = TypeDef.parameterized(COMPARABLE, type)

        private fun compared(first: ExpressionDef, second: ExpressionDef): StatementDef =
            first.invoke("compareTo", listOf<TypeDef>(TypeDef.OBJECT), TypeDef.Primitive.INT, listOf(second)).returning()

        @JvmStatic
        fun arguments(): List<Array<Any>> {
            val text = TypeDef.STRING.makeNullable()
            val integer = TypeDef.of(Int::class.javaObjectType)
            return listOf(
                argument("text", text, "a", "b") { it },
                argument("box", integer, 4, 5) { it },
                argument("nullable box", integer.makeNullable(), 4, 5) { it },
                argument("conditional that can be null", text, "a", "b") { ExpressionDef.IfElse(it.isNull, ExpressionDef.nullValue(), it, text) },
                argument("conditional of a value it checks", TypeDef.OBJECT.makeNullable(), "a", "b") {
                    ExpressionDef.IfElse(it.instanceOf(TypeDef.STRING), it.cast(TypeDef.STRING), ExpressionDef.nullValue(), text)
                },
                argument("conditional of a constant", text, "a", "b") { ExpressionDef.IfElse(it.isNull, ExpressionDef.nullValue(), constant("b"), TypeDef.STRING) }
            )
        }

        private fun argument(name: String, type: TypeDef, receiver: Any, value: Any, written: (ExpressionDef) -> ExpressionDef): Array<Any> =
            arrayOf(name, type, receiver, value, written)

        @JvmStatic
        fun uses() = listOf(
            Use("result") { _, _, _, value -> value.returning() },
            Use("local") { _, _, type, value -> VariableDef.Local("local", type).let { StatementDef.multi(it.defineAndAssign(value), it.returning()) } },
            Use("field") { _, self, type, value ->
                StatementDef.multi(self.field("held", type.makeNullable()).assign(value), self.field("held", type.makeNullable()).returning())
            },
            Use("argument") { definition, self, type, value ->
                val take = MethodDef.builder("take").addModifiers(Modifier.PUBLIC).returns(type).addParameter("value", type).build { _, (taken) -> taken.returning() }
                definition.addMethod(take)
                self.invoke(take, value).returning()
            },
            Use("element") { _, _, type, value -> type.array().instantiate(value).arrayElement(0).returning() },
            Use("conditional") { _, self, type, value -> ExpressionDef.IfElse(self.isNonNull, value, value, type).returning() },
            Use("switch") { _, _, type, value -> constant(1).asExpressionSwitch(type, mapOf(constant(1) to value), value).returning() },
            Use("switch of cases that yield early") { _, self, type, value ->
                constant(1).asExpressionSwitch(type, mapOf(constant(1) to ExpressionDef.SwitchYieldCase(type, StatementDef.multi(self.isNonNull.doIf(value.returning()), value.returning()))), value).returning()
            }
        )

        @JvmStatic
        fun usesOfLambdas() = uses().dropLast(1)

        @JvmStatic
        fun signatures() = listOf(
            arrayOf(COMPARABLE, "ab"), arrayOf(comparableOf(TypeDef.STRING), "ab"), arrayOf(comparableOf(TypeDef.wildcard()), 5),
            arrayOf(comparableOf(TypeDef.wildcardSubtypeOf(TypeDef.of(Number::class.java))), 5), arrayOf(comparableOf(TypeDef.wildcardSupertypeOf(TypeDef.STRING)), "ab"),
            arrayOf(COMPARABLE.array(), arrayOf("ab")), arrayOf(CLONEABLE, intArrayOf(5))
        )
    }
}
