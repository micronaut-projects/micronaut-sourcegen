/*
 * Copyright 2017-2027 original authors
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

import io.micronaut.sourcegen.bytecode.jdk.DiffBackends.Backend;
import io.micronaut.sourcegen.bytecode.jdk.DiffBackends.Model;
import io.micronaut.sourcegen.bytecode.jdk.DiffBackends.Result;
import io.micronaut.sourcegen.bytecode.tck.CaughtExceptionTck;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * The programs of {@link CaughtExceptionTck} with each of the four backends. Their results are given, as a backend that reads
 * the wrong exception can agree with the others.
 */
class CaughtExceptionsTest {

    @TestFactory
    Stream<DynamicTest> readsTheExceptionOfTheCatchBlockThatDeclaresIt() throws IOException {
        List<CaughtExceptionTck.Program> programs = CaughtExceptionTck.programs();
        List<Model> models = new ArrayList<>();
        for (CaughtExceptionTck.Program program : programs) {
            String name = "Caught" + models.size();
            models.add(new Model(name, program.definition("dt." + name), new Class<?>[0], List.<Object[]>of(new Object[0]), program.name()));
        }
        Map<Backend, Map<String, Result>> results = DiffBackends.runAll(models);
        return results.entrySet().stream().flatMap(backend -> models.stream().map(model -> DynamicTest.dynamicTest(
            backend.getKey() + ": " + model.description(), () -> {
                Result result = backend.getValue().get(model.name());
                assertNull(result.failure, () -> result.source);
                String outcome = result.outcomes.getFirst();
                // The name of the type, which is the one of the log in some programs, and the text
                assertEquals(programs.get(models.indexOf(model)).expected(), outcome.substring(outcome.indexOf(':') + 1), () -> outcome + "\n" + result.source);
            })));
    }
}
