# Dynamic Loader architecture

A `DynamicCompiler` owns the pending sources, the last successful source set, a standard javac file manager and the active class loader. A generation is the set of classes defined by one loader. Use one compiler per thread or serialize access externally.

```mermaid
flowchart TD
    Input[Strings and source files] --> Session[DynamicCompiler]
    Session -->|New names| Active[Current loader]
    Session -->|Replacement or rebuild| Candidate[Fresh loader]
    Active -->|Previous bytecode| Javac[JavaCompiler]
    Candidate -->|Cache miss| Javac
    Javac -->|Success| Files[Staged class files]
    Files --> Load[Load generated classes]
    Cache[Optional bytecode cache] -->|Full string build hit| Load
    Load -->|Successful reload| Swap[Activate new loader]
    Load --> Result[Classes and compilation result]
    Result --> Export[Directory or JAR]
```

## Choose a build operation

| Call | Inputs | Result |
| --- | --- | --- |
| `build()` | New sources | Compile against previous outputs and keep existing class identities. An empty batch returns the current classes. |
| `compile()` | Same as `build()` | Return a snapshot with classes, diagnostics, duration and export methods. Check `isSuccessful()` before exporting. |
| `replaceSource(name, text)` | A successfully compiled string source | Queue its replacement. The next build recompiles all sources. |
| `rebuild()` | Known sources, queued replacements and additions | Reload all classes in a fresh loader. Files are read again. Add newly created files explicitly. |

A failed javac batch discards staged bytecode. A failed reload leaves the last successful loader active. Pending changes are discarded on failure, so submit corrected replacements again. Rebuilding dependents is important when javac has inlined a constant.

## Reload a discount rule

```java
import java.util.function.IntSupplier;
import org.dvare.dynamic.compiler.DynamicCompiler;

public class Discounts {
    public static void main(String[] args) throws Exception {
        try (DynamicCompiler compiler = new DynamicCompiler()) {
            compiler.setCacheCapacity(2);
            compiler.addSource("Rate", "public class Rate { public static final int VALUE = 10; }");
            compiler.addSource("Discount", """
                    public class Discount implements java.util.function.IntSupplier {
                        public int getAsInt() { return Rate.VALUE; }
                    }
                    """);
            IntSupplier first = compiler.newInstance("Discount", IntSupplier.class);
            compiler.replaceSource("Rate", "public class Rate { public static final int VALUE = 25; }");
            compiler.rebuild();
            IntSupplier second = compiler.newInstance("Discount", IntSupplier.class);
            System.out.println(first.getAsInt());  // 10
            System.out.println(second.getAsInt()); // 25
            compiler.rebuild();
            System.out.println(compiler.getCacheHits()); // 1
        }
    }
}
```

Use an interface visible to the parent loader for values crossing generations. Old instances retain their original classes. Drop references to old instances, results and classes to allow garbage collection. The compiler tracks retired loaders weakly and closes reachable loaders when the session closes. Keep the session open while generated code may still load external dependencies.

## Isolation and dependencies

The default compiler delegates dependencies to the context class loader. Generated names resolve within their own loader first. For a clean classpath use `DynamicCompiler.isolated()` and add JARs or directories explicitly with `addClasspath(Path)`. This starts with the Java platform and excludes the application's classpath. Isolation controls visibility only. Java code still runs with the process's permissions. Compile trusted sources and dependencies only.

## Cache lifetime

The optional cache belongs to one compiler and defaults to zero entries. Set capacity to a positive number of complete builds. It evicts the least recently used entry when full. Each entry retains the source strings and class bytes. Size the cache for the memory available.

Only complete builds of named string sources without diagnostics are stored. File inputs, incremental additions and failed builds bypass storage. A hit loads bytes into a new loader, so static fields start fresh. Changing compiler options, release or classpath clears the cache. Use a new compiler if dependencies or annotation processors change in place. Leave caching disabled when processors depend on external state.
