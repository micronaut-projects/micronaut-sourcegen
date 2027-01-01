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
import io.micronaut.sourcegen.KotlinCompileAssertions.compileAndLoad
import io.micronaut.sourcegen.KotlinCompileAssertions.invokeRun
import io.micronaut.sourcegen.KotlinCompileAssertions.outcomeOf
import io.micronaut.sourcegen.KotlinCompileAssertions.render
import io.micronaut.sourcegen.KotlinCompileAssertions.runMethod
import io.micronaut.sourcegen.KotlinCompileAssertions.writeBody
import io.micronaut.sourcegen.model.ClassDef
import io.micronaut.sourcegen.model.ClassTypeDef
import io.micronaut.sourcegen.model.ExpressionDef
import io.micronaut.sourcegen.model.ExpressionDef.Constant
import io.micronaut.sourcegen.model.ExpressionDef.ComparisonOperation.OpType
import io.micronaut.sourcegen.model.ExpressionDef.constant
import io.micronaut.sourcegen.model.ExpressionDef.nullValue
import io.micronaut.sourcegen.model.FieldDef
import io.micronaut.sourcegen.model.InterfaceDef
import io.micronaut.sourcegen.model.MethodDef
import io.micronaut.sourcegen.model.StatementDef
import io.micronaut.sourcegen.model.TypeDef
import io.micronaut.sourcegen.model.VariableDef
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import java.io.File
import java.io.Serializable
import java.net.URL
import java.net.URLClassLoader
import java.util.concurrent.atomic.AtomicReference
import java.util.function.Consumer
import java.util.function.Function
import java.util.function.Supplier
import javax.lang.model.element.Modifier

/** Programs of Java that Kotlin is stricter about: it does not compile them where they are written as they are. Every program is compiled and run. */
class StrictTypeTest {

    /** A number typed as something else than a number is converted to the primitive it is passed as, which a cast is not. */
    @ParameterizedTest(name = "{0}")
    @MethodSource("numbers")
    fun numberOfAnotherTypeIsPassedAsAPrimitive(number: Number) {
        val primitives = mapOf(TypeDef.Primitive.LONG to number.toLong(), TypeDef.Primitive.INT to number.toInt(), TypeDef.Primitive.DOUBLE to number.toDouble())
        for (type in listOf(TypeDef.of(number.javaClass), TypeDef.OBJECT)) {
            for (supertype in listOf(Comparable::class.java, Serializable::class.java, Number::class.java)) {
                for ((primitive, expected) in primitives) {
                    assertEquals("$expected", runMethod("test.Numbers", TypeDef.STRING, listOf()) { _, _ ->
                        valueOf(Constant(type, number).cast(TypeDef.of(supertype)), primitive).returning()
                    }, "$type cast to $supertype, passed as $primitive")
                }
            }
        }
    }

    /** A value that is no number is cast, which keeps the overload and throws. */
    @Test
    fun textIsNotPassedAsAPrimitive() {
        assertEquals(ClassCastException::class.java, outcomeOf {
            runMethod("test.Numbers", TypeDef.STRING, listOf(TypeDef.of(CharSequence::class.java)), "text") { _, (text) -> valueOf(text, TypeDef.Primitive.LONG).returning() }
        })
    }

    /** Kotlin has no literal for the class of an array of a generic type. */
    @Test
    fun classOfAnArrayIsNamed() {
        val types = mapOf(
            TypeDef.of(List::class.java) to List::class.java.arrayType(),
            TypeDef.parameterized(Map::class.java, String::class.java, Int::class.javaObjectType) to Map::class.java.arrayType(),
            TypeDef.of(Class::class.java) to Class::class.java.arrayType(),
            TypeDef.of(Comparable::class.java) to Comparable::class.java.arrayType(),
            TypeDef.STRING to String::class.java.arrayType(),
            TypeDef.Primitive.INT to IntArray::class.java
        )
        for ((type, expected) in types) {
            for (returns in listOf(TypeDef.of(Class::class.java), TypeDef.OBJECT)) {
                assertEquals(expected, runMethod("test.Classes", returns, listOf()) { _, _ -> constant(type.array()).returning() })
                assertEquals(expected.arrayType(), runMethod("test.Classes", returns, listOf()) { _, _ -> constant(type.array(2)).returning() })
            }
        }
        val constants = TypeDef.TypeVariable("T", listOf(TypeDef.parameterized(ClassTypeDef.of(Enum::class.java), TypeDef.TypeVariable("T"))))
        val sets = TypeDef.parameterized(ClassTypeDef.of(java.util.EnumSet::class.java), constants)
        for ((array, expected) in listOf(sets.array() to java.util.EnumSet::class.java.arrayType(), sets.array(2) to java.util.EnumSet::class.java.arrayType().arrayType())) {
            assertEquals(expected, invokeRun(ClassDef.builder("test.Classes").addModifiers(Modifier.PUBLIC)
                .addMethod(MethodDef.builder("run").addModifiers(Modifier.PUBLIC).addTypeVariable(constants).returns(TypeDef.of(Class::class.java)).build { _, _ -> constant(array).returning() }).build()))
        }
        val lists = TypeDef.parameterized(List::class.java, String::class.java)
        for (list in listOf(lists, TypeDef.parameterized(ClassTypeDef.of(List::class.java), TypeDef.TypeVariable("T", listOf(TypeDef.STRING))))) {
            assertEquals(List::class.java.arrayType(), runMethod("test.Classes", TypeDef.parameterized(ClassTypeDef.of(Class::class.java), lists.array()), listOf()) { _, _ -> constant(list.array()).returning() })
        }
        // Of a variable within an argument, also in an array and a wildcard
        val text = TypeDef.TypeVariable("T", listOf(TypeDef.STRING))
        fun of(type: TypeDef) = TypeDef.parameterized(ClassTypeDef.of(List::class.java), type)
        for (nested in listOf<(TypeDef) -> TypeDef>({ of(it) }, { of(of(it)) }, { it.array() }, { of(TypeDef.wildcardSubtypeOf(it)) })) {
            val returned = TypeDef.parameterized(ClassTypeDef.of(Class::class.java), of(nested(TypeDef.STRING)).array())
            assertEquals(List::class.java.arrayType(), runMethod("test.Classes", returned, listOf()) { _, _ -> constant(of(nested(text)).array()).returning() })
        }
        // Kotlin has no list of a supertype, but a class of one
        for (type in listOf(TypeDef.STRING, text)) {
            val supertypes = TypeDef.wildcardSupertypeOf(type)
            for (list in listOf(of(supertypes), of(of(supertypes)), of(TypeDef.wildcardSubtypeOf(of(supertypes))))) {
                assertEquals(List::class.java.arrayType(), runMethod("test.Classes", TypeDef.of(Class::class.java), listOf()) { _, _ -> constant(list.array()).returning() })
            }
            val maps = { key: TypeDef -> TypeDef.parameterized(Map::class.java, key, TypeDef.of(Int::class.javaObjectType)) }
            val classes = { named: TypeDef -> TypeDef.parameterized(Class::class.java, named) }
            val deques = { named: TypeDef -> TypeDef.parameterized(kotlin.collections.ArrayDeque::class.java, named) }
            for ((of, expected) in listOf(classes to Class::class.java, maps to Map::class.java, deques to kotlin.collections.ArrayDeque::class.java, { named: TypeDef -> classes(maps(named)) } to Class::class.java)) {
                val returned = classes(of(TypeDef.wildcardSupertypeOf(TypeDef.STRING)).array())
                assertEquals(expected.arrayType(), runMethod("test.Classes", returned, listOf()) { _, _ -> constant(of(supertypes).array()).returning() })
            }
            val values = TypeDef.parameterized(Map::class.java, TypeDef.STRING, supertypes)
            assertEquals(Map::class.java.arrayType(), runMethod("test.Classes", TypeDef.of(Class::class.java), listOf()) { _, _ -> constant(values.array()).returning() })
        }
        // The first of two bounds is out of the bounds of the class
        val task = TypeDef.TypeVariable("T", listOf(TypeDef.of(Number::class.java), TypeDef.of(Runnable::class.java)))
        val tasks = TypeDef.parameterized(ClassTypeDef.of(Tasks::class.java), task).array()
        assertEquals(Tasks::class.java.arrayType(), invokeRun(ClassDef.builder("test.Classes").addModifiers(Modifier.PUBLIC)
            .addMethod(MethodDef.builder("run").addModifiers(Modifier.PUBLIC).addTypeVariable(task).returns(TypeDef.of(Class::class.java)).build { _, _ -> constant(tasks).returning() }).build()))
        // A variable that is named alone has no bound
        val named = TypeDef.parameterized(ClassTypeDef.of(java.util.EnumSet::class.java), TypeDef.TypeVariable("T"))
        assertEquals(java.util.EnumSet::class.java.arrayType(), runMethod("test.Classes", TypeDef.of(Class::class.java), listOf()) { _, _ -> constant(named.array()).returning() })
        val own = MethodDef.builder("arrayOf").addModifiers(Modifier.PUBLIC).addTypeVariable(TypeDef.TypeVariable("T")).returns(TypeDef.STRING).build { _, _ -> constant("own").returning() }
        assertEquals(List::class.java.arrayType(), invokeRun(ClassDef.builder("test.Classes").addModifiers(Modifier.PUBLIC).addMethod(own)
            .addMethod(MethodDef.builder("run").addModifiers(Modifier.PUBLIC).returns(TypeDef.of(Class::class.java)).build { _, _ -> constant(TypeDef.of(List::class.java).array()).returning() }).build()))
    }

    /** The null of a value typed nullable throws where it is passed to a method that takes none, or asked for its class. */
    @ParameterizedTest(name = "{0}")
    @MethodSource("nullables")
    fun nullableValueIsPassed(nullable: Shape) {
        val generated = MethodDef.builder("take").addModifiers(Modifier.PUBLIC).returns(TypeDef.STRING).addParameter("value", TypeDef.STRING)
            .build { _, (value) -> value.invoke("concat", TypeDef.STRING, constant("!")).returning() }
        val calls = mapOf<String, (VariableDef.This, ExpressionDef) -> ExpressionDef>(
            "ab!" to { self, value -> self.invoke(generated, value) },
            "taken ${"ab".hashCode()}" to { _, value -> MARKED.invokeStatic("take", OBJECTS, TypeDef.STRING, value) },
            "class java.lang.String" to { _, value -> valueOf(value.invokeGetClass(), TypeDef.OBJECT) }
        )
        for ((result, call) in calls) {
            val run = MethodDef.builder("run").addModifiers(Modifier.PUBLIC).returns(TypeDef.STRING).addParameter("value", NULLABLE_STRING)
                .build { self, (value) -> nullable.of(self, value) { call(self, it).returning() } }
            val definition = ClassDef.builder("test.Nullables").addModifiers(Modifier.PUBLIC).addMethod(generated).addMethod(run)
                .addField(FieldDef.builder("held", NULLABLE_STRING).addModifiers(Modifier.PUBLIC).build()).build()
            assertEquals(result, outcomeOf { invokeRun(definition, "ab") })
            assertEquals(FAILED, outcomeOf { invokeRun(definition, null) })
        }
    }

    /** One that was checked is passed without an assertion. */
    @Test
    fun checkedValueIsNotAsserted() {
        assertEquals("return if (`value` != null) Marked.take(`value`) else \"none\"", writeBody(TypeDef.STRING, NULLABLE_STRING) { _, (value) ->
            value.isNonNull.doIfElse(MARKED.invokeStatic("take", OBJECTS, TypeDef.STRING, value), constant("none")).returning()
        }.replace("JavaResults.", ""))
    }

    /** A lambda names the variable of the method or the class it is written in. */
    @ParameterizedTest(name = "{0}")
    @MethodSource("variables")
    fun lambdaGivesAVariable(variable: TypeDef.TypeVariable) {
        val supplier = TypeDef.parameterized(Supplier::class.java, variable)
        val nested = TypeDef.parameterized(Supplier::class.java, supplier)
        val results = mapOf<(ExpressionDef) -> ExpressionDef, Any?>(
            { value: ExpressionDef -> value } to "ab",
            { value: ExpressionDef -> value.cast(TypeDef.OBJECT).cast(variable) } to "ab",
            { _: ExpressionDef -> Constant(variable, "text") } to "text",
            { _: ExpressionDef -> nullValue() } to null,
            { _: ExpressionDef -> Constant(variable, null) } to null,
            { value: ExpressionDef -> ExpressionDef.IfElse(value.isNull, value, nullValue(), variable) } to null,
            { value: ExpressionDef -> constant(1).asExpressionSwitch(variable, mapOf(constant(1) to nullValue()), value) } to null
        )
        for ((result, expected) in results) {
            val bodies = listOf<(ExpressionDef) -> StatementDef>(
                { value -> supplier.lambda.implement { _, _ -> result(value).returning() }.returning() },
                // A body of statements
                { value -> supplier.lambda.implement { _, _ -> StatementDef.multi(value.isNull.doIf(result(value).returning()), result(value).returning()) }.returning() },
                { value -> nested.lambda.implement { _, _ -> supplier.lambda.implement { _, _ -> result(value).returning() }.returning() }
                    .newLocal("nested") { it.invoke("get", supplier).returning() } }
            )
            for (ofMethod in listOf(true, false)) {
                for (body in bodies) {
                    assertEquals(expected, (invokeRun(generic(variable, ofMethod, supplier) { _, value -> body(value) }, "ab") as Supplier<*>).get())
                }
            }
        }
    }

    /** What holds a value of a variable that can be null can be null too: the result, a local and a field. */
    @ParameterizedTest(name = "{0}")
    @MethodSource("holders")
    fun variableIsHeld(holder: Shape) {
        for (variable in listOf(TypeDef.TypeVariable("T"), TypeDef.TypeVariable("T", listOf(TypeDef.OBJECT.makeNullable())), TypeDef.TypeVariable("T", listOf(TypeDef.STRING)))) {
            for (ofMethod in listOf(true, false)) {
                val definition = generic(variable, ofMethod, TypeDef.OBJECT) { self, value -> holder.of(self, value) { it.returning() } }
                assertEquals("ab", invokeRun(definition, "ab"))
                if (variable.bounds != listOf(TypeDef.STRING)) {
                    assertEquals(null, invokeRun(definition, null))
                }
            }
        }
    }

    /** The null of one throws where nothing can hold it. */
    @ParameterizedTest(name = "{0}")
    @MethodSource("strict")
    fun variableIsNotHeld(strict: Strict) {
        for (ofMethod in listOf(true, false)) {
            val definition = generic(TypeDef.TypeVariable("T"), ofMethod, TypeDef.OBJECT) { self, value -> strict.of(self, value).returning() }
            assertEquals(strict.result, invokeRun(definition, "ab"))
            assertEquals(FAILED, outcomeOf { invokeRun(definition, null) })
        }
    }

    /** A parameter that is a variable of the class takes null where the type argument of the receiver does, whatever the class declares. */
    @Test
    fun nullIsPassedToAVariableOfTheReceiver() {
        val variable = TypeDef.TypeVariable("T")
        val own = TypeDef.TypeVariable("U")
        val take = MethodDef.builder("take").addModifiers(Modifier.PUBLIC).returns(TypeDef.STRING).addParameter("value", variable)
            .build { _, (value) -> ExpressionDef.IfElse(value.isNull, constant("none"), constant("some"), TypeDef.STRING).returning() }
        val holder = ClassDef.builder("test.Holder").addModifiers(Modifier.PUBLIC).addTypeVariable(variable).addMethod(take).build()
        val pass = MethodDef.builder("pass").addModifiers(Modifier.PUBLIC).returns(NULLABLE_STRING).addParameter("value", NULLABLE_STRING).build { _, (value) -> value.returning() }
        val held = VariableDef.Local("held", TypeDef.OBJECT)
        val anyObject = TypeDef.OBJECT.makeNullable()
        // The type argument of the receiver, the type of the value, and what null gives
        for ((argument, type, none) in listOf(Triple(NULLABLE_STRING, NULLABLE_STRING, "none"), Triple(NULLABLE_STRING, own, "none"), Triple(own, own, "none"),
            Triple(own, NULLABLE_STRING, "none"), Triple(TypeDef.STRING, NULLABLE_STRING, FAILED), Triple(anyObject, own, "none"), Triple(anyObject, NULLABLE_STRING, "none"))) {
            val results = mutableListOf<(VariableDef.This, VariableDef, ExpressionDef) -> StatementDef>(
                { _, receiver, value -> receiver.invoke(take, value).returning() },
                { _, receiver, value -> receiver.invoke(take, ExpressionDef.IfElse(value.isNull, value, value, type)).returning() })
            // A local that holds it, and the result of a method
            if (argument == anyObject && type == own) {
                results.add { _, receiver, value -> StatementDef.multi(held.defineAndAssign(value), receiver.invoke(take, held).returning()) }
            } else if (argument == anyObject) {
                results.add { self, receiver, value -> receiver.invoke(take, self.invoke(pass, value)).returning() }
            }
            for (result in results) {
                val definition = ClassDef.builder("test.Passed").addModifiers(Modifier.PUBLIC).addMethod(pass).addMethod(MethodDef.builder("run").addModifiers(Modifier.PUBLIC)
                    .addTypeVariable(own).returns(TypeDef.STRING).addParameter("holder", TypeDef.parameterized(holder.asTypeDef(), argument)).addParameter("value", type)
                    .build { self, (receiver, value) -> result(self, receiver, value) }).build()
                compile(definition, holder).use { loader ->
                    val (cls, receiver) = listOf(definition, holder).map { loader.loadClass(it.name) }
                    val run = cls.methods.first { it.name == "run" }
                    assertEquals(listOf("some", none), listOf("ab", null).map { value ->
                        outcomeOf { run.invoke(cls.getConstructor().newInstance(), receiver.getConstructor().newInstance(), value) }
                    }, render(definition))
                }
            }
        }
    }

    /** A variable is passed as another one that the call infers, and throws for null where that one stands for none. */
    @Test
    fun variableIsInferredAsAnother() {
        val own = TypeDef.TypeVariable("T")
        val same = MethodDef.builder("same").addModifiers(Modifier.PUBLIC).returns(own).addParameter("value", own).build { _, (value) -> value.returning() }
        for ((bounds, none) in listOf(listOf<TypeDef>() to "none", listOf(TypeDef.OBJECT.makeNullable()) to "none", listOf(TypeDef.OBJECT) to FAILED)) {
            val inferred = TypeDef.TypeVariable("V", bounds)
            val take = MethodDef.builder("show").addModifiers(Modifier.PUBLIC).addTypeVariable(inferred).returns(TypeDef.STRING).addParameter("value", inferred)
                .build { _, (value) -> ExpressionDef.IfElse(value.isNull, constant("none"), constant("some"), TypeDef.STRING).returning() }
            // The value, and the result of a method
            for (compose in listOf<(VariableDef.This, ExpressionDef) -> ExpressionDef>({ _, value -> value }, { self, value -> self.invoke(same, value) })) {
                val definition = ClassDef.builder("test.Inferred").addModifiers(Modifier.PUBLIC).addTypeVariable(own).addMethod(same).addMethod(take)
                    .addMethod(MethodDef.builder("run").addModifiers(Modifier.PUBLIC).returns(TypeDef.STRING).addParameter("value", own)
                        .build { self, (value) -> self.invoke(take, compose(self, value)).returning() }).build()
                assertEquals(listOf("some", none), listOf("ab", null).map { outcomeOf { invokeRun(definition, it) } }, render(definition))
            }
        }
    }

    /** A variable of the method is bounded by the one of the class, which the receiver gives: null is passed where that one takes it. */
    @Test
    fun variableIsBoundedByTheReceiver() {
        val own = TypeDef.TypeVariable("T")
        val bounded = TypeDef.TypeVariable("V", listOf(own))
        val show = MethodDef.builder("show").addModifiers(Modifier.PUBLIC).addTypeVariable(bounded).returns(TypeDef.STRING).addParameter("value", bounded)
            .build { _, (value) -> ExpressionDef.IfElse(value.isNull, constant("none"), constant("some"), TypeDef.STRING).returning() }
        val holder = ClassDef.builder("test.Holder").addModifiers(Modifier.PUBLIC).addTypeVariable(own).addMethod(show).build()
        val variable = TypeDef.TypeVariable("U")
        for (argument in listOf(variable, variable.makeNullable())) {
            val definition = ClassDef.builder("test.Bounded").addModifiers(Modifier.PUBLIC).addMethod(MethodDef.builder("run").addModifiers(Modifier.PUBLIC)
                .addTypeVariable(variable).returns(TypeDef.STRING).addParameter("holder", TypeDef.parameterized(holder.asTypeDef(), argument)).addParameter("value", NULLABLE_STRING)
                .build { _, (given, value) -> given.invoke("show", listOf(argument), TypeDef.STRING, listOf(value)).returning() }).build()
            compile(definition, holder).use { loader ->
                val type = loader.loadClass("test.Bounded")
                val run = type.methods.first { it.name == "run" }
                val receiver = loader.loadClass("test.Holder").getConstructor().newInstance()
                assertEquals(listOf("some", "none"), listOf("ab", null).map { run.invoke(type.getConstructor().newInstance(), receiver, it) }, render(definition))
            }
        }
    }

    /** Another argument fixes the variable, or the one that bounds it: null is passed where it is fixed to a type that takes it. */
    @Test
    fun boundIsFixedByAnotherArgument() {
        val fixed = TypeDef.TypeVariable("U")
        val bounded = TypeDef.TypeVariable("V", listOf(fixed))
        val own = TypeDef.TypeVariable("X")
        val pass = MethodDef.builder("pass").addModifiers(Modifier.PUBLIC).returns(NULLABLE_STRING).addParameter("value", NULLABLE_STRING).build { _, (value) -> value.returning() }
        for ((variables, parameter) in listOf(listOf(fixed) to fixed, listOf(fixed, bounded) to bounded)) {
            val show = MethodDef.builder("show").addModifiers(Modifier.PUBLIC).apply { variables.forEach { addTypeVariable(it) } }.returns(TypeDef.STRING)
                .addParameter("reference", TypeDef.parameterized(AtomicReference::class.java, fixed)).addParameter("value", parameter)
                .build { _, (_, value) -> ExpressionDef.IfElse(value.isNull, constant("none"), constant("some"), TypeDef.STRING).returning() }
            for ((argument, type, none) in listOf(Triple(TypeDef.STRING, NULLABLE_STRING, FAILED), Triple(NULLABLE_STRING, NULLABLE_STRING, "none"), Triple(own, own, "none"))) {
                // The value, and the result of a method
                for (compose in listOfNotNull<(VariableDef.This, ExpressionDef) -> ExpressionDef>({ _, value -> value }, { self: VariableDef.This, value: ExpressionDef -> self.invoke(pass, value) }.takeIf { type == NULLABLE_STRING })) {
                    val definition = ClassDef.builder("test.Fixed").addModifiers(Modifier.PUBLIC).addMethod(pass).addMethod(show).addMethod(MethodDef.builder("run").addModifiers(Modifier.PUBLIC)
                        .addTypeVariable(own).returns(TypeDef.STRING).addParameter("reference", TypeDef.parameterized(AtomicReference::class.java, argument)).addParameter("value", type)
                        .build { self, (reference, value) -> self.invoke(show, reference, compose(self, value)).returning() }).build()
                    assertEquals(listOf("some", none), listOf("ab", null).map { outcomeOf { invokeRun(definition, AtomicReference("ab"), it) } }, render(definition))
                }
            }
        }
    }

    /** The result of a call that is of the variable is not null, where its method says so: null is not passed then. */
    @Test
    fun variableOfTheResultIsNotNull() {
        val pass = MethodDef.builder("pass").addModifiers(Modifier.PUBLIC).returns(NULLABLE_STRING).addParameter("value", NULLABLE_STRING).build { _, (value) -> value.returning() }
        val above = TypeDef.TypeVariable("U")
        for (variables in listOf(listOf(TypeDef.TypeVariable("V", listOf(TypeDef.OBJECT.makeNullable()))), listOf(TypeDef.TypeVariable("V", listOf(NULLABLE_STRING))),
            // The variable of the result is the bound of the one of the parameter
            listOf(above, TypeDef.TypeVariable("V", listOf(above))))) {
            val same = MethodDef.builder("same").addModifiers(Modifier.PUBLIC).apply { variables.forEach { addTypeVariable(it) } }.returns(variables.first()).addParameter("value", variables.last())
                .build { _, (value) -> value.returning() }
            val definition = ClassDef.builder("test.Same").addModifiers(Modifier.PUBLIC).addMethod(pass).addMethod(same).addMethod(MethodDef.builder("run").addModifiers(Modifier.PUBLIC)
                .returns(TypeDef.STRING).addParameter("value", NULLABLE_STRING).build { self, (value) -> self.invoke(same, self.invoke(pass, value)).returning() }).build()
            assertEquals(listOf("ab", FAILED), listOf("ab", null).map { outcomeOf { invokeRun(definition, it) } }, render(definition))
        }
    }

    /** A parameter or a local of a lambda that has the name of a variable which is checked around the lambda can be null. */
    @Test
    fun checkedVariableIsHiddenInALambda() {
        val variable = TypeDef.TypeVariable("T")
        val function = TypeDef.parameterized(Function::class.java, variable, TypeDef.OBJECT)
        val hidden = VariableDef.Local("value", variable)
        val held = VariableDef.Local("held", TypeDef.OBJECT)
        val byLocal = function.lambda.implement { _, (given) -> StatementDef.multi(hidden.defineAndAssign(given), held.defineAndAssign(hidden), held.returning()) }
        val implementation = byLocal.implementation()
        val parameter = VariableDef.MethodParameter("value", implementation.parameters[0].type)
        val byParameter = ExpressionDef.Lambda(byLocal.type(), byLocal.target(), MethodDef.builder(implementation.name).returns(implementation.returnType)
            .addParameter("value", parameter.type()).addStatements(listOf(held.defineAndAssign(parameter), held.returning())).build())
        for (lambda in listOf(byLocal, byParameter)) {
            val definition = ClassDef.builder("test.Hidden").addModifiers(Modifier.PUBLIC).addMethod(MethodDef.builder("run").addModifiers(Modifier.PUBLIC).addTypeVariable(variable)
                .returns(function).addParameter("value", TypeDef.OBJECT.makeNullable()).build { _, (value) ->
                    StatementDef.multi(value.isNull.ifTrue(nullValue().returning()), lambda.returning())
                }).build()
            val written = invokeRun(definition, "ab") as Function<Any?, Any?>
            assertEquals(listOf("ab", null), listOf("ab", null).map { written.apply(it) }, render(definition))
        }
    }

    /**
     * The nullable type of a variable is written as the variable, which takes null where it can stand for a type that does. A value that Kotlin
     * types as nullable itself is asserted or cast: the result of a compiled method that is annotated so.
     */
    @Test
    fun nullableTypeOfAVariableIsTheVariable() {
        val variable = TypeDef.TypeVariable("T")
        val own = TypeDef.TypeVariable("X")
        val inferred = TypeDef.TypeVariable("V")
        val reference = TypeDef.parameterized(AtomicReference::class.java, inferred)
        val shown = { value: ExpressionDef -> ExpressionDef.IfElse(value.isNull, constant("none"), constant("some"), TypeDef.STRING).returning() }
        val take = MethodDef.builder("take").addModifiers(Modifier.PUBLIC).returns(TypeDef.STRING).addParameter("value", variable).build { _, (value) -> shown(value) }
        val holder = ClassDef.builder("test.Holder").addModifiers(Modifier.PUBLIC).addTypeVariable(variable).addMethod(take).build()
        val fixed = MethodDef.builder("fixed").addModifiers(Modifier.PUBLIC).addTypeVariable(inferred).returns(TypeDef.STRING)
            .addParameter("reference", reference).addParameter("value", inferred).build { _, (_, value) -> shown(value) }
        val held = VariableDef.Local("held", TypeDef.OBJECT)
        for (argument in listOf(own, own.makeNullable())) {
            val annotated = { value: ExpressionDef -> ClassTypeDef.of(JavaResults::class.java).invokeStatic("orNull", own, value) }
            val results = listOf<Pair<Any, (VariableDef.This, VariableDef, VariableDef, ExpressionDef) -> StatementDef>>(
                "none" to { _, receiver, _, value -> StatementDef.multi(held.defineAndAssign(value), receiver.invoke("take", listOf(argument), TypeDef.STRING, listOf(held)).returning()) },
                "none" to { self, _, given, value -> self.invoke(fixed, given, value).returning() },
                // Cast to the nullable type the receiver gives, which is written as the variable and passes null
                (if (argument == own) FAILED else "none") to { _, receiver, _, value -> receiver.invoke(take, annotated(value)).returning() },
                FAILED to { self, _, given, value -> self.invoke(fixed, given, annotated(value)).returning() }
            )
            for ((none, result) in results) {
                val definition = ClassDef.builder("test.Variable").addModifiers(Modifier.PUBLIC).addMethod(fixed).addMethod(MethodDef.builder("run").addModifiers(Modifier.PUBLIC)
                    .addTypeVariable(own).returns(TypeDef.STRING).addParameter("holder", TypeDef.parameterized(holder.asTypeDef(), argument))
                    .addParameter("reference", TypeDef.parameterized(AtomicReference::class.java, argument)).addParameter("value", argument)
                    .build { self, (receiver, given, value) -> result(self, receiver, given, value) }).build()
                compile(definition, holder).use { loader ->
                    val (type, receiver) = listOf(definition, holder).map { loader.loadClass(it.name).getConstructor().newInstance() }
                    val run = type.javaClass.methods.first { it.name == "run" }
                    assertEquals(listOf("some", none), listOf("ab", null).map { value -> outcomeOf { run.invoke(type, receiver, AtomicReference("ab"), value) } }, render(definition))
                }
            }
        }
    }

    /** A local of a lambda is of its own type, whatever one of the same name around the lambda holds. */
    @Test
    fun localOfALambdaHidesAnother() {
        val variable = TypeDef.TypeVariable("T")
        val function = TypeDef.parameterized(Function::class.java, variable, TypeDef.STRING)
        val outer = VariableDef.Local("held", TypeDef.OBJECT)
        val hiding = VariableDef.Local("held", variable)
        val show = MethodDef.builder("show").addModifiers(Modifier.PUBLIC).returns(TypeDef.STRING).addParameter("value", variable)
            .build { _, (value) -> ExpressionDef.IfElse(value.isNull, constant("none"), constant("some"), TypeDef.STRING).returning() }
        val copy = VariableDef.Local("copy", TypeDef.OBJECT)
        // Takes no null: the other one is asserted where it is passed before the one of the lambda is declared
        val strict = MethodDef.builder("strict").addModifiers(Modifier.PUBLIC).returns(TypeDef.OBJECT).addParameter("value", TypeDef.OBJECT).build { _, (value) -> value.returning() }
        for (before in listOf(false, true)) {
            val definition = ClassDef.builder("test.Hiding").addModifiers(Modifier.PUBLIC).addTypeVariable(variable).addMethod(show).addMethod(strict).addMethod(MethodDef.builder("run").addModifiers(Modifier.PUBLIC)
                .returns(function).addParameter("value", variable).build { self, (value) ->
                    StatementDef.multi(outer.defineAndAssign(value), function.lambda.implement { _, (given) ->
                        StatementDef.multi(listOfNotNull(self.invoke(strict, outer).takeIf { before }, hiding.defineAndAssign(given), self.invoke(show, hiding).returning()))
                    }.returning())
                }).build()
            val written = invokeRun(definition, "ab") as Function<Any?, Any?>
            assertEquals(listOf("some", "none"), listOf("ab", null).map { written.apply(it) }, render(definition))
        }
        // A copy that is made before keeps the null of the other one
        for (value in listOf("ab", null)) {
            val definition = ClassDef.builder("test.Copying").addModifiers(Modifier.PUBLIC).addTypeVariable(variable).addMethod(show).addMethod(MethodDef.builder("run").addModifiers(Modifier.PUBLIC)
                .returns(function).addParameter("value", variable).build { self, (outerValue) ->
                    StatementDef.multi(outer.defineAndAssign(outerValue), function.lambda.implement { _, (given) ->
                        StatementDef.multi(copy.defineAndAssign(outer), hiding.defineAndAssign(given), ExpressionDef.StringConcatenation(self.invoke(show, hiding), copy).returning())
                    }.returning())
                }).build()
            val written = invokeRun(definition, value) as Function<Any?, Any?>
            assertEquals(listOf("some$value", "none$value"), listOf("ab", null).map { written.apply(it) }, render(definition))
        }
    }

    /** A parameter that is declared not null takes no null of a receiver whose type argument is nullable, which another one of the variable takes. */
    @Test
    fun parameterOfAVariableIsDeclaredNotNull() {
        for (type in listOf(JavaResults.Marked.Taking::class.java, Taking::class.java)) {
            for (argument in listOf(NULLABLE_STRING, TypeDef.wildcardSupertypeOf(NULLABLE_STRING))) {
                for ((method, expected) in listOf("take" to true, "takeValue" to FAILED)) {
                    val definition = ClassDef.builder("test.Given").addModifiers(Modifier.PUBLIC).addMethod(MethodDef.builder("run").addModifiers(Modifier.PUBLIC).returns(TypeDef.Primitive.BOOLEAN)
                        .addParameter("receiver", TypeDef.parameterized(ClassTypeDef.of(type), argument)).addParameter("value", NULLABLE_STRING)
                        .build { _, (receiver, value) -> receiver.invoke(method, listOf<TypeDef>(TypeDef.OBJECT), TypeDef.Primitive.BOOLEAN, listOf(value)).returning() }).build()
                    assertEquals(listOf(false, expected), runOfEach(definition, type.getConstructor().newInstance()), render(definition))
                }
            }
        }
    }

    /** Nor does it take the null of a variable that the receiver is given. */
    @Test
    fun parameterOfAVariableTakesNoNullOfAnother() {
        val variable = TypeDef.TypeVariable("X")
        for (type in listOf(JavaResults.Marked.Taking::class.java, Taking::class.java)) {
            for ((method, expected) in listOf("take" to true, "takeValue" to FAILED)) {
                val definition = ClassDef.builder("test.Given").addModifiers(Modifier.PUBLIC).addMethod(MethodDef.builder("run").addModifiers(Modifier.PUBLIC).addTypeVariable(variable)
                    .returns(TypeDef.Primitive.BOOLEAN).addParameter("receiver", TypeDef.parameterized(ClassTypeDef.of(type), variable)).addParameter("value", variable)
                    .build { _, (receiver, value) -> receiver.invoke(method, listOf<TypeDef>(TypeDef.OBJECT), TypeDef.Primitive.BOOLEAN, listOf(value)).returning() }).build()
                assertEquals(listOf(false, expected), runOfEach(definition, type.getConstructor().newInstance()), render(definition))
            }
        }
    }

    /** A lambda in the condition or the selector of a statement holds a value as one in any other statement does. */
    @Test
    fun lambdaInAConditionHoldsAValue() {
        val variable = TypeDef.TypeVariable("T")
        val supplier = TypeDef.parameterized(Supplier::class.java, TypeDef.STRING)
        val field = FieldDef.builder("held", TypeDef.OBJECT).addModifiers(Modifier.PRIVATE).initializer(constant("first")).build()
        for (statement in listOf<(ExpressionDef) -> StatementDef>(
            { it.equalsStructurally(constant("set")).ifTrue(StatementDef.multi()) },
            { it.equalsStructurally(constant("set")).ifTrue(StatementDef.multi(), StatementDef.multi()) },
            { it.equalsStructurally(constant("other")).whileLoop(StatementDef.multi()) },
            { StatementDef.Synchronized(it, StatementDef.multi()) },
            { it.asStatementSwitch(TypeDef.STRING, mapOf(constant("set") to StatementDef.multi()), StatementDef.multi()) }
        )) {
            val definition = ClassDef.builder("test.Condition").addModifiers(Modifier.PUBLIC).addTypeVariable(variable).addField(field)
                .addMethod(MethodDef.builder("run").addModifiers(Modifier.PUBLIC).returns(TypeDef.OBJECT.makeNullable()).addParameter("value", variable).build { self, (value) ->
                    val set = supplier.lambda.implement { _, _ -> StatementDef.multi(self.field(field).assign(value), constant("set").returning()) }
                    StatementDef.multi(statement(set.invoke()), self.field(field).returning())
                }).build()
            assertEquals(listOf("ab", null), runOfEach(definition), render(definition))
        }
    }

    /** A lambda that is written twice gives the null of a local also where a condition checks the value for the other one. */
    @Test
    fun lambdaIsWrittenTwice() {
        val objects = TypeDef.parameterized(Supplier::class.java, TypeDef.OBJECT)
        val local = VariableDef.Local("local", TypeDef.OBJECT)
        val held = VariableDef.Local("held", TypeDef.OBJECT.makeNullable())
        val definition = generic(TypeDef.TypeVariable("T"), true, TypeDef.OBJECT.makeNullable()) { _, value ->
            val given = objects.lambda.implement { _, _ -> StatementDef.multi(local.defineAndAssign(value), local.returning()) }.invoke("get", TypeDef.OBJECT.makeNullable())
            StatementDef.multi(held.defineAndAssign(given), value.isNonNull.doIf(given.returning()), held.returning())
        }
        assertEquals(listOf("ab", null), runOfEach(definition))
    }

    /** The result of a method that gives a variable of the class is one of the variable too. */
    @Test
    fun resultOfAVariableIsNotPassed() {
        val variable = TypeDef.TypeVariable("T")
        val same = MethodDef.builder("same").addModifiers(Modifier.PUBLIC).returns(variable).addParameter("value", variable).build { _, (value) -> value.returning() }
        // A method that says nothing takes null
        for ((take, results) in listOf<Pair<(VariableDef.This, ExpressionDef) -> ExpressionDef, List<Any>>>(
            { self: VariableDef.This, value: ExpressionDef -> self.invoke(TAKE, value) } to listOf("ab", FAILED),
            { _: VariableDef.This, value: ExpressionDef -> MARKED.invokeStatic("take", OBJECTS, TypeDef.STRING, value) } to listOf("taken ${"ab".hashCode()}", FAILED),
            { _: VariableDef.This, value: ExpressionDef -> valueOf(value, TypeDef.OBJECT) } to listOf("ab", "null")
        )) {
            val definition = ClassDef.builder("test.Same").addModifiers(Modifier.PUBLIC).addTypeVariable(variable).addMethod(TAKE).addMethod(same)
                .addMethod(MethodDef.builder("run").addModifiers(Modifier.PUBLIC).returns(TypeDef.STRING).addParameter("value", variable)
                    .build { self, (value) -> take(self, self.invoke(same, value)).returning() }).build()
            assertEquals(results, listOf("ab", null).map { outcomeOf { invokeRun(definition, it) } }, render(definition))
        }
    }

    /** A field that only the constructors assign holds the null of the variable, and one of an override throws. */
    @Test
    fun variableOfTheClassIsHeld() {
        val variable = TypeDef.TypeVariable("T")
        val self = ClassTypeDef.of("test.Holder")
        val apply = MethodDef.builder("apply").addModifiers(Modifier.PUBLIC).overrides().returns(TypeDef.OBJECT).addParameter("value", variable)
            .build { _, (value) -> value.returning() }
        val held = MethodDef.builder("held").addModifiers(Modifier.PUBLIC).returns(TypeDef.OBJECT).build { holder, _ -> holder.field("held", TypeDef.OBJECT).returning() }
        val definition = ClassDef.builder(self.name).addModifiers(Modifier.PUBLIC).addTypeVariable(variable)
            .addSuperinterface(TypeDef.parameterized(Function::class.java, variable, TypeDef.OBJECT))
            .addField(FieldDef.builder("held", TypeDef.OBJECT).addModifiers(Modifier.PRIVATE, Modifier.FINAL).build())
            .addMethod(MethodDef.constructor().addModifiers(Modifier.PUBLIC).addParameter("value", variable)
                .build { holder, (value) -> holder.field("held", TypeDef.OBJECT).assign(value) })
            .addMethod(held).addMethod(apply).build()
        compile(definition).use { loader ->
            val type = loader.loadClass(self.name)
            for (value in listOf("ab", null)) {
                val holder = type.getConstructor(Any::class.java).newInstance(value)
                assertEquals(value, type.getMethod("held").invoke(holder))
                assertEquals(value ?: FAILED, outcomeOf { type.getMethod("apply", Any::class.java).invoke(holder, value) })
            }
            assertTrue(java.lang.reflect.Modifier.isFinal(type.getDeclaredField("held").modifiers))
        }
    }

    /** The variable of a method that is called is its own, and not the one of the same name where it is called. */
    @Test
    fun variableOfAnotherMethodIsReturned() {
        val number = TypeDef.TypeVariable("T", listOf(TypeDef.of(Number::class.java)))
        val local = VariableDef.Local("local", TypeDef.OBJECT)
        val first = MethodDef.builder("first").addModifiers(Modifier.PUBLIC).returns(TypeDef.OBJECT).addParameter("value", TypeDef.OBJECT)
            .build { _, (value) -> StatementDef.multi(local.defineAndAssign(value.cast(TypeDef.TypeVariable("T"))), local.returning()) }
        val run = MethodDef.builder("run").addModifiers(Modifier.PUBLIC).addTypeVariable(number).returns(TypeDef.STRING).addParameter("value", number)
            .build { self, (value) -> MARKED.invokeStatic("take", OBJECTS, TypeDef.STRING, self.invoke(first, value)).returning() }
        val definition = ClassDef.builder("test.Variables").addModifiers(Modifier.PUBLIC).addTypeVariable(TypeDef.TypeVariable("T"))
            .addMethod(run).addMethod(first).build()
        assertEquals("taken 5", invokeRun(definition, 5))
        assertTrue("fun first(`value`: Any): Any? {" in render(definition))
    }

    /** The bound of a variable names one of the definition that declares it, and not one of the same name of the method. */
    @Test
    fun variableIsBoundByAnotherOfItsName() {
        val first = TypeDef.TypeVariable("T")
        val second = TypeDef.TypeVariable("U", listOf(first))
        val variable = TypeDef.TypeVariable("T", listOf(second))
        for (value in listOf("ab", null)) {
            assertEquals(value, invokeRun(ClassDef.builder("test.Variables").addModifiers(Modifier.PUBLIC).addTypeVariable(first).addTypeVariable(second)
                .addMethod(MethodDef.builder("run").addModifiers(Modifier.PUBLIC).addTypeVariable(variable).returns(TypeDef.OBJECT).addParameter("value", variable)
                    .build { _, (parameter) -> parameter.returning() }).build(), value))
        }
    }

    /** What a condition tells is not null is returned and held as the type the model gives it, and can be null again once it is assigned. */
    @Test
    fun checkedVariableIsNotNull() {
        val variable = TypeDef.TypeVariable("T")
        val other = constant("none")
        val failure = ClassTypeDef.of(IllegalStateException::class.java).instantiate()
        val checks = listOf<(ExpressionDef) -> StatementDef>(
            { StatementDef.multi(it.isNull.doIf(other.returning()), it.returning()) },
            { StatementDef.multi(it.isNonNull.doIf(it.returning()), other.returning()) },
            { it.isNull.doIfElse(other.returning(), it.returning()) },
            { StatementDef.multi(it.isNull.doIf(failure.doThrow()), it.returning()) },
            { ExpressionDef.IfElse(it.isNull, other, it, TypeDef.OBJECT).returning() },
            { switched(ExpressionDef.SwitchYieldCase(TypeDef.OBJECT, StatementDef.multi(it.isNull.doIf(other.returning()), it.returning())), TypeDef.OBJECT).returning() },
            { value -> VariableDef.Local("local", TypeDef.OBJECT).let { StatementDef.multi(value.isNull.doIf(other.returning()), it.defineAndAssign(value), it.returning()) } }
        )
        for (check in checks) {
            val definition = generic(variable, true, TypeDef.OBJECT) { _, value -> check(value) }
            assertTrue(render(definition).contains(Regex("fun <T> run\\(`value`: T\\): Any \\{")), render(definition))
            assertFalse(render(definition).contains("!!"), render(definition))
            assertEquals("ab", invokeRun(definition, "ab"))
            assertTrue(outcomeOf { invokeRun(definition, null) } in listOf("none", IllegalStateException::class.java))
        }
        val assigned = generic(variable, true, TypeDef.OBJECT) { _, value -> VariableDef.Local("local", variable).let {
            StatementDef.multi(it.defineAndAssign(value), it.isNull.doIf(other.returning()), it.assign(nullValue().cast(variable)), it.returning())
        } }
        assertEquals(null, invokeRun(assigned, "ab"))
        val held = FieldDef.builder("held", TypeDef.OBJECT).addModifiers(Modifier.PUBLIC, Modifier.FINAL).build()
        val holder = ClassDef.builder("test.Holder").addModifiers(Modifier.PUBLIC).addTypeVariable(variable).addField(held)
            .addMethod(MethodDef.constructor().addModifiers(Modifier.PUBLIC).addParameter("value", variable)
                .build { self, (value) -> StatementDef.multi(value.isNull.doIf(failure.doThrow()), self.field(held).assign(value)) }).build()
        assertTrue(render(holder).contains(Regex("held: Any\\b(?!\\?)")), render(holder))
        compile(holder).close()
    }

    /** A value of a variable that a conditional casts to its type, or unboxes, is not null there: the result of the method stays so too. */
    @Test
    fun variableIsCastToTheTypeOfAConditional() {
        val one = constant(1).compare(OpType.EQUAL_TO, constant(1))
        for ((type, returns, other) in listOf(Triple(TypeDef.STRING, TypeDef.STRING, constant("other")), Triple(TypeDef.STRING, TypeDef.OBJECT, constant("other")),
            Triple(TypeDef.Primitive.INT, TypeDef.OBJECT, constant(5)))) {
            for (compose in listOf<(ExpressionDef) -> ExpressionDef>({ ExpressionDef.IfElse(one, it, other, type) },
                { constant(1).asExpressionSwitch(type, mapOf(constant(1) to it), other) })) {
                val definition = generic(TypeDef.TypeVariable("T"), true, returns) { _, value -> compose(value).returning() }
                val value: Any = if (type == TypeDef.STRING) "ab" else 7
                assertEquals(value, invokeRun(definition, value))
                assertTrue(Regex("fun <T> run\\(`value`: T\\): \\w+ ").containsMatchIn(render(definition)), render(definition))
            }
        }
    }

    /** The null of a variable passes through locals, conditionals and casts to an Object, wherever the value they compose is held. */
    @Test
    fun nullOfAVariableIsPassedOn() {
        val variable = TypeDef.TypeVariable("T")
        val first = VariableDef.Local("first", TypeDef.OBJECT)
        val second = VariableDef.Local("second", TypeDef.OBJECT)
        val third = VariableDef.Local("third", TypeDef.OBJECT)
        val objects = TypeDef.parameterized(Supplier::class.java, TypeDef.OBJECT)
        val conditional = { value: ExpressionDef -> ExpressionDef.IfElse(constant(1).compare(OpType.EQUAL_TO, constant(1)), value, constant("other"), TypeDef.OBJECT) }
        // The statements before the value
        val sources = listOf<(ExpressionDef) -> Pair<List<StatementDef>, ExpressionDef>>(
            { listOf<StatementDef>() to it },
            { listOf(first.defineAndAssign(it), second.defineAndAssign(first)) to second },
            { listOf(first.defineAndAssign(constant("z")), second.defineAndAssign(constant("z")), first.assign(it), second.assign(first)) to second }
        )
        val composed = listOf<(ExpressionDef) -> ExpressionDef>(
            { it }, { it.cast(TypeDef.OBJECT) }, { conditional(it).cast(TypeDef.OBJECT) }, { conditional(it.cast(TypeDef.OBJECT)) }, { switched(conditional(it), TypeDef.OBJECT).cast(TypeDef.OBJECT) }
        )
        val uses = listOf<(VariableDef.This, ExpressionDef) -> StatementDef>(
            { _, value -> value.returning() },
            { _, value -> StatementDef.multi(third.defineAndAssign(value), third.returning()) },
            { self, value -> StatementDef.multi(self.field("held", TypeDef.OBJECT).assign(value), self.field("held", TypeDef.OBJECT).returning()) },
            // A lambda assigns the field
            { self, value -> StatementDef.multi(objects.lambda.implement { _, _ -> StatementDef.multi(third.defineAndAssign(value), self.field("held", TypeDef.OBJECT).assign(third), third.returning()) }
                .invoke("get", TypeDef.OBJECT.makeNullable()), self.field("held", TypeDef.OBJECT).returning()) }
        )
        for (source in sources) for (compose in composed) for (use in uses) {
            val definition = generic(variable, true, TypeDef.OBJECT) { self, value -> source(value).let { (before, held) -> StatementDef.multi(before + use(self, compose(held))) } }
            assertEquals(listOf("ab", null), runOfEach(definition), render(definition))
        }
    }

    /** A lambda of an interface that declares that its result can be null gives the null of a local it captures. */
    @Test
    fun nullOfACapturedLocalIsGiven() {
        val giver = InterfaceDef.builder("test.Giver").addModifiers(Modifier.PUBLIC)
            .addMethod(MethodDef.builder("give").addModifiers(Modifier.PUBLIC, Modifier.ABSTRACT).returns(TypeDef.STRING.makeNullable()).build()).build()
        val local = VariableDef.Local("local", TypeDef.STRING)
        val bodies = listOf(local.returning(), StatementDef.multi(local.isNull.doIf(local.returning()), local.returning()))
        for (body in bodies) {
            val definition = ClassDef.builder("test.Captured").addModifiers(Modifier.PUBLIC).addMethod(MethodDef.builder("run").addModifiers(Modifier.PUBLIC).returns(giver.asTypeDef())
                .build { _, _ -> StatementDef.multi(local.defineAndAssign(ExpressionDef.nullValue()), giver.asTypeDef().lambda.implement { _, _ -> body }.returning()) }).build()
            compile(definition, giver).use { loader ->
                val cls = loader.loadClass(definition.name)
                val given = cls.getMethod("run").invoke(cls.getConstructor().newInstance())
                assertEquals(null, loader.loadClass("test.Giver").getMethod("give").invoke(given))
            }
        }
    }

    /** A case that yields a value of a variable before its end gives null, as one that yields it at its end does. */
    @Test
    fun nullOfAVariableIsYieldedEarly() {
        val variable = TypeDef.TypeVariable("T")
        val yielded = listOf<(ExpressionDef) -> StatementDef>(
            { StatementDef.multi(it.isNull.doIf(it.returning()), it.returning()) },
            { StatementDef.multi(it.isNull.doIf(it.cast(TypeDef.OBJECT).returning()), it.returning()) },
            { StatementDef.multi(it.isNull.doIf(it.returning()), constant("other").returning()) },
            { StatementDef.multi(it.isNull.doIf(ExpressionDef.IfElse(it.isNull, it, constant("other"), TypeDef.OBJECT).returning()), constant("other").returning()) }
        )
        for (early in yielded) {
            val uses = listOf<(VariableDef.This, ExpressionDef) -> StatementDef>(
                { _, value -> value.returning() },
                { _, value -> VariableDef.Local("local", TypeDef.OBJECT).let { StatementDef.multi(it.defineAndAssign(value), it.returning()) } },
                { self, value -> StatementDef.multi(self.field("held", TypeDef.OBJECT).assign(value), self.field("held", TypeDef.OBJECT).returning()) }
            )
            for (use in uses) for (ofMethod in listOf(true, false)) {
                val definition = generic(variable, ofMethod, TypeDef.OBJECT) { self, value -> use(self, switched(ExpressionDef.SwitchYieldCase(TypeDef.OBJECT, early(value)), TypeDef.OBJECT)) }
                assertEquals(null, invokeRun(definition, null), render(definition))
            }
            val take = MethodDef.builder("isNone").addModifiers(Modifier.PUBLIC).returns(TypeDef.Primitive.BOOLEAN).addParameter("value", TypeDef.OBJECT.makeNullable()).build { _, (value) -> value.isNull.returning() }
            val passed = ClassDef.builder("test.Passed").addModifiers(Modifier.PUBLIC).addTypeVariable(variable).addMethod(take)
                .addMethod(MethodDef.builder("run").addModifiers(Modifier.PUBLIC).returns(TypeDef.Primitive.BOOLEAN).addParameter("value", variable)
                    .build { self, (value) -> self.invoke(take, switched(ExpressionDef.SwitchYieldCase(TypeDef.OBJECT, StatementDef.multi(value.isNull.doIf(value.returning()), value.returning())), TypeDef.OBJECT)).returning() }).build()
            assertEquals(true, invokeRun(passed, null), render(passed))
        }
    }

    /** A variable whose bound is nullable takes null, as one without a bound does. */
    @Test
    fun nullIsPassedToAVariableOfANullableBound() {
        for (bounds in listOf(listOf(), listOf(TypeDef.OBJECT.makeNullable()), listOf(TypeDef.STRING.makeNullable()))) {
            val variable = TypeDef.TypeVariable("V", bounds)
            val take = MethodDef.builder("isNone").addModifiers(Modifier.PUBLIC).addTypeVariable(variable).returns(TypeDef.Primitive.BOOLEAN).addParameter("value", variable)
                .build { _, (value) -> value.isNull.returning() }
            val definition = ClassDef.builder("test.Nulls").addModifiers(Modifier.PUBLIC).addMethod(take).addMethod(MethodDef.builder("run").addModifiers(Modifier.PUBLIC)
                .returns(TypeDef.Primitive.BOOLEAN).addParameter("value", NULLABLE_STRING).build { self, (value) -> self.invoke(take, value).returning() }).build()
            assertEquals(listOf(false, true), runOfEach(definition), "$bounds")
        }
        // Cast to the variable of the invoked method, which is written as its bound
        for (bound in listOf(TypeDef.OBJECT.makeNullable(), NULLABLE_STRING)) {
            val variable = TypeDef.TypeVariable("V", listOf(bound))
            val same = MethodDef.builder("same").addModifiers(Modifier.PUBLIC).addTypeVariable(variable).returns(variable).addParameter("value", variable).build { _, (value) -> value.returning() }
            for (compose in listOf<(ExpressionDef) -> ExpressionDef>({ it }, { ExpressionDef.IfElse(it.isNull, it, it, it.type()) })) {
                val definition = ClassDef.builder("test.Nulls").addModifiers(Modifier.PUBLIC).addMethod(same).addMethod(MethodDef.builder("run").addModifiers(Modifier.PUBLIC)
                    .returns(TypeDef.STRING).addParameter("value", NULLABLE_STRING)
                    .build { self, (value) -> ExpressionDef.StringConcatenation(constant("a"), self.invoke("same", listOf(variable), TypeDef.STRING, listOf(compose(value)))).returning() }).build()
                assertEquals(listOf("aab", "anull"), runOfEach(definition), render(definition))
            }
        }
    }

    /** A lambda gives null, where the interface takes it. */
    @Test
    fun lambdaGivesNull() {
        val variable = TypeDef.TypeVariable("T")
        val local = VariableDef.Local("local", TypeDef.OBJECT)
        val copy = VariableDef.Local("copy", TypeDef.OBJECT)
        val other = VariableDef.Local("other", TypeDef.OBJECT)
        val objects = TypeDef.parameterized(Supplier::class.java, TypeDef.OBJECT)
        val giver = InterfaceDef.builder("test.Giver").addModifiers(Modifier.PUBLIC)
            .addMethod(MethodDef.builder("give").addModifiers(Modifier.PUBLIC, Modifier.ABSTRACT).returns(TypeDef.OBJECT).build()).build()
        val bodies = listOf<(ClassTypeDef, ExpressionDef) -> StatementDef>(
            { type, value -> type.lambda.implement { _, _ -> value.returning() }.returning() },
            // Of a local that holds the value
            { type, value -> StatementDef.multi(local.defineAndAssign(value), type.lambda.implement { _, _ -> local.returning() }.returning()) },
            // Of statements
            { type, value -> type.lambda.implement { _, _ -> StatementDef.multi(value.isNull.doIf(value.returning()), value.returning()) }.returning() },
            { type, value -> type.lambda.implement { _, _ -> StatementDef.multi(local.defineAndAssign(value), local.returning()) }.returning() },
            // Of a local that holds one it captures
            { type, value -> StatementDef.multi(local.defineAndAssign(value), type.lambda.implement { _, _ -> StatementDef.multi(copy.defineAndAssign(local), copy.returning()) }.returning()) },
            // The literal, alone and in a conditional
            { type, value -> type.lambda.implement { _, _ -> StatementDef.multi(value.isNull.doIf(ExpressionDef.nullValue().returning()), value.returning()) }.returning() },
            { type, value -> type.lambda.implement { _, _ -> ExpressionDef.IfElse(value.isNull, ExpressionDef.nullValue(), value, TypeDef.OBJECT).returning() }.returning() }
        )
        val nested = generic(variable, true, TypeDef.OBJECT.makeNullable()) { _, value -> StatementDef.multi(local.defineAndAssign(value), objects.lambda.implement { _, _ ->
            StatementDef.multi(copy.defineAndAssign(local), objects.lambda.implement { _, _ -> StatementDef.multi(other.defineAndAssign(copy), other.returning()) }.invoke("get", TypeDef.OBJECT.makeNullable()).returning())
        }.invoke("get", TypeDef.OBJECT.makeNullable()).returning()) }
        assertEquals(listOf("ab", null), runOfEach(nested))
        val taking = listOf(objects, ClassTypeDef.of(JavaResults.Giver::class.java))
        for (type in taking + listOf(ClassTypeDef.of(JavaResults.Marked.Giver::class.java), giver.asTypeDef())) {
            for (body in bodies) {
                val definition = generic(variable, true, type) { _, value -> body(type, value) }
                compile(definition, giver).use { loader ->
                    val cls = loader.loadClass(definition.name)
                    for (value in listOf("ab", null)) {
                        val given = cls.getMethod("run", Any::class.java).invoke(cls.getConstructor().newInstance(), value)
                        val method = given.javaClass.interfaces[0].methods.first { it.name == "get" || it.name == "give" }
                        assertEquals(value ?: if (type in taking) null else FAILED, outcomeOf { method.invoke(given) }, "$type")
                    }
                }
            }
        }
    }

    /** A lambda gives null where its interface extends one that takes it: one that is given a nullable type, and one of Java. */
    @Test
    fun lambdaGivesNullToAnInterfaceOfANullableType() {
        val taking = listOf(NullableGiver::class.java, InheritedGiver::class.java, JavaGiver::class.java, JavaResults.TextGiver::class.java, JavaResults.Marked.NullableGiver::class.java,
            JavaResults.InheritedNullableGiver::class.java, InheritedOptionalGiver::class.java, JavaResults.Marked.PlatformGiver::class.java)
        val refusing = listOf(TextGiver::class.java, JavaResults.Marked.TextGiver::class.java, JavaResults.AnnotatedGiver::class.java, JavaResults.InheritedTextGiver::class.java, InheritedNonNullGiver::class.java)
        for (type in (taking + refusing).map { ClassTypeDef.of(it) }) {
            for (result in listOf<(ExpressionDef) -> ExpressionDef>({ it }, { ExpressionDef.IfElse(it.isNull, nullValue(), it, NULLABLE_STRING) })) {
                val definition = ClassDef.builder("test.Given").addModifiers(Modifier.PUBLIC).addMethod(MethodDef.builder("run").addModifiers(Modifier.PUBLIC).returns(type)
                    .addParameter("value", NULLABLE_STRING).build { _, (value) -> type.lambda.implement { _, _ -> result(value).returning() }.returning() }).build()
                assertEquals(listOf("ab", if (taking.any { it.name == type.name }) null else FAILED), givenOfEach(definition), render(definition))
            }
        }
    }

    /** An interface that passes its own variable on gives what the lambda's type does for that one, and a raw one what the lambda gives. */
    @Test
    fun lambdaGivesNullToAnInterfaceOfAnotherVariable() {
        val variable = TypeDef.TypeVariable("X")
        for (giver in listOf(RenamedGiver::class.java, JavaResults.Marked.RenamedGiver::class.java, JavaResults.Marked.PassedGiver::class.java, JavaResults.RenamedGiver::class.java)) {
            val ofText = if (giver == JavaResults.RenamedGiver::class.java) null else FAILED
            for ((argument, type, expected) in listOf(Triple(NULLABLE_STRING, NULLABLE_STRING, null), Triple(variable, variable, null), Triple(null, NULLABLE_STRING, null), Triple(TypeDef.STRING, NULLABLE_STRING, ofText))) {
                val lambdaType = ClassTypeDef.of(giver).let { if (argument == null) it else TypeDef.parameterized(it, argument) }
                val definition = givenBy(lambdaType, type) { it }
                assertEquals(listOf("ab", expected), givenOfEach(definition), render(definition))
            }
        }
    }

    /** Kotlin infers no nullable type for the variable of a raw interface whose bound is not nullable. */
    @Test
    fun lambdaGivesNoNullToARawInterfaceOfABoundedVariable() {
        val givers = mapOf(BoundedGiver::class.java to FAILED, NestedGiver::class.java to null, JavaResults.BoundedGiver::class.java to FAILED, JavaResults.Marked.BoundedGiver::class.java to FAILED,
            JavaResults.Marked.NestedGiver::class.java to null, JavaResults.Marked.QualifiedGiver::class.java to FAILED, JavaResults.Marked.IntersectionGiver::class.java to FAILED,
            JavaResults.Marked.NullableIntersectionGiver::class.java to null)
        for ((giver, expected) in givers) {
            val definition = givenBy(ClassTypeDef.of(giver), NULLABLE_STRING) { it }
            assertEquals(listOf("ab", expected), givenOfEach(definition), render(definition))
        }
    }

    /** An interface that gives no null of its variable takes none of a variable that can be null. */
    @Test
    fun lambdaGivesNoNullOfAVariable() {
        val variable = TypeDef.TypeVariable("X")
        for (giver in listOf(NonNullGiver::class.java, JavaResults.Marked.NonNullGiver::class.java)) {
            val values = listOf<(ExpressionDef) -> ExpressionDef>({ it }, { ExpressionDef.IfElse(it.isNull, nullValue(), it, variable) }, { ExpressionDef.IfElse(it.isNull, nullValue(), it, TypeDef.OBJECT) }, { it.cast(TypeDef.OBJECT) })
            for (value in values) {
                val definition = givenBy(TypeDef.parameterized(ClassTypeDef.of(giver), variable), variable, value)
                assertEquals(listOf("ab", FAILED), givenOfEach(definition), render(definition))
            }
            val constant = givenBy(TypeDef.parameterized(ClassTypeDef.of(giver), variable), variable) { Constant(variable, "constant") }
            assertEquals(listOf("constant", "constant"), givenOfEach(constant), render(constant))
            // Nor does it take one of the nullable type that the variable stands for
            val type = TypeDef.parameterized(ClassTypeDef.of(giver), NULLABLE_STRING)
            val bodies = listOf<(ExpressionDef) -> StatementDef>({ it.returning() }, { ExpressionDef.IfElse(it.isNull, nullValue(), it, NULLABLE_STRING).returning() },
                { it.cast(TypeDef.OBJECT).cast(NULLABLE_STRING).returning() }, { StatementDef.multi(it.isNull.doIf(nullValue().returning()), it.returning()) },
                { value -> value.newLocal("local") { local -> StatementDef.multi(local.isNull.doIf(local.returning()), local.returning()) } })
            // Of its type, and of one that is cast to it
            for (given in listOf(NULLABLE_STRING, TypeDef.OBJECT.makeNullable())) {
                for (body in bodies) {
                    val definition = ClassDef.builder("test.Given").addModifiers(Modifier.PUBLIC).addMethod(MethodDef.builder("run").addModifiers(Modifier.PUBLIC).returns(type).addParameter("value", given)
                        .build { _, (value) -> type.lambda.implement { _, _ -> body(value) }.returning() }).build()
                    assertEquals(listOf("ab", FAILED), givenOfEach(definition), render(definition))
                }
            }
        }
    }

    /** The nullable type of a variable of a generated interface is written as the variable, which takes no null for a text. */
    @Test
    fun lambdaGivesNoNullToAGeneratedInterfaceOfAText() {
        val variable = TypeDef.TypeVariable("T")
        val giver = InterfaceDef.builder("Giver").addModifiers(Modifier.PUBLIC).addTypeVariable(variable)
            .addMethod(MethodDef.builder("give").addModifiers(Modifier.PUBLIC, Modifier.ABSTRACT).returns(variable.makeNullable()).build()).build()
        for ((argument, expected) in listOf(TypeDef.STRING to FAILED, NULLABLE_STRING to null)) {
            for (type in listOf(NULLABLE_STRING, TypeDef.OBJECT)) {
                val lambdaType = TypeDef.parameterized(ClassTypeDef.of(giver), argument)
                val definition = ClassDef.builder("test.Given").addModifiers(Modifier.PUBLIC).addInnerType(giver).addMethod(MethodDef.builder("run").addModifiers(Modifier.PUBLIC).returns(TypeDef.OBJECT)
                    .addParameter("value", NULLABLE_STRING).build { _, (value) -> lambdaType.lambda.implement { _, _ -> ExpressionDef.IfElse(value.isNull, nullValue(), value, type).returning() }.returning() }).build()
                assertEquals(listOf("ab", expected), givenOfEach(definition), render(definition))
            }
        }
    }

    /** A raw generated interface takes null for a variable that can be null, whatever an overload with no statements says. */
    @Test
    fun lambdaGivesNullToARawGeneratedInterface() {
        for ((bound, expected) in listOf(null to null, NULLABLE_STRING to null, TypeDef.STRING to FAILED)) {
            val variable = TypeDef.TypeVariable("V", listOfNotNull(bound))
            val giver = InterfaceDef.builder("test.Giver").addModifiers(Modifier.PUBLIC).addTypeVariable(variable)
                .addMethod(MethodDef.builder("give").addModifiers(Modifier.PUBLIC, Modifier.DEFAULT).addParameter("number", TypeDef.Primitive.INT).returns(TypeDef.VOID).build())
                .addMethod(MethodDef.builder("give").addModifiers(Modifier.PUBLIC, Modifier.ABSTRACT).addParameter("text", TypeDef.STRING).returns(variable).build()).build()
            val type = ClassTypeDef.of(giver)
            for (result in listOf(nullValue(), Constant(variable, null))) {
                val definition = ClassDef.builder("test.Given").addModifiers(Modifier.PUBLIC)
                    .addMethod(MethodDef.builder("run").addModifiers(Modifier.PUBLIC).returns(type).build { _, _ -> type.lambda.implement { _, _ -> result.returning() }.returning() }).build()
                compile(definition, giver).use { loader ->
                    val given = loader.loadClass(definition.name).let { it.getMethod("run").invoke(it.getConstructor().newInstance()) }
                    assertEquals(expected, outcomeOf { loader.loadClass(giver.name).getMethod("give", String::class.java).invoke(given, "text") }, render(definition))
                }
            }
        }
    }

    /** An interface says so too where its class loader does not give its file, also where another annotation has a constant that is not there any more. */
    @Test
    fun lambdaGivesNullToAnInterfaceWithoutAFile() {
        for ((type, expected) in mapOf(JavaResults.Marked.NullableGiver::class.java to null, JavaResults.Marked.AnnotatedNullableGiver::class.java to null, JavaResults.MaybeGiver::class.java to null,
            JavaResults.NonnullGiver::class.java to FAILED, JavaResults.Marked.LabelledGiver::class.java to null)) {
            val source = sourceWithoutFile(type, "of")
            compileAndLoad(source).use { loader ->
                val cls = loader.loadClass("test.Given")
                val given = cls.getMethod("run", String::class.java).invoke(cls.getConstructor().newInstance(), null)
                assertEquals(expected, outcomeOf { type.getMethod("give").invoke(given) }, source)
            }
        }
    }

    /** The null of a variable is refused by a lambda of another type. */
    @Test
    fun lambdaOfAnotherTypeGivesNoNull() {
        val variable = TypeDef.TypeVariable("T")
        val type = TypeDef.parameterized(VariableGiver::class.java, TypeDef.STRING)
        val definition = generic(variable, true, type) { _, value ->
            type.lambda.implement { _, _ -> ExpressionDef.IfElse(value.isNull, nullValue(), value, variable).returning() }.returning()
        }
        compile(definition).use { loader ->
            val cls = loader.loadClass(definition.name)
            for (value in listOf("ab", null)) {
                val given = cls.getMethod("run", Any::class.java).invoke(cls.getConstructor().newInstance(), value)
                assertEquals(value ?: FAILED, outcomeOf { VariableGiver::class.java.getMethod("give").invoke(given) }, render(definition))
            }
        }
    }

    /** The type an interface sets a variable of its parameter to says nothing of its result. */
    @Test
    fun lambdaGivesNoNullToAnInterfaceThatSetsItsParameter() {
        val type = ClassTypeDef.of(JavaResults.Marked.TextMapper::class.java)
        val definition = generic(TypeDef.TypeVariable("T"), true, type) { _, value -> type.lambda.implement { _, _ -> value.returning() }.returning() }
        compile(definition).use { loader ->
            val cls = loader.loadClass(definition.name)
            for (value in listOf("ab", null)) {
                val mapper = cls.getMethod("run", Any::class.java).invoke(cls.getConstructor().newInstance(), value)
                val map = JavaResults.Marked.TextMapper::class.java.getMethod("map", Any::class.java)
                assertEquals(value ?: FAILED, outcomeOf { map.invoke(mapper, "text") }, render(definition))
            }
        }
    }

    /** So does its initializer. */
    @Test
    fun initializerIsAValueOfAVariable() {
        val variable = TypeDef.TypeVariable("T")
        val source = MethodDef.builder("source").addModifiers(Modifier.PUBLIC).returns(variable).build { _, _ -> nullValue().cast(variable).returning() }
        val given = VariableDef.This().invoke(source)
        for (value in listOf(given, given.cast(TypeDef.OBJECT), ExpressionDef.IfElse(given.isNull, given, constant("other"), TypeDef.OBJECT))) {
            val held = FieldDef.builder("held", TypeDef.OBJECT).addModifiers(Modifier.PUBLIC).initializer(value).build()
            val definition = ClassDef.builder("test.Initialized").addModifiers(Modifier.PUBLIC).addTypeVariable(variable).addMethod(source).addField(held)
                .addMethod(MethodDef.builder("run").addModifiers(Modifier.PUBLIC).returns(TypeDef.OBJECT.makeNullable()).build { self, _ -> self.field(held).returning() }).build()
            assertEquals(null, invokeRun(definition), render(definition))
        }
    }

    /** A lambda in the initializer of a field gives another field the null of a variable. */
    @Test
    fun lambdaOfAnInitializerHoldsAValue() {
        val variable = TypeDef.TypeVariable("T")
        val consumer = TypeDef.parameterized(Consumer::class.java, variable)
        val held = FieldDef.builder("held", TypeDef.OBJECT).addModifiers(Modifier.PUBLIC).initializer(constant("first")).build()
        val setter = FieldDef.builder("setter", consumer).addModifiers(Modifier.PUBLIC)
            .initializer(consumer.lambda.implement { _, (given) -> VariableDef.This().field(held).assign(given) }).build()
        val definition = ClassDef.builder("test.Setting").addModifiers(Modifier.PUBLIC).addTypeVariable(variable).addField(held).addField(setter)
            .addMethod(MethodDef.builder("run").addModifiers(Modifier.PUBLIC).returns(TypeDef.OBJECT.makeNullable()).addParameter("value", variable)
                .build { self, (value) -> StatementDef.multi(self.field(setter).invoke("accept", TypeDef.VOID, value), self.field(held).returning()) }).build()
        assertEquals(listOf("ab", null), runOfEach(definition), render(definition))
    }

    /** A local of a lambda is its own, and not the one of the same name in another. */
    @Test
    fun localOfAnotherLambdaIsNotNull() {
        val objects = TypeDef.parameterized(Supplier::class.java, TypeDef.OBJECT)
        val held = VariableDef.Local("result", TypeDef.OBJECT)
        val text = VariableDef.Local("result", TypeDef.STRING)
        val given = { local: VariableDef.Local, value: ExpressionDef ->
            objects.lambda.implement { _, _ -> StatementDef.multi(local.defineAndAssign(value), local.returning()) }.invoke("get", TypeDef.OBJECT.makeNullable())
        }
        val definition = generic(TypeDef.TypeVariable("T"), true, TypeDef.STRING) { _, value ->
            ExpressionDef.StringConcatenation(given(text, constant("none")), given(held, value)).returning()
        }
        assertEquals(listOf("noneab", "nonenull"), runOfEach(definition))
        val source = render(definition)
        assertTrue("String = \"none\"" in source && "var result:Any? = " in source, source)
    }

    /** The number of a conditional with null is converted to the one a lambda gives, where that takes no null. */
    @Test
    fun numberOfANullableConditionalIsConverted() {
        val type = ClassTypeDef.of(JavaResults.Marked.Numbers::class.java)
        val int = TypeDef.of(Int::class.javaObjectType)
        for (typed in listOf(TypeDef.Primitive.INT, int, TypeDef.of(Long::class.javaObjectType))) {
            val definition = ClassDef.builder("test.Given").addModifiers(Modifier.PUBLIC).addMethod(MethodDef.builder("run").addModifiers(Modifier.PUBLIC).returns(type)
                .addParameter("value", int).build { _, (value) ->
                    type.lambda.implement { _, _ -> ExpressionDef.IfElse(value.isNonNull, value, ExpressionDef.nullValue(), typed).returning() }.returning()
                }).build()
            compile(definition).use { loader ->
                val cls = loader.loadClass(definition.name)
                val given = { value: Int? -> (cls.getMethod("run", Int::class.javaObjectType).invoke(cls.getConstructor().newInstance(), value) as JavaResults.Marked.Numbers).give() }
                assertEquals(5L, given(5))
                assertThrows(FAILED) { given(null) }
            }
        }
    }

    /** A field of another class that holds a value of a variable says nothing about the one of its name. */
    @Test
    fun fieldOfAnotherClassIsHeld() {
        val other = ClassDef.builder("test.Other").addModifiers(Modifier.PUBLIC).addField(FieldDef.builder("NAME", TypeDef.OBJECT).addModifiers(Modifier.PUBLIC).build()).build()
        val variable = TypeDef.TypeVariable("T")
        val name = FieldDef.builder("NAME", TypeDef.STRING).addModifiers(Modifier.PUBLIC, Modifier.STATIC, Modifier.FINAL).initializer(constant("name")).build()
        val definition = ClassDef.builder("test.Named").addModifiers(Modifier.PUBLIC).addField(name)
            .addMethod(MethodDef.builder("run").addModifiers(Modifier.PUBLIC).addTypeVariable(variable).returns(TypeDef.STRING)
                .addParameter("value", variable).addParameter("other", other.asTypeDef())
                .build { _, (value, holder) -> StatementDef.multi(holder.field("NAME", TypeDef.OBJECT).assign(value), ClassTypeDef.of("test.Named").getStaticField("NAME", TypeDef.STRING).returning()) }).build()
        compile(definition, other).use { loader ->
            val (named, holder) = listOf(definition, other).map { loader.loadClass(it.name) }
            assertEquals("name", named.getMethod("run", Any::class.java, holder).invoke(named.getConstructor().newInstance(), "ab", holder.getConstructor().newInstance()))
        }
    }

    /** So does a parameter of a class without a file. */
    @Test
    fun parameterOfAClassWithoutAFileIsDeclaredNotNull() {
        for ((method, expected) in listOf("taken" to true, "takenValue" to FAILED)) {
            val source = sourceWithoutFile(JavaResults.Marked.Taking::class.java, method)
            compileAndLoad(source).use { loader ->
                val cls = loader.loadClass("test.Given")
                assertEquals(expected, outcomeOf { cls.methods.first { it.name == "run" }.invoke(cls.getConstructor().newInstance(), JavaResults.Marked.Taking<String>(), null) }, source)
            }
        }
    }

    /** The method a lambda implements says whether it takes null, and not another one of the name. */
    @Test
    fun lambdaOfAnOverloadedInterfaceGivesNoNull() {
        val type = ClassTypeDef.of(JavaResults.OverloadedConverter::class.java)
        val convert = { value: Any? ->
            val definition = generic(TypeDef.TypeVariable("T"), true, TypeDef.OBJECT) { _, parameter ->
                type.lambda.implement { _, (text) -> StatementDef.multi(text.isNull.doIf(text.returning()), parameter.returning()) }.returning()
            }
            (invokeRun(definition, value) as JavaResults.OverloadedConverter).convert("text")
        }
        assertEquals("ab", convert("ab"))
        assertThrows(FAILED) { convert(null) }
    }

    /** The null of a variable that stands for no null throws where the interface is known to take none, and is given to a Java one. */
    @Test
    fun nullOfABoundedVariableIsGivenByALambda() {
        val given = TypeDef.TypeVariable("V")
        val giver = InterfaceDef.builder("test.Giver").addModifiers(Modifier.PUBLIC).addTypeVariable(given)
            .addMethod(MethodDef.builder("give").addModifiers(Modifier.PUBLIC, Modifier.ABSTRACT).returns(given).build()).build()
        val none = ExpressionDef.nullValue()
        val bodies = listOf<(ExpressionDef) -> StatementDef>({ none.returning() }, { StatementDef.multi(it.isNull.doIf(it.returning()), none.returning()) },
            { ExpressionDef.IfElse(it.isNull, it, none, it.type()).returning() })
        for (bound in listOf(TypeDef.OBJECT, TypeDef.STRING)) {
            val variable = TypeDef.TypeVariable("T", listOf(bound))
            for ((raw, result) in listOf(ClassTypeDef.of(Supplier::class.java) to null, giver.asTypeDef() to FAILED)) {
                val type = TypeDef.parameterized(raw, variable)
                for (body in bodies) {
                    val definition = generic(variable, true, type) { _, value -> type.lambda.implement { _, _ -> body(value) }.returning() }
                    compile(definition, giver).use { loader ->
                        val lambda = loader.loadClass(definition.name).let { it.getMethod("run", bound.let { type -> if (type == TypeDef.STRING) String::class.java else Any::class.java })
                            .invoke(it.getConstructor().newInstance(), "ab") }
                        assertEquals(result, outcomeOf { lambda.javaClass.interfaces[0].methods.first { it.name == "get" || it.name == "give" }.invoke(lambda) }, "$type")
                    }
                }
            }
        }
    }

    /** A lambda gives null where the result of a generated interface takes it: a box, and one the model says so of. */
    @Test
    fun lambdaOfAGeneratedInterfaceGivesNull() {
        for ((returned, result) in listOf(TypeDef.of(Int::class.javaObjectType) to null, NULLABLE_STRING to null, TypeDef.STRING to FAILED)) {
            val giver = InterfaceDef.builder("test.Giver").addModifiers(Modifier.PUBLIC)
                .addMethod(MethodDef.builder("give").addModifiers(Modifier.PUBLIC, Modifier.ABSTRACT).returns(returned).build()).build()
            for (body in listOf<(ExpressionDef) -> StatementDef>({ it.returning() }, { StatementDef.multi(it.isNull.doIf(it.returning()), it.returning()) })) {
                val definition = ClassDef.builder("test.Nulls").addModifiers(Modifier.PUBLIC).addMethod(MethodDef.builder("run").addModifiers(Modifier.PUBLIC).returns(giver.asTypeDef())
                    .addParameter("value", returned.makeNullable()).build { _, (value) -> giver.asTypeDef().lambda.implement { _, _ -> body(value) }.returning() }).build()
                compile(definition, giver).use { loader ->
                    val lambda = loader.loadClass(definition.name).let { it.methods.first { method -> method.name == "run" }.invoke(it.getConstructor().newInstance(), null) }
                    assertEquals(result, outcomeOf { loader.loadClass(giver.name).getMethod("give").invoke(lambda) }, "$returned")
                }
            }
        }
    }

    /** A conditional that can be null is asserted as a whole where a lambda gives no null. */
    @Test
    fun nullableConditionalIsGivenByALambda() {
        val giver = InterfaceDef.builder("test.Giver").addModifiers(Modifier.PUBLIC)
            .addMethod(MethodDef.builder("give").addModifiers(Modifier.PUBLIC, Modifier.ABSTRACT).returns(TypeDef.STRING).build()).build()
        val type = giver.asTypeDef()
        // The cast is not written
        for (compose in listOf<(ExpressionDef) -> ExpressionDef>({ it }, { it.cast(NULLABLE_STRING) })) {
            val definition = ClassDef.builder("test.Conditional").addModifiers(Modifier.PUBLIC)
                .addMethod(MethodDef.builder("run").addModifiers(Modifier.PUBLIC).returns(type).addParameter("first", NULLABLE_STRING).addParameter("second", NULLABLE_STRING)
                    .build { _, (first, second) -> type.lambda.implement { _, _ -> compose(ExpressionDef.IfElse(second.isNull, first, second, NULLABLE_STRING)).returning() }.returning() })
                .build()
            compile(definition, giver).use { loader ->
                val cls = loader.loadClass(definition.name)
                for ((values, result) in listOf(listOf("a", null) to "a", listOf("a", "b") to "b", listOf(null, null) to FAILED)) {
                    val lambda = cls.getMethod("run", String::class.java, String::class.java).invoke(cls.getConstructor().newInstance(), *values.toTypedArray())
                    assertEquals(result, outcomeOf { loader.loadClass(giver.name).getMethod("give").invoke(lambda) })
                }
            }
        }
    }

    /** A class whose variable has two bounds. */
    class Tasks<E> where E : Number, E : Runnable

    /** A value made of another, which a statement uses. */
    class Shape(private val name: String, val of: (VariableDef.This, ExpressionDef, (ExpressionDef) -> StatementDef) -> StatementDef) {
        override fun toString(): String = name
    }

    /** A use of a value that takes no null, and the result for a text. */
    class Strict(private val name: String, val result: Any, val of: (VariableDef.This, ExpressionDef) -> ExpressionDef) {
        override fun toString(): String = name
    }

    companion object {

        private val FAILED = NullPointerException::class.java
        private val NULLABLE_STRING = TypeDef.STRING.makeNullable()
        private val MARKED = ClassTypeDef.of(JavaResults.Marked::class.java)
        private val OBJECTS = listOf(TypeDef.OBJECT)
        private val TAKE = MethodDef.builder("take").addModifiers(Modifier.PUBLIC).returns(TypeDef.STRING).addParameter("value", TypeDef.OBJECT)
            .build { _, (value) -> valueOf(value, TypeDef.OBJECT).returning() }

        private fun valueOf(value: ExpressionDef, type: TypeDef) = ClassTypeDef.of(String::class.java).invokeStatic("valueOf", listOf(type), TypeDef.STRING, value)

        private fun switched(value: ExpressionDef, type: TypeDef) = constant(1).asExpressionSwitch(type, mapOf(constant(1) to value), value)

        /** A class whose method `run` has a parameter of a type variable that the method or the class declares. */
        /** The results of `run` of a definition that is compiled once, for a text and for null. */
        private fun runOfEach(definition: ClassDef, vararg arguments: Any?): List<Any?> = compile(definition).use { loader ->
            val cls = loader.loadClass(definition.name)
            val run = cls.methods.first { it.name == "run" }
            listOf("ab", null).map { outcomeOf { run.invoke(cls.getConstructor().newInstance(), *arguments, it) } }
        }

        /** A class whose method `run` returns a lambda of the type that gives a value made of the parameter. */
        private fun givenBy(type: ClassTypeDef, parameter: TypeDef, value: (ExpressionDef) -> ExpressionDef): ClassDef =
            ClassDef.builder("test.Given").addModifiers(Modifier.PUBLIC).addMethod(MethodDef.builder("run").addModifiers(Modifier.PUBLIC).addTypeVariable(TypeDef.TypeVariable("X")).returns(type)
                .addParameter("value", parameter).build { _, (given) -> type.lambda.implement { _, _ -> value(given).returning() }.returning() }).build()

        /** What a method of [GivenSource] renders for a type whose class loader does not give its file. */
        private fun sourceWithoutFile(type: Class<*>, method: String): String {
            val classpath = System.getProperty("java.class.path").split(File.pathSeparator).map { File(it).toURI().toURL() }
            return object : URLClassLoader(classpath.toTypedArray(), ClassLoader.getPlatformClassLoader()) {
                val file = "${type.name.replace('.', '/')}.class"

                override fun getResource(name: String): URL? = if (name == file) null else super.getResource(name)

                override fun findClass(name: String): Class<*> {
                    if (name != type.name) return super.findClass(name)
                    val content = type.classLoader.getResourceAsStream(file)!!.use { it.readBytes() }.toString(Charsets.ISO_8859_1)
                    return content.replace("CURRENT", "REMOVED").toByteArray(Charsets.ISO_8859_1).let { defineClass(name, it, 0, it.size) }
                }
            }.use { it.loadClass(GivenSource::class.java.name).getMethod(method, String::class.java).invoke(null, type.name) as String }
        }

        /** What the lambda that the method `run` of a definition returns gives for a text and for null. */
        private fun givenOfEach(definition: ClassDef): List<Any?> = compile(definition).use { loader ->
            val cls = loader.loadClass(definition.name)
            val run = cls.methods.first { it.name == "run" }
            listOf("ab", null).map { value ->
                val given = run.invoke(cls.getConstructor().newInstance(), value)
                outcomeOf { given.javaClass.interfaces[0].getMethod("give").invoke(given) }
            }
        }

        private fun generic(variable: TypeDef.TypeVariable, ofMethod: Boolean, returns: TypeDef, body: (VariableDef.This, ExpressionDef) -> StatementDef): ClassDef {
            val definition = ClassDef.builder("test.Variables").addModifiers(Modifier.PUBLIC)
                .addField(FieldDef.builder("held", TypeDef.OBJECT).addModifiers(Modifier.PUBLIC).build()).addMethod(TAKE)
            val run = MethodDef.builder("run").addModifiers(Modifier.PUBLIC).returns(returns).addParameter("value", variable)
            if (ofMethod) run.addTypeVariable(variable) else definition.addTypeVariable(variable)
            return definition.addMethod(run.build { self, (value) -> body(self, value) }).build()
        }

        @JvmStatic
        fun numbers() = listOf(5, 2.5, 7L)

        @JvmStatic
        fun variables() = listOf(TypeDef.TypeVariable("T"), TypeDef.TypeVariable("T", listOf(TypeDef.OBJECT.makeNullable())),
            TypeDef.TypeVariable("T", OBJECTS), TypeDef.TypeVariable("T", listOf(TypeDef.STRING)))

        @JvmStatic
        fun nullables() = listOf(
            Shape("parameter") { _, value, use -> use(value) },
            Shape("local") { _, value, use -> value.newLocal("local") { use(it) } },
            Shape("field") { self, value, use -> StatementDef.multi(self.field("held", NULLABLE_STRING).assign(value), use(self.field("held", NULLABLE_STRING))) },
            Shape("element") { _, value, use -> use(NULLABLE_STRING.array().instantiate(value).arrayElement(0)) },
            Shape("cast") { _, value, use -> use(value.cast(TypeDef.OBJECT.makeNullable()).cast(NULLABLE_STRING)) },
            Shape("conditional") { _, value, use -> use(ExpressionDef.IfElse(value.isNull, value, value, NULLABLE_STRING)) },
            Shape("switch") { _, value, use -> use(switched(value, NULLABLE_STRING)) }
        )

        @JvmStatic
        fun holders() = listOf(
            Shape("parameter") { _, value, use -> use(value) },
            Shape("cast to Object") { _, value, use -> use(value.cast(TypeDef.OBJECT)) },
            Shape("cast to the variable") { _, value, use -> use(value.cast(TypeDef.OBJECT).cast(value.type())) },
            Shape("local of the variable") { _, value, use -> value.newLocal("local") { use(it) } },
            Shape("local") { _, value, use -> VariableDef.Local("local", TypeDef.OBJECT).let { StatementDef.multi(it.defineAndAssign(value), use(it)) } },
            Shape("assigned local") { _, value, use -> VariableDef.Local("local", TypeDef.OBJECT).let {
                StatementDef.multi(it.defineAndAssign(constant("text")), it.assign(value), use(it))
            } },
            Shape("field") { self, value, use -> self.field("held", TypeDef.OBJECT).let { StatementDef.multi(it.assign(value), use(it)) } },
            Shape("conditional") { _, value, use -> use(ExpressionDef.IfElse(constant("text").isNonNull, value, constant(5), TypeDef.OBJECT)) },
            Shape("conditional of the variable") { _, value, use -> use(ExpressionDef.IfElse(constant("text").isNonNull, value, value, value.type())) },
            Shape("switch") { _, value, use -> use(switched(value, TypeDef.OBJECT)) }
        )

        @JvmStatic
        fun strict() = listOf(
            Strict("element of an array", "ab") { _, value -> TypeDef.OBJECT.array().instantiate(value).arrayElement(0) },
            Strict("argument of a generated method", "ab") { self, value -> self.invoke(TAKE, value) },
            Strict("argument of a null-marked method", "taken ${"ab".hashCode()}") { _, value -> MARKED.invokeStatic("take", OBJECTS, TypeDef.STRING, value) },
            Strict("class", String::class.java) { _, value -> value.invokeGetClass() },
            Strict("class of a conditional", String::class.java) { _, value -> ExpressionDef.IfElse(value.isNull, value, value, value.type()).invokeGetClass() }
        )
    }
}

/** Gives what its variable says. */
fun interface VariableGiver<T> {
    fun give(): T
}

/** Gives a text or null. */
fun interface NullableGiver : VariableGiver<String?>

/** So does one that extends it. */
fun interface InheritedGiver : NullableGiver

/** Gives what an interface of Java does. */
fun interface JavaGiver : JavaResults.Giver

/** Gives a text that is not null. */
fun interface TextGiver : VariableGiver<String>

/** Gives what its own variable says. */
fun interface RenamedGiver<R> : VariableGiver<R>

/** Gives what its own variable says, which is not null. */
fun interface BoundedGiver<R : Any> : VariableGiver<R>

/** Gives what a variable says that the one of another bounds. */
fun interface NestedGiver<R, Q : R> : VariableGiver<Q>

/** Gives no null, whatever its variable says. */
fun interface NonNullGiver<T> : VariableGiver<T & Any>

/** Gives a text that is not null, as the one between says. */
fun interface InheritedNonNullGiver : NonNullGiver<String?>

/** Gives null too, whatever its variable says. */
interface OptionalGiver<T> : VariableGiver<T?>

/** Gives a text or null, as the one between says. */
fun interface InheritedOptionalGiver : OptionalGiver<String>

/** Takes what its variable says, and what is not null. */
class Taking<T> {
    fun take(value: T): Boolean = value == null

    fun takeValue(value: T & Any): Boolean = value == "null"
}

/** Renders a class that gives its parameter to a lambda or passes it on, in the class loader of the test. */
object GivenSource {
    @JvmStatic
    fun taken(name: String): String = passed(name, "take")

    @JvmStatic
    fun takenValue(name: String): String = passed(name, "takeValue")

    private fun passed(name: String, method: String): String {
        val nullable = TypeDef.STRING.makeNullable()
        val type = TypeDef.parameterized(ClassTypeDef.of(Class.forName(name)), nullable)
        return render(ClassDef.builder("test.Given").addModifiers(Modifier.PUBLIC).addMethod(MethodDef.builder("run").addModifiers(Modifier.PUBLIC).returns(TypeDef.Primitive.BOOLEAN)
            .addParameter("receiver", type).addParameter("value", nullable)
            .build { _, (receiver, value) -> receiver.invoke(method, listOf<TypeDef>(TypeDef.OBJECT), TypeDef.Primitive.BOOLEAN, listOf(value)).returning() }).build())
    }

    @JvmStatic
    fun of(name: String): String {
        val type = ClassTypeDef.of(Class.forName(name))
        return render(ClassDef.builder("test.Given").addModifiers(Modifier.PUBLIC).addMethod(MethodDef.builder("run").addModifiers(Modifier.PUBLIC).returns(type)
            .addParameter("value", TypeDef.STRING.makeNullable()).build { _, (value) -> type.lambda.implement { _, _ -> value.returning() }.returning() }).build())
    }
}
