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
import io.micronaut.sourcegen.bytecode.core.LambdaMethod;
import io.micronaut.sourcegen.model.ExpressionDef.Lambda;
import io.micronaut.sourcegen.model.MethodDef;
import io.micronaut.sourcegen.model.ParameterDef;
import io.micronaut.sourcegen.model.TypeDef;
import io.micronaut.sourcegen.model.VariableDef;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.commons.GeneratorAdapter;

import javax.lang.model.element.Modifier;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

final class LambdaExpressionWriter extends AbstractStatementAwareExpressionWriter {

    private final Lambda lambda;

    public LambdaExpressionWriter(Lambda lambda) {
        this.lambda = lambda;
    }

    @Override
    public void write(GeneratorAdapter generatorAdapter, MethodContext context) {
        List<LambdaCaptures.Capture> captures = LambdaCaptures.of(lambda.implementation(), context.caughtExceptions()::declares);
        MethodDef implementationMethodDef = createLambdaMethodDef(context, lambda, captures);
        context.lambdaMethods().add(new LambdaMethod(implementationMethodDef, captures));
        var objectDef = Objects.requireNonNull(context.objectDef(), "Object definition is required for lambda generation");

        // The captured variables are the parameters to the called bootstrap method
        for (LambdaCaptures.Capture capture : captures) {
            new VariableExpressionWriter(capture.variable()).write(generatorAdapter, context);
        }

        String descriptor = TypeUtils.getType(objectDef.getName()).getDescriptor();
        if (descriptor.endsWith(";")) {
            descriptor = descriptor.substring(0, descriptor.length() - 1);
        }
        if (descriptor.startsWith("L")) {
            descriptor = descriptor.substring(1);
        }
        Handle lambdaMethodHandle = new Handle(
            Opcodes.H_INVOKESTATIC,
            descriptor,
            implementationMethodDef.getName(),
            TypeUtils.getMethodDescriptor(objectDef, implementationMethodDef, context.enclosingScope()),
            false
        );
        generatorAdapter.visitInvokeDynamicInsn(
            lambda.implementation().getName(),
            createDynamicInvocationDescriptor(captures, context),
            MetafactoryHandle.BOOTSTRAP,
            Type.getType(TypeUtils.getMethodDescriptor(objectDef, lambda.target(), context.enclosingScope())),
            lambdaMethodHandle,
            // The instantiated signature names the enclosing method's variables
            Type.getType(TypeUtils.getMethodDescriptor(objectDef, io.micronaut.sourcegen.bytecode.core.TypeUtils.withEnclosingVariables(lambda.implementation(), context.methodDef()), context.enclosingScope()))
        );
        popValueIfNeeded(generatorAdapter, lambda.type());
    }

    private String createDynamicInvocationDescriptor(List<LambdaCaptures.Capture> captures, MethodContext context) {
        var objectDef = Objects.requireNonNull(context.objectDef(), "Object definition is required for lambda generation");
        StringBuilder dynamicDescriptor = new StringBuilder("(");
        for (LambdaCaptures.Capture capture : captures) {
            dynamicDescriptor.append(TypeUtils.getScopedType(capturedType(capture.variable(), context), context));
        }
        dynamicDescriptor.append(")");
        dynamicDescriptor.append(TypeUtils.getType(lambda.type(), objectDef, context.enclosingScope()).getDescriptor());
        return dynamicDescriptor.toString();
    }

    /**
     * The type a lambda captures a variable as. `super` is the receiver: the special call the body makes on it is only
     * verified for a value of the class that makes it, not of its superclass.
     */
    private static TypeDef capturedType(VariableDef variable, MethodContext context) {
        return variable instanceof VariableDef.Super ? Objects.requireNonNull(context.objectDef()).asTypeDef() : variable.type();
    }

    private MethodDef createLambdaMethodDef(MethodContext context, Lambda lambda, List<LambdaCaptures.Capture> captures) {
        MethodDef original = lambda.implementation();
        List<ParameterDef> parameters = new ArrayList<>();

        // The captured variables are parameters
        for (LambdaCaptures.Capture capture : captures) {
            parameters.add(ParameterDef.builder(capture.name(), capturedType(capture.variable(), context)).build());
        }

        parameters.addAll(original.getParameters());
        MethodDef.MethodDefBuilder builder = MethodDef.builder("lambda$" + context.methodDef().getName() + "$" +
                context.lambdaMethods().size())
            .addModifiers(Modifier.PRIVATE, Modifier.STATIC)
            .addParameters(parameters)
            .returns(original.getReturnType())
            .addStatements(original.getStatements());
        // The body is in the scope of the enclosing method: a captured value of its variable erases to the bound
        original.getTypeVariables().forEach(builder::addTypeVariable);
        context.methodDef().getTypeVariables().stream()
            .filter(variable -> original.getTypeVariables().stream().noneMatch(own -> own.name().equals(variable.name())))
            .forEach(builder::addTypeVariable);
        return builder.build();
    }
}
