package optimize;

import IRGenerator.IRExprGenerator.*;
import IRGenerator.IrModule;
import java.util.*;
import static IRGenerator.IRExprGenerator.Operator.*;

public final class Optimizer {
    public List<Quad> optimize(IrModule module) {
        List<Quad> code = promote(module, module.instructions);
        // 函数内联
        for (int round = 0; round < 3; round++) {
            List<Quad> expanded = inlineLeaves(code, module);
            if (expanded == code) break;
            code = expanded;
        }
        // 删除死函数，再次标量优化
        code = promote(module, liveFunctions(code));
        Products products = new Products(code);
        Set<Value> pure = pureFunctions(code);
        // 查找纯函数，放入recursive中
        Set<Value> recursive = new HashSet<>();
        Value owner = null;
        for (Quad q : code) {
            if (q.operator() == FUNC) owner = q.result();
            if (q.operator() == CALL && pure.contains(owner) && owner.equals(q.left())) recursive.add(owner);
        }
        // 提取出单个函数
        List<Quad> reduced = new ArrayList<>();
        for (int i = 0; i < code.size();) {
            int end = i;
            while (code.get(end).operator() != END) end++;
            List<Quad> body = code.subList(i, end + 1);
            Set<Value> defined = new HashSet<>(), mutable = new HashSet<>();
            for (Quad q : body) {
                if (q.result() instanceof Temporary t && !defined.add(t)) mutable.add(t);
            }
            body = reachable(simplify(body, pure, mutable));
            // 这三步依赖临时量单赋值。多次定义时由末尾的 cleanup 按活跃性删除死赋值。
            if (mutable.isEmpty()) body = eliminateDead(forwardCopies(products.run(body)));
            // 循环内递归函数调用缓存
            cacheLoopCalls(body, recursive);
            reduced.addAll(body);
            i = end + 1;
        }
        // 分支函数内联，删除死代码，标量提升
        reduced = promote(module, liveFunctions(new BranchInliner(module).run(reduced)));
        // 循环优化
        Loops loops = new Loops(reduced, module);
        List<Quad> result = new ArrayList<>();
        for (int i = 0; i < reduced.size();) {
            int end = i;
            while (reduced.get(end).operator() != END) end++;
            result.addAll(cleanup(loops.run(reduced.subList(i, end + 1))));
            i = end + 1;
        }
        return result;
    }

    // 不可达函数删除
    private List<Quad> liveFunctions(List<Quad> code) {
        Map<Value, Set<Value>> calls = new HashMap<>();
        Value owner = null;
        for (Quad q : code) {
            if (q.operator() == FUNC) {
                owner = q.result();
                calls.put(owner, new HashSet<>());
            } else if (q.operator() == CALL || q.operator() == MEMO_CALL) calls.get(owner).add(q.left());
        }
        Set<Value> used = new HashSet<>();
        Deque<Value> work = new ArrayDeque<>();
        work.push(new Function("main"));
        while (!work.isEmpty()) {
            Value fn = work.pop();
            if (used.add(fn)) work.addAll(calls.getOrDefault(fn, Set.of()));
        }
        List<Quad> result = new ArrayList<>();
        for (Quad q : code) {
            if (q.operator() == FUNC) owner = q.result();
            if (used.contains(owner)) result.add(q);
        }
        return result;
    }

    // 标量提升，该文法不允许对标量取址传参。数组形参的值本身就是指针。
    private List<Quad> promote(IrModule module, List<Quad> code) {
        Map<Value, Variable> scalar = new HashMap<>();
        Map<Value, Variable> globals = new HashMap<>();
        Set<Variable> written = new LinkedHashSet<>(), shared = new HashSet<>();
        Function main = new Function("main");
        // reentrant：用于判断 main 函数是否可能被再次调用
        boolean inMain = false, reentrant = false;
        for (Quad q : code) {
            if (q.operator() == FUNC) inMain = main.equals(q.result());
            if (q.operator() == CALL && main.equals(q.left())) reentrant = true;
            if (q.operator() == ADDR && q.left() instanceof Variable v) {
                var info = module.objects.get(v.symbol());
                if (info.global() && !info.array()) {
                    globals.put(q.result(), v);
                    if (!inMain) shared.add(v);
                }
            }
            if ((q.operator() == STORE || q.operator() == STORE8) && globals.containsKey(q.right()))
                written.add(globals.get(q.right()));
        }
        Set<Variable> privateMain = new LinkedHashSet<>(written);
        privateMain.removeAll(shared);
        if (reentrant) privateMain.clear();
        List<Quad> result = new ArrayList<>();
        for (Quad q : code) {
            if (q.operator() == FUNC && main.equals(q.result())) {
                result.add(q);
                for (Variable v : privateMain) {
                    result.add(new Quad(ALLOC, null, null, v));
                    result.add(new Quad(COPY, new Immediate(module.objects.get(v.symbol()).initial().get(0)), null, v));
                }
                continue;
            }
            if (q.operator() == ADDR) {
                Variable v = (Variable) q.left();
                var info = module.objects.get(v.symbol());
                if (!info.array() && (!info.global() || privateMain.contains(v) || !written.contains(v))) {
                    scalar.put(q.result(), v);
                    continue;
                }
                if (info.parameter()) q = new Quad(COPY, v, null, q.result());
            } else if ((q.operator() == LOAD || q.operator() == LOAD8) && scalar.containsKey(q.left())) {
                Variable v = scalar.get(q.left());
                var info = module.objects.get(v.symbol());
                Value source = info.global() && !written.contains(v) ? new Immediate(info.initial().get(0)) : v;
                q = new Quad(COPY, source, null, q.result());
            } else if ((q.operator() == STORE || q.operator() == STORE8) && scalar.containsKey(q.right())) {
                q = new Quad(q.operator() == STORE8 ? TRUNC8 : COPY, q.left(), null, scalar.get(q.right()));
            }
            result.add(q);
        }
        return result;
    }

    // 函数内联：直线函数按执行顺序绑定每次标量赋值，实参已在调用前求值。
    private List<Quad> inlineLeaves(List<Quad> code, IrModule module) {
        Map<Value, List<Quad>> leaves = new HashMap<>();
        int next = 0;
        for (int i = 0; i < code.size(); i++) {
            Quad q = code.get(i);
            if (q.result() instanceof Temporary t) next = Math.max(next, t.id() + 1);
            if (q.operator() != FUNC) continue;
            int j = i + 1;
            while (j < code.size() && j - i <= 80 && inlineable(code.get(j), module)) j++;
            if (j < code.size() && code.get(j).operator() == RET)
                leaves.put(q.result(), code.subList(i + 1, j + 1));
        }
        List<Quad> result = new ArrayList<>();
        int budget = 0;
        boolean changed = false;
        for (Quad q : code) {
            // 设置预算，防止展开的代码过多
            if (q.operator() == FUNC) budget = 400;
            List<Quad> leaf = q.operator() == CALL ? leaves.get(q.left()) : null;
            if (leaf == null || leaf.size() > budget) { result.add(q); continue; }
            budget -= leaf.size();
            changed = true;
            int start = result.size() - ((Immediate) q.right()).value();
            List<Value> args = result.subList(start, result.size()).stream().map(Quad::left).toList();
            result.subList(start, result.size()).clear();
            Map<Value, Value> bindings = new HashMap<>();
            for (Quad inner : leaf) {
                Value a = bindings.getOrDefault(inner.left(), inner.left());
                Value b = bindings.getOrDefault(inner.right(), inner.right());
                Value dest = inner.result();
                if (inner.operator() == PARAM) {
                    Value arg = args.get(((Immediate) a).value());
                    var info = module.objects.get(((Variable) dest).symbol());
                    if (info.bytes() && !info.array()) {
                        Temporary narrowed = new Temporary(next++);
                        result.add(new Quad(TRUNC8, arg, null, narrowed));
                        arg = narrowed;
                    }
                    bindings.put(dest, arg);
                } else if (inner.operator() == ALLOC) {
                    bindings.put(dest, new Immediate(0));
                } else if (inner.operator() == RET) {
                    if (q.result() != null) result.add(new Quad(COPY, a, null, q.result()));
                } else if (dest == null) {
                    result.add(new Quad(inner.operator(), a, b, null));
                } else if (inner.operator() == COPY) {
                    bindings.put(dest, a);
                } else {
                    Temporary renamed = new Temporary(next++);
                    bindings.put(dest, renamed);
                    result.add(new Quad(inner.operator(), a, b, renamed));
                }
            }
        }
        return changed ? result : code;
    }

    private boolean inlineable(Quad q, IrModule module) {
        if (q.operator() == ALLOC) return !module.objects.get(((Variable) q.result()).symbol()).array();
        if (q.operator() == PRINT_INT || q.operator() == PRINT_CHAR || q.operator() == PRINT_STRING
                || q.operator() == READ_INT || q.operator() == READ_CHAR || q.operator() == READ_STRING
                || q.operator() == PARAM || q.operator() == STORE || q.operator() == STORE8
                || q.operator() == TRUNC8 || q.operator() == COPY) return true;
        if (!(q.result() instanceof Temporary)) return false;
        return switch (q.operator()) {
            case ADDR, INDEX1, INDEX4, LOAD, LOAD8, ADD, SUB, MUL, DIV, MOD,
                 EQ, NE, LT, LE, GT, GE -> true;
            default -> false;
        };
    }

    // 纯函数优化：只复用不访问外部内存、不做 I/O 的函数；递归调用也要检查整个调用链。
    private Set<Value> pureFunctions(List<Quad> code) {
        Map<Value, Set<Value>> calls = new HashMap<>();
        Set<Value> impure = new HashSet<>();
        Value fn = null;
        for (Quad q : code) {
            switch (q.operator()) {
                case FUNC -> { fn = q.result(); calls.put(fn, new HashSet<>()); }
                case CALL -> calls.get(fn).add(q.left());
                case LOAD, LOAD8, STORE, STORE8, ZERO, READ_INT, READ_CHAR, READ_STRING,
                     PRINT_INT, PRINT_CHAR, PRINT_STRING -> impure.add(fn);
                default -> {}
            }
        }
        while (calls.entrySet().removeIf(e -> impure.contains(e.getKey())
                || !calls.keySet().containsAll(e.getValue()))) {}
        return calls.keySet();
    }

    private record Expr(Operator op, Value left, Value right) {}
    private record Invocation(Value function, List<Value> args) {}

    // 局部化简优化
    private List<Quad> simplify(List<Quad> body, Set<Value> pure, Set<Value> mutable) {
        List<Quad> result = new ArrayList<>();
        Map<Value, Value> aliases = new HashMap<>();
        Map<Value, Value> local = new HashMap<>();
        Map<Expr, Value> expressions = new HashMap<>();
        Map<Expr, Value> reads = new HashMap<>();
        Map<Invocation, Value> calls = new HashMap<>();
        Set<Value> bytes = new HashSet<>();
        List<Value> args = new ArrayList<>();
        for (Quad q : body) {
            Operator op = q.operator();
            Value a = aliases.getOrDefault(q.left(), q.left());
            Value b = aliases.getOrDefault(q.right(), q.right());
            Value dest = q.result();
            // 循环累加器等可变临时量不能建立永久别名，写入后也不能复用旧值。
            if (mutable.contains(dest) || mutable.contains(a) || mutable.contains(b)) {
                local.clear(); expressions.clear(); calls.clear(); reads.clear();
                if (op == ARG) args.add(a);
                if (op == CALL) args.clear();
                result.add(new Quad(op, a, b, dest));
                continue;
            }
            // 已知范围为 0..255 时不用再次截断。
            if (op == TRUNC8 && bytes.contains(a)) op = COPY;
            if (dest instanceof Temporary && (op == TRUNC8 || op == LOAD8 || op == READ_CHAR
                    || op == EQ || op == NE || op == LT || op == GT || op == LE || op == GE))
                bytes.add(dest);
            if (op == LABEL || op == BRNZ || op == JUMP || op == RET) {
                // 一旦遇到控制流边界，就清空这些局部优化信息，这样就不会直接将某一条执行路径的信息错误地传播到其他执行路径
                local.clear(); expressions.clear(); calls.clear(); reads.clear();
            }
            if (op == STORE || op == STORE8 || op == ZERO || op == READ_STRING
                    || op == CALL && !pure.contains(a)) reads.clear();
            if (op == LOAD || op == LOAD8) {
                Value prev = reads.putIfAbsent(new Expr(op, a, b), dest);
                if (prev != null) { aliases.put(dest, prev); continue; }
            }
            if (op == ARG) args.add(a);
            // 对于纯函数的调用，使用已经运行完的结果
            if (op == CALL) {
                if (dest != null && pure.contains(a)) {
                    Value prev = calls.putIfAbsent(new Invocation(a, List.copyOf(args)), dest);
                    if (prev != null) {
                        result.subList(result.size() - args.size(), result.size()).clear();
                        aliases.put(dest, prev);
                        args.clear();
                        continue;
                    }
                }
                args.clear();
            }
            if (op == BRNZ && a instanceof Immediate i) {
                if (i.value() != 0) result.add(new Quad(JUMP, null, null, dest));
                continue;
            }
            if (op == COPY && dest instanceof Temporary) {
                if (!(a instanceof Variable)) { aliases.put(dest, a); continue; }
                // 仅传播不可变快照。更新局部变量时旧快照仍可用于先前求值的实参。
                Value old = local.putIfAbsent(a, dest);
                if (old != null) { aliases.put(dest, old); continue; }
            }
            Integer folded = fold(op, a, b);
            if (dest instanceof Variable) {
                if (folded != null) { op = COPY; a = new Immediate(folded); }
                if (op == COPY) local.put(dest, a);
                else local.remove(dest);
            } else if (dest instanceof Temporary && op != COPY && op != CALL
                    && op != READ_INT && op != READ_CHAR && op != LOAD && op != LOAD8) {
                // identity 进行优化
                Value v = folded == null ? identity(op, a, b) : new Immediate(folded);
                // 相同表达式不用重复计算
                if (v == null && (op == ADD || op == MUL || op == EQ || op == NE))
                    v = expressions.get(new Expr(op, b, a));
                if (v == null) v = expressions.putIfAbsent(new Expr(op, a, b), dest);
                if (v != null) { aliases.put(dest, v); continue; }
            }
            result.add(new Quad(op, a, b, dest));
        }
        return result;
    }

    private Value identity(Operator op, Value a, Value b) {
        if (b instanceof Immediate i) {
            int n = i.value();
            if ((op == ADD || op == SUB || op == INDEX1 || op == INDEX4) && n == 0) return a;
            if ((op == MUL || op == DIV) && n == 1) return a;
            if ((op == MUL && n == 0) || (op == MOD && Math.abs(n) == 1)) return new Immediate(0);
        }
        if (a instanceof Immediate i) {
            if (op == ADD && i.value() == 0 || op == MUL && i.value() == 1) return b;
            if (op == MUL && i.value() == 0) return a;
        }
        if (a != null && a.equals(b)) {
            if (op == SUB || op == NE || op == LT || op == GT) return new Immediate(0);
            if (op == EQ || op == LE || op == GE) return new Immediate(1);
        }
        return null;
    }

    // 最后一次使用必须在同一基本块且早于下一次赋值，否则保留快照。
    private List<Quad> forwardCopies(List<Quad> body) {
        Map<Value, Integer> last = new HashMap<>();
        for (int i = 0; i < body.size(); i++) {
            Quad q = body.get(i);
            last.put(q.left(), i);
            last.put(q.right(), i);
        }
        Map<Value, Integer> nextWrite = new HashMap<>();
        Map<Value, Value> replace = new HashMap<>();
        int boundary = body.size();
        for (int i = body.size() - 1; i >= 0; i--) {
            Quad q = body.get(i);
            if (q.operator() == LABEL || q.operator() == JUMP || q.operator() == BRNZ || q.operator() == RET)
                boundary = i;
            if (q.result() instanceof Variable) nextWrite.put(q.result(), i);
            if (q.operator() == COPY && q.result() instanceof Temporary && q.left() instanceof Variable
                    && last.getOrDefault(q.result(), i) <= Math.min(boundary, nextWrite.getOrDefault(q.left(), boundary)))
                replace.put(q.result(), q.left());
        }
        List<Quad> result = new ArrayList<>();
        for (Quad q : body) {
            if (replace.containsKey(q.result())) continue;
            result.add(new Quad(q.operator(), replace.getOrDefault(q.left(), q.left()),
                    replace.getOrDefault(q.right(), q.right()), q.result()));
        }
        return result;
    }

    // 只缓存循环中纯递归函数的最近一组实参。运行时比较完整键，零次循环不执行调用。
    private void cacheLoopCalls(List<Quad> body, Set<Value> recursive) {
        Map<Value, Integer> labels = new HashMap<>();
        BitSet loop = new BitSet();
        // 确认有循环
        for (int i = 0; i < body.size(); i++) {
            Quad q = body.get(i);
            if (q.operator() == LABEL) labels.put(q.result(), i);
            if (q.operator() == JUMP && labels.containsKey(q.result())) loop.set(labels.get(q.result()), i);
        }
        // 判断哪些函数调用值得缓存，超过四个参数的函数需要额外处理栈中的参数，还没有实现
        for (int i = loop.nextSetBit(0); i >= 0; i = loop.nextSetBit(i + 1)) {
            Quad q = body.get(i);
            if (q.operator() == CALL && recursive.contains(q.left()) && q.result() != null
                    && ((Immediate) q.right()).value() <= 4)
                body.set(i, new Quad(MEMO_CALL, q.left(), q.right(), q.result()));
        }
    }

    // 寻找可达代码，用于删除不可达代码，返回可达代码
    private List<Quad> reachable(List<Quad> body) {
        Map<Value, Integer> labels = new HashMap<>();
        for (int i = 0; i < body.size(); i++)
            if (body.get(i).operator() == LABEL) labels.put(body.get(i).result(), i);
        BitSet seen = new BitSet();
        Deque<Integer> work = new ArrayDeque<>();
        work.push(0);
        while (!work.isEmpty()) {
            int i = work.pop();
            if (seen.get(i)) continue;
            seen.set(i);
            Quad q = body.get(i);
            if (q.operator() == JUMP || q.operator() == BRNZ) work.push(labels.get(q.result()));
            if (q.operator() != RET && q.operator() != JUMP && i + 1 < body.size()) work.push(i + 1);
        }
        seen.set(body.size() - 1);
        // 删除不可达代码
        List<Quad> result = new ArrayList<>();
        for (int i = seen.nextSetBit(0); i >= 0; i = seen.nextSetBit(i + 1)) {
            Quad q = body.get(i);
            int next = seen.nextSetBit(i + 1);
            if (q.operator() == JUMP && next >= 0 && body.get(next).operator() == LABEL
                    && q.result().equals(body.get(next).result())) continue;
            result.add(q);
        }
        return result;
    }

    private List<Quad> eliminateDead(List<Quad> body) {
        // 先按活跃性去掉死赋值，再反向删除不再被引用的临时值链。
        Liveness live = new Liveness(body);
        Set<Value> needed = new HashSet<>();
        List<Quad> kept = new ArrayList<>();
        for (int i = body.size() - 1; i >= 0; i--) {
            Quad q = body.get(i);
            Value def = Liveness.definition(q);
            if (def instanceof Variable && q.operator() != PARAM && !live.after(i).contains(def)) continue;
            if (def instanceof Temporary && !needed.contains(def)) {
                if (q.operator() != CALL && q.operator() != READ_INT && q.operator() != READ_CHAR) continue;
                q = new Quad(q.operator(), q.left(), q.right(), null);
            }
            if (q.left() instanceof Temporary) needed.add(q.left());
            if (q.right() instanceof Temporary) needed.add(q.right());
            kept.add(q);
        }
        Collections.reverse(kept);
        return kept;
    }

    // 展开后一个临时量可能反复定义。逐条检查出口活跃集，不再依赖单赋值。
    private List<Quad> cleanup(List<Quad> body) {
        Liveness live = new Liveness(body);
        List<Quad> result = new ArrayList<>();
        Set<Value> used = new HashSet<>();
        for (Quad q : body) {
            used.add(q.left());
            used.add(q.right());
            used.add(Liveness.definition(q));
        }
        for (int i = 0; i < body.size(); i++) {
            Quad q = body.get(i);
            if (q.operator() == ALLOC && !used.contains(q.result())) continue;
            Value def = Liveness.definition(q);
            if (def != null && !live.after(i).contains(def)) {
                switch (q.operator()) {
                    case PARAM, READ_CHAR, READ_INT, CALL, MEMO_CALL -> {}
                    default -> { continue; }
                }
            }
            if (def instanceof Temporary && i + 1 < body.size()) {
                Quad copy = body.get(i + 1);
                // 仅检测是否整除时，负数的低位也足以判断余数是否为零。
                if (q.operator() == MOD && q.right() instanceof Immediate d
                        && Integer.bitCount(Math.abs(d.value())) == 1 && Math.abs((long) d.value()) <= 65536
                        && (copy.operator() == BRNZ || (copy.operator() == EQ || copy.operator() == NE)
                        && new Immediate(0).equals(copy.right())) && def.equals(copy.left())
                        && !live.after(i + 1).contains(def)) {
                    q = new Quad(MASK, q.left(), new Immediate(Math.abs(d.value()) - 1), def);
                }
                if (copy.operator() == COPY && def.equals(copy.left()) && !live.after(i + 1).contains(def)
                        && q.operator() != DIV && q.operator() != MOD
                        && q.operator() != CALL && q.operator() != MEMO_CALL) {
                    q = new Quad(q.operator(), q.left(), q.right(), copy.result());
                    i++;
                }
            }
            result.add(q);
        }
        return result;
    }

    // 常量折叠
    private Integer fold(Operator op, Value a, Value b) {
        if (!(a instanceof Immediate x)) return null;
        if (op == Operator.TRUNC8) return x.value() & 255;
        if (!(b instanceof Immediate y)) return null;
        int l = x.value(), r = y.value();
        return switch (op) {
            case ADD -> l + r; case SUB -> l - r; case MUL -> l * r;
            case DIV -> r == 0 ? null : l / r;
            case MOD -> r == 0 ? null : l % r;
            case EQ -> l == r ? 1 : 0; case NE -> l != r ? 1 : 0;
            case LT -> l < r ? 1 : 0; case LE -> l <= r ? 1 : 0;
            case GT -> l > r ? 1 : 0; case GE -> l >= r ? 1 : 0;
            default -> null;
        };
    }
}
