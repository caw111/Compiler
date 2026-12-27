# 2025 北航编译期末题，放到我的 Java 编译器里怎么改？

**第一题**　把 `cin >> a[i];` 编译成今年的 `a[i] = get_int();`。看下面六个文件，最后检查 `READ_INT` 和 `STORE`。

**第二题**　把 `2 -> 5` 编译成 `2 + 3 + 4 + 5`。先让 `mulExp()` 认识箭头，再分别处理运行时和编译期的求和。

两题来自 2025 年回忆稿，下面用当前 `code/src/` 的 Java 17 项目实现。行号以修改前的 `e2ce908` 版本为准。两题一起做时，用方法名和原代码定位，新增行会使后面的行号变化。末尾另列去年优化、问答题和 14 道模拟题。

<style>
@media print {
  @page { size: A4; margin: 15mm; }
  body { font-size: 10.5pt; line-height: 1.45; color: #111; }
  h2 { break-before: page; font-size: 16pt; }
  h2:first-of-type { break-before: auto; }
  h3, h4, p:has(+ pre) { break-after: avoid; }
  pre, tr, blockquote { break-inside: avoid; }
  pre, code { font: 9pt/1.32 Consolas, "Microsoft YaHei", monospace; }
  pre { white-space: pre-wrap; overflow-wrap: anywhere; padding: 4pt; }
  table { font-size: 9.5pt; width: 100%; border-collapse: collapse; }
  th, td { border: 0.5pt solid #999; padding: 3pt; }
}
</style>

## 第一题　新增输入语句 `cin >> LVal;`

**题目给的文法**　`Stmt → 'cin' '>>' LVal ';'`。从输入读一个整数，写入一个变量或数组元素。缺少分号报 i，给常量赋值报 h。

先拿下面这段程序作为目标。输入 `37`，应输出 `37`。

```c
int main() {
    int a[3];
    cin >> a[1];
    printf("%d", a[1]);
    return 0;
}
```

你已有的 `generateAssignment()` 能处理 `a[1] = get_int();`。这次仍要算出 `a[1]` 的地址，变化只有两点：左值在新语句中的位置变了，右边的整数直接由输入指令产生。

### 第 1 步　让词法分析输出 CINTK 和 SHR

**`code/src/lexer/TokenType.java`**　找到第 3 行 `public enum TokenType {`。在 `IDENFR` 前插入两项。

```java
CINTK,   // cin
SHR,     // >>
```

**`code/src/lexer/TokenTypeMap.java`**　找到第 9 行 `Map.entry("printf", TokenType.PRINTFTK),`，在它前面插入下面两项。

```java
Map.entry("cin", TokenType.CINTK),
Map.entry(">>", TokenType.SHR),
```

`scanIdentifier()` 会用这张表区分 `cin` 和普通标识符。实际读到 `>` 时走的是另一个方法，必须继续改下一处。

**`code/src/lexer/Lexer.java` → `scanSymbol()`**　搜 `case '>':`。把第 158–163 行从这个 case 到返回 GRE 的整段替换掉，下一段 `case '|':` 不动。

```java
case '>':
    if (!isAtEnd() && peek() == '>') {
        advance();
        return new Token(TokenType.SHR, ">>", line);
    }
    if (!isAtEnd() && peek() == '=') {
        advance();
        return new Token(TokenType.GEQ, ">=", line);
    }
    return new Token(TokenType.GRE, ">", line);
```

方法开头已有 `char c = advance();`，首个 `>` 已消费。`peek()` 看到第二个 `>` 时再消费一次。原来的 `>=` 和 `>` 还要能用。

**做到这里应得到的 Token**

```text
CINTK cin   SHR >>   IDENFR a   LBRACK [   INTCON 1   RBRACK ]   SEMICN ;
```

如果出现两个 `GRE`，先检查上面的 `case '>'`。如果出现 `IDENFR cin`，检查关键字表。

### 第 2 步　解析语句，并复用已有的缺分号检查

**`code/src/syntax/Parser.java` → `stmt()`**　搜第 490 行 `case PRINTFTK:`。在它前面加一个同级 case。这里用冒号和 break，和你当前 Parser 的写法一致。

```java
case CINTK:
    advance();                 // cin
    expect(TokenType.SHR);     // >>
    lVal();                    // x 或 a[i]
    expect(TokenType.SEMICN);  // 缺 ; 报 i
    break;
```

`lVal()` 已经支持 `a`、`a[i]` 和 `a[i+1]`。它会解析下标里的表达式，缺 `]` 时由原来的 `expect(RBRACK)` 报 k。最后的 `expect(SEMICN)` 在缺分号时取上一个 Token 的行号报 i，不会吃掉下一行的 `return`。

**同一文件 → `isStmtStart()`**　找到第 538 行方法声明，在方法的左大括号后、原来的长 if 前插入这一行。

```java
if (checkType(TokenType.CINTK)) return true;
```

为什么还改这里？普通语句块直接调 `stmt()`，但 `caseStmt()` 里的第 557、563 行都要先通过 `while (isStmtStart())`。漏掉这一行，`main` 里能输入，放进 `case 1: cin >> x;` 就识别不了。

**现在看树，确定下一步取哪个孩子**

```text
<Stmt>
  [0] CINTK cin
  [1] SHR >>
  [2] <LVal>
        [0] IDENFR a
        [1] LBRACK [
        [2] <Exp>        // 数组下标 1
        [3] RBRACK ]
  [3] SEMICN ;
```

`stmt()` 已经建立 `<Stmt>`，`advance()` 会把 Token 挂到当前节点。回忆稿里单独新建了 `CinStmt` 类。你的 `AstNode` 已经能表达整棵树，`syntax/AST/AstNode.java` 不需要改。

### 第 3 步　检查常量赋值，并把左值绑定到符号

**`code/src/semantic/SemanticAnalyse.java` → `analyseStmt()`**　找到第 937 行 `case PRINTFTK -> {`。在它前面加以下分支。

```java
case CINTK -> {
    checkCin(node);
    return;
}
```

这里的 `return` 要保留，否则方法末尾的通用遍历会再次分析同一个左值。接着找到约第 974 行 `private void checkAssignment(AstNode node)`，在这个方法外面、上方新增完整的 `checkCin`。

```java
private void checkCin(AstNode stmt) {
    AstNode lv = stmt.getChildren().get(2);
    Token id = lv.getChildren().get(0).getToken();
    ExprType type = analyseExpr(lv);
    if (type == ExprType.ERROR) return;

    Symbol symbol = getBinding(lv);
    if (isConstant(symbol)) {
        report(id, "h");
        return;
    }
    // 今年若按 int 赋值规则检查，保留下一行
    if (type != ExprType.INT) report(id, "e");
}
```

**去年明确要求的 h 在 `isConstant` 处完成。** 最后一行 e 是移植到今年 `int`、`char` 必须同型的规则所加的检查。按今年 `LVal = get_int()` 实现时保留；若试题保证只有 int 左值，该行不会触发。题面若指定按目标类型读字符，要同时修改输入指令和存储指令。

为什么不用已有的 `checkAssignment()`？它会找两个直接子节点 `<LVal>` 和 `<Exp>`，找不齐就返回。`cin` 的语句层只有左值，即便 `a[i]` 有一个表达式，它也是下标，不能拿来当右值。

为什么先调 `analyseExpr(lv)`？它进入 `analyseLVal()`，检查下标和未定义名，并在第 755 行执行 `bindings.put(node, symbol)`。只有成功后才能调用 `getBinding(lv)`。如果目标未定义，前面已经报 c，直接返回即可。

### 第 4 步　将输入值存到左值地址

**`code/src/IRGenerator/IRExprGenerator.java` → `generateStmt()`**　搜第 234 行 `case PRINTFTK -> generatePrintf(stmt);`，在它前面加入这一行。

```java
case CINTK -> generateCin(stmt);
```

同一文件，找到第 260 行 `generateAssignment()`。下面先看你已有的实现，**原方法保留**。

```java
public void generateAssignment(AstNode stmt) {
    AstNode lval = stmt.getChildren().get(0);
    Value address = generateVariableAddress(lval);
    Value v = generateExpr(stmt.getChildren().get(2));
    add(isChar(binding(lval)) ? Operator.STORE8 : Operator.STORE, v, address, null);
}
```

在它上方新增这个方法。

```java
private void generateCin(AstNode stmt) {
    AstNode lv = child(stmt, "<LVal>");
    Value addr = generateVariableAddress(lv);
    Value input = emit(Operator.READ_INT, null, null);
    add(Operator.STORE, input, addr, null);
}
```

| 普通赋值的工作 | `cin >> a[1];` 中的对应做法 |
|---|---|
| `getChildren().get(0)` 取得左值 | 第 0 项是 cin，用 `child(stmt,"<LVal>")` 取第 2 项 |
| `generateVariableAddress` | 原样复用，既能取变量地址也能算元素地址 |
| `generateExpr` 算右值 | 直接 `emit(READ_INT, null, null)`，得到一个临时量 |
| `add(STORE, v, address, null)` | 第二个实参放输入值，第三个放地址，顺序别反 |

**这里为什么不能写 `generateExpr(lv)`？** 它会为数组元素再发一条 LOAD，得到的是旧值。STORE 要的是地址。以 `cin >> a[get_int()];` 为例，按你当前赋值的顺序先读下标，再读要存的数，下标只能求值一次。

### 第 5 步　对照输出，确认没有多读或少写

前面 `cin >> a[1];` 的程序实际产生了以下 `quad_before.txt` 片段。

```text
(ADDR, a@2, _, %t0)
(INDEX4, %t0, 1, %t1)
(READ_INT, _, _, %t2)
(STORE, %t2, %t1, _)
```

`%t0` 是数组首地址，`%t1` 是第二个元素的地址，`%t2` 是刚读到的 37。`INDEX4` 已经按 int 的 4 字节计算偏移，不要再手乘 4。`backend/MipsGenerator.java` 的 `translate()` 第 376 行已有 `READ_INT`，对应 `li $v0, 5` 和 `syscall`。到这里第一题完成。

**错误样例，第一行从 int main 开始数。**

```c
int main() {
    const int x = 1;
    int y;
    cin >> x;
    cin >> y
    return 0;
}
```

运行编译器后，看 `error.txt`。

```text
4 h
5 i
```

第 4 行在常量 x 上报 h。第 5 行漏掉分号，行号取 y 所在行。出现错误时 `Compiler.java` 提前结束，这一轮不会生成目标代码。

**再测一次 switch 和原来的比较运算。**

```c
int main() {
    int x;
    switch (1) {
        case 1: cin >> x; break;
        default: x = 0;
    }
    if (x >= 5) printf("%d", x);
    return 0;
}
```

输入 7，输出 7。普通输入能过、这组失败，先检查 `isStmtStart()` 和 `case '>'` 中原来的 `>=`。

## 第二题　新增区间求和运算符 `a -> b`

**题目给的文法**

```text
MulExp → UnaryExp | MulExp ('*' | '/' | '%' | '->') UnaryExp
```

保证 `a <= b`。`2 -> 5` 就是 `2 + 3 + 4 + 5 = 14`。端点都算，`7 -> 7` 结果为 7。以下程序输入两行 2、5，应输出 14。

```c
int main() {
    int a = get_int();
    int b = get_int();
    printf("%d", a -> b);
    return 0;
}
```

**这题改五个文件。** 先把 `->` 放入 `mulExp()`。再处理 `IRExprGenerator.java` 里的两个计算入口。若只改 `generateExpr()`，这段能过，`const int n = 2 -> 5;` 仍会出错。

### 第 1 步　把箭头读成一个 Token

**`code/src/lexer/TokenType.java`**　枚举里搜 `IDENFR,`，在它前面加一项。

```java
LEFTTORIGHTTK,   // ->
```

**`code/src/lexer/TokenTypeMap.java`**　搜 `Map.entry("printf", TokenType.PRINTFTK),`，在它前面插入。

```java
Map.entry("->", TokenType.LEFTTORIGHTTK),
```

**`code/src/lexer/Lexer.java` → `scanSymbol()`**　搜 `case '-':`。原来第 116–117 行直接返回 `MINU`。这两行一起换成下面整段。

```java
case '-':
    if (!isAtEnd() && peek() == '>') {
        advance();
        return new Token(TokenType.LEFTTORIGHTTK, "->", line);
    }
    return new Token(TokenType.MINU, "-", line);
```

`a->b` 和 `a -> b` 都能识别。`a-b`、`-3` 仍返回减号。不要在 `case '>'` 里找箭头，扫描器进入这个分支时已经错过了首字符 `-`。

### 第 2 步　让箭头和乘除取模同级

**`code/src/syntax/Parser.java` → `mulExp()`**　搜 `private void mulExp()`。原先的循环只有 MULT、DIV、MOD。可以只补第四个判断，也可以直接替换第 705–716 行的整个方法。

```java
private void mulExp() {
    enterNode("<MulExp>");
    unaryExp();
    while (checkType(TokenType.MULT) || checkType(TokenType.DIV)
            || checkType(TokenType.MOD)
            || checkType(TokenType.LEFTTORIGHTTK)) {
        wrapLeftOperand();
        advance();
        unaryExp();
    }
    exitNode();
}
```

`wrapLeftOperand()` 会把目前已读到的内容包装成左孩子。以 `2 -> 4 * 3` 为例，读完 `2 -> 4` 时再遇到 `*`，建出的树是下面这样。

```text
<MulExp>
  [0] <MulExp>
        [0] <MulExp>    2
        [1] LEFTTORIGHTTK ->
        [2] <UnaryExp>  4
  [1] MULT *
  [2] <UnaryExp>        3
```

先算 `2 -> 4 = 9`，再乘 3 得 27。另一个容易写错的例子是 `1 + 2 -> 4`，应按 `1 + (2 -> 4)` 得 10。不要修改 `addExp()` 或 `isExpStart()`，箭头不会单独开始一个表达式。

**`code/src/semantic/SemanticAnalyse.java` 本题保持原样。** `analyseExpr()` 第 660 行已经把 `<MulExp>` 交给 `analyseArithmeticExpr()`，后者检查第 0、2 个孩子是否为同类型标量。去年题面保证端点有序，无需新增错误码，也不能拿两个运行时变量在编译期比较大小。本节按去年整数样例实现，沿用今年已有的算术类型规则。

### 第 3 步　先弄清你现有的 TRIANGLE 到底算什么

你的 `IRExprGenerator.Operator` 已含 `TRIANGLE`，`backend/MipsGenerator.java` 第 327 行也能生成对应汇编。它算的是 `0 + 1 + ... + (d-1)`。**例如 `TRIANGLE(3) = 3`，不等于 6。**

拿 `2 -> 5` 演算一次。先把最后一项 5 单独留下，前面正好有 `5 - 2 = 3` 项。

```text
2 + 3 + 4 + 5
= (2 + 0) + (2 + 1) + (2 + 2) + 5
= 3 × 2   + (0 + 1 + 2)       + 5
= 3 × 2   + TRIANGLE(3)       + 5
= 14
```

因此令 `d = b - a`，最终答案就是 **`d * a + TRIANGLE(d) + b`**。当 a 等于 b 时，前两项都是 0，最后返回 b，正好只算一次。

**为什么不直接照抄回忆稿中的乘法再除 2？** `1 -> 65535` 的结果 2147450880 可以用 int 存下，但中间乘积 4294901760 已超过有符号 int 上限。你后端的 TRIANGLE 用 `multu` 取完整乘积的高低两部分，再右移一位，能避免这个问题。

### 第 4 步　运行时生成五条四元式

以下改动都在 **`code/src/IRGenerator/IRExprGenerator.java`**。

**4.1 新增方法。** 找第 276 行 `public Value generateExpr(AstNode node)`，在它上面、与它同级的位置新增 `rangeSum`。这里的 a、b 是已经算出的 Value，不能再递归求值。

```java
private Value rangeSum(Value a, Value b) {
    Value d = emit(Operator.SUB, b, a);
    Value base = emit(Operator.MUL, d, a);
    Value tri = emit(Operator.TRIANGLE, d, null);
    Value firstD = emit(Operator.ADD, base, tri);
    return emit(Operator.ADD, firstD, b);
}
```

**4.2 接入原来的二元运算分支。** 在 `generateExpr()` 里搜索下方这条原语句。

```java
Value result = emit(binaryOperator(nodes.get(1).getToken().getType()), left, right);
```

原来每个符号都会交给 `binaryOperator()`，它只能把一个 Token 换成一条指令。现在的箭头要展开成五条指令，所以先判断箭头，其余符号才走原路径。**把第 302–307 行从 `case "<AddExp>"` 开始到该分支右大括号为止整体替换**，不要替换外层 switch。

```java
case "<AddExp>", "<MulExp>", "<RelExp>", "<EqExp>" -> {
    if (nodes.size() == 1) yield generateExpr(nodes.get(0));

    Value left = generateExpr(nodes.get(0));
    Value right = generateExpr(nodes.get(2));
    TokenType op = nodes.get(1).getToken().getType();
    Value result;
    if (op == TokenType.LEFTTORIGHTTK) {
        result = rangeSum(left, right);
    } else {
        result = emit(binaryOperator(op), left, right);
    }
    yield charExpr(node) ? truncate(result) : result;
}
```

`nodes.size()==1` 是没有二元操作符的情况，必须保留。第 0、2 项只各调用一次 `generateExpr`，所以 `get_int() -> get_int()` 只读取两个整数。最后一行保留原来的字符截断规则。

### 第 5 步　编译期单独算出常量结果

**同一文件 → `private int evalConst(AstNode node)`**。找到 `case "<UnaryExp>"` 结束后、第 435 行的 `default:`。可以用下面这一行确认位置。

```java
int a = evalConst(nodes.get(0)), b = evalConst(nodes.get(2));
```

**替换第 435–442 行的整个 default 分支。** 下面代码没有包含外层 switch 的右大括号。原来的第 443 行 `}` 和下一行 `return charExpr(node) ? result & 255 : result;` 都保留。

```java
default:
    if (nodes.size() == 1) return evalConst(nodes.get(0));
    int a = evalConst(nodes.get(0));
    int b = evalConst(nodes.get(2));
    TokenType op = nodes.get(1).getToken().getType();
    if (op == TokenType.LEFTTORIGHTTK) {
        long sum = (long) a + b;
        long count = (long) b - a + 1;
        result = (int) (sum * count / 2);
    } else {
        result = switch (binaryOperator(op)) {
            case ADD -> a + b;
            case SUB -> a - b;
            case MUL -> a * b;
            case DIV -> a / b;
            case MOD -> a % b;
            default -> throw new IllegalStateException("非常量算术运算");
        };
    }
```

这里的 a、b 是 Java int，编译器已经知道具体值，所以直接用 long 算等差数列公式。强转必须放在加减之前。`(long)(a + b)` 会先用 int 加法，溢出后再转 long 就迟了。

**到这里停止改指令。** 不要给 `Operator` 新加 LEFTTORIGHTTK，也不需要改 `binaryOperator()`、`infix()`、`Optimizer.java` 或 `MipsGenerator.java`。两条路径都在调用 `binaryOperator()` 之前截获了箭头。

### 第 6 步　用三组输入判断问题出在哪一层

**① 运行时。** 本题开头两次 `get_int()` 的用例，输入 2 和 5。`quad_before.txt` 的求和部分实际如下。

```text
(SUB, %t7, %t5, %t8)
(MUL, %t8, %t5, %t9)
(TRIANGLE, %t8, _, %t10)
(ADD, %t9, %t10, %t11)
(ADD, %t11, %t7, %t12)
(PRINT_INT, %t12, _, _)
```

| 临时量 | 对应的量 | 输入 2、5 时的值 |
|---|---|---|
| `%t5`、`%t7` | 从 a、b 读取的端点 | 2、5 |
| `%t8` | `b-a` | 3 |
| `%t9` | `d*a` | 6 |
| `%t10` | `TRIANGLE(d)` | 3 |
| `%t11` | 前三项之和 | 9 |
| `%t12` | 加上末项 b | 14 |

**② 常量、数组长度、优先级。**

```c
const int n = 1 -> 5;
int a[1 -> 3];
int main() {
    a[5] = 2 -> 4 * 3;
    printf("%d %d %d", n, a[5], 1 + 2 -> 4);
    return 0;
}
```

输出 `15 27 10`。如果第一组能跑、这一组提示“未知二元运算”，优先检查 `evalConst()`。如果输出数字不同，检查 `mulExp()` 的循环位置和 `wrapLeftOperand()`。

**③ 相同端点、负数、乘积溢出。**

```c
int main() {
    printf("%d %d %d", 7 -> 7, -3 -> 2, 1 -> 65535);
    return 0;
}
```

输出 `7 -3 2147450880`。再试 `printf("%d", get_int() -> get_int());`，每行一个数，输入 1、65535。程序应只读两次并输出 2147450880。

## 两题合起来怎么交叉检查

把完整程序写进练习目录的 `testfile.txt`。

```c
int main() {
    int a, b;
    cin >> a;
    cin >> b;
    printf("%d", a -> b);
    return 0;
}
```

运行时输入两行，第一行 1，第二行 100，输出 `5050`。两题的词法修改分别位于 `case '>'` 和 `case '-'`，可以同时存在。枚举和映射中的新项也都保留。

### 去年第三题　优化前后要留哪四份文件

按当前 `code/src/Compiler.java`，在 `code` 目录的练习副本内执行。编译器读取当前目录的 `testfile.txt`。数字输入要在 MARS 执行汇编时提供。下面命令先保存未优化版本，避免下一次运行覆盖 `mips.txt`。

```powershell
javac -encoding UTF-8 -sourcepath src -d out-exam src/Compiler.java
java -cp out-exam Compiler --no-opt
Get-Content error.txt
# 确认 error.txt 为空后继续
Copy-Item mips.txt mips_before.txt
java -cp out-exam Compiler --opt
Copy-Item mips.txt mips_after.txt
```

| 想看的内容 | 你当前版本的文件 |
|---|---|
| 语法树、错误 | `parser.txt`、`error.txt`。有前端错误时树文件为空 |
| 优化前后展示格式 | `ir_before.txt`、`ir_after.txt` |
| 优化前后原始四元式 | `quad_before.txt`、`quad_after.txt`，成功后自动生成 |
| 优化前后 MIPS | 刚才另存的 `mips_before.txt`、`mips_after.txt` |

去年回忆稿要求两份中间代码和两份目标代码。交哪种中间代码按当场格式要求选。`--no-opt` 也会执行优化器以生成两份中间代码，仅在生成汇编时选择优化前版本。若关闭优化仍异常，检查异常栈所在阶段。

### 去年第四题　第五个参数怎么传

**可以直接结合自己生成的汇编回答。** 在优化版中，前四个实参分别进入 `$a0` 到 `$a3`。从第五个起，调用者把实参写入自己预留的栈区。参数下标从 0 开始，第五个参数的偏移为 `4*(4-4)=0`。被调用者进入函数后下移栈指针，再按自己的栈帧大小找回调用者原来的栈顶。函数返回值通过 `$v0` 传递。

搜 `code/src/backend/MipsGenerator.java` 的 `case CALL, MEMO_CALL`（第 352 行）和 `case PARAM`（第 261 行）。假设被调用函数栈帧为 32 字节，以下仅示意第五个参数。

```asm
sw    $t0, 0($sp)       # 调用者放入第五个实参
jal   fn_f
# 进入 fn_f
addiu $sp, $sp, -32
lw    $t0, 32($sp)      # 被调用者读回同一地址
```

若看到 `--no-opt` 的汇编，按全部参数走栈解释。此时第五个参数在调用者参数区的偏移是 16，被调用者用 `frameSize + 16` 相对 `$fp` 读取。两种模式不要混用。

## 以下是 14 道模拟题，按去年的两种题型练习

如果只复习 2025 年回忆题，打印到上一节即可。以下各题均为预测，每一题都从未加新功能的原项目独立开始，不依赖其他题。文件路径以 `code/src/` 为起点。为便于定位，行号始终指原文件。遇到插入与替换混合的文件，按行号从下往上改，或按方法名定位。

| 题号 | 模拟功能 | 最先检查的地方 |
|---|---|---|
| 01 | 复合赋值 `a[i] += b;` | isAssignStmt 的三处判断 |
| 02 | 前置与后置自增 `++i`、`i++` | 前置返回新值，后置返回旧值 |
| 03 | 交换两个左值 `swap(a,b);` | 两次读取完成后再写 |
| 04 | 一个 case 匹配多个值 | 第二个标签的类型与去重 |
| 05 | 取最大、最小值 `a >< b`、`a <> b` | 运行时和常量都能算 |
| 06 | 先执行后判断 `do ... while` | continue 到条件 |
| 07 | 流式输出 `cout << x << c;` | 区分 char 与 char 数组 |
| 08 | 新增按位异或 `a ^ b` | infix 与 binary 都要认识新指令 |
| 09 | 新增 for 循环 | continue 到更新项 |
| 10 | 多分支 `elif` | 命中后跳公共出口 |
| 11 | 绝对值 `@x` 与取反 `~x` | unaryExp 实际调用的判断 |
| 12 | 幂运算 `a ** b` | 幂的结合性和零次幂 |
| 13 | 三目表达式 `cond ? a : b` | 只执行一支 |
| 14 | 给 printf 加 `%b` | 参数数量和输出同步 |

## 模拟 01　复合赋值 `a[i] += b;`

```text
Stmt → LVal ('+=' | '-=' | '*=' | '/=' | '%=') Exp ';'
```

沿用普通赋值的四个孩子，操作符在下标 1。比如 `a[i]+=5`，先算 `a[i]` 的地址，LOAD 旧值，加 5，最后 STORE 到刚才的地址。

`stmt()` 原来的 `lVal(); advance(); exp();` 可复用。要改的是决定能否进入这条路径的 `isAssignStmt()`。三处都要改，否则变量能过而数组不行。别动 `varDef()`，声明里的初始化仍只允许等号。

### 1　`lexer/TokenType.java`

**第 10 行 · 插入**　枚举，在 IDENFR 之前。

`PLUSASSIGN, MINUASSIGN, MULTASSIGN, DIVASSIGN, MODASSIGN,`

### 2　`lexer/TokenTypeMap.java`

**第 9 行 · 插入**　keywords，在 printf 映射之前。

```java
Map.entry("+=", TokenType.PLUSASSIGN),
Map.entry("-=", TokenType.MINUASSIGN),
Map.entry("*=", TokenType.MULTASSIGN),
Map.entry("/=", TokenType.DIVASSIGN),
Map.entry("%=", TokenType.MODASSIGN),
```

### 3　`lexer/Lexer.java`

**第 113 行 · 插入**　scanSymbol()，在 switch(c) 前。

```java
if (!isAtEnd() && peek() == '=' && "+-*/%".indexOf(c) >= 0) {
    TokenType op = switch (c) {
        case '+' -> TokenType.PLUSASSIGN;
        case '-' -> TokenType.MINUASSIGN;
        case '*' -> TokenType.MULTASSIGN;
        case '/' -> TokenType.DIVASSIGN;
        default -> TokenType.MODASSIGN;
    };
    advance();
    return new Token(op, "" + c + "=", line);
}
```

### 4　`syntax/Parser.java`

**第 390 行 · 插入**　在 isAssignStmt() 之前加方法。

```java
private boolean isAssignOperator(TokenType t) {
    return t == TokenType.ASSIGN || t == TokenType.PLUSASSIGN
        || t == TokenType.MINUASSIGN || t == TokenType.MULTASSIGN
        || t == TokenType.DIVASSIGN || t == TokenType.MODASSIGN;
}
```

**第 402 行 · 替换原行**　isAssignStmt()，标识符后。

原行是 `if (type == TokenType.ASSIGN) {`。换成下面的写法。

`if (isAssignOperator(type)) {`

**第 425–427 行 · 整段替换**　isAssignStmt()，最外层右中括号后。

```java
return i < tokenList.size()
        && isAssignOperator(tokenList.get(i).getType());
```

**第 430 行 · 替换原行**　isAssignStmt()，缺右中括号的恢复分支。

原行是 `else if (type == TokenType.ASSIGN) {`。换成下面的写法。

`else if (isAssignOperator(type)) {`

### 5　`semantic/SemanticAnalyse.java`

**第 1000–1003 行 · 整段替换**　checkAssignment()，最后的类型判断。

```java
boolean compound = node.getChildren().get(1).getToken().getType()
        != TokenType.ASSIGN;
if (left != right || (compound && left != ExprType.INT
        && left != ExprType.CHAR)) {
    report(lValToken, "e");
}
```

### 6　`IRGenerator/IRExprGenerator.java`

**第 260–265 行 · 整段替换**　整个 generateAssignment() 方法。

```java
public void generateAssignment(AstNode stmt) {
    var ns = stmt.getChildren();
    AstNode lv = ns.get(0);
    TokenType op = ns.get(1).getToken().getType();
    Value addr = generateVariableAddress(lv);
    boolean ch = isChar(binding(lv));
    Value value;
    if (op == TokenType.ASSIGN) {
        value = generateExpr(ns.get(2));
    } else {
        Value old = emit(ch ? Operator.LOAD8 : Operator.LOAD,
                         addr, null);
        Value rhs = generateExpr(ns.get(2));
        Operator calc = switch (op) {
            case PLUSASSIGN -> Operator.ADD;
            case MINUASSIGN -> Operator.SUB;
            case MULTASSIGN -> Operator.MUL;
            case DIVASSIGN -> Operator.DIV;
            case MODASSIGN -> Operator.MOD;
            default -> throw new IllegalStateException();
        };
        value = emit(calc, old, rhs);
        if (ch) value = truncate(value);
    }
    add(ch ? Operator.STORE8 : Operator.STORE, value, addr, null);
}
```

### 自测

输入 `1`（每行一个），预期输出 `13 0`。

```c
int main() {
    int a[2] = {4, 8};
    char c = (char)255;
    a[get_int()] += 5;
    c += (char)1;
    printf("%d %d", a[1], (int)c);
    return 0;
}
```

输入 1 会选中原本为 8 的第二个元素，只应读一次下标。字符 `255 + 1` 回绕成 0。把 `(char)1` 改成 `1` 应报 e。

## 模拟 02　前置与后置自增 `++i`、`i++`

```text
UnaryExp → ('++' | '--') LVal | LVal ('++' | '--')
```

本题按表达式实现，`i++;` 已能作为表达式语句解析。遇到 `b=a++`，写回 a 的新值，返回旧值给 b。遇到 `b=++a`，写回和返回的都是新值。

后置形式需要预读到最外层右中括号。`a[b[i]]++` 里碰到第一个 `]` 就停会认错。`return ++i;` 和函数实参还依赖 `isExpStart()`。

### 1　`lexer/TokenType.java`

**第 10 行 · 插入**　枚举，在 IDENFR 之前。

`INC, DEC,`

### 2　`lexer/TokenTypeMap.java`

**第 9 行 · 插入**　keywords，在 printf 映射之前。

```java
Map.entry("++", TokenType.INC),
Map.entry("--", TokenType.DEC),
```

### 3　`lexer/Lexer.java`

**第 113 行 · 插入**　scanSymbol() 的 switch 前。

```java
if ((c == '+' || c == '-') && !isAtEnd() && peek() == c) {
    advance();
    return new Token(c == '+' ? TokenType.INC : TokenType.DEC,
                     "" + c + c, line);
}
```

### 4　`syntax/Parser.java`

**第 523 行 · 插入**　在 isExpStart() 前加方法。

```java
private boolean incOp(TokenType t) {
    return t == TokenType.INC || t == TokenType.DEC;
}

private boolean postfixHere() {
    if (!checkType(TokenType.IDENFR)) return false;
    int k = 1;
    if (peekType(k) == TokenType.LBRACK) {
        int depth = 0;
        do {
            TokenType t = peekType(k++);
            if (t == null || t == TokenType.SEMICN) return false;
            if (t == TokenType.LBRACK) depth++;
            if (t == TokenType.RBRACK) depth--;
        } while (depth > 0);
    }
    return incOp(peekType(k));
}
```

**第 524 行 · 插入**　isExpStart() 开头。

`if (incOp(peekType())) return true;`

**第 645 行 · 插入**　unaryExp() 的 enterNode 后。

```java
if (incOp(peekType()) || postfixHere()) {
    if (incOp(peekType())) {
        advance();
        lVal();
    } else {
        lVal();
        advance();
    }
    exitNode();
    return;
}
```

### 5　`semantic/SemanticAnalyse.java`

**第 786 行 · 插入**　在 analyseUnaryExpr() 前加两个方法。

```java
private Token idOf(AstNode lv) {
    return lv.getChildren().get(0).getToken();
}

private ExprType writable(AstNode lv) {
    ExprType t = analyseExpr(lv);
    if (t == ExprType.ERROR) return t;
    if (isConstant(getBinding(lv))) {
        report(idOf(lv), "h");
        return ExprType.ERROR;
    }
    if (t != ExprType.INT && t != ExprType.CHAR) {
        report(idOf(lv), "e");
        return ExprType.ERROR;
    }
    return t;
}
```

**第 789 行 · 插入**　analyseUnaryExpr() 拿到 first 后。

```java
if (children.size() == 2 && ("<LVal>".equals(first.getName())
        || "<LVal>".equals(children.get(1).getName()))) {
    return writable(first.isTerminal() ? children.get(1) : first);
}
```

### 6　`IRGenerator/IRExprGenerator.java`

**第 276 行 · 插入**　在 generateExpr() 前加方法。

```java
private Value incDec(AstNode lv, TokenType op, boolean prefix) {
    Value addr = generateVariableAddress(lv);
    boolean ch = isChar(binding(lv));
    Value old = emit(ch ? Operator.LOAD8 : Operator.LOAD, addr, null);
    Value next = emit(op == TokenType.INC ? Operator.ADD : Operator.SUB,
                      old, new Immediate(1));
    if (ch) next = truncate(next);
    add(ch ? Operator.STORE8 : Operator.STORE, next, addr, null);
    return prefix ? next : old;
}
```

**第 291 行 · 插入**　generateExpr() 的 UnaryExp 分支，拿到 first 后。

```java
if (nodes.size() == 2 && child(node, "<LVal>") != null) {
    boolean pre = first.isTerminal();
    TokenType op = nodes.get(pre ? 0 : 1).getToken().getType();
    yield incDec(child(node, "<LVal>"), op, pre);
}
```

**第 392 行 · 插入**　charExpr() 的 UnaryExp 分支开头。

```java
if (nodes.size() == 2 && child(node, "<LVal>") != null)
    yield charExpr(child(node, "<LVal>"));
```

### 自测

无需输入，预期输出 `7 5 7 0`。

```c
int main() {
    int a = 5;
    int b = a++;
    int c = ++a;
    char x = (char)255;
    ++x;
    printf("%d %d %d %d", a, b, c, (int)x);
    return 0;
}
```

初值 5，后置返回 5、a 变 6，前置返回 7。若出现“节点没有绑定符号”，检查是否对实际 `<LVal>` 调用了 `analyseExpr()`。常量自增应报 h。

## 模拟 03　交换两个左值 `swap(a,b);`

```text
Stmt → 'swap' '(' LVal ',' LVal ')' ';'
```

两个左值必须同型、可写。`swap(i,a[i]);` 必须先算好两个地址，否则第一个写入可能改变第二个下标。

语法树中第 2、4 个下标分别是两个左值。`writable()` 两次都要调用。随后先执行两次 LOAD，再执行两次 STORE。这里按关键字所在行报告两个操作数不匹配。

### 1　`lexer/TokenType.java`

**第 10 行 · 插入**　枚举，在 IDENFR 之前。

`SWAPTK,`

### 2　`lexer/TokenTypeMap.java`

**第 9 行 · 插入**　keywords，在 printf 映射之前。

`Map.entry("swap", TokenType.SWAPTK),`

### 3　`syntax/Parser.java`

**第 490 行 · 插入**　stmt() 的 switch 内，放在 case PRINTFTK 前。

```java
case SWAPTK:
    advance();
    expect(TokenType.LPARENT);
    lVal();
    expect(TokenType.COMMA);
    lVal();
    expect(TokenType.RPARENT);
    expect(TokenType.SEMICN);
    break;
```

**第 539 行 · 插入**　isStmtStart() 开头。

`if (checkType(TokenType.SWAPTK)) return true;`

### 4　`semantic/SemanticAnalyse.java`

**第 914 行 · 插入**　在 analyseStmt() 前加两个方法。

```java
private Token idOf(AstNode lv) {
    return lv.getChildren().get(0).getToken();
}

private ExprType writable(AstNode lv) {
    ExprType t = analyseExpr(lv);
    if (t == ExprType.ERROR) return t;
    if (isConstant(getBinding(lv))) {
        report(idOf(lv), "h");
        return ExprType.ERROR;
    }
    if (t != ExprType.INT && t != ExprType.CHAR) {
        report(idOf(lv), "e");
        return ExprType.ERROR;
    }
    return t;
}
```

**第 937 行 · 插入**　analyseStmt() 的 switch 内，放在 case PRINTFTK 前。

```java
case SWAPTK -> {
    ExprType a = writable(children.get(2));
    ExprType b = writable(children.get(4));
    if (a != ExprType.ERROR && b != ExprType.ERROR && a != b)
        report(first.getToken(), "e");
    return;
}
```

### 5　`IRGenerator/IRExprGenerator.java`

**第 234 行 · 插入**　generateStmt() 的 switch 内，放在 case PRINTFTK 前。

```java
case SWAPTK -> {
    var pair = named(stmt, "<LVal>");
    AstNode a = pair.get(0), b = pair.get(1);
    Value pa = generateVariableAddress(a);
    Value pb = generateVariableAddress(b);
    boolean ch = isChar(binding(a));
    Operator rd = ch ? Operator.LOAD8 : Operator.LOAD;
    Operator wr = ch ? Operator.STORE8 : Operator.STORE;
    Value x = emit(rd, pa, null);
    Value y = emit(rd, pb, null);
    add(wr, y, pa, null);
    add(wr, x, pb, null);
}
```

### 自测

无需输入，预期输出 `8 3 9 7`。

```c
int main() {
    int a[2] = {3, 8};
    swap(a[0], a[1]);
    swap(a[0], a[0]);
    int x = 7, y = 9;
    swap(x, y);
    printf("%d %d %d %d", a[0], a[1], x, y);
    return 0;
}
```

第二次交换同一个地址不应改变结果。若两个变量变成同一个数，检查有没有在第二次 LOAD 之前就做了 STORE。

## 模拟 04　一个 case 匹配多个值

```text
CaseStmt → 'case' Number { ',' Number } ':' { Stmt }
```

`case 1,2:` 的含义是比较两次，任一命中都去同一段语句。逗号已有 Token，词法层不改。

`checkSwitch()` 已经遍历每个 Number 并用 Set 查重。`checkCaseStmt()` 原有 break 却只检查第一个值的类型。IR 中原来的 `child` 也只取首项，需要用 `named`。分支体输出一次，不能替用户补 break。

### 1　`syntax/Parser.java`

**第 556 行 · 插入**　caseStmt()，第一个 number() 后、冒号前。

```java
while (checkType(TokenType.COMMA)) {
    advance();
    number();
}
```

### 2　`semantic/SemanticAnalyse.java`

**第 1140–1150 行 · 整段替换**　checkCaseStmt() 中遍历 Number 的整个 for。

```java
for (AstNode item : children) {
    if (!"<Number>".equals(item.getName())) continue;
    if (switchType != ExprType.ERROR && analyseExpr(item) != switchType) {
        report(first.getToken(), "e");
        break;
    }
}
```

### 3　`IRGenerator/IRExprGenerator.java`

**第 246–248 行 · 整段替换**　generateSwitch() 中创建 label 后的三行。

```java
List<AstNode> nums = named(branch, "<Number>");
if (nums.isEmpty()) fallback = label;
for (AstNode num : nums) {
    Value eq = emit(Operator.EQ, v, new Immediate(evalConst(num)));
    emitBranchNonzero(eq, label);
}
```

### 自测

输入 `2`（每行一个），预期输出 `AB`。

```c
int main() {
    int x = get_int();
    switch (x) {
        case 1,2: printf("A");
        case 3: printf("B"); break;
        default: printf("C");
    }
    return 0;
}
```

输入 2 命中 A 后贯穿到 B。输入 3 只输出 B。将第二个 case 改为 2 应报 n，改第一个分支为 `case 1,'a':` 应报 e。

## 模拟 05　取最大、最小值 `a >< b`、`a <> b`

```text
MulExp → MulExp ('><' | '<>') UnaryExp
```

模拟题规定 `><` 取大、`<>` 取小，和乘法同级。比如 `-5 >< -2`，先比较得到 0，再算 `0*(-5)+1*(-2)` 得 −2。

比较结果只有 0 或 1。两个输入都要执行且只执行一次。`analyseArithmeticExpr()` 继续要求同型标量；`evalConst()` 里的 break 跳出外层 switch，保留最后的字符截断。

### 1　`lexer/TokenType.java`

**第 10 行 · 插入**　枚举，在 IDENFR 之前。

`MAXTK, MINTK,`

### 2　`lexer/TokenTypeMap.java`

**第 9 行 · 插入**　keywords，在 printf 映射之前。

```java
Map.entry("><", TokenType.MAXTK),
Map.entry("<>", TokenType.MINTK),
```

### 3　`lexer/Lexer.java`

**第 113 行 · 插入**　scanSymbol() 的 switch 前。

```java
if ((c == '>' && peek() == '<') || (c == '<' && peek() == '>')) {
    char second = advance();
    return new Token(c == '>' ? TokenType.MAXTK : TokenType.MINTK,
                     "" + c + second, line);
}
```

### 4　`syntax/Parser.java`

**第 709 行 · 替换原行**　mulExp() 的 while 条件。

原行

```java
while(checkType(TokenType.MULT) || checkType(TokenType.DIV) || checkType(TokenType.MOD)) {
```

换成以下代码。

```java
while (checkType(TokenType.MULT) || checkType(TokenType.DIV)
        || checkType(TokenType.MOD)
        || checkType(TokenType.MAXTK) || checkType(TokenType.MINTK)) {
```

### 5　`IRGenerator/IRExprGenerator.java`

**第 276 行 · 插入**　在 generateExpr() 前加方法。

```java
private Value extreme(Value a, Value b, boolean max) {
    Value f = emit(max ? Operator.GT : Operator.LT, a, b);
    Value g = emit(Operator.SUB, new Immediate(1), f);
    Value x = emit(Operator.MUL, f, a);
    Value y = emit(Operator.MUL, g, b);
    return emit(Operator.ADD, x, y);
}
```

**第 305 行 · 替换原行**　generateExpr() 的二元运算分支，原 Value result = emit(...) 一行。

原行

```java
Value result = emit(binaryOperator(nodes.get(1).getToken().getType()), left, right);
```

换成以下代码。

```java
TokenType op = nodes.get(1).getToken().getType();
Value result;
if (op == TokenType.MAXTK || op == TokenType.MINTK)
    result = extreme(left, right, op == TokenType.MAXTK);
else
    result = emit(binaryOperator(op), left, right);
```

**第 438 行 · 插入**　evalConst() 已得到 a、b 后，调用 binaryOperator 前。

```java
TokenType op = nodes.get(1).getToken().getType();
if (op == TokenType.MAXTK || op == TokenType.MINTK) {
    result = op == TokenType.MAXTK ? Math.max(a,b) : Math.min(a,b);
    break;
}
```

### 自测

输入 `-5`、`-2`（每行一个），预期输出 `8 7 -2`。

```c
int main() {
    const int n = 3 >< 8;
    printf("%d %d %d", n, 7 <> 7, get_int() >< get_int());
    return 0;
}
```

最后一项使用两次输入。若常量 n 报未知运算，检查 `Math.max` 分支是否在 `binaryOperator` 之前。

## 模拟 06　先执行后判断 `do ... while`

```text
Stmt → 'do' Stmt 'while' '(' Cond ')' ';'
```

循环体至少执行一次。正常走到底和 continue 都去条件判断处。break 直接跳出口。

语义层借用 while 的 `loopDepth`。IR 保留两个独立的跳转栈，先发 body 标签，再发 test 标签。`generateCond` 已经支持短路。

### 1　`lexer/TokenType.java`

**第 10 行 · 插入**　枚举，在 IDENFR 之前。

`DOTK,`

### 2　`lexer/TokenTypeMap.java`

**第 9 行 · 插入**　keywords，在 printf 映射之前。

`Map.entry("do", TokenType.DOTK),`

### 3　`syntax/Parser.java`

**第 490 行 · 插入**　stmt() 的 switch 内，放在 case PRINTFTK 前。

```java
case DOTK:
    advance();
    stmt();
    expect(TokenType.WHILETK);
    expect(TokenType.LPARENT);
    cond();
    expect(TokenType.RPARENT);
    expect(TokenType.SEMICN);
    break;
```

**第 539 行 · 插入**　isStmtStart() 开头。

`if (checkType(TokenType.DOTK)) return true;`

### 4　`IRGenerator/IRExprGenerator.java`

**第 234 行 · 插入**　generateStmt() 的 switch 内，放在 case PRINTFTK 前。

```java
case DOTK -> {
    String body = newLabel(), test = newLabel(), end = newLabel();
    emitLabel(body);
    breakTargets.push(end);
    continueTargets.push(test);
    generateStmt(child(stmt, "<Stmt>"));
    continueTargets.pop();
    breakTargets.pop();
    emitLabel(test);
    generateCond(child(stmt, "<Cond>"), body, end);
    emitLabel(end);
}
```

### 5　`semantic/SemanticAnalyse.java`

**第 941 行 · 替换原行**　analyseStmt() 中原来的 case WHILETK 一行。

原行是 `case WHILETK -> {`。换成下面的写法。

`case WHILETK, DOTK -> {`

### 自测

无需输入，预期输出 `12`。

```c
int main() {
    int i = 0;
    do {
        i = i + 1;
        if (i == 2) continue;
        printf("%d", i);
    } while (i < 2);
    printf("%d", i);
    return 0;
}
```

第二轮 continue 时 i 已为 2，必须去判断条件。若重新进入循环体，会多执行一轮。另测 `do printf("X"); while(0);`，只输出 X。

## 模拟 07　流式输出 `cout << x << c;`

```text
Stmt → 'cout' '<<' Item { '<<' Item } ';'
Item → Exp | StringConst
```

假设依次求值并立即输出，不自动换行。整数走 PRINT_INT，字符走 PRINT_CHAR，字符串字面量或已终止的字符数组走 PRINT_STRING。

`charExpr()` 无法单独区分字符和字符数组。语义分析时保存每个表达式的实际类型，在生成指令时按原节点查询。字符串字面量不属于 Exp，所以单独处理。

### 1　`lexer/TokenType.java`

**第 10 行 · 插入**　枚举，在 IDENFR 之前。

`COUTTK, SHL,`

### 2　`lexer/TokenTypeMap.java`

**第 9 行 · 插入**　keywords，在 printf 映射之前。

```java
Map.entry("cout", TokenType.COUTTK),
Map.entry("<<", TokenType.SHL),
```

### 3　`lexer/Lexer.java`

**第 151 行 · 插入**　scanSymbol() 的小于号分支返回 LSS 前。

```java
if (!isAtEnd() && peek() == '<') {
    advance();
    return new Token(TokenType.SHL, "<<", line);
}
```

### 4　`syntax/Parser.java`

**第 490 行 · 插入**　stmt() 的 switch 内，放在 case PRINTFTK 前。

```java
case COUTTK:
    advance();
    do {
        expect(TokenType.SHL);
        if (checkType(TokenType.STRCON)) advance();
        else exp();
    } while (checkType(TokenType.SHL));
    expect(TokenType.SEMICN);
    break;
```

**第 539 行 · 插入**　isStmtStart() 开头。

`if (checkType(TokenType.COUTTK)) return true;`

### 5　`semantic/SemanticAnalyse.java`

**第 914 行 · 插入**　在 analyseStmt() 前加字段和方法。

```java
private final Map<AstNode, ExprType> outputs = new IdentityHashMap<>();

public ExprType outputType(AstNode exp) {
    return outputs.get(exp);
}
```

**第 937 行 · 插入**　analyseStmt() 的 switch 内，放在 case PRINTFTK 前。

```java
case COUTTK -> {
    for (AstNode item : children) {
        if (!"<Exp>".equals(item.getName())) continue;
        ExprType t = analyseExpr(item);
        if (t == ExprType.ERROR) continue;
        if (t == ExprType.INT || t == ExprType.CHAR
                || t == ExprType.CHAR_ARRAY) outputs.put(item, t);
        else report(first.getToken(), "e");
    }
    return;
}
```

### 6　`IRGenerator/IRExprGenerator.java`

**第 234 行 · 插入**　generateStmt() 的 switch 内，放在 case PRINTFTK 前。

```java
case COUTTK -> {
    for (AstNode item : nodes) {
        if (item.isTerminal()
                && item.getToken().getType() == TokenType.STRCON) {
            printLiteral(decodeLiteral(item.getToken().getLexeme()));
        } else if ("<Exp>".equals(item.getName())) {
            Operator op = switch (semantic.outputType(item)) {
                case INT -> Operator.PRINT_INT;
                case CHAR -> Operator.PRINT_CHAR;
                case CHAR_ARRAY -> Operator.PRINT_STRING;
                default -> throw new IllegalStateException();
            };
            add(op, generateExpr(item), null, null);
        }
    }
}
```

### 自测

无需输入，预期输出 `x=7AOK`。

```c
int main() {
    char s[3] = "OK";
    cout << "x=" << 7 << 'A' << s;
    return 0;
}
```

输入数组应有零结尾，例中长度 3 的数组容纳两个字母和结尾零。若试题同时定义左移，需按题面区分输出项分隔符与移位符。

## 模拟 08　新增按位异或 `a ^ b`

```text
MulExp → MulExp '^' UnaryExp
```

`5 ^ 3` 即二进制 `0101 ^ 0011 = 0110`。这里练习新增真正的四元式操作符，和去年用已有指令展开箭头的写法不同。

`generateExpr` 自带 `emit(binaryOperator(...), left, right)`，所以补好映射即可。`infix` 必须加，否则可能在写中间代码时抛异常。`MipsGenerator.binary` 已经拼好 `args` 并负责保存结果。

### 1　`lexer/TokenType.java`

**第 10 行 · 插入**　枚举，在 IDENFR 之前。

`XORTK,`

### 2　`lexer/TokenTypeMap.java`

**第 9 行 · 插入**　keywords，在 printf 映射之前。

`Map.entry("^", TokenType.XORTK),`

### 3　`lexer/Lexer.java`

**第 114 行 · 插入**　scanSymbol() 的 switch 内。

`case '^': return new Token(TokenType.XORTK, "^", line);`

### 4　`syntax/Parser.java`

**第 709 行 · 替换原行**　mulExp() 的 while 条件。

原行

```java
while(checkType(TokenType.MULT) || checkType(TokenType.DIV) || checkType(TokenType.MOD)) {
```

换成以下代码。

```java
while (checkType(TokenType.MULT) || checkType(TokenType.DIV)
        || checkType(TokenType.MOD)
        || checkType(TokenType.XORTK)) {
```

### 5　`IRGenerator/IRExprGenerator.java`

**第 25 行 · 插入**　Operator 枚举开头。

`XOR,`

**第 439 行 · 插入**　evalConst() 的二元运算 switch 内。

`case XOR -> a ^ b;`

**第 449 行 · 插入**　binaryOperator() 的 switch 内。

`case XORTK -> Operator.XOR;`

**第 540 行 · 插入**　infix() 的 switch 内。

`case XOR -> "^";`

### 6　`backend/MipsGenerator.java`

**第 436 行 · 插入**　binary() 的 switch 内。

`case XOR -> emit("xor " + args);`

### 7　`optimize/Optimizer.java`

**第 469 行 · 插入**　fold() 的 switch 内。

`case XOR -> l ^ r;`

### 自测

输入 `5`（每行一个），预期输出 `6 6`。

```c
int main() {
    const int k = 5 ^ 3;
    int x = get_int();
    printf("%d %d", k, x ^ 3);
    return 0;
}
```

k 走编译期，x 走运行时。其他位运算可依样换成 `and`、`or`、`sllv`、`srav`。除非题面明确允许单个 & 和竖线，保留今年对应的 a 类错误处理。

## 模拟 09　新增 for 循环

```text
Stmt → 'for' '(' [ForStmt] ';' [Cond] ';' [ForStmt] ')' Stmt
ForStmt → LVal '=' Exp
```

按初始化、判断、循环体、更新的顺序发指令。条件缺失时直接进入循环体，更新缺失时仍要发 step 标签。

用 `<ForInit>` 与 `<ForStep>` 区分两处可选赋值。这适用于不要求固定打印树形、循环头不允许声明的题面。语义分析里的两个新节点需要单独调用 `checkAssignment`。

### 1　`lexer/TokenType.java`

**第 10 行 · 插入**　枚举，在 IDENFR 之前。

`FORTK,`

### 2　`lexer/TokenTypeMap.java`

**第 9 行 · 插入**　keywords，在 printf 映射之前。

`Map.entry("for", TokenType.FORTK),`

### 3　`syntax/Parser.java`

**第 438 行 · 插入**　在 stmt() 前加方法。

```java
private void forAssign(String name) {
    enterNode(name);
    lVal();
    expect(TokenType.ASSIGN);
    exp();
    exitNode();
}
```

**第 490 行 · 插入**　stmt() 的 switch 内，放在 case PRINTFTK 前。

```java
case FORTK:
    advance();
    expect(TokenType.LPARENT);
    if (checkType(TokenType.IDENFR) && isAssignStmt())
        forAssign("<ForInit>");
    expect(TokenType.SEMICN);
    if (isExpStart()) cond();
    expect(TokenType.SEMICN);
    if (checkType(TokenType.IDENFR) && isAssignStmt())
        forAssign("<ForStep>");
    expect(TokenType.RPARENT);
    stmt();
    break;
```

**第 539 行 · 插入**　isStmtStart() 开头。

`if (checkType(TokenType.FORTK)) return true;`

### 4　`semantic/SemanticAnalyse.java`

**第 937 行 · 插入**　analyseStmt() 的 switch 内，放在 case PRINTFTK 前。

```java
case FORTK -> {
    loopDepth++;
    try {
        for (AstNode item : children) {
            if ("<ForInit>".equals(item.getName())
                    || "<ForStep>".equals(item.getName()))
                checkAssignment(item);
            else traverse(item);
        }
    } finally {
        loopDepth--;
    }
    return;
}
```

### 5　`IRGenerator/IRExprGenerator.java`

**第 234 行 · 插入**　generateStmt() 的 switch 内，放在 case PRINTFTK 前。

```java
case FORTK -> {
    String test = newLabel(), body = newLabel();
    String step = newLabel(), end = newLabel();
    AstNode init = child(stmt, "<ForInit>");
    AstNode cond = child(stmt, "<Cond>");
    AstNode update = child(stmt, "<ForStep>");
    if (init != null) generateAssignment(init);
    emitLabel(test);
    if (cond == null) emitJump(body);
    else generateCond(cond, body, end);
    emitLabel(body);
    breakTargets.push(end);
    continueTargets.push(step);
    generateStmt(child(stmt, "<Stmt>"));
    continueTargets.pop();
    breakTargets.pop();
    emitLabel(step);
    if (update != null) generateAssignment(update);
    emitJump(test);
    emitLabel(end);
}
```

### 自测

无需输入，预期输出 `9`。

```c
int main() {
    int i, s = 0;
    for (i = 0; i < 5; i = i + 1) {
        switch (i) {
            case 1: continue;
            case 2: break;
        }
        s = s + i;
    }
    for (;;) break;
    printf("%d", s);
    return 0;
}
```

i 为 1 时 continue 去更新，i 为 2 时只退出 switch，仍要累加。结果是 0+2+3+4=9。若程序卡在 1，先查 continue 的目的标签。

## 模拟 10　多分支 `elif`

```text
Stmt → 'if' '(' Cond ')' Stmt { 'elif' '(' Cond ')' Stmt } [ 'else' Stmt ]
```

把条件和分支体分别按出现顺序收集。第 i 个条件只控制第 i 个分支，多出的最后一个语句才是 else。

`elif` 不能独立开头，不加进 `isStmtStart()`。现有语义分析会遍历全部孩子。每个命中分支最后都要跳公共出口，避免执行后续条件。

### 1　`lexer/TokenType.java`

**第 10 行 · 插入**　枚举，在 IDENFR 之前。

`ELIFTK,`

### 2　`lexer/TokenTypeMap.java`

**第 9 行 · 插入**　keywords，在 printf 映射之前。

`Map.entry("elif", TokenType.ELIFTK),`

### 3　`syntax/Parser.java`

**第 455 行 · 插入**　stmt() 的 IFTK 分支内，第一次 stmt() 之后，检查 else 之前。

```java
while (checkType(TokenType.ELIFTK)) {
    advance();
    expect(TokenType.LPARENT);
    cond();
    expect(TokenType.RPARENT);
    stmt();
}
```

### 4　`IRGenerator/IRExprGenerator.java`

**第 213–221 行 · 整段替换**　generateStmt() 的整个 case IFTK 分支。

```java
case IFTK -> {
    var tests = named(stmt, "<Cond>");
    var bodies = named(stmt, "<Stmt>");
    String end = newLabel();
    for (int i = 0; i < tests.size(); i++) {
        String yes = newLabel(), next = newLabel();
        generateCond(tests.get(i), yes, next);
        emitLabel(yes);
        generateStmt(bodies.get(i));
        emitJump(end);
        emitLabel(next);
    }
    if (bodies.size() > tests.size())
        generateStmt(bodies.get(tests.size()));
    emitLabel(end);
}
```

### 自测

无需输入，预期输出 `B`。

```c
int main() {
    int x = 2;
    if (x == 1) printf("A");
    elif (x == 2 || get_int()) printf("B");
    elif (get_int()) printf("C");
    else printf("D");
    return 0;
}
```

这个程序无须输入。第二个条件的左部为真，应跳过右部的 get_int，也应跳过第三个条件。

## 模拟 11　绝对值 `@x` 与取反 `~x`

```text
UnaryOp → '+' | '-' | '!' | '@' | '~'
```

假定绝对值只收 int，结果可表示；取反与原类型相同。`~x` 等于 `-1-x`，绝对值可算成 `x*(1-2*(x<0))`。

现有 `unaryExp()` 手写了一套判断。只改 `isUnaryOpStart()` 还不生效，必须让它真正被调用。IR 里原来除正号和 NOT 之外都会按负号处理，新分支要插在负号之前。

### 1　`lexer/TokenType.java`

**第 10 行 · 插入**　枚举，在 IDENFR 之前。

`ABSTK, BITNOTTK,`

### 2　`lexer/TokenTypeMap.java`

**第 9 行 · 插入**　keywords，在 printf 映射之前。

```java
Map.entry("@", TokenType.ABSTK),
Map.entry("~", TokenType.BITNOTTK),
```

### 3　`lexer/Lexer.java`

**第 114 行 · 插入**　scanSymbol() 的 switch 内。

```java
case '@': return new Token(TokenType.ABSTK, "@", line);
case '~': return new Token(TokenType.BITNOTTK, "~", line);
```

### 4　`syntax/Parser.java`

**第 524 行 · 插入**　isExpStart() 开头。

```java
if (checkType(TokenType.ABSTK) || checkType(TokenType.BITNOTTK))
    return true;
```

**第 628 行 · 插入**　isUnaryOpStart() 开头。

```java
if (checkType(TokenType.ABSTK) || checkType(TokenType.BITNOTTK))
    return true;
```

**第 660–662 行 · 整段替换**　unaryExp() 中手写的三个一元符号判断。

`else if (isUnaryOpStart()) {`

### 5　`semantic/SemanticAnalyse.java`

**第 842 行 · 插入**　analyseUnaryOp() 取到 operator 后、返回前。

```java
if (operator.getType() == TokenType.ABSTK && type != ExprType.INT) {
    report(operator, "e");
    return ExprType.ERROR;
}
```

### 6　`IRGenerator/IRExprGenerator.java`

**第 295 行 · 插入**　generateExpr() 的 UnaryOp 分支，NOT 后、默认负号前。

```java
if (op == TokenType.BITNOTTK) {
    Value r = emit(Operator.SUB, new Immediate(-1), value);
    yield charExpr(node) ? truncate(r) : r;
}
if (op == TokenType.ABSTK) {
    Value neg = emit(Operator.LT, value, new Immediate(0));
    Value twice = emit(Operator.MUL, neg, new Immediate(2));
    Value sign = emit(Operator.SUB, new Immediate(1), twice);
    yield emit(Operator.MUL, value, sign);
}
```

**第 430 行 · 插入**　evalConst() 的一元运算 switch 内。

```java
case ABSTK -> Math.abs(v);
case BITNOTTK -> ~v;
```

### 自测

输入 `0`（每行一个），预期输出 `9 -1 255`。

```c
int main() {
    const int a = @(-9);
    printf("%d %d %d", a, ~get_int(), (int)(~(char)0));
    return 0;
}
```

最后一项先在 8 位上取反，再转成 int，结果为 255。还要测 `return @x;`，用来检查表达式起始符。

## 模拟 12　幂运算 `a ** b`

```text
MulExp → MulExp '**' UnaryExp
```

假定整数底数、非负整数指数、零次幂为 1，和乘法同级且左结合。常量用 Java 快速幂；运行时交给 MIPS 循环，每次取指数最低位，然后将指数右移、底数平方。

`$t0`、`$t1`、`$t2` 在你当前寄存器池之外。先 load 两个源值再使用 `$t8` 作奇偶标志，避免破坏大偏移寻址。`fresh()` 生成唯一标签。POW 使用 mult，不能让后端跨越 POW 复用旧的 HI/LO。

### 1　`lexer/TokenType.java`

**第 10 行 · 插入**　枚举，在 IDENFR 之前。

`POWTK,`

### 2　`lexer/TokenTypeMap.java`

**第 9 行 · 插入**　keywords，在 printf 映射之前。

`Map.entry("**", TokenType.POWTK),`

### 3　`lexer/Lexer.java`

**第 119 行 · 插入**　scanSymbol() 的星号分支返回 MULT 前。

```java
if (!isAtEnd() && peek() == '*') {
    advance();
    return new Token(TokenType.POWTK, "**", line);
}
```

### 4　`syntax/Parser.java`

**第 709 行 · 替换原行**　mulExp() 的 while 条件。

原行

```java
while(checkType(TokenType.MULT) || checkType(TokenType.DIV) || checkType(TokenType.MOD)) {
```

换成以下代码。

```java
while (checkType(TokenType.MULT) || checkType(TokenType.DIV)
        || checkType(TokenType.MOD)
        || checkType(TokenType.POWTK)) {
```

### 5　`semantic/SemanticAnalyse.java`

**第 694 行 · 插入**　analyseArithmeticExpr() 排除 ERROR 后。

```java
if (operator.getType() == TokenType.POWTK
        && (left != ExprType.INT || right != ExprType.INT)) {
    report(operator, "e");
    return ExprType.ERROR;
}
```

### 6　`IRGenerator/IRExprGenerator.java`

**第 25 行 · 插入**　Operator 枚举开头。

`POW,`

**第 412 行 · 插入**　在 evalConst() 前加方法。

```java
public static int intPow(int a, int b) {
    int result = 1;
    while (b > 0) {
        if ((b & 1) != 0) result *= a;
        b >>>= 1;
        if (b != 0) a *= a;
    }
    return result;
}
```

**第 439 行 · 插入**　evalConst() 的二元运算 switch 内。

`case POW -> intPow(a, b);`

**第 449 行 · 插入**　binaryOperator() 的 switch 内。

`case POWTK -> Operator.POW;`

**第 540 行 · 插入**　infix() 的 switch 内。

`case POW -> "**";`

### 7　`backend/MipsGenerator.java`

**第 327 行 · 插入**　translate() 的 switch 内，在 case TRIANGLE 前。

```java
case POW -> {
    load(q.left(), "$t0");
    load(q.right(), "$t1");
    emit("li $t2, 1");
    String loop = fresh(), skip = fresh(), end = fresh();
    emit(loop + ":");
    emit("beq $t1, $zero, " + end);
    delay();
    emit("andi $t8, $t1, 1");
    emit("beq $t8, $zero, " + skip);
    delay();
    emit("mult $t2, $t0");
    emit("mflo $t2");
    emit(skip + ":");
    emit("srl $t1, $t1, 1");
    emit("mult $t0, $t0");
    emit("mflo $t0");
    jump(loop);
    emit(end + ":");
    save(q.result(), "$t2");
}
```

### 8　`optimize/Optimizer.java`

**第 469 行 · 插入**　fold() 的 switch 内。

`case POW -> IRGenerator.IRExprGenerator.intPow(l, r);`

### 自测

输入 `10`（每行一个），预期输出 `1024 -8 64`。

```c
int main() {
    int n = get_int();
    printf("%d %d %d", 2 ** n, (-2) ** 3, 2 ** 3 ** 2);
    return 0;
}
```

输入 10 得 1024。最后一项的 64 表明采用左结合。若题面规定右结合，答案应为 512，解析时要用右递归，不能使用这一版乘法循环。

## 模拟 13　三目表达式 `cond ? a : b`

```text
Exp → AddExp | Cond '?' Exp ':' Exp
```

两支都要语义检查，运行时只执行选中一支。`x>0 ? 7 : get_int()` 当 x 为正数时不应再读取输入。

`hasQuestion()` 在当前括号层找问号。`choose()` 用一个局部对象承接两个分支，再在出口读出。这样不同路径不会反复定义同一个临时量。全局初值也可能走 `evalConst`，关系和逻辑条件要能求值。

### 1　`lexer/TokenType.java`

**第 10 行 · 插入**　枚举，在 IDENFR 之前。

`QUESTION,`

### 2　`lexer/TokenTypeMap.java`

**第 9 行 · 插入**　keywords，在 printf 映射之前。

`Map.entry("?", TokenType.QUESTION),`

### 3　`lexer/Lexer.java`

**第 114 行 · 插入**　scanSymbol() 的 switch 内。

`case '?': return new Token(TokenType.QUESTION, "?", line);`

### 4　`syntax/Parser.java`

**第 571 行 · 插入**　在 exp() 前加方法。

```java
private boolean hasQuestion() {
    int par = 0, sub = 0;
    for (int k = 0; ; k++) {
        TokenType t = peekType(k);
        if (t == null || t == TokenType.SEMICN
                || t == TokenType.RBRACE) return false;
        if (par == 0 && sub == 0) {
            if (t == TokenType.QUESTION) return true;
            if (t == TokenType.COLON || t == TokenType.COMMA
                    || t == TokenType.RPARENT
                    || t == TokenType.RBRACK) return false;
        }
        if (t == TokenType.LPARENT) par++;
        if (t == TokenType.RPARENT) par--;
        if (t == TokenType.LBRACK) sub++;
        if (t == TokenType.RBRACK) sub--;
    }
}
```

**第 574 行 · 替换原行**　exp() 内的 addExp() 一行。

原行是 `addExp();`。换成下面的写法。

```java
if (hasQuestion()) {
    cond();
    expect(TokenType.QUESTION);
    exp();
    expect(TokenType.COLON);
    exp();
} else addExp();
```

### 5　`semantic/SemanticAnalyse.java`

**第 636 行 · 插入**　analyseExpr() 的 return switch 之前。

```java
if ("<Exp>".equals(node.getName()) && node.getChildren().size() == 5) {
    var ns = node.getChildren();
    ExprType cond = analyseExpr(ns.get(0));
    ExprType a = analyseExpr(ns.get(2));
    ExprType b = analyseExpr(ns.get(4));
    if (a == ExprType.ERROR || b == ExprType.ERROR
            || cond == ExprType.ERROR) return ExprType.ERROR;
    if ((cond != ExprType.INT && cond != ExprType.CHAR)
            || a != b || (a != ExprType.INT && a != ExprType.CHAR)) {
        report(ns.get(1).getToken(), "e");
        return ExprType.ERROR;
    }
    return a;
}
```

### 6　`IRGenerator/IRExprGenerator.java`

**第 3 行 · 插入**　import 区。

`import semantic.symbolTable.symbol.SymbolType;`

**第 276 行 · 插入**　在 generateExpr() 前加方法。

```java
private Value choose(AstNode exp) {
    var ns = exp.getChildren();
    boolean ch = charExpr(exp);
    String yes = newLabel(), no = newLabel(), end = newLabel();
    Symbol slot = new Symbol("__select_" + end,
        ch ? SymbolType.Char : SymbolType.Int, 2, -1);
    module.objects.put(slot, new ObjectInfo(
        slot, 1, false, ch, false, false, List.of()));
    Variable var = new Variable(slot);
    add(Operator.ALLOC, null, null, var);
    Value addr = emit(Operator.ADDR, var, null);
    Operator wr = ch ? Operator.STORE8 : Operator.STORE;
    generateCond(ns.get(0), yes, no);
    emitLabel(yes);
    add(wr, generateExpr(ns.get(2)), addr, null);
    emitJump(end);
    emitLabel(no);
    add(wr, generateExpr(ns.get(4)), addr, null);
    emitLabel(end);
    return emit(ch ? Operator.LOAD8 : Operator.LOAD, addr, null);
}
```

**第 278 行 · 插入**　generateExpr() 的 return switch 前。

```java
if ("<Exp>".equals(node.getName()) && nodes.size() == 5)
    return choose(node);
```

**第 387 行 · 插入**　charExpr() 的 return switch 前。

```java
if ("<Exp>".equals(node.getName()) && nodes.size() == 5)
    return charExpr(nodes.get(2));
```

**第 415 行 · 插入**　evalConst() 开头，int result 声明后。

```java
if ("<Exp>".equals(node.getName()) && nodes.size() == 5)
    return evalConst(nodes.get(0)) != 0
        ? evalConst(nodes.get(2)) : evalConst(nodes.get(4));
if (nodes.size() == 3 && "<LAndExp>".equals(node.getName()))
    return evalConst(nodes.get(0)) != 0
        && evalConst(nodes.get(2)) != 0 ? 1 : 0;
if (nodes.size() == 3 && "<LOrExp>".equals(node.getName()))
    return evalConst(nodes.get(0)) != 0
        || evalConst(nodes.get(2)) != 0 ? 1 : 0;
```

**第 439 行 · 插入**　evalConst() 的二元运算 switch 内。

```java
case EQ -> a == b ? 1 : 0;
case NE -> a != b ? 1 : 0;
case LT -> a < b ? 1 : 0;
case LE -> a <= b ? 1 : 0;
case GT -> a > b ? 1 : 0;
case GE -> a >= b ? 1 : 0;
```

### 自测

输入 `1`（每行一个），预期输出 `7 3 8`。

```c
int g = 2 < 3 ? 8 : 9;
int main() {
    int x = get_int();
    int y = x > 0 ? 7 : get_int();
    printf("%d %d %d", y, 0 ? 2 : 1 ? 3 : 4, g);
    return 0;
}
```

再把 x 设为 −1，第二行输入 9，第一项应为 9。`charExpr` 返回的是分支类型，不能用条件类型。这里只扩展 Exp，若题面要求 ConstExp 也支持三目，需另改 `constExp()`。

## 模拟 14　给 printf 加 `%b`

```text
FormatChar → '%d' | '%c' | '%s' | '%b'
```

假定 `%b` 消费一个 int，零打印 false，非零打印 true。词法已经整串生成 STRCON，无须给 `%b` 新开 Token。

格式项数和类型由 `checkPrintf()` 处理。生成输出时 `arg++` 只执行一次，完成布尔输出后用 continue 跳过原来的 d/c/s 分派。

### 1　`semantic/SemanticAnalyse.java`

**第 1195 行 · 插入**　checkPrintf() 的 switch(format) 内。

`case 'b' -> formalTypes.add(ExprType.INT);`

### 2　`IRGenerator/IRExprGenerator.java`

**第 353 行 · 替换原行**　generatePrintf() 判断格式符的一行。

原行

```java
if (c == '%' && i + 1 < format.length() && "dcs".indexOf(format.charAt(i + 1)) >= 0) {
```

换成以下代码。

```java
if (c == '%' && i + 1 < format.length()
        && "dcsb".indexOf(format.charAt(i + 1)) >= 0) {
```

**第 356 行 · 插入**　generatePrintf() 中 char spec 赋值后、原 add 之前。

```java
if (spec == 'b') {
    Value v = args.get(arg++);
    String yes = newLabel(), end = newLabel();
    emitBranchNonzero(v, yes);
    printLiteral("false");
    emitJump(end);
    emitLabel(yes);
    printLiteral("true");
    emitLabel(end);
    continue;
}
```

### 自测

输入 `-2`（每行一个），预期输出 `x=-2 b=true c=A`。

```c
int main() {
    int x = get_int();
    printf("x=%d b=%b c=%c\n", x, x, 'A');
    return 0;
}
```

输入 0 再测 false。`printf("%b");` 报 l，`printf("%b",'a');` 报 e。若 `%b` 要求打印二进制数，不能用本题的真假字符串逻辑。

---

**实测范围**　Java 17，课程版 `mars-2026-BUAA.jar`。用当前工程的临时副本分别编译两道回忆题，另做了一次合并编译。14 道模拟题各自从原工程独立编译。共做 24 组测试，优化、未优化各一次。44 次汇编运行的输出和 4 次前端错误检查均符合预期。文中额外建议的边界输入没有逐一运行。

**题目依据**　《2025 北航编译原理期中期末题目回顾(1)》的期末部分。第一题的 int 限制按今年同型赋值规则补充。模拟题的符号、优先级、合法类型与报错位置是练习设定。
