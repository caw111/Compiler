package optimize;

import IRGenerator.IRExprGenerator.*;
import IRGenerator.IrModule;
import java.util.*;
import static IRGenerator.IRExprGenerator.Operator.*;

/** 最后一个 IR 阶段。展开后的临时值允许多次定义，后续只做活跃分析和指令选择。 */
// 循环优化
final class Loops {
    private int next;
    private final Set<Value> removedExits = new HashSet<>();
    private final Map<Value, Value> scalarAddress = new HashMap<>();
    Loops(List<Quad> code, IrModule module) {
        for (Quad q : code) {
            if (q.result() instanceof Temporary t) next = Math.max(next, t.id() + 1);
            if (q.operator() == ADDR && !module.objects.get(((Variable) q.left()).symbol()).array())
                scalarAddress.put(q.result(), q.left());
        }
    }
    private Temporary temp() { return new Temporary(next++); }
    private Label label() { return new Label("loop_" + next++); }

    List<Quad> run(List<Quad> code) {
        // 按原始回边由内而外处理。只接受前测、单入口且具有明确退出标签的 while。
        List<Quad> result = new ArrayList<>();
        Map<Value, Integer> starts = new HashMap<>();
        for (int i = 0; i < code.size(); i++) {
            Quad q = code.get(i);

            if (q.operator() == LABEL && removedExits.remove(q.result())) continue;
            if (q.operator() == LABEL) starts.put(q.result(), result.size());
            Integer start = starts.get(q.result());
            if (q.operator() != JUMP || start == null || i + 1 >= code.size()
                    || code.get(i + 1).operator() != LABEL
                    || !rewrite(result, start, code.get(i + 1).result())) {
                result.add(q);
            }
        }
        return result;
    }

    private boolean rewrite(List<Quad> out, int start, Value exit) {
        int br = start + 1;
        while (br < out.size() && out.get(br).operator() != BRNZ) {
            Operator op = out.get(br).operator();
            if (op == LABEL || op == JUMP || op == RET) return false;
            br++;
        }
        if (br + 2 >= out.size() || out.get(br + 1).operator() != JUMP
                || !exit.equals(out.get(br + 1).result()) || out.get(br + 2).operator() != LABEL
                || !out.get(br).result().equals(out.get(br + 2).result())) return false;
        List<Quad> test = new ArrayList<>(out.subList(start, br + 1));
        List<Quad> body = new ArrayList<>(out.subList(br + 3, out.size()));
        Quad entry = out.get(br + 2);
        out.subList(start, out.size()).clear();
        boolean straight = body.stream().noneMatch(q -> switch (q.operator()) {
            case LABEL, JUMP, BRNZ, RET, CALL, MEMO_CALL, ARG, ZERO, READ_STRING -> true;
            default -> false;
        });
        // 内联函数可能在每次求条件时更新全局标量，不能把这些写入当作一次性计算。
        boolean writesTest = test.stream().anyMatch(q -> Liveness.definition(q) instanceof Variable);
        if (!writesTest) {
            if (straight) hoistScalarReads(out, test, body);
            if (straight || acyclic(body)) hoist(out, test, body);
            if (straight && unroll(out, test, body, exit)) return true;
            if (!straight && pairAlternating(out, test, body, exit)) return true;
        }
        // 首次进入先检查条件；continue 仍跳到原来的条件标签。
        out.add(new Quad(JUMP, null, null, test.get(0).result()));
        out.add(entry);
        out.addAll(body);
        out.addAll(test);
        return true;
    }

    // i 从已知非负值开始逐次加一。若循环开头按奇偶分支，连续两轮的路径已经确定。
    private boolean pairAlternating(List<Quad> out, List<Quad> test, List<Quad> body, Value exit) {
        if (test.size() != 3 || test.get(1).operator() != LT || body.size() < 9 || body.size() > 80)
            return false;
        Counter loop = counter(test.get(1), body, false);
        if (loop == null || !loop.last() || loop.step() != 1) return false;
        Variable i = loop.index();
        Integer start = initialValue(out, i);
        if (start == null || start < 0) return false;
        Quad mod = body.get(0);
        if (mod.operator() != MOD || !i.equals(mod.left()) || !new Immediate(2).equals(mod.right()))
            return false;
        int br = 1;
        Value condition = mod.result();
        boolean firstTrue = (start & 1) != 0;
        Quad cmp = body.get(1);
        if (cmp.operator() == EQ || cmp.operator() == NE) {
            if (!condition.equals(cmp.left()) || !(cmp.right() instanceof Immediate c)) return false;
            firstTrue = (cmp.operator() == EQ) == ((start & 1) == c.value());
            if (c.value() != 0 && c.value() != 1) return false;
            condition = cmp.result();
            br++;
        }
        // 只接受一个完整的 if/else，不能跨越 break、continue 或其他控制流。
        if (body.get(br).operator() != BRNZ || !condition.equals(body.get(br).left())
                || body.get(br+1).operator() != JUMP || body.get(br+2).operator() != LABEL
                || !body.get(br).result().equals(body.get(br+2).result())) return false;
        int jump = -1, join = -1;
        for (int k = br + 3; k < body.size(); k++) {
            Quad q = body.get(k);
            if (mod.result().equals(q.left()) || mod.result().equals(q.right())
                    || condition.equals(q.left()) || condition.equals(q.right())) return false;
            switch (q.operator()) {
                case BRNZ, RET, CALL, MEMO_CALL, ARG -> { return false; }
                case JUMP -> {
                    if (jump != -1) return false;
                    jump = k;
                }
                case LABEL -> {
                    if (jump < 0 || join >= 0) return false;
                    if (k == jump + 1 && q.result().equals(body.get(br+1).result())) continue;
                    if (!q.result().equals(body.get(jump).result())) return false;
                    join = k;
                }
                default -> {}
            }
        }
        if (join < jump + 2 || jump < 0 || body.get(jump+1).operator() != LABEL
                || !body.get(jump+1).result().equals(body.get(br+1).result())) return false;
        List<Quad> yes = body.subList(br + 3, jump);
        List<Quad> no = body.subList(jump + 2, join);
        List<Quad> tail = body.subList(join + 1, body.size());
        Value limit = loop.limit();
        Value stop;
        Label top = label(), remainder = label();
        if (limit instanceof Immediate n) {
            if (n.value() <= start) return true;
            stop = new Immediate(n.value() - ((n.value() - start) & 1));
            if (n.value() - start == 1) {
                out.addAll(firstTrue ? yes : no);
                out.addAll(tail);
                return true;
            }
        } else {
            branch(out, GE, i, limit, exit);
            Value distance = calculation(out, SUB, limit, i);
            Value rem = calculation(out, MASK, distance, new Immediate(1));
            stop = calculation(out, SUB, limit, rem);
            branch(out, EQ, i, stop, remainder);
        }
        out.add(new Quad(LABEL, null, null, top));
        out.addAll(firstTrue ? yes : no);
        out.addAll(tail);
        out.addAll(firstTrue ? no : yes);
        out.addAll(tail);
        branch(out, NE, i, stop, top);
        if (!stop.equals(limit)) {
            if (!(limit instanceof Immediate)) {
                out.add(new Quad(LABEL, null, null, remainder));
                branch(out, EQ, i, limit, exit);
            }
            out.addAll(firstTrue ? yes : no);
            out.addAll(tail);
        }
        return true;
    }

    // 此文法中数组指针不能指向独立标量。共享标量只在循环没有潜在写入时外提。
    private void hoistScalarReads(List<Quad> out, List<Quad> test, List<Quad> body) {
        if (scalarAddress.isEmpty()) return;
        Set<Value> written = new HashSet<>();
        for (List<Quad> part : List.of(test, body)) for (Quad q : part) {
            if (q.operator() == CALL || q.operator() == MEMO_CALL) return;
            if (q.operator() == STORE || q.operator() == STORE8) written.add(scalarAddress.get(q.right()));
        }
        for (List<Quad> part : List.of(test, body)) {
            for (Iterator<Quad> it = part.iterator(); it.hasNext();) {
                Quad q = it.next();
                Value ptr = switch (q.operator()) {
                    case ADDR -> q.result();
                    case LOAD, LOAD8 -> q.left();
                    default -> null;
                };
                Value symbol = scalarAddress.get(ptr);
                if (symbol != null && !written.contains(symbol)) {
                    out.add(q);
                    it.remove();
                }
            }
        }
    }

    private boolean acyclic(List<Quad> body) {
        Set<Value> labels = new HashSet<>();
        Set<Value> defs = new HashSet<>();
        for (Quad q : body) {
            if (q.operator() == LABEL) labels.add(q.result());
            if ((q.operator() == BRNZ || q.operator() == JUMP) && labels.contains(q.result())) return false;
            if (q.result() instanceof Temporary && !defs.add(q.result())) return false;
        }
        return true;
    }

    private void hoist(List<Quad> out, List<Quad> test, List<Quad> body) {
        Set<Value> changing = new HashSet<>();
        for (Quad q : test) if (q.result() != null) changing.add(q.result());
        for (Quad q : body) if (q.result() != null) changing.add(q.result());
        for (Iterator<Quad> it = body.iterator(); it.hasNext();) {
            Quad q = it.next();
            if (!(q.result() instanceof Temporary) || changing.contains(q.left()) || changing.contains(q.right()))
                continue;
            switch (q.operator()) {
                case ADDR, ADD, SUB, MUL, TRUNC8, INDEX1, INDEX4, LT, LE, GT, GE, EQ, NE -> {
                    out.add(q);
                    changing.remove(q.result());
                    it.remove();
                }
                default -> {}
            }
        }
    }

    private record Counter(Variable index, Value limit, Operator cmp, int step, boolean last) {}

    private Counter counter(Quad cmp, List<Quad> body, boolean swap) {
        Value x = swap ? cmp.right() : cmp.left(), bound = swap ? cmp.left() : cmp.right();
        if (!(x instanceof Variable i) || i.equals(bound)) return null;
        Operator op = cmp.operator();
        if (swap) op = switch (op) {
            case LT -> GT; case GT -> LT; case LE -> GE; case GE -> LE; default -> op;
        };
        Quad write = null, inc = null;
        for (Quad q : body) {
            if (bound.equals(q.result())) return null;
            if (i.equals(q.result())) {
                if (write != null || q.operator() != COPY) return null;
                write = q;
            }
        }
        if (write == null || !(write.left() instanceof Temporary)) return null;
        for (Quad q : body) if (write.left().equals(q.result())) inc = q;
        if (inc == null || inc.operator() != ADD && inc.operator() != SUB) return null;
        Value stride = i.equals(inc.left()) ? inc.right()
                : inc.operator() == ADD && i.equals(inc.right()) ? inc.left() : null;
        if (!(stride instanceof Immediate c)) return null;
        int step = inc.operator() == SUB ? -c.value() : c.value();
        if (step != 1 && step != -1) return null;
        if (op != NE && !(step == 1 ? op == LT || op == LE : op == GT || op == GE)) return null;
        boolean last = inc == body.get(body.size() - 2) && write == body.get(body.size() - 1);
        return new Counter(i, bound, op, step, last);
    }

    private boolean unroll(List<Quad> out, List<Quad> test, List<Quad> body, Value exit) {
        if (body.size() < 2 || body.size() > 24 || out.size() > 1200) return false;
        // 条件中的纯计算可以移出，先验证操作数不会被循环体改写。
        Quad cond = test.get(test.size() - 1);
        Quad cmp = test.size() == 2 ? new Quad(NE, cond.left(), new Immediate(0), null)
                : test.get(test.size() - 2);
        if (test.size() > 2 && !cond.left().equals(cmp.result())) return false;
        if (cmp.operator() != LT && cmp.operator() != LE && cmp.operator() != GT
                && cmp.operator() != GE && cmp.operator() != NE) return false;
        Set<Value> writes = new HashSet<>();
        for (Quad q : body) if (q.result() != null) writes.add(q.result());
        for (int k = 1; k < test.size() - 2; k++) {
            Quad q = test.get(k);
            if (writes.contains(q.left()) || writes.contains(q.right())) return false;
            switch (q.operator()) {
                case ADD, SUB, MUL, TRUNC8, COPY -> {}
                default -> { return false; }
            }
        }
        Counter loop = counter(cmp, body, false);
        if (loop == null) loop = counter(cmp, body, true);
        if (loop == null) return false;
        Variable i = loop.index();
        Value limit = loop.limit();
        int step = loop.step();
        Operator op = loop.cmp();
        for (int k = 1; k < test.size() - 2; k++) out.add(test.get(k));
        boolean inclusive = op == LE || op == GE;
        int width = body.size() <= 12 ? 8 : 4;
        Integer initial = initialValue(out, i);
        Integer bound = limit instanceof Immediate n ? Integer.valueOf(n.value())
                : limit instanceof Variable v ? initialValue(out, v) : null;
        // 整数极值的闭区间可能回绕，必须保留原有判断。
        boolean canWrap = inclusive && (bound == null || bound == (step == 1 ? Integer.MAX_VALUE : Integer.MIN_VALUE));
        long trips = -1;
        if (initial != null && bound != null && !canWrap) {
            trips = ((long) bound - initial) * step + (inclusive ? 1 : 0);
            if (op != NE) trips = Math.max(0, trips);
        }
        Value end = limit;
        if (inclusive && !canWrap) end = new Immediate(bound + step);
        // 固定次数且无内部跳转时，退出标签不再有引用，外层仍可继续分析。
        if (trips == 0) { removedExits.add(exit); return true; }
        Map<Value, Row> transform = affine(body);
        if (trips > 1 && transform != null) {
            emitTransform(out, power(transform, trips), true);
            removedExits.add(exit);
            return true;
        }
        if (trips >= 0 && trips < width) {
            for (int j = 0; j < trips; j++) out.addAll(body);
            if (trips == 1) removedExits.add(exit);
            return true;
        }

        if (trips < 0) {
            Temporary distance = temp(), rem = temp(), stop = temp();
            Label peel = label(), check = label();
            if (op != NE) branch(out, opposite(op), i, limit, exit);
            Value span = distance;
            out.add(new Quad(SUB, step > 0 ? limit : i, step > 0 ? i : limit, distance));
            if (inclusive) {
                span = temp();
                out.add(new Quad(ADD, distance, new Immediate(1), span));
            }
            if (transform != null) {
                if (canWrap) {
                    // 对闭区间极值，循环回绕后永不退出，保留原来的执行路径。
                    Label fallback = label();
                    int extreme = step > 0 ? Integer.MAX_VALUE : Integer.MIN_VALUE;
                    branch(out, EQ, limit, new Immediate(extreme), fallback);
                    Value past = calculation(out, ADD, limit, new Immediate(step));
                    if (reduceSum(out, transform, i, past, span)) {
                        out.add(new Quad(JUMP, null, null, exit));
                        out.add(new Quad(LABEL, null, null, fallback));
                        out.addAll(body);
                        branch(out, op, i, limit, fallback);
                        return true;
                    }
                    out.add(new Quad(LABEL, null, null, fallback));
                    transform = null;
                } else {
                    if (reduceSum(out, transform, i, end, span)) return true;
                    width = 32;
                }
            }
            out.add(new Quad(MASK, span, new Immediate(width - 1), rem));
            out.add(new Quad(step > 0 ? ADD : SUB, i, rem, stop));
            branch(out, EQ, i, stop, check);
            out.add(new Quad(LABEL, null, null, peel));
            out.addAll(body);
            branch(out, NE, i, stop, peel);
            out.add(new Quad(LABEL, null, null, check));
            branch(out, canWrap ? opposite(op) : EQ, i, end, exit);
        } else {
            for (int j = 0; j < trips % width; j++) out.addAll(body);
        }
        Operator repeat = canWrap ? op : NE;
        if (transform != null) {
            Label top = label();
            out.add(new Quad(LABEL, null, null, top));
            emitTransform(out, power(transform, width), false);
            branch(out, NE, i, end, top);
        } else if (loop.last() && !canWrap) emitGroup(out, body, i, width, end, step);
        else {
            Label top = label();
            out.add(new Quad(LABEL, null, null, top));
            for (int j = 0; j < width; j++) out.addAll(body);
            branch(out, repeat, i, end, top);
        }
        return true;
    }

    private Operator opposite(Operator op) {
        return switch (op) {
            case LT -> GE; case LE -> GT; case GT -> LE; case GE -> LT;
            default -> throw new IllegalArgumentException("不支持的循环条件 " + op);
        };
    }

    private Integer initialValue(List<Quad> out, Variable i) {
        for (int k = out.size() - 1; k >= 0; k--) {
            Quad q = out.get(k);
            if (q.operator() == LABEL || q.operator() == BRNZ || q.operator() == JUMP) break;
            if (i.equals(q.result())) return q.operator() == COPY && q.left() instanceof Immediate c ? c.value() : null;
        }
        return null;
    }

    // 每行表示一个新值关于循环入口各旧值的线性组合，常数项使用 ONE。
    // 系数故意使用 int 运算，和 MIPS addu/subu/mul 的低 32 位相同。
    private static final Immediate ONE = new Immediate(1);
    private static final Immediate ZERO_VALUE = new Immediate(0);

    private static final class Row {
        final Map<Value, Integer> terms = new LinkedHashMap<>();

        void add(Value key, int factor) {
            if (key instanceof Immediate n) { key = ONE; factor *= n.value(); }
            if (terms.merge(key, factor, Integer::sum) == 0) terms.remove(key);
        }

        void substitute(Value v, int factor, Map<Value, Row> state) {
            Row row = state.get(v);
            if (row == null) add(v, factor);
            else row.terms.forEach((x, c) -> add(x, c * factor));
        }

        Row apply(Map<Value, Row> state) {
            Row result = new Row();
            terms.forEach((x, c) -> result.substitute(x, c, state));
            return result;
        }

        Row difference(Map<Value, Row> state) {
            Row delta = apply(state);
            terms.forEach((x, c) -> delta.add(x, -c));
            return delta;
        }
    }

    private Map<Value, Row> affine(List<Quad> body) {
        Map<Value, Row> state = new LinkedHashMap<>();
        Set<Value> locals = new HashSet<>();
        for (Quad q : body) {
            Row dest = new Row();
            switch (q.operator()) {
                case ALLOC -> { locals.add(q.result()); continue; }
                case COPY -> dest.substitute(q.left(), 1, state);
                case ADD, SUB -> {
                    dest.substitute(q.left(), 1, state);
                    dest.substitute(q.right(), q.operator() == ADD ? 1 : -1, state);
                }
                case MUL -> {
                    if (q.right() instanceof Immediate c) dest.substitute(q.left(), c.value(), state);
                    else if (q.left() instanceof Immediate c) dest.substitute(q.right(), c.value(), state);
                    else return null;
                }
                default -> { return null; }
            }
            state.put(q.result(), dest);
        }
        // 循环体内声明的局部量在出循环后不可见。保留每个外层变量的最终值。
        for (Row row : state.values()) for (Value term : row.terms.keySet()) {
            if (locals.contains(term) || term instanceof Temporary && state.containsKey(term)) return null;
        }
        state.keySet().removeIf(v -> v instanceof Temporary || locals.contains(v));
        return state;
    }

    private Map<Value, Row> compose(Map<Value, Row> outer, Map<Value, Row> inner) {
        Map<Value, Row> result = new LinkedHashMap<>();
        outer.forEach((v, row) -> result.put(v, row.apply(inner)));
        return result;
    }

    private Map<Value, Row> power(Map<Value, Row> base, long count) {
        // 两次复合得到两倍步长。空映射表示恒等变换。
        Map<Value, Row> result = Map.of();
        while (count > 0) {
            if ((count & 1) != 0) result = compose(base, result);
            count >>>= 1;
            if (count > 0) base = compose(base, base);
        }
        return result;
    }

    private void emitTransform(List<Quad> out, Map<Value, Row> state, boolean foldInitial) {
        Map<Value, Value> results = new LinkedHashMap<>();
        for (var entry : state.entrySet()) {
            Row row = entry.getValue();
            if (foldInitial) {
                Row folded = new Row();
                for (var term : row.terms.entrySet()) {
                    Value v = term.getKey();
                    Integer n = v instanceof Variable x ? initialValue(out, x) : null;
                    folded.add(n == null ? v : new Immediate(n), term.getValue());
                }
                row = folded;
            }
            Value value = evaluate(out, row);
            if (value.equals(entry.getKey())) continue;
            // 交换或轮转变量时，直接引用的旧值也必须先保存。
            if (state.containsKey(value)) value = calculation(out, COPY, value, null);
            results.put(entry.getKey(), value);
        }
        results.forEach((v, value) -> out.add(new Quad(COPY, value, null, v)));
    }

    // 运行时次数 n：当三阶差分为零时，x(n) = x + n*Δx + n*(n-1)/2*Δ²x。
    private boolean reduceSum(List<Quad> out, Map<Value, Row> state, Variable index, Value end, Value span) {
        Map<Value, Row> first = new LinkedHashMap<>(), second = new LinkedHashMap<>();
        for (var entry : state.entrySet()) {
            Value v = entry.getKey();
            if (v.equals(index)) continue;
            Row d1 = entry.getValue().apply(Map.of());
            d1.add(v, -1);
            Row d2 = d1.difference(state);
            if (!d2.difference(state).terms.isEmpty()) return false;
            first.put(v, d1);
            second.put(v, d2);
        }
        Map<Value, Value> results = new LinkedHashMap<>();
        Value triangle = null;
        for (Value v : first.keySet()) {
            Value value = addProduct(out, v, span, first.get(v));
            if (!second.get(v).terms.isEmpty()) {
                if (triangle == null) triangle = calculation(out, TRIANGLE, span, null);
                value = addProduct(out, value, triangle, second.get(v));
            }
            if (!v.equals(value)) results.put(v, value);
        }
        results.forEach((v, value) -> out.add(new Quad(COPY, value, null, v)));
        out.add(new Quad(COPY, end, null, index));
        return true;
    }

    private Value addProduct(List<Quad> out, Value base, Value factor, Row row) {
        if (row.terms.isEmpty()) return base;
        Value x = evaluate(out, row);
        if (x.equals(new Immediate(-1))) return calculation(out, SUB, base, factor);
        Value product = x.equals(ONE) ? factor : calculation(out, MUL, factor, x);
        return calculation(out, ADD, base, product);
    }

    private Value evaluate(List<Quad> out, Row row) {
        Value sum = ZERO_VALUE;
        for (var term : row.terms.entrySet()) {
            Value v = term.getKey();
            if (v.equals(ONE)) continue;
            int c = term.getValue();
            if (c == -1) sum = calculation(out, SUB, sum, v);
            else {
                Value part = c == 1 ? v : calculation(out, MUL, v, new Immediate(c));
                sum = sum.equals(ZERO_VALUE) ? part : calculation(out, ADD, sum, part);
            }
        }
        int constant = row.terms.getOrDefault(ONE, 0);
        if (sum.equals(ZERO_VALUE)) return new Immediate(constant);
        return constant == 0 ? sum : calculation(out, ADD, sum, new Immediate(constant));
    }

    private Value calculation(List<Quad> out, Operator op, Value a, Value b) {
        Value result = temp();
        out.add(new Quad(op, a, b, result));
        return result;
    }

    private void branch(List<Quad> out, Operator op, Value x, Value y, Value target) {
        Temporary test = temp();
        out.add(new Quad(op, x, y, test));
        out.add(new Quad(BRNZ, test, null, target));
    }

    private void emitGroup(List<Quad> out, List<Quad> body, Variable i, int width, Value limit, int stride) {
        List<Quad> work = body.subList(0, body.size() - 2);
        Map<Value, Integer> pointers = new LinkedHashMap<>();
        Set<Value> defined = new HashSet<>();
        for (Quad q : work) if (q.result() != null) defined.add(q.result());
        for (Quad q : work) {
            if ((q.operator() != INDEX4 && q.operator() != INDEX1) || !i.equals(q.right())
                    || defined.contains(q.left()) || i.equals(q.left())) continue;
            // 只有直接解引用的地址才能改成基址加常量偏移。
            boolean direct = true;
            for (Quad use : work) {
                if (q.result().equals(use.left()) && use.operator() != LOAD && use.operator() != LOAD8)
                    direct = false;
                if (q.result().equals(use.right()) && use.operator() != STORE && use.operator() != STORE8)
                    direct = false;
            }
            if (direct) {
                out.add(q);
                pointers.put(q.result(), stride * (q.operator() == INDEX4 ? 4 : 1));
            }
        }
        Label top = label();
        out.add(new Quad(LABEL, null, null, top));
        boolean needsIndex = work.stream().anyMatch(q -> !pointers.containsKey(q.result())
                && (i.equals(q.left()) || i.equals(q.right())));
        for (int lane = 0; lane < width; lane++) {
            for (Quad q : work) {
                if (pointers.containsKey(q.result())) continue;
                Integer load = pointers.get(q.left()), store = pointers.get(q.right());
                if (load != null) out.add(new Quad(q.operator(), q.left(), new Immediate(lane * load), q.result()));
                else if (store != null) out.add(new Quad(q.operator(), q.left(), q.right(), new Immediate(lane * store)));
                else out.add(q);
            }
            if (needsIndex) out.add(new Quad(ADD, i, new Immediate(stride), i));
        }
        pointers.forEach((ptr, step) -> out.add(new Quad(ADD, ptr, new Immediate(width * step), ptr)));
        if (!needsIndex) out.add(new Quad(ADD, i, new Immediate(stride * width), i));
        branch(out, NE, i, limit, top);
    }
}
