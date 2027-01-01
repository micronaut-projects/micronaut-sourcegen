/*
 * Copyright 2017-2024 original authors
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
package io.micronaut.sourcegen.bytecode.expression;

import io.micronaut.sourcegen.bytecode.MethodContext;
import io.micronaut.sourcegen.bytecode.TypeUtils;
import io.micronaut.sourcegen.bytecode.core.LambdaCaptures;
import io.micronaut.sourcegen.model.ParameterDef;
import io.micronaut.sourcegen.model.TypeDef;
import io.micronaut.sourcegen.model.VariableDef;
import org.objectweb.asm.commons.GeneratorAdapter;

import java.util.List;
import java.util.Objects;

final class VariableExpressionWriter implements ExpressionWriter {
    private final VariableDef variableDef;

    public VariableExpressionWriter(VariableDef variableDef) {
        this.variableDef = variableDef;
    }

    @Override
    public void write(GeneratorAdapter generatorAdapter, MethodContext context) {
        if (isLambdaParameter(context)) {
            writeParameterVariable(generatorAdapter, context, Objects.requireNonNull(LambdaCaptures.nameOf(variableDef)));
            return;
        }
        if (variableDef instanceof VariableDef.ExceptionVar exception) {
            writeException(generatorAdapter, context, LambdaCaptures.exceptionName(exception.type()));
            return;
        }
        if (variableDef instanceof VariableDef.Local localVariableDef) {
            MethodContext.LocalData localData = Objects.requireNonNull(
                context.locals().get(localVariableDef.name()),
                () -> "Missing local variable: " + localVariableDef.name()
            );
            generatorAdapter.loadLocal(localData.index(), localData.type());
            return;
        }
        if (variableDef instanceof VariableDef.MethodParameter parameterVariableDef) {
            writeParameterVariable(generatorAdapter, context, parameterVariableDef.name());
            return;
        }
        if (variableDef instanceof VariableDef.StaticField field) {
            writeStaticField(generatorAdapter, context, field);
            return;
        }
        if (variableDef instanceof VariableDef.Field field) {
            writeField(generatorAdapter, context, field);
            return;
        }
        if (variableDef instanceof VariableDef.This) {
            if (context.objectDef() == null) {
                throw new IllegalStateException("Accessing 'this' is not available");
            }
            generatorAdapter.loadThis();
            return;
        }
        if (variableDef instanceof VariableDef.Super) {
            if (context.objectDef() == null) {
                throw new IllegalStateException("Accessing 'super' is not available");
            }
            generatorAdapter.loadThis();
            return;
        }
        throw new UnsupportedOperationException("Unrecognized variable: " + variableDef);
    }

    /**
     * Writes the exception of the innermost catch block for its type, which can be around the lambda being written. One of
     * a type no catch block is for is that of the innermost.
     */
    private void writeException(GeneratorAdapter generatorAdapter, MethodContext context, String name) {
        List<MethodContext.LocalData> caught = context.caughtExceptions();
        MethodContext.LocalData exception = caught.stream().filter(each -> each.name().equals(name)).findFirst().orElse(null);
        if (exception == null && context.isLambda() && context.locals().containsKey(name)) {
            writeParameterVariable(generatorAdapter, context, name);
            return;
        }
        if (exception == null) {
            if (caught.isEmpty()) {
                throw new IllegalStateException("Accessing an exception outside of a catch block: " + name);
            }
            exception = caught.getFirst();
        }
        generatorAdapter.loadLocal(exception.index(), exception.type());
    }

    private void writeField(GeneratorAdapter generatorAdapter, MethodContext context, VariableDef.Field field) {
        ExpressionWriter.writeExpression(generatorAdapter, context, field.instance());
        TypeDef fieldType = field.type();
        TypeDef declaringType = field.declaringType();
        // The field is erased in the scope of the class declaring it
        generatorAdapter.getField(TypeUtils.getScopedType(declaringType, context), field.name(),
            TypeUtils.getType(fieldType, io.micronaut.sourcegen.bytecode.core.TypeUtils.fieldScope(declaringType, context.objectDef(), field.name()), context.enclosingScope()));
    }

    private void writeParameterVariable(GeneratorAdapter generatorAdapter, MethodContext context, String name) {
        if (context.methodDef() == null) {
            throw new IllegalStateException("Accessing method parameters is not available");
        }
        ParameterDef parameterDef = context.methodDef().getParameters().stream().filter(p -> p.getName().equals(name)).findFirst().orElseThrow();
        int parameterIndex = context.methodDef().getParameters().indexOf(parameterDef);
        generatorAdapter.loadArg(parameterIndex);
    }

    private void writeStaticField(GeneratorAdapter generatorAdapter, MethodContext context, VariableDef.StaticField field) {
        TypeDef owner = field.ownerType();
        TypeDef fieldType = field.type();

        generatorAdapter.getStatic(TypeUtils.getScopedType(owner, context), field.name(),
            TypeUtils.getType(fieldType, io.micronaut.sourcegen.bytecode.core.TypeUtils.fieldScope(owner, context.objectDef(), field.name()), context.enclosingScope()));
    }

    /**
     * Whether this is a variable a lambda body reads from a parameter of the method it is written as: a captured one, or a
     * parameter of the lambda. The locals the body declares are locals of that method, as the exceptions it catches are.
     */
    private boolean isLambdaParameter(MethodContext context) {
        return context.isLambda() && switch (variableDef) {
            case VariableDef.Local local ->
                context.methodDef().getParameters().stream().anyMatch(parameter -> parameter.getName().equals(local.name()));
            case VariableDef.MethodParameter ignored -> true;
            case VariableDef.This ignored -> true;
            case VariableDef.Super ignored -> true;
            case VariableDef.ExceptionVar ignored -> false;
            case VariableDef.Field ignored -> false;
            case VariableDef.StaticField ignored -> false;
        };
    }
}
