package backend;

import IRGenerator.IRExprGenerator.*;
import optimize.Liveness;
import java.util.*;
import static IRGenerator.IRExprGenerator.Operator.*;

/** 图着色分配。保留 t0-t2 和 t8 给指令选择、溢出和大偏移寻址。 */
final class Registers {
    private static final List<String> TEMP = List.of("$t3", "$t4", "$t5", "$t6", "$t7", "$t9", "$v1");
    private static final List<String> SAVED = List.of("$s0", "$s1", "$s2", "$s3", "$s4", "$s5", "$s6", "$s7");
    final Map<Value, String> assigned = new HashMap<>();
    final Set<String> saved = new TreeSet<>();
    final BitSet fused = new BitSet();
    int outgoing;
    boolean nonLeaf;

    Registers(List<Quad> body) {
        Liveness live = new Liveness(body);
        Map<Value, Set<Value>> conflicts = new LinkedHashMap<>();
        Map<Value, Integer> weight = new HashMap<>();
        Map<Value, Value> copies = new HashMap<>();
        Set<Value> across = new HashSet<>();
        Map<Value, String> fixed = new HashMap<>();
        Set<Value> indirect = new HashSet<>();
        boolean usesArguments = false;
        int parameters = 0;
        boolean readsString = false;
        Set<Value> seenLabels = new HashSet<>();
        Set<Value> headers = new HashSet<>();
        for (Quad q : body) {
            if (q.operator() == LABEL) seenLabels.add(q.result());
            if ((q.operator() == JUMP || q.operator() == BRNZ) && seenLabels.contains(q.result()))
                headers.add(q.result());
        }
        // 按首次定义固定排序，避免哈希表遍历顺序影响同权重时的分配结果。
        for (Quad q : body) {
            Value v = Liveness.definition(q);
            if (v != null) conflicts.putIfAbsent(v, new HashSet<>());
        }
        int depth = 0;
        for (int i = 0; i < body.size(); i++) {
            Quad q = body.get(i);
            switch (q.operator()) {
                case PRINT_INT, PRINT_CHAR, PRINT_STRING, READ_STRING -> usesArguments = true;
                default -> {}
            }
            if (q.operator() == READ_STRING) readsString = true;
            if (q.operator() == PARAM && ((Immediate) q.left()).value() < 4) {
                parameters++;
                fixed.put(q.result(), "$a" + ((Immediate) q.left()).value());
            }
            if (q.operator() == LABEL && headers.contains(q.result())) depth++;
            int w = 1 << Math.min(12, 3 * depth);
            Value def = Liveness.definition(q);
            boolean compare = switch (q.operator()) {
                case EQ, NE, LE, GE, LT, GT -> true;
                default -> false;
            };
            if (compare && i + 1 < body.size()
                    && body.get(i + 1).operator() == BRNZ && def.equals(body.get(i + 1).left())
                    && !live.after(i + 1).contains(def)) fused.set(i);
            if (def != null) {
                // 仅在紧接着的指令消费并结束生命周期时，直接在 v0 读写。
                // 展开后的同一临时量必须在每个定义点都满足这个条件。
                if (def instanceof Temporary && i + 1 < body.size()) {
                    Quad use = body.get(i + 1);
                    boolean direct = use.operator() == RET && def.equals(use.left());
                    if (q.operator() == READ_CHAR || q.operator() == READ_INT || q.operator() == CALL
                            || q.operator() == MEMO_CALL) {
                        direct |= use.operator() != ARG && (def.equals(use.left()) || def.equals(use.right()))
                                && !live.after(i + 1).contains(def);
                    }
                    if (direct) fixed.put(def, "$v0");
                    else indirect.add(def);
                }
                Set<Value> neighbors = conflicts.computeIfAbsent(def, k -> new HashSet<>());
                for (Value v : live.after(i)) if (!v.equals(def)) {
                    neighbors.add(v);
                    conflicts.computeIfAbsent(v, k -> new HashSet<>()).add(def);
                }
                weight.merge(def, w, Integer::sum);
                if (q.operator() == COPY) {
                    copies.put(def, q.left());
                    copies.putIfAbsent(q.left(), def);
                }
            }
            if (q.operator() == CALL || q.operator() == MEMO_CALL) {
                nonLeaf = true;
                outgoing = Math.max(outgoing, 4 * (((Immediate) q.right()).value() - 4));
                for (Value v : live.after(i)) if (!v.equals(def)) across.add(v);
            }
            if (Liveness.virtual(q.left())) weight.merge(q.left(), w, Integer::sum);
            if (Liveness.virtual(q.right())) weight.merge(q.right(), w, Integer::sum);
            if ((q.operator() == JUMP || q.operator() == BRNZ) && headers.contains(q.result()))
                depth = Math.max(0, depth - 1);
        }
        List<Value> order = new ArrayList<>(conflicts.keySet());
        // 叶函数没有后续传参。保留入口参数及系统调用需要的寄存器，其余加入临时池。
        List<String> pool = new ArrayList<>(TEMP);
        if (!nonLeaf) {
            int reserved = Math.max(parameters, readsString ? 2 : usesArguments ? 1 : 0);
            for (int i = reserved; i < 4; i++) pool.add("$a" + i);
        }
        // 无后续调用和输出的叶函数可以直接沿用实参寄存器。
        for (var entry : fixed.entrySet()) {
            Value value = entry.getKey();
            if (value instanceof Variable ? !nonLeaf && !usesArguments : !indirect.contains(value))
                assigned.put(value, entry.getValue());
        }
        order.sort(Comparator.<Value>comparingInt(v -> across.contains(v) ? 0 : 1)
                .thenComparingDouble(v -> -weight.getOrDefault(v, 0) / (1.0 + conflicts.get(v).size())));
        for (Value v : order) {
            if (assigned.containsKey(v)) continue;
            Set<String> busy = new HashSet<>();
            for (Value u : conflicts.get(v)) busy.add(assigned.get(u));
            String preferred = assigned.get(copies.get(v));
            String reg = null;
            if (!across.contains(v)) {
                if (preferred != null && pool.contains(preferred) && !busy.contains(preferred)) reg = preferred;
                else reg = free(pool, busy);
            }
            if (reg == null && preferred != null && SAVED.contains(preferred) && !busy.contains(preferred))
                reg = preferred;
            if (reg == null) reg = free(SAVED, busy);
            if (reg != null) {
                assigned.put(v, reg);
                if (SAVED.contains(reg)) saved.add(reg);
            }
        }
    }

    private static String free(List<String> pool, Set<String> busy) {
        for (String reg : pool) if (!busy.contains(reg)) return reg;
        return null;
    }
}
