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

import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.visitor.VisitorContext;
import io.micronaut.inject.writer.GeneratedFile;
import io.micronaut.sourcegen.generator.SourceGenerator;
import io.micronaut.sourcegen.generator.SourceGenerators;
import io.micronaut.sourcegen.model.ClassDef;
import io.micronaut.sourcegen.model.ClassTypeDef;
import io.micronaut.sourcegen.model.MethodDef;
import org.junit.jupiter.api.Test;

import javax.lang.model.element.Modifier;
import java.io.IOException;
import java.io.StringWriter;
import java.io.Writer;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class PythonPoetSourceGeneratorTest {

    private static final String NESTED_TYPE = "java.util.Map$Entry";

    private final PythonPoetSourceGenerator pythonGenerator = new PythonPoetSourceGenerator();

    @Test
    void isSelectedForPython() {
        SourceGenerator selected = SourceGenerators.findByLanguage(VisitorContext.Language.PYTHON).orElseThrow();

        assertInstanceOf(PythonPoetSourceGenerator.class, selected);
        assertEquals(VisitorContext.Language.PYTHON, pythonGenerator.getLanguage());
    }

    @Test
    void writesTheSourceOfTheJavaGenerator() throws IOException {
        StringWriter python = new StringWriter();
        StringWriter java = new StringWriter();

        pythonGenerator.write(classWithNestedType(), python);
        new JavaPoetSourceGenerator().write(classWithNestedType(), java);

        assertTrue(python.toString().contains("public class Entries"), python::toString);
        assertEquals(java.toString(), python.toString());
    }

    @Test
    void resolvesATypeKnownByNameWithTheVisitorContext() throws IOException {
        StringWriter source = new StringWriter();
        GeneratedFile generatedFile = mock(GeneratedFile.class);
        doAnswer(invocation -> {
            GeneratedFile.ThrowingConsumer<Writer> consumer = invocation.getArgument(0);
            consumer.accept(source);
            return null;
        }).when(generatedFile).write(any());
        ClassElement map = mock(ClassElement.class);
        when(map.getName()).thenReturn("java.util.Map");
        when(map.getPackageName()).thenReturn("java.util");
        ClassElement entry = mock(ClassElement.class);
        when(entry.getName()).thenReturn(NESTED_TYPE);
        when(entry.isInner()).thenReturn(true);
        when(entry.getEnclosingType()).thenReturn(Optional.of(map));
        VisitorContext context = mock(VisitorContext.class);
        when(context.visitGeneratedSourceFile("example", "Entries")).thenReturn(Optional.of(generatedFile));
        when(context.getClassElement(NESTED_TYPE)).thenReturn(Optional.of(entry));

        pythonGenerator.write(classWithNestedType(), context, false);

        assertTrue(source.toString().contains("import java.util.Map;"), source::toString);
        assertTrue(source.toString().contains("Map.Entry identity(Map.Entry entry)"), source::toString);
    }

    private static ClassDef classWithNestedType() {
        return ClassDef.builder("example.Entries")
            .addModifiers(Modifier.PUBLIC)
            .addMethod(MethodDef.builder("identity")
                .addModifiers(Modifier.PUBLIC, Modifier.STATIC)
                .addParameter("entry", ClassTypeDef.of(NESTED_TYPE))
                .returns(ClassTypeDef.of(NESTED_TYPE))
                .build((self, parameters) -> parameters.get(0).returning()))
            .build();
    }
}
