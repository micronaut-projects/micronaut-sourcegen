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

import io.micronaut.core.annotation.AnnotationMetadata
import io.micronaut.inject.ast.ClassElement
import io.micronaut.inject.ast.GenericPlaceholderElement
import io.micronaut.inject.ast.MethodElement
import io.micronaut.inject.ast.ParameterElement
import io.micronaut.inject.ast.WildcardElement
import io.micronaut.inject.visitor.VisitorContext
import io.micronaut.sourcegen.KotlinCompileAssertions.compile
import io.micronaut.sourcegen.KotlinCompileAssertions.compileAndLoad
import io.micronaut.sourcegen.KotlinCompileAssertions.invokeRun
import io.micronaut.sourcegen.KotlinCompileAssertions.newInstance
import io.micronaut.sourcegen.KotlinCompileAssertions.outcomeOf
import io.micronaut.sourcegen.KotlinCompileAssertions.render
import io.micronaut.sourcegen.KotlinCompileAssertions.runMethod
import io.micronaut.sourcegen.model.ClassDef
import io.micronaut.sourcegen.model.ClassTypeDef
import io.micronaut.sourcegen.model.EnumDef
import io.micronaut.sourcegen.model.ExpressionDef
import io.micronaut.sourcegen.model.ExpressionDef.Constant
import io.micronaut.sourcegen.model.ExpressionDef.constant
import io.micronaut.sourcegen.model.ExpressionDef.nullValue
import io.micronaut.sourcegen.model.FieldDef
import io.micronaut.sourcegen.model.InterfaceDef
import io.micronaut.sourcegen.model.MethodDef
import io.micronaut.sourcegen.model.ObjectDef
import io.micronaut.sourcegen.model.PropertyDef
import io.micronaut.sourcegen.model.RecordDef
import io.micronaut.sourcegen.model.StatementDef
import io.micronaut.sourcegen.model.TypeDef
import io.micronaut.sourcegen.model.VariableDef
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import org.junit.jupiter.params.provider.ValueSource
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.StringWriter
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Proxy
import java.net.URLClassLoader
import java.nio.file.Files
import java.nio.file.Path
import java.util.Collections
import java.util.Optional
import java.util.function.Supplier
import java.util.function.UnaryOperator
import java.util.stream.Stream
import javax.lang.model.element.Modifier
import javax.tools.ToolProvider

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

    /** A call whose type argument only its result tells, and a generic class, are given the one that a cast to Java's type does not tell. */
    @ParameterizedTest
    @MethodSource("generics")
    fun typeArgumentIsNamed(type: TypeDef, expected: Any, value: ExpressionDef) {
        val given = VariableDef.MethodParameter("given", BOUNDED)
        val uses = mapOf<String, (MethodDef.MethodDefBuilder) -> MethodDef>(
            "result" to { method -> method.returns(type).build { _, _ -> value.returning() } },
            "local" to { method -> method.returns(type).build { _, _ -> value.newLocal("local") { it.returning() } } },
            "argument" to { method -> method.returns(type).build { self, _ -> self.invoke("take", listOf(type), type, listOf(value)).returning() } },
            "conditional" to { method -> method.returns(type).build { _, _ -> ExpressionDef.IfElse(given.isNonNull, value, value, type).returning() } },
            "switch" to { method -> method.returns(type).build { _, _ -> constant(1).asExpressionSwitch(type, mapOf(constant(1) to value), value).returning() } },
            "lambda" to { method -> method.returns(TypeDef.OBJECT).build { _, _ -> TypeDef.parameterized(ClassTypeDef.of(Supplier::class.java), type).getLambda()
                .implement { _, _ -> value.returning() }.invoke("get", listOf(), TypeDef.OBJECT, listOf()).returning() } },
            "receiver" to { method -> method.returns(TypeDef.STRING).build { _, _ -> value.invoke("toString", TypeDef.STRING).returning() } }
        )
        // Nothing tells the type argument of a raw class that a method is called on
        val isRaw = value is ExpressionDef.NewInstance && value.type !is ClassTypeDef.Parameterized
        for ((use, build) in if (isRaw) uses - "receiver" else uses) {
            val element = TypeDef.TypeVariable("E")
            val entries = mapOf(element)
            val definition = ClassDef.builder("test.Generic").addModifiers(Modifier.PUBLIC)
                .addMethod(MethodDef.builder("take").addModifiers(Modifier.PUBLIC).returns(type).addParameter("taken", type).build { _, (taken) -> taken.returning() })
                .addMethod(MethodDef.builder("entries").addModifiers(Modifier.PUBLIC, Modifier.STATIC).addTypeVariable(TypeDef.TypeVariable("K")).addTypeVariable(element)
                    .returns(entries).addParameter("key", TypeDef.TypeVariable("K")).build { _, _ -> ClassTypeDef.of(Collections::class.java).invokeStatic("emptyMap", listOf(), entries).returning() })
                .addMethod(MethodDef.builder("nothing").addModifiers(Modifier.PUBLIC, Modifier.STATIC).addTypeVariable(element).returns(listsOf(comparableOf(TypeDef.wildcardSubtypeOf(element))))
                    .build { _, _ -> ClassTypeDef.of(Collections::class.java).invokeStatic("emptyList", listOf(), listsOf(comparableOf(TypeDef.wildcardSubtypeOf(element)))).returning() })
                .addMethod(build(MethodDef.builder("run").addModifiers(Modifier.PUBLIC).addParameter("given", BOUNDED))).build()
            assertEquals(if (use == "receiver") expected.toString() else expected, invokeRun(definition, 5), use)
        }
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

    /** So is an argument of a method that a generated class or interface inherits, where that is in the same file or only the compiler knows it. */
    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun nullableArgumentOfAnInheritedMethodIsCompared(known: Boolean) {
        val parent = ClassTypeDef.of("test.Parent")
        val context = contextOf(parent.name, ClassElement.of(Comparable::class.java))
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
            compileAndLoad(*definitions.map { if (known) render(it) else render(it, context) }.toTypedArray()).use { loader ->
                val cls = loader.loadClass(version.name)
                val outcome = { value: String? -> outcomeOf { cls.getMethod("run", String::class.java).invoke(cls.getConstructor().newInstance(), value) } }
                assertEquals(listOf(3, NullPointerException::class.java), listOf(outcome("ab"), outcome(null)), "${definitions[0].javaClass}")
            }
        }
    }

    /** A method of another class that is named as the one of `Comparable` takes null, also where nothing is known of the class. */
    @Test
    fun nullIsPassedToAnotherMethodOfTheName() {
        val nullable = TypeDef.STRING.makeNullable()
        val compareTo = MethodDef.builder("compareTo").addModifiers(Modifier.PUBLIC).returns(TypeDef.Primitive.INT).addParameter("other", nullable)
            .build { _, (other) -> ExpressionDef.IfElse(other.isNull, constant(1), constant(2), TypeDef.Primitive.INT).returning() }
        val version = ClassDef.builder("test.Version").addModifiers(Modifier.PUBLIC).addMethod(compareTo).build()
        val caller = ClassDef.builder("test.Caller").addModifiers(Modifier.PUBLIC).addMethod(MethodDef.builder("run").addModifiers(Modifier.PUBLIC)
            .returns(TypeDef.Primitive.INT).addParameter("value", nullable).build { _, (value) -> compared(ClassTypeDef.of(version.name).instantiate(), value) }).build()
        for (context in listOf(null, contextOf(version.name))) {
            compileAndLoad(render(version), render(caller, context)).use { loader ->
                val cls = loader.loadClass(caller.name)
                assertEquals(listOf(2, 1), listOf("ab", null).map { cls.getMethod("run", String::class.java).invoke(cls.getConstructor().newInstance(), it) })
            }
        }
    }

    /** So does an overload for another type of a class that is `Comparable`. */
    @Test
    fun nullIsPassedToAnOverloadForAnotherType() {
        val nullable = TypeDef.STRING.makeNullable()
        val type = ClassTypeDef.of("test.Version")
        val method = { MethodDef.builder("compareTo").addModifiers(Modifier.PUBLIC).returns(TypeDef.Primitive.INT) }
        val version = ClassDef.builder(type.name).addModifiers(Modifier.PUBLIC).addSuperinterface(comparableOf(type))
            .addMethod(method().overrides().addParameter("other", type).build { _, _ -> constant(0).returning() })
            .addMethod(method().addParameter("other", nullable).build { _, (other) -> ExpressionDef.IfElse(other.isNull, constant(1), constant(2), TypeDef.Primitive.INT).returning() }).build()
        val caller = ClassDef.builder("test.Caller").addModifiers(Modifier.PUBLIC).addMethod(MethodDef.builder("run").addModifiers(Modifier.PUBLIC).returns(TypeDef.Primitive.INT)
            .addParameter("value", nullable).build { _, (value) -> type.instantiate().invoke("compareTo", listOf<TypeDef>(TypeDef.STRING), TypeDef.Primitive.INT, listOf(value)).returning() }).build()
        val element = proxy(ClassElement::class.java, mapOf("getName" to { type.name }, "getTypeArguments" to { mapOf("T" to proxy(ClassElement::class.java, mapOf("getName" to { type.name }))) }))
        for (context in listOf(null, contextOf(type.name, ClassElement.of(Comparable::class.java, AnnotationMetadata.EMPTY_METADATA, mapOf("T" to element))))) {
            compileAndLoad(render(version), render(caller, context)).use { loader ->
                val cls = loader.loadClass(caller.name)
                assertEquals(listOf(2, 1), listOf("ab", null).map { cls.getMethod("run", String::class.java).invoke(cls.getConstructor().newInstance(), it) })
            }
        }
    }

    /** So is an overload of a class that is compared to an array, which another class calls by name. */
    @Test
    fun nullIsPassedToAnOverloadOfAComparableOfArrays() {
        val nullable = TypeDef.STRING.makeNullable()
        val arrays = TypeDef.STRING.array()
        val method = { MethodDef.builder("compareTo").addModifiers(Modifier.PUBLIC).returns(TypeDef.Primitive.INT) }
        val version = ClassDef.builder("test.Version").addModifiers(Modifier.PUBLIC).addSuperinterface(comparableOf(arrays))
            .addMethod(method().overrides().addParameter("other", arrays).build { _, _ -> constant(0).returning() })
            .addMethod(method().addParameter("other", nullable).build { _, (other) -> ExpressionDef.IfElse(other.isNull, constant(1), constant(2), TypeDef.Primitive.INT).returning() }).build()
        val type = ClassTypeDef.of(version.name)
        val caller = { given: TypeDef, parameter: TypeDef -> ClassDef.builder("test.Caller").addModifiers(Modifier.PUBLIC).addMethod(MethodDef.builder("run").addModifiers(Modifier.PUBLIC).returns(TypeDef.Primitive.INT)
            .addParameter("value", given).build { _, (value) -> type.instantiate().invoke("compareTo", listOf(parameter), TypeDef.Primitive.INT, listOf(value)).returning() }).build() }
        val context = contextOf(type.name, ClassElement.of(Comparable::class.java, AnnotationMetadata.EMPTY_METADATA, mapOf("T" to ClassElement.of(String::class.java).toArray())))
        for ((given, parameter, results) in listOf(Triple(nullable, TypeDef.STRING, listOf("ab" to 2, null to 1)), Triple(arrays.makeNullable(), arrays, listOf(arrayOf("ab") to 0)))) {
            compileAndLoad(render(version), render(caller(given, parameter), context)).use { loader ->
                val cls = loader.loadClass("test.Caller")
                val run = cls.methods.single { it.name == "run" }
                assertEquals(results.map { it.second }, results.map { run.invoke(cls.getConstructor().newInstance(), it.first) })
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

    /** A `clone` gives null where the model does, which the one of Kotlin is not declared to. */
    @Test
    fun cloneGivesNull() {
        for (returned in listOf(TypeDef.OBJECT, TypeDef.OBJECT.makeNullable(), TypeDef.STRING.makeNullable(), ClassTypeDef.of("test.Copy"), BOUNDED.makeNullable())) {
            val held = FieldDef.builder("held", returned.makeNullable()).addModifiers(Modifier.PUBLIC).build()
            // A value typed nullable is asserted where the model gives a type that is not, as in any method
            val values = listOf<(ExpressionDef) -> ExpressionDef>({ nullValue() }, { ExpressionDef.IfElse(it.isNull, nullValue(), it, returned) }, { it }).take(if (returned.isNullable) 3 else 2)
            for (value in values) {
                val clone = MethodDef.builder("clone").addModifiers(Modifier.PUBLIC).returns(returned).build { self, _ -> value(self.field(held)).returning() }
                val definition = ClassDef.builder("test.Copy").addModifiers(Modifier.PUBLIC).addSuperinterface(CLONEABLE).addField(held).addMethod(clone)
                    .addMethod(MethodDef.builder("run").addModifiers(Modifier.PUBLIC).returns(TypeDef.OBJECT.makeNullable()).build { self, _ -> self.invoke(clone).returning() }).build()
                compile(definition).use { loader ->
                    val cls = loader.loadClass(definition.name)
                    val copy = cls.getConstructor().newInstance()
                    assertEquals(listOf(null, null), listOf("clone", "run").map { cls.getMethod(it).invoke(copy) }, render(definition))
                }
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

    /** So does one of a class whose interface is compiled with it, which only the compiler knows. */
    @Test
    fun cloneIsInheritedFromATypeOfTheCompiler() {
        val parent = InterfaceDef.builder("test.Parent").addModifiers(Modifier.PUBLIC).addSuperinterface(CLONEABLE).build()
        val copy = ClassDef.builder("test.Copy").addModifiers(Modifier.PUBLIC).addSuperinterface(ClassTypeDef.of(parent.name))
            .addMethod(MethodDef.builder("clone").addModifiers(Modifier.PUBLIC).returns(TypeDef.OBJECT).build { _, _ -> constant("ab").returning() }).build()
        compileAndLoad(render(parent), render(copy, contextOf(parent.name, ClassElement.of(Cloneable::class.java)))).use { loader ->
            val cls = loader.loadClass(copy.name)
            assertEquals("ab", cls.getMethod("clone").invoke(cls.getConstructor().newInstance()))
        }
    }

    /** Java is given a `Comparable` with the bound of the model, for which Kotlin's has no argument. */
    @Test
    fun resultHasItsBoundInJava() {
        val bounded = BOUNDED
        val list = TypeDef.parameterized(ClassTypeDef.of(List::class.java), bounded)
        val method = { name: String, type: TypeDef -> MethodDef.builder(name).addModifiers(Modifier.PUBLIC).returns(type) }
        val given = method("given", bounded).addParameter("value", bounded).build { _, (value) -> value.returning() }
        val number = method("number", bounded).build { _, _ -> constant(5).returning() }
        val absent = method("absent", bounded.makeNullable()).addParameter("value", bounded.makeNullable()).build { _, (value) ->
            ExpressionDef.IfElse(value.isNull, nullValue(), value, bounded.makeNullable()).returning()
        }
        val listed = method("listed", list).addParameter("value", bounded).build { _, (value) ->
            ClassTypeDef.of(Collections::class.java).invokeStatic("singletonList", listOf<TypeDef>(TypeDef.OBJECT), list, listOf(value)).returning()
        }
        val supplier = TypeDef.parameterized(ClassTypeDef.of(Supplier::class.java), bounded)
        val shared = method("shared", bounded).addModifiers(Modifier.STATIC).build { _, _ -> constant(8).returning() }
        val supplied = method("supplied", supplier).build { self, _ -> supplier.getLambda().implement { _, _ -> self.invoke(number).returning() }.returning() }
        val referred = method("referred", supplier).build { self, _ -> supplier.methodReference(self, number).returning() }
        val referredStatically = method("referredStatically", supplier).build { _, _ -> supplier.staticMethodReference(ClassTypeDef.of("test.Bounded"), shared).returning() }
        val called = method("called", TypeDef.OBJECT).build { self, _ ->
            self.invoke(given, self.invoke(number)).newLocal("local") { local ->
                StatementDef.multi(local.assign(self.invoke(listed, local).invoke("get", listOf<TypeDef>(TypeDef.Primitive.INT), bounded, listOf(constant(0)))),
                    local.assign(self.invoke("given", listOf<TypeDef>(COMPARABLE), COMPARABLE, listOf(local))),
                    self.invoke("given", listOf<TypeDef>(COMPARABLE), TypeDef.OBJECT, listOf(local)).returning())
            }
        }
        val definition = ClassDef.builder("test.Bounded").addModifiers(Modifier.PUBLIC).addMethods(listOf(given, number, absent, listed, shared, supplied, referred, referredStatically, called)).build()
        val caller = """
            package test;
            public class Caller {
                public static Object run(Bounded bounded) {
                    Comparable<? extends Number> given = bounded.given(6);
                    Comparable<? extends Number> number = bounded.number();
                    Comparable<? extends Number> absent = bounded.absent(null);
                    java.util.List<Comparable<? extends Number>> listed = bounded.listed(7);
                    return java.util.Arrays.asList(given, number, absent, listed.get(0), bounded.supplied().get(), bounded.referred().get(), bounded.referredStatically().get(), bounded.called());
                }
            }""".trimIndent()
        compile(definition).use { loader ->
            withJava(loader, "Caller" to caller) { java ->
                assertEquals(listOf(6, 5, null, 7, 5, 5, 8, 5), java.loadClass("test.Caller").methods.first { it.name == "run" }.invoke(null, newInstance(java, definition)))
            }
        }
    }

    /** So have a field, a property, a component of a record and a parameter of a constructor, whose values are read and assigned with Kotlin's type. */
    @Test
    fun fieldsAndConstructorsHaveTheirBoundInJava() {
        val nullable = BOUNDED.makeNullable()
        val constructor = { MethodDef.constructor().addModifiers(Modifier.PUBLIC) }
        val run = { body: (VariableDef.This, List<VariableDef.MethodParameter>) -> StatementDef -> MethodDef.builder("run").addModifiers(Modifier.PUBLIC).returns(TypeDef.OBJECT).build(body) }
        val field = { name: String, type: TypeDef -> FieldDef.builder(name, type).addModifiers(Modifier.PUBLIC) }
        val parent = ClassDef.builder("test.Parent").addModifiers(Modifier.PUBLIC).addField(field("value", BOUNDED).build())
            .addMethod(constructor().addParameter("value", BOUNDED).build { self, (value) -> self.field("value", BOUNDED).put(value) }).build()
        val assigned = ClassDef.builder("test.Assigned").addModifiers(Modifier.PUBLIC).addField(field("value", BOUNDED).build()).addField(field("other", nullable).build())
            .addField(field("initial", BOUNDED).initializer(constant(3)).build())
            .addField(field("shared", BOUNDED).addModifiers(Modifier.STATIC).initializer(constant(4)).build())
            .addMethod(constructor().addParameter("value", BOUNDED).build { self, (value) -> self.field("value", BOUNDED).put(value) })
            .addMethod(run { self, _ -> StatementDef.multi(self.field("other", nullable).put(self.field("initial", BOUNDED)), self.field("initial", BOUNDED).put(constant(8)),
                ClassTypeDef.of("test.Assigned").getStaticField("shared", BOUNDED).put(self.field("value", BOUNDED)),
                self.field("other", nullable).isNull.ifTrue(constant("null").returning()),
                listOf(self.field("value", BOUNDED), self.field("other", nullable), self.field("initial", BOUNDED), ClassTypeDef.of("test.Assigned").getStaticField("shared", BOUNDED))
                    .let { ClassTypeDef.of(java.util.Arrays::class.java).invokeStatic("asList", listOf<TypeDef>(TypeDef.array(TypeDef.OBJECT)), ClassTypeDef.of(List::class.java), listOf(TypeDef.array(TypeDef.OBJECT).instantiate(it))) }.returning()) })
            .build()
        val child = { name: String, body: (VariableDef.MethodParameter) -> List<StatementDef> -> ClassDef.builder(name).addModifiers(Modifier.PUBLIC).superclass(parent.asTypeDef())
            .addMethod(constructor().addParameter("value", BOUNDED).build { self, (value) -> StatementDef.multi(listOf<StatementDef>(self.superRef().invokeConstructor(listOf(BOUNDED), value)) + body(value)) })
            .addMethod(run { self, _ -> self.superRef().field("value", BOUNDED).returning() }) }
        val bean = ClassDef.builder("test.Bean").addModifiers(Modifier.PUBLIC).addProperty(PropertyDef.builder("value").ofType(BOUNDED).addModifiers(Modifier.PUBLIC).build())
            .addMethod(run { self, _ -> ClassTypeDef.of("test.Bean").instantiate(listOf(BOUNDED), self.field("value", BOUNDED)).field("value", BOUNDED).returning() }).build()
        val record = RecordDef.builder("test.Pair").addModifiers(Modifier.PUBLIC).addProperty(PropertyDef.builder("value").ofType(BOUNDED).build())
            .addMethod(constructor().addParameter("value", BOUNDED).build { self, (value) -> StatementDef.multi(
                value.invoke("toString", listOf(), TypeDef.STRING, listOf()) as StatementDef, self.field("value", BOUNDED).put(value)) })
            .addMethod(run { self, _ -> ClassTypeDef.of("test.Pair").instantiate(listOf(BOUNDED), constant(5)).invoke("value", listOf(), BOUNDED, listOf()).returning() }).build()
        val values = listOf(5)
        for ((definition, expected) in listOf(
            assigned to listOf(5, 3, 8, 5), child("test.Delegating") { emptyList() }.build() to 5, bean to 5, record to 5,
            child("test.Checking") { value -> listOf(value.invoke("toString", listOf(), TypeDef.STRING, listOf()) as StatementDef) }.build() to 5
        )) {
            compile(definition, parent).use { loader ->
                val cls = loader.loadClass(definition.name)
                val created = cls.constructors.single { it.parameterCount == 1 }
                assertEquals("java.lang.Comparable<? extends java.lang.Number>", created.genericParameterTypes.single().typeName, definition.name)
                val types = cls.methods.filter { it.name.startsWith("get") && it.returnType == Comparable::class.java }.map { it.genericReturnType.typeName }.toSet()
                assertEquals(setOf("java.lang.Comparable<? extends java.lang.Number>"), types, definition.name)
                assertEquals(expected, cls.getMethod("run").invoke(created.newInstance(*values.toTypedArray())), definition.name)
            }
        }
        val function = TypeDef.parameterized(ClassTypeDef.of(java.util.function.Function::class.java), BOUNDED, parent.asTypeDef())
        val factory = InterfaceDef.builder("test.Factory").addModifiers(Modifier.PUBLIC)
            .addMethod(MethodDef.builder("create").addModifiers(Modifier.PUBLIC, Modifier.ABSTRACT).returns(parent.asTypeDef()).addParameter("value", BOUNDED).build()).build()
        for ((type, name) in listOf(function to "apply", factory.asTypeDef() to "create")) {
            val creating = ClassDef.builder("test.Creating").addModifiers(Modifier.PUBLIC).addMethod(run { _, _ -> type.constructorReference(parent.asTypeDef(), constructor().addParameter("value", BOUNDED).build())
                .invoke(name, listOf<TypeDef>(BOUNDED), parent.asTypeDef(), listOf(constant(5))).field("value", BOUNDED).returning() }).build()
            compile(creating, parent, factory).use { loader -> assertEquals(5, loader.loadClass(creating.name).getMethod("run").invoke(newInstance(loader, creating)), name) }
        }
        val constants = EnumDef.builder("test.Constants").addModifiers(Modifier.PUBLIC).addEnumConstant("FIVE", constant(5)).addField(FieldDef.builder("value", BOUNDED).addModifiers(Modifier.PRIVATE, Modifier.FINAL).build())
            .addMethod(MethodDef.constructor().addModifiers(Modifier.PRIVATE).addParameter("value", BOUNDED).build { self, (value) -> self.field("value", BOUNDED).put(value) })
            .addMethod(run { self, _ -> self.field("value", BOUNDED).returning() }).build()
        compile(constants).use { loader ->
            val cls = loader.loadClass(constants.name)
            assertEquals(5, cls.getMethod("run").invoke(cls.enumConstants.single()))
        }
    }

    /** An enum constant is created with the constructor that takes its arguments, of those with as many parameters. */
    @Test
    fun enumConstantSelectsTheConstructor() {
        val create = { type: TypeDef, text: (ExpressionDef) -> ExpressionDef ->
            MethodDef.constructor().addModifiers(Modifier.PRIVATE).addParameter("value", type).addParameter("other", TypeDef.OBJECT).build { self, (value) -> self.field("text", TypeDef.STRING).put(text(value)) }
        }
        val described = { value: ExpressionDef -> ClassTypeDef.of(String::class.java).invokeStatic("valueOf", listOf<TypeDef>(TypeDef.OBJECT), TypeDef.STRING, listOf(value)) }
        // Java takes the one of a primitive before it boxes the argument
        val ofLong = create(TypeDef.Primitive.LONG) { constant("long") }
        for ((more, number) in listOf(listOf<MethodDef>() to "5", listOf(ofLong) to "long")) {
            val constants = EnumDef.builder("test.Constants").addModifiers(Modifier.PUBLIC)
                .addEnumConstant("TEXT", constant("ab"), constant("b")).addEnumConstant("FIVE", constant(5), constant("b"))
                .addField(FieldDef.builder("text", TypeDef.STRING).addModifiers(Modifier.PRIVATE, Modifier.FINAL).build())
                .addMethod(create(TypeDef.STRING) { it }).addMethod(create(BOUNDED, described)).addMethods(more)
                .addMethod(MethodDef.builder("run").addModifiers(Modifier.PUBLIC).returns(TypeDef.STRING).build { self, _ -> self.field("text", TypeDef.STRING).returning() }).build()
            compile(constants).use { loader ->
                val cls = loader.loadClass(constants.name)
                assertEquals(listOf("ab", number), cls.enumConstants.map { cls.getMethod("run").invoke(it) })
            }
        }
    }

    /** An overload that is inherited is not taken for the one of the type itself. */
    @Test
    fun overloadOfTheParentIsCalled() {
        val take = { type: TypeDef, result: String -> MethodDef.builder("take").addModifiers(Modifier.PUBLIC).returns(TypeDef.STRING).addParameter("value", type).build { _, _ -> constant(result).returning() } }
        val parent = ClassDef.builder("test.Parent").addModifiers(Modifier.PUBLIC).addMethod(take(TypeDef.STRING, "text")).build()
        for ((value, expected) in listOf(constant("a") to "text", constant(1) to "number")) {
            val type = if (expected == "text") TypeDef.STRING else BOUNDED
            val run = MethodDef.builder("run").addModifiers(Modifier.PUBLIC).returns(TypeDef.STRING).build { self, _ -> self.invoke("take", listOf(type), TypeDef.STRING, listOf(value)).returning() }
            val definition = ClassDef.builder("test.Child").addModifiers(Modifier.PUBLIC).superclass(parent.asTypeDef()).addMethod(take(BOUNDED, "number")).addMethod(run).build()
            compile(definition, parent).use { loader -> assertEquals(expected, loader.loadClass(definition.name).getMethod("run").invoke(newInstance(loader, definition))) }
        }
    }

    /** The bound that is a variable is the argument of the receiver, or is inferred. */
    @Test
    fun boundIsAVariable() {
        val variable = TypeDef.variable("T", TypeDef.of(Number::class.java))
        val bounded = comparableOf(TypeDef.wildcardSubtypeOf(variable))
        val same = { MethodDef.builder("same").addModifiers(Modifier.PUBLIC).returns(bounded).addParameter("value", bounded) }
        val sink = ClassDef.builder("test.Sink").addModifiers(Modifier.PUBLIC).addTypeVariable(variable).addField(FieldDef.builder("value", bounded.makeNullable()).addModifiers(Modifier.PUBLIC).build())
            .addMethod(same().build { self, (value) -> StatementDef.multi(self.field("value", bounded.makeNullable()).put(value), value.returning()) })
            .addMethod(MethodDef.builder("again").addModifiers(Modifier.PUBLIC).returns(bounded).addParameter("value", bounded).build { self, (value) -> self.invoke(same().build(), value).returning() }).build()
        val changer = InterfaceDef.builder("test.Changer").addModifiers(Modifier.PUBLIC).addTypeVariable(variable).addMethod(same().addModifiers(Modifier.ABSTRACT).build()).build()
        val inferring = MethodDef.builder("inferring").addModifiers(Modifier.PUBLIC).addTypeVariable(variable).returns(bounded).addParameter("value", bounded).build { _, (value) -> value.returning() }
        val self = TypeDef.variable("T", comparableOf(TypeDef.variable("T")))
        val recursive = MethodDef.builder("recursive").addModifiers(Modifier.PUBLIC).addTypeVariable(self).returns(comparableOf(TypeDef.wildcardSubtypeOf(self)))
            .addParameter("value", comparableOf(TypeDef.wildcardSubtypeOf(self))).build { _, (value) -> value.returning() }
        val integer = TypeDef.of(Int::class.javaObjectType)
        val integers = comparableOf(TypeDef.wildcardSubtypeOf(integer))
        val typed = listOf(integers)
        val (sinkOf, changerOf) = listOf(sink, changer).map { TypeDef.parameterized((it.asTypeDef() as ClassTypeDef.Parameterized).rawType, integer) }
        val onSink = { use: (VariableDef) -> StatementDef -> sinkOf.instantiate().newLocal("sink", use) }
        val uses = mapOf<String, (ExpressionDef, ExpressionDef) -> ExpressionDef>(
            "inferred" to { self, value -> self.invoke(inferring, value) },
            "inferred of a constant" to { self, _ -> self.invoke(inferring, constant(5)) },
            "inferred of itself" to { self, _ -> self.invoke(recursive, constant(5)) },
            "lambda" to { _, value -> changerOf.getLambda().implement { _, (given) -> given.returning() }.invoke("same", typed, integers, listOf(value)) },
            "reference" to { self, value -> changerOf.methodReference(self, inferring).invoke("same", typed, integers, listOf(value)) }
        )
        val statements = uses.mapValues { (_, use) -> { self: ExpressionDef, value: ExpressionDef -> use(self, value).returning() } } + mapOf(
            "typed" to { _, value -> onSink { it.invoke("same", typed, integers, listOf(value)).returning() } },
            "declared" to { _, value -> onSink { it.invoke(same().build(), value).returning() } },
            "nested" to { _, value -> onSink { it.invoke("again", typed, integers, listOf(value)).returning() } },
            "erased" to { _, value -> onSink { it.invoke("same", listOf<TypeDef>(COMPARABLE), COMPARABLE, listOf(value)).returning() } },
            "field" to { _, value -> onSink { StatementDef.multi(it.field("value", integers.makeNullable()).put(value), it.field("value", integers.makeNullable()).returning()) } }
        )
        for ((name, use) in statements + ("inferred of a nullable value" to statements.getValue("inferred"))) {
            val definition = ClassDef.builder("test.Use").addModifiers(Modifier.PUBLIC).addMethod(inferring).addMethod(recursive).addMethod(MethodDef.builder("run").addModifiers(Modifier.PUBLIC).returns(TypeDef.OBJECT)
                .addParameter("value", if ("nullable" in name) integers.makeNullable() else integers).build { self, (value) -> use(self, value) }).build()
            compile(definition, sink, changer).use { loader ->
                assertEquals(5, loader.loadClass(definition.name).getMethod("run", Comparable::class.java).invoke(newInstance(loader, definition), 5), name)
            }
        }
    }

    /** The method of a compiled type is found where it takes arrays too. */
    @Test
    fun methodThatTakesArraysIsOverridden() {
        val integers = TypeDef.array(TypeDef.of(Int::class.javaObjectType))
        val definition = ClassDef.builder("test.Chooser").addModifiers(Modifier.PUBLIC)
            .addSuperinterface(TypeDef.parameterized(ClassTypeDef.of(JavaResults.NumberChooser::class.java), TypeDef.of(Int::class.javaObjectType)))
            .addMethod(MethodDef.builder("choose").addModifiers(Modifier.PUBLIC).overrides().returns(BOUNDED).addParameter("names", TypeDef.array(TypeDef.STRING))
                .addParameter("numbers", TypeDef.array(TypeDef.Primitive.INT, 2)).addParameter("values", integers).addParameter("value", BOUNDED).build { _, parameters -> parameters[3].returning() }).build()
        compile(definition).use { loader ->
            val chooser = newInstance(loader, definition) as JavaResults.NumberChooser<*>
            assertEquals(5, JavaResults.NumberChooser::class.java.methods.single().invoke(chooser, arrayOf<String>(), arrayOf<IntArray>(), arrayOf<Int>(), 5))
        }
    }

    /** The method of a compiled type is found where another one names a type that is not there. */
    @Test
    fun methodOfAnIncompleteTypeIsOverridden() {
        val classpath = System.getProperty("java.class.path").split(File.pathSeparator).map { File(it).toURI().toURL() }
        val source = object : URLClassLoader(classpath.toTypedArray(), ClassLoader.getPlatformClassLoader()) {
            override fun findClass(name: String): Class<*> = if (name == JavaResults.Hidden::class.java.name) throw ClassNotFoundException(name) else super.findClass(name)
        }.use { it.loadClass(IncompleteSource::class.java.name).getMethod("get").invoke(null) as String }
        compileAndLoad(source).use { loader ->
            val changer = loader.loadClass("test.Incomplete").getConstructor().newInstance() as JavaResults.IncompleteChanger
            assertEquals(5, JavaResults.IncompleteChanger::class.java.getMethod("number", Comparable::class.java).invoke(changer, 5))
            // The field of a class that has one of such a type
            assertEquals(5, changer.javaClass.getMethod("held", JavaResults.IncompleteHolder::class.java).invoke(changer, JavaResults.IncompleteHolder()))
        }
    }

    /** A null is passed to the overload of the model, whatever `Comparable` that one takes. */
    @Test
    fun nullSelectsTheOverload() {
        val nullable = TypeDef.STRING.makeNullable()
        val overload = { type: TypeDef, name: String -> MethodDef.builder("take").addModifiers(Modifier.PUBLIC).returns(TypeDef.STRING).addParameter("value", type)
            .build { _, _ -> constant(name).returning() } }
        val bounded = overload(BOUNDED.makeNullable(), "bounded")
        val text = overload(nullable, "text")
        for ((method, expected) in listOf(bounded to "bounded", text to "text")) {
            for (value in listOf(nullValue(), Constant(BOUNDED.makeNullable(), null))) {
                val definition = ClassDef.builder("test.Overloads").addModifiers(Modifier.PUBLIC).addMethod(bounded).addMethod(text)
                    .addMethod(MethodDef.builder("run").addModifiers(Modifier.PUBLIC).returns(TypeDef.STRING).build { self, _ -> self.invoke(method, value).returning() }).build()
                assertEquals(expected, invokeRun(definition), render(definition))
            }
        }
    }

    /** An interface of the sources has the types Kotlin gives it, as a compiled one has. */
    @Test
    fun interfaceOfTheSourcesIsImplemented() {
        val type = ClassTypeDef.of("test.Source")
        val change = { MethodDef.builder("change").addModifiers(Modifier.PUBLIC).returns(BOUNDED).addParameter("value", BOUNDED) }
        val definition = ClassDef.builder("test.Implementation").addModifiers(Modifier.PUBLIC).addSuperinterface(type).addMethod(change().overrides().build { _, (value) -> value.returning() })
            .addMethod(MethodDef.builder("run").addModifiers(Modifier.PUBLIC).returns(TypeDef.OBJECT).addParameter("source", type).build { _, (source) -> source.invoke(change().build(), constant(5)).returning() }).build()
        // The argument the compiler has for the one of Java, and for the one of Kotlin
        val any = ClassElement.of(Any::class.java)
        val variable = proxy(GenericPlaceholderElement::class.java, mapOf("getName" to { any.name }, "getVariableName" to { "T" }, "getBounds" to { listOf(any) },
            "getDeclaringElement" to { Optional.of(ClassElement.of(Comparable::class.java)) }))
        for ((name, bound) in listOf("java.lang.Comparable<out Number>" to ClassElement.of(Number::class.java), "Comparable<*>" to variable)) {
            val comparable = comparableElementOf(bound)
            val context = contextOf(elementOf(type.name) { listOf(methodElementOf(it, "change", comparable, comparable)) })
            compileAndLoad(render(definition, context), "package test\ninterface Source {\n    fun change(value: $name): $name\n}\n").use { loader ->
                val cls = loader.loadClass(definition.name)
                val implementation = cls.getConstructor().newInstance()
                assertEquals(5, cls.getMethod("run", loader.loadClass(type.name)).invoke(implementation, implementation), name)
            }
        }
    }

    /** A method overrides the one of its parameters, also where another interface declares one of the name. */
    @Test
    fun methodOfTheSecondInterfaceIsOverridden() {
        val text = ClassElement.of(String::class.java)
        val comparable = comparableElementOf(ClassElement.of(Number::class.java))
        val first = elementOf("test.First") { listOf(methodElementOf(it, "change", text, text)) }
        val second = elementOf("test.Second") { listOf(methodElementOf(it, "change", comparable, comparable), methodElementOf(it, "join", text, comparable, ClassElement.of(CharSequence::class.java))) }
        val change = { type: TypeDef -> MethodDef.builder("change").addModifiers(Modifier.PUBLIC).overrides().returns(type).addParameter("value", type).build { _, (value) -> value.returning() } }
        val join = MethodDef.builder("join").addModifiers(Modifier.PUBLIC).overrides().returns(TypeDef.STRING).addParameter("value", BOUNDED).addParameter("text", TypeDef.of(CharSequence::class.java))
            .build { _, (_, other) -> other.invoke("toString", TypeDef.STRING).returning() }
        // Called with the types of the arguments, of which one is narrower
        val run = MethodDef.builder("run").addModifiers(Modifier.PUBLIC).returns(TypeDef.STRING).addParameter("second", ClassTypeDef.of(second.name))
            .build { _, (given) -> given.invoke("join", listOf(BOUNDED, TypeDef.STRING), TypeDef.STRING, listOf(given.invoke("change", listOf(BOUNDED), BOUNDED, listOf(constant(5))), constant("ab"))).returning() }
        val definition = ClassDef.builder("test.Both").addModifiers(Modifier.PUBLIC).addSuperinterface(ClassTypeDef.of(first.name)).addSuperinterface(ClassTypeDef.of(second.name))
            .addMethod(change(TypeDef.STRING)).addMethod(change(BOUNDED)).addMethod(join).addMethod(run).build()
        val sources = "package test\ninterface First {\n    fun change(value: String): String\n}\ninterface Second {\n    fun change(value: java.lang.Comparable<out Number>): java.lang.Comparable<out Number>\n" +
            "    fun join(value: java.lang.Comparable<out Number>, text: CharSequence): String\n}\n"
        compileAndLoad(render(definition, contextOf(first, second)), sources).use { loader ->
            val cls = loader.loadClass(definition.name)
            val both = cls.getConstructor().newInstance()
            assertEquals("ab", cls.getMethod("run", loader.loadClass(second.name)).invoke(both, both))
        }
    }

    /** A variable of a compiled method is its own, and not the one of the type that has the same name. */
    @Test
    fun variableOfACompiledMethodIsInferred() {
        val type = TypeDef.parameterized(ClassTypeDef.of(Ranking::class.java), TypeDef.STRING)
        val integers = comparableOf(TypeDef.wildcardSubtypeOf(TypeDef.of(Int::class.javaObjectType)))
        for (name in listOf("number", "any")) {
            for ((named, given) in listOf(BOUNDED to BOUNDED, BOUNDED to integers, COMPARABLE to BOUNDED, COMPARABLE to integers)) {
                val definition = ClassDef.builder("test.Describing").addModifiers(Modifier.PUBLIC).addMethod(MethodDef.builder("run").addModifiers(Modifier.PUBLIC).returns(TypeDef.STRING).addParameter("source", type)
                    .addParameter("value", given).build { _, (source, value) -> source.invoke(name, listOf(named), TypeDef.STRING, listOf(value)).returning() }).build()
                val ranking = proxy(Ranking::class.java, mapOf(name to { arguments -> arguments[0].toString() }))
                assertEquals("5", invokeRun(definition, ranking, 5), "$name of $named, given $given")
            }
        }
    }

    /** An interface of Kotlin that is compiled has Java's `Comparable` where it names that one, and its own in another member. */
    @Test
    fun compiledInterfaceIsImplemented() {
        val integer = TypeDef.of(Int::class.javaObjectType)
        val type = TypeDef.parameterized(ClassTypeDef.of(Ranking::class.java), integer)
        val types = mapOf("rank" to BOUNDED, "order" to comparableOf(TypeDef.wildcardSubtypeOf(integer)), "keep" to comparableOf(TypeDef.wildcard()))
        for ((name, comparable) in types) {
            val methods = types.map { (each, of) ->
                MethodDef.builder(each).addModifiers(Modifier.PUBLIC).overrides().returns(of).addParameter("value", of).build { _, (value) -> value.returning() }
            }
            // By the types of the declaration, and by the raw ones
            for (named in listOf(comparable, COMPARABLE)) {
                val run = MethodDef.builder("run").addModifiers(Modifier.PUBLIC).returns(TypeDef.OBJECT).addParameter("source", type)
                    .build { _, (source) -> source.invoke(name, listOf(named), named, listOf(constant(5))).returning() }
                val definition = ClassDef.builder("test.Implementation").addModifiers(Modifier.PUBLIC).addSuperinterface(type).addMethods(methods).addMethod(run).build()
                compile(definition).use { loader ->
                    val cls = loader.loadClass(definition.name)
                    val implementation = cls.getConstructor().newInstance()
                    assertEquals(5, cls.getMethod("run", Ranking::class.java).invoke(implementation, implementation), "$name of $named")
                }
            }
        }
    }

    /** A method that overrides one of varargs takes them as that one does, and is given an array or an element of it. */
    @Test
    fun varargsAreTaken() {
        val types = listOf(ClassTypeDef.of(Taker::class.java), ClassTypeDef.of(JavaResults.NumberTaker::class.java))
        val arguments = mapOf<String, (ExpressionDef) -> ExpressionDef>("array" to { BOUNDED.array().instantiate(it, constant(4)) }, "element" to { it })
        val first = MethodDef.builder("first").addModifiers(Modifier.PUBLIC).overrides().returns(TypeDef.OBJECT).addParameter("values", BOUNDED.array())
            .build { _, (values) -> values.arrayElement(0).returning() }
        for (type in types) {
            for ((name, argument) in arguments) {
                val implementation = ClassTypeDef.of("test.Implementation")
                for (receiver in listOf(type, implementation)) {
                    val definition = ClassDef.builder(implementation.name).addModifiers(Modifier.PUBLIC).addSuperinterface(type).addMethod(first)
                        .addMethod(MethodDef.builder("run").addModifiers(Modifier.PUBLIC).returns(TypeDef.OBJECT).addParameter("value", BOUNDED)
                            .build { _, (value) -> implementation.instantiate().cast(receiver).invoke("first", listOf(BOUNDED.array()), TypeDef.OBJECT, listOf(argument(value))).returning() }).build()
                    assertEquals(5, invokeRun(definition, 5), "$name of $receiver")
                }
            }
        }
    }

    /** The variable of a method is of what the elements of the varargs are of, and is an array where the result has more dimensions than it is declared with. */
    @Test
    fun variableOfAnArrayIsInferred() {
        val type = ClassTypeDef.of(Taker::class.java)
        val integers = comparableOf(TypeDef.wildcardSubtypeOf(TypeDef.of(Int::class.javaObjectType)))
        val taker = proxy(Taker::class.java, mapOf("any" to { arguments -> (arguments[0] as Array<*>)[0] }, "arrays" to { arrayOf<Array<Comparable<*>>>(arrayOf(5)) }))
        for (given in listOf(integers, BOUNDED)) {
            for (argument in listOf<(ExpressionDef) -> ExpressionDef>({ it }, { given.array().instantiate(it) })) {
                val definition = ClassDef.builder("test.Taken").addModifiers(Modifier.PUBLIC).addMethod(MethodDef.builder("run").addModifiers(Modifier.PUBLIC).returns(TypeDef.OBJECT)
                    .addParameter("source", type).addParameter("value", given).build { _, (source, value) -> source.invoke("any", listOf(BOUNDED.array()), TypeDef.OBJECT, listOf(argument(value))).returning() }).build()
                assertEquals(5, invokeRun(definition, taker, 5), "$given")
            }
        }
        val arrays = ClassDef.builder("test.Taken").addModifiers(Modifier.PUBLIC).addMethod(MethodDef.builder("run").addModifiers(Modifier.PUBLIC).returns(BOUNDED.array(2)).addParameter("source", type)
            .build { _, (source) -> source.invoke("arrays", listOf(TypeDef.of(Class::class.java)), BOUNDED.array(2), listOf(constant(TypeDef.OBJECT))).newLocal("local") { it.returning() } }).build()
        assertEquals(5, (invokeRun(arrays, taker) as Array<*>).let { (it[0] as Array<*>)[0] })
    }

    /** The type argument of a method of the sources, which only the compiler knows, is named too. */
    @Test
    fun typeArgumentOfAMethodOfTheSourcesIsNamed() {
        val variable = proxy(GenericPlaceholderElement::class.java, mapOf("getName" to { "java.lang.Object" }, "getVariableName" to { "E" }, "getBounds" to { listOf<ClassElement>(ClassElement.of(Any::class.java)) }))
        val returned = ClassElement.of(List::class.java, AnnotationMetadata.EMPTY_METADATA, mapOf("E" to variable))
        val context = contextOf(elementOf("test.Source") { owner -> listOf(proxy(MethodElement::class.java, mapOf("getName" to { "empty" }, "getParameters" to { arrayOf<ParameterElement>() },
            "getGenericReturnType" to { returned }, "getReturnType" to { returned }, "getDeclaringType" to { owner }, "getDeclaredTypeVariables" to { listOf(variable) }))) })
        val lists = listsOf(BOUNDED)
        for ((returns, use) in listOf<Pair<TypeDef, (ExpressionDef) -> ExpressionDef>>(TypeDef.STRING to { it.invoke("toString", TypeDef.STRING) }, lists to { it })) {
            val definition = ClassDef.builder("test.Named").addModifiers(Modifier.PUBLIC).addMethod(MethodDef.builder("run").addModifiers(Modifier.PUBLIC).returns(returns).addParameter("source", ClassTypeDef.of("test.Source"))
                .build { _, (source) -> use(source.invoke("empty", listOf(), lists, listOf())).returning() }).build()
            compileAndLoad(render(definition, context), "package test\nopen class Source {\n    fun <E> empty(): List<E> = listOf()\n}\n").use { loader ->
                val cls = loader.loadClass(definition.name)
                val source = loader.loadClass("test.Source")
                assertEquals("[]", cls.getMethod("run", source).invoke(cls.getConstructor().newInstance(), source.getConstructor().newInstance()).toString())
            }
        }
    }

    /** A method that overrides one has the types of that one, whether it is of a compiled type, of a type argument or of a generated one. */
    @Test
    fun overrideHasTheBoundOfTheOverridden() {
        val method = { name: String -> MethodDef.builder(name).addModifiers(Modifier.PUBLIC).returns(BOUNDED).addParameter("value", BOUNDED) }
        val changer = InterfaceDef.builder("test.Changer").addModifiers(Modifier.PUBLIC).addMethod(method("change").addModifiers(Modifier.ABSTRACT).build()).build()
        val change = changer.methods[0]
        val operator = TypeDef.parameterized(ClassTypeDef.of(UnaryOperator::class.java), BOUNDED)
        val compiled = TypeDef.of(JavaResults.NumberChanger::class.java)
        val types = listOf(listOf(compiled) to "number", listOf(operator) to "apply", listOf(changer.asTypeDef()) to "change", listOf(ClassTypeDef.of(changer.name)) to "change",
            listOf(operator, changer.asTypeDef()) to "change", listOf(operator, ClassTypeDef.of(changer.name)) to "change", listOf(changer.asTypeDef(), compiled) to "number")
        for ((parents, name) in types) {
            val definition = ClassDef.builder("test.Changed").addModifiers(Modifier.PUBLIC)
            parents.forEach { definition.addSuperinterface(it) }
            for (declared in listOf("number", "apply", "change").filter { it == name || parents.any { parent -> (parent as ClassTypeDef).simpleName == mapOf("apply" to "UnaryOperator", "change" to "Changer")[it] } }) {
                definition.addMethod(method(declared).overrides().build { _, (value) -> value.returning() })
            }
            compileAndLoad(render(definition.build()), render(changer)).use { loader ->
                val cls = loader.loadClass("test.Changed")
                assertEquals(5, cls.methods.first { it.name == name && !it.isBridge }.invoke(cls.getConstructor().newInstance(), 5), "$parents")
            }
        }
        val uses = listOf<(ClassTypeDef, ExpressionDef) -> ExpressionDef>(
            { type, _ -> type.getLambda().implement { _, (value) -> value.returning() } },
            { type, _ -> type.getLambda().implement { _, (value) -> value.newLocal("local") { local -> local.returning() } } },
            { type, self -> type.methodReference(self, method("same").build()) },
            { type, _ -> type.staticMethodReference(ClassTypeDef.of("test.Lambda"), method("shared").addModifiers(Modifier.STATIC).build()) }
        )
        // Of another type, which is cast to the one of the result
        val casts = listOf<(ClassTypeDef, ExpressionDef) -> ExpressionDef>(
            { type, _ -> type.getLambda().implement { _, (value) -> value.cast(TypeDef.OBJECT).returning() } },
            { type, _ -> type.getLambda().implement { _, (value) -> VariableDef.Local("local", TypeDef.OBJECT).let { local -> StatementDef.multi(local.defineAndAssign(value), local.returning()) } } }
        )
        for (use in uses + casts) {
            for ((type, name) in listOf(changer.asTypeDef() to "change", operator to "apply", compiled as ClassTypeDef to "number").take(if (use in casts) 1 else 3)) {
                val definition = ClassDef.builder("test.Lambda").addModifiers(Modifier.PUBLIC)
                    .addMethod(method("same").build { _, (value) -> value.returning() }).addMethod(method("shared").addModifiers(Modifier.STATIC).build { _, (value) -> value.returning() })
                    .addMethod(MethodDef.builder("run").addModifiers(Modifier.PUBLIC).returns(TypeDef.OBJECT).addParameter("value", TypeDef.Primitive.INT)
                        .build { self, (value) -> use(type, self).invoke(if (type == operator) method("apply").build() else if (name == "change") change else method(name).build(), value).returning() }).build()
                compile(definition, changer).use { loader ->
                    assertEquals(5, loader.loadClass(definition.name).getMethod("run", Int::class.java).invoke(newInstance(loader, definition), 5), "$type")
                }
            }
        }
    }

    /** A Java class overrides the methods of a generated one with the types of the model, whose wildcards Kotlin adds and leaves out by the position. */
    @Test
    fun javaOverridesMethodsWithTheTypesOfTheModel() {
        val types = listOf(comparableOf(TypeDef.STRING), comparableOf(TypeDef.wildcardSupertypeOf(TypeDef.STRING)), comparableOf(TypeDef.wildcard()), comparableOf(comparableOf(TypeDef.STRING)), BOUNDED)
            .flatMap { listOf(it, TypeDef.parameterized(ClassTypeDef.of(Supplier::class.java), it)) }
        val definition = ClassDef.builder("test.Parent").addModifiers(Modifier.PUBLIC)
        val overrides = types.mapIndexed { index, type ->
            definition.addMethod(MethodDef.builder("take$index").addModifiers(Modifier.PUBLIC).returns(type).addParameter("value", type).build { _, (value) -> value.returning() })
            val argument = (type as ClassTypeDef.Parameterized).typeArguments[0]
            val name = if (type.simpleName == "Supplier") "java.util.function.Supplier<${nameOf(argument)}>" else nameOf(type)
            "@Override public $name take$index($name value) { return value; }"
        }
        val variable = TypeDef.TypeVariable("T", listOf(comparableOf(TypeDef.variable("T"))))
        definition.addMethod(MethodDef.builder("same").addModifiers(Modifier.PUBLIC).addTypeVariable(variable).returns(variable).addParameter("value", variable).build { _, (value) -> value.returning() })
        val heir = "package test;\npublic class Heir extends Parent {\n${overrides.joinToString("\n")}\n@Override public <T extends Comparable<T>> T same(T value) { return value; }\n}"
        compile(definition.build()).use { loader ->
            withJava(loader, "Heir" to heir) { java -> assertEquals("Parent", java.loadClass("test.Heir").superclass.simpleName) }
        }
    }

    private fun nameOf(type: TypeDef): String {
        val argument = (type as ClassTypeDef.Parameterized).typeArguments[0]
        return "Comparable<" + when {
            argument is ClassTypeDef.Parameterized -> nameOf(argument)
            argument is TypeDef.Wildcard -> if (argument.lowerBounds.isNotEmpty()) "? super String" else if (type == BOUNDED) "? extends Number" else "?"
            else -> "String"
        } + ">"
    }

    /** Compiles Java classes against those of a loader, and loads both. */
    private fun withJava(loader: URLClassLoader, source: Pair<String, String>, action: (ClassLoader) -> Unit) {
        val classes = Path.of(loader.urLs[0].toURI())
        val file = classes.resolve("${source.first}.java").also { Files.writeString(it, source.second) }
        val errors = ByteArrayOutputStream()
        val result = ToolProvider.getSystemJavaCompiler().run(null, null, errors, "-classpath", "$classes${File.pathSeparator}${System.getProperty("java.class.path")}", "-d", classes.toString(), file.toString())
        assertEquals(0, result) { errors.toString() }
        action(loader)
    }

    /** The classes of the types are Java's, as is an array of them. */
    @Test
    fun classesAreJavas() {
        val classes = runMethod("test.Classes", TypeDef.of(Class::class.java).array(), listOf()) { _, _ ->
            TypeDef.of(Class::class.java).array().instantiate(constant(COMPARABLE), constant(CLONEABLE), constant(COMPARABLE.array())).returning()
        }
        assertArrayEquals(arrayOf(Comparable::class.java, Cloneable::class.java, arrayOf<Comparable<*>>().javaClass), classes as Array<*>)
    }

    /** A parameter of a compiled method that takes null is given it, also where the model does not say that it does. */
    @Test
    fun compiledMethodTakesNull() {
        val type = TypeDef.parameterized(ClassTypeDef.of(Ranking::class.java), TypeDef.STRING)
        for (named in listOf(BOUNDED, BOUNDED.makeNullable(), COMPARABLE)) {
            val definition = ClassDef.builder("test.Describing").addModifiers(Modifier.PUBLIC).addMethod(MethodDef.builder("run").addModifiers(Modifier.PUBLIC).returns(TypeDef.STRING).addParameter("source", type)
                .addParameter("value", BOUNDED.makeNullable()).build { _, (source, value) -> source.invoke("describe", listOf(named), TypeDef.STRING, listOf(value)).returning() }).build()
            val ranking = proxy(Ranking::class.java, mapOf("describe" to { arguments -> arguments[0].toString() }))
            assertEquals(listOf("5", "null"), listOf(5, null).map { invokeRun(definition, ranking, it) }, "$named")
        }
    }

    /** An interface of Kotlin with both types. */
    interface Ranking<T> {

        @Suppress("PLATFORM_CLASS_MAPPED_TO_KOTLIN")
        fun rank(value: java.lang.Comparable<out Number>): java.lang.Comparable<out Number>

        @Suppress("PLATFORM_CLASS_MAPPED_TO_KOTLIN")
        fun order(value: java.lang.Comparable<out T>): java.lang.Comparable<out T>

        fun keep(value: Comparable<*>): Comparable<*>

        @Suppress("PLATFORM_CLASS_MAPPED_TO_KOTLIN")
        fun describe(value: java.lang.Comparable<out Number>?): String = value.toString()

        @Suppress("PLATFORM_CLASS_MAPPED_TO_KOTLIN", "TYPE_PARAMETER_SHADOWING")
        fun <T : Number> number(value: java.lang.Comparable<out T>): String = value.toString()

        @Suppress("PLATFORM_CLASS_MAPPED_TO_KOTLIN")
        fun <V> any(value: java.lang.Comparable<out V>): String = value.toString()
    }

    /** An interface of Kotlin that takes any number of values of Java's type. */
    interface Taker {

        @Suppress("PLATFORM_CLASS_MAPPED_TO_KOTLIN")
        fun first(vararg values: java.lang.Comparable<out Number>): Any

        @Suppress("PLATFORM_CLASS_MAPPED_TO_KOTLIN")
        fun <T : Number> any(vararg values: java.lang.Comparable<out T>): Any = values[0]

        fun <E> arrays(type: Class<*>): Array<E> = throw UnsupportedOperationException(type.name)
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
        private val BOUNDED = comparableOf(TypeDef.wildcardSubtypeOf(TypeDef.of(Number::class.java)))

        private fun listsOf(element: TypeDef): ClassTypeDef = TypeDef.parameterized(ClassTypeDef.of(List::class.java), element)

        private fun mapOf(value: TypeDef): ClassTypeDef = TypeDef.parameterized(ClassTypeDef.of(Map::class.java), if (value is TypeDef.TypeVariable) TypeDef.TypeVariable("K") else TypeDef.STRING, value)

        @JvmStatic
        fun generics(): List<Arguments> {
            val lists = listsOf(BOUNDED)
            val optionals = TypeDef.parameterized(ClassTypeDef.of(Optional::class.java), BOUNDED)
            val streams = TypeDef.parameterized(ClassTypeDef.of(Stream::class.java), BOUNDED)
            val copies = TypeDef.parameterized(ClassTypeDef.of(ArrayList::class.java), BOUNDED)
            val given = VariableDef.MethodParameter("given", BOUNDED)
            val none = ClassTypeDef.of(Collections::class.java).invokeStatic("emptyList", listOf(), lists)
            return listOf(
                Arguments.of(lists, listOf<Any>(), none),
                Arguments.of(lists, listOf<Any>(), ClassTypeDef.of(Collections::class.java).invokeStatic("unmodifiableList", listOf(TypeDef.of(List::class.java)), lists, none)),
                // A variable that is named as the bound of a wildcard, and a wildcard of a variable
                Arguments.of(lists, listOf<Any>(), ClassTypeDef.of("test.Generic").invokeStatic("nothing", listOf(), lists)),
                Arguments.of(listsOf(TypeDef.wildcardSubtypeOf(BOUNDED)), listOf<Any>(), ClassTypeDef.of(Collections::class.java).invokeStatic("emptyList", listOf(), listsOf(TypeDef.wildcardSubtypeOf(BOUNDED)))),
                // One that an argument tells is not named
                Arguments.of(mapOf(BOUNDED), mapOf<String, Any>(), ClassTypeDef.of("test.Generic").invokeStatic("entries", listOf(TypeDef.OBJECT), mapOf(BOUNDED), constant("a"))),
                Arguments.of(optionals, Optional.of(5), ClassTypeDef.of(Stream::class.java).invokeStatic("of", listOf(TypeDef.OBJECT), streams, given).invoke("findFirst", optionals)),
                Arguments.of(BOUNDED, 5, ClassTypeDef.of(Optional::class.java).invokeStatic("empty", listOf(), optionals).invoke("orElse", listOf(TypeDef.OBJECT), BOUNDED, listOf(given))),
                Arguments.of(lists, listOf<Any>(), copies.instantiate()),
                Arguments.of(lists, listOf<Any>(), ClassTypeDef.of(ArrayList::class.java).instantiate()),
                Arguments.of(lists, listOf<Any>(), copies.instantiate(listOf(TypeDef.of(Collection::class.java)), none))
            )
        }

        private fun comparableOf(type: TypeDef): ClassTypeDef = TypeDef.parameterized(COMPARABLE, type)

        /** Renders a definition with a context, or without one. */
        private fun render(definition: ObjectDef, context: VisitorContext?): String =
            StringWriter().also { KotlinWriteContext(context, definition).writeDefinition(it) }.toString()

        /** A context that knows a type compiled with the definition, and its interfaces. */
        private fun contextOf(name: String, vararg interfaces: ClassElement): VisitorContext = contextOf(elementOf(name, interfaces.toList()) { emptyList() })

        private fun contextOf(vararg elements: ClassElement): VisitorContext =
            proxy(VisitorContext::class.java, mapOf("getClassElement" to { arguments -> Optional.ofNullable(elements.firstOrNull { it.name == arguments[0] }) }))

        private fun elementOf(name: String, interfaces: List<ClassElement> = emptyList(), methods: (ClassElement) -> List<MethodElement>): ClassElement {
            lateinit var element: ClassElement
            element = proxy(ClassElement::class.java, mapOf("getName" to { name }, "getInterfaces" to { interfaces }, "getEnclosedElements" to { methods(element) }))
            return element
        }

        /** What the compiler has for a `Comparable` of a bound. */
        private fun comparableElementOf(bound: ClassElement): ClassElement {
            val argument = proxy(WildcardElement::class.java, mapOf("getName" to { bound.name }, "getUpperBounds" to { listOf(bound) }, "getLowerBounds" to { listOf<ClassElement>() }))
            return ClassElement.of(Comparable::class.java, AnnotationMetadata.EMPTY_METADATA, mapOf("T" to argument))
        }

        private fun methodElementOf(owner: ClassElement, name: String, returns: ClassElement, vararg parameters: ClassElement): MethodElement =
            MethodElement.of(owner, AnnotationMetadata.EMPTY_METADATA, returns, returns, name, *parameters.mapIndexed { index, type -> ParameterElement.of(type, "p$index") }.toTypedArray())

        private fun <T> proxy(type: Class<T>, methods: Map<String, (Array<out Any?>) -> Any?>): T = type.cast(Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { self, method, arguments ->
            val given = arguments ?: emptyArray()
            methods[method.name]?.invoke(given) ?: if (method.isDefault) InvocationHandler.invokeDefault(self, method, *given) else null
        })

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

/** A class that implements an interface, generated where a type it names is not there. */
object IncompleteSource {
    @JvmStatic
    fun get(): String {
        val bounded = TypeDef.parameterized(ClassTypeDef.of(Comparable::class.java), TypeDef.wildcardSubtypeOf(TypeDef.of(Number::class.java)))
        val number = MethodDef.builder("number").addModifiers(Modifier.PUBLIC).overrides().returns(bounded).addParameter("value", bounded).build { self, (value) ->
            StatementDef.multi(self.invoke("toString", listOf(), TypeDef.STRING, listOf()) as StatementDef, value.returning())
        }
        val held = MethodDef.builder("held").addModifiers(Modifier.PUBLIC).returns(TypeDef.OBJECT).addParameter("holder", ClassTypeDef.of(JavaResults.IncompleteHolder::class.java))
            .build { _, (holder) -> holder.field("number", bounded).returning() }
        return render(ClassDef.builder("test.Incomplete").addModifiers(Modifier.PUBLIC).addSuperinterface(ClassTypeDef.of(JavaResults.IncompleteChanger::class.java)).addMethod(number).addMethod(held).build())
    }
}
