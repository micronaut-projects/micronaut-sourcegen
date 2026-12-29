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

import io.micronaut.sourcegen.KotlinCompileAssertions.compileAndLoad
import io.micronaut.sourcegen.KotlinCompileAssertions.render
import io.micronaut.sourcegen.model.AnnotationDef
import io.micronaut.sourcegen.model.AnnotationObjectDef
import io.micronaut.sourcegen.model.ClassDef
import io.micronaut.sourcegen.model.ClassTypeDef
import io.micronaut.sourcegen.model.EnumDef
import io.micronaut.sourcegen.model.ExpressionDef
import io.micronaut.sourcegen.model.FieldDef
import io.micronaut.sourcegen.model.MethodDef
import io.micronaut.sourcegen.model.ObjectDef
import io.micronaut.sourcegen.model.TypeDef
import org.jspecify.annotations.NonNull
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.MethodSource
import org.junit.jupiter.params.provider.ValueSource
import java.net.URLClassLoader
import javax.lang.model.element.Modifier

/**
 * The static final fields that are constants of the compiler, `const val`, which other Kotlin code names in an
 * annotation. Every source is compiled with such a consumer, and the value the annotation has is compared.
 */
class ConstantFieldWriteTest {

    @ParameterizedTest(name = "{0}")
    @MethodSource("constantFields")
    fun constantFieldIsAnAnnotationValue(constant: ConstantField) {
        val definition = ClassDef.builder("test.Constants").addModifiers(Modifier.PUBLIC)
            .addField(constantField(constant.type, constant.initializer)).build()
        assertEquals(constant.expected, annotationValue(definition, constant.kotlinType))
    }

    @Test
    fun constantFieldsOfAnEnumAndAnAnnotationTypeAreAnnotationValues() {
        val field = constantField(TypeDef.STRING, ExpressionDef.constant("first\nsecond"))
        for (definition in listOf(
            EnumDef.builder("test.Constants").addModifiers(Modifier.PUBLIC).addEnumConstant("FIRST").addField(field).build(),
            AnnotationObjectDef.builder("test.Constants").addModifiers(Modifier.PUBLIC).addField(field).build()
        )) {
            assertEquals("first\nsecond", annotationValue(definition, "String"))
        }
    }

    /** A constant is a public static field of the class without `@JvmField`, which Kotlin rejects on one. */
    @Test
    fun constantFieldIsWrittenWithoutJvmField() {
        val definition = annotatedConstant(JvmField::class.java)
        assertEquals("text", annotationValue(definition, "String"))
        compileAndLoad(render(definition)).use { loader ->
            val written = loader.loadClass("test.Constants").getField("VALUE")
            assertEquals("text", written.get(null))
            assertEquals(1, written.annotations.count { it is java.lang.Deprecated })
        }
    }

    /** `@JvmStatic` asks for a static getter, which Kotlin gives an ordinary property only. */
    @Test
    fun fieldWithJvmStaticKeepsItsGetter() {
        val definition = annotatedConstant(JvmStatic::class.java)
        compileAndLoad(render(definition)).use { loader ->
            assertEquals("text", loader.loadClass("test.Constants").getMethod("getVALUE").invoke(null))
        }
    }

    /**
     * A constant that was an ordinary property until now keeps the getter of one, which code compiled then calls: that
     * of the companion object, in Kotlin and in Java.
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("formerProperties")
    fun constantKeepsTheGetterItHadAsAProperty(former: FormerProperty) {
        val source = render(former.definition)
        assertTrue(source.contains("const val "), source)
        val property = """
            package test
            class Constants {
                companion object {
                    val `${former.name}`: ${former.expected::class.simpleName} = TODO()
                }
            }
        """.trimIndent()
        val client = """
            package test
            class Client {
                fun read(): Any = Constants.`${former.name}`
            }
        """.trimIndent()
        compileAndLoad(property, client).use { before ->
            compileAndLoad(source).use { after ->
                // The class loader finds the constants as they are written now, and the client compiled against the property
                URLClassLoader(after.urLs + before.urLs, javaClass.classLoader).use { loader ->
                    val type = loader.loadClass("test.Client")
                    assertEquals(former.expected, type.getMethod("read").invoke(type.getConstructor().newInstance()))
                    // Java source calls it too
                    assertFalse(loader.loadClass("test.Constants\$Companion").getMethod(former.getter).isSynthetic)
                }
            }
        }
    }

    /** A private property and a `@JvmField` had no getter. */
    @Test
    fun constantThatHadNoGetterHasNoneAdded() {
        fun field(vararg modifiers: Modifier) =
            FieldDef.builder("VALUE", TypeDef.STRING).addModifiers(*modifiers).initializer(ExpressionDef.constant("text"))
        for (field in listOf(
            field(Modifier.PRIVATE, Modifier.STATIC, Modifier.FINAL),
            field(Modifier.PUBLIC, Modifier.STATIC, Modifier.FINAL).addAnnotation(ClassTypeDef.of(JvmField::class.java))
        )) {
            val source = render(ClassDef.builder("test.Constants").addModifiers(Modifier.PUBLIC).addField(field.build()).build())
            assertTrue(source.contains("const val VALUE"), source)
            assertFalse(source.contains("getVALUE"), source)
            compileAndLoad(source).close()
        }
    }

    /** The getter is no function by the name of the constant, which a reference to the constant would be ambiguous with. */
    @ParameterizedTest
    @ValueSource(strings = ["VALUE", "isFlag"])
    fun constantCanBeReferenced(name: String) {
        val definition = ClassDef.builder("test.Constants").addModifiers(Modifier.PUBLIC)
            .addField(FieldDef.builder(name, TypeDef.Primitive.BOOLEAN).addModifiers(Modifier.PUBLIC, Modifier.STATIC, Modifier.FINAL)
                .initializer(ExpressionDef.trueValue()).build())
            .build()
        compileAndLoad(render(definition), """
            package test
            class Consumer {
                fun read(): Any {
                    val reference = Constants.Companion::$name
                    return reference.get()
                }
            }
        """.trimIndent()).use { loader ->
            val consumer = loader.loadClass("test.Consumer")
            assertEquals(true, consumer.getMethod("read").invoke(consumer.getConstructor().newInstance()))
        }
    }

    /** The companion object cannot have the same function twice, so constants that share a getter have none. */
    @Test
    fun constantsThatShareAGetterHaveNone() {
        val definition = ClassDef.builder("test.Constants").addModifiers(Modifier.PUBLIC)
        for (name in listOf("value", "Value")) {
            definition.addField(FieldDef.builder(name, TypeDef.STRING).addModifiers(Modifier.PUBLIC, Modifier.STATIC, Modifier.FINAL)
                .initializer(ExpressionDef.constant(name)).build())
        }
        compileAndLoad(render(definition.build())).use { loader ->
            val constants = loader.loadClass("test.Constants")
            assertEquals(listOf("value", "Value"), listOf("value", "Value").map { constants.getField(it).get(null) })
        }
    }

    /** The method a definition declares by the name of the getter is the only one of it. */
    @ParameterizedTest
    @CsvSource("VALUE, getVALUE", "isFlag, isFlag")
    fun declaredMethodIsWrittenInPlaceOfTheGetter(field: String, method: String) {
        val definition = ClassDef.builder("test.Constants").addModifiers(Modifier.PUBLIC)
            .addField(FieldDef.builder(field, TypeDef.Primitive.BOOLEAN)
                .addModifiers(Modifier.PUBLIC, Modifier.STATIC, Modifier.FINAL)
                .initializer(ExpressionDef.constant(true as Any))
                .build())
            .addMethod(MethodDef.builder(method).addModifiers(Modifier.PUBLIC, Modifier.STATIC).returns(TypeDef.Primitive.BOOLEAN)
                .build { _, _ -> ExpressionDef.falseValue().returning() })
            .build()
        compileAndLoad(render(definition)).use { loader ->
            val companion = loader.loadClass("test.Constants").getField("Companion").get(null)
            assertEquals(false, companion.javaClass.getMethod(method).invoke(companion))
        }
    }

    /** Kotlin has no constant of a nullable type or of a wrapper, and none of a value that is computed. */
    @ParameterizedTest(name = "{0}")
    @MethodSource("otherFields")
    fun otherFieldIsAnOrdinaryProperty(constant: ConstantField) {
        val definition = ClassDef.builder("test.Constants").addModifiers(Modifier.PUBLIC)
            .addField(constantField(constant.type, constant.initializer)).build()
        val source = render(definition)
        assertFalse(source.contains("const val"), source)
        compileAndLoad(source, """
            package test
            class Consumer {
                fun read(): Any? = Constants.VALUE
            }
        """.trimIndent()).use { loader ->
            val consumer = loader.loadClass("test.Consumer")
            assertEquals(constant.expected, consumer.getMethod("read").invoke(consumer.getConstructor().newInstance()))
        }
    }

    /**
     * A field and the value it has.
     *
     * @property description What the field is
     * @property type        The type of the field
     * @property initializer What it is initialized with
     * @property expected    The value of the field
     */
    data class ConstantField(
        val description: String,
        val type: TypeDef,
        val initializer: ExpressionDef,
        val expected: Any
    ) {
        /** The type as a member of a Kotlin annotation has it. */
        val kotlinType: String
            get() = (type as? TypeDef.Primitive)?.name()?.replaceFirstChar { it.uppercaseChar() } ?: "String"

        override fun toString() = description
    }

    /**
     * A constant that was written as an ordinary property.
     *
     * @property description What the constant is
     * @property name        The name of the field
     * @property getter      The name of the getter of a property of the name
     * @property definition  The definition declaring it
     * @property expected    The value of the field
     */
    data class FormerProperty(
        val description: String,
        val name: String,
        val getter: String,
        val definition: ObjectDef,
        val expected: Any
    ) {
        override fun toString() = description
    }

    companion object {
        private fun constantField(type: TypeDef, initializer: ExpressionDef): FieldDef = FieldDef.builder("VALUE", type)
            .addModifiers(Modifier.PUBLIC, Modifier.STATIC, Modifier.FINAL)
            .initializer(initializer)
            .build()

        /** Compiles the constants with a class annotated with the field, and returns the value of the annotation. */
        private fun annotationValue(constants: ObjectDef, kotlinType: String): Any? {
            val consumer = """
                package test
                annotation class Value(val value: $kotlinType)
                @Value(Constants.VALUE)
                class Consumer
            """.trimIndent()
            return compileAndLoad(render(constants), consumer).use { loader ->
                val annotation = loader.loadClass("test.Consumer").annotations.first { it.annotationClass.java.name == "test.Value" }
                annotation.annotationClass.java.getMethod("value").invoke(annotation)
            }
        }

        private fun annotatedConstant(annotation: Class<out Annotation>): ClassDef = ClassDef.builder("test.Constants")
            .addModifiers(Modifier.PUBLIC)
            .addField(FieldDef.builder("VALUE", TypeDef.STRING)
                .addModifiers(Modifier.PUBLIC, Modifier.STATIC, Modifier.FINAL)
                .addAnnotation(ClassTypeDef.of(annotation))
                .addAnnotation(java.lang.Deprecated::class.java)
                .initializer(ExpressionDef.constant("text"))
                .build())
            .build()

        @JvmStatic
        fun constantFields(): List<ConstantField> = listOf(
            ConstantField("a String", TypeDef.STRING, ExpressionDef.constant("text"), "text"),
            ConstantField("a String of several lines", TypeDef.STRING,
                ExpressionDef.constant("a\n|\"\"\"b\"\r\n\\c\t\u0000 \$d \${e}"), "a\n|\"\"\"b\"\r\n\\c\t\u0000 \$d \${e}"),
            ConstantField("a String that ends with line breaks", TypeDef.STRING, ExpressionDef.constant("text\n\n"), "text\n\n"),
            ConstantField("a long String, which is wrapped after the equals sign", TypeDef.STRING,
                ExpressionDef.constant("some words ".repeat(20) + "\nend"), "some words ".repeat(20) + "\nend"),
            ConstantField("an annotated String",
                TypeDef.STRING.annotated(AnnotationDef.builder(ClassTypeDef.of(NonNull::class.java)).build()),
                ExpressionDef.constant("text"), "text"),
            ConstantField("a boolean", TypeDef.Primitive.BOOLEAN, ExpressionDef.trueValue(), true),
            ConstantField("a byte", TypeDef.Primitive.BYTE, TypeDef.Primitive.BYTE.constant((-5).toByte()), (-5).toByte()),
            ConstantField("a short", TypeDef.Primitive.SHORT, TypeDef.Primitive.SHORT.constant((-500).toShort()), (-500).toShort()),
            ConstantField("a char", TypeDef.Primitive.CHAR, ExpressionDef.constant('\n'), '\n'),
            ConstantField("an int", TypeDef.Primitive.INT, ExpressionDef.constant(Int.MIN_VALUE), Int.MIN_VALUE),
            ConstantField("a long", TypeDef.Primitive.LONG, ExpressionDef.constant(Long.MIN_VALUE), Long.MIN_VALUE),
            ConstantField("a float", TypeDef.Primitive.FLOAT, ExpressionDef.constant(Float.NaN), Float.NaN),
            ConstantField("a double", TypeDef.Primitive.DOUBLE, ExpressionDef.constant(-0.0), -0.0),
            ConstantField("an int widened to a long", TypeDef.Primitive.LONG, ExpressionDef.constant(-5), -5L),
            // ExpressionDef.constant(Object) types a value as its wrapper
            ConstantField("an Integer", TypeDef.Primitive.INT, ExpressionDef.constant(5 as Any), 5),
            ConstantField("an Integer widened to a long", TypeDef.Primitive.LONG, ExpressionDef.constant(5 as Any), 5L),
            ConstantField("a Byte", TypeDef.Primitive.BYTE, ExpressionDef.constant((-5).toByte() as Any), (-5).toByte()),
            ConstantField("a Character", TypeDef.Primitive.CHAR, ExpressionDef.constant('x' as Any), 'x'),
            ConstantField("a Boolean", TypeDef.Primitive.BOOLEAN, ExpressionDef.constant(true as Any), true)
        )

        @JvmStatic
        fun formerProperties(): List<FormerProperty> {
            val annotated = TypeDef.STRING.annotated(AnnotationDef.builder(ClassTypeDef.of(NonNull::class.java)).build())
            val text = constantField(TypeDef.STRING, ExpressionDef.constant("text"))
            val getter = MethodDef.builder("getVALUE").addModifiers(Modifier.PUBLIC).returns(TypeDef.STRING)
                .build { _, _ -> ExpressionDef.constant("other").returning() }
            fun int(name: String, value: ExpressionDef = ExpressionDef.constant(5)) = FieldDef.builder(name, TypeDef.Primitive.INT)
                .addModifiers(Modifier.PUBLIC, Modifier.STATIC, Modifier.FINAL)
                .initializer(value)
                .build()
            fun constants(field: FieldDef) = ClassDef.builder("test.Constants").addModifiers(Modifier.PUBLIC).addField(field)
            return listOf(
                FormerProperty("a String", "VALUE", "getVALUE", constants(text).build(), "text"),
                FormerProperty("an annotated String", "VALUE", "getVALUE",
                    constants(constantField(annotated, ExpressionDef.constant("text"))).build(), "text"),
                FormerProperty("an int", "VALUE", "getVALUE", constants(int("VALUE")).build(), 5),
                FormerProperty("an Integer", "VALUE", "getVALUE", constants(int("VALUE", ExpressionDef.constant(5 as Any))).build(), 5),
                FormerProperty("a protected constant", "VALUE", "getVALUE", constants(FieldDef.builder("VALUE", TypeDef.STRING)
                    .addModifiers(Modifier.PROTECTED, Modifier.STATIC, Modifier.FINAL).initializer(ExpressionDef.constant("text")).build()).build(), "text"),
                FormerProperty("a constant without a visibility", "VALUE", "getVALUE", constants(FieldDef.builder("VALUE", TypeDef.STRING)
                    .addModifiers(Modifier.STATIC, Modifier.FINAL).initializer(ExpressionDef.constant("text")).build()).build(), "text"),
                // The name of a getter is that of the property where it starts with `is`, and Kotlin capitalizes the
                // letters a to z only
                FormerProperty("a lower case name", "limit", "getLimit", constants(int("limit")).build(), 5),
                FormerProperty("a name that starts with another letter", "\u00e9clair", "get\u00e9clair", constants(int("\u00e9clair")).build(), 5),
                FormerProperty("a name that starts with no letter", "_x", "get_x", constants(int("_x")).build(), 5),
                FormerProperty("a name of an is getter", "isFlag", "isFlag", constants(int("isFlag")).build(), 5),
                FormerProperty("a name of an is getter with another letter", "is\u00e9clair", "is\u00e9clair", constants(int("is\u00e9clair")).build(), 5),
                FormerProperty("a name that only starts as an is getter", "island", "getIsland", constants(int("island")).build(), 5),
                FormerProperty("a name of two letters", "is", "getIs", constants(int("is")).build(), 5),
                FormerProperty("a name with a dollar sign", "A\$B", "getA\$B", constants(int("A\$B")).build(), 5),
                // The JVM tells getters of the same name and another type apart
                FormerProperty("a constant that shares the name of its getter with one of another type", "value", "getValue",
                    constants(int("value")).addField(FieldDef.builder("Value", TypeDef.Primitive.LONG)
                        .addModifiers(Modifier.PUBLIC, Modifier.STATIC, Modifier.FINAL).initializer(ExpressionDef.constant(6L)).build()).build(), 5),
                FormerProperty("a constant of a class with a static method of the name and another type", "VALUE", "getVALUE",
                    constants(text).addMethod(MethodDef.builder("getVALUE").addModifiers(Modifier.PUBLIC, Modifier.STATIC).returns(TypeDef.Primitive.INT)
                        .build { _, _ -> ExpressionDef.constant(1).returning() }).build(), "text"),
                // An instance method is no member of the companion object
                FormerProperty("a constant of a class with an instance method of the name", "VALUE", "getVALUE",
                    constants(text).addMethod(getter).build(), "text"),
                FormerProperty("a constant of an enum", "VALUE", "getVALUE", EnumDef.builder("test.Constants")
                    .addModifiers(Modifier.PUBLIC).addEnumConstant("FIRST").addField(text).build(), "text"),
                FormerProperty("a constant of an annotation type", "VALUE", "getVALUE", AnnotationObjectDef.builder("test.Constants")
                    .addModifiers(Modifier.PUBLIC).addField(text).build(), "text")
            )
        }

        @JvmStatic
        fun otherFields(): List<ConstantField> = listOf(
            ConstantField("a nullable String", TypeDef.STRING.makeNullable(), ExpressionDef.constant("text"), "text"),
            ConstantField("a wrapper", ClassTypeDef.of(Integer::class.java), ExpressionDef.constant(5), 5),
            ConstantField("an Object", TypeDef.OBJECT, ExpressionDef.constant("text\n"), "text\n"),
            ConstantField("a computed String", TypeDef.STRING, ClassTypeDef.of(String::class.java)
                .invokeStatic("valueOf", TypeDef.STRING, ExpressionDef.constant(5)), "5")
        )
    }
}
