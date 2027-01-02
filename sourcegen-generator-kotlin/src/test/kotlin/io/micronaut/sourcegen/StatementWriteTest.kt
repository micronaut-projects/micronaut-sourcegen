package io.micronaut.sourcegen

import io.micronaut.sourcegen.model.ClassDef
import io.micronaut.sourcegen.model.ClassTypeDef
import io.micronaut.sourcegen.model.ExpressionDef
import io.micronaut.sourcegen.model.MethodDef
import io.micronaut.sourcegen.model.StatementDef
import io.micronaut.sourcegen.model.TypeDef
import io.micronaut.sourcegen.model.VariableDef
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test
import java.io.StringWriter
import javax.lang.model.element.Modifier

/**
 * The statements that Kotlin spells differently to Java - a catch variable has to be named, a
 * synchronized block is a function taking the body and a static field lives on a companion object.
 */
class StatementWriteTest {

    @Test
    fun writeTryCatchFinally() {
        val body = MethodDef.builder("run")
            .addModifiers(Modifier.PUBLIC)
            .returns(TypeDef.STRING)
            .build { _, _ ->
                ExpressionDef.constant("value").returning()
                    .doTry()
                    .doCatch(IllegalStateException::class.java) { e -> e.invoke("toString", TypeDef.STRING).returning() }
                    .doFinally(ExpressionDef.constant("cleanup").invoke("trim", TypeDef.STRING))
            }

        Assertions.assertEquals(
            """
            package test

            import java.lang.IllegalStateException
            import kotlin.String

            public open class MyClass {
              public open fun run(): String {
                try {
                  return "value"
                } catch (e: IllegalStateException) {
                  return e.toString()
                } finally {
                  ("cleanup" as java.lang.String).trim()
                }
              }
            }
            """.trimIndent(),
            writeClass(body)
        )
    }

    @Test
    fun writeNestedCatchesUnderDistinctNames() {
        val body = MethodDef.builder("run")
            .addModifiers(Modifier.PUBLIC)
            .returns(TypeDef.STRING)
            .build { _, _ ->
                ExpressionDef.constant("value").returning()
                    .doTry()
                    .doCatch(IllegalStateException::class.java) { outer ->
                        outer.invoke("toString", TypeDef.STRING).returning()
                            .doTry()
                            .doCatch(RuntimeException::class.java) { inner ->
                                inner.invoke("toString", TypeDef.STRING).returning()
                            }
                    }
            }

        Assertions.assertEquals(
            """
            package test

            import java.lang.IllegalStateException
            import java.lang.RuntimeException
            import kotlin.String

            public open class MyClass {
              public open fun run(): String {
                try {
                  return "value"
                } catch (e: IllegalStateException) {
                  try {
                    return e.toString()
                  } catch (e1: RuntimeException) {
                    return e1.toString()
                  }
                }
              }
            }
            """.trimIndent(),
            writeClass(body)
        )
    }

    @Test
    fun writeNestedCatchesThatReadTheExceptionOfEach() {
        val source = writeClass(MethodDef.builder("run").addModifiers(Modifier.PUBLIC).returns(TypeDef.STRING).build { _, _ ->
            failing("outer").doCatch(IllegalStateException::class.java) { outer ->
                failing("inner").doCatch(IllegalStateException::class.java) { inner ->
                    // The name of the inner exception, if the local did not have it
                    ExpressionDef.constant("-local-").newLocal("e1") { local ->
                        message(outer).stringConcat(local).stringConcat(message(inner)).returning()
                    }
                }
            }
        })

        Assertions.assertEquals(
            """
            package test

            import java.lang.IllegalStateException
            import kotlin.String

            public open class MyClass {
              public open fun run(): String {
                try {
                  throw IllegalStateException("outer")
                } catch (e: IllegalStateException) {
                  try {
                    throw IllegalStateException("inner")
                  } catch (e2: IllegalStateException) {
                    var e1:String = "-local-"
                    return e.message + e1 + e2.message
                  }
                }
              }
            }
            """.trimIndent(),
            source
        )
        Assertions.assertEquals("outer-local-inner", run(source))
    }

    @Test
    fun exceptionVariableWithoutAnIdentityReadsTheInnermostException() {
        val type = ClassTypeDef.of(IllegalStateException::class.java)
        val read = message(VariableDef.ExceptionVar(type)).returning()
        val inner = StatementDef.Try(failing("inner").statement(), listOf(StatementDef.Try.Catch(type, read)), null)
        val outer = StatementDef.Try(failing("outer").statement(), listOf(StatementDef.Try.Catch(type, inner)), null)

        val source = writeClass(MethodDef.builder("run").addModifiers(Modifier.PUBLIC).returns(TypeDef.STRING).build { _, _ -> outer })

        Assertions.assertEquals("inner", run(source))
    }

    @Test
    fun writeSynchronized() {
        val result = VariableDef.Local("result", TypeDef.STRING)
        val body = MethodDef.builder("run")
            .addModifiers(Modifier.PUBLIC)
            .returns(TypeDef.STRING)
            .build { aThis, _ ->
                StatementDef.multi(
                    result.defineAndAssign(ExpressionDef.constant("before")),
                    StatementDef.Synchronized(aThis, result.assign(ExpressionDef.constant("locked"))),
                    result.returning()
                )
            }

        Assertions.assertEquals(
            """
            package test

            import kotlin.String

            public open class MyClass {
              public open fun run(): String {
                var result:String = "before"
                synchronized(this) {
                  result = "locked"
                }
                return result
              }
            }
            """.trimIndent(),
            writeClass(body)
        )
    }

    @Test
    fun writePutStaticField() {
        val owner = ClassTypeDef.of("test.Owner")
        val body = MethodDef.builder("run")
            .addModifiers(Modifier.PUBLIC)
            .returns(TypeDef.VOID)
            .build { _, _ ->
                owner.getStaticField("NAME", TypeDef.STRING).put(ExpressionDef.constant("value"))
            }

        Assertions.assertEquals(
            """
            package test

            public open class MyClass {
              public open fun run() {
                Owner.NAME = "value"
              }
            }
            """.trimIndent(),
            writeClass(body)
        )
    }

    private fun failing(message: String): StatementDef.Try = StatementDef.doTry(
        ClassTypeDef.of(IllegalStateException::class.java).instantiate(ExpressionDef.constant(message)).doThrow())

    private fun message(exception: VariableDef): ExpressionDef = exception.invoke("getMessage", TypeDef.STRING)

    private fun run(source: String): Any? = KotlinCompileAssertions.compileAndLoad(source).use { loader ->
        val cls = loader.loadClass("test.MyClass")
        cls.getMethod("run").invoke(cls.getConstructor().newInstance())
    }

    private fun writeClass(method: MethodDef): String {
        val classDef = ClassDef.builder("test.MyClass")
            .addModifiers(Modifier.PUBLIC)
            .addMethod(method)
            .build()
        StringWriter().use { writer ->
            KotlinPoetSourceGenerator().write(classDef, writer)
            return writer.toString().trim()
        }
    }
}
