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
package io.micronaut.sourcegen.bytecode.core;

import io.micronaut.core.annotation.Internal;
import io.micronaut.sourcegen.model.ClassDef;
import io.micronaut.sourcegen.model.ClassTypeDef;
import io.micronaut.sourcegen.model.ExpressionDef;
import io.micronaut.sourcegen.model.FieldDef;
import io.micronaut.sourcegen.model.ObjectDef;
import io.micronaut.sourcegen.model.StatementDef;
import io.micronaut.sourcegen.model.TypeDef;
import io.micronaut.sourcegen.model.TypeHierarchy;
import org.jspecify.annotations.Nullable;

import javax.lang.model.element.Modifier;
import java.lang.constant.ConstantDesc;

/**
 * The fields both bytecode writers write with a {@code ConstantValue} attribute, as javac writes a constant variable
 * (JLS 4.12.4): the JVM assigns them, so the static initializer does not, and code compiled against the class can name
 * them in an annotation or a {@code case} label.
 *
 * @since 2.3
 */
@Internal
public final class ConstantFields {

    private ConstantFields() {
    }

    /**
     * Whether a field gets its value from a {@code ConstantValue} attribute, and must not be assigned by the static
     * initializer.
     *
     * @param objectDef The definition declaring the field
     * @param field     The field
     * @return true if the field has a {@link #constantValue(ObjectDef, FieldDef) constant value}
     */
    public static boolean isConstant(ObjectDef objectDef, FieldDef field) {
        return constantValue(objectDef, field) != null;
    }

    /**
     * The value of the {@code ConstantValue} attribute of a field: of one that is {@code static} and {@code final}, of a
     * primitive type or {@code String}, and initialized with a constant. It is the value the static initializer would
     * assign, converted to the type of the field. A field that the static initializer of the model assigns again, which
     * the JVM accepts though Java does not, has none: code compiled against the class would inline the first value.
     *
     * @param objectDef The definition declaring the field
     * @param field     The field
     * @return The value, an {@link Integer} for a {@code boolean}, {@code byte}, {@code short} and {@code char} as in
     * the class file, or {@code null} if the field has no such attribute
     */
    public static @Nullable ConstantDesc constantValue(ObjectDef objectDef, FieldDef field) {
        if (!field.getModifiers().contains(Modifier.STATIC) || !field.getModifiers().contains(Modifier.FINAL)
            || !(field.getInitializer().orElse(null) instanceof ExpressionDef.Constant constant)
            || objectDef instanceof ClassDef classDef && assigns(classDef.getStaticInitializer(), field)) {
            return null;
        }
        Object value = constant.value();
        TypeDef type = TypeHierarchy.unwrap(field.getType());
        if (type instanceof TypeDef.Primitive primitive) {
            if (value instanceof Boolean bool) {
                return primitive.equals(TypeDef.Primitive.BOOLEAN) ? Integer.valueOf(bool ? 1 : 0) : null;
            }
            // The type of the constant wins over the class of its value: a byte that holds 300 is 44
            return TypeHierarchy.unwrap(constant.type()) instanceof TypeDef.Primitive declared
                ? converted(converted(value, declared), primitive)
                : converted(value, primitive);
        }
        return value instanceof String string && type instanceof ClassTypeDef classType
            && classType.getName().equals(String.class.getName()) ? string : null;
    }

    /**
     * Whether a statement, or one nested in it, assigns a static field of the name of the field.
     */
    private static boolean assigns(@Nullable StatementDef statement, FieldDef field) {
        return switch (statement) {
            case StatementDef.PutStaticField put -> put.field().name().equals(field.getName());
            case StatementDef.Multi multi -> multi.statements().stream().anyMatch(child -> assigns(child, field));
            case StatementDef.If anIf -> assigns(anIf.statement(), field);
            case StatementDef.IfElse ifElse -> assigns(ifElse.statement(), field) || assigns(ifElse.elseStatement(), field);
            case StatementDef.While aWhile -> assigns(aWhile.statement(), field);
            case StatementDef.Synchronized aSynchronized -> assigns(aSynchronized.statement(), field);
            case StatementDef.Switch aSwitch -> assigns(aSwitch.defaultCase(), field)
                || aSwitch.cases().values().stream().anyMatch(child -> assigns(child, field));
            case StatementDef.Try aTry -> assigns(aTry.statement(), field) || assigns(aTry.finallyStatement(), field)
                || aTry.catches().stream().anyMatch(aCatch -> assigns(aCatch.statement(), field));
            case null, default -> false;
        };
    }

    /**
     * A number or a character converted to a primitive type as the JVM converts it.
     *
     * @return The converted value as the class file holds it, or {@code null} where the value or the type is not numeric
     */
    private static @Nullable ConstantDesc converted(@Nullable Object value, TypeDef.Primitive target) {
        Number number;
        if (value instanceof Character character) {
            number = (int) character;
        } else if (value instanceof Number aNumber) {
            number = aNumber;
        } else {
            return null;
        }
        return switch (target.name()) {
            case "byte" -> (int) number.byteValue();
            case "short" -> (int) number.shortValue();
            case "char" -> (int) (char) number.intValue();
            case "int" -> number.intValue();
            case "long" -> number.longValue();
            case "float" -> number.floatValue();
            case "double" -> number.doubleValue();
            default -> null;
        };
    }
}
