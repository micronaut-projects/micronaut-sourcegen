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
import io.micronaut.sourcegen.generator.CompiledConstants
import io.micronaut.sourcegen.model.AnnotationObjectDef
import io.micronaut.sourcegen.model.ClassDef
import io.micronaut.sourcegen.model.EnumDef
import io.micronaut.sourcegen.model.ExpressionDef.Constant
import io.micronaut.sourcegen.model.FieldDef
import io.micronaut.sourcegen.model.MethodDef
import io.micronaut.sourcegen.model.ObjectDef
import io.micronaut.sourcegen.model.VariableDef
import kotlin.reflect.KClass

/**
 * The name the JVM knows a method by: its own, or the one of its `@JvmName`, which may be a constant.
 *
 * @param objectDef The definition declaring the method
 * @param method    The method
 * @return The name, or `null` where it is a constant whose value is not known: of a class that is neither generated nor
 * on the path of the generator, and that the compiler does not look up
 */
internal fun KotlinWriteContext.jvmNameOf(objectDef: ObjectDef, method: MethodDef): String? {
    val annotation = method.annotations.find { it.type.name == JvmName::class.java.name } ?: return method.name
    return when (val name = annotation.values["name"]) {
        is String -> name
        is Constant -> name.value as? String
        is VariableDef.StaticField -> constantOf(name, objectDef) as? String
        else -> null
    }
}

/** The value of a constant that a definition names, or `null` where it is not known. */
private fun KotlinWriteContext.constantOf(field: VariableDef.StaticField, objectDef: ObjectDef): Any? {
    val fields = when (val owner = generationScope.definitionOf(field.ownerType, objectDef)) {
        null -> return CompiledConstants.valueOf(field, generationScope)
        is ClassDef -> owner.fields
        is EnumDef -> owner.fields
        is AnnotationObjectDef -> owner.fields
        else -> emptyList()
    }
    return (fields.find { it.name == field.name }?.initializer?.orElse(null) as? Constant)?.value
}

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

    /** The values of the fields that are initialized with a constant, by the name of the property. */
    private val values = HashMap<String, Any?>()

    /** The functions without parameters, by the name the JVM knows them by: `null` where that is not known. */
    private val functions = HashMap<String?, MutableList<FunSpec>>()

    /**
     * @param field    A static field of the definition
     * @param property The property it is written as
     */
    fun addProperty(field: FieldDef, property: PropertySpec) {
        // The annotation is left out of a constant
        if (KModifier.PRIVATE !in property.modifiers && field.annotations.none { it.type.name == JvmField::class.java.name }
            && !property.annotations.has(JvmField::class)) {
            properties.add(property)
            values[property.name] = (field.initializer.orElse(null) as? Constant)?.value
        }
    }

    /**
     * @param jvmName  The name the JVM knows a static method of the definition by, or `null` where that is not known
     * @param function The function it is written as
     */
    fun addFunction(jvmName: String?, function: FunSpec) {
        if (function.parameters.isEmpty()) {
            functions.getOrPut(jvmName) { ArrayList() }.add(function)
        }
    }

    /** @return The getters the constants are written with */
    fun build(): List<FunSpec> {
        val propertiesByGetter = properties.groupBy { getterName(it.name) }
        val functionNames = functions.values.flatMapTo(HashSet()) { named -> named.map { it.name } }
        return properties.filter { it.isConstant() }.mapNotNull { constant ->
            val name = getterName(constant.name)
            // A method of an unknown name may have this one
            val methods = functions[name].orEmpty() + functions[null].orEmpty()
            val others = propertiesByGetter.getValue(name).filter { it !== constant }
            val taken = methods.any { isSameJvmType(constant.type, erased(it.returnType, it)) }
                || others.any { isSameJvmType(constant.type, it.type) }
            // Beside a method of another type that Java can call, Java source could call neither of the two, and it would
            // call the getter in place of the one of `Object`
            val ambiguous = name == "getClass" || others.any { !it.isConstant() }
                || methods.any { KModifier.PRIVATE !in it.modifiers && !it.annotations.has(JvmSynthetic::class) }
            if (taken) null else {
                val functionName = generateSequence("get-${constant.name}") { "$it-" }.first(functionNames::add)
                buildGetter(constant, functionName, name, ambiguous)
            }
        }
    }

    private fun buildGetter(constant: PropertySpec, functionName: String, jvmName: String, synthetic: Boolean): FunSpec {
        // Only the JVM knows it by the name of the getter: Kotlin would take a function `isFlag` for the constant in a
        // reference to it, and has no two functions that only differ in the type they return
        val getter = FunSpec.builder(functionName)
            .addAnnotation(AnnotationSpec.builder(JvmName::class).addMember("%S", jvmName).build())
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
     * where Kotlin reads a carriage return as a line break: one with both is written on one line, with escapes.
     */
    private fun valueOf(constant: PropertySpec): CodeBlock {
        val value = values[constant.name]
        return if (value is String && '\n' in value && '\r' in value) CodeBlock.of("%L", escaped(value)) else constant.initializer!!
    }

    private fun escaped(value: String): String = value.map {
        when (it) {
            '"', '$' -> "\\$it"
            // KotlinPoet writes these two as a space and as a place to wrap the line
            '\u00b7', '\u2662' -> String.format("\\u%04x", it.code)
            else -> characterLiteralWithoutSingleQuotes(it)
        }
    }.joinToString("", "\"", "\"")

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
