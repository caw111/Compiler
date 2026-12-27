package backend;

import IRGenerator.IrModule;
import IRGenerator.IrModule.*;
import IRGenerator.IRExprGenerator.*;
import semantic.symbolTable.symbol.Symbol;
import java.util.*;

/** -O0 保留原始栈式翻译，竞速模式使用固定栈帧与寄存器分配。 */
public class MipsGenerator {
    private final IrModule module;
    private final List<Quad> code;
    private final StringBuilder output = new StringBuilder();
    private final Map<Symbol, Integer> objects = new HashMap<>();
    private final Map<Temporary, Integer> temps = new HashMap<>();
    private final Set<Value> alignedArrays = new HashSet<>();
    private final List<Value> arguments = new ArrayList<>();
    private int frameSize, nextLabel, cacheOffset;
    private String functionName;

    private final boolean fast;
    private Registers regs;

    public MipsGenerator(IrModule module, List<Quad> code, boolean fast) {
        this.fast = fast;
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
        emit("jal fn_main"); delay(); emit("li $v0, 10"); emit("syscall");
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
        objects.clear(); temps.clear(); arguments.clear(); alignedArrays.clear();
        functionName = ((Function) body.get(0).result()).name();
        regs = fast ? new Registers(body) : null;
        int offset = fast ? regs.outgoing : 8;
        int cacheBase = offset;
        for (Quad q : body) if (q.operator() == Operator.MEMO_CALL)
            offset += 8 + 4 * ((Immediate) q.right()).value();
        int savedBase = offset;
        if (fast) offset += (regs.saved.size() + (regs.nonLeaf ? 1 : 0)) * 4;
        boolean reuseFrame = fast && regs.nonLeaf;
        for (Quad q : body) {
            if (q.operator() == Operator.ALLOC || q.operator() == Operator.PARAM) {
                Variable v = (Variable) q.result();
                Symbol symbol = v.symbol();
                ObjectInfo info = module.objects.get(symbol);
                // 数组实参可能指向本次调用的局部数组，此时不能提前复用栈帧。
                if (info.array() && !info.parameter()) reuseFrame = false;
                if (!objects.containsKey(symbol) && reg(v) == null) {
                    boolean scalar = fast && !info.array();
                    offset = align(offset, !scalar && info.bytes() && !info.parameter() ? 1 : 4);
                    objects.put(symbol, offset);
                    offset = Math.addExact(offset, scalar ? 4 : info.size());
                }
            }
            if (q.result() instanceof Temporary temp && reg(temp) == null && !temps.containsKey(temp)) {
                offset = align(offset, 4); temps.put(temp, offset); offset = Math.addExact(offset, 4);
            }
        }
        frameSize = align(offset, 8);
        emit("fn_" + functionName + ":");
        if (frameSize != 0) adjustStack(-frameSize);
        cacheOffset = cacheBase;
        for (Quad q : body) if (q.operator() == Operator.MEMO_CALL) {
            memory("sw", "$zero", "$sp", cacheOffset);
            cacheOffset += 8 + 4 * ((Immediate) q.right()).value();
        }
        cacheOffset = cacheBase;
        if (fast) savedRegisters("sw", savedBase);
        else { emit("sw $fp, 0($sp)"); emit("sw $ra, 4($sp)"); emit("move $fp, $sp"); }

        String restart = "restart_" + functionName;
        if (reuseFrame) emit(restart + ":");
        Quad division = null;
        for (int i = 0; i < body.size(); i++) {
            Quad q = body.get(i);
            if (reuseFrame && q.operator() == Operator.CALL && arguments.size() <= 4
                    && body.get(i + 1).operator() == Operator.RET
                    && Objects.equals(q.result(), body.get(i + 1).left())) {
                // 所有实参先读完，再重装形参。非叶函数的普通值不占用 a0-a3。
                for (int j = 0; j < arguments.size(); j++) load(arguments.get(j), "$a" + j);
                arguments.clear();
                String callee = ((Function) q.left()).name();
                if (functionName.equals(callee)) jump(restart);
                else {
                    savedRegisters("lw", savedBase);
                    if (frameSize != 0) adjustStack(frameSize);
                    jump("fn_" + callee);
                }
                division = null;
                i++;
                continue;
            }
            // div 同时产生商和余数。只跨越明确不改写 HI/LO 和源操作数的指令。
            if (fast && (q.operator() == Operator.DIV || q.operator() == Operator.MOD)) {
                if (division != null && division.left().equals(q.left()) && division.right().equals(q.right())) {
                    String dst = target(q.result());
                    emit((q.operator() == Operator.DIV ? "mflo " : "mfhi ") + dst);
                    save(q.result(), dst);
                    continue;
                }
                division = q.right() instanceof Immediate ? null : q;
            } else if (division != null) {
                if (division.left().equals(q.result()) || division.right().equals(q.result())) division = null;
                else switch (q.operator()) {
                    case COPY, ADD, SUB, TRUNC8, MASK, ALLOC, LOAD, LOAD8, STORE, STORE8, ADDR, INDEX1, INDEX4 -> {}
                    default -> division = null;
                }
            }
            if (fast && body.size() < 1500 && (q.operator() == Operator.BRNZ || regs.fused.get(i))) {
                Quad comparison = q;
                if (regs.fused.get(i)) q = body.get(++i);
                // 优先令真分支顺序执行，反转条件后可省去一条跳转。
                boolean invert = i + 2 < body.size() && body.get(i + 1).operator() == Operator.JUMP
                        && body.get(i + 2).operator() == Operator.LABEL
                        && q.result().equals(body.get(i + 2).result());
                Value target = invert ? body.get(++i).result() : q.result();
                branch(comparison, invert, ((Label) target).name());
            } else if (fast && q.operator() == Operator.RET && (i == body.size() - 2 || frameSize == 0)) {
                if (q.left() != null) load(q.left(), "$v0");
                if (i != body.size() - 2) emit("jr $ra");
            } else translate(q);
        }
        emit("exit_" + functionName + ":");
        if (fast) savedRegisters("lw", savedBase);
        else { emit("move $sp, $fp"); emit("lw $ra, 4($sp)"); emit("lw $t9, 0($sp)"); }
        if (frameSize != 0) adjustStack(frameSize);
        if (!fast) emit("move $fp, $t9");
        emit("jr $ra"); delay();
    }

    private void branch(Quad q, boolean invert, String label) {
        String x = operand(q.left(), "$t0");
        Operator op = q.operator();
        if (op == Operator.BRNZ || op == Operator.EQ || op == Operator.NE) {
            String y = op == Operator.BRNZ ? "$zero" : operand(q.right(), "$t1");
            emit((invert != (op == Operator.EQ) ? "beq " : "bne ") + x + ", " + y + ", " + label);
            return;
        }
        if (q.right() instanceof Immediate c && c.value() == 0) {
            String mnemonic = switch (op) {
                case LT -> invert ? "bgez" : "bltz";
                case LE -> invert ? "bgtz" : "blez";
                case GE -> invert ? "bltz" : "bgez";
                case GT -> invert ? "blez" : "bgtz";
                default -> throw new IllegalStateException();
            };
            emit(mnemonic + " " + x + ", " + label);
            return;
        }
        boolean reverse = op == Operator.GT || op == Operator.LE;
        boolean negate = op == Operator.GE || op == Operator.LE;
        if (q.right() instanceof Immediate c && small(c.value() + (reverse ? 1 : 0))) {
            emit("slti $t2, " + x + ", " + (c.value() + (reverse ? 1 : 0)));
            negate ^= reverse;
        } else {
            String y = operand(q.right(), "$t1");
            emit("slt $t2, " + (reverse ? y + ", " + x : x + ", " + y));
        }
        emit((invert != negate ? "beq " : "bne ") + "$t2, $zero, " + label);
    }

    private void savedRegisters(String op, int offset) {
        if (regs.nonLeaf) { memory(op, "$ra", "$sp", offset); offset += 4; }
        for (String r : regs.saved) { memory(op, r, "$sp", offset); offset += 4; }
    }

    private void delay() { if (!fast) emit("nop"); }
    private String base() { return fast ? "$sp" : "$fp"; }
    private String reg(Value v) { return fast ? regs.assigned.get(v) : null; }
    private int slot(Value v) {
        return v instanceof Variable var ? objects.get(var.symbol()) : temps.get((Temporary) v);
    }
    private String operand(Value v, String scratch) {
        if (fast && v instanceof Immediate i && i.value() == 0) return "$zero";
        if (reg(v) != null) return reg(v);
        load(v, scratch);
        return scratch;
    }
    private String target(Value v) { return reg(v) == null ? "$t2" : reg(v); }
    private void move(String to, String from) {
        if (!to.equals(from)) emit("move " + to + ", " + from);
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
        if (reg(value) != null) move(register, reg(value));
        else if (value instanceof Immediate i) emit("li " + register + ", " + i.value());
        else if (value instanceof Temporary || value instanceof Variable) memory("lw", register, base(), slot(value));
        else if (value instanceof Label l) emit("la " + register + ", " + l.name());
        else throw new IllegalArgumentException("不是数值操作数：" + value);
    }
    private void save(Value result, String register) {
        if (result == null) return;
        if (reg(result) != null) move(reg(result), register);
        else memory("sw", register, base(), slot(result));
    }
    private void jump(String target) { emit("j " + target); delay(); }

    private void translate(Quad q) {
        switch (q.operator()) {
            case FUNC, END, ALLOC -> {}
            case COPY -> {
                if (reg(q.result()) != null) load(q.left(), reg(q.result()));
                else save(q.result(), operand(q.left(), "$t0"));
            }
            case PARAM -> {
                int index = ((Immediate) q.left()).value();
                Symbol symbol = ((Variable) q.result()).symbol();
                ObjectInfo info = module.objects.get(symbol);
                if (fast) {
                    String src = "$a" + index;
                    if (index >= 4) {
                        src = target(q.result());
                        memory("lw", src, "$sp", frameSize + (index - 4) * 4);
                    }
                    if (info.bytes() && !info.array()) {
                        emit("andi " + target(q.result()) + ", " + src + ", 255");
                        src = target(q.result());
                    }
                    save(q.result(), src);
                } else {
                    memory("lw", "$t0", "$fp", Math.addExact(frameSize, Math.multiplyExact(index, 4)));
                    memory(info.bytes() && !info.array() ? "sb" : "sw", "$t0", "$fp", objects.get(symbol));
                }
            }
            case ADDR -> {
                Symbol symbol = ((Variable) q.left()).symbol();
                ObjectInfo info = module.objects.get(symbol);
                String dst = fast ? target(q.result()) : "$t0";
                if (fast && info.array() && !info.bytes()) alignedArrays.add(q.result());
                if (info.global()) emit("la " + dst + ", " + objectLabel(symbol));
                else if (info.parameter() && info.array()) memory("lw", dst, base(), objects.get(symbol));
                else address(dst, base(), objects.get(symbol));
                save(q.result(), dst);
            }
            case INDEX1, INDEX4 -> {
                String ptr = operand(q.left(), "$t0"), dst = target(q.result());
                int scale = q.operator() == Operator.INDEX4 ? 4 : 1;
                if (fast && q.right() instanceof Immediate c && small(c.value() * scale)) {
                    address(dst, ptr, c.value() * scale);
                } else {
                    String index = operand(q.right(), "$t1");
                    if (scale == 4) { emit("sll $t1, " + index + ", 2"); index = "$t1"; }
                    emit("addu " + dst + ", " + ptr + ", " + index);
                }
                save(q.result(), dst);
            }
            case LOAD, LOAD8 -> {
                String ptr = operand(q.left(), "$t0"), dst = fast ? target(q.result()) : "$t1";
                memory(q.operator() == Operator.LOAD8 ? "lbu" : "lw", dst, ptr,
                        q.right() instanceof Immediate offset ? offset.value() : 0);
                save(q.result(), dst);
            }
            case STORE, STORE8 -> {
                String value = operand(q.left(), "$t0"), ptr = operand(q.right(), "$t1");
                memory(q.operator() == Operator.STORE8 ? "sb" : "sw", value, ptr,
                        q.result() instanceof Immediate offset ? offset.value() : 0);
            }
            case ZERO -> {
                int step = alignedArrays.contains(q.left()) ? 4 : 1;
                String store = step == 4 ? "sw" : "sb";
                if (fast && q.right() instanceof Immediate n && n.value() <= 8 * step) {
                    String ptr = operand(q.left(), "$t0");
                    for (int i = 0; i < n.value(); i += step) memory(store, "$zero", ptr, i);
                    break;
                }
                load(q.left(), "$t0"); load(q.right(), "$t1");
                String loop = fresh(), end = fresh(); emit(loop + ":");
                emit("beq $t1, $zero, " + end); delay(); memory(store, "$zero", "$t0", 0);
                emit("addiu $t0, $t0, " + step); emit("addiu $t1, $t1, -" + step); jump(loop); emit(end + ":");
            }
            case TRIANGLE -> {
                // 先保留 64 位乘积，再取右移一位后的低 32 位。
                String x = operand(q.left(), "$t0"), dst = target(q.result());
                emit("addiu $t1, " + x + ", -1");
                emit("multu " + x + ", $t1");
                emit("mflo $t1"); emit("mfhi $t2");
                emit("srl $t1, $t1, 1"); emit("sll $t2, $t2, 31");
                emit("or " + dst + ", $t1, $t2");
                save(q.result(), dst);
            }
            case TRUNC8, MASK -> {
                String dst = fast ? target(q.result()) : "$t1";
                int mask = q.right() instanceof Immediate m ? m.value() : 255;
                emit("andi " + dst + ", " + operand(q.left(), "$t0") + ", " + mask);
                save(q.result(), dst);
            }
            case LABEL -> emit(((Label) q.result()).name() + ":");
            case JUMP -> jump(((Label) q.result()).name());
            case BRNZ -> {
                load(q.left(), "$t0"); String skip = fresh();
                // 条件分支只跨过一条 jump，避免大函数超过 16 位分支距离。
                emit("beq $t0, $zero, " + skip); delay();
                jump(((Label) q.result()).name()); emit(skip + ":");
            }
            case ARG -> arguments.add(q.left());
            case CALL, MEMO_CALL -> {
                int size = align(Math.multiplyExact(arguments.size(), 4), 8);
                if (arguments.size() != ((Immediate) q.right()).value()) throw new IllegalStateException("参数 IR 不完整");
                if (fast) {
                    for (int i = 0; i < arguments.size(); i++) {
                        if (i < 4) load(arguments.get(i), "$a" + i);
                        else memory("sw", operand(arguments.get(i), "$t0"), "$sp", 4 * (i - 4));
                    }
                } else {
                    adjustStack(-size);
                    for (int i = 0; i < arguments.size(); i++) {
                        load(arguments.get(i), "$t0"); memory("sw", "$t0", "$sp", i * 4);
                    }
                }
                String callee = "fn_" + ((Function) q.left()).name();
                if (q.operator() == Operator.MEMO_CALL) cachedCall(callee);
                else { emit("jal " + callee); delay(); }
                if (!fast) adjustStack(size);
                arguments.clear(); save(q.result(), "$v0");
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
                emit("blez $a1, " + skip); delay();
                // 容量为 1 时只写终止符，避免部分 MARS 版本仍消耗一行输入。
                emit("li $t0, 1"); emit("bne $a1, $t0, " + read); delay();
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

    // 缓存属于当前调用帧，布局为 valid、返回值、全部参数。
    private void cachedCall(String callee) {
        String miss = fresh(), done = fresh();
        memory("lw", "$t0", "$sp", cacheOffset);
        emit("beq $t0, $zero, " + miss);
        for (int i = 0; i < arguments.size(); i++) {
            memory("lw", "$t0", "$sp", cacheOffset + 8 + i * 4);
            emit("bne $t0, $a" + i + ", " + miss);
        }
        memory("lw", "$v0", "$sp", cacheOffset + 4);
        jump(done);
        emit(miss + ":");
        for (int i = 0; i < arguments.size(); i++)
            memory("sw", "$a" + i, "$sp", cacheOffset + 8 + i * 4);
        emit("jal " + callee);
        memory("sw", "$v0", "$sp", cacheOffset + 4);
        emit("li $t0, 1");
        memory("sw", "$t0", "$sp", cacheOffset);
        emit(done + ":");
        cacheOffset += 8 + 4 * arguments.size();
    }

    private static boolean small(int n) { return n >= Short.MIN_VALUE && n <= Short.MAX_VALUE; }

    private void binary(Quad q) {
        Value a = q.left(), b = q.right();
        Operator op = q.operator();
        if (fast && a instanceof Immediate && (op == Operator.ADD || op == Operator.MUL)) {
            a = q.right(); b = q.left();
        }
        String x = operand(a, "$t0"), dst = target(q.result());
        if (fast && b instanceof Immediate c && immediate(op, x, c.value(), dst)) {
            save(q.result(), dst);
            return;
        }
        String y = operand(b, "$t1");
        String args = dst + ", " + x + ", " + y;
        switch (op) {
            case AND -> emit("and " + args);
            case ADD -> emit("addu " + args);
            case SUB -> emit("subu " + args);
            case MUL -> {
                if (fast) emit("mul " + args);
                else { emit("mult " + x + ", " + y); emit("mflo " + dst); }
            }
            case DIV, MOD -> {
                emit("div " + x + ", " + y);
                emit((op == Operator.DIV ? "mflo " : "mfhi ") + dst);
            }
            case LT -> emit("slt " + args);
            case GT -> emit("slt " + dst + ", " + y + ", " + x);
            case LE, GE -> {
                emit("slt " + (op == Operator.LE ? dst + ", " + y + ", " + x : args));
                emit("xori " + dst + ", " + dst + ", 1");
            }
            case EQ, NE -> {
                emit("xor " + args);
                emit(op == Operator.EQ ? "sltiu " + dst + ", " + dst + ", 1" : "sltu " + dst + ", $zero, " + dst);
            }
            default -> throw new IllegalArgumentException("未知计算指令：" + op);
        }
        save(q.result(), dst);
    }

    private boolean immediate(Operator op, String x, int n, String dst) {
        String args = dst + ", " + x + ", ";
        if (op == Operator.SUB) { n = -n; op = Operator.ADD; }
        if (op == Operator.ADD && small(n)) emit("addiu " + args + n);
        else if (op == Operator.LT && small(n)) emit("slti " + args + n);
        else if (op == Operator.EQ && n == 0) emit("sltiu " + args + "1");
        else if (op == Operator.NE && n == 0) emit("sltu " + dst + ", $zero, " + x);
        else if (op == Operator.MUL && Integer.bitCount(Math.abs(n)) == 1) {
            emit("sll " + args + Integer.numberOfTrailingZeros(n));
            if (n < 0 && n != Integer.MIN_VALUE) emit("subu " + dst + ", $zero, " + dst);
        } else if (op == Operator.MUL && (Integer.bitCount(n - 1) == 1 || Integer.bitCount(n + 1) == 1)) {
            boolean plus = Integer.bitCount(n - 1) == 1;
            emit("sll $t1, " + x + ", " + Integer.numberOfTrailingZeros(plus ? n - 1 : n + 1));
            emit((plus ? "addu " : "subu ") + dst + ", $t1, " + x);
        } else if ((op == Operator.DIV || op == Operator.MOD) && n != 0) {
            divideConstant(x, n, op == Operator.MOD, dst);
        } else return false;
        return true;
    }

    private void divideConstant(String x, int divisor, boolean mod, String dst) {
        long d = Math.abs((long) divisor);
        int k = 63 - Long.numberOfLeadingZeros(d);
        if (d == 1) {
            if (mod) move(dst, "$zero");
            else if (divisor < 0) emit("subu " + dst + ", $zero, " + x);
            else move(dst, x);
            return;
        }
        if (d == (1L << k)) {
            // 负数先加 2^k - 1 再算术右移，保证向零截断。
            if (k == 1) emit("srl $t1, " + x + ", 31");
            else {
                emit("sra $t1, " + x + ", 31");
                emit("srl $t1, $t1, " + (32 - k));
            }
            emit("addu $t2, " + x + ", $t1");
            if (mod && k <= 16) {
                emit("andi $t2, $t2, " + (d - 1));
                emit("subu " + dst + ", $t2, $t1");
                return;
            }
            emit("sra $t2, $t2, " + k);
            if (mod) emit("sll $t2, $t2, " + k);
        } else {
            // 误差上界 |x|*(m*d-2^p) <= 2^p 时，截断商可由乘积高位和符号修正得到。
            // 尝试去掉乘数的最高位及多余移位，避免每次都需要加回被除数。
            long unit = 1L << (31 + k);
            long m = (unit + d - 1) / d;
            if (m * d - unit > (1L << k)) m = (2 * unit + d - 1) / d;
            else k--;
            while (k > 0 && (m & 1) == 0) { m >>= 1; k--; }
            emit("li $t1, " + (int) m);
            emit("mult " + x + ", $t1"); emit("mfhi $t2");
            if (m > Integer.MAX_VALUE) emit("addu $t2, $t2, " + x);
            if (k > 0) emit("sra $t2, $t2, " + k);
            emit("srl $t1, " + x + ", 31");
            emit("addu $t2, $t2, $t1");
            if (mod) {
                if (!immediate(Operator.MUL, "$t2", (int) d, "$t2")) {
                    emit("li $t1, " + d); emit("mul $t2, $t2, $t1");
                }
            }
        }
        if (mod) emit("subu " + dst + ", " + x + ", $t2");
        else if (divisor < 0) emit("subu " + dst + ", $zero, $t2");
        else move(dst, "$t2");
    }
}
