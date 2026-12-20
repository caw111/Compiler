# 代码优化



## 中间代码优化

### 1. 标量提升，消除大量访存

对于如下的源程序，如果实现没有优化的代码，生成的中间表示四元式会变成：

```C
int main() {
	int a = 10;
    int b = a + 1;
    printf("%d, %d\n", a, b);
}
```

优化前：

```txt
; object a@2 i32[1] local []
; object b@2 i32[1] local []
; string str_0 = , 
; string str_1 = \n
(FUNC, _, _, @main)

(ALLOC, _, _, a@2)
(ADDR, a@2, _, %t0)
(STORE, 10, %t0, _)

(ALLOC, _, _, b@2)
(ADDR, b@2, _, %t1)
(ADDR, a@2, _, %t2)
(LOAD, %t2, _, %t3)
(ADD, %t3, 1, %t4)
(STORE, %t4, %t1, _)

(ADDR, a@2, _, %t5)
(LOAD, %t5, _, %t6)
(ADDR, b@2, _, %t7)
(LOAD, %t7, _, %t8)
(PRINT_INT, %t6, _, _)
(PRINT_STRING, str_0, _, _)
(PRINT_INT, %t8, _, _)
(PRINT_STRING, str_1, _, _)
(RET, 0, _, _)
(RET, 0, _, _)
(END, _, _, @main)
```

可以看到在优化前，处理 ：

```
int a = 10;
int b = a + 1;
```

会先给 a 分配空间，然后获得这个 a 的地址，把 10 存入这个地址中，在进行第二步的时候，先给 b 分配地址，然后把分别获得 a 和 b 的地址，然后从 a 的地址中获得对应的具体值，存入临时变量中，最后再将这个临时变量 + 1 ，然后把得到的值存入 b 的地址中。也就是说每次使用 a 的时候，都会对他进行一个 **寻址+load** 的操作，但是实际上并不需要这样，**我们可以这个将通过地址进行的内存读写，转换为普通变量直接赋值的过程。**

通过这种方式进行优化的方式就叫做**标量优化**。上面的中间代码进行这种方式的优化之后变为：

```txt
(ALLOC, _, _, a@2)
(COPY, 10, _, a@2)

(ALLOC, _, _, b@2)
(COPY, a@2, _, %t3)
(ADD, %t3, 1, %t4)
(COPY, %t4, _, b@2)

(COPY, a@2, _, %t6)
(COPY, b@2, _, %t8)

(PRINT_INT, %t6, _, _)
(PRINT_STRING, str_0, _, _)
(PRINT_INT, %t8, _, _)
(PRINT_STRING, str_1, _, _)

(RET, 0, _, _)
(RET, 0, _, _)
```

可以看到通过标量优化后，通过 COPY 操作消除了原来的 ADDR 寻址操作，通过这种方式**让变量摆脱必须通过内存地址访问的限制**。也就是现在在 ALLOC 之后未必就为这个变量分配栈空间了，如果寄存器可以保存这个变量，那么使用寄存器保存就行了。通过这种方式减少了访存的消耗。

>  标量提升本身不一定能减少实际的内存访问次数。其主要作用是将通过地址进行的间接访问转换为直接的变量操作，降低数据流分析和内存依赖分析的复杂度，为常量传播、死代码删除以及寄存器分配创造条件，从而间接提高目标代码的运行效率。

具体实现：

首先创建了一个地址映射表 `Map<Value, Variable> scalar = new HashMap<>();` 这个表负责记录临时变量与一个实际变量的关系。

然后需要对整体的四元式进行扫描解析，得到下面的变量集合：

| 名称          | 保存的内容                             | 作用                                       |
| ------------- | -------------------------------------- | ------------------------------------------ |
| `globals`     | 地址临时变量 → 全局标量变量            | 判断 LOAD、STORE 正在访问哪个全局变量      |
| `written`     | 被写入过的全局标量变量                 | 判断哪些全局变量不能直接使用初始值         |
| `shared`      | 被 main 以外的函数访问的全局标量变量   | 判断哪些全局变量不能局部化                 |
| `privateMain` | 可以局部化到 main 中的全局变量候选集合 | 决定哪些全局变量可以按照局部变量的方式处理 |
| `scalar`      | 地址临时变量 → 可以提升的标量变量      | 实际执行 ADDR 删除、LOAD 和 STORE 替换     |





### 函数内联

函数内联的含义就是把被调用函数的函数体直接展开到调用位置，从而消除函数调用的开销。

```java
// 从叶子向上展开，限制层数及单个调用点的增长。
for (int round = 0; round < 3; round++) {
    List<Quad> expanded = inlineLeaves(code, module);
    if (expanded == code) break;
    code = expanded;
}
```

这里最多进行3轮的函数内联，如果上一轮内联的结果和本次相同就直接结束。

| 指令类型                     | 是否允许   |
| ---------------------------- | ---------- |
| ADD、SUB、MUL、DIV、MOD      | 允许       |
| EQ、NE、LT、LE、GT、GE       | 允许       |
| COPY、TRUNC8                 | 允许       |
| PARAM                        | 允许       |
| 普通标量 ALLOC               | 允许       |
| ADDR、LOAD、STORE 等内存操作 | 有相应支持 |
| printf、输入操作             | 允许       |
| 数组 ALLOC                   | 不允许     |
| CALL                         | 不允许     |
| 条件跳转、无条件跳转         | 不允许     |

因此，这个方法主要针对**没有复杂控制流的直线函数**。

`bindings`：**它并不是简单地复制整个函数体，而是按照函数执行顺序，动态记录每一个变量对应的值，并使用新的临时变量重新生成四元式**

```java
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
```

| 指令         | 处理方法             | 是否生成新指令      |
| ------------ | -------------------- | ------------------- |
| PARAM        | 绑定实参与形参       | 通常不生成          |
| ALLOC        | 建立局部变量初始绑定 | 否                  |
| RET          | 将结果传给调用者     | 有返回值时生成 COPY |
| dest == null | 替换操作数并保留指令 | 是                  |
| COPY         | 更新映射关系         | 否                  |
| 其他运算     | 替换操作数、重新编号 | 是                  |





### 不可达函数删除

主要减少目标程序的代码体积，同时避免对无用函数进行后续优化和目标代码生成

```java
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
```

| 集合   | 作用                 |
| ------ | -------------------- |
| `used` | 已经确定可达的函数   |
| `work` | 等待进一步检查的函数 |





### 连乘合并优化

将连乘拆开，如果有多个常量就合并常量，如果有多个相同变量相乘，就使用快速幂进行优化。





### 纯函数分析

纯函数具有两个基本特点：

1. 相同的输入参数，总是得到相同的返回结果。
2. 不产生外部副作用，例如修改全局变量、打印信息等。

| 集合        | 后续用途                   |
| ----------- | -------------------------- |
| `pure`      | 相同函数调用结果复用       |
| `recursive` | 循环中的纯递归函数结果缓存 |

![image-20261218152427746](C:\Users\27872\AppData\Roaming\Typora\typora-user-images\image-20261218152427746.png)



### 局部化简优化

这个不是单一的优化算法，而是将多种优化放在同一次四元式扫描中完成。

具体包括：

| 优化方法         | 例子                               |
| ---------------- | ---------------------------------- |
| 常量传播         | `a = 10; b = a + 1` → `b = 10 + 1` |
| 常量折叠         | `10 + 1` → `11`                    |
| 复制传播         | `t1 = t0; b = t1` → `b = t0`       |
| 代数化简         | `a * 1` → `a`                      |
| 公共子表达式删除 | 两次计算 `a + b`，只计算一次       |
| 重复内存读取消除 | 多次读取同一地址，复用读取结果     |
| 纯函数调用复用   | 相同函数、相同实参，复用返回值     |
| 常量条件跳转化简 | 根据已知条件消除或简化跳转         |
| 冗余截断消除     | 避免对 char 类型重复进行 8 位截断  |



| 数据结构      | 保存的内容                       | 用途                     |
| ------------- | -------------------------------- | ------------------------ |
| `result`      | 优化后的四元式                   | 保存最终结果             |
| `aliases`     | 临时变量 → 等价操作数            | 常量传播、复制传播       |
| `local`       | 普通变量 → 当前已知值或快照      | 记录局部变量的值         |
| `expressions` | 表达式 → 计算结果                | 公共子表达式删除         |
| `reads`       | 内存读取表达式 → 读取结果        | 消除重复 LOAD            |
| `calls`       | 函数及实参 → 返回结果            | 纯函数调用复用           |
| `bytes`       | 已知值在 0～255 范围内的临时变量 | 消除冗余 TRUNC8          |
| `args`        | 当前函数调用的实参               | 判断两次函数调用是否相同 |

**local 记录变量的当前值，aliases 记录临时变量的等价值**



#### 常量折叠

在编译阶段提前计算出表达式的值：

```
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
```



```java
    // 局部化简优化
    private List<Quad> simplify(List<Quad> body, Set<Value> pure) {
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
            // 此阶段临时值只定义一次。已知范围为 0..255 时不用再次截断。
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
```



#### 删除死代码

```java
    // 寻找可达代码，用于删除不可达代码，返回可达代码
    private List<Quad> reachable(List<Quad> body) {
        Map<Value, Integer> labels = new HashMap<>();
        for (int i = 0; i < body.size(); i++)
            // 建立跳转表
            if (body.get(i).operator() == LABEL) labels.put(body.get(i).result(), i);
        BitSet seen = new BitSet();
        Deque<Integer> work = new ArrayDeque<>();
        work.push(0);
        // 从第一句开始，寻找所有可达的语句
        while (!work.isEmpty()) {
            int i = work.pop();
            if (seen.get(i)) continue;
            seen.set(i);
            Quad q = body.get(i);
            if (q.operator() == JUMP || q.operator() == BRNZ) work.push(labels.get(q.result()));
            if (q.operator() != RET && q.operator() != JUMP && i + 1 < body.size()) work.push(i + 1);
        }
        seen.set(body.size() - 1);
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
```



#### 复制传播

```java
    // 最后一次使用必须在同一基本块且早于下一次赋值，否则保留快照，消除不必要的快照
    private List<Quad> forwardCopies(List<Quad> body) {
        Map<Value, Integer> last = new HashMap<>();
        // 记录最后一次使用位置
        for (int i = 0; i < body.size(); i++) {
            Quad q = body.get(i);
            last.put(q.left(), i);
            last.put(q.right(), i);
        }
        Map<Value, Integer> nextWrite = new HashMap<>();
        Map<Value, Value> replace = new HashMap<>();
        int boundary = body.size();
        // 判断 COPY 能不能删除
        for (int i = body.size() - 1; i >= 0; i--) {
            Quad q = body.get(i);
            // 由于存在分支，不能单纯根据四元式排列顺序判断 a 的值是否发生改变。采用保守策略，限制这种复制传播的范围。
            if (q.operator() == LABEL || q.operator() == JUMP || q.operator() == BRNZ || q.operator() == RET)
                boundary = i;
            // 记录当前位置的下一次赋值位置
            if (q.result() instanceof Variable) nextWrite.put(q.result(), i);
            // 临时变量的最后一次使用必须不晚于这两个限制位置
            if (q.operator() == COPY && q.result() instanceof Temporary && q.left() instanceof Variable
                    && last.getOrDefault(q.result(), i) <= Math.min(boundary, nextWrite.getOrDefault(q.left(), boundary)))
                // 记录 %t0 → a，删除原 COPY。
                replace.put(q.result(), q.left());
        }
        List<Quad> result = new ArrayList<>();
        // 真正删除和替换指令
        for (Quad q : body) {
            if (replace.containsKey(q.result())) continue;
            result.add(new Quad(q.operator(), replace.getOrDefault(q.left(), q.left()),
                    replace.getOrDefault(q.right(), q.right()), q.result()));
        }
        return result;
    }
```





#### 基于活跃变量分析的死代码删除

```java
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
```





#### 循环中的纯递归函数调用结果缓存

```java
    // 只缓存循环中纯递归函数的最近一组实参。运行时比较完整键，零次循环不执行调用。
    private void cacheLoopCalls(List<Quad> body, Set<Value> recursive) {
        Map<Value, Integer> labels = new HashMap<>();
        BitSet loop = new BitSet();
        for (int i = 0; i < body.size(); i++) {
            Quad q = body.get(i);
            if (q.operator() == LABEL) labels.put(q.result(), i);
            if (q.operator() == JUMP && labels.containsKey(q.result())) loop.set(labels.get(q.result()), i);
        }
        for (int i = loop.nextSetBit(0); i >= 0; i = loop.nextSetBit(i + 1)) {
            Quad q = body.get(i);
            if (q.operator() == CALL && recursive.contains(q.left()) && q.result() != null
                    && ((Immediate) q.right()).value() <= 4)
                body.set(i, new Quad(MEMO_CALL, q.left(), q.right(), q.result()));
        }
    }
```



### 带分支的函数内联

可以内联的函数需要满足以下条件：

| 条件                      | 目的                       |
| ------------------------- | -------------------------- |
| 不含 CALL、MEMO_CALL、ARG | 不处理嵌套函数调用         |
| 不分配局部数组            | 避免复杂的局部数组存储问题 |
| 不存在向后跳转            | 排除具有循环结构的函数     |
| 至少存在一个 LABEL        | 针对带控制流的函数         |
| 函数体最后一条指令是 RET  | 保证函数末尾的返回结构     |



### 循环优化

| 优化方法             | 对应方法              |
| -------------------- | --------------------- |
| 循环识别             | `run()`、`rewrite()`  |
| 循环控制流重组       | `rewrite()`           |
| 循环不变标量读取外提 | `hoistScalarReads()`  |
| 循环不变量外提       | `hoist()`             |
| 循环展开             | `unroll()`            |
| 奇偶交替分支合并     | `pairAlternating()`   |
| 仿射递推变换         | `affine()`、`power()` |
| 求和循环闭式化简     | `reduceSum()`         |
| 数组地址强度削弱     | `emitGroup()`         |