package org.dvare.dynamic;

import org.dvare.dynamic.compiler.CompilerDiagnostic;
import org.dvare.dynamic.compiler.DynamicCompiler;
import org.dvare.dynamic.exceptions.DynamicCompilerException;
import org.junit.jupiter.api.Test;

import javax.tools.Diagnostic;
import static org.junit.jupiter.api.Assertions.*;

class CompilerDiagnosticTest {
    @Test
    void retainsLocationsAcrossRetries() throws Exception {
        try (DynamicCompiler compiler = new DynamicCompiler()) {
            compiler.addSource("Broken", "public class Broken {\n    int value = ;\n}");
            DynamicCompilerException error = assertThrows(DynamicCompilerException.class, compiler::build);
            CompilerDiagnostic problem = error.getDiagnostics().get(0);
            assertEquals(Diagnostic.Kind.ERROR, problem.kind());
            assertTrue(problem.source().endsWith("Broken.java"));
            assertEquals(2, problem.line());
            assertEquals(17, problem.column());
            assertFalse(problem.message().isBlank());
            assertEquals(error.getDiagnostics(), compiler.getDiagnostics());
            compiler.addSource("Fixed", "public class Fixed {}");
            assertNotNull(compiler.build().get("Fixed"));
            assertTrue(compiler.getDiagnostics().isEmpty());
            assertEquals(problem, error.getDiagnostics().get(0));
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
