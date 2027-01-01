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

import io.micronaut.sourcegen.model.AnnotationDef;
import io.micronaut.sourcegen.model.ClassTypeDef;
import io.micronaut.sourcegen.model.ExpressionDef;
import io.micronaut.sourcegen.model.TypeDef;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static io.micronaut.sourcegen.bytecode.jdk.DiffModels.*;
import static io.micronaut.sourcegen.model.ExpressionDef.constant;

/**
 * The constants each backend used to convert in its own way: a number or a character of another class than the type of
 * the constant, a value of a subtype of it, and the strings and characters a source file cannot hold as they are.
 */
final class DiffConstants {

    private DiffConstants() {
    }

    static void generate(DiffModels m) {
        numbers(m);
        supertypes(m);
        results(m);
        annotated(m);
        switchKeys(m);
        texts(m);
        recipeMarkers(m);
    }

    static void numbers(DiffModels m) {
        List<Ty> types = new ArrayList<>(NUMERIC);
        types.addAll(List.of(INTEGER, LONG_W, CHAR_W, DOUBLE_W));
        for (Ty t : types) {
            for (Object value : List.of('a', '\uffff', 300, 3_000_000_000L, -2.7f, 1e300)) {
                ExpressionDef.Constant c = new ExpressionDef.Constant(t.def(), value);
                String id = "constant " + t + " of " + value.getClass().getSimpleName() + " " + value;
                m.add(id, t, List.of(), (self, p) -> c.returning());
                m.add(id + " as Object", OBJECT, List.of(), (self, p) -> c.cast(TypeDef.OBJECT).returning());
                m.add(id + " as double", DOUBLE, List.of(), (self, p) -> c.cast(TypeDef.Primitive.DOUBLE).returning());
                m.add(id + " concat", STRING, List.of(), (self, p) -> constant("r=").stringConcat(c).returning());
                m.add(id + " hashCode", INT, List.of(), (self, p) -> c.invokeHashCode().returning());
            }
        }
    }

    /** Constants typed as a supertype of their value: a {@code Long} typed as an {@code Object} is still a {@code Long}. */
    static void supertypes(DiffModels m) {
        List<Object> values = List.of("abc", "a\r\nb $x\n", 'c', '\'', true, 5, Integer.MIN_VALUE, 5L, -5L, Long.MIN_VALUE,
            1.5f, Float.NaN, 2.0, -0.0, Double.NEGATIVE_INFINITY, (byte) -5, (short) 5,
            String.class, Integer.class, int.class, void.class, int[][].class, Map.Entry.class, TypeDef.of(Integer.class), TypeDef.VOID,
            Thread.State.NEW, new byte[]{1, -2}, new long[][]{{1L}, {-2L}}, new String[][]{{"a"}, {"$b", "c"}},
            new Object[]{"a", 'c', 1L, (byte) 3, String.class, Thread.State.NEW, new int[]{4}, null}, new String[]{"a", null});
        Ty variable = new Ty("T", TypeDef.variable("T"), Object.class, List.of());
        for (Ty t : List.of(OBJECT, NUMBER, CHAR_SEQ, COMPARABLE, OBJECT_ARRAY, variable)) {
            for (Object value : values) {
                // A type of the model is written as its class
                if (t.cls().isInstance(value instanceof TypeDef ? Object.class : value)) {
                    supertype(m, t, value);
                }
            }
        }
    }

    private static void supertype(DiffModels m, Ty t, Object value) {
        ExpressionDef.Constant c = new ExpressionDef.Constant(t.def(), value);
        boolean array = value.getClass().isArray();
        String id = "constant " + t + " of " + value.getClass().getSimpleName() + (array ? "" : " " + value);
        m.add(id, OBJECT, List.of(), (self, p) -> c.returning());
        m.add(id + " getClass", OBJECT, List.of(), (self, p) -> c.invokeGetClass().returning());
        m.add(id + " in array", OBJECT, List.of(), (self, p) -> TypeDef.OBJECT.array().instantiate(c).returning());
        m.add(id + " equals parameter", BOOLEAN, List.of(OBJECT), (self, p) -> p.get(0).equalsStructurally(c).returning());
        m.add(id + " instanceof Integer", BOOLEAN, List.of(), (self, p) -> c.instanceOf(ClassTypeDef.of(Integer.class)).returning());
        // Compared with constants of other classes than its own, which Kotlin does not compare as they are
        for (Object other : List.of("abc", 5, 5L, Float.NaN, 0.0)) {
            ExpressionDef.Constant o = new ExpressionDef.Constant(TypeDef.OBJECT, other);
            String with = other.getClass().getSimpleName();
            m.add(id + " equals " + with, BOOLEAN, List.of(), (self, p) -> c.equalsStructurally(o).returning());
            if (!(other instanceof Float || other instanceof Double)) {
                m.add(id + " same as " + with, BOOLEAN, List.of(), (self, p) -> c.equalsReferentially(o).returning());
            }
        }
        if (!array) {
            // The text and the hash code of an array are those of its identity
            m.add(id + " concat", STRING, List.of(), (self, p) -> constant("r=").stringConcat(c).returning());
        }
        if (value instanceof Number) {
            // Converted to the primitive, which a number is unboxed to
            m.add(id + " returned as long", LONG, List.of(), (self, p) -> c.returning());
            m.add(id + " passed as long", STRING, List.of(), (self, p) ->
                ClassTypeDef.of(Long.class).invokeStatic("toHexString", List.of(TypeDef.Primitive.LONG), TypeDef.STRING, c).returning());
        }
        if (value instanceof Number || value instanceof String) {
            m.add(id + " hashCode", INT, List.of(), (self, p) -> c.invokeHashCode().returning());
            m.add(id + " as its class", OBJECT, List.of(), (self, p) -> c.cast(TypeDef.of(value.getClass())).returning());
            // The parameter is compared as the box it is cast to: with the value, which can be a NaN, and with others
            Ty argument = new Ty("Object", TypeDef.OBJECT, Object.class, List.of(value, 0.0, "s"));
            m.add(id + " equals cast parameter", BOOLEAN, List.of(argument), (self, p) ->
                p.get(0).cast(TypeDef.of(value.getClass())).equalsStructurally(c).returning());
        }
    }

    /**
     * Conditionals and switches of two constants typed as a supertype: the literal of one result tells the type of the
     * expression no more than the other. Java promotes two numbers returned as they are, which no bytecode writer does.
     */
    static void results(DiffModels m) {
        // KotlinPoet groups the digits of a number of more than three
        List<Object> values = List.of(1000, -5, 6L, 2.5f, 2.5, (byte) 3, (short) 4, "abc", 'c');
        for (Ty t : List.of(OBJECT, NUMBER, COMPARABLE)) {
            for (Object value : values) {
                for (Object other : values) {
                    if (t.cls().isInstance(value) && t.cls().isInstance(other)) {
                        results(m, t, value, other);
                    }
                }
            }
        }
    }

    private static void results(DiffModels m, Ty t, Object value, Object other) {
        ExpressionDef.Constant first = new ExpressionDef.Constant(t.def(), value);
        ExpressionDef.Constant second = new ExpressionDef.Constant(t.def(), other);
        String id = " " + t + " of " + value.getClass().getSimpleName() + " " + value + " or "
            + other.getClass().getSimpleName() + " " + other;
        m.add("conditional" + id + " getClass", OBJECT, List.of(BOOLEAN), (self, p) ->
            p.get(0).isTrue().doIfElse(first, second).invokeGetClass().returning());
        m.add("conditional" + id + " hashCode", INT, List.of(BOOLEAN), (self, p) ->
            p.get(0).isTrue().doIfElse(first, second).invokeHashCode().returning());
        m.add("conditional" + id + " or null equals", BOOLEAN, List.of(BOOLEAN), (self, p) ->
            p.get(0).isTrue().doIfElse(first, ExpressionDef.nullValue()).equalsStructurally(second).returning());
        m.add("switch" + id + " getClass", OBJECT, List.of(INT), (self, p) ->
            p.get(0).asExpressionSwitch(TypeDef.OBJECT, Map.of(constant(7), first), second).invokeGetClass().returning());
        if (value instanceof Number && other instanceof Number) {
            m.add("conditional" + id + " returned as int", INT, List.of(BOOLEAN), (self, p) ->
                p.get(0).isTrue().doIfElse(first, second).returning());
            m.add("nested conditional" + id + " returned as int", INT, List.of(BOOLEAN, BOOLEAN), (self, p) ->
                p.get(0).isTrue().doIfElse(p.get(1).isTrue().doIfElse(first, first), second).returning());
            m.add("conditional" + id + " returned as byte", BYTE, List.of(BOOLEAN), (self, p) ->
                p.get(0).isTrue().doIfElse(first, second).returning());
            m.add("conditional" + id + " passed as long", STRING, List.of(BOOLEAN), (self, p) ->
                ClassTypeDef.of(Long.class).invokeStatic("toHexString", List.of(TypeDef.Primitive.LONG), TypeDef.STRING,
                    p.get(0).isTrue().doIfElse(first, second)).returning());
        }
    }

    static void annotated(DiffModels m) {
        var annotation = AnnotationDef.builder(DiffTypeAnnotation.class).build();
        for (Ty t : List.of(INT, LONG, CHAR, BYTE, DOUBLE, INTEGER, LONG_W)) {
            ExpressionDef.Constant c = new ExpressionDef.Constant((TypeDef) t.def().annotated(annotation), 'a');
            m.add("constant annotated " + t, t, List.of(), (self, p) -> c.returning());
            m.add("constant annotated " + t + " as Object", OBJECT, List.of(), (self, p) -> c.cast(TypeDef.OBJECT).returning());
            m.add("constant annotated " + t + " concat", STRING, List.of(), (self, p) -> constant("r=").stringConcat(c).returning());
        }
        TypeDef component = (TypeDef) TypeDef.Primitive.BYTE.annotated(annotation);
        TypeDef.Array array = component.array();
        // Declared as the array too, which the literal has to be one of
        for (Ty t : List.of(OBJECT, new Ty("byte[]", array, byte[].class, List.of()))) {
            m.add("constant array of annotated byte as " + t, t, List.of(), (self, p) ->
                new ExpressionDef.Constant(array, new byte[]{1, -2}).returning());
            m.add("new array of annotated byte as " + t, t, List.of(), (self, p) ->
                array.instantiate(TypeDef.Primitive.BYTE.constant(1), TypeDef.Primitive.BYTE.constant(-2)).returning());
            m.add("sized array of annotated byte as " + t, t, List.of(), (self, p) -> array.instantiate(2).returning());
        }
    }

    static void switchKeys(DiffModels m) {
        switchKey(m, BYTE, 300, (byte) 44);
        switchKey(m, INT, 'a', 97);
        switchKey(m, INT, 5L, 5);
        switchKey(m, CHAR, 97, 'a');
    }

    private static void switchKey(DiffModels m, Ty t, Object value, Object matched) {
        m.add("switch key " + t + " of " + value.getClass().getSimpleName() + " " + value, STRING, List.of(t), (self, p) ->
                p.get(0).asExpressionSwitch(TypeDef.STRING, Map.of(new ExpressionDef.Constant(t.def(), value), constant("hit")),
                    constant("miss")).returning(),
            List.of(new Object[]{matched}, new Object[]{t.samples().get(1)}));
    }

    static void texts(DiffModels m) {
        for (String text : List.of("a\ud800b", "\udc00", "\ud83d\ude00", "$x\n\ud800\u00b7\u2662 \"\\'\n", "a\r\nb\rc\n", "\u00b7\u2662")) {
            m.add("constant String of " + text, STRING, List.of(), (self, p) -> constant(text).returning());
            m.add("constant String[] of " + text, OBJECT, List.of(), (self, p) -> constant(new String[]{text}).returning());
        }
        for (char c : new char[]{'\ud800', '\u00b7', '\u2662'}) {
            m.add("constant char of " + c, CHAR, List.of(), (self, p) -> constant(c).returning());
        }
    }

    /** Concatenates the characters the bytecode writers have to keep out of the recipe of the concatenation. */
    static void recipeMarkers(DiffModels m) {
        for (int marker : new int[]{1, 2}) {
            ExpressionDef.Constant c = new ExpressionDef.Constant(TypeDef.Primitive.CHAR, marker);
            String text = "a" + (char) marker + "b";
            m.add("concat parameter and char " + marker, STRING, List.of(STRING), (self, p) -> p.get(0).stringConcat(c).returning());
            m.add("concat char " + marker + " and parameter", STRING, List.of(INT), (self, p) -> constant("").stringConcat(c).stringConcat(p.get(0)).returning());
            m.add("concat parameters around a String of char " + marker, STRING, List.of(STRING, INT), (self, p) ->
                p.get(0).stringConcat(constant(text)).stringConcat(p.get(1)).stringConcat(c).returning());
        }
    }
}
