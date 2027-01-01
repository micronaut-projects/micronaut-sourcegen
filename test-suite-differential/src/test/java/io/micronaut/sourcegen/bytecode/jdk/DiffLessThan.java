/*
 * Copyright 2017-2027 original authors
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
package io.micronaut.sourcegen.bytecode.jdk;

import io.micronaut.sourcegen.bytecode.jdk.DiffModels.Ty;
import io.micronaut.sourcegen.model.ClassTypeDef;
import io.micronaut.sourcegen.model.ExpressionDef;
import io.micronaut.sourcegen.model.ExpressionDef.ComparisonOperation.OpType;
import io.micronaut.sourcegen.model.ExpressionDef.ConditionExpressionDef;
import io.micronaut.sourcegen.model.ExpressionDef.MathBinaryOperation;
import io.micronaut.sourcegen.model.ExpressionDef.MathUnaryOperation;
import io.micronaut.sourcegen.model.TypeDef;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BinaryOperator;
import java.util.function.UnaryOperator;

import static io.micronaut.sourcegen.model.ExpressionDef.constant;

/**
 * A {@code <} that is followed by a {@code >}, which Kotlin reads as type arguments where it can.
 */
final class DiffLessThan {

    private static final ClassTypeDef BOOLEAN = ClassTypeDef.of(Boolean.class);
    private static final TypeDef PRIMITIVE = TypeDef.Primitive.BOOLEAN;

    private DiffLessThan() {
    }

    /** What a comparison is followed by. */
    private interface Place {
        ExpressionDef of(ConditionExpressionDef less, ConditionExpressionDef greater);
    }

    static void generate(DiffModels m) {
        for (Ty type : DiffModels.NUMERIC) {
            if (type == DiffModels.CHAR) {
                // The model has no order of characters
                continue;
            }
            operands(type).forEach((name, operand) -> places().forEach((place, placed) ->
                m.add("less than " + name + " of " + type.id() + ", " + place, DiffModels.BOOLEAN, List.of(type, type, DiffModels.DOUBLE), (self, p) -> {
                    ConditionExpressionDef greater = p.get(2).compare(OpType.GREATER_THAN, constant(1.0));
                    return placed.of(p.get(0).compare(OpType.LESS_THAN, operand.apply(p.get(1), greater)), greater).returning();
                })));
        }
    }

    private static Map<String, BinaryOperator<ExpressionDef>> operands(Ty type) {
        Map<String, BinaryOperator<ExpressionDef>> operands = new LinkedHashMap<>();
        UnaryOperator<ExpressionDef> negated = value -> value.math(MathUnaryOperation.OpType.NEGATE);
        operands.put("a parameter", (value, greater) -> value);
        operands.put("a negation", (value, greater) -> negated.apply(value));
        operands.put("a converted negation", (value, greater) -> negated.apply(value).cast(TypeDef.Primitive.LONG));
        operands.put("a sum", (value, greater) -> value.math(MathBinaryOperation.OpType.ADDITION, value));
        operands.put("a product of a sum", (value, greater) -> value.math(MathBinaryOperation.OpType.ADDITION, value).math(MathBinaryOperation.OpType.MULTIPLICATION, value));
        operands.put("a conditional", (value, greater) -> new ExpressionDef.IfElse(greater, value, negated.apply(value), type.def()));
        operands.put("a converted conditional", (value, greater) -> new ExpressionDef.IfElse(greater, value, value, type.def()).cast(TypeDef.Primitive.DOUBLE));
        return operands;
    }

    private static Map<String, Place> places() {
        Map<String, Place> places = new LinkedHashMap<>();
        places.put("alone", (less, greater) -> less);
        places.put("in a conjunction", (less, greater) -> less.and(greater));
        places.put("in a disjunction", (less, greater) -> less.or(greater));
        places.put("in a conditional", (less, greater) -> new ExpressionDef.IfElse(less, greater, constant(true), PRIMITIVE));
        places.put("as an argument", (less, greater) -> BOOLEAN.invokeStatic("logicalXor", List.of(PRIMITIVE, PRIMITIVE), PRIMITIVE, less, greater));
        places.put("as an element", (less, greater) -> PRIMITIVE.array().instantiate(less, greater).arrayElement(0));
        return places;
    }
}
