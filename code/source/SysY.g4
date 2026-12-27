grammar SysY;

// blockItem,BType,Decl 不存在

compUnit
    : decl* funcDef* mainFuncDef EOF
    ;

decl
    : constDecl
    | varDecl
    ;

constDecl
    : 'const' bType constDef (',' constDef)* ';'
    ;

bType
    : 'int'
    | 'char'
    ;

constDef
    : IDENT ('[' constExp ']')? '=' constInitVal
    ;

constInitVal
    : constExp
    | '{' (constExp (   ',' constExp)*)? '}'
    | STRINGCONST
    ;

varDecl
    : 'static'? bType varDef (',' varDef)* ';'
    ;

varDef
    : IDENT ('[' constExp ']')? ('=' initVal)?
    | IDENT '=' 'get_int' '(' ')'
    ;

initVal
    : exp
    | '{' (exp (',' exp)*)? '}'
    | STRINGCONST
    ;

funcDef
    : funcType IDENT '(' funcFParams? ')' block
    ;

mainFuncDef
    : 'int' 'main' '(' ')' block
    ;

funcType
    : 'void'
    | 'int'
    | 'char'
    ;

funcFParams
    : funcFParam (',' funcFParam)*
    ;

funcFParam
    : bType IDENT ('[' ']')?
    ;

block
    : '{' blockItem* '}'
    ;

blockItem
    : decl
    | stmt
    ;

stmt
    : lVal '=' exp ';'
    | exp? ';'
    | block
    | 'if' '(' cond ')' stmt ('else' stmt)?
//    | 'if' '(' bType IDENT '=' initVal ')' stmt ('else' stmt)?
    | 'while' '(' cond ')' stmt
    | 'switch' '(' exp ')' '{' caseStmt* '}'
    | 'break' ';'
    | 'continue' ';'
    | 'return' exp? ';'
    | 'printf' '(' STRINGCONST (',' exp)* ')' ';'
    | 'for' '(' forInit? ';' cond? ';' forStmt? ')' stmt
    | 'divmod' '(' exp ',' exp ',' lVal ',' lVal ')' ';'
    ;

forInit
    : lVal '=' exp
    | bType IDENT '=' initVal
    ;

forStmt
    : lVal '=' exp
    ;

caseStmt
    : 'case' number ':' stmt*
    | 'default' ':' stmt*
    ;

exp
    : addExp
//  | addExp ( '??' addExp)*
    ;

cond
    : lOrExp
    ;

lVal
    : IDENT ('[' exp ']')?
    ;

primaryExp
    : '(' exp ')'
    | lVal
    | number
    ;

number
    : INTCONST
    | CHARCONST
    ;

unaryExp
    : primaryExp
    | IDENT '(' funcRParams? ')'
    | unaryOp unaryExp
    | '(' bType ')' unaryExp
    ;

unaryOp
    : '+'
    | '-'
    | '!'
//     | '++'
    ;

funcRParams
    : exp (',' exp)*
    ;

mulExp
    : unaryExp (('*' | '/' | '%' | '**' | '->' | 'bitand') unaryExp)*
    | mulExp 'dist' unaryExp
    ;

addExp
    :  mulExp | addExp ('+' | '−') mulExp
    // : mulExp (('+' | '-') mulExp)*
    ;

relExp
    : addExp (('<' | '>' | '<=' | '>=') addExp)*
    ;

eqExp
    : relExp (('==' | '!=') relExp)*
    ;

lAndExp
    : eqExp ('&&' eqExp)*
    ;

lOrExp
    : lAndExp ('||' lAndExp)*
    ;

constExp
    : addExp
    ;

IDENT
    : [_a-zA-Z] [_a-zA-Z0-9]*
    ;

INTCONST
    : [0-9]+
    ;

CHARCONST
    : '\'' (ESC | ~['\\\r\n]) '\''
    ;

STRINGCONST
    : '"' (ESC | ~["\\\r\n])* '"'
    ;

fragment ESC
    : '\\' [ntr0\\'"]
    ;

WS
    : [ \t\r\n]+ -> skip
    ;
