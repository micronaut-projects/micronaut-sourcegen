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
import java.lang.classfile.AnnotationElement
import java.lang.classfile.AnnotationValue
import java.lang.classfile.Attribute
import java.lang.classfile.AttributeMapper
import java.lang.classfile.AttributedElement
import java.lang.classfile.Attributes
import java.lang.classfile.ClassFile
import java.lang.classfile.ClassModel
import java.lang.classfile.MethodModel
import java.lang.classfile.TypeAnnotation
import java.lang.constant.ClassDesc
import java.lang.invoke.MethodType
import java.lang.reflect.AnnotatedElement
import java.lang.reflect.AnnotatedParameterizedType
import java.lang.reflect.Constructor
import java.lang.reflect.Executable
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.ParameterizedType
import java.lang.reflect.TypeVariable

/*
 * The annotations of compiled methods and fields as the Kotlin compiler reads them: also those that are not kept at runtime, and those
 * whose class is not there, which reflection does not see. A class loader need not give the file of a class it defines: reflection reads
 * what it can of that one.
 */

/** The annotations of the result of a method. */
internal fun annotationsOfResult(executable: Executable): List<Annotation> =
    methodOf(executable)?.ownAnnotations(TypeAnnotation.TargetType.METHOD_RETURN) ?: annotationsAtRuntime(executable, executable.annotatedReturnType)

/**
 * The annotations of a field of a class or of one of its supertypes, or `null` where no file has it, or where the file of a class
 * that can hide it cannot be read. Reflection finds no field of a class where the type of another one is not there.
 */
internal fun annotationsOfField(type: Class<*>, name: String): List<Annotation>? {
    for (declaring in withSupertypes(type)) {
        val fields = (fileOf(declaring) ?: return null).fields()
        fields.firstOrNull { it.fieldName().equalsString(name) }?.let { return it.ownAnnotations(TypeAnnotation.TargetType.FIELD) }
    }
    return null
}

private fun withSupertypes(type: Class<*>): Sequence<Class<*>> =
    sequenceOf(type) + (listOfNotNull(type.superclass) + type.interfaces).asSequence().flatMap(::withSupertypes)

private fun AttributedElement.ownAnnotations(type: TypeAnnotation.TargetType): List<Annotation> =
    annotations(Attributes.runtimeVisibleAnnotations()) { it.annotations() } +
        annotations(Attributes.runtimeInvisibleAnnotations()) { it.annotations() } +
        typeAnnotations { it.targetType() == type }

/** The annotations of a parameter of a method or a constructor, or `null` where the file of its class cannot be read. */
internal fun annotationsOfParameter(executable: Executable, index: Int): List<Annotation>? = methodOf(executable)?.let { method ->
    // The first parameters of a constructor can be ones the source does not have, which the file does not count
    val ofParameter = { parameters: List<List<Annotation>> -> parameters.getOrNull(index - (executable.parameterCount - parameters.size)).orEmpty() }
    method.annotations(Attributes.runtimeVisibleParameterAnnotations()) { ofParameter(it.parameterAnnotations()) } +
        method.annotations(Attributes.runtimeInvisibleParameterAnnotations()) { ofParameter(it.parameterAnnotations()) } +
        method.typeAnnotations { it is TypeAnnotation.FormalParameterTarget && it.formalParameterIndex() == index }
}

/** The ones of them that are there at runtime. */
internal fun annotationsOfParameterAtRuntime(executable: Executable, index: Int): List<Annotation> =
    annotationsAtRuntime(executable.parameters[index], executable.annotatedParameterTypes.getOrNull(index))

/** The annotations of a type argument a class gives to one of the interfaces it extends, by their indices. */
internal fun annotationsOfTypeArgument(type: Class<*>, extended: Int, argument: Int): List<Annotation> =
    fileOf(type)?.typeAnnotations(argument) { it is TypeAnnotation.SupertypeTarget && it.supertypeIndex() == extended }
        ?: annotationsAtRuntime((type.annotatedInterfaces[extended] as? AnnotatedParameterizedType)?.annotatedActualTypeArguments?.get(argument))

/**
 * The annotations of elements that are there at runtime, with what they set of whether a value is null: the `when` of a `@Nonnull`. One whose
 * constant is not there any more says nothing.
 */
private fun annotationsAtRuntime(vararg elements: AnnotatedElement?): List<Annotation> = elements.flatMap { it?.annotations.orEmpty().toList() }.mapNotNull { annotation ->
    val type = annotation.annotationClass.java
    val applies = if (type.simpleName in NOT_NULL) type.declaredMethods.filter { it.name == "when" && it.returnType.isEnum && it.trySetAccessible() } else emptyList()
    try {
        Annotation.of(ClassDesc.of(type.name), applies.map { AnnotationElement.of(it.name, AnnotationValue.of(it.invoke(annotation))) })
    } catch (e: InvocationTargetException) {
        null
    }
}

/** The annotations of a bound of a type variable a method or a class declares, by its index. */
internal fun annotationsOfBound(variable: TypeVariable<*>, bound: Int): List<Annotation> {
    val declaration = variable.genericDeclaration
    val (file, target) = if (declaration is Executable) methodOf(declaration) to TypeAnnotation.TargetType.METHOD_TYPE_PARAMETER_BOUND
        else fileOf(declaration as Class<*>) to TypeAnnotation.TargetType.CLASS_TYPE_PARAMETER_BOUND
    val index = declaration.typeParameters.indexOf(variable)
    // The file counts the class a variable extends, also where there are only interfaces
    val first = variable.bounds.first().let { (it as? ParameterizedType)?.rawType ?: it }
    val boundIndex = if (first is Class<*> && first.isInterface) bound + 1 else bound
    return file?.typeAnnotations {
        it is TypeAnnotation.TypeParameterBoundTarget && it.targetType() == target && it.typeParameterIndex() == index && it.boundIndex() == boundIndex
    } ?: annotationsAtRuntime(variable.annotatedBounds[bound])
}

private fun <A : Attribute<A>> AttributedElement.annotations(attribute: AttributeMapper<A>, annotations: (A) -> List<Annotation>): List<Annotation> =
    findAttribute(attribute).map(annotations).orElse(emptyList())

/**
 * The annotations of the type at the target itself, an inner one with its outer types, not those of its elements or its type arguments.
 *
 * @param argument The index of the type argument whose annotations they are instead, or `null`
 */
private fun AttributedElement.typeAnnotations(argument: Int? = null, isTarget: (TypeAnnotation.TargetInfo) -> Boolean): List<Annotation> {
    val path = listOfNotNull(argument).map { TypeAnnotation.TypePathComponent.Kind.TYPE_ARGUMENT to it }
    val ofTarget = { annotations: List<TypeAnnotation> ->
        annotations.filter { annotation ->
            isTarget(annotation.targetInfo()) && path == annotation.targetPath().filter { it.typePathKind() != TypeAnnotation.TypePathComponent.Kind.INNER_TYPE }
                .map { it.typePathKind() to it.typeArgumentIndex() }
        }.map { it.annotation() }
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
    return fileOf(executable.declaringClass)?.methods()
        ?.firstOrNull { it.methodName().equalsString(name) && it.methodType().equalsString(descriptor) }
}

/** The file of a class, where it has one that can be read. It is read each time: a model is parsed as it is used, by one thread. */
private fun fileOf(type: Class<*>): ClassModel? = try {
    type.getResourceAsStream("/${type.name.replace('.', '/')}.class")?.use { ClassFile.of().parse(it.readBytes()) }
} catch (e: IllegalArgumentException) {
    null
}
