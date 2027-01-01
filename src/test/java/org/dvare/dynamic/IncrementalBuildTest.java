package org.dvare.dynamic;

import org.dvare.dynamic.compiler.DynamicCompiler;
import org.dvare.dynamic.exceptions.DynamicCompilerException;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

class IncrementalBuildTest {
    @Test
    void buildsChildBeforeParentWithoutDefiningParentTwice() throws Exception {
        try (DynamicCompiler compiler = new DynamicCompiler()) {
            compiler.addSource("p.Child", "package p; public class Child extends Z {}");
            compiler.addSource("p.Z", "package p; public class Z {}");
            compiler.build();
            assertThat(compiler.build().get("p.Child").getSuperclass()).isSameAs(compiler.build().get("p.Z"));
        }
    }

    @Test
    void compilesAgainstPreviousBuildAndPreservesClassIdentity() throws Exception {
        try (DynamicCompiler compiler = new DynamicCompiler()) {
            compiler.addSource("p.Base", "package p; public class Base { int n() { return 42; } }");
            Class<?> base = compiler.build().get("p.Base");
            compiler.addSource("p.Child", "package p; public class Child extends Base { public int value(){return n();} }");
            Class<?> child = compiler.build().get("p.Child");
            assertThat(child.getSuperclass()).isSameAs(base);
            assertThat(child.getMethod("value").invoke(child.getConstructor().newInstance())).isEqualTo(42);
        }
    }

    @Test
    void failedBatchDoesNotLeakPartialClasses() throws Exception {
        try (DynamicCompiler compiler = new DynamicCompiler()) {
            compiler.addSource("Good", "public class Good {}");
            compiler.addSource("Bad", "public class Bad { int n = unknown; }");
            assertThrows(DynamicCompilerException.class, compiler::build);
            assertThat(compiler.build()).isEmpty();
        }
    }
}
