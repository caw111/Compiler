package optimize;

import IRGenerator.IRExprGenerator.*;
import java.util.*;

/** 只传播不可变临时值的常量，不跨内存读写猜测变量值。 */
public class Optimizer {
    public List<Quad> optimize(List<Quad> input, boolean enabled) {
        if (!enabled) return List.copyOf(input);
        List<Quad> result = new ArrayList<>();
        Map<Temporary, Immediate> constants = new HashMap<>();
        for (Quad original : input) {
            Value a = replace(original.left(), constants), b = replace(original.right(), constants);
            Integer folded = fold(original.operator(), a, b);
            if (folded != null && original.result() instanceof Temporary t) {
                constants.put(t, new Immediate(folded));
                continue;
            }
            if (original.operator() == Operator.BRNZ && a instanceof Immediate i) {
                if (i.value() != 0) result.add(new Quad(Operator.JUMP, null, null, original.result()));
                continue;
            }
            result.add(new Quad(original.operator(), a, b, original.result()));
        }
        return List.copyOf(result);
    }
    private Value replace(Value v, Map<Temporary, Immediate> constants) {
        return v instanceof Temporary t && constants.containsKey(t) ? constants.get(t) : v;
    }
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
