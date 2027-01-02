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
package io.micronaut.sourcegen.model;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Which catch block an exception variable belongs to.
 */
class ExceptionVarTest {

    private static final ClassTypeDef TYPE = ClassTypeDef.of(IllegalStateException.class);
    private static final StatementDef EMPTY = StatementDef.multi();

    @Test
    void eachCatchBlockDeclaresAVariableOfItsOwn() {
        List<VariableDef.ExceptionVar> given = new ArrayList<>();
        StatementDef.Try aTry = StatementDef.doTry(EMPTY)
            .doCatch(TYPE, exception -> {
                given.add(exception);
                return EMPTY;
            })
            .doCatch(IllegalStateException.class, exception -> {
                given.add(exception);
                return EMPTY;
            });

        assertSame(given.get(0), aTry.catches().get(0).variable());
        assertSame(given.get(1), aTry.catches().get(1).variable());
        assertEquals(TYPE, given.getFirst().type());
        assertTrue(given.getFirst().isSameVariable(given.getFirst()));
        assertFalse(given.get(0).isSameVariable(given.get(1)));
        assertNotEquals(given.get(0), given.get(1));
        assertEquals(aTry.catches(), aTry.doFinally(EMPTY).catches());
    }

    @Test
    void aVariableWithoutAnIdentityIsKnownByItsTypeAlone() {
        VariableDef.ExceptionVar variable = new VariableDef.ExceptionVar(TYPE);

        assertNull(variable.identity());
        assertEquals(new VariableDef.ExceptionVar(TYPE), variable);
        assertFalse(variable.isSameVariable(variable));
        assertFalse(variable.isSameVariable(new VariableDef.ExceptionVar(TYPE, "outer")));
        assertFalse(new VariableDef.ExceptionVar(TYPE, "outer").isSameVariable(variable));
        assertEquals(variable, new StatementDef.Try.Catch(TYPE, EMPTY).variable());
        assertEquals(new StatementDef.Try.Catch(TYPE, EMPTY), new StatementDef.Try.Catch(TYPE, EMPTY));
    }

    @Test
    void aCatchBlockDeclaresAVariableOfItsType() {
        var variable = new VariableDef.ExceptionVar(ClassTypeDef.of(SQLException.class), "sql");
        ClassTypeDef other = ClassTypeDef.of(IOException.class);

        assertEquals("The variable of a catch of java.io.IOException cannot be one of java.sql.SQLException",
            assertThrows(IllegalArgumentException.class, () -> new StatementDef.Try.Catch(other, EMPTY, variable)).getMessage());
        // The types need not be the same definition
        assertSame(variable, new StatementDef.Try.Catch(ClassTypeDef.of("java.sql.SQLException"), EMPTY, variable).variable());
    }

    @Test
    void anIdentityCanBeGivenByHand() {
        assertTrue(new VariableDef.ExceptionVar(TYPE, "outer").isSameVariable(new VariableDef.ExceptionVar(TYPE, "outer")));
        assertFalse(new VariableDef.ExceptionVar(TYPE, "outer").isSameVariable(new VariableDef.ExceptionVar(TYPE, "inner")));
    }
}
