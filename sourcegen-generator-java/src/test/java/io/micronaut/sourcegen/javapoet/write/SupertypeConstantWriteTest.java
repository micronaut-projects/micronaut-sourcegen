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
package io.micronaut.sourcegen.javapoet.write;

import io.micronaut.sourcegen.JavaPoetSourceGenerator;
import io.micronaut.sourcegen.model.AnnotationDef;
import io.micronaut.sourcegen.model.ClassDef;
import io.micronaut.sourcegen.model.ClassTypeDef;
import io.micronaut.sourcegen.model.ExpressionDef;
import io.micronaut.sourcegen.model.ExpressionDef.ComparisonOperation.OpType;
import io.micronaut.sourcegen.model.MethodDef;
import io.micronaut.sourcegen.model.StatementDef;
import io.micronaut.sourcegen.model.TypeDef;
import io.micronaut.sourcegen.model.VariableDef;
import org.jspecify.annotations.NonNull;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import javax.lang.model.element.Modifier;
import java.io.IOException;
import java.io.Serializable;
import java.io.StringWriter;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Stream;

import static io.micronaut.sourcegen.javapoet.write.JavaCompileAssertions.assertCompiles;
import static io.micronaut.sourcegen.javapoet.write.JavaCompileAssertions.assertSource;
import static io.micronaut.sourcegen.javapoet.write.JavaCompileAssertions.run;
import static io.micronaut.sourcegen.javapoet.write.JavaCompileAssertions.single;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.params.provider.Arguments.arguments;

/**
 * Constants the model types as a supertype of their value: the bytecode has a reference of that type, where the
 * literal {@code 5} of the source is an {@code int}. Each program is compiled and run.
 */
public class SupertypeConstantWriteTest {

    private static final ClassTypeDef OVERLOADS = ClassTypeDef.of(Overloads.class);

    static Stream<Arguments> overloads() {
        return Stream.of(
            arguments(Object.class, 5, "Object"), arguments(Object.class, -5, "Object"), arguments(Object.class, 6L, "Object"),
            arguments(Object.class, 2.5, "Object"), arguments(Object.class, 'c', "Object"), arguments(Object.class, true, "Object"),
            arguments(Object.class, (byte) 3, "Object"), arguments(Object.class, 1.5F, "Object"),
            arguments(Object.class, "abc", "Object"), arguments(Object.class, "a\nb", "Object"),
            arguments(Object.class, String.class, "Object"), arguments(Object.class, new String[] {"a"}, "Object"),
            arguments(Object.class, Thread.State.NEW, "Object"),
            arguments(Number.class, 5, "Number"), arguments(Number.class, -0.0, "Number"), arguments(Number.class, 6L, "Number"),
            arguments(Integer.class, 5, "Integer"), arguments(int.class, 5, "int"), arguments(String.class, "abc", "String"),
            arguments(CharSequence.class, "abc", "CharSequence")
        );
    }

    @ParameterizedTest(name = "a {0} constant of {1} selects the overload that takes a {2}")
    @MethodSource("overloads")
    void constantSelectsTheOverloadOfItsType(Class<?> type, Object value, String selected) throws Exception {
        var constant = new ExpressionDef.Constant(TypeDef.of(type), value);
        var pick = MethodDef.of(Overloads.class.getMethod("pick", type));
        assertEquals(selected, run(single("ConstantOverload", String.class, List.of(),
            (self, p) -> OVERLOADS.invokeStatic(pick, constant).returning())));
        assertEquals(selected, run(single("ConditionalOverload", String.class, List.of(TypeDef.Primitive.BOOLEAN),
            (self, p) -> OVERLOADS.invokeStatic(pick, p.getFirst().ifTrue(constant, constant)).returning()), true));
    }

    private static final Map<String, Object> RESULTS = results();

    private static Map<String, Object> results() {
        var results = new LinkedHashMap<String, Object>();
        for (Object value : new Object[] {5, 6L, 2.5, 'c', (byte) 3, true, "abc"}) {
            results.put(value.getClass().getSimpleName(), value);
        }
        return results;
    }

    static Stream<Arguments> conditionals() {
        List<Arguments> arguments = new ArrayList<>();
        for (Class<?> type : List.of(Object.class, Comparable.class, Serializable.class)) {
            for (Object left : RESULTS.values()) {
                for (Object right : RESULTS.values()) {
                    arguments.add(arguments(type, left, right));
                }
            }
        }
        return arguments.stream();
    }

    @ParameterizedTest(name = "a conditional or a switch of a {0} between {1} and {2}")
    @MethodSource("conditionals")
    void resultsAreNotPromoted(Class<?> type, Object left, Object right) throws Exception {
        var a = new ExpressionDef.Constant(TypeDef.of(type), left);
        var b = new ExpressionDef.Constant(TypeDef.of(type), right);
        var def = ClassDef.builder("test.Results").addModifiers(Modifier.PUBLIC);
        def.addMethod(call(p -> new ExpressionDef.IfElse(p.isTrue(), a, b, TypeDef.OBJECT), TypeDef.Primitive.BOOLEAN));
        def.addMethod(call(p -> p.asExpressionSwitch(TypeDef.OBJECT, Map.of(ExpressionDef.constant(1), a), b), TypeDef.Primitive.INT));
        def.addMethod(call(p -> p.asExpressionSwitch(TypeDef.OBJECT, Map.of(ExpressionDef.constant("a"),
            new ExpressionDef.SwitchYieldCase(TypeDef.OBJECT, a.returning())), b), TypeDef.STRING));
        var results = def.build();
        try (var loader = JavaCompileAssertions.compile(results)) {
            var cls = loader.loadClass(results.getName());
            var instance = cls.getConstructor().newInstance();
            for (var input : List.of(new Object[] {boolean.class, true, false}, new Object[] {int.class, 1, 2},
                new Object[] {String.class, "a", "b"})) {
                var call = cls.getMethod("call", (Class<?>) input[0]);
                assertEquals(left, call.invoke(instance, input[1]));
                assertEquals(right, call.invoke(instance, input[2]));
            }
        }
    }

    private static MethodDef call(Function<VariableDef, ExpressionDef> value, TypeDef parameter) {
        return MethodDef.builder("call").addModifiers(Modifier.PUBLIC).returns(Object.class).addParameter("p", parameter)
            .build((self, p) -> value.apply(p.getFirst()).returning());
    }

    static Stream<Arguments> castResults() {
        ExpressionDef five = new ExpressionDef.Constant(TypeDef.OBJECT, 5);
        Function<VariableDef, ExpressionDef> constant = p -> five;
        Function<VariableDef, ExpressionDef> parameter = p -> p;
        AnnotationDef annotation = AnnotationDef.builder(ClassTypeDef.of(NonNull.class)).build();
        return Stream.of(
            arguments("constant cast to an annotated long", constant, List.of(TypeDef.Primitive.LONG.annotated(annotation)), 5L),
            arguments("parameter cast to an annotated long", parameter, List.of(TypeDef.Primitive.LONG.annotated(annotation)), 5L),
            arguments("parameter cast to an annotated Object", parameter, List.of(TypeDef.OBJECT.annotated(annotation)), 5),
            arguments("constant cast to long", constant, List.of(TypeDef.Primitive.LONG), 5L),
            arguments("constant cast to Integer", constant, List.of(TypeDef.of(Integer.class)), 5),
            arguments("constant cast to long and to Object", constant, List.of(TypeDef.Primitive.LONG, TypeDef.OBJECT), 5),
            arguments("parameter cast to long", parameter, List.of(TypeDef.Primitive.LONG), 5L),
            arguments("parameter cast to double", parameter, List.of(TypeDef.Primitive.DOUBLE), 5.0),
            arguments("parameter cast to long and to Object", parameter, List.of(TypeDef.Primitive.LONG, TypeDef.OBJECT), 5)
        );
    }

    @ParameterizedTest(name = "a {0} beside another number")
    @MethodSource("castResults")
    void castResultIsNotPromoted(String name, Function<VariableDef, ExpressionDef> value, List<TypeDef> casts, Object expected) throws Exception {
        // `flag ? (Object) ((Number) value).longValue() : (Object) 9`
        var def = single("CastResult", Object.class, List.of(TypeDef.Primitive.BOOLEAN, TypeDef.OBJECT), (self, p) -> {
            ExpressionDef cast = value.apply(p.get(1));
            for (TypeDef type : casts) {
                cast = cast.cast(type);
            }
            return new ExpressionDef.IfElse(p.getFirst().isTrue(), cast, new ExpressionDef.Constant(TypeDef.OBJECT, 9), TypeDef.OBJECT).returning();
        });
        assertEquals(expected, run(def, true, 5));
        assertEquals(9, run(def, false, 5));
    }

    @ParameterizedTest(name = "a Comparable of a {0} between a double and a byte")
    @ValueSource(classes = {Double.class, Byte.class, String.class})
    void resultOfAnotherTypeArgumentIsCast(Class<?> argument) throws Exception {
        // The bytecode has a Comparable, whatever the model says it is compared with
        TypeDef type = TypeDef.parameterized(Comparable.class, argument);
        var def = single("Compared", Object.class, List.of(TypeDef.Primitive.BOOLEAN), (self, p) ->
            new ExpressionDef.IfElse(p.getFirst().isTrue(), new ExpressionDef.Constant(type, 2.5), new ExpressionDef.Constant(type, (byte) 3), type).returning());
        assertEquals(2.5, run(def, true));
        assertEquals((byte) 3, run(def, false));
    }

    static Stream<Arguments> parameterizedTypes() {
        List<Arguments> arguments = new ArrayList<>();
        for (Object value : new Object[] {5, 'c', "abc"}) {
            for (Class<?> argument : List.of(Integer.class, Double.class)) {
                arguments.add(arguments(value, TypeDef.parameterized(Comparable.class, argument)));
            }
            arguments.add(arguments(value, TypeDef.parameterized(Comparable.class, TypeDef.variable("T"))));
        }
        return arguments.stream();
    }

    @ParameterizedTest(name = "{0} as a {1}")
    @MethodSource("parameterizedTypes")
    void constantIsOfTheTypeArgumentsOfTheModel(Object value, TypeDef type) throws Exception {
        // The bytecode has a Comparable, where `5` is a Comparable of an Integer alone
        for (ExpressionDef constant : List.of(new ExpressionDef.Constant(TypeDef.OBJECT, value).cast(type), new ExpressionDef.Constant(type, value))) {
            assertEquals(value, runGeneric(type, p -> constant.returning()));
            assertEquals(value, runGeneric(type, p -> p.getFirst().ifTrue(constant, constant).returning()));
            assertEquals(value, runGeneric(type, p -> constant.newLocal("local", VariableDef::returning)));
            assertEquals(value, runGeneric(type, p -> constant.newLocal("local", local ->
                constant.compare(ExpressionDef.ComparisonOperation.OpType.EQUAL_TO, local).doIfElse(local, constant).returning())));
            assertEquals(value, runGeneric(type, p -> new VariableDef.This().invoke("take", TypeDef.OBJECT, constant).returning()));
            assertEquals(value, runGeneric(type, p -> new VariableDef.This()
                .invoke("take", TypeDef.OBJECT, p.getFirst().ifTrue(constant, constant)).returning()));
        }
    }

    @ParameterizedTest(name = "{0} beside a text, as a {1}")
    @MethodSource("parameterizedTypes")
    void resultIsOfTheTypeArgumentsOfTheModel(Object value, TypeDef type) throws Exception {
        // One of the two fits `Comparable<Integer>` at most
        ExpressionDef constant = new ExpressionDef.Constant(type, value);
        ExpressionDef other = new ExpressionDef.Constant(type, "other");
        assertEquals(value, runGeneric(type, p -> new ExpressionDef.IfElse(p.getFirst().isTrue(), constant, other, type).returning()));
        assertEquals("other", runGeneric(type, p -> new ExpressionDef.IfElse(p.getFirst().isTrue(), other, constant, type).returning()));
        assertEquals("other", runGeneric(type, p -> ExpressionDef.constant(2)
            .asExpressionSwitch(type, Map.of(ExpressionDef.constant(1), constant), other).returning()));
        assertEquals("other", runGeneric(type, p -> ExpressionDef.constant(1).asExpressionSwitch(type,
            Map.of(ExpressionDef.constant(1), new ExpressionDef.SwitchYieldCase(type, other.returning())), constant).returning()));
    }

    @ParameterizedTest(name = "{0} as a T")
    @ValueSource(strings = {"5", "abc"})
    void constantIsPassedAsAVariableOfTheClass(String text) throws Exception {
        Object value = text.equals("5") ? (Object) 5 : text;
        TypeDef t = TypeDef.variable("T");
        ExpressionDef constant = new ExpressionDef.Constant(t, value);
        assertEquals(value, runGeneric(t, p -> p.getFirst().ifTrue(constant, constant).returning()));
        assertEquals(value, runGeneric(t, p -> new VariableDef.This().invoke("take", TypeDef.OBJECT, constant).returning()));
        assertEquals(value, runGeneric(t, p -> new VariableDef.This()
            .invoke("take", TypeDef.OBJECT, p.getFirst().ifTrue(constant, constant)).returning()));
    }

    private static Object runGeneric(TypeDef type, Function<List<VariableDef.MethodParameter>, StatementDef> body) throws Exception {
        return run(ClassDef.builder("test.Generic").addModifiers(Modifier.PUBLIC).addTypeVariable(TypeDef.variable("T"))
            .addMethod(MethodDef.builder("take").addParameter("value", type).returns(TypeDef.OBJECT).build((self, p) -> p.getFirst().returning()))
            .addMethod(MethodDef.builder("call").addModifiers(Modifier.PUBLIC).addParameter("p0", TypeDef.Primitive.BOOLEAN).returns(type)
                .build((self, p) -> body.apply(p))).build(), true);
    }

    @Test
    void annotatedTypesAreThoseTheyAnnotate() throws Exception {
        AnnotationDef annotation = AnnotationDef.builder(ClassTypeDef.of(NonNull.class)).build();
        for (TypeDef type : List.of(TypeDef.OBJECT.annotated(annotation), ClassTypeDef.of(Number.class).annotated(annotation))) {
            var promoted = single("Annotated", Object.class, List.of(TypeDef.Primitive.BOOLEAN), (self, p) ->
                p.getFirst().isTrue().doIfElse(new ExpressionDef.Constant(type, 5), new ExpressionDef.Constant(type, 6L)).returning());
            assertEquals(5, run(promoted, true));
            assertEquals(6L, run(promoted, false));
            var member = single("AnnotatedMember", Object.class, List.of(TypeDef.Primitive.BOOLEAN), (self, p) ->
                p.getFirst().isTrue().doIfElse(new ExpressionDef.Constant(type, 5), new ExpressionDef.Constant(type, 7)).invokeGetClass().returning());
            assertEquals(Integer.class, run(member, true));
        }
    }

    @Test
    void nestedResultIsNotPromoted() throws Exception {
        TypeDef number = TypeDef.of(Number.class);
        var five = new ExpressionDef.Constant(number, 5);
        // The results of the inner conditional are written as `(long) 5`, beside the `int` 8 of the outer one
        var nested = single("NestedLong", Object.class, List.of(TypeDef.Primitive.BOOLEAN), (self, p) ->
            new ExpressionDef.IfElse(p.getFirst().isTrue(), new ExpressionDef.IfElse(p.getFirst().isTrue(), five, five, TypeDef.Primitive.LONG),
                new ExpressionDef.Constant(number, 8), number).returning());
        assertEquals(5L, run(nested, true));
        assertEquals(8, run(nested, false));
        // The cast to Object is not written where the result is a Number
        var instance = single("CastToObject", boolean.class, List.of(TypeDef.Primitive.INT), (self, p) ->
            p.getFirst().asExpressionSwitch(number, Map.of(ExpressionDef.constant(1), new ExpressionDef.Constant(number, 6L)), five.cast(TypeDef.OBJECT))
                .instanceOf(ClassTypeDef.of(Long.class)).returning());
        assertEquals(true, run(instance, 1));
        assertEquals(false, run(instance, 2));
    }

    @ParameterizedTest(name = "a {0} conditional of boxes keeps a null")
    @ValueSource(classes = {Object.class, Integer.class})
    void nullBoxIsNotUnboxed(Class<?> type) throws Exception {
        // Java types a conditional of an `Integer` and an `int` as an `int`
        var def = single("NullBox", Object.class, List.of(TypeDef.Primitive.BOOLEAN, TypeDef.of(Integer.class)),
            (self, p) -> new ExpressionDef.IfElse(p.getFirst().isTrue(), p.get(1),
                new ExpressionDef.Constant(TypeDef.of(type), 5), TypeDef.of(type)).returning());
        assertNull(run(def, true, null));
        assertEquals(5, run(def, false, null));
    }

    @ParameterizedTest(name = "members of a conditional between {1} and {2} of a {0}")
    @MethodSource("conditionals")
    void conditionalHasMembers(Class<?> type, Object left, Object right) throws Exception {
        ClassTypeDef model = ClassTypeDef.of(type);
        Function<VariableDef, ExpressionDef> value = flag -> flag.ifTrue(new ExpressionDef.Constant(model, left),
            new ExpressionDef.Constant(model, right));
        var def = ClassDef.builder("test.Members").addModifiers(Modifier.PUBLIC)
            .addMethod(MethodDef.builder("call").addModifiers(Modifier.PUBLIC).returns(String.class).addParameter("flag", TypeDef.Primitive.BOOLEAN)
                .build((self, p) -> value.apply(p.getFirst()).invokeGetClass().invoke("getSimpleName", TypeDef.STRING)
                    .stringConcat(value.apply(p.getFirst()).invoke("toString", TypeDef.STRING))
                    .stringConcat(value.apply(p.getFirst()).isNull()).returning()))
            .addMethod(MethodDef.builder("hash").addModifiers(Modifier.PUBLIC).returns(int.class).addParameter("flag", TypeDef.Primitive.BOOLEAN)
                .build((self, p) -> value.apply(p.getFirst()).invokeHashCode().returning())).build();
        try (var loader = JavaCompileAssertions.compile(def)) {
            var cls = loader.loadClass(def.getName());
            var instance = cls.getConstructor().newInstance();
            for (boolean flag : new boolean[] {true, false}) {
                Object expected = flag ? left : right;
                assertEquals(expected.getClass().getSimpleName() + expected + false, cls.getMethod("call", boolean.class).invoke(instance, flag));
                assertEquals(expected.hashCode(), cls.getMethod("hash", boolean.class).invoke(instance, flag));
            }
        }
    }

    static Stream<Arguments> comparisons() {
        return conditionals().filter(arguments -> arguments.get()[0] == Object.class);
    }

    @ParameterizedTest(name = "{1} compared with {2}")
    @MethodSource("comparisons")
    void constantsAreComparedAsReferences(Class<?> type, Object left, Object right) throws Exception {
        var a = new ExpressionDef.Constant(TypeDef.of(type), left);
        var b = new ExpressionDef.Constant(TypeDef.of(type), right);
        boolean cached = left.equals(right) && !(left instanceof Double);
        assertEquals(cached, run(single("Compared", boolean.class, List.of(),
            (self, p) -> a.compare(OpType.EQUAL_TO, b).returning())));
        assertEquals(cached, run(single("ComparedConditional", boolean.class, List.of(TypeDef.Primitive.BOOLEAN),
            (self, p) -> p.getFirst().ifTrue(a, a).compare(OpType.EQUAL_TO, p.getFirst().ifTrue(b, b)).returning()), true));
        assertEquals(left instanceof Integer, run(single("InstanceOf", boolean.class, List.of(),
            (self, p) -> a.instanceOf(ClassTypeDef.of(Integer.class)).returning())));
    }

    static Stream<Arguments> conversions() {
        return Stream.of(
            // An Object that holds another box is no box of the type, and no String a Number
            arguments(Object.class, 6L, Integer.class, ClassCastException.class),
            arguments(Object.class, 'c', Number.class, ClassCastException.class),
            arguments(Object.class, "abc", Number.class, ClassCastException.class),
            arguments(Object.class, "abc", int.class, ClassCastException.class),
            arguments(Object.class, 'c', long.class, ClassCastException.class),
            arguments(Object.class, true, long.class, ClassCastException.class),
            // A number is converted as the box would be
            arguments(Object.class, 5, Integer.class, 5), arguments(Object.class, 5, long.class, 5L),
            arguments(Object.class, 2.5, int.class, 2), arguments(Number.class, -6L, int.class, -6),
            arguments(Integer.class, 5, Long.class, 5L), arguments(Character.class, 'c', int.class, 99),
            arguments(Object.class, 5, Comparable.class, 5)
        );
    }

    @ParameterizedTest(name = "a {0} constant of {1} cast to {2}")
    @MethodSource("conversions")
    void constantIsCastAsItsType(Class<?> type, Object value, Class<?> target, Object expected) throws Exception {
        var constant = new ExpressionDef.Constant(TypeDef.of(type), value);
        var definitions = List.of(
            single("Cast", target, List.of(), (self, p) -> constant.cast(TypeDef.of(target)).returning()),
            single("Returned", target, List.of(), (self, p) -> constant.returning()),
            single("Conditional", target, List.of(),
                (self, p) -> ExpressionDef.constant(1).compare(OpType.EQUAL_TO, ExpressionDef.constant(1)).ifTrue(constant, constant).returning()));
        for (var definition : definitions) {
            if (expected instanceof Class<?> error) {
                assertThrows(error.asSubclass(Throwable.class), () -> run(definition), definition.getName());
            } else {
                assertEquals(expected, run(definition), definition.getName());
            }
        }
    }

    static Stream<Arguments> boxedConditionals() {
        Map<Class<?>, Object> converted = Map.of(char.class, 'A', Character.class, 'A', int.class, 65, Integer.class, 65,
            long.class, 65L, Long.class, 65L, double.class, 65.0, byte.class, (byte) 65);
        return Stream.of(Integer.class, Long.class, Character.class, Short.class, Double.class, Number.class, Object.class)
            .flatMap(type -> converted.entrySet().stream().map(target -> {
                // A Number or an Object holds the Integer, which is neither a Character nor a Long
                boolean isChecked = type == Number.class || type == Object.class;
                boolean fails = isChecked && Set.of(char.class, Character.class, Long.class).contains(target.getKey());
                return arguments(type, target.getKey(), fails ? ClassCastException.class : target.getValue());
            }));
    }

    @ParameterizedTest(name = "a conditional and a switch of ints typed as a {0} cast to {1}")
    @MethodSource("boxedConditionals")
    void conditionalOfPrimitivesIsConvertedAsItsType(Class<?> type, Class<?> target, Object expected) throws Exception {
        var a = ExpressionDef.constant(65);
        var b = ExpressionDef.constant(66);
        var definitions = List.of(
            single("BoxedConditional", Object.class, List.of(TypeDef.Primitive.INT), (self, p) ->
                new ExpressionDef.IfElse(p.getFirst().compare(OpType.EQUAL_TO, ExpressionDef.constant(1)), a, b, TypeDef.of(type))
                    .cast(TypeDef.of(target)).returning()),
            single("BoxedSwitch", Object.class, List.of(TypeDef.Primitive.INT), (self, p) ->
                p.getFirst().asExpressionSwitch(TypeDef.of(type), Map.of(ExpressionDef.constant(1), a), b)
                    .cast(TypeDef.of(target)).returning()),
            single("BoxedYield", Object.class, List.of(TypeDef.Primitive.INT), (self, p) ->
                p.getFirst().asExpressionSwitch(TypeDef.of(type), Map.of(ExpressionDef.constant(1),
                    new ExpressionDef.SwitchYieldCase(TypeDef.of(type), a.returning())), b)
                    .cast(TypeDef.of(target)).returning()));
        for (var definition : definitions) {
            if (expected instanceof Class<?> error) {
                assertThrows(error.asSubclass(Throwable.class), () -> run(definition, 1), definition.getName());
            } else {
                assertEquals(expected, run(definition, 1), definition.getName());
            }
        }
    }

    @ParameterizedTest(name = "a conditional of boxes typed as an int cast to {0}")
    @ValueSource(classes = {byte.class, char.class, long.class, Character.class, Integer.class, Long.class})
    void conditionalOfBoxesIsUnboxed(Class<?> target) throws Exception {
        // Java types the conditional as an Integer, which it casts to no other number
        var boxes = single("Boxes", Object.class, List.of(TypeDef.Primitive.BOOLEAN, TypeDef.of(Integer.class)), (self, p) ->
            new ExpressionDef.IfElse(p.getFirst().isTrue(), p.get(1), p.get(1), TypeDef.Primitive.INT).cast(TypeDef.of(target)).returning());
        Object expected = Map.<Class<?>, Object>of(byte.class, (byte) 65, char.class, 'A', long.class, 65L,
            Character.class, 'A', Integer.class, 65, Long.class, 65L).get(target);
        assertEquals(expected, run(boxes, true, 65));
        assertThrows(NullPointerException.class, () -> run(boxes, true, null));
    }

    static Stream<Arguments> uses() {
        Function<ExpressionDef, StatementDef> returned = ExpressionDef::returning;
        Function<ExpressionDef, StatementDef> cast = value -> value.cast(TypeDef.OBJECT).returning();
        Function<ExpressionDef, StatementDef> passed = value -> ClassTypeDef.of(String.class)
            .invokeStatic("valueOf", List.of(TypeDef.OBJECT), TypeDef.STRING, List.of(value)).returning();
        Function<ExpressionDef, StatementDef> stored = value -> value.cast(TypeDef.OBJECT).newLocal("local", VariableDef::returning);
        Function<ExpressionDef, StatementDef> concatenated = value -> ExpressionDef.constant("").stringConcat(value).returning();
        return Stream.of(arguments("returned", returned, 65), arguments("cast to an Object", cast, 65), arguments("passed", passed, "65"),
            arguments("stored", stored, 65), arguments("concatenated", concatenated, "65"));
    }

    @ParameterizedTest(name = "a null of an int conditional {0}")
    @MethodSource("uses")
    void nullOfAPrimitiveIsUnboxed(String name, Function<ExpressionDef, StatementDef> use, Object expected) throws Exception {
        // Java types a conditional of two boxes, or of an `int` and a `null`, as an Integer that can be null, and a switch as
        // what it is returned or passed as
        TypeDef type = TypeDef.Primitive.INT;
        List<Function<List<VariableDef.MethodParameter>, ExpressionDef>> values = List.of(
            p -> new ExpressionDef.IfElse(p.getFirst().isTrue(), p.get(1), p.get(1), type),
            p -> new ExpressionDef.IfElse(p.getFirst().isTrue(), ExpressionDef.nullValue(), ExpressionDef.constant(65), type),
            p -> new ExpressionDef.IfElse(p.getFirst().isTrue(), ExpressionDef.nullValue(), p.get(1), type),
            p -> new ExpressionDef.IfElse(p.getFirst().isTrue(),
                new ExpressionDef.IfElse(p.getFirst().isTrue(), p.get(1), p.get(1), type), p.get(1), type),
            p -> new ExpressionDef.IfElse(p.getFirst().isTrue(), p.get(1), ExpressionDef.constant(65), type),
            p -> p.get(2).asExpressionSwitch(type, Map.of(ExpressionDef.constant(1), p.get(1)), p.get(1)),
            p -> p.get(2).asExpressionSwitch(type, Map.of(ExpressionDef.constant(1), p.get(1)), ExpressionDef.constant(65)),
            p -> p.get(2).asExpressionSwitch(type, Map.of(ExpressionDef.constant(1),
                new ExpressionDef.SwitchYieldCase(type, p.get(1).returning())), ExpressionDef.constant(65)),
            p -> p.get(2).asExpressionSwitch(type, Map.of(ExpressionDef.constant(1), ExpressionDef.nullValue()), ExpressionDef.constant(65)),
            p -> p.get(2).asExpressionSwitch(type, Map.of(ExpressionDef.constant(1), new ExpressionDef.SwitchYieldCase(type, p.get(1).returning())), p.get(1)),
            p -> p.get(2).asExpressionSwitch(type, Map.of(ExpressionDef.constant(1),
                new ExpressionDef.SwitchYieldCase(type, ExpressionDef.nullValue().returning())), ExpressionDef.constant(65)));
        ClassTypeDef integer = ClassTypeDef.of(Integer.class);
        for (TypeDef box : List.of(integer, integer.makeNullable(), integer.annotated(AnnotationDef.builder(ClassTypeDef.of(NonNull.class)).build()))) {
            for (int i = 0; i < values.size(); i++) {
                var value = values.get(i);
                var def = single("NullOfPrimitive", Object.class, List.of(TypeDef.Primitive.BOOLEAN, box, TypeDef.Primitive.INT),
                    (self, p) -> use.apply(value.apply(p)));
                assertEquals(expected, run(def, false, 65, 2));
                assertThrows(NullPointerException.class, () -> run(def, true, null, 1), "value " + i + " of " + box);
            }
        }
    }

    @ParameterizedTest(name = "a result of a {0} yielded from a block of a long switch")
    @ValueSource(classes = {int.class, char.class, short.class})
    void yieldedResultIsConverted(Class<?> type) throws Exception {
        // Beside the literal 7 of the other case, which is an int as well
        var yielded = single("Yielded", Object.class, List.of(TypeDef.Primitive.INT, TypeDef.of(type)), (self, p) ->
            p.getFirst().asExpressionSwitch(TypeDef.Primitive.LONG, Map.of(ExpressionDef.constant(1),
                new ExpressionDef.SwitchYieldCase(TypeDef.Primitive.LONG, p.get(1).returning())), ExpressionDef.constant(7)).returning());
        Object value = type == int.class ? (Object) 65 : type == char.class ? (Object) 'A' : (Object) (short) 65;
        assertEquals(65L, run(yielded, 1, value));
        assertEquals(7L, run(yielded, 2, value));
    }

    @ParameterizedTest(name = "60 nested conditionals of {0} and another type")
    @ValueSource(classes = {long.class, int.class, Number.class, Object.class})
    void nestedConditionalsAreWrittenInTime(Class<?> type) {
        for (ExpressionDef other : List.of(new ExpressionDef.Constant(TypeDef.of(Long.class), 7L), ExpressionDef.nullValue())) {
            ExpressionDef nested = new ExpressionDef.Constant(TypeDef.of(Long.class), 5L);
            for (int i = 0; i < 60; i++) {
                nested = new ExpressionDef.IfElse(ExpressionDef.trueValue().isTrue(), nested, i % 2 == 0 ? new ExpressionDef.Constant(TypeDef.of(Long.class), 7L) : other,
                    TypeDef.of(i % 2 == 0 ? type : Long.class));
            }
            ExpressionDef value = nested;
            var def = single("Nested", Object.class, List.of(), (self, p) -> value.returning());
            // Typed or written more than once at each level, this never ends
            assertTimeoutPreemptively(Duration.ofSeconds(20), () -> new JavaPoetSourceGenerator().write(def, new StringWriter()));
        }
    }

    @Test
    void nestedChecksAreWrittenInTime() {
        ClassTypeDef integer = ClassTypeDef.of(Integer.class);
        for (TypeDef type : List.of(TypeDef.OBJECT, TypeDef.STRING)) {
            ExpressionDef.ConditionExpressionDef nested = ExpressionDef.trueValue().isTrue();
            for (int i = 0; i < 60; i++) {
                nested = new ExpressionDef.IfElse(nested, new ExpressionDef.Constant(TypeDef.OBJECT, 5), new ExpressionDef.Constant(TypeDef.OBJECT, 7), type)
                    .instanceOf(integer);
            }
            ExpressionDef value = nested;
            var def = single("NestedChecks", boolean.class, List.of(), (self, p) -> value.returning());
            assertTimeoutPreemptively(Duration.ofSeconds(20), () -> new JavaPoetSourceGenerator().write(def, new StringWriter()));
        }
    }

    @Test
    void constantIsBoxedBeforeItIsCastToAVariable() throws Exception {
        var t = TypeDef.variable("T");
        for (Object value : new Object[] {5, "abc"}) {
            for (TypeDef type : List.of(TypeDef.OBJECT, t)) {
                var constant = new ExpressionDef.Constant(type, value);
                var get = MethodDef.builder("get").addModifiers(Modifier.PUBLIC).returns(t).build((self, p) -> constant.returning());
                var call = MethodDef.builder("call").addModifiers(Modifier.PUBLIC).returns(Object.class).addParameter("p0", TypeDef.Primitive.BOOLEAN)
                    .build((self, p) -> p.getFirst().ifTrue(constant, constant).cast(t).returning());
                assertEquals(value, run(ClassDef.builder("test.VariableConstant").addModifiers(Modifier.PUBLIC).addTypeVariable(t)
                    .addMethod(get).addMethod(call).build(), true));
            }
        }
    }

    @Test
    void constantIsWrittenAsItIsWhereNoCastIsNeeded() throws IOException {
        var def = ClassDef.builder("test.Plain")
            .addMethod(MethodDef.builder("call").returns(Object.class).addParameter("flag", TypeDef.Primitive.BOOLEAN).build((self, p) ->
                StatementDef.multi(
                    self.invoke("take", TypeDef.VOID, new ExpressionDef.Constant(TypeDef.OBJECT, 5)),
                    new ExpressionDef.Constant(TypeDef.of(Number.class), 5).newLocal("number"),
                    p.getFirst().ifTrue(new ExpressionDef.Constant(TypeDef.OBJECT, 5), new ExpressionDef.Constant(TypeDef.OBJECT, 7)).returning())))
            .addMethod(MethodDef.builder("take").addParameter("value", Object.class).returns(TypeDef.VOID)
                .build((self, p) -> StatementDef.multi()))
            .build();
        assertCompiles(assertSource(def, """
            package test;

            import java.lang.Number;
            import java.lang.Object;

            class Plain {
              Object call(boolean flag) {
                this.take(5);
                Number number = 5;
                return flag ? 5 : 7;
              }

              void take(Object value) {
              }
            }
            """));
    }

    /** Overloads that tell which one a call selects. */
    public static final class Overloads {

        private Overloads() {
        }

        public static String pick(int value) {
            return "int";
        }

        public static String pick(long value) {
            return "long";
        }

        public static String pick(double value) {
            return "double";
        }

        public static String pick(char value) {
            return "char";
        }

        public static String pick(boolean value) {
            return "boolean";
        }

        public static String pick(Integer value) {
            return "Integer";
        }

        public static String pick(Number value) {
            return "Number";
        }

        public static String pick(String value) {
            return "String";
        }

        public static String pick(CharSequence value) {
            return "CharSequence";
        }

        public static String pick(Class<?> value) {
            return "Class";
        }

        public static String pick(Enum<?> value) {
            return "Enum";
        }

        public static String pick(String[] value) {
            return "String[]" + Arrays.toString(value);
        }

        public static String pick(Object value) {
            return "Object";
        }
    }
}
