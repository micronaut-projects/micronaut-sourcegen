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
import io.micronaut.sourcegen.KotlinCompileAssertions.writeBody
import io.micronaut.sourcegen.model.ClassDef
import io.micronaut.sourcegen.model.ClassTypeDef
import io.micronaut.sourcegen.model.ExpressionDef
import io.micronaut.sourcegen.model.ExpressionDef.constant
import io.micronaut.sourcegen.model.ExpressionDef.nullValue
import io.micronaut.sourcegen.model.MethodDef
import io.micronaut.sourcegen.model.StatementDef
import io.micronaut.sourcegen.model.TypeDef
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTimeoutPreemptively
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import java.time.Duration
import java.util.Collections
import java.util.Objects
import java.util.Optional
import java.util.function.IntSupplier
import javax.lang.model.element.Modifier

/**
 * Values of several types that can be null: the null reaches the method that takes it, and the call of a method on it
 * fails when the JVM does, after its arguments are evaluated. Every program is compiled and run.
 */
class NullResultTest {

    /** The null of a parameter, of a type of its own among the results, is passed to a method that takes null. */
    @ParameterizedTest(name = "{0}")
    @MethodSource("values")
    fun nullIsPassedToAMethodThatTakesIt(value: Value) {
        for ((name, call) in callsThatTakeNull()) {
            for ((integer, expected) in mapOf(5 to false, null to true)) {
                assertEquals(expected, run("Taken", integer) { flag, box -> call(value.of(flag, box)) }, "$name $integer")
            }
        }
    }

    /** A method of a generated class takes null where its parameter is nullable, and none where it is not. */
    @ParameterizedTest(name = "{0}")
    @MethodSource("values")
    fun nullIsPassedToAGeneratedMethodThatTakesIt(value: Value) {
        val definition = ClassDef.builder("test.Generated").addModifiers(Modifier.PUBLIC)
        for ((name, type) in listOfNotNull("nullable" to TypeDef.OBJECT.makeNullable(), ("notNull" to TypeDef.OBJECT).takeIf { value.isBox })) {
            definition.addMethod(MethodDef.builder(name).addModifiers(Modifier.PUBLIC).addParameter("value", type).returns(TypeDef.Primitive.BOOLEAN)
                .build { _, (parameter) -> parameter.isNull.returning() })
            definition.addMethod(MethodDef.builder("${name}Run").addModifiers(Modifier.PUBLIC).addParameter("flag", TypeDef.Primitive.BOOLEAN)
                .addParameter("integer", INTEGER).returns(TypeDef.Primitive.BOOLEAN)
                .build { self, (flag, integer) -> self.invoke(name, listOf(type), TypeDef.Primitive.BOOLEAN, listOf(value.of(flag, integer))).returning() })
        }
        compile(definition.build()).use { loader ->
            val cls = loader.loadClass("test.Generated")
            fun outcome(name: String, integer: Int?) = outcomeOf {
                cls.getMethod("${name}Run", Boolean::class.java, Int::class.javaObjectType).invoke(cls.getConstructor().newInstance(), true, integer)
            }
            assertEquals(listOf(false, true), listOf(5, null).map { outcome("nullable", it) })
            if (value.isBox) {
                assertEquals(listOf(false, NullPointerException::class.java), listOf(5, null).map { outcome("notNull", it) })
            }
        }
    }

    /** A null box is unboxed to the primitive of a conditional or a switch, which throws, wherever its value is passed. */
    @Test
    fun nullOfAPrimitiveResultIsUnboxed() {
        val compositions = mapOf<String, (ExpressionDef, ExpressionDef, ExpressionDef, TypeDef) -> ExpressionDef>("conditional" to ::either, "switch" to ::switched, "case" to ::early)
        for ((name, composition) in compositions) {
            for ((call, value) in mapOf<String, (ExpressionDef, ExpressionDef) -> ExpressionDef>(
                "primitive" to { flag, box -> composition(flag, box, constant(5), TypeDef.Primitive.INT) },
                "nested" to { flag, box -> either(flag, composition(flag, box, constant(5), TypeDef.Primitive.INT), constant("a")) }
            )) {
                val isNull = callsThatTakeNull().getValue("isNull")
                assertEquals(false, run("Primitive", 5) { flag, box -> isNull(value(flag, box)) }, "$name $call")
                assertEquals(NullPointerException::class.java, outcomeOf { run("Primitive", null) { flag, box -> isNull(value(flag, box)) } }, "$name $call")
            }
        }
    }

    /** The return of a lambda is not the value of the case it is in. */
    @Test
    fun lambdaOfACaseThatYieldsNullReturnsNoNull() {
        val supplier = ClassTypeDef.of(IntSupplier::class.java)
        val run = { integer: Int? ->
            runMethod("test.Lambda", TypeDef.STRING, listOf(TypeDef.Primitive.BOOLEAN, INTEGER), true, integer) { _, (flag, box) ->
                val yielded = ExpressionDef.SwitchYieldCase(TypeDef.OBJECT, supplier.getLambda().implement { _, _ ->
                    StatementDef.multi(flag.isTrue.doIf(box.returning()), constant(6).returning())
                }.newLocal("supplier") { local ->
                    StatementDef.multi(flag.isFalse.doIf(box.returning()), local.invoke("getAsInt", TypeDef.Primitive.INT).returning())
                })
                ClassTypeDef.of(Objects::class.java).invokeStatic("toString", listOf(TypeDef.OBJECT), TypeDef.STRING,
                    constant(1).asExpressionSwitch(TypeDef.OBJECT, mapOf(constant(1) to yielded), constant("a"))).returning()
            }
        }
        assertEquals("5", run(5))
        assertEquals(NullPointerException::class.java, outcomeOf { run(null) })
    }

    /** A chain of calls on receivers that can be null is written in a time that grows with its length. */
    @Test
    fun chainOfNullableReceiversIsRenderedOnce() {
        val source = assertTimeoutPreemptively<String>(Duration.ofSeconds(20)) {
            writeBody(TypeDef.STRING, STRING_TYPE.makeNullable(), ITERATOR) { _, (value, iterator) ->
                (1..40).fold<Int, ExpressionDef>(value) { receiver, _ ->
                    receiver.invoke("concat", TypeDef.STRING.makeNullable(), iterator.invoke("next", TypeDef.OBJECT).cast(TypeDef.STRING))
                }.returning()
            }
        }
        assertEquals(40, source.split(".concat(").size - 1)
    }

    /** A case none of whose values can be null yields one of its type, also where null is taken. */
    @Test
    fun caseThatYieldsNoNullIsNotNullable() {
        val constant = ExpressionDef.Constant(TypeDef.OBJECT, 5)
        for ((name, call) in callsThatTakeNull() + mapOf<String, (ExpressionDef) -> ExpressionDef>("null check" to { it.isNull })) {
            assertEquals(false, run("NoNull", 5) { flag, _ -> call(early(flag, either(flag, constant, constant(6L)), constant(1000), NUMBER)) }, name)
        }
    }

    /** Kotlin takes the result of these for not null where the value is, and calls them only with one that is. */
    @ParameterizedTest(name = "{0}")
    @MethodSource("boxes")
    fun genericMethodWhoseResultIsNotNullCompiles(value: Value) {
        val list = TypeDef.of(List::class.java)
        val calls = mapOf<String, (ExpressionDef) -> ExpressionDef>(
            "singletonList" to { ClassTypeDef.of(Collections::class.java).invokeStatic("singletonList", listOf(TypeDef.OBJECT), list, it).invoke("size", TypeDef.Primitive.INT) },
            "requireNonNull" to { ClassTypeDef.of(Objects::class.java).invokeStatic("requireNonNull", listOf(TypeDef.OBJECT), TypeDef.OBJECT, it).invoke("hashCode", TypeDef.Primitive.INT) },
            "Optional.of" to { ClassTypeDef.of(Optional::class.java).invokeStatic("of", listOf(TypeDef.OBJECT), TypeDef.of(Optional::class.java), it).invoke("hashCode", TypeDef.Primitive.INT) }
        )
        for ((name, call) in calls) {
            assertEquals(if (name == "singletonList") 1 else 5, run("NotNull", 5, TypeDef.Primitive.INT) { flag, box -> call(value.of(flag, box)) }, name)
        }
    }

    /** The call throws for the receiver after the argument is evaluated, which has an effect, or fails itself. */
    @ParameterizedTest(name = "{0}")
    @MethodSource("receivers")
    fun argumentIsEvaluatedBeforeTheCallThrowsForTheReceiver(receiver: Receiver) {
        for ((element, thrown) in mapOf(receiver.argument to NullPointerException::class.java, Unit to ClassCastException::class.java)) {
            val elements = listOf(element).iterator()
            val outcome = outcomeOf {
                runMethod("test.Late", TypeDef.OBJECT, listOf(INTEGER, STRING_TYPE.makeNullable(), STRINGS.makeNullable(), RAW_LIST, ITERATOR), null, null, null, null, elements) { _, (integer, string, list, raw, iterator) ->
                    receiver.call(Receivers(integer, string, list, raw), iterator.invoke("next", TypeDef.OBJECT)).returning()
                }
            }
            assertEquals(thrown, outcome)
            assertEquals(false, elements.hasNext())
        }
    }

    /** A receiver that is not null is called as before. */
    @ParameterizedTest(name = "{0}")
    @MethodSource("receivers")
    fun receiverThatIsNotNullIsCalled(receiver: Receiver) {
        val outcome = runMethod("test.Called", TypeDef.OBJECT, listOf(INTEGER, STRING_TYPE.makeNullable(), STRINGS.makeNullable(), RAW_LIST, ITERATOR),
            5, "a", ArrayList<String>(), ArrayList(listOf("element")), listOf(receiver.argument).iterator()) { _, (integer, string, list, raw, iterator) ->
            receiver.call(Receivers(integer, string, list, raw), iterator.invoke("next", TypeDef.OBJECT)).returning()
        }
        assertEquals(receiver.result, outcome)
    }

    /** The cast to the parameter that an argument needs fails before the call does. */
    @Test
    fun argumentIsCastBeforeTheCallThrowsForTheReceiver() {
        for ((argument, thrown) in mapOf<Any, Any>("b" to NullPointerException::class.java, 5 to ClassCastException::class.java)) {
            assertEquals(thrown, outcomeOf { runMethod("test.ArgumentCast", STRING_TYPE, listOf(STRING_TYPE.makeNullable(), TypeDef.OBJECT), null, argument) { _, (string, value) ->
                string.invoke("concat", listOf(TypeDef.STRING), TypeDef.STRING, listOf(value)).returning()
            } }, "$argument")
        }
    }

    /** A variable the function checks is not null where it is called, as Kotlin knows. */
    @Test
    fun checkedReceiverIsCalledAsItIs() {
        val definition = ClassDef.builder("test.Checked").addMethod(MethodDef.builder("run").returns(TypeDef.Primitive.INT)
            .addParameter("value", STRING_TYPE.makeNullable()).addParameter("iterator", ITERATOR).build { _, (value, iterator) ->
            StatementDef.multi(value.isNull.doIf(constant(0).returning()),
                value.invoke("compareTo", listOf(TypeDef.STRING), TypeDef.Primitive.INT, listOf(iterator.invoke("next", TypeDef.OBJECT).cast(TypeDef.STRING))).returning())
        }).build()
        assertEquals("return `value`.compareTo(iterator.next() as String)", KotlinCompileAssertions.render(definition).lines().map { it.trim() }.last { it.startsWith("return") })
    }

    /** The bound of a variable says whether it takes null. */
    @Test
    fun nullOfABoundedVariable() {
        for ((owner, ofNull) in mapOf(JavaResults::class.java to NullPointerException::class.java, JavaResults.Marked::class.java to "null")) {
            for ((integer, expected) in mapOf(5 to "Number", null to ofNull)) {
                assertEquals(expected, outcomeOf { runMethod("test.Bounded", STRING_TYPE, listOf(TypeDef.Primitive.BOOLEAN, INTEGER), true, integer) { _, (flag, box) ->
                    ClassTypeDef.of(owner).invokeStatic("bounded", listOf(NUMBER), STRING_TYPE, either(flag, box, constant(6L), NUMBER)).returning()
                } }, "${owner.simpleName} $integer")
            }
        }
    }

    /** Nothing tells when an argument without an effect is evaluated, and a receiver that is not null needs no more. */
    @Test
    fun receiverIsAssertedWhereNothingTells() {
        assertEquals("return (`value` as java.lang.String).concat(`value`)", writeBody(TypeDef.STRING, STRING_TYPE.makeNullable()) { _, (value) ->
            value.invoke("concat", TypeDef.STRING, value).returning()
        })
        assertEquals("return (`value` as java.lang.String).concat(this.toString())", writeBody(TypeDef.STRING, STRING_TYPE) { self, (value) ->
            value.invoke("concat", TypeDef.STRING, self.invoke("toString", TypeDef.STRING)).returning()
        })
    }

    private fun run(name: String, integer: Int?, returns: TypeDef = TypeDef.Primitive.BOOLEAN, body: (ExpressionDef, ExpressionDef) -> ExpressionDef): Any? =
        runMethod("test.$name", returns, listOf(TypeDef.Primitive.BOOLEAN, INTEGER), true, integer) { _, (flag, box) -> body(flag, box).returning() }

    /** A value that is the box where the flag is set, and of another type where it is not: one that is no box is null where the box is. */
    class Value(private val name: String, val isBox: Boolean = true, val of: (ExpressionDef, ExpressionDef) -> ExpressionDef) {
        override fun toString(): String = name
    }

    /** What methods are called on: null, or not. */
    class Receivers(val integer: ExpressionDef, val string: ExpressionDef, val list: ExpressionDef, val raw: ExpressionDef)

    /** A call of a method with an element, and its result for a receiver that is not null. */
    class Receiver(private val name: String, val argument: Any, val result: Any, val call: (Receivers, ExpressionDef) -> ExpressionDef) {
        override fun toString(): String = name
    }

    companion object {

        private val INTEGER = ClassTypeDef.of(Int::class.javaObjectType)
        private val STRING_TYPE = ClassTypeDef.of(String::class.java)
        private val NUMBER = TypeDef.of(Number::class.java)
        private val RAW_LIST = TypeDef.of(List::class.java).makeNullable()
        private val STRINGS = TypeDef.parameterized(List::class.java, String::class.java)
        private val ITERATOR = TypeDef.of(Iterator::class.java)

        private fun either(flag: ExpressionDef, first: ExpressionDef, second: ExpressionDef, type: TypeDef = TypeDef.OBJECT) =
            ExpressionDef.IfElse(flag.isTrue, first, second, type)

        private fun switched(flag: ExpressionDef, first: ExpressionDef, second: ExpressionDef, type: TypeDef = TypeDef.OBJECT) =
            flag.asExpressionSwitch(type, mapOf(ExpressionDef.trueValue() to first), second)

        private fun early(flag: ExpressionDef, first: ExpressionDef, second: ExpressionDef, type: TypeDef = TypeDef.OBJECT) =
            constant(1).asExpressionSwitch(type, mapOf(constant(1) to ExpressionDef.SwitchYieldCase(type,
                StatementDef.multi(flag.isTrue.doIf(first.returning()), second.returning()))), second)

        private fun ofLocal(flag: ExpressionDef, first: ExpressionDef, second: ExpressionDef) =
            flag.asExpressionSwitch(TypeDef.OBJECT, mapOf(ExpressionDef.trueValue() to
                ExpressionDef.SwitchYieldCase(TypeDef.OBJECT, first.newLocal("local") { it.returning() })), second)

        @JvmStatic
        fun values() = listOf(
            Value("conditional of a box and a string") { flag, box -> either(flag, box, constant("a")) },
            Value("conditional of a box and a long") { flag, box -> either(flag, box, constant(6L)) },
            Value("conditional of an int and a box") { flag, box -> either(flag.isFalse, constant(6), box) },
            Value("conditional of numbers") { flag, box -> either(flag, box, constant(6L), NUMBER) },
            Value("switch of a box and a string") { flag, box -> switched(flag, box, constant("a")) },
            Value("switch of a box and a long") { flag, box -> switched(flag, box, constant(6L)) },
            Value("switch of numbers") { flag, box -> switched(flag, box, constant(6L), NUMBER) },
            Value("case that yields a box or a string") { flag, box -> early(flag, box, constant("a")) },
            Value("case that yields numbers") { flag, box -> early(flag, box, constant(6L), NUMBER) },
            Value("case that yields a local") { flag, box -> ofLocal(flag, box, constant("a")) },
            Value("conditional of a case that yields a local") { flag, box -> either(flag, ofLocal(flag, box, constant("a")), constant(6L)) },
            Value("nested conditional") { flag, box -> either(flag, either(flag, box, constant("a")), constant(6L)) },
            Value("nested conditional of numbers", false) { flag, box ->
                either(flag, either(box.isNull, nullValue(), constant(5), NUMBER), constant(6L), NUMBER)
            },
            Value("nested conditional of numbers a case yields", false) { flag, box ->
                early(flag, either(box.isNull, nullValue(), constant(5), NUMBER), constant(6L), NUMBER)
            },
            Value("cast of a conditional") { flag, box -> either(flag, box, constant(6L), NUMBER).cast(TypeDef.OBJECT) }
        )

        @JvmStatic
        fun boxes() = values().filter { it.isBox }

        /** Methods that tell whether the value is null. */
        private fun callsThatTakeNull(): Map<String, (ExpressionDef) -> ExpressionDef> {
            val any = listOf(TypeDef.OBJECT)
            return mapOf(
                "isNull" to { ClassTypeDef.of(Objects::class.java).invokeStatic("isNull", any, TypeDef.Primitive.BOOLEAN, it) },
                "toString" to { ClassTypeDef.of(Objects::class.java).invokeStatic("toString", any, TypeDef.STRING, it).equalsStructurally(constant("null")) },
                "Optional.ofNullable" to {
                    ClassTypeDef.of(Optional::class.java).invokeStatic("ofNullable", any, TypeDef.of(Optional::class.java), it)
                        .invoke("isEmpty", TypeDef.Primitive.BOOLEAN)
                }
            )
        }

        @JvmStatic
        fun receivers() = listOf(
            Receiver("nullable string", "b", "ab") { on, element -> on.string.invoke("concat", TypeDef.STRING, element.cast(TypeDef.STRING)) },
            Receiver("cast string", "b", "ab") { on, element -> on.string.cast(TypeDef.STRING).invoke("concat", TypeDef.STRING, element.cast(TypeDef.STRING)) },
            Receiver("nullable string of a method Kotlin has as an operator", 0, 'a') { on, element ->
                on.string.invoke("charAt", listOf(TypeDef.Primitive.INT), TypeDef.Primitive.CHAR, listOf(element.cast(INTEGER).cast(TypeDef.Primitive.INT)))
            },
            Receiver("nullable string that is compared", "b", -1) { on, element ->
                on.string.invoke("compareTo", listOf(TypeDef.STRING), TypeDef.Primitive.INT, listOf(element.cast(TypeDef.STRING)))
            },
            Receiver("conditional of a nullable string", "b", "ab") { on, element ->
                either(on.integer.isNull, on.string, constant("a"), TypeDef.STRING).invoke("concat", TypeDef.STRING, element.cast(TypeDef.STRING))
            },
            Receiver("conditional that results in null", "b", "ab") { on, element ->
                either(on.integer.isNull, nullValue(), constant("a"), TypeDef.STRING).invoke("concat", TypeDef.STRING, element.cast(TypeDef.STRING))
            },
            Receiver("switch that results in null", "b", "ab") { on, element ->
                switched(on.integer.isNull, nullValue(), constant("a"), TypeDef.STRING).invoke("concat", TypeDef.STRING, element.cast(TypeDef.STRING))
            },
            Receiver("box", 5, 0) { on, element -> on.integer.invoke("compareTo", listOf(INTEGER), TypeDef.Primitive.INT, listOf(element.cast(INTEGER))) },
            Receiver("equality of a box", 5, true) { on, element -> on.integer.invoke("equals", listOf(TypeDef.OBJECT), TypeDef.Primitive.BOOLEAN, listOf(element.cast(INTEGER))) },
            Receiver("raw list", 0, "element") { on, element ->
                STRING_TYPE.invokeStatic("valueOf", listOf(TypeDef.OBJECT), STRING_TYPE,
                    on.raw.invoke("remove", listOf(TypeDef.Primitive.INT), TypeDef.OBJECT, listOf(element.cast(INTEGER).cast(TypeDef.Primitive.INT))))
            },
            Receiver("list", "b", true) { on, element -> on.list.invoke("add", listOf(TypeDef.OBJECT), TypeDef.Primitive.BOOLEAN, listOf(element.cast(TypeDef.STRING))) }
        )
    }
}
