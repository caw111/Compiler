package IRGenerator;

import semantic.symbolTable.symbol.Symbol;
import java.util.*;
import IRGenerator.IRExprGenerator.Quad;

/** IR 的对象布局与函数签名；执行指令仍采用统一的四元式。 */
public class IrModule {
    /* 描述所有存储对象
    * symbol ： 当前对应的符号，这里面包含这个符号的名称，类型，所在层次
    * length：  该对象包含多少个元素，如果是普通变量，就为1，如果为数组，就是定义的数组的长度
    * array：   用于判断当前符号是否为数组，用于区分 a 和 a[1]
    * type：    元素是否按照单字节保存，如果为true， 就是char类型的，按照 1 个字节进行保存， 如果为false，这里就是int类型，每个元素4个字节
    * global：  是否为全局变量
    * parameter：是否为某个函数的形参
    * initial： 用一个列表用来记录初始化的值，如果是普通变量，那就一个值，如果是数组，就有length个值
    */
    public record ObjectInfo(Symbol symbol, int length, boolean array, boolean bytes,
                             boolean global, boolean parameter, List<Integer> initial) {
        // 1. 如果是一个形参，并且是一个数组，需要保存其对应的地址，一个指针固定4个字节
        // 2. 如果不是形参，那就需要其具体的对象的大小，就是length * 每个元素的字节数
        public int size() { return parameter && array ? 4 : Math.multiplyExact(length, bytes ? 1 : 4); }
    }
    /* 描述函数对象
    * name ： 函数的名称
    * parameters ： 函数的参数列表，按照声明顺序
    * returnsChar： 是否返回 char 类型
    * returnsVoid： 是否没有返回值，
    * 当既不是没有返回值，也不是返回char时，就是返回int类型
    */
    public record FunctionInfo(String name, List<Symbol> parameters,
                               boolean returnsChar, boolean returnsVoid) {}
    /* 将符号和其对应的ObjectInfo对应起来 */
    public final Map<Symbol, ObjectInfo> objects = new LinkedHashMap<>();
    /* 将函数名称和其独赢的FunctionInfo对应起来 */
    public final Map<String, FunctionInfo> functions = new LinkedHashMap<>();
    /* 用来对于字符串常量进行记录，后续通过 str_0 这种标签获得对应的字符串的值 */
    public final Map<String, String> strings = new LinkedHashMap<>();
    /* 四元式的list，这里存储最后生成的IR */
    public final List<Quad> instructions = new ArrayList<>();
}
