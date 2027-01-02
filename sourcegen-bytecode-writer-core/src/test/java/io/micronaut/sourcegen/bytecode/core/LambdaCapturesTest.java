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
package io.micronaut.sourcegen.bytecode.core;

import io.micronaut.sourcegen.model.ClassTypeDef;
import io.micronaut.sourcegen.model.ExpressionDef;
import io.micronaut.sourcegen.model.MethodDef;
import io.micronaut.sourcegen.model.StatementDef;
import io.micronaut.sourcegen.model.TypeDef;
import io.micronaut.sourcegen.model.VariableDef;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * What a lambda captures: the variables read from around it, and none its body declares.
 */
class LambdaCapturesTest {

    private static final VariableDef.Local OUTER = new VariableDef.Local("outer", TypeDef.STRING);
    private static final VariableDef.Local OWN = new VariableDef.Local("own", TypeDef.STRING);
    private static final ExpressionDef CONDITION = ExpressionDef.trueValue();
    private static final StatementDef DECLARE = OWN.defineAndAssign(ExpressionDef.constant("a"));

    @Test
    void capturesTheVariablesAroundTheLambdaInTheOrderTheyAreRead() {
        var self = new VariableDef.This();
        var parameter = new VariableDef.MethodParameter("parameter", TypeDef.STRING);
        assertEquals(List.of(parameter, self, OUTER),
            captures(parameter.stringConcat(self.field("name", TypeDef.STRING)).stringConcat(OUTER).stringConcat(parameter).returning()));
    }

    @Test
    void leavesOutTheParametersOfTheLambda() {
        var method = MethodDef.builder("apply").addParameter("value", TypeDef.STRING).returns(TypeDef.STRING)
            .build((self, p) -> p.getFirst().stringConcat(OUTER).returning());
        assertEquals(List.of(OUTER), variables(LambdaCaptures.of(method, new CaughtExceptions<>(List.of(), List.of()))));
    }

    @Test
    void aLocalIsDeclaredPastTheValueItIsGiven() {
        assertEquals(List.of(), captures(DECLARE, OWN.assign(OWN), OWN.returning()));
        assertEquals(List.of(OUTER), captures(OWN.defineAndAssign(OUTER), OWN.returning()));
    }

    @Test
    void aBlockKeepsItsLocalsToItself() {
        StatementDef block = StatementDef.multi(DECLARE, OWN.assign(OUTER));
        for (StatementDef statement : List.of(
            new StatementDef.If(CONDITION, block),
            new StatementDef.IfElse(CONDITION, block, block),
            new StatementDef.While(CONDITION, block),
            new StatementDef.Synchronized(OUTER, block),
            StatementDef.doTry(block).doCatch(Exception.class, exception -> block).doFinally(block),
            ExpressionDef.constant(1).asStatementSwitch(TypeDef.STRING, Map.of(ExpressionDef.constant(1), block), block))) {
            assertEquals(List.of(OUTER), captures(statement), statement.getClass().getSimpleName());
            assertEquals(List.of(OUTER, OWN), captures(statement, OWN.returning()), statement.getClass().getSimpleName());
        }
    }

    @Test
    void readsTheBlocksOfASwitchExpression() {
        var block = new ExpressionDef.SwitchYieldCase(TypeDef.STRING, StatementDef.multi(DECLARE, OWN.stringConcat(OUTER).returning()));
        assertEquals(List.of(OUTER), captures(
            ExpressionDef.constant(1).asExpressionSwitch(TypeDef.STRING, Map.of(ExpressionDef.constant(1), block), block).returning()));
    }

    @Test
    void capturesTheExceptionCaughtAroundTheLambdaAndNotItsOwn() {
        var caught = new VariableDef.ExceptionVar(ClassTypeDef.of(Exception.class));
        StatementDef own = StatementDef.doTry(DECLARE).doCatch(Exception.class, ExpressionDef::returning);
        assertEquals(List.of(), captures(own));
        assertEquals(List.of(caught), captures(own, caught.returning()));
        // In a catch block for another type it is not the exception of the block, unless there is none of its type around the lambda
        StatementDef other = StatementDef.doTry(DECLARE)
            .doCatch(IllegalStateException.class, exception -> StatementDef.multi(exception.newLocal("other"), caught.returning()));
        assertEquals(List.of(caught), variables(capturesIn(List.of(caught), other)));
        assertEquals(List.of(caught), variables(capturesIn(List.of(new VariableDef.ExceptionVar(ClassTypeDef.of(RuntimeException.class))), other)));
        assertEquals(List.of(), variables(capturesIn(List.of(new VariableDef.ExceptionVar(ClassTypeDef.of(Error.class))), other)));
        assertEquals(List.of(), captures(other));
    }

    @Test
    void capturesAnExceptionOfEachType() {
        var outer = new VariableDef.ExceptionVar(ClassTypeDef.of(IllegalStateException.class));
        var inner = new VariableDef.ExceptionVar(ClassTypeDef.of(IllegalArgumentException.class));
        assertEquals(List.of(outer, inner), captures(outer.newLocal("first"), inner.newLocal("second"), outer.returning()));
    }

    @Test
    void capturesTheExceptionsOfOneTypeCaughtAroundTheLambdaByTheirIdentities() {
        var type = ClassTypeDef.of(IllegalStateException.class);
        var outer = new VariableDef.ExceptionVar(type, "outer");
        var inner = new VariableDef.ExceptionVar(type, "inner");
        var byType = new VariableDef.ExceptionVar(type);
        // In a catch block of the lambda for the same type, which reads its own exception by the variable and by the type
        StatementDef body = StatementDef.doTry(DECLARE).doCatch(type, own -> StatementDef.multi(
            inner.newLocal("first"), own.newLocal("second"), outer.newLocal("third"), byType.newLocal("fourth"), inner.newLocal("fifth")));
        assertEquals(List.of(inner, outer), variables(capturesIn(List.of(outer, inner), body)));
        // And past it, where the type is that of an exception around the lambda
        assertEquals(List.of(
                new LambdaCaptures.Capture("/exception-java-lang-IllegalStateException", inner),
                new LambdaCaptures.Capture("/exception-java-lang-IllegalStateException-2", outer),
                new LambdaCaptures.Capture("/exception-java-lang-IllegalStateException-3", byType)),
            capturesIn(List.of(outer, inner), body, byType.returning()));
    }

    @Test
    void readsAnExceptionWhoseCatchBlockIsNotKnownByItsType() {
        var type = ClassTypeDef.of(IllegalStateException.class);
        var unknown = new VariableDef.ExceptionVar(type, "unknown");
        // A catch block built without a variable, or rebuilt without it, declares the exception of its type
        assertEquals(List.of(), captures(
            new StatementDef.Try(DECLARE, List.of(new StatementDef.Try.Catch(type, unknown.returning())), null)));
        assertEquals(List.of(new VariableDef.ExceptionVar(type)), captures(unknown.returning()));
    }

    @Test
    void capturesWhatALambdaInTheLambdaReadsFromAroundBoth() {
        var inner = TypeDef.parameterized(Supplier.class, TypeDef.STRING).getLambda().implement((self, p) -> OWN.stringConcat(OUTER).returning());
        assertEquals(List.of(OUTER), captures(DECLARE, inner.returning()));
    }

    @Test
    void namesTheParametersThatPassTheCapturedVariables() {
        assertEquals("own", LambdaCaptures.nameOf(OWN));
        assertEquals("parameter", LambdaCaptures.nameOf(new VariableDef.MethodParameter("parameter", TypeDef.STRING)));
        assertEquals(LambdaCaptures.THIS, LambdaCaptures.nameOf(new VariableDef.This()));
        assertEquals(LambdaCaptures.SUPER, LambdaCaptures.nameOf(new VariableDef.This().superRef()));
        assertNull(LambdaCaptures.nameOf(new VariableDef.ExceptionVar(ClassTypeDef.of(Exception.class))));
        assertNull(LambdaCaptures.nameOf(OWN.field("name", TypeDef.STRING)));
        assertNull(LambdaCaptures.nameOf(ClassTypeDef.of(String.class).getStaticField("name", TypeDef.STRING)));
    }

    @Test
    void writesTheParametersWithNamesAClassFileAllows() {
        assertEquals("this", LambdaCaptures.writtenName(LambdaCaptures.THIS));
        assertEquals("super", LambdaCaptures.writtenName(LambdaCaptures.SUPER));
        assertEquals("exception-java-lang-Exception", LambdaCaptures.writtenName("/exception-java-lang-Exception"));
        assertEquals("own", LambdaCaptures.writtenName("own"));
    }

    private static List<VariableDef> captures(StatementDef... statements) {
        return variables(capturesIn(List.of(), statements));
    }

    private static List<LambdaCaptures.Capture> capturesIn(List<VariableDef.ExceptionVar> caughtAround, StatementDef... statements) {
        CaughtExceptions<String> around = new CaughtExceptions<>(List.of(), List.of());
        for (VariableDef.ExceptionVar exception : caughtAround) {
            around = around.catching(exception, "around");
        }
        return LambdaCaptures.of(MethodDef.builder("get").returns(TypeDef.OBJECT).addStatements(List.of(statements)).build(), around);
    }

    private static List<VariableDef> variables(List<LambdaCaptures.Capture> captures) {
        return captures.stream().map(LambdaCaptures.Capture::variable).toList();
    }
}
