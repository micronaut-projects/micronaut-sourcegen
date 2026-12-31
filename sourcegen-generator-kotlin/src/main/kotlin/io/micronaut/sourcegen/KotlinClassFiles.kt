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

import java.lang.classfile.Annotation
import java.lang.classfile.Attributes
import java.lang.classfile.ClassFile
import java.lang.classfile.ClassModel
import java.lang.classfile.MethodModel
import java.lang.classfile.TypeAnnotation
import java.lang.invoke.MethodType
import java.lang.reflect.Constructor
import java.lang.reflect.Executable
import java.lang.reflect.Method

/*
 * The annotations that only the file of a class has, which the Kotlin compiler reads and reflection does not see.
 */

/** The names of the annotations of the result of a method that are not kept at runtime. */
internal fun compilerAnnotationsOfResult(executable: Executable): List<String> = methodOf(executable)?.let { method ->
    method.findAttribute(Attributes.runtimeInvisibleAnnotations()).map { it.annotations() }.orElse(emptyList())
        .plus(typeAnnotations(method) { it.targetType() == TypeAnnotation.TargetType.METHOD_RETURN })
        .map(::nameOf)
}.orEmpty()

/** The names of the annotations of a parameter of a method or a constructor that are not kept at runtime. */
internal fun compilerAnnotationsOfParameter(executable: Executable, index: Int): List<String> = methodOf(executable)?.let { method ->
    val parameters = method.findAttribute(Attributes.runtimeInvisibleParameterAnnotations()).map { it.parameterAnnotations() }.orElse(emptyList())
    // The first parameters of a constructor can be ones the source does not have, which the file does not count
    parameters.getOrNull(index - (executable.parameterCount - parameters.size)).orEmpty()
        .plus(typeAnnotations(method) { it is TypeAnnotation.FormalParameterTarget && it.formalParameterIndex() == index })
        .map(::nameOf)
}.orEmpty()

/** The annotations of the type at the target itself, not those of its elements or its type arguments. */
private fun typeAnnotations(method: MethodModel, isTarget: (TypeAnnotation.TargetInfo) -> Boolean): List<Annotation> =
    method.findAttribute(Attributes.runtimeInvisibleTypeAnnotations()).map { it.annotations() }.orElse(emptyList())
        .filter { isTarget(it.targetInfo()) && it.targetPath().isEmpty() }.map { it.annotation() }

private fun nameOf(annotation: Annotation): String =
    annotation.classSymbol().let { if (it.packageName().isEmpty()) it.displayName() else "${it.packageName()}.${it.displayName()}" }

private fun methodOf(executable: Executable): MethodModel? {
    val (name, type) = when (executable) {
        is Method -> executable.name to MethodType.methodType(executable.returnType, executable.parameterTypes)
        is Constructor<*> -> "<init>" to MethodType.methodType(Void.TYPE, executable.parameterTypes)
    }
    val descriptor = type.descriptorString()
    return FILES.get(executable.declaringClass).model?.methods()
        ?.firstOrNull { it.methodName().equalsString(name) && it.methodType().equalsString(descriptor) }
}

/** The file of a class, where it has one that can be read. */
private class CompiledFile(val model: ClassModel?)

private val FILES = object : ClassValue<CompiledFile>() {
    override fun computeValue(type: Class<*>): CompiledFile {
        val bytes = type.getResourceAsStream("/${type.name.replace('.', '/')}.class")?.use { it.readBytes() }
        return CompiledFile(try {
            bytes?.let { ClassFile.of().parse(it) }
        } catch (e: IllegalArgumentException) {
            null
        })
    }
}
