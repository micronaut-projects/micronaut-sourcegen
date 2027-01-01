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
import io.micronaut.sourcegen.KotlinCompileAssertions.outcomeOf
import io.micronaut.sourcegen.KotlinCompileAssertions.runMethod
import io.micronaut.sourcegen.model.ClassDef
import io.micronaut.sourcegen.model.ClassTypeDef
import io.micronaut.sourcegen.model.ExpressionDef
import io.micronaut.sourcegen.model.ExpressionDef.constant
import io.micronaut.sourcegen.model.ExpressionDef.nullValue
import io.micronaut.sourcegen.model.FieldDef
import io.micronaut.sourcegen.model.MethodDef
import io.micronaut.sourcegen.model.StatementDef
import io.micronaut.sourcegen.model.TypeDef
import io.micronaut.sourcegen.model.VariableDef
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import org.junit.jupiter.params.provider.ValueSource
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.net.URLClassLoader
import java.nio.file.Files
import java.nio.file.Path
import java.util.Collections
import java.util.Objects
import java.util.concurrent.atomic.AtomicReference
import javax.lang.model.element.Modifier
import javax.tools.ToolProvider

/**
 * Arguments Kotlin knows more of than the model does: a conditional that is null or of one box, and a field that was
 * checked, which select another overload than the one the model calls, and an integer literal beside a long, which becomes
 * one. Every program is compiled and run.
 */
class ArgumentOverloadTest {

    /** The model calls the method that takes an `Object`, whatever it is given and whether the others take boxes or a primitive. */
    @ParameterizedTest(name = "{0}")
    @MethodSource("argumentsOfAnObject")
    fun argumentOfAnObjectSelectsNoOverloadOfItsType(argument: Argument) {
        val held = FieldDef.builder("held", TypeDef.OBJECT).addModifiers(Modifier.PUBLIC, Modifier.FINAL).build()
        val type = ClassTypeDef.of("test.${argument.name}")
        val definition = ClassDef.builder(type.name).addModifiers(Modifier.PUBLIC).addField(held)
            .addMethod(MethodDef.constructor().addModifiers(Modifier.PUBLIC).addParameter("held", TypeDef.OBJECT)
                .build { self, parameters -> self.field(held).assign(parameters[0]) })
        val overloads = mapOf("boxes" to listOf(INTEGER.makeNullable(), LONG.makeNullable()), "primitive" to listOf(TypeDef.Primitive.LONG))
        for ((name, others) in overloads) {
            for (parameter in others + TypeDef.OBJECT.makeNullable()) {
                definition.addMethod(MethodDef.builder(name).addModifiers(Modifier.PUBLIC).addParameter("value", parameter)
                    .returns(TypeDef.STRING).build { _, _ -> constant(if (parameter in others) "other" else "Object").returning() })
            }
            definition.addMethod(MethodDef.builder("${name}Run").addModifiers(Modifier.PUBLIC)
                .addParameter("flag", TypeDef.Primitive.BOOLEAN).addParameter("other", type).returns(TypeDef.STRING)
                .build { self, (flag, other) ->
                    argument.body(Values(flag, self.field(held), other.field(held))) { value ->
                        self.invoke(name, listOf(TypeDef.OBJECT), TypeDef.STRING, listOf(value)).returning()
                    }
                })
        }
        compile(definition.build()).use { loader ->
            val cls = loader.loadClass(type.name)
            val instance = cls.getConstructor(Any::class.java).newInstance(6L)
            for (name in overloads.keys) {
                for (flag in listOf(true, false)) {
                    assertEquals("Object", cls.getMethod("${name}Run", Boolean::class.java, cls).invoke(instance, flag, instance), "$name $flag")
                }
            }
        }
    }

    /** A box that holds null is passed on, also where the argument is cast to select the overload. */
    @Test
    fun nullOfAConditionalOfABoxIsPassedOn() {
        val append = StringBuilder::class.java.getMethod("append", Any::class.java)
        val builder = ClassTypeDef.of(StringBuilder::class.java)
        val run = { flag: Boolean, integer: Int? ->
            runMethod("test.NullBox", TypeDef.STRING, listOf(TypeDef.Primitive.BOOLEAN, INTEGER), flag, integer) { _, (first, second) ->
                builder.instantiate().invoke(append, either(first, second, nullValue())).invoke("toString", TypeDef.STRING).returning()
            }
        }
        assertEquals("5", run(true, 5))
        assertEquals("null", run(true, null))
        assertEquals("null", run(false, 5))
    }

    /** A checked field is cast to select an overload, but one of a number is converted, and one of an array is spread. */
    @Test
    fun checkedFieldIsConvertedAndSpreadAsBefore() {
        val number = TypeDef.of(Number::class.java)
        val long = TypeDef.Primitive.LONG
        assertEquals("5", runWithField(number, 5) { field ->
            field.cast(INTEGER).newLocal("before") {
                STRING_TYPE.invokeStatic("valueOf", listOf(long), TypeDef.STRING,
                    ClassTypeDef.of(Math::class.java).invokeStatic("abs", listOf(long), long, field)).returning()
            }
        })
        val objects = TypeDef.OBJECT.array()
        assertEquals("[a, b]", runWithField(objects, arrayOf("a", "b")) { field ->
            field.cast(TypeDef.STRING.array()).newLocal("before") {
                STRING_TYPE.invokeStatic("valueOf", listOf(TypeDef.OBJECT), TypeDef.STRING,
                    ClassTypeDef.of(java.util.Arrays::class.java).invokeStatic("asList", listOf(objects), TypeDef.of(List::class.java), field)).returning()
            }
        })
    }

    /** A checked number is converted to a primitive, which selects the overload, and is no box of it. */
    @Test
    fun checkedParameterIsConvertedToAPrimitive() {
        val long = TypeDef.Primitive.LONG
        for ((name, type) in mapOf("Object" to TypeDef.OBJECT, "Number" to TypeDef.of(Number::class.java))) {
            for ((cast, argument) in mapOf<String, (ExpressionDef) -> ExpressionDef>("" to { it }, "Cast" to { it.cast(type) })) {
                assertEquals(5L, runMethod("test.Checked$name$cast", TypeDef.OBJECT, listOf(type), -5) { _, (value) ->
                    value.cast(INTEGER).newLocal("before") {
                        ClassTypeDef.of(Math::class.java).invokeStatic("abs", listOf(long), long, argument(value)).returning()
                    }
                })
            }
        }
    }

    /** The bounds of a variable of the invoked method are cast to as before: an `Any` is no `Number`, and one bound is not both. */
    @Test
    fun argumentIsCastToTheBoundsOfAVariable() {
        val numbers = ClassTypeDef.of(Generics::class.java).let { owner ->
            runMethod("test.BoundedLiteral", TypeDef.STRING, listOf()) { _, _ ->
                owner.invokeStatic(Generics::class.java.getMethod("numbers", Number::class.java, Number::class.java),
                    ExpressionDef.Constant(TypeDef.OBJECT, 5), SIX).returning()
            }
        }
        assertEquals("Integer Long", numbers)
        val sequence = ClassTypeDef.of(CharSequence::class.java)
        val variable = TypeDef.variable("T", sequence, TypeDef.of(java.io.Serializable::class.java))
        val both = MethodDef.builder("both").addModifiers(Modifier.PUBLIC, Modifier.STATIC).addTypeVariable(variable)
            .addParameter("value", variable).returns(TypeDef.STRING).build()
        val arguments = listOf<(ExpressionDef) -> ExpressionDef>({ it }, { ExpressionDef.IfElse(it.instanceOf(STRING_TYPE), it, it, TypeDef.OBJECT) })
        for (argument in arguments) {
            assertEquals("text", runWithField(TypeDef.OBJECT, "text") { field ->
                StatementDef.multi(
                    field.instanceOf(sequence).isFalse.doIf(constant("no text").returning()),
                    ClassTypeDef.of(Generics::class.java).invokeStatic(both, argument(field)).returning())
            })
        }
    }

    /**
     * A method that takes null gets the null of a conditional: a Kotlin function, also where an overload takes none and
     * where its class inherits it of Java, and a static method of a class Kotlin maps to its own.
     */
    @Test
    fun nullOfAConditionalIsPassedOn() {
        val parameter = listOf(TypeDef.OBJECT)
        val objects = ClassTypeDef.of(Objects::class.java)
        val variable = TypeDef.variable("T")
        val requireElse = MethodDef.builder("requireNonNullElse").addModifiers(Modifier.PUBLIC, Modifier.STATIC).addTypeVariable(variable)
            .addParameter("value", variable).addParameter("other", variable).returns(variable).build()
        val kotlin = ClassTypeDef.of(Generics::class.java)
        val conditionals = mapOf<String, (ExpressionDef) -> ExpressionDef>(
            "Checked" to { ExpressionDef.IfElse(it.instanceOf(LONG), it, nullValue(), TypeDef.OBJECT) },
            "Literal" to { ExpressionDef.IfElse(it.instanceOf(LONG), SIX, nullValue(), TypeDef.OBJECT) })
        val calls = mapOf<String, (ExpressionDef) -> StatementDef>(
            "Function" to { kotlin.invokeStatic("accept", parameter, STRING_TYPE, it).returning() },
            "Overloaded" to { kotlin.invokeStatic("overloaded", parameter, STRING_TYPE, it).returning() },
            "Inherited" to { ClassTypeDef.of(Printed::class.java).instantiate().newLocal("printed") { printed ->
                StatementDef.multi(printed.invoke("print", parameter, TypeDef.VOID, listOf(it)), printed.invoke("text", STRING_TYPE).returning())
            } },
            "Variable" to { objects.invokeStatic("toString", parameter, STRING_TYPE, objects.invokeStatic(requireElse, it, constant("null"))).returning() },
            "ValueOf" to { STRING_TYPE.invokeStatic("valueOf", parameter, STRING_TYPE, it).returning() })
        for ((name, conditional) in conditionals) {
            for ((target, call) in calls) {
                val result = runMethod("test.$name$target", STRING_TYPE, parameter, "text") { _, (value) -> call(conditional(value)) }
                assertEquals("null", result, "$name $target")
            }
        }
    }

    /** The nullness of the constructor the model calls is known where kotlin-reflect is there, as it is here. */
    @Test
    fun conditionalSelectsTheConstructorOfAKotlinClass() {
        for ((flag, expected) in mapOf(true to "Any 6", false to "Any null")) {
            assertEquals(expected, runMethod("test.KotlinConstructor", STRING_TYPE, listOf(TypeDef.Primitive.BOOLEAN), flag) { _, (isSix) ->
                ClassTypeDef.of(Constructed::class.java).instantiate(listOf(TypeDef.OBJECT), either(isSix, SIX, nullValue()))
                    .invoke("toString", STRING_TYPE).returning()
            })
        }
    }

    /** The method that takes null is told from one of the same shape by the bound of its variable, to which it is erased. */
    @Test
    fun conditionalSelectsTheMethodOfABoundedVariable() {
        val number = TypeDef.of(Number::class.java)
        val variable = TypeDef.variable("T", number)
        val named = MethodDef.builder("named").addModifiers(Modifier.PUBLIC, Modifier.STATIC).addTypeVariable(variable)
            .addParameter("number", variable).addParameter("value", TypeDef.OBJECT).returns(STRING_TYPE).build()
        for ((flag, expected) in mapOf(true to "Number 6", false to "Number null")) {
            assertEquals(expected, runMethod("test.BoundedVariable", STRING_TYPE, listOf(TypeDef.Primitive.BOOLEAN), flag) { _, (isSix) ->
                ClassTypeDef.of(Generics::class.java).invokeStatic(named, FIVE, either(isSix, SIX, nullValue())).returning()
            })
        }
    }

    /** A variable is inferred of the arguments of a generated method too, which the model calls by its erased signature. */
    @Test
    fun integerBesideALongStaysAnIntegerForAGeneratedMethod() {
        for ((name, bound) in mapOf("Object" to TypeDef.OBJECT, "Number" to TypeDef.of(Number::class.java))) {
            val variable = if (bound == TypeDef.OBJECT) TypeDef.variable("T") else TypeDef.variable("T", bound)
            val definition = ClassDef.builder("test.Generic$name").addModifiers(Modifier.PUBLIC)
                .addMethod(MethodDef.builder("first").addModifiers(Modifier.PUBLIC).addTypeVariable(variable)
                    .addParameter("one", variable).addParameter("two", variable).returns(variable)
                    .build { _, (one) -> one.returning() })
                .addMethod(MethodDef.builder("run").addModifiers(Modifier.PUBLIC).returns(TypeDef.OBJECT)
                    .build { self, _ -> self.invoke("first", listOf(bound, bound), bound, listOf(FIVE, SIX)).returning() })
                .build()
            compile(definition).use { loader ->
                val cls = loader.loadClass(definition.name)
                assertEquals(5, cls.getMethod("run").invoke(cls.getConstructor().newInstance()), name)
            }
        }
    }

    /** A generated method that takes a variable is called, not its overload, also with null. */
    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun conditionalSelectsTheVariableOfAGeneratedMethod(nullable: Boolean) {
        val variable = TypeDef.variable("T")
        val definition = ClassDef.builder("test.Variable$nullable").addModifiers(Modifier.PUBLIC)
            .addMethod(MethodDef.builder("pick").addModifiers(Modifier.PUBLIC).addTypeVariable(variable)
                .addParameter("value", if (nullable) variable.makeNullable() else variable).returns(STRING_TYPE).build { _, _ -> constant("variable").returning() })
            .addMethod(MethodDef.builder("pick").addModifiers(Modifier.PUBLIC)
                .addParameter("value", STRING_TYPE.makeNullable()).returns(STRING_TYPE).build { _, _ -> constant("String").returning() })
            .addMethod(MethodDef.builder("run").addModifiers(Modifier.PUBLIC).addParameter("flag", TypeDef.Primitive.BOOLEAN).returns(STRING_TYPE)
                .build { self, (flag) -> self.invoke("pick", listOf(TypeDef.OBJECT), STRING_TYPE, listOf(either(flag, constant("text"), nullValue()))).returning() })
            .build()
        compile(definition).use { loader ->
            val cls = loader.loadClass(definition.name)
            for (flag in listOf(true, false)) {
                assertEquals("variable", cls.getMethod("run", Boolean::class.java).invoke(cls.getConstructor().newInstance(), flag), "$flag")
            }
        }
    }

    /** A generated method that returns what it takes returns null, where the model says that the result can be null. */
    @Test
    fun nullIsPassedThroughAGeneratedMethod() {
        val variable = TypeDef.variable("T")
        val definitionBuilder = ClassDef.builder("test.Identity").addModifiers(Modifier.PUBLIC)
            .addMethod(MethodDef.builder("pick").addModifiers(Modifier.PUBLIC).addTypeVariable(variable)
                .addParameter("value", variable).returns(variable).build { _, (value) -> value.returning() })
            .addMethod(MethodDef.builder("pick").addModifiers(Modifier.PUBLIC)
                .addParameter("value", STRING_TYPE.makeNullable()).returns(STRING_TYPE).build { _, _ -> constant("overload").returning() })
            .addMethod(MethodDef.builder("run").addModifiers(Modifier.PUBLIC).addParameter("flag", TypeDef.Primitive.BOOLEAN).returns(TypeDef.OBJECT.makeNullable())
                .build { self, (flag) -> self.invoke("pick", listOf(TypeDef.OBJECT), TypeDef.OBJECT.makeNullable(),
                    listOf(either(flag, constant("text"), nullValue()))).returning() })
            .addMethod(MethodDef.builder("bounded").addModifiers(Modifier.PUBLIC).addTypeVariable(TypeDef.variable("T", TypeDef.OBJECT))
                .addParameter("value", TypeDef.variable("T", TypeDef.OBJECT)).returns(TypeDef.OBJECT).build { _, (value) -> value.returning() })
            .addMethod(MethodDef.builder("consume").addModifiers(Modifier.PUBLIC)
                .addParameter("value", TypeDef.OBJECT).returns(TypeDef.OBJECT).build { _, (value) -> value.returning() })
        val objects = TypeDef.parameterized(AtomicReference::class.java, Any::class.java)
        definitionBuilder.addMethod(MethodDef.builder("fixed").addModifiers(Modifier.PUBLIC).addTypeVariable(variable).addParameter("value", variable)
            .addParameter("other", TypeDef.parameterized(ClassTypeDef.of(AtomicReference::class.java), variable)).returns(TypeDef.OBJECT)
            .build { _, _ -> constant("text").returning() })
        val map = TypeDef.parameterized(Map::class.java, Any::class.java, String::class.java)
        definitionBuilder.addMethod(MethodDef.builder("keys").addModifiers(Modifier.PUBLIC).addTypeVariable(variable).addParameter("value", variable)
            .addParameter("other", TypeDef.parameterized(ClassTypeDef.of(Map::class.java), variable, TypeDef.STRING)).returns(TypeDef.OBJECT)
            .build { _, _ -> constant("text").returning() })
        val lists = TypeDef.parameterized(ClassTypeDef.of(AtomicReference::class.java), TypeDef.parameterized(List::class.java, Any::class.java))
        definitionBuilder.addMethod(MethodDef.builder("nested").addModifiers(Modifier.PUBLIC).addTypeVariable(variable).addParameter("value", variable)
            .addParameter("other", TypeDef.parameterized(ClassTypeDef.of(AtomicReference::class.java), TypeDef.parameterized(ClassTypeDef.of(List::class.java), variable)))
            .returns(TypeDef.OBJECT).build { _, _ -> constant("text").returning() })
        val strings = TypeDef.parameterized(List::class.java, String::class.java)
        definitionBuilder.addMethod(MethodDef.builder("covariant").addModifiers(Modifier.PUBLIC).addTypeVariable(variable).addParameter("value", variable)
            .addParameter("other", TypeDef.parameterized(ClassTypeDef.of(List::class.java), variable)).returns(TypeDef.STRING)
            .build { _, (value) -> ClassTypeDef.of(Objects::class.java).invokeStatic("toString", listOf(TypeDef.OBJECT), TypeDef.STRING, value).returning() })
        val consumers = mapOf<String, (VariableDef.This, ExpressionDef) -> ExpressionDef>(
            "generated" to { self, value -> self.invoke("consume", listOf(TypeDef.OBJECT), TypeDef.OBJECT, listOf(value)) },
            "compiled" to { _, value -> ClassTypeDef.of(Generics::class.java).invokeStatic("consume", listOf(TypeDef.OBJECT), TypeDef.OBJECT, value) },
            "nullable" to { _, value -> ClassTypeDef.of(Generics::class.java).invokeStatic("accept", listOf(TypeDef.OBJECT), TypeDef.OBJECT, value) },
            "boundedCompiled" to { _, value -> ClassTypeDef.of(Generics::class.java).invokeStatic("bounded", listOf(TypeDef.OBJECT), TypeDef.OBJECT, value) },
            "boundedGenerated" to { self, value -> self.invoke("bounded", listOf(TypeDef.OBJECT), TypeDef.OBJECT, listOf(value)) },
            "unboundedCompiled" to { _, value -> ClassTypeDef.of(Generics::class.java).invokeStatic("unbounded", listOf(TypeDef.OBJECT), TypeDef.OBJECT, value) },
            "fixed" to { self, value -> self.invoke("fixed", listOf(TypeDef.OBJECT, objects), TypeDef.OBJECT,
                listOf(value, ClassTypeDef.of(Generics::class.java).invokeStatic("other", objects))) },
            "covariantRun" to { self, value -> self.invoke("covariant", listOf(TypeDef.OBJECT, strings), TypeDef.STRING,
                listOf(value, ClassTypeDef.of(Generics::class.java).invokeStatic("strings", strings))) },
            "fixedCompiled" to { _, value -> ClassTypeDef.of(Generics::class.java).invokeStatic("fixed", listOf(TypeDef.OBJECT, objects), TypeDef.STRING, value,
                ClassTypeDef.of(Generics::class.java).invokeStatic("other", objects)) },
            "keysRun" to { self, value -> self.invoke("keys", listOf(TypeDef.OBJECT, map), TypeDef.OBJECT,
                listOf(value, ClassTypeDef.of(Generics::class.java).invokeStatic("map", map))) },
            "nestedRun" to { self, value -> self.invoke("nested", listOf(TypeDef.OBJECT, lists), TypeDef.OBJECT,
                listOf(value, ClassTypeDef.of(Generics::class.java).invokeStatic("lists", lists))) },
            "equality" to { _, value -> STRING_TYPE.invokeStatic("valueOf", listOf(TypeDef.Primitive.BOOLEAN), TypeDef.STRING,
                constant("text").invoke("equals", listOf(TypeDef.OBJECT), TypeDef.Primitive.BOOLEAN, listOf(value))) }
        )
        for ((name, consume) in consumers) {
            definitionBuilder.addMethod(MethodDef.builder(name).addModifiers(Modifier.PUBLIC).addParameter("flag", TypeDef.Primitive.BOOLEAN).returns(TypeDef.OBJECT)
                .build { self, (flag) -> consume(self, self.invoke("pick", listOf(TypeDef.OBJECT), TypeDef.OBJECT.makeNullable(),
                    listOf(either(flag, constant("text"), nullValue())))).returning() })
        }
        val results = mapOf("maybe" to "generated", "maybeBounded" to "boundedCompiled", "maybeFixed" to "fixed").mapValues { (_, consumer) -> Triple(consumer, Generics::class.java, "maybe") } +
            listOf("annotated", "annotatedForCompiler", "platform").associateWith { Triple("fixed", JavaResults::class.java, it) } +
            ("marked" to Triple("fixed", JavaResults.Marked::class.java, "annotatedForCompiler"))
        // The model of a reflected method does not say that its result can be null
        for ((name, result) in mapOf("reflected" to ("fixed" to JavaResults::class.java.getMethod("annotatedForCompiler", Boolean::class.java)),
            "reflectedKotlin" to ("fixed" to Generics::class.java.getMethod("maybe", Boolean::class.java)),
            "reflectedNotNull" to ("generated" to JavaResults::class.java.getMethod("annotated", Boolean::class.java)))) {
            val (consumer, method) = result
            definitionBuilder.addMethod(MethodDef.builder(name).addModifiers(Modifier.PUBLIC).addParameter("flag", TypeDef.Primitive.BOOLEAN).returns(TypeDef.OBJECT)
                .build { self, (flag) -> consumers.getValue(consumer)(self, ClassTypeDef.of(method.declaringClass).invokeStatic(method, flag)).returning() })
        }
        for ((name, result) in results) {
            val (consumer, owner, method) = result
            definitionBuilder.addMethod(MethodDef.builder(name).addModifiers(Modifier.PUBLIC).addParameter("flag", TypeDef.Primitive.BOOLEAN).returns(TypeDef.OBJECT)
                .build { self, (flag) -> consumers.getValue(consumer)(self, ClassTypeDef.of(owner)
                    .invokeStatic(method, listOf(TypeDef.Primitive.BOOLEAN), TypeDef.STRING.makeNullable(), flag)).returning() })
        }
        val definition = definitionBuilder.build()
        compile(definition).use { loader ->
            val cls = loader.loadClass(definition.name)
            fun outcome(name: String, flag: Boolean) = outcomeOf { cls.getMethod(name, Boolean::class.java).invoke(cls.getConstructor().newInstance(), flag) }
            assertEquals(listOf("text", null), listOf(outcome("run", true), outcome("run", false)))
            for ((name, result) in mapOf("generated" to "text", "maybe" to "text", "compiled" to "text", "boundedCompiled" to "text", "boundedGenerated" to "text",
                "fixed" to "text", "keysRun" to "text", "nestedRun" to "text", "maybeBounded" to "text", "maybeFixed" to "text", "annotated" to "text", "annotatedForCompiler" to "text", "marked" to "text", "reflected" to "text", "reflectedKotlin" to "text", "reflectedNotNull" to "text",
                "fixedCompiled" to "variable")) {
                assertEquals(listOf(result, NullPointerException::class.java), listOf(outcome(name, true), outcome(name, false)), name)
            }
            for (name in listOf("nullable", "unboundedCompiled", "covariantRun")) {
                assertEquals(listOf("text", "null"), listOf(outcome(name, true), outcome(name, false)), name)
            }
            assertEquals(listOf("text", "text"), listOf(outcome("platform", true), outcome("platform", false)))
            assertEquals(listOf("true", "false"), listOf(outcome("equality", true), outcome("equality", false)))
        }
    }

    /** A variable that a reference fixes is not inferred as a nullable type. */
    @Test
    fun conditionalIsOfTheVariableAReferenceFixes() {
        val variable = TypeDef.variable("T")
        val objects = TypeDef.parameterized(AtomicReference::class.java, Any::class.java)
        val definition = ClassDef.builder("test.FixedVariable").addModifiers(Modifier.PUBLIC)
            .addMethod(MethodDef.builder("pick").addModifiers(Modifier.PUBLIC).addTypeVariable(variable).addParameter("value", variable)
                .addParameter("other", TypeDef.parameterized(ClassTypeDef.of(AtomicReference::class.java), variable)).returns(STRING_TYPE)
                .build { _, _ -> constant("variable").returning() })
            .addMethod(MethodDef.builder("pick").addModifiers(Modifier.PUBLIC).addParameter("value", STRING_TYPE.makeNullable())
                .addParameter("other", objects).returns(STRING_TYPE).build { _, _ -> constant("String").returning() })
            .addMethod(MethodDef.builder("run").addModifiers(Modifier.PUBLIC).addParameter("flag", TypeDef.Primitive.BOOLEAN)
                .addParameter("other", objects).returns(STRING_TYPE)
                .build { self, (flag, other) -> self.invoke("pick", listOf(TypeDef.OBJECT, objects), STRING_TYPE,
                    listOf(either(flag, constant("text"), nullValue()), other)).returning() })
            .build()
        compile(definition).use { loader ->
            val cls = loader.loadClass(definition.name)
            assertEquals("variable", cls.getMethod("run", Boolean::class.java, AtomicReference::class.java)
                .invoke(cls.getConstructor().newInstance(), true, AtomicReference<Any>("other")))
        }
    }

    /** A checked field of a type that an overload takes is passed to the method of a variable, whether it is generated or compiled. */
    @Test
    fun checkedFieldSelectsTheMethodOfAVariable() {
        val sequence = ClassTypeDef.of(CharSequence::class.java)
        val held = FieldDef.builder("held", sequence).addModifiers(Modifier.PRIVATE, Modifier.FINAL).build()
        fun taken(owner: String, call: (VariableDef.This, ExpressionDef) -> ExpressionDef): Any? {
            val definition = ClassDef.builder("test.Checked$owner").addModifiers(Modifier.PUBLIC).addField(held)
                .addMethod(MethodDef.constructor().addModifiers(Modifier.PUBLIC).addParameter("held", sequence)
                    .build { self, (value) -> self.field(held).assign(value) })
                .addMethod(MethodDef.builder("pick").addModifiers(Modifier.PUBLIC).addTypeVariable(TypeDef.variable("T"))
                    .addParameter("value", TypeDef.variable("T")).returns(STRING_TYPE).build { _, _ -> constant("variable").returning() })
                .addMethod(MethodDef.builder("pick").addModifiers(Modifier.PUBLIC)
                    .addParameter("value", sequence).returns(STRING_TYPE).build { _, _ -> constant("CharSequence").returning() })
                .addMethod(MethodDef.builder("run").addModifiers(Modifier.PUBLIC).returns(STRING_TYPE).build { self, _ -> StatementDef.multi(
                    self.field(held).instanceOf(STRING_TYPE).isFalse.doIf(constant("other").returning()),
                    call(self, self.field(held)).returning()) })
                .build()
            return compile(definition).use { loader ->
                val cls = loader.loadClass(definition.name)
                cls.getMethod("run").invoke(cls.getConstructor(CharSequence::class.java).newInstance("text"))
            }
        }
        val parameter = listOf(TypeDef.OBJECT)
        assertEquals("variable", taken("Generated") { self, field -> self.invoke("pick", parameter, STRING_TYPE, listOf(field)) })
        assertEquals("variable", taken("Compiled") { _, field ->
            ClassTypeDef.of(Generics::class.java).invokeStatic("pick", parameter, STRING_TYPE, field)
        })
        val strings = TypeDef.parameterized(List::class.java, String::class.java)
        assertEquals("variable", taken("Covariant") { _, field ->
            ClassTypeDef.of(Generics::class.java).invokeStatic("covariant", listOf(TypeDef.OBJECT, strings), STRING_TYPE, field,
                ClassTypeDef.of(Generics::class.java).invokeStatic("strings", strings))
        })
        assertEquals("variable", taken("Listed") { _, field ->
            ClassTypeDef.of(Generics::class.java).invokeStatic("listed", listOf(TypeDef.OBJECT, strings), STRING_TYPE, field,
                ClassTypeDef.of(Generics::class.java).invokeStatic("strings", strings))
        })
        val sequences = TypeDef.parameterized(AtomicReference::class.java, CharSequence::class.java)
        val nested = TypeDef.parameterized(ClassTypeDef.of(AtomicReference::class.java), sequences)
        assertEquals("variable", taken("Nested") { _, field ->
            ClassTypeDef.of(Generics::class.java).invokeStatic("inner", listOf(TypeDef.OBJECT, nested), STRING_TYPE, field,
                ClassTypeDef.of(Generics::class.java).invokeStatic("nested", nested))
        })
        val subclass = ClassTypeDef.of(Sequences::class.java)
        assertEquals("variable", taken("Subclass") { _, field ->
            ClassTypeDef.of(Generics::class.java).invokeStatic("strict", listOf(TypeDef.OBJECT, sequences), STRING_TYPE, field, subclass.instantiate())
        })
        assertEquals("variables", taken("TwoVariables") { _, field ->
            ClassTypeDef.of(Generics::class.java).invokeStatic("two", listOf(TypeDef.OBJECT, sequences, TypeDef.OBJECT), STRING_TYPE, field,
                ClassTypeDef.of(Generics::class.java).invokeStatic("reference", sequences), constant("last"))
        })
        assertEquals("variable", runMethod("test.CovariantParameter", STRING_TYPE, listOf(sequence), "text") { _, (value) ->
            StatementDef.multi(value.instanceOf(STRING_TYPE).isFalse.doIf(constant("other").returning()),
                ClassTypeDef.of(Generics::class.java).invokeStatic("listed", listOf(TypeDef.OBJECT, strings), STRING_TYPE, value,
                    ClassTypeDef.of(Generics::class.java).invokeStatic("strings", strings)).returning())
        })
        for ((type, name) in mapOf(CharSequence::class.java to "reference", Any::class.java to "other")) {
            val reference = TypeDef.parameterized(AtomicReference::class.java, type)
            assertEquals("variable", taken("Fixed${type.simpleName}") { _, field ->
                ClassTypeDef.of(Generics::class.java).invokeStatic("fixed", listOf(TypeDef.OBJECT, reference), STRING_TYPE, field,
                    ClassTypeDef.of(Generics::class.java).invokeStatic(name, reference))
            })
            val arguments = mapOf<String, (ExpressionDef) -> ExpressionDef>("Parameter" to { it },
                "Conditional" to { either(it.instanceOf(STRING_TYPE), it, it, sequence) })
            for ((kind, argument) in arguments) {
                assertEquals("variable", runMethod("test.Fixed$kind${type.simpleName}", STRING_TYPE, listOf(sequence), "text") { _, (value) ->
                    StatementDef.multi(value.instanceOf(STRING_TYPE).isFalse.doIf(constant("other").returning()),
                        ClassTypeDef.of(Generics::class.java).invokeStatic("fixed", listOf(TypeDef.OBJECT, reference), STRING_TYPE, argument(value),
                            ClassTypeDef.of(Generics::class.java).invokeStatic(name, reference)).returning())
                })
            }
        }
    }

    /** The method whose result is null is told from an overload that takes any value, where its parameter names the variable without its bound. */
    @Test
    fun resultOfAMethodOfABoundedVariableIsNullable() {
        val bounded = MethodDef.builder("pick").addModifiers(Modifier.PUBLIC)
            .addTypeVariable(TypeDef.variable("T", TypeDef.of(Number::class.java))).addParameter("value", TypeDef.variable("T"))
            .returns(STRING_TYPE).build { _, _ -> nullValue().returning() }
        val definition = ClassDef.builder("test.NamedVariable").addModifiers(Modifier.PUBLIC)
            .addMethod(MethodDef.builder("pick").addModifiers(Modifier.PUBLIC)
                .addParameter("value", TypeDef.OBJECT).returns(STRING_TYPE).build { _, _ -> constant("Object").returning() })
            .addMethod(bounded)
            .addMethod(MethodDef.builder("run").addModifiers(Modifier.PUBLIC).returns(STRING_TYPE)
                .build { self, _ -> self.invoke(bounded, FIVE).returning() })
            .build()
        compile(definition).use { loader ->
            val cls = loader.loadClass(definition.name)
            assertEquals(null, cls.getMethod("run").invoke(cls.getConstructor().newInstance()))
        }
    }

    /** A generated class passes null to a method it inherits of Java, whose overloads take primitives. */
    @Test
    fun nullIsPassedToAnInheritedMethod() {
        val definition = ClassDef.builder("test.Printer").addModifiers(Modifier.PUBLIC).superclass(ClassTypeDef.of(Printed::class.java))
            .addMethod(MethodDef.builder("run").addModifiers(Modifier.PUBLIC).addParameter("flag", TypeDef.Primitive.BOOLEAN).returns(STRING_TYPE)
                .build { self, (flag) -> StatementDef.multi(
                    self.invoke("print", listOf(TypeDef.OBJECT), TypeDef.VOID, listOf(either(flag, SIX, nullValue()))),
                    self.invoke("text", STRING_TYPE).returning()) }).build()
        compile(definition).use { loader ->
            val cls = loader.loadClass(definition.name)
            for ((flag, expected) in mapOf(true to "6", false to "null")) {
                assertEquals(expected, cls.getMethod("run", Boolean::class.java).invoke(cls.getConstructor().newInstance(), flag))
            }
        }
    }

    /** A variable of the invoked method is inferred as the type the model gives a checked field, and not as its bound. */
    @Test
    fun variableIsInferredOfTheTypeOfACheckedField() {
        val sequence = TypeDef.of(CharSequence::class.java)
        val sequences = TypeDef.parameterized(List::class.java, CharSequence::class.java)
        val field = FieldDef.builder("held", sequence).addModifiers(Modifier.PRIVATE, Modifier.FINAL).build()
        val single = Collections::class.java.getMethod("singletonList", Any::class.java)
        val conditionals = mapOf<String, (VariableDef) -> ExpressionDef>("Field" to { it },
            "Conditional" to { ExpressionDef.IfElse(it.instanceOf(STRING_TYPE), it, it, sequence) })
        for ((name, value) in conditionals) {
            val definition = ClassDef.builder("test.Inferred$name").addModifiers(Modifier.PUBLIC).addField(field).addAllFieldsConstructor(Modifier.PUBLIC)
                .addMethod(MethodDef.builder("run").addModifiers(Modifier.PUBLIC).returns(sequences).build { self, _ ->
                    val held = self.field(field)
                    StatementDef.multi(held.instanceOf(STRING_TYPE).isFalse.doIf(nullValue().returning()),
                        ClassTypeDef.of(Collections::class.java).invokeStatic(single, value(held)).returning())
                }).build()
            compile(definition).use { loader ->
                val cls = loader.loadClass(definition.name)
                assertEquals(listOf("text"), cls.getMethod("run").invoke(cls.constructors[0].newInstance("text")), name)
            }
        }
    }

    /** The null of a Java method and of an element of an array is passed on, though Kotlin types neither as nullable. */
    @Test
    fun nullOfAPlatformTypeIsPassedOn() {
        val parameter = listOf(TypeDef.OBJECT)
        val results = mapOf<String, (ExpressionDef) -> ExpressionDef>(
            "Property" to { ClassTypeDef.of(System::class.java).invokeStatic("getProperty", listOf(STRING_TYPE), STRING_TYPE, constant("no such property")) },
            "Element" to { it.arrayElement(0) })
        for ((name, result) in results) {
            val text = runMethod("test.PlatformNull$name", STRING_TYPE, listOf(TypeDef.OBJECT.array()), arrayOf<Any?>(null)) { _, (array) ->
                STRING_TYPE.invokeStatic("valueOf", parameter, STRING_TYPE,
                    ExpressionDef.IfElse(constant(true).isTrue, result(array), constant("value"), TypeDef.OBJECT)).returning()
            }
            assertEquals("null", text, name)
        }
    }

    /** A method that takes no null is selected by the type of the whole conditional, where Kotlin knows of its null. */
    @Test
    fun nullOrAPlatformValueIsCastForAMethodThatTakesNoNull() {
        val property = ClassTypeDef.of(System::class.java).invokeStatic("getProperty", listOf(STRING_TYPE), STRING_TYPE, constant("java.version"))
        val definition = ClassDef.builder("test.NullOrPlatform").addModifiers(Modifier.PUBLIC)
        for (type in listOf(TypeDef.OBJECT, STRING_TYPE.makeNullable())) {
            definition.addMethod(MethodDef.builder("take").addModifiers(Modifier.PUBLIC).addParameter("value", type).returns(STRING_TYPE)
                .build { _, _ -> constant(if (type.isNullable) "String" else "Any").returning() })
        }
        val conditionals = mapOf<String, (ExpressionDef) -> ExpressionDef>(
            "nullFirst" to { either(it, nullValue(), property) }, "nullLast" to { either(it.isFalse, property, nullValue()) })
        for ((name, conditional) in conditionals) {
            definition.addMethod(MethodDef.builder(name).addModifiers(Modifier.PUBLIC).addParameter("isNull", TypeDef.Primitive.BOOLEAN).returns(STRING_TYPE)
                .build { self, (isNull) -> self.invoke("take", listOf(TypeDef.OBJECT), STRING_TYPE, listOf(conditional(isNull))).returning() })
        }
        compile(definition.build()).use { loader ->
            val cls = loader.loadClass("test.NullOrPlatform")
            for (name in conditionals.keys) {
                val run = { isNull: Boolean -> outcomeOf { cls.getMethod(name, Boolean::class.java).invoke(cls.getConstructor().newInstance(), isNull) } }
                assertEquals("Any", run(false), name)
                assertEquals(NullPointerException::class.java, run(true), name)
            }
        }
    }

    /** Kotlin knows the annotations of some libraries; what it makes of another one is up to its settings. */
    @Test
    fun annotationsOfAParameterTellWhetherItTakesNull() {
        val retained = "@java.lang.annotation.Retention(java.lang.annotation.RetentionPolicy.RUNTIME)"
        val sources = mapOf(
            "Constraint" to "$retained public @interface Constraint {}",
            "NotNull" to "@Constraint $retained public @interface NotNull {}",
            "NonNull" to "$retained public @interface NonNull {}",
            "Nullable" to "$retained public @interface Nullable {}",
            "Outer" to "public class Outer { public class Inner {} }",
            "When" to "public enum When { ALWAYS, MAYBE, NEVER, UNKNOWN }",
            "Qualifiers" to "public interface Qualifiers { $retained @interface Nonnull { When when() default When.ALWAYS; } }",
            "Annotated" to """public interface Annotated {
                void known(@org.jspecify.annotations.NonNull Object value);
                void other(@NonNull Object value);
                void validated(@NotNull Object value);
                void compiler(@org.jetbrains.annotations.NotNull Object value);
                void unannotated(Object value);
                void inner(Outer.@org.jspecify.annotations.NonNull Inner value);
                void element(java.util.List<@org.jspecify.annotations.NonNull Object> value);
                void maybe(@Qualifiers.Nonnull(when = When.MAYBE) Object value);
                void unknown(@Qualifiers.Nonnull(when = When.UNKNOWN) Object value);
                void always(@Qualifiers.Nonnull(when = When.ALWAYS) Object value);
                void nullable(@Nullable Object value);
                @org.jspecify.annotations.NullMarked void marked(@NonNull Object value);
                @org.jspecify.annotations.NullMarked void markedNullable(@Nullable Object value);
                @org.jspecify.annotations.NullMarked void knownNullable(@org.jspecify.annotations.Nullable Object value);
            }""")
        withCompiledJava(sources) { directory, loader ->
            // Kotlin reads the annotation where its class is not there too
            Files.delete(directory.resolve("NonNull.class"))
            val methods = loader.loadClass("Annotated").methods.associate { it.name to annotationsAllowNull(it, 0) }
            assertEquals(mapOf("known" to false, "other" to null, "validated" to true, "compiler" to false, "unannotated" to true, "inner" to false, "element" to true,
                "maybe" to true, "unknown" to true, "always" to null, "nullable" to true, "marked" to false,
                "markedNullable" to false, "knownNullable" to true), methods)
        }
    }

    /** An integer beside a long is an `Integer` for a Kotlin function too, and its null is passed on. */
    @Test
    fun nullBesideALongIsPassedToAKotlinFunction() {
        val pair = Generics::class.java.getMethod("pair", Any::class.java, Any::class.java)
        for ((flag, expected) in mapOf(true to "Integer Long", false to "null Long")) {
            assertEquals(expected, runMethod("test.NullBesideALong", STRING_TYPE, listOf(TypeDef.Primitive.BOOLEAN), flag) { _, (isFive) ->
                ClassTypeDef.of(Generics::class.java).invokeStatic(pair, either(isFive, FIVE, nullValue()), SIX).returning()
            })
        }
    }

    /** The null of a conditional of a checked parameter is passed on to a method whose variable is inferred of it. */
    @Test
    fun nullBesideACheckedParameterIsPassedOn() {
        val single = Collections::class.java.getMethod("singletonList", Any::class.java)
        val conditionals = mapOf<String, (ExpressionDef) -> ExpressionDef>(
            "First" to { either(constant(true), nullValue(), it) },
            "Last" to { either(constant(false), it.cast(TypeDef.OBJECT), nullValue()) })
        for ((name, conditional) in conditionals) {
            val result = runMethod("test.NullBesideAChecked$name", TypeDef.of(List::class.java), listOf(TypeDef.OBJECT), "text") { _, (value) ->
                StatementDef.multi(value.instanceOf(STRING_TYPE).isFalse.doIf(nullValue().returning()),
                    ClassTypeDef.of(Collections::class.java).invokeStatic(single, conditional(value)).returning())
            }
            assertEquals(listOf(null), result, name)
        }
    }

    /** Nothing is known of a class that is not compiled yet, whose method may take null: each definition is written alone. */
    @Test
    fun nullIsPassedToAClassThatIsNotCompiledYet() {
        val taker = ClassDef.builder("test.Taker").addModifiers(Modifier.PUBLIC)
            .addMethod(MethodDef.builder("take").addModifiers(Modifier.PUBLIC).addParameter("value", TypeDef.OBJECT.makeNullable()).returns(STRING_TYPE)
                .build { _, (value) -> STRING_TYPE.invokeStatic("valueOf", listOf(TypeDef.OBJECT), STRING_TYPE, value).returning() }).build()
        val caller = ClassDef.builder("test.Caller").addModifiers(Modifier.PUBLIC)
            .addMethod(MethodDef.builder("run").addModifiers(Modifier.PUBLIC).addParameter("value", TypeDef.OBJECT).returns(STRING_TYPE)
                .build { _, (value) -> ClassTypeDef.of("test.Taker").instantiate().invoke("take", listOf(TypeDef.OBJECT), STRING_TYPE,
                    listOf(ExpressionDef.IfElse(value.instanceOf(LONG), value, nullValue(), TypeDef.OBJECT))).returning() }).build()
        compile(taker, caller).use { loader ->
            val cls = loader.loadClass(caller.name)
            for ((value, expected) in mapOf<Any, String>(6L to "6", "text" to "null")) {
                assertEquals(expected, cls.getMethod("run", Any::class.java).invoke(cls.getConstructor().newInstance(), value))
            }
        }
    }

    /** The types of a generic signature need not be there, as they are not to call the method. */
    @Test
    fun missingTypeOfASignatureTellsNothing() {
        val sources = mapOf("Missing" to "public class Missing {}",
            "Owner" to "public class Owner { public static void take(java.util.List<Missing> value) {} }")
        withCompiledJava(sources) { directory, loader ->
            Files.delete(directory.resolve("Missing.class"))
            val take = loader.loadClass("Owner").getMethod("take", List::class.java)
            assertEquals(true, annotationsAllowNull(take, 0))
        }
        withCompiledJava(sources) { directory, loader ->
            val take = loader.loadClass("Owner").getMethod("take", List::class.java)
            Files.delete(directory.resolve("Owner.class"))
            assertEquals(null, annotationsAllowNull(take, 0))
        }
    }

    /** Nor need the type of another field, and nothing is known of a class whose file is not there. */
    @Test
    fun missingTypeOfAFieldIsNotRead() {
        val sources = mapOf("Missing" to "public class Missing {}",
            "Owner" to """public class Owner {
                public Missing missing;
                @org.jspecify.annotations.Nullable public String nullable;
                public String text;
            }""",
            "Heir" to "public class Heir extends Owner {}")
        withCompiledJava(sources) { directory, loader ->
            Files.delete(directory.resolve("Missing.class"))
            for (name in listOf("Owner", "Heir")) {
                val type = loader.loadClass(name)
                assertEquals(listOf(true, false), listOf("nullable", "text").map { isDeclaredNullable(type, it) }, name)
            }
            // The class can hide the field of its supertype
            val heir = loader.loadClass("Heir")
            Files.delete(directory.resolve("Heir.class"))
            assertEquals(true, isDeclaredNullable(heir, "text"))
        }
    }

    private fun withCompiledJava(sources: Map<String, String>, action: (Path, ClassLoader) -> Unit) {
        val directory = Files.createTempDirectory("sourcegen-java")
        try {
            val files = sources.map { (name, source) -> directory.resolve("$name.java").also { Files.writeString(it, source) }.toString() }
            assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null, "-classpath", System.getProperty("java.class.path"),
                "-d", directory.toString(), *files.toTypedArray()))
            URLClassLoader(arrayOf(directory.toUri().toURL()), javaClass.classLoader).use { action(directory, it) }
        } finally {
            directory.toFile().deleteRecursively()
        }
    }

    /** Runs the method of a class with a final field of the type, which holds the value. */
    private fun runWithField(type: TypeDef, value: Any, body: (VariableDef) -> StatementDef): Any? {
        val field = FieldDef.builder("held", type).addModifiers(Modifier.PRIVATE, Modifier.FINAL).build()
        val definition = ClassDef.builder("test.CheckedField").addModifiers(Modifier.PUBLIC).addField(field).addAllFieldsConstructor(Modifier.PUBLIC)
            .addMethod(MethodDef.builder("run").addModifiers(Modifier.PUBLIC).returns(TypeDef.STRING)
                .build { self, _ -> body(self.field(field)) }).build()
        compile(definition).use { loader ->
            val cls = loader.loadClass(definition.name)
            return cls.getMethod("run").invoke(cls.constructors[0].newInstance(value))
        }
    }

    /** An integer is an `Integer`, also where Kotlin infers one type of it and of a number of another type. */
    @ParameterizedTest(name = "{0}")
    @MethodSource("integersBesideAnotherNumber")
    fun integerBesideANumberOfAnotherTypeStaysAnInteger(elements: Elements) {
        val list = TypeDef.of(List::class.java)
        for ((name, parameters) in listOf("Of" to elements.values, "Swapped" to { value -> elements.values(value).reversed() })) {
            val result = runMethod("test.${elements.name}$name", TypeDef.OBJECT, listOf(TypeDef.OBJECT), 6L) { _, (value) ->
                ClassTypeDef.of(List::class.java).invokeStatic("of", listOf(TypeDef.OBJECT, TypeDef.OBJECT), list, parameters(value)).returning()
            } as List<*>
            assertEquals(setOf(Int::class.javaObjectType, elements.other), result.mapNotNull { it?.javaClass }.toSet())
        }
    }

    /** The values an argument is made of: a flag, and a field of `this` and of a parameter, which hold a `Long`. */
    class Values(val flag: ExpressionDef, val own: VariableDef, val held: VariableDef)

    /** @param body What the method does with the call of an argument */
    class Argument(val name: String, val body: (Values, (ExpressionDef) -> StatementDef) -> StatementDef) {
        override fun toString(): String = name
    }

    /**
     * @param other  The type of the value beside the integer
     * @param values Two values of the method's parameter, which is a `Long`
     */
    class Elements(val name: String, val other: Class<*>, val values: (ExpressionDef) -> List<ExpressionDef>) {
        override fun toString(): String = name
    }

    class Constructed private constructor(private val text: String, @Suppress("unused") private val mark: Unit) {
        constructor(value: Any?) : this("Any $value", Unit)
        constructor(value: Long?) : this("Long $value", Unit)

        override fun toString(): String = text
    }

    /** A class compiled from Kotlin that inherits a method of Java, which its metadata says nothing about. */
    open class Printed : PrintStream(ByteArrayOutputStream()) {
        fun text(): String = out.toString()
    }

    class Sequences : AtomicReference<CharSequence>("other")

    class Generics {
        companion object {
            @JvmStatic fun accept(value: Any?): String = value.toString()
            @JvmStatic fun overloaded(value: Any?): String = value.toString()
            @JvmStatic fun overloaded(value: Long): String = "Long $value"
            @JvmStatic fun <T> pair(first: T, second: T): String = "${first?.javaClass?.simpleName} ${second?.javaClass?.simpleName}"
            @JvmStatic fun <T : Number> numbers(first: T, second: T): String = "${first.javaClass.simpleName} ${second.javaClass.simpleName}"
            @JvmStatic fun <T : Number> named(number: T, value: Any?): String = "Number $value"
            @JvmStatic fun named(number: Any, value: Any): String = "Any $value"
            @JvmStatic fun <T : Number> named(number: T, value: Long?): String = "Long $value"
            @JvmStatic fun <T> pick(@Suppress("unused") value: T): String = "variable"
            @JvmStatic fun pick(@Suppress("unused") value: CharSequence): String = "CharSequence"
            @JvmStatic fun reference(): AtomicReference<CharSequence> = AtomicReference("other")
            @JvmStatic fun strings(): List<String> = listOf("other")
            @JvmStatic fun <T> covariant(@Suppress("unused") value: T, @Suppress("unused") other: List<@JvmSuppressWildcards T>): String = "variable"
            @JvmStatic fun covariant(@Suppress("unused") value: CharSequence, @Suppress("unused") other: Collection<Int>): String = "CharSequence"
            @JvmStatic fun <T> listed(@Suppress("unused") value: T, @Suppress("unused") other: List<@JvmSuppressWildcards T>): String = "variable"
            @JvmStatic fun listed(@Suppress("unused") value: CharSequence, @Suppress("unused") other: List<String>): String = "CharSequence"
            @JvmStatic fun consume(value: Any): Any = value
            @JvmStatic fun maybe(flag: Boolean): String? = if (flag) "text" else null
            @JvmStatic fun <T> strict(@Suppress("unused") value: T, @Suppress("unused") other: AtomicReference<T>): String = "variable"
            @JvmStatic fun strict(@Suppress("unused") value: CharSequence, @Suppress("unused") other: AtomicReference<CharSequence>): String = "CharSequence"
            @JvmStatic fun map(): Map<Any, String> = HashMap()
            @JvmStatic fun lists(): AtomicReference<List<Any>> = AtomicReference(strings())
            @JvmStatic fun <T : Any> bounded(value: T): Any = value
            @JvmStatic fun <T> unbounded(value: T): Any = value.toString()
            @JvmStatic fun nested(): AtomicReference<AtomicReference<CharSequence>> = AtomicReference(reference())
            @JvmStatic fun <T> inner(@Suppress("unused") value: T, @Suppress("unused") other: AtomicReference<AtomicReference<T>>): String = "variable"
            @JvmStatic fun inner(@Suppress("unused") value: CharSequence, @Suppress("unused") other: Any): String = "CharSequence"
            @JvmStatic fun <R, T> two(@Suppress("unused") value: T, @Suppress("unused") other: AtomicReference<T>, @Suppress("unused") last: R): String = "variables"
            @JvmStatic fun two(@Suppress("unused") value: CharSequence, @Suppress("unused") other: AtomicReference<CharSequence>, @Suppress("unused") last: Any): String = "CharSequence"
            @JvmStatic fun other(): AtomicReference<Any> = AtomicReference("other")
            @JvmStatic fun <T> fixed(@Suppress("unused") value: T, @Suppress("unused") other: AtomicReference<T>): String = "variable"
            @JvmStatic fun fixed(@Suppress("unused") value: String, @Suppress("unused") other: AtomicReference<CharSequence>): String = "String"
            @JvmStatic fun fixed(@Suppress("unused") value: CharSequence, @Suppress("unused") other: AtomicReference<out Any>): String = "CharSequence"
            @JvmStatic fun <T> both(value: T): String where T : CharSequence, T : java.io.Serializable = value.toString()
        }
    }

    companion object {
        private val INTEGER = ClassTypeDef.of(Int::class.javaObjectType)
        private val LONG_CLASS = Long::class.javaObjectType
        private val LONG = ClassTypeDef.of(LONG_CLASS)
        private val STRING_TYPE = ClassTypeDef.of(String::class.java)
        private val FIVE = constant(5)
        private val SIX = constant(6L)

        private fun either(flag: ExpressionDef, first: ExpressionDef, second: ExpressionDef, type: TypeDef = TypeDef.OBJECT) =
            ExpressionDef.IfElse(flag.isTrue, first, second, type)

        /** An argument that is given alone. */
        private fun argument(name: String, value: (Values) -> ExpressionDef) = Argument(name) { values, call -> call(value(values)) }

        /** An argument that is given where the field of the parameter was checked to be a `Long`. */
        private fun checked(name: String, value: (Values) -> ExpressionDef) = Argument(name) { values, call ->
            StatementDef.multi(values.held.instanceOf(LONG).isFalse.doIf(constant("not a Long").returning()), call(value(values)))
        }

        @JvmStatic
        fun argumentsOfAnObject() = listOf(
            argument("IntegerOrNull") { either(it.flag, FIVE, nullValue()) },
            argument("NullOrInteger") { either(it.flag, nullValue(), FIVE) },
            argument("LongOrNull") { either(it.flag, SIX, nullValue()) },
            argument("IntegerOrNullTypedNumber") { either(it.flag, FIVE, nullValue(), TypeDef.of(Number::class.java)) },
            argument("IntegerOrNullCastToObject") { it.flag.isTrue.doIfElse(FIVE, nullValue()).cast(TypeDef.OBJECT) },
            argument("SwitchOfIntegerOrNull") {
                it.flag.asExpressionSwitch(TypeDef.OBJECT, mapOf(ExpressionDef.trueValue() to FIVE), nullValue()) },
            argument("CaseThatYieldsNullOrInteger") {
                val case = ExpressionDef.SwitchYieldCase(TypeDef.OBJECT, StatementDef.multi(
                    it.flag.isTrue.doIf(nullValue().returning()), FIVE.returning()))
                constant(1).asExpressionSwitch(TypeDef.OBJECT, mapOf(constant(1) to case), FIVE) },
            argument("FieldOfALongConditionalOrNull") { either(it.flag, it.held, nullValue(), LONG) },
            argument("FieldItChecksOrNull") { either(it.held.instanceOf(LONG), it.held, nullValue()) },
            checked("CheckedField") { it.held },
            checked("CheckedFieldCastToObject") { it.held.cast(TypeDef.OBJECT) },
            checked("CheckedFieldOrNull") { either(it.flag, it.held, nullValue()) },
            checked("CheckedFieldTwice") { either(it.flag, it.held, it.held) },
            Argument("CastFieldOfThis") { values, call -> values.own.cast(LONG).newLocal("before") { call(values.own) } }
        )

        @JvmStatic
        fun integersBesideAnotherNumber() = listOf(
            Elements("Long", LONG_CLASS) { listOf(FIVE, SIX) },
            Elements("Byte", Byte::class.javaObjectType) { listOf(FIVE, ExpressionDef.primitiveConstant(6.toByte())) },
            Elements("CastLong", LONG_CLASS) { listOf(FIVE, it.cast(LONG)) },
            Elements("ConstantTypedObject", LONG_CLASS) { listOf(ExpressionDef.Constant(TypeDef.OBJECT, 5), SIX) },
            Elements("Sum", LONG_CLASS) {
                listOf(FIVE.math(ExpressionDef.MathBinaryOperation.OpType.ADDITION, constant(3)), SIX) }
        )
    }
}
