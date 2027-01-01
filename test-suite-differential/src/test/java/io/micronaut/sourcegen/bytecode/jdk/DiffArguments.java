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

import io.micronaut.sourcegen.model.ClassDef;
import io.micronaut.sourcegen.model.ClassTypeDef;
import io.micronaut.sourcegen.model.ExpressionDef;
import io.micronaut.sourcegen.model.FieldDef;
import io.micronaut.sourcegen.model.MethodDef;
import io.micronaut.sourcegen.model.StatementDef;
import io.micronaut.sourcegen.model.TypeDef;
import io.micronaut.sourcegen.model.VariableDef;

import javax.lang.model.element.Modifier;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

import static io.micronaut.sourcegen.model.ExpressionDef.constant;
import static io.micronaut.sourcegen.model.ExpressionDef.nullValue;

/**
 * The arguments of a call that a check, a cast or a conditional tells the type of, which a source generator has to pass to
 * the method the model calls, and as the values the model makes of them.
 */
final class DiffArguments {

    private static final TypeDef INTEGER = TypeDef.of(Integer.class);
    private static final TypeDef LONG = TypeDef.of(Long.class);
    private static final TypeDef LIST = TypeDef.of(List.class);
    private static final ClassTypeDef OVERLOADS = ClassTypeDef.of(DiffOverloads.class);
    private static final Class<?>[] TYPES = {boolean.class, Object.class, Integer.class, Long.class};
    private static final List<Object[]> INPUTS = inputs(5, 6L, "a");

    private DiffArguments() {
    }

    /** The parameters of a model, and a final field that holds the value of the second, of a type of its own. */
    record Values(ExpressionDef flag, ExpressionDef value, ExpressionDef integer, ExpressionDef aLong, ExpressionDef held) {

        /** A switch that results in the first value where the flag is set: one of a number, as the bytecode writers have none of a boolean. */
        ExpressionDef switched(ExpressionDef first, ExpressionDef second, TypeDef type) {
            return new ExpressionDef.IfElse(flag.isTrue(), constant(1), constant(2), TypeDef.Primitive.INT)
                .asExpressionSwitch(type, Map.of(constant(1), first), second);
        }
    }

    /** An argument, or a call of one. */
    interface Expression extends Function<Values, ExpressionDef> {
    }

    /** The statement that returns a call, after it told the type of a value. */
    interface Context {
        StatementDef of(Values values, Expression call);
    }

    private static List<Object[]> inputs(Object... held) {
        List<Object[]> inputs = new ArrayList<>();
        for (boolean flag : new boolean[]{true, false}) {
            for (Object value : held) {
                inputs.add(new Object[]{flag, value, 7, 8L});
            }
        }
        return inputs;
    }

    /** The inputs with others that have no integer and no long. */
    private static List<Object[]> withNulls(List<Object[]> inputs) {
        List<Object[]> result = new ArrayList<>(inputs);
        inputs.forEach(input -> result.add(new Object[]{input[0], input[1], null, null}));
        return result;
    }

    static void generate(DiffModels m) {
        Context alone = (values, call) -> call.apply(values).returning();
        nullOrOneType().forEach((name, argument) -> overloads(m, name, withNulls(INPUTS), alone, argument));
        for (Class<?> cls : List.of(Integer.class, Long.class, String.class)) {
            contexts(cls).forEach((context, body) -> checkedValues().forEach((name, argument) ->
                overloads(m, name + ", " + context + " " + cls.getSimpleName(), INPUTS, body, argument)));
        }
        for (String name : List.of("int or null", "null or Integer parameter", "Long parameter or null")) {
            for (Class<?> owner : List.of(DiffOverloads.Maybe.class, DiffOverloads.Validated.class)) {
                added(m, name + " to a parameter that may be null of " + owner.getSimpleName(), TypeDef.OBJECT, withNulls(INPUTS), alone, v ->
                    ClassTypeDef.of(owner).invokeStatic("nullable", List.of(TypeDef.OBJECT), TypeDef.STRING, nullOrOneType().get(name).apply(v)));
            }
        }
        notNull(m);
        numbersAndArrays(m);
        inferred(m);
    }

    private static ExpressionDef either(ExpressionDef flag, ExpressionDef first, ExpressionDef second) {
        return new ExpressionDef.IfElse(flag.isTrue(), first, second, TypeDef.OBJECT);
    }

    /** Values that are null or of one type, which a source language knows them as. */
    private static Map<String, Expression> nullOrOneType() {
        Map<String, Expression> results = new LinkedHashMap<>();
        results.put("int", v -> constant(5));
        results.put("Integer", v -> new ExpressionDef.Constant(INTEGER, 5));
        results.put("long", v -> constant(6L));
        results.put("Integer parameter", Values::integer);
        results.put("Long parameter", Values::aLong);
        results.put("sum", v -> constant(5).math(ExpressionDef.MathBinaryOperation.OpType.ADDITION, constant(3)));
        results.put("String", v -> constant("a"));
        Map<String, Expression> arguments = new LinkedHashMap<>();
        results.forEach((name, result) -> {
            arguments.put(name + " or null", v -> either(v.flag, result.apply(v), nullValue()));
            arguments.put("null or " + name, v -> either(v.flag, nullValue(), result.apply(v)));
            arguments.put(name + " or null, cast", v -> v.flag.isTrue().doIfElse(result.apply(v), nullValue()).cast(TypeDef.OBJECT));
            arguments.put("switch of " + name + " or null", v -> v.switched(result.apply(v), nullValue(), TypeDef.OBJECT));
            arguments.put("case that yields null or " + name, v -> constant(1).asExpressionSwitch(TypeDef.OBJECT,
                Map.of(constant(1), new ExpressionDef.SwitchYieldCase(TypeDef.OBJECT, StatementDef.multi(
                    v.flag.isTrue().doIf(nullValue().returning()), result.apply(v).returning()))), result.apply(v)));
        });
        arguments.put("Integer parameter it checks or itself", v -> new ExpressionDef.IfElse(
            v.integer.instanceOf(ClassTypeDef.of(Integer.class)), v.integer, v.integer, INTEGER));
        return arguments;
    }

    /** The places that tell the type of a value. */
    private static Map<String, Context> contexts(Class<?> cls) {
        ClassTypeDef type = ClassTypeDef.of(cls);
        Map<String, Context> contexts = new LinkedHashMap<>();
        contexts.put("checked to be a", (v, call) -> StatementDef.multi(
            v.value.instanceOf(type).and(v.held.instanceOf(type)).isFalse().doIf(constant("other").returning()), call.apply(v).returning()));
        contexts.put("cast to", (v, call) -> v.value.cast(type).newLocal("first", first ->
            v.held.cast(type).newLocal("second", second -> call.apply(v).returning())));
        return contexts;
    }

    private static Map<String, Expression> checkedValues() {
        Map<String, Expression> arguments = new LinkedHashMap<>();
        arguments.put("parameter", Values::value);
        arguments.put("field", Values::held);
        arguments.put("field cast to Object", v -> v.held.cast(TypeDef.OBJECT));
        arguments.put("field or null", v -> either(v.flag, v.held, nullValue()));
        arguments.put("null or parameter", v -> either(v.flag, nullValue(), v.value));
        arguments.put("field or parameter", v -> either(v.flag, v.held, v.value));
        return arguments;
    }

    /** An argument of a method that takes an {@code Object}, and of the methods and a constructor that have overloads. */
    private static void overloads(DiffModels m, String name, List<Object[]> inputs, Context context, Expression argument) {
        List<TypeDef> object = List.of(TypeDef.OBJECT);
        added(m, name + " to a method", TypeDef.OBJECT, inputs, context, v ->
            ClassTypeDef.of(Objects.class).invokeStatic("toString", object, TypeDef.STRING, argument.apply(v)));
        added(m, name + " to a method overloaded for boxes", TypeDef.OBJECT, inputs, context, v -> OVERLOADS.invokeStatic("boxes", object, TypeDef.STRING, argument.apply(v)));
        added(m, name + " to a method overloaded for primitives", TypeDef.OBJECT, inputs, context, v -> OVERLOADS.invokeStatic("primitives", object, TypeDef.STRING, argument.apply(v)));
        added(m, name + " to a constructor", TypeDef.OBJECT, inputs, context, v -> OVERLOADS.instantiate(object, argument.apply(v)).invoke("constructor", TypeDef.STRING));
        added(m, name + " as a second argument", TypeDef.OBJECT, inputs, context, v -> OVERLOADS.instantiate(object, constant("a"))
            .invoke("second", List.of(TypeDef.Primitive.INT, TypeDef.OBJECT), TypeDef.STRING, List.of(constant(1), argument.apply(v))));
    }

    /** Values a source language can know as nullable, for a parameter annotated not to be null, itself or by its class. */
    private static void notNull(DiffModels m) {
        ClassTypeDef integer = ClassTypeDef.of(Integer.class);
        Map<String, Expression> arguments = new LinkedHashMap<>();
        arguments.put("Integer parameter", Values::integer);
        arguments.put("Integer parameter it checks or itself", v -> new ExpressionDef.IfElse(v.integer.instanceOf(integer), v.integer, v.integer, INTEGER));
        arguments.put("Integer or Long parameter", v -> either(v.flag, v.integer, v.aLong));
        Context checked = (v, call) -> StatementDef.multi(
            v.integer.instanceOf(integer).isFalse().doIf(constant("other").returning()), call.apply(v).returning());
        arguments.forEach((name, argument) -> List.of(DiffOverloads.Marked.class, DiffOverloads.Annotated.class, DiffOverloads.AnnotatedForCompiler.class).forEach(owner ->
            added(m, name + " to a parameter that is not null of " + owner.getSimpleName(), TypeDef.OBJECT, INPUTS, checked, v ->
                ClassTypeDef.of(owner).invokeStatic("notNull", List.of(TypeDef.OBJECT), TypeDef.STRING, argument.apply(v)))));
    }

    /** A checked number that is converted to a primitive, and a checked field of an array that is spread. */
    private static void numbersAndArrays(DiffModels m) {
        TypeDef number = TypeDef.of(Number.class);
        List<TypeDef> aLong = List.of(TypeDef.Primitive.LONG);
        for (Class<?> cls : List.of(Integer.class, Long.class)) {
            contexts(cls).forEach((name, context) -> {
                Map<String, Expression> numbers = new LinkedHashMap<>();
                numbers.put("number field", Values::held);
                numbers.put("parameter", Values::value);
                numbers.put("conditional of a number field", v -> new ExpressionDef.IfElse(v.flag.isTrue(), v.held, v.held, number));
                numbers.forEach((argument, value) -> {
                    String id = argument + ", " + name + " " + cls.getSimpleName();
                    added(m, id + " to an overload of a primitive", number, inputs(5, 6L), context, v ->
                        OVERLOADS.invokeStatic("primitives", aLong, TypeDef.STRING, value.apply(v)));
                    added(m, id + " to a primitive", number, inputs(5, 6L), context, v -> ClassTypeDef.of(String.class).invokeStatic("valueOf",
                        aLong, TypeDef.STRING, ClassTypeDef.of(Math.class).invokeStatic("abs", aLong, TypeDef.Primitive.LONG, value.apply(v))));
                });
                added(m, "number field, " + name + " " + cls.getSimpleName() + " to an overload of its type", number, inputs(5, 6L), context, v ->
                    OVERLOADS.invokeStatic("boxes", List.of(TypeDef.OBJECT), TypeDef.STRING, v.held));
            });
        }
        TypeDef array = TypeDef.OBJECT.array();
        added(m, "array field, cast to String[] as varargs", array, inputs(new String[]{"a", "b"}, new Object[]{5}), (v, call) ->
            v.held.cast(TypeDef.STRING.array()).newLocal("strings", strings -> call.apply(v).returning()), v ->
            OVERLOADS.invokeStatic("all", List.of(array), TypeDef.STRING, v.held));
    }

    /** Two values one type is inferred of, an integer and a number of another type. */
    private static void inferred(DiffModels m) {
        Map<String, Expression> integers = new LinkedHashMap<>();
        integers.put("int", v -> constant(5));
        integers.put("Integer", v -> new ExpressionDef.Constant(INTEGER, 5));
        integers.put("Integer typed Object", v -> new ExpressionDef.Constant(TypeDef.OBJECT, 5));
        integers.put("sum", v -> constant(5).math(ExpressionDef.MathBinaryOperation.OpType.ADDITION, constant(3)));
        integers.put("Integer parameter", Values::integer);
        integers.put("conditional of ints", v -> either(v.flag, constant(5), constant(7)));
        integers.put("conditional of an int or null", v -> either(v.flag, constant(5), nullValue()));
        Map<String, Expression> others = new LinkedHashMap<>();
        others.put("long", v -> constant(6L));
        others.put("Long", v -> new ExpressionDef.Constant(LONG, 6L));
        others.put("byte", v -> ExpressionDef.primitiveConstant((byte) 6));
        others.put("Long parameter", Values::aLong);
        others.put("value cast to Long", v -> v.value.cast(LONG));
        others.put("conditional of longs", v -> either(v.flag, constant(6L), v.aLong));
        others.put("conditional of a long or null", v -> either(v.flag, constant(6L), nullValue()));
        others.put("double", v -> constant(2.5));
        others.put("String", v -> constant("a"));
        Context alone = (values, call) -> call.apply(values).returning();
        Context checked = contexts(Long.class).get("checked to be a");
        integers.forEach((name, integer) -> {
            others.forEach((other, second) -> inferred(m, name + " and " + other, alone, integer, second));
            inferred(m, name + " and checked field", checked, integer, Values::held);
            inferred(m, name + " and checked parameter", checked, integer, Values::value);
        });
    }

    private static void inferred(DiffModels m, String name, Context context, Expression first, Expression second) {
        List<TypeDef> objects = List.of(TypeDef.OBJECT, TypeDef.OBJECT);
        added(m, name + " to one type variable", TypeDef.OBJECT, withNulls(INPUTS), context, v -> OVERLOADS.invokeStatic("same", objects, TypeDef.STRING, first.apply(v), second.apply(v)));
        added(m, name + " to one type variable, swapped", TypeDef.OBJECT, withNulls(INPUTS), context, v -> OVERLOADS.invokeStatic("same", objects, TypeDef.STRING, second.apply(v), first.apply(v)));
        added(m, name + " in a list", TypeDef.OBJECT, withNulls(INPUTS), context, v -> OVERLOADS.invokeStatic("elements", List.of(LIST), TypeDef.STRING,
            ClassTypeDef.of(List.class).invokeStatic("of", objects, LIST, first.apply(v), second.apply(v))));
    }

    /** A model of a class with a final field, whose method returns the call for an instance that holds the value. */
    static void added(DiffModels m, String id, TypeDef heldType, List<Object[]> inputs, Context context, Expression call) {
        String name = m.nextName();
        ClassTypeDef type = ClassTypeDef.of(name);
        FieldDef held = FieldDef.builder("held", heldType).addModifiers(Modifier.PUBLIC, Modifier.FINAL).build();
        MethodDef run = MethodDef.builder("run").addModifiers(Modifier.PUBLIC).returns(TypeDef.STRING)
            .addParameter("flag", TypeDef.Primitive.BOOLEAN).addParameter("value", TypeDef.OBJECT)
            .addParameter("integer", INTEGER).addParameter("aLong", LONG)
            .build((self, p) -> type.instantiate(List.of(heldType), p.get(1).cast(heldType)).newLocal("holder", holder ->
                context.of(new Values(p.get(0), p.get(1), p.get(2), p.get(3), holder.field(held)), call)));
        m.addClass("argument " + id, ClassDef.builder(name).addModifiers(Modifier.PUBLIC).addField(held)
            .addMethod(MethodDef.constructor().addModifiers(Modifier.PUBLIC).build((self, p) -> self.field(held).assign(nullValue())))
            .addMethod(MethodDef.constructor().addModifiers(Modifier.PUBLIC).addParameter("held", heldType)
                .build((self, p) -> self.field(held).assign(p.get(0))))
            .addMethod(run), TYPES, inputs);
    }
}
