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
package io.micronaut.sourcegen.python

import io.micronaut.inject.ast.ClassElement
import io.micronaut.inject.visitor.TypeElementVisitor
import io.micronaut.inject.visitor.VisitorContext
import io.micronaut.sourcegen.generator.SourceGenerators
import io.micronaut.sourcegen.model.ClassDef
import io.micronaut.sourcegen.model.ClassTypeDef
import io.micronaut.sourcegen.model.MethodDef

import javax.lang.model.element.Modifier

/**
 * Writes a class that refers to a nested type by its binary name, which only the visitor context can tell from a
 * top level type with a dollar sign in its name. Only does so for the class that the specification compiles for it.
 */
class NestedTypeByNameVisitor implements TypeElementVisitor<Object, Object> {

    static final String VISITED = "NestedTypeByName"

    @Override
    void visitClass(ClassElement element, VisitorContext context) {
        // The Java stub of the class is visited as well, with a context for Java
        if (context.language != VisitorContext.Language.PYTHON || element.simpleName != VISITED) {
            return
        }
        def generated = ClassDef.builder("${element.packageName}.${VISITED}Generated")
            .addModifiers(Modifier.PUBLIC)
            .addMethod(MethodDef.builder("identity")
                .addModifiers(Modifier.PUBLIC, Modifier.STATIC)
                .addParameter("entry", ClassTypeDef.of('java.util.Map$Entry'))
                .returns(ClassTypeDef.of('java.util.Map$Entry'))
                .build((self, parameters) -> parameters.get(0).returning()))
            .build()
        SourceGenerators.findByLanguage(context.language).orElseThrow().write(generated, context, element)
    }

    @Override
    VisitorKind getVisitorKind() {
        return VisitorKind.ISOLATING
    }
}
