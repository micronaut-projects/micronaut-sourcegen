/*
 * Copyright 2017-2023 original authors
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

import com.squareup.kotlinpoet.*
import io.micronaut.sourcegen.model.ExpressionDef.Constant
import io.micronaut.sourcegen.model.FieldDef
import io.micronaut.sourcegen.model.MethodDef
import kotlin.reflect.KClass

/**
 * The getters of the constants of a companion object. A constant was an ordinary property before it was one of the
 * compiler, and code compiled then calls the getter of the property, which a `const val` does not have.
 *
 * A private property and a `@JvmField` had none. The JVM has one method of a name and a type: a static method of the
 * definition is written in place of the getter, and constants that would share one, two of `String` named `value` and
 * `Value`, have none. Which members those are is told from the companion object as it is written, whose visibilities
 * and types are not always the ones of the model.
 */
internal class KotlinConstantGetters {

    /** The properties the JVM knows a getter of, or knew one of before they were constants. */
    private val properties = ArrayList<PropertySpec>()

    /** The functions without parameters, by the name the JVM knows them by. */
    private val functions = HashMap<String, MutableList<FunSpec>>()

    /**
     * @param field    A static field of the definition
     * @param property The property it is written as
     */
    fun addProperty(field: FieldDef, property: PropertySpec) {
        // The annotation is left out of a constant
        if (KModifier.PRIVATE !in property.modifiers && field.annotations.none { it.type.name == JvmField::class.java.name }
            && !property.annotations.has(JvmField::class)) {
            properties.add(property)
        }
    }

    /**
     * @param method   A static method of the definition
     * @param function The function it is written as
     */
    fun addFunction(method: MethodDef, function: FunSpec) {
        if (function.parameters.isEmpty()) {
            val annotation = method.annotations.find { it.type.name == JvmName::class.java.name }
            val name = annotation?.values?.get("name").let { if (it is Constant) it.value else it }
            functions.getOrPut(name?.toString() ?: method.name) { ArrayList() }.add(function)
        }
    }

    /** @return The getters the constants are written with */
    fun build(): List<FunSpec> {
        val propertiesByGetter = properties.groupBy { getterName(it.name) }
        return properties.filter { it.isConstant() }.mapNotNull { constant ->
            val name = getterName(constant.name)
            val methods = functions[name].orEmpty()
            val others = propertiesByGetter.getValue(name).filter { it !== constant }
            val taken = methods.any { isSameJvmType(constant.type, erased(it.returnType, it)) }
                || others.any { isSameJvmType(constant.type, it.type) }
            // Beside a method of another type that Java can call, Java source could call neither of the two
            val ambiguous = others.any { !it.isConstant() }
                || methods.any { KModifier.PRIVATE !in it.modifiers && !it.annotations.has(JvmSynthetic::class) }
            if (taken) null else buildGetter(constant, name, ambiguous)
        }
    }

    private fun buildGetter(constant: PropertySpec, name: String, synthetic: Boolean): FunSpec {
        // Only the JVM knows it by the name of the getter: Kotlin would take a function `isFlag` for the constant in a
        // reference to it, and has no two functions that only differ in the type they return
        val getter = FunSpec.builder("get-${constant.name}")
            .addAnnotation(AnnotationSpec.builder(JvmName::class).addMember("%S", name).build())
            .addModifiers(constant.modifiers - KModifier.CONST)
            .returns(constant.type)
            .addStatement("return %L", valueOf(constant))
        if (synthetic) {
            getter.addAnnotation(JvmSynthetic::class)
        }
        return getter.build()
    }

    /**
     * The value of a constant, and not the constant: Kotlin rejects any use of one that is `@Deprecated` with the level
     * ERROR or HIDDEN, or that asks for an opt-in. In a function KotlinPoet writes a string of several lines as a raw one,
     * where Kotlin reads a carriage return as a line break: the constant has it.
     */
    private fun valueOf(constant: PropertySpec): CodeBlock {
        val value = constant.initializer!!
        return if ('\r' in value.toString()) CodeBlock.of("%N", constant) else value
    }

    private fun PropertySpec.isConstant(): Boolean = KModifier.CONST in modifiers

    /** The name Kotlin gives the getter of a property. */
    private fun getterName(property: String): String {
        // A property that reads as a getter, `isEmpty`, has one of its own name
        val readsAsGetter = property.length > 2 && property.startsWith("is") && property[2] !in 'a'..'z'
        // Kotlin capitalizes the letters a to z only
        return if (readsAsGetter) property else "get" + property.replaceFirstChar { if (it in 'a'..'z') it.uppercaseChar() else it }
    }

    /** The type the JVM knows the type a function returns by: the bound of a type variable it declares. */
    private fun erased(type: TypeName?, function: FunSpec): TypeName? {
        val variable = (type as? TypeVariableName)?.let { returned -> function.typeVariables.find { it.name == returned.name } }
        return if (variable == null) type
            else erased(variable.bounds.first().let { it.copy(nullable = it.isNullable || type.isNullable) }, function)
    }

    /**
     * Whether the JVM has the same type for the one of a constant, a primitive or a `String`, and another: a nullable
     * `Int` is an `Integer`, where a nullable `String` is the same class.
     */
    private fun isSameJvmType(constant: TypeName, other: TypeName?): Boolean {
        val type = constant.copy(annotations = emptyList())
        return type == other?.copy(nullable = other.isNullable && type != STRING, annotations = emptyList())
    }

    private fun List<AnnotationSpec>.has(annotation: KClass<*>): Boolean =
        any { it.typeName == annotation.asClassName() }
}
