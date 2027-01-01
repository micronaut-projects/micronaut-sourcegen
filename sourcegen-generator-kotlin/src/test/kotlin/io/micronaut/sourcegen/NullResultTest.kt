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

import io.micronaut.inject.ast.ClassElement
import io.micronaut.sourcegen.KotlinCompileAssertions.compile
import io.micronaut.sourcegen.KotlinCompileAssertions.invokeRun
import io.micronaut.sourcegen.KotlinCompileAssertions.outcomeOf
import io.micronaut.sourcegen.KotlinCompileAssertions.render
import io.micronaut.sourcegen.KotlinCompileAssertions.runMethod
import io.micronaut.sourcegen.KotlinCompileAssertions.writeBody
import io.micronaut.sourcegen.model.AnnotationDef
import io.micronaut.sourcegen.model.ClassDef
import io.micronaut.sourcegen.model.ClassTypeDef
import io.micronaut.sourcegen.model.ExpressionDef
import io.micronaut.sourcegen.model.ExpressionDef.constant
import io.micronaut.sourcegen.model.ExpressionDef.nullValue
import io.micronaut.sourcegen.model.MethodDef
import io.micronaut.sourcegen.model.StatementDef
import io.micronaut.sourcegen.model.TypeDef
import io.micronaut.sourcegen.model.VariableDef
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTimeoutPreemptively
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import java.io.InputStream
import java.io.PrintStream
import java.lang.ref.WeakReference
import java.time.Duration
import java.util.Collections
import java.util.Objects
import java.util.Optional
import java.util.function.Consumer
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
        // The case has a type of its own
        for (yielding in listOf<(ExpressionDef, ExpressionDef) -> StatementDef>({ _, box -> box.returning() }, { flag, box -> StatementDef.multi(flag.isTrue.doIf(box.returning()), constant(6).returning()) })) {
            for (type in listOf(INTEGER, INTEGER.makeNullable())) {
                for ((integer, expected) in mapOf(5 to false, null to NullPointerException::class.java)) {
                    assertEquals(expected, outcomeOf { runMethod("test.PrimitiveCase", TypeDef.Primitive.BOOLEAN, listOf(TypeDef.Primitive.BOOLEAN, type), true, integer) { _, (flag, box) ->
                        callsThatTakeNull().getValue("isNull")(ofPrimitiveCase(flag, yielding(flag, box))).returning()
                    } })
                }
            }
        }
        // It makes the result of the method no nullable one
        val method = MethodDef.builder("run").returns(TypeDef.OBJECT).addParameter("flag", TypeDef.Primitive.BOOLEAN).addParameter("box", INTEGER)
            .build { _, (flag, box) -> ofPrimitiveCase(flag, box.returning()).returning() }
        assertEquals("public open fun run(flag: Boolean, box: Int?): Any {", render(ClassDef.builder("test.PrimitiveCase").addMethod(method).build())
            .lines().map { it.trim() }.first { it.contains("fun run") })
        // A null is one of the results, also of a type that has an annotation
        for ((name, composition) in compositions) {
            for (type in listOf(TypeDef.Primitive.INT, TypeDef.Primitive.INT.annotated(AnnotationDef.builder(Deprecated::class.java).build()))) {
                for (first in listOf<(ExpressionDef) -> ExpressionDef>({ nullValue() }, { it })) {
                    assertEquals(NullPointerException::class.java, outcomeOf {
                        run("PrimitiveNull", null, TypeDef.OBJECT) { flag, box -> composition(flag, first(box), constant(5), type) }
                    }, name)
                    assertEquals(NullPointerException::class.java, outcomeOf {
                        run("PrimitiveNullTaken", null) { flag, box -> callsThatTakeNull().getValue("isNull")(composition(flag, first(box), constant(5), type)) }
                    }, name)
                }
            }
            for ((integer, expected) in mapOf(5 to 5, null to NullPointerException::class.java)) {
                assertEquals(expected, outcomeOf { run("PrimitiveNested", integer, TypeDef.OBJECT) { flag, box ->
                    composition(flag, either(box.isNull, nullValue(), box, INTEGER), constant(6), TypeDef.Primitive.INT)
                } }, name)
            }
        }
        // Nothing says that the result of a Java method can be null
        for ((name, composition) in compositions) {
            for ((integer, expected) in mapOf(5 to false, null to NullPointerException::class.java)) {
                assertEquals(expected, outcomeOf { run("PrimitiveOfJava", integer) { flag, box ->
                    callsThatTakeNull().getValue("isNull")(composition(flag, ClassTypeDef.of(JavaResults::class.java)
                        .invokeStatic("box", listOf(TypeDef.Primitive.BOOLEAN), INTEGER, box.isNonNull), constant(5), TypeDef.Primitive.INT))
                } }, name)
            }
        }
        // The model says that the box can be null
        for ((name, composition) in compositions) {
            for ((integer, expected) in mapOf(5 to false, null to NullPointerException::class.java)) {
                assertEquals(expected, outcomeOf {
                    runMethod("test.PrimitiveOfNullable", TypeDef.Primitive.BOOLEAN, listOf(TypeDef.Primitive.BOOLEAN, INTEGER.makeNullable()), true, integer) { _, (flag, box) ->
                        callsThatTakeNull().getValue("isNull")(composition(flag, box, constant(5), TypeDef.Primitive.INT)).returning()
                    }
                }, name)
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
                runMethod("test.Late", TypeDef.OBJECT, listOf(INTEGER, STRING_TYPE.makeNullable(), STRINGS.makeNullable(), STRING_ARRAY, ITERATOR), null, null, null, arrayOf<String?>(null), elements) { _, (integer, string, list, array, iterator) ->
                    receiver.call(Receivers(integer, string, list, array), iterator.invoke("next", TypeDef.OBJECT)).returning()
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
        val outcome = runMethod("test.Called", TypeDef.OBJECT, listOf(INTEGER, STRING_TYPE.makeNullable(), STRINGS.makeNullable(), STRING_ARRAY, ITERATOR),
            5, "a", ArrayList<String>(), arrayOf("a"), listOf(receiver.argument).iterator()) { _, (integer, string, list, array, iterator) ->
            receiver.call(Receivers(integer, string, list, array), iterator.invoke("next", TypeDef.OBJECT)).returning()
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
        val strings = STRING_TYPE.array()
        for ((argument, thrown) in mapOf<Any, Any>(arrayOf("b") to NullPointerException::class.java, arrayOf<Any>("b") to ClassCastException::class.java)) {
            assertEquals(thrown, outcomeOf { runMethod("test.ArrayNarrowed", TypeDef.Primitive.BOOLEAN, listOf(TypeDef.OBJECT.makeNullable(), TypeDef.OBJECT.array()), null, argument) { _, (taker, value) ->
                taker.cast(TAKER).invoke("take", listOf(strings), TypeDef.Primitive.BOOLEAN, listOf(value)).returning()
            } }, "$argument")
        }
        assertEquals(ClassCastException::class.java, outcomeOf { runMethod("test.InstanceCast", STRING_TYPE, listOf(STRING_TYPE.makeNullable(), TypeDef.OBJECT), null, 5) { _, (string, value) ->
            string.invoke("concat", TypeDef.STRING, VariableDef.Field(value, ClassTypeDef.of(JavaResults.Held::class.java), "text", TypeDef.STRING)).returning()
        } })
        assertEquals(ClassCastException::class.java, outcomeOf { runMethod("test.PrimitiveCast", STRING_TYPE, listOf(STRING_TYPE.makeNullable()), null) { _, (string) ->
            string.invoke("concat", TypeDef.STRING, constant(5).cast(TypeDef.STRING)).returning()
        } })
        assertEquals(ArithmeticException::class.java, outcomeOf { runMethod("test.NumberConverted", STRING_TYPE, listOf(STRING_TYPE.makeNullable(), NUMBER), null, JavaResults.NoNumber()) { _, (string, value) ->
            string.invoke("substring", listOf(TypeDef.Primitive.INT), TypeDef.STRING, listOf(value)).returning()
        } })
        for ((argument, thrown) in mapOf<Any, Any>(ByteArray(1) to NullPointerException::class.java, 5 to ClassCastException::class.java)) {
            assertEquals(thrown, outcomeOf { runMethod("test.ArrayCast", TypeDef.Primitive.INT, listOf(TypeDef.OBJECT.makeNullable(), TypeDef.OBJECT), null, argument) { _, (stream, value) ->
                stream.cast(TypeDef.of(InputStream::class.java)).invoke("read", listOf(TypeDef.Primitive.BYTE.array()), TypeDef.Primitive.INT, listOf(value)).returning()
            } }, "$argument")
        }
    }

    /** A variable that is checked for null is called as it is where Kotlin knows that it is not null, and only there. */
    @ParameterizedTest(name = "{0}")
    @MethodSource("checks")
    fun checkedReceiverIsCalledAsItIsWhereItIsNotNull(check: Check) {
        val method = MethodDef.builder("run").addModifiers(Modifier.PUBLIC).returns(TypeDef.Primitive.INT).addParameter("text", STRING_TYPE.makeNullable())
            .addParameter("flag", TypeDef.Primitive.BOOLEAN).addParameter("iterator", ITERATOR).build { _, (text, flag, iterator) ->
                val call = { on: ExpressionDef ->
                    on.invoke("compareTo", listOf(TypeDef.STRING), TypeDef.Primitive.INT, listOf(iterator.invoke("next", TypeDef.OBJECT).cast(TypeDef.STRING)))
                }
                if (check.ofLocal) text.newLocal("local") { local -> check.of(local, flag, call(local)) } else check.of(text, flag, call(text))
            }
        val definition = ClassDef.builder("test.Checked").addModifiers(Modifier.PUBLIC).addMethod(method).build()
        for ((value, expected) in mapOf("a" to -1, null to check.ofNull)) {
            assertEquals(expected, outcomeOf { invokeRun(definition, value, true, listOf("b").iterator()) }, "$value")
        }
        assertEquals(check.isKnown, render(definition).contains("text.compareTo("))
    }

    /** Kotlin infers the arguments of a raw collection, which nothing names. */
    @Test
    fun rawCollectionIsCast() {
        val list = TypeDef.of(List::class.java).makeNullable()
        val receivers = listOf<(ExpressionDef) -> ExpressionDef>({ it }, { either(it.isNull, it, it, list) }, { either(it.isNull, nullValue(), it, list) })
        for (receiver in receivers) {
            val indices = listOf(1, 1).iterator()
            val outcomes = listOf(listOf("a", "b"), null).map { elements ->
                outcomeOf {
                    runMethod("test.Raw", TypeDef.STRING, listOf(list, ITERATOR), elements?.let { ArrayList(it) }, indices) { _, (raw, iterator) ->
                        TypeDef.STRING.invokeStatic("valueOf", listOf(TypeDef.OBJECT), TypeDef.STRING, receiver(raw).invoke("remove", listOf(TypeDef.Primitive.INT),
                            TypeDef.OBJECT, listOf(iterator.invoke("next", TypeDef.OBJECT).cast(INTEGER).cast(TypeDef.Primitive.INT)))).returning()
                    }
                }
            }
            assertEquals(listOf("b", NullPointerException::class.java), outcomes)
            assertEquals(false, indices.hasNext())
        }
        assertEquals(true, runMethod("test.RawResult", TypeDef.Primitive.BOOLEAN, listOf(ITERATOR), listOf("a").iterator()) { _, (iterator) ->
            ClassTypeDef.of(JavaResults::class.java).invokeStatic("strings", TypeDef.of(List::class.java))
                .invoke("add", listOf(TypeDef.OBJECT), TypeDef.Primitive.BOOLEAN, listOf(iterator.invoke("next", TypeDef.OBJECT).cast(TypeDef.STRING))).returning()
        })
        // The type of a class element, of whose class nothing is loaded
        assertEquals("(JavaResults.strings() as MutableList).clear()", writeBody(TypeDef.VOID) { _, _ ->
            ClassTypeDef.of(JavaResults::class.java).invokeStatic("strings", ClassTypeDef.of(ClassElement.of(List::class.java))).invoke("clear", TypeDef.VOID)
        })
    }

    /** Kotlin knows the type arguments of a result whose type the model has none of, as it does those of a conditional of it. */
    @Test
    fun typeArgumentsOfAReceiverAreInferred() {
        val consumer = TypeDef.of(Consumer::class.java)
        for ((flag, expected) in mapOf(true to null, false to NullPointerException::class.java)) {
            val elements = listOf("a").iterator()
            assertEquals(expected, outcomeOf { runMethod("test.Inferred", TypeDef.VOID, listOf(TypeDef.Primitive.BOOLEAN, ITERATOR), flag, elements) { _, (value, iterator) ->
                either(value, ClassTypeDef.of(JavaResults::class.java).invokeStatic("consumer", consumer), nullValue(), consumer)
                    .invoke("accept", listOf(TypeDef.OBJECT), TypeDef.VOID, listOf(iterator.invoke("next", TypeDef.OBJECT).cast(TypeDef.STRING)))
            } })
            assertEquals(false, elements.hasNext())
        }
    }

    /** Kotlin types the value of a map and of a reference as nullable itself. */
    @Test
    fun valueOfAMapIsNullable() {
        val references = TypeDef.parameterized(WeakReference::class.java, String::class.java)
        val values = mapOf<ClassTypeDef, (ExpressionDef) -> ExpressionDef>(
            TypeDef.parameterized(Map::class.java, String::class.java, String::class.java) to { it.invoke("get", listOf(TypeDef.OBJECT), TypeDef.STRING, listOf(constant("key"))) },
            TypeDef.parameterized(HashMap::class.java, String::class.java, String::class.java) to { it.invoke("get", listOf(TypeDef.OBJECT), TypeDef.STRING, listOf(constant("key"))) },
            references to { it.invoke("get", TypeDef.STRING) }
        )
        for ((type, value) in values) {
            for ((held, expected) in mapOf("a" to -1, null to NullPointerException::class.java)) {
                val elements = listOf("b").iterator()
                val holder: Any = if (type === references) WeakReference(held) else HashMap<String, String>().apply { held?.let { put("key", it) } }
                assertEquals(expected, outcomeOf { runMethod("test.Mapped", TypeDef.Primitive.INT, listOf(type, ITERATOR), holder, elements) { _, (holding, iterator) ->
                    value(holding).invoke("compareTo", listOf(TypeDef.STRING), TypeDef.Primitive.INT, listOf(iterator.invoke("next", TypeDef.OBJECT).cast(TypeDef.STRING))).returning()
                } }, "$type $held")
                assertEquals(false, elements.hasNext())
            }
        }
    }

    /** A null that is called on has the type of the model, as nothing else tells one. */
    @Test
    fun nullConstantIsAReceiverOfItsType() {
        for (receiver in listOf<(ExpressionDef) -> ExpressionDef>({ ExpressionDef.Constant(TAKER, null) }, { either(it, ExpressionDef.Constant(TAKER, null), nullValue(), TAKER) })) {
            val elements = listOf(arrayOf("a")).iterator()
            assertEquals(NullPointerException::class.java, outcomeOf { runMethod("test.NullConstant", TypeDef.Primitive.BOOLEAN, listOf(TypeDef.Primitive.BOOLEAN, ITERATOR), true, elements) { _, (flag, iterator) ->
                receiver(flag).invoke("take", listOf(STRING_TYPE.array()), TypeDef.Primitive.BOOLEAN, listOf(iterator.invoke("next", TypeDef.OBJECT).cast(STRING_TYPE.array()))).returning()
            } })
            assertEquals(false, elements.hasNext())
        }
    }

    /** A field of a class generated apart from this one, of which nothing is known, is a nullable property. */
    @Test
    fun fieldOfAnotherClassIsNullable() {
        val other = ClassTypeDef.of("test.Other")
        val definition = ClassDef.builder("test.Apart").addMethod(MethodDef.builder("run").returns(TypeDef.Primitive.INT).addParameter("other", other)
            .addParameter("iterator", ITERATOR).build { _, (value, iterator) ->
                value.field("text", TypeDef.STRING).invoke("compareTo", listOf(TypeDef.STRING), TypeDef.Primitive.INT, listOf(iterator.invoke("next", TypeDef.OBJECT).cast(TypeDef.STRING))).returning()
            }).build()
        KotlinCompileAssertions.assertCompiles(render(definition), "package test\nclass Other { var text: String? = null }")
    }

    /** The null of a field of a Java class passes a cast, as the one of a result does. */
    @Test
    fun castFieldOfAJavaClassIsNull() {
        val elements = listOf("a").iterator()
        assertEquals(NullPointerException::class.java, outcomeOf { runMethod("test.CastField", STRING_TYPE, listOf(ITERATOR), elements) { _, (iterator) ->
            ClassTypeDef.of(JavaResults::class.java).getStaticField("NOTHING", TypeDef.OBJECT).cast(TypeDef.STRING)
                .invoke("concat", TypeDef.STRING, iterator.invoke("next", TypeDef.OBJECT).cast(TypeDef.STRING)).returning()
        } })
        assertEquals(false, elements.hasNext())
    }

    /** The annotation of a field of a Java class says that it can be null, where the model does not. */
    @Test
    fun annotatedFieldOfAJavaClassIsNullable() {
        val builder = ClassTypeDef.of(StringBuilder::class.java)
        val fields = mapOf<String, (ExpressionDef) -> ExpressionDef>(
            "annotated" to { it.field("annotated", builder) },
            "annotatedForCompiler" to { it.field("annotatedForCompiler", builder) },
            "missing" to { ClassTypeDef.of(JavaResults::class.java).getStaticField("missing", builder) }
        )
        for (held in listOf(JavaResults.Held(), JavaResults.Holding())) {
            for ((name, field) in fields) {
                for ((text, expected) in mapOf("text" to "texta", null to NullPointerException::class.java)) {
                    held.annotated = text?.let(::StringBuilder)
                    held.annotatedForCompiler = held.annotated
                    JavaResults.missing = held.annotated
                    val elements = listOf("a").iterator()
                    assertEquals(expected, outcomeOf { runMethod("test.AnnotatedField", STRING_TYPE, listOf(ClassTypeDef.of(held.javaClass), ITERATOR), held, elements) { _, (value, iterator) ->
                        field(value).invoke("append", listOf(TypeDef.OBJECT), builder, listOf(iterator.invoke("next", TypeDef.OBJECT))).invoke("toString", STRING_TYPE).returning()
                    } }, "$name $text")
                    assertEquals(false, elements.hasNext())
                }
            }
        }
    }

    /** A static field of a Java class is called as it is. */
    @Test
    fun staticFieldOfAJavaClassIsCalledAsItIs() {
        assertEquals("System.`out`.println(`value`.next())", writeBody(TypeDef.VOID, ITERATOR) { _, (iterator) ->
            ClassTypeDef.of(System::class.java).getStaticField("out", TypeDef.of(PrintStream::class.java))
                .invoke("println", listOf(TypeDef.OBJECT), TypeDef.VOID, listOf(iterator.invoke("next", TypeDef.OBJECT)))
        })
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

    /** Statements with a call on a value they check for null, or on a local of it. */
    class Check(
        private val name: String,
        val isKnown: Boolean,
        val ofNull: Any,
        val ofLocal: Boolean = false,
        val of: (VariableDef, ExpressionDef, ExpressionDef) -> StatementDef
    ) {
        override fun toString(): String = name
    }

    /** What methods are called on: null, or not. */
    class Receivers(val integer: ExpressionDef, val string: ExpressionDef, val list: ExpressionDef, val array: ExpressionDef)

    /** A call of a method with an element, and its result for a receiver that is not null. */
    class Receiver(private val name: String, val argument: Any, val result: Any, val call: (Receivers, ExpressionDef) -> ExpressionDef) {
        override fun toString(): String = name
    }

    companion object {

        private val INTEGER = ClassTypeDef.of(Int::class.javaObjectType)
        private val STRING_TYPE = ClassTypeDef.of(String::class.java)
        private val NUMBER = TypeDef.of(Number::class.java)
        private val TAKER = ClassTypeDef.of(JavaResults.Taker::class.java)
        private val STRING_ARRAY = STRING_TYPE.makeNullable().array()
        private val STRINGS = TypeDef.parameterized(List::class.java, String::class.java)
        private val ITERATOR = TypeDef.of(Iterator::class.java)

        private fun either(flag: ExpressionDef, first: ExpressionDef, second: ExpressionDef, type: TypeDef = TypeDef.OBJECT) =
            ExpressionDef.IfElse(flag.isTrue, first, second, type)

        private fun switched(flag: ExpressionDef, first: ExpressionDef, second: ExpressionDef, type: TypeDef = TypeDef.OBJECT) =
            flag.asExpressionSwitch(type, mapOf(ExpressionDef.trueValue() to first), second)

        private fun early(flag: ExpressionDef, first: ExpressionDef, second: ExpressionDef, type: TypeDef = TypeDef.OBJECT) =
            constant(1).asExpressionSwitch(type, mapOf(constant(1) to ExpressionDef.SwitchYieldCase(type,
                StatementDef.multi(flag.isTrue.doIf(first.returning()), second.returning()))), second)

        private fun ofPrimitiveCase(flag: ExpressionDef, yielding: StatementDef) = flag.asExpressionSwitch(TypeDef.OBJECT,
            mapOf(ExpressionDef.trueValue() to ExpressionDef.SwitchYieldCase(TypeDef.Primitive.INT, yielding)), constant("a"))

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

        /** The result of a method of a compiled class, which is null where the box is. */
        private fun javaResult(name: String, on: Receivers, type: TypeDef = TypeDef.STRING) =
            ClassTypeDef.of(JavaResults::class.java).invokeStatic(name, listOf(TypeDef.Primitive.BOOLEAN), type, on.integer.isNonNull)

        /** Statements that check a value for null before a call on it: the call is on a value that is known not to be null, or need not be. */
        @JvmStatic
        fun checks(): List<Check> {
            val zero = constant(0).returning()
            return listOf(
                Check("return for a null", true, 0) { value, _, call -> StatementDef.multi(value.isNull.doIf(zero), call.returning()) },
                Check("branch for no null", true, 0) { value, _, call -> value.isNonNull.doIfElse(call.returning(), zero) },
                Check("other branch for a null", true, 0) { value, _, call -> value.isNull.doIfElse(zero, call.returning()) },
                Check("loop for no null", true, 0) { value, _, call -> StatementDef.multi(value.isNonNull.whileLoop(call.returning()), zero) },
                Check("return of a branch that is not for a null", true, 0) { value, _, call ->
                    StatementDef.multi(value.isNonNull.doIfElse(StatementDef.multi(), zero), call.returning())
                },
                Check("conditional", true, 0) { value, _, call -> value.isNonNull.doIfElse(call, constant(0)).returning() },
                Check("conditional of a condition that is false", true, 0) { value, _, call -> value.isNonNull.isFalse.doIfElse(constant(0), call).returning() },
                Check("and", true, 0) { value, _, call -> value.isNonNull.and(call.equalsStructurally(constant(-1))).doIfElse(constant(-1), constant(0)).returning() },
                Check("or", true, 0) { value, _, call -> value.isNull.or(call.equalsStructurally(constant(0))).doIfElse(constant(0), constant(-1)).returning() },
                Check("two conditions", true, 0) { value, flag, call -> flag.isTrue.and(value.isNonNull).doIfElse(call.returning(), zero) },
                Check("branch that need not run", false, NullPointerException::class.java) { value, flag, call ->
                    StatementDef.multi(flag.isFalse.doIf(value.isNull.doIf(zero)), call.returning())
                },
                Check("case that need not run", false, NullPointerException::class.java) { value, flag, call ->
                    StatementDef.multi(flag.asStatementSwitch(TypeDef.Primitive.BOOLEAN, mapOf(ExpressionDef.falseValue() to value.isNull.doIf(zero)), StatementDef.multi()), call.returning())
                },
                Check("branch for a null", false, NullPointerException::class.java) { value, _, call -> value.isNull.doIfElse(call.returning(), constant(-1).returning()) },
                Check("one of two conditions", false, NullPointerException::class.java) { value, flag, call ->
                    flag.isTrue.or(value.isNonNull).doIfElse(call.returning(), zero)
                },
                Check("check after the call", false, NullPointerException::class.java) { value, _, call ->
                    call.newLocal("result") { result -> StatementDef.multi(value.isNull.doIf(zero), result.returning()) }
                },
                Check("local that is assigned again", false, NullPointerException::class.java, ofLocal = true) { value, flag, call ->
                    StatementDef.multi(value.isNonNull.doIf(StatementDef.multi((value as VariableDef.Local).assign(flag.isTrue.doIfElse(value, nullValue())))), call.returning())
                },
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
            Receiver("conditional of a cast result of a Java method", "b", -1) { on, element ->
                either(on.integer.isNull, javaResult("platform", on, TypeDef.OBJECT).cast(TypeDef.STRING), constant("a"), TypeDef.STRING)
                    .invoke("compareTo", listOf(TypeDef.STRING), TypeDef.Primitive.INT, listOf(element.cast(TypeDef.STRING)))
            },
            Receiver("box", 5, 0) { on, element -> on.integer.invoke("compareTo", listOf(INTEGER), TypeDef.Primitive.INT, listOf(element.cast(INTEGER))) },
            Receiver("box of a Java method", 5, 0) { on, element ->
                javaResult("box", on, INTEGER).invoke("compareTo", listOf(INTEGER), TypeDef.Primitive.INT, listOf(element.cast(INTEGER)))
            },
            Receiver("equality of a box", 5, true) { on, element -> on.integer.invoke("equals", listOf(TypeDef.OBJECT), TypeDef.Primitive.BOOLEAN, listOf(element.cast(INTEGER))) },
            Receiver("nullable element of an array", "b", -1) { on, element ->
                on.array.arrayElement(0).invoke("compareTo", listOf(TypeDef.STRING), TypeDef.Primitive.INT, listOf(element.cast(TypeDef.STRING)))
            },
            Receiver("element of an array", "b", "ab") { on, element ->
                on.array.arrayElement(0).invoke("concat", TypeDef.STRING, element.cast(TypeDef.STRING))
            },
            Receiver("result of a Java method", "b", "textb") { on, element ->
                javaResult("platform", on).invoke("concat", TypeDef.STRING, element.cast(TypeDef.STRING))
            },
            Receiver("result of a Java method that Kotlin compares", "u", -1) { on, element ->
                javaResult("platform", on).invoke("compareTo", listOf(TypeDef.STRING), TypeDef.Primitive.INT, listOf(element.cast(TypeDef.STRING)))
            },
            Receiver("result of a Java method that is annotated", "u", -1) { on, element ->
                javaResult("annotatedForCompiler", on).invoke("compareTo", listOf(TypeDef.STRING), TypeDef.Primitive.INT, listOf(element.cast(TypeDef.STRING)))
            },
            Receiver("cast result of a Java method", "u", -1) { on, element ->
                javaResult("platform", on, TypeDef.OBJECT).cast(TypeDef.STRING)
                    .invoke("compareTo", listOf(TypeDef.STRING), TypeDef.Primitive.INT, listOf(element.cast(TypeDef.STRING)))
            },
            Receiver("list", "b", true) { on, element -> on.list.invoke("add", listOf(TypeDef.OBJECT), TypeDef.Primitive.BOOLEAN, listOf(element.cast(TypeDef.STRING))) }
        )
    }
}
