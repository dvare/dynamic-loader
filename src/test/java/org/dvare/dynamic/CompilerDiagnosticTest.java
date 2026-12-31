package org.dvare.dynamic;

import org.dvare.dynamic.compiler.CompilerDiagnostic;
import org.dvare.dynamic.compiler.DynamicCompiler;
import org.dvare.dynamic.exceptions.DynamicCompilerException;
import org.junit.jupiter.api.Test;

import javax.tools.Diagnostic;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

class CompilerDiagnosticTest {
    @Test
    void retainsLocationsAcrossRetries() throws Exception {
        try (DynamicCompiler compiler = new DynamicCompiler()) {
            compiler.addSource("Broken", "public class Broken {\n    int value = ;\n}");
            DynamicCompilerException error = assertThrows(DynamicCompilerException.class, compiler::build);
            assertThat(error.getDiagnostics()).first().satisfies(problem -> {
                assertThat(problem)
                        .extracting(CompilerDiagnostic::kind, CompilerDiagnostic::line, CompilerDiagnostic::column)
                        .containsExactly(Diagnostic.Kind.ERROR, 2L, 17L);
                assertThat(problem.source()).endsWith("Broken.java");
                assertThat(problem.message()).isNotBlank();
            });
            CompilerDiagnostic problem = error.getDiagnostics().get(0);
            assertThat(compiler.getDiagnostics()).containsExactlyElementsOf(error.getDiagnostics());
            compiler.addSource("Fixed", "public class Fixed {}");
            assertThat(compiler.build()).hasEntrySatisfying("Fixed",
                    compiled -> assertThat(compiled).isNotNull());
            assertThat(compiler.getDiagnostics()).isEmpty();
            assertThat(error.getDiagnostics()).first().isEqualTo(problem);
        }
    }

    @Test
    void closingIsIdempotent() throws Exception {
        DynamicCompiler compiler = new DynamicCompiler();
        compiler.close();
        compiler.close();
        assertThrows(IllegalStateException.class, compiler::build);
    }
}
