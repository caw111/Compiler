import IRGenerator.IRExprGenerator;
import backend.MipsGenerator;
import lexer.Lexer;
import lexer.Token;
import lexer.TokenType;
import optimize.Optimizer;
import semantic.SemanticAnalyse;
import syntax.AST.AstNode;
import syntax.Parser;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.io.BufferedWriter;
import java.util.*;

public class Compiler {
    public static void main(String[] args) throws Exception {
        Set<String> options = new HashSet<>(List.of(args));
        for (String option : options) {
            if (!Set.of("--ir", "--opt", "--no-opt", "-O0", "-O1").contains(option)) {
                throw new IllegalArgumentException("未知选项：" + option);
            }
        }
        boolean optimized = !options.contains("--no-opt") && !options.contains("-O0");
        // boolean optimized = false;
        // 错误源程序不能留下上一次编译成功时的目标文件。
        for (String name : List.of("mips.txt", "ir.txt", "ir_before.txt", "ir_after.txt",
                "quad_before.txt", "quad_after.txt")) {
            Files.deleteIfExists(Path.of(name));
        }
        Lexer lexer = new Lexer(Files.readString(Path.of("testfile.txt"), StandardCharsets.UTF_8));
        List<Token> tokens = new ArrayList<>();
        Token token;
        while ((token = lexer.nextToken()) != null) {
            if (token.getType() != TokenType.NOTE) tokens.add(token);
        }
        Parser parser = new Parser(tokens);
        AstNode root = parser.start();
        SemanticAnalyse semantic = new SemanticAnalyse(root);
        semantic.start();
        String errors = lexer.getErrorContent() + parser.getErrorContent() + semantic.getErrorContent();
        List<String> lines = new ArrayList<>(errors.lines().toList());
        lines.sort(Comparator.comparingInt(line -> Integer.parseInt(line.substring(0, line.indexOf(' ')))));
        Files.writeString(Path.of("error.txt"), String.join("\n", lines)
                + (lines.isEmpty() ? "" : "\n"), StandardCharsets.UTF_8);
        try (BufferedWriter symbols = Files.newBufferedWriter(Path.of("symbol.txt"), StandardCharsets.UTF_8);
             BufferedWriter tree = Files.newBufferedWriter(Path.of("parser.txt"), StandardCharsets.UTF_8);
             BufferedWriter lex =  Files.newBufferedWriter(Path.of("lexer.txt"), StandardCharsets.UTF_8) ) {
            if (!lines.isEmpty()) return;
            semantic.getSymbolTable().printSymbolTable(symbols);
            root.printTree(tree);
            for(var t : tokens) {
                lex.write(t + "\n");
            }
        }
        IRExprGenerator generator = new IRExprGenerator(semantic);
        generator.generate(root);
        var before = generator.getInstructions();
        var after = new Optimizer().optimize(generator.getModule());
        var code = optimized ? after : before;
        Files.writeString(Path.of("ir_before.txt"), generator.listing(before), StandardCharsets.UTF_8);
        Files.writeString(Path.of("ir_after.txt"), generator.listing(after), StandardCharsets.UTF_8);
        Path quadBefore = Path.of("quad_before.txt");
        Path quadAfter = Path.of("quad_after.txt");
        Files.writeString(quadBefore, generator.printIr(before), StandardCharsets.UTF_8);
        Files.writeString(quadAfter, generator.printIr(after), StandardCharsets.UTF_8);
        if (options.contains("--ir")) {
            Files.copy(optimized ? quadAfter : quadBefore, Path.of("ir.txt"));
        }
        String assembly = new MipsGenerator(generator.getModule(), code, optimized).generate();
        Files.writeString(Path.of("mips.txt"), assembly, StandardCharsets.UTF_8);
    }
}
