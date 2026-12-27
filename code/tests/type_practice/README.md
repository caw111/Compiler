# SysY 类型错误专项练习

前 6 题按当前项目的语义规则出题。每题独立，从第一行开始计数，写出完整的 `error.txt`。有些看起来可疑的语句是合法的。第 7–9 题是原创上机扩展，报错规则以各题题面为准，只练前端。每题都含有错误，不需要运行 MARS。

在仓库根目录运行 `python code/tests/type_practice/check.py` 可检查前 6 题。实现扩展后可用 `python code/tests/type_practice/check.py 7 8 9` 单独检查。脚本在临时目录编译运行，保留现有的 testfile.txt 和编译输出。

[参考答案与修改提示](answers.md)

## 01　字符运算后是什么类型

判断每个加法表达式的类型，再分别看初始化和赋值。

[独立源文件](01/testfile.txt)

```c
int main() {
    char c = 'A';
    char a = c + 'a';
    int b = c + 'a';
    int n = (int)c + 1;
    c = c + 1;
    c = (char)(n + 1);
    return 0;
}
```

## 02　数组名、元素和下标

先给每个实参标出 int、char 或数组类型。

[独立源文件](02/testfile.txt)

```c
int head(int a[]) { return a[0]; }
int main() {
    int a[2] = {4, 8};
    char k = (char)1;
    int x = head(a);
    x = head(a[0]);
    x = a[k];
    x = a[(int)k];
    x = x[0];
    return 0;
}
```

## 03　函数嵌套与参数检查

尝试判断哪些调用会影响外层调用的报错。

[独立源文件](03/testfile.txt)

```c
int add(int x, int y) { return x + y; }
char id(char x) { return x; }
int main() {
    int t = add('A');
    t = add(id('A'), 1);
    t = add(id(65), 1);
    t = add(missing, 1);
    t = add((int)id('A'), 1);
    return 0;
}
```

## 04　printf 中的三种占位符

分清占位符数量、顺序和实参类型。

[独立源文件](04/testfile.txt)

```c
int main() {
    char s[3] = "ab";
    printf("%s %c", s, s[0]);
    printf("%d", s[1]);
    printf("%c %s", s[0]);
    printf("%s", s[0]);
    printf("%d", (int)s[0]);
    return 0;
}
```

## 05　return 的四种情况

观察报错位置是 return 还是函数末尾的右花括号。

[独立源文件](05/testfile.txt)

```c
char letter() {
    return 65;
}
void show() {
    return 'x';
}
int f() {
    return;
}
int g() {
    int x = 1;
}
int main() {
    return 0;
}
```

## 06　综合题 · 跨行定位

先圈出错误根源所在的 token，再按行号排序。

[独立源文件](06/testfile.txt)

```c
int take(int x) { return x; }
int main() {
    const int cap = 4;
    char c = 'a';
    int a[2] = {1, 2};
    cap = 3;
    int n = take(
        c
    );
    n = (int)(
        c
        + 1);
    n = a[unknown];
    printf("%d", n);
    return 0;
}
```

## 07　上机题 · 非法强制转换

新增检查。`(int)` 和 `(char)` 只接受 int 或 char 标量。对整个数组或 void 结果做强转，在强转的左括号行报 e。操作数已经出错时只保留原错误。

[独立源文件](07/testfile.txt)

```c
void ping() { return; }
int main() {
    int a[2] = {1, 2};
    int x = (int)a[0];
    x = (int)
        a;
    x = (int)ping();
    x = (int)missing;
    return 0;
}
```

## 08　上机题 · dist 只接受整数

在 MulExp 层新增左结合的 `dist`。两个操作数都必须是 int，结果为 int，否则在 dist 行报 e。保留普通算术运算原有的同类型规则。子表达式已经出错时不追加 e。

[独立源文件](08/testfile.txt)

```c
int main() {
    char c = 'a';
    int x = 8 dist 3;
    x = (int)c dist 3;
    x = (int)(c dist 'b');
    x = c dist 1;
    x = unknown dist 1;
    char k = c + 'b';
    return 0;
}
```

## 09　上机题 · divmod 的四个参数

新增 `divmod(Exp, Exp, LVal, LVal);`。前两项必须是 int，后两项必须是可写的 int 标量或 int 数组元素。类型错在对应参数首个 token 行报 e，常量目标报 h，名字未定义报 c。每个参数独立检查，同一目标按已有错误、常量、类型的顺序只报一次。

[独立源文件](09/testfile.txt)

```c
int main() {
    int q = 0, r = 0, a[2] = {0, 0};
    char c = 'a';
    const int k = 2;
    divmod(9, 2, q, a[0]);
    divmod(
        c,
        2,
        k,
        a);
    divmod(9, 2, c, r);
    divmod(9, 2, missing, r);
    divmod(9, c, q, r);
    return 0;
}
```
