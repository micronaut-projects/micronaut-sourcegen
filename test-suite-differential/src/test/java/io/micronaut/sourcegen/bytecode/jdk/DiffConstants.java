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
import io.micronaut.sourcegen.model.ExpressionDef;
import io.micronaut.sourcegen.model.TypeDef;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static io.micronaut.sourcegen.bytecode.jdk.DiffModels.*;
import static io.micronaut.sourcegen.model.ExpressionDef.constant;

/**
 * The constants each backend used to convert in its own way: a number or a character of another class than the type of
 * the constant, and the strings and characters a source file cannot hold as they are.
 */
final class DiffConstants {

    private DiffConstants() {
    }

    static void generate(DiffModels m) {
        numbers(m);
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
