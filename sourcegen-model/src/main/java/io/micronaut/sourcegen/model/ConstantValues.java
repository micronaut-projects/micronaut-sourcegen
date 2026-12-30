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

import org.jspecify.annotations.Nullable;

/**
 * The values of the {@link ExpressionDef.Constant constants} of the model.
 */
final class ConstantValues {

    private ConstantValues() {
    }

    /**
     * The value of a constant as one of its type, so that every backend writes the same: a number or a character of a
     * numeric primitive, or of the box of one, is converted as the JVM converts it. The value of an {@code int} of
     * {@code 'a'} is 97, that of a {@code byte} of 300 is 44.
     *
     * @param type  The type of the constant
     * @param value The value
     * @return The value converted to the type, or the value itself where the type or the value is not numeric
     */
    static @Nullable Object convert(TypeDef type, @Nullable Object value) {
        Number number;
        if (value instanceof Character character) {
            number = (int) character;
        } else if (value instanceof Number aNumber) {
            number = aNumber;
        } else {
            // Before the type is unboxed: the constants of TypeDef.Primitive are created before its table of boxes is
            return value;
        }
        if (!(TypeDef.Primitive.unboxIfPossible(TypeOperations.unwrap(type)) instanceof TypeDef.Primitive primitive)) {
            return value;
        }
        return switch (primitive.name()) {
            case "byte" -> number.byteValue();
            case "short" -> number.shortValue();
            case "char" -> (char) number.intValue();
            case "int" -> number.intValue();
            case "long" -> number.longValue();
            case "float" -> number.floatValue();
            case "double" -> number.doubleValue();
            default -> value;
        };
    }
}
