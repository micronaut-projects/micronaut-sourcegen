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
package io.micronaut.sourcegen.bytecode.tck;

import io.micronaut.sourcegen.model.ClassDef;
import io.micronaut.sourcegen.model.ClassTypeDef;
import io.micronaut.sourcegen.model.ExpressionDef;
import io.micronaut.sourcegen.model.FieldDef;
import io.micronaut.sourcegen.model.MethodDef;
import io.micronaut.sourcegen.model.StatementDef;
import io.micronaut.sourcegen.model.TypeDef;
import io.micronaut.sourcegen.model.VariableDef;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import javax.lang.model.element.Modifier;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Lambdas and method references: the functional interface method they implement, the receiver
 * they capture and the scope of the type variables they use.
 *
 * <p>A backend runs these tests by extending this class and implementing
 * {@link #write(io.micronaut.sourcegen.model.ObjectDef)}.
 *
 * @since 2.3
 */
@SuppressWarnings({
    "MissingOverride", "UnusedTypeParameter", "TypeParameterShadowing", "unchecked", "varargs",
    "rawtypes", "TypeParameterUnusedInFormals", "unused", "EqualsIncompatibleType", "UnusedMethod",
    "UnusedVariable"
})
public abstract class LambdaAndReferenceTck extends AbstractByteCodeWriterTck {

    /**
     * A bound method reference evaluates its receiver once, where it is created, so replacing the receiver later
     * does not change what the reference calls. A receiver that is the result of a call is read exactly once.
     *
     * @param kind          What the receiver is: a field, a local or the result of a call
     * @param receiverReads How many times creating the reference calls the method that returns the receiver
     * @throws Exception If the generated program cannot be loaded or invoked
     * @since 2.3
     */
    @ParameterizedTest(name = "a reference to a {0} receiver captures it before it changes, calling next() {1} time(s)")
    @CsvSource({"field, 0", "local, 0", "result, 1"})
    public void referencesCaptureTheirReceiverBeforeItChanges(String kind, int receiverReads) throws Exception {
        var label = FieldDef.builder("label", String.class).addModifiers(Modifier.PRIVATE).build();
        var apply = MethodDef.builder("apply").addModifiers(Modifier.PUBLIC).overrides().addParameter("value", Object.class).returns(Object.class)
            .build((self, p) -> self.field(label).returning());
        var target = ClassDef.builder("test.CapturedTarget").addModifiers(Modifier.PUBLIC).addField(label)
            .addAllFieldsConstructor(Modifier.PUBLIC).addSuperinterface(TypeDef.parameterized(Function.class, String.class, String.class)).addMethod(apply).build();
        var receiver = FieldDef.builder("receiver", target.asTypeDef()).addModifiers(Modifier.PRIVATE)
            .initializer(target.asTypeDef().instantiate(ExpressionDef.constant("first"))).build();
        var count = FieldDef.builder("count", int.class).addModifiers(Modifier.PRIVATE).initializer(ExpressionDef.constant(0)).build();
        var next = MethodDef.builder("next").addModifiers(Modifier.PUBLIC).returns(target.asTypeDef())
            .build((self, p) -> StatementDef.multi(self.field(count).put(self.field(count).math(ExpressionDef.MathBinaryOperation.OpType.ADDITION, ExpressionDef.constant(1))), self.field(receiver).returning()));
        var function = TypeDef.parameterized(Function.class, Object.class, Object.class);
        var caller = ClassDef.builder("test.Capture" + kind).addModifiers(Modifier.PUBLIC).addField(receiver).addField(count).addMethod(next)
            .addMethod(MethodDef.builder("reads").addModifiers(Modifier.PUBLIC).returns(int.class).build((self, p) -> self.field(count).returning()))
            .addMethod(MethodDef.builder("replace").addModifiers(Modifier.PUBLIC).returns(void.class)
                .build((self, p) -> self.field(receiver).put(target.asTypeDef().instantiate(ExpressionDef.constant("second")))))
            .addMethod(MethodDef.builder("capture").addModifiers(Modifier.PUBLIC).returns(function).build((self, p) -> switch (kind) {
                case "field" -> function.methodReference(self.field(receiver), apply).returning();
                case "local" -> self.field(receiver).newLocal("target", local -> function.methodReference(local, apply).returning());
                default -> function.methodReference(self.invoke(next), apply).returning();
            })).build();
        var loader = load(target, caller);
        var cls = loader.loadClass(caller.getName());
        var instance = cls.getConstructor().newInstance();
        @SuppressWarnings("unchecked") var captured = (Function<Object, Object>) cls.getMethod("capture").invoke(instance);
        cls.getMethod("replace").invoke(instance);
        assertEquals("first", captured.apply("one"));
        assertEquals("first", captured.apply("two"));
        assertEquals(receiverReads, cls.getMethod("reads").invoke(instance));
    }

    /**
     * A reference to a method of variable arity bound to a field - {@code Function<String, String> f =
     * this.format::formatted} - reads the field once, where it is created: assigning the field afterwards does not
     * change what the reference calls, and a null field fails where it is created.
     *
     * @throws Exception If the generated class cannot be used
     * @since 2.3
     */
    @Test
    public void varargsReferenceBoundToAFieldCapturesItsValue() throws Exception {
        var format = FieldDef.builder("format", String.class).addModifiers(Modifier.PUBLIC)
            .initializer(ExpressionDef.constant("%s-first")).build();
        var function = TypeDef.parameterized(Function.class, String.class, String.class);
        var formatted = MethodDef.of(String.class.getMethod("formatted", Object[].class));
        var def = ClassDef.builder("test.VarargsFieldReference").addModifiers(Modifier.PUBLIC).addField(format)
            .addMethod(MethodDef.builder("capture").addModifiers(Modifier.PUBLIC).returns(function)
                .build((self, p) -> function.methodReference(self.field(format), formatted).returning())).build();
        var cls = load(def).loadClass(def.getName());
        var instance = cls.getConstructor().newInstance();
        @SuppressWarnings("unchecked") var captured = (Function<String, String>) cls.getMethod("capture").invoke(instance);
        cls.getField("format").set(instance, "%s-second");
        assertEquals("x-first", captured.apply("x"));
        cls.getField("format").set(instance, null);
        var error = assertThrows(java.lang.reflect.InvocationTargetException.class, () -> cls.getMethod("capture").invoke(instance));
        assertInstanceOf(NullPointerException.class, error.getCause());
    }

    /**
     * A bound reference checks its receiver where it is created, as `target::apply` does in source, not where the
     * reference is invoked.
     *
     * @throws Exception If the generated class cannot be used
     * @since 2.3
     */
    @Test
    public void boundReferenceRejectsANullReceiverWhereItIsCreated() throws Exception {
        var function = TypeDef.parameterized(Function.class, Object.class, Object.class);
        var apply = Function.class.getMethod("apply", Object.class);
        var def = ClassDef.builder("test.NullReceiverReference").addModifiers(Modifier.PUBLIC)
            .addMethod(MethodDef.builder("reference").addModifiers(Modifier.PUBLIC).addParameter("target", function).returns(function)
                .build((self, p) -> function.methodReference(p.getFirst(), MethodDef.of(apply)).returning())).build();
        var cls = load(def).loadClass(def.getName());
        var error = assertThrows(java.lang.reflect.InvocationTargetException.class,
            () -> cls.getMethod("reference", Function.class).invoke(cls.getConstructor().newInstance(), new Object[]{null}));
        assertInstanceOf(NullPointerException.class, error.getCause());
    }

    /**
     * A reference through `super` calls the method of the superclass, not the override of the class that creates it.
     *
     * @throws Exception If the generated class cannot be used
     * @since 2.3
     */
    @Test
    public void superReferenceCallsTheMethodOfTheSuperclass() throws Exception {
        var supplier = TypeDef.parameterized(java.util.function.Supplier.class, String.class);
        var name = NamedParent.class.getMethod("name");
        var def = ClassDef.builder("test.SuperReference").addModifiers(Modifier.PUBLIC).superclass(ClassTypeDef.of(NamedParent.class))
            .addMethod(MethodDef.builder("name").addModifiers(Modifier.PUBLIC).overrides().returns(String.class)
                .build((self, p) -> ExpressionDef.constant("child").returning()))
            .addMethod(MethodDef.builder("reference").addModifiers(Modifier.PUBLIC).returns(supplier)
                .build((self, p) -> supplier.methodReference(self.superRef(ClassTypeDef.of(NamedParent.class)), MethodDef.of(name)).returning())).build();
        var cls = load(def).loadClass(def.getName());
        var reference = (java.util.function.Supplier<?>) cls.getMethod("reference").invoke(cls.getConstructor().newInstance());
        assertEquals("parent", reference.get());
    }

    /**
     * A void functional target discards the result of a reference through super.
     *
     * @throws Exception If the generated reference cannot be used
     * @since 2.3
     */
    @Test
    public void superReferenceCanDiscardTheReferencedResult() throws Exception {
        var runnable = ClassTypeDef.of(Runnable.class);
        var name = NamedParent.class.getMethod("name");
        var def = ClassDef.builder("test.DiscardingSuperReference").addModifiers(Modifier.PUBLIC)
            .superclass(ClassTypeDef.of(NamedParent.class))
            .addMethod(MethodDef.builder("reference").addModifiers(Modifier.PUBLIC).returns(runnable)
                .build((self, p) -> runnable.methodReference(self.superRef(ClassTypeDef.of(NamedParent.class)),
                    MethodDef.of(name)).returning())).build();
        var cls = load(def).loadClass(def.getName());
        var reference = (Runnable) cls.getMethod("reference").invoke(cls.getConstructor().newInstance());
        reference.run();
    }

    @Test
    public void explicitGenericMethodReferenceKeepsErasedDescriptor() throws Exception {
        var variable = TypeDef.variable("U", TypeDef.of(Number.class));
        var identity = MethodDef.builder("identity").addModifiers(Modifier.PUBLIC, Modifier.STATIC)
            .addTypeVariable(variable).addParameter("value", variable).returns(variable)
            .build((self, p) -> p.getFirst().returning());
        var target = ClassDef.builder("test.GenericReferenceTarget").addModifiers(Modifier.PUBLIC).addMethod(identity).build();
        var function = TypeDef.parameterized(Function.class, TypeDef.of(Integer.class), TypeDef.of(Integer.class));
        var caller = ClassDef.builder("test.GenericReferenceCaller").addModifiers(Modifier.PUBLIC)
            .addMethod(MethodDef.builder("reference").addModifiers(Modifier.PUBLIC, Modifier.STATIC).returns(function)
                .build((self, p) -> function.staticMethodReference(target.asTypeDef(), identity).returning())).build();
        var loader = load(target, caller);
        @SuppressWarnings("unchecked")
        var reference = (Function<Integer, Integer>) loader.loadClass(caller.getName()).getMethod("reference").invoke(null);
        assertEquals(7, reference.apply(7));
    }

    @Test
    public void boundMethodReferenceUsesTheTargetsClassScope() throws Exception {
        var identity = MethodDef.builder("identity").addModifiers(Modifier.PUBLIC)
            .addParameter("value", TypeDef.variable("T")).returns(TypeDef.variable("T"))
            .build((self, p) -> p.getFirst().returning());
        var target = ClassDef.builder("test.edges.ReferenceTarget").addModifiers(Modifier.PUBLIC)
            .addTypeVariable(TypeDef.variable("T", TypeDef.of(Number.class))).addMethod(identity).build();
        var function = TypeDef.parameterized(Function.class, TypeDef.of(Integer.class), TypeDef.of(Integer.class));
        var definition = ClassDef.builder("test.edges.ReferenceCaller").addModifiers(Modifier.PUBLIC)
            .addMethod(MethodDef.builder("call").addModifiers(Modifier.PUBLIC, Modifier.STATIC)
                .addParameter("target", TypeDef.parameterized(target.asTypeDef(), TypeDef.of(Integer.class)))
                .returns(function).build((self, p) -> function.methodReference(p.getFirst(), identity).returning())).build();
        var loader = load(target, definition);
        var targetClass = loader.loadClass(target.getName());
        @SuppressWarnings("unchecked")
        var reference = (Function<Integer, Integer>) loader.loadClass(definition.getName()).getMethod("call", targetClass)
            .invoke(null, targetClass.getConstructor().newInstance());
        assertEquals(7, reference.apply(7));
    }

    @Test
    public void staticMethodReferenceUsesTheTargetsMethodScope() throws Exception {
        var identity = MethodDef.builder("identity").addModifiers(Modifier.PUBLIC, Modifier.STATIC)
            .addTypeVariable(TypeDef.variable("T", TypeDef.of(Number.class)))
            .addParameter("value", TypeDef.variable("T")).returns(TypeDef.variable("T"))
            .build((self, p) -> p.getFirst().returning());
        var target = ClassDef.builder("test.edges.StaticReferenceTarget").addModifiers(Modifier.PUBLIC).addMethod(identity).build();
        var function = TypeDef.parameterized(Function.class, TypeDef.of(Integer.class), TypeDef.of(Integer.class));
        @SuppressWarnings("unchecked")
        var reference = (Function<Integer, Integer>) run(caller(function.staticMethodReference(target.asTypeDef(), identity)), target);
        assertEquals(7, reference.apply(7));
    }

    @Test
    public void lambdaCaptureRetainsTheEnclosingMethodsBound() throws Exception {
        var supplier = TypeDef.parameterized(Supplier.class, TypeDef.of(Integer.class));
        var intValue = MethodDef.of(Number.class.getMethod("intValue"));
        var definition = ClassDef.builder("test.edges.GenericLambda").addModifiers(Modifier.PUBLIC)
            .addMethod(MethodDef.builder("call").addModifiers(Modifier.PUBLIC, Modifier.STATIC)
                .addTypeVariable(TypeDef.variable("T", TypeDef.of(Number.class)))
                .addParameter("value", TypeDef.variable("T")).returns(supplier)
                .build((self, p) -> supplier.getLambda().implement((lambdaSelf, ignored) ->
                    p.getFirst().invoke(intValue).returning()).returning())).build();
        var result = (Supplier<?>) define(definition).getMethod("call", Number.class).invoke(null, 7);
        assertEquals(7, result.get());
    }

    @Test
    public void genericConstructorReferenceUsesConstructorScope() throws Exception {
        var constructor = MethodDef.constructor().addModifiers(Modifier.PUBLIC)
            .addTypeVariable(TypeDef.variable("T", TypeDef.of(Number.class))).addParameter("value", TypeDef.variable("T"))
            .build((self, p) -> self.superRef().invokeSuperConstructor());
        var target = ClassDef.builder("test.additional.ReferencedConstructor").addModifiers(Modifier.PUBLIC).addMethod(constructor).build();
        var function = TypeDef.parameterized(Function.class, TypeDef.of(Integer.class), target.asTypeDef());
        var reference = (Function<Integer, ?>) run(function.constructorReference(target.asTypeDef(), constructor), target);
        assertEquals(target.getName(), reference.apply(7).getClass().getName());
    }

    @Test
    public void genericMethodBoundReferenceAcceptsATypeVariableReceiver() throws Exception {
        var supplier = TypeDef.parameterized(Supplier.class, TypeDef.of(Integer.class));
        var referenced = MethodDef.of(CharSequence.class.getMethod("length"));
        var generated = ClassDef.builder("test.completeness.VariableReference").addModifiers(Modifier.PUBLIC)
            .addMethod(MethodDef.builder("call").addModifiers(Modifier.PUBLIC, Modifier.STATIC)
                .addTypeVariable(TypeDef.variable("T", TypeDef.of(CharSequence.class)))
                .addParameter("value", TypeDef.variable("T")).returns(supplier)
                .build((self, p) -> supplier.methodReference(p.getFirst(), referenced).returning())).build();
        var reference = (Supplier<?>) define(generated).getMethod("call", CharSequence.class).invoke(null, "value");
        assertEquals(5, reference.get());
    }

    @Test
    public void genericVarargsMethodReferencePacksItsArguments() throws Exception {
        Function<String, String> oracle = CaptureFixtures.Calls::arrayComponent;
        var function = TypeDef.parameterized(Function.class, TypeDef.STRING, TypeDef.STRING);
        var referenced = MethodDef.of(CaptureFixtures.Calls.class.getMethod("arrayComponent", Object[].class));
        var definition = ClassDef.builder("test.completeness.VarargsReference").addModifiers(Modifier.PUBLIC)
            .addMethod(MethodDef.builder("call").addModifiers(Modifier.PUBLIC, Modifier.STATIC).returns(function)
                .build((self, p) -> function.staticMethodReference(ClassTypeDef.of(CaptureFixtures.Calls.class), referenced).returning())).build();
        var reference = (Function<String, String>) define(definition).getMethod("call").invoke(null);
        assertEquals(oracle.apply("value"), reference.apply("value"));
    }

    @Test
    public void voidAdaptedGenericSuperReferenceDiscardsItsReturnValue() throws Exception {
        var consumer = TypeDef.parameterized(Consumer.class, TypeDef.STRING);
        var referenced = MethodDef.of(ReferenceParent.class.getMethod("accept", Object.class));
        var definition = ClassDef.builder("test.completeness.GenericSuperReference").addModifiers(Modifier.PUBLIC)
            .superclass(TypeDef.parameterized(ReferenceParent.class, TypeDef.STRING))
            .addMethod(MethodDef.builder("callback").addModifiers(Modifier.PUBLIC).returns(consumer)
                .build((self, p) -> consumer.methodReference(self.superRef(), referenced).returning())).build();
        var instance = define(definition).getConstructor().newInstance();
        var reference = (Consumer<String>) instance.getClass().getMethod("callback").invoke(instance);
        reference.accept("value");
        assertEquals("value", ((ReferenceParent<?>) instance).last);
    }

    @Test
    public void methodReferenceSamUsesTheEnclosingMethodBound() throws Exception {
        var functionType = TypeDef.parameterized(Function.class, TypeDef.variable("T"), TypeDef.STRING);
        var referenced = MethodDef.of(InferenceFixtures.Calls.class.getMethod("number", Number.class));
        var definition = ClassDef.builder("test.inference.MethodReferenceScope").addModifiers(Modifier.PUBLIC)
            .addMethod(MethodDef.builder("reference").addModifiers(Modifier.PUBLIC, Modifier.STATIC)
                .addTypeVariable(TypeDef.variable("T", TypeDef.of(Number.class))).returns(functionType)
                .build((self, p) -> functionType.staticMethodReference(ClassTypeDef.of(InferenceFixtures.Calls.class), referenced).returning())).build();
        var function = (Function<Number, String>) define(definition).getMethod("reference").invoke(null);
        assertEquals("7", function.apply(7));
    }

    @Test
    public void methodReferenceSamMethodBoundShadowsClassBound() throws Exception {
        var functionType = TypeDef.parameterized(Function.class, TypeDef.variable("T"), TypeDef.STRING);
        var referenced = MethodDef.of(InferenceFixtures.Calls.class.getMethod("number", Number.class));
        var definition = ClassDef.builder("test.inference.MethodReferenceShadow").addModifiers(Modifier.PUBLIC)
            .addTypeVariable(TypeDef.variable("T", TypeDef.of(CharSequence.class)))
            .addMethod(MethodDef.builder("reference").addModifiers(Modifier.PUBLIC)
                .addTypeVariable(TypeDef.variable("T", TypeDef.of(Number.class))).returns(functionType)
                .build((self, p) -> functionType.staticMethodReference(ClassTypeDef.of(InferenceFixtures.Calls.class), referenced).returning())).build();
        var type = define(definition);
        var function = (Function<Number, String>) type.getMethod("reference").invoke(type.getConstructor().newInstance());
        assertEquals("7", function.apply(7));
    }

    @Test
    public void lambdaSamUsesTheEnclosingMethodBound() throws Exception {
        var functionType = TypeDef.parameterized(Function.class, TypeDef.variable("T"), TypeDef.STRING);
        var referenced = MethodDef.of(InferenceFixtures.Calls.class.getMethod("number", Number.class));
        var definition = ClassDef.builder("test.inference.LambdaMethodScope").addModifiers(Modifier.PUBLIC)
            .addMethod(MethodDef.builder("reference").addModifiers(Modifier.PUBLIC, Modifier.STATIC)
                .addTypeVariable(TypeDef.variable("T", TypeDef.of(Number.class))).returns(functionType)
                .build((self, p) -> functionType.getLambda().implement((lambdaSelf, args) ->
                    ClassTypeDef.of(InferenceFixtures.Calls.class).invokeStatic(referenced, args.getFirst()).returning()).returning())).build();
        var function = (Function<Number, String>) define(definition).getMethod("reference").invoke(null);
        assertEquals("7", function.apply(7));
    }

    @Test
    public void methodReferenceByNameToAnObjectMethodOfAnInterfaceReceiver() throws Exception {
        Runnable value = () -> { };
        Supplier<String> expected = value::toString;
        assertCall(outcome(expected::get), List.of(TypeDef.of(Runnable.class)), List.of(value),
            p -> TypeDef.parameterized(Supplier.class, TypeDef.STRING).methodReference(p.getFirst(), "toString")
                .invoke("get", TypeDef.OBJECT));
    }

    @Test
    public void methodReferenceByNameToAMethodWithABridge() throws Exception {
        Integer value = 5;
        java.util.function.ToIntFunction<Integer> expected = value::compareTo;
        assertCall(expected.applyAsInt(3), List.of(TypeDef.of(Integer.class)), List.of(value),
            p -> TypeDef.parameterized(java.util.function.ToIntFunction.class, Integer.class).methodReference(p.getFirst(), "compareTo")
                .invoke("applyAsInt", TypeDef.Primitive.INT, ExpressionDef.constant(3).cast(TypeDef.of(Integer.class))));
    }

    /**
     * A local a lambda declares belongs to the lambda: it is not a variable of the enclosing method to capture.
     *
     * @throws Exception If the generated class cannot be used
     * @since 2.3
     */
    @Test
    public void lambdaReadsALocalItDeclares() throws Exception {
        assertCall("a!a!", List.of(TypeDef.STRING), List.of("a"), p -> supplying(() ->
            p.getFirst().stringConcat(ExpressionDef.constant("!")).newLocal("inner", inner -> inner.stringConcat(inner).returning())));
    }

    /**
     * The locals of a lambda are assigned as those of a method are, next to captured values that take two slots.
     *
     * @throws Exception If the generated class cannot be used
     * @since 2.3
     */
    @Test
    public void lambdaAssignsTheLocalsItDeclares() throws Exception {
        var total = new VariableDef.Local("total", TypeDef.Primitive.LONG);
        var left = new VariableDef.Local("left", TypeDef.Primitive.INT);
        assertCall(20L, List.of(TypeDef.Primitive.LONG, TypeDef.Primitive.INT), List.of(5L, 3), p ->
            ClassTypeDef.of(LongSupplier.class).getLambda().implement((self, ignored) -> StatementDef.multi(
                total.defineAndAssign(p.get(0)),
                left.defineAndAssign(p.get(1)),
                left.compare(ExpressionDef.ComparisonOperation.OpType.GREATER_THAN, ExpressionDef.constant(0)).whileLoop(StatementDef.multi(
                    total.assign(total.math(ExpressionDef.MathBinaryOperation.OpType.ADDITION, p.get(0))),
                    left.assign(left.math(ExpressionDef.MathBinaryOperation.OpType.SUBTRACTION, ExpressionDef.constant(1))))),
                total.returning())).invoke());
    }

    /**
     * Each block of a lambda has locals of its own, which may share a name.
     *
     * @throws Exception If the generated class cannot be used
     * @since 2.3
     */
    @Test
    public void blocksOfALambdaDeclareLocalsOfTheSameName() throws Exception {
        for (boolean flag : new boolean[]{true, false}) {
            assertCall(flag ? "a-then" : "a-else", List.of(TypeDef.Primitive.BOOLEAN, TypeDef.STRING), List.of(flag, "a"), p -> supplying(() ->
                p.get(0).isTrue().doIfElse(
                    p.get(1).stringConcat(ExpressionDef.constant("-then")).newLocal("inner", ExpressionDef::returning),
                    p.get(1).stringConcat(ExpressionDef.constant("-else")).newLocal("inner", ExpressionDef::returning))));
        }
    }

    /**
     * The exception a lambda catches belongs to the lambda.
     *
     * @throws Exception If the generated class cannot be used
     * @since 2.3
     */
    @Test
    public void lambdaReadsTheExceptionItCatches() throws Exception {
        assertCall("boom", List.of(TypeDef.STRING), List.of("boom"), p -> supplying(() ->
            StatementDef.doTry(failure(p.getFirst())).doCatch(IllegalStateException.class, LambdaAndReferenceTck::message)));
    }

    /**
     * A lambda created in a catch block captures the exception caught, next to the one it catches itself.
     *
     * @throws Exception If the generated class cannot be used
     * @since 2.3
     */
    @Test
    public void lambdaCapturesTheExceptionOfTheEnclosingCatch() throws Exception {
        var run = run("test.lambda.CapturedException", TypeDef.OBJECT, List.of(TypeDef.STRING), (self, p) ->
            StatementDef.doTry(failure(p.getFirst())).doCatch(IllegalStateException.class, caught ->
                supplying(() -> message(caught)).returning()));
        assertEquals("boom", invoke(run, "boom"));
        var both = run("test.lambda.CapturedAndCaughtException", TypeDef.OBJECT, List.of(TypeDef.STRING), (self, p) ->
            StatementDef.doTry(failure(p.getFirst())).doCatch(IllegalStateException.class, caught ->
                supplying(() -> new VariableDef.Local("own", TypeDef.STRING).defineAndAssign(ExpressionDef.constant("")).after(
                    StatementDef.doTry(failure(ExpressionDef.constant("own"))).doCatch(IllegalStateException.class, own ->
                        new VariableDef.Local("own", TypeDef.STRING).assign(own.invoke("getMessage", TypeDef.STRING)))).after(
                    new VariableDef.Local("own", TypeDef.STRING).stringConcat(caught.invoke("getMessage", TypeDef.STRING)).returning()))
                    .returning()));
        assertEquals("ownboom", invoke(both, "boom"));
        var inItsOwnCatch = run("test.lambda.CapturedExceptionInACatch", TypeDef.OBJECT, List.of(TypeDef.STRING), (self, p) ->
            StatementDef.doTry(failure(p.getFirst())).doCatch(IllegalStateException.class, caught ->
                supplying(() -> StatementDef.doTry(ClassTypeDef.of(IllegalArgumentException.class).instantiate(ExpressionDef.constant("own")).doThrow())
                    .doCatch(IllegalArgumentException.class, own ->
                        caught.invoke("getMessage", TypeDef.STRING).stringConcat(own.invoke("getMessage", TypeDef.STRING)).returning())).returning()));
        assertEquals("boomown", invoke(inItsOwnCatch, "boom"));
    }

    /**
     * A variable named `exception` is not the exception caught: a lambda captures both.
     *
     * @throws Exception If the generated class cannot be used
     * @since 2.3
     */
    @Test
    public void lambdaCapturesAVariableNamedExceptionNextToTheOneCaught() throws Exception {
        var def = ClassDef.builder("test.lambda.VariableNamedException").addModifiers(Modifier.PUBLIC)
            .addMethod(MethodDef.builder("call").addModifiers(Modifier.PUBLIC, Modifier.STATIC).addParameter("exception", TypeDef.STRING)
                .returns(TypeDef.OBJECT).build((self, p) -> StatementDef.doTry(failure(ExpressionDef.constant("caught-")))
                    .doCatch(IllegalStateException.class, caught -> supplying(() ->
                        caught.invoke("getMessage", TypeDef.STRING).stringConcat(p.getFirst()).returning()).returning()))).build();
        assertEquals("caught-param", define(def).getMethod("call", String.class).invoke(null, "param"));
    }

    /**
     * A lambda in a lambda reads the locals of the outer one, and the variables of the method around both.
     *
     * @throws Exception If the generated class cannot be used
     * @since 2.3
     */
    @Test
    public void nestedLambdaReadsTheVariablesAroundIt() throws Exception {
        assertCall("outer-param-inner", List.of(TypeDef.STRING), List.of("param"), p -> supplying(() ->
            ExpressionDef.constant("outer-").newLocal("outer", outer -> supplying(() ->
                ExpressionDef.constant("-inner").newLocal("inner", inner ->
                    outer.stringConcat(p.getFirst()).stringConcat(inner).returning())).returning())));
        var name = FieldDef.builder("name", String.class).initializer(ExpressionDef.constant("field")).build();
        var def = ClassDef.builder("test.lambda.NestedThis").addModifiers(Modifier.PUBLIC).addField(name)
            .addMethod(MethodDef.builder("call").addModifiers(Modifier.PUBLIC).returns(TypeDef.OBJECT).build((self, p) ->
                supplying(() -> supplying(() -> self.field(name).returning()).cast(TypeDef.STRING).returning()).returning())).build();
        var cls = define(def);
        assertEquals("field", cls.getMethod("call").invoke(cls.getConstructor().newInstance()));
    }

    /**
     * A catch block goes on reading its own exception past a try in it that caught another, in a lambda too, which can
     * have captured a third.
     *
     * @throws Exception If the generated class cannot be used
     * @since 2.3
     */
    @Test
    public void catchBlockReadsItsExceptionPastANestedCatch() throws Exception {
        var run = run("test.lambda.NestedCatch", TypeDef.OBJECT, List.of(TypeDef.STRING), (self, p) ->
            StatementDef.doTry(failure(p.getFirst())).doCatch(IllegalStateException.class, LambdaAndReferenceTck::messagePastANestedCatch));
        assertEquals("boom", invoke(run, "boom"));
        var inLambda = run("test.lambda.NestedCatchInALambda", TypeDef.OBJECT, List.of(TypeDef.STRING), (self, p) ->
            StatementDef.doTry(failure(ExpressionDef.constant("captured"))).doCatch(IllegalStateException.class, captured -> supplying(() ->
                captured.invoke("getMessage", TypeDef.STRING).newLocal("prefix", prefix ->
                    StatementDef.doTry(failure(prefix.stringConcat(p.getFirst())))
                        .doCatch(IllegalStateException.class, LambdaAndReferenceTck::messagePastANestedCatch))).returning()));
        assertEquals("capturedboom", invoke(inLambda, "boom"));
    }

    /**
     * A lambda created in a catch block in another one captures both exceptions, each by its type.
     *
     * @throws Exception If the generated class cannot be used
     * @since 2.3
     */
    @Test
    public void lambdaCapturesTheExceptionsOfNestedCatches() throws Exception {
        var run = run("test.lambda.CapturedExceptions", TypeDef.OBJECT, List.of(TypeDef.STRING), (self, p) ->
            StatementDef.doTry(failure(p.getFirst())).doCatch(IllegalStateException.class, outer ->
                StatementDef.doTry(argumentFailure("inner")).doCatch(IllegalArgumentException.class, inner ->
                    supplying(() -> supplying(() -> messages(inner, outer)).cast(TypeDef.STRING).stringConcat(messageOf(outer)).returning()).returning())));
        assertEquals("innerouterouter", invoke(run, "outer"));
    }

    /**
     * A catch block in another one, for another type, reads the exceptions of both.
     *
     * @throws Exception If the generated class cannot be used
     * @since 2.3
     */
    @Test
    public void nestedCatchBlockReadsTheExceptionOfTheEnclosingOne() throws Exception {
        var run = run("test.lambda.ExceptionsOfNestedCatches", TypeDef.OBJECT, List.of(TypeDef.STRING), (self, p) ->
            StatementDef.doTry(failure(p.getFirst())).doCatch(IllegalStateException.class, outer ->
                StatementDef.doTry(argumentFailure("inner")).doCatch(IllegalArgumentException.class, inner -> messages(inner, outer))));
        assertEquals("innerouter", invoke(run, "outer"));
    }

    /**
     * A finally block is outside of the catch blocks of its try: run by a return in one, it reads the exception caught
     * around the try, in a lambda too.
     *
     * @throws Exception If the generated class cannot be used
     * @since 2.3
     */
    @Test
    public void finallyRunByAReturnInACatchReadsTheExceptionOfTheEnclosingCatch() throws Exception {
        var builder = ClassTypeDef.of(StringBuilder.class);
        Function<List<VariableDef.MethodParameter>, StatementDef> body = p ->
            StatementDef.doTry(failure(ExpressionDef.constant("outer"))).doCatch(IllegalStateException.class, outer ->
                StatementDef.doTry(failure(ExpressionDef.constant("inner"))).doCatch(IllegalStateException.class, LambdaAndReferenceTck::message)
                    .doFinally(p.getFirst().invoke("append", builder, messageOf(outer))));
        var run = run("test.lambda.FinallyInACatch", TypeDef.OBJECT, List.of(builder), (self, p) -> body.apply(p));
        var appended = new StringBuilder();
        assertEquals("inner", invoke(run, appended));
        assertEquals("outer", appended.toString());
        var inLambda = run("test.lambda.FinallyInACatchOfALambda", TypeDef.OBJECT, List.of(builder), (self, p) ->
            supplying(() -> body.apply(p)).returning());
        var appendedInLambda = new StringBuilder();
        assertEquals("inner", invoke(inLambda, appendedInLambda));
        assertEquals("outer", appendedInLambda.toString());
    }

    /**
     * No variable takes the place of an exception caught, whatever its name and type: neither in a catch block nor in a
     * lambda that captures the exception.
     *
     * @throws Exception If the generated class cannot be used
     * @since 2.3
     */
    @Test
    public void localWithTheNameOfACaughtExceptionIsNotTheException() throws Exception {
        for (String name : List.of("$exception", "exception", "e", "exception-java-lang-IllegalStateException")) {
            Function<VariableDef, StatementDef> body = caught -> ClassTypeDef.of(IllegalStateException.class).instantiate(ExpressionDef.constant("local"))
                .newLocal(name, local -> messages(local, caught));
            var run = run("test.lambda.LocalNamedAsAnException", TypeDef.OBJECT, List.of(TypeDef.STRING), (self, p) ->
                StatementDef.doTry(failure(p.getFirst())).doCatch(IllegalStateException.class, body::apply));
            assertEquals("localcaught", invoke(run, "caught"), name);
            var inLambda = run("test.lambda.LocalNamedAsACapturedException", TypeDef.OBJECT, List.of(TypeDef.STRING), (self, p) ->
                StatementDef.doTry(failure(p.getFirst())).doCatch(IllegalStateException.class, caught ->
                    supplying(() -> body.apply(caught)).returning()));
            assertEquals("localcaught", invoke(inLambda, "caught"), name + " in a lambda");
        }
    }

    /**
     * A local named `this` or `super`, which a class file allows, does not take the place of the receiver a lambda captures.
     *
     * @throws Exception If the generated class cannot be used
     * @since 2.3
     */
    @Test
    public void localWithTheNameOfTheReceiverIsNotTheReceiver() throws Exception {
        for (String name : List.of("this", "super")) {
            var def = ClassDef.builder("test.lambda.LocalNamedAsTheReceiver").addModifiers(Modifier.PUBLIC)
                .addMethod(MethodDef.builder("toString").addModifiers(Modifier.PUBLIC).overrides().returns(TypeDef.STRING)
                    .build((self, p) -> ExpressionDef.constant("receiver").returning()))
                .addMethod(MethodDef.builder("call").addModifiers(Modifier.PUBLIC).returns(TypeDef.OBJECT).build((self, p) -> supplying(() ->
                    ExpressionDef.constant("local-").newLocal(name, local -> local.stringConcat(self.invoke("toString", TypeDef.STRING))
                        .stringConcat(ExpressionDef.constant("-"))
                        .stringConcat(self.superRef().invoke("hashCode", TypeDef.Primitive.INT).compare(ExpressionDef.ComparisonOperation.OpType.EQUAL_TO,
                            self.invoke("hashCode", TypeDef.Primitive.INT)))
                        .returning())).returning())).build();
            var cls = define(def);
            assertEquals("local-receiver-true", cls.getMethod("call").invoke(cls.getConstructor().newInstance()), name);
            for (Method method : cls.getDeclaredMethods()) {
                // Reflection refuses a parameter name that a class file does not allow
                assertEquals(method.getParameterCount(), method.getParameters().length, method.getName());
            }
        }
    }

    /**
     * The block of a switch expression in a lambda reads the captured variables and declares locals of its own.
     *
     * @throws Exception If the generated class cannot be used
     * @since 2.3
     */
    @Test
    public void switchBlockInALambdaReadsTheVariablesAroundIt() throws Exception {
        assertCall("param-local-own", List.of(TypeDef.Primitive.INT, TypeDef.STRING), List.of(1, "param"), p -> supplying(() ->
            ExpressionDef.constant("-local").newLocal("local", local -> p.get(0).asExpressionSwitch(TypeDef.STRING,
                Map.of(ExpressionDef.constant(1), new ExpressionDef.SwitchYieldCase(TypeDef.STRING,
                    ExpressionDef.constant("-own").newLocal("own", own -> p.get(1).stringConcat(local).stringConcat(own).returning()))),
                ExpressionDef.constant("default")).returning())));
    }

    /**
     * A reference created in a lambda is bound to a captured variable, or to a field read there.
     *
     * @throws Exception If the generated class cannot be used
     * @since 2.3
     */
    @Test
    public void referencesCreatedInALambdaCaptureTheirReceiver() throws Exception {
        var function = TypeDef.parameterized(Function.class, String.class, String.class);
        assertCall("ab", List.of(TypeDef.STRING), List.of("a"), p -> supplying(() ->
            function.methodReference(p.getFirst(), "concat").invoke("apply", TypeDef.OBJECT, ExpressionDef.constant("b")).cast(TypeDef.STRING).returning()));
        var format = FieldDef.builder("format", String.class).addModifiers(Modifier.PUBLIC).initializer(ExpressionDef.constant("%s-formatted")).build();
        var formatted = MethodDef.of(String.class.getMethod("formatted", Object[].class));
        var def = ClassDef.builder("test.lambda.VarargsReferenceInALambda").addModifiers(Modifier.PUBLIC).addField(format)
            .addMethod(MethodDef.builder("call").addModifiers(Modifier.PUBLIC).returns(TypeDef.OBJECT).build((self, p) -> supplying(() ->
                function.methodReference(self.field(format), formatted)
                    .invoke("apply", TypeDef.OBJECT, ExpressionDef.constant("x")).cast(TypeDef.STRING).returning()).returning())).build();
        var cls = define(def);
        assertEquals("x-formatted", cls.getMethod("call").invoke(cls.getConstructor().newInstance()));
    }

    /**
     * The result of calling a {@code Supplier<String>} written as a lambda of the body.
     */
    private static ExpressionDef supplying(Supplier<StatementDef> body) {
        return TypeDef.parameterized(Supplier.class, TypeDef.STRING).getLambda().implement((self, ignored) -> body.get()).invoke();
    }

    private static StatementDef failure(ExpressionDef message) {
        return ClassTypeDef.of(IllegalStateException.class).instantiate(message).doThrow();
    }

    private static StatementDef argumentFailure(String message) {
        return ClassTypeDef.of(IllegalArgumentException.class).instantiate(ExpressionDef.constant(message)).doThrow();
    }

    private static ExpressionDef messageOf(VariableDef exception) {
        return exception.invoke("getMessage", TypeDef.STRING);
    }

    private static StatementDef message(VariableDef exception) {
        return messageOf(exception).returning();
    }

    private static StatementDef messages(VariableDef first, VariableDef second) {
        return messageOf(first).stringConcat(messageOf(second)).returning();
    }

    private static StatementDef messagePastANestedCatch(VariableDef exception) {
        return StatementDef.multi(
            StatementDef.doTry(failure(ExpressionDef.constant("nested"))).doCatch(IllegalStateException.class, nested -> StatementDef.multi()),
            message(exception));
    }

    /**
     * A superclass with a method to refer to through `super`.
     *
     * @since 2.3
     */
    public static class NamedParent {
        /**
         * @return The name
         */
        public String name() {
            return "parent";
        }
    }

    /** Generic superclass for a void-adapted reference.
     * @param <T> Consumed value
     * @since 2.3
     */
    public static class ReferenceParent<T> {
        private T last;

        public T accept(T value) {
            last = value;
            return value;
        }
    }
}
