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
package io.micronaut.sourcegen.bytecode.core;

import io.micronaut.core.annotation.Internal;
import io.micronaut.sourcegen.model.ExpressionDef;
import io.micronaut.sourcegen.model.TypeDef;

import java.util.ArrayList;
import java.util.List;

/**
 * The recipe both bytecode writers pass to {@link java.lang.invoke.StringConcatFactory#makeConcatWithConstants}. The text
 * of a constant is part of the recipe, unless it contains a character the recipe reads as a marker: such a constant is
 * passed beside the recipe, as javac passes it.
 *
 * @param recipe    The recipe, or the concatenated text itself if there are no arguments
 * @param constants The constants that are not part of the recipe, in their order
 * @param arguments The expressions to concatenate at runtime, in their order
 * @since 2.3
 */
@Internal
public record ConcatRecipe(String recipe, List<String> constants, List<ExpressionDef> arguments) {

    private static final char ARGUMENT = '\u0001';
    private static final char CONSTANT = '\u0002';

    /**
     * @param concat The concatenation, with the ones nested in it
     * @return The recipe of the concatenation
     */
    public static ConcatRecipe of(ExpressionDef.StringConcatenation concat) {
        List<ExpressionDef> parts = new ArrayList<>();
        flatten(concat, parts);
        List<ExpressionDef> arguments = parts.stream().filter(part -> !isText(part)).toList();
        StringBuilder recipe = new StringBuilder();
        List<String> constants = new ArrayList<>();
        for (ExpressionDef part : parts) {
            if (!isText(part)) {
                recipe.append(ARGUMENT);
                continue;
            }
            String text = String.valueOf(((ExpressionDef.Constant) part).value());
            if (!arguments.isEmpty() && (text.indexOf(ARGUMENT) != -1 || text.indexOf(CONSTANT) != -1)) {
                recipe.append(CONSTANT);
                constants.add(text);
            } else {
                recipe.append(text);
            }
        }
        return new ConcatRecipe(recipe.toString(), List.copyOf(constants), arguments);
    }

    private static boolean isText(ExpressionDef part) {
        return part instanceof ExpressionDef.Constant constant
            && (constant.type().isPrimitive() || constant.type().equals(TypeDef.STRING));
    }

    private static void flatten(ExpressionDef expression, List<ExpressionDef> parts) {
        if (expression instanceof ExpressionDef.StringConcatenation concat) {
            flatten(concat.left(), parts);
            flatten(concat.right(), parts);
        } else {
            parts.add(expression);
        }
    }
}
