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
import io.micronaut.sourcegen.generator.OverrideResolver
import io.micronaut.sourcegen.model.*
import io.micronaut.sourcegen.model.ExpressionDef.*
import io.micronaut.sourcegen.model.ExpressionDef.IfElse
import io.micronaut.sourcegen.model.ExpressionDef.Switch
import io.micronaut.sourcegen.model.StatementDef.*
import org.jspecify.annotations.Nullable

/*
 * The expressions of a body.
 */

private val NUMBER = ClassName("kotlin", "Number")
private val OPTIONAL = ClassName("java.util", "Optional")

/**
 * A value written to a parameter, a return, a local or a field of the type, converted to it as the bytecode
 * writer converts it. An integer constant written to a byte or a short is a literal Kotlin types as one.
 */
internal fun KotlinWriteContext.renderAssigned(
    objectDef: ObjectDef?,
    methodDef: MethodDef,
    scope: KotlinRenderScope,
    value: ExpressionDef,
    target: TypeDef,
    // Whether the Kotlin type written to is nullable, where the model's need not be
    acceptsNull: Boolean = false
): CodeBlock {
    val converted = KotlinConversions.coerce(value, target)
        .let { if (narrowsSupertypeConstant(target, it)) it.cast(target) else it }
    renderVariableConstant(objectDef, methodDef, scope, converted, target)?.let { return it }
    if (converted is Constant && converted.value is Number && isByteOrShort(converted.type) && isByteOrShort(target)) {
        return CodeBlock.of("%L", converted.value)
    }
    if (converted is NewInstance && TypeHierarchy.unwrap(target) !is ClassTypeDef.Parameterized) {
        // A raw generic class instantiated as an Object, which infers no type argument: Java's raw type
        rawInstantiationArguments(converted.type)?.let { arguments ->
            return renderNewInstance(objectDef, methodDef, scope, converted, arguments)
        }
    }
    val rendered = renderExpressionCode(objectDef, methodDef, scope, converted, target, acceptsNull, takesNullable = acceptsNull || target.isNullable)
    if (acceptsNull || target.isNullable || converted.type().isNullable) {
        return rendered
    }
    return when {
        // The null of a result passes its cast, and is asserted for the whole where none is taken
        castsNullableResult(converted) -> CodeBlock.of("(%L)!!", rendered)
        TypeHierarchy.unwrap(target) !is TypeDef.TypeVariable && isKotlinNullable(converted, objectDef, methodDef, scope) -> asserted(converted, rendered)
        else -> rendered
    }
}

/** A value that Kotlin types as nullable where it takes none: `value!!`. */
internal fun asserted(value: ExpressionDef, rendered: CodeBlock): CodeBlock =
    CodeBlock.of("%L!!", if (requiresMethodCallTargetParentheses(value)) addParentheses(rendered) else rendered)

/**
 * A constant typed as a type variable and written to one, which does not take its literal: `5 as T`. A variable that is
 * not declared is written as its bound, which does.
 */
internal fun KotlinWriteContext.renderVariableConstant(
    objectDef: ObjectDef?,
    methodDef: MethodDef,
    scope: KotlinRenderScope,
    value: ExpressionDef,
    target: TypeDef
): CodeBlock? {
    if (TypeHierarchy.unwrap(target) !is TypeDef.TypeVariable || !isSupertypeConstant(value)) {
        return null
    }
    val variable = asType(target, objectDef, methodDef) as? TypeVariableName ?: return null
    return CodeBlock.of(AS_FORMAT, renderExpressionCode(objectDef, methodDef, scope, value), variable)
}

/**
 * The `null` a lambda gives for a type variable, or a conditional or a switch with one. A variable that can stand for any type takes
 * no literal: `null as T`. One with a bound is of a platform type there, which takes it, but where the interface is known to take
 * none: the cast throws there, as it does for any other type. An interface that takes none of a variable that can be null, `T & Any`,
 * takes no value of the variable either.
 */
internal fun KotlinWriteContext.renderVariableNull(
    objectDef: ObjectDef?,
    methodDef: MethodDef,
    scope: KotlinRenderScope,
    value: ExpressionDef,
    target: TypeDef
): CodeBlock? {
    val type = asType(target, objectDef, methodDef)
    val nullable = isNullableVariable(target, functionsAround(methodDef, objectDef), objectDef)
    if (scope.refusesNull && nullable) {
        return renderRefusedVariable(objectDef, methodDef, scope, value, target)
    }
    if (!canBeNullLiteral(value) || type !is TypeVariableName && !(scope.refusesNull && !type.isNullable && refusesNullOf(value, target))) {
        return null
    }
    val rendered = if (isNullLiteral(value)) CodeBlock.of("null") else renderExpressionCode(objectDef, methodDef, scope, value, acceptsNull = true)
    if (type !is TypeVariableName && target == TypeDef.OBJECT) {
        // The interface can give a type that the model does not name
        return CodeBlock.of("%L!!", castOperand(value, rendered))
    }
    val typed = scope.refusesNull || nullable
    return if (!typed && (isNullLiteral(value) || TypeHierarchy.unwrap(value.type()) == TypeHierarchy.unwrap(target))) rendered
        else CodeBlock.of(AS_FORMAT, castOperand(value, rendered), if (typed) type else type.copy(nullable = true))
}

/** A value of a type variable that can be null, where the interface takes none of it. */
private fun KotlinWriteContext.renderRefusedVariable(
    objectDef: ObjectDef?,
    methodDef: MethodDef,
    scope: KotlinRenderScope,
    value: ExpressionDef,
    target: TypeDef
): CodeBlock {
    val converted = if (isConverted(value, target)) value.cast(target) else value
    return renderVariableConstant(objectDef, methodDef, scope, converted, target)?.let { CodeBlock.of("(%L)!!", it) }
        ?: asserted(converted, renderExpressionCode(objectDef, methodDef, scope, converted, acceptsNull = true))
}

/** Whether the null of a value is to be refused where it is given as another type than a variable, which no conversion of it does. */
private fun refusesNullOf(value: ExpressionDef, target: TypeDef): Boolean =
    !isPrimitiveType(target) && (isNullLiteral(value) || !isConverted(value, target))

/** Whether the result of a function is cast or converted to its type, which throws for null too. */
private fun isConverted(value: ExpressionDef, target: TypeDef): Boolean =
    requiresImplicitReturnCast(target, value.type()) || KotlinConversions.coerce(value, target) !== value

/**
 * A raw generic class instantiated as a type that names a `Comparable<? extends Number>`, or `null` for any other value. It has nothing to infer its type
 * arguments from where the value is cast to Java's `Comparable`.
 */
private fun KotlinWriteContext.renderRawInstance(objectDef: ObjectDef?, methodDef: MethodDef, scope: KotlinRenderScope, value: ExpressionDef?, type: TypeDef): CodeBlock? {
    val arguments = if (value is NewInstance && namesComparableOfJava(type)) rawInstantiationArguments(value.type) else null
    return arguments?.let { CodeBlock.of(CAST_FORMAT, renderNewInstance(objectDef, methodDef, scope, value as NewInstance, it), asType(type, objectDef, methodDef)) }
}

private fun KotlinWriteContext.renderNewInstance(
    objectDef: ObjectDef?,
    methodDef: MethodDef,
    scope: KotlinRenderScope,
    expressionDef: NewInstance,
    typeArguments: List<TypeName>?
): CodeBlock {
    val codeBuilder = CodeBlock.builder()
    if (expressionDef.type.name == TypeDef.STRING.name && expressionDef.parameterTypes.size == 1
        && (TypeHierarchy.unwrap(expressionDef.parameterTypes[0]) as? ClassTypeDef)?.name == TypeDef.STRING.name) {
        // Kotlin's String has no copy constructor, the Java class has
        return CodeBlock.of("(%T(%L) as %T)", ClassName("java.lang", "String"),
            renderAssigned(objectDef, methodDef, scope, expressionDef.values[0], TypeDef.STRING), STRING)
    }
    val name = asClassName(expressionDef.type)
    // Those of a type that names a `Comparable<? extends Number>` are not inferred where it is cast to Java's
    val arguments = typeArguments ?: (TypeHierarchy.unwrap(expressionDef.type) as? ClassTypeDef.Parameterized)?.typeArguments
        ?.takeIf { types -> namesComparableOfJava(expressionDef.type) && types.none { TypeHierarchy.unwrap(it) is TypeDef.Wildcard } }
        ?.map { asType(it, objectDef, methodDef) }
    codeBuilder.add("%T(", if (arguments == null) name else name.parameterizedBy(arguments))
    codeBuilder.add(renderArguments(
        objectDef, methodDef, scope, expressionDef.type, "<init>", null,
        expressionDef.parameterTypes, expressionDef.values
    ))
    codeBuilder.add(")")
    return codeBuilder.build()
}

/**
 * An expression written where a value of the type is expected: asserted with `!!` where the model types the value
 * nullable and the type is not.
 */
internal fun KotlinWriteContext.renderExpressionCode(
    objectDef: ObjectDef?,
    methodDef: MethodDef,
    scope: KotlinRenderScope,
    expressionDef: ExpressionDef?,
    expectedType: TypeDef,
    acceptsNull: Boolean = false,
    takesNullable: Boolean = acceptsNull
): CodeBlock {
    renderRawInstance(objectDef, methodDef, scope, expressionDef, expectedType)?.let { return it }
    val codeBlock = renderExpressionCode(objectDef, methodDef, scope, expressionDef, acceptsNull = acceptsNull, takesNullable = takesNullable)
    if (acceptsNull || expectedType.isNullable || expressionDef?.type()?.isNullable != true) {
        return codeBlock
    }
    val written = withoutUnwrittenCasts(expressionDef)
    // A cast is written in parentheses already, but for one that is left to its value
    return if (written is Cast) CodeBlock.of("%L!!", if (hasTopLevelCast(codeBlock.toString())) addParentheses(codeBlock) else codeBlock)
        else asserted(written, codeBlock)
}

/**
 * An expression, by its kind.
 *
 * @param isRef       Whether the value is read as it is, a cast of it to the type it has left out
 * @param acceptsNull Whether the value is written where Kotlin takes `null`: a value it types as nullable, where the
 *                    model does not, is written as it is, not asserted with `!!`
 * @param takesNullable Whether a value of a nullable type is written there too, so that a cast of one that may be null
 *                    is to a nullable type. An argument is none: a Java method can declare that it takes no null
 */
internal fun KotlinWriteContext.renderExpressionCode(
    objectDef: ObjectDef?,
    methodDef: MethodDef,
    scope: KotlinRenderScope,
    expressionDef: ExpressionDef?,
    isRef: Boolean = false,
    acceptsNull: Boolean = false,
    takesNullable: Boolean = acceptsNull
): CodeBlock = when (expressionDef) {
    is NewInstance -> renderNewInstance(objectDef, methodDef, scope, expressionDef, null)
    is InvokeInstanceMethod -> asResultOfKotlin(objectDef, methodDef, scope, ownerOf(objectDef, expressionDef.instance.type()), expressionDef, acceptsNull, renderInvokeInstanceMethod(objectDef, methodDef, scope, expressionDef, acceptsNull))
    is GetPropertyValue -> renderGetPropertyValue(objectDef, methodDef, scope, expressionDef)
    is InvokeStaticMethod -> asResultOfKotlin(objectDef, methodDef, scope, expressionDef.classDef, expressionDef, acceptsNull, renderInvokeStaticMethod(objectDef, methodDef, scope, expressionDef, acceptsNull))
    is ArrayElement -> renderArrayElement(objectDef, methodDef, scope, expressionDef)
    is Cast -> renderCast(objectDef, methodDef, scope, expressionDef, isRef, acceptsNull, takesNullable)
    is VariableDef -> renderVariable(objectDef, methodDef, scope, expressionDef, acceptsNull)
    is Constant -> renderConstantExpression(expressionDef, methodDef, scope)
    is And -> renderAnd(objectDef, methodDef, scope, expressionDef)
    is Or -> renderOr(objectDef, methodDef, scope, expressionDef)
    // The null of a box is unboxed to a primitive, which throws
    is IfElse -> renderIfElse(objectDef, methodDef, scope, expressionDef, acceptsNull && !isPrimitiveType(expressionDef.type), takesNullable && !isPrimitiveType(expressionDef.type))
    is Switch -> renderSwitchExpression(objectDef, methodDef, scope, expressionDef, takesNullable && !isPrimitiveType(expressionDef.type))
    is SwitchYieldCase -> renderSwitchYieldCase(objectDef, methodDef, scope, expressionDef, false, takesNullable = takesNullable)
    is IsNull -> renderNullCheck(objectDef, methodDef, scope, expressionDef.expression, true)
    is IsNotNull -> renderNullCheck(objectDef, methodDef, scope, expressionDef.expression, false)
    is IsTrue -> renderIsTrue(objectDef, methodDef, scope, expressionDef)
    is IsFalse -> renderIsFalse(objectDef, methodDef, scope, expressionDef)
    is InstanceOf -> renderInstanceOf(objectDef, methodDef, scope, expressionDef)
    is MathBinaryOperation -> renderMathBinaryOperation(objectDef, methodDef, scope, expressionDef)
    is MathUnaryOperation -> renderMathUnaryOperation(objectDef, methodDef, scope, expressionDef)
    is ComparisonOperation -> renderComparison(objectDef, methodDef, scope, expressionDef)
    is NewArrayOfSize -> renderNewArrayOfSize(objectDef, methodDef, scope, expressionDef)
    is NewArrayInitialized -> renderNewArrayInitialized(objectDef, methodDef, scope, expressionDef)
    is InvokeGetClassMethod -> renderInvokeGetClassMethod(objectDef, methodDef, scope, expressionDef)
    is InvokeHashCodeMethod -> renderInvokeHashCodeMethod(objectDef, methodDef, scope, expressionDef)
    is EqualsStructurally -> renderStructuralEquality(objectDef, methodDef, scope, expressionDef.instance, expressionDef.other, false)
    is NotEqualsStructurally -> renderStructuralEquality(objectDef, methodDef, scope, expressionDef.instance, expressionDef.other, true)
    is EqualsReferentially -> renderReferentialEquality(objectDef, methodDef, scope, expressionDef.instance, expressionDef.other, false)
    is NotEqualsReferentially -> renderReferentialEquality(objectDef, methodDef, scope, expressionDef.instance, expressionDef.other, true)
    is Lambda -> asModelType(expressionDef.type, objectDef, methodDef, renderLambda(objectDef, methodDef, scope, expressionDef))
    is MethodReferenceExpression -> asModelType(expressionDef.type(), objectDef, methodDef, renderMethodReference(objectDef, methodDef, scope, expressionDef))
    is StringConcatenation -> renderStringConcatenation(objectDef, methodDef, scope, expressionDef)
    else -> throw IllegalStateException("Unrecognized expression: $expressionDef")
}

/** A call of an instance method or a constructor: a Java method Kotlin maps is written as it maps it. */
private fun KotlinWriteContext.renderInvokeInstanceMethod(
    objectDef: ObjectDef?,
    methodDef: MethodDef,
    scope: KotlinRenderScope,
    expressionDef: InvokeInstanceMethod,
    acceptsNull: Boolean
): CodeBlock {
    val codeBuilder = CodeBlock.builder()
    if (expressionDef.method.isConstructor) {
        codeBuilder.add(renderExpressionCode(objectDef, methodDef, scope, expressionDef.instance))
    } else {
        // An argument that has an effect or can fail is evaluated before the call throws for a receiver that is null
        val unasserted = !expressionDef.values.indices.all { isInertArgument(expressionDef, it) }
            && canBeNullReceiver(objectDef, methodDef, scope, expressionDef.instance)
        val receiver = if (unasserted) renderExpressionCode(objectDef, methodDef, scope, expressionDef.instance, acceptsNull = true)
            else renderReceiver(objectDef, methodDef, scope, expressionDef.instance)
        val target = renderCallTarget(objectDef, methodDef, expressionDef, if (unasserted) castOperand(expressionDef.instance, receiver) else receiver, acceptsNull)
        if (target.complete) {
            return target.instance
        }
        codeBuilder.add(if (unasserted) renderUnassertedReceiver(objectDef, methodDef, scope, expressionDef.instance, receiver, target.castType) else target.instance)
        if (expressionDef.instance is InvokeInstanceMethod) {
            codeBuilder.add("\n")
        }
        codeBuilder.add(".%N", target.methodName)
    }
    codeBuilder.add(renderMethodArguments(
        objectDef, methodDef, scope, ownerOf(objectDef, expressionDef.instance.type()), expressionDef.method, expressionDef.values
    ))
    if (!acceptsNull && !expressionDef.method.isConstructor
        && generatedReturnsNullable(ownerOf(objectDef, expressionDef.instance.type()), objectDef, expressionDef.method)) {
        // A generated method whose result can be null, where Kotlin needs a value
        codeBuilder.add("!!")
    }
    return codeBuilder.build()
}

/**
 * An expression a member is called on or read of, in parentheses where it needs them. A conditional or a switch that
 * results in `null` is asserted: Kotlin calls no member on it, and the call throws for the `null`.
 */
private fun KotlinWriteContext.renderReceiver(
    objectDef: ObjectDef?,
    methodDef: MethodDef,
    scope: KotlinRenderScope,
    instance: ExpressionDef
): CodeBlock {
    val rendered = renderExpressionCode(objectDef, methodDef, scope, instance)
    val receiver = if (requiresMethodCallTargetParentheses(instance)) addParentheses(rendered) else rendered
    return if (resultsInNull(instance)) receiver.toBuilder().add("!!").build() else receiver
}

/** Whether what a method is called on can be null, or what a cast of it is of: nothing tells for the result of a Java method. */
private fun KotlinWriteContext.canBeNullReceiver(objectDef: ObjectDef?, methodDef: MethodDef, scope: KotlinRenderScope, instance: ExpressionDef): Boolean {
    val operand = unwrapCasts(instance)
    return (isNullableReceiver(instance) || canBeNull(operand, methodDef, objectDef, scope)) && !isPrimitiveType(operand.type()) && !isKnownNotNull(operand, scope)
}

/**
 * Whether Kotlin calls a method on a value that can be null as it is: on one of a platform type, which is a result or a field of
 * a Java class where no annotation says that it can be, and on an element of an array.
 */
private fun KotlinWriteContext.isOfUnknownNullness(objectDef: ObjectDef?, methodDef: MethodDef, scope: KotlinRenderScope, value: ExpressionDef): Boolean {
    val nullable = value.type().isNullable
    val (owner, fieldName) = when (value) {
        is ArrayElement -> return !nullable
        is VariableDef.Field -> value.declaringType to value.name
        is VariableDef.StaticField -> value.ownerType to value.name
        else -> calleeOf(value, objectDef)?.first to null
    }
    val type = loadedClass(owner ?: return false, generationScope.typeLookup()) ?: return false
    return isOfPlatformType(value, objectDef) && !isMaybeNull(objectDef, methodDef, value, scope)
        && !(if (fieldName != null) nullable || isDeclaredNullable(type, fieldName) else isTypedNullable(value, nullable, objectDef))
}

/**
 * A receiver that can be null, passed through a Java method whose result Kotlin does not know the nullness of: an assertion
 * would throw before the arguments are evaluated, the call throws after them. One that no cast asserts is called as it is.
 */
private fun KotlinWriteContext.renderUnassertedReceiver(
    objectDef: ObjectDef?,
    methodDef: MethodDef,
    scope: KotlinRenderScope,
    instance: ExpressionDef,
    receiver: CodeBlock,
    castType: CodeBlock?
): CodeBlock {
    // Kotlin compares a box as the primitive, whatever it knows of its nullness. Any other type it infers, with its arguments, but
    // for the one of a null
    val type = castType ?: KotlinConversions.unboxed(receiverTypeOf(instance, methodDef, objectDef))?.let { CodeBlock.of("%L", it.wrapperType().name) }
        ?: if (anyResult(instance) { !isNullLiteral(it) }) null else CodeBlock.of("%T", asType(instance.type(), objectDef, methodDef).copy(nullable = false))
    if (type == null && isOfUnknownNullness(objectDef, methodDef, scope, withoutUnwrittenCasts(instance))) {
        return if (requiresMethodCallTargetParentheses(instance)) addParentheses(receiver) else receiver
    }
    val nullable = if (type == null) receiver else CodeBlock.of("%L as %L?", castOperand(instance, receiver), type)
    return CodeBlock.of("%T.ofNullable(%L).orElse(null)", OPTIONAL, nullable)
}

/**
 * The receiver of an instance call and the name of the method called on it, or, where [complete], the whole call:
 * a Java method Kotlin maps to a property or a conversion.
 *
 * @property castType The type the receiver is cast to, which declares the method
 */
private class CallTarget(val instance: CodeBlock, val methodName: String, val complete: Boolean = false, val castType: CodeBlock? = null)

private fun KotlinWriteContext.renderCallTarget(
    objectDef: ObjectDef?,
    methodDef: MethodDef,
    expressionDef: InvokeInstanceMethod,
    instanceExp: CodeBlock,
    acceptsNull: Boolean
): CallTarget {
    val receiverType = receiverTypeOf(expressionDef.instance, methodDef, objectDef)
    val receiverClass = if (expressionDef.instance is VariableDef.This || expressionDef.instance is VariableDef.Super) null
        else loadedClass(receiverType, generationScope.typeLookup())
    // A generated receiver, `this` and `super` inherit the property from the types they extend
    val receiverDefinition = when (expressionDef.instance) {
        is VariableDef.This, is VariableDef.Super -> objectDef
        else -> generationScope.definitionOf(receiverType as? ClassTypeDef, objectDef)
    }
    renderPropertyAccess(objectDef, methodDef, expressionDef, instanceExp, receiverClass, receiverDefinition, acceptsNull)
        ?.let { return CallTarget(it, expressionDef.method.name, true) }
    val supertypes = if (receiverClass != null) listOf(receiverClass) else receiverDefinition?.let { KotlinJavaMappings.compiledSupertypes(generationScope, it) }.orEmpty()
    val mapped = mapJavaCall(expressionDef, instanceExp,
        KotlinJavaMappings.mappedCall(receiverClass, supertypes, receiverType, expressionDef.method))
    if (mapped.complete) {
        return mapped
    }
    return castToMutableCollection(objectDef, methodDef, expressionDef, receiverType, mapped)
}

/**
 * The method read as a property: of the type Kotlin maps the Java one to, or the accessor of a record component.
 */
private fun KotlinWriteContext.renderPropertyAccess(
    objectDef: ObjectDef?,
    methodDef: MethodDef,
    expressionDef: InvokeInstanceMethod,
    instanceExp: CodeBlock,
    receiverClass: Class<*>?,
    receiverDefinition: ObjectDef?,
    acceptsNull: Boolean
): CodeBlock? {
    val property = KotlinJavaMappings.mappedProperty(receiverClass, expressionDef.method)
        ?: receiverDefinition?.let { KotlinJavaMappings.inheritedProperty(generationScope, it, expressionDef.method, HashSet()) }
    if (property != null) {
        // Kotlin sees the method as a property of the type it maps the Java one to: `text.length`, a
        // nullable one where Java's result can be null: `e.message`
        return CodeBlock.of(if (!acceptsNull && isNullableJavaResult(expressionDef, objectDef, methodDef)) "%L.%N!!" else "%L.%N",
            instanceExp, property)
    }
    if (receiverDefinition is RecordDef && expressionDef.method.parameters.isEmpty()
        && receiverDefinition.properties.any { it.name == expressionDef.method.name }) {
        // The accessor of a record component is the property of the data class
        return CodeBlock.of("%L.%N", instanceExp, expressionDef.method.name)
    }
    return null
}

/** A Java method Kotlin maps: renamed, or written as a conversion, a property or a call through the Java type. */
private fun mapJavaCall(
    expressionDef: InvokeInstanceMethod,
    instanceExp: CodeBlock,
    mapped: KotlinJavaMappings.MappedCall?
): CallTarget {
    val methodName = expressionDef.method.name
    return when (mapped) {
        null -> CallTarget(instanceExp, methodName)
        is KotlinJavaMappings.MappedCall.Renamed -> CallTarget(instanceExp, mapped.name)
        // A super call is of the member itself
        else -> if (expressionDef.instance is VariableDef.Super) CallTarget(instanceExp, methodName) else when (mapped) {
            is KotlinJavaMappings.MappedCall.Conversion -> CallTarget(CodeBlock.of("%L%L", instanceExp, mapped.call), methodName, true)
            is KotlinJavaMappings.MappedCall.Identity -> CallTarget(instanceExp, methodName, true)
            is KotlinJavaMappings.MappedCall.Property -> CallTarget(if (mapped.boxed) {
                CodeBlock.of("(%L as %T).%N", instanceExp, ANY, mapped.name)
            } else {
                CodeBlock.of("%L.%N", instanceExp, mapped.name)
            }, methodName, true)
            is KotlinJavaMappings.MappedCall.ThroughJavaType -> CallTarget(CodeBlock.of("(%L as %L)", instanceExp, mapped.type), methodName,
                castType = CodeBlock.of("%L", mapped.type))
            else -> CallTarget(instanceExp, methodName)
        }
    }
}

/** The read-only type Kotlin maps the Java one to does not declare its mutators: the receiver is cast to the mutable one. */
private fun KotlinWriteContext.castToMutableCollection(
    objectDef: ObjectDef?,
    methodDef: MethodDef,
    expressionDef: InvokeInstanceMethod,
    receiverType: TypeDef,
    target: CallTarget
): CallTarget {
    val mutable = ((receiverType as? ClassTypeDef.Parameterized)?.rawType ?: receiverType as? ClassTypeDef)
        ?.let { KotlinJavaMappings.mutableCollectionFor(it.name, expressionDef.method.name) }
        ?: return target
    val arguments = (receiverType as? ClassTypeDef.Parameterized)?.typeArguments.orEmpty()
    val mutableType = ClassName("kotlin.collections", mutable).let { raw ->
        if (arguments.isEmpty()) raw else raw.parameterizedBy(arguments.map { asType(it, objectDef, methodDef) })
    }
    return CallTarget(CodeBlock.of(CAST_FORMAT, target.instance, mutableType), target.methodName, castType = CodeBlock.of("%T", mutableType))
}

private fun KotlinWriteContext.renderGetPropertyValue(
    objectDef: ObjectDef?,
    methodDef: MethodDef,
    scope: KotlinRenderScope,
    expressionDef: GetPropertyValue
): CodeBlock {
    return renderReceiver(objectDef, methodDef, scope, expressionDef.instance).toBuilder()
        .add(".%L", expressionDef.propertyElement.name)
        .build()
}

private fun KotlinWriteContext.renderInvokeStaticMethod(
    objectDef: ObjectDef?,
    methodDef: MethodDef,
    scope: KotlinRenderScope,
    expressionDef: InvokeStaticMethod,
    acceptsNull: Boolean
): CodeBlock {
    val codeBuilder = CodeBlock.builder()
    codeBuilder.add("%T.%N", asStaticOwnerName(expressionDef.classDef), expressionDef.method.name)
    codeBuilder.add(renderMethodArguments(objectDef, methodDef, scope, expressionDef.classDef, expressionDef.method, expressionDef.values))
    if (!acceptsNull && generatedReturnsNullable(expressionDef.classDef, objectDef, expressionDef.method)) {
        codeBuilder.add("!!")
    }
    compiledReturnConversion(expressionDef.classDef, expressionDef.method)?.let { codeBuilder.add(it) }
    return codeBuilder.build()
}

/**
 * The conversion of the primitive a compiled static method returns to the other primitive the model calls it for:
 * `Math.max(int, int)` called for a long, whose result Java widens.
 */
private fun compiledReturnConversion(owner: ClassTypeDef, method: MethodDef): String? {
    val requested = TypeHierarchy.unwrap(method.returnType) as? TypeDef.Primitive ?: return null
    val parameterClasses = method.parameters.map { parameter ->
        val type = TypeHierarchy.unwrap(parameter.type)
        (if (type is TypeDef.Primitive) primitiveClassOf(type) else javaClassOf(type)) ?: return null
    }
    val compiled = try {
        loadedClass(owner)?.getMethod(method.name, *parameterClasses.toTypedArray())
    } catch (e: NoSuchMethodException) {
        null
    } ?: return null
    if (!java.lang.reflect.Modifier.isStatic(compiled.modifiers)) {
        return null
    }
    val returned = compiled.returnType.takeIf { it.isPrimitive } ?: return null
    return KotlinConversions.conversion(requested, TypeDef.primitive(returned.name))
}

private fun KotlinWriteContext.renderArrayElement(
    objectDef: ObjectDef?,
    methodDef: MethodDef,
    scope: KotlinRenderScope,
    expressionDef: ArrayElement
): CodeBlock {
    // A byte, short or char index is widened, as the JVM widens it
    val index = KotlinConversions.coerce(expressionDef.indexExpression, TypeDef.Primitive.INT)
    val array = renderReadArray(objectDef, methodDef, scope, expressionDef.expression, isInert(index))
    return CodeBlock.of("%L[%L]", array, renderExpressionCode(objectDef, methodDef, scope, index))
}

/**
 * The array an element is read of. One that can be null is asserted.
 *
 * @param inert Whether the index has no effect and cannot fail. Another is evaluated before the null of the array throws
 */
private fun KotlinWriteContext.renderReadArray(
    objectDef: ObjectDef?,
    methodDef: MethodDef,
    scope: KotlinRenderScope,
    array: ExpressionDef,
    inert: Boolean
): CodeBlock {
    if (!inert && canBeNullReceiver(objectDef, methodDef, scope, array)) {
        val rendered = renderExpressionCode(objectDef, methodDef, scope, array, acceptsNull = true)
        return renderUnassertedReceiver(objectDef, methodDef, scope, array, rendered, null)
    }
    if (!anyResult(array) { !isNullLiteral(it) }) {
        // Kotlin reads no element of a null it knows no type of
        val none = unwrapCasts(array)
        return CodeBlock.of("(%L as %T)!!", castOperand(none, renderExpressionCode(objectDef, methodDef, scope, none, acceptsNull = true)),
            asType(array.type(), objectDef, methodDef).copy(nullable = true))
    }
    val rendered = renderReceiver(objectDef, methodDef, scope, array)
    val asserted = resultsInNull(array) || isKnownNotNull(array, scope)
    return if (!asserted && (array.type().isNullable || castsNullableResult(unwrapCasts(array)) || switchesToNullable(array))) CodeBlock.of("%L!!", rendered) else rendered
}

/** Whether a switch, below casts or not, has a result of a nullable type, which is written as it is. The one of a conditional is asserted. */
private fun switchesToNullable(value: ExpressionDef): Boolean {
    val composed = unwrapCasts(value)
    return resultsOf(composed).any { composed !is IfElse && it.type().isNullable || switchesToNullable(it) }
}

/** A cast: a numeric conversion where Kotlin has no primitive cast, and none where the value already has the type. */
private fun KotlinWriteContext.renderCast(
    objectDef: ObjectDef?,
    methodDef: MethodDef,
    scope: KotlinRenderScope,
    expressionDef: Cast,
    isRef: Boolean,
    acceptsNull: Boolean,
    takesNullable: Boolean
): CodeBlock {
    val exp: ExpressionDef = collapseNestedCasts(expressionDef.expressionDef, if (isRef) TypeDef.OBJECT else expressionDef.type)
    val boxConversion = boxedNumericConversion(expressionDef.type, exp)
    if (boxConversion != null) {
        // A number or a char converted to the box of another is unboxed, converted and boxed: `p0.toFloat()`
        return appendConversion(objectDef, methodDef, renderExpressionCode(objectDef, methodDef, scope, exp, boxConversion.first), exp, boxConversion.second)
    }
    if (expressionDef.type == exp.type() || isRef) {
        return renderExpressionCode(objectDef, methodDef, scope, exp, acceptsNull = acceptsNull, takesNullable = takesNullable)
    }
    val castType = expressionDef.type
    if (acceptsNull || takesNullable) {
        renderNullPassingCast(objectDef, methodDef, scope, exp, castType, takesNullable)?.let { return it }
    }
    // Null passes the cast to a variable that can be null, and to the nullable bound one that is not declared here is written as
    val rendered = renderExpressionCode(objectDef, methodDef, scope, exp, castType,
        acceptsNull = TypeHierarchy.unwrap(castType) is TypeDef.TypeVariable
            && (asType(castType, objectDef, methodDef).isNullable || isNullableVariable(castType, functionsAround(methodDef, objectDef), objectDef)))
    // A number is unboxed as any other, a char only from a Character, whatever the constant typed as a supertype holds
    val numeric = exp is Constant && exp.value is Number && TypeHierarchy.unwrap(castType) != TypeDef.Primitive.CHAR
    val conversion = primitiveConversion(castType, if (numeric) literalTypeOf(exp) else exp.type())
    if (conversion != null) {
        // Kotlin has no primitive casts, a numeric conversion is a member function
        return appendConversion(objectDef, methodDef, rendered, exp, conversion)
    }
    val none = if (isNullLiteral(exp)) renderCastNull(objectDef, methodDef, castType, acceptsNull) else null
    return none ?: renderReferenceCast(objectDef, methodDef, scope, exp, castType, rendered)
}

/** A `null` cast to a type, or `null` where it is written as any other reference. */
private fun KotlinWriteContext.renderCastNull(objectDef: ObjectDef?, methodDef: MethodDef, castType: TypeDef, acceptsNull: Boolean): CodeBlock? {
    val type = asType(castType, objectDef, methodDef)
    return when (TypeHierarchy.unwrap(castType)) {
        // `null as String` always throws: the cast only names the type, as for an overload
        is ClassTypeDef, is TypeDef.Array -> CodeBlock.of("null as %T", type.copy(nullable = true))
        is TypeDef.TypeVariable -> if (acceptsNull) CodeBlock.of("null as %T", takingNull(castType, type, functionsAround(methodDef, objectDef), objectDef)) else null
        else -> null
    }
}

/** A reference written as a value of the type, which no conversion makes of it. */
private fun KotlinWriteContext.renderReferenceCast(
    objectDef: ObjectDef?,
    methodDef: MethodDef,
    scope: KotlinRenderScope,
    exp: ExpressionDef,
    castType: TypeDef,
    rendered: CodeBlock
): CodeBlock {
    if (exp is Cast && KotlinConversions.unboxed(exp.type) == TypeHierarchy.unwrap(castType)) {
        // Cast to the box already
        return rendered
    }
    // Kotlin smart casts a parameter, a local or a property the model casts, for the statements that follow
    smartCastKey(exp)?.let { scope.markSmartCast(it) }
    if (castType is TypeDef.Primitive && castType.isNumber && !exp.type().isPrimitive && !isNullLiteral(exp)) {
        // The bytecode unboxes a reference through Number, which converts any number: `as Int` only takes
        // an Integer
        return CodeBlock.of("(%L as %T)%L", castOperand(exp, rendered), NUMBER, KotlinConversions.numberConversion(castType))
    }
    return castOperand(exp, rendered).toBuilder().add(" as %T", asType(castType, objectDef, methodDef)).build()
}

/** The operand of a cast, in parentheses where the cast binds tighter than the expression. */
internal fun castOperand(exp: ExpressionDef, rendered: CodeBlock): CodeBlock =
    if (requiresCastOperandParentheses(unwrapCasts(exp))) addParentheses(rendered) else rendered

/** The numeric conversion of an operand, a member function: `p0.toFloat()`. */
internal fun KotlinWriteContext.appendConversion(
    objectDef: ObjectDef?,
    methodDef: MethodDef,
    rendered: CodeBlock,
    exp: ExpressionDef,
    conversion: String
): CodeBlock {
    var operand = rendered
    if (exp !is Constant && !exp.type().isPrimitive && anyResult(exp, ::isNullLiteral)) {
        // Kotlin calls no conversion on a conditional or a switch that can be null, which the cast fails for
        return CodeBlock.of("(%L as %T)%L", castOperand(exp, rendered),
            asType(exp.type(), objectDef, methodDef).copy(nullable = false), conversion)
    }
    if (requiresConversionTargetParentheses(unwrapCasts(exp)) || exp is Cast && hasTopLevelCast(rendered.toString())) {
        operand = addParentheses(operand)
    }
    return operand.toBuilder().add(conversion).build()
}

/**
 * A value cast where null is taken: the null passes the cast, as it does in Java. It is a variable Kotlin holds null in,
 * where the model types it not null. Where a nullable type is taken, it is also one that can be null whatever its type:
 * a variable of a type parameter, a field of a compiled class, an element of an array, the result of a method or a conditional.
 */
private fun KotlinWriteContext.renderNullPassingCast(
    objectDef: ObjectDef?,
    methodDef: MethodDef,
    scope: KotlinRenderScope,
    exp: ExpressionDef,
    castType: TypeDef,
    takesNullable: Boolean
): CodeBlock? {
    if (castType.isPrimitive || exp.type().isPrimitive || exp is Constant || unwrapCasts(exp) !is VariableDef && !takesNullable) {
        return null
    }
    val raw = renderExpressionCode(objectDef, methodDef, scope, exp, acceptsNull = true)
    val maybeNull = takesNullable && (exp !is VariableDef || TypeHierarchy.unwrap(exp.type()) is TypeDef.TypeVariable || isOfPlatformType(exp, objectDef))
        || exp is Cast && isNullableVariable(exp.type, functionsAround(methodDef, objectDef), objectDef)
    if (!maybeNull && raw.toString() == renderExpressionCode(objectDef, methodDef, scope, exp, castType).toString()) {
        return null
    }
    val operand = castOperand(exp, raw)
    smartCastKey(exp)?.let { scope.markSmartCast(it) }
    return CodeBlock.of(AS_FORMAT, operand, takingNull(castType, asType(castType, objectDef, methodDef), functionsAround(methodDef, objectDef), objectDef))
}

private fun KotlinWriteContext.renderAnd(
    objectDef: ObjectDef?,
    methodDef: MethodDef,
    scope: KotlinRenderScope,
    expressionDef: And
): CodeBlock {
    return CodeBlock.builder()
        .add(renderAndConditionOperand(objectDef, methodDef, scope, expressionDef.left))
        .add(" && ")
        .add(scope.whereNotNull(notNullWhen(expressionDef.left, true)) { renderAndConditionOperand(objectDef, methodDef, scope, expressionDef.right) })
        .build()
}

private fun KotlinWriteContext.renderOr(
    objectDef: ObjectDef?,
    methodDef: MethodDef,
    scope: KotlinRenderScope,
    expressionDef: Or
): CodeBlock {
    return CodeBlock.builder()
        .add(renderCondition(objectDef, methodDef, scope, expressionDef.left))
        .add(" || ")
        .add(scope.whereNotNull(notNullWhen(expressionDef.left, false)) { renderCondition(objectDef, methodDef, scope, expressionDef.right) })
        .build()
}

private fun KotlinWriteContext.renderIfElse(
    objectDef: ObjectDef?,
    methodDef: MethodDef,
    scope: KotlinRenderScope,
    expressionDef: IfElse,
    acceptsNull: Boolean,
    takesNullable: Boolean
): CodeBlock {
    return CodeBlock.builder()
        .add("if (")
        .add(
            renderExpressionCode(
                objectDef,
                methodDef,
                scope,
                expressionDef.condition,
                TypeDef.Primitive.BOOLEAN
            )
        )
        .add(") ")
        .add(scope.whereNotNull(notNullWhen(expressionDef.condition, true)) {
            renderConditionalBranch(objectDef, methodDef, scope, expressionDef.ifExpression, expressionDef.elseExpression,
                expressionDef.type(), acceptsNull, takesNullable)
        })
        .add(" else ")
        .add(scope.whereNotNull(notNullWhen(expressionDef.condition, false)) {
            renderConditionalBranch(objectDef, methodDef, scope, expressionDef.elseExpression, expressionDef.ifExpression,
                expressionDef.type(), acceptsNull, takesNullable)
        })
        .build()
}

/**
 * A branch of a conditional, converted to the conditional's type as Java converts it, which Kotlin does not: a
 * primitive widened, a byte, a short or a char to the int of an `Integer` where the other branch is no such primitive
 * (Java's numeric promotion), a reference cast to a type it may not have, and a `null` of a primitive conditional
 * unboxed, which throws.
 */
private fun KotlinWriteContext.renderConditionalBranch(
    objectDef: ObjectDef?,
    methodDef: MethodDef,
    scope: KotlinRenderScope,
    branch: ExpressionDef,
    otherBranch: ExpressionDef,
    type: TypeDef,
    acceptsNull: Boolean,
    takesNullable: Boolean
): CodeBlock {
    val targetType = TypeHierarchy.unwrap(type)
    val branchType = TypeHierarchy.unwrap(branch.type())
    if (convertsResult(branch, type)) {
        return renderExpressionCode(objectDef, methodDef, scope, branch.cast(type))
    }
    if (promotedToInt(branchType, targetType, otherBranch)) {
        return renderExpressionCode(objectDef, methodDef, scope, KotlinConversions.coerce(branch, TypeDef.Primitive.INT))
    }
    if (castsBranch(branch, targetType)) {
        return renderBranchCast(objectDef, methodDef, scope, branch, type, takesNullable)
    }
    val converted = KotlinConversions.coerce(branch, type)
    val rendered = if (targetType is TypeDef.Primitive) renderResult(objectDef, methodDef, scope, converted, type, false)
        else renderExpressionCode(objectDef, methodDef, scope, converted, type, acceptsNull, takesNullable)
    return typedResult(objectDef, methodDef, scope, converted, rendered, type, acceptsNull,
        retypesIntegerLiterals(listOf(branch, otherBranch), type, methodDef, objectDef, scope))
}

/**
 * Whether a result of a conditional, a switch or a case that yields is converted to its type by a cast: a number or a char
 * of another type to its box, and a reference of another type to its primitive, as the bytecode converts it, through Number,
 * or checked as the box of a char or a boolean.
 */
private fun convertsResult(result: ExpressionDef, type: TypeDef): Boolean {
    val targetType = TypeHierarchy.unwrap(type)
    return if (targetType is TypeDef.Primitive) {
        targetType != TypeDef.VOID && !isPrimitiveType(result.type()) && !isNullLiteral(result) && KotlinConversions.unboxed(result.type()) != targetType
    } else {
        boxedNumericConversion(targetType, result) != null
    }
}

/** Whether a result of a switch or of a case that yields is written converted or cast to its type. */
internal fun isWrittenAsItsType(result: ExpressionDef, type: TypeDef): Boolean = convertsResult(result, type) || castsBranch(result, type)

/** Whether a result of a switch, cast to its type, is a conditional or a switch with a `null` result, which passes the cast. */
internal fun isNullCast(result: ExpressionDef, type: TypeDef): Boolean = castsBranch(result, type) && resultsInNull(result)

/** Whether a result of a conditional, a switch or a case that yields is cast to its type, which it may not have. */
internal fun castsBranch(branch: ExpressionDef, targetType: TypeDef): Boolean =
    !isPrimitiveType(targetType) && !isNullLiteral(branch)
        && (unrelatedTypes(targetType, branch.type()) || isCheckedCast(branch.cast(targetType)))

/**
 * The value written for a result of a conditional or a switch that is not cast to its type. Kotlin types the expression by its results, and the
 * literal of a constant typed as a supertype of its value is of another type than the model has: it is cast to the one
 * of the expression. `if (flag) 5 as Any else 6L as Any` is an `Any`, where Kotlin makes a `Long` of the 5 without the
 * casts. So is a nested conditional of such constants that is of another type.
 *
 * @param typesLiterals Whether another result gives an integer literal its type, which is then cast too
 */
internal fun KotlinWriteContext.typedResult(
    objectDef: ObjectDef?,
    methodDef: MethodDef,
    scope: KotlinRenderScope,
    result: ExpressionDef,
    rendered: CodeBlock,
    type: TypeDef,
    acceptsNull: Boolean = false,
    typesLiterals: Boolean = false
): CodeBlock {
    val castType = { nullable: Boolean -> asType(type, objectDef, methodDef).let { if (nullable) it.copy(nullable = true) else it } }
    return when {
        isWrittenAsItsType(result, type) -> rendered
        isSupertypeConstant(result) -> CodeBlock.of(AS_FORMAT, rendered, castType(false))
        result is SwitchYieldCase -> rendered
        typesLiterals && isIntegerLiteral(result) ->
            CodeBlock.of(AS_FORMAT, castOperand(result, rendered), castType(canBeNullLiteral(result)))
        result.type() != type && resultsInTypedLiteral(result, methodDef, objectDef, scope) ->
            CodeBlock.of(AS_FORMAT, castOperand(result, rendered), castType(acceptsNull || canBeNullLiteral(result)))
        else -> rendered
    }
}

/** Whether a result of a conditional or a switch is of its type in Kotlin because of a cast [typedResult] writes. */
internal fun KotlinWriteContext.isTypedResult(result: ExpressionDef, type: TypeDef, methodDef: MethodDef, objectDef: ObjectDef?): Boolean =
    resultsInTypedLiteral(result, methodDef, objectDef) && (result !is SwitchYieldCase || result.type() == type)

/** Whether Java's numeric promotion converts a byte, a short or a char branch to the int of an `Integer` conditional. */
private fun promotedToInt(branchType: TypeDef, targetType: TypeDef, otherBranch: ExpressionDef): Boolean =
    branchType is TypeDef.Primitive && KotlinConversions.unboxed(targetType) == TypeDef.Primitive.INT
        && (branchType == TypeDef.Primitive.BYTE || branchType == TypeDef.Primitive.SHORT || branchType == TypeDef.Primitive.CHAR)
        && TypeHierarchy.unwrap(otherBranch.type()) != branchType

/** Whether Kotlin types a value as nullable by its type: one that is, and a box. */
private fun hasNullableKotlinType(value: ExpressionDef): Boolean = value.type().isNullable || !isPrimitiveType(value.type()) && KotlinConversions.unboxed(value.type()) != null

/** Whether a conditional or a switch has a result, also of a nested one, that Kotlin types as nullable and that is cast to its type. */
internal fun castsNullableResult(value: ExpressionDef): Boolean = !isPrimitiveType(value.type())
    && resultsOf(value).any { if (castsBranch(it, value.type())) hasNullableKotlinType(it) else castsNullableResult(it) }

/**
 * A branch cast to the conditional's type: a value Kotlin types as nullable stays nullable, the null passes the cast, as it
 * does in Java. So does one that can be null whatever its type, where a nullable type is taken.
 */
private fun KotlinWriteContext.renderBranchCast(
    objectDef: ObjectDef?,
    methodDef: MethodDef,
    scope: KotlinRenderScope,
    branch: ExpressionDef,
    type: TypeDef,
    takesNullable: Boolean
): CodeBlock {
    val nullable = hasNullableKotlinType(branch) || !isPrimitiveType(branch.type()) && takesNullable && canBeNull(branch, methodDef, objectDef, scope)
    val rendered = renderExpressionCode(objectDef, methodDef, scope, branch, acceptsNull = nullable)
    // Kotlin smart casts it where all the results are cast
    smartCastKey(branch)?.let { scope.markSmartCast(it) }
    val operand = castOperand(branch, rendered)
    return CodeBlock.of(AS_FORMAT, operand, asType(type, objectDef, methodDef).let { if (nullable) it.copy(nullable = true) else it })
}

/**
 * A result of a conditional, a switch or a case that yields, cast to its type where it may not have it. The null of a box is
 * unboxed to a primitive, which throws.
 */
internal fun KotlinWriteContext.renderResult(
    objectDef: ObjectDef?,
    methodDef: MethodDef,
    scope: KotlinRenderScope,
    result: ExpressionDef?,
    type: TypeDef,
    takesNullable: Boolean
): CodeBlock = when {
    result != null && convertsResult(result, type) -> renderExpressionCode(objectDef, methodDef, scope, result.cast(type))
    result != null && castsBranch(result, type) -> renderBranchCast(objectDef, methodDef, scope, result, type, takesNullable)
    !isPrimitiveType(type) -> renderRawInstance(objectDef, methodDef, scope, result, type)
        ?: renderExpressionCode(objectDef, methodDef, scope, result, acceptsNull = takesNullable)
    result != null && canBeNull(result, methodDef, objectDef, scope) -> {
        val rendered = renderExpressionCode(objectDef, methodDef, scope, result, acceptsNull = true)
        asserted(result, rendered)
    }
    else -> renderExpressionCode(objectDef, methodDef, scope, result, type)
}

private fun KotlinWriteContext.renderSwitchExpression(
    objectDef: ObjectDef?,
    methodDef: MethodDef,
    scope: KotlinRenderScope,
    expressionDef: Switch,
    takesNullable: Boolean
): CodeBlock {
    val typesLiterals = retypesIntegerLiterals(resultsOf(expressionDef), expressionDef.type, methodDef, objectDef, scope)
    val renderResult = { result: ExpressionDef ->
        val converted = KotlinConversions.coerce(result, expressionDef.type)
        val rendered = if (converted is SwitchYieldCase && !isWrittenAsItsType(converted, expressionDef.type))
            renderSwitchYieldCase(objectDef, methodDef, scope, converted, true, typesLiterals, takesNullable)
            else renderResult(objectDef, methodDef, scope, converted, expressionDef.type, takesNullable || isNullCast(converted, expressionDef.type))
        typedResult(objectDef, methodDef, scope, converted, rendered, expressionDef.type, takesNullable, typesLiterals)
    }
    val builder: CodeBlock.Builder = CodeBlock.builder()
    builder.add("when (")
    builder.add(renderExpressionCode(objectDef, methodDef, scope, expressionDef.expression))
    builder.add(") {\n")
    builder.indent()
    for ((key, value) in expressionDef.cases) {
        builder.add(renderExpressionCode(objectDef, methodDef, scope,
            KotlinConversions.coerceSwitchKey(key, expressionDef.expression.type())))
        builder.add(" -> ")
        builder.add(renderResult(value))
        if (value is SwitchYieldCase) {
            builder.add("\n")
        } else {
            builder.add(";\n")
        }
    }
    expressionDef.defaultCase?.let { defaultCase ->
        builder.add("else -> ")
        builder.add(renderResult(defaultCase))
    }
    builder.unindent()
    builder.add("}")
    return builder.build()
}

/** Whether a case yields from a branch, or before its end, which a block cannot. */
internal fun yieldsFromLambda(yieldCase: SwitchYieldCase): Boolean {
    val statements: List<StatementDef> = yieldCase.statement.flatten()
    return statements.lastOrNull() !is Return || statements.dropLast(1).any { containsOwnReturn(it) }
}

/**
 * A case of a switch expression that yields from statements: a block, or a lambda whose returns are its value.
 *
 * @param asCase        Whether it is written as the case itself. A block is no value elsewhere, as where the case is converted
 * @param typesLiterals Whether another result of the switch gives an integer literal the case yields its type
 * @param takesNullable Whether the switch is written where Kotlin takes `null`
 */
private fun KotlinWriteContext.renderSwitchYieldCase(
    objectDef: ObjectDef?,
    methodDef: MethodDef,
    scope: KotlinRenderScope,
    expressionDef: SwitchYieldCase,
    asCase: Boolean,
    typesLiterals: Boolean = false,
    takesNullable: Boolean = false
): CodeBlock {
    val builder: CodeBlock.Builder = CodeBlock.builder()
    val statement = expressionDef.statement
    val flatten = statement.flatten()
    check(!flatten.isEmpty()) { "SwitchYieldCase did not return any statements" }
    val last = flatten[flatten.size - 1]
    val rest: List<StatementDef> = flatten.subList(0, flatten.size - 1)
    val caseScope = scope.nested(null)
    caseScope.returnType = expressionDef.type
    // The value of a variable that can be null is asserted for the whole, where what takes it is known
    caseScope.yieldsNullable = takesNullableVariables(expressionDef.type) && isKotlinNullable(expressionDef, objectDef, methodDef, caseScope)
        || takesNullable && !isPrimitiveType(expressionDef.type) && (yieldedBy(expressionDef).any { canBeNull(it, methodDef, objectDef, caseScope) }
            || nullableVariables(methodDef, objectDef).has(expressionDef, emptySet()))
    if (!yieldsFromLambda(expressionDef)) {
        // Qualified: a member function named run would be resolved first
        builder.add(if (asCase) "{\n" else "kotlin.run {\n")
        builder.indent()
        for (statementDef in rest) {
            builder.add(renderStatementCodeBlock(objectDef, methodDef, caseScope, statementDef))
        }
        renderYield(builder, methodDef, caseScope, last, objectDef, expressionDef.type, typesLiterals)
        builder.unindent()
        builder.add("}")
    } else {
        builder.add(renderYieldingLambda(objectDef, methodDef, caseScope, expressionDef, flatten, typesLiterals))
    }
    // Rendered as text, so that its statements are not nested in the enclosing one - and taken as it is,
    // whatever `%` it has
    return CodeBlock.of("%L", builder.build().toString())
}

/** The type of the lambda of a case where Kotlin would type it by the literals it returns, and not as the model has it. */
private fun KotlinWriteContext.typeOfLambda(
    objectDef: ObjectDef?,
    methodDef: MethodDef,
    caseScope: KotlinRenderScope,
    expressionDef: SwitchYieldCase,
    typesLiterals: Boolean
): TypeName? {
    val returned = yieldedBy(expressionDef)
    // The others are cast where they are returned
    val literals = returned.filterNot { requiresImplicitReturnCast(expressionDef.type, it.type()) || castsBranch(it, expressionDef.type) }
    if (returned.none { isSupertypeConstant(it) } && !(typesLiterals && literals.any { isIntegerLiteral(it) })
        && !retypesIntegerLiterals(literals, expressionDef.type, methodDef, objectDef, caseScope)) {
        return null
    }
    val written = asType(expressionDef.type, objectDef, methodDef)
    val nullable = written.isNullable || caseScope.yieldsNullable || literals.any { canBeNullLiteral(it) }
        || returned.any { isNullLiteral(it) || castsBranch(it, expressionDef.type) && hasNullableKotlinType(it) }
    return written.copy(nullable = nullable)
}

/** A case yielding from a branch, or before its end, is a lambda whose returns are the case's value. */
private fun KotlinWriteContext.renderYieldingLambda(
    objectDef: ObjectDef?,
    methodDef: MethodDef,
    caseScope: KotlinRenderScope,
    expressionDef: SwitchYieldCase,
    statements: List<StatementDef>,
    typesLiterals: Boolean
): CodeBlock {
    val label = caseScope.allocate("yield")
    caseScope.declare(label)
    caseScope.returnLabel = label
    val builder = CodeBlock.builder()
    val type = typeOfLambda(objectDef, methodDef, caseScope, expressionDef, typesLiterals)
    if (type != null) {
        builder.add("kotlin.run<%T> %L@{\n", type, label)
    } else {
        builder.add("kotlin.run %L@{\n", label)
    }
    builder.indent()
    for ((index, statementDef) in statements.withIndex()) {
        builder.add(renderStatementCodeBlock(objectDef, methodDef, caseScope, statementDef, index == statements.size - 1))
        if (Completion.KOTLIN.cannotCompleteNormally(statementDef)) {
            break
        }
    }
    return builder.unindent().add("}").build()
}

private fun KotlinWriteContext.renderIsTrue(
    objectDef: ObjectDef?,
    methodDef: MethodDef,
    scope: KotlinRenderScope,
    expressionDef: IsTrue
): CodeBlock {
    val expression = unwrapCasts(expressionDef.expression)
    if (expression is ConditionExpressionDef) {
        return renderExpressionCode(objectDef, methodDef, scope, expression)
    }
    val rendered = renderExpressionCode(objectDef, methodDef, scope, expressionDef.expression)
    // `if (a) b else c || d` reads `if (a) b else (c || d)`: an `if` or a `when` takes all that follows it
    return if (expression is IfElse || expression is Switch) addParentheses(rendered) else rendered
}

private fun KotlinWriteContext.renderIsFalse(
    objectDef: ObjectDef?,
    methodDef: MethodDef,
    scope: KotlinRenderScope,
    expressionDef: IsFalse
): CodeBlock {
    val expression = unwrapCasts(expressionDef.expression)
    if (expression is ConditionExpressionDef) {
        return CodeBlock.builder()
            .add("!")
            .add(addParentheses(renderExpressionCode(objectDef, methodDef, scope, expression)))
            .build()
    }
    var operand = renderExpressionWithParentheses(objectDef, methodDef, scope, expressionDef.expression)
    if (hasTopLevelCast(operand.toString())) {
        // `!p as Boolean` negates `p` before the cast
        operand = addParentheses(operand)
    }
    return CodeBlock.builder()
        .add("!")
        .add(operand)
        .build()
}

/** Whether a rendered expression is an `as` cast outside any parentheses, brackets, braces or string. */
internal fun hasTopLevelCast(rendered: String): Boolean {
    var depth = 0
    var inString = false
    for ((index, c) in rendered.withIndex()) {
        when {
            c == '"' && (index == 0 || rendered[index - 1] != '\\') -> inString = !inString
            inString -> Unit
            c == '(' || c == '[' || c == '{' -> depth++
            c == ')' || c == ']' || c == '}' -> depth--
            depth == 0 && (rendered.startsWith(" as ", index) || rendered.startsWith(" as? ", index)) -> return true
        }
    }
    return false
}

/**
 * Whether Kotlin knows a value by types that no value of another has in common: a conditional or a switch by its results, whatever
 * type the model gives it, but for one that is a primitive or a box, which the results are converted to. Nothing is known here of a
 * type that is not compiled yet, which Kotlin does know.
 *
 * @param ofComposed Whether the value is a result
 */
private fun resultsInUnrelatedTypes(operand: ExpressionDef, checked: TypeDef, ofComposed: Boolean = false): Boolean {
    val value = if (operand is Cast && !isPrimitiveType(operand.type) && !changesValue(operand)) collapseNestedCasts(operand, TypeDef.OBJECT) else operand
    val results = resultsOf(value)
    val type = if (value is Constant) literalTypeOf(value) else value.type()
    val number = isPrimitiveType(type) || KotlinConversions.unboxed(type) != null
    val unrelated = { known: Boolean -> unrelatedTypes(type, checked) || known && (javaClassOf(type) == null || javaClassOf(checked) == null) }
    return when {
        isNullLiteral(value) -> true
        number || results.isEmpty() -> unrelated(number || ofComposed)
        // A result that is cast is known by the type of the whole
        else -> results.all { if (castsBranch(it, type)) unrelated(true) else resultsInUnrelatedTypes(it, checked, true) }
    }
}

/** Whether a cast that is read as it is throws, or makes another type of the value. */
private fun changesValue(cast: Cast): Boolean = isCheckedCast(writtenCast(cast)) || isBoxedNumericCast(cast)

private fun KotlinWriteContext.renderInstanceOf(
    objectDef: ObjectDef?,
    methodDef: MethodDef,
    scope: KotlinRenderScope,
    expressionDef: InstanceOf
): CodeBlock {
    val expression = expressionDef.expression
    smartCastKey(expression)?.let { scope.markSmartCast(it) }
    // A cast that can fail throws before the check, and one that converts makes another type of the value
    val checked = expression is Cast && changesValue(expression)
    var operand = renderExpressionCode(objectDef, methodDef, scope, expression, !checked, acceptsNull = true)
    val isCast = hasTopLevelCast(operand.toString())
    if (requiresCastOperandParentheses(unwrapCasts(expression)) || isCast) {
        // `if (a) b else c is T` checks `c` alone
        operand = addParentheses(operand)
    }
    val type = if (checked) expression.type() else referencedType(expression)
    if (unrelatedTypes(type, expressionDef.instanceType)
        || !checked && !isNullLiteral(expression) && resultsInUnrelatedTypes(expression, expressionDef.instanceType)
        || isCast && (javaClassOf(type) == null || javaClassOf(expressionDef.instanceType) == null)) {
        // Kotlin rejects a check that is always false, which Java makes of the value as an Object
        operand = CodeBlock.of(CAST_FORMAT, operand, ANY.copy(nullable = true))
    }
    return CodeBlock.builder()
        .add(operand)
        .add(" is %T", asTypeCheckType(expressionDef.instanceType, objectDef))
        .build()
}

private fun KotlinWriteContext.renderMathBinaryOperation(
    objectDef: ObjectDef?,
    methodDef: MethodDef,
    scope: KotlinRenderScope,
    expressionDef: MathBinaryOperation
): CodeBlock {
    val type = TypeHierarchy.unwrap(expressionDef.type())
    val shift = expressionDef.opType == MathBinaryOperation.OpType.BITWISE_LEFT_SHIFT
        || expressionDef.opType == MathBinaryOperation.OpType.BITWISE_RIGHT_SHIFT
        || expressionDef.opType == MathBinaryOperation.OpType.BITWISE_UNSIGNED_RIGHT_SHIFT
    val bitwise = shift || expressionDef.opType == MathBinaryOperation.OpType.BITWISE_AND
        || expressionDef.opType == MathBinaryOperation.OpType.BITWISE_OR
        || expressionDef.opType == MathBinaryOperation.OpType.BITWISE_XOR
    // The arithmetic of a byte or a short is an Int's, which the model narrows back to its type
    val small = type == TypeDef.Primitive.BYTE || type == TypeDef.Primitive.SHORT
    var left = expressionDef.left
    var right = expressionDef.right
    if ((shift || small && bitwise) && TypeHierarchy.unwrap(right.type()) != TypeDef.Primitive.INT) {
        // Kotlin shifts by an Int distance, and a byte or a short has no bitwise operations of its own
        right = KotlinConversions.coerce(uncast(right, left.type()), TypeDef.Primitive.INT)
    }
    if (small && bitwise) {
        left = KotlinConversions.coerce(left, TypeDef.Primitive.INT)
    }
    val rendered = CodeBlock.builder()
        .add(renderMathOperand(objectDef, methodDef, scope, expressionDef, left, false))
        .add("%L", getMathOp(expressionDef.opType))
        .add(renderMathOperand(objectDef, methodDef, scope, expressionDef, right, true))
        .build()
    return if (small) {
        CodeBlock.of("(%L)%L", rendered, KotlinConversions.numberConversion(type as TypeDef.Primitive))
    } else {
        rendered
    }
}

private fun KotlinWriteContext.renderMathUnaryOperation(
    objectDef: ObjectDef?,
    methodDef: MethodDef,
    scope: KotlinRenderScope,
    expressionDef: MathUnaryOperation
): CodeBlock {
    val operand = expressionDef.expression
    val operandType = TypeHierarchy.unwrap(operand.type())
    if (operandType == TypeDef.Primitive.CHAR || KotlinConversions.unboxed(operandType) == TypeDef.Primitive.CHAR) {
        // Kotlin has no negation of a Char: the negation of its code, narrowed back to the char the model types it
        return CodeBlock.of("(%L%L).toChar()", getMathOp(expressionDef.opType),
            renderExpressionWithParentheses(objectDef, methodDef, scope, KotlinConversions.coerce(operand, TypeDef.Primitive.INT)))
    }
    val rendered = CodeBlock.builder()
        .add("%L", getMathOp(expressionDef.opType))
        // `--1` is a decrement
        .add(if (isNegativeNumericConstant(unwrapCasts(operand))) addParentheses(renderExpressionCode(objectDef, methodDef, scope, operand))
            else renderExpressionWithParentheses(objectDef, methodDef, scope, operand))
        .build()
    val type = TypeHierarchy.unwrap(expressionDef.type())
    return if (type == TypeDef.Primitive.BYTE || type == TypeDef.Primitive.SHORT) {
        // The negation of a byte or a short is an Int
        CodeBlock.of("(%L)%L", rendered, KotlinConversions.numberConversion(type as TypeDef.Primitive))
    } else {
        rendered
    }
}

/** A comparison: of references where the model compares them, as Java's `==` does. */
private fun KotlinWriteContext.renderComparison(
    objectDef: ObjectDef?,
    methodDef: MethodDef,
    scope: KotlinRenderScope,
    expressionDef: ComparisonOperation
): CodeBlock {
    if (!expressionDef.left.type().isPrimitive
        && (expressionDef.opType == ComparisonOperation.OpType.EQUAL_TO || expressionDef.opType == ComparisonOperation.OpType.NOT_EQUAL_TO)) {
        // The bytecode compares references, as Java's `==` does: `==` of Kotlin calls equals
        return renderReferenceIdentity(objectDef, methodDef, scope, expressionDef.left, expressionDef.right,
            expressionDef.opType == ComparisonOperation.OpType.NOT_EQUAL_TO)
    }
    return CodeBlock.builder()
        .add(renderComparisonOperand(objectDef, methodDef, scope, expressionDef.left))
        .add("%L", getOpType(expressionDef.opType))
        .add(renderComparisonOperand(objectDef, methodDef, scope, expressionDef.right))
        .build()
}

/** An operand of a comparison: a conjunction or a disjunction is parenthesized, `p0 && p1 == p2` compares `p1` alone. */
private fun KotlinWriteContext.renderComparisonOperand(
    objectDef: ObjectDef?,
    methodDef: MethodDef,
    scope: KotlinRenderScope,
    operand: ExpressionDef
): CodeBlock {
    val rendered = renderExpressionWithParentheses(objectDef, methodDef, scope, operand)
    val unwrapped = unwrapCasts(operand)
    return if ((unwrapped is And || unwrapped is Or) && !requiresParentheses(operand)) addParentheses(rendered) else rendered
}

private fun KotlinWriteContext.renderNewArrayOfSize(
    objectDef: ObjectDef?,
    methodDef: MethodDef,
    scope: KotlinRenderScope,
    expressionDef: NewArrayOfSize
): CodeBlock {
    val componentType = arrayElementType(expressionDef.type)
    val primitiveArray = primitiveArrayType(componentType)
    if (primitiveArray != null) {
        // A primitive array is sized rather than filled with nulls
        return CodeBlock.of("%T(%L)", asType(ClassTypeDef.of(primitiveArray), objectDef), expressionDef.size)
    }
    // An array of nulls is one of a nullable component to Kotlin, which the model does not type it as
    return CodeBlock.of(
        "(arrayOfNulls<%T>(%L) as %T)",
        asType(componentType, objectDef, methodDef),
        expressionDef.size,
        asType(expressionDef.type, objectDef, methodDef)
    )
}

private fun KotlinWriteContext.renderNewArrayInitialized(
    objectDef: ObjectDef?,
    methodDef: MethodDef,
    scope: KotlinRenderScope,
    expressionDef: NewArrayInitialized
): CodeBlock {
    val componentType = arrayElementType(expressionDef.type)
    val builder: CodeBlock.Builder = CodeBlock.builder()
    if (TypeHierarchy.unwrap(componentType) is TypeDef.Primitive) {
        builder.add("%L(", arrayOfFunction(componentType))
    } else {
        builder.add("arrayOf<%T>(", asType(componentType, objectDef, methodDef))
    }
    val iterator: Iterator<ExpressionDef> = expressionDef.expressions.iterator()
    while (iterator.hasNext()) {
        val expression = iterator.next()
        builder.add(checkedElement(KotlinConversions.coerce(expression, componentType),
            renderAssigned(objectDef, methodDef, scope, expression, componentType), asType(componentType, objectDef, methodDef)))
        if (iterator.hasNext()) {
            builder.add(", ")
        }
    }
    builder.add(")")
    return builder.build()
}

/**
 * An element of an array or of varargs. Kotlin leaves the last cast of one out, as storing it in the array checks it, which
 * throws another exception, or none where the array takes any value: one that can fail is followed by another.
 *
 * @param type The type the element is written as
 */
internal fun checkedElement(element: ExpressionDef, rendered: CodeBlock, type: TypeName): CodeBlock {
    if (element !is Cast || !isCheckedCast(writtenCast(element)) || !hasTopLevelCast(rendered.toString())) {
        return rendered
    }
    // A null passes a cast to a type that is nullable
    val nullable = type.isNullable || rendered.toString().endsWith("?")
    val checked = CodeBlock.of(AS_FORMAT, addParentheses(rendered), ANY.copy(nullable = nullable))
    return if (type.copy(nullable = false) == ANY) checked else CodeBlock.of(AS_FORMAT, checked, type.copy(nullable = nullable))
}

private fun KotlinWriteContext.renderInvokeGetClassMethod(
    objectDef: ObjectDef?,
    methodDef: MethodDef,
    scope: KotlinRenderScope,
    expressionDef: InvokeGetClassMethod
): CodeBlock {
    val instance = expressionDef.instance
    val instanceExp = renderReceiver(objectDef, methodDef, scope, instance)
    val constant = unwrapCasts(instance) as? Constant
    // A cast to the type the constant has is not written
    val type = TypeHierarchy.unwrap(if (constant != null && (instance is Constant || isSupertypeConstant(instance))) literalTypeOf(constant) else receiverTypeOf(instance, methodDef, objectDef))
    if (type is TypeDef.Primitive || KotlinConversions.unboxed(type) != null || type is TypeDef.TypeVariable && resultsInSupertypeConstant(instance)) {
        // The class of Kotlin's Int is the primitive's, the model's value is the box. A type variable can be null
        return CodeBlock.of("(%L as %T).javaClass", instanceExp, ANY)
    }
    return instanceExp.toBuilder().add(if (isKotlinNullable(instance, objectDef, methodDef, scope)) "!!.javaClass" else ".javaClass").build()
}

private fun KotlinWriteContext.renderInvokeHashCodeMethod(
    objectDef: ObjectDef?,
    methodDef: MethodDef,
    scope: KotlinRenderScope,
    expressionDef: InvokeHashCodeMethod
): CodeBlock {
    var instanceExp = renderExpressionCode(objectDef, methodDef, scope, expressionDef.instance)
    if (requiresMethodCallTargetParentheses(expressionDef.instance)) {
        instanceExp = addParentheses(instanceExp)
    }
    val type = expressionDef.instance.type()
    if (type.isArray) {
        if (type is TypeDef.Array && type.dimensions > 1) {
            return instanceExp.toBuilder().add(".contentDeepHashCode()").build()
        }
        return instanceExp.toBuilder().add(".contentHashCode()").build()
    }
    return instanceExp.toBuilder().add(".hashCode()").build()
}

/** The result of a call whose declaration has Java's `Comparable`, or one that is not known to have Kotlin's: a body has that. */
private fun KotlinWriteContext.asResultOfKotlin(
    objectDef: ObjectDef?,
    methodDef: MethodDef,
    scope: KotlinRenderScope,
    owner: ClassTypeDef?,
    call: ExpressionDef,
    acceptsNull: Boolean,
    rendered: CodeBlock
): CodeBlock {
    val method = if (call is InvokeInstanceMethod) call.method else (call as InvokeStaticMethod).method
    // One of a variable is of what the variable is inferred as
    val named = namesComparableOfJava(call.type()) && declaredResult(owner, objectDef, method)?.let { (type, _) -> namesComparableOfJava(type) } != false
    if (!named && (call.type() == TypeDef.OBJECT || typeOfJava(owner, objectDef, methodDef, SignaturePart.resultOf(method)) == null)) {
        return rendered
    }
    val nullable = !rendered.toString().endsWith("!!") && (acceptsNull || isKotlinNullable(call, objectDef, methodDef, scope))
    return CodeBlock.of(CAST_FORMAT, rendered, asType(call.type(), objectDef, methodDef).copy(nullable = nullable))
}

/** A lambda or a reference that implements Java's `Comparable`, which is no Kotlin one before it is cast. */
private fun KotlinWriteContext.asModelType(type: ClassTypeDef, objectDef: ObjectDef?, methodDef: MethodDef, implementation: CodeBlock): CodeBlock {
    val name = asType(type, objectDef, methodDef)
    return if (name is ParameterizedTypeName && name.rawType == COMPARABLE) CodeBlock.of(CAST_FORMAT, implementation, name) else implementation
}

/**
 * Whether a lambda is written to give a nullable type.
 *
 * @param takesNull Whether its interface takes null, or `null` where that is not known
 */
private fun KotlinWriteContext.yieldsNullable(implementation: MethodDef, takesNull: Boolean?, objectDef: ObjectDef?, methodDef: MethodDef): Boolean {
    val type = implementation.returnType
    return when (takesNull) {
        false -> false
        // The variable of a raw interface is written as its bound, which is not null
        true -> type.isNullable || takesNullableVariables(type) || TypeHierarchy.unwrap(type) is TypeDef.TypeVariable && asType(type, objectDef, methodDef) !is TypeVariableName
        null -> type.isNullable || takesNullableVariables(type) && givesNullableVariable(implementation, objectDef)
    }
}

/** A lambda implementing a functional interface, an expression body or the statements of a block one. */
private fun KotlinWriteContext.renderLambda(
    objectDef: ObjectDef?,
    methodDef: MethodDef,
    scope: KotlinRenderScope,
    expressionDef: Lambda
): CodeBlock {
    val implementation = expressionDef.implementation
    // The locals it captures which are assigned are read from copies: the lambda captures their values
    val copies = captureCopies(methodDef, scope, expressionDef)
    val lambdaScope = scope.nested(implementation)
    copies.forEach { (name, copy) -> lambdaScope.copyLocal(name, copy) }
    lambdaScope.returnType = implementation.returnType
    val takesNull = takesNullResult(expressionDef, methodDef, objectDef)
    lambdaScope.yieldsNullable = yieldsNullable(implementation, takesNull, objectDef, methodDef)
    lambdaScope.refusesNull = takesNull == false
    lambdaScope.comparableOfJava = typeOfJava(expressionDef.type, objectDef, methodDef, SignaturePart.resultOf(expressionDef.target))
    // A renamed parameter does not take the name of a local the body declares
    implementation.statements.forEach { declaredLocals(it).forEach(lambdaScope::declare) }
    val builder = CodeBlock.builder()
        .add("%T ", asSamType(expressionDef.type, objectDef, methodDef))
        .add("{")
    val parameterless = implementation.parameters.isEmpty()
    val comparables = addLambdaParameters(objectDef, methodDef, scope, lambdaScope, expressionDef, builder)
    // A lambda without parameters has no arrow: `{ () -> value }` is not Kotlin
    builder.add(if (parameterless) " " else " -> ").add(comparables)
    val statements: List<StatementDef> = implementation.statements
    if (!isBlockBody(expressionDef)) {
        builder.add(renderExpressionBody(objectDef, implementation, lambdaScope, statements[0] as Return))
    } else {
        // The statements of the body, whose returns are those of the lambda
        lambdaScope.returnLabel = ((expressionDef.type as? ClassTypeDef.Parameterized)?.rawType
            ?: expressionDef.type).simpleName.substringAfterLast('$')
        builder.add("\n").indent()
        for ((index, statement) in statements.withIndex()) {
            builder.add(renderStatementCodeBlock(objectDef, implementation, lambdaScope, statement,
                index == statements.size - 1))
            if (Completion.KOTLIN.cannotCompleteNormally(statement)) {
                break
            }
        }
        builder.unindent()
    }
    return withCaptureCopies(scope, copies, builder.add("}").build())
}

/**
 * The copies of the locals a lambda captures which the enclosing functions or the lambda assign, by the name of the
 * local: the bytecode passes the lambda the value a local has where it is created, Kotlin would share the variable.
 */
private fun KotlinWriteContext.captureCopies(
    methodDef: MethodDef,
    scope: KotlinRenderScope,
    lambda: Lambda
): Map<String, String> {
    val captured = capturedLocals(lambda)
    if (captured.isEmpty()) {
        return emptyMap()
    }
    val assigned = (enclosingFunctions + methodDef + lambda.implementation).flatMap { assignedLocals(it) }.toSet()
    val copies = LinkedHashMap<String, String>()
    captured.filter { it in assigned }.forEach { name ->
        val copy = scope.allocate(name)
        scope.declare(copy)
        copies[name] = copy
    }
    return copies
}

/** The locals a lambda reads or assigns which it does not declare. */
private fun capturedLocals(lambda: Lambda): Set<String> {
    val used = LinkedHashSet<String>()
    val declared = HashSet<String>()
    lambda.implementation.statements.forEach { body ->
        forEachStatement(body) { statement ->
            when (statement) {
                is DefineAndAssign -> declared.add(statement.variable.name)
                is Assign -> used.add(statement.variable.name)
                else -> Unit
            }
        }
        forEachExpression(body) { expression ->
            if (expression is VariableDef.Local) {
                used.add(expression.name)
            }
        }
    }
    used.removeAll(declared)
    return used
}

/** A lambda created in a block that declares the copies of the locals it captures: `kotlin.run { val a1 = a; ... }`. */
private fun withCaptureCopies(scope: KotlinRenderScope, copies: Map<String, String>, lambda: CodeBlock): CodeBlock {
    if (copies.isEmpty()) {
        return lambda
    }
    // Qualified: a member function named run would be resolved first
    val builder = CodeBlock.builder().add("kotlin.run {\n").indent()
    copies.forEach { (name, copy) ->
        builder.add("val %N = %N\n", copy, scope.resolveLocal(name))
    }
    return builder.add("%L\n", lambda).unindent().add("}").build()
}

/** The parameters of a lambda, renamed where the enclosing scope takes their names. The result casts those of Java's `Comparable` to Kotlin's, which the body has. */
private fun KotlinWriteContext.addLambdaParameters(
    objectDef: ObjectDef?,
    methodDef: MethodDef,
    scope: KotlinRenderScope,
    lambdaScope: KotlinRenderScope,
    lambda: Lambda,
    builder: CodeBlock.Builder
): CodeBlock {
    val comparables = CodeBlock.builder()
    for ((index, param) in lambda.implementation.parameters.withIndex()) {
        val emittedName = if (scope.isTaken(param.name)) lambdaScope.allocate(param.name) else param.name
        lambdaScope.rename(param.name, emittedName)
        val type = asType(param.type, objectDef, methodDef)
        val comparable = typeOfJava(lambda.type, objectDef, methodDef, SignaturePart.parameterOf(lambda.target, index))
        builder.add(if (index > 0) ", %N: %T" else "%N: %T", emittedName, comparable ?: type)
        if (comparable != null) {
            comparables.add(asParameterOfKotlin(emittedName, type))
        }
    }
    return comparables.build()
}

/** The result of an expression lambda, whose null throws where the interface is known to take none. */
private fun KotlinWriteContext.renderExpressionBody(
    objectDef: ObjectDef?,
    implementation: MethodDef,
    lambdaScope: KotlinRenderScope,
    returned: Return
): CodeBlock {
    val type = implementation.returnType
    returned.expression?.let { renderVariableNull(objectDef, implementation, lambdaScope, it, type) }?.let { return it }
    val result = lambdaResult(implementation, returned)
    result?.let { renderVariableConstant(objectDef, implementation, lambdaScope, it, type) }?.let { return it }
    val rendered = if (result != null && lambdaScope.refusesNull && takesNullableVariables(type)) renderAssigned(objectDef, implementation, lambdaScope, result, type)
        else renderExpressionCode(objectDef, implementation, lambdaScope, result, acceptsNull = lambdaScope.yieldsNullable)
    val given = if (result == null) rendered else renderRefusedNull(objectDef, implementation, lambdaScope, result, type, rendered)
    return lambdaScope.comparableOfJava?.let { castToTypeOfJava(given, it, !lambdaScope.refusesNull && (it.isNullable || lambdaScope.yieldsNullable)) } ?: given
}

/** The result of a lambda, asserted where the model types it nullable and the interface is known to take no null, whatever its type argument is. */
internal fun KotlinWriteContext.renderRefusedNull(
    objectDef: ObjectDef?,
    methodDef: MethodDef,
    scope: KotlinRenderScope,
    value: ExpressionDef,
    type: TypeDef,
    rendered: CodeBlock
): CodeBlock = if (scope.refusesNull && type.isNullable && (isNullLiteral(value) || isKotlinNullable(value, objectDef, methodDef, scope))) asserted(value, rendered) else rendered

/** Whether a lambda results in a value of a type variable that can be null. */
private fun KotlinWriteContext.givesNullableVariable(implementation: MethodDef, objectDef: ObjectDef?): Boolean {
    val variables = nullableVariables(implementation, objectDef)
    var given = false
    ownReturns(Multi(implementation.statements), emptySet()) { returned, notNull ->
        given = given || returned.expression?.let { variables.has(it, notNull) } == true
    }
    return given
}

/** The result of an expression lambda, converted to what the lambda returns, as a return statement's is. */
private fun lambdaResult(implementation: MethodDef, returnStatement: Return): ExpressionDef? {
    val returned = returnStatement.expression
    if (returned != null && implementation.returnType != TypeDef.VOID && returned.type() != TypeDef.VOID) {
        return if (requiresImplicitReturnCast(implementation.returnType, returned.type())
            || narrowsSupertypeConstant(implementation.returnType, returned)) {
            returned.cast(implementation.returnType)
        } else {
            KotlinConversions.coerce(returned, implementation.returnType)
        }
    }
    return returned
}

/** A method reference, wrapped in the SAM constructor of the interface it implements. */
private fun KotlinWriteContext.renderMethodReference(
    objectDef: ObjectDef?,
    methodDef: MethodDef,
    scope: KotlinRenderScope,
    expressionDef: MethodReferenceExpression
): CodeBlock {
    val instance = expressionDef.instance()
    renderAdaptedReference(objectDef, methodDef, scope, expressionDef, instance)?.let { return it }
    // A callable reference is not a functional interface on its own, so it is wrapped
    // in the SAM constructor of the interface being implemented
    val builder = CodeBlock.builder().add("%T(", asSamType(expressionDef.type(), objectDef, null))
    when {
        // Kotlin spells a constructor reference ::ClassName
        expressionDef.isConstructor ->
            builder.add("::%T", asType(expressionDef.owner(), objectDef))

        instance != null -> builder
            .add(renderExpressionWithParentheses(objectDef, methodDef, scope, instance, true))
            // A bound reference needs a receiver that is not null, as the bytecode's does
            .add(if (isNullableReceiver(instance)) "!!::%N" else "::%N", expressionDef.method().name)

        else ->
            // A static method is one of the Java class, which a mapped Kotlin type does not have
            builder.add("%T::%N", asStaticOwnerName(expressionDef.owner()), expressionDef.method().name)
    }
    return builder.add(")").build()
}

/** A concatenation, of a String as the left operand. */
private fun KotlinWriteContext.renderStringConcatenation(
    objectDef: ObjectDef?,
    methodDef: MethodDef,
    scope: KotlinRenderScope,
    expressionDef: StringConcatenation
): CodeBlock {
    var left: ExpressionDef = expressionDef.left()
    if ((TypeHierarchy.unwrap(left.type()) as? ClassTypeDef)?.name != TypeDef.STRING.name) {
        // Only a String has the `+` that concatenates: the left operand is converted as Java converts it - a char
        // array and `null` as an Object, not as the characters `valueOf(char[])` takes
        val leftType = TypeHierarchy.unwrap(left.type())
        if (isNullLiteral(left) || leftType is TypeDef.Array && leftType.dimensions == 1 && leftType.componentType == TypeDef.Primitive.CHAR) {
            left = left.cast(TypeDef.OBJECT)
        }
        left = TypeDef.STRING.invokeStatic("valueOf", TypeDef.STRING, left)
    }
    return CodeBlock.builder()
        .add(renderConcatenationOperand(objectDef, methodDef, scope, left, false))
        .add(" + ")
        .add(renderConcatenationOperand(objectDef, methodDef, scope, expressionDef.right()))
        .build()
}

/**
 * A check of a value against `null`. A variable is checked itself, as it can hold `null` where the model reads it as
 * not null.
 */
private fun KotlinWriteContext.renderNullCheck(
    objectDef: ObjectDef?,
    methodDef: MethodDef,
    scope: KotlinRenderScope,
    expression: ExpressionDef,
    isNull: Boolean
): CodeBlock {
    val operand = unwrapCasts(expression)
    val checked = if (operand is VariableDef.Field || operand is VariableDef.StaticField || operand is VariableDef.Local
        || operand is VariableDef.MethodParameter) {
        renderVariable(objectDef, methodDef, scope, operand as VariableDef, true)
    } else {
        val rendered = renderExpressionCode(objectDef, methodDef, scope, expression, true, acceptsNull = true)
        // `if (a) b else c == null` checks `c` alone
        if (operand is IfElse || operand is Switch) addParentheses(rendered) else rendered
    }
    return CodeBlock.builder().add(checked).add(if (isNull) " == null" else " != null").build()
}

/**
 * The structural equality of two values, `==`: of the contents of arrays, and of primitives of one type.
 */
private fun KotlinWriteContext.renderStructuralEquality(
    objectDef: ObjectDef?,
    methodDef: MethodDef,
    scope: KotlinRenderScope,
    instance: ExpressionDef,
    other: ExpressionDef,
    negated: Boolean
): CodeBlock {
    // An array compared with a primitive is converted to it, as a reference is
    if (instance.type().isArray && !TypeHierarchy.unwrap(other.type()).isPrimitive) {
        return renderArrayEquality(objectDef, methodDef, scope, instance, other, negated)
    }
    val (left, right) = comparedAsPrimitives(instance, other)
    val references = !isNullLiteral(left) && !isNullLiteral(right) && !left.type().isPrimitive && !right.type().isPrimitive
    val constant = if (references) listOf(right, left).firstOrNull { isSupertypeConstant(it) } else null
    if (references && constant == null && unrelatedTypes(referencedType(left), referencedType(right))) {
        // `Objects.equals` of references of unrelated types, which Kotlin's `==` does not take: compared as `Any?`
        return CodeBlock.builder()
            .add(renderIdentityOperand(objectDef, methodDef, scope, left, true))
            .add(if (negated) " != " else " == ")
            .add(renderIdentityOperand(objectDef, methodDef, scope, right, true))
            .build()
    }
    // One operand written as an `Any?` is enough for Kotlin to call `equals`. A constant typed as a supertype needs it, as
    // the other operand tells the type of its literal: the 5 of `p0 is Long && p0 == 5` is a Long. So does a box of a
    // floating point number, which Kotlin compares as a number with another, where a NaN equals no other: it knows one by
    // its type or its cast, and the other maybe by a check of the variable before. And so do two values that Kotlin knows
    // as others than the model does, by a check or a cast, also of one in an operand: they are rendered first
    val rendered = listOf(left, right).map { it to renderExpressionCode(objectDef, methodDef, scope, it, acceptsNull = true) }
    val asAny = constant ?: left.takeIf {
        references && (listOf(left, right).any {
            isFloatingPointBox(referencedType(it)) || isFloatingPointBox(sourceTypeOf(it, methodDef, objectDef))
        } || comparesOtherTypes(knownTypes(left, scope), knownTypes(right, scope)))
    }
    val (first, second) = rendered.map { (operand, code) ->
        if (operand === asAny) writtenAsAny(operand, code) else if (requiresParentheses(operand)) addParentheses(code) else code
    }
    return CodeBlock.builder().add(first).add(if (negated) " != " else " == ").add(second).build()
}

/**
 * The types Kotlin knows a compared value by: its own, and of a conditional or a switch also the ones of its results. A
 * variable that was checked or cast before can be of any type, which is `null`.
 *
 * @param yielded Whether the value is returned by a case of a switch, which can check a variable where it is not known here
 */
private fun knownTypes(operand: ExpressionDef, scope: KotlinRenderScope, yielded: Boolean = false): Set<TypeDef?> {
    // A cast to Object, and one to the type a value has, is not written
    val value = withoutUnwrittenCasts(if (TypeHierarchy.unwrap(operand.type()) == TypeDef.OBJECT) collapseNestedCasts(operand, TypeDef.OBJECT) else operand)
    return when {
        isNullLiteral(value) -> emptySet()
        smartCastKey(value)?.let { yielded || scope.isSmartCast(it) } == true -> setOf(null)
        value is Cast -> setOf(value.type)
        else -> resultsOf(value).flatMapTo(mutableSetOf()) { knownTypes(it, scope, yielded || value is SwitchYieldCase) } + referencedType(value)
    }
}

/**
 * Whether Kotlin may know two compared values by types it does not call `equals` for: it compares none of unrelated
 * types, makes an integer literal one of the type of the other, and compares two floating point numbers as numbers.
 */
private fun comparesOtherTypes(left: Set<TypeDef?>, right: Set<TypeDef?>): Boolean = left.any { leftType ->
    right.any { rightType ->
        val types = listOf(leftType, rightType).map { type -> type?.let { boundOf(it).makeNullable() } }
        when {
            types.any { it == TypeDef.OBJECT.makeNullable() } -> false
            leftType == null || rightType == null -> true
            isFloatingPoint(leftType) && isFloatingPoint(rightType) || unrelatedTypes(leftType, rightType) -> true
            // How a class that is only being generated relates to another is not known here
            else -> types[0] != types[1] && types.any { javaClassOf(it!!) == null }
        }
    }
}

/** The equality of the contents of two arrays, also of the arrays in one of several dimensions. */
private fun KotlinWriteContext.renderArrayEquality(
    objectDef: ObjectDef?,
    methodDef: MethodDef,
    scope: KotlinRenderScope,
    instance: ExpressionDef,
    other: ExpressionDef,
    negated: Boolean
): CodeBlock {
    val type = instance.type()
    val method = if (type is TypeDef.Array && type.dimensions > 1) {
        ".contentDeepEquals("
    } else {
        ".contentEquals("
    }
    val builder = CodeBlock.builder()
    if (negated) {
        builder.add("!")
    }
    return builder
        .add(renderExpressionWithParentheses(objectDef, methodDef, scope, instance))
        .add(method)
        .add(renderExpressionCode(objectDef, methodDef, scope, other))
        .add(")")
        .build()
}

/**
 * The referential equality of two values, Java's `==`: two primitives are compared as values of their promoted type,
 * and otherwise the references, a primitive boxed.
 */
private fun KotlinWriteContext.renderReferentialEquality(
    objectDef: ObjectDef?,
    methodDef: MethodDef,
    scope: KotlinRenderScope,
    instance: ExpressionDef,
    other: ExpressionDef,
    negated: Boolean
): CodeBlock {
    // The model compares the operands as Objects, which boxes neither of two primitives
    val left = if (instance is Cast && instance.type == TypeDef.OBJECT) instance.expressionDef else instance
    val right = if (other is Cast && other.type == TypeDef.OBJECT) other.expressionDef else other
    val leftType = TypeHierarchy.unwrap(left.type())
    val rightType = TypeHierarchy.unwrap(right.type())
    if (leftType is TypeDef.Primitive && rightType is TypeDef.Primitive) {
        promotedType(leftType, rightType)?.let { promoted ->
            // Kotlin has no identity of primitives, nor compares a Char with an Int
            return CodeBlock.builder()
                .add(renderExpressionWithParentheses(objectDef, methodDef, scope, KotlinConversions.coerce(left, promoted)))
                .add(if (negated) " != " else " == ")
                .add(renderExpressionWithParentheses(objectDef, methodDef, scope, KotlinConversions.coerce(right, promoted)))
                .build()
        }
    }
    return renderReferenceIdentity(objectDef, methodDef, scope, instance, other, negated)
}

/**
 * The identity of two references, `===` or `!==`: a value Kotlin types as a primitive, and one of a type unrelated to
 * the other's, is compared as an `Any?`, which Kotlin does not otherwise take.
 */
private fun KotlinWriteContext.renderReferenceIdentity(
    objectDef: ObjectDef?,
    methodDef: MethodDef,
    scope: KotlinRenderScope,
    left: ExpressionDef,
    right: ExpressionDef,
    negated: Boolean
): CodeBlock {
    val nullCompared = isNullLiteral(left) || isNullLiteral(right)
    val leftType = identityType(left)
    val rightType = identityType(right)
    val unrelated = !nullCompared && unrelatedTypes(leftType, rightType)
    return CodeBlock.builder()
        .add(renderIdentityOperand(objectDef, methodDef, scope, left, unrelated || isKotlinValueType(leftType)))
        .add(if (negated) " !== " else " === ")
        .add(renderIdentityOperand(objectDef, methodDef, scope, right, unrelated || isKotlinValueType(rightType)))
        .build()
}

/** The type of an operand compared by reference, as it is written: with a cast that can fail, and without others. */
private fun identityType(operand: ExpressionDef): TypeDef =
    if (operand is Cast && (castCanFail(operand) || isBoxedNumericCast(operand))) operand.type else referencedType(operand)

/**
 * An operand compared by reference. A reference cast that can fail is kept, as Java checks it; a value Kotlin types as
 * a primitive is compared as the box the model has, as an `Any?` - identity of a primitive type is not Kotlin.
 *
 * @param asAny Whether the operand is written as an `Any?`
 */
private fun KotlinWriteContext.renderIdentityOperand(
    objectDef: ObjectDef?,
    methodDef: MethodDef,
    scope: KotlinRenderScope,
    operand: ExpressionDef,
    asAny: Boolean
): CodeBlock {
    if (isNullLiteral(operand)) {
        return renderExpressionWithParentheses(objectDef, methodDef, scope, operand, true, true)
    }
    if (operand is Cast && isBoxedNumericCast(operand)) {
        val converted = addParentheses(renderExpressionCode(objectDef, methodDef, scope, operand))
        return if (asAny) CodeBlock.of(CAST_FORMAT, converted, ANY.copy(nullable = true)) else converted
    }
    if (operand is Cast && castCanFail(operand)) {
        // The null a reference holds passes the cast, as it does in Java
        val cast = CodeBlock.of(CAST_FORMAT, renderCastOperand(objectDef, methodDef, scope, operand.expressionDef),
            asType(operand.type, objectDef, methodDef).copy(nullable = true))
        return if (asAny) CodeBlock.of(CAST_FORMAT, cast, ANY.copy(nullable = true)) else cast
    }
    if (!asAny) {
        return renderExpressionWithParentheses(objectDef, methodDef, scope, operand, true, true)
    }
    return renderAsAny(objectDef, methodDef, scope, operand)
}

/** An operand compared by reference as an `Any?`, the box of a primitive. */
private fun KotlinWriteContext.renderAsAny(
    objectDef: ObjectDef?,
    methodDef: MethodDef,
    scope: KotlinRenderScope,
    operand: ExpressionDef
): CodeBlock {
    // The cast that boxes a primitive is the one to Any
    val boxed = if (operand is Cast && operand.expressionDef.type().isPrimitive || operand is Cast && !operand.type.isPrimitive) {
        collapseNestedCasts(operand, TypeDef.OBJECT)
    } else {
        operand
    }
    return renderWrittenAsAny(objectDef, methodDef, scope, boxed)
}

/** An operand as it is written, with its casts, as an `Any?`. */
private fun KotlinWriteContext.renderWrittenAsAny(
    objectDef: ObjectDef?,
    methodDef: MethodDef,
    scope: KotlinRenderScope,
    operand: ExpressionDef
): CodeBlock = writtenAsAny(operand, renderExpressionCode(objectDef, methodDef, scope, operand, acceptsNull = true))

private fun writtenAsAny(operand: ExpressionDef, rendered: CodeBlock): CodeBlock = CodeBlock.of(CAST_FORMAT,
    if (requiresCastOperandParentheses(unwrapCasts(operand)) || operand is Cast) addParentheses(rendered) else rendered, ANY.copy(nullable = true))

/** The operand of a cast, read as it is: a `null` it holds is the cast's. */
private fun KotlinWriteContext.renderCastOperand(
    objectDef: ObjectDef?,
    methodDef: MethodDef,
    scope: KotlinRenderScope,
    operand: ExpressionDef
): CodeBlock {
    val rendered = renderExpressionCode(objectDef, methodDef, scope, operand, true, acceptsNull = true)
    return if (requiresCastOperandParentheses(unwrapCasts(operand))) addParentheses(rendered) else rendered
}

private fun KotlinWriteContext.renderConcatenationOperand(
    objectDef: ObjectDef?,
    methodDef: MethodDef,
    scope: KotlinRenderScope,
    operand: ExpressionDef,
    rightOperand: Boolean = true
): CodeBlock {
    // Concatenated, `null` is the text "null"
    val rendered = renderExpressionCode(objectDef, methodDef, scope, operand, acceptsNull = true)
    val unwrapped = unwrapCasts(operand)
    if (operand !is Cast && (unwrapped is IfElse || unwrapped is Switch || unwrapped is ConditionExpressionDef
            || unwrapped is MathBinaryOperation || rightOperand && unwrapped is StringConcatenation)
        || operand is Cast && rightOperand && unwrapped is StringConcatenation) {
        return addParentheses(rendered)
    }
    return rendered
}

private fun KotlinWriteContext.renderAndConditionOperand(
    objectDef: ObjectDef?,
    methodDef: MethodDef,
    scope: KotlinRenderScope,
    expressionDef: ConditionExpressionDef
): CodeBlock {
    val rendered = renderExpressionCode(objectDef, methodDef, scope, expressionDef)
    if (isOrCondition(expressionDef)) {
        return addParentheses(rendered)
    }
    return rendered
}

private fun isOrCondition(expressionDef: ConditionExpressionDef): Boolean {
    if (expressionDef is Or) {
        return true
    }
    if (expressionDef is IsTrue) {
        val expression = unwrapCasts(expressionDef.expression)
        return expression is ConditionExpressionDef && isOrCondition(expression)
    }
    return false
}

private fun KotlinWriteContext.renderMathOperand(
    objectDef: ObjectDef?,
    methodDef: MethodDef,
    scope: KotlinRenderScope,
    parent: MathBinaryOperation,
    operand: ExpressionDef,
    rightOperand: Boolean
): CodeBlock {
    if (operand is MathBinaryOperation) {
        val rendered = renderExpressionCode(objectDef, methodDef, scope, operand)
        if (requiresMathParentheses(parent, operand, rightOperand)) {
            return addParentheses(rendered)
        }
        return rendered
    }
    return renderExpressionWithParentheses(objectDef, methodDef, scope, operand)
}

private fun KotlinWriteContext.renderExpressionWithParentheses(
    objectDef: ObjectDef?,
    methodDef: MethodDef,
    scope: KotlinRenderScope,
    expressionDef: ExpressionDef,
    isRef: Boolean = false,
    acceptsNull: Boolean = false
): CodeBlock {
    val rendered = renderExpressionCode(objectDef, methodDef, scope, expressionDef, isRef, acceptsNull)
    if (!requiresParentheses(expressionDef)) {
        return rendered
    }
    return addParentheses(rendered)
}

private fun KotlinWriteContext.renderCondition(
    objectDef: @Nullable ObjectDef?,
    methodDef: MethodDef,
    scope: KotlinRenderScope,
    expressionDef: ExpressionDef
): CodeBlock {
    val needsParentheses = expressionDef is And
    val rendered = renderExpressionCode(objectDef, methodDef, scope, expressionDef)
    if (needsParentheses) {
        return addParentheses(rendered)
    }
    return rendered
}

internal fun KotlinWriteContext.renderVariable(
    objectDef: ObjectDef?,
    methodDef: MethodDef?,
    scope: KotlinRenderScope,
    variableDef: VariableDef,
    raw: Boolean = false
): CodeBlock {
    val rendered = renderVariableName(objectDef, methodDef, scope, variableDef, raw)
    val ofJava = if (variableDef is VariableDef.MethodParameter) scope.readsParameters && namesComparableOfJava(variableDef.type)
        && scope.parameterOwner(variableDef.name)?.isConstructor == true
        else fieldTypeOfJava(objectDef, methodDef, variableDef) != null
    return if (ofJava) CodeBlock.of(CAST_FORMAT, rendered, asType(if (raw) variableDef.type().makeNullable() else variableDef.type(), objectDef, methodDef)) else rendered
}

/** The type of a field, where that has Java's `Comparable`. */
internal fun KotlinWriteContext.fieldTypeOfJava(objectDef: ObjectDef?, methodDef: MethodDef?, variable: VariableDef): TypeName? = when (variable) {
    is VariableDef.Field -> typeOfJava(ownerOf(objectDef, variable.declaringType), objectDef, methodDef, SignaturePart(variable.name, null, null, variable.type))
    is VariableDef.StaticField -> typeOfJava(variable.ownerType, objectDef, methodDef, SignaturePart(variable.name, null, null, variable.type))
    else -> null
}

/** A variable as it is declared, which is assigned. */
internal fun KotlinWriteContext.renderVariableName(
    objectDef: ObjectDef?,
    methodDef: MethodDef?,
    scope: KotlinRenderScope,
    variableDef: VariableDef,
    raw: Boolean
): CodeBlock {
    if (!raw && (variableDef is VariableDef.Field || variableDef is VariableDef.StaticField)) {
        renderNullifiedField(objectDef, methodDef, scope, variableDef)?.let { return it }
    }
    if (variableDef is VariableDef.ExceptionVar) {
        val name = scope.resolveRename(EXCEPTION_NAME)
        checkNotNull(name) { "The exception variable is only available in a catch block" }
        return CodeBlock.of("%L", name)
    }
    if (variableDef is VariableDef.MethodParameter) {
        return renderMethodParameter(methodDef, scope, variableDef, raw)
    }
    if (variableDef is VariableDef.Field) {
        return renderField(objectDef, methodDef, scope, variableDef, raw)
    }
    if (variableDef is VariableDef.StaticField) {
        return renderStaticField(objectDef, variableDef)
    }
    if (variableDef is VariableDef.This) {
        checkNotNull(objectDef) { "Accessing 'this' is not available" }
        return CodeBlock.of("this")
    }
    if (variableDef is VariableDef.Local) {
        // A local declared nullable where the model's type is not: asserted where Kotlin needs a value
        return CodeBlock.of(if (!raw && scope.isNullableLocal(variableDef.name) == true) "%N!!" else "%N", scope.resolveLocal(variableDef.name))
    }
    if (variableDef is VariableDef.Super) {
        return renderSuper(objectDef, variableDef)
    }
    throw IllegalStateException("Unrecognized variable: $variableDef")
}

/**
 * A property holding `null` until it is assigned, which the model reads as not null, asserted: `null` for another
 * field. The definition declaring the field tells whether it holds `null`, whichever is written first.
 */
private fun KotlinWriteContext.renderNullifiedField(
    objectDef: ObjectDef?,
    methodDef: MethodDef?,
    scope: KotlinRenderScope,
    variableDef: VariableDef
): CodeBlock? {
    val owner = when (variableDef) {
        is VariableDef.Field -> if (variableDef.declaringType == TypeDef.THIS) objectDef
            else generationScope.definitionOf(TypeHierarchy.unwrap(variableDef.declaringType) as? ClassTypeDef, objectDef)
        is VariableDef.StaticField -> generationScope.definitionOf(variableDef.ownerType, objectDef)
        else -> null
    }
    val name = if (variableDef is VariableDef.Field) variableDef.name else (variableDef as VariableDef.StaticField).name
    if (owner != null && name in nullifiedFields(owner)) {
        return CodeBlock.of("%L!!", renderVariableName(objectDef, methodDef, scope, variableDef, true))
    }
    return null
}

private fun KotlinWriteContext.renderMethodParameter(
    methodDef: MethodDef?,
    scope: KotlinRenderScope,
    variableDef: VariableDef.MethodParameter,
    raw: Boolean
): CodeBlock {
    checkNotNull(methodDef) { "Accessing method parameters is not available" }
    // The parameter can belong to an enclosing method - a lambda body can capture one
    val name = scope.resolveParameter(variableDef.name)
    checkNotNull(name) {
        "Method: " + methodDef.name + " doesn't have parameter: " + variableDef.name
    }
    // A wrapper parameter is nullable, as the one of the JVM: asserted where Kotlin needs a value
    return CodeBlock.of(if (!raw && isBoxedParameter(methodDef, variableDef.name, scope)) "%N!!" else "%N", name)
}

private fun KotlinWriteContext.renderField(
    objectDef: ObjectDef?,
    methodDef: MethodDef?,
    scope: KotlinRenderScope,
    variableDef: VariableDef.Field,
    raw: Boolean
): CodeBlock {
    // Only a field declared by the type being written can be checked against its definition - which a
    // static method is rendered without
    if (objectDef != null && (variableDef.declaringType as? ClassTypeDef)?.name == objectDef.asTypeDef().name) {
        checkFieldExists(objectDef, variableDef)
    }
    checkNotNull(methodDef) { "Accessing field is not available" }
    val declaring = variableDef.declaringType
    val instance = if (variableDef.instance.type() != declaring && variableDef.instance !is VariableDef.This
        && variableDef.instance !is VariableDef.Super && declaring is ClassTypeDef
        && declaring != TypeDef.THIS && declaring != TypeDef.SUPER) {
        variableDef.instance.cast(declaring)
    } else {
        variableDef.instance
    }
    val builder = renderReceiver(objectDef, methodDef, scope, instance).toBuilder()
    if (variableDef.instance.type().isNullable && !resultsInNull(instance)) {
        builder.add("!!")
    }
    builder.add(".%N", variableDef.name)
    if (!raw && holdsNullUntilAssigned(objectDef, variableDef, declaring)) {
        // A field of a type generated elsewhere, known by name only, holds null until it is assigned where no
        // constructor assigns it
        builder.add("!!")
    }
    return builder.build()
}

private fun checkFieldExists(objectDef: ObjectDef, variableDef: VariableDef.Field) {
    if (objectDef is ClassDef) {
        objectDef.getField(variableDef.name) // Check if exists
    } else if (objectDef is EnumDef) {
        objectDef.getField(variableDef.name) // Check if exists
    } else {
        throw IllegalStateException("Field access not supported on the object definition: $objectDef")
    }
}

/** Whether a field of an object is of a type generated elsewhere, known by name only, and not nullable. */
private fun KotlinWriteContext.holdsNullUntilAssigned(objectDef: ObjectDef?, variableDef: VariableDef.Field, declaring: TypeDef): Boolean {
    val declaringClass = (TypeHierarchy.unwrap(declaring) as? ClassTypeDef)?.takeIf { it != TypeDef.THIS && it != TypeDef.SUPER }
    return variableDef.instance !is VariableDef.This && variableDef.instance !is VariableDef.Super && declaringClass != null
        && variableDef.type.isPrimitive.not() && !variableDef.type.isNullable
        && generationScope.definitionOf(declaringClass, objectDef) == null && loadedClass(declaringClass, generationScope.typeLookup()) == null
}

private fun KotlinWriteContext.renderStaticField(objectDef: ObjectDef?, variableDef: VariableDef.StaticField): CodeBlock {
    val owner = variableDef.ownerType
    return CodeBlock.of(
        "%T.%N",
        // A static field of a Java type Kotlin maps, `Boolean.TRUE`, is one of the Java type
        if (owner is ClassTypeDef.Parameterized || owner.isInner || TypeHierarchy.enclosingOf(owner) != null) asType(owner, objectDef)
        else asStaticOwnerName(owner),
        variableDef.name
    )
}

private fun KotlinWriteContext.renderSuper(objectDef: ObjectDef?, variableDef: VariableDef.Super): CodeBlock {
    checkNotNull(objectDef) { "Accessing 'super' is not available" }
    // The bytecode model names Object to pick the invokespecial owner, but Any is never an
    // immediate supertype that `super<Any>` could name
    if (variableDef.type() !== TypeDef.SUPER && variableDef.type != TypeDef.OBJECT) {
        return CodeBlock.of("super<%T>", asSamType(variableDef.type, objectDef, null))
    }
    return CodeBlock.of("super");
}

/** Declares a parameter of a lambda that a reference is written as, with a name that nothing has where it is written. */
private fun argumentName(index: Int, lambdaScope: KotlinRenderScope): String =
    generateSequence(0) { it + 1 }.map { "arg$index" + if (it == 0) "" else "_$it" }
        .first { !lambdaScope.isTaken(it) }
        .also { lambdaScope.declare(it) }

/** The type an argument of a narrowed method is cast to. One the model declares nullable is written nullable, as the method is, and takes `null`. */
private fun KotlinWriteContext.adaptedType(reference: MethodReferenceExpression, index: Int, type: TypeDef, objectDef: ObjectDef?, methodDef: MethodDef): TypeName {
    val nullable = reference.method().parameters.getOrNull(index)?.type?.isNullable == true
    return asType(if (nullable) type.makeNullable() else type, objectDef, methodDef)
}

/** The constructor, the method of the local that holds the receiver, or the static method that a reference names. */
private fun KotlinWriteContext.calledByReference(reference: MethodReferenceExpression, receiver: String?): CodeBlock = when {
    reference.isConstructor -> CodeBlock.of("%T", asClassName(reference.owner()))
    receiver != null -> CodeBlock.of("%N.%N", receiver, reference.method().name)
    else -> CodeBlock.of("%T.%N", asStaticOwnerName(reference.owner()), reference.method().name)
}

/**
 * A reference to a generated method that override resolution narrowed, or that has Java's `Comparable` where the
 * interface has Kotlin's or the other way round, as a lambda converting its arguments and result. A receiver other
 * than `this` or a parameter, which the model never assigns, is read once where the reference is created, as the
 * reference would.
 */
private fun KotlinWriteContext.renderAdaptedReference(
    objectDef: ObjectDef?,
    methodDef: MethodDef,
    scope: KotlinRenderScope,
    reference: MethodReferenceExpression,
    instance: ExpressionDef?
): CodeBlock? {
    val owner = if (instance != null) ownerOf(objectDef, instance.type()) else reference.owner()
    val adaptation = if (instance != null) OverrideResolver.adaptReference(owner, objectDef, methodDef, reference, generationScope, true) else null
    val comparables = reference.method().parameters.indices.map { convertedComparable(owner, objectDef, methodDef, reference, it) }
    val comparableResult = convertedComparable(owner, objectDef, methodDef, reference, null)
    if (adaptation == null && (comparables + comparableResult).all { it == null }) {
        return null
    }
    val argumentTypes = adaptation?.argumentTypes() ?: List(comparables.size) { null }
    val lambdaScope = scope.nested(null)
    // A parameter is read as the reference would - unless it is nullable, which is checked where the reference
    // is created
    val nullableReceiver = instance != null && isNullableReceiver(instance)
    val captured = instance != null && instance !is VariableDef.This && instance !is VariableDef.Super
        && (instance !is VariableDef.MethodParameter || nullableReceiver)
    val receiver = if (captured) lambdaScope.allocate("target").also { lambdaScope.declare(it) } else null
    val names = argumentTypes.indices.map { argumentName(it, lambdaScope) }
    val arguments = argumentTypes.mapIndexed { index, type ->
        val name = CodeBlock.of("%N", names[index])
        val cast = comparables.getOrNull(index) ?: type?.let { adaptedType(reference, index, it, objectDef, methodDef) }
        cast?.let { CodeBlock.of(AS_FORMAT, name, it) } ?: name
    }
    val called = if (instance != null && receiver == null) CodeBlock.of("%L.%N", renderExpressionCode(objectDef, methodDef, scope, instance), reference.method().name)
        else calledByReference(reference, receiver)
    val call = CodeBlock.of("%L(%L)", called, arguments.joinToCode(", "))
    val result = comparableResult ?: adaptation?.resultType()?.let { asType(it, objectDef, methodDef) }
    val lambda = CodeBlock.of(
        "%T { %L -> %L }", asSamType(reference.type(), objectDef, null), names.joinToString(", "), result?.let { CodeBlock.of(CAST_FORMAT, call, it) } ?: call
    )
    if (receiver == null) {
        return lambda
    }
    return CodeBlock.of(
        if (nullableReceiver) "%L!!.let { %N -> %L }" else "%L.let { %N -> %L }",
        renderExpressionWithParentheses(objectDef, methodDef, scope, instance!!, true),
        receiver,
        lambda
    )
}
