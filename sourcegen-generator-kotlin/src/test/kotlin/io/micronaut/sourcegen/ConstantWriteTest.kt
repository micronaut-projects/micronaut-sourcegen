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

import io.micronaut.core.naming.NameUtils
import io.micronaut.sourcegen.KotlinCompileAssertions.compileAndLoad
import io.micronaut.sourcegen.KotlinCompileAssertions.invokeRun
import io.micronaut.sourcegen.KotlinCompileAssertions.newInstance
import io.micronaut.sourcegen.KotlinCompileAssertions.outcomeOf
import io.micronaut.sourcegen.KotlinCompileAssertions.render
import io.micronaut.sourcegen.KotlinCompileAssertions.runMethod
import io.micronaut.sourcegen.model.AnnotationDef
import io.micronaut.sourcegen.model.AnnotationObjectDef
import io.micronaut.sourcegen.model.AnnotationObjectDef.AnnotationMemberDef
import io.micronaut.sourcegen.model.ClassDef
import io.micronaut.sourcegen.model.ClassTypeDef
import io.micronaut.sourcegen.model.ExpressionDef
import io.micronaut.sourcegen.model.FieldDef
import io.micronaut.sourcegen.model.MethodDef
import io.micronaut.sourcegen.model.StatementDef
import io.micronaut.sourcegen.model.TypeDef
import io.micronaut.sourcegen.model.VariableDef
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Named.named
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments.arguments
import org.junit.jupiter.params.provider.MethodSource
import java.util.function.Supplier
import java.util.stream.IntStream
import javax.lang.model.element.Modifier

/**
 * Constants of the model written as Kotlin literals: bytes and shorts that box as their own type, `Long.MIN_VALUE`,
 * negative constants as receivers, values of another class than the type or of a subtype of it, and strings a source
 * file cannot hold. Every program is compiled and run.
 */
class ConstantWriteTest {

    /**
     * A method returning an expression of constants returns what the other backends return. Each case names the
     * literal the source used to write wrongly.
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("returnedConstants")
    fun constantIsReturnedAsTheBytecodeReturnsIt(constant: ConstantCase) {
        val result = runMethod("test.${constant.className}", constant.returns, listOf()) { _, _ -> constant.value.returning() }
        assertEquals(constant.expected, result)
    }

    /**
     * A constant typed as a supertype of its value is the value, of its own class: a `Long` typed as an `Object` is no
     * `Int`.
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("supertypeConstants")
    fun constantOfASupertypeIsTheValue(constant: SupertypeCase) {
        val result = runMethod("test.${constant.className}AsASupertype", TypeDef.OBJECT, listOf()) { _, _ ->
            ExpressionDef.Constant(constant.type, constant.value).returning()
        }
        assertEquals(constant.value.javaClass, result?.javaClass)
        // Compares the elements of an array, and any other value as it is
        assertArrayEquals(arrayOf(constant.value), arrayOf(result))
    }

    /**
     * Kotlin types the literal of a constant as the class of its value, not as the supertype the model gives it: the
     * constant is still passed to the overload of the model, and its class is the one of the box, not of its primitive.
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("supertypeConstantCalls")
    fun constantOfASupertypeIsUsedAsTheModelTypesIt(constant: ConstantCase) {
        constantIsReturnedAsTheBytecodeReturnsIt(constant)
    }

    /**
     * The other result of a conditional is no `String` because the literal is one: a method Kotlin does not declare is
     * called on what both of them are.
     */
    @Test
    fun literalOfAConditionalDoesNotTellTheTypeOfTheOtherResult() {
        val text = TypeDef.of(CharSequence::class.java)
        val result = runMethod("test.ConditionalText", TypeDef.OBJECT, listOf(TypeDef.Primitive.BOOLEAN, text), false, StringBuilder("ab")) { _, p ->
            p[0].isTrue.doIfElse(ExpressionDef.Constant(text, "abc"), p[1])
                .invoke("chars", TypeDef.of(IntStream::class.java)).invoke("count", TypeDef.Primitive.LONG).returning()
        }
        assertEquals(2L, result)
    }

    /** Two boxes are compared as `Objects.equals` does, and two primitives as numbers. */
    @Test
    fun floatingPointNumbersAreEqualAsTheirType() {
        val box = TypeDef.of(Double::class.javaObjectType)
        val equal = { type: TypeDef, first: Double?, second: Double? ->
            runMethod("test.Equal", TypeDef.Primitive.BOOLEAN, listOf(type, type), first, second) { _, parameters ->
                parameters[0].equalsStructurally(parameters[1]).returning()
            }
        }
        assertEquals(listOf(true, false, true, false),
            listOf(equal(box, Double.NaN, Double.NaN), equal(box, 0.0, -0.0), equal(box, 1.5, 1.5), equal(box, 1.5, 2.5)))
        val primitive = TypeDef.Primitive.DOUBLE
        assertEquals(listOf(false, true), listOf(equal(primitive, Double.NaN, Double.NaN), equal(primitive, 0.0, -0.0)))
    }

    /** Kotlin knows a value as a `Double` by a cast or a check of it too, and still has to compare it as a box. */
    @ParameterizedTest(name = "{0}")
    @MethodSource("comparisonsWithNaN")
    fun valueKnownAsADoubleIsComparedAsABox(comparison: Comparison) {
        val results = listOf(Double.NaN, 1.5, null).map { argument ->
            runMethod("test.${comparison.className}", TypeDef.Primitive.BOOLEAN, listOf(TypeDef.OBJECT.makeNullable()), argument) { _, parameters ->
                comparison.of(parameters[0], ExpressionDef.Constant(TypeDef.OBJECT, Double.NaN)).returning()
            }
        }
        assertEquals(listOf(true, false, false), results)
    }

    /** The cast of the value that is compared is still checked, also of one whose class is not known. */
    @Test
    fun castOfAComparedValueIsChecked() {
        val box = TypeDef.of(Double::class.javaObjectType)
        for (type in listOf(TypeDef.OBJECT, TypeDef.variable("T"))) {
            for (nan in listOf(ExpressionDef.Constant(TypeDef.OBJECT, Double.NaN), ExpressionDef.Constant(box, Double.NaN))) {
                assertEquals(ClassCastException::class.java,
                    comparisonOutcome("ComparedString", type, "a") { it.cast(box).equalsStructurally(nan) }, "$type and $nan")
            }
        }
    }

    /** The null an element of an array or the result of a method holds passes its cast, as it does in Java. */
    @Test
    fun nullPassesTheCastOfAComparedValue() {
        val box = TypeDef.of(Double::class.javaObjectType)
        val nan = ExpressionDef.Constant(TypeDef.OBJECT, Double.NaN)
        val elements = mapOf(null to false, Double.NaN to true, 1.5 to false, "a" to ClassCastException::class.java)
        for ((element, expected) in elements) {
            assertEquals(expected, comparisonOutcome("ElementWithConstant", TypeDef.OBJECT.array(), arrayOf<Any?>(element)) {
                it.arrayElement(0).cast(box).equalsStructurally(nan) })
            assertEquals(expected, comparisonOutcome("ConstantWithElement", TypeDef.OBJECT.array(), arrayOf<Any?>(element)) {
                nan.equalsStructurally(it.arrayElement(0).cast(box)) })
            assertEquals(expected, comparisonOutcome("ResultWithConstant", TypeDef.of(Map::class.java), mapOf("a" to element)) {
                it.invoke("get", TypeDef.OBJECT, ExpressionDef.constant("a")).cast(box).equalsStructurally(nan) })
            assertEquals(expected, comparisonOutcome("VariableWithConstant", TypeDef.variable("T"), element) {
                it.cast(box).equalsStructurally(nan) })
            assertEquals(expected, comparisonOutcome("ConditionalWithConstant", TypeDef.OBJECT.array(), arrayOf<Any?>(element)) {
                ExpressionDef.trueValue().isTrue.doIfElse(it.arrayElement(0).cast(box), ExpressionDef.Constant(box, 1.0))
                    .equalsStructurally(nan) })
            assertEquals(expected, comparisonOutcome("SwitchWithNullResult", TypeDef.OBJECT.array(), arrayOf<Any?>(element)) {
                ExpressionDef.constant(1).asExpressionSwitch(box,
                    mapOf(ExpressionDef.constant(1) to it.arrayElement(0).cast(box)), ExpressionDef.Constant(box, 1.0))
                    .equalsStructurally(nan) })
        }
    }

    /** A conditional of constants typed as a supertype is cast to the narrower class it is written to. */
    @Test
    fun conditionalOfASupertypeIsWrittenToANarrowerClass() {
        val integer = TypeDef.of(Int::class.javaObjectType)
        val value = conditional(TypeDef.of(Number::class.java), 5, 7)
        val field = FieldDef.builder("field", integer).addModifiers(Modifier.PRIVATE).build()
        val same = MethodDef.builder("same").addModifiers(Modifier.PUBLIC).addParameter("p0", integer).returns(integer)
            .build { _, parameters -> parameters[0].returning() }
        val written = { className: String, body: (VariableDef.This) -> StatementDef ->
            outcomeOf {
                invokeRun(ClassDef.builder("test.$className").addModifiers(Modifier.PUBLIC).addField(field).addMethod(same)
                    .addMethod(MethodDef.builder("run").addModifiers(Modifier.PUBLIC).returns(TypeDef.OBJECT)
                        .build { self, _ -> body(self) }).build())
            }
        }
        assertEquals(5, written("NarrowerLocal") { VariableDef.Local("local", integer).let { local ->
            StatementDef.multi(local.defineAndAssign(value), local.assign(value), local.returning()) } })
        assertEquals(5, written("NarrowerField") { self ->
            StatementDef.multi(self.field(field).put(value), self.field(field).returning()) })
        assertEquals(5, written("NarrowerParameter") { self -> self.invoke(same, value).returning() })
        val strings = TypeDef.STRING.array()
        assertEquals("a", written("NarrowerArray") { VariableDef.Local("local", strings).let { local ->
            StatementDef.multi(local.defineAndAssign(conditional(TypeDef.OBJECT, arrayOf("a"), arrayOf("b"))), local.arrayElement(0).returning()) } })
        assertEquals(Array<Array<String>>::class.java, written("ArrayOfAnotherRank") {
            VariableDef.Local("local", TypeDef.OBJECT.array()).let { local -> StatementDef.multi(
                local.defineAndAssign(ExpressionDef.Constant(TypeDef.OBJECT, arrayOf(arrayOf("a")))), local.invokeGetClass().returning()) } })
        assertEquals(1, written("NarrowerLambda") {
            TypeDef.parameterized(Supplier::class.java, strings).getLambda()
                .implement { _, _ -> conditional(TypeDef.of(Cloneable::class.java), arrayOf("a"), arrayOf("b", "c")).returning() }
                .invoke("get", TypeDef.OBJECT).cast(strings).arrayElement(0).equalsStructurally(ExpressionDef.constant("a"))
                .doIfElse(ExpressionDef.constant(1), ExpressionDef.constant(0)).returning() })
        assertEquals(0, written("NarrowerCompiledParameter") {
            ExpressionDef.Constant(integer, 5).invoke("compareTo", listOf(integer), TypeDef.Primitive.INT, listOf(value)).returning() })
    }

    /** A constant typed as a type variable the source declares is written as one, and unboxed and cast from it. */
    @Test
    fun constantOfADeclaredTypeVariable() {
        val variable = TypeDef.variable("T")
        val five = ExpressionDef.Constant(variable, 5)
        val conditional = conditional(variable, 5, 7)
        val written = { className: String, type: TypeDef, body: (VariableDef.This) -> StatementDef ->
            outcomeOf {
                invokeRun(ClassDef.builder("test.$className").addModifiers(Modifier.PUBLIC).addTypeVariable(variable)
                    .addField(FieldDef.builder("field", variable).addModifiers(Modifier.PRIVATE).build())
                    .addMethod(MethodDef.builder("run").addModifiers(Modifier.PUBLIC).returns(type).build { self, _ -> body(self) }).build())
            }
        }
        assertEquals(5, written("ReturnedVariable", variable) { five.returning() })
        assertEquals(5, written("ConditionalVariable", variable) { conditional.returning() })
        assertEquals(5, written("UnboxedVariable", TypeDef.Primitive.INT) { conditional.returning() })
        assertEquals(5, written("VariableAsAnObject", TypeDef.OBJECT) { conditional.returning() })
        assertEquals(Int::class.javaObjectType, written("ClassOfAVariable", TypeDef.OBJECT) { conditional.invokeGetClass().returning() })
        assertEquals(5, written("AssignedVariable", variable) { self ->
            self.field("field", variable).let { field -> StatementDef.multi(field.put(five), field.returning()) } })
        assertEquals(5, written("ObjectAsAVariable", TypeDef.OBJECT) { VariableDef.Local("local", variable).let { local ->
            StatementDef.multi(local.defineAndAssign(conditional(TypeDef.OBJECT, 5, 7)), local.cast(TypeDef.OBJECT).returning()) } })
        assertEquals(5, written("VariableOfALambda", variable) {
            TypeDef.parameterized(Supplier::class.java, variable).getLambda().implement { _, _ -> five.returning() }.invoke("get", variable).returning() })
        assertEquals(5, written("YieldedVariable", variable) {
            ExpressionDef.constant(1).asExpressionSwitch(variable, mapOf(ExpressionDef.constant(1) to ExpressionDef.SwitchYieldCase(variable,
                StatementDef.multi(ExpressionDef.trueValue().isTrue.doIf(five.returning()), ExpressionDef.Constant(variable, 6).returning()))), five).returning() })
    }

    /** The block of a case that yields is not a call of a `run` the class declares. */
    @Test
    fun yieldInAClassThatDeclaresRun() {
        val result = TypeDef.variable("R")
        val one = ExpressionDef.constant(1)
        val written = { className: String, type: TypeDef, value: ExpressionDef ->
            invokeRun(ClassDef.builder("test.$className").addModifiers(Modifier.PUBLIC)
                .addMethod(MethodDef.builder("run").addModifiers(Modifier.PRIVATE).addTypeVariable(result)
                    .addParameter("block", TypeDef.parameterized(Supplier::class.java, result)).returns(result)
                    .build { _, _ -> ClassTypeDef.of(IllegalStateException::class.java).instantiate().doThrow() })
                .addMethod(MethodDef.builder("run").addModifiers(Modifier.PUBLIC).returns(type).build { _, _ -> value.returning() }).build())
        }
        assertEquals(5L, written("ConvertedYield", TypeDef.Primitive.LONG, one.asExpressionSwitch(TypeDef.Primitive.LONG,
            mapOf(one to ExpressionDef.SwitchYieldCase(TypeDef.Primitive.INT, ExpressionDef.constant(5).returning())), ExpressionDef.constant(6L))))
        assertEquals(5, written("EarlyYield", TypeDef.OBJECT, yieldingSwitch(StatementDef.multi(
            ExpressionDef.trueValue().isTrue.doIf(ExpressionDef.Constant(TypeDef.OBJECT, 5).returning()),
            ExpressionDef.Constant(TypeDef.OBJECT, 7).returning()))))
        assertEquals(5, written("EarlyYieldOfAnInt", TypeDef.Primitive.INT, one.asExpressionSwitch(TypeDef.Primitive.INT,
            mapOf(one to ExpressionDef.SwitchYieldCase(TypeDef.Primitive.INT, StatementDef.multi(
                ExpressionDef.trueValue().isTrue.doIf(ExpressionDef.constant(5).returning()), ExpressionDef.constant(7).returning()))),
            ExpressionDef.constant(6))))
    }

    /** A character a switch selects is unboxed as one and converted, and a null it selects fails. */
    @Test
    fun switchOfABoxAndANullIsUnboxed() {
        val character = TypeDef.of(Char::class.javaObjectType)
        val selected = { className: String, selector: Int ->
            outcomeOf {
                invokeRun(ClassDef.builder("test.$className").addModifiers(Modifier.PUBLIC)
                    .addMethod(MethodDef.builder("run").addModifiers(Modifier.PUBLIC).addParameter("p0", TypeDef.Primitive.INT)
                        .returns(TypeDef.Primitive.INT).build { _, parameters ->
                            parameters[0].asExpressionSwitch(character,
                                mapOf(ExpressionDef.constant(1) to ExpressionDef.Constant(character, 'A')), ExpressionDef.nullValue()).returning() })
                    .build(), selector)
            }
        }
        assertEquals("65", outcomeOf {
            invokeRun(ClassDef.builder("test.SelectedArgument").addModifiers(Modifier.PUBLIC)
                .addMethod(MethodDef.builder("run").addModifiers(Modifier.PUBLIC).returns(TypeDef.STRING).build { _, _ ->
                    TypeDef.STRING.invokeStatic("valueOf", listOf(TypeDef.Primitive.INT), TypeDef.STRING, ExpressionDef.trueValue().isTrue
                        .doIfElse(ExpressionDef.Constant(character, 'A'), ExpressionDef.Constant(character, null))).returning() })
                .build())
        })
        assertEquals(65, selected("SelectedCharacter", 1))
        assertEquals(NullPointerException::class.java, selected("SelectedNull", 2))
    }

    /** An argument is not cast to a nullable type, which a Java method that declares its parameter not null does not take. */
    @Test
    fun castOfAnArgumentIsNotNullable() {
        val capitalized = { value: ExpressionDef ->
            ClassTypeDef.of(NameUtils::class.java).invokeStatic("capitalize", listOf(TypeDef.STRING), TypeDef.STRING, value)
                .equalsStructurally(ExpressionDef.Constant(TypeDef.OBJECT, "Abc"))
        }
        assertEquals(true, comparisonOutcome("ElementAsArgument", TypeDef.OBJECT.array(), arrayOf<Any?>("abc")) {
            capitalized(it.arrayElement(0).cast(TypeDef.STRING)) })
        assertEquals(true, comparisonOutcome("VariableAsArgument", TypeDef.variable("T"), "abc") {
            capitalized(it.cast(TypeDef.STRING)) })
        assertEquals(true, comparisonOutcome("ConditionalAsArgument", TypeDef.OBJECT.array(), arrayOf<Any?>("abc")) {
            capitalized(ExpressionDef.trueValue().isTrue.doIfElse(it.arrayElement(0).cast(TypeDef.STRING), ExpressionDef.constant("b"))) })
        assertEquals(true, comparisonOutcome("SwitchAsArgument", TypeDef.OBJECT.array(), arrayOf<Any?>("abc")) {
            capitalized(ExpressionDef.constant(1).asExpressionSwitch(TypeDef.STRING,
                mapOf(ExpressionDef.constant(1) to it.arrayElement(0).cast(TypeDef.STRING)), ExpressionDef.constant("b"))) })
    }

    /** What a comparison of the parameter of a method returns or throws. The method declares the type variable `T`. */
    private fun comparisonOutcome(className: String, type: TypeDef, argument: Any?, comparison: (VariableDef) -> ExpressionDef): Any? {
        val method = MethodDef.builder("run").addModifiers(Modifier.PUBLIC).returns(TypeDef.Primitive.BOOLEAN)
            .addTypeVariable(TypeDef.variable("T")).addParameter("p0", type)
            .build { _, parameters -> comparison(parameters[0]).returning() }
        return outcomeOf {
            invokeRun(ClassDef.builder("test.$className").addModifiers(Modifier.PUBLIC).addMethod(method).build(), argument)
        }
    }

    /** The literal of a constant typed as an `Object` is not of the type Kotlin knows the other value as. */
    @Test
    fun constantOfASupertypeIsComparedAsItsOwnClass() {
        val five = ExpressionDef.Constant(TypeDef.OBJECT, 5)
        val long = ClassTypeDef.of(Long::class.javaObjectType)
        val equal = { className: String, argument: Any, comparison: (ExpressionDef) -> ExpressionDef ->
            runMethod("test.$className", TypeDef.Primitive.BOOLEAN, listOf(TypeDef.OBJECT), argument) { _, parameters ->
                comparison(parameters[0]).returning()
            }
        }
        // Kotlin makes a Long of a 5 compared with one
        assertEquals(false, equal("CheckedLong", 5L) { it.instanceOf(long).and(it.equalsStructurally(five).isTrue) })
        // And compares no String with an Int
        assertEquals(false, equal("CastString", "a") { it.cast(TypeDef.STRING).equalsStructurally(five) })
        assertEquals(true, equal("SameInteger", 5) { it.equalsStructurally(five) })
    }

    /** Only a `Character` is unboxed to a `char`, and only a number to an `int`: another constant fails the cast. */
    @Test
    fun constantOfASupertypeIsUnboxedAsItsType() {
        val number = ExpressionDef.Constant(TypeDef.OBJECT, 65)
        val character = ExpressionDef.Constant(TypeDef.OBJECT, 'c')
        assertEquals(ClassCastException::class.java, outcomeOf {
            runMethod("test.NumberAsChar", TypeDef.Primitive.CHAR, listOf()) { _, _ -> number.cast(TypeDef.Primitive.CHAR).returning() } })
        assertEquals(ClassCastException::class.java, outcomeOf {
            runMethod("test.CharAsInt", TypeDef.Primitive.INT, listOf()) { _, _ -> character.cast(TypeDef.Primitive.INT).returning() } })
    }

    /**
     * A string constant keeps its characters wherever it is written: returned, in an array, as the initializer of a
     * field and in an annotation, as a value, in an array and in a nested annotation. A source file has no encoding for
     * an unpaired surrogate, so compiling it proves that the literal escapes one.
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("strings")
    fun stringConstantKeepsItsCharacters(value: String) {
        val constant = ExpressionDef.constant(value)
        val text = AnnotationDef.builder(ClassTypeDef.of("test.Text")).addMember("value", value).build()
        val annotation = AnnotationDef.builder(ClassTypeDef.of("test.Texts")).addMember("value", value)
            .addMember("array", listOf(value, "other")).addMember("nested", text).build()
        val definition = ClassDef.builder("test.StringConstant").addModifiers(Modifier.PUBLIC).addAnnotation(annotation)
            .addField(FieldDef.builder("FIELD", TypeDef.STRING).addModifiers(Modifier.PUBLIC, Modifier.STATIC, Modifier.FINAL)
                .initializer(constant).build())
            .addMethod(MethodDef.builder("returned").addModifiers(Modifier.PUBLIC).returns(TypeDef.STRING)
                .build { _, _ -> constant.returning() })
            .addMethod(MethodDef.builder("inAnArray").addModifiers(Modifier.PUBLIC).returns(TypeDef.STRING.array())
                .build { _, _ -> ExpressionDef.constant(arrayOf(value)).returning() })
            .build()
        val annotations = """
            package test
            annotation class Text(val value: String)
            annotation class Texts(val value: String, val array: Array<String>, val nested: Text)
            """
        compileAndLoad(render(definition), annotations).use { loader ->
            val cls = loader.loadClass(definition.name)
            val instance = newInstance(loader, definition)
            assertEquals(value, cls.getMethod("returned").invoke(instance))
            assertArrayEquals(arrayOf(value), cls.getMethod("inAnArray").invoke(instance) as Array<*>)
            assertEquals(value, cls.getField("FIELD").get(null))
            val texts = cls.annotations.first { it.annotationClass.java.name == "test.Texts" }
            assertEquals(value, memberOf(texts, "value"))
            assertArrayEquals(arrayOf(value, "other"), memberOf(texts, "array") as Array<*>)
            assertEquals(value, memberOf(memberOf(texts, "nested") as Annotation, "value"))
        }
    }

    /** The default of an annotation member is a constant too: a string, an array of strings and a nested annotation. */
    @ParameterizedTest(name = "{0}")
    @MethodSource("strings")
    fun stringDefaultOfAnAnnotationMemberKeepsItsCharacters(value: String) {
        val text = ClassTypeDef.of("test.Text")
        val definition = AnnotationObjectDef.builder("test.Defaults").addModifiers(Modifier.PUBLIC)
            .addMember(AnnotationMemberDef.builder("value", TypeDef.STRING).withDefault(ExpressionDef.constant(value)).build())
            .addMember(AnnotationMemberDef.builder("array", TypeDef.STRING.array())
                .withDefault(ExpressionDef.constant(arrayOf(value, "other"))).build())
            .addMember(AnnotationMemberDef.builder("nested", text)
                .withDefault(AnnotationDef.builder(text).addMember("value", value).build()).build())
            .build()
        val annotated = "package test\n\nannotation class Text(val value: String)\n\n@Defaults\nclass Annotated"
        compileAndLoad(render(definition), annotated).use { loader ->
            val defaults = loader.loadClass("test.Annotated").annotations.first { it.annotationClass.java.name == definition.name }
            assertEquals(value, memberOf(defaults, "value"))
            assertArrayEquals(arrayOf(value, "other"), memberOf(defaults, "array") as Array<*>)
            assertEquals(value, memberOf(memberOf(defaults, "nested") as Annotation, "value"))
        }
    }

    private fun memberOf(annotation: Annotation, name: String): Any? =
        annotation.annotationClass.java.getMethod(name).invoke(annotation)

    /** A constant expression returned from the method `run` of the class `test.<className>`. */
    data class ConstantCase(
        val description: String,
        val className: String,
        val returns: TypeDef,
        val value: ExpressionDef,
        val expected: Any
    ) {
        override fun toString() = description
    }

    /** A comparison of a parameter typed as an `Object` with a `NaN` typed as one. */
    class Comparison(val className: String, val of: (ExpressionDef, ExpressionDef) -> ExpressionDef) {
        override fun toString() = className
    }

    /** A constant returned from the method `run` of the class `test.<className>AsASupertype`. */
    data class SupertypeCase(val className: String, val type: TypeDef, val value: Any) {
        override fun toString() = className
    }

    object Overloads {
        @JvmStatic fun pick(value: Any?): String = "Object"
        @JvmStatic fun pick(value: CharSequence): String = "CharSequence"
        @JvmStatic fun pick(value: String): String = "String"
        @JvmStatic fun pick(value: Long): String = "long"
        @JvmStatic fun pick(value: Comparable<*>): String = "Comparable"
    }

    enum class WithBody {
        /** Of an anonymous subclass of the enum. */
        CONSTANT {
            override fun toString() = "body"
        }
    }

    companion object {
        @JvmStatic
        fun returnedConstants() = listOf(
            ConstantCase("a byte constant returned as an Object boxes as a Byte, not an Int",
                "SmallByteConstant", TypeDef.OBJECT, TypeDef.Primitive.BYTE.constant(5.toByte()), 5.toByte()),
            ConstantCase("a short constant returned as an Object boxes as a Short, not an Int",
                "SmallShortConstant", TypeDef.OBJECT, TypeDef.Primitive.SHORT.constant(5.toShort()), 5.toShort()),
            ConstantCase("a byte constant cast to Object boxes as a Byte",
                "ByteConstantBox", TypeDef.OBJECT, ExpressionDef.primitiveConstant(5.toByte()).cast(TypeDef.OBJECT), 5.toByte()),
            // Long.hashCode(-1L) is 0; Kotlin reads -1L.hashCode() as -(1L.hashCode())
            ConstantCase("a negative constant receiver is parenthesized, not read as -(1L.hashCode())",
                "NegativeReceiver", TypeDef.Primitive.INT, ExpressionDef.constant(-1L).invokeHashCode(), 0),
            ConstantCase("Long.MIN_VALUE compiles, although its magnitude is no Long literal",
                "LongMinValue", TypeDef.Primitive.LONG, ExpressionDef.constant(Long.MIN_VALUE), Long.MIN_VALUE),
            ConstantCase("an int constant of a character is its code, not the bare character: return a",
                "IntOfChar", TypeDef.Primitive.INT, TypeDef.Primitive.INT.constant('a'), 97),
            ConstantCase("an Integer constant of a character is its code",
                "IntegerOfChar", TypeDef.OBJECT, ExpressionDef.Constant(TypeDef.Primitive.INT_WRAPPER, 'a'), 97),
            ConstantCase("a long constant of a character is its code, not aL",
                "LongOfChar", TypeDef.Primitive.LONG, TypeDef.Primitive.LONG.constant('a'), 97L),
            ConstantCase("a double constant of a character is its code",
                "DoubleOfChar", TypeDef.Primitive.DOUBLE, TypeDef.Primitive.DOUBLE.constant('a'), 97.0),
            ConstantCase("a byte constant beyond the range of a byte is narrowed, not the Int 300",
                "ByteOfInt", TypeDef.Primitive.BYTE, TypeDef.Primitive.BYTE.constant(300), 44.toByte()),
            ConstantCase("a byte constant beyond the range of a byte is narrowed before it is widened",
                "WidenedByteOfInt", TypeDef.Primitive.INT, TypeDef.Primitive.BYTE.constant(300), 44),
            ConstantCase("a short constant beyond the range of a short is narrowed",
                "ShortOfInt", TypeDef.Primitive.SHORT, TypeDef.Primitive.SHORT.constant(70000), 4464.toShort()),
            ConstantCase("an int constant of a long is narrowed, not the Long 3000000000",
                "IntOfLong", TypeDef.Primitive.INT, TypeDef.Primitive.INT.constant(3000000000L), -1294967296),
            ConstantCase("a long constant of a double is truncated, not 1.5L",
                "LongOfDouble", TypeDef.Primitive.LONG, TypeDef.Primitive.LONG.constant(1.5), 1L),
            ConstantCase("a double constant of a float is the value of the float, not the double of its digits",
                "DoubleOfFloat", TypeDef.Primitive.DOUBLE, TypeDef.Primitive.DOUBLE.constant(0.1f), 0.1f.toDouble()),
            ConstantCase("a constant of an annotated int is a literal of the int",
                "AnnotatedInt", TypeDef.Primitive.INT, ExpressionDef.Constant(annotated(TypeDef.Primitive.INT), 'a'), 97),
            ConstantCase("a constant of an annotated Long is a literal of the Long",
                "AnnotatedLong", TypeDef.OBJECT, ExpressionDef.Constant(annotated(TypeDef.Primitive.LONG_WRAPPER), 'a'), 97L),
            ConstantCase("a constant of an annotated String is quoted",
                "AnnotatedString", TypeDef.STRING, ExpressionDef.Constant(annotated(TypeDef.STRING), "abc"), "abc"),
            ConstantCase("a middle dot is no space, which KotlinPoet writes it as",
                "MiddleDotChar", TypeDef.Primitive.CHAR, ExpressionDef.constant('\u00b7'), '\u00b7'),
            ConstantCase("a white diamond is a character, not the place to wrap a line KotlinPoet takes it for",
                "WhiteDiamondChar", TypeDef.Primitive.CHAR, ExpressionDef.constant('\u2662'), '\u2662')
        )

        @JvmStatic
        fun comparisonsWithNaN(): List<Comparison> {
            val box = ClassTypeDef.of(Double::class.javaObjectType)
            return listOf(
                Comparison("CastWithConstant") { value, nan -> value.cast(box).equalsStructurally(nan) },
                Comparison("ConstantWithCast") { value, nan -> nan.equalsStructurally(value.cast(box)) },
                Comparison("NotDifferentFromConstant") { value, nan ->
                    value.cast(box).notEqualsStructurally(nan).isFalse },
                Comparison("CheckedWithConstant") { value, nan ->
                    value.instanceOf(box).and(value.equalsStructurally(nan).isTrue) },
                Comparison("SwitchWithConstant") { value, nan ->
                    // Both results are doubles, which tells Kotlin the type of a switch typed as an Object
                    value.equalsStructurally(ExpressionDef.constant(1).asExpressionSwitch(TypeDef.OBJECT,
                        mapOf(ExpressionDef.constant(1) to ExpressionDef.Constant(box, Double.NaN)), ExpressionDef.Constant(box, 1.0)))
                        .and(ExpressionDef.constant(1).asExpressionSwitch(TypeDef.OBJECT,
                            mapOf(ExpressionDef.constant(1) to ExpressionDef.Constant(box, Double.NaN)), ExpressionDef.Constant(box, 1.0))
                            .equalsStructurally(nan).isTrue) }
            )
        }

        /** Constants of a type that is a supertype of the class of their value, which tells the literal. */
        @JvmStatic
        fun supertypeConstants() = listOf(
            SupertypeCase("String", TypeDef.OBJECT, "abc"),
            SupertypeCase("StringOfSeveralLines", TypeDef.OBJECT, "a\r\nb \$x\n"),
            SupertypeCase("StringAsCharSequence", TypeDef.of(CharSequence::class.java), "abc"),
            SupertypeCase("StringAsNullableObject", TypeDef.OBJECT.makeNullable(), "abc"),
            SupertypeCase("StringAsAnnotatedObject", annotated(TypeDef.OBJECT), "abc"),
            SupertypeCase("StringAsVariable", TypeDef.variable("T"), "abc"),
            SupertypeCase("Character", TypeDef.OBJECT, 'c'),
            SupertypeCase("QuoteAsComparable", TypeDef.of(Comparable::class.java), '\''),
            SupertypeCase("Boolean", TypeDef.OBJECT, true),
            SupertypeCase("Integer", TypeDef.OBJECT, 5),
            SupertypeCase("SmallestInteger", TypeDef.of(Number::class.java), Int.MIN_VALUE),
            SupertypeCase("Long", TypeDef.OBJECT, 5L),
            SupertypeCase("LongAsNumber", TypeDef.of(Number::class.java), -5L),
            SupertypeCase("SmallestLong", TypeDef.OBJECT, Long.MIN_VALUE),
            SupertypeCase("LongAsComparableOfLong", TypeDef.parameterized(Comparable::class.java, Long::class.javaObjectType), 5L),
            SupertypeCase("Float", TypeDef.OBJECT, 1.5f),
            SupertypeCase("FloatAsNumber", TypeDef.of(Number::class.java), Float.NaN),
            SupertypeCase("Double", TypeDef.OBJECT, 2.0),
            SupertypeCase("InfiniteDouble", TypeDef.of(Number::class.java), Double.NEGATIVE_INFINITY),
            SupertypeCase("Byte", TypeDef.OBJECT, (-5).toByte()),
            SupertypeCase("ByteAsNumber", TypeDef.of(Number::class.java), 5.toByte()),
            SupertypeCase("Short", TypeDef.OBJECT, 5.toShort()),
            SupertypeCase("ShortAsNumber", TypeDef.of(Number::class.java), (-5).toShort()),
            SupertypeCase("Class", TypeDef.OBJECT, List::class.java),
            SupertypeCase("ClassAsClass", TypeDef.CLASS, String::class.java),
            SupertypeCase("ClassOfAPrimitive", TypeDef.OBJECT, Int::class.javaPrimitiveType!!),
            SupertypeCase("ClassOfABox", TypeDef.OBJECT, Int::class.javaObjectType),
            SupertypeCase("ClassOfVoid", TypeDef.OBJECT, Void.TYPE),
            SupertypeCase("ClassOfVoidAsClass", TypeDef.CLASS, Void.TYPE),
            SupertypeCase("ClassOfAnArray", TypeDef.OBJECT, Array<IntArray>::class.java),
            SupertypeCase("ClassOfANestedClass", TypeDef.OBJECT, Map.Entry::class.java),
            SupertypeCase("Enum", TypeDef.OBJECT, Thread.State.NEW),
            SupertypeCase("EnumConstantWithABody", TypeDef.of(Comparable::class.java), WithBody.CONSTANT),
            SupertypeCase("PrimitiveArray", TypeDef.OBJECT, byteArrayOf(1, -2)),
            SupertypeCase("Array", TypeDef.OBJECT, arrayOf("a", "\$b")),
            SupertypeCase("ArrayOfPrimitiveArrays", TypeDef.OBJECT, arrayOf(longArrayOf(1), longArrayOf(-2, 3))),
            SupertypeCase("ArrayOfArrays", TypeDef.OBJECT, arrayOf(arrayOf("a"), arrayOf("\$b", "c"))),
            SupertypeCase("ArrayOfItsOwnType", TypeDef.STRING.array(3), arrayOf(arrayOf(arrayOf("a")), arrayOf())),
            SupertypeCase("ArrayOfObjects", TypeDef.OBJECT, arrayOf("a", 'c', 1L, 2f, 3.toByte(), String::class.java, Thread.State.NEW)),
            SupertypeCase("ArrayAsObjects", TypeDef.OBJECT.array(), arrayOf<Any>("a", 'c', 1L)),
            SupertypeCase("StringArrayAsObjects", TypeDef.OBJECT.array(), arrayOf("a")),
            SupertypeCase("ArrayOfPrimitiveArraysAsObjects", TypeDef.OBJECT.array(), arrayOf(longArrayOf(1))),
            SupertypeCase("ArrayOfNull", TypeDef.OBJECT, arrayOf<String?>(null)),
            SupertypeCase("StringArrayWithNullAsObjects", TypeDef.OBJECT.array(), arrayOf("a", null)),
            SupertypeCase("ArrayWithNullRow", TypeDef.OBJECT, arrayOf(null, intArrayOf(1))),
            SupertypeCase("ArrayOfItsOwnTypeWithNull", TypeDef.STRING.array(2), arrayOf(null, arrayOf("a", null)))
        )

        @JvmStatic
        fun supertypeConstantCalls() = listOf(
            ConstantCase("a string typed as an Object is passed as one",
                "StringOverload", TypeDef.STRING, pick(ExpressionDef.Constant(TypeDef.OBJECT, "abc")), "Object"),
            ConstantCase("a string typed as a CharSequence is passed as one",
                "CharSequenceOverload", TypeDef.STRING,
                pick(ExpressionDef.Constant(TypeDef.of(CharSequence::class.java), "abc")), "CharSequence"),
            ConstantCase("a negative long typed as an Object is passed as one",
                "LongOverload", TypeDef.STRING, pick(ExpressionDef.Constant(TypeDef.OBJECT, -5L)), "Object"),
            ConstantCase("a conditional of constants typed as Objects is passed as one",
                "ConditionalOverload", TypeDef.STRING,
                pick(ExpressionDef.trueValue().isTrue.doIfElse(
                    ExpressionDef.Constant(TypeDef.OBJECT, "a"), ExpressionDef.Constant(TypeDef.OBJECT, "b"))), "Object"),
            ConstantCase("the class of a long typed as an Object is Long",
                "ClassOfLong", TypeDef.OBJECT, ExpressionDef.Constant(TypeDef.OBJECT, 5L).invokeGetClass(), Long::class.javaObjectType),
            ConstantCase("getClass called on an int typed as a Number is Integer",
                "GetClassOfInt", TypeDef.OBJECT,
                ExpressionDef.Constant(TypeDef.of(Number::class.java), 5).invoke("getClass", TypeDef.CLASS), Int::class.javaObjectType),
            ConstantCase("an int and a long typed as Objects are no equal values, which Kotlin does not compare",
                "UnrelatedEquality", TypeDef.Primitive.BOOLEAN,
                ExpressionDef.Constant(TypeDef.OBJECT, 5).equalsStructurally(ExpressionDef.Constant(TypeDef.OBJECT, 5L)), false),
            ConstantCase("two NaN typed as Objects are equal boxes, not unequal numbers",
                "NaNEquality", TypeDef.Primitive.BOOLEAN,
                ExpressionDef.Constant(TypeDef.OBJECT, Float.NaN).equalsStructurally(ExpressionDef.Constant(TypeDef.OBJECT, Float.NaN)), true),
            ConstantCase("the zeros typed as Numbers are different boxes, not equal numbers",
                "ZeroInequality", TypeDef.Primitive.BOOLEAN,
                ExpressionDef.Constant(TypeDef.of(Number::class.java), -0.0)
                    .notEqualsStructurally(ExpressionDef.Constant(TypeDef.of(Number::class.java), 0.0)), true),
            ConstantCase("an int and a string typed as Objects are not the same, which Kotlin does not compare",
                "UnrelatedIdentity", TypeDef.Primitive.BOOLEAN,
                ExpressionDef.Constant(TypeDef.OBJECT, 5).equalsReferentially(ExpressionDef.Constant(TypeDef.OBJECT, "a")), false),
            ConstantCase("a conditional of strings typed as Objects is no Long, which Kotlin does not compare",
                "UnrelatedConditional", TypeDef.Primitive.BOOLEAN,
                ExpressionDef.trueValue().isTrue.doIfElse(
                    ExpressionDef.Constant(TypeDef.OBJECT, "a"), ExpressionDef.Constant(TypeDef.OBJECT, "b"))
                    .equalsStructurally(ExpressionDef.Constant(TypeDef.OBJECT, 5L)), false),
            ConstantCase("a string typed as an Object is no Long, which Kotlin does not check",
                "UnrelatedInstanceOf", TypeDef.Primitive.BOOLEAN,
                ExpressionDef.Constant(TypeDef.OBJECT, "a").instanceOf(ClassTypeDef.of(Long::class.javaObjectType)), false),
            ConstantCase("an int typed as an Object is converted to the long it is passed as",
                "LongArgument", TypeDef.STRING, hex(ExpressionDef.Constant(TypeDef.OBJECT, 5)), "5"),
            ConstantCase("a short typed as a Number is converted to the long it is passed as",
                "LongArgumentOfNumber", TypeDef.STRING, hex(ExpressionDef.Constant(TypeDef.of(Number::class.java), 5.toShort())), "5"),
            ConstantCase("a long typed as a Number is converted to the int it is returned as",
                "IntOfNumber", TypeDef.Primitive.INT, ExpressionDef.Constant(TypeDef.of(Number::class.java), 5L), 5),
            ConstantCase("a conditional of a long typed as a Comparable is converted to the int it is returned as",
                "IntOfComparable", TypeDef.Primitive.INT, conditional(TypeDef.of(java.lang.Comparable::class.java), 5L, 6), 5),
            ConstantCase("a conditional of numbers is converted to the long it is passed as",
                "LongArgumentOfConditional", TypeDef.STRING, hex(conditional(TypeDef.of(Number::class.java), 5.toShort(), 2.5)), "5"),
            ConstantCase("the first number of a conditional does not tell its type, which intValue() converts",
                "IntValueOfConditional", TypeDef.Primitive.INT,
                conditional(TypeDef.of(Number::class.java), 5, 2.5).invoke("intValue", TypeDef.Primitive.INT), 5),
            ConstantCase("an int typed as an Object is no long because the other result of the conditional is one",
                "ClassOfConditionalInt", TypeDef.OBJECT, conditional(TypeDef.OBJECT, 5, 6L).invokeGetClass(), Int::class.javaObjectType),
            ConstantCase("a conditional of a long typed as an Object and a null is no Integer, which Kotlin does not compare",
                "ConditionalNullEquality", TypeDef.Primitive.BOOLEAN,
                ExpressionDef.trueValue().isTrue.doIfElse(ExpressionDef.Constant(TypeDef.OBJECT, 6L), ExpressionDef.nullValue())
                    .equalsStructurally(ExpressionDef.Constant(TypeDef.OBJECT, 5)), false),
            ConstantCase("a conditional of doubles typed as Numbers is narrowed to the byte it is returned as",
                "ByteOfDoubles", TypeDef.Primitive.BYTE, conditional(TypeDef.of(Number::class.java), 1.5, 2.5), 1.toByte()),
            ConstantCase("a float typed as a Number is narrowed to the short it is cast to",
                "ShortOfFloat", TypeDef.Primitive.SHORT,
                ExpressionDef.Constant(TypeDef.of(Number::class.java), 2.5f).cast(TypeDef.Primitive.SHORT), 2.toShort()),
            ConstantCase("a conditional nested in another does not tell the type of both, which intValue() converts",
                "IntValueOfNested", TypeDef.Primitive.INT,
                ExpressionDef.trueValue().isTrue.doIfElse(conditional(TypeDef.of(Number::class.java), 5, 6),
                    ExpressionDef.Constant(TypeDef.of(Number::class.java), 2.5)).invoke("intValue", TypeDef.Primitive.INT), 5),
            ConstantCase("a conditional of ints nested in another is no long because the other result is one",
                "ClassOfNestedInts", TypeDef.OBJECT,
                ExpressionDef.trueValue().isTrue.doIfElse(conditional(TypeDef.OBJECT, 5, 6), ExpressionDef.Constant(TypeDef.OBJECT, 6L))
                    .invokeGetClass(), Int::class.javaObjectType),
            ConstantCase("a number a case yields is converted to the int of the switch",
                "YieldedNumber", TypeDef.Primitive.INT,
                ExpressionDef.constant(1).asExpressionSwitch(TypeDef.Primitive.INT,
                    mapOf(ExpressionDef.constant(1) to ExpressionDef.SwitchYieldCase(TypeDef.of(Number::class.java),
                        ExpressionDef.Constant(TypeDef.of(Number::class.java), 5L).returning())), ExpressionDef.constant(6)), 5),
            ConstantCase("a conditional of ints typed as Numbers is an element of an array of Integers",
                "ConditionalElement", TypeDef.OBJECT,
                TypeDef.of(Int::class.javaObjectType).array().instantiate(conditional(TypeDef.of(Number::class.java), 5, 7)).arrayElement(0), 5),
            ConstantCase("a switch of an int typed as a Number and a null is unboxed to the int it is returned as",
                "NumberOrNull", TypeDef.Primitive.INT,
                ExpressionDef.constant(1).asExpressionSwitch(TypeDef.of(Number::class.java),
                    mapOf(ExpressionDef.constant(1) to ExpressionDef.Constant(TypeDef.of(Number::class.java), 5)), ExpressionDef.nullValue()), 5),
            ConstantCase("the class of a long typed as an Object and cast to it is that of the box",
                "ClassOfACast", TypeDef.OBJECT, ExpressionDef.Constant(TypeDef.OBJECT, 5L).cast(TypeDef.OBJECT).invokeGetClass(), Long::class.javaObjectType),
            ConstantCase("a conditional of booleans typed as Comparables is unboxed to the boolean it is returned as",
                "ConditionalBoolean", TypeDef.Primitive.BOOLEAN, conditional(TypeDef.of(Comparable::class.java), true, false), true),
            ConstantCase("an int typed as a Number and cast to it is converted to the long it is passed as",
                "CastToItsTypeAsLong", TypeDef.STRING,
                ClassTypeDef.of(Long::class.javaObjectType).invokeStatic("toHexString", listOf(TypeDef.Primitive.LONG), TypeDef.STRING,
                    ExpressionDef.Constant(TypeDef.of(Number::class.java), 5).cast(TypeDef.of(Number::class.java))), "5"),
            ConstantCase("a conditional of a string typed as an Object and a null is passed as an Object",
                "NullableOverload", TypeDef.STRING,
                pick(ExpressionDef.trueValue().isTrue.doIfElse(ExpressionDef.Constant(TypeDef.OBJECT, "abc"), ExpressionDef.nullValue())), "Object"),
            ConstantCase("a switch of longs typed as Objects that is a Long is passed as the Object the model has",
                "NestedLongOverload", TypeDef.STRING,
                pick(ExpressionDef.constant(1).asExpressionSwitch(TypeDef.OBJECT,
                    mapOf(ExpressionDef.constant(1) to ExpressionDef.constant(1).asExpressionSwitch(TypeDef.of(Long::class.javaObjectType),
                        mapOf(ExpressionDef.constant(1) to ExpressionDef.Constant(TypeDef.OBJECT, 5L)), ExpressionDef.Constant(TypeDef.OBJECT, 6L))),
                    ExpressionDef.Constant(TypeDef.of(Long::class.javaObjectType), 7L))), "Object"),
            ConstantCase("a null of a nested conditional of another type passes its cast",
                "NestedNull", TypeDef.OBJECT,
                ExpressionDef.trueValue().isTrue.doIfElse(
                    ExpressionDef.trueValue().isTrue.doIfElse(ExpressionDef.Constant(TypeDef.of(Number::class.java), null),
                        ExpressionDef.Constant(TypeDef.of(Number::class.java), 5L)),
                    ExpressionDef.Constant(TypeDef.OBJECT, "a")).equalsStructurally(ExpressionDef.Constant(TypeDef.OBJECT, 5L)), false),
            ConstantCase("an int a case yields is no long because the other result of the switch is one",
                "ClassOfYieldedInt", TypeDef.OBJECT,
                yieldingSwitch(ExpressionDef.Constant(TypeDef.OBJECT, 5).returning()).invokeGetClass(), Int::class.javaObjectType),
            ConstantCase("an int one of the returns of a case yields is no long",
                "ClassOfIntYieldedEarly", TypeDef.OBJECT,
                yieldingSwitch(StatementDef.multi(
                    ExpressionDef.trueValue().isTrue.doIf(ExpressionDef.Constant(TypeDef.OBJECT, 5).returning()),
                    ExpressionDef.Constant(TypeDef.OBJECT, 7).returning())).invokeGetClass(), Int::class.javaObjectType),
            ConstantCase("a conditional of longs typed as a Comparable of them is converted to the int it is returned as",
                "ComparableToInt", TypeDef.Primitive.INT,
                conditional(TypeDef.parameterized(Comparable::class.java, Long::class.javaObjectType), 5L, 6L), 5),
            ConstantCase("a double typed as a Comparable is passed as one",
                "ComparableOverload", TypeDef.STRING,
                pick(ExpressionDef.Constant(TypeDef.of(Comparable::class.java), 2.5)), "Comparable"),
            ConstantCase("an int typed as an Object is no long because the other result of the switch is one",
                "ClassOfSwitchInt", TypeDef.OBJECT,
                ExpressionDef.constant(1).asExpressionSwitch(TypeDef.OBJECT,
                    mapOf(ExpressionDef.constant(1) to ExpressionDef.Constant(TypeDef.OBJECT, 5)), ExpressionDef.Constant(TypeDef.OBJECT, 6L))
                    .invokeGetClass(), Int::class.javaObjectType)
        )

        private fun pick(value: ExpressionDef): ExpressionDef =
            ClassTypeDef.of(Overloads::class.java).invokeStatic("pick", listOf(value.type()), TypeDef.STRING, value)

        private fun conditional(type: TypeDef, value: Any, other: Any): ExpressionDef =
            ExpressionDef.trueValue().isTrue.doIfElse(ExpressionDef.Constant(type, value), ExpressionDef.Constant(type, other))

        /** A switch whose selected case yields from statements, and whose other result is a long. */
        private fun yieldingSwitch(statement: StatementDef): ExpressionDef =
            ExpressionDef.constant(1).asExpressionSwitch(TypeDef.OBJECT,
                mapOf(ExpressionDef.constant(1) to ExpressionDef.SwitchYieldCase(TypeDef.OBJECT, statement)),
                ExpressionDef.Constant(TypeDef.OBJECT, 6L))

        private fun hex(value: ExpressionDef): ExpressionDef =
            ClassTypeDef.of(Long::class.javaObjectType).invokeStatic("toHexString", listOf(TypeDef.Primitive.LONG), TypeDef.STRING, value)

        private fun annotated(type: TypeDef): TypeDef =
            type.annotated(AnnotationDef.builder(Deprecated::class.java).build()) as TypeDef

        @JvmStatic
        fun strings() = listOf(
            arguments(named("an unpaired high surrogate", "a\ud800b")),
            arguments(named("an unpaired low surrogate", "\udc00")),
            arguments(named("a surrogate pair", "ok \ud83d\ude00")),
            arguments(named("an unpaired surrogate and characters Kotlin escapes", "\$x \${y} \"q\" 's' \\ \t\u0001\ud800")),
            arguments(named("an unpaired surrogate and characters KotlinPoet replaces", "a b\u00b7c\u2662d\ud800")),
            arguments(named("an unpaired surrogate on several lines", "a\n\ud800\n")),
            arguments(named("a carriage return on several lines", "a\r\nb\rc\n")),
            arguments(named("a line break at the end", "a\nb\n")),
            arguments(named("several lines", "a\nb \$x \"q\"")),
            arguments(named("characters KotlinPoet replaces", "a b\u00b7c\u2662d"))
        )
    }
}
