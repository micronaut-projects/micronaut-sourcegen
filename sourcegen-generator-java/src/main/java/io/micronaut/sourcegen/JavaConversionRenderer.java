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
package io.micronaut.sourcegen;

import io.micronaut.core.annotation.Internal;
import io.micronaut.sourcegen.model.TypeOperations;
import static io.micronaut.sourcegen.JavaTypes.ownerOf;
import static io.micronaut.sourcegen.JavaCasts.isNullLiteral;
import static io.micronaut.sourcegen.JavaConversionRules.isNumeric;
import static io.micronaut.sourcegen.JavaPrecedence.requiresReceiverParentheses;
import static io.micronaut.sourcegen.generator.OverloadRules.hasApplicableOverload;
import static io.micronaut.sourcegen.generator.OverloadRules.pinsOverload;
import static io.micronaut.sourcegen.generator.OverloadRules.receiverBound;
import org.jspecify.annotations.Nullable;
import io.micronaut.sourcegen.generator.GenerationScope;
import io.micronaut.sourcegen.generator.InvokedSignature;
import io.micronaut.sourcegen.generator.OverloadRules;
import io.micronaut.sourcegen.generator.OverrideResolver;
import io.micronaut.sourcegen.javapoet.AnnotationSpec;
import io.micronaut.sourcegen.javapoet.ArrayTypeName;
import io.micronaut.sourcegen.javapoet.CodeBlock;
import io.micronaut.sourcegen.javapoet.MethodSpec;
import io.micronaut.sourcegen.javapoet.TypeName;
import io.micronaut.sourcegen.javapoet.TypeSpec;
import io.micronaut.sourcegen.javapoet.TypeVariableName;
import io.micronaut.sourcegen.model.ClassTypeDef;
import io.micronaut.sourcegen.model.ExpressionDef;
import io.micronaut.sourcegen.model.ExpressionDef.Lambda;
import io.micronaut.sourcegen.model.MethodReferenceExpression;
import io.micronaut.sourcegen.model.MethodDef;
import io.micronaut.sourcegen.model.ObjectDef;
import io.micronaut.sourcegen.model.ParameterDef;
import io.micronaut.sourcegen.model.StatementDef;
import io.micronaut.sourcegen.model.TypeDef;
import io.micronaut.sourcegen.model.TypeHierarchy;
import io.micronaut.sourcegen.model.VariableDef;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * The conversions of the Java source generator that are written as more than a cast: a method reference as a lambda
 * that converts its arguments, an array of an intersection through a generic helper, a reference unboxed through
 * {@link Number}, and the operands of a concatenation.
 *
 * @since 2.3
 */
@Internal
final class JavaConversionRenderer {

    private static final String CAST = "($T) $L";
    private static final String CAST_PREFIX = "($T) ";

    private final JavaExpressionRenderer expressions;
    private final JavaTypeRenderer types;
    private final JavaConversionRules conversionRules;
    private final JavaPoetNames names;
    private final GenerationScope generationScope;

    JavaConversionRenderer(JavaExpressionRenderer expressions) {
        this.expressions = expressions;
        this.types = expressions.types();
        this.conversionRules = expressions.context().conversions();
        this.names = expressions.context().names();
        this.generationScope = expressions.context().scope();
    }

    /**
     * The conversions of a reference: those override resolution or the bound receiver need, or none for a reference
     * written as a lambda only to rethrow what the method declares.
     */
    private OverrideResolver.@Nullable ReferenceAdaptation adaptationOf(@Nullable ObjectDef objectDef,
                                                                        @Nullable MethodDef methodDef,
                                                                        MethodReferenceExpression reference,
                                                                        @Nullable ExpressionDef instance,
                                                                        boolean rethrows) {
        OverrideResolver.ReferenceAdaptation adaptation = instance == null ? null : OverrideResolver.adaptReference(
            ownerOf(objectDef, instance.type()), objectDef, methodDef, reference, generationScope, false);
        if (adaptation == null) {
            adaptation = boundReference(objectDef, reference, instance);
        }
        if (adaptation == null && rethrows) {
            adaptation = unconvertedReference(reference, instance);
        }
        return adaptation;
    }

    /**
     * A reference as a lambda converting its arguments and result, where the reference would name another method
     * than the model, or return what the functional interface does not: to a generated method that override
     * resolution narrowed, to a less specific overload, to a static method an instance method of the name makes
     * ambiguous, and to a method whose result the metafactory casts. A receiver other than `this` or a parameter,
     * which the model never assigns, is read once and checked for `null` where the reference is created, as the
     * reference would.
     *
     * @param instance The receiver of a bound reference, or {@code null} for a static or a constructor reference
     */
    @Nullable
    CodeBlock renderAdaptedReference(@Nullable ObjectDef objectDef,
                                     @Nullable MethodDef methodDef,
                                     RenderScope scope,
                                     MethodReferenceExpression reference,
                                     @Nullable ExpressionDef instance) {
        boolean rethrows = !expressions.context().exceptions().undeclaredByReference(reference, objectDef).isEmpty();
        OverrideResolver.ReferenceAdaptation adaptation = adaptationOf(objectDef, methodDef, reference, instance, rethrows);
        if (adaptation == null) {
            return null;
        }
        RenderScope lambdaScope = scope.nested(null);
        // A receiver other than `this` is checked for `null` where the reference is created, as the reference would
        boolean captured = instance != null && !(instance instanceof VariableDef.This || instance instanceof VariableDef.Super);
        String receiver = captured ? lambdaScope.declareFresh("target") : "";
        List<CodeBlock> parameters = new ArrayList<>();
        List<CodeBlock> arguments = new ArrayList<>();
        addAdaptedArguments(objectDef, methodDef, lambdaScope, adaptation, parameters, arguments);
        CodeBlock call = renderAdaptedCall(objectDef, methodDef, scope, reference, instance, captured ? receiver : null, arguments);
        if (adaptation.resultBound() != null) {
            // Only an unchecked conversion through the bound's raw type turns the result into the variable
            call = CodeBlock.of(CAST, types.asType(adaptation.resultBound(), objectDef, methodDef), call);
        }
        if (adaptation.resultType() != null) {
            call = CodeBlock.of(CAST, types.asType(adaptation.resultType(), objectDef, methodDef), call);
        }
        CodeBlock lambda = rethrows ? rethrowingLambda(lambdaScope, reference, parameters, call)
            : CodeBlock.of("($L) -> $L", CodeBlock.join(parameters, ", "), call);
        if (instance == null || !captured) {
            return lambda;
        }
        TypeName functional = types.asType(reference.type(), objectDef, methodDef);
        CodeBlock read = CodeBlock.of("$T.of($L).<$T>map($L -> $L).get()", Optional.class,
            isNullLiteral(instance) ? CodeBlock.of("($T) null", types.asType(instance.type(), objectDef, methodDef))
                : expressions.renderExpression(objectDef, methodDef, scope, instance), functional, receiver, lambda);
        // A lambda returning a raw type makes `map` an unchecked invocation, whose result is erased
        return adaptation.resultType() != null && names.isRawGeneric(adaptation.resultType())
            ? CodeBlock.of(CAST, functional, read) : read;
    }

    /**
     * The adaptation of a reference that converts nothing, or {@code null} where the reference is unbound: its
     * receiver is the first argument of the functional method.
     */
    private static OverrideResolver.@Nullable ReferenceAdaptation unconvertedReference(MethodReferenceExpression reference,
                                                                                      @Nullable ExpressionDef instance) {
        if (instance == null && !reference.isStatic() && !reference.isConstructor()) {
            return null;
        }
        int count = reference.method().getParameters().size();
        List<@Nullable TypeDef> argumentTypes = new ArrayList<>();
        List<List<TypeDef>> conversions = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            argumentTypes.add(null);
            conversions.add(List.of());
        }
        return new OverrideResolver.ReferenceAdaptation(argumentTypes, conversions, null, null);
    }

    /**
     * A lambda calling the referenced method, which rethrows what it throws unchecked: the method declares a checked
     * exception the functional method does not, which the bytecode does not check.
     */
    private CodeBlock rethrowingLambda(RenderScope lambdaScope, MethodReferenceExpression reference,
                                       List<CodeBlock> parameters, CodeBlock call) {
        String throwable = lambdaScope.declareFresh("throwable");
        boolean returns = !TypeDef.VOID.equals(reference.type().getLambda().getImplementation().getReturnType());
        return CodeBlock.builder()
            .add("($L) -> {\n", CodeBlock.join(parameters, ", ")).indent()
            .add("try {\n").indent()
            // No statement markers: the lambda is written in a statement of its own, which JavaPoet does not nest
            .add(returns ? "return $L;\n" : "$L;\n", call)
            .unindent().add("} catch ($T $L) {\n", Throwable.class, throwable).indent()
            .add("throw $L;\n", expressions.statementRenderer().sneakyThrow(CodeBlock.of("$L", throwable)))
            .unindent().add("}\n")
            .unindent().add("}")
            .build();
    }

    private void addAdaptedArguments(@Nullable ObjectDef objectDef,
                                     @Nullable MethodDef methodDef,
                                     RenderScope lambdaScope,
                                     OverrideResolver.ReferenceAdaptation adaptation,
                                     List<CodeBlock> parameters,
                                     List<CodeBlock> arguments) {
        for (int i = 0; i < adaptation.argumentTypes().size(); i++) {
            String name = lambdaScope.declareFresh("arg");
            parameters.add(CodeBlock.of("$L", name));
            TypeDef type = adaptation.argumentTypes().get(i);
            CodeBlock.Builder argument = CodeBlock.builder();
            if (type != null) {
                argument.add(CAST_PREFIX, types.asType(type, objectDef, methodDef));
                adaptation.argumentConversions().get(i).forEach(conversion -> argument.add(CAST_PREFIX, types.asType(conversion, objectDef)));
            }
            arguments.add(argument.add("$L", name).build());
        }
    }

    /**
     * @param receiver The name of the captured receiver, or {@code null} where the instance is written as is
     */
    private CodeBlock renderAdaptedCall(@Nullable ObjectDef objectDef,
                                        @Nullable MethodDef methodDef,
                                        RenderScope scope,
                                        MethodReferenceExpression reference,
                                        @Nullable ExpressionDef instance,
                                        @Nullable String receiver,
                                        List<CodeBlock> arguments) {
        if (instance == null) {
            ClassTypeDef owner = reference.owner();
            return reference.isConstructor()
                ? CodeBlock.of("new $L($L)", expressions.renderInstantiated(owner, objectDef, methodDef), CodeBlock.join(arguments, ", "))
                // A static member is named by the raw type
                : CodeBlock.of("$T.$L($L)", types.asType(TypeOperations.rawClass(owner), objectDef, methodDef),
                reference.method().getName(), CodeBlock.join(arguments, ", "));
        }
        return CodeBlock.of("$L.$L($L)", receiver != null ? receiver
            : expressions.renderExpression(objectDef, methodDef, scope, instance), reference.method().getName(),
            CodeBlock.join(arguments, ", "));
    }

    /**
     * The casts a reference is written with, as a lambda, so that it names the method of the model: where the owner
     * declares another overload the functional interface would select, where the receiver binds a parameter -
     * {@code apply} of a {@code Function<String, String>} takes no {@code Object} - and where the result is not of
     * the type the functional interface returns, which the metafactory casts it to.
     */
    private OverrideResolver.@Nullable ReferenceAdaptation boundReference(@Nullable ObjectDef objectDef,
                                                                          MethodReferenceExpression reference,
                                                                          @Nullable ExpressionDef instance) {
        MethodDef method = reference.method();
        ClassTypeDef owner = instance == null ? reference.owner() : ownerOf(objectDef, instance.type());
        List<TypeDef> parameterTypes = method.getParameters().stream().map(ParameterDef::getType).toList();
        List<TypeDef> passed;
        try {
            passed = reference.type().getLambda().getImplementation().getParameters().stream().map(ParameterDef::getType).toList();
        } catch (RuntimeException e) {
            // A functional interface known only by name has no members to read
            return null;
        }
        if (passed.size() != parameterTypes.size()
            || !reference.type().getLambda().getImplementation().getTypeVariables().isEmpty()) {
            return null;
        }
        boolean overloaded = hasApplicableOverload(owner, generationScope.definitionOf(owner, objectDef), method.getName(),
            parameterTypes, new ArrayList<>(passed), generationScope);
        InvokedSignature signature = conversionRules.declaredSignature(owner, method.getName(), parameterTypes);
        Map<String, TypeDef> receiverArguments = boundReceiverArguments(objectDef, owner, method);
        List<@Nullable TypeDef> argumentTypes = new ArrayList<>();
        List<List<TypeDef>> conversions = new ArrayList<>();
        boolean converted = false;
        for (int i = 0; i < parameterTypes.size(); i++) {
            TypeDef bound = receiverBound(parameterTypes.get(i), declaredParameter(signature, parameterTypes.size(), i),
                method.getTypeVariables(), receiverArguments);
            boolean cast = isArgumentCast(overloaded, bound, parameterTypes.get(i), passed.get(i), method);
            argumentTypes.add(cast ? rawIfParameterized(bound) : null);
            conversions.add(List.of());
            converted |= cast;
        }
        TypeDef expected = reference.type().getLambda().getImplementation().getReturnType();
        TypeDef returned = reference.isConstructor() ? null : returnedType(owner, objectDef, method, receiverArguments);
        TypeDef resultType = returned != null && !TypeDef.VOID.equals(expected) && !TypeDef.VOID.equals(returned)
            && conversionRules.requiresImplicitInvocationCast(expected, returned) ? expected : null;
        // `Integer::toString` names `toString(int)` and `toString()` of a `Function<Integer, String>`
        boolean ambiguous = reference.isStatic() && owner != null && JavaSignatures.hasInstanceMethodForReference(owner, method);
        return converted || resultType != null || ambiguous
            ? new OverrideResolver.ReferenceAdaptation(argumentTypes, conversions, resultType, null) : null;
    }

    /**
     * The declared type of a parameter of the invoked signature, where the signature has as many parameters.
     */
    private static @Nullable TypeDef declaredParameter(@Nullable InvokedSignature signature, int count, int index) {
        return signature != null && signature.parameterTypes().size() == count ? signature.parameterTypes().get(index) : null;
    }

    private Map<String, TypeDef> boundReceiverArguments(@Nullable ObjectDef objectDef, @Nullable ClassTypeDef owner, MethodDef method) {
        Map<String, TypeDef> receiverArguments = new HashMap<>(OverrideResolver.receiverArguments(owner, objectDef, method, generationScope));
        if (receiverArguments.isEmpty() && owner != null && !(owner instanceof ClassTypeDef.Parameterized)
            && generationScope.definitionOf(owner, objectDef) == null) {
            // A raw receiver of a compiled class erases the variables of the class
            receiverArguments.putAll(OverloadRules.erasedClassVariables(owner));
        }
        return receiverArguments;
    }

    private boolean isArgumentCast(boolean overloaded, TypeDef bound, TypeDef parameterType, TypeDef passed, MethodDef method) {
        return overloaded && pinsOverload(bound, passed, method.getTypeVariables())
            || !bound.equals(parameterType) && conversionRules.requiresImplicitInvocationCast(bound, passed);
    }

    private static TypeDef rawIfParameterized(TypeDef type) {
        return type instanceof ClassTypeDef.Parameterized parameterized ? parameterized.rawType() : type;
    }

    /**
     * The type the source sees a referenced method return: the one it declares, of the receiver's type arguments,
     * or {@code null} where it names a variable of the method, which the reference infers.
     */
    @Nullable
    private TypeDef returnedType(@Nullable ClassTypeDef owner,
                                 @Nullable ObjectDef objectDef,
                                 MethodDef method,
                                 Map<String, TypeDef> receiverArguments) {
        TypeDef declared;
        if (generationScope.definitionOf(owner, objectDef) != null) {
            declared = method.getReturnType();
        } else if (JavaSignatures.executable(owner, method) instanceof java.lang.reflect.Method compiled) {
            declared = TypeHierarchy.typeDefOf(compiled.getGenericReturnType());
        } else {
            return null;
        }
        TypeDef returned = TypeHierarchy.substituted(declared, receiverArguments);
        return TypeHierarchy.containsVariableOtherThan(returned, Set.of()) ? null : returned;
    }

    /**
     * Whether a lambda of a raw type is cast to it where it is passed: the parameter of the invoked method would type
     * the lambda by the type arguments of the receiver, which the model does not - {@code Function<? super String, ?
     * extends Integer>} rejects a body returning an {@code Object}, and types a parameter a {@code String} that an
     * overload of the method it is passed to takes instead of the {@code Object} of the model.
     *
     * @param value             The lambda
     * @param declaredType      The type the invoked method declares the parameter with
     * @param receiverArguments The type arguments the receiver binds the variables of its class with
     * @param objectDef         The definition being written
     * @return true if the lambda is cast to its raw type
     */
    boolean typedByModel(ExpressionDef value, TypeDef declaredType, Map<String, TypeDef> receiverArguments,
                                @Nullable ObjectDef objectDef) {
        if (!(value instanceof Lambda lambda) || !names.isRawGeneric(lambda.type())
            || !(TypeHierarchy.substituted(declaredType, receiverArguments) instanceof ClassTypeDef.Parameterized declared)) {
            return false;
        }
        Class<?> functional = JavaTypes.loaded(lambda.type(), generationScope.typeLookup());
        if (functional == null) {
            return false;
        }
        java.lang.reflect.Method method = functionalMethod(functional);
        if (method == null || !declared.rawType().getName().equals(functional.getName())
            || functional.getTypeParameters().length != declared.typeArguments().size()) {
            return false;
        }
        Map<String, TypeDef> arguments = new HashMap<>();
        for (int i = 0; i < functional.getTypeParameters().length; i++) {
            arguments.put(functional.getTypeParameters()[i].getName(), declared.typeArguments().get(i));
        }
        MethodDef implementation = lambda.implementation();
        if (returnsOtherThanTarget(method, arguments, implementation, objectDef)) {
            return true;
        }
        // A parameter the target types otherwise, passed where another overload takes it so
        Map<String, TypeDef> parameters = retypedParameters(method, arguments, implementation);
        if (parameters.isEmpty()) {
            return false;
        }
        boolean[] overloaded = {false};
        JavaLambdaRules.forEachExpression(implementation.getStatements(), expression -> {
            if (!overloaded[0]) {
                overloaded[0] = passesToAnotherOverload(expression, parameters, implementation, objectDef);
            }
        });
        return overloaded[0];
    }

    private boolean returnsOtherThanTarget(java.lang.reflect.Method method, Map<String, TypeDef> arguments,
                                           MethodDef implementation, @Nullable ObjectDef objectDef) {
        TypeDef result = targetType(method.getGenericReturnType(), arguments, false);
        if (result == null || TypeDef.VOID.equals(result)) {
            return false;
        }
        List<ExpressionDef> returned = new ArrayList<>();
        implementation.getStatements().forEach(statement -> returnedValues(statement, returned));
        return returned.stream().anyMatch(expression -> !JavaCasts.isNullLiteral(expression)
            && conversionRules.requiresImplicitInvocationCast(result, conversionRules.convertedTypeOf(expression, implementation, objectDef)));
    }

    private static Map<String, TypeDef> retypedParameters(java.lang.reflect.Method method, Map<String, TypeDef> arguments,
                                                          MethodDef implementation) {
        Map<String, TypeDef> parameters = new HashMap<>();
        java.lang.reflect.Type[] genericParameters = method.getGenericParameterTypes();
        for (int i = 0; i < genericParameters.length && i < implementation.getParameters().size(); i++) {
            TypeDef target = targetType(genericParameters[i], arguments, true);
            ParameterDef parameter = implementation.getParameters().get(i);
            if (target != null && !target.equals(parameter.getType())) {
                parameters.put(parameter.getName(), target);
            }
        }
        return parameters;
    }

    private boolean passesToAnotherOverload(ExpressionDef expression, Map<String, TypeDef> parameters,
                                                   MethodDef implementation, @Nullable ObjectDef objectDef) {
        ClassTypeDef owner;
        MethodDef method;
        List<? extends ExpressionDef> values;
        switch (expression) {
            case ExpressionDef.InvokeInstanceMethod invocation when !invocation.method().isConstructor() -> {
                owner = ownerOf(objectDef, invocation.instance().type());
                method = invocation.method();
                values = invocation.values();
            }
            case ExpressionDef.InvokeStaticMethod invocation -> {
                owner = invocation.classDef();
                method = invocation.method();
                values = invocation.values();
            }
            default -> {
                return false;
            }
        }
        boolean passed = false;
        List<@Nullable TypeDef> sourceTypes = new ArrayList<>();
        for (ExpressionDef value : values) {
            if (value instanceof VariableDef.MethodParameter parameter && parameters.containsKey(parameter.name())) {
                passed = true;
                sourceTypes.add(parameters.get(parameter.name()));
            } else {
                sourceTypes.add(JavaCasts.isNullLiteral(value) || JavaCasts.isFunctional(value) ? null
                    : conversionRules.sourceTypeOf(value, implementation, objectDef));
            }
        }
        return passed && hasApplicableOverload(owner, generationScope.definitionOf(owner, objectDef), method.getName(),
            method.getParameters().stream().map(ParameterDef::getType).toList(), sourceTypes, generationScope);
    }

    private static void returnedValues(@Nullable StatementDef statement, List<ExpressionDef> returned) {
        switch (statement) {
            case StatementDef.Return aReturn when aReturn.expression() != null -> returned.add(aReturn.expression());
            case StatementDef.Multi multi -> multi.statements().forEach(child -> returnedValues(child, returned));
            case StatementDef.If anIf -> returnedValues(anIf.statement(), returned);
            case StatementDef.IfElse ifElse -> {
                returnedValues(ifElse.statement(), returned);
                returnedValues(ifElse.elseStatement(), returned);
            }
            case StatementDef.Switch aSwitch -> {
                aSwitch.cases().values().forEach(aCase -> returnedValues(aCase, returned));
                returnedValues(aSwitch.defaultCase(), returned);
            }
            case StatementDef.While aWhile -> returnedValues(aWhile.statement(), returned);
            case StatementDef.Synchronized aSynchronized -> returnedValues(aSynchronized.statement(), returned);
            case StatementDef.Try aTry -> {
                returnedValues(aTry.statement(), returned);
                aTry.catches().forEach(aCatch -> returnedValues(aCatch.statement(), returned));
                returnedValues(aTry.finallyStatement(), returned);
            }
            case null, default -> {
            }
        }
    }

    /**
     * A type of the functional method as the target types it: a wildcard by its bound, and {@code null} where it
     * names a variable the invocation infers.
     */
    @Nullable
    private static TypeDef targetType(java.lang.reflect.Type type, Map<String, TypeDef> arguments, boolean parameter) {
        TypeDef substituted = TypeHierarchy.unwrap(TypeHierarchy.substituted(TypeHierarchy.typeDefOf(type), arguments));
        if (substituted instanceof TypeDef.Wildcard wildcard) {
            if (!wildcard.lowerBounds().isEmpty()) {
                substituted = parameter ? wildcard.lowerBounds().get(0) : TypeDef.OBJECT;
            } else {
                substituted = wildcard.upperBounds().isEmpty() ? TypeDef.OBJECT : wildcard.upperBounds().get(0);
            }
        }
        return TypeHierarchy.containsVariableOtherThan(substituted, Set.of()) ? null : substituted;
    }

    private static java.lang.reflect.@Nullable Method functionalMethod(Class<?> type) {
        java.lang.reflect.Method found = null;
        for (java.lang.reflect.Method method : type.getMethods()) {
            if (java.lang.reflect.Modifier.isAbstract(method.getModifiers()) && !isObjectMethod(method)) {
                if (found != null) {
                    return null;
                }
                found = method;
            }
        }
        return found;
    }

    private static boolean isObjectMethod(java.lang.reflect.Method method) {
        try {
            Object.class.getMethod(method.getName(), method.getParameterTypes());
            return true;
        } catch (NoSuchMethodException e) {
            return false;
        }
    }

    /**
     * A value converted to an array of a variable of several bounds, by a generic helper of an anonymous class, whose
     * variable the invocation infers as the intersection no array type expresses.
     */
    CodeBlock renderIntersectionArray(@Nullable ObjectDef objectDef,
                                              @Nullable MethodDef methodDef,
                                              RenderScope scope,
                                              ExpressionDef value,
                                              List<TypeDef> bounds,
                                              int dimensions) {
        // Bounds can name a variable of the class or of the method, which the helper's own must not shadow
        TypeName[] boundNames = bounds.stream().map(bound -> types.asType(bound, objectDef, methodDef)).toArray(TypeName[]::new);
        String name = "T";
        for (int i = 1; names.isVariablePartOfTheDefinition(name, objectDef, methodDef, false); i++) {
            name = "T" + i;
        }
        TypeVariableName variable = TypeVariableName.get(name, boundNames);
        TypeName array = variable;
        for (int i = 0; i < dimensions; i++) {
            array = ArrayTypeName.of(array);
        }
        TypeSpec helper = TypeSpec.anonymousClassBuilder("")
            .addMethod(MethodSpec.methodBuilder("cast")
                .addAnnotation(AnnotationSpec.builder(SuppressWarnings.class).addMember("value", "$S", "unchecked").build())
                .addTypeVariable(variable)
                .returns(array)
                .addParameter(Object.class, "value")
                .addStatement("return ($T) value", array)
                .build())
            .build();
        return CodeBlock.of("$L.cast($L)", helper, expressions.renderExpression(objectDef, methodDef, scope, value));
    }

    /**
     * The type another value passed as the same variable of the invoked method has, where that variable bounds itself.
     */
    @Nullable
    TypeDef siblingType(List<TypeDef> parameterTypes,
                                       List<? extends ExpressionDef> values,
                                       int index,
                                       List<TypeDef.TypeVariable> inferred,
                                       @Nullable MethodDef enclosingMethod,
                                       @Nullable ObjectDef objectDef) {
        if (!(TypeHierarchy.unwrap(parameterTypes.get(index)) instanceof TypeDef.TypeVariable variable)) {
            return null;
        }
        TypeDef.TypeVariable declared = inferred.stream().filter(own -> own.name().equals(variable.name())).findFirst().orElse(null);
        if (declared == null || declared.bounds().stream().noneMatch(bound -> TypeHierarchy.containsVariableOtherThan(bound, Set.of())
            && bound instanceof ClassTypeDef.Parameterized parameterized && parameterized.typeArguments().stream()
            .anyMatch(argument -> TypeHierarchy.unwrap(argument) instanceof TypeDef.TypeVariable named && named.name().equals(variable.name())))) {
            return null;
        }
        for (int i = 0; i < values.size(); i++) {
            if (i != index && TypeHierarchy.unwrap(parameterTypes.get(i)) instanceof TypeDef.TypeVariable other
                && other.name().equals(variable.name())) {
                TypeDef type = conversionRules.convertedTypeOf(values.get(i), enclosingMethod, objectDef);
                if (type instanceof ClassTypeDef && !TypeDef.OBJECT.equals(type)) {
                    return type;
                }
            }
        }
        return null;
    }

    /**
     * A numeric conversion the Java cast does not write: a primitive or a numeric or char box converted to the box
     * of another primitive, `Float.valueOf((float) l)`, or a numeric box converted to a char, `(char) i.intValue()`.
     * The value is unboxed with its own wrapper, converted as a primitive and boxed to the target's wrapper, as the
     * bytecode converts it; it throws no ClassCastException, and a null box throws a NullPointerException.
     *
     * @return The conversion, or null where the value is converted otherwise
     */
    @Nullable
    CodeBlock renderNumericConversion(@Nullable ObjectDef objectDef,
                                      @Nullable MethodDef methodDef,
                                      RenderScope scope,
                                      TypeDef target,
                                      ExpressionDef value) {
        if (isNullLiteral(value)) {
            return null;
        }
        TypeDef source = TypeHierarchy.unwrap(conversionRules.numberTypeOf(value, methodDef, objectDef));
        TypeDef to = TypeHierarchy.unwrap(target);
        TypeDef.Primitive sourcePrimitive = source instanceof TypeDef.Primitive p ? p : JavaTypes.unboxedOf(source);
        TypeDef.Primitive targetPrimitive = to instanceof TypeDef.Primitive p ? p : JavaTypes.unboxedOf(to);
        // `flag ? (long) 5 : null` of a long is a Long for Java, which holds the null the bytecode does not unbox
        boolean unboxes = value.type().isPrimitive() && !source.isPrimitive() && !to.isPrimitive();
        if (sourcePrimitive == null || targetPrimitive == null || !isNumeric(sourcePrimitive) || !isNumeric(targetPrimitive)
            || sourcePrimitive.equals(targetPrimitive) && !unboxes) {
            return null;
        }
        if (to instanceof TypeDef.Primitive) {
            if (!targetPrimitive.equals(TypeDef.Primitive.CHAR) || source instanceof TypeDef.Primitive) {
                return null;
            }
            return renderBoxToChar(objectDef, methodDef, scope, value, sourcePrimitive, targetPrimitive);
        }
        CodeBlock converted = expressions.renderExpression(objectDef, methodDef, scope, new ExpressionDef.Cast(targetPrimitive, value));
        return CodeBlock.of("$T.valueOf($L)", types.asType(targetPrimitive.wrapperType(), objectDef, methodDef), converted);
    }

    private CodeBlock renderBoxToChar(@Nullable ObjectDef objectDef,
                                      @Nullable MethodDef methodDef,
                                      RenderScope scope,
                                      ExpressionDef value,
                                      TypeDef.Primitive sourcePrimitive,
                                      TypeDef.Primitive targetPrimitive) {
        if (JavaLiterals.isBoxedValue(value) || isNumberInSource(value, value.type(), methodDef, objectDef)) {
            return renderPrimitiveCast(objectDef, methodDef, scope, value, targetPrimitive);
        }
        // A number is no Character: the primitive it holds is converted to a char
        CodeBlock operand = expressions.renderCastOperand(objectDef, methodDef, scope, value);
        return CodeBlock.of("($T) $L.$LValue()", types.asType(targetPrimitive, objectDef, methodDef),
            requiresReceiverParentheses(value) ? expressions.addParentheses(operand) : operand, sourcePrimitive.name());
    }

    /**
     * Whether the source has a value of a reference type as the number that type boxes, or as any where it is no box: a
     * boxed constant is written as its literal, and a conditional of two is a primitive as well.
     */
    private boolean isNumberInSource(ExpressionDef value, TypeDef type, @Nullable MethodDef methodDef, @Nullable ObjectDef objectDef) {
        TypeDef.Primitive boxed = JavaTypes.unboxedOf(TypeHierarchy.unwrap(type));
        return conversionRules.sourceTypeOf(value, methodDef, objectDef) instanceof TypeDef.Primitive held && isNumeric(held)
            && (boxed == null ? !held.equals(TypeDef.Primitive.CHAR) : held.equals(boxed));
    }

    /**
     * A number the source has as a primitive, converted as its box would be: {@code (long) 5}.
     */
    private CodeBlock renderPrimitiveCast(@Nullable ObjectDef objectDef,
                                          @Nullable MethodDef methodDef,
                                          RenderScope scope,
                                          ExpressionDef value,
                                          TypeDef.Primitive type) {
        CodeBlock number = expressions.renderExpression(objectDef, methodDef, scope, value);
        return CodeBlock.of(CAST, types.asType(type, objectDef, methodDef),
            JavaPrecedence.of(value) < JavaPrecedence.POSTFIX ? expressions.addParentheses(number) : number);
    }

    /**
     * A reference converted to a numeric primitive as the bytecode does it, through {@link Number}: a cast only
     * unboxes the wrapper of the primitive itself.
     */
    @Nullable
    CodeBlock renderUnboxed(@Nullable ObjectDef objectDef,
                                    @Nullable MethodDef methodDef,
                                    RenderScope scope,
                                    TypeDef target,
                                    ExpressionDef value) {
        TypeDef type = TypeHierarchy.unwrap(conversionRules.numberTypeOf(value, methodDef, objectDef));
        if (!(TypeHierarchy.unwrap(target) instanceof TypeDef.Primitive primitive) || type instanceof TypeDef.Primitive
            || isNullLiteral(value) || primitive.equals(TypeDef.Primitive.BOOLEAN) || primitive.equals(TypeDef.Primitive.CHAR)
            || primitive.equals(JavaTypes.unboxedOf(type))) {
            return null;
        }
        if (isNumberInSource(value, type, methodDef, objectDef)) {
            return renderPrimitiveCast(objectDef, methodDef, scope, value, primitive);
        }
        CodeBlock operand = expressions.renderCastOperand(objectDef, methodDef, scope, value);
        if (TypeDef.Primitive.CHAR.equals(JavaTypes.unboxedOf(type))) {
            // A `Character` is no `Number`: its `char` is converted to the numeric primitive
            return CodeBlock.of("($T) $L.charValue()", types.asType(primitive, objectDef, methodDef),
                requiresReceiverParentheses(value) ? expressions.addParentheses(operand) : operand);
        }
        return JavaTypes.unboxedOf(type) != null || TypeDef.of(Number.class).equals(type)
            ? CodeBlock.of("$L.$LValue()", requiresReceiverParentheses(value) ? expressions.addParentheses(operand) : operand, primitive.name())
            // What is no Number - a String, an array - is cast through Object, which javac accepts and which throws
            // as the bytecode's checked cast does
            : conversionRules.castsThroughObject(value, TypeDef.of(Number.class), methodDef, objectDef)
            ? CodeBlock.of("(($T) ($T) $L).$LValue()", Number.class, Object.class, operand, primitive.name())
            : CodeBlock.of("(($T) $L).$LValue()", Number.class, operand, primitive.name());
    }

    /**
     * An operand of a concatenation, in parentheses where it binds no tighter than `+` does - or, on the right, as
     * tight: `a + (b + c)` is not `a + b + c` where `a` and `b` are numbers.
     */
    CodeBlock renderConcatOperand(@Nullable ObjectDef objectDef,
                                          @Nullable MethodDef methodDef,
                                          RenderScope scope,
                                          ExpressionDef operand,
                                          boolean rightOperand) {
        CodeBlock rendered = expressions.renderExpression(objectDef, methodDef, scope, operand);
        // Decided on the node written: a cast the source drops leaves its operand, which a written cast would group
        ExpressionDef written = JavaCasts.writtenNode(operand, JavaCasts.CastContext.DEFAULT);
        return JavaPrecedence.requiresConcatOperandParentheses(written, rightOperand) ? expressions.addParentheses(rendered) : rendered;
    }
}
