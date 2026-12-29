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
package io.micronaut.sourcegen;

import io.micronaut.core.annotation.Internal;
import io.micronaut.sourcegen.generator.CompiledConstants;
import io.micronaut.sourcegen.generator.GenerationScope;
import io.micronaut.sourcegen.model.ClassDef;
import io.micronaut.sourcegen.model.EnumDef;
import io.micronaut.sourcegen.model.ExpressionDef;
import io.micronaut.sourcegen.model.FieldDef;
import io.micronaut.sourcegen.model.ObjectDef;
import io.micronaut.sourcegen.model.TypeDef;
import io.micronaut.sourcegen.model.VariableDef;
import org.jspecify.annotations.Nullable;

import javax.lang.model.element.Modifier;
import java.util.List;
import java.util.function.Function;

/**
 * The value of a constant variable a qualified name reads (JLS 4.12.4): a {@code static final} field of a primitive
 * type or {@code String} initialized with a constant expression, which javac folds into the expressions that read it,
 * so that a loop over it cannot complete.
 *
 * @since 2.3
 */
@Internal
final class JavaConstantFields {

    private JavaConstantFields() {
    }

    /**
     * @param field     The static field
     * @param evaluator Evaluates the initializer of a generated field as a constant expression
     * @param scope     The scope of the file being written, whose definitions declare a generated field and whose
     *                  context looks up a field only the compiler knows
     * @return The value the field is a constant variable of, or {@code null} where it is none
     */
    @Nullable
    static Object valueOf(VariableDef.StaticField field, Function<ExpressionDef, @Nullable Object> evaluator,
                          GenerationScope scope) {
        ObjectDef definition = scope.definitionOf(field.ownerType());
        if (definition != null) {
            return generatedValue(definition, field.name(), evaluator);
        }
        return CompiledConstants.valueOf(field, scope);
    }

    @Nullable
    private static Object generatedValue(ObjectDef definition, String name, Function<ExpressionDef, @Nullable Object> evaluator) {
        List<FieldDef> fields = switch (definition) {
            case ClassDef classDef -> classDef.getFields();
            case EnumDef enumDef -> enumDef.getFields();
            default -> List.of();
        };
        for (FieldDef field : fields) {
            if (field.getName().equals(name) && field.getModifiers().containsAll(List.of(Modifier.STATIC, Modifier.FINAL))
                && (field.getType().isPrimitive() || TypeDef.STRING.equals(field.getType()))) {
                return field.getInitializer().map(evaluator).orElse(null);
            }
        }
        return null;
    }
}
