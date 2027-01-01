package org.dvare.dynamic;

import org.dvare.dynamic.compiler.DynamicCompiler;
import org.dvare.dynamic.exceptions.DynamicCompilerException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.function.IntSupplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ReloadTest {
    private static final String FIRST = "public class Rate { public static final int VALUE = 10; }";
    private static final String SECOND = "public class Rate { public static final int VALUE = 25; }";
    private static final String RULE = """
            public class Discount implements java.util.function.IntSupplier {
                public int getAsInt() { return Rate.VALUE; }
            }
            """;

    @Test
    void reloadsDependentConstantsWithoutChangingExistingInstances() throws Exception {
        try (DynamicCompiler compiler = new DynamicCompiler()) {
            compiler.addSource("Rate", FIRST);
            compiler.build();
            compiler.addSource("Discount", RULE);
            IntSupplier original = compiler.newInstance("Discount", IntSupplier.class);
            compiler.replaceSource("Rate", SECOND);
            compiler.rebuild();
            IntSupplier updated = compiler.newInstance("Discount", IntSupplier.class);
            assertThat(original.getAsInt()).isEqualTo(10);
            assertThat(updated.getAsInt()).isEqualTo(25);
            assertThat(updated.getClass().getClassLoader()).isNotSameAs(original.getClass().getClassLoader());
            assertThat(compiler.getCacheHits()).isZero();
        }
    }

    @Test
    void failedReplacementKeepsPreviousGenerationAndAllowsRetry() throws Exception {
        try (DynamicCompiler compiler = new DynamicCompiler()) {
            compiler.addSource("Rate", FIRST);
            Class<?> original = compiler.build().get("Rate");
            compiler.replaceSource("Rate", "invalid Java");
            assertThrows(DynamicCompilerException.class, compiler::rebuild);
            assertThat(compiler.getDiagnostics()).isNotEmpty();
            assertThat(compiler.build().get("Rate")).isSameAs(original);
            compiler.replaceSource("Rate", SECOND);
            assertThat(compiler.build().get("Rate").getField("VALUE").get(null)).isEqualTo(25);
            assertThrows(IllegalArgumentException.class, () -> compiler.replaceSource("Unknown", FIRST));
        }
    }

    @Test
    void cacheRestoresBytesWithoutSharingStaticState() throws Exception {
        try (DynamicCompiler compiler = new DynamicCompiler()) {
            compiler.setCacheCapacity(2);
            compiler.addSource("Counter", "public class Counter { public static int count; }");
            Class<?> first = compiler.build().get("Counter");
            first.getField("count").set(null, 7);
            Class<?> second = compiler.rebuild().get("Counter");
            assertThat(compiler.getCacheHits()).isOne();
            assertThat(first.getField("count").get(null)).isEqualTo(7);
            assertThat(second.getField("count").get(null)).isEqualTo(0);
            compiler.setRelease(17);
            compiler.rebuild();
            assertThat(compiler.getCacheHits()).isOne();
            compiler.clearCache();
            compiler.rebuild();
            assertThat(compiler.getCacheHits()).isOne();
        }
    }

    @Test
    void evictsPreviousVersionsWhenAtCapacity() throws Exception {
        try (DynamicCompiler compiler = new DynamicCompiler()) {
            compiler.setCacheCapacity(1);
            compiler.addSource("Rate", FIRST);
            compiler.build();
            compiler.replaceSource("Rate", SECOND);
            compiler.rebuild();
            compiler.replaceSource("Rate", FIRST);
            compiler.rebuild();
            assertThat(compiler.getCacheHits()).isZero();
            compiler.rebuild();
            assertThat(compiler.getCacheHits()).isOne();
        }
    }

    @Test
    void rereadsChangedFilesAndBypassesCache(@TempDir Path directory) throws Exception {
        try (DynamicCompiler compiler = new DynamicCompiler()) {
            compiler.setCacheCapacity(1);
            Path source = Files.writeString(directory.resolve("Rate.java"), FIRST);
            compiler.addSource(source.toFile());
            compiler.build();
            Files.writeString(source, SECOND);
            assertThat(compiler.rebuild().get("Rate").getField("VALUE").get(null)).isEqualTo(25);
            assertThat(compiler.getCacheHits()).isZero();
        }
    }

    @Test
    void isolatedCompilerSeesPlatformAndExplicitDependenciesOnly(@TempDir Path directory) throws Exception {
        try (DynamicCompiler compiler = DynamicCompiler.isolated();
             DynamicCompiler library = new DynamicCompiler()) {
            assertThrows(ClassNotFoundException.class, () -> compiler.getClassLoader().loadClass(DynamicCompiler.class.getName()));
            compiler.addSource("App", "public class App { org.dvare.dynamic.compiler.DynamicCompiler compiler; }");
            assertThrows(DynamicCompilerException.class, compiler::build);
            library.addSource("Rate", FIRST);
            Path jar = directory.resolve("rate.jar");
            library.compile().writeToJar(jar);
            compiler.addClasspath(jar);
            compiler.addSource("Discount", RULE);
            assertThat(compiler.newInstance("Discount", IntSupplier.class).getAsInt()).isEqualTo(10);
        }
    }

    @Test
    void independentCompilersKeepSameNamedClassesSeparate() throws Exception {
        try (DynamicCompiler left = new DynamicCompiler(); DynamicCompiler right = new DynamicCompiler()) {
            left.addSource("Rate", FIRST);
            right.addSource("Rate", SECOND);
            assertThat(left.build().get("Rate").getField("VALUE").get(null)).isEqualTo(10);
            assertThat(right.build().get("Rate").getField("VALUE").get(null)).isEqualTo(25);
        }
    }

    @Test
    void cacheHitsStillSupportExportsAndIncrementalCompilation(@TempDir Path directory) throws Exception {
        try (DynamicCompiler compiler = new DynamicCompiler()) {
            compiler.setCacheCapacity(2);
            compiler.addSource("Rate", FIRST);
            compiler.build();
            compiler.replaceSource("Rate", SECOND);
            compiler.build();
            compiler.replaceSource("Rate", FIRST);
            compiler.compile().writeToDirectory(directory);
            assertThat(directory.resolve("Rate.class")).isRegularFile();
            assertThat(compiler.getCacheHits()).isOne();
            compiler.addSource("Discount", RULE);
            assertThat(compiler.newInstance("Discount", IntSupplier.class).getAsInt()).isEqualTo(10);
        }
    }

    @Test
    void rejectsChangesAfterClosingAndInvalidCacheCapacity() throws Exception {
        DynamicCompiler compiler = new DynamicCompiler();
        assertThrows(IllegalArgumentException.class, () -> compiler.setCacheCapacity(-1));
        compiler.close();
        assertThrows(IllegalStateException.class, compiler::rebuild);
        assertThrows(IllegalStateException.class, () -> compiler.addSource("Rate", FIRST));
        assertThrows(IllegalStateException.class, () -> compiler.setCacheCapacity(2));
    }
}
