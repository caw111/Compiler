# Compiler
2026 秋 编译原理实验作业，使用 Java 语言实现的一个编译器。

在这个仓库中记录一下自己写这段代码的过程中的学到的一些内容和其中踩过的坑。

## 生成 MIPS

使用 JDK 17，无第三方 Java 依赖。在 `code` 目录执行：

```powershell
javac -encoding UTF-8 -sourcepath src -d out-mips src/Compiler.java
java -cp out-mips Compiler
```

编译器读取当前工作目录的 `testfile.txt`，语义检查通过后生成 UTF-8、无 BOM 的 `mips.txt`。
编译器不读取标准输入；程序运行时输入由 MARS 执行生成的汇编时读取。
有前端错误时写入按行号排序的 `error.txt`，不生成目标代码，并删除上次留下的目标文件。
`symbol.txt` 和 `parser.txt` 继续用于检查前端结果。

```powershell
java -cp out-mips Compiler --ir --opt
java -cp out-mips Compiler --ir --no-opt
```

`--ir` 额外输出 `ir_before.txt`、`ir_after.txt` 和 `ir.txt`（当前选定模式的 IR）。
默认关闭优化；`--opt` / `-O1` 开启常量折叠和临时值常量传播，`--no-opt` / `-O0` 关闭。
同时指定时关闭选项优先。优化接口位于 `optimize/Optimizer.java`。

## 实现结构

- `SemanticAnalyse` 在作用域有效时绑定声明、左值和函数调用节点到具体符号。
- `IRExprGenerator` 自顶向下遍历语法树，产生四元式。`IrModule` 保存对象大小、元素类型、存储期、函数参数和字符串。
- IR 区分存储对象、地址和读取的数值，包含函数边界、参数、调用、返回、内存操作、短路跳转和输入输出。
- `MipsGenerator` 只读取 IR。全局/静态对象放在 `.data`，局部对象及临时值放在函数栈帧中；参数经栈传递、返回值放在 `$v0`，支持递归和嵌套调用。
- `char` 按课程规定采用无符号 8 位值，每次字符算术运算进行模 256 截断；字节读写使用 `lbu/sb`。
- `if/while/switch`、贯穿、`break/continue` 均通过标签跳转实现；`&&/||` 保持短路。
- 输入输出展开为 MARS 的 1、4、5、8、11、12 号系统调用，程序退出使用 10 号调用。无 libsysy 调用、无汇编宏。
- 跳转后保留空延迟槽；栈帧、参数偏移超过 16 位时显式计算地址。

支持课程文法中的整型/字符、常量、一维数组、初始化、全局和静态局部变量、显式转换、函数及全部语句。
运行时行为未定义的源程序（如除零、越界、未初始化读取）不额外提供运行时诊断。
当前采用全部临时值落栈的后端，优化接口已预留，尚未做竞速所需的寄存器分配或循环优化。

## 验证与提交

```powershell
python tests/mips_generation_check.py --mars '课程提供的 mars-2026-BUAA.jar 路径'
python package_submission.py
```

端到端测试会编译源文件、删除源文件后实际执行 MIPS，比较优化开关与延迟槽开关四种组合下的输出，
覆盖附件样例、仓库六个原有样例、递归、数组传参、字符回绕、静态状态、短路及错误输出。
测试依赖本地 Java、Python 和指定的 MARS jar；提交的编译器只依赖 JDK 17。

打包结果为 `code/Compiler-MIPS.zip`，顶层包含 `Compiler.java`、`config.json` 和包目录，
不包含第三方依赖、测试数据或编译产物。提交平台时目标类型选择 MIPS。
