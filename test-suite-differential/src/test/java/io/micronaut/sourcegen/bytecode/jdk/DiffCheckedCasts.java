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
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static io.micronaut.sourcegen.model.ExpressionDef.constant;

/**
 * Casts that fail: of a value whose type is checked, of an element of an array, and of a result of a switch to its type.
 */
final class DiffCheckedCasts {

    private static final Map<String, TypeDef> TYPES = types();
    /** The types of the arrays that take a value of a type. */
    private static final Map<String, List<String>> COMPONENTS = Map.of("Object", List.of("Object"), "Number", List.of("Object", "Number"),
        "Integer", List.of("Object", "Number", "Integer"), "String", List.of("Object", "String"), "List", List.of("Object", "List"));
    private static final ClassTypeDef OVERLOADS = ClassTypeDef.of(DiffOverloads.class);
    private static final DiffArguments.Context ALONE = (values, call) -> call.apply(values).returning();

    private DiffCheckedCasts() {
    }

    /** A switch that results in a value, or in another one. */
    private interface Composition {
        ExpressionDef of(Values values, ExpressionDef result, ExpressionDef other, TypeDef type);
    }

    static void generate(DiffModels m) {
        List<Object[]> inputs = inputs();
        for (Map.Entry<String, TypeDef> cast : TYPES.entrySet()) {
            values().forEach((name, value) -> {
                for (Class<?> checked : List.of(Number.class, Integer.class, Long.class, String.class)) {
                    added(m, "of " + name + " to " + cast.getKey() + ", checked for " + checked.getSimpleName(), inputs, v -> asString(
                        TypeDef.Primitive.BOOLEAN, value.apply(v).cast(cast.getValue()).instanceOf(ClassTypeDef.of(checked))));
                }
                for (String component : COMPONENTS.getOrDefault(cast.getKey(), List.of())) {
                    if (name.equals("an Integer")) {
                        // Kotlin takes no null in an array of a type that is not nullable
                        continue;
                    }
                    added(m, "of " + name + " to " + cast.getKey() + ", in an array of " + component, inputs, v -> ClassTypeDef.of(Arrays.class).invokeStatic(
                        "toString", List.of(TypeDef.OBJECT.array()), TypeDef.STRING, TYPES.get(component).array().instantiate(value.apply(v).cast(cast.getValue()))));
                }
            });
            compositions().forEach((composition, composed) -> results().forEach((name, result) -> {
                if (isConvertedByJava(composition, name, cast.getKey())) {
                    added(m, "of " + name + " in a " + composition + " of " + cast.getKey(), inputs, v -> OVERLOADS.invokeStatic("result", List.of(TypeDef.OBJECT), TypeDef.STRING,
                        composed.of(v, result.apply(v), result.apply(v), cast.getValue())));
                }
            }));
        }
    }

    /**
     * Whether the Java generator converts a result to the type as the bytecode does. It casts no primitive that a case yields,
     * keeps the null of a box where the type is its primitive, and writes a constant typed as an Object as its literal.
     */
    private static boolean isConvertedByJava(String composition, String result, String type) {
        return switch (result) {
            case "an int" -> !composition.startsWith("case") || !List.of("String", "List", "long").contains(type);
            case "an Integer" -> !type.equals("int");
            case "a Long" -> !type.equals("long");
            case "an int typed Object" -> !List.of("String", "List", "Long").contains(type);
            default -> true;
        };
    }

    private static void added(DiffModels m, String id, List<Object[]> inputs, Expression call) {
        DiffArguments.added(m, "cast " + id, TypeDef.OBJECT, inputs, ALONE, call);
    }

    private static List<Object[]> inputs() {
        List<Object[]> inputs = new ArrayList<>();
        for (Object value : new Object[]{5, 6L, "a", 2.5}) {
            inputs.add(new Object[]{true, value, 7, 8L});
            inputs.add(new Object[]{false, value, null, null});
        }
        return inputs;
    }

    private static Map<String, TypeDef> types() {
        Map<String, TypeDef> types = new LinkedHashMap<>();
        for (Class<?> type : List.of(Object.class, Number.class, Integer.class, Long.class, String.class, List.class, int.class, long.class)) {
            types.put(type.getSimpleName(), TypeDef.of(type));
        }
        return types;
    }

    private static Map<String, Expression> values() {
        Map<String, Expression> values = new LinkedHashMap<>();
        values.put("an Object", Values::value);
        values.put("an Integer", Values::integer);
        values.put("a conditional", v -> new ExpressionDef.IfElse(v.flag().isTrue(), v.value(), constant(6L), TypeDef.OBJECT));
        return values;
    }

    private static Map<String, Expression> results() {
        Map<String, Expression> results = new LinkedHashMap<>();
        results.put("an Object", Values::value);
        results.put("an Integer", Values::integer);
        results.put("a Long", Values::aLong);
        results.put("an int", v -> constant(5));
        results.put("a string", v -> constant("a"));
        results.put("an int typed Object", v -> new ExpressionDef.Constant(TypeDef.OBJECT, 5));
        return results;
    }

    private static Map<String, Composition> compositions() {
        Map<String, Composition> compositions = new LinkedHashMap<>();
        compositions.put("conditional", (v, result, other, type) -> new ExpressionDef.IfElse(v.flag().isTrue(), result, other, type));
        compositions.put("switch", Values::switched);
        compositions.put("case that yields", (v, result, other, type) -> v.switched(
            new ExpressionDef.SwitchYieldCase(type, v.flag().newLocal("local", local -> result.returning())), other, type));
        compositions.put("case that yields early", (v, result, other, type) -> constant(1).asExpressionSwitch(type, Map.of(constant(1),
            new ExpressionDef.SwitchYieldCase(type, StatementDef.multi(v.flag().isTrue().doIf(result.returning()), other.returning()))), other));
        return compositions;
    }

    private static ExpressionDef asString(TypeDef type, ExpressionDef value) {
        return ClassTypeDef.of(String.class).invokeStatic("valueOf", List.of(type), TypeDef.STRING, value);
    }
}
