package backend;

import IRGenerator.IrModule;
import IRGenerator.IrModule.*;
import IRGenerator.IRExprGenerator.*;
import semantic.symbolTable.symbol.Symbol;
import java.util.*;

/** 栈槽保存跨指令/调用的值，t0-t2 仅在单条 IR 内使用。 */
public class MipsGenerator {
    private final IrModule module;
    private final List<Quad> code;
    private final StringBuilder output = new StringBuilder();
    private final Map<Symbol, Integer> objects = new HashMap<>();
    private final Map<Temporary, Integer> temps = new HashMap<>();
    private final List<Value> arguments = new ArrayList<>();
    private int frameSize, nextLabel;
    private String functionName;

    public MipsGenerator(IrModule module, List<Quad> code) {
        this.module = module; this.code = code;
    }
    private void emit(String line) { output.append(line).append('\n'); }
    private String fresh() { return "asm_" + nextLabel++; }
    private static int align(int n, int alignment) {
        return Math.multiplyExact(Math.addExact(n, alignment - 1) / alignment, alignment);
    }
    private static String objectLabel(Symbol symbol) {
        return "obj_" + symbol.getScopeLevel() + "_" + symbol.getSymbolName();
    }

    public String generate() {
        output.setLength(0); nextLabel = 0;
        emit(".data");
        for (ObjectInfo info : module.objects.values()) {
            if (!info.global()) continue;
            if (!info.bytes()) emit(".align 2");
            emit(objectLabel(info.symbol()) + ":");
            if (info.initial().stream().allMatch(v -> v == 0)) emit(".space " + info.size());
            else {
                for (int i = 0; i < info.initial().size(); i += 16) {
                    StringJoiner values = new StringJoiner(", ");
                    for (int j = i; j < Math.min(i + 16, info.initial().size()); j++) {
                        values.add(Integer.toString(info.initial().get(j)));
                    }
                    emit((info.bytes() ? ".byte " : ".word ") + values);
                }
            }
        }
        // 数字字节避免源码字符串与汇编字符串的转义规则发生混淆。
        module.strings.forEach((name, value) -> {
            emit(name + ":");
            StringJoiner values = new StringJoiner(", ");
            for (int i = 0; i < value.length(); i++) values.add(Integer.toString(value.charAt(i) & 255));
            values.add("0"); emit(".byte " + values);
        });
        emit(".text"); emit(".globl main"); emit("main:");
        emit("jal fn_main"); emit("nop"); emit("li $v0, 10"); emit("syscall");
        for (int i = 0; i < code.size(); i++) {
            if (code.get(i).operator() != Operator.FUNC) throw new IllegalStateException("函数外存在执行指令");
            int end = i + 1;
            while (end < code.size() && code.get(end).operator() != Operator.END) end++;
            if (end == code.size()) throw new IllegalStateException("函数没有 END");
            generateFunction(code.subList(i, end + 1)); i = end;
        }
        return output.toString();
    }

    private void generateFunction(List<Quad> body) {
        objects.clear(); temps.clear(); arguments.clear();
        functionName = ((Function) body.get(0).result()).name();
        int offset = 8;
        // 先对函数整体扫一遍得到需要的栈空间大小
        for (Quad q : body) {
            if (q.operator() == Operator.ALLOC || q.operator() == Operator.PARAM) {
                Symbol symbol = ((Variable) q.result()).symbol();
                ObjectInfo info = module.objects.get(symbol);
                if (!objects.containsKey(symbol)) {
                    int alignment = info.bytes() && !(info.array() && info.parameter()) ? 1 : 4;
                    offset = align(offset, alignment);
                    objects.put(symbol, offset);
                    offset = Math.addExact(offset, info.size());
                }
            }
            if (q.result() instanceof Temporary temp && !temps.containsKey(temp)) {
                offset = align(offset, 4); temps.put(temp, offset); offset = Math.addExact(offset, 4);
            }
        }
        frameSize = align(offset, 8);
        emit("fn_" + functionName + ":");
        adjustStack(-frameSize);
        emit("sw $fp, 0($sp)"); emit("sw $ra, 4($sp)"); emit("move $fp, $sp");
        for (Quad q : body) translate(q);
        emit("exit_" + functionName + ":");
        emit("move $sp, $fp"); emit("lw $ra, 4($sp)"); emit("lw $t9, 0($sp)");
        adjustStack(frameSize); emit("move $fp, $t9"); emit("jr $ra"); emit("nop");
    }

    private void adjustStack(int bytes) {
        if (bytes >= Short.MIN_VALUE && bytes <= Short.MAX_VALUE) emit("addiu $sp, $sp, " + bytes);
        else { emit("li $t8, " + bytes); emit("addu $sp, $sp, $t8"); }
    }
    private void address(String target, String base, int offset) {
        if (offset >= Short.MIN_VALUE && offset <= Short.MAX_VALUE) emit("addiu " + target + ", " + base + ", " + offset);
        else { emit("li " + target + ", " + offset); emit("addu " + target + ", " + base + ", " + target); }
    }
    private void memory(String op, String register, String base, int offset) {
        if (offset >= Short.MIN_VALUE && offset <= Short.MAX_VALUE) emit(op + " " + register + ", " + offset + "(" + base + ")");
        else { address("$t8", base, offset); emit(op + " " + register + ", 0($t8)"); }
    }
    private void load(Value value, String register) {
        if (value instanceof Immediate i) emit("li " + register + ", " + i.value());
        else if (value instanceof Temporary t) memory("lw", register, "$fp", temps.get(t));
        else if (value instanceof Label l) emit("la " + register + ", " + l.name());
        else throw new IllegalArgumentException("不是数值操作数：" + value);
    }
    private void save(Value result, String register) {
        if (result != null) memory("sw", register, "$fp", temps.get((Temporary) result));
    }
    private void jump(String target) { emit("j " + target); emit("nop"); }

    private void translate(Quad q) {
        switch (q.operator()) {
            case FUNC, END, ALLOC -> {}
            case PARAM -> {
                int index = ((Immediate) q.left()).value();
                Symbol symbol = ((Variable) q.result()).symbol();
                ObjectInfo info = module.objects.get(symbol);
                memory("lw", "$t0", "$fp", Math.addExact(frameSize, Math.multiplyExact(index, 4)));
                memory(info.bytes() && !info.array() ? "sb" : "sw", "$t0", "$fp", objects.get(symbol));
            }
            case ADDR -> {
                Symbol symbol = ((Variable) q.left()).symbol();
                ObjectInfo info = module.objects.get(symbol);
                if (info.global()) emit("la $t0, " + objectLabel(symbol));
                else if (info.parameter() && info.array()) memory("lw", "$t0", "$fp", objects.get(symbol));
                else address("$t0", "$fp", objects.get(symbol));
                save(q.result(), "$t0");
            }
            case INDEX1, INDEX4 -> {
                load(q.left(), "$t0"); load(q.right(), "$t1");
                if (q.operator() == Operator.INDEX4) emit("sll $t1, $t1, 2");
                emit("addu $t2, $t0, $t1"); save(q.result(), "$t2");
            }
            case LOAD, LOAD8 -> {
                load(q.left(), "$t0");
                emit((q.operator() == Operator.LOAD8 ? "lbu" : "lw") + " $t1, 0($t0)");
                save(q.result(), "$t1");
            }
            case STORE, STORE8 -> {
                load(q.left(), "$t0"); load(q.right(), "$t1");
                emit((q.operator() == Operator.STORE8 ? "sb" : "sw") + " $t0, 0($t1)");
            }
            case ZERO -> {
                load(q.left(), "$t0"); load(q.right(), "$t1");
                String loop = fresh(), end = fresh(); emit(loop + ":");
                emit("beq $t1, $zero, " + end); emit("nop"); emit("sb $zero, 0($t0)");
                emit("addiu $t0, $t0, 1"); emit("addiu $t1, $t1, -1"); jump(loop); emit(end + ":");
            }
            case TRUNC8 -> { load(q.left(), "$t0"); emit("andi $t1, $t0, 255"); save(q.result(), "$t1"); }
            case LABEL -> emit(((Label) q.result()).name() + ":");
            case JUMP -> jump(((Label) q.result()).name());
            case BRNZ -> {
                load(q.left(), "$t0"); String skip = fresh();
                // 条件分支只跨过一条 jump，避免大函数超过 16 位分支距离。
                emit("beq $t0, $zero, " + skip); emit("nop");
                jump(((Label) q.result()).name()); emit(skip + ":");
            }
            case ARG -> arguments.add(q.left());
            case CALL -> {
                int size = align(Math.multiplyExact(arguments.size(), 4), 8);
                if (arguments.size() != ((Immediate) q.right()).value()) throw new IllegalStateException("参数 IR 不完整");
                adjustStack(-size);
                for (int i = 0; i < arguments.size(); i++) {
                    load(arguments.get(i), "$t0"); memory("sw", "$t0", "$sp", i * 4);
                }
                emit("jal fn_" + ((Function) q.left()).name()); emit("nop");
                adjustStack(size); arguments.clear(); save(q.result(), "$v0");
            }
            case RET -> {
                if (q.left() != null) load(q.left(), "$v0");
                jump("exit_" + functionName);
            }
            case READ_INT, READ_CHAR -> {
                emit("li $v0, " + (q.operator() == Operator.READ_INT ? 5 : 12)); emit("syscall");
                if (q.operator() == Operator.READ_CHAR) emit("andi $v0, $v0, 255");
                save(q.result(), "$v0");
            }
            case READ_STRING -> {
                load(q.left(), "$a0"); load(q.right(), "$a1"); String skip = fresh(), read = fresh();
                emit("blez $a1, " + skip); emit("nop");
                // 容量为 1 时只写终止符，避免部分 MARS 版本仍消耗一行输入。
                emit("li $t0, 1"); emit("bne $a1, $t0, " + read); emit("nop");
                emit("sb $zero, 0($a0)"); jump(skip);
                emit(read + ":"); emit("li $v0, 8"); emit("syscall"); emit(skip + ":");
            }
            case PRINT_INT, PRINT_CHAR, PRINT_STRING -> {
                load(q.left(), "$a0");
                int service = q.operator() == Operator.PRINT_INT ? 1 : q.operator() == Operator.PRINT_CHAR ? 11 : 4;
                emit("li $v0, " + service); emit("syscall");
            }
            default -> binary(q);
        }
    }

    private void binary(Quad q) {
        load(q.left(), "$t0"); load(q.right(), "$t1");
        switch (q.operator()) {
            case ADD -> emit("addu $t2, $t0, $t1");
            case SUB -> emit("subu $t2, $t0, $t1");
            case MUL -> { emit("mult $t0, $t1"); emit("mflo $t2"); }
            case DIV, MOD -> { emit("div $t0, $t1"); emit(q.operator() == Operator.DIV ? "mflo $t2" : "mfhi $t2"); }
            case LT -> emit("slt $t2, $t0, $t1");
            case GT -> emit("slt $t2, $t1, $t0");
            case LE -> { emit("slt $t2, $t1, $t0"); emit("xori $t2, $t2, 1"); }
            case GE -> { emit("slt $t2, $t0, $t1"); emit("xori $t2, $t2, 1"); }
            case EQ -> { emit("xor $t2, $t0, $t1"); emit("sltiu $t2, $t2, 1"); }
            case NE -> { emit("xor $t2, $t0, $t1"); emit("sltu $t2, $zero, $t2"); }
            default -> throw new IllegalArgumentException("未知计算指令：" + q.operator());
        }
        save(q.result(), "$t2");
    }
}
