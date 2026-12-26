package net.prominic.groovyls;

import com.cleanroommc.groovyscript.sandbox.GroovyScriptSandbox;
import net.prominic.groovyls.classindex.ClassSource;
import net.prominic.groovyls.compiler.ILanguageServerContext;
import net.prominic.groovyls.compiler.ast.ASTNodeVisitor;
import net.prominic.groovyls.compiler.control.GroovyLSCompilationUnit;
import net.prominic.groovyls.compiler.documentation.DocumentationFactory;
import net.prominic.groovyls.config.ICompilationUnitFactory;
import net.prominic.groovyls.util.FileContentsTracker;
import org.codehaus.groovy.ast.expr.ConstantExpression;
import org.codehaus.groovy.control.CompilerConfiguration;
import org.eclipse.lsp4j.CompletionList;
import org.eclipse.lsp4j.CompletionParams;
import org.eclipse.lsp4j.DidOpenTextDocumentParams;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.TextDocumentIdentifier;
import org.eclipse.lsp4j.TextDocumentItem;
import org.eclipse.lsp4j.jsonrpc.messages.Either;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GroovyServicesTest {

    @Test
    void completionUsesTheVisitorForTheTemporaryPlaceholderSource() {
        URI uri = URI.create("file:///tmp/prefix.groovy");
        FileContentsTracker tracker = new FileContentsTracker();
        tracker.didOpen(new DidOpenTextDocumentParams(new TextDocumentItem(uri.toString(), "groovy", 1, "ItemSt")));

        ILanguageServerContext context = new ILanguageServerContext() {
            @Override
            public GroovyScriptSandbox getSandbox() {
                return null;
            }

            @Override
            public ClassSource getClassSource() {
                return null;
            }

            @Override
            public FileContentsTracker getFileContentsTracker() {
                return tracker;
            }

            @Override
            public DocumentationFactory getDocumentationFactory() {
                return new DocumentationFactory();
            }
        };

        AtomicInteger visits = new AtomicInteger();
        ASTNodeVisitor staleVisitor = new ASTNodeVisitor() {
            @Override
            public org.codehaus.groovy.ast.ASTNode getNodeAtLineAndColumn(URI document, int line, int column) {
                if (visits.getAndIncrement() > 0) {
                    throw new AssertionError("completion reused the visitor from before the placeholder edit");
                }
                return null;
            }
        };
        ASTNodeVisitor refreshedVisitor = new ASTNodeVisitor() {
            @Override
            public org.codehaus.groovy.ast.ASTNode getNodeAtLineAndColumn(URI document, int line, int column) {
                return new ConstantExpression(1);
            }
        };

        GroovyLSCompilationUnit unit = new GroovyLSCompilationUnit(
                new CompilerConfiguration(), null, new groovy.lang.GroovyClassLoader(), context) {
            @Override
            public ASTNodeVisitor recompileAndVisitASTIfContextChanged(URI contextUri) {
                return visits.get() == 0 ? staleVisitor : refreshedVisitor;
            }
        };
        ICompilationUnitFactory factory = new ICompilationUnitFactory() {
            @Override
            public void invalidateCompilationUnit() {}

            @Override
            public List<String> getAdditionalClasspathList() {
                return List.of();
            }

            @Override
            public void setAdditionalClasspathList(List<String> classpathList) {}

            @Override
            public GroovyLSCompilationUnit create(Path workspaceRoot, URI contextUri) {
                return unit;
            }
        };

        GroovyServices services = new GroovyServices(factory, context);
        services.setWorkspaceRoot(Path.of("/tmp"));
        CompletionParams params = new CompletionParams(new TextDocumentIdentifier(uri.toString()), new Position(0, 6));
        Either<List<org.eclipse.lsp4j.CompletionItem>, CompletionList> result =
                services.completion(params).join();

        assertNotNull(result);
        assertNotNull(result.getRight());
        assertFalse(result.getRight().getItems().isEmpty());
        assertTrue(result.getRight().getItems().stream().anyMatch(item -> "if".equals(item.getLabel())));
        assertEquals(1, visits.get());
    }
}
