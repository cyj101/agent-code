package cn.edu.sit.agent.rag;

import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.*;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.expr.ObjectCreationExpr;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;

public final class CodeAnalyzer
{
    List<CodeRelation> analyze(String path, Optional<CompilationUnit> unit)
    {
        if (unit.isEmpty()) return List.of();
        CompilationUnit source = unit.get();
        var relations = new LinkedHashSet<CodeRelation>();
        source.getImports().forEach(imported -> relations.add(new CodeRelation(path, "file", null,
                imported.getNameAsString() + (imported.isAsterisk() ? ".*" : ""), "imports")));
        for (var type : source.findAll(TypeDeclaration.class))
        {
            String owner = typeName(type);
            if (type instanceof ClassOrInterfaceDeclaration declaration)
            {
                declaration.getExtendedTypes().forEach(parent -> relations.add(
                        new CodeRelation(path, owner, null, parent.getNameWithScope(), "extends")));
                declaration.getImplementedTypes().forEach(parent -> relations.add(
                        new CodeRelation(path, owner, null, parent.getNameWithScope(), "implements")));
            } else if (type instanceof EnumDeclaration declaration)
            {
                declaration.getImplementedTypes().forEach(parent -> relations.add(
                        new CodeRelation(path, owner, null, parent.getNameWithScope(), "implements")));
            } else if (type instanceof RecordDeclaration declaration)
            {
                declaration.getImplementedTypes().forEach(parent -> relations.add(
                        new CodeRelation(path, owner, null, parent.getNameWithScope(), "implements")));
            }
            for (var member : type.getMembers())
            {
                if (member instanceof CallableDeclaration<?> callable)
                {
                    relations.add(new CodeRelation(path, owner, path, callableName(type, callable), "contains"));
                } else if (member instanceof CompactConstructorDeclaration)
                {
                    relations.add(new CodeRelation(path, owner, path, compactName(type), "contains"));
                }
            }
        }
        for (var call : source.findAll(MethodCallExpr.class))
        {
            enclosingCallable(call).ifPresent(caller ->
                    relations.add(new CodeRelation(path, caller, null, call.getNameAsString(), "calls")));
        }
        return List.copyOf(relations);
    }

    static String typeName(TypeDeclaration<?> type)
    {
        Node parent = type.getParentNode().orElse(null);
        while (parent != null)
        {
            if (parent instanceof TypeDeclaration<?> owner) return typeName(owner) + "." + type.getNameAsString();
            parent = parent.getParentNode().orElse(null);
        }
        return type.getNameAsString();
    }

    static String callableName(TypeDeclaration<?> type, CallableDeclaration<?> callable)
    {
        return signature(type, callable.getNameAsString(), callable.getParameters());
    }

    static String compactName(TypeDeclaration<?> type)
    {
        RecordDeclaration record = (RecordDeclaration) type;
        return signature(type, record.getNameAsString(), record.getParameters());
    }

    private static String signature(TypeDeclaration<?> type, String name, List<Parameter> parameters)
    {
        return typeName(type) + "." + name + parameters.stream()
                .map(parameter -> parameter.getType().asString() + (parameter.isVarArgs() ? "..." : ""))
                .collect(Collectors.joining(",", "(", ")"));
    }

    private static Optional<String> enclosingCallable(MethodCallExpr call)
    {
        for (Node node = call.getParentNode().orElse(null); node != null; node = node.getParentNode().orElse(null))
        {
            Node owner = node.getParentNode().orElse(null);
            if (node instanceof CallableDeclaration<?> callable && owner instanceof TypeDeclaration<?> type)
            {
                return Optional.of(callableName(type, callable));
            }
            if (node instanceof CompactConstructorDeclaration && owner instanceof RecordDeclaration type)
            {
                return Optional.of(compactName(type));
            }
            if (node instanceof BodyDeclaration<?> || node instanceof ObjectCreationExpr creation
                    && creation.getAnonymousClassBody().isPresent()) return Optional.empty();
        }
        return Optional.empty();
    }
}
