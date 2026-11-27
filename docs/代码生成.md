# 代码生成

本次文档主要说明编译器中的两个部分：

1. 由源代码生成中间表示IR（这里使用四元式进行表示）
2. 由中间表示生成后端代码（这里生成 MIPS 代码）

## 总体结构

本次需要完成的内容主要就是编译器的中端和后端的内容，中端主要负责 源代码到中间表示的转化，后续可能还需要增加对于中间表示的代码优化。后端主要负责从中间表示到MIPS的转换。新增文件结构如下：

```txt
src
├── IRGenerator
│   ├── IRExprGenerator.java
│   └── IrModule.java
├── backend
│   └── MipsGenerator.java
```

这个地方我认为比较困难的点在于：

1. 对于中间表示的基本形式的定义
2. 对于中间表示具体代码的生成

至于 MIPS 的生成虽然也有难度，但是在生成了 IR 的基础上进行生成相较而言还行。

## 中间表示IR（四元式）的定义和具体生成

说实话这个地方如果自己写感觉确实太难了，对于四元式的定义巴拉巴拉的本人而言确实没有什么心得，这里的 IR 的具体定义都是让 gpt 直接生成的。这里采用和课本中类似的四元式的结构：`(operator, left, right, result)` ，第一个 `operator` 为操作符，然后分别是左操作数，右操作数和最后的结果。中间代码的指令集如下：



| 四元式                         | 语义                                          |
| ------------------------------ | --------------------------------------------- |
| `(ADD, a, b, t)`               | `t = a + b`                                   |
| `(SUB, a, b, t)`               | `t = a - b`                                   |
| `(MUL, a, b, t)`               | `t = a * b`                                   |
| `(DIV, a, b, t)`               | 有符号整数除法，商向零截断                    |
| `(MOD, a, b, t)`               | 有符号整数取余                                |
| `(EQ/NE/LT/LE/GT/GE, a, b, t)` | 比较，成立为 `1`，否则为 `0`                  |
| `(TRUNC8, a, _, t)`            | `t = a & 255`，保留低 8 位                    |
| `(ALLOC, _, _, v)`             | 声明局部存储对象，大小由对象表决定            |
| `(ADDR, v, _, t)`              | 取得对象地址；数组形参取得传入的数组首地址    |
| `(INDEX1, p, i, t)`            | `t = p + i`，计算字符数组元素地址             |
| `(INDEX4, p, i, t)`            | `t = p + 4*i`，计算整数数组元素地址           |
| `(LOAD, p, _, t)`              | 从地址 `p` 读取 4 字节整数                    |
| `(LOAD8, p, _, t)`             | 从地址 `p` 读取 1 字节，并零扩展              |
| `(STORE, a, p, _)`             | 向地址 `p` 写入 4 字节                        |
| `(STORE8, a, p, _)`            | 向地址 `p` 写入 `a` 的低 8 位                 |
| `(ZERO, p, n, _)`              | 从地址 `p` 开始，将连续 `n` **字节**清零      |
| `(LABEL, _, _, L)`             | 定义标签 `L`                                  |
| `(JUMP, _, _, L)`              | 无条件跳转到 `L`                              |
| `(BRNZ, a, _, L)`              | 当 `a != 0` 时跳转，否则执行下一条指令        |
| `(FUNC, _, _, @f)`             | 函数 `f` 开始                                 |
| `(END, _, _, @f)`              | 函数 `f` 结束标记                             |
| `(PARAM, i, _, v)`             | 将第 `i` 个传入参数绑定到形参对象 `v`         |
| `(ARG, a, i, _)`               | 为下一次调用准备第 `i` 个实参                 |
| `(CALL, @f, n, t)`             | 调用 `f`，参数数量为 `n`，返回值写入 `t`      |
| `(CALL, @f, n, _)`             | 调用无返回值函数                              |
| `(RET, a, _, _)`               | 返回值 `a` 并退出当前函数                     |
| `(RET, _, _, _)`               | 无值返回                                      |
| `(READ_INT, _, _, t)`          | 读取整数                                      |
| `(READ_CHAR, _, _, t)`         | 读取字符，结果限制在 `0～255`                 |
| `(READ_STRING, p, n, _)`       | 向地址 `p` 指向的缓冲区读取字符串，容量为 `n` |
| `(PRINT_INT, a, _, _)`         | 输出整数                                      |
| `(PRINT_CHAR, a, _, _)`        | 输出字符                                      |
| `(PRINT_STRING, p, _, _)`      | 输出地址 `p` 指向的零结尾字符串               |

接下来的问题在于如何从源代码生成对应的中间表示。

这里选择一个具体的例子用于后续的说明：

```C
int classify(char ch) {
    if (ch >= 'A' && ch <= 'Z') {
        return 1;
    }
    if (ch >= 'a' && ch <= 'z') {
        return 2;
    }
    if (ch >= '0' && ch <= '9') {
        return 3;
    }
    return 4;
}
char toUpper(char ch) {
    int value;
    if (ch >= 'a' && ch <= 'z') {
        value = (int)ch - (int)'a' + (int)'A';
        return (char)value;
    }
    return ch;
}
int main() {
    char input[13];
    char normalized[13];
    int count[5] = {0, 0, 0, 0, 0};
    int i = 0;
    int kind;
    int score = 0;
    while (i < 12) {
        input[i] = (char)get_char();
        normalized[i] = toUpper(input[i]);
        kind = classify(input[i]);
        count[kind] = count[kind] + 1;
        switch (kind) {
        case 1:
            score = score + 4;
            break;
        case 2:
            score = score + 3;
            break;
        case 3:
            score = score + 2;
            break;
        default:
            score = score + 1;
        }
        i = i + 1;
    }
    input[12] = '\0';
    normalized[12] = '\0';
    printf("raw=%s\n", input);
    printf("upper=%s\n", normalized);
    printf("U=%d L=%d D=%d O=%d\n", count[1], count[2], count[3], count[4]);
    printf("score=%d\n", score);
    i = 11;
    printf("reverse=");
    while (i >= 0) {
        printf("%c", normalized[i]);
        i = i - 1;
    }
    printf("\n");
    return 0;
}
```



### `IrModule` 的类设计

`IrModule`类主要用于记录源代码中符号和具体的对象的关联，这里首先定义一个具体的对象：

```java
    public record ObjectInfo(Symbol symbol, int length, boolean array, boolean bytes,
                             boolean global, boolean parameter, List<Integer> initial) {
        // 1. 如果是一个形参，并且是一个数组，需要保存其对应的地址，一个指针固定4个字节
        // 2. 如果不是形参，那就需要其具体的对象的大小，就是length * 每个元素的字节数
        public int size() { return parameter && array ? 4 : Math.multiplyExact(length, bytes ? 1 : 4); }
    }
```

- 这里的  `ObjectInfo` 用来记录这个源代码中具体的对象。
- `symbol`是这个对象对应的符号，`length`记录这个对象包含了多少个元素，如果是一个普通变量，那么这个length就为1，如果是一个数组类型，那这个length就是数组的长度，
- `array` 用来记录这个对象是否为一个数组类型，主要用来区分`int a` 和 `int a[1]` ，
- `bytes` 用来判断对象是否按照字节存储，如果为true， 就是char类型的，按照 1 个字节进行保存， 如果为false，这里就是int类型，每个元素4个字节；
- `global` 用来判断这个对象是否为一个全局变量； 
- `parameter` 用来判断这个对象是否为某一个函数的参数；
- 最后的 `initial` 用来记录初始化的值，如果是普通变量，那就一个值，如果是数组，就有length个值。

上面用来记录普通的符号，对于函数这种特殊的符号使用新的一个类进行记录：

```java
    public record FunctionInfo(String name, List<Symbol> parameters,
                               boolean returnsChar, boolean returnsVoid) {}
```

*  `name` ： 函数的名称
* `parameters` ： 函数的参数列表，按照声明顺序
* `returnsChar`： 是否返回 char 类型
* `returnsVoid`： 是否没有返回值，当既不是没有返回值，也不是返回char时，就是返回int类型

除此之外，这个类中还有几个 Map 用来将符号和对象进行对应起来，方便后续查找和使用：

```java
    /* 将符号和其对应的ObjectInfo对应起来 */
    public final Map<Symbol, ObjectInfo> objects = new LinkedHashMap<>();
    /* 将函数名称和其独赢的FunctionInfo对应起来 */
    public final Map<String, FunctionInfo> functions = new LinkedHashMap<>();
    /* 用来对于字符串常量进行记录，后续通过 str_0 这种标签获得对应的字符串的值 */
    public final Map<String, String> strings = new LinkedHashMap<>();
    /* 四元式的list，这里存储最后生成的IR */
    public final List<Quad> instructions = new ArrayList<>();
```

这里的 `strings` 这个表，相当于对当前这个源代码中的这个字符串加上了一个标签，后续直接通过这个标签就可以访问对应的具体对象了。

## 对语法分析器的部分修改

这里为了后续的方便，可以在语法分析器中增加一些内容：

```java
    private final Map<AstNode, Symbol> bindings =
            new IdentityHashMap<>();

    public Symbol getBinding(AstNode node) {
        Symbol symbol = bindings.get(node);

        if (symbol == null) {
            throw new IllegalStateException(
                    "节点没有绑定符号：" + node.getName()
            );
        }
        return symbol;
    }
```

定义完这个Map之后，就在定义符号的每一个树节点处增加一个：

```java
        bindings.put(node, symbol);
```

这样就方便后续生成中间代码的时候，通过当前 AST node 直接获得对应的符号，再进一步获得其对应的对象，方便后续步骤。



## 中间代码生成

在 `IRExprGenerator` 中还有很多中间类，这里先介绍这些中间类：

```java
    public interface Value {}
    // 立即数
    public record Immediate(int value) implements Value {}
    // 临时变量，用来存储 IR 运行的结果
    public record Temporary(int id) implements Value {}
    // 代码标签 || 字符串标签
    public record Label(String name) implements Value {}
    // 变量的存储对象
    public record Variable(Symbol symbol) implements Value {}
    // 函数目标
    public record Function(String name) implements Value {}
```

可以看到，这里定义的立即数，临时变量，标签，具体的存储对象，甚至是函数都是 `Value` 的子类。这是有很大的优越性的：我们就可以把我们的目标四元式定义为： 

```java
public record Quad(Operator operator, Value left, Value right, Value result) {}
```

这里除了这些还有一些辅助函数：

```java
  	public List<Quad> getInstructions() { return List.copyOf(instructions); }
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

    // named() 用来查找当前节点的子节点中名称为name的子节点，返回所有对应子节点
    private static List<AstNode> named(AstNode node, String name) {
        return node.getChildren().stream().filter(n -> name.equals(n.getName())).toList();
    }
    // child() 用来查找named找到的所有的子节点中的第一个
    private static AstNode child(AstNode node, String name) {
        return named(node, name).stream().findFirst().orElse(null);
    }

    // 判断符号存储的类型
    private static boolean isArray(Symbol symbol) { return symbol.getSymbolType().name().endsWith("Array"); }
    private static boolean isChar(Symbol symbol) { return symbol.getSymbolType().name().contains("Char"); }

    // 使用语义分析得到的节点和符号的关系，通过AST节点获得对应的符号
    private Symbol binding(AstNode node) {
        if (semantic == null) throw new IllegalStateException("生成变量/调用 IR 需要语义绑定");
        return semantic.getBinding(node);
    }
```

实际上生成中间代码就是一个函数：

```java
    public void generate(AstNode root) {
        if (semantic == null || !semantic.getErrorContent().isEmpty()) {
            throw new IllegalStateException("请先完成无错误的语义分析");
        }
        instructions.clear(); module.objects.clear(); module.functions.clear(); module.strings.clear();
        nextTempId = nextLabelId = 0;
        globalDeclaration = true;
        for (AstNode node : root.getChildren()) {
            if (node.isTerminal()) continue;
            if ("<ConstDecl>".equals(node.getName()) || "<VarDecl>".equals(node.getName())) {
                generateDeclaration(node);
            } else {
                globalDeclaration = false;
                generateFunction(node);
            }
        }
    }
```

也就是说从生成的 AST 根节点开始，对于 main 函数之前，要不然就是全局变量的定义，要不然就是一些其他函数的定义。而且由于文法定义为：

```
compUnit
    : decl* funcDef* mainFuncDef EOF
    ;
```

也就是说首先必定式全局变量的定义，然后才是函数部分，最后main函数，所以这个主生成函数可以写的非常简洁，从根节点开始，先找到定义变量的位置，如果有那就是全局变量的定义，如果遇到了别的（函数定义）那就意味着全局参数定义结束了，后面都是对于函数的定义。

### 变量处理

这里我们先说说对于这个全局的变量定义是如何处理的，也就是这个 `generateDeclaration` 的具体逻辑。

实际上无论是 `constDecl` 还是 `varDecl` 其实本质相同，他们生成声明变量都在对应的 Def 中：

```java
    // 对于变量的声明只有 <VarDef> 和 <ConstDef>
    private void generateDeclaration(AstNode node) {
        for (AstNode definition : node.getChildren()) {
            if ("<VarDef>".equals(definition.getName()) || "<ConstDef>".equals(definition.getName())) {
                generateVarDef(definition);
            }
        }
    }

    public void generateVarDef(AstNode node) {
        Symbol symbol = binding(node);
        AstNode dimension = child(node, "<ConstExp>");
        int length = dimension == null ? 1 : evalConst(dimension);
        if (length <= 0) throw new IllegalArgumentException("数组长度必须大于 0");
        AstNode init = child(node, "<InitVal>");
        if (init == null) init = child(node, "<ConstInitVal>");
        boolean constant = symbol.getSymbolType().name().startsWith("Const");
        boolean global = globalDeclaration || symbol.getSymbolType().name().startsWith("Static");
        List<Integer> initial = new ArrayList<>();
        List<AstNode> expressions = new ArrayList<>();
        String literal = null;
        if (init != null) {
            for (AstNode item : init.getChildren()) {
                if ("<Exp>".equals(item.getName()) || "<ConstExp>".equals(item.getName())) expressions.add(item);
                if (item.isTerminal() && item.getToken().getType() == TokenType.STRCON) {
                    literal = decodeLiteral(item.getToken().getLexeme());
                }
            }
        }
        // 如果使用string来初始化 char[]，通过这个string得到初始化list
        if (literal != null) {
            for (int i = 0; i < Math.min(length, literal.length()); i++) initial.add((int) literal.charAt(i));
        } else if (global || constant) {
            for (AstNode expression : expressions) initial.add(evalConst(expression));
        }
        if (initial.size() > length || expressions.size() > length) {
            throw new IllegalArgumentException("初始化元素超过对象长度");
        }
        if (global || constant || literal != null) {
            while (initial.size() < length) initial.add(0);
            // char 类型保证其中元素大小在 0-255 之间
            if (isChar(symbol)) initial.replaceAll(v -> v & 255);
        }
        ObjectInfo info = new ObjectInfo(symbol, length, isArray(symbol), isChar(symbol), global, false, List.copyOf(initial));
        module.objects.put(symbol, info);

        // 对于 global 对象，初始化数据已经登记到 module.objects 中，后面统一作为全局数据生成，不需要继续生成局部变量的初始化指令
        if (global) return;

        add(Operator.ALLOC, null, null, new Variable(symbol));
        if (init == null) return;
        // 获得当前对象的首地址
        Value base = emit(Operator.ADDR, new Variable(symbol), null);
        // 先清零尾部，再依次执行显式初始化表达式。通过 ZERO 把从base开始长度为 info.size() 的全部置为0
        if (info.array()) add(Operator.ZERO, base, new Immediate(info.size()), null);
        int count = initial.isEmpty() ? expressions.size() : initial.size();
        for (int i = 0; i < count; i++) {
            Value v = initial.isEmpty() ? generateExpr(expressions.get(i)) : new Immediate(initial.get(i));
            // 地址向后偏移
            Value address = i == 0 ? base : emit(info.bytes() ? Operator.INDEX1 : Operator.INDEX4, base, new Immediate(i));
            add(info.bytes() ? Operator.STORE8 : Operator.STORE, v, address, null);
        }
    }
```

对于具体的IR的生成，对于一个全局变量来说，需要把他记录到 `module.object` 中，并给其记为全局变量。这个里面使用了很多辅助函数这里不再一一赘述。

对于一个对象来说，这段代码的目的就是为了 ` ObjectInfo info = new ObjectInfo(symbol, length, isArray(symbol), isChar(symbol), global, false, List.copyOf(initial));` ，前面的代码都是在为这一句做准备，在成功的创建了一个这样的对象之后，我们还需要把他转换成中间代码：那就看当前这个对象是否为全局变量，对于全局变量，实际上是在解析完全部内容之后，在代码头部进行统一声明，所以在代码的内部不需要增加多余的声明，直接 `if (global) return;`  即可。对于一个局部变量来说，那就需要通过 `alloc` 先声明局部存储对象，然后通过 `addr` 获得对象的基地址，后续再对这个对象进行初始化操作。这样就完成了对于变量的声明。

## 函数处理

接下来我们主要说说这个 `generateFunction` 这个方法如何处理函数。

```java
    private void generateFunction(AstNode node) {
        Symbol symbol = binding(node);
        List<Symbol> parameters = new ArrayList<>();
        AstNode params = child(node, "<FuncFParams>");
        if (params != null) {
            for (AstNode param : named(params, "<FuncFParam>")) {
                Symbol s = binding(param);
                parameters.add(s);
                module.objects.put(s, new ObjectInfo(s, 1, isArray(s), isChar(s), false, true, List.of()));
            }
        }
        currentFunction = new FunctionInfo(symbol.getSymbolName(), List.copyOf(parameters),
                isChar(symbol), symbol.getSymbolType().name().equals("VoidFunc"));
        module.functions.put(currentFunction.name(), currentFunction);
        Function function = new Function(currentFunction.name());
        add(Operator.FUNC, null, null, function);
        for (int i = 0; i < parameters.size(); i++) {
            // 把第i个传进来的参数给对应符号
            add(Operator.PARAM, new Immediate(i), null, new Variable(parameters.get(i)));
        }
        generateBlock(Objects.requireNonNull(child(node, "<Block>")));
        // void 函数可隐式返回；非 void 落空分支在课程中为未定义行为。这个是函数末尾额外追加的兜底返回，可删除
        add(Operator.RET, currentFunction.returnsVoid() ? null : new Immediate(0), null, null);
        add(Operator.END, null, null, function);
        currentFunction = null;
    }
```

这个函数主要就是对函数的名称和函数的参数列表进行处理。这里就是对于每一个参数都要在函数的内部进行声明。然后通过 `generateBlock` 完成函数内部具体内容的生成。

关键点在于这个 `generteBlock` :

在文法中定义为：

```txt
block
    : '{' blockItem* '}'
    ;

blockItem
    : decl
    | stmt
    ;
```

也就是说在函数的内容的内容只有两种情况：

1. 变量声明
2. stmt

因此我们的 `generateBlock` 可写为：

```java
    public void generateBlock(AstNode block) {
        for (AstNode node : block.getChildren()) {
            if (node.isTerminal()) continue;
            if ("<Stmt>".equals(node.getName())) generateStmt(node);
            else generateDeclaration(node);
        }
    }

    public void generateStmt(AstNode stmt) {
        List<AstNode> nodes = stmt.getChildren();
        AstNode first = nodes.get(0);
        if ("<LVal>".equals(first.getName())) { generateAssignment(stmt); return; }
        if ("<Block>".equals(first.getName())) { generateBlock(first); return; }
        if ("<Exp>".equals(first.getName())) { generateExpr(first); return; }
        switch (first.getToken().getType()) {
            case SEMICN -> {}
            case RETURNTK -> {
                AstNode exp = child(stmt, "<Exp>");
                Value v = exp == null ? null : generateExpr(exp);
                if (v != null && currentFunction != null && currentFunction.returnsChar()) v = truncate(v);
                add(Operator.RET, v, null, null);
            }
            case IFTK -> {
                String yes = newLabel(), no = newLabel(), end = newLabel();
                generateCond(child(stmt, "<Cond>"), yes, no);
                List<AstNode> branches = named(stmt, "<Stmt>");
                emitLabel(yes); generateStmt(branches.get(0)); emitJump(end);
                emitLabel(no);
                if (branches.size() > 1) generateStmt(branches.get(1));
                emitLabel(end);
            }
            case WHILETK -> {
                String cond = newLabel(), body = newLabel(), end = newLabel();
                emitLabel(cond); generateCond(child(stmt, "<Cond>"), body, end); emitLabel(body);
                breakTargets.push(end); continueTargets.push(cond);
                generateStmt(child(stmt, "<Stmt>"));
                // 栈中的标签位置是给 break 和 continue 使用的，递归处理完之后已经没有用了
                continueTargets.pop(); breakTargets.pop();
                emitJump(cond); emitLabel(end);
            }
            case BREAKTK -> emitJump(breakTargets.element());
            case CONTINUETK -> emitJump(continueTargets.element());
            case SWITCHTK -> generateSwitch(stmt);
            case PRINTFTK -> generatePrintf(stmt);
            default -> throw new IllegalStateException("未知语句：" + first.getToken());
        }
    }
```

这里变量声明前面我们已经完成，关键在于对于 `stmt` 的处理部分。

具体的处理方法就是按照上面代码写的，按照文法，对于 `stmt` 中的每一个部分的内容都用自己的方法来进行完成。这里的难点在于：

1. 跳转的实现
2. `printf` 的实现

其余的我感觉都是大同小异，所以这个地方主要说明 `if` 和 `printf` 这两个方法的实现。

#### `generateExpr` ：获得节点的具体值

在具体说明之前先说明一个比较关键的方法的具体实现：

```java
    public Value generateExpr(AstNode node) {
        List<AstNode> nodes = node.getChildren();
        return switch (node.getName()) {
            case "<Exp>", "<ConstExp>", "<Cond>" -> generateExpr(nodes.get(0));
            case "<Number>" -> new Immediate(number(node));
            case "<LVal>" -> {
                Symbol symbol = binding(node);
                Value address = generateVariableAddress(node);
                if (isArray(symbol) && child(node, "<Exp>") == null) yield address;
                yield emit(isChar(symbol) ? Operator.LOAD8 : Operator.LOAD, address, null);
            }
            case "<PrimaryExp>" -> generateExpr(nodes.get(0).isTerminal() ? nodes.get(1) : nodes.get(0));
            case "<UnaryExp>" -> {
                if (nodes.size() == 1) yield generateExpr(nodes.get(0));
                AstNode first = nodes.get(0);
                if ("<UnaryOp>".equals(first.getName())) {
                    Value value = generateExpr(nodes.get(1));
                    TokenType op = first.getChildren().get(0).getToken().getType();
                    if (op == TokenType.NOT) yield emit(Operator.EQ, value, new Immediate(0));
                    Value result = op == TokenType.PLUS ? value : emit(Operator.SUB, new Immediate(0), value);
                    yield charExpr(node) ? truncate(result) : result;
                }
                if (first.getToken().getType() == TokenType.IDENFR) yield generateCall(node);
                Value value = generateExpr(nodes.get(nodes.size() - 1));
                yield charExpr(node) ? truncate(value) : value;
            }
            case "<AddExp>", "<MulExp>", "<RelExp>", "<EqExp>" -> {
                if (nodes.size() == 1) yield generateExpr(nodes.get(0));
                Value left = generateExpr(nodes.get(0)), right = generateExpr(nodes.get(2));
                Value result = emit(binaryOperator(nodes.get(1).getToken().getType()), left, right);
                yield charExpr(node) ? truncate(result) : result;
            }
            default -> throw new IllegalStateException("未知表达式：" + node.getName());
        };
    }
```

这里给出代码而不过多赘述了。

#### if 的代码生成

```java
    case IFTK -> {
        String yes = newLabel(), no = newLabel(), end = newLabel();
        generateCond(child(stmt, "<Cond>"), yes, no);
        List<AstNode> branches = named(stmt, "<Stmt>");
        emitLabel(yes); generateStmt(branches.get(0)); emitJump(end);
        emitLabel(no);
        if (branches.size() > 1) generateStmt(branches.get(1));
        emitLabel(end);
    }
```

主要看这一段代码，`newLabel` 用来声明一个标签，但是实际上还没有生成对应的标签的中间代码，实际将标签放入中间代码是通过方法 `emitLabel` 。

先从文法的角度来看，`stmt` 的 `if` 分支为： `'if' '(' cond ')' stmt ('else' stmt)?` 

我们希望生成的结构实际是这样的：

```txt
yes:
STMT1
no:
STMT2
end:
```

也就是说从进入开始，如果这个 `cond`  为 true ，那就跳转进入 yes 标签，完了之后再跳到 end 出来；如果为 false， 那就直接跳转进入 no，完成对应的 `stmt` 后，自行通过 end 跳出 。这样上面的代码就很好理解了： `named` 函数是用来从当前的子节点中查找名称为  `<stmt>` 的子节点，这也就是文法定义中两个部分的具体处理逻辑部分。后续就按照我们说的进行标签的排放就行了。

在这个 `generateCond(child(stmt, "<Cond>"), yes, no);` 中负责计算 `Cond` 的结果，并根据其结果进行跳转：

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

如果条件很简单，比如是`a < b` ，那上述代码实际上可以简化为：

```java
    emitBranchNonzero(generateExpr(node), yes);
    emitJump(no);
```

前面那么多的部分内容，这个其实是关于判断的优化：也就是说对于 `&&` 和 `||` 这个方法实现短路：具体的思路就是如果判断的条件长度为3，那就将这个拆成两部分：

如果是 `A && B` ：

那就生成的结构为：

```txt
generateCond(A, next, no);
emitLabel(next);
generateCond(B, yes, no);
```

如果是 `A || B` :

那生成的结构为：

```txt
generateCond(A, yes, next);
emitLabel(next);
generateCond(B, yes, no);
```

这样就是实现了对于这个 if 跳转的实现。

#### `printf` 的实现

```java
    private void generatePrintf(AstNode stmt) {
        List<Value> args = new ArrayList<>();
        for (AstNode exp : named(stmt, "<Exp>")) args.add(generateExpr(exp));
        String format = decodeLiteral(stmt.getChildren().get(2).getToken().getLexeme());
        StringBuilder literal = new StringBuilder();
        int arg = 0;
        for (int i = 0; i < format.length(); i++) {
            char c = format.charAt(i);
            if (c == '%' && i + 1 < format.length() && "dcs".indexOf(format.charAt(i + 1)) >= 0) {
                printLiteral(literal.toString()); literal.setLength(0);
                char spec = format.charAt(++i);
                add(spec == 'd' ? Operator.PRINT_INT : spec == 'c' ? Operator.PRINT_CHAR : Operator.PRINT_STRING,
                        args.get(arg++), null, null);
            } else literal.append(c);
        }
        printLiteral(literal.toString());
    }

    private void printLiteral(String text) {
        if (text.isEmpty()) return;
        String label = "str_" + module.strings.size();
        module.strings.put(label, text);
        add(Operator.PRINT_STRING, new Label(label), null, null);
    }
```

这个地方的难点在于：比如我想打印出 `printf("abc = %d" , a);`

这个时候，如果我想要输出这个字符串，除了输出a的值，还需要有字符串 `abc = ` ，但是因为在MIPS中只能在 .data 中进行字符串的声明，所以这个地方需要通过一点处理。也就是在打印这个的过程中遍历一遍字符串，在 `%d %c %s` 处进行截断，其余的字符串保存在 `strings` 这个表中。后续在生成这个 MIPS 的时候，会先看这个 strings 表在前面声明对应的字符串。这样就解决了上述的问题。

### MIPS的生成

最后就是根据中间代码生成MIPS ，实际上这个地方的生成并非直接通过上述生成的四元式，而是结合了保存在 `IrModule` 中的信息一同生成的。

你这段开头可以改得更准确一些：**MIPS 后端以四元式为指令输入，同时结合 `IrModule` 中的对象布局和字符串信息完成翻译。** 比如 `ALLOC` 只记录了对象，并没有记录对象占多少字节，这就需要查询 `ObjectInfo`。

下面这段可以直接接到文档里。

### MIPS 的生成

最后一步是根据中间表示生成 MIPS 汇编代码。这部分由 `MipsGenerator` 完成，其输入包括两个部分：

```
public MipsGenerator(IrModule module, List<Quad> code) {
    this.module = module;
    this.code = code;
}
```

其中，`code` 是待翻译的四元式序列，可以是优化前或优化后的指令；`module` 提供对象大小、存储类型、初始化数据和字符串常量等信息。后端直接使用这些内存中的数据结构，不需要重新读取输出的 `ir.txt` 文件。

整个过程可以分为：生成数据段、分配函数栈帧，以及逐条翻译四元式。

**1. 生成数据段**

首先生成 `.data` 段，用来存放全局变量、静态局部变量和字符串常量。

后端遍历 `module.objects`，选择 `global()` 为 `true` 的对象，根据其类型和初始化值生成数据声明：

- `char` 对象使用 `.byte`；
- `int` 对象使用 `.word`，并通过 `.align 2` 保证四字节对齐；
- 初始化值全部为零时，使用 `.space` 预留对应大小的空间。

对象标签由作用域编号和变量名组成：

```
private static String objectLabel(Symbol symbol) {
    return "obj_" + symbol.getScopeLevel()
            + "_" + symbol.getSymbolName();
}
```

这样，即使两个不同作用域中存在同名的静态变量，也能够生成不同的汇编标签。

对于字符串，后端遍历 `module.strings`，将字符转换为字节数值，并在末尾追加 `0`。例如：

```
; string str_0 = Hi\n
```

生成：

```
str_0:
.byte 72, 105, 10, 0
```

使用数值形式的 `.byte`，可以避免源语言与汇编语言的字符串转义规则不同而造成问题。

**2. 分配函数栈帧**

数据段生成之后，后端生成 `.text` 段，并按照 `FUNC` 和 `END` 将四元式划分为不同函数。

在翻译函数内部的指令之前，需要先扫描整个函数，确定它需要多少栈空间。当前实现将局部对象、形参副本和所有临时值都保存在栈中，并通过两个映射记录其位置：

```
private final Map<Symbol, Integer> objects = new HashMap<>();
private final Map<Temporary, Integer> temps = new HashMap<>();
```

这里记录的整数是相对于 $fp 的字节偏移。它们和 `module.objects` 的作用不同：`module.objects` 记录对象属性，而这里的 `objects` 记录当前函数中对象的实际存储位置。

分配时遵循以下规则：

- 前 8 字节用于保存调用者的 `$fp` 和返回地址 `$ra`；
- 普通字符对象按单字节分配；
- 整数对象和数组形参指针按四字节对齐；
- 每个临时值分配 4 字节，无论它保存的是数值还是地址；
- 最后的栈帧大小向上对齐到 8 字节。

因此，一个函数的栈空间大致如下：

```
较高地址
+---------------------------+
| 调用者传入的参数           | ← $fp + frameSize
+---------------------------+
| 局部对象、形参副本、临时值 |
| 以及必要的对齐空间         |
+---------------------------+
| 保存的 $ra                | ← $fp + 4
+---------------------------+
| 保存的旧 $fp              | ← $fp
+---------------------------+
较低地址
```

函数入口统一生成：

```
fn_f:
    addiu $sp, $sp, -frameSize
    sw $fp, 0($sp)
    sw $ra, 4($sp)
    move $fp, $sp
```

这里的 `frameSize` 在实际输出中会替换成计算得到的整数。如果调整量超过 16 位立即数范围，后端会先加载该数值，再通过寄存器完成地址计算。

`ALLOC` 的作用已经在扫描栈帧时完成，因此逐条翻译时不再为它单独生成指令。

**3. 翻译计算指令**

当前实现没有进行寄存器分配，而是采用“从栈中读取操作数、使用寄存器计算、将结果写回栈中”的方式。

其中 $t0、`$t1` 通常保存操作数，`$t2` 保存二元运算结果。跨越四元式或函数调用仍需使用的临时值保存在栈槽中。

例如：

```
(ADD, %t0, %t1, %t2)
```

假设三个临时值的栈偏移分别为 `8`、`12`、`16`，生成：

```
lw $t0, 8($fp)
lw $t1, 12($fp)
addu $t2, $t0, $t1
sw $t2, 16($fp)
```

如果操作数是立即数，则通过 `li` 加载；如果是字符串标签，则通过 `la` 加载其地址。

其他算术和比较指令也采用相同的处理方式，只是中间的计算指令不同。例如，`MUL` 使用 `mult` 和 `mflo`，`LT` 使用 `slt`，`TRUNC8` 使用 `andi` 保留低 8 位。

**4. 翻译地址与内存操作**

对于 `ADDR`，需要结合对象信息区分三种情况：

| 对象类型               | 地址的获取方式                   |
| ---------------------- | -------------------------------- |
| 全局对象或静态局部对象 | 使用 `la` 获取数据段标签地址     |
| 普通局部对象           | 使用 `$fp + 对象偏移` 计算地址   |
| 数组形参               | 从形参栈槽中读取传入的数组首地址 |

这里数组形参比较特殊：栈槽中保存的是数组地址，因此需要读取这个地址，而不是取得形参栈槽本身的地址。

数组下标通过 `INDEX1` 和 `INDEX4` 计算：

```
INDEX1：元素地址 = 首地址 + 下标
INDEX4：元素地址 = 首地址 + 下标 × 4
```

获得地址之后，再根据读写宽度生成对应指令：

| IR 指令  | MIPS 操作 |
| -------- | --------- |
| `LOAD`   | `lw`      |
| `LOAD8`  | `lbu`     |
| `STORE`  | `sw`      |
| `STORE8` | `sb`      |

字符读取使用 `lbu` 进行零扩展，与本项目中 `char` 的 `0～255` 取值范围保持一致。

**5. 翻译控制流和函数调用**

前面的 IR 已经将条件和循环转换成了标签与跳转，因此后端只需要继续翻译这些控制流指令。

`LABEL` 生成汇编标签，`JUMP` 生成 `j`。对于 `BRNZ`，当前实现先判断条件是否为零，为零则跳过目标跳转：

```
# 假设条件值已经加载到 $t0
beq $t0, $zero, asm_skip
nop
j L_target
nop
asm_skip:
```

这样条件分支只跨过附近的一条跳转，避免直接使用条件分支跳到较远的标签。跳转后生成的 `nop` 用于填充延迟槽。

函数调用采用本项目自己约定的栈传参方式：

1. 遇到 `ARG` 时，先记录实参；
2. 遇到 `CALL` 时，在栈上分配参数区，每个参数占 4 字节，参数区总大小按 8 字节对齐；
3. 将实参依次写入参数区，通过 `jal fn_函数名` 调用函数；
4. 调用结束后回收参数区，并将 $v0 中的返回值保存到对应临时值的栈槽。

被调用函数建立栈帧后，第 `i` 个传入参数位于：

```
$fp + frameSize + i × 4
```

`PARAM` 从这里取出参数，再保存到当前函数的形参对象中。

对于 `RET`，后端先将返回值放入 $v0，然后跳到统一的函数出口。在出口恢复 $ra、`$fp` 和 $sp，最后通过 `jr $ra` 返回。每次调用都有独立的栈帧，因此可以支持递归调用。

**6. 翻译输入输出**

输入输出指令转换为 MARS 提供的系统调用：

| IR 指令        | 系统调用号 |
| -------------- | ---------- |
| `PRINT_INT`    | 1          |
| `PRINT_STRING` | 4          |
| `READ_INT`     | 5          |
| `READ_STRING`  | 8          |
| `PRINT_CHAR`   | 11         |
| `READ_CHAR`    | 12         |

例如，输出一个整数时，先将数值放入 $a0，再设置系统调用号：

```
li $v0, 1
syscall
```

程序入口还会先调用源程序的 `main` 函数对应的 `fn_main`，在其返回后执行 10 号系统调用退出程序。