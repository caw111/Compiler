package optimize;

import IRGenerator.IRExprGenerator.*;
import IRGenerator.IrModule;
import java.util.*;
import static IRGenerator.IRExprGenerator.Operator.*;

/** 复制传播结束后才展开多出口函数，此时允许同一返回临时量有多个定义。 */
// 带分支的函数内联
final class BranchInliner {
    private final IrModule module;
    private int next;

    BranchInliner(IrModule module) { this.module = module; }

    List<Quad> run(List<Quad> code) {
        Map<Value, List<Quad>> leaves = new HashMap<>();
        int start = 0;
        for (int i = 0; i < code.size(); i++) {
            Quad q = code.get(i);
            if (q.result() instanceof Temporary t) next = Math.max(next, t.id() + 1);
            if (q.operator() == FUNC) start = i;
            if (q.operator() == END && i - start <= 36) {
                List<Quad> body = code.subList(start + 1, i);
                if (eligible(body)) leaves.put(code.get(start).result(), body);
            }
        }
        if (leaves.isEmpty()) return code;
        List<Quad> result = new ArrayList<>();
        int budget = 0;
        for (Quad q : code) {
            if (q.operator() == FUNC) budget = 200;
            List<Quad> body = q.operator() == CALL ? leaves.get(q.left()) : null;
            if (body == null || body.size() > budget) result.add(q);
            else {
                budget -= body.size();
                expand(result, body, q);
            }
        }
        return result;
    }

    private boolean eligible(List<Quad> body) {
        Set<Value> labels = new HashSet<>();
        for (Quad q : body) {
            switch (q.operator()) {
                case CALL, MEMO_CALL, ARG -> { return false; }
                case ALLOC -> {
                    if (module.objects.get(((Variable) q.result()).symbol()).array()) return false;
                }
                case LABEL -> labels.add(q.result());
                case JUMP, BRNZ -> { if (labels.contains(q.result())) return false; }
                default -> {}
            }
        }
        return !labels.isEmpty() && body.get(body.size() - 1).operator() == RET;
    }

    private Label label() { return new Label("inline_" + next++); }

    private void expand(List<Quad> out, List<Quad> body, Quad call) {
        int first = out.size() - ((Immediate) call.right()).value();
        List<Value> args = out.subList(first, out.size()).stream().map(Quad::left).toList();
        out.subList(first, out.size()).clear();
        Map<Value, Value> names = new HashMap<>();
        Set<Value> written = new HashSet<>();
        Label exit = label();
        for (Quad q : body) {
            if (q.operator() == LABEL) names.put(q.result(), label());
            if (q.operator() != PARAM && q.result() instanceof Variable) written.add(q.result());
            if (q.operator() == ALLOC || q.operator() == PARAM || q.result() instanceof Temporary)
                names.put(q.result(), new Temporary(next++));
        }
        for (int i = 0; i < body.size(); i++) {
            Quad q = body.get(i);
            Value a = names.getOrDefault(q.left(), q.left());
            Value b = names.getOrDefault(q.right(), q.right());
            Value dest = names.getOrDefault(q.result(), q.result());
            switch (q.operator()) {
                case ALLOC -> {}
                case PARAM -> {
                    var info = module.objects.get(((Variable) q.result()).symbol());
                    Value arg = args.get(((Immediate) q.left()).value());
                    boolean narrow = info.bytes() && !info.array();
                    if (narrow && arg instanceof Immediate c) {
                        arg = new Immediate(c.value() & 255);
                        narrow = false;
                    }
                    if (!narrow && !written.contains(q.result())) names.put(q.result(), arg);
                    else out.add(new Quad(narrow ? TRUNC8 : COPY, arg, null, dest));
                }
                case RET -> {
                    if (call.result() != null) out.add(new Quad(COPY, a, null, call.result()));
                    if (i + 1 < body.size()) out.add(new Quad(JUMP, null, null, exit));
                }
                default -> out.add(new Quad(q.operator(), a, b, dest));
            }
        }
        out.add(new Quad(LABEL, null, null, exit));
    }
}
