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
package io.micronaut.sourcegen.bytecode.jdk;

import io.micronaut.sourcegen.bytecode.jdk.DiffArguments.Expression;
import io.micronaut.sourcegen.bytecode.jdk.DiffArguments.Values;
import io.micronaut.sourcegen.model.ClassTypeDef;
import io.micronaut.sourcegen.model.ExpressionDef;
import io.micronaut.sourcegen.model.StatementDef;
import io.micronaut.sourcegen.model.TypeDef;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static io.micronaut.sourcegen.model.ExpressionDef.constant;
import static io.micronaut.sourcegen.model.ExpressionDef.nullValue;

/**
 * Expressions a source language knows more of than the model does, and can reject: a type no result of a conditional or a switch
 * has, an element of an array that can be null, and a case typed as a Comparable that yields early.
 */
final class DiffKnownTypes {

    private static final TypeDef NUMBER = TypeDef.of(Number.class);
    private static final TypeDef COMPARABLE = TypeDef.of(Comparable.class);
    private static final TypeDef STRINGS = TypeDef.STRING.array().makeNullable();
    private static final TypeDef INTS = TypeDef.Primitive.INT.array().makeNullable();
    private static final ClassTypeDef INTEGER = ClassTypeDef.of(Integer.class);
    private static final ClassTypeDef OVERLOADS = ClassTypeDef.of(DiffOverloads.class);
    private static final DiffArguments.Context ALONE = (values, call) -> call.apply(values).returning();

    private DiffKnownTypes() {
    }

    /** A value of two results, of the type it has where the results differ. */
    private interface Composition {
        ExpressionDef of(Values values, ExpressionDef first, ExpressionDef second, TypeDef type);
    }

    static void generate(DiffModels m) {
        compositions().forEach((composition, composed) -> results().forEach((name, results) -> {
            for (TypeDef type : List.of(TypeDef.OBJECT, NUMBER)) {
                if (type == NUMBER && name.contains("string")) {
                    continue;
                }
                for (Class<?> checked : List.of(Integer.class, Long.class, Double.class, String.class)) {
                    if (isRejectedByJavac(name, composition, checked)) {
                        continue;
                    }
                    added(m, name + " in a " + composition + (type == NUMBER ? " of numbers" : "") + ", checked for " + checked.getSimpleName(), values(5), ALONE,
                        v -> asString(TypeDef.Primitive.BOOLEAN, composed.of(v, results.get(0).apply(v), results.get(1).apply(v), type).instanceOf(ClassTypeDef.of(checked))));
                }
            }
        }));
        elements(m, "strings", STRINGS, new String[]{"a", "b"});
        elements(m, "ints", INTS, new int[]{5, 6});
        for (Object constant : new Object[]{5, "a", 2.5}) {
            Expression typed = v -> new ExpressionDef.Constant(TypeDef.OBJECT, constant);
            compositions().forEach((composition, composed) -> added(m, constant + " typed Object in a " + composition + " of Comparable", values(5), ALONE,
                v -> OVERLOADS.invokeStatic("result", List.of(TypeDef.OBJECT), TypeDef.STRING, composed.of(v, typed.apply(v), typed.apply(v), COMPARABLE))));
        }
    }

    /** Whether the Java generator writes a check javac rejects: of a primitive, or of a box a case yields. Kotlin would not be compared. */
    private static boolean isRejectedByJavac(String results, String composition, Class<?> checked) {
        return switch (results) {
            case "two ints" -> checked == Integer.class;
            case "two longs" -> checked == Long.class;
            case "a Long and null" -> composition.startsWith("case") && checked != Long.class;
            default -> false;
        };
    }

    /** Reads an element of an array that is null where the flag is set, by an index: one that fails does so before the read does. */
    private static void elements(DiffModels m, String name, TypeDef type, Object array) {
        TypeDef element = ((TypeDef.Array) type).componentType();
        DiffArguments.Context local = (v, call) -> new ExpressionDef.IfElse(v.flag().isTrue(), nullValue(), v.value().cast(type), type)
            .newLocal("array", read -> call.apply(new Values(v.flag(), read, v.integer(), v.aLong(), v.held())).returning());
        Map<String, Expression> indexes = new LinkedHashMap<>();
        indexes.put("a constant", v -> constant(1));
        indexes.put("a sum", v -> v.integer().invoke("intValue", TypeDef.Primitive.INT).math(ExpressionDef.MathBinaryOperation.OpType.SUBTRACTION, constant(6)));
        indexes.put("a string that is no number", v -> INTEGER.invokeStatic("parseInt", List.of(TypeDef.STRING), TypeDef.Primitive.INT, constant("a")));
        indexes.forEach((index, by) -> {
            added(m, "element of " + name + " that can be null, by " + index, values(array), local, v -> asString(TypeDef.OBJECT, v.value().arrayElement(by.apply(v))));
            added(m, "element of a switch of " + name + " that can be null, by " + index, values(array), local, v -> asString(TypeDef.OBJECT,
                v.switched(v.value(), v.value(), element.array()).arrayElement(by.apply(v))));
            added(m, "element of " + name + " that are not null, by " + index, values(array), local, v -> asString(TypeDef.OBJECT,
                new ExpressionDef.IfElse(v.value().isNonNull(), v.value().arrayElement(by.apply(v)), element.isPrimitive() ? constant(0) : constant("none"), element)));
        });
    }

    private static void added(DiffModels m, String id, List<Object[]> inputs, DiffArguments.Context context, Expression call) {
        DiffArguments.added(m, "known type of " + id, TypeDef.OBJECT, inputs, context, call);
    }

    private static List<Object[]> values(Object value) {
        List<Object[]> inputs = new ArrayList<>();
        for (boolean flag : new boolean[]{true, false}) {
            inputs.add(new Object[]{flag, value, 7, 8L});
            inputs.add(new Object[]{flag, value, null, null});
        }
        return inputs;
    }

    private static Map<String, List<Expression>> results() {
        Map<String, List<Expression>> results = new LinkedHashMap<>();
        results.put("two ints", List.of(v -> constant(5), v -> constant(6)));
        results.put("two longs", List.of(v -> constant(5L), v -> constant(6L)));
        results.put("an int and a long", List.of(v -> constant(5), v -> constant(6L)));
        results.put("an int and an Integer", List.of(v -> constant(5), Values::integer));
        results.put("a Long and null", List.of(Values::aLong, v -> nullValue()));
        results.put("an int and a double", List.of(v -> constant(5), v -> constant(2.5)));
        results.put("two strings", List.of(v -> constant("a"), v -> constant("b")));
        results.put("a string and an int", List.of(v -> constant("a"), v -> constant(5)));
        return results;
    }

    private static Map<String, Composition> compositions() {
        Map<String, Composition> compositions = new LinkedHashMap<>();
        compositions.put("conditional", (v, first, second, type) -> new ExpressionDef.IfElse(v.flag().isTrue(), first, second, type));
        compositions.put("switch", Values::switched);
        compositions.put("case that yields", (v, first, second, type) -> v.switched(
            new ExpressionDef.SwitchYieldCase(type, v.flag().newLocal("local", local -> first.returning())), second, type));
        compositions.put("case that yields early", (v, first, second, type) -> constant(1).asExpressionSwitch(type, Map.of(constant(1),
            new ExpressionDef.SwitchYieldCase(type, StatementDef.multi(v.flag().isTrue().doIf(first.returning()), second.returning()))), second));
        return compositions;
    }

    private static ExpressionDef asString(TypeDef type, ExpressionDef value) {
        return ClassTypeDef.of(String.class).invokeStatic("valueOf", List.of(type), TypeDef.STRING, value);
    }
}
