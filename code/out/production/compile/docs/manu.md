# 北航编译期末上机 · 从新文法到四元式

**2022—2025 复盘｜Java 编译器上机手册**

按题目要求查表，再到对应章节找方法和模板。路径均相对 `code/src`。Java 片段沿用所在方法的局部变量。

**本次新增**　[for 声明与跳转](#for-review) · [特殊幂与累乘](#pow-review) · [声明时输入](#input-review) · [bitand 与新增指令](#and-review) · [infix 与两种输出](#ir-format) · [自测程序](#new-tests)

**版本说明**　当前源码启用了 `for`、`**`、`get_int()` 和 `bitand`。2024、2025 年的条件声明、前缀 `++`、`cin`、`->` 仍保留为练习模板，当前源码已注释掉这些扩展的部分入口。查阅旧题时请区分历史实现和当前可直接运行的语法。

## 0　读题后先决定改哪里

| 题目出现的要求 | 先写在草稿上的问题 | 查阅 |
|---|---|---|
| 新增变量、循环头声明、条件声明 | 变量从哪里开始可见，到哪里失效？初始化执行几次？ | [第 2 节　声明与作用域](#decl) |
| 输入、赋值、交换、更新数组元素 | 目标地址是什么？要读旧值吗？要写回吗？ | [第 3 节　左值读写](#write) |
| 前缀、后缀、二元运算 | 优先级、结合性、结果类型、操作数求值次数是什么？ | [第 4 节　运算符](#op) |
| 条件、短路、循环、提前退出 | 真、假、回边、退出分别跳到哪个标签？ | [第 5 节　控制流](#flow) |
| 需要某条指令，想知道四个位置填什么 | 是产生新值、写指定位置，还是只改变控制流？ | [第 1 节　41 条四元式](#quad) |
| 样例通过，换个位置报错或开优化出错 | 从哪个阶段开始和预期不同？ | [第 6 节　排错与自测](#test) |

**判断改动范围。** 遇到声明时输入，先查现有初值能否调用函数。遇到循环头声明，把作用域和跳转分开检查。遇到新运算符，先看已有四元式能否组合出结果。`**` 复用乘法和跳转，`bitand` 新增 `AND`，两者都在乘除模这一层解析。

旧题也能按同样的方法拆分。2024 条件声明对应“创建作用域 → 初始化 → 取值判断”，前缀 `++` 对应“算出新值，保留原值”。2025 `cin` 对应“找到可写地址 → 输入 → 存入”，`->` 对应“两边各求值一次 → 用多条 IR 产生一个结果”。

### 源码定位表

| 层次 | 文件与搜索词 | 到这一层要确定的事 |
|---|---|---|
| 词法 | [TokenType](../lexer/TokenType.java) · [TokenTypeMap](../lexer/TokenTypeMap.java) · [Lexer](../lexer/Lexer.java) | 新关键字进 `getKeywords()` 对应的表，复合符号看 `scanSymbol()` |
| 语法 | [Parser](../syntax/Parser.java) · [AstNode](../syntax/AST/AstNode.java) | `stmt`、`unaryExp` 或某层二元表达式。画出直接子节点 |
| 语义 | [SemanticAnalyse](../semantic/SemanticAnalyse.java) · [SymbolTable](../semantic/symbolTable/symbol/SymbolTable.java) | `traverse` 分发，`analyseStmt` 管语句，`analyseExpr` 管类型，`bindings` 记录符号 |
| 中间代码 | [IRExprGenerator](../IRGenerator/IRExprGenerator.java) · [IrModule](../IRGenerator/IrModule.java) | `generateStmt` 产生动作，`generateExpr` 返回值，`generateCond` 接收两个跳转目标 |
| 输出 | [Compiler](../Compiler.java) · [Optimizer](../optimize/Optimizer.java) · [MipsGenerator](../backend/MipsGenerator.java) | 对比优化前后四元式，最后检查 `translate` 生成的指令 |

**拿到题先写一行等价程序。** 例如“在语句头定义一个局部变量并使用它”可以先写成 `{ int t = f(); if (t) work(t); }`。标出 `f()` 只执行一次、`t` 在右花括号后失效。由此就能决定在哪开作用域、在哪插入初始化、哪个地方只需读值。

<a id="quad"></a>

## 1　四元式怎么写

### 1.1　先分清值、对象、地址

`IRExprGenerator.Quad` 的字段依次是 `(operator, left, right, result)`。`quad_before.txt` 中的 `_` 对应 Java 的 `null`。最后一栏有时是标签、函数、立即数偏移或空位，按指令解释。

| Java 表达式 | 打印示例 | 用途 |
|---|---|---|
| `new Immediate(7)` | `7` | 编译时已知的数 |
| `new Temporary(nextTempId++)` | `%t3` | 保存计算结果或地址。编号由生成器分配 |
| `new Variable(symbol)` | `x@3` | 引用有身份的源语言对象，`@3` 是作用域编号 |
| `new Label(name)` | `L_0`、`str_0` | 分支目标或字符串标签 |
| `new Function(name)` | `@f` | 函数标识 |

```java
// 下列片段在 IRExprGenerator 内使用。lv 是已完成语义绑定的标量 LVal。
Symbol s = binding(lv);
Value p = generateVariableAddress(lv);  // &x 或 &a[j]
Value old = emit(isChar(s) ? Operator.LOAD8 : Operator.LOAD, p, null);
Value next = emit(Operator.ADD, old, new Immediate(1));
add(isChar(s) ? Operator.STORE8 : Operator.STORE, next, p, null);
```

只要求“表达式值加一”时，到 `next` 为止。要求“把结果写回”时才执行最后一行。`p` 保存地址，`old` 保存旧内容，`next` 保存新内容。三者在 Java 里都是 `Value`，编译 Java 时不会替你检查是否传反。

### 1.2　选 add 还是 emit

| 想做的事 | 在生成器中的写法 | 生成效果 |
|---|---|---|
| 产生一个新结果 | `Value t = emit(Operator.ADD, a, b);` | 自动分配临时量，追加 `(ADD,a,b,t)`，返回 `t` |
| 写指定的临时量 | `add(Operator.COPY, a, null, t);` | `t = a`，调用者提供目标 |
| 更新已初始化的累加器 | `add(Operator.ADD, t, a, t);` | 读旧 `t` 后写新 `t` |
| 对内存写入 | `add(Operator.STORE, v, p, null);` | `*p = v` |
| 产生输入结果 | `Value v = emit(Operator.READ_INT, null, null);` | 运行到这里才读取输入 |
| 只产生输出 | `add(Operator.PRINT_INT, v, null, null);` | 打印 `v`，没有结果 |

`emit` 内部调用 `add`。所以 `emit(...)` 之后不要再把同一条指令手动 `add` 一次。`add` 返回 `void`。源程序的变量按地址更新，循环内部的临时量可以显式指定为结果。不要把 `new Immediate(0)` 当成写入目标。

### 1.3　全部 Operator 参数速查

表内三栏对应 `left / right / result`。`t` 表示结果值，`p` 表示地址，`obj` 表示 `Variable`，`L` 表示 `Label`，`f` 表示 `Function`，`k`、`n` 通常是 `Immediate`。表中并列的指令共用参数布局。

**算术、比较与复制**

| Operator | left | right | result | 行为 |
|---|---|---|---|---|
| `ADD`、`SUB`、`MUL` | a | b | t | `a+b`、`a-b`、`a*b` |
| `DIV`、`MOD` | a | b | t | 整数商、余数。注意左右顺序 |
| `AND` | a | b | t | 整数按位与 `t = a & b`，左右都可以是运行时的值。见 [第 8.2 节](#and-review) |
| `EQ`、`NE` | a | b | t | 相等、不等，真为 1，假为 0 |
| `LT`、`LE`、`GT`、`GE` | a | b | t | 依次为 `<`、`<=`、`>`、`>=` |
| `COPY` | a | _ | t | 复制值，不对地址解引用 |
| `TRUNC8` | a | _ | t | 保留低 8 位，已有 `truncate(a)` |
| `MASK` | a | k | t | `a & k`，后端按立即数掩码处理 |
| `TRIANGLE` | n | _ | t | 优化器用的 `n*(n-1)/2`，不是任意区间和 |

**对象、地址与内存**

| Operator | left | right | result | 行为 |
|---|---|---|---|---|
| `ALLOC` | _ | _ | obj | 声明局部对象，大小从 `module.objects` 查 |
| `ADDR` | obj | _ | p | 取得对象首地址。数组形参取传入的基址 |
| `INDEX1` | p | j | t | 字符元素地址 `p+j` |
| `INDEX4` | p | j | t | 整数元素地址 `p+4*j`，传元素下标 |
| `LOAD`、`LOAD8` | p | _ | t | 读 4 字节整数、读 1 字节无符号字符 |
| `STORE`、`STORE8` | v | p | _ | 把 `v` 写到 `p`，分别写 4 字节、1 字节 |
| `ZERO` | p | n | _ | 从 `p` 开始清零 `n` **字节**，通常传 `info.size()` |

前端常规写法如表。优化后可能看到 `(LOAD,p,8,t)` 或 `(STORE,v,p,8)`，两个 8 都是**字节偏移**。前者读 `p+8`，后者写 `p+8`。传动态下标时用 `INDEX1/INDEX4`。

**跳转、函数和输入输出**

| Operator | left | right | result | 行为 |
|---|---|---|---|---|
| `LABEL` | _ | _ | L | 定义落点，`emitLabel(name)` |
| `JUMP` | _ | _ | L | 无条件跳转，`emitJump(name)` |
| `BRNZ` | v | _ | L | 非零跳转，零则执行下一条，`emitBranchNonzero(v,name)` |
| `FUNC`、`END` | _ | _ | f | 标记函数开始与结束 |
| `PARAM` | k | _ | obj | 第 k 个形参，序号从 0 开始 |
| `ARG` | v | k | _ | 第 k 个实参，先算完所有实参再依次发出 |
| `CALL` | f | n | t 或 _ | 调用有 n 个实参的函数，void 调用没有返回值 |
| `MEMO_CALL` | f | n | t | 优化器生成的带缓存调用，普通调用用 `CALL` |
| `RET` | v 或 _ | _ | _ | 返回值在左栏，void 留空 |
| `READ_INT`、`READ_CHAR` | _ | _ | t | 读整数、读字符 |
| `READ_STRING` | p | n | _ | 将字符串读入缓冲区，n 是容量 |
| `PRINT_INT`、`PRINT_CHAR` | v | _ | _ | 打印整数、字符 |
| `PRINT_STRING` | p 或字符串标签 | _ | _ | 打印字符串。固定文本可用 `printLiteral(text)` |

### 1.4　从四元式读回源程序

```text
(ALLOC, _, _, x@2)
(ADDR, x@2, _, %t0)
(STORE, 7, %t0, _)
(ADDR, x@2, _, %t1)
(LOAD, %t1, _, %t2)
(PRINT_INT, %t2, _, _)
```

前三条是 `int x = 7;`，后三条是 `printf("%d", x);`。第二次 `ADDR` 依然指向同一个对象。看到优化后它们消失时，先确认优化前是否正确，再看优化后是否直接输出了 7。

<a id="decl"></a>

## 2　遇到新增声明，按四步改

先把题中的变量分成三类。**用户写出的新名字**需要声明和作用域，**已经声明的名字**只需要查找和绑定，**编译器自己用的计数器**通常用 `Temporary`。看见“赋初值”先判断是哪一种。

### 2.1　第一步，在 Parser 中造出原有声明结构

对照 `Parser.varDecl()`、`varDef()`、`initVal()`。普通 `int x = f();` 的树如下。

```text
<VarDecl>
├─ INTTK int
├─ <VarDef>
│  ├─ IDENFR x
│  ├─ ASSIGN =
│  └─ <InitVal>
│     └─ <Exp> ... f()
└─ SEMICN ;
```

这里 `bType()` 直接把类型单词放进当前节点，工程中没有额外包一层 `<BType>`。`extractValDecl()` 正是按这个结构找类型。`VarDef` 表示具体定义，`LVal` 表示使用同一名字的某个位置。

| 文法要求 | 选择的入口 | 谁消耗分隔符 |
|---|---|---|
| 普通声明，允许逗号和结尾分号 | `varDecl()` | 它会消耗最后的 `;` |
| 头部只允许一项，沿用原来的可选初始化和数组规则 | `enterNode("<VarDecl>")` → `bType()` → `varDef()` → `exitNode()` | 外层处理 `)` 或 `;` |
| 头部必须是 `BType Ident = InitVal` | 用下面的专用小方法 | 外层处理 `)` 或 `;` |
| 给已有变量赋值 | `lVal()`、赋值符、`exp()` | 由语句处理，别建立新 `VarDef` |

**可放进 Parser 的模板**。适合只允许一个有初值的标量。方法名是建议新增的，现有 `stmt()` 的 `IFTK` 分支把同样的步骤直接写在分支内。

```java
private void headerDecl() {
    enterNode("<VarDecl>");
    bType();
    enterNode("<VarDef>");
    expect(TokenType.IDENFR);
    expect(TokenType.ASSIGN);
    initVal();
    exitNode();   // VarDef
    exitNode();   // VarDecl
}
```

外层读过关键字和左括号后，用 `checkType(INTTK)` 或 `checkType(CHARTK)` 判断分支，实际 Java 写法如下。

```java
if (checkType(TokenType.INTTK) || checkType(TokenType.CHARTK)) {
    headerDecl();
} else {
    cond();
}
expect(TokenType.RPARENT);
stmt();
if (checkType(TokenType.ELSETK)) {
    advance();
    stmt();
}
```

若题目增加全新的声明起始关键字，还要查 `isDeclStart()`、`decl()` 和 `blockItem()`。全局声明再查 `compUnit()` 的声明与函数分界。只扩展语句头时，保持普通声明入口不变。

### 2.2　第二步，在语义分析中决定作用域覆盖范围

把新语法翻译成带花括号的旧语法，画出变量可见期间。以条件头声明为例，新的作用域必须同时包住声明、真分支、假分支。即使两支都没有花括号，也要开这一层。

```text
外层 x@2
  levelUp()          → 当前作用域 3
  定义内层 x@3       → 两个分支都能查到 x@3
    进入分支的块      → extractBlock() 自己再开一层
    离开分支的块      → 回到作用域 3
  levelDown()        → 恢复作用域 2
后续使用 x           → 绑定到 x@2
```

在 `SemanticAnalyse.analyseStmt()` 中，`children` 是当前语句的直接孩子。以下写法适用于声明直接出现在语句头、需要按树顺序分析所有子节点的情况。

```java
case IFTK -> {
    if ("<VarDecl>".equals(children.get(2).getName())) {
        levelUp();
        try {
            for (AstNode child : children) {
                traverse(child);
            }
        } finally {
            levelDown();
        }
        return;
    }
}
```

- 下标 2 来自 `if ( <VarDecl> ) ...`。换文法重新数孩子，不能假定所有语句都是 2。
- 此处 `return` 阻止 `analyseStmt()` 末尾再次遍历。普通条件继续走末尾默认逻辑。
- 两个分支语义上都要检查，运行时只执行其中一个。不要在分析完真分支后提前 `levelDown()`。
- 复用 `traverse(decl)` 时，不要同时手调 `extractValDef`。同一声明登记两次会触发重定义。
- 如果语句还具有循环语义，同步管理 `loopDepth`。仅新增作用域不会让 `break` 或 `continue` 自动合法。

### 2.3　第三步，确认名字何时登记、使用处绑定给谁

在 [SemanticAnalyse.java](../semantic/SemanticAnalyse.java) 中用以下调用链检查，尤其适合定位“声明成功但后面找不到变量”。

| 方法 | 传入什么 | 完成什么 |
|---|---|---|
| `traverse(decl)` | `<VarDecl>` | 分发到 `extractValDecl`。单独传 `<VarDef>` 不会触发这条声明分支 |
| `extractValDecl(node)` | 整条声明 | 识别 `static`、类型单词，对每个定义调用 `extractValDef` |
| `extractValDef(isStatic,type,def)` | 一个 `<VarDef>` | 读取名字、数组信息，创建符号，登记、绑定，再检查初值 |
| `declare(symbol,token)` | 新符号、名字单词 | 加入当前作用域，同作用域重名报 `b` |
| `checkInitVal(init,variableType(st))` | `<InitVal>`、声明类型 | 检查初值内部表达式和类型，令其中引用也有绑定 |
| `findSymbol(name)` | 名字 | 先查本层，再沿 `scopeStack` 查父作用域 |
| `analyseLVal(lv)` | 一个使用处 | 检查名字与下标，将该 `<LVal>` 绑定到找到的符号，返回表达式类型 |

**只有无法复用声明结构时才手工登记。** 以下片段放在 `SemanticAnalyse`，假设 `typeNode` 是类型单词节点，`def` 首个孩子是名字，`init` 是可空的初值节点。

```java
Token id = def.getChildren().get(0).getToken();
String type = getBType(typeNode);  // 实际返回 "Int" 或 "Char"
SymbolType st = getType(false, false, type, false);
Symbol s = new Symbol(id.getLexeme(), st, level, scopeId);
declare(s, id);
bindings.put(def, s);
if (init != null) {
    checkInitVal(init, variableType(st));
}
```

`getType` 四个参数依次是“常量、静态、基本类型、数组”。`level` 记录嵌套深度，`scopeId` 区分同层不同块。当前实现先登记，再检查初值。若新题明确规定初值引用外层同名变量，必须按题意调整检查和绑定顺序。

**重点看 `bindings`。** 例如 `int x = 7; printf("%d", x);` 中，定义处 `def` 和使用处 `lv` 是两个节点，分别绑定到同一个 `Symbol`。离开作用域只恢复当前查找范围，已经记录的绑定继续有效。生成 IR 时直接 `binding(def)` 或 `binding(lv)`，不要在 IR 阶段重新按名字查找或创建同名符号。

### 2.4　第四步，生成存储对象和初始化代码

先看 `IRExprGenerator.generateDeclaration()` 和 `generateVarDef()`。拿到整条声明调用 `generateDeclaration(decl)`，只有一个定义时可直接调用 `generateVarDef(def)`，二选一。

```java
// 位于 generateStmt 的头部声明分支中，yes、no 是外层分配的标签。
AstNode decl = child(stmt, "<VarDecl>");
AstNode def = child(decl, "<VarDef>");
generateVarDef(def);             // 已经生成过初值表达式
Symbol s = binding(def);
Value p = emit(Operator.ADDR, new Variable(s), null);
Value v = emit(isChar(s) ? Operator.LOAD8 : Operator.LOAD, p, null);
emitBranchNonzero(v, yes);
emitJump(no);
```

当前标量头部也能用 `generateVariableAddress(def)`。它只找直接的 `<Exp>` 下标，初值中的 `<Exp>` 隔着 `<InitVal>`，不会被当成下标。`generateExpr(def)` 没有对应分支，不能代替取值。

| 对象 | `generateVarDef` 怎样处理 |
|---|---|
| 普通局部标量 | `module.objects.put` 登记布局 → `ALLOC` → 有初值时 `ADDR`、`generateExpr`、`STORE/STORE8` |
| 局部数组 | 长度用 `evalConst`。有初值时先 `ZERO`，再按元素地址写显式值 |
| 局部常量 | 初值经 `evalConst` 算出并保留，局部对象仍有分配和初始化指令 |
| 全局或静态对象 | 计算初值并写入 `ObjectInfo.initial`，交给数据段，跳过普通局部初始化路径 |

`ObjectInfo(symbol,length,array,bytes,global,parameter,initial)` 保存布局，`bytes` 表示按单字节元素存储。`ALLOC` 只是 IR 里的对象声明，具体栈槽或寄存器在后端决定。只写 `new Variable(s)` 不会登记布局，也不会初始化。

**如何确认初始化只执行了一次**。对 `int x=8; if(int x=get_int()) ... else ...`，本项目的 `quad_before.txt` 中，条件部分如下。

```text
(ALLOC, _, _, x@3)
(ADDR, x@3, _, %t1)
(READ_INT, _, _, %t2)
(STORE, %t2, %t1, _)
(ADDR, x@3, _, %t3)
(LOAD, %t3, _, %t4)
(BRNZ, %t4, _, L_0)
(JUMP, _, _, L_1)
```

只出现一条 `READ_INT`。判断使用 `%t4`，即读回的内容。若把初值交给 `generateExpr` 再算一遍，带输入或函数调用时会重复执行。若把 `%t3` 交给 `BRNZ`，检查的就是地址。

<a id="write"></a>

## 3　已有变量的输入、赋值与更新

### 3.1　新增一条有关键字的语句

以 `cin >> a[j];` 提炼出通用改法。先确定新语句的第一个单词、结束符、目的左值和副作用。

1. **识别。** 在 `TokenType.java` 加枚举。`TokenTypeMap.java` 登记关键字，如 `"cin" → CINTK`。`Lexer.scanSymbol()` 中识别 `>>` 为 `SHR`，同时保留 `>` 和 `>=`。`scanIdentifier()` 先读完整名字，所以 `cinema` 仍是普通标识符。
2. **解析。** `Parser.stmt()` 增加 `case CINTK`，并把 `CINTK` 加到 `isStmtStart()`。后者决定 `caseStmt()` 还会不会继续读下一条语句。
3. **检查。** `analyseStmt()` 调 `checkCin(node)` 后 `return`。参考 `checkAssignment()` 查常量，调用 `analyseLVal` 完成名字和下标检查以及绑定。
4. **生成。** `generateStmt()` 分发到 `generateCin(stmt)`。只想替换“值来自哪里”，通常可照搬 `generateAssignment` 的取地址与写回流程。

```java
// Parser.stmt() 使用冒号式 switch
case CINTK:
    advance();                // cin
    expect(TokenType.SHR);    // 当前源码此处直接 advance()
    lVal();                   // 覆盖 x 和 a[j]
    expect(TokenType.SEMICN);
    break;
```

```java
// SemanticAnalyse，子节点为 cin、>>、LVal、;
AstNode lv = node.getChildren().get(2);
Token id = lv.getChildren().get(0).getToken();
Symbol s = findSymbol(id.getLexeme());
if (s != null && isConstant(s)) {
    report(id, "h");
}
ExprType target = analyseLVal(lv);
```

`findSymbol` 只查名字。不要因其返回空就跳过 `analyseLVal`，否则漏掉 `c`。`target` 是目标类型，若新题要求只接受标量或只接受整数，在这里按题意判断。整数组名与单个数组元素的类型不同。

### 3.2　数组元素地址只计算一次

下面是整数输入的现有路径。`child` 取第一个直接匹配的孩子，`named` 按顺序取全部直接匹配的孩子。

```java
AstNode lv = child(stmt, "<LVal>");
Value p = generateVariableAddress(lv);
Value input = emit(Operator.READ_INT, null, null);
add(Operator.STORE, input, p, null);
```

实测 `int a[3]; int j=1; cin >> a[j];` 中与输入相关的几条指令如下。

```text
(ADDR, a@2, _, %t1)
(ADDR, j@2, _, %t2)
(LOAD, %t2, _, %t3)
(INDEX4, %t1, %t3, %t4)
(READ_INT, _, _, %t5)
(STORE, %t5, %t4, _)
```

`%t4 = base(a) + 4 * j`。若数组作为形参，`ADDR` 的后端实现会取出传入的基址。前端仍用同一个 `generateVariableAddress`。别在 `INDEX4` 之前手工把 `j` 再乘 4。

当前 `generateCin` 固定用 `READ_INT + STORE`，适合整数目标。若新题扩展到字符，先看要求读取整数还是字符，分别选择 `READ_INT` 或 `READ_CHAR`，再按**目标存储宽度**选 `STORE` 或 `STORE8`。二者是独立决定。

### 3.3　把一个左值改成读、改、写的语句

例如新题要求 `a[f()] += g();`，且规定先确定左侧再算右侧。语法层在 `isAssignStmt()` 同时检查普通名字后和数组右括号后的操作符，`stmt()` 保留操作符单词。语义层复用赋值检查并核实算术操作数类型。IR 层可按下列顺序产生指令。

```java
AstNode lv = child(stmt, "<LVal>");
Symbol s = binding(lv);
Value p = generateVariableAddress(lv);      // f() 只执行一次
Value old = emit(isChar(s) ? Operator.LOAD8 : Operator.LOAD, p, null);
Value rhs = generateExpr(child(stmt, "<Exp>"));
Value next = emit(Operator.ADD, old, rhs);
add(isChar(s) ? Operator.STORE8 : Operator.STORE, next, p, null);
```

- 只赋值时不取旧值。需要交换时先算两个地址，再读出两个旧值，最后交叉写入。
- 题目要求“有写回并返回旧值”时保留 `old`，要求返回新值时保留 `next` 并按结果类型处理。题目只要求计算时省去写回。
- 已经获得 `p` 后再调用 `generateExpr(lv)` 会重新计算下标。`a[f()]` 这种输入能立刻暴露重复调用。

<a id="op"></a>

## 4　新增运算符，先找优先级，再分两条求值路径

### 4.1　词法和语法入口

| 题目措辞 | Parser 中改哪里 | 使用什么结构 |
|---|---|---|
| 前缀，与一元正负号同级 | `isUnaryOpStart()`、`unaryExp()`，核对 `isExpStart()` | `UnaryOp UnaryExp`，递归解析右边 |
| 与乘、除、模同级 | `mulExp()` 的 `while` | 左边是已有 `MulExp`，右边调用 `unaryExp()` |
| 与加减同级 | `addExp()` 的 `while` | 右边调用 `mulExp()` |
| 关系或相等比较 | `relExp()`、`eqExp()` | 语义看 `analyseConditionExpr`，结果通常为整数真假值 |
| 短路运算 | `lAndExp()`、`lOrExp()` 和 `generateCond()` | 让控制流决定是否执行右边 |
| 新增独立优先级 | 在相邻两层之间插入方法 | 同步检查 `analyseExpr`、`generateExpr`、`evalConst`、`charExpr` 对新节点的处理 |

多字符符号在 `Lexer.scanSymbol()` 已经通过 `advance()` 取走第一个字符。再检查 `!isAtEnd()` 与 `peek()`，匹配后消耗第二个字符，否则返回原单字符。现有 `* / **` 可作为模板。单词形式的 `bitand` 走 `scanIdentifier()` 和关键字表。

```java
// Parser.mulExp() 中的左结合结构，ARROW 可换成同级的新 token
unaryExp();
while (checkType(TokenType.MULT) || checkType(TokenType.DIV)
        || checkType(TokenType.MOD) || checkType(TokenType.ARROW)) {
    wrapLeftOperand();
    advance();
    unaryExp();
}
```

`wrapLeftOperand()` 把已有孩子包成新的左孩子。`a op b op c` 因而得到 `(a op b) op c`。漏掉它就可能有五个直接孩子，而语义与 IR 默认按 `0、1、2` 读取。若文法要求右结合，应采用右递归。

**前缀运算要检查所有表达式入口。** `int y=++x;` 会直接进入 `exp()`。`return ++x;` 和 `f(++x)` 先用 `isExpStart()` 决定有没有表达式。`caseStmt()` 还通过 `isStmtStart()` 间接使用它。当前工程已让 `isExpStart()` 调用 `isUnaryOpStart()`，保留这个复用关系。

### 4.2　语义层先确定操作数和结果类型

- `analyseUnaryOp` 先分析操作数，拒绝整数组和 void。当前 `!` 得到 `INT`，其他一元操作沿用操作数类型。只读运算允许数字或表达式。若必须写回，额外检查可写左值与常量。
- `analyseArithmeticExpr` 当前要求两边是同型的 `INT` 或 `CHAR`。新运算沿用此规则时可直接复用。若题目规定结果恒为 `INT`，要同步检查 IR 的 `charExpr`。
- 如果新增完整 AST 类型，先在 `analyseExpr` 中接入。复用已有 `UnaryExp` 或 `MulExp` 节点时通常只需检查类型规则。

### 4.3　generateExpr 与 evalConst 分别写什么

| 入口 | 输入与结果 | 典型触发点 |
|---|---|---|
| `generateExpr(AstNode)` | 递归得到 `Value`，调用 `emit` 组装运行时运算 | 普通局部初值、右值、函数参数、返回值 |
| `evalConst(AstNode)` | 递归得到 Java `int`，直接求值 | 全局、静态、常量初值，数组长度 |
| `Optimizer.fold(...)` | 对已有四元式的常量操作数再计算 | 优化阶段。即使能折叠 `ADD`，也不能代替前面的 `evalConst` |

**一元模板。** 在 `generateExpr` 的 `<UnaryExp>` 分支里，先处理只有一个孩子的透传情况，再从 `<UnaryOp>` 取 token。下例沿用 `++` 的“只计算，不写回”语义。

```java
Value value = generateExpr(nodes.get(1));
TokenType op = first.getChildren().get(0).getToken().getType();
if (op == TokenType.PPLUS) {
    yield emit(Operator.ADD, value, new Immediate(1));
}
```

`evalConst` 对应分支已经拿到 `int v = evalConst(nodes.get(1));`，在其内部的 `switch` 中补 `case PPLUS -> v + 1;`。这里不用 `emit`，也不写源变量。`x = ++x;` 的写回来自外层赋值。

**二元模板。** `generateExpr` 的 `<MulExp>` 等分支先保留单孩子透传。下面以 2025 年的 `->` 为例，使用时需要相应的 token 与辅助方法。当前 `**` 和 `bitand` 的实际分流见第 7、8 节。

```java
if (nodes.size() == 1) yield generateExpr(nodes.get(0));
Value left = generateExpr(nodes.get(0));
Value right = generateExpr(nodes.get(2));
TokenType op = nodes.get(1).getToken().getType();
Value result = op == TokenType.ARROW
        ? generateArrow(left, right)
        : emit(binaryOperator(op), left, right);
yield charExpr(node) ? truncate(result) : result;
```

这段适用于两边都要执行的运算。函数调用或输入只求值一次，后续重复用 `left`、`right`。`evalConst` 的二元路径同样先递归得到 `a` 和 `b`，在调用 `binaryOperator` 前处理复合运算。当前 `->` 保证 `a <= b`，运行时生成闭区间累加循环，编译期直接计算 `(a+b)*(b-a+1)/2`。两条路径要给出相同结果。

### 4.4　什么时候要改 binaryOperator、优化器和后端

| 实现方式 | 要改哪里 |
|---|---|
| 新符号直接等价于现有二元指令 | `binaryOperator(TokenType)` 增加映射。再查 `evalConst` 的内层 `switch` 是否已覆盖映射后的指令 |
| 用已有操作组合，如求平均值、区间求和 | 在运行时和常量路径分别处理。若两条路径都在映射前分流，可不改 `binaryOperator` |
| 新的前缀一元操作 | 看 `UnaryExp` 两条路径，不经过普通二元映射 |
| 新的短路逻辑 | 改 `generateCond` 的分支生成，不能先求完两边再判断 |
| 现有 IR 无法表示，确实增加了 `Operator` | 除枚举外，逐一检查下列位置 |

新增 IR 指令时按顺序检查：

1. `IRExprGenerator.listing()`、`infix()` 和 `printIr()`。四元式打印是通用的，可读中间代码有自己的格式分支。
2. [Optimizer](../optimize/Optimizer.java) 的 `fold`、`simplify`、`eliminateDead`、`cleanup`。有输入、写内存、调用等副作用的指令，即使没有人使用返回值，也要保留行为。
3. [Liveness](../optimize/Liveness.java) 的 `definition` 和后继关系。新跳转要有正确的目标与顺序后继，明确读写哪些位置。
4. [MipsGenerator](../backend/MipsGenerator.java) 的 `translate`、`binary`。若涉及控制流，还要查 `generateFunction` 和 `branch`。用现有指令组合一般可以省去这一步。

<a id="flow"></a>

## 5　分支、短路、循环如何生成

### 5.1　先画标签，再填分支内容

`generateCond(cond, yes, no)` 接收条件树和两条去路。手上已经是普通 `Value v` 时，直接生成 `emitBranchNonzero(v, yes)` 和 `emitJump(no)`。这两种方式选一种。

```java
String yes = newLabel(), no = newLabel(), end = newLabel();
generateCond(child(stmt, "<Cond>"), yes, no);
List<AstNode> branches = named(stmt, "<Stmt>");

emitLabel(yes);
generateStmt(branches.get(0));
emitJump(end);                      // 真分支不能落入假分支

emitLabel(no);
if (branches.size() > 1) generateStmt(branches.get(1));
emitLabel(end);
```

头部声明只需替换条件生成部分，参见第 2.4 节。`newLabel()` 只产生名字，真正落地要调用 `emitLabel()`。需要“等于零时跳走”可写 `emitBranchNonzero(emit(Operator.EQ, v, new Immediate(0)), end);`。

**短路的核心是右侧指令放在哪里。**

| 条件 | 对左侧调用 | 到达 `next` 后 |
|---|---|---|
| `A && B` | `generateCond(A, next, no)` | `emitLabel(next)` 后生成 `generateCond(B, yes, no)` |
| `A \|\| B` | `generateCond(A, yes, next)` | 同上 |

测试 `if (0 && get_int()) ...` 后再读一个整数。若第一次输入被条件消耗，说明把右侧提前求值了。

### 5.2　新增循环语句的通用骨架

参考 `IRExprGenerator.generateStmt` 中的 `FORTK`。下面的等价模板沿用当前 AST 的名字，用 `child` 分别查可选节点。这里让循环体自然进入 `step`，源码中显式的 `emitJump(step)` 也能到达同一位置。错误现象和四元式见[第 7.1 节](#for-review)。

```java
String test = newLabel(), body = newLabel();
String step = newLabel(), end = newLabel();
AstNode decl = child(stmt, "<VarDecl>");
AstNode init = child(stmt, "<ForInit>");
AstNode condNode = child(stmt, "<Cond>");
AstNode update = child(stmt, "<ForStmt>");
AstNode bodyStmt = child(stmt, "<Stmt>");

if (decl != null) generateDeclaration(decl);
else if (init != null) generateAssignment(init);

emitLabel(test);
if (condNode != null) generateCond(condNode, body, end);
else emitJump(body);

emitLabel(body);
breakTargets.push(end);
continueTargets.push(step);
try {
    generateStmt(bodyStmt);
} finally {
    continueTargets.pop();
    breakTargets.pop();
}
emitLabel(step);
if (update != null) generateAssignment(update);
emitJump(test);
emitLabel(end);
```

- 普通 `while` 的 `continue` 回条件。带更新的循环应先去 `step`。`break` 一律去当前结构的出口。
- 分支里的普通花括号不压循环栈。`switch` 只压 `breakTargets`，嵌在循环内时 `continue` 仍指向外层循环。
- 语义层在循环体分析期间维护 `loopDepth++` 和 `finally` 中的 `loopDepth--`。若头部声明新变量，再用 `levelUp / levelDown` 包住整个循环。
- 更新部分若是专用节点，按其实际结构调用赋值生成方法。`generateStmt` 要求节点符合 `<Stmt>` 的孩子布局。不要把两个不同用途的 `<Stmt>` 都交给 `child`，它只取第一个。

### 5.3　只为表达式生成循环时，用临时量保存状态

当题目要求计算一个结果，用户没有新声明名字，直接让辅助方法接收已经算好的 `Value` 并返回 `Value`。这类内部循环不对应用户可以写 `break` 的语句，无需改变用户循环的跳转栈。

```java
// 闭区间累加。前提为 left <= right。
String loop = newLabel(), end = newLabel();
Value sum = new Temporary(nextTempId++);
Value i = new Temporary(nextTempId++);
add(Operator.COPY, left, null, i);
add(Operator.COPY, new Immediate(0), null, sum);
emitLabel(loop);
add(Operator.ADD, i, sum, sum);
emitBranchNonzero(emit(Operator.EQ, i, right), end);
add(Operator.ADD, i, new Immediate(1), i);
emitJump(loop);
emitLabel(end);
return sum;
```

用 `2 -> 4` 手算一次。进入循环时 `i=2,sum=0`，三次加完的状态是 `(2,2)`、`(3,5)`、`(4,9)`。每次先累加，再问“这一项是不是最后一项”。相等就跳到 `end`，所以用 `EQ`。若改成 `NE` 而目标仍是 `end`，第一轮就会提前退出。比较条件必须和**跳转目标**一起读。

注意 `i` 复制了左操作数。直接把 `left` 当作目的地会遇到立即数不可写、覆盖原值等问题。`sum` 和 `i` 跨轮次要使用同一个临时量，`emit` 每次生成新结果，适合一次性比较。Java 变量重新赋值不会让已经发出的四元式自动改用新编号。

**优化器关联。** 当前 `Optimizer.optimize()` 在函数内收集重复定义的 `Temporary` 到 `mutable`。`simplify()` 遇到它们会清理相关局部缓存，并跳过部分依赖单赋值的处理。若只有开优化时循环出错，对比前后两份四元式，找计数器、累加器是否被当成初始常数或错删。无需为每一个计数器新建源语言 `Symbol`。

<a id="test"></a>

## 6　注意事项、排错与验收

### 6.1　先看哪个输出文件

同目录的 [SysY.g4](./SysY.g4) 适合对照产生式。当前 `Compiler.main` 直接构造 Java 的 `Lexer` 和 `Parser`，修改文法参考文件不会自动改变编译器。以实际解析方法为准，特别是 `cin` 和 `->`。

| 先后 | 文件 | 检查动作 |
|---|---|---|
| 1 | `error.txt` | 先看首个报错行。存在错误时 `Compiler` 会提前返回，此时语法树和符号表输出可能为空 |
| 2 | `parser.txt` | 后序打印，先孩子后父节点。确认单词是否被拆开，是否生成 `VarDef`、`InitVal`、`UnaryOp` |
| 3 | `symbol.txt` | 检查同名声明是否属于不同作用域。具体使用处的绑定看四元式里的 `x@编号` |
| 4 | `quad_before.txt`、`ir_before.txt` | 前者查操作数位置，后者读计算顺序。数输入次数，追地址和值，检查分支落点 |
| 5 | `quad_after.txt`、`ir_after.txt` | 对比别名、折叠、分支删除。指令变少可能是合理优化，重点比较运行结果 |
| 6 | `mips.txt` | 检查 `lw/sw`、`lbu/sb`、分支和调用。用同一份输入分别执行两种模式的结果 |

**运行方式。** 在单独的测试目录放 `testfile.txt`，把下面的 `F:\homework\compile\code\src` 换成实际源码路径即可。编译器会覆盖当前工作目录里的输出文件。第一次生成的 MIPS 应在下一次运行前保存。

```powershell
$src = 'F:\homework\compile\code\src'
javac -encoding UTF-8 -sourcepath $src -d classes (Join-Path $src 'Compiler.java')
java -cp classes Compiler --no-opt
Get-Content -Encoding UTF8 error.txt
if (Test-Path mips.txt) { Copy-Item mips.txt mips_O0.txt }
java -cp classes Compiler --opt
if (Test-Path mips.txt) { Copy-Item mips.txt mips_O1.txt }
```

再用 MARS 分别运行当次成功生成的两个文件。`--no-opt` 选择优化前的指令交给后端，当前 `Compiler.main` 在两种模式下**都会调用** `Optimizer.optimize()` 来输出前后两份 IR。因此优化器内部抛异常时，切换这个选项也可能同样报错。额外的 `--ir` 会把选中的四元式复制为 `ir.txt`。

### 6.2　症状对应的第一检查点

| 症状 | 重点检查 |
|---|---|
| 普通初始化能用，`return` 或第一个实参不行 | `isExpStart()` 是否包含 `isUnaryOpStart()` |
| 普通块里能用，放进 `case` 后失败 | `isStmtStart()`、`caseStmt()` 是否识别新起始单词 |
| 只在常量、全局、静态、数组长度中异常 | `evalConst()` 是否分流到新操作，是否误进 `binaryOperator()` |
| 新声明报 `b`，或者出了语句仍能访问 | 作用域是否包住声明和所有可见位置，是否重复 `traverse` |
| 使用时报 `c`，或生成 IR 取不到绑定 | 定义是否走 `declare`，使用是否走 `analyseLVal`，取绑定的节点是否与登记节点一致 |
| `if (int x=0)` 仍进真分支 | `BRNZ` 拿到的是 `LOAD` 结果还是 `ADDR` 地址 |
| 输入少了一项、调用次数翻倍 | 重算初值、下标或操作数。统计 `READ_INT` 与 `CALL`，再结合跳转判断执行次数 |
| 数组写错位置 | `STORE` 左操作数放数据、右操作数放地址。确认 `INDEX4` 未重复乘 4，字符使用单字节访存 |
| 真分支结束又运行假分支 | 真分支末尾遗漏 `emitJump(end)` |
| `continue` 后循环卡住 | `for` 的 `continue` 去 `step`，`while` 去 `cond`。检查目标栈是否配对 |
| 条件已经为假，或执行 `break` 后仍循环 | `end` 必须放在 `emitJump(cond)` 之后，防止落入更新段 |
| `2 ** 3` 得到 625、25 或 3125 | 分别查自乘、重复计算底数平方、把底数当循环上界。见[第 7.2 节](#pow-review) |
| `未知二元运算 AND`，没有生成 MIPS | 看异常栈是否指向 `listing → infix`，检查输出符号。见[第 8.3 节](#ir-format) |
| `未知二元运算：BITAND`，只在常量路径失败 | 检查 `binaryOperator(BITAND)` 是否返回 `Operator.AND`，再查 `evalConst` |
| 关优化正确，开优化错误 | 从第一条改变行为的 IR 查 `mutable`、活跃性、跳转目标与副作用 |
| 缺分号没有报 `i` | `expect(SEMICN)` 是否被无条件 `advance()` 替换，是否被内层声明提前消费 |

`Parser.error()` 当前只为缺失 `;`、`)`、`]` 分别记录 `i`、`j`、`k`，缺失位置按前一个单词所在行。`expect(IDENFR)`、`expect(ASSIGN)` 或 `expect(SHR)` 在匹配时会前进，失配不会凭空增加新的错误码。新增错误类型和报错行号以题目规定为准。

### 6.3　可以直接复用的测试

以下四段用于回测 2024、2025 年扩展，需要启用对应语法。每段单独放入 `testfile.txt`。当前版本可直接运行的样例见[第 9 节](#new-tests)。

**A　声明、同名遮蔽、输入与分支**

```c
int main() {
    int x = 8;
    if (int x = get_int()) printf("%d ", ++x);
    else printf("%d ", x);
    printf("%d", x);
    return 0;
}
```

输入 `0` 应输出 `0 8`，输入 `7` 应输出 `8 8`。再把内层变量改为只在头部定义的名字，在整条语句之后访问，应报 `c`。

**B　常量路径、首实参、返回表达式和原值**

```c
int f(int x) { return ++x; }
int main() {
    const int k = ++4;
    int a = 3;
    printf("%d %d %d", k, f(++a), a);
    return 0;
}
```

预期 `5 5 3`。只测试 `int b=++a;` 覆盖不到前面三个入口。

**C　数组地址与写入**

```c
int main() {
    int a[3];
    int j = 1;
    cin >> a[j];
    printf("%d", a[j]);
    return 0;
}
```

输入 `42` 应输出 `42`。另测 `const int k=1; cin >> k;` 应报 `h`，对普通变量缺少输入语句的分号应报 `i`。分开测试，方便判断首个错误。

**D　运行时循环与操作数保持**

```c
int main() {
    int l = get_int();
    int r = get_int();
    printf("%d %d %d", l -> r, l, r);
    return 0;
}
```

依次输入 `2`、`4`，应输出 `9 2 4`。另测单项 `3 -> 3` 得 3、跨零 `-2 -> 1` 得 -2、优先级 `2 + 2 -> 4` 得 11。最后一项若得到 4，检查是否把运算放到了加法层。

### 6.4　提交前最后一分钟

- [ ] 原来的普通语句、单字符符号和旧优先级仍能用。
- [ ] 新语句在普通块、嵌套块、`case` 中都可识别。新运算在初始化、实参、返回和常量位置都试过。
- [ ] 变量先登记后使用，每个声明只分析一次。结束后能恢复外层同名变量。
- [ ] 判断用值，写入用地址。初始化、下标和输入只在规定时机执行一次。
- [ ] 两个分支、循环首尾、单次执行和提前退出都检查过。标签定义唯一，栈成对恢复。
- [ ] 单独测一个合法样例和一个应报错的样例。核对错误码、行号和两种模式下的运行结果。

## 7　2023 年复盘　变量的作用域与循环的执行顺序

<a id="for-review"></a>

### 7.1　for 头部声明、缺省项和跳转

**先拆成两个问题。** 编译时，名字 `i` 在哪些语句可见？运行时，每次经过 `continue`、`break` 或条件为假，下一条执行什么？前者查语义分析，后者查四元式。本次练习还补齐了今年文法里原本没有的普通 `for`。

#### 先核对入口和 AST

| 层次 | 在哪里查 | 本次实际做法 |
|---|---|---|
| 单词 | [TokenType](../lexer/TokenType.java)、[TokenTypeMap](../lexer/TokenTypeMap.java) | 声明 `FORTK`，再登记 `Map.entry("for", TokenType.FORTK)` |
| 语句 | [Parser](../syntax/Parser.java) 的 `stmt`、`isStmtStart` | `case FORTK` 读完整循环。`caseStmt` 通过 `isStmtStart` 判断还有没有下一条语句 |
| 初始化 | `forInit()` | `int i=0` 建 `<VarDecl> → <VarDef>`，`i=0` 建 `<ForInit>`，省略时两个节点都没有 |
| 条件和更新 | `cond()`、`forStmt()` | 分别生成 `<Cond>` 和 `<ForStmt>`。更新的三个孩子为 `<LVal>`、`=`、`<Exp>` |
| 循环体 | `stmt()` | 单条语句和带花括号的块统一由直接子节点 `<Stmt>` 承接 |

**省略项仍然要读分隔符。** 当前 `Parser.stmt()` 已读过 `for (` 后，循环头消费顺序如下。

```java
if (peekType() != TokenType.SEMICN) forInit();
expect(TokenType.SEMICN);
if (isExpStart() && !isAssignStmt()) cond();
expect(TokenType.SEMICN);
if (isAssignStmt()) forStmt();
expect(TokenType.RPARENT);
stmt();
```

两个 `expect(SEMICN)` 都由外层调用，内层定义再吃一次分号就会错位。判断条件前排除赋值，避免把 `i=i+1` 的第一个 `i` 当成完整条件。更新位置也要先确认是赋值，尤其是右括号缺失且下一项直接是 `{` 时。

#### 名字是否可见，与能否 break 是两件事

[SemanticAnalyse](../semantic/SemanticAnalyse.java) 的 `analyseStmt` 在 `FORTK` 分支中同时管理两组状态。

```java
case FORTK -> {
    loopDepth++;
    levelUp();
    try {
        for (AstNode child : children) traverse(child);
    } finally {
        loopDepth--;
        levelDown();
    }
    return;
}
```

- `levelUp()` 先于初始化声明。头部、条件、更新和循环体能查到同一个内层名字。`levelDown()` 使后续语句重新查到外层变量。若没有外层声明，循环后引用它应报 `c`。
- `loopDepth` 只影响 `break`、`continue` 合法性。只增加它会让同名变量在同一作用域中重定义，报 `b`。
- `traverse` 对 `<VarDecl>` 走普通声明，对 `<ForInit>` 和 `<ForStmt>` 调用 `checkAssignment`。省掉后者会漏检常量赋值 `h` 或丢失左值绑定。
- 语义遍历可以先访问更新节点再访问循环体。生成 IR 时必须按运行顺序排，更新在循环体之后。完整代码见[第 5.2 节](#flow)中的循环模板。

#### 画四个标签，手算两轮

以第 9 节样例 A 为例，未优化四元式中的 `L_0 / L_1 / L_3 / L_2` 依次承担 `cond / body / step / end`。标签编号按创建顺序分配，**执行先后看标签的实际位置和跳转**。

```text
       初始化 i = 0                 只执行一次
L_0    判断 i < 6         假 ───────────────┐
L_1    执行循环体                           │
       i == 2 时 continue ──┐              │
       i == 5 时 break ─────┼──────────────┤
       s = s + i           │              │
L_3    i = i + 1  ◀────────┘              │
       JUMP L_0                           │
L_2    循环后的第一条语句 ◀─────────────────┘
```

`i=2` 必须经过 `L_3` 变成 3。`i=5` 必须直接去 `L_2`，不再更新。若省略更新，仍保留 `step` 作为 `continue` 的落点，随后回条件。若省略条件，`cond` 后可直接顺序进入 `body`。

| 曾经出现的错误 | 观察到的现象 | 修正和复查 |
|---|---|---|
| 只加了枚举，漏登记关键字 | `number()` 报 `got LEQ <=` | 看第一个单词是否为 `IDENFR for`。解析错位后，报错位置常常晚于真正的原因 |
| `nodes.get(2).getName().equals(...)` | `for (;;)` 的第三个节点为分号，`getName()` 返回 `null` | 用 `"<ForInit>".equals(...)` 或直接 `child`。省略初始化时也不能默认存在声明 |
| 无条件调用 `generateCond` 或 `generateAssignment` | 省略条件或更新时空指针 | 各自判空。三个可选项相互独立 |
| `continueTargets.push(cond)` | `i=2` 时重复执行同一个 `continue` | `for` 压 `step`，`while` 压 `cond` |
| `end` 后面紧跟 `step` | 条件一开始就为假仍然死循环，`break` 也出不去 | `LABEL` 只标记位置。把 `end` 放在返回条件的 `JUMP` 后面 |
| 条件或更新只靠分隔符判空 | 缺 `)` 时误读块，缺分号时额外报 `c` | 对照本节的起始判断，再跑第 9 节的两个缺符号用例 |

<a id="pow-review"></a>

### 7.2　特殊幂 `**`　同一个表达式，两种计算路径

本题 `a ** b` 的含义是 `(a+b)` 的 `b` 次方。按本次约定，指数为正整数，不讨论溢出。原题保证右侧为常数。当前实现也允许普通运行时表达式提供正整数指数。

入口在 [Lexer.scanSymbol](../lexer/Lexer.java) 的 `*` 分支，连续两个星号得到 `MMULT`，单个星号仍为 `MULT`。[Parser.mulExp](../syntax/Parser.java) 把它与乘除模放在同一个循环里。`2 * 3 ** 2` 按 `(2*3) ** 2` 计算得 64，`2 + 3 ** 2` 得 27。

**运行时看 [IRExprGenerator.generateMMult](../IRGenerator/IRExprGenerator.java)。** `generateExpr` 先算好 `left` 和 `right`，后面只用这两个值，输入和函数调用不会因累乘而重复执行。

| 临时量 | 初始值 | 每轮会改变吗 |
|---|---|---|
| `temp` | `left + right` | 否，固定底数 |
| `sum` | `COPY temp` | 是，当前累乘结果 |
| `i` | 1 | 是，已计入的底数个数 |

```java
// sum 已经包含一个底数。i == 1 时，sum 就是 temp 的一次方。
emitLabel(loop);
emitBranchNonzero(emit(Operator.GE, i, right), end);
add(Operator.ADD, i, new Immediate(1), i);
add(Operator.MUL, sum, temp, sum);
emitJump(loop);
emitLabel(end);
return sum;
```

回到循环头时应总有 `sum = temp 的 i 次方`。拿 `2 ** 3` 跟踪，`(i,sum)` 应从 `(1,5)` 到 `(2,25)` 再到 `(3,125)`。只测指数 2，下面两种乘法错误恰好都看不出来。

| `2 ** 3` 的结果 | 对应错误 | 检查哪里 |
|---|---|---|
| 625 | `temp = temp * temp`，5 → 25 → 625 | 底数被覆盖 |
| 25 | `sum = temp * temp`，每轮都写回 25 | `MUL` 的左操作数要读取上轮 `sum` |
| 3125 | `i < a+b`，实际算成 5 的 5 次方 | `evalConst` 的上界用 `b` |
| 125 | `sum = sum * temp`，5 → 25 → 125 | 再用负底数和指数 1 验证 |

**编译期看 `evalConst`。** 此处 `count` 按当前代码存的是底数。指数始终是 `b`。在普通 `binaryOperator` 分发前处理 `MMULT`。

```java
long count = (long) a + b;
long sum = count;
for (int i = 1; i < b; i++) sum *= count;
result = (int) sum;
```

两条路径都复用已有运算，未增加 `Operator.MMULT`。常量、全局初值和数组长度都走编译期路径。曾经 `int a[1 ** 2]` 被分配为 27 个元素，程序只访问前 9 个元素，输出仍然正确。验证容量要看 `quad_before.txt` 开头的 `; object a@2 i32[9]`，仅看输出会漏掉这个错误。

## 8　2022 年复盘　复用输入与新增按位与

<a id="input-review"></a>

### 8.1　声明时输入　先试现有表达式能不能完成

本次用 `int a = get_int(), b = a + 2, c = get_int();` 检验。依次输入 5、9，三个变量应为 5、7、9。声明中只读取两次，且给 `b` 赋值时 `a` 已经可用。

| 跟踪顺序 | 本项目已有行为 |
|---|---|
| [Parser](../syntax/Parser.java) | `varDecl → varDef → initVal → exp`，继续走到 `unaryExp` 的函数调用分支 |
| [SemanticAnalyse](../semantic/SemanticAnalyse.java) | 内置函数表登记了返回整数的 `get_int`。定义变量后，`checkInitVal` 检查调用表达式 |
| [IRExprGenerator](../IRGenerator/IRExprGenerator.java) | 普通局部初值经过 `generateVarDef → generateExpr → generateCall`，发出 `READ_INT`，再由声明逻辑写入对象 |

这条路径已经覆盖单变量、逗号声明、混合初始化和分支内按需读入。**输入拼写要单独核实。** 2022 年的 `getint()` 在本工程仍会被当作未定义名字，报 `c`。本次练习保留今年的 `get_int()`。若试题严格指定旧拼写，就要另行支持它。不要把这条局部初始化路径用到要求编译期求值的全局或静态初值上。

<a id="and-review"></a>

### 8.2　bitand　从新单词到一条通用二元指令

`a bitand b` 对应整数按位与。`13 bitand 11` 的结果为 9，两个操作数都要取值。逻辑与 `&&` 有短路语义，条件只关心真假。两者即使名称里都有 `AND`，处理位置也不同。

#### 先定优先级

`bitand` 由 `Lexer.scanIdentifier` 查关键字表，`TokenTypeMap` 登记 `"bitand" → BITAND`。在 `Parser.mulExp()` 中让 `BITAND` 与 `MULT / DIV / MOD` 共用 `while`。`addExp` 先调用 `mulExp`，所以 `bitand` 高于加减。`wrapLeftOperand()` 把已经读完的部分包成左孩子，所以同级从左往右算。IR 递归读取这棵树，无需再次排列运算顺序。

设 `a=13`、`b=11`。用括号制造不同结果，可以判断是优先级还是结合性出错。

| 写法 | 实际分组 | 结果 |
|---|---|---:|
| `a bitand b * 2` | `(a bitand b) * 2` | 18 |
| `a bitand (b * 2)` | `a bitand 22` | 4 |
| `2 * a bitand b` | `(2 * a) bitand b` | 10 |
| `10 + a bitand b * 2` | `10 + ((a bitand b) * 2)` | 28 |

#### 再把一条指令接通

| 位置 | 本次改动或检查 | 漏掉后的现象 |
|---|---|---|
| `IRExprGenerator.Operator` | 增加 `AND` | 生成器不能引用新操作 |
| `generateExpr → generateBitAnd` | `return emit(Operator.AND, left, right);` | 普通局部表达式无法形成 `(AND,a,b,t)` |
| `binaryOperator(TokenType)` | `case BITAND -> Operator.AND;` | 常量路径先在 token 映射处报 `BITAND` |
| `evalConst` 的运算分支 | `case AND -> a & b;` | 已映射到 `AND`，但缺少编译期算法 |
| `infix(Operator)` | `case AND -> "&";` | `listing` 输出可读 IR 时抛出 `未知二元运算 AND` |
| [MipsGenerator.binary](../backend/MipsGenerator.java) | `case AND -> emit("and " + args);` | 后端不能翻译通用二元指令 |

**两处分发怎样配合。** 当前普通表达式单独调用 `generateBitAnd`，常量路径经过 `binaryOperator`。若以后新增的操作与一条二元指令一一对应，可以让普通表达式也走已有的 `emit(binaryOperator(op), left, right)`。两种运行时入口选一个即可。2022 年回忆题排除了常量表达式中的按位与，这次也补齐了这条路径，便于验证全局、常量和数组长度。

**为什么不能直接套用 `MASK`。** 当前后端将 `MASK` 和 `TRUNC8` 一起用 `andi` 处理，右侧不是立即数时会取默认掩码 255。`andi` 只能编码 16 位无符号立即数。通用 `AND` 由 `binary` 准备两个寄存器，使用 `and`，可以处理两个输入、负数和较大的掩码。输入 65539 时，`a bitand 65536` 应为 65536，`a bitand (-1)` 应为 65539。

**优化器是否需要改。** 本次未要求专门优化 `AND`。`Optimizer.fold` 遇到未处理的操作返回 `null`，保留计算，当前程序仍能生成正确结果。如果想让两个已知整数在优化阶段也能折叠，可在 `fold` 中加 `case AND -> l & r;`。该方法处理已有四元式，不能代替 `evalConst` 对声明的编译期求值。

<a id="ir-format"></a>

### 8.3　infix 的作用，以及为什么没有生成 mips.txt

拿 [2022 测试包](../../../docs/BUAA-2022-final-tests.zip) 的 `09-runtime` 为例。输入 13 和 11，关闭优化后，同一条操作能看到下面三种形式。

| 从哪里看 | 对应方法 | 本次实际输出 |
|---|---|---|
| `quad_before.txt` | `printIr` 直接打印操作符名称与三个字段 | `(AND, %t5, %t7, %t8)` |
| `ir_before.txt` | `listing` 把普通二元指令交给 `infix` 取中缀符号 | `%t8 = %t5 & %t7` |
| `mips.txt` | `translate → binary` 使用操作数寄存器与目标寄存器 | `and $t2, $t0, $t1` |

**同一份 `List<Quad>` 有两种文本展示方式。** `infix` 只决定中间的 `&` 怎样显示。把字符串改为 `"bitand"` 只会改变可读文本。MIPS 后端直接接收四元式列表，不会把文本读回来执行。

[Compiler.main](../Compiler.java) 的实际调用顺序决定了为什么格式化失败也能挡住后端。

```text
generate → 取优化前列表 → optimize → 选定交给后端的列表
    → listing(before / after)    写 ir_before.txt、ir_after.txt
    → printIr(before / after)    写 quad_before.txt、quad_after.txt
    → MipsGenerator.generate     写 mips.txt
```

新加 `AND` 后若 `infix` 落入 `default` 抛异常，后续文件都来不及写。此时 `error.txt` 可能为空，因为词法、语法和语义检查早已结束。先看异常栈里的方法名，再按下表定位。

| 报错位置 | 查什么 |
|---|---|
| `binaryOperator`，提示 `BITAND` | 词法枚举能否映射成 IR 操作符 |
| `evalConst`，提示非常量算术运算 | 已有 IR 操作符能否在编译时算出值 |
| `infix`，提示 `AND` | 可读 IR 的打印分支 |
| `MipsGenerator.binary`，提示未知计算指令 | 后端的指令翻译分支 |

<a id="new-tests"></a>

## 9　考前自测　用一个样例同时检查几个问题

每段单独放进 `testfile.txt`，分别运行 `--no-opt` 和 `--opt`。先比结果，有疑问再翻 `quad_before.txt`。下列标签与临时量编号来自本次运行，修改程序后以实际编号为准。

### A　能跳过一轮、提前退出并恢复外层变量吗

```c
int main() {
    int i = 9, s = 0;
    for (int i = 0; i < 6; i = i + 1) {
        if (i == 2) continue;
        if (i == 5) break;
        s = s + i;
    }
    printf("%d %d", s, i);
    return 0;
}
```

预期 `8 9`。实际累加 `0+1+3+4`。检查 `continue` 跳 `L_3`，`break` 跳 `L_2`，循环内访问 `i@3`，最后输出取 `i@2`。

再单独测三个边界。把表内代码放在 `int main() {` 后面的第 2 行，后面接 `return 0;` 和右花括号。

| 第 2 行 | 预期 |
|---|---|
| `int i=0; for(;;){i=i+1; if(i==3) break;} printf("%d",i);` | 输出 `3` |
| `for(int i=0;i<3; {i=i+1;}` | 缺右括号，`error.txt` 为 `2 j` |
| `for(int i=0; i=i+1){if(i==3)break;}` | 省略条件且少一个分号，只报 `2 i` |

### B　常量与运行时是否一致，输入有没有被重复执行

```c
int main() {
    const int k = 2 ** 3;
    int x = get_int();
    printf("%d %d %d %d", k, x ** 3, x, get_int());
    return 0;
}
```

分两行输入 2、9，预期 `125 125 2 9`。第一项检查 `evalConst`，第二项检查 `generateMMult`，第三项检查操作数未被覆盖，最后一项检查输入顺序。另用 `get_int() ** 3` 直接测试带副作用的左操作数，见 [2023 测试包](../../../docs/BUAA-2023-final-tests.zip) 的 `10-power-input`。

### C　按位与是否接受两个变量，分组是否正确

```c
int main() {
    int a = get_int(), b = get_int();
    printf("%d %d %d %d", a bitand b, a bitand b * 2,
           a bitand (b * 2), 10 + a bitand b * 2);
    return 0;
}
```

分两行输入 13、11，预期 `9 18 4 28`。若指令顺序正确而结果错误，检查 `AND` 两个操作数是否都参与计算。若第一条 `AND` 就报错，先区分是打印阶段还是后端。

**本轮复测范围。** 两年测试包各 12 组，另测 13 组边界与诊断用例。2022 年包中旧拼写仅在临时测试副本里替换为 `get_int()`。另测旧名 `getint()` 仍按未定义标识符报 `c`。两种优化模式均核对了预期输出或错误码。
