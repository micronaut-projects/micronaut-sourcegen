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
import io.micronaut.sourcegen.model.ClassDef;
import io.micronaut.sourcegen.model.ClassTypeDef;
import io.micronaut.sourcegen.model.ExpressionDef;
import io.micronaut.sourcegen.model.MethodDef;
import io.micronaut.sourcegen.model.StatementDef;
import io.micronaut.sourcegen.model.TypeDef;
import io.micronaut.sourcegen.model.VariableDef;

import javax.lang.model.element.Modifier;
import java.io.Serializable;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;
import java.util.function.Supplier;

import static io.micronaut.sourcegen.model.ExpressionDef.constant;
import static io.micronaut.sourcegen.model.ExpressionDef.nullValue;

/**
 * Models that a source language of stricter types than Java's rejects where they are written as they are: the classes of arrays
 * of generic types, values that can be null passed to a method that takes none, numbers typed as another supertype passed as
 * primitives, and values of type variables.
 */
final class DiffStrictTypes {

    private static final TypeDef INTEGER = TypeDef.of(Integer.class);
    private static final TypeDef NUMBER = TypeDef.of(Number.class);
    private static final TypeDef NULLABLE_STRING = TypeDef.STRING.makeNullable();
    private static final TypeDef NULLABLE_OBJECT = TypeDef.OBJECT.makeNullable();
    private static final ClassTypeDef STRING = ClassTypeDef.of(String.class);
    private static final ClassTypeDef MARKED = ClassTypeDef.of(DiffOverloads.Marked.class);
    private static final DiffArguments.Context ALONE = (values, call) -> call.apply(values).returning();

    private DiffStrictTypes() {
    }

    static void generate(DiffModels m) {
        classes(m);
        primitives(m);
        nullables(m);
        for (boolean ofMethod : new boolean[]{true, false}) {
            variables(m, ofMethod, new TypeDef.TypeVariable("T"), Object.class, new Object[]{"a", 5, null});
            variables(m, ofMethod, new TypeDef.TypeVariable("T", List.of(NUMBER)), Number.class, new Object[]{5, 2.5});
        }
    }

    private static void classes(DiffModels m) {
        for (TypeDef type : List.of(TypeDef.of(List.class), TypeDef.parameterized(Map.class, String.class, Integer.class), TypeDef.of(Class.class),
            TypeDef.of(Comparable.class), TypeDef.of(Iterable.class), TypeDef.STRING, INTEGER, TypeDef.Primitive.INT)) {
            for (int dimensions = 1; dimensions < 3; dimensions++) {
                TypeDef array = type.array(dimensions);
                added(m, "class of " + dimensions + " dimensions of " + type, List.of(), v -> constant(array));
            }
        }
    }

    /** A number typed as something else than a number, passed to a method that takes a primitive and to an overloaded one. */
    private static void primitives(DiffModels m) {
        Map<String, Expression> numbers = new LinkedHashMap<>();
        numbers.put("Integer constant", v -> new ExpressionDef.Constant(INTEGER, 5));
        numbers.put("Double constant", v -> new ExpressionDef.Constant(TypeDef.of(Double.class), 2.5));
        numbers.put("int constant", v -> constant(5));
        numbers.put("constant typed Object", v -> new ExpressionDef.Constant(TypeDef.OBJECT, 5));
        numbers.put("Integer", Values::integer);
        numbers.put("Object", Values::value);
        numbers.forEach((name, number) -> {
            for (Class<?> supertype : List.of(Number.class, Comparable.class, Serializable.class)) {
                for (TypeDef primitive : List.of(TypeDef.Primitive.LONG, TypeDef.Primitive.INT, TypeDef.Primitive.DOUBLE)) {
                    added(m, name + " cast to " + supertype.getSimpleName() + ", passed as " + primitive, List.of(5, 6L), v ->
                        STRING.invokeStatic("valueOf", List.of(primitive), TypeDef.STRING, number.apply(v).cast(TypeDef.of(supertype))));
                }
                added(m, name + " cast to " + supertype.getSimpleName() + ", passed as the long of a method", List.of(5, 6L), v ->
                    ClassTypeDef.of(Long.class).invokeStatic("toHexString", List.of(TypeDef.Primitive.LONG), TypeDef.STRING, number.apply(v).cast(TypeDef.of(supertype))));
            }
        });
    }

    /** A value of a nullable type, passed to a method that takes no null and throws on one. */
    private static void nullables(DiffModels m) {
        Map<String, BiFunction<Values, Expression, StatementDef>> values = new LinkedHashMap<>();
        values.put("local", (v, call) -> stringOrNull(v).newLocal("local", local -> call.apply(of(v, local)).returning()));
        values.put("conditional", (v, call) -> stringOrNull(v).newLocal("local", local ->
            call.apply(of(v, new ExpressionDef.IfElse(v.flag().isTrue(), local, local, NULLABLE_STRING))).returning()));
        values.put("conditional with null", (v, call) -> stringOrNull(v).newLocal("local", local ->
            call.apply(of(v, new ExpressionDef.IfElse(v.flag().isTrue(), local, nullValue(), NULLABLE_STRING))).returning()));
        values.put("switch", (v, call) -> stringOrNull(v).newLocal("local", local ->
            call.apply(of(v, v.switched(local, local, NULLABLE_STRING))).returning()));
        values.put("checked", (v, call) -> stringOrNull(v).newLocal("local", local ->
            new ExpressionDef.IfElse(local.isNonNull(), call.apply(of(v, local)), constant("null"), TypeDef.STRING).returning()));
        values.put("element", (v, call) -> NULLABLE_STRING.array().instantiate(stringOrNull(v)).newLocal("local", local ->
            call.apply(of(v, local.arrayElement(0))).returning()));
        values.put("cast element", (v, call) -> NULLABLE_OBJECT.array().instantiate(stringOrNull(v)).newLocal("local", local ->
            call.apply(of(v, local.arrayElement(0).cast(NULLABLE_STRING))).returning()));
        values.forEach((name, body) ->
            DiffArguments.added(m, "of a nullable " + name + " that is passed", TypeDef.OBJECT, inputs(List.of("ab")), body::apply, v ->
                MARKED.invokeStatic("length", List.of(TypeDef.STRING), TypeDef.STRING, v.value())));
    }

    private static ExpressionDef stringOrNull(Values values) {
        return new ExpressionDef.IfElse(values.flag().isTrue(), values.value().cast(NULLABLE_STRING), nullValue(), NULLABLE_STRING);
    }

    private static Values of(Values values, ExpressionDef value) {
        return new Values(values.flag(), value, values.integer(), values.aLong(), values.held());
    }

    /** Values of a type variable that the method or the class declares, also in a lambda, and results of it returned as an Object. */
    private static void variables(DiffModels m, boolean ofMethod, TypeDef.TypeVariable variable, Class<?> bound, Object[] values) {
        TypeDef supplier = TypeDef.parameterized(Supplier.class, variable);
        Map<String, BiFunction<ExpressionDef, ExpressionDef, StatementDef>> bodies = new LinkedHashMap<>();
        bodies.put("returned", (flag, value) -> value.returning());
        bodies.put("cast to Object", (flag, value) -> value.cast(TypeDef.OBJECT).returning());
        bodies.put("cast and returned", (flag, value) -> value.cast(TypeDef.OBJECT).cast(variable).returning());
        bodies.put("local", (flag, value) -> value.newLocal("local", ExpressionDef::returning));
        VariableDef.Local object = new VariableDef.Local("object", TypeDef.OBJECT);
        bodies.put("local of an Object", (flag, value) -> StatementDef.multi(object.defineAndAssign(value), object.returning()));
        bodies.put("assigned local of an Object", (flag, value) -> StatementDef.multi(object.defineAndAssign(constant("b")),
            flag.isTrue().doIf(object.assign(value)), object.returning()));
        VariableDef.Local copy = new VariableDef.Local("copy", TypeDef.OBJECT);
        bodies.put("copied local of an Object", (flag, value) -> StatementDef.multi(object.defineAndAssign(value), copy.defineAndAssign(object), copy.returning()));
        bodies.put("lambda that gives a local of an Object", (flag, value) -> StatementDef.multi(object.defineAndAssign(value),
            called(TypeDef.parameterized(Supplier.class, TypeDef.OBJECT), TypeDef.parameterized(Supplier.class, TypeDef.OBJECT).getLambda()
                .implement((self, parameters) -> object.returning()))));
        bodies.put("cast conditional", (flag, value) -> new ExpressionDef.IfElse(flag.isTrue(), value, constant("b"), TypeDef.OBJECT).cast(TypeDef.OBJECT).returning());
        bodies.put("conditional of a cast", (flag, value) -> new ExpressionDef.IfElse(flag.isTrue(), value.cast(TypeDef.OBJECT), constant("b"), TypeDef.OBJECT).returning());
        bodies.put("case that yields early", (flag, value) -> constant(1).asExpressionSwitch(TypeDef.OBJECT, Map.of(constant(1), new ExpressionDef.SwitchYieldCase(TypeDef.OBJECT,
            StatementDef.multi(flag.isTrue().doIf(value.returning()), constant("b").returning()))), constant("c")).returning());
        bodies.put("checked local of an Object", (flag, value) -> StatementDef.multi(value.isNull().doIf(constant("null").returning()), object.defineAndAssign(value), object.returning()));
        bodies.put("class", (flag, value) -> value.invokeGetClass().returning());
        bodies.put("argument", (flag, value) -> STRING.invokeStatic("valueOf", List.of(TypeDef.OBJECT), TypeDef.STRING, value).returning());
        bodies.put("conditional", (flag, value) -> new ExpressionDef.IfElse(flag.isTrue(), value, constant("b"), TypeDef.OBJECT).returning());
        bodies.put("conditional of it", (flag, value) -> new ExpressionDef.IfElse(flag.isTrue(), value, value, variable).returning());
        bodies.put("checked", (flag, value) -> StatementDef.multi(value.isNull().doIf(constant("null").returning()), value.returning()));
        Map<String, BiFunction<ExpressionDef, ExpressionDef, ExpressionDef>> results = new LinkedHashMap<>();
        results.put("the value", (flag, value) -> value);
        results.put("a cast", (flag, value) -> value.cast(TypeDef.OBJECT).cast(variable));
        results.put("null", (flag, value) -> nullValue());
        results.put("a typed null", (flag, value) -> new ExpressionDef.Constant(variable, null));
        results.put("a conditional with null", (flag, value) -> new ExpressionDef.IfElse(flag.isTrue(), value, nullValue(), variable));
        // No backend writes the cast to the primitive
        results.put("a cast null", (flag, value) -> nullValue().cast(TypeDef.Primitive.INT).cast(variable));
        results.put("a conditional with a cast null", (flag, value) ->
            new ExpressionDef.IfElse(flag.isTrue(), value, nullValue().cast(TypeDef.Primitive.INT).cast(variable), variable));
        results.put("a constant", (flag, value) -> new ExpressionDef.Constant(variable, bound == Number.class ? 5 : "a"));
        results.forEach((name, result) -> {
            bodies.put("lambda that gives " + name, (flag, value) -> called(supplier, ((ClassTypeDef) supplier).getLambda()
                .implement((self, parameters) -> result.apply(flag, value).returning())));
            bodies.put("block that gives " + name, (flag, value) -> called(supplier, ((ClassTypeDef) supplier).getLambda()
                .implement((self, parameters) -> StatementDef.multi(flag.isTrue().doIf(result.apply(flag, value).returning()), result.apply(flag, value).returning()))));
        });
        TypeDef objects = TypeDef.parameterized(Supplier.class, TypeDef.OBJECT);
        bodies.put("block that gives an Object", (flag, value) -> called(objects, ((ClassTypeDef) objects).getLambda()
            .implement((self, parameters) -> StatementDef.multi(flag.isTrue().doIf(value.returning()), value.returning()))));
        List<Object[]> inputs = new ArrayList<>();
        for (Object value : values) {
            inputs.add(new Object[]{true, value});
            inputs.add(new Object[]{false, value});
        }
        bodies.forEach((name, body) -> {
            String type = m.nextName();
            ClassDef.ClassDefBuilder definition = ClassDef.builder(type).addModifiers(Modifier.PUBLIC);
            MethodDef.MethodDefBuilder run = MethodDef.builder("run").addModifiers(Modifier.PUBLIC).returns(TypeDef.OBJECT);
            if (ofMethod) {
                run.addTypeVariable(variable);
            } else {
                definition.addTypeVariable(variable);
            }
            definition.addMethod(run.addParameter("flag", TypeDef.Primitive.BOOLEAN).addParameter("value", variable)
                .build((self, parameters) -> body.apply(parameters.get(0), parameters.get(1))));
            m.addClass("variable of " + (ofMethod ? "a method" : "a class") + (bound == Object.class ? "" : ", bounded") + ", " + name,
                definition, new Class<?>[]{boolean.class, bound}, inputs);
        });
    }

    private static StatementDef called(TypeDef supplier, ExpressionDef lambda) {
        return lambda.newLocal("supplier", local -> STRING.invokeStatic("valueOf", List.of(TypeDef.OBJECT), TypeDef.STRING,
            local.invoke("get", TypeDef.OBJECT)).returning());
    }

    private static void added(DiffModels m, String id, List<Object> values, Expression value) {
        DiffArguments.added(m, "of a " + id, TypeDef.OBJECT, inputs(values.isEmpty() ? List.of("a") : values), ALONE, v ->
            STRING.invokeStatic("valueOf", List.of(TypeDef.OBJECT), TypeDef.STRING, value.apply(v)));
    }

    private static List<Object[]> inputs(List<Object> values) {
        List<Object[]> inputs = new ArrayList<>();
        for (boolean flag : new boolean[]{true, false}) {
            values.forEach(value -> inputs.add(new Object[]{flag, value, 7, 8L}));
        }
        return inputs;
    }
}
