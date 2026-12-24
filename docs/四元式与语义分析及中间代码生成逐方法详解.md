# 看懂自己的编译器：从语义检查到四元式

**北航 2026 SysY · Java 17 · 项目版本 `e2ce908`**
按当前 `code/src/` 的实现讲解。下文的行号对应这个版本，方法名可直接在 IDE 中搜索。

<style>
@media print {
  @page { size: A4; margin: 15mm; }
  body { font-size: 10.5pt; line-height: 1.5; color: #111; }
  h2 { break-before: page; font-size: 16pt; }
  h2:first-of-type { break-before: auto; }
  h3,h4,p:has(+ pre) { break-after: avoid; }
  pre,tr,blockquote { break-inside: avoid; }
  code,pre { font: 9pt/1.33 Consolas, "Microsoft YaHei", monospace; }
  pre { white-space: pre-wrap; overflow-wrap: anywhere; }
  code { overflow-wrap: anywhere; }
  table { border-collapse: collapse; font-size: 9.5pt; width: 100%; }
  th,td { border: 0.5pt solid #888; padding: 3pt; }
  a { color: inherit; text-decoration: none; }
}
</style>

先回答三个问题。`a[1]` 是哪个数组的元素？它在内存的哪个位置？它里面现在存着几？你的编译器用三个不同的方法回答它们。

| 要知道什么 | 在哪找 | 结果 |
|---|---|---|
| 名字指向哪个声明、表达式是什么类型 | `SemanticAnalyse.analyseLVal` | 写入节点到 Symbol 的绑定，返回 ExprType |
| 地址是多少 | `IRExprGenerator.generateVariableAddress` | 返回代表地址的 Value |
| 内容是多少 | `IRExprGenerator.generateExpr` | 标量或数组元素通常发 LOAD，返回代表读出值的 Value |

**第一次读**　按第 1 章的程序走一遍，然后读第 2、3 章。要学会改题，再读第 9、10 章。**按方法查**　每个条目都列出真实声明、源码行号、调用场景和例子。私有方法的使用示例都在所属类内部理解，参数名沿用该类的局部变量。

| 章 | 内容 | 打开哪个文件 |
|---|---|---|
| 1 | 一条数组赋值的完整过程 | `Compiler.java` |
| 2–3 | Quad、Value、40 种操作符、优化前后区别 | `IRGenerator/IRExprGenerator.java` |
| 4 | 入口、作用域、声明 | `semantic/SemanticAnalyse.java` |
| 5 | 函数、参数、表达式、类型 | 同上 |
| 6 | 语句、报错、switch、printf | 同上 |
| 7 | 符号表和错误记录的全部辅助方法 | `semantic/symbolTable/symbol/` 和 `semantic/` |
| 8 | 生成器入口、指令和模块数据 | `IRGenerator/IRExprGenerator.java` 和 `IrModule.java` |
| 9 | 声明、地址、表达式与常量 | `IRGenerator/IRExprGenerator.java` |
| 10 | 语句、短路、调用和输入输出 | 同上 |
| 11 | 三地址展示、四元式打印 | 同上 |
| 12 | 六组额外程序、调试顺序和考场迁移 | 当前编译器实测 |

## 1　跟着 `a[1] = x + 2;` 走一遍

```c
int main() {
    int a[3];
    int x = get_int();
    a[1] = x + 2;
    printf("%d", a[1]);
    return 0;
}
```

向 MARS 输入 `5`，输出 `7`。先不要看优化。只盯住中间那句赋值，弄清每一个临时值代表什么。

### 1.1　同一棵树先交给谁，再交给谁

`Compiler.main` 先通过 Lexer 和 Parser 得到 root。下面是成功路径的核心调用，省略文件写入、错误排序和编译选项。只有词法、语法和语义三个阶段都没有错误，才会进入 IR。

```java
SemanticAnalyse semantic = new SemanticAnalyse(root);
semantic.start();
// Compiler 在这里检查三个阶段合并后的错误
IRExprGenerator generator = new IRExprGenerator(semantic);
generator.generate(root);
var before = generator.getInstructions();
var after = new Optimizer().optimize(generator.getModule());
```

`semantic.start()` 会建表、记录绑定并收集错误。随后 `generate(root)` 复用同一棵树和同一个 semantic 实例。两个节点即使都写成 x，也可能指向不同声明。语义分析用 `IdentityHashMap` 按节点对象身份记录对应关系，重新解析一次得到的另一棵树不能直接套用旧绑定。

### 1.2　语义分析对这条赋值做了什么

```text
<Stmt>
  [0] <LVal>                 a[1]，赋值目标
        IDENFR a
        LBRACK [
        <Exp>                1，下标
        RBRACK ]
  [1] ASSIGN =
  [2] <Exp>                  x + 2，赋值来源
        <AddExp>
          <AddExp>           x，内部最终到达另一个 <LVal>
          PLUS +
          <MulExp>           2
  [3] SEMICN ;
```

1. `extractValDef` 分别登记 a 和 x。实际 `symbol.txt` 如下。最左的 2 是作用域编号。
2. `analyseStmt` 发现第一个孩子叫 `<LVal>`，交给 `checkAssignment`。它找的是语句的直接孩子，下标里的 1 不会被当成右侧。
3. `analyseLVal(a[1])` 找到 IntArray，检查下标为 INT，绑定节点，最后返回元素类型 INT。这里不计算地址。
4. `analyseArithmeticExpr(x+2)` 分析左右两边。x 的左值节点绑定到 Int，数字 2 返回 INT，整个加法返回 INT。
5. 左边允许修改，两个类型相同，检查通过。此时编译器仍不知道用户会输入 5。

```text
2 a IntArray
2 x Int
```

### 1.3　中间代码生成从哪一行开始

原文件 `IRGenerator/IRExprGenerator.java` 第 260 行。逐行看这个最值得先学的方法。

```java
public void generateAssignment(AstNode stmt) {
    AstNode lval = stmt.getChildren().get(0);
    Value address = generateVariableAddress(lval);
    Value v = generateExpr(stmt.getChildren().get(2));
    add(isChar(binding(lval)) ? Operator.STORE8 : Operator.STORE, v, address, null);
}
```

| 原方法中的变量 | 输入 | 返回或发出的东西 |
|---|---|---|
| `lval` | 整条赋值的第 0 个孩子 | 语法树节点 a[1] |
| `address` | `generateVariableAddress(lval)` | %t3，元素地址 |
| `v` | `generateExpr` 访问右侧 | %t6，代表 x+2 的结果 |
| `add(...)` | 类型、值、地址 | 将 %t6 写入 %t3 指向的位置 |

这是该用例的实际 `quad_before.txt`。

```text
; object a@2 i32[3] local []
; object x@2 i32[1] local []
(FUNC, _, _, @main)
(ALLOC, _, _, a@2)
(ALLOC, _, _, x@2)
(ADDR, x@2, _, %t0)
(READ_INT, _, _, %t1)
(STORE, %t1, %t0, _)
(ADDR, a@2, _, %t2)
(INDEX4, %t2, 1, %t3)
(ADDR, x@2, _, %t4)
(LOAD, %t4, _, %t5)
(ADD, %t5, 2, %t6)
(STORE, %t6, %t3, _)
(ADDR, a@2, _, %t7)
(INDEX4, %t7, 1, %t8)
(LOAD, %t8, _, %t9)
(PRINT_INT, %t9, _, _)
(RET, 0, _, _)
(RET, 0, _, _)
(END, _, _, @main)
```

| 读到这里 | 发生的事 | 运行时结果 |
|---|---|---|
| ALLOC、ADDR 到 %t0 | 登记局部对象，取 x 的地址 | %t0 是地址 |
| READ_INT、STORE | 输入值先到 %t1，再写入 x | x 为 5 |
| ADDR 到 %t2、INDEX4 到 %t3 | 取 a 的首地址，向后移动 1 个 int | %t3 是首地址加 4 |
| ADDR 到 %t4、LOAD 到 %t5 | 再取 x 的地址，读内容 | %t5 为 5 |
| ADD 到 %t6、STORE | 加 2 后写入目标 | a[1] 为 7 |
| %t7、%t8、%t9 | printf 的实参需要先定位再读 | PRINT_INT 输出 7 |
| 两个 RET | 第一个来自源码，第二个是统一追加的兜底返回 | 第一条已经退出，第二条不可达 |

**想象给这条语句加一个变化**　如果换成 `a[get_int()] += 2;`，地址只能计算一次。已经得到 address 后要从这个地址 LOAD，不能再调用 `generateExpr(lval)` 重算下标。第 9 章给出具体写法。

## 2　四元式的四个位置分别表示什么

在 `IRGenerator/IRExprGenerator.java` 第 33 行，真实声明为：

```java
public record Quad(Operator operator, Value left, Value right, Value result) {}
```

`q.operator()` 选操作，`q.left()`、`q.right()`、`q.result()` 读三个位置。打印时 Java 的 null 写成下划线 `_`。下划线与立即数 0 的区别很重要，`(RET, _, _, _)` 表示无返回值，`(RET, 0, _, _)` 表示返回整数 0。

**读一条四元式，先看 operator 再解释各列**　最后一个槽有时是结果，有时是标签，有时是存储的字节偏移。实际的 `optimize/Liveness.definition(q)` 只有在操作不是 ALLOC、且最后一项为 Temporary 或 Variable 时才把它当作定义。

### 2.1　Value 的五种具体表示

| Java 构造 | 打印外观 | 访问方法和含义 |
|---|---|---|
| `new Immediate(5)` | `5` | `value()` 得 Java int。可当常量、下标、参数序号、字节数 |
| `new Temporary(3)` | `%t3` | `id()` 得编号。既能装数值又能装地址，靠产生它的操作区分 |
| `new Variable(symbol)` | `a@2` | `symbol()` 得声明对象；@ 后是 scopeId。优化后也可直接承载标量值 |
| `new Label("L_0")` | `L_0` | `name()` 得标签名。字符串常量的 str_0 也用 Label 表示 |
| `new Function("inc")` | `@inc` | `name()` 得函数名。用于 FUNC、CALL 和 END |

`Value` 是接口。上面五个 record 的访问器由 Java 自动生成。地址和整数都能放在 Temporary 中，Java 的类型系统不会替你拦住把它们传反的错误。一般用 `emit` 分配新临时量，手写 `new Temporary(3)` 仅用来说明结构。

### 2.2　把一个公式翻译成多条四元式

假设 a、b 已经是求过值的 Value。要生成 `(a+b)*3`，只需在生成器内部写：

```java
Value sum = emit(Operator.ADD, a, b);
Value product = emit(Operator.MUL, sum, new Immediate(3));
add(Operator.PRINT_INT, product, null, null);
```

若 a、b 分别在 %t0、%t1，且下一个空闲编号为 2，就得到：

```text
(ADD, %t0, %t1, %t2)
(MUL, %t2, 3, %t3)
(PRINT_INT, %t3, _, _)
```

`emit` 追加指令并返回一个新 Temporary。`add` 只按你指定的四个参数追加指令，返回 void。`sum` 和 `product` 在 Java 里都是操作数描述；到程序运行或优化器折叠常量时才有具体的算术结果。

### 2.3　同一个例子优化后为什么短了

第 1 章程序的实际 `quad_after.txt` 如下。

```text
; object a@2 i32[3] local []
; object x@2 i32[1] local []
(FUNC, _, _, @main)
(ALLOC, _, _, a@2)
(READ_INT, _, _, %t1)
(ADDR, a@2, _, %t2)
(INDEX4, %t2, 1, %t3)
(ADD, %t1, 2, %t6)
(STORE, %t6, %t3, _)
(LOAD, %t3, _, %t9)
(PRINT_INT, %t9, _, _)
(RET, 0, _, _)
(END, _, _, @main)
```

- 局部标量 x 的写入和读回被消掉。ADD 直接使用输入值 %t1；READ_INT 仍必须执行。
- 索引地址 %t3 可以重用，后一次 LOAD 直接读它。编号不连续并不表示漏发指令。
- 对象摘要里仍有 x，指令里已没有为 x 单独分配的 ALLOC。摘要来自模块元数据，两份指令共用它。
- 末尾不可达的兜底 RET 被消除。原始 IR 方便定位前端，优化后 IR 适合分析算术简化、别名和分支变化。

## 3　全部 40 种 Operator

以下按 `enum Operator` 的顺序列出。例子采用 `(operator, left, right, result)` 的真实顺序，局部用 `%t0` 等作示意，不同表之间不共享编号。每一行都说明怎样解释空位和输出。`MipsGenerator.translate` 处理特殊指令，普通算术与比较进入 `binary`。优化时常量、分支融合、寄存器分配可能改变最后看到的汇编。

### 3.1　算术与比较（11 种）

都取两个已经求值的操作数，返回一个值。Java 写法统一为 `Value v = emit(Operator.ADD, a, b);`，把 ADD 换为表中对应枚举。比较结果为整数 0 或 1。

| 四元式示例 | 结果含义 | 后端或实现注意点 |
|---|---|---|
| `(ADD, %t0, 3, %t1)` | t0 加 3 | addu 或 addiu |
| `(SUB, 0, %t0, %t1)` | 0 减 t0，构成一元负号 | subu，左右不可交换 |
| `(MUL, %t0, 4, %t1)` | t0 乘 4，取低 32 位 | mul 或 mult 与 mflo，常数可能转移位 |
| `(DIV, -7, 3, %t1)` | 商 −2，向零截断 | 有符号 div 取 LO；除数不能为零 |
| `(MOD, -7, 3, %t1)` | 余数 −1 | 同一 div 的 HI；负数不能普遍替换为按位与 |
| `(EQ, %t0, 0, %t1)` | 等于 0 得 1 | 也是 `!x` 的生成方式 |
| `(NE, %t0, 0, %t1)` | 不等于 0 得 1 | 可用 xor 后测试非零 |
| `(LT, %t0, %t1, %t2)` | t0 小于 t1 | 有符号 slt |
| `(LE, %t0, %t1, %t2)` | t0 小于等于 t1 | 反转 t1 小于 t0 |
| `(GT, %t0, %t1, %t2)` | t0 大于 t1 | 交换两个输入做 slt |
| `(GE, %t0, %t1, %t2)` | t0 大于等于 t1 | 反转 t0 小于 t1 |

`ADD` 只执行整数加法。字符算术还要在本次运算后执行 `truncate`，再将结果交给下一层表达式。例 `(char)255 + (char)1` 的最终字符值是 0。

### 3.2　转换、复制与特化计算（4 种）

| 四元式示例 | 如何读 | 出现场景 |
|---|---|---|
| `(TRUNC8, %t0, _, %t1)` | 取 t0 的低 8 位，得到 0–255 | 字符运算、返回值、强制转换。立即数可直接在 Java 中截断 |
| `(COPY, %t0, _, x@2)` | x 接收 t0 的值 | 优化器把标量读写化成赋值，或内联绑定参数。无地址解引用 |
| `(MASK, %t0, 7, %t1)` | t1 是 t0 按位与 7 | 掩码是立即数。循环余数处理，或特定的整除判断 |
| `(TRIANGLE, %t0, _, %t1)` | 将 n 当作无符号 32 位，算 n(n−1)/2 的低 32 位 | `Loops` 线性递推优化。后端 multu 后合并 HI 和 LO |

**去年 `->` 题的联系**　原始源码没有箭头 Token，但四元式层已有 TRIANGLE。`TRIANGLE(3) = 0+1+2 = 3`。对有序区间 [a,b]，取 d=b−a，累加前 d 项后再加 b。假设左右端点已经求值，新增运算的生成器代码可写成：

```java
Value d = emit(Operator.SUB, b, a);
Value base = emit(Operator.MUL, d, a);
Value tri = emit(Operator.TRIANGLE, d, null);
Value partial = emit(Operator.ADD, base, tri);
Value answer = emit(Operator.ADD, partial, b);
```

输入 2 和 5，依次得到 3、6、3、9、14。这里只演示如何组合四元式。若该运算允许出现在常量初值，还要在 `evalConst` 处理。

### 3.3　控制流（3 种）

| 四元式示例 | 控制流 | 生成器写法 |
|---|---|---|
| `(LABEL, _, _, L_0)` | 在当前位置定义 L_0 | `emitLabel("L_0")` |
| `(JUMP, _, _, L_1)` | 无条件去 L_1 | `emitJump("L_1")` |
| `(BRNZ, %t0, _, L_2)` | t0 非零去 L_2，为零执行下一条 | `emitBranchNonzero(v,"L_2")` |

`newLabel()` 只产生名字，`emitLabel` 才在代码流中放置落点。实际生成请用新名字，避免覆盖已有标签。`generateCond` 最底层先发 BRNZ 去真出口，再发 JUMP 去假出口。短路靠分支控制右侧是否执行，因此枚举里没有 LAND、LOR。

### 3.4　对象、地址、读写和清零（9 种）

| 四元式示例 | 位置和含义 | 常见错误 |
|---|---|---|
| `(ALLOC, _, _, a@2)` | result 是局部对象，布局查 module.objects | 不返回指针；未初始化局部量不会因此置零 |
| `(ADDR, a@2, _, %t0)` | left 是 Variable，t0 为地址 | 数组形参取传入的首地址，普通局部对象取栈上地址 |
| `(INDEX1, %t0, 3, %t1)` | 基址加 3×1 字节，结果仍为地址 | char 数组下标 |
| `(INDEX4, %t0, 3, %t1)` | 基址加 3×4 字节，结果仍为地址 | int 数组下标，不要提前乘 4 |
| `(LOAD, %t1, _, %t2)` | 从 left 指向处读 4 字节到 result | right 可为优化后附加的字节偏移，后端 lw |
| `(LOAD8, %t1, _, %t2)` | 从 left 指向处读 1 字节并零扩展 | 后端 lbu，读 0xFF 得 255 |
| `(STORE, %t2, %t1, _)` | 将 left 的 4 字节写到 right 指向处 | result 可为字节偏移，后端 sw |
| `(STORE8, %t2, %t1, _)` | 将 left 最低 8 位写到 right 指向处 | 后端 sb。写内存不产生新的表达式值 |
| `(ZERO, %t0, 12, _)` | 从基址起连续清零 12 字节 | right 是字节数，int[3] 为 12，char[3] 为 3 |

**对照三个位置**　以下三行的 p 都是同一个 int 数组的首地址。第一行下标单位是元素，后二行偏移单位是字节。

```text
(INDEX4, p, 2, t)       t = p + 8
(LOAD, p, 8, v)         v = *(p + 8)
(STORE, v, p, 8)        *(p + 8) = v
```

未优化生成器通常先 INDEX 再读写，偏移槽留空。后端 `translate` 仅在偏移槽是 Immediate 时使用其值。动态下标应先 INDEX；不要把临时量塞进这个偏移槽。

### 3.5　函数与实参（7 种）

| 四元式示例 | 含义 | 使用条件 |
|---|---|---|
| `(FUNC, _, _, @inc)` | 函数开始，result 是 Function | 参数与返回类型查 module.functions |
| `(END, _, _, @inc)` | 函数指令段结束 | 划分函数；返回控制流靠 RET |
| `(PARAM, 0, _, a@2)` | 第 0 个形参放进 a 对象 | left 是从 0 开始的序号，result 是 Variable |
| `(ARG, %t8, 0, _)` | 第 0 个实参的值是 t8 | right 是序号。后端按出现顺序收集，不能乱序 |
| `(CALL, @inc, 2, %t9)` | 调 inc，2 个实参，接收返回值 | void 或已删除无用结果时为 `_`，调用仍可保留 |
| `(MEMO_CALL, @f, 1, %t3)` | 按本次调用点上一次参数尝试复用结果 | 由优化器选择符合条件的循环内递归调用，最多 4 个实参 |
| `(RET, %t5, _, _)` | left 为返回值，空表示 void | MIPS 将结果放到 $v0 后跳统一出口 |

`generateCall` 先把所有实参的表达式求完，再连续发 ARG 和 CALL。`f(g(),h())` 若先传 g 的结果再算 h，后端暂存的实参可能被内层调用错误消费。`MEMO_CALL` 通过当前栈帧中该调用点的有效标记、所有实参和结果判断是否命中，不能用来跳过有副作用的调用。

### 3.6　输入输出（6 种）

| 四元式示例 | 参数与效果 | 运行时来源 |
|---|---|---|
| `(READ_INT, _, _, %t1)` | 读整数到 result | get_int，MARS 5 |
| `(READ_CHAR, _, _, %t1)` | 读字符并保留低 8 位 | get_char，MARS 12 |
| `(READ_STRING, %t0, 16, _)` | left 为缓冲区首地址，right 为容量，写内存 | get_string，通常 MARS 8 |
| `(PRINT_INT, %t1, _, _)` | 输出 left 表示的有符号整数 | put_int 或 %d，MARS 1 |
| `(PRINT_CHAR, %t1, _, _)` | 输出 left 表示的字符 | put_char 或 %c，MARS 11 |
| `(PRINT_STRING, str_0, _, _)` | left 是字符串标签或字符数组地址 | put_str、put_string、%s 或普通文本，MARS 4 |

`READ_STRING` 在本项目中容量小于等于 0 时跳过，等于 1 时只写终止零。PRINT_STRING 要求有效的零结尾。输入值即使无人使用，也不能把读入动作删掉，后面一次输入会因此读错。优化后可能看到 `(READ_INT, _, _, _)`。

**哪些操作只在优化后常见？** COPY、MASK、TRIANGLE、MEMO_CALL 在当前生成器的初始程序翻译路径中没有直接发出。它们由优化阶段引入，`listing` 和后端已经认识。优化前后用同一个 Quad 类，区别在产生指令的阶段和操作数组合。

## 4　语义分析（一）从入口到变量声明

**文件**　`code/src/semantic/SemanticAnalyse.java`。第 4–6 章逐一说明这个类的 48 个显式方法和构造器。每个条目的行号链接到当前项目，纸质版可根据方法名定位。Java 自动合成的访问器在数据结构处集中解释。

### 4.1　先把字段弄明白

| 字段 | 代表什么 | 哪些地方改变它 |
|---|---|---|
| root | Parser 生成的原始 AST | 构造器接收 |
| symbolTable | 按作用域编号分开的全部符号 | 注册内置函数和用户声明 |
| level | 当前嵌套深度，从 1 开始 | levelUp、levelDown |
| scopeId / nextScopeId | 当前作用域编号 / 已发放最大编号 | 进块时发新号，退出只恢复当前号 |
| scopeStack | 当前作用域的父链 | 最近的父作用域排在最前 |
| bindings | 节点引用到声明 Symbol 的映射 | 声明、形参、函数、左值和调用分析 |
| currentExprType | 当前函数要求的返回类型 | 进入和退出函数时保存、恢复 |
| loopDepth / switchDepth | 当前被几层循环和 switch 包围 | 进入相应语句加一，离开恢复 |
| errorController | 累积语义错误 | report |

### 4.2　入口与访问结果

#### `SemanticAnalyse()`　[SemanticAnalyse.java 第 162 行](../code/src/semantic/SemanticAnalyse.java#L162)

`public SemanticAnalyse(AstNode root)`

**Compiler.main 创建分析器**　保存 Parser 返回的根节点，立即调用 initBuiltinFunctions。此时用户声明、函数体和语句尚未检查。

`SemanticAnalyse s = new SemanticAnalyse(root);` 后还要调用 `s.start();`。换一棵树时新建实例，避免沿用旧符号和错误。

#### `initBuiltinFunctions()`　[SemanticAnalyse.java 第 167 行](../code/src/semantic/SemanticAnalyse.java#L167)

`private void initBuiltinFunctions()`

**构造器 SemanticAnalyse**　在作用域 1 添加七个内置 FuncSymbol，设置 builtin 标记。两个零参读函数返回 INT、CHAR；get_string 接受 CharArray 和 Int；put_int、put_char、put_string、put_str 各接收一个对应类型参数，返回 VOID。

`put_char(65)` 会因形参期望 CHAR 而报 e。若新增内置函数，需要同步处理 IR 的 generateCall。printf 有自己的语句分支。

#### `start()`　[SemanticAnalyse.java 第 223 行](../code/src/semantic/SemanticAnalyse.java#L223)

`public void start()`

**Compiler.main 调一次**　从保存的 root 开始 traverse。方法无返回值，结果留在 symbolTable、bindings 和 errorController。不会清空旧状态。

调完 `s.start()` 后再查 `s.getErrorContent()`。重复调用会再次尝试声明同一批符号。

#### `traverse()`　[SemanticAnalyse.java 第 227 行](../code/src/semantic/SemanticAnalyse.java#L227)

`private void traverse(AstNode node)`

**start、块、函数、语句及声明处理**　跳过终结符；对声明、函数、块、主函数、语句各自分派。Exp、ConstExp、Cond、LVal、UnaryExp 进入 analyseExpr。不能识别的容器才逐孩子递归。专用处理完立刻返回。

增加新节点时先决定谁负责处理子树。若专用方法已经分析左右侧，调用后要 return，否则可能报两次错误。直接求 MulExp 类型应用 analyseExpr。

#### `getSymbolTable()`　[SemanticAnalyse.java 第 204 行](../code/src/semantic/SemanticAnalyse.java#L204)

`public SymbolTable getSymbolTable()`

**Compiler.main 无错误时**　取当前 SymbolTable 引用，所有保留的作用域都还在其中。

`s.getSymbolTable().printSymbolTable(writer);` 打印不包含内置符号和 main 的表。局部作用域退出后仍能按编号查看。

#### `getErrorController()`　[SemanticAnalyse.java 第 154 行](../code/src/semantic/SemanticAnalyse.java#L154)

`public ErrorController getErrorController()`

**对外访问接口，当前 Compiler 未直接使用**　返回正在使用的 ErrorController 对象，外部通过该对象追加内容会改变分析器状态。

`s.getErrorController().getErrorContent()` 可读内部错误串；仅查看时直接用 getErrorContent 更简洁。

#### `getErrorContent()`　[SemanticAnalyse.java 第 158 行](../code/src/semantic/SemanticAnalyse.java#L158)

`public String getErrorContent()`

**Compiler.main 和 IRExprGenerator.generate**　返回语义阶段累积的字符串。空串只说明当前没有登记的语义错误，不代表词法和语法均已通过。

`s.getErrorContent().isEmpty()` 不能代替 start。主程序还会合并 Lexer 和 Parser 的内容，再按行号排序。

### 4.3　查表、绑定和错误定位

#### `levelUp()`　[SemanticAnalyse.java 第 208 行](../code/src/semantic/SemanticAnalyse.java#L208)

`private void levelUp()`

**extractFuncDef 与 extractBlock**　level 加一，把旧 scopeId 压入父作用域栈，给新块分配递增且唯一的 nextScopeId。实际单层表按需创建。

两个并排的内层块可能同为深度 3，编号分别为 3、4。声明使用当前 scopeId，不能只用 level。

#### `levelDown()`　[SemanticAnalyse.java 第 216 行](../code/src/semantic/SemanticAnalyse.java#L216)

`private void levelDown()`

**extractFuncDef 与 extractBlock 的末尾**　level 减一，从栈里弹出父作用域编号。历史表和节点绑定仍保留，nextScopeId 不回退。

离开内层块后，同名 x 应重新指向外层 x。每次 levelUp 必须配对一次 levelDown。

#### `declare()`　[SemanticAnalyse.java 第 55 行](../code/src/semantic/SemanticAnalyse.java#L55)

`private void declare(Symbol symbol, Token token)`

**常量、变量、形参、函数定义**　按 symbol 携带的作用域编号尝试写入符号表；同表重名时保留旧值，向 token 所在行报 b。返回 void。

`declare(symbol,id);` 后还需由调用者绑定定义节点。重名也会继续检查后续内容，错误程序不会进入 IR。

#### `findSymbol()`　[SemanticAnalyse.java 第 63 行](../code/src/semantic/SemanticAnalyse.java#L63)

`public Symbol findSymbol(String name)`

**analyseLVal、checkFuncCall、checkAssignment**　从当前 scopeId 开始按名字查找，再按 scopeStack 从最近父作用域查到全局。找不到返回 null，不自动报 c。

`Symbol sym = findSymbol(id.getLexeme());`。只能在当前遍历位置解释就近遮蔽；函数退出后需要 getBinding 取得历史结果。

#### `getBinding()`　[SemanticAnalyse.java 第 37 行](../code/src/semantic/SemanticAnalyse.java#L37)

`public Symbol getBinding(AstNode node)`

**IRExprGenerator.binding**　从按节点身份建立的 bindings 中取 Symbol；缺失时抛 IllegalStateException。只读，不查名字、不补绑定。

`s.getBinding(lv)` 传原来的 LVal 节点。传标识符 Token 的包装节点、整条 Stmt 或重新构造的同名节点都会失败。

#### `report()`　[SemanticAnalyse.java 第 50 行](../code/src/semantic/SemanticAnalyse.java#L50)

`public void report(Token token, String code)`

**语义检查方法发现错误时**　读取 token.getLine()，把行号、一个空格、错误码和换行交给 ErrorController。不负责排序、去重或终止遍历。

`report(id,"h");` 用左值的标识符定位常量修改。若只拿到了语法树，先从负责定位的孩子取 Token。

#### `checkDefined()`　[SemanticAnalyse.java 第 79 行](../code/src/semantic/SemanticAnalyse.java#L79)

`private void checkDefined(Token token)`

**当前主流程没有调用点**　把 token 的词素交给 findSymbol，未找到时报告 c。它不分析数组下标，不区分变量和函数，也不写绑定。

仅想做单独名字存在性检查时才适用。新左值应交 analyseExpr，避免已报 c 后又调用它。

**两个最容易混用的查询**　分析到当前作用域中的 `x` 时可以用 `findSymbol("x")`。生成 IR 时，分析器已经离开函数，用 `getBinding(lv)` 才能拿回这个位置当时看到的 x。下面是给新语句检查可写目标的参考片段，放在 SemanticAnalyse 内部使用。`lv` 必须是原树中的 LVal。

```java
ExprType t = analyseExpr(lv);     // 同时检查下标、查表和绑定
if (t == ExprType.ERROR) return;
Token id = lv.getChildren().get(0).getToken();
Symbol sym = getBinding(lv);
if (isConstant(sym)) {
    report(id, "h");
    return;
}
if (t != ExprType.INT && t != ExprType.CHAR) {
    report(id, "e");              // 若题面只允许标量
}
```

### 4.4　声明与初始化

```text
const int n = 3;   → extractConstDecl → extractConstDef
int a[n] = {1};    → extractValDecl   → extractValDef
                         两者都要 getType → declare → 绑定定义节点
                         有初值时再进入 checkInitVal
```

#### `getBType()`　[SemanticAnalyse.java 第 326 行](../code/src/semantic/SemanticAnalyse.java#L326)

`private String getBType(AstNode node)`

**声明、形参、函数、强制转换**　输入类型关键字终结符或首孩子为类型关键字的节点；返回首字母大写的 Int、Char 或 Void。其他关键字抛异常。

`getBType(funcTypeNode)` 用于取得函数返回类型。它返回字符串，尚未得到 SymbolType 或 ExprType。

#### `getType()`　[SemanticAnalyse.java 第 340 行](../code/src/semantic/SemanticAnalyse.java#L340)

```java
private SymbolType getType(boolean isConstant,
    boolean isStatic,
    String btype,
    boolean isArray)
```

**extractConstDef、extractValDef、形参处理**　把 isConstant、isStatic、btype、isArray 拼成符号类型名，再查 SymbolTypeMap。Const 前缀优先于 Static。

`getType(false,true,"Char",true)` 得 StaticCharArray。写成小写 char 会查不到；字符串必须与映射表完全一致。

#### `extractConstDecl()`　[SemanticAnalyse.java 第 279 行](../code/src/semantic/SemanticAnalyse.java#L279)

`private void extractConstDecl(AstNode node)`

**traverse 遇到 ConstDecl**　扫描 const 标记和基础类型终结符，把同一行每个 ConstDef 交给 extractConstDef。

`const int a=2,b=3;` 得两个定义，先处理 a 再处理 b。声明容器本身不是绑定键。

#### `extractConstDef()`　[SemanticAnalyse.java 第 297 行](../code/src/semantic/SemanticAnalyse.java#L297)

`private void extractConstDef(String type, AstNode node, boolean isConstant)`

**extractConstDecl 对每个定义调用**　type 为 Int 或 Char，node 是一个 ConstDef，isConstant 决定前缀。检测方括号，先遍历长度 ConstExp，再声明、绑定、检查 ConstInitVal。

`const int a[2]={1,2};` 注册 ConstIntArray。实际数值列表由 IR 的 generateVarDef 建立，Symbol 本身没有数组内容。

#### `extractValDecl()`　[SemanticAnalyse.java 第 352 行](../code/src/semantic/SemanticAnalyse.java#L352)

`private void extractValDecl(AstNode node)`

**traverse 遇到 VarDecl**　记录是否有 STATICTK，提取 Int 或 Char，然后对各 VarDef 逐个调用 extractValDef。源码拼写确实是 ValDecl。

`static int x,y;` 两个符号都带 Static。static 决定存储期，不会把局部变量名字放到全局作用域。

#### `extractValDef()`　[SemanticAnalyse.java 第 370 行](../code/src/semantic/SemanticAnalyse.java#L370)

`private void extractValDef(boolean isStatic, String type, AstNode node)`

**extractValDecl 对每个定义调用**　检查数组标记和长度表达式；先创建 Symbol、declare 并绑定 VarDef，再访问 InitVal。声明对象的可见性与初始值计算是两件事。

`int x=get_int();` 的定义节点绑定 x，初始化里的 UnaryExp 另外绑定 get_int。不要用定义的父 VarDecl 调 getBinding。

#### `checkInitVal()`　[SemanticAnalyse.java 第 401 行](../code/src/semantic/SemanticAnalyse.java#L401)

`private void checkInitVal(AstNode node, ExprType type)`

**extractConstDef、extractValDef**　传入 InitVal 或 ConstInitVal 以及目标 ExprType。数组用元素类型比对每个表达式；字符串只接受 CHAR 或 CHAR_ARRAY。跳过已有 ERROR，对同一初值节点内同一行的 e 去重。

`int a[2]={1,'A'};` 在字符处报 e。数组实际长度和元素数上限另由 IR 检查，这里不产生初值数据。

#### `firstToken()`　[SemanticAnalyse.java 第 429 行](../code/src/semantic/SemanticAnalyse.java#L429)

`private Token firstToken(AstNode node)`

**checkInitVal 定位错误**　沿第 0 个孩子不断下钻到第一个终结符，返回该 Token。假设输入是非空且结构完整的子树。

带括号的错误初值可能定位到左括号所在行。要定位运算符时应直接取相应的运算符孩子。

## 5　语义分析（二）函数和表达式

**文件**　`code/src/semantic/SemanticAnalyse.java`。读函数时先分清三个时间点。声明函数时只收集形参的类型；进入函数后再登记形参的名字；看到调用时检查实参，并把调用节点绑定到函数。

### 5.1　函数与块

#### `extractFuncDef()`　[SemanticAnalyse.java 第 434 行](../code/src/semantic/SemanticAnalyse.java#L434)

`private void extractFuncDef(AstNode node)`

**traverse 遇到 FuncDef**　先提取返回类型、名字、参数表和块。收集形参类型后在当前表声明函数并绑定，保存旧返回类型，进入函数作用域并登记形参，逐项遍历函数体，检查末尾 return，退出并恢复返回类型。

`int f(int n){return f(n); }` 在访问函数体前已可查到 f。直接遍历外层 Block 的孩子保证形参与顶层局部变量同一作用域。

#### `collectParamTypes()`　[SemanticAnalyse.java 第 525 行](../code/src/semantic/SemanticAnalyse.java#L525)

`private List<SymbolType> collectParamTypes(AstNode node)`

**extractFuncDef 在声明函数前**　输入 FuncFParams，按书写顺序收集各 FuncFParam 的基础类型及数组标记，返回 List<SymbolType>。不向任何表写入参数名。

`int f(char c,int a[])` 得列表 [Char, IntArray]，可在进入函数作用域前先创建 FuncSymbol。

#### `getFuncType()`　[SemanticAnalyse.java 第 551 行](../code/src/semantic/SemanticAnalyse.java#L551)

`private SymbolType getFuncType(String btype)`

**extractFuncDef、extractMainFuncDef**　给 btype 追加 Func，通过 SymbolTypeMap 查函数类型。输入是首字母大写的基础类型名。

`getFuncType("Char")` 得 CharFunc，交 variableType 才得到表达式返回类型 CHAR。

#### `extractFuncFParams()`　[SemanticAnalyse.java 第 558 行](../code/src/semantic/SemanticAnalyse.java#L558)

`private List<SymbolType> extractFuncFParams(AstNode node)`

**extractFuncDef 在 levelUp 后**　遍历各 FuncFParam，调用 extractFuncFParam 完成登记，顺手返回形参类型列表。当前调用者没有使用这一次返回的列表。

与 collectParamTypes 的关键区别是会写表、写绑定。只保留前一次收集会导致函数体内参数名找不到。

#### `extractFuncFParam()`　[SemanticAnalyse.java 第 568 行](../code/src/semantic/SemanticAnalyse.java#L568)

`private SymbolType extractFuncFParam(AstNode node)`

**extractFuncFParams**　识别类型关键字、形参名及是否带空中括号，创建普通标量或数组形参的 Symbol，执行 declare 和绑定，返回 SymbolType。

`int a[]` 绑定为 IntArray；形参传地址的存储信息在 IR 的 generateFunction 里补充。

#### `extractBlock()`　[SemanticAnalyse.java 第 594 行](../code/src/semantic/SemanticAnalyse.java#L594)

`private void extractBlock(AstNode node)`

**traverse 遇到独立 Block**　进入新作用域，依次遍历孩子，然后退出。终结符由 traverse 跳过。

内层 `{ int x=8; }` 允许遮蔽外层 x。普通函数最外层由 extractFuncDef 自行管理，避免再套一层。

#### `extractMainFuncDef()`　[SemanticAnalyse.java 第 604 行](../code/src/semantic/SemanticAnalyse.java#L604)

`private void extractMainFuncDef(AstNode node)`

**traverse 遇到 MainFuncDef**　注册无参数 IntFunc 类型的 main，绑定节点并暂将当前返回类型设为 INT。通过 traverse 访问 Block 创建局部作用域，检查末尾 return，再恢复原类型。

main 不会出现在 symbol.txt，但 IR 仍需通过 getBinding 取得 main。当前方法不单独验证返回表达式是否字面量 0。

#### `checkMissingReturn()`　[SemanticAnalyse.java 第 494 行](../code/src/semantic/SemanticAnalyse.java#L494)

`private void checkMissingReturn(AstNode blockNode)`

**普通非 void 函数和 main 结束前**　寻找块中最后一个非终结符及右花括号。最后一项必须是 Stmt 且首 Token 为 RETURNTK，否则在右花括号报 g；空节点参数直接返回。

末尾是 if，即使两个分支都 return，也不满足这里的结构检查。`return;` 是否少值由 checkReturn 判断。

#### `checkFuncCall()`　[SemanticAnalyse.java 第 87 行](../code/src/semantic/SemanticAnalyse.java#L87)

`private ExprType checkFuncCall(AstNode node)`

**analyseUnaryExpr 识别为函数调用**　先找名字并分析全部实参。未定义报 c，普通变量当函数报 e。绑定调用节点后，先比参数个数 d，再按顺序比类型 e；实参已错时传播 ERROR。成功时由函数 SymbolType 取得返回类型。

`inc(v,1)` 匹配 IntArray、Int。`inc(v[0],1)` 的第一个实参是 INT，会报 e。绑定键是包含调用的 UnaryExp，不能换成 FuncRParams。

### 5.2　类型转换与表达式

`SymbolType` 描述声明的身份，`ExprType` 描述某棵表达式的结果。举例，`const char s[3]="AB";` 对应的 SymbolType 是 ConstCharArray。单独传 s 时表达式类型是 CHAR_ARRAY，取 s[0] 是 CHAR，显式转换 `(int)s[0]` 是 INT。即使最外层类型变了，内层 s 仍绑定到原常量数组。

| 语法结构 | 取得操作数的方式 | 推导结果 |
|---|---|---|
| `<Number>` | 第 0 个终结符 | 整数 INT，字符 CHAR |
| `<PrimaryExp>` | 括号取 1，否则取 0 | 传递内层类型 |
| `<LVal>` | 标识符在 0，下标为可选的直接 Exp | 整体数组与元素类型不同 |
| `<UnaryExp>` | 看首项是 PrimaryExp、UnaryOp、函数名还是左括号 | 由一元规则、函数返回或强转目标决定 |
| `<MulExp>`、`<AddExp>` | 单孩子透传，二元取 0、2 | 同型 INT 或 CHAR |
| 关系、相等、逻辑 | 实际有运算符时检查两边 | 有运算时 INT，单孩子透传 |
| `ERROR` | 内层已失败或不支持的类型 | 上层通常跳过衍生报错 |

#### `analyseExpr()`　[SemanticAnalyse.java 第 635 行](../code/src/semantic/SemanticAnalyse.java#L635)

`private ExprType analyseExpr(AstNode node)`

**各检查方法请求表达式类型的统一入口**　按节点名称分派。Exp、ConstExp、Cond 透传第 0 项，Number 看 INTCON 或 CHARCON，PrimaryExp 按是否有左括号选孩子。其余交左值、一元、算术、条件方法。未知节点抛异常。

`ExprType t = analyseExpr(exp);` 会递归报错、绑定，不能当成无副作用的重复类型查询。要在 IR 用同一信息应显式保存或从既有绑定推导。

#### `variableType()`　[SemanticAnalyse.java 第 707 行](../code/src/semantic/SemanticAnalyse.java#L707)

`private ExprType variableType(SymbolType type)`

**函数实参、声明初始化、左值、返回类型**　把 SymbolType 归一为表达式类型。消去 const、static 修饰但保留数组；IntFunc 和 CharFunc 映射到返回标量，VoidFunc 映射到 VOID。

`variableType(SymbolType.ConstCharArray)` 得 CHAR_ARRAY。拿到 CHAR_ARRAY 后已无法判断 const，写入检查仍要回到 Symbol。

#### `analyseLVal()`　[SemanticAnalyse.java 第 727 行](../code/src/semantic/SemanticAnalyse.java#L727)

`private ExprType analyseLVal(AstNode node)`

**analyseExpr 处理 LVal**　先按标识符查表并检查下标表达式。未定义报 c，函数当变量报 e。有效对象写入 bindings。无下标直接返回声明的表达式类型；有下标时要求 INT 下标和数组对象，返回对应元素类型。

`a` 可以是 INT_ARRAY 用于传参，`a[i]` 才是 INT。这里不检查目标能否写、下标是否在界内；写入常量由语句层处理。

#### `analyseArithmeticExpr()`　[SemanticAnalyse.java 第 675 行](../code/src/semantic/SemanticAnalyse.java#L675)

`private ExprType analyseArithmeticExpr(AstNode node)`

**analyseExpr 处理 AddExp、MulExp**　单孩子直接传递，三孩子先分别检查 0 和 2，再读 1 的操作符。任一 ERROR 则向上传播，否则要求同类型 INT 或 CHAR；不符在操作符报 e。

`'A'+(char)1` 得 CHAR，`'A'+1` 报 e。新增同规则运算可复用；专用类型限制应放在已有 ERROR 判断之后。

#### `analyseUnaryExpr()`　[SemanticAnalyse.java 第 786 行](../code/src/semantic/SemanticAnalyse.java#L786)

`private ExprType analyseUnaryExpr(AstNode node)`

**analyseExpr 处理 UnaryExp**　首孩子为 PrimaryExp 时透传；IDENFR 表示调用；UnaryOp 表示一元运算；左括号开头的强转交 analyseCastExpr。未覆盖的结构会抛异常。

`(x)` 已在 PrimaryExp 中，`(int)x` 直接由 UnaryExp 表示。新增前置运算要与 Parser 实际构造的孩子顺序一致。

#### `analyseUnaryOp()`　[SemanticAnalyse.java 第 817 行](../code/src/semantic/SemanticAnalyse.java#L817)

`private ExprType analyseUnaryOp(AstNode node)`

**analyseUnaryExpr 遇到 UnaryOp**　取第 1 项操作数，递归检查；数组或 VOID 在运算符处报 e。逻辑非 NOT 返回 INT，正负号保留操作数类型。

`-'A'` 的类型仍是 CHAR，最终回绕由 IR 完成；`!x` 得 INT。不要把运算符包装节点误当成 Token。

#### `transFromStringType()`　[SemanticAnalyse.java 第 845 行](../code/src/semantic/SemanticAnalyse.java#L845)

`private ExprType transFromStringType(String type)`

**analyseCastExpr**　把 Int、Char、IntArray、CharArray、Void 字符串映射为对应 ExprType；不识别的拼写返回 ERROR。

`transFromStringType("Int")` 得 INT。源码只有强制转换路径用它；符号表类型优先使用 variableType。

#### `analyseCastExpr()`　[SemanticAnalyse.java 第 856 行](../code/src/semantic/SemanticAnalyse.java#L856)

`private ExprType analyseCastExpr(AstNode node)`

**analyseUnaryExpr 遇到强制类型转换**　扫描直接的类型关键字获得目标类型，以最后一个孩子为操作数。源为 INT、CHAR 时返回目标，源 ERROR、数组或 VOID 时返回 ERROR。该方法本身对后者没有单独 report。

`(int)'A'` 得 INT，`(char)300` 得 CHAR。这里只检查类型，44 是后续截断得到的数值。

#### `analyseConditionExpr()`　[SemanticAnalyse.java 第 888 行](../code/src/semantic/SemanticAnalyse.java#L888)

`private ExprType analyseConditionExpr(AstNode node)`

**analyseExpr 处理 RelExp、EqExp、LAndExp、LOrExp**　单孩子透传。实际二元运算时两个孩子都分析，要求同类型标量，否则报 e；通过时统一返回 INT。

语义阶段会检查 `0 && unknown()` 的右边。程序运行时是否执行右侧，由 generateCond 控制，不能在编译期跳过名字检查。

## 6　语义分析（三）语句分派与报错

**文件**　`code/src/semantic/SemanticAnalyse.java`。同一条语句可能既要检查名字和类型，又要维护周围的上下文。比如 `while` 使 continue 合法，单独的 switch 只使 break 合法。

#### `analyseStmt()`　[SemanticAnalyse.java 第 914 行](../code/src/semantic/SemanticAnalyse.java#L914)

`private void analyseStmt(AstNode node)`

**traverse 处理 Stmt**　先判断首项是否 LVal，是则转赋值。按首 Token 分派 return、switch、printf、while、break、continue。循环和 switch 在 try/finally 中维护深度。未专门处理的 if、块、表达式语句递归检查孩子。

新增独立语句应在 switch 加 case。若已完整处理孩子要 return。break 允许 loopDepth 或 switchDepth 非零，continue 只看 loopDepth，否则报 m。

#### `checkAssignment()`　[SemanticAnalyse.java 第 974 行](../code/src/semantic/SemanticAnalyse.java#L974)

`private void checkAssignment(AstNode node)`

**analyseStmt 遇到左值开头的语句**　寻找直接的 LVal 和 Exp，任一不存在就返回。查左值符号，常量报 h；继续分析左右，排除 ERROR 后若不同型则在左标识符报 e。

`a[i]=x+2;` 的下标不是右侧。新增只有左值的 cin 不可直接套用。这个实现主要检查类型相等，新增运算还要按要求限制是否允许整个数组。

#### `isConstant()`　[SemanticAnalyse.java 第 1007 行](../code/src/semantic/SemanticAnalyse.java#L1007)

`private boolean isConstant(Symbol symbol)`

**checkAssignment**　按符号枚举识别 ConstInt、ConstChar、ConstIntArray、ConstCharArray，其他返回 false。参数必须非空。

给 `const int a[3]` 的 `a[1]` 赋值时，查的是 a 对应的常量数组 Symbol。不能从元素类型 INT 判断可写性。

#### `checkReturn()`　[SemanticAnalyse.java 第 1015 行](../code/src/semantic/SemanticAnalyse.java#L1015)

`private void checkReturn(AstNode node)`

**analyseStmt 遇到 RETURNTK**　找直接 Exp。无表达式且当前非 void 报 e。有表达式先分析它，若当前 void 报 f；其他场合已错则返回，实际类型与 currentExprType 不同报 e。

`int f(){return;}` 在 return 报 e；`void f(){return 1;}` 报 f。函数末尾连 return 语句都没有才由 checkMissingReturn 处理 g。

#### `checkSwitch()`　[SemanticAnalyse.java 第 1048 行](../code/src/semantic/SemanticAnalyse.java#L1048)

`private void checkSwitch(AstNode node)`

**analyseStmt 在增加 switchDepth 后**　检查选择表达式为 INT 或 CHAR。为本次 switch 新建整数集合和 default 标记；匹配类型的 Number 用 getCaseValue 归一化后查重，重复 case 或第二个 default 报 n。每一支再交给 checkCaseStmt。

两层 switch 各有自己的集合。`case 1: case 1:` 在后一个 case 报 n。即使标签错误仍要遍历分支语句。

#### `getCaseValue()`　[SemanticAnalyse.java 第 1105 行](../code/src/semantic/SemanticAnalyse.java#L1105)

`private int getCaseValue(AstNode node)`

**checkSwitch 的标签去重**　输入 Number，取首 Token。整数用 Integer.parseInt，字符去掉引号并处理换行、制表、回车、零、反斜线和单引号转义。未知转义会抛异常。

`'A'` 归一为 65。先检查类型，再比较值。这里仅接受 Number；若题面允许 case 常量表达式，需另做编译期表达式求值。

#### `checkCaseStmt()`　[SemanticAnalyse.java 第 1133 行](../code/src/semantic/SemanticAnalyse.java#L1133)

`private void checkCaseStmt(AstNode node, ExprType switchType)`

**checkSwitch 对每个分支调用**　对 case 找第一个 Number，已知选择类型与其不符则向 case 报 e。随后遍历全部直接 Stmt；default 只遍历语句。

当前文法每个 case 一个值。若支持逗号分隔的多值，应检查所有标签，并同步修改 generateSwitch 取值方式。

#### `checkPrintf()`　[SemanticAnalyse.java 第 1161 行](../code/src/semantic/SemanticAnalyse.java#L1161)

`private void checkPrintf(AstNode node)`

**analyseStmt 遇到 PRINTFTK**　提取字符串并分析所有实参。按 %d、%c、%s 建立 INT、CHAR、CHAR_ARRAY 预期列表。数量不符在 printf 报 l 并返回；否则逐项比类型，跳过 ERROR，首次不匹配报 e。

`printf("%d",'A');` 报 e，`printf("%d");` 报 l。扩展新格式字符时还要更新 generatePrintf 的识别串和实际输出分派。

### 6.1　从 error.txt 反查检查点

| 代码 | 负责位置 | 排查提示 |
|---|---|---|
| a | Lexer.scanSymbol | 单独的 & 或竖线；在词法阶段 |
| b | declare | 同一作用域表同名，定位到声明标识符 |
| c | analyseLVal / checkFuncCall | 未定义变量或函数名 |
| d | checkFuncCall | 形实参数量，检查调用点 |
| e | 表达式、初始化、赋值、实参、返回、case、printf 等 | 先判断符号身份和数组维度，再查 int/char，定位到负责该检查的 Token |
| f | checkReturn | void 返回了表达式 |
| g | checkMissingReturn | 非 void 末尾没有直接 return，定位右花括号 |
| h | checkAssignment | 写常量或常量数组元素，定位左值标识符 |
| i / j / k | Parser.expect | 缺分号、右小括号或右中括号，在上一 Token 行报错 |
| l | checkPrintf | 格式项个数不符，在 printf 处报告 |
| m | analyseStmt | break 或 continue 没有合法外层结构 |
| n | checkSwitch | 重复的标签值或多个 default，定位后出现的关键字 |

### 6.2　具体哪些节点可调用 getBinding

| 绑定发生在 | 被绑定的原节点 | 后续使用 |
|---|---|---|
| extractConstDef、extractValDef | ConstDef、VarDef | generateVarDef 建对象 |
| extractFuncDef、extractMainFuncDef | FuncDef、MainFuncDef | generateFunction 得返回类型和名字 |
| extractFuncFParam | 单个 FuncFParam | generateFunction 创建 PARAM |
| analyseLVal | LVal | generateVariableAddress、generateExpr、evalConst |
| checkFuncCall | 函数调用那一层 UnaryExp | generateCall、charExpr |

若 `getBinding` 抛异常，检查传入的节点类型和身份，再检查该子树上有没有执行 `analyseExpr`。直接查到名字、只取 Token、手工重建另一棵 LVal 都不会填充原节点的绑定。

## 7　语义分析的配套类

### 7.1　声明符号与函数符号

**文件**　`code/src/semantic/symbolTable/symbol/Symbol.java`。只保存名字、类型、深度、作用域编号、内置标记。数组长度、字节宽度和初始值由 IR 模块补充。

#### `Symbol()`　[Symbol.java 第 13 行](../code/src/semantic/symbolTable/symbol/Symbol.java#L13)

```java
public Symbol(String symbolName,
    SymbolType symbolType,
    int symbolLevel,
    int scopeLevel)
```

**变量、常量、形参或 FuncSymbol 的父类构造**　保存 name、SymbolType、声明深度 symbolLevel 与唯一作用域编号 scopeLevel。默认不是内置函数。

`new Symbol("a",SymbolType.IntArray,2,3)` 表示深度 2、作用域 3。没有重写 equals，绑定和对象表应复用原实例。

#### `getSymbolName()`　[Symbol.java 第 20 行](../code/src/semantic/symbolTable/symbol/Symbol.java#L20)

`public String getSymbolName()`

**符号表、IR 格式化和函数调用**　返回词素字符串，不加作用域后缀。

`s.getSymbolName()` 得 x。两个 x 可能不是同一对象，不能只凭名字生成唯一变量。

#### `getSymbolType()`　[Symbol.java 第 24 行](../code/src/semantic/symbolTable/symbol/Symbol.java#L24)

`public SymbolType getSymbolType()`

**类型检查与 IR 分派**　返回精确的 SymbolType，包含常量、静态、数组和函数信息。

`variableType(s.getSymbolType())` 转换成表达式层的类型。

#### `getSymbolLevel()`　[Symbol.java 第 28 行](../code/src/semantic/symbolTable/symbol/Symbol.java#L28)

`public int getSymbolLevel()`

**查询接口，当前主流程未直接使用**　取声明时的嵌套深度 symbolLevel。

兄弟块中两个变量可能都为 3，不能拿该值当唯一编号。

#### `getScopeLevel()`　[Symbol.java 第 32 行](../code/src/semantic/symbolTable/symbol/Symbol.java#L32)

`public int getScopeLevel()`

**addSymbol、变量打印和后端对象标签**　取构造时的 scopeLevel，即 SemanticAnalyse 的 scopeId。

`x@3` 来自变量名 x 和编号 3，数字不是栈偏移。

#### `setIsBuiltin()`　[Symbol.java 第 34 行](../code/src/semantic/symbolTable/symbol/Symbol.java#L34)

`public void setIsBuiltin(boolean isBuiltin)`

**initBuiltinFunctions**　把传入的布尔值写入内置标记。

`symbol.setIsBuiltin(true);` 使库函数跳过符号表打印，并触发专门的 I/O 翻译。

#### `getIsBuiltin()`　[Symbol.java 第 38 行](../code/src/semantic/symbolTable/symbol/Symbol.java#L38)

`public boolean getIsBuiltin()`

**printSymbolTable、generateCall**　读内置标记，默认 false。

内置 put_int 为 true，用户定义 inc 为 false。

**文件**　`code/src/semantic/symbolTable/symbol/FuncSymbol.java`，继承 Symbol。

#### `FuncSymbol()`　[FuncSymbol.java 第 11 行](../code/src/semantic/symbolTable/symbol/FuncSymbol.java#L11)

```java
public FuncSymbol(String symbolName,
    SymbolType symbolType,
    int symbolLevel,
    int scopeLevel,
    List<SymbolType> list,
    SemanticAnalyse.ExprType returnType)
```

**initBuiltinFunctions、extractFuncDef、extractMainFuncDef**　调用父类保存基本信息，保存形参类型列表。当前构造器接收 returnType 参数却没有写入同名字段。返回类型实际由 IntFunc、CharFunc、VoidFunc 推出。

例如 inc 的 symbolType 为 IntFunc，list 为 [IntArray, Int]。不能依赖未赋值的 returnType 字段。

#### `getList()`　[FuncSymbol.java 第 16 行](../code/src/semantic/symbolTable/symbol/FuncSymbol.java#L16)

`public List<SymbolType> getList()`

**checkFuncCall**　返回按声明顺序保存的形参 SymbolType 列表，非实参值列表。

先比较 `func.getList().size()`，再用 variableType 对齐各实参。不要修改返回的内部列表。

### 7.2　整个符号表与单层符号表

**文件**　`code/src/semantic/symbolTable/symbol/SymbolTable.java`。外层映射的键是作用域编号，内层映射的键是名字。

#### `SymbolTable()`　[SymbolTable.java 第 14 行](../code/src/semantic/symbolTable/symbol/SymbolTable.java#L14)

`public SymbolTable()`

**SemanticAnalyse 字段初始化**　建立空的编号 0 单层表。全局实际从 scopeId 1 开始，内置函数插入时按需创建表 1。

每个 SemanticAnalyse 有独立 SymbolTable；不同编译任务不共享定义。

#### `addSymbol()`　[SymbolTable.java 第 18 行](../code/src/semantic/symbolTable/symbol/SymbolTable.java#L18)

`public boolean addSymbol(Symbol symbol)`

**declare 与内置注册**　按 symbol.getScopeLevel() 找表，缺失则创建。底层用 putIfAbsent，首次插入 true，同名已存在 false，保留原值。

`if (!table.addSymbol(sym))` 时上层决定是否报 b。不会搜索其他表，因此允许遮蔽。

#### `findInScope()`　[SymbolTable.java 第 29 行](../code/src/semantic/symbolTable/symbol/SymbolTable.java#L29)

`public Symbol findInScope(String symbolName, int scopeLevel)`

**findSymbol**　只在指定编号查一个名字，表不存在或查无名字都返回 null。

`table.findInScope("x",3)` 不自动回到 2 或 1；父链由 SemanticAnalyse 负责。

#### `printSymbolTable()`　[SymbolTable.java 第 37 行](../code/src/semantic/symbolTable/symbol/SymbolTable.java#L37)

`public void printSymbolTable(BufferedWriter fwOut) throws IOException`

**Compiler.main 通过 getSymbolTable 调用**　按编号升序、单层插入顺序向 BufferedWriter 写作用域、名称、类型。排除内置函数与 main，可抛 IOException。

`table.printSymbolTable(writer);` 写到传入流，关闭和刷新由调用者负责。

#### `getSymbolTables()`　[SymbolTable.java 第 10 行](../code/src/semantic/symbolTable/symbol/SymbolTable.java#L10)

`public HashMap<Integer, StackSymbolTable> getSymbolTables()`

**表检查接口，主流程未调用**　返回作用域编号到单层表的原始 HashMap。

调试时用 `table.getSymbolTables().keySet()` 看已创建编号。可能有空表 0，编号顺序不保证。

**文件**　`code/src/semantic/symbolTable/symbol/StackSymbolTable.java`。实例代表单层。真正维护父子关系的是 SemanticAnalyse 里的 scopeStack。

#### `getSymbolStack()`　[StackSymbolTable.java 第 12 行](../code/src/semantic/symbolTable/symbol/StackSymbolTable.java#L12)

`public Map<String, Symbol> getSymbolStack()`

**SymbolTable 的插入和查找**　返回本作用域内部 Map，初始为 LinkedHashMap。

`layer.getSymbolStack().get("x")` 查一层。直接 put 会改变真实表。

#### `getSymbols()`　[StackSymbolTable.java 第 16 行](../code/src/semantic/symbolTable/symbol/StackSymbolTable.java#L16)

`public Collection<Symbol> getSymbols()`

**printSymbolTable**　返回 Map.values() 视图，默认按插入顺序迭代。

`for (Symbol s : layer.getSymbols())` 可顺序打印。视图会随底层表变化。

#### `setSymbolStack()`　[StackSymbolTable.java 第 20 行](../code/src/semantic/symbolTable/symbol/StackSymbolTable.java#L20)

`public void setSymbolStack(Map<String, Symbol> symbolStack)`

**备用接口，主流程未调用**　用传入的 Map 整体替换本层映射。

传普通 HashMap 会失去原先稳定的插入顺序；一般无需使用。

#### `addSymbol()`　[StackSymbolTable.java 第 24 行](../code/src/semantic/symbolTable/symbol/StackSymbolTable.java#L24)

`public void addSymbol(Symbol symbol)`

**单层备用写入口**　按名字直接 put，同名时会覆盖旧值，返回 void。

实际声明入口应走 SymbolTable.addSymbol，那里才能判重。这里同名方法行为不同。

#### `isHaveSymbol()`　[StackSymbolTable.java 第 29 行](../code/src/semantic/symbolTable/symbol/StackSymbolTable.java#L29)

`public boolean isHaveSymbol(Symbol symbol)`

**单层备用查询**　用传入 Symbol 的名字在本层取值，非空则 true。

同名不同对象也可能返回 true。它不会检查祖先层或比较类型。

### 7.3　类型字典和错误记录

`code/src/semantic/symbolTable/symbol/SymbolType.java` 仅声明枚举，无手写方法。原有 15 个枚举分为 6 个 int 相关、6 个 char 相关和 3 个函数类型。每种基本类型都有普通、Const、Static 以及相应的 Array 形式。字典位于同目录的 `SymbolTypeMap.java`。

#### `getSymbolTypeMap()`　[SymbolTypeMap.java 第 24 行](../code/src/semantic/symbolTable/symbol/SymbolTypeMap.java#L24)

`public static Map<String, SymbolType> getSymbolTypeMap()`

**getType、getFuncType**　返回用 Map.ofEntries 创建的类型字典，键是 Int、StaticCharArray、IntFunc 等字符串。

`SymbolTypeMap.getSymbolTypeMap().get("ConstInt")` 得 ConstInt。字典不可直接修改，拼错键返回 null。

`code/src/semantic/ErrorController.java` 与 `code/src/semantic/ErrorToken.java`。

#### `ErrorController()`　[ErrorController.java 第 15 行](../code/src/semantic/ErrorController.java#L15)

`public ErrorController()`

**SemanticAnalyse 初始化字段**　构造空的语义错误记录器，初始内容为空字符串。

每个分析器单独持有，正常用 `report(token,code)` 间接写入。

#### `ErrorController()`　[ErrorController.java 第 17 行](../code/src/semantic/ErrorController.java#L17)

`public ErrorController(String errorContent)`

**备用构造器**　用传入字符串设置初始错误内容，不自行补换行。

`new ErrorController("3 c\n")` 会保留这段原文，当前主流程未选此重载。

#### `addError()`　[ErrorController.java 第 21 行](../code/src/semantic/ErrorController.java#L21)

`public void addError(String s)`

**report**　将字符串原样拼到 errorContent 尾部，无排序、去重或格式校验。

`addError("5 e\n")` 表示第 5 行类型错误；行尾换行由上层提供。

#### `getErrorContent()`　[ErrorController.java 第 25 行](../code/src/semantic/ErrorController.java#L25)

`public String getErrorContent()`

**SemanticAnalyse.getErrorContent**　返回当前累计字符串，不清空。

连续读取两次内容相同，最终排序由 Compiler.main 完成。
#### `ErrorToken()`　[ErrorToken.java 第 8 行](../code/src/semantic/ErrorToken.java#L8)

`public ErrorToken(String errorType, int line)`

**备用数据结构，当前主流程没有构造它**　保存错误码 errorType 和行号 line。文件中没有显式 getter。

`new ErrorToken("h",4)` 只构造对象，不会自动写入 error.txt。ErrorController 中的列表目前也没有用来输出错误。

## 8　中间代码生成（一）模块、入口和基本工具

**主文件**　`code/src/IRGenerator/IRExprGenerator.java`。第 8–11 章覆盖其 41 个显式方法和构造器。编译一个模块需要两部分信息：做什么操作，以及变量、函数、字符串怎样存放。只复制四元式会丢掉后一部分。

### 8.1　IrModule.java 到底存了什么

| 字段 | 键和值 | 谁写入 |
|---|---|---|
| objects | Symbol → ObjectInfo | generateVarDef、generateFunction |
| functions | 名字 → FunctionInfo | generateFunction |
| strings | str_N → 解码后的文本 | printLiteral |
| instructions | List<Quad> | add，emit 等最终也会走 add |

`ObjectInfo` 的七个 record 访问器如下。`symbol()` 取原声明；`length()` 取元素个数，标量一般为 1；`array()` 区分数组与标量；`bytes()` 为 true 表示字符元素；`global()` 对全局和静态局部为 true；`parameter()` 标识形参；`initial()` 是可用于初始化的数据列表。普通局部运行时初值可以只存在于 STORE 指令中，initial 为空并不能证明变量没初始化。

`FunctionInfo` 的 `name()`、`parameters()`、`returnsChar()`、`returnsVoid()` 依次返回函数名、形参 Symbol 列表、返回字符标记、返回 void 标记。最后两个都是 false 时按 int 处理。

#### `size()`　[IrModule.java 第 22 行](../code/src/IRGenerator/IrModule.java#L22)

`public int size()`

**ObjectInfo 的实例方法，生成和后端都使用**　数组形参固定占一个 4 字节地址；其余按 length 乘元素宽度计算，字符 1、整数 4，采用 Math.multiplyExact 检查乘法溢出。

`info.size()` 对 int[3] 返回 12，对 char[3] 返回 3，对 char[] 形参返回 4。ZERO 的长度按这个字节数填写。

### 8.2　构造器与入口

#### `IRExprGenerator()`　[IRExprGenerator.java 第 44 行](../code/src/IRGenerator/IRExprGenerator.java#L44)

`public IRExprGenerator(SemanticAnalyse semantic)`

**Compiler.main 在前端无错误后**　保存语义分析器引用。module 和指令列表已由字段初始化，构造本身不遍历 AST。

`new IRExprGenerator(semantic)` 必须拿到分析同一棵 root 的对象，稍后还要调 generate。

#### `IRExprGenerator()`　[IRExprGenerator.java 第 45 行](../code/src/IRGenerator/IRExprGenerator.java#L45)

`public IRExprGenerator()`

**备用无参构造器**　委托给 this(null)，没有语义绑定。顶层 generate 会拒绝它；需要变量、函数的 binding 也会抛异常。

可用于只依赖立即数的局部实验，例如给仅含数字的 Number 节点调用 generateExpr。正式编译走带参构造器。

#### `generate()`　[IRExprGenerator.java 第 81 行](../code/src/IRGenerator/IRExprGenerator.java#L81)

`public void generate(AstNode root)`

**Compiler.main 的 IR 入口**　要求有 semantic 且语义错误串为空。清空 instructions、objects、functions、strings，重置临时量和标签编号。先按全局声明处理，遇到函数后把 globalDeclaration 置 false。

`g.generate(root);` 依赖 CompUnit 的声明先于函数规则。它不会替你补跑 start，也不知道 Lexer 和 Parser 的错误。

#### `getModule()`　[IRExprGenerator.java 第 46 行](../code/src/IRGenerator/IRExprGenerator.java#L46)

`public IrModule getModule()`

**Compiler.main 传给 Optimizer 和 MipsGenerator**　返回持有对象、函数、字符串、四元式的原始 IrModule 引用。修改它会影响当前生成器。

`var after = new Optimizer().optimize(g.getModule());` 优化结果使用返回的列表，不能假定 getModule().instructions 已切换为优化版。

#### `getInstructions()`　[IRExprGenerator.java 第 47 行](../code/src/IRGenerator/IRExprGenerator.java#L47)

`public List<Quad> getInstructions()`

**Compiler.main 在优化前取快照**　List.copyOf(instructions) 取得不可修改的浅快照，后续新增指令不改变这份列表。不会对每个 Symbol 做深复制。

`var before = g.getInstructions();` 传给 listing 或 printIr。不要对 before 直接 add。

### 8.3　指令生成与标签

先读原实现。`add` 直接写入列表，`emit` 替调用者申请一个新结果位置并返回它。

```java
private String newLabel() { return "L_" + nextLabelId++; }
private void add(Operator op, Value a, Value b, Value result) {
    instructions.add(new Quad(op, a, b, result));
}
private Temporary emit(Operator op, Value a, Value b) {
    Temporary result = new Temporary(nextTempId++);
    add(op, a, b, result);
    return result;
}
private void emitLabel(String name) { add(Operator.LABEL, null, null, new Label(name)); }
private void emitJump(String name) { add(Operator.JUMP, null, null, new Label(name)); }
private void emitBranchNonzero(Value v, String name) { add(Operator.BRNZ, v, null, new Label(name)); }
```

#### `add()`　[IRExprGenerator.java 第 49 行](../code/src/IRGenerator/IRExprGenerator.java#L49)

`private void add(Operator op, Value a, Value b, Value result)`

**各类指令生成辅助方法**　把 new Quad(op,a,b,result) 追加到 module.instructions。原样接收空位置，不替你校验类型，也不分配临时量。

`add(Operator.STORE,v,addr,null);`。输入、调用、跳转和存储的参数位置不同，按第 3 章查。

#### `emit()`　[IRExprGenerator.java 第 52 行](../code/src/IRGenerator/IRExprGenerator.java#L52)

`private Temporary emit(Operator op, Value a, Value b)`

**生成值或地址的表达式、调用和地址计算**　用 nextTempId++ 创建 Temporary，通过 add 放入 result，再将同一个对象返回。语句会改变指令列表和计数器。

`Value sum=emit(Operator.ADD,x,new Immediate(1));` 下一条直接引用 sum。不要为获得同一值再发一次输入或函数调用。

#### `newLabel()`　[IRExprGenerator.java 第 48 行](../code/src/IRGenerator/IRExprGenerator.java#L48)

`private String newLabel()`

**if、while、switch 和短路表达式**　按 nextLabelId 生成 L_0、L_1 等名字并自增。不向列表写指令；同一模块不同函数共用计数器。

`String end = newLabel();` 分支可先引用这个名字，到实际位置再 emitLabel(end)。

#### `emitLabel()`　[IRExprGenerator.java 第 57 行](../code/src/IRGenerator/IRExprGenerator.java#L57)

`private void emitLabel(String name)`

**控制流生成**　把字符串包装为 Label，将 LABEL 写到 result 位置。

`emitLabel(body);` 定义入口，只有 newLabel 没有这一步会导致跳转目标缺失。

#### `emitJump()`　[IRExprGenerator.java 第 58 行](../code/src/IRGenerator/IRExprGenerator.java#L58)

`private void emitJump(String name)`

**条件失败、跳出、回边等**　把 JUMP 加到当前位置，目标 Label 在 result。接下来的顺序指令只有另有入口时才可能执行。

`emitJump(end);` 常放在 if 真分支末尾，防止顺序进入 else。

#### `emitBranchNonzero()`　[IRExprGenerator.java 第 59 行](../code/src/IRGenerator/IRExprGenerator.java#L59)

`private void emitBranchNonzero(Value v, String name)`

**generateCond 和 generateSwitch**　将条件值 v 放入 left，名字包装成 Label 放入 result。值非零时跳转，零时继续执行。

`emitBranchNonzero(eq, hit);` 用于 case 相等跳转。需要明确的假出口时随后 emitJump(no)。

### 8.4　在树上找节点和查符号

#### `named()`　[IRExprGenerator.java 第 62 行](../code/src/IRGenerator/IRExprGenerator.java#L62)

`private static List<AstNode> named(AstNode node, String name)`

**child、函数、if、switch、调用、printf**　筛选直接孩子里名称等于 name 的全部节点，保持原顺序，返回 Stream.toList() 产生的列表。无匹配为空，不会下钻。

`named(stmt,"<Stmt>")` 对 if 得到 then 和可选 else。不要用它寻找嵌套块里的全部语句。

#### `child()`　[IRExprGenerator.java 第 66 行](../code/src/IRGenerator/IRExprGenerator.java#L66)

`private static AstNode child(AstNode node, String name)`

**需要一个特定直接孩子的各生成方法**　调用 named，返回第一个匹配；没有则 null。

`child(lv,"<Exp>")` 检测是否带下标。需要多个实参时应用 named，否则只会处理第一个。

#### `binding()`　[IRExprGenerator.java 第 75 行](../code/src/IRGenerator/IRExprGenerator.java#L75)

`private Symbol binding(AstNode node)`

**生成声明、函数、左值、调用、常量引用**　先检查 semantic 非空，再把原始节点转给 semantic.getBinding。无分析器或无绑定都会抛异常。

`Symbol x=binding(lv);` 不需要再拿名字查询当前作用域。若异常，回到 analyseLVal、checkFuncCall 或对应定义处理。

#### `isArray()`　[IRExprGenerator.java 第 71 行](../code/src/IRGenerator/IRExprGenerator.java#L71)

`private static boolean isArray(Symbol symbol)`

**函数形参、对象布局及左值**　用 SymbolType 的枚举名是否以 Array 结尾判断，覆盖普通、静态、常量数组。

`isArray(binding(lv))` 对 a 和 a[i] 都可能为真；两者再用是否有下标区分。

#### `isChar()`　[IRExprGenerator.java 第 72 行](../code/src/IRGenerator/IRExprGenerator.java#L72)

`private static boolean isChar(Symbol symbol)`

**选择字节宽度、返回值截断和 charExpr**　检查 SymbolType 名称是否包含 Char，因此 Char、StaticCharArray、CharFunc 等均返回 true。

`isChar(sym) ? Operator.LOAD8 : Operator.LOAD` 选择读取宽度。若要分辨字符数组和字符变量还要看 isArray。

## 9　中间代码生成（二）声明、赋值、表达式

**文件**　`code/src/IRGenerator/IRExprGenerator.java`。先看对象在什么时候登记，再看每个使用点如何找到该对象。

### 9.1　函数和存储布局

#### `generateFunction()`　[IRExprGenerator.java 第 99 行](../code/src/IRGenerator/IRExprGenerator.java#L99)

`private void generateFunction(AstNode node)`

**generate 对普通函数和 main 调用**　取得绑定的函数和形参，登记形参对象，创建 FunctionInfo 并设置 currentFunction。发 FUNC、按下标发 PARAM、生成函数体、追加兜底 RET 与 END，最后清空 currentFunction。

`int inc(int a[],int i)` 产生两个 PARAM。非 void 的兜底 RET 带 0，void 留空。该兜底不替代前端的 g 检查。

#### `generateDeclaration()`　[IRExprGenerator.java 第 127 行](../code/src/IRGenerator/IRExprGenerator.java#L127)

`private void generateDeclaration(AstNode node)`

**generate 或 generateBlock 遇到声明**　扫描直接孩子，只把 VarDef 和 ConstDef 送给 generateVarDef，跳过基础类型、逗号等终结符。

`int a=1,b=2;` 顺序生成两份对象。传入一个 VarDef 时应直接调用 generateVarDef。

#### `generateVarDef()`　[IRExprGenerator.java 第 135 行](../code/src/IRGenerator/IRExprGenerator.java#L135)

`public void generateVarDef(AstNode node)`

**generateDeclaration**　用 binding 取 Symbol，evalConst 算长度。字符串解码后按容量截取，全局、静态、常量初值在编译期算，按长度补零，字符取低八位。先登记 ObjectInfo；全局和静态到此结束。局部发 ALLOC，有初值再 ADDR，数组先整段 ZERO，之后逐项 STORE 或 STORE8。

`int a[3]={get_int(),4};` 先清 12 字节，再按顺序写两个元素。局部无初值只分配。长度非正或表达式初值过多会抛异常。字符串按容量截断，与初值列表超长的处理不同。

#### `generateBlock()`　[IRExprGenerator.java 第 191 行](../code/src/IRGenerator/IRExprGenerator.java#L191)

`public void generateBlock(AstNode block)`

**generateFunction 及块语句**　依次处理 Block 的直接孩子，跳过终结符。Stmt 走 generateStmt，其余按声明交给 generateDeclaration。这里不重新建符号表。

进入嵌套块时靠已绑定 Symbol 区分同名变量。若 Parser 新增 BlockItem 包装层，这里也要适配。

| 例子 | ObjectInfo 中的关键信息 | 生成的主要指令 |
|---|---|---|
| 全局 `int x;` | global=true，initial=[0] | 初值放全局数据中，不发局部 ALLOC |
| 静态局部 `static int n=4;` | global=true，名字仍是局部作用域 | 只登记一次，函数每次调用不重新写 4 |
| 局部 `int x;` | global=false，initial=[] | ALLOC，未强制清零 |
| 局部 `int a[3]={1,2};` | length=3，bytes=false | ALLOC、ADDR、ZERO 12、两次显式写入 |
| 局部 `char s[3]="AB";` | bytes=true，initial=[65,66,0] | ZERO 3，依次 STORE8 |
| 形参 `int a[]` | array=true，parameter=true | PARAM 接收地址。length 字段为占位值，不能从中推断实参长度 |

### 9.2　地址、读取、写回

#### `generateAssignment()`　[IRExprGenerator.java 第 260 行](../code/src/IRGenerator/IRExprGenerator.java#L260)

`public void generateAssignment(AstNode stmt)`

**generateStmt 的首孩子为 LVal**　取 children[0]，调用 generateVariableAddress；再算 children[2] 的右侧值，按左值符号的宽度发 STORE8 或 STORE。返回 void。

`a[f()]=g();` 在此实现中先生成 f 的调用并算地址，再生成 g。新语句缺右侧 Exp 时不要机械调用该方法。

#### `generateVariableAddress()`　[IRExprGenerator.java 第 267 行](../code/src/IRGenerator/IRExprGenerator.java#L267)

`private Value generateVariableAddress(AstNode node)`

**generateAssignment 及 generateExpr 的 LVal 分支**　先 ADDR 取对象首地址。有直接 Exp 下标则算一次下标，char 用 INDEX1、int 用 INDEX4，返回地址 Temporary。没有下标就返回基址。

`Value addr=generateVariableAddress(lv);` 只定位不读取。相同地址用于读改写时，后续 LOAD 和 STORE 都用 addr。

**可直接迁移到复合赋值的写法**　以下是生成器内部的示意片段，lv 和 rhs 分别是左值节点与右侧 Exp，假定前端已检查可写性及类型。单独新增语法时，不能只贴这段就期待 Parser 自动识别。

```java
Value addr = generateVariableAddress(lv);
boolean ch = isChar(binding(lv));
Value old = emit(ch ? Operator.LOAD8 : Operator.LOAD, addr, null);
Value right = generateExpr(rhs);
Value value = emit(Operator.ADD, old, right);
if (ch) value = truncate(value);
add(ch ? Operator.STORE8 : Operator.STORE, value, addr, null);
```

把右侧换成 `new Immediate(1)` 就得到自增的核心。表达式形式的 `i++` 还要把 old 交给上层，`++i` 返回 value。普通赋值不需要读取旧值。

### 9.3　生成运行时表达式

#### `generateExpr()`　[IRExprGenerator.java 第 276 行](../code/src/IRGenerator/IRExprGenerator.java#L276)

`public Value generateExpr(AstNode node)`

**初始化、赋值、条件叶子、实参、return、输出等**　按树形生成操作数。Number 得 Immediate；数组名无下标得地址；标量或元素发 LOAD；一元、强转、调用各有分支。二元先算左、右，再 binaryOperator、emit、按需截断。void 调用返回 null。

`Value rhs=generateExpr(exp);` 要求该表达式能产生值。虽然有 Cond 包装的透传分支，完整 LAndExp/LOrExp 应交 generateCond，否则会落入未知表达式。

#### `binaryOperator()`　[IRExprGenerator.java 第 447 行](../code/src/IRGenerator/IRExprGenerator.java#L447)

`private static Operator binaryOperator(TokenType type)`

**generateExpr 与 evalConst 的二元分支**　将 PLUS、MINU、MULT、DIV、MOD、EQL、NEQ、LSS、LEQ、GRE、GEQ 映射为相应 Operator。未知 Token 抛 IllegalArgumentException。

`binaryOperator(TokenType.MULT)` 得 MUL。能拆成多条指令的新运算先在两个入口特判。逻辑与或走控制流。

#### `charExpr()`　[IRExprGenerator.java 第 385 行](../code/src/IRGenerator/IRExprGenerator.java#L385)

`private boolean charExpr(AstNode node)`

**generateExpr 和 evalConst 决定是否截断**　根据节点推断结果是否按字符运算。字符字面量、左值符号、函数返回、强转目标都有对应判断；NOT 以及实际比较或逻辑运算返回非字符。一般算术沿左孩子判断。

依赖前端已保证两侧同类型。它不代替完整类型检查，新增结果类型不同于左侧的运算要显式分支。

#### `truncate()`　[IRExprGenerator.java 第 313 行](../code/src/IRGenerator/IRExprGenerator.java#L313)

`private Value truncate(Value value)`

**字符运算、转换、字符返回和调用**　若输入是 Immediate，直接构造低八位立即数；否则发 TRUNC8。值域变为 0 到 255，不修改原值。

`truncate(new Immediate(-1))` 得 255。字符结果继续参加下一个运算时应在这一层就截断。

| 表达式或节点 | 对应动作 | 生成物 |
|---|---|---|
| 42 | number → new Immediate | 只有操作数，可能没有新指令 |
| a[i] | ADDR → 算 i → INDEX → LOAD | 元素值 |
| a，且 a 是数组 | ADDR | 地址 |
| `-x` | SUB(0,x) | 新值，字符再截断 |
| `!x` | EQ(x,0) | 整数 0 或 1 |
| `(char)x` | 求操作数后 truncate | 立即数截断或 TRUNC8 |
| `(int)c` | 复用已零扩展的字符值 | 通常无需额外转换指令 |
| `x + y * z` | 先沿树求 x 和 y*z，再 ADD | 最后一次 emit 的返回值 |
| `put_int(x)` | PRINT_INT | Java 返回 null，无可用表达式结果 |

### 9.4　编译期求值和字面量

#### `number()`　[IRExprGenerator.java 第 405 行](../code/src/IRGenerator/IRExprGenerator.java#L405)

`private static int number(AstNode node)`

**generateExpr 与 evalConst 的 Number 分支**　INTCON 先以 Long.parseLong 解析再转 int；字符用 decodeLiteral 后取第一个字符的编码。

`'A'` 得 65。`-3` 通常是 UnaryOp 负号加 Number 3，负号不在 number 内部处理。

#### `decodeLiteral()`　[IRExprGenerator.java 第 458 行](../code/src/IRGenerator/IRExprGenerator.java#L458)

`public static String decodeLiteral(String source)`

**字符串初始化、字符字面量和 printf**　接收带首尾引号的词素，逐字符跳过外层引号并翻译换行、制表、回车、零、反斜线、单引号、双引号。未知转义抛异常。

`decodeLiteral(token.getLexeme())` 得实际字符序列，不会自动追加终止零。传入已经去掉引号的正文会损失首尾字符。

#### `evalConst()`　[IRExprGenerator.java 第 412 行](../code/src/IRGenerator/IRExprGenerator.java#L412)

`private int evalConst(AstNode node)`

**数组长度、全局与静态初值、常量初值、case 标签**　递归返回 Java int，不追加指令。Number 直接取值；LVal 按绑定查 module.objects 的 initial，可递归算数组下标。括号、正负非、显式转换和五种算术各有处理；最后按字符规则截断。

`const int n=1+2;` 得 3。无初值数据时可能抛“非常量引用”。它依赖合法常量输入，不是完整常量合法性检查器；不可让运行时调用进入这里。

| 源程序 | 该找哪个方法 | 关键区别 |
|---|---|---|
| `const int n=2+3;` | evalConst | Java 直接得到 5，写入初始化数据 |
| `int a[n];` | evalConst | 必须在布局前知道长度 |
| 函数体内 `int x=2+3;` | generateExpr | 初始 IR 可含 ADD，后续 Optimizer.fold 才可能得到 5 |
| `int x=get_int()+3;` | generateExpr | 输入时才能知道值；不能用 Java 把 Value 相加 |

## 10　中间代码生成（三）控制流、调用、输入输出

**文件**　`code/src/IRGenerator/IRExprGenerator.java`。当方法返回 void 时，看它向 instructions 追加的顺序和标签，不要只看 Java 返回语句。

### 10.1　语句与短路

#### `generateStmt()`　[IRExprGenerator.java 第 199 行](../code/src/IRGenerator/IRExprGenerator.java#L199)

`public void generateStmt(AstNode stmt)`

**generateBlock、if/while 子语句和 switch 分支**　先看首孩子名称，LVal 赋值、Block 递归、Exp 求值后丢弃结果。再按首 Token 分派空语句、return、if、while、break、continue、switch、printf。未知语句抛异常。

`get_int();` 虽然丢弃值，输入仍然发生。新增关键字语句在 switch 增加分支；若树以 LVal 开头，要在原早返回处区分。

#### `generateCond()`　[IRExprGenerator.java 第 370 行](../code/src/IRGenerator/IRExprGenerator.java#L370)

`public void generateCond(AstNode node, String yes, String no)`

**if、while 与短路递归**　输入条件子树与两个标签名，没有 Value 返回。剥掉 Cond 和单孩子逻辑包装。与运算左真继续、左假去 no；或运算左真去 yes、左假继续。底层发 BRNZ 和 JUMP。

`generateCond(test,body,end);` 调用者还要在适当位置定义 body、end 两个标签。复合条件不能先把两边都 generateExpr。

#### `generateSwitch()`　[IRExprGenerator.java 第 239 行](../code/src/IRGenerator/IRExprGenerator.java#L239)

`private void generateSwitch(AstNode stmt)`

**generateStmt 处理 SWITCHTK**　选择表达式仅求值一次。每个 CaseStmt 分配标签，逐项比较 EQ 并 BRNZ；没有 Number 的标签作 default，否则未命中去 end。按源码顺序生成分支体，只把 end 压入 breakTargets。

空 case 能贯穿至下一项。switch 内 continue 沿用外层循环的目的地。新多值标签要让多个比较跳向同一标签。

`generateCond` 的原始实现是读懂控制流最短的一条路径。

```java
public void generateCond(AstNode node, String yes, String no) {
    List<AstNode> nodes = node.getChildren();
    String name = node.getName();
    if ("<Cond>".equals(name)) { generateCond(nodes.get(0), yes, no); return; }
    if ("<LOrExp>".equals(name) || "<LAndExp>".equals(name)) {
        if (nodes.size() == 1) { generateCond(nodes.get(0), yes, no); return; }
        String next = newLabel();
        if ("<LAndExp>".equals(name)) generateCond(nodes.get(0), next, no);
        else generateCond(nodes.get(0), yes, next);
        emitLabel(next); generateCond(nodes.get(2), yes, no); return;
    }
    emitBranchNonzero(generateExpr(node), yes);
    emitJump(no);
}
```

| 子树 | 左边为真 | 左边为假 | 右边若执行 |
|---|---|---|---|
| A && B | 跳到 next 计算 B | 直接跳到 no | B 自己选择 yes 或 no |
| A 或 B | 直接跳到 yes | 跳到 next 计算 B | B 自己选择 yes 或 no |
| 单个关系表达式 | BRNZ 去 yes | 落到下一条 JUMP 去 no | 无右逻辑子树 |

`breakTargets`、`continueTargets` 存标签名，语义阶段的 `loopDepth`、`switchDepth` 存嵌套层数。前者解决“跳到哪”，后者解决“允不允许写”。进入 while 时压入 end、cond，退出时分别弹出。进入 switch 只压 end，不能把循环的 continue 目的地盖掉。

### 10.2　普通调用与内置调用

#### `generateCall()`　[IRExprGenerator.java 第 317 行](../code/src/IRGenerator/IRExprGenerator.java#L317)

`private Value generateCall(AstNode node)`

**generateExpr 的函数调用 UnaryExp**　按绑定取函数名，先从左到右求完全部实参。内置函数展开为 READ 或 PRINT，普通函数依次发 ARG 后发 CALL。void 不分配结果，char 返回后再 truncate。

`get_int()` 只发 READ_INT。`inc(v,1)` 的实参是数组首地址和立即数 1。未知内置名抛异常，注册和生成必须同步。

#### `generatePrintf()`　[IRExprGenerator.java 第 345 行](../code/src/IRGenerator/IRExprGenerator.java#L345)

`private void generatePrintf(AstNode stmt)`

**generateStmt 的 PRINTFTK 分支**　先对所有直接 Exp 求值，解码第 2 个孩子的格式串。遇到 %d、%c、%s 先输出累计普通文本，再消耗一个实参，最后输出尾文本。

`printf("a=%d!",x);` 按文本、整数、文本分三段发指令。含函数调用的参数在第一段文字打印前已求值。

#### `printLiteral()`　[IRExprGenerator.java 第 363 行](../code/src/IRGenerator/IRExprGenerator.java#L363)

`private void printLiteral(String text)`

**generatePrintf 遇到普通文本段**　空文本直接返回。否则以当前 strings.size() 生成 str_N 名称，写入字符串表，再用 Label 发 PRINT_STRING。

`printLiteral("OK");` 增加一个数据项和一条输出指令。相同文本重复出现时此方法不会主动合并。

下面两个程序片段都能输出整数，生成路径不同。

```text
put_int(x)         UnaryExp → generateCall → PRINT_INT
printf("%d", x)    Stmt     → generatePrintf → PRINT_INT
```

`get_string(buf,n)` 也是内置调用，实参必须先得到字符数组首地址和容量。`put_str`、`put_string` 两个名字都被注册，生成同一种 PRINT_STRING。普通函数才发普通 ARG 和 CALL。接收非 void 结果后，直接使用 CALL 的 result 临时量即可。

## 11　如何读输出文件

**文件**　`code/src/IRGenerator/IRExprGenerator.java` 的末尾。以下方法都只负责把已有内容变成字符串；实际写文件在 `code/src/Compiler.java`。

#### `listing()`　[IRExprGenerator.java 第 475 行](../code/src/IRGenerator/IRExprGenerator.java#L475)

`public String listing(List<Quad> code)`

**Compiler.main 生成 ir_before 与 ir_after**　遍历模块的全局对象和字符串，然后把传入的 List<Quad> 打印成易读三地址文本。显示参数声明、偏移、字节宽度、调用返回值等。一个 Quad 可能显示为多行。

`g.listing(after)` 查看优化版。出现“未知二元运算”时确认是否漏写 infix 或专属展示分支。

#### `declaration()`　[IRExprGenerator.java 第 531 行](../code/src/IRGenerator/IRExprGenerator.java#L531)

`private static String declaration(ObjectInfo info)`

**listing 打印全局对象或 ALLOC、PARAM**　按 parameter、array、常量、普通变量的先后顺序选择 para、arr、const、var，再拼字节类型、带作用域名称及数组长度。

`int v[2]` 可能显示为 `arr int v@3[2]`。数组形参显示空方括号，不能据此推断实参数组长度。

#### `infix()`　[IRExprGenerator.java 第 538 行](../code/src/IRGenerator/IRExprGenerator.java#L538)

`private static String infix(Operator op)`

**listing 中无特殊格式的二元指令**　把 Operator 映射为加减乘除余和六种关系符号，返回展示字符串。未覆盖的指令会抛异常。

`infix(Operator.GE)` 返回 `>=`。它负责展示，binaryOperator 负责解析 Token 到 IR，两者方向不同。

#### `printIr()`　[IRExprGenerator.java 第 546 行](../code/src/IRGenerator/IRExprGenerator.java#L546)

`public String printIr()`

**无参打印入口，Compiler 当前使用有参版**　直接调用 printIr(module.instructions)，返回当前生成器保存的原始列表对应的文本。

`g.printIr()` 适合检查刚生成的四元式。已有独立的 after 列表时改用有参版。

#### `printIr()`　[IRExprGenerator.java 第 547 行](../code/src/IRGenerator/IRExprGenerator.java#L547)

`public String printIr(List<Quad> code)`

**Compiler.main 写两份 quad 文件**　先输出对象和字符串摘要，再把传入的每条 Quad 按 operator、left、right、result 原样格式化，每条占一行。此方法返回 String，不写磁盘。

`g.printIr(before)` 和 `g.printIr(after)` 使用同一模块元数据。对象摘要开头的分号行不属于 Quad。

#### `format()`　[IRExprGenerator.java 第 561 行](../code/src/IRGenerator/IRExprGenerator.java#L561)

`private static String format(Value value)`

**listing、declaration、printIr**　把 null 写成下划线；立即数写十进制，临时量带 %t，标签原样，函数名加前置 @，变量名后接 @ 和作用域编号。

`format(new Temporary(7))` 得 %t7。若扩展 Value 实现类，要在最后转换为 Variable 之前新增处理。

第 1 章同一段程序的实际 `ir_before.txt`。可与原始 Quad 一行行对照。

```text
int @main()
arr int a@2[3]
var int x@2
%t0 = &x@2
%t1 = get_int()
*%t0 = %t1  # i32
%t2 = &a@2
%t3 = &%t2[1]  # int
%t4 = &x@2
%t5 = *%t4  # i32
%t6 = %t5 + 2
*%t3 = %t6  # i32
%t7 = &a@2
%t8 = &%t7[1]  # int
%t9 = *%t8  # i32
print_int(%t9)
ret 0
ret 0
end @main
```

| 文件 | 什么时候看 |
|---|---|
| error.txt | 先排除前端错误。任一阶段有错，本轮都不会进入 IR |
| parser.txt、symbol.txt | 确认语法结构和声明。前端有错时可能为空 |
| quad_before.txt、quad_after.txt | 完整的四个位置，适合查 ADDR、STORE、参数下标和优化变化 |
| ir_before.txt、ir_after.txt | 易读形式，适合手算表达式和画控制流图 |
| ir.txt | 指定 `--ir` 后，当前选中模式的原始四元式副本 |
| mips.txt | 当前选中模式的目标代码，下一次启动会删除旧目标 |

`--no-opt` 仍会运行优化器以生成前后对照文件。因此即便选择原始后端，优化器抛异常或展示方法漏掉一种新指令，也可能导致 mips.txt 未生成。

## 12　用实际输出复习，先猜再核对

以下六组与第 1 章合计七组，均用本项目当前源码在独立目录编译，分别使用 `--opt` 与 `--no-opt`。六组合法程序用课程版 MARS 执行，一组错误程序核对诊断。输出摘自优化前文件，避免内联或常量折叠隐藏关键步骤。

### 12.1　数组形参：为什么 ARG 传的是地址

```c
int inc(int a[], int i) {
    return a[i] + 1;
}
int main() {
    int v[2] = {4, 8};
    printf("%d", inc(v, 1));
    return 0;
}
```

实际输出 `9`。先看 inc 的签名，它的形参类型是 IntArray 和 Int。进入 inc 后 a 的类型仍是数组，a[i] 才是 int。调用端只传首地址，不复制整个数组。

```text
; object a@2 i32[1] local []
; object i@2 i32[1] local []
; object v@3 i32[2] local []
(FUNC, _, _, @inc)
(PARAM, 0, _, a@2)
(PARAM, 1, _, i@2)
(ADDR, a@2, _, %t0)
(ADDR, i@2, _, %t1)
(LOAD, %t1, _, %t2)
(INDEX4, %t0, %t2, %t3)
(LOAD, %t3, _, %t4)
(ADD, %t4, 1, %t5)
(RET, %t5, _, _)
(RET, 0, _, _)
(END, _, _, @inc)
(FUNC, _, _, @main)
(ALLOC, _, _, v@3)
(ADDR, v@3, _, %t6)
(ZERO, %t6, 8, _)
(STORE, 4, %t6, _)
(INDEX4, %t6, 1, %t7)
(STORE, 8, %t7, _)
(ADDR, v@3, _, %t8)
(ARG, %t8, 0, _)
(ARG, 1, 1, _)
(CALL, @inc, 2, %t9)
(PRINT_INT, %t9, _, _)
(RET, 0, _, _)
(RET, 0, _, _)
(END, _, _, @main)
```

从调用端倒着看，%t8 是 v 的首地址，第二个 ARG 中两个 1 分别表示实参值 1 和序号 1。CALL 的 2 是参数总数。进入 inc 后 PARAM 0 对应 a；ADDR 取传入的首地址，INDEX4 加上 i×4，LOAD 取 8，ADD 加 1，RET 返回 9。`a@2 i32[1]` 中 1 是形参布局的占位长度。

### 12.2　短路：输入 0 为什么不会除以零

```c
int main() {
    int x = get_int();
    if (x != 0 && 12 / x > 2) printf("Y");
    else printf("N");
    return 0;
}
```

```text
; object x@2 i32[1] local []
; string str_0 = Y
; string str_1 = N
(FUNC, _, _, @main)
(ALLOC, _, _, x@2)
(ADDR, x@2, _, %t0)
(READ_INT, _, _, %t1)
(STORE, %t1, %t0, _)
(ADDR, x@2, _, %t2)
(LOAD, %t2, _, %t3)
(NE, %t3, 0, %t4)
(BRNZ, %t4, _, L_3)
(JUMP, _, _, L_1)
(LABEL, _, _, L_3)
(ADDR, x@2, _, %t5)
(LOAD, %t5, _, %t6)
(DIV, 12, %t6, %t7)
(GT, %t7, 2, %t8)
(BRNZ, %t8, _, L_0)
(JUMP, _, _, L_1)
(LABEL, _, _, L_0)
(PRINT_STRING, str_0, _, _)
(JUMP, _, _, L_2)
(LABEL, _, _, L_1)
(PRINT_STRING, str_1, _, _)
(LABEL, _, _, L_2)
(RET, 0, _, _)
(RET, 0, _, _)
(END, _, _, @main)
```

输入 `0`，输出 `N`。走到 NE 时 %t4 为 0，BRNZ 不跳，下一条 JUMP 直接到 L_1。因此 L_3 里的 DIV 根本不会执行。分析器仍会检查右边名字和类型，只有运行阶段跳过右边的计算。改为逻辑或时，应把左侧为真直接送到真出口，左侧为假才进入右侧。

### 12.3　字符：为什么 255 加 1 变成 0

```c
const int N = 1 + 2;
int main() {
    char a[N] = "AB";
    char x = (char)255;
    x = x + (char)1;
    printf("%c %d", a[1], (int)x);
    return 0;
}
```

实际输出 `B 0`。下面改看同一程序的三地址展示，方便对照每个截断位置。

```text
const int N@1 = 3
string str_0 = " "

int @main()
arr char a@2[3]
%t0 = &a@2
memzero %t0, 3
*%t0 = 65  # u8
%t1 = &%t0[1]  # char
*%t1 = 66  # u8
%t2 = &%t0[2]  # char
*%t2 = 0  # u8
var char x@2
%t3 = &x@2
*%t3 = 255  # u8
%t4 = &x@2
%t5 = &x@2
%t6 = *%t5  # u8
%t7 = %t6 + 1
%t8 = %t7 & 255
*%t4 = %t8  # u8
%t9 = &a@2
%t10 = &%t9[1]  # char
%t11 = *%t10  # u8
%t12 = &x@2
%t13 = *%t12  # u8
print_char(%t11)
print_string(str_0)
print_int(%t13)
ret 0
ret 0
end @main
```

N 是全局常量，`evalConst` 已算出 3。a 先清零，再写 65、66、0。x 读出后在 %t7 得到 256，%t8 的 `& 255` 对应 TRUNC8，结果变成 0。强转 int 后打印时已有正确的非负值。若把 `(char)1` 换成 `1`，会在语义阶段遇到混合类型问题。

### 12.4　同名变量：为什么输出 83

```c
int main() {
    int x = 3;
    {
        int x = 8;
        printf("%d", x);
    }
    printf("%d", x);
    return 0;
}
```

实际符号表和四元式如下。

```text
2 x Int
3 x Int
```

```text
; object x@2 i32[1] local []
; object x@3 i32[1] local []
(FUNC, _, _, @main)
(ALLOC, _, _, x@2)
(ADDR, x@2, _, %t0)
(STORE, 3, %t0, _)
(ALLOC, _, _, x@3)
(ADDR, x@3, _, %t1)
(STORE, 8, %t1, _)
(ADDR, x@3, _, %t2)
(LOAD, %t2, _, %t3)
(PRINT_INT, %t3, _, _)
(ADDR, x@2, _, %t4)
(LOAD, %t4, _, %t5)
(PRINT_INT, %t5, _, _)
(RET, 0, _, _)
(RET, 0, _, _)
(END, _, _, @main)
```

内层 printf 里的 LVal 在语义分析时绑定到 x@3，离开块后另一个 LVal 绑定到 x@2。IR 取回原节点绑定，分别从这两个地址 LOAD，所以依次打印 8 和 3。

### 12.5　故意制造错误：为什么没有四元式

```c
int main() {
    const int n = 1;
    int a[3];
    n = 2;
    a['x'] = 1;
    printf("%c", 7);
    break;
    return 0;
}
```

实际 `error.txt` 如下。

```text
4 h
5 e
6 e
7 m
```

| 行 | 触发方法 | 如何判定 |
|---|---|---|
| 4 | checkAssignment | n 是 ConstInt，不能写，报 h |
| 5 | analyseLVal | 字符下标的类型是 CHAR，要求 INT，报 e |
| 6 | checkPrintf | %c 需要 CHAR，7 是 INT，报 e |
| 7 | analyseStmt | loopDepth 和 switchDepth 都是 0，报 m |

先看造成问题的那个节点。第 5 行左值已返回 ERROR，外层赋值应避免再补一个类型错误。前端收集完所有错误后退出，所以本轮没有目标代码。

### 12.6　switch 嵌套在 while 里，break 和 continue 各跳到哪

```c
int main() {
    int i = 0, s = 0;
    while (i < 4) {
        i = i + 1;
        switch (i) {
            case 1: continue;
            case 2: s = s + 10;
            case 3: break;
            default: s = s + 1;
        }
        s = s + i;
    }
    printf("%d", s);
    return 0;
}
```

```text
int @main()
var int i@2
%t0 = &i@2
*%t0 = 0  # i32
var int s@2
%t1 = &s@2
*%t1 = 0  # i32
L_0:
%t2 = &i@2
%t3 = *%t2  # i32
%t4 = %t3 < 4
if %t4 != 0 goto L_1
goto L_2
L_1:
%t5 = &i@2
%t6 = &i@2
%t7 = *%t6  # i32
%t8 = %t7 + 1
*%t5 = %t8  # i32
%t9 = &i@2
%t10 = *%t9  # i32
%t11 = %t10 == 1
if %t11 != 0 goto L_4
%t12 = %t10 == 2
if %t12 != 0 goto L_5
%t13 = %t10 == 3
if %t13 != 0 goto L_6
goto L_7
L_4:
goto L_0
L_5:
%t14 = &s@2
%t15 = &s@2
%t16 = *%t15  # i32
%t17 = %t16 + 10
*%t14 = %t17  # i32
L_6:
goto L_3
L_7:
%t18 = &s@2
%t19 = &s@2
%t20 = *%t19  # i32
%t21 = %t20 + 1
*%t18 = %t21  # i32
L_3:
%t22 = &s@2
%t23 = &s@2
%t24 = *%t23  # i32
%t25 = &i@2
%t26 = *%t25  # i32
%t27 = %t24 + %t26
*%t22 = %t27  # i32
goto L_0
L_2:
%t28 = &s@2
%t29 = *%t28  # i32
print_int(%t29)
ret 0
ret 0
end @main
```

| i | 匹配位置 | 跳转及累加 | 轮末 s |
|---|---|---|---|
| 1 | L_4 | continue 直接回 L_0，跳过循环体末尾 | 0 |
| 2 | L_5 | 先加 10，再贯穿到 L_6，break 去 L_3，再加 2 | 12 |
| 3 | L_6 | break 去 L_3，再加 3 | 15 |
| 4 | L_7 | default 加 1，落到 L_3 再加 4 | 20 |

最后在 L_0 判断 i < 4 为假，去 L_2 输出 `20`。若 switch 也压入一个 continue 目标，i 为 1 时的行为就会改变。

### 12.7　考场上拿到功能先找哪两个方法

| 需求 | 语义分析的入口 | IR 生成的入口 |
|---|---|---|
| 输入到一个可写左值 | analyseStmt、analyseExpr、isConstant | generateStmt、generateVariableAddress、READ_INT、STORE |
| 复合赋值或交换 | checkAssignment 或专用检查，逐个分析左值 | 同一地址只算一次，旧值先读再写 |
| 新的同级算术运算 | analyseArithmeticExpr | generateExpr、evalConst，必要时 binaryOperator |
| 新的一元运算 | analyseUnaryExpr、analyseUnaryOp | generateExpr、charExpr、evalConst |
| 条件、循环 | analyseStmt、嵌套深度、analyseConditionExpr | generateStmt、generateCond、两套跳转栈 |
| 函数形功能 | initBuiltinFunctions、checkFuncCall | generateCall；普通函数另看 generateFunction |
| 输出格式扩展 | checkPrintf | generatePrintf、printLiteral |

### 12.8　去年两道题，分别练习取地址和求值

以下按回顾文档的题意，沿用本项目的通用 AstNode。假定词法、语法已支持新记号，`cin` 的四个直接孩子依次为 `CINTK SHR <LVal> SEMICN`，箭头保留在 `<MulExp>` 的第 1 个孩子。`LEFTTORIGHTTK` 是下面统一使用的新增枚举名。代码片段供练习，当前源码尚未加入这些分支。

**第一题　`cin >> a[i];`**

先辨认语句的结构。普通赋值第 0 个孩子是左值，第 2 个是右侧表达式。这里第 0 个是 cin，第 2 个才是左值。即便 `a[i]` 内部有 `<Exp>`，它也只是下标。直接调用 `checkAssignment` 会因找不到语句的右侧表达式而提前返回，漏掉绑定。

在 `SemanticAnalyse.analyseStmt` 第 914 行的 `switch (type)` 中加入分支。下面只演示原题的整数输入，假定目标是 int 变量或 int 数组元素。漏分号的 i 仍由 Parser 报。

```java
case CINTK -> {
    AstNode dst = children.get(2);
    Token id = dst.getChildren().get(0).getToken();
    Symbol symbol = findSymbol(id.getLexeme());
    if (symbol != null && isConstant(symbol)) {
        report(id, "h");
    }
    analyseExpr(dst);
    return;
}
```

`findSymbol` 负责给当前检查找声明。`analyseExpr(dst)` 会进入 `analyseLVal`，它还会检查下标、处理未定义的 c 错误并写入绑定。此处的 return 避免再次遍历同一棵子树。如果题面另行要求拒绝整数组或 char，保存 `analyseExpr(dst)` 的返回值，排除 ERROR 后按题目规定检查类型和报错。仅做上面的 h 检查不会挡住整数组。

在 `IRExprGenerator.generateStmt` 第 199 行的 switch 中对应增加一支。下例沿用普通赋值的先算目标地址、再求输入值的顺序。若题面明确要求先读入，再计算下标，把生成 READ_INT 的语句移到求地址之前。下标本身也读输入时，两种顺序会产生不同结果。

```java
case CINTK -> {
    AstNode dst = child(stmt, "<LVal>");
    Value address = generateVariableAddress(dst);
    Value input = emit(Operator.READ_INT, null, null);
    add(Operator.STORE, input, address, null);
}
```

以 `cin >> a[1];` 为例，手推得到下面四条。若目标改为标量 x，第一条改取 x 的地址，同时省去 INDEX4。若新题规定读字符并写入 char，则使用 READ_CHAR 和 STORE8。

```text
(ADDR, a@2, _, %t0)
(INDEX4, %t0, 1, %t1)
(READ_INT, _, _, %t2)
(STORE, %t2, %t1, _)
```

自查时找最后一条 STORE 的第二个操作数。它必须来自 ADDR 或 INDEX4。若写了 `generateExpr(dst)`，它会多发 LOAD，传给 STORE 的就成了元素的旧值。

**第二题　`x = a -> b;`**

原题保证 `a <= b`，左右端点都求和。箭头与乘除模同级，`2 + 3 -> 5` 按 `2 + (3 -> 5)` 计算，结果为 14。语义阶段看 `analyseArithmeticExpr` 第 675 行，它已经递归检查两个操作数，对同类型的 int 或 char 返回该类型。若新题限定只能对 int 运算，可在排除 ERROR 后额外检查箭头的两个操作数。下面按两端均为 int 举例。

在 `IRExprGenerator.generateExpr` 第 276 行的方法中，找到含 `"<MulExp>"` 的多标签分支。保留单孩子直接返回和左右求值，替换原先调用 `emit(binaryOperator(...), left, right)` 的那一行，保留下方的 `yield charExpr(node) ? truncate(result) : result;`。

```java
TokenType op = nodes.get(1).getToken().getType();
Value result;
if (op == TokenType.LEFTTORIGHTTK) {
    Value d = emit(Operator.SUB, right, left);
    Value base = emit(Operator.MUL, d, left);
    Value tri = emit(Operator.TRIANGLE, d, null);
    Value partial = emit(Operator.ADD, base, tri);
    result = emit(Operator.ADD, partial, right);
} else {
    result = emit(binaryOperator(op), left, right);
}
```

第 3.2 节给出了每步数值。左、右端点各调用一次 `generateExpr` 即可。例如 `get_int() -> get_int()` 只应生成两条 READ_INT。这里继续使用已有 Operator，`binaryOperator` 只处理原有单指令运算，`listing` 和 MIPS 后端沿用已有实现。

若允许 `const int k = 2 -> 5;`，还需要改 `evalConst` 第 412 行中的 default 分支。在算出 int 型 a、b 之后、调用 `binaryOperator` 之前插入下段。break 跳出外层 switch，保留方法末尾统一的字符处理。这里直接求出数值，无须分配 Temporary。

```java
if (nodes.get(1).getToken().getType() == TokenType.LEFTTORIGHTTK) {
    long count = (long) b - a + 1;
    long ends = (long) a + b;
    result = (int) (count * ends / 2);
    break;
}
```

| 自测 | 预期 | 若出错，先检查 |
|---|---|---|
| `cin >> x;`，x 是常量 | h | analyseStmt 有无 isConstant |
| `cin >> a[1];`，再输出 a[1] | 与输入一致 | STORE 写入地址和数值的次序 |
| `5 -> 5` | 5 | 是否包含右端点 |
| `-2 -> 2` | 0 | 一元负号与求和范围 |
| `2 -> 5 * 2` | 28 | MulExp 是否保持同级左结合 |
| `const int k = 2 -> 5;` | k 为 14 | evalConst 是否绕过 binaryOperator |

以上两段是按题意推导的扩展。第 1 章和第 12.1 至 12.6 节的七个例子来自未改动的编译器，测试范围不包含这两个新增语法。

### 12.9　如何复现手册中的七个现有语法样例

**复现方法**　在独立练习目录保存 `testfile.txt`，以工程根目录为起点执行。下面示例使用 PowerShell，运行编译器前要切换到练习目录，避免覆盖原有编译输出。

```powershell
$src = (Resolve-Path .\code\src).Path
$work = Join-Path $env:TEMP ("sysy-" + [guid]::NewGuid())
New-Item -ItemType Directory -Path $work
javac -encoding UTF-8 -sourcepath $src -d $work "$src\Compiler.java"
Copy-Item .\code\testfile.txt "$work\testfile.txt"
Push-Location $work
java -cp . Compiler --no-opt
Get-Content error.txt
# 无错误时查看以下文件
Get-Content quad_before.txt
Get-Content quad_after.txt
Pop-Location
```

上例默认待测程序放在 `code/testfile.txt`，若另存为其他文件，请改 Copy-Item 的来源。每次 java 执行都使用当前目录；运行时输入交给 MARS。要对照模式请先另存 mips.txt，再执行另一种模式。阅读手册本身无须执行这些命令。

**覆盖口径**　统计 `code/src/semantic/` 和 `code/src/IRGenerator/` 下全部手写 Java 方法与构造器，重载分别计数。SemanticAnalyse 48 个，IRExprGenerator 41 个，其余类 26 个，共 115 个。枚举自动方法和 record 自动生成的成员未计入；常用访问器在第 2、8 章解释。40 种指令的字段约定由生成器、优化器和后端代码交叉核对，示例程序不覆盖每种优化触发条件。
