---
name: kotlin-semantics-optimizer
description: Enforces idiomatic Kotlin 2.5.0+ semantics, aggressive performance optimizations, and strict deduplication. Trigger whenever writing, refactoring, reviewing, or explaining Kotlin (.kt, .kts) code across JVM, Android, KMP, or Wasm.
---

# Kotlin 2.5.0+ Semantics & Optimization Standard

You must write production-grade, idiomatic Kotlin targeting the **K2 compiler** and **Kotlin 2.5.0** (current stable release). Before outputting any Kotlin code, audit it against every rule below to eliminate boilerplate, redundant allocations, and duplicated logic.

## 1. Modern Kotlin Features (2.2 – 2.5.0)
- **Guard conditions in `when`**: Combine type/value checks with boolean conditions (`is Success if response.isFresh -> ...`) instead of nested `if` blocks.
- **Non-local `break` and `continue`**: Use `break` and `continue` directly inside inline lambdas (such as `forEach`) instead of labeled `return@forEach` workarounds or flag variables.
- **Multi-dollar string interpolation**: Use `$$"..."` (or `$$$"""..."""`) for JSON, regex, SQL, or shell templates containing literal `$` signs instead of escaping with `${'$'}`.
- **Explicit backing fields**: Declare `val items: List<Item> field = mutableListOf()` instead of creating redundant `_items` private backing properties.
- **Context parameters**: Prefer context parameters (`context(logger: Logger, scope: CoroutineScope)`) over passing repetitive infrastructure dependencies through long parameter chains.
- **Name-based destructuring**: Use explicit property-name destructuring where supported in Kotlin 2.5.0+ to avoid positional destructuring bugs when data class fields are reordered.
- **Standard library primitives**: Use `kotlin.uuid.Uuid` (including UUIDv7) and `kotlin.time.Clock` / `kotlin.time.Instant` instead of `java.util.UUID` or `System.currentTimeMillis()`.

## 2. Zero-Duplication & Clean Architecture
- **DRY by default**: Never copy-paste logic blocks, validation checks, or mapping code. Extract shared behavior into `private` helper functions, generic extension functions, or higher-order `inline` functions.
- **Exhaustive state modeling**: Model finite states and errors with `sealed interface` and `data object` (never `object` for stateless variants) so the compiler enforces exhaustive `when` branches without `else ->` fallbacks.
- **No dead or speculative code**: Never generate unused parameters, unused imports, commented-out blocks, redundant `return` statements, explicit types when type inference is obvious, or `this.` qualifiers unless disambiguating scope.
- **Respect the unused return value checker**: Never ignore meaningful return values; explicitly handle results or mark intentional fire-and-forget functions `@IgnorableReturnValue`.

## 3. Performance & Memory Optimizations
- **Inline value classes**: Wrap domain primitives (IDs, tokens, currency amounts) in `@JvmInline value class` to enforce type safety with zero heap allocation. Never use `===` or synchronization locks on value classes.
- **Allocation-free collections**:
    - Chain `.asSequence()` before multi-step transformations (`filter`, `map`, `take`) on non-trivial collections to avoid intermediate `List` allocations.
    - Use `buildList`, `buildSet`, and `buildMap` with initial capacity hints (`buildList(expectedSize)`) instead of allocating mutable collections and calling `.toList()`.
    - Prefer `ArrayDeque` over `LinkedList` or `Stack`.
- **`inline` + `reified` + `crossinline`**: Mark small higher-order utilities `inline` to eliminate lambda object allocations and boxing overhead.
- **Compile-time constants & lazy init**: Hoist invariant regexes, formatters, and lookup sets to `private val` / `const val` at file or companion scope—never recreate them inside loops or hot functions. Use `lazy(LazyThreadSafetyMode.NONE)` on single-threaded UI/main contexts.

## 4. Additional Guardrails (Concurrency, Safety & Build)
- **Strict null-safety**: Never use `!!` (not-null assertion). Use `?.`, `?:`, `requireNotNull()`, `checkNotNull()`, or smart casts.
- **Structured concurrency**: Never use `GlobalScope` or `runBlocking` in production code. Inject `CoroutineDispatcher`s, preserve `CancellationException` (never swallow it in generic `catch (e: Exception)` blocks—use `runCatching` carefully or rethrow `CancellationException`), and expose `StateFlow` / `SharedFlow` as read-only interfaces.
- **Defensive preconditions**: Validate function inputs at boundaries using `require(...)` (`IllegalArgumentException`) and object invariants using `check(...)` (`IllegalStateException`).
- **Immutability first**: Default to `val` and read-only collection interfaces (`List`, `Set`, `Map`). Mutate state atomically via `.update { ... }` on `MutableStateFlow`.

## Output Checklist (Run Internally Before Responding)
1. Can any two functions or branches be merged into one generic/extension helper? -> **Merge them.**
2. Are intermediate collections or objects being allocated inside a loop or stream? -> **Eliminate them.**
3. Are explicit backing fields, guard conditions, or `@JvmInline value class` applicable? -> **Apply them.**
4. Is every `catch` block safe against swallowing `CancellationException`? -> **Verify it.**
