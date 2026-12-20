package optimize;

import IRGenerator.IRExprGenerator.*;
import java.util.*;
import static IRGenerator.IRExprGenerator.Operator.*;

/** 每条指令的活跃出口。ADDR 的左值是对象身份，不读取标量内容。 */
public final class Liveness {
    private final List<Set<Value>> out = new ArrayList<>();

    public static boolean virtual(Value v) {
        return v instanceof Temporary || v instanceof Variable;
    }

    public static Value definition(Quad q) {
        return q.operator() != ALLOC && virtual(q.result()) ? q.result() : null;
    }

    public Set<Value> after(int i) { return out.get(i); }

    public Liveness(List<Quad> code) {
        Map<Value, Integer> labels = new HashMap<>();
        List<Set<Value>> in = new ArrayList<>();
        for (int i = 0; i < code.size(); i++) {
            if (code.get(i).operator() == LABEL) labels.put(code.get(i).result(), i);
            in.add(new HashSet<>());
            out.add(new HashSet<>());
        }
        boolean changed;
        do {
            changed = false;
            for (int i = code.size() - 1; i >= 0; i--) {
                Quad q = code.get(i);
                Operator op = q.operator();
                Set<Value> live = out.get(i);
                // 这段代码根据控制流，找到当前指令可能执行的后继指令
                if (op != RET && op != JUMP && op != END && i + 1 < code.size())
                    live.addAll(in.get(i + 1));
                if (op == JUMP || op == BRNZ) live.addAll(in.get(labels.get(q.result())));
                Set<Value> before = in.get(i);
                int old = before.size();
                Value def = definition(q);
                for (Value v : live) if (!v.equals(def)) before.add(v);
                if (op != ADDR && virtual(q.left())) before.add(q.left());
                if (virtual(q.right())) before.add(q.right());
                changed |= before.size() != old;
            }
        } while (changed);
    }
}
