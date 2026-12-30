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
import io.micronaut.inject.ast.FieldElement
import io.micronaut.inject.visitor.VisitorContext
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
import io.micronaut.sourcegen.model.VariableDef
import org.jspecify.annotations.NonNull
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.MethodSource
import org.junit.jupiter.params.provider.ValueSource
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.StringWriter
import java.lang.reflect.Proxy
import java.net.URLClassLoader
import java.nio.file.Files
import java.nio.file.Path
import java.util.Optional
import javax.lang.model.element.Modifier
import javax.tools.ToolProvider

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
        assertClientReads(former.expected, former.name, former.getter, source)
    }

    /** Runs a client compiled against a property of the constants with the source they are written as now. */
    private fun assertClientReads(expected: Any, name: String, getter: String, source: String) {
        val property = """
            package test
            class Constants {
                companion object {
                    val `$name`: ${expected::class.simpleName} = TODO()
                }
            }
        """.trimIndent()
        val client = """
            package test
            class Client {
                fun read(): Any = Constants.`$name`
            }
        """.trimIndent()
        assertClientOfThePropertyReads(expected, "test.Constants", getter, source, property, client)
    }

    /** Runs a client compiled against the property with the constant of the same class. */
    private fun assertClientOfThePropertyReads(
        expected: Any, constants: String, getter: String, source: String, property: String, client: String
    ) {
        compileAndLoad(property, client).use { before ->
            compileAndLoad(source).use { after ->
                // The class loader finds the constants as they are written now, and the client compiled against the property
                URLClassLoader(after.urLs + before.urLs, javaClass.classLoader).use { loader ->
                    val type = loader.loadClass("test.Client")
                    assertEquals(expected, type.getMethod("read").invoke(type.getConstructor().newInstance()))
                    // Java source calls it too
                    assertTrue(loader.loadClass("$constants\$Companion").declaredMethods.any { it.name == getter && !it.isSynthetic })
                }
            }
        }
    }

    /** The getter returns the value the constant has. */
    @ParameterizedTest(name = "{0}")
    @MethodSource("constantFields")
    fun getterReturnsTheValueOfTheConstant(constant: ConstantField) {
        val definition = ClassDef.builder("test.Constants").addModifiers(Modifier.PUBLIC)
            .addField(constantField(constant.type, constant.initializer)).build()
        assertEquals(constant.expected, getterResult(definition))
    }

    /** Kotlin rejects a use of a constant with most of these annotations, in the class that declares it too. */
    @ParameterizedTest(name = "{index}")
    @MethodSource("restrictions")
    fun constantOfRestrictedUseKeepsTheGetter(restriction: AnnotationDef) {
        // A raw string of Kotlin has no carriage return
        for (value in listOf("text", "a\r\nb\n", "\r\n\"\"\" \\ \$d \${e} \u00b7 \u2662 \u0000")) {
            val definition = ClassDef.builder("test.Constants").addModifiers(Modifier.PUBLIC)
                .addField(FieldDef.builder("VALUE", TypeDef.STRING).addModifiers(Modifier.PUBLIC, Modifier.STATIC, Modifier.FINAL)
                    .addAnnotation(restriction).initializer(ExpressionDef.constant(value)).build())
                .build()
            assertEquals(value, getterResult(definition))
        }
    }

    /** Java source calls `getClass()` of `Object`, and compiled code the getter of a constant by that name. */
    @ParameterizedTest
    @ValueSource(strings = ["Class", "class"])
    fun getterNamedGetClassIsNotCalledByJava(name: String, @TempDir directory: Path) {
        val definition = ClassDef.builder("test.Constants").addModifiers(Modifier.PUBLIC)
            .addField(FieldDef.builder(name, TypeDef.STRING).addModifiers(Modifier.PUBLIC, Modifier.STATIC, Modifier.FINAL)
                .initializer(ExpressionDef.constant("text")).build())
            .build()
        compileAndLoad(render(definition)).use { loader ->
            compileJava(directory, loader, "Consumer", """
                package test;
                public class Consumer {
                    public static Class<?> read() {
                        return Constants.Companion.getClass();
                    }
                }
            """.trimIndent()).use { java ->
                val companion = loader.loadClass("test.Constants\$Companion")
                assertEquals(companion, java.loadClass("test.Consumer").getMethod("read").invoke(null))
                val getter = companion.declaredMethods.single { it.name == "getClass" }
                assertEquals("text", getter.invoke(loader.loadClass("test.Constants").getField("Companion").get(null)))
            }
        }
    }

    private fun getterResult(definition: ObjectDef): Any? = compileAndLoad(render(definition)).use(::getterResult)

    private fun getterResult(loader: ClassLoader): Any? {
        val companion = loader.loadClass("test.Constants").getField("Companion").get(null)
        return companion.javaClass.getMethod("getVALUE").invoke(companion)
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

    /**
     * Java source calls the static method a definition declares by the name of the getter, whose type is another one.
     * It would be ambiguous with the getter. A private method is none that Java could mean.
     */
    @ParameterizedTest
    @CsvSource("PUBLIC, 1", "PRIVATE, text")
    fun declaredMethodOfAnotherTypeIsCalledByJava(visibility: Modifier, expected: String, @TempDir directory: Path) {
        val definition = ClassDef.builder("test.Constants").addModifiers(Modifier.PUBLIC)
            .addField(constantField(TypeDef.STRING, ExpressionDef.constant("text")))
            .addMethod(MethodDef.builder("getVALUE").addModifiers(visibility, Modifier.STATIC).returns(TypeDef.Primitive.INT)
                .build { _, _ -> ExpressionDef.constant(1).returning() })
            .build()
        compileAndLoad(render(definition)).use { loader ->
            compileJava(directory, loader, "Consumer", """
                package test;
                public class Consumer {
                    public static String read() {
                        return String.valueOf(Constants.Companion.getVALUE());
                    }
                }
            """.trimIndent()).use { java ->
                assertEquals(expected, java.loadClass("test.Consumer").getMethod("read").invoke(null))
            }
        }
    }

    /** Java source calls the getter of another property, which the one of the constant would be ambiguous with. */
    @Test
    fun getterOfAnotherPropertyIsCalledByJava(@TempDir directory: Path) {
        val definition = ClassDef.builder("test.Constants").addModifiers(Modifier.PUBLIC)
            .addField(FieldDef.builder("value", TypeDef.STRING).addModifiers(Modifier.PUBLIC, Modifier.STATIC, Modifier.FINAL)
                .initializer(ExpressionDef.constant("text")).build())
            .addField(FieldDef.builder("Value", TypeDef.Primitive.INT).addModifiers(Modifier.PUBLIC, Modifier.STATIC)
                .initializer(ExpressionDef.constant(1)).build())
            .build()
        compileAndLoad(render(definition)).use { loader ->
            compileJava(directory, loader, "Consumer", """
                package test;
                public class Consumer {
                    public static int read() {
                        return Constants.Companion.getValue();
                    }
                }
            """.trimIndent()).use { java ->
                assertEquals(1, java.loadClass("test.Consumer").getMethod("read").invoke(null))
            }
            // Compiled code finds the one of the constant
            assertEquals(setOf(String::class.java to true, Int::class.java to false), loader.loadClass("test.Constants\$Companion")
                .declaredMethods.filter { it.name == "getValue" }.map { it.returnType to it.isSynthetic }.toSet())
        }
    }

    /** The JVM knows a method of a type variable by the bound of the variable. */
    @ParameterizedTest
    @MethodSource("boundedGetters")
    fun declaredMethodOfAVariableIsWrittenInPlaceOfTheGetter(type: TypeDef, bound: TypeDef, value: ExpressionDef, expected: Any) {
        val variable = TypeDef.TypeVariable("T", listOf(bound))
        val definition = ClassDef.builder("test.Constants").addModifiers(Modifier.PUBLIC)
            .addField(constantField(type, value))
            .addMethod(MethodDef.builder("getVALUE").addModifiers(Modifier.PUBLIC, Modifier.STATIC)
                .addTypeVariable(variable).returns(variable)
                .build { _, _ -> value.cast(variable).returning() })
            .build()
        compileAndLoad(render(definition)).use { loader ->
            val companion = loader.loadClass("test.Constants\$Companion")
            assertEquals(1, companion.declaredMethods.count { it.name == "getVALUE" })
            assertEquals(expected, loader.loadClass("test.Constants").getField("VALUE").get(null))
        }
    }

    /** A private field that a sibling type reads is a public property, which has a getter. */
    @Test
    fun privateConstantReadByASiblingKeepsTheGetter() {
        val annotated = TypeDef.STRING.annotated(AnnotationDef.builder(ClassTypeDef.of(NonNull::class.java)).build())
        val source = render(outerReading(privateField("VALUE", annotated).addModifiers(Modifier.FINAL).build()))
        assertTrue(source.contains("const val VALUE"), source)
        assertClientOfThePropertyReads("text", "test.Outer\$Constants", "getVALUE", source, """
            package test
            class Outer {
                class Constants {
                    companion object {
                        val VALUE: String = TODO()
                    }
                }
            }
        """.trimIndent(), """
            package test
            class Client {
                fun read(): Any = Outer.Constants.VALUE
            }
        """.trimIndent())
    }

    /** The accessor of a private field that a sibling type reads is the only one of its name. */
    @Test
    fun constantSharesNoGetterWithAPrivateFieldReadByASibling() {
        val constant = FieldDef.builder("value", TypeDef.STRING).addModifiers(Modifier.PUBLIC, Modifier.STATIC, Modifier.FINAL)
            .initializer(ExpressionDef.constant("constant")).build()
        compileAndLoad(render(outerReading(privateField("Value", TypeDef.STRING).build(), constant))).use { loader ->
            assertEquals("constant", loader.loadClass("test.Outer\$Constants").getField("value").get(null))
            val reader = loader.loadClass("test.Outer\$Reader")
            assertEquals("text", reader.getMethod("read").invoke(reader.getConstructor().newInstance()))
        }
    }

    private fun privateField(name: String, type: TypeDef) = FieldDef.builder(name, type)
        .addModifiers(Modifier.PRIVATE, Modifier.STATIC).initializer(ExpressionDef.constant("text"))

    /** A class of two nested ones: the constants, and one whose method `read` returns the first of them. */
    private fun outerReading(vararg fields: FieldDef): ClassDef {
        val constants = ClassDef.builder("test.Outer\$Constants").addModifiers(Modifier.PUBLIC, Modifier.STATIC)
            .also { fields.forEach(it::addField) }.build()
        val reader = ClassDef.builder("test.Outer\$Reader").addModifiers(Modifier.PUBLIC, Modifier.STATIC)
            .addMethod(MethodDef.builder("read").addModifiers(Modifier.PUBLIC).returns(TypeDef.STRING)
                .build { _, _ -> ClassTypeDef.of(constants.name, true).getStaticField(fields[0]).returning() }).build()
        return ClassDef.builder("test.Outer").addModifiers(Modifier.PUBLIC).addInnerType(constants).addInnerType(reader).build()
    }

    /** Compiles a Java class to a directory, against the loaded classes. The loader finds it and them. */
    private fun compileJava(directory: Path, classes: URLClassLoader, simpleName: String, source: String): URLClassLoader {
        val file = directory.resolve("$simpleName.java")
        Files.writeString(file, source)
        val errors = ByteArrayOutputStream()
        val classPath = classes.urLs.joinToString(File.pathSeparator) { File(it.toURI()).path } +
            File.pathSeparator + System.getProperty("java.class.path")
        val result = ToolProvider.getSystemJavaCompiler()
            .run(null, null, errors, "-proc:none", "-d", directory.toString(), "-cp", classPath, file.toString())
        assertEquals(0, result, errors.toString())
        return URLClassLoader(arrayOf(directory.toUri().toURL()), classes)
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
            val getters = loader.loadClass("test.Constants\$Companion").declaredMethods
                .filter { it.name == "getValue" && it.parameterCount == 0 }
            assertTrue(getters.isEmpty(), getters.toString())
        }
    }

    /** The method a definition declares by the name of the getter, or by a `@JvmName` of it, is the only one of it. */
    @ParameterizedTest
    @CsvSource("VALUE, getVALUE, getVALUE", "isFlag, isFlag, isFlag", "VALUE, read, getVALUE")
    fun declaredMethodIsWrittenInPlaceOfTheGetter(field: String, method: String, getter: String) {
        val declared = MethodDef.builder(method).addModifiers(Modifier.PUBLIC, Modifier.STATIC).returns(TypeDef.Primitive.BOOLEAN)
        if (method != getter) {
            declared.addAnnotation(AnnotationDef.builder(ClassTypeDef.of(JvmName::class.java)).addMember("name", getter).build())
        }
        val definition = ClassDef.builder("test.Constants").addModifiers(Modifier.PUBLIC)
            .addField(FieldDef.builder(field, TypeDef.Primitive.BOOLEAN)
                .addModifiers(Modifier.PUBLIC, Modifier.STATIC, Modifier.FINAL)
                .initializer(ExpressionDef.constant(true as Any))
                .build())
            .addMethod(declared.build { _, _ -> ExpressionDef.falseValue().returning() })
            .build()
        compileAndLoad(render(definition)).use { loader ->
            val companion = loader.loadClass("test.Constants").getField("Companion").get(null)
            assertEquals(false, companion.javaClass.getMethod(getter).invoke(companion))
        }
    }

    /** The function a getter is written as has a name of its own beside the methods of the definition. */
    @Test
    fun methodNamedLikeTheFunctionOfAGetterIsKept() {
        val methods = listOf("get-VALUE", "get-VALUE-")
        val definition = ClassDef.builder("test.Constants").addModifiers(Modifier.PUBLIC)
            .addField(constantField(TypeDef.STRING, ExpressionDef.constant("text")))
        methods.forEach { name ->
            definition.addMethod(MethodDef.builder(name).addModifiers(Modifier.PUBLIC, Modifier.STATIC).returns(TypeDef.STRING)
                .build { _, _ -> ExpressionDef.constant(name).returning() })
        }
        compileAndLoad(render(definition.build())).use { loader ->
            assertEquals("text", getterResult(loader))
            val companion = loader.loadClass("test.Constants").getField("Companion").get(null)
            methods.forEach { assertEquals(it, companion.javaClass.getMethod(it).invoke(companion)) }
        }
    }

    /** The `@JvmName` of a method may be a constant, of a generated or a compiled class: other getters are not left out. */
    @ParameterizedTest(name = "{0}")
    @MethodSource("nameConstants")
    fun methodNamedByAConstantIsWrittenInPlaceOfTheGetter(name: VariableDef.StaticField) {
        val definition = constantsWithMethodNamed(name)
        assertEquals("method", getterResult(definition))
        assertClientReads("getVALUE", "NAME", "getNAME", render(definition))
    }

    /** A constant of a class that is not on the path of the generator may hold the name of any getter. */
    @Test
    fun methodOfAnUnknownNameIsWrittenInPlaceOfTheGetter() {
        val definition = constantsWithMethodNamed(ClassTypeDef.of("test.Names").getStaticField("NAME", TypeDef.STRING))
        assertEquals("method", compileAndLoad(render(definition), names("Names", "getVALUE")).use(::getterResult))
    }

    private fun names(type: String, name: String) = """
        package test
        object $type {
            const val NAME = "$name"
        }
    """.trimIndent()

    /**
     * The compiler looks up the constant of a class that is not generated: the getter is left out for its name only. The
     * path of the generator may have the class with another value, or not at all.
     */
    @ParameterizedTest
    @CsvSource("Names, getVALUE, method", "Names, other, text", "VersionedNames, getVALUE, method")
    fun compilerLooksUpTheNameOfAMethod(type: String, name: String, expected: String) {
        val names = "test.$type"
        val definition = constantsWithMethodNamed(ClassTypeDef.of(names).getStaticField("NAME", TypeDef.STRING))
        assertEquals(expected, compileAndLoad(render(definition, names, name), names(type, name)).use(::getterResult))
    }

    /**
     * The elements of Kotlin do not tell the value of a constant, which is then the one on the path of the generator: to
     * take the name for an unknown one would leave out the getters of other constants, which compiled code calls.
     */
    @Test
    fun nameTheCompilerDoesNotTellIsReadFromTheClass() {
        val names = "test.PackageNames"
        val definition = constantsWithMethodNamed(ClassTypeDef.of(names).getStaticField("NAME", TypeDef.STRING))
        val source = render(definition, names, null)

        assertEquals("method", compileAndLoad(source).use(::getterResult))
        assertClientReads("getVALUE", "NAME", "getNAME", source)
    }

    /** Renders a definition where the compiler of Kotlin has a constant `NAME` in a class, whose value it may not tell. */
    private fun render(definition: ObjectDef, names: String, value: String?): String {
        val field = stub(FieldElement::class.java, mapOf("getConstantValue" to value, "isStatic" to true, "isFinal" to true))
        val owner = stub(ClassElement::class.java, mapOf("getEnclosedElements" to listOf(field)))
        val context = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(VisitorContext::class.java)) { _, method, arguments ->
            when (method.name) {
                "getClassElement" -> Optional.of(owner).filter { arguments[0] == names }
                "getLanguage" -> VisitorContext.Language.KOTLIN
                else -> error(method)
            }
        } as VisitorContext
        return StringWriter().also { KotlinWriteContext(context, definition).writeDefinition(it) }.toString()
    }

    private fun <T> stub(type: Class<T>, values: Map<String, Any?>): T = type.cast(
        Proxy.newProxyInstance(javaClass.classLoader, arrayOf(type)) { _, method, _ ->
            if (method.name in values) values[method.name] else error(method)
        })

    private fun constantsWithMethodNamed(name: VariableDef.StaticField): ClassDef =
        ClassDef.builder("test.Constants").addModifiers(Modifier.PUBLIC)
            .addField(constantField(TypeDef.STRING, ExpressionDef.constant("text")))
            .addField(FieldDef.builder("NAME", TypeDef.STRING).addModifiers(Modifier.PUBLIC, Modifier.STATIC, Modifier.FINAL)
                .initializer(ExpressionDef.constant("getVALUE")).build())
            .addMethod(MethodDef.builder("read").addModifiers(Modifier.PUBLIC, Modifier.STATIC).returns(TypeDef.STRING)
                .addAnnotation(AnnotationDef.builder(ClassTypeDef.of(JvmName::class.java)).addMember("name", name).build())
                .build { _, _ -> ExpressionDef.constant("method").returning() })
            .build()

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
            ConstantField("a long String that is written with escapes", TypeDef.STRING,
                ExpressionDef.constant("some words ".repeat(20) + "\r\nend"), "some words ".repeat(20) + "\r\nend"),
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
        fun restrictions(): List<AnnotationDef> = DeprecationLevel.entries.map {
            AnnotationDef.builder(ClassTypeDef.of(Deprecated::class.java)).addMember("message", "retired").addMember("level", it).build()
        } + AnnotationDef.builder(ClassTypeDef.of("kotlin.ExperimentalStdlibApi")).build()

        /** The name of the getter, for the `@JvmName` of a method. */
        const val GETTER = "getVALUE"

        @JvmStatic
        fun nameConstants(): List<VariableDef.StaticField> = listOf(
            ClassTypeDef.of("test.Constants").getStaticField("NAME", TypeDef.STRING),
            ClassTypeDef.of(ConstantFieldWriteTest::class.java).getStaticField("GETTER", TypeDef.STRING),
            ClassTypeDef.of("test.PackageNames").getStaticField("NAME", TypeDef.STRING),
            ClassTypeDef.of("test.PackageNames\$Inheriting", true).getStaticField("NAME", TypeDef.STRING)
        )

        @JvmStatic
        fun boundedGetters(): List<Arguments> = listOf(
            Arguments.of(TypeDef.STRING, TypeDef.STRING, ExpressionDef.constant("text"), "text"),
            Arguments.of(TypeDef.Primitive.INT, TypeDef.of(Int::class.javaObjectType), ExpressionDef.constant(5), 5)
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
            fun staticGetter(type: TypeDef) = MethodDef.builder("getVALUE").addModifiers(Modifier.PUBLIC, Modifier.STATIC).returns(type)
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
                // The JVM knows a method by the name of its `@JvmName`, and Java source cannot call a synthetic one
                FormerProperty("a constant of a class with a static method the JVM knows by another name", "VALUE", "getVALUE",
                    constants(text).addMethod(staticGetter(TypeDef.STRING)
                        .addAnnotation(AnnotationDef.builder(ClassTypeDef.of(JvmName::class.java)).addMember("name", "other").build())
                        .build { _, _ -> ExpressionDef.constant("other").returning() }).build(), "text"),
                FormerProperty("a constant of a class with a static method the JVM knows by the name another constant has", "VALUE", "getVALUE",
                    constants(text)
                        .addField(FieldDef.builder("NAME", TypeDef.STRING).addModifiers(Modifier.PUBLIC, Modifier.STATIC, Modifier.FINAL)
                            .initializer(ExpressionDef.constant("other")).build())
                        .addMethod(staticGetter(TypeDef.STRING).addAnnotation(AnnotationDef.builder(ClassTypeDef.of(JvmName::class.java))
                            .addMember("name", ClassTypeDef.of("test.Constants").getStaticField("NAME", TypeDef.STRING)).build())
                            .build { _, _ -> ExpressionDef.constant("other").returning() }).build(), "text"),
                FormerProperty("a constant of a class with a synthetic static method of the name", "VALUE", "getVALUE",
                    constants(text).addMethod(staticGetter(TypeDef.Primitive.INT)
                        .addAnnotation(ClassTypeDef.of(JvmSynthetic::class.java))
                        .build { _, _ -> ExpressionDef.constant(1).returning() }).build(), "text"),
                // A wrapper that can be null is another type of the JVM than its primitive
                FormerProperty("a constant of a class with a static method that returns its wrapper", "VALUE", "getVALUE",
                    constants(int("VALUE")).addMethod(staticGetter(TypeDef.of(Int::class.javaObjectType))
                        .build { _, _ -> ExpressionDef.constant(1 as Any).returning() }).build(), 5),
                FormerProperty("a constant of a class with a method the JVM knows by the name that returns its wrapper", "VALUE", "getVALUE",
                    constants(int("VALUE")).addMethod(MethodDef.builder("read").addModifiers(Modifier.PUBLIC, Modifier.STATIC)
                        .returns(TypeDef.of(Int::class.javaObjectType))
                        .addAnnotation(AnnotationDef.builder(ClassTypeDef.of(JvmName::class.java)).addMember("name", "getVALUE").build())
                        .build { _, _ -> ExpressionDef.constant(1 as Any).returning() }).build(), 5),
                FormerProperty("a constant that shares the name of its getter with a field of its wrapper", "value", "getValue",
                    constants(int("value")).addField(FieldDef.builder("Value", TypeDef.of(Int::class.javaObjectType))
                        .addModifiers(Modifier.PUBLIC, Modifier.STATIC).build()).build(), 5),
                FormerProperty("a constant that shares the name of its getter with a private field", "value", "getValue",
                    constants(int("value")).addField(FieldDef.builder("Value", TypeDef.Primitive.INT)
                        .addModifiers(Modifier.PRIVATE, Modifier.STATIC).initializer(ExpressionDef.constant(6)).build()).build(), 5),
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
