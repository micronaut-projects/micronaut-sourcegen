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
package io.micronaut.sourcegen.model;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.math.BigDecimal;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

/**
 * The value of a constant is one of its type, whatever the class of the value it is created with.
 */
class ConstantValueTest {

    @ParameterizedTest(name = "{0} of {1}")
    @MethodSource("convertedValues")
    void numericValueIsConvertedToTheType(TypeDef.Primitive type, Object value, Object expected) {
        assertEquals(expected, type.constant(value).value());
        assertEquals(expected, new ExpressionDef.Constant(type.wrapperType(), value).value());
        assertEquals(expected, new ExpressionDef.Constant(type.annotated(AnnotationDef.builder(Deprecated.class).build()), value).value());
    }

    static Stream<Arguments> convertedValues() {
        return Stream.of(
            Arguments.of(TypeDef.Primitive.INT, 'a', 97),
            Arguments.of(TypeDef.Primitive.INT, 3_000_000_000L, (int) 3_000_000_000L),
            Arguments.of(TypeDef.Primitive.INT, 1e10, (int) 1e10),
            Arguments.of(TypeDef.Primitive.INT, new BigDecimal("300.7"), 300),
            Arguments.of(TypeDef.Primitive.BYTE, 300, (byte) 300),
            Arguments.of(TypeDef.Primitive.BYTE, 1e10, (byte) 1e10),
            Arguments.of(TypeDef.Primitive.SHORT, '\uffff', (short) -1),
            Arguments.of(TypeDef.Primitive.LONG, 'a', 97L),
            Arguments.of(TypeDef.Primitive.CHAR, 97, 'a'),
            Arguments.of(TypeDef.Primitive.CHAR, -1, '\uffff'),
            Arguments.of(TypeDef.Primitive.FLOAT, 0.1, 0.1f),
            Arguments.of(TypeDef.Primitive.DOUBLE, 0.1f, (double) 0.1f),
            Arguments.of(TypeDef.Primitive.DOUBLE, 'a', 97.0)
        );
    }

    @Test
    void valueOfAnotherTypeIsKept() {
        Long boxed = 3_000_000_000L;
        assertSame(boxed, new ExpressionDef.Constant(TypeDef.OBJECT, boxed).value());
        assertSame(boxed, new ExpressionDef.Constant(TypeDef.of(Number.class), boxed).value());
        assertEquals("1", new ExpressionDef.Constant(TypeDef.Primitive.INT_WRAPPER, "1").value());
        assertNull(new ExpressionDef.Constant(TypeDef.Primitive.INT_WRAPPER, null).value());
        assertEquals(true, TypeDef.Primitive.BOOLEAN.constant(true).value());
    }
}
