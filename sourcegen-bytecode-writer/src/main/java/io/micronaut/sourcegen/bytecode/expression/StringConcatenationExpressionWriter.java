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
import io.micronaut.sourcegen.bytecode.core.ConcatRecipe;
import io.micronaut.sourcegen.model.ExpressionDef;
import io.micronaut.sourcegen.model.ExpressionDef.StringConcatenation;
import io.micronaut.sourcegen.model.TypeDef;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.commons.GeneratorAdapter;

import java.util.ArrayList;
import java.util.List;

final class StringConcatenationExpressionWriter extends AbstractStatementAwareExpressionWriter {

    private static final String STRING_CONCAT_FACTORY_TYPE = "java/lang/invoke/StringConcatFactory";
    private static final String MAKE_CONCAT_METHOD = "makeConcatWithConstants";
    private static final String MAKE_CONCAT_DYNAMIC_METHOD = MAKE_CONCAT_METHOD;
    private static final String MAKE_CONCAT_METHOD_DESCRIPTOR =
            "(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;" +
            "Ljava/lang/invoke/MethodType;Ljava/lang/String;[Ljava/lang/Object;)" +
            "Ljava/lang/invoke/CallSite;";
    private final ConcatRecipe recipe;

    public StringConcatenationExpressionWriter(StringConcatenation concat) {
        this.recipe = ConcatRecipe.of(concat);
    }

    @Override
    public void write(GeneratorAdapter generatorAdapter, MethodContext context) {
        if (recipe.arguments().isEmpty()) {
            generatorAdapter.push(recipe.recipe());
            return;
        }
        for (ExpressionDef argument : recipe.arguments()) {
            // Written as its own type: the descriptor below declares that type, and the concat factory
            // accepts a primitive directly, which keeps it off the heap
            ExpressionWriter.writeExpression(generatorAdapter, context, argument);
        }

        // Call to StringConcatFactory.makeConcatWithConstants
        Handle bootstrapMethodHandle = new Handle(
            Opcodes.H_INVOKESTATIC,
            STRING_CONCAT_FACTORY_TYPE,
            MAKE_CONCAT_METHOD,
            MAKE_CONCAT_METHOD_DESCRIPTOR,
            false
        );
        List<Object> bootstrapArguments = new ArrayList<>();
        bootstrapArguments.add(recipe.recipe());
        bootstrapArguments.addAll(recipe.constants());
        generatorAdapter.visitInvokeDynamicInsn(
            MAKE_CONCAT_DYNAMIC_METHOD,
            createDynamicMethodDescriptor(recipe.arguments(), context),
            bootstrapMethodHandle,
            bootstrapArguments.toArray()
        );
        popValueIfNeeded(generatorAdapter, TypeDef.STRING);
    }

    private static String createDynamicMethodDescriptor(List<ExpressionDef> arguments, MethodContext context) {
        StringBuilder dynamicDescriptor = new StringBuilder("(");
        for (ExpressionDef argument : arguments) {
            dynamicDescriptor.append(TypeUtils.getScopedType(argument.type(), context));
        }
        dynamicDescriptor.append(")");
        dynamicDescriptor.append(TypeUtils.getType(TypeDef.STRING).getDescriptor());
        return dynamicDescriptor.toString();
    }
}
