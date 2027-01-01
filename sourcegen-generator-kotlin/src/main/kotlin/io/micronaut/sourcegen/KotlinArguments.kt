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
import com.squareup.kotlinpoet.ParameterizedTypeName.Companion.parameterizedBy
import io.micronaut.sourcegen.generator.CalleeBounds
import io.micronaut.sourcegen.generator.InvokedSignature
import io.micronaut.sourcegen.generator.OverloadRules
import io.micronaut.sourcegen.generator.OverrideResolver
import io.micronaut.sourcegen.model.*
import io.micronaut.sourcegen.model.ExpressionDef.*
import io.micronaut.sourcegen.model.ExpressionDef.IfElse
import io.micronaut.sourcegen.model.ExpressionDef.Switch
import io.micronaut.sourcegen.model.StatementDef.*

/** The format of an explicit `as` cast of a rendered operand. */
internal const val CAST_FORMAT = "(%L as %T)"

/** A cast that needs no parentheses where it is written. */
internal const val AS_FORMAT = "%L as %T"

/*
 * The arguments of a call, cast where Kotlin would pick another overload or infer another type than the
 * bytecode does.
 */

/**
 * Renders call arguments, casting an `Object` value passed to a narrower parameter: the
 * verifier accepts it, the Kotlin compiler does not. Each argument is written by the first of the
 * [ARGUMENT_RULES] that applies to it.
 */
internal fun KotlinWriteContext.renderArguments(
    objectDef: ObjectDef?,
    methodDef: MethodDef,
    scope: KotlinRenderScope,
    owner: ClassTypeDef?,
    methodName: String?,
    callMethod: MethodDef?,
    parameterTypes: List<TypeDef>?,
    values: List<ExpressionDef>
): CodeBlock = renderArguments(argumentsOf(callOf(objectDef, methodDef, scope, owner, methodName, callMethod, parameterTypes, values)))

/**
 * Renders the arguments of a call of a method in parentheses, after the type argument of the method where that alone
 * tells it from an overload, or after those that only the type of the result tells.
 */
internal fun KotlinWriteContext.renderMethodArguments(
    objectDef: ObjectDef?,
    methodDef: MethodDef,
    scope: KotlinRenderScope,
    owner: ClassTypeDef?,
    callMethod: MethodDef,
    values: List<ExpressionDef>
): CodeBlock {
    val call = callOf(objectDef, methodDef, scope, owner, callMethod.name, callMethod, callMethod.parameters.map { it.type }, values)
    val arguments = argumentsOf(call)
    val builder = CodeBlock.builder()
    val types = arguments.firstNotNullOfOrNull { argument ->
        explicitTypeArgument(argument)?.let { type -> call.declaredVariables(this).map { name -> type.takeIf { name == call.inferredVariable(argument.index) } } }
    } ?: typeArgumentsOfResult(call, callMethod)
    if (types.any { it != null }) {
        // The others are inferred
        builder.add("<%L>", types.map { type -> if (type == null) CodeBlock.of("_") else CodeBlock.of("%T", asType(type, objectDef, methodDef)) }.joinToCode(", "))
    }
    return builder.add("(").add(renderArguments(arguments)).add(")").build()
}

/**
 * The type arguments that no parameter of a method names, as the one of an `emptyList()`, where its result has a `Comparable<? extends Number>`: that is cast
 * to the type of the model, and Kotlin infers nothing from a cast.
 *
 * @return One for each variable of the method, `null` for one that is inferred
 */
private fun KotlinWriteContext.typeArgumentsOfResult(call: Call, method: MethodDef): List<TypeDef?> {
    val (declared, variables) = (if (namesComparableOfJava(method.returnType)) declaredResult(call.owner, call.objectDef, method) else null) ?: return emptyList()
    val inferred = call.declaredTypes.orEmpty().flatMap { TypeOperations.variablesOf(it) }
    return variables.map { name -> if (name in inferred) null else typeOfVariable(name, declared, method.returnType) }
}

/** What a variable of a declared type is in the type of the model, which for a wildcard is its bound. */
private fun typeOfVariable(name: String, declared: TypeDef, type: TypeDef): TypeDef? {
    val named = TypeHierarchy.unwrap(declared)
    val given = (TypeHierarchy.unwrap(type) as? TypeDef.Wildcard)?.let { it.lowerBounds + it.upperBounds }?.first() ?: type
    return when (named) {
        is TypeDef.TypeVariable -> given.takeIf { named.name == name }
        is TypeDef.Wildcard -> (named.lowerBounds + named.upperBounds).firstNotNullOfOrNull { typeOfVariable(name, it, given) }
        is TypeDef.Array -> (TypeHierarchy.unwrap(given) as? TypeDef.Array)?.let { array ->
            // The variable can be of an array itself
            val dimensions = array.dimensions - named.dimensions
            typeOfVariable(name, named.componentType, if (dimensions > 0) TypeDef.array(array.componentType, dimensions) else array.componentType)
        }
        is ClassTypeDef.Parameterized -> named.typeArguments.zip((TypeHierarchy.unwrap(given) as? ClassTypeDef.Parameterized)?.typeArguments.orEmpty())
            .firstNotNullOfOrNull { (argument, other) -> typeOfVariable(name, argument, other) }
        else -> null
    }
}

private fun KotlinWriteContext.argumentsOf(call: Call): List<Argument> =
    call.values.mapIndexed { index, value -> Argument(call, index, value, sourceTypeOf(value, call.methodDef, call.objectDef)) }

private fun KotlinWriteContext.renderArguments(arguments: List<Argument>): CodeBlock =
    arguments.map { argument -> comparableArgument(argument, ARGUMENT_RULES.firstNotNullOf { rule -> rule(this, argument) }) }.joinToCode(", ")

/** An argument cast to the type of the parameter of a method that takes Java's `Comparable`. */
private fun KotlinWriteContext.comparableArgument(argument: Argument, rendered: CodeBlock): CodeBlock = with(argument) {
    // A null is only cast where that selects the overload
    val none = isNullLiteral(value)
    val type = if (none && rendered.toString() == "null") null else parameterOfJava(argument)
    when {
        // The array is spread, and any other value is an element of it
        type is ParameterizedTypeName && vararg -> if (valueType is TypeDef.Array) CodeBlock.of("*(%L as %T)", renderExpressionCode(objectDef, methodDef, scope, value), type)
            else castToTypeOfJava(rendered, type.typeArguments.single())
        type != null && value is NewInstance -> castToTypeOfJava(renderExpressionCode(objectDef, methodDef, scope, value, call.modelTypes!![index]), type)
        else -> castToTypeOfJava(rendered, type, none || type?.isNullable == true)
    }
}

/** The type of the parameter of a method that takes Java's `Comparable`, or `null` for any other. */
private fun KotlinWriteContext.parameterOfJava(argument: Argument): TypeName? = with(argument) {
    val types = call.modelTypes
    val name = if (call.callMethod?.isConstructor == true) MethodDef.CONSTRUCTOR else call.methodName
    val passed = if (vararg && valueType !is TypeDef.Array) valueType.array() else valueType
    if (types == null || name == null) null else typeOfJava(call.owner, objectDef, methodDef, SignaturePart(name, types, index, types[index]), passed)
}

/**
 * The type argument of the invoked method that another argument fixes, where the method and an overload both take a
 * checked value as the type the model gives it: `take<CharSequence>(text, reference)`. No cast of the value selects the
 * method then.
 */
private fun KotlinWriteContext.explicitTypeArgument(argument: Argument): TypeDef? = with(argument) {
    val variable = call.inferredVariable(index)
    if (variable == null || !selectsBySmartCast && !resultsInSmartCast(value, scope) || !satisfiesBounds(argument) || !overloadTakes(argument, valueType)
        || variable !in call.declaredVariables(this@explicitTypeArgument)) {
        return null
    }
    fixedTypes(call, variable).map { it.type }.distinct().singleOrNull()
        // One of a covariant type does not fix it: a `List<String>` is a `List<CharSequence>`
        ?.takeIf { type -> type == TypeDef.OBJECT || call.values.indices.none { other ->
            call.inferredVariable(other) == variable && !satisfiesBound(type, call.values[other].type(), objectDef, methodDef) } }
}

private fun Call.declaredVariables(context: KotlinWriteContext): List<String> =
    context.declaredVariables(owner, objectDef, methodName!!, sameArityTypes!!)

/**
 * What an argument gives a variable of the invoked method: the `String` of a `List<String>` passed to a `List<T>`.
 *
 *  type      The type argument
 *  invariant Whether the variable is of that type and of no supertype of it, as the one of a `List` can be
 */
private class FixedType(val type: TypeDef, val invariant: Boolean)

private fun KotlinWriteContext.fixedTypes(call: Call, variable: String): List<FixedType> =
    call.values.indices.mapNotNull { index -> fixedType(call.declaredTypes!![index], call.values[index].type(), variable) }

private fun KotlinWriteContext.fixedType(declared: TypeDef, type: TypeDef, variable: String, enclosedInvariant: Boolean = false): FixedType? {
    val parameterized = TypeHierarchy.unwrap(declared) as? ClassTypeDef.Parameterized ?: return null
    val container = parameterized.rawType.name
    val value = (TypeHierarchy.unwrap(type) as? ClassTypeDef)
        ?.let { TypeHierarchy.asSupertype(it, container, generationScope.hierarchyLookup()) } as? ClassTypeDef.Parameterized ?: return null
    return parameterized.typeArguments.zip(value.typeArguments).withIndex().firstNotNullOfOrNull { (index, types) ->
        val (named, given) = types
        // The keys of a map are not covariant
        val invariant = enclosedInvariant || container !in COVARIANT_TYPES && !(container == "java.util.Map" && index == 1)
        if ((TypeHierarchy.unwrap(named) as? TypeDef.TypeVariable)?.name == variable) {
            FixedType(given, invariant).takeIf { TypeHierarchy.unwrap(given) !is TypeDef.Wildcard }
        } else {
            fixedType(named, given, variable, invariant)
        }
    }
}

/**
 * A call whose arguments are rendered, with what the rules of its arguments look up once for all of them.
 *
 * @property emittedTypes      The parameters of a method of this class that override resolution narrowed, which it
 *                             is written with and the values passed to it are converted to
 * @property sameArityTypes    The parameters, where there is one for each value
 * @property signature         The signature of the invoked method, which says whether it takes varargs
 * @property varargs           Whether the method takes varargs
 * @property callee            The variables the invoked method declares, with the receiver's type arguments for its
 *                             class's
 * @property generated         Whether the owner is a generated definition
 * @property receiverArguments The type arguments of the receiver, by the variables of its class
 * @property declaredTypes     The parameters as the method declares them, a variable where the owner fixes it
 * @property selectingTypes    The types Kotlin selects an overload by, `null` for any reference: a parameter or a
 *                             local, which Kotlin smart casts after a check or a cast of the model
 * @property overloaded        Whether another overload would take the values of these types
 */
private class Call(
    val objectDef: ObjectDef?,
    val methodDef: MethodDef,
    val scope: KotlinRenderScope,
    val owner: ClassTypeDef?,
    val methodName: String?,
    val callMethod: MethodDef?,
    val values: List<ExpressionDef>,
    val emittedTypes: List<TypeDef>?,
    val sameArityTypes: List<TypeDef>?,
    val signature: InvokedSignature?,
    val varargs: Boolean,
    val callee: CalleeBounds,
    val generated: Boolean,
    val receiverArguments: Map<String, TypeDef>,
    val declaredTypes: List<TypeDef>?,
    val selectingTypes: List<TypeDef?>,
    val overloaded: Boolean
) {
    /** The parameters as the model names them, where there is one for each value. */
    val modelTypes: List<TypeDef>? = callMethod?.parameters?.map { it.type }?.takeIf { it.size == values.size } ?: sameArityTypes

    /** The name of the variable a parameter is declared as where the call infers it: none that the receiver fixes. */
    fun inferredVariable(index: Int): String? = declaredVariable(index)?.takeIf { it !in receiverArguments }

    /** The type argument of the receiver, where a parameter is declared as the variable it is of. */
    fun receiverArgument(index: Int): TypeDef? = declaredVariable(index)?.let { receiverArguments[it] }

    private fun declaredVariable(index: Int): String? = (declaredTypes?.get(index)?.let { TypeHierarchy.unwrap(it) } as? TypeDef.TypeVariable)?.name
}

private fun KotlinWriteContext.isComparison(call: Call): Boolean = isComparison(call.owner, call.objectDef, call.methodName, call.sameArityTypes)

private fun KotlinWriteContext.callOf(
    objectDef: ObjectDef?,
    methodDef: MethodDef,
    scope: KotlinRenderScope,
    owner: ClassTypeDef?,
    methodName: String?,
    callMethod: MethodDef?,
    parameterTypes: List<TypeDef>?,
    values: List<ExpressionDef>
): Call {
    val emittedTypes = if (callMethod != null) {
        OverrideResolver.emittedSignature(owner, objectDef, methodDef, callMethod, generationScope, true)
            ?.parameterTypes()
    } else {
        null
    }
    val sameArityTypes = (emittedTypes ?: parameterTypes)?.takeIf { it.size == values.size }
    // Only a method whose signature says so takes varargs
    val signature = if (methodName != null && sameArityTypes != null) {
        InvokedSignature.resolve(owner, methodName, sameArityTypes, generationScope)
    } else {
        null
    }
    // A generated owner, which cannot be loaded, takes varargs where its method overrides one that does
    val varargs = signature?.varargs == true || sameArityTypes != null && callMethod != null
        && generationScope.definitionOf(owner, objectDef)?.let { definition ->
            definition.methods.firstOrNull { declared -> declared.name == callMethod.name
                && declared.parameters.map { TypeHierarchy.erasedName(it.type, definition) } ==
                callMethod.parameters.map { TypeHierarchy.erasedName(it.type, definition) } }
                ?.let { overridesVarargs(definition, it) }
        } == true
    val receiverArguments = callMethod?.let { method ->
        OverrideResolver.receiverArguments(owner, objectDef, method, generationScope) - method.typeVariables.map { it.name }.toSet()
    }.orEmpty()
    val callee = CalleeBounds(callMethod?.typeVariables.orEmpty(), receiverArguments, false)
    val definition = generationScope.definitionOf(owner, objectDef)
    val declaredTypes = signature?.parameterTypes()?.takeIf { it.size == values.size }
        ?: definition?.let { declaredCallee(it, methodName.orEmpty(), sameArityTypes.orEmpty()) }?.parameters?.map { it.type }?.takeIf { it.size == values.size }
        ?: sameArityTypes
    val selectingTypes = values.mapIndexed { index, value ->
        // A cast would throw on the `null` the method may take, so that the value is not cast for its overload
        if (resultsInNull(value) && sameArityTypes != null
            && takesNullOrUnknown(owner, objectDef, methodName, sameArityTypes, declaredTypes?.get(index), index, callMethod?.returnType?.isNullable == true) == null) {
            sourceTypeOf(value, methodDef, objectDef)
        } else {
            selectingType(value, methodDef, objectDef, scope)
        }
    }
    val overloaded = methodName != null && sameArityTypes != null && OverloadRules.hasApplicableOverload(
        owner, definition, methodName, sameArityTypes, selectingTypes, generationScope)
    return Call(objectDef, methodDef, scope, owner, methodName, callMethod, values, emittedTypes, sameArityTypes,
        signature, varargs, callee, definition != null, receiverArguments, declaredTypes, selectingTypes, overloaded)
}

/**
 * The type of a value Kotlin selects an overload by, or `null` where that can be any reference: of the `null` literal, and
 * of a value an earlier check or cast smart cast. A `null` result tells a conditional or a switch no type, it is of the
 * others: `if (flag) 5 else null` is an `Int?`, whatever the model types it as.
 */
private fun KotlinWriteContext.selectingType(
    value: ExpressionDef,
    methodDef: MethodDef,
    objectDef: ObjectDef?,
    scope: KotlinRenderScope
): TypeDef? {
    if (isNullLiteral(value) || smartCastKey(value)?.let { scope.isSmartCast(it) } == true) {
        return null
    }
    return if (resultsInNull(value)) resultTypes(withoutUnwrittenCasts(value), methodDef, objectDef).singleOrNull()
        else sourceTypeOf(value, methodDef, objectDef)
}

/**
 * An argument of a call, with what the rules look at.
 *
 * @property call       The call
 * @property index      The index of the argument
 * @property value      The value
 * @property sourceType The type the source gives the value
 */
private class Argument(val call: Call, val index: Int, val value: ExpressionDef, val sourceType: TypeDef) {
    val objectDef get() = call.objectDef
    val methodDef get() = call.methodDef
    val scope get() = call.scope

    /** The parameter: a variable of the receiver's class is the type argument it is bound with, the `E` of a `List<String>`. */
    val parameterType: TypeDef? = call.sameArityTypes?.get(index)?.let { type ->
        if (call.emittedTypes != null) type else OverloadRules.receiverBound(type,
            call.signature?.parameterTypes()?.takeIf { it.size == call.values.size }?.get(index),
            call.callMethod?.typeVariables.orEmpty(), call.receiverArguments)
    }

    /** The types cast to: a variable the invoked method declares names the one of the caller, whose bounds they are. */
    val castTypes: List<TypeDef>? = parameterType?.let { if (call.callee.names(it)) call.callee.of(it) else listOf(it) }

    val castType: TypeDef? = castTypes?.first()

    /** Whether the parameter is a variable of several bounds, which no type a value is cast to stands for. */
    val severalBounds: Boolean = castTypes != null && castTypes.count { it != TypeDef.OBJECT } > 1

    /** What the parameter is, beneath the annotations of its type. */
    val parameterKind: TypeDef? = parameterType?.let { TypeHierarchy.unwrap(it) }

    /** Whether the value is the array passed as the varargs, or one of them. */
    val vararg: Boolean = call.varargs && index == call.values.size - 1 && parameterType is TypeDef.Array

    val valueType: TypeDef = value.type()

    /** The name of the value, where it is a parameter or a local an earlier cast smart cast. */
    val smartCast: String? = stableName(value)?.takeIf { scope.isSmartCast(it) }

    /** Whether the parameter is a variable of the class, which is fixed: one the invoked method declares is inferred. */
    val fixedVariable: Boolean = parameterKind is TypeDef.TypeVariable
        && call.callMethod?.typeVariables?.none { it.name == parameterKind.name } != false

    /** Whether the value is cast to the parameter, which Kotlin does not take it as. */
    val needsCast: Boolean = parameterType != null && (requiresImplicitCast(parameterType, valueType)
        || !vararg && valueType == TypeDef.OBJECT
        && (parameterKind is TypeDef.Array || fixedVariable)
        // A value of a variable, or an array of another component, where an override narrowed the
        // parameter
        || !vararg && valueType is TypeDef.TypeVariable
        && parameterType is ClassTypeDef && parameterType != TypeDef.OBJECT
        // A value of another variable, a class, an array or a primitive, where an override narrowed
        // the parameter to a variable of the class, which is fixed - not one the invoked method
        // declares, which is inferred
        || !vararg && fixedVariable && parameterType != valueType
        && (valueType is TypeDef.TypeVariable || valueType is ClassTypeDef
        || valueType is TypeDef.Array || valueType is TypeDef.Primitive)
        || !vararg && valueType is TypeDef.Array && parameterType is TypeDef.Array
        && valueType != parameterType
        || !vararg && parameterKind !is TypeDef.TypeVariable && narrowsSupertypeConstant(parameterType, value))

    /** The value passed: cast to the parameter where it needs to be. */
    val passed: ExpressionDef by lazy {
        if (!needsCast || isNullLiteral(value)) {
            // `null` needs no cast, and one to a type that is not nullable throws
            value
        } else {
            // A compiled method takes `null` where the bytecode passes it on: a cast to a type that is not
            // nullable would throw, but of constants, which are no null
            val parameterType = parameterType!!
            value.cast(if (call.generated || parameterType.isPrimitive || resultsInValues(value) || KotlinJavaMappings.isKotlinBuiltIn(call.owner)
                || isKotlinClass(call.owner) && declaresNullableParameter(call.owner, call.methodName, call.sameArityTypes!!, index) != true) parameterType
                else parameterType.makeNullable())
        }
    }

    /** Whether the value is converted to the primitive of the parameter, which selects the overload. */
    val convertsToPrimitive: Boolean get() = parameterKind is TypeDef.Primitive
        && (passed !== value || primitiveConversion(parameterKind, sourceType) != null)

    /**
     * Whether an earlier check or cast smart cast the value, so that it has to be cast to select the overload the model
     * calls: a parameter, a local, or a field that nothing else casts, which Kotlin smart casts where it is a `val`.
     */
    val selectsBySmartCast: Boolean get() = !convertsToPrimitive
        && (smartCast != null || passed === value && smartCastKey(value)?.let { scope.isSmartCast(it) } == true)
}

/** The types Kotlin maps to ones of covariant elements: a `List<String>` is a `List<String?>`. */
private val COVARIANT_TYPES = setOf("java.lang.Iterable", "java.util.Iterator", "java.util.ListIterator", "java.util.Collection", "java.util.List", "java.util.Set")

/** The rules of an argument, in order: the first that writes it applies, and the last writes any. */
private val ARGUMENT_RULES: List<(KotlinWriteContext, Argument) -> CodeBlock?> = listOf(
    KotlinWriteContext::narrowedParameterArgument,
    KotlinWriteContext::intersectionArrayArgument,
    KotlinWriteContext::smartCastToBoundsArgument,
    KotlinWriteContext::smartCastSpreadArgument,
    KotlinWriteContext::smartCastArgument,
    KotlinWriteContext::smartCastComposedArgument,
    KotlinWriteContext::retypedLiteralArgument,
    KotlinWriteContext::inferredVariableArgument,
    KotlinWriteContext::boundCastArgument,
    KotlinWriteContext::invariantArgument,
    KotlinWriteContext::spreadArgument,
    KotlinWriteContext::pinnedOverloadArgument,
    KotlinWriteContext::convertedArgument
)

/**
 * An override narrowed the parameter the value names - `Any` to `String` - which would select another overload
 * than the one the model calls: its type is kept. Written out, since in the model the cast is to the type the value
 * already has, which is dropped.
 */
private fun KotlinWriteContext.narrowedParameterArgument(argument: Argument): CodeBlock? = with(argument) {
    if (parameterType == null || vararg || value is Constant || isSupertypeConstant(value)
        || sourceType == value.type() || parameterType == sourceType) {
        return null
    }
    val (operand, type) = selectedAs(argument, castType!!)
    CodeBlock.of(CAST_FORMAT, operand, type)
}

/**
 * An array of a variable of several bounds, which no array type expresses: a generic helper's variable is inferred
 * as them.
 */
private fun KotlinWriteContext.intersectionArrayArgument(argument: Argument): CodeBlock? = with(argument) {
    if (parameterKind !is TypeDef.Array || vararg) {
        return null
    }
    val component = TypeHierarchy.unwrap(parameterKind.componentType)
    val bounds = if (component is TypeDef.TypeVariable && call.callee.names(component)) call.callee.of(component) else null
    if (bounds == null || bounds.size <= 1) {
        return null
    }
    renderIntersectionArray(objectDef, methodDef, scope, value, bounds, parameterKind.dimensions, parameterType!!.isNullable)
}

/** Every bound is cast to, whatever an earlier cast made of the value. */
private fun KotlinWriteContext.smartCastToBoundsArgument(argument: Argument): CodeBlock? = with(argument) {
    if (parameterType == null || castTypes == null || smartCast == null || !severalBounds) {
        return null
    }
    val name = renderExpressionCode(objectDef, methodDef, scope, value)
    val builder = CodeBlock.builder().add("kotlin.run { ")
    castTypes.filter { it != TypeDef.OBJECT }.forEach { builder.add("%L as %T; ", name, asStarProjected(it, objectDef)) }
    builder.add("%L }", name).build()
}

/** An array passed as the varargs is still spread, as the array type the model gives it. */
private fun KotlinWriteContext.smartCastSpreadArgument(argument: Argument): CodeBlock? = with(argument) {
    if (parameterType == null || castType == null || !selectsBySmartCast || !vararg
        || TypeHierarchy.unwrap(sourceType) !is TypeDef.Array) {
        return null
    }
    CodeBlock.of("*(%L as %T)", renderExpressionCode(objectDef, methodDef, scope, value), asType(castType, objectDef, methodDef))
}

/**
 * A value an earlier bound cast smart cast is passed as the type the model gives it, which keeps the overload the
 * model calls - an element of varargs as their component, and a variable of the invoked method as its bound.
 */
private fun KotlinWriteContext.smartCastArgument(argument: Argument): CodeBlock? = with(argument) {
    if (parameterType == null || castType == null || !selectsBySmartCast || severalBounds || smartCast == null && mayRefuseNull(argument)) {
        return null
    }
    val passedType = if (vararg) (TypeHierarchy.unwrap(castType) as? TypeDef.Array)?.let { array ->
        if (array.dimensions == 1) array.componentType else TypeDef.array(array.componentType, array.dimensions - 1)
    } ?: castType else if (smartCast == null || explicitTypeArgument(argument) != null) modeledType(argument) else castType
    val (operand, type) = selectedAs(argument, passedType)
    CodeBlock.of(AS_FORMAT, operand, type)
}

/**
 * The type a value is passed as that Kotlin knows more of: the model's, of which a variable of the invoked method is
 * inferred, where no overload takes a value of it, or the call names the type argument. An argument that fixes the variable
 * in a way that is not known takes no other.
 */
private fun KotlinWriteContext.modeledType(argument: Argument): TypeDef = with(argument) {
    val variable = call.inferredVariable(index)
    if (variable != null && satisfiesBounds(argument)
        && (!overloadTakes(argument, valueType) || explicitTypeArgument(argument) != null
            || fixesVariable(call.declaredTypes.orEmpty(), variable) && fixedTypes(call, variable).isEmpty())) valueType else castType!!
}

/** Whether another overload takes a value of the type as the argument. */
private fun KotlinWriteContext.overloadTakes(argument: Argument, type: TypeDef): Boolean = with(argument) {
    call.overloaded && OverloadRules.hasApplicableOverload(call.owner, generationScope.definitionOf(call.owner, objectDef), call.methodName!!,
        call.sameArityTypes!!, call.selectingTypes.mapIndexed { other, selecting -> if (other == index) type else selecting }, generationScope)
}

/**
 * The value and the type it is cast to for the overload it selects. Where the value can be null and the method takes it,
 * the type is nullable, and the value is written as it is and not asserted. Where nothing tells whether the
 * method takes it, or Kotlin does not know of the null, a conditional is not put in brackets: the cast applies to its last
 * result, which makes it one of the type, and does not throw on the others.
 */
private fun KotlinWriteContext.selectedAs(
    argument: Argument,
    type: TypeDef,
    name: TypeName = asType(type, argument.objectDef, argument.methodDef)
): Pair<CodeBlock, TypeName> = with(argument) {
    // An element of varargs can be of a primitive, where the array takes null
    val takesNull = if (type.isPrimitive || !canBeNull(argument)) false else takesNull(argument)
    val nullable = takesNull == true
    val operand = renderExpressionCode(objectDef, methodDef, scope, value, acceptsNull = nullable)
    val bare = !nullable && !castSplits(value) && (takesNull == null || resultsInPlatformType(argument) && !canBeNullLiteral(value))
    (if (bare) operand else castOperand(value, operand)) to if (nullable) takingNull(type, name, functionsAround(methodDef, objectDef), objectDef) else name
}

/** The part of a value a cast after it applies to: the last branch of a conditional. */
private fun lastResult(value: ExpressionDef): ExpressionDef = if (value is IfElse) lastResult(value.elseExpression) else value

/** Whether a cast after the value applies to a part of its last result: to the 2 of `1 + 2`. */
private fun castSplits(value: ExpressionDef): Boolean =
    lastResult(value).let { it !is Switch && requiresCastOperandParentheses(unwrapCasts(it)) }

private fun KotlinWriteContext.canBeNull(argument: Argument): Boolean = with(argument) {
    value.type().isNullable || canBeNull(value, methodDef, objectDef, scope)
}

private fun KotlinWriteContext.resultsInPlatformType(argument: Argument): Boolean =
    anyResult(argument.value) { isOfPlatformType(withoutUnwrittenCasts(it), argument.objectDef) }

private fun KotlinWriteContext.takesNull(argument: Argument): Boolean? = with(argument) {
    if (call.sameArityTypes == null) false else takesNullOrUnknown(call.owner, objectDef, call.methodName, call.sameArityTypes,
        call.declaredTypes?.get(index), index, call.callMethod?.returnType?.isNullable == true)
}

/**
 * Whether the value can be null and nothing tells whether the parameter takes it. The value is passed as it is then: a cast to a type that is not nullable would throw, and one to a type that is might not compile.
 */
private fun KotlinWriteContext.mayRefuseNull(argument: Argument): Boolean = canBeNull(argument) && takesNull(argument) == null

/**
 * A conditional or a `when` of values an earlier cast smart cast is of the type they were cast to: the cast to the
 * parameter keeps the overload the model calls. It can check them itself: `if (p is Long) p else null`.
 */
private fun KotlinWriteContext.smartCastComposedArgument(argument: Argument): CodeBlock? = with(argument) {
    if (parameterType == null || convertsToPrimitive || severalBounds || vararg || value !is IfElse && value !is Switch) {
        return null
    }
    val smartCast = composedOf(value).any { result -> stableName(result)?.let { scope.isSmartCast(it) } == true }
    if (!smartCast && (passed !== value || !resultsInSmartCast(value, scope))
        || mayRefuseNull(argument) && (!smartCast || canBeNullLiteral(lastResult(value)))
        || isComparedObject(argument)) {
        return null
    }
    val (operand, type) = selectedAs(argument, if (smartCast && explicitTypeArgument(argument) == null) castType!! else modeledType(argument))
    CodeBlock.of(CAST_FORMAT, operand, type)
}

/** Whether the argument is the `Object` of a comparison: Kotlin's `Comparable<in String>` takes no `Any`, and has no other overload to keep. */
private fun KotlinWriteContext.isComparedObject(argument: Argument): Boolean = with(argument) {
    castType == TypeDef.OBJECT && !call.overloaded && isComparison(call)
}

/** Whether a conditional or a switch results in a variable that was smart cast, or that it checks or casts itself. */
private fun resultsInSmartCast(value: ExpressionDef, scope: KotlinRenderScope): Boolean {
    val variables = buildSet { anyResult(value) { result -> smartCastKey(result)?.let { add(it) }; false } }
    var checked = variables.any { scope.isSmartCast(it) }
    visitExpressions(value) { nested ->
        val operand = when (nested) {
            is InstanceOf -> nested.expression
            is Cast -> nested.expressionDef.takeIf { it.type() != nested.type }
            else -> null
        }
        checked = checked || operand != null && smartCastKey(operand) in variables
    }
    return checked
}

/**
 * An integer literal is cast to its own type where Kotlin infers a variable of the invoked method from it and from a
 * number of another type: the 5 of `List.of(5, 6L)` would be a Long. One whose type does not satisfy the bounds of the
 * variable is cast to them.
 */
private fun KotlinWriteContext.retypedLiteralArgument(argument: Argument): CodeBlock? = with(argument) {
    val variable = call.inferredVariable(index)
    if (variable == null || passed !== value || !satisfiesBounds(argument) || !isIntegerLiteral(value) && (value as? Constant)?.value !is Int
        || call.values.indices.none { call.inferredVariable(it) == variable && retypesIntegerLiterals(call.values[it], methodDef, objectDef, scope) }) {
        return null
    }
    val nullable = canBeNullLiteral(value)
    pinnedOverloadArgument(argument) ?: CodeBlock.of(AS_FORMAT,
        castOperand(value, renderExpressionCode(objectDef, methodDef, scope, value, acceptsNull = nullable)),
        asType(value.type(), objectDef, methodDef).copy(nullable = nullable))
}

/** Whether the type of the value satisfies every bound of the variable it is inferred as. */
private fun KotlinWriteContext.satisfiesBounds(argument: Argument): Boolean = with(argument) {
    castTypes.orEmpty().all { it == TypeDef.OBJECT || satisfiesBound(it, valueType, objectDef, methodDef) }
}

/** A value inferred as a variable of the invoked method has to satisfy every bound. */
private fun KotlinWriteContext.inferredVariableArgument(argument: Argument): CodeBlock? = with(argument) {
    if (castTypes == null || vararg || parameterKind !is TypeDef.TypeVariable || fixedVariable) {
        return null
    }
    val nullable = canBeNull(argument) && takesNull(argument) == true
    if (satisfiesBounds(argument)) {
        assertedResult(argument, value,
            renderExpressionCode(objectDef, methodDef, scope, value, acceptsNull = nullable, takesNullable = nullable && isComposed(value)))
    } else {
        renderCalleeCast(objectDef, methodDef, scope, value, castTypes, nullable)
    }
}

/** A value cast to a variable the invoked method declares is cast to its bounds. */
private fun KotlinWriteContext.boundCastArgument(argument: Argument): CodeBlock? = with(argument) {
    if (!needsCast || castTypes == null || castType == parameterType) {
        return null
    }
    renderCalleeCast(objectDef, methodDef, scope, value, castTypes)
}

/** Type arguments are invariant: a `Supplier<Int>` is no `Supplier<Number>` without a cast. */
private fun KotlinWriteContext.invariantArgument(argument: Argument): CodeBlock? = with(argument) {
    if (needsCast || parameterType !is ClassTypeDef.Parameterized || valueType !is ClassTypeDef.Parameterized
        || parameterType.rawType.name != valueType.rawType.name || parameterType.typeArguments == valueType.typeArguments
        || parameterType.typeArguments.any { TypeHierarchy.unwrap(it) is TypeDef.Wildcard || TypeHierarchy.unwrap(it) is TypeDef.TypeVariable }
        || valueType.typeArguments.any { TypeHierarchy.unwrap(it) is TypeDef.Wildcard || TypeHierarchy.unwrap(it) is TypeDef.TypeVariable }) {
        return null
    }
    CodeBlock.of(CAST_FORMAT, renderExpressionCode(objectDef, methodDef, scope, value), asType(parameterType, objectDef, methodDef))
}

/** An array passed as the varargs is spread, or it would be their single element. */
private fun KotlinWriteContext.spreadArgument(argument: Argument): CodeBlock? = with(argument) {
    if (!vararg || valueType !is TypeDef.Array) {
        return null
    }
    val rendered = renderExpressionCode(objectDef, methodDef, scope, passed)
    CodeBlock.builder().add("*").add(if (passed is Cast) addParentheses(rendered) else rendered).build()
}

/**
 * The cast names the overload of the model where another would take the value - a primitive through its numeric
 * conversion, which a cast of the boxed value is not: `abs(value.toLong())`.
 */
private fun KotlinWriteContext.pinnedOverloadArgument(argument: Argument): CodeBlock? = with(argument) {
    if (passed !== value || !call.overloaded || parameterType == null || vararg
        || !pinsOverload(argument, parameterType)
        // Converted to the primitive, which selects the overload
        || parameterKind is TypeDef.Primitive && resultsInSupertypeConstant(value) && value !is Constant) {
        return null
    }
    val conversion = if (isNullLiteral(value)) null else primitiveConversion(parameterType, sourceType)
    if (conversion != null) {
        return convertedPrimitiveArgument(argument, conversion)
    }
    if (parameterKind is TypeDef.Primitive && KotlinConversions.coerce(value, parameterType) !== value) {
        // Unboxed as any number, which selects the overload too: a cast to the primitive takes its own box only
        return null
    }
    val (operand, type) = if (isNullLiteral(value)) CodeBlock.of("null") to asType(parameterType.makeNullable(), objectDef)
        else selectedAs(argument, parameterType, asType(parameterType, objectDef))
    CodeBlock.of(CAST_FORMAT, operand, type)
}

/** Whether the parameter pins the overload the argument selects. */
private fun KotlinWriteContext.pinsOverload(argument: Argument, parameterType: TypeDef): Boolean = with(argument) {
    OverloadRules.pinsOverload(parameterType, call.selectingTypes[index]
        // A variable named alone selects by the bound declared where the call is written
        ?.let { OverloadRules.lexicalErasure(it, objectDef, methodDef) },
        call.callMethod?.typeVariables.orEmpty())
}

/** The argument converted to the primitive of the overload: `value.toLong()`. */
private fun KotlinWriteContext.convertedPrimitiveArgument(argument: Argument, conversion: String): CodeBlock = with(argument) {
    appendConversion(objectDef, methodDef, renderExpressionCode(objectDef, methodDef, scope, value), value, conversion)
}

/** A primitive is converted to the parameter, which Kotlin does not widen it to. */
private fun KotlinWriteContext.convertedArgument(argument: Argument): CodeBlock = with(argument) {
    val converted = if (parameterType != null && !vararg) KotlinConversions.coerce(passed, parameterType) else passed
    if (fixedVariable && !vararg) {
        renderVariableConstant(objectDef, methodDef, scope, converted, parameterType!!)?.let { return it }
    }
    if (converted is Constant && converted.value is Number && isByteOrShort(converted.type) && parameterType != null
        && isByteOrShort(parameterType)) {
        CodeBlock.of("%L", converted.value)
    } else {
        val takesNull = takesNullValue(argument)
        val rendered = renderExpressionCode(objectDef, methodDef, scope, converted,
            acceptsNull = takesNull ?: takesNullAsDeclared(argument),
            takesNullable = takesNull == true && isComposed(value))
        assertedResult(argument, converted, rendered)
    }
}

/** Whether the parameter takes null where the argument can be one, or `null` where that is not known. An element of varargs is asserted. */
private fun KotlinWriteContext.takesNullValue(argument: Argument): Boolean? = when {
    argument.vararg -> false
    // A value is cast to a variable the receiver gives as it is, and not to the nullable type of it
    isReceiverArgumentNullable(argument, true) -> true
    canBeNull(argument) -> takesNull(argument)
    else -> null
}

/** Whether the parameter the call declares for an argument that is not known to be null takes one. */
private fun KotlinWriteContext.takesNullAsDeclared(argument: Argument): Boolean = with(argument) {
    call.sameArityTypes != null
        && takesNull(call.owner, objectDef, call.methodName, call.sameArityTypes, index)
        // Asserted where nothing tells whether the parameter takes null, as the results of several types are
        && !retypesIntegerLiterals(resultsOf(value), valueType, methodDef, objectDef, scope)
}

/** The result of a call that can be null, asserted where the parameter takes none, or an element of varargs, whose cast is checked. */
private fun KotlinWriteContext.assertedResult(argument: Argument, result: ExpressionDef, rendered: CodeBlock): CodeBlock = with(argument) {
    if (vararg) {
        // An element keeps its type, which can be the one of a variable of the method
        return checkedElement(result, rendered, asType(result.type(), objectDef, methodDef))
    }
    if (castsNullableResult(result) && takesNull(argument) == false && !isReceiverArgumentNullable(argument)) {
        return CodeBlock.of("(%L)!!", rendered)
    }
    if (valueType.isPrimitive) {
        return rendered
    }
    if (calleeOf(result, objectDef) == null) {
        return if (refusesNullable(argument, result) || refusesComparedNull(argument, result)) asserted(result, rendered) else rendered
    }
    if (refusesNullableResult(argument, result)) CodeBlock.of("%L!!", rendered) else rendered
}

/** Whether the parameter takes no result of a call that can be null. */
private fun KotlinWriteContext.refusesNullableResult(argument: Argument, result: ExpressionDef): Boolean = with(argument) {
    // The model need not say what an annotation of a compiled method does, nor that a value of a variable can be null
    val named = isTypedNullable(result, valueType.isNullable, objectDef)
    val typedNullable = named || !takesVariable(argument) && isNullableVariable(result.type(), functionsAround(methodDef, objectDef), objectDef)
    (valueType.isNullable || typedNullable) && refusesNull(argument, result, typedNullable, valueType.isNullable || named)
}

/** Whether the parameter takes no value that Kotlin types as nullable, which is no result of a call. */
private fun KotlinWriteContext.refusesNullable(argument: Argument, value: ExpressionDef): Boolean = with(argument) {
    (valueType.isNullable || !takesVariable(argument))
        && isKotlinNullable(value, objectDef, methodDef, scope) && refusesNull(argument, value, true)
}

/** Whether the parameter is the one of a comparison that takes no null literal: the comparison of Java takes it, and throws. */
private fun KotlinWriteContext.refusesComparedNull(argument: Argument, value: ExpressionDef): Boolean = with(argument) {
    canBeNullLiteral(value) && isComparison(call) && !isReceiverArgumentNullable(argument) && takesNull(argument) == false
}

/** Whether the parameter is a variable of a class, which a value of the variable is passed as, and not one the call infers. */
private fun KotlinWriteContext.takesVariable(argument: Argument): Boolean = with(argument) {
    (parameterKind is TypeDef.TypeVariable && call.inferredVariable(index) == null || isReceiverArgumentNullable(argument)) && !isDeclaredNotNull(argument)
}

/**
 * Whether the parameter is a variable of the receiver's class that stands for a type that can be null, as the one of a `Holder<String?>`,
 * where its declaration does not say that it is not null.
 */
private fun KotlinWriteContext.isReceiverArgumentNullable(argument: Argument, annotated: Boolean = false): Boolean = with(argument) {
    call.receiverArgument(index)?.let { isNullableArgument(call, (it as? TypeDef.Wildcard)?.lowerBounds?.firstOrNull() ?: it, annotated) } == true
        && !isDeclaredNotNull(argument)
}

/** Whether the declaration of the parameter says that it is not null, whatever its variable stands for. */
private fun KotlinWriteContext.isDeclaredNotNull(argument: Argument): Boolean = with(argument) {
    !call.generated && call.sameArityTypes != null && isDeclaredNotNull(call.owner, call.methodName, call.sameArityTypes, index)
}

/**
 * Whether the parameter takes no null result. The one of a generated method that is the variable it infers is refused too where
 * a Kotlin function nothing is known of takes it: it would not compile. A variable of the invoked method takes null but for its
 * bounds and the type another argument gives it.
 *
 * @param typedNullable Whether Kotlin types the result as nullable
 * @param nullableType  Whether it does as the type is nullable, and not as the one of a variable
 */
private fun KotlinWriteContext.refusesNull(argument: Argument, result: ExpressionDef, typedNullable: Boolean, nullableType: Boolean = false): Boolean = with(argument) {
    val variable = call.inferredVariable(index)
    val annotated = calleeOf(result, objectDef)?.let { (owner, method) -> generationScope.definitionOf(owner, objectDef) == null && returnsNullable(owner, method) } == true
    val fixed = variable != null && typedNullable && (invokedDefinition(call)?.let { variablesAbove(variable, it) } ?: setOf(variable))
        .any { name -> fixedTypes(call, name).any { it.invariant && !isNullableArgument(call, it.type, annotated) } }
    when (if (isReceiverArgumentNullable(argument, annotated)) true else takesNull(argument)) {
        true -> false
        false -> variable == null || fixed || isBoundedVariable(variable, call, nullableType)
        null -> (fixed || variable == null && returnsVariable(result, objectDef))
            && (KotlinJavaMappings.isKotlinMember(call.owner, call.methodName) || isKotlinClass(call.owner, generationScope.typeLookup()))
    }
}

/** The class and the method a value is the result of. */
internal fun calleeOf(value: ExpressionDef, objectDef: ObjectDef?): Pair<ClassTypeDef?, MethodDef>? = when (value) {
    is InvokeInstanceMethod -> ownerOf(objectDef, value.instance.type()) to value.method
    is InvokeStaticMethod -> value.classDef to value.method
    else -> null
}

/**
 * Whether Kotlin types a result as nullable: the one of a generated method, or of a compiled method that is annotated so, also where the model does not
 * know of it. The one of a Java method that has no annotation is of a platform type, which is passed as it is.
 *
 * @param nullable Whether the model says that the result can be null
 */
internal fun KotlinWriteContext.isTypedNullable(result: ExpressionDef, nullable: Boolean, objectDef: ObjectDef?): Boolean {
    val (owner, method) = calleeOf(result, objectDef) ?: return false
    val generated = generationScope.definitionOf(owner, objectDef) != null
    return nullable && (generated || isKotlinClass(owner, generationScope.typeLookup())) || !generated && returnsNullable(owner, method)
}

/** Whether a value is the result of a generated method that returns a variable it declares. */
private fun KotlinWriteContext.returnsVariable(value: ExpressionDef, objectDef: ObjectDef?): Boolean {
    val (owner, method) = calleeOf(value, objectDef) ?: return false
    val declared = generationScope.definitionOf(owner, objectDef)?.let { declaredCallee(it, method.name, method.parameters.map { parameter -> parameter.type }) }
    val returned = declared?.let { TypeHierarchy.unwrap(it.returnType) } as? TypeDef.TypeVariable
    return returned != null && declared.typeVariables.any { it.name == returned.name }
}

/**
 * Whether a variable of the invoked method has bounds that are not nullable, or is one of a compiled method that takes no null.
 *
 * @param nullableType Whether a value of a nullable type is passed: the result of the call is nullable too then where it names the variable, and it
 *                     can be used as one that is not
 */
private fun KotlinWriteContext.isBoundedVariable(variable: String, call: Call, nullableType: Boolean): Boolean {
    val definition = generationScope.definitionOf(call.owner, call.objectDef) ?: return true
    val method = invokedDefinition(call) ?: return false
    // A bound can be a variable of the class, which the receiver gives
    val above = variablesAbove(variable, method)
    val constrainsResult = nullableType && TypeOperations.mentionsVariable(method.returnType) { it in above }
    return method.typeVariables.any { it.name == variable && (constrainsResult && it.bounds.isNotEmpty() || !isNullableVariable(it, listOf(method), definition)) }
        || above.any { name -> call.receiverArguments[name]?.let { !isNullableArgument(call, it) } == true }
}

/** The generated method a call invokes. */
private fun KotlinWriteContext.invokedDefinition(call: Call): MethodDef? =
    generationScope.definitionOf(call.owner, call.objectDef)?.let { declaredCallee(it, call.methodName!!, call.sameArityTypes!!) }

/**
 * Whether a type argument, of the receiver or of the type of a value, is one that can be null.
 *
 * @param annotated Whether it is for a value that Kotlin types as the nullable type of a variable, which the variable itself does not take. Only
 *                  a compiled method says so: the type is written as the variable
 */
private fun KotlinWriteContext.isNullableArgument(call: Call, type: TypeDef, annotated: Boolean = false): Boolean =
    if (annotated) type.isNullable && TypeHierarchy.unwrap(type) !is TypeDef.TypeVariable
    else type.isNullable || isNullableVariable(type, functionsAround(call.methodDef, call.objectDef), call.objectDef)

/**
 * A value cast to the bounds of a variable the invoked method declares: an unbounded wildcard of one is
 * `*`, and a value of several bounds is smart cast to each of them, where it is a parameter or a local.
 */
private fun KotlinWriteContext.renderCalleeCast(
    objectDef: ObjectDef?,
    methodDef: MethodDef,
    scope: KotlinRenderScope,
    value: ExpressionDef,
    castTypes: List<TypeDef>,
    nullable: Boolean = false
): CodeBlock {
    var operand = renderExpressionCode(objectDef, methodDef, scope, value, acceptsNull = nullable)
    val bounds = castTypes.filter { it != TypeDef.OBJECT }.ifEmpty { castTypes }
    val stable = stableName(value)
    if (bounds.size > 1) {
        // Written within a statement, whose continuation lines are indented twice: the body is indented
        // once from the statement, and the closing brace aligned with it. A parameter or a local is smart
        // cast to each bound; another value is read once, into the argument of `let`
        val block = CodeBlock.builder()
        val name = if (stable != null) {
            // Qualified: a member function named run would be resolved first
            block.add("kotlin.run {\n")
            operand
        } else {
            if (requiresMethodCallTargetParentheses(value)) {
                operand = addParentheses(operand)
            }
            block.add("%L.let { arg ->\n", operand)
            CodeBlock.of("arg")
        }
        block.unindent()
        bounds.forEach { block.add("%L as %T\n", name, asStarProjected(it, objectDef)) }
        return block.add("%L\n", name).unindent().add("}").indent().indent().build()
    }
    if (stable != null) {
        // The cast smart casts the value for the statements after it
        scope.markSmartCast(stable)
    }
    if (requiresCastOperandParentheses(unwrapCasts(value))) {
        operand = addParentheses(operand)
    }
    return CodeBlock.of(AS_FORMAT, operand, asStarProjected(bounds.first(), objectDef).let { if (nullable) it.copy(nullable = true) else it })
}

/** Whether a value is a conditional or a switch, also a cast one. */
private fun isComposed(value: ExpressionDef): Boolean = resultsOf(unwrapCasts(value)).isNotEmpty()

/**
 * A value converted to an array of a variable of several bounds, by a generic helper of an anonymous object,
 * whose variable the invocation infers as the intersection no array type expresses.
 */
private fun KotlinWriteContext.renderIntersectionArray(
    objectDef: ObjectDef?,
    methodDef: MethodDef,
    scope: KotlinRenderScope,
    value: ExpressionDef,
    bounds: List<TypeDef>,
    dimensions: Int,
    nullable: Boolean = false
): CodeBlock {
    // The bounds can name a variable of the class or of the function, which the helper's own must not shadow
    var name = "T"
    var suffix = 1
    while (isVariablePartOfTheDefinition(name, objectDef, methodDef, false) || isVariableOfEnclosingFunction(name, objectDef, methodDef)) {
        name = "T" + suffix++
    }
    var array: TypeName = TypeVariableName(name)
    repeat(dimensions) { array = ARRAY.parameterizedBy(array) }
    // `null` stays `null` where the parameter takes it: a cast to an array that is not nullable throws
    array = array.copy(nullable = nullable)
    val constraints = bounds.map { CodeBlock.of("%L : %T", name, asStarProjected(it, objectDef)) }.joinToCode(", ")
    return CodeBlock.of(
        "object { @Suppress(%S) fun <%L> cast(value: Any?): %T where %L = value as %T }.cast(%L)",
        "UNCHECKED_CAST", name, array, constraints, array, renderExpressionCode(objectDef, methodDef, scope, value)
    )
}

private fun composedOf(value: ExpressionDef): List<ExpressionDef> = when (value) {
    is IfElse -> composedOf(value.ifExpression) + composedOf(value.elseExpression)
    is Switch -> value.cases.values.flatMap { composedOf(it) } + listOfNotNull(value.defaultCase).flatMap { composedOf(it) }
    else -> listOf(value)
}

/**
 * The name Kotlin smart casts a value by: a parameter, a local, or a property of `this`, of a type or of another such
 * value, which a cast of a `val` smart casts for the statements that follow.
 */
internal fun smartCastKey(value: ExpressionDef): String? = stableName(value) ?: when (val operand = withoutUnwrittenCasts(value)) {
    is VariableDef.Field -> (if (operand.instance is VariableDef.This) "this" else smartCastKey(operand.instance))?.let { "$it.${operand.name}" }
    is VariableDef.StaticField -> "${operand.ownerType.name}.${operand.name}"
    else -> null
}

/**
 * The name of a parameter or a local, which Kotlin smart casts, or `null` for another value.
 */
internal fun stableName(value: ExpressionDef): String? = when (val operand = withoutUnwrittenCasts(value)) {
    is VariableDef.MethodParameter -> operand.name
    is VariableDef.Local -> operand.name
    else -> null
}

/**
 * Whether a value is known to satisfy a bound of a variable the invoked method declares, which Kotlin then
 * infers the variable from: a subclass, the parameterization of a class, or a value of a variable of the caller.
 */
private fun KotlinWriteContext.satisfiesBound(bound: TypeDef, value: TypeDef, objectDef: ObjectDef?, methodDef: MethodDef?): Boolean {
    if (value.isNullable && !bound.isNullable) {
        // A nullable value does not satisfy a bound that is not
        return false
    }
    val boxed = if (value is TypeDef.Primitive) value.wrapperType() else value
    if (bound == TypeDef.OBJECT || bound == boxed) {
        return true
    }
    if (bound is TypeDef.TypeVariable || boxed == TypeDef.OBJECT) {
        return false
    }
    if (boxed is TypeDef.TypeVariable) {
        // A value of a variable of the caller satisfies what one of its own bounds does
        return OverrideResolver.upperBounds(boxed, objectDef, methodDef)
            .any { satisfiesBound(bound, it, objectDef, methodDef) }
    }
    if (bound is ClassTypeDef.Parameterized) {
        return satisfiesParameterizedBound(bound, boxed)
    }
    if (bound is ClassTypeDef && boxed is ClassTypeDef) {
        return satisfiesClassBound(bound, boxed)
    }
    return true
}

/** Whether a value inherits the parameterization of a class with the same, or unbounded, type arguments. */
private fun KotlinWriteContext.satisfiesParameterizedBound(bound: ClassTypeDef.Parameterized, boxed: TypeDef): Boolean {
    val inherited = OverrideResolver.inheritedAs(boxed, bound, generationScope) as? ClassTypeDef.Parameterized
        ?: return false
    return bound.typeArguments.size == inherited.typeArguments.size
        && bound.typeArguments.zip(inherited.typeArguments).all { (expected, actual) ->
            expected == actual || expected is TypeDef.Wildcard && expected.lowerBounds.isEmpty()
                && (expected.upperBounds.isEmpty() || expected.upperBounds[0] == TypeDef.OBJECT)
        }
}

/** Whether a value of a class is a subclass of the bound. */
private fun KotlinWriteContext.satisfiesClassBound(bound: ClassTypeDef, boxed: ClassTypeDef): Boolean {
    val boundClass = generationScope.typeLookup().loadClass(bound.name)
    val valueClass = generationScope.typeLookup().loadClass(boxed.name)
    if (boundClass != null && valueClass != null) {
        return boundClass.isAssignableFrom(valueClass)
    }
    return TypeHierarchy.inherits(boxed, bound.name, generationScope.elementLookup())
}
