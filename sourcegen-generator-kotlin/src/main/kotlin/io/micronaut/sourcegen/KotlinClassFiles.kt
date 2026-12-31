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
import java.lang.classfile.Attribute
import java.lang.classfile.AttributeMapper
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
 * The annotations of compiled methods as the Kotlin compiler reads them: also those that are not kept at runtime, and those
 * whose class is not there, which reflection does not see.
 */

/** The annotations of the result of a method. */
internal fun annotationsOfResult(executable: Executable): List<Annotation> = methodOf(executable)?.let { method ->
    method.annotations(Attributes.runtimeVisibleAnnotations()) { it.annotations() } +
        method.annotations(Attributes.runtimeInvisibleAnnotations()) { it.annotations() } +
        method.typeAnnotations { it.targetType() == TypeAnnotation.TargetType.METHOD_RETURN }
}.orEmpty()

/** The annotations of a parameter of a method or a constructor, or `null` where the file of its class cannot be read. */
internal fun annotationsOfParameter(executable: Executable, index: Int): List<Annotation>? = methodOf(executable)?.let { method ->
    // The first parameters of a constructor can be ones the source does not have, which the file does not count
    val ofParameter = { parameters: List<List<Annotation>> -> parameters.getOrNull(index - (executable.parameterCount - parameters.size)).orEmpty() }
    method.annotations(Attributes.runtimeVisibleParameterAnnotations()) { ofParameter(it.parameterAnnotations()) } +
        method.annotations(Attributes.runtimeInvisibleParameterAnnotations()) { ofParameter(it.parameterAnnotations()) } +
        method.typeAnnotations { it is TypeAnnotation.FormalParameterTarget && it.formalParameterIndex() == index }
}

private fun <A : Attribute<A>> MethodModel.annotations(attribute: AttributeMapper<A>, annotations: (A) -> List<Annotation>): List<Annotation> =
    findAttribute(attribute).map(annotations).orElse(emptyList())

/** The annotations of the type at the target itself, an inner one with its outer types, not those of its elements or its type arguments. */
private fun MethodModel.typeAnnotations(isTarget: (TypeAnnotation.TargetInfo) -> Boolean): List<Annotation> {
    val ofTarget = { annotations: List<TypeAnnotation> ->
        annotations.filter { isTarget(it.targetInfo()) && it.targetPath().all { path -> path.typePathKind() == TypeAnnotation.TypePathComponent.Kind.INNER_TYPE } }.map { it.annotation() }
    }
    return annotations(Attributes.runtimeVisibleTypeAnnotations()) { ofTarget(it.annotations()) } +
        annotations(Attributes.runtimeInvisibleTypeAnnotations()) { ofTarget(it.annotations()) }
}

/** The binary name of the class of an annotation. */
internal fun nameOf(annotation: Annotation): String =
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
