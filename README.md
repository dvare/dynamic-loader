# Dynamic Loader

Compile Java strings and source trees in memory on JDK 17 or later. Load generated classes, invoke them through a shared interface, or export them to a directory or JAR.

## Compile and run

```java
import java.util.function.IntSupplier;
import org.dvare.dynamic.compiler.DynamicCompiler;

public class Example {
    public static void main(String[] args) throws Exception {
        try (DynamicCompiler compiler = new DynamicCompiler()) {
            compiler.setRelease(17);
            compiler.addSource("Price", "public record Price(int value) {}");
            compiler.build();
            compiler.addSource("Total", """
                    public class Total implements java.util.function.IntSupplier {
                        public int getAsInt() { return new Price(42).value(); }
                    }
                    """);
            IntSupplier total = compiler.newInstance("Total", IntSupplier.class);
            System.out.println(total.getAsInt()); // 42
        }
    }
}
```

For one class, use `DynamicCompiler.compile("Point", "public record Point(int x) {}")`. For multiple builds, `build()` returns all generated classes and throws `DynamicCompilerException` on compilation failure. Each successful batch adds new names. An empty build returns the current classes.

## Compile a directory and export a JAR

```java
try (DynamicCompiler compiler = new DynamicCompiler()) {
    compiler.addClasspath(Path.of("libs/pricing.jar"));
    compiler.addSourceDirectory(Path.of("src/rules"));
    CompilationResult result = compiler.compile();
    if (result.isSuccessful()) {
        result.writeToDirectory(Path.of("target/rules"));
        result.writeToJar(Path.of("target/rules.jar"));
    } else {
        result.getDiagnostics().forEach(System.err::println);
        throw result.getFailure();
    }
}
```

Import `java.nio.file.Path` and `org.dvare.dynamic.compiler.CompilationResult` for this example. Exports include nested classes and exclude external dependencies. The legacy constructor with `writeClassFile=true` writes to `target/dynamic-classes`.

Use trusted Java sources only. Compiled code runs with the application's permissions.

## Reloading rules

Use `replaceSource("Rate", updatedSource)` followed by `rebuild()` to load a new generation. Existing instances retain their original behavior. Use `DynamicCompiler.isolated()` for explicit dependencies and `setCacheCapacity(2)` to reuse bytecode for up to two complete string builds.

See [architecture and the runnable discount example](docs/architecture.md) for class loader lifetime, cache behavior and failed reloads.

[Maven Central](https://central.sonatype.com/artifact/org.dvare/dynamic-loader) · [MIT License](LICENSE)
