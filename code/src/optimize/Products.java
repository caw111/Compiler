package optimize;

import IRGenerator.IRExprGenerator.*;
import java.util.*;
import static IRGenerator.IRExprGenerator.Operator.*;

/** 在快照仍为单赋值时合并连乘。所有乘法均保留低 32 位。 */
final class Products {
    private int next;

    Products(List<Quad> code) {
        for (Quad q : code)
            if (q.result() instanceof Temporary t) next = Math.max(next, t.id() + 1);
    }

    List<Quad> run(List<Quad> body) {
        Map<Value, Integer> uses = new HashMap<>();
        Map<Value, Quad> products = new HashMap<>();
        for (Quad q : body) {
            if (q.left() instanceof Temporary) uses.merge(q.left(), 1, Integer::sum);
            if (q.right() instanceof Temporary) uses.merge(q.right(), 1, Integer::sum);
            if (q.operator() == MUL) products.put(q.result(), q);
        }
        // 不拆开已有多个消费者的乘积，避免丢掉其他表达式已复用的结果。
        Set<Value> inner = new HashSet<>();
        for (Quad q : products.values()) {
            for (Value v : List.of(q.left(), q.right()))
                if (products.containsKey(v) && uses.get(v) == 1) inner.add(v);
        }
        if (inner.isEmpty()) return body;
        List<Quad> result = new ArrayList<>();
        for (Quad q : body) {
            if (q.operator() != MUL || inner.contains(q.result())) {
                result.add(q);
                continue;
            }
            Map<Value, Integer> counts = new LinkedHashMap<>();
            Deque<Value> work = new ArrayDeque<>();
            work.push(q.right());
            work.push(q.left());
            int constant = 1, constants = 0;
            while (!work.isEmpty()) {
                Value v = work.pop();
                if (inner.contains(v)) {
                    Quad sub = products.get(v);
                    work.push(sub.right());
                    work.push(sub.left());
                } else if (v instanceof Immediate n) {
                    constant *= n.value();
                    constants++;
                } else counts.merge(v, 1, Integer::sum);
            }
            if (constants < 2 && counts.values().stream().noneMatch(n -> n >= 4)) {
                result.add(q);
                continue;
            }
            // 旧链由后面的死代码删除清理，原结果编号保持不变。
            Value value = null;
            if (constant != 0) {
                for (var term : counts.entrySet()) {
                    Value power = term.getKey();
                    for (int n = term.getValue(); n > 0; n >>= 1) {
                        if ((n & 1) != 0) value = multiply(result, value, power);
                        if (n > 1) power = multiply(result, power, power);
                    }
                }
            }
            if (constant != 1 || value == null) value = multiply(result, value, new Immediate(constant));
            result.add(new Quad(COPY, value, null, q.result()));
        }
        return result;
    }

    private Value multiply(List<Quad> out, Value x, Value y) {
        if (x == null) return y;
        Temporary dest = new Temporary(next++);
        out.add(new Quad(MUL, x, y, dest));
        return dest;
    }
}
