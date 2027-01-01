/*
 * Copyright 2017-2023 original authors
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
package io.micronaut.sourcegen

import com.squareup.kotlinpoet.TypeName
import com.squareup.kotlinpoet.UNIT
import io.micronaut.sourcegen.model.MethodDef
import io.micronaut.sourcegen.model.TypeDef

/**
 * The names visible at a point of the rendering. Kotlin allows a lambda parameter or a catch
 * variable to shadow an enclosing name, but the shadow is a warning and it hides the outer
 * value, so a colliding name is emitted under an allocated one and its references remapped.
 *
 * @param parent The enclosing scope
 * @param owner  The method the scope belongs to
 * @param annotationDefault True if the scope is the default of an annotation member, which has to be a constant
 */
internal class KotlinRenderScope private constructor(
    private val parent: KotlinRenderScope?,
    private val owner: MethodDef?,
    val annotationDefault: Boolean = false
) {
    private val renames = LinkedHashMap<String, String>()
    private val taken = LinkedHashSet<String>()
    private val smartCasts = LinkedHashSet<String>()
    private val locals = LinkedHashMap<String, Boolean>()
    private val localCopies = LinkedHashMap<String, String>()

    /**
     * Records a local that is declared here, from where on it hides another of its name.
     *
     * @param name     The name
     * @param nullable Whether it is declared nullable where the model types it as not null
     */
    fun declareLocal(name: String, nullable: Boolean) {
        locals[name] = nullable
        declare(name)
    }

    /**
     * @param name The name of a local
     * @return Whether this scope or an enclosing one declared it nullable, or null where none declared it: one of a value
     * that is not rendered yet
     */
    fun isNullableLocal(name: String): Boolean? {
        var declared = false
        var scope: KotlinRenderScope? = this
        while (scope != null) {
            scope.locals[name]?.let { return it }
            declared = declared || scope.taken.contains(name)
            scope = scope.parent
        }
        return if (declared) false else null
    }

    /**
     * @param name The name of a parameter
     * @return The method of the innermost scope that declares it, or null
     */
    fun parameterOwner(name: String): MethodDef? {
        var scope: KotlinRenderScope? = this
        while (scope != null) {
            if (scope.owner?.findParameter(name) != null) {
                return scope.owner
            }
            scope = scope.parent
        }
        return null
    }

    private var ownReturnLabel: String? = null

    /**
     * The label a `return` in a lambda body is written with: a bare one returns from the enclosing function. A
     * scope nested in the body, such as a catch block, returns from the same lambda.
     */
    var returnLabel: String?
        get() = ownReturnLabel ?: parent?.returnLabel
        set(value) {
            ownReturnLabel = value
        }

    private var ownReturnType: TypeDef? = null

    /**
     * The type a `return` of the scope returns, where it is not the one of the method: the type a case of a switch
     * expression yields, whose returns are its value.
     */
    var returnType: TypeDef?
        get() = ownReturnType ?: parent?.returnType
        set(value) {
            ownReturnType = value
            ownYieldsNullable = false
            ownRefusesNull = false
            ownComparableOfJava = NO_COMPARABLE
        }

    private var ownYieldsNullable: Boolean? = null

    /** Whether a `return` of the case of a switch expression, which is its value, can be `null` where Kotlin takes it. */
    var yieldsNullable: Boolean
        get() = ownYieldsNullable ?: parent?.yieldsNullable ?: false
        set(value) {
            ownYieldsNullable = value
        }

    private var ownRefusesNull: Boolean? = null

    /** Whether a `return` of the scope is the result of a lambda whose interface is known to take no `null`. */
    var refusesNull: Boolean
        get() = ownRefusesNull ?: parent?.refusesNull ?: false
        set(value) {
            ownRefusesNull = value
        }

    private var ownComparableOfJava: TypeName? = null

    /** The type with Java's `Comparable` that the interface of a lambda gives, whose result a `return` of the scope is, or `null`. */
    var comparableOfJava: TypeName?
        get() = (ownComparableOfJava ?: parent?.comparableOfJava)?.takeIf { it != NO_COMPARABLE }
        set(value) {
            ownComparableOfJava = value ?: NO_COMPARABLE
        }

    private var ownReadsParameters: Boolean? = null

    /** Whether what is rendered reads the parameters of a constructor as it declares them, which its body has with Kotlin's types. */
    var readsParameters: Boolean
        get() = ownReadsParameters ?: parent?.readsParameters ?: false
        set(value) {
            ownReadsParameters = value
        }

    /**
     * Records that a statement of the scope cast a parameter or a local, which Kotlin smart casts after it. After a switch
     * expression too, where each of its cases casts it.
     *
     * @param name The name
     */
    fun markSmartCast(name: String) {
        smartCasts.add(name)
        if (returnType != null) {
            parent?.markSmartCast(name)
        }
    }

    /**
     * @param name The name of a parameter or a local
     * @return True if a statement of this scope or an enclosing one cast it
     */
    fun isSmartCast(name: String): Boolean {
        var scope: KotlinRenderScope? = this
        while (scope != null) {
            if (scope.smartCasts.contains(name)) {
                return true
            }
            scope = scope.parent
        }
        return false
    }

    private var notNull: Set<String> = emptySet()

    /**
     * Renders what a condition leads to, where it tells that variables are not null. What is recorded in it holds no longer after it.
     *
     * @param names  The names of the variables
     * @param render Renders it
     * @return What is rendered
     */
    fun <T> whereNotNull(names: Set<String>, render: () -> T): T {
        val outer = notNull
        notNull = outer + names
        try {
            return render()
        } finally {
            notNull = outer
        }
    }

    /**
     * Records that parameters and locals are not null in the statements that follow.
     *
     * @param names The names
     */
    fun markNotNull(names: Set<String>) {
        notNull = notNull + names
    }

    /**
     * @param name The name of a parameter or a local
     * @return Whether a condition tells that it is not null here
     */
    fun isNotNull(name: String): Boolean {
        var scope: KotlinRenderScope? = this
        while (scope != null) {
            if (scope.notNull.contains(name)) {
                return true
            }
            // Another variable of the name hides it
            scope = if (scope.taken.contains(name)) null else scope.parent
        }
        return false
    }

    init {
        owner?.parameters?.forEach { taken.add(it.name) }
    }

    companion object {
        private val NO_COMPARABLE: TypeName = UNIT

        /**
         * @param owner The method the scope belongs to
         * @return A root scope
         */
        fun root(owner: MethodDef?) = KotlinRenderScope(null, owner)

        /**
         * @param owner The method standing for the member of the annotation
         * @return A root scope for the default of the member
         */
        fun annotationDefault(owner: MethodDef) = KotlinRenderScope(null, owner, true)
    }

    /**
     * @param owner The method the nested scope belongs to
     * @return A scope nested in this one
     */
    fun nested(owner: MethodDef?) = KotlinRenderScope(this, owner)

    /**
     * Records a name as declared in this scope, so that a nested lambda does not reuse it.
     *
     * @param name The name
     */
    fun declare(name: String) {
        taken.add(name)
    }

    /**
     * Records that a name of the owning method is emitted under a different name.
     *
     * @param name        The name in the model
     * @param emittedName The name to emit
     */
    fun rename(name: String, emittedName: String) {
        renames[name] = emittedName
        taken.add(emittedName)
    }

    /**
     * @param name The name
     * @return True if the name is already used by this scope or any enclosing one
     */
    fun isTaken(name: String): Boolean {
        var scope: KotlinRenderScope? = this
        while (scope != null) {
            if (scope.taken.contains(name)) {
                return true
            }
            scope = scope.parent
        }
        return false
    }

    /**
     * Allocates a name that is not used by this scope or any enclosing one.
     *
     * @param name The preferred name
     * @return The preferred name, or a name derived from it
     */
    fun allocate(name: String): String {
        if (!isTaken(name)) {
            return name
        }
        var i = 1
        var candidate = name + i
        while (isTaken(candidate)) {
            candidate = name + ++i
        }
        return candidate
    }

    /**
     * Resolves the name a method parameter is emitted under, looking in the innermost scope that
     * declares it and walking outwards so that a lambda body can capture a parameter of the
     * enclosing method.
     *
     * @param name The parameter name
     * @return The name to emit, or null if no scope declares the parameter
     */
    fun resolveParameter(name: String): String? {
        var scope: KotlinRenderScope? = this
        while (scope != null) {
            if (scope.owner?.findParameter(name) != null) {
                return scope.renames.getOrDefault(name, name)
            }
            scope = scope.parent
        }
        return null
    }

    /**
     * Records that a captured local is read from a copy in this scope: the value it has where the lambda is created.
     *
     * @param name        The name of the local
     * @param emittedName The name of the copy
     */
    fun copyLocal(name: String, emittedName: String) {
        localCopies[name] = emittedName
        taken.add(emittedName)
    }

    /**
     * Resolves the name a local is emitted under: its copy in the innermost scope that has one, or its own name.
     *
     * @param name The name of the local
     * @return The name to emit
     */
    fun resolveLocal(name: String): String {
        var scope: KotlinRenderScope? = this
        while (scope != null) {
            val emittedName = scope.localCopies[name]
            if (emittedName != null) {
                return emittedName
            }
            scope = scope.parent
        }
        return name
    }

    /**
     * Resolves a name recorded by [rename], walking outwards.
     *
     * @param name The name in the model
     * @return The name to emit, or null if no scope renamed it
     */
    fun resolveRename(name: String): String? {
        var scope: KotlinRenderScope? = this
        while (scope != null) {
            val emittedName = scope.renames[name]
            if (emittedName != null) {
                return emittedName
            }
            scope = scope.parent
        }
        return null
    }
}
