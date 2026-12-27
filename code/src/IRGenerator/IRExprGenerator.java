package IRGenerator;

import lexer.TokenType;
import semantic.SemanticAnalyse;
import semantic.symbolTable.symbol.Symbol;
import syntax.AST.AstNode;
import java.util.*;
import static IRGenerator.IrModule.*;

/** 自顶向下遍历语法树；表达式返回操作数，语句追加四元式。 */
public class IRExprGenerator {
    public interface Value {}
    // 立即数
    public record Immediate(int value) implements Value {}
    // 临时变量，用来存储 IR 运行的结果
    public record Temporary(int id) implements Value {}
    // 代码标签 || 字符串标签
    public record Label(String name) implements Value {}
    // 变量的存储对象
    public record Variable(Symbol symbol) implements Value {}
    // 函数目标
    public record Function(String name) implements Value {}

    public enum Operator {
        AND,
        ADD, SUB, MUL, DIV, MOD, EQ, NE, LT, LE, GT, GE, TRUNC8, COPY, MASK, TRIANGLE,
        LABEL, JUMP, BRNZ, ALLOC, ADDR, INDEX1, INDEX4,
        LOAD, LOAD8, STORE, STORE8, ZERO,
        FUNC, END, PARAM, ARG, CALL, MEMO_CALL, RET,
        READ_INT, READ_CHAR, READ_STRING, PRINT_INT, PRINT_CHAR, PRINT_STRING
    }

    // 四元式
    public record Quad(Operator operator, Value left, Value right, Value result) {}

    private final SemanticAnalyse semantic;
    private final IrModule module = new IrModule();
    private final List<Quad> instructions = module.instructions;
    private final Deque<String> breakTargets = new ArrayDeque<>();
    private final Deque<String> continueTargets = new ArrayDeque<>();
    private int nextTempId, nextLabelId;
    private boolean globalDeclaration;
    private FunctionInfo currentFunction;

    public IRExprGenerator(SemanticAnalyse semantic) { this.semantic = semantic; }
    public IRExprGenerator() { this(null); }
    public IrModule getModule() { return module; }
    public List<Quad> getInstructions() { return List.copyOf(instructions); }
    private String newLabel() { return "L_" + nextLabelId++; }
    private void add(Operator op, Value a, Value b, Value result) {
        instructions.add(new Quad(op, a, b, result));
    }
    private Temporary emit(Operator op, Value a, Value b) {
        Temporary result = new Temporary(nextTempId++);
        add(op, a, b, result);
        return result;
    }
    private void emitLabel(String name) { add(Operator.LABEL, null, null, new Label(name)); }
    private void emitJump(String name) { add(Operator.JUMP, null, null, new Label(name)); }
    private void emitBranchNonzero(Value v, String name) { add(Operator.BRNZ, v, null, new Label(name)); }

    // named() 用来查找当前节点的子节点中名称为name的子节点，返回所有对应子节点
    private static List<AstNode> named(AstNode node, String name) {
        return node.getChildren().stream().filter(n -> name.equals(n.getName())).toList();
    }
    // child() 用来查找named找到的所有的子节点中的第一个
    private static AstNode child(AstNode node, String name) {
        return named(node, name).stream().findFirst().orElse(null);
    }

    // 判断符号存储的类型
    private static boolean isArray(Symbol symbol) { return symbol.getSymbolType().name().endsWith("Array"); }
    private static boolean isChar(Symbol symbol) { return symbol.getSymbolType().name().contains("Char"); }

    // 使用语义分析得到的节点和符号的关系，通过AST节点获得对应的符号
    private Symbol binding(AstNode node) {
        if (semantic == null) throw new IllegalStateException("生成变量/调用 IR 需要语义绑定");
        return semantic.getBinding(node);
    }

    // 从AST的根节点进行生成 IR ： 全局变量 -> main 函数 -> 递归处理
    public void generate(AstNode root) {
        if (semantic == null || !semantic.getErrorContent().isEmpty()) {
            throw new IllegalStateException("请先完成无错误的语义分析");
        }
        instructions.clear(); module.objects.clear(); module.functions.clear(); module.strings.clear();
        nextTempId = nextLabelId = 0;
        globalDeclaration = true;
        for (AstNode node : root.getChildren()) {
            if (node.isTerminal()) continue;
            if ("<ConstDecl>".equals(node.getName()) || "<VarDecl>".equals(node.getName())) {
                generateDeclaration(node);
            } else {
                globalDeclaration = false;
                generateFunction(node);
            }
        }
    }

    private void generateFunction(AstNode node) {
        Symbol symbol = binding(node);
        List<Symbol> parameters = new ArrayList<>();
        AstNode params = child(node, "<FuncFParams>");
        if (params != null) {
            for (AstNode param : named(params, "<FuncFParam>")) {
                Symbol s = binding(param);
                parameters.add(s);
                module.objects.put(s, new ObjectInfo(s, 1, isArray(s), isChar(s), false, true, List.of()));
            }
        }
        currentFunction = new FunctionInfo(symbol.getSymbolName(), List.copyOf(parameters),
                isChar(symbol), symbol.getSymbolType().name().equals("VoidFunc"));
        module.functions.put(currentFunction.name(), currentFunction);
        Function function = new Function(currentFunction.name());
        add(Operator.FUNC, null, null, function);
        for (int i = 0; i < parameters.size(); i++) {
            // 把第i个传进来的参数给对应符号
            add(Operator.PARAM, new Immediate(i), null, new Variable(parameters.get(i)));
        }
        generateBlock(Objects.requireNonNull(child(node, "<Block>")));
        // void 函数可隐式返回；非 void 落空分支在课程中为未定义行为。这个是函数末尾额外追加的兜底返回，可删除
        add(Operator.RET, currentFunction.returnsVoid() ? null : new Immediate(0), null, null);
        add(Operator.END, null, null, function);
        currentFunction = null;
    }

    // 对于变量的声明只有 <VarDef> 和 <ConstDef>
    private void generateDeclaration(AstNode node) {
        for (AstNode definition : node.getChildren()) {
            if ("<VarDef>".equals(definition.getName()) || "<ConstDef>".equals(definition.getName())) {
                generateVarDef(definition);
            }
        }
    }

    public void generateVarDef(AstNode node) {
        Symbol symbol = binding(node);
        AstNode dimension = child(node, "<ConstExp>");
        int length = dimension == null ? 1 : evalConst(dimension);
        if (length <= 0) throw new IllegalArgumentException("数组长度必须大于 0");
        AstNode init = child(node, "<InitVal>");
        if (init == null) init = child(node, "<ConstInitVal>");
        boolean constant = symbol.getSymbolType().name().startsWith("Const");
        boolean global = globalDeclaration || symbol.getSymbolType().name().startsWith("Static");
        List<Integer> initial = new ArrayList<>();
        List<AstNode> expressions = new ArrayList<>();
        String literal = null;
        if (init != null) {
            for (AstNode item : init.getChildren()) {
                if ("<Exp>".equals(item.getName()) || "<ConstExp>".equals(item.getName())) expressions.add(item);
                if (item.isTerminal() && item.getToken().getType() == TokenType.STRCON) {
                    literal = decodeLiteral(item.getToken().getLexeme());
                }
            }
        }
        // 如果使用string来初始化 char[]，通过这个string得到初始化list
        if (literal != null) {
            for (int i = 0; i < Math.min(length, literal.length()); i++) initial.add((int) literal.charAt(i));
        } else if (global || constant) {
            for (AstNode expression : expressions) initial.add(evalConst(expression));
        }
        if (initial.size() > length || expressions.size() > length) {
            throw new IllegalArgumentException("初始化元素超过对象长度");
        }
        if (global || constant || literal != null) {
            while (initial.size() < length) initial.add(0);
            // char 类型保证其中元素大小在 0-255 之间
            if (isChar(symbol)) initial.replaceAll(v -> v & 255);
        }
        ObjectInfo info = new ObjectInfo(symbol, length, isArray(symbol), isChar(symbol),
                global, false, List.copyOf(initial));
        module.objects.put(symbol, info);

        // 对于 global 对象，初始化数据已经登记到 module.objects 中，后面统一作为全局数据生成，不需要继续生成局部变量的初始化指令
        if (global) return;

        add(Operator.ALLOC, null, null, new Variable(symbol));
        if (init == null) return;
        // 获得当前对象的首地址
        Value base = emit(Operator.ADDR, new Variable(symbol), null);
        // 先清零尾部，再依次执行显式初始化表达式。通过 ZERO 把从base开始长度为 info.size() 的全部置为0
        if (info.array()) add(Operator.ZERO, base, new Immediate(info.size()), null);
        int count = initial.isEmpty() ? expressions.size() : initial.size();
        for (int i = 0; i < count; i++) {
            Value v = initial.isEmpty() ? generateExpr(expressions.get(i)) : new Immediate(initial.get(i));
            // 地址向后偏移
            Value address = i == 0 ? base : emit(info.bytes() ? Operator.INDEX1 : Operator.INDEX4, base, new Immediate(i));
            add(info.bytes() ? Operator.STORE8 : Operator.STORE, v, address, null);
        }
    }

    public void generateBlock(AstNode block) {
        for (AstNode node : block.getChildren()) {
            if (node.isTerminal()) continue;
            if ("<Stmt>".equals(node.getName())) generateStmt(node);
            else generateDeclaration(node);
        }
    }

    public void generateStmt(AstNode stmt) {
        List<AstNode> nodes = stmt.getChildren();
        AstNode first = nodes.get(0);
        if ("<LVal>".equals(first.getName())) { generateAssignment(stmt); return; }
        if ("<Block>".equals(first.getName())) { generateBlock(first); return; }
        if ("<Exp>".equals(first.getName())) { generateExpr(first); return; }
        switch (first.getToken().getType()) {
            case SEMICN -> {}
            case RETURNTK -> {
                AstNode exp = child(stmt, "<Exp>");
                Value v = exp == null ? null : generateExpr(exp);
                if (v != null && currentFunction != null && currentFunction.returnsChar()) v = truncate(v);
                add(Operator.RET, v, null, null);
            }
            case IFTK -> {
                String yes = newLabel(), no = newLabel(), end = newLabel();
                generateCond(child(stmt, "<Cond>"), yes, no);
//                if(child(stmt, "<Cond>") != null) {
//                    generateCond(child(stmt, "<Cond>"), yes, no);
//                }
//                else {
//                    AstNode decl = child(stmt, "<VarDecl>");
//                    AstNode def =  child(decl, "<VarDef>");
//                    generateVarDef(def);
//                    Symbol symbol = binding(def);
//                    Value addr = generateVariableAddress(def);
//                    Value value = emit((isChar(symbol)) ? Operator.LOAD8 : Operator.LOAD, addr, null);
//                    emitBranchNonzero(value, yes);
//                    emitJump(no);
//                }
                List<AstNode> branches = named(stmt, "<Stmt>");
                emitLabel(yes); generateStmt(branches.get(0)); emitJump(end);
                emitLabel(no);
                if (branches.size() > 1) generateStmt(branches.get(1));
                emitLabel(end);
            }
            case WHILETK -> {
                String cond = newLabel(), body = newLabel(), end = newLabel();
                emitLabel(cond); generateCond(child(stmt, "<Cond>"), body, end); emitLabel(body);
                breakTargets.push(end); continueTargets.push(cond);
                generateStmt(child(stmt, "<Stmt>"));
                // 栈中的标签位置是给 break 和 continue 使用的，递归处理完之后已经没有用了
                continueTargets.pop(); breakTargets.pop();
                emitJump(cond); emitLabel(end);
            }
//            case FORTK -> {
//                String cond = newLabel(), body = newLabel(), end = newLabel(), step = newLabel();
//                if("<ForInit>".equals(nodes.get(2).getName())) {
//                    generateAssignment(child(stmt, "<ForInit>"));
//                } else if("<VarDecl>".equals(nodes.get(2).getName())) {
//                    AstNode decl = child(stmt, "<VarDecl>");
//                    AstNode def = child(decl, "<VarDef>");
//                    generateVarDef(def);
//                }
//                emitLabel(cond);
//                if(child(stmt, "<Cond>") != null)  generateCond(child(stmt, "<Cond>"), body, end);
//
//                emitLabel(body);
//                breakTargets.push(end); continueTargets.push(step);
//                generateStmt(child(stmt, "<Stmt>"));
//                continueTargets.pop(); breakTargets.pop();
//                emitJump(step);
//
//                emitLabel(step);
//                if(child(stmt, "<ForStmt>") != null) {
//                    generateAssignment(child(stmt, "<ForStmt>"));
//                }
//                emitJump(cond);
//
//                emitLabel(end);
//            }
//            case DIVMOD -> generateDivMod(stmt);
            case BREAKTK -> emitJump(breakTargets.element());
            case CONTINUETK -> emitJump(continueTargets.element());
            case SWITCHTK -> generateSwitch(stmt);
            case PRINTFTK -> generatePrintf(stmt);
            // case CINTK -> generateCin(stmt);
            default -> throw new IllegalStateException("未知语句：" + first.getToken());
        }
    }

    private void generateSwitch(AstNode stmt) {
        Value v = generateExpr(child(stmt, "<Exp>"));
        String end = newLabel(), fallback = end;
        List<AstNode> cases = named(stmt, "<CaseStmt>");
        List<String> labels = new ArrayList<>();
        for (AstNode branch : cases) {
            String label = newLabel(); labels.add(label);
            AstNode number = child(branch, "<Number>");
            if (number == null) fallback = label;
            else emitBranchNonzero(emit(Operator.EQ, v, new Immediate(evalConst(number))), label);
        }
        emitJump(fallback);
        // 为 break 做准备
        breakTargets.push(end);
        for (int i = 0; i < cases.size(); i++) {
            emitLabel(labels.get(i));
            for (AstNode statement : named(cases.get(i), "<Stmt>")) generateStmt(statement);
        }
        breakTargets.pop(); emitLabel(end);
    }

//    public void generateDivMod(AstNode stmt) {
//        Value left = generateExpr(named(stmt, "<Exp>").get(0));
//        Value right = generateExpr(named(stmt, "<Exp>").get(1));
//        AstNode div = named(stmt,"<LVal>").get(0);
//        AstNode mod = named(stmt,"<LVal>").get(1);
//        Value divAddr = generateVariableAddress(div);
//        Value modAddr = generateVariableAddress(mod);
//        Value divResult = emit(Operator.DIV, left, right);
//        Value modResult = emit(Operator.MOD, left, right);
//        add(Operator.STORE, divResult, divAddr, null);
//        add(Operator.STORE, modResult, modAddr, null);
//    }

//    public void generateCin(AstNode stmt) {
//        AstNode lv = child(stmt, "<LVal>");
//        Value address = generateVariableAddress(lv);
//        Value v = emit(Operator.READ_INT, null, null);
//        add(Operator.STORE, v, address, null);
//    }

    public void generateAssignment(AstNode stmt) {
        AstNode lval = stmt.getChildren().get(0);
        Value address = generateVariableAddress(lval);
        Value v = generateExpr(stmt.getChildren().get(2));
        add(isChar(binding(lval)) ? Operator.STORE8 : Operator.STORE, v, address, null);
    }

    private Value generateVariableAddress(AstNode node) {
        Symbol symbol = binding(node);
        Value base = emit(Operator.ADDR, new Variable(symbol), null);
        AstNode index = child(node, "<Exp>");
        return index == null ? base : emit(isChar(symbol) ? Operator.INDEX1 : Operator.INDEX4,
                base, generateExpr(index));
    }

    // 获得当前节点的值
    public Value generateExpr(AstNode node) {
        List<AstNode> nodes = node.getChildren();
        return switch (node.getName()) {
            case "<Exp>", "<ConstExp>", "<Cond>" -> generateExpr(nodes.get(0));
            case "<Number>" -> new Immediate(number(node));
            case "<LVal>" -> {
                Symbol symbol = binding(node);
                Value address = generateVariableAddress(node);
                if (isArray(symbol) && child(node, "<Exp>") == null) yield address;
                yield emit(isChar(symbol) ? Operator.LOAD8 : Operator.LOAD, address, null);
            }
            case "<PrimaryExp>" -> generateExpr(nodes.get(0).isTerminal() ? nodes.get(1) : nodes.get(0));
            case "<UnaryExp>" -> {
                if (nodes.size() == 1) yield generateExpr(nodes.get(0));
                AstNode first = nodes.get(0);
                if ("<UnaryOp>".equals(first.getName())) {
                    Value value = generateExpr(nodes.get(1));
                    TokenType op = first.getChildren().get(0).getToken().getType();
                    if (op == TokenType.NOT) yield emit(Operator.EQ, value, new Immediate(0));
                    // else if (op == TokenType.PPLUS) yield emit(Operator.ADD, value, new Immediate(1));
                    Value result = op == TokenType.PLUS ? value : emit(Operator.SUB, new Immediate(0), value);
                    yield charExpr(node) ? truncate(result) : result;
                }
                if (first.getToken().getType() == TokenType.IDENFR) yield generateCall(node);
                Value value = generateExpr(nodes.get(nodes.size() - 1));
                yield charExpr(node) ? truncate(value) : value;
            }
            case "<AddExp>", "<MulExp>", "<RelExp>", "<EqExp>" -> {
                if (nodes.size() == 1) yield generateExpr(nodes.get(0));
                Value left = generateExpr(nodes.get(0)), right = generateExpr(nodes.get(2));
                Value result ;
//                if(nodes.get(1).getToken().getLexeme().equals("->")) {
//                    result = generateArrow(left, right);
//                } else {
//                    result = emit(binaryOperator(nodes.get(1).getToken().getType()), left, right);
//                }
//                if(nodes.get(1).getToken().getLexeme().equals("**")) {
//                    result = generateMMult(left, right);
//                } else if(nodes.get(1).getToken().getLexeme().equals("bitand")) {
//                    result = generateBitAnd(left, right);
//                } else if(nodes.get(1).getToken().getLexeme().equals("dist")) {
//                    result = generateDist(left, right);
//                } else {
                    result = emit(binaryOperator(nodes.get(1).getToken().getType()), left, right);
//                }
                yield charExpr(node) ? truncate(result) : result;
            }
            default -> throw new IllegalStateException("未知表达式：" + node.getName());
        };
    }

//    private Value generateBitAnd(Value left, Value right) {
//        return emit(Operator.AND, left, right);
//    }
//
//    private Value generateDist(Value left, Value right) {
//        Value temp = emit(Operator.SUB, left, right);
//        Value bool = emit(Operator.GT, temp, new Immediate(0));
//        String no = newLabel(), end = newLabel();
//        emitBranchNonzero(bool, end);
//        emitLabel(no);
//        add(Operator.SUB, new Immediate(0), temp, temp);
//        emitLabel(end);
//        return temp;
//    }
//
//    private Value generateMMult(Value left, Value right) {
//        Value temp = new Temporary(nextTempId++);
//        Value sum = new Temporary(nextTempId++);
//        add(Operator.ADD, left, right, temp);
//        add(Operator.COPY, temp, null, sum);
//        String loop = newLabel(), end = newLabel();
//        Value i = new Temporary(nextTempId++);
//        add(Operator.COPY, new Immediate(1), null, i);
//
//        emitLabel(loop);
//        emitBranchNonzero(emit(Operator.GE, i, right), end);
//        add(Operator.ADD, i, new Immediate(1), i);
//        add(Operator.MUL, sum, temp, sum);
//        emitJump(loop);
//
//        emitLabel(end);
//        return sum;
//    }

//    private Value generateArrow(Value left, Value right) {
//        String loop = newLabel(), end = newLabel();
//        Value sum = new Temporary(nextTempId++);
//        Value i = new Temporary(nextTempId++);
//        add(Operator.COPY, left, null, i);
//        add(Operator.COPY, new Immediate(0), null, sum);
//        emitLabel(loop);
//        add(Operator.ADD, i, sum, sum);
//        emitBranchNonzero(emit(Operator.EQ, i, right), end);
//        add(Operator.ADD, i, new Immediate(1), i);
//        emitJump(loop);
//        emitLabel(end);
//        return sum;
//    }

    // 只保留数值的低 8 位，使结果符合 char 的 0～255 范围
    private Value truncate(Value value) {
        return value instanceof Immediate i ? new Immediate(i.value() & 255) : emit(Operator.TRUNC8, value, null);
    }

    private Value generateCall(AstNode node) {
        Symbol symbol = binding(node);
        String name = symbol.getSymbolName();
        List<Value> args = new ArrayList<>();
        AstNode params = child(node, "<FuncRParams>");
        if (params != null) for (AstNode exp : named(params, "<Exp>")) args.add(generateExpr(exp));
        if (symbol.getIsBuiltin()) {
            switch (name) {
                case "get_int": return emit(Operator.READ_INT, null, null);
                case "get_char": return emit(Operator.READ_CHAR, null, null);
                case "get_string": add(Operator.READ_STRING, args.get(0), args.get(1), null); break;
                case "put_int": add(Operator.PRINT_INT, args.get(0), null, null); break;
                case "put_char": add(Operator.PRINT_CHAR, args.get(0), null, null); break;
                case "put_str", "put_string": add(Operator.PRINT_STRING, args.get(0), null, null); break;
                default: throw new IllegalStateException("未知内置函数：" + name);
            }
            return null;
        }
        // 实参全部求值后再传参，嵌套调用不会覆盖外层尚未传入的参数。
        for (int i = 0; i < args.size(); i++) add(Operator.ARG, args.get(i), new Immediate(i), null);
        Function function = new Function(name);
        if (symbol.getSymbolType().name().equals("VoidFunc")) {
            add(Operator.CALL, function, new Immediate(args.size()), null); return null;
        }
        Value result = emit(Operator.CALL, function, new Immediate(args.size()));
        return isChar(symbol) ? truncate(result) : result;
    }

    private void generatePrintf(AstNode stmt) {
        List<Value> args = new ArrayList<>();
        for (AstNode exp : named(stmt, "<Exp>")) args.add(generateExpr(exp));
        String format = decodeLiteral(stmt.getChildren().get(2).getToken().getLexeme());
        StringBuilder literal = new StringBuilder();
        int arg = 0;
        for (int i = 0; i < format.length(); i++) {
            char c = format.charAt(i);
            if (c == '%' && i + 1 < format.length() && "dcs".indexOf(format.charAt(i + 1)) >= 0) {
                printLiteral(literal.toString()); literal.setLength(0);
                char spec = format.charAt(++i);
                add(spec == 'd' ? Operator.PRINT_INT : spec == 'c' ? Operator.PRINT_CHAR : Operator.PRINT_STRING,
                        args.get(arg++), null, null);
            } else literal.append(c);
        }
        printLiteral(literal.toString());
    }

    private void printLiteral(String text) {
        if (text.isEmpty()) return;
        String label = "str_" + module.strings.size();
        module.strings.put(label, text);
        add(Operator.PRINT_STRING, new Label(label), null, null);
    }

    public void generateCond(AstNode node, String yes, String no) {
        List<AstNode> nodes = node.getChildren();
        String name = node.getName();
        if ("<Cond>".equals(name)) { generateCond(nodes.get(0), yes, no); return; }
        if ("<LOrExp>".equals(name) || "<LAndExp>".equals(name)) {
            if (nodes.size() == 1) { generateCond(nodes.get(0), yes, no); return; }
            String next = newLabel();
            if ("<LAndExp>".equals(name)) generateCond(nodes.get(0), next, no);
            else generateCond(nodes.get(0), yes, next);
            emitLabel(next); generateCond(nodes.get(2), yes, no); return;
        }
        emitBranchNonzero(generateExpr(node), yes);
        emitJump(no);
    }

    private boolean charExpr(AstNode node) {
        List<AstNode> nodes = node.getChildren();
        return switch (node.getName()) {
            case "<Number>" -> nodes.get(0).getToken().getType() == TokenType.CHARCON;
            case "<LVal>" -> isChar(binding(node));
            case "<PrimaryExp>" -> charExpr(nodes.get(0).isTerminal() ? nodes.get(1) : nodes.get(0));
            case "<UnaryExp>" -> {
                if (nodes.size() == 1) yield charExpr(nodes.get(0));
                AstNode first = nodes.get(0);
                if ("<UnaryOp>".equals(first.getName())) {
                    yield first.getChildren().get(0).getToken().getType() != TokenType.NOT && charExpr(nodes.get(1));
                }
                if (first.getToken().getType() == TokenType.IDENFR) yield isChar(binding(node));
                yield nodes.get(1).getToken().getType() == TokenType.CHARTK;
            }
            case "<RelExp>", "<EqExp>", "<LAndExp>", "<LOrExp>" -> nodes.size() == 1 && charExpr(nodes.get(0));
            default -> charExpr(nodes.get(0));
        };
    }

    private static int number(AstNode node) {
        var token = node.getChildren().get(0).getToken();
        return token.getType() == TokenType.INTCON ? (int) Long.parseLong(token.getLexeme())
                : decodeLiteral(token.getLexeme()).charAt(0);
    }

    // 计算这个节点对应的变量/数字的具体数值
    private int evalConst(AstNode node) {
        List<AstNode> nodes = node.getChildren();
        int result;
        switch (node.getName()) {
            case "<Number>": return number(node);
            case "<LVal>": {
                ObjectInfo info = module.objects.get(binding(node));
                if (info == null || info.initial().isEmpty()) throw new IllegalStateException("非常量引用");
                AstNode index = child(node, "<Exp>");
                return info.initial().get(index == null ? 0 : evalConst(index));
            }
            case "<PrimaryExp>": return evalConst(nodes.get(0).isTerminal() ? nodes.get(1) : nodes.get(0));
            case "<UnaryExp>": {
                if (nodes.size() == 1) return evalConst(nodes.get(0));
                if ("<UnaryOp>".equals(nodes.get(0).getName())) {
                    int v = evalConst(nodes.get(1));
                    result = switch (nodes.get(0).getChildren().get(0).getToken().getType()) {
                        case PLUS -> v; case MINU -> -v; case NOT -> v == 0 ? 1 : 0; // case PPLUS -> v+1;
                        default -> throw new IllegalStateException();
                    };
                } else result = evalConst(nodes.get(nodes.size() - 1));
                break;
            }
            default:
                if (nodes.size() == 1) return evalConst(nodes.get(0));
                int a = evalConst(nodes.get(0)), b = evalConst(nodes.get(2));
//                if(nodes.get(1).getToken().getType()
//                        == TokenType.ARROW) {
//                    long count = (long) b - a + 1;
//                    long sum = (long) a + b;
//                    result = (int) (count * sum / 2);
//                    break;
//                }
//                if(nodes.get(1).getToken().getType() == TokenType.MMULT) {
//                    long count = (long) a + b;
//                    long sum = count ;
//                    for(int i=1;i<b;i++) {
//                        sum *= count;
//                    }
//                    result = (int) sum;
//                    break;
//                }
//                if(nodes.get(1).getToken().getType() == TokenType.DIST) {
//                    return a>b ? a-b : b-a;
//                }
                result = switch (binaryOperator(nodes.get(1).getToken().getType())) {
                    case ADD -> a + b; case SUB -> a - b; case MUL -> a * b;
                    case DIV -> a / b; case MOD -> a % b; case AND -> a & b;
                    default -> throw new IllegalStateException("非常量算术运算");
                };
        }
        return charExpr(node) ? result & 255 : result;
    }

    private static Operator binaryOperator(TokenType type) {
        return switch (type) {
            case PLUS -> Operator.ADD; case MINU -> Operator.SUB; case MULT -> Operator.MUL;
            case DIV -> Operator.DIV; case MOD -> Operator.MOD; case EQL -> Operator.EQ;
            case NEQ -> Operator.NE; case LSS -> Operator.LT; case LEQ -> Operator.LE;
            case GRE -> Operator.GT; case GEQ -> Operator.GE;
            // case BITAND -> Operator.AND;
            default -> throw new IllegalArgumentException("未知二元运算：" + type);
        };
    }

    // 将普通的字符串中的转义符号变成转义符然后合成新的字符串
    public static String decodeLiteral(String source) {
        StringBuilder text = new StringBuilder();
        for (int i = 1; i < source.length() - 1; i++) {
            char c = source.charAt(i);
            if (c == '\\') {
                c = switch (source.charAt(++i)) {
                    case 'n' -> '\n'; case 't' -> '\t'; case 'r' -> '\r'; case '0' -> '\0';
                    case '\\' -> '\\'; case '\'' -> '\''; case '"' -> '"';
                    default -> throw new IllegalArgumentException("未知转义字符");
                };
            }
            text.append(c);
        }
        return text.toString();
    }

    // 课堂展示用三地址形式；printIr 仍提供原始四元式，便于逐条定位。
    public String listing(List<Quad> code) {
        StringBuilder text = new StringBuilder();
        for (ObjectInfo info : module.objects.values()) {
            if (!info.global()) continue;
            String name = format(new Variable(info.symbol()));
            text.append(declaration(info));
            if (!info.array()) text.append(" = ").append(info.initial().get(0));
            text.append('\n');
            if (info.array()) for (int i = 0; i < info.length(); i++)
                if (info.initial().get(i) != 0)
                    text.append(name).append('[').append(i).append("] = ").append(info.initial().get(i)).append('\n');
        }
        module.strings.forEach((name, value) -> text.append("string ").append(name).append(" = \"")
                .append(value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n")
                        .replace("\r", "\\r").replace("\t", "\\t").replace("\0", "\\0")).append("\"\n"));
        for (Quad q : code) {
            String a = format(q.left()), b = format(q.right()), z = format(q.result());
            String line = switch (q.operator()) {
                case FUNC -> {
                    FunctionInfo f = module.functions.get(((Function) q.result()).name());
                    yield "\n" + (f.returnsVoid() ? "void " : f.returnsChar() ? "char " : "int ") + z + "()";
                }
                case PARAM, ALLOC -> {
                    ObjectInfo info = module.objects.get(((Variable) q.result()).symbol());
                    yield info.global() ? "# local copy of " + z : declaration(info);
                }
                case END -> "end " + z;
                case COPY -> z + " = " + a;
                case ADDR -> z + " = &" + a;
                case INDEX1, INDEX4 -> z + " = &" + a + "[" + b + "]" + (q.operator() == Operator.INDEX4 ? "  # int" : "  # char");
                case LOAD, LOAD8 -> z + " = *" + (q.right() == null ? a : "(" + a + " + " + b + ")")
                        + (q.operator() == Operator.LOAD8 ? "  # u8" : "  # i32");
                case STORE, STORE8 -> "*" + (q.result() == null ? b : "(" + b + " + " + z + ")")
                        + " = " + a + (q.operator() == Operator.STORE8 ? "  # u8" : "  # i32");
                case MASK -> z + " = " + a + " & " + b;
                case TRIANGLE -> z + " = u64(" + a + ") * (" + a + " - 1) / 2  # low 32 bits";
                case ZERO -> "memzero " + a + ", " + b;
                case TRUNC8 -> z + " = " + a + " & 255";
                case ARG -> "push " + a;
                case CALL, MEMO_CALL -> "call " + a + (q.operator() == Operator.MEMO_CALL ? "  # memoized" : "")
                        + (q.result() == null ? "" : "\n" + z + " = RET");
                case RET -> q.left() == null ? "ret" : "ret " + a;
                case LABEL -> z + ":";
                case JUMP -> "goto " + z;
                case BRNZ -> "if " + a + " != 0 goto " + z;
                case READ_INT, READ_CHAR -> (q.result() == null ? "" : z + " = ")
                        + (q.operator() == Operator.READ_INT ? "get_int()" : "get_char()");
                case READ_STRING -> "get_string(" + a + ", " + b + ")";
                case PRINT_INT, PRINT_CHAR, PRINT_STRING -> q.operator().name().toLowerCase(Locale.ROOT) + "(" + a + ")";
                default -> z + " = " + a + " " + infix(q.operator()) + " " + b;
            };
            text.append(line).append('\n');
        }
        return text.toString();
    }

    private static String declaration(ObjectInfo info) {
        boolean constant = info.symbol().getSymbolType().name().startsWith("Const");
        return (info.parameter() ? "para " : info.array() ? "arr " : constant ? "const " : "var ")
                + (info.bytes() ? "char " : "int ") + format(new Variable(info.symbol()))
                + (info.array() ? info.parameter() ? "[]" : "[" + info.length() + "]" : "");
    }

    private static String infix(Operator op) {
        return switch (op) {
            case ADD -> "+"; case SUB -> "-"; case MUL -> "*"; case DIV -> "/"; case MOD -> "%";
            case EQ -> "=="; case NE -> "!="; case LT -> "<"; case LE -> "<="; case GT -> ">"; case GE -> ">=";
            case AND -> "&";
            default -> throw new IllegalArgumentException("未知二元运算 " + op);
        };
    }

    public String printIr() { return printIr(module.instructions); }
    public String printIr(List<Quad> code) {
        StringBuilder text = new StringBuilder();
        for (ObjectInfo info : module.objects.values()) {
            text.append("; object ").append(format(new Variable(info.symbol())))
                    .append(info.bytes() ? " u8" : " i32").append('[').append(info.length()).append(']')
                    .append(info.global() ? " global " : " local ").append(info.initial()).append('\n');
        }
        module.strings.forEach((name, value) -> text.append("; string ").append(name).append(" = ")
                .append(value.replace("\n", "\\n")).append('\n'));
        for (Quad q : code) text.append('(').append(q.operator()).append(", ").append(format(q.left()))
                .append(", ").append(format(q.right())).append(", ").append(format(q.result())).append(")\n");
        return text.toString();
    }

    private static String format(Value value) {
        if (value == null) return "_";
        if (value instanceof Immediate i) return Integer.toString(i.value());
        if (value instanceof Temporary t) return "%t" + t.id();
        if (value instanceof Label l) return l.name();
        if (value instanceof Function f) return "@" + f.name();
        Symbol s = ((Variable) value).symbol();
        return s.getSymbolName() + "@" + s.getScopeLevel();
    }
}
