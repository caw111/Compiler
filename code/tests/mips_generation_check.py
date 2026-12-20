"""Compile and run both backends against the BUAA 2026 simulator."""
import argparse
import json
import subprocess
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
TEST = ROOT / "src/test"


def cases():
    def signed(x):
        return (x + 2**31) % 2**32 - 2**31

    limits = [-1, 1, 2, 3, 4, 9, 10, 1001, 1002]
    yield "parity", r"""
int mix(int n) {
    int i = 1;
    int s = 7;
    while (i < n) {
        if (i % 2 == 1) s = s + i * 3;
        else s = s - i;
        s = s + 2;
        i = i + 1;
    }
    return s + i;
}
int main() {
    int i = 0;
    while (i < 9) { printf("%d ", mix(get_int())); i = i+1; }
    return 0;
}
""", "".join(f"{n}\n" for n in limits), " ".join(str(7+max(1,n)+sum(
        (3*i if i%2 else -i)+2 for i in range(1,n))) for n in limits)
    yield "parity-io", r"""
int main() {
    int i = 0;
    int s = 0;
    while (i < 15) {
        if (i % 2) s = s - get_int();
        else s = s + get_int();
        i = i + 1;
    }
    printf("%d %d", s, i);
    return 0;
}
""", "".join(f"{i}\n" for i in range(15)), "7 15"
    yield "conditional", r"""
int g;
int bump() { g = g + 1; return g; }
int choose(int s) {
    if (s < 3) { s = s + 4; return s; }
    s = s - 1;
    return s;
}
int main() {
    int i = 0;
    int v = 0;
    while (bump() < 7) {
        if (i % 2 == 0) v = v + choose(i);
        else v = v - choose(i);
        i = i + 1;
    }
    printf("%d %d %d", v,i,g);
    return 0;
}
""", "", "2 6 7"

    yield "product", r"""
int product(int x, int y) {
    return x*x*y*x*x*x*3*x*x*y*x*x*x*7*x*x;
}
int main() {
    int x = get_int();
    int y = get_int();
    int i = 0;
    int sum = 0;
    while (i < 1000) {
        if (i % 2 == 0) sum = sum + product(i+x, y);
        else sum = sum - product(y-i, x);
        i = i + 1;
    }
    printf("%d", sum);
    return 0;
}
""", "-71\n9\n", str(signed(sum(21*((i-71)**12*81 if i%2 == 0 else -(9-i)**12*71**2)
                                    for i in range(1000))))
    yield "branch-leaf", r"""
int count;
int choose(int a[], int n, char d) {
    int v = a[0];
    count = count + 1;
    if (n < 0) { a[0] = v + 1; return v + (int)d; }
    if (n == 0) return 0;
    return n - v;
}
int main() {
    int a[1] = {1};
    int i = -5;
    int s = 0;
    while (i < 6) {
        s = s + choose(a, i, (char)259);
        i = i + 1;
    }
    printf("%d %d %d %d", s, count, a[0], choose(a,1,(char)1));
    return 0;
}
""", "", "15 11 6 -5"
    yield "inline-io", r"""
int next(int d) { return get_int() + d; }
void print(int n) { printf("%d ", n); }
int main() {
    int i = 0;
    while (i < 10) { print(next(i) - next(1)); i = i+1; }
    return 0;
}
""", "".join(f"{i}\n" for i in range(20)), " ".join(str(i-2) for i in range(10))
    variables = [f"x{i}" for i in range(16)]
    yield "pressure", f"""
int main() {{
    {''.join('int '+v+' = get_int();' for v in variables)}
    int i = 0;
    while (i < 1000) {{
        {''.join(v+' = '+v+' + '+variables[(j+1)%16]+';' for j,v in enumerate(variables))}
        i = i + 1;
    }}
    printf("%d", {'+'.join(variables)});
    return 0;
}}
""", "".join(f"{i}\n" for i in range(16)), str(pressure_result())

    def recurrence(n):
        a, b = -13, 8
        for i in range(n):
            a, b = b, signed(3*a + b - i)
        return f"{a} {b} {max(n,0)}"

    for tag, bound in [("constant", "100003"), ("input", "get_int()")]:
        yield "rec-" + tag, f"""
int main() {{
    int n = {bound};
    int i = 0;
    int a = get_int();
    int b = get_int();
    while (i < n) {{
        int old = a;
        a = b;
        b = 3*old + b - i;
        i = i + 1;
    }}
    printf("%d %d %d", a, b, i);
    return 0;
}}
""", ("100003\n" if tag == "input" else "") + "-13\n8\n", recurrence(100003)

    yield "rotate", r"""
int main() {
    int a = get_int();
    int b = get_int();
    int c = get_int();
    int i = 0;
    while (i < 100001) {
        int t = a;
        a = b;
        b = c;
        c = t;
        i = i + 1;
    }
    printf("%d %d %d", a,b,c);
    return 0;
}
""", "7\n11\n13\n", "13 7 11"
    yield "multi", r"""
int calc(int n, int a) {
    int i = 0;
    int s = 17;
    while (i <= n) {
        i = i + 1;
        a = a + 3;
        s = s - a + i;
    }
    return s + i + a;
}
int main() {
    int n = get_int();
    printf("%d %d %d", calc(n, -7), calc(-1, 2), calc(0, 3));
    return 0;
}
""", "100000\n", f"{signed(10 + 11*100001 - 100001*100002)} 19 19"
    yield "wrappers", r"""
int g;
int step(int x) {
    int t = x + 2;
    x = t * x;
    return x - t;
}
int twice(int x) { return step(step(x)); }
void put(int a[], int b[], int x) {
    a[0] = b[0] + x;
    g = g + b[0];
}
int main() {
    int x = get_int();
    int a[2] = {3,4};
    int i = 0;
    while (i < 500) {
        put(a, a, twice(x));
        i = i + 1;
    }
    printf("%d %d %d", g, a[0], x);
    return 0;
}
""", "3\n", f"{3*500+108*500*501//2} {3+108*500} 3"
    yield "io-sum", r"""
int main() {
    int n = get_int();
    int i = 0;
    int s = 0;
    while (i < n) { s = s + get_int(); i = i + 1; }
    printf("%d", s);
    return 0;
}
""", "1000\n" + "3\n"*1000, "3000"
    yield "tailcall", r"""
int go(int n, int a, int b, int s) {
    if (n == 0) return a + 3*b + s;
    return go(n-1, b, a, s+n);
}
int start(int n) { return go(n, 5, 8, 10); }
int local(int n, int a[]) {
    if (n == 0) return a[0];
    int b[1];
    b[0] = a[0] + 2;
    return local(n-1,b);
}
int main() {
    int a[1] = {3};
    printf("%d %d", start(1001), local(13,a));
    return 0;
}
""", "", f"{1001*1002//2+33} 29"
    yield "negative-rem", r"""
int main() {
    int i = get_int();
    int n = 0;
    while (i < 200) {
        if (i % 8 == 0) n = n + 1;
        if (i % (-2)) n = n + 2;
        n = n + i % 4;
        i = i + 1;
    }
    printf("%d", n);
    return 0;
}
""", "-200\n", "450"
    yield "char-wrap", r"""
char inc(char c) { return c + (char)1; }
int main() {
    char c = (char)get_int();
    int i = 0;
    int sum = 0;
    while (i < 1003) {
        c = inc(c);
        sum = sum + (int)c;
        i = i + 1;
    }
    printf("%d %d", (int)c, sum);
    return 0;
}
""", "-3\n", f"{1000%256} {sum((i-2)%256 for i in range(1003))}"
    yield "global-limit", r"""
int n;
int offset;
int total() {
    int i = 0;
    int s = 0;
    while (i < n) { s = s + offset + i; i = i + 1; }
    while (n > 0) { n = n - 1; s = s - n; }
    return s;
}
int main() {
    n = get_int();
    offset = 3;
    int v = total();
    printf("%d %d", v, n);
    return 0;
}
""", "500\n", "1500 0"
    yield "scale", r"""
int main() {
    int n = get_int();
    printf("%d %d %d %d %d", n*3, n*7, n*9, n*1023, n*2147483647);
    return 0;
}
""", "-2147483631\n", " ".join(str((-2147483631*c+2**31)%2**32-2**31) for c in (3,7,9,1023,2147483647))
    yield "dynamic-reverse", r"""
int calc(int i, int n) {
    int s = 0;
    while (i > n) { s = s - i * 5 + n; i = i - 1; }
    return s + i;
}
int main() {
    int n = get_int();
    printf("%d %d %d", calc(n,-3), calc(-100,n), calc(0,0));
    return 0;
}
""", "80000\n", f"{(sum(-5*i-3 for i in range(80000,-3,-1))-3+2**31)%2**32-2**31} -100 0"
    yield "divmod", r"""
int main() {
    int a = get_int();
    int b = get_int();
    int q = a / b;
    int r = a % b;
    int q2 = a / (b+1);
    int x = a * b;
    int r2 = a % (b+1);
    printf("%d %d %d %d %d", q, r, q2, x, r2);
    return 0;
}
""", "-37\n5\n", "-7 -2 -6 -185 -1"
    yield "bounds", r"""
int main() {
    int n = get_int();
    int i = 1;
    int v = 0;
    while (i <= n) { v = v + i; i = i + 1; }
    int k = n;
    while (k >= 1) { v = v - k; k = k - 1; }
    if (v <= 0 && i >= 9 && k > -1 && n < 32768 && n <= 32767) v = 1;
    printf("%d %d %d", v, i, k);
    return 0;
}
""", "137\n", "1 138 0"
    yield "effect", r"""
int g = 3;
int f() { g = g - 1; return g; }
int main() {
    int s = 0;
    int i = 0;
    while (i < f() + 1) { s = s + i; i = i + 1; }
    printf("%d %d %d", g, s, i);
    return 0;
}
""", "", "0 1 2"
    yield "runtime-sum", r"""
int calc(int i, int n, int a) {
    int s = 7;
    while (i < n - 1) { s = s + i * 3 - a; i = i + 1; }
    return s + i;
}
int main() {
    int n = get_int();
    printf("%d %d %d", calc(-11,n,4), calc(10,2,4), calc(1,2,4));
    return 0;
}
""", "100002\n", f"{(7+sum(i*3-4 for i in range(-11,100001))+100001+2**31)%2**32-2**31} 17 8"
    yield "reverse", r"""
int a[49];
int last = 48;
int main() {
    int i = last;
    while (i >= 0) { a[i] = i + 3; i = i - 1; }
    int s = 0;
    i = get_int();
    while (0 <= i) { s = s + a[i]; i = i - 1; }
    printf("%d %d", s, i);
    return 0;
}
""", "46\n", f"{sum(range(3,50))} -1"
    yield "early-step", r"""
int x;
int n;
int main() {
    int s = 0;
    n = get_int();
    while (x <= n) { x = x + 1; s = s + x; }
    printf("%d %d ", x, s);
    while (x) { s = s - x; x = x - 1; }
    printf("%d %d", x, s);
    return 0;
}
""", "1024\n", "1025 525825 0 0"
    yield "shared", r"""
int g = 9;
int limit = 11;
int bump() { g = g + 1; return g; }
int main() {
    int i = 0;
    while (i != limit) { g = bump() + 2; i = 1 + i; }
    printf("%d", g);
    return 0;
}
""", "", "42"
    yield "stride-input", r"""
int main() {
    int a[51];
    int i = 0;
    int n = get_int();
    while (i != n) { a[i] = get_int(); i = 1 + i; }
    int s = 0;
    while (i > 0) { i = i - 1; s = s + a[i]; }
    printf("%d", s);
    return 0;
}
""", "51\n" + "".join(f"{i}\n" for i in range(51)), "1275"
    yield "affine", r"""
int main() {
    int a = get_int();
    int i = -17;
    int n = 32;
    int s = 2147483640;
    while (i < n) { s = s + i * 3 + a - 7; i = i + 1; }
    printf("%d %d", s, i);
    return 0;
}
""", "10\n", f"{2147483640 + sum(i*3+3 for i in range(-17,32)) - 2**32} 32"
    yield "leaf", r"""
int a[3] = {5, 6, 7};
int k;
int read(int x[], int i) { return x[i] + k; }
char next(char c) { return c + (char)1; }
int twice(int a) { return a * 2; }
int main() {
    int x = get_int();
    int p = read(a, x);
    a[x] = 10;
    k = 2;
    printf("%d %d %d %d", p, read(a,x), twice(twice(x)), (int)next((char)255));
    return 0;
}
""", "1\n", "6 12 4 0"
    yield "control", r"""
int calls;
int check(int i) { calls = calls + 1; if (i < 10) return 1; return 0; }
int main() {
    int i = 0;
    int s = 0;
    while (check(i)) {
        i = i + 1;
        if (i == 5) continue;
        if (i == 8) break;
        s = s + i;
    }
    while (i < 0 && check(i)) { s = 0; }
    printf("%d %d %d", i, s, calls);
    return 0;
}
""", "", "8 23 8"
    yield "nested", r"""
int main() {
    int i = 0;
    int s = 0;
    while (i < 100) {
        int j = 0;
        while (j < 1000) {
            s = s + i + j;
            j = j + 1;
        }
        i = i + 1;
    }
    printf("%d %d", s, i);
    return 0;
}
""", "", "54900000 100"
    yield "scan", r"""
int a[10000];
int main() {
    int i = 0;
    int n = get_int();
    int s = 0;
    while (i < n) {
        s = s + a[i];
        i = i + 1;
    }
    printf("%d %d", s, i);
    return 0;
}
""", "9999\n", "0 9999"
    yield "tails", r"""
int sum(int lo, int hi) {
    int s = 0;
    while (lo < hi) { s = s + lo; lo = lo + 1; }
    return s;
}
int main() {
    int a[31];
    char b[31];
    int i = 0;
    while (i < 31) { a[i] = i + 2; b[i] = (char)i; i = i + 1; }
    int n = 0;
    while (n < 32) {
        int j = 0;
        int v = 0;
        while (j < n) { v = v + a[j] + (int)b[j]; j = j + 1; }
        printf("%d %d ", v, sum(-3, n - 5));
        n = n + 1;
    }
    return 0;
}
""", "", " ".join(f"{n*(n+1)} {sum(range(-3,n-5))}" for n in range(32))
    for i in range(1, 7):
        yield (str(i), *( (TEST / f"{part}{i}.txt").read_text(encoding="utf-8-sig")
                          for part in ("testfile", "input", "output")))
    yield "arrays", r"""
int lookup(int a[], int i) {return a[i];}
int main() {
    char a[5] = "xy";
    int x[101] = {7, 8};
    int y[3] = {9};
    int i = 0;
    while (i != 3) {
        if (i == 1) {i = i + 1; continue;}
        printf("%d ", lookup(y, i));
        i = i + 1;
    }
    printf("%s %d %d %d", a, x[0], x[1], x[100]);
    return 0;
}
""", "", "9 0 xy 7 8 0"
    yield "state", r"""
int hits;
int count(int n) {
    hits = hits + 1;
    if (n == 0) return hits;
    return count(n - 1);
}
int f(int a[], int b[]) {
    int old = a[0];
    b[0] = 7;
    return old + a[0];
}
int main() {
    int a[2] = {3};
    int i = 0;
    if (0 && count(1)) return 1;
    while (i < 3) {
        printf("%d ", count(1));
        i = i + 1;
    }
    printf("%d %d\n", f(a,a), hits);
    return 0;
}
""", "", "2 4 6 10 6"
    yield "cache", r"""
int triangle(int n) {
    if (n <= 0) return 0;
    return n + triangle(n - 1);
}
int main() {
    int i = 0;
    while (i < 8) {
        printf("%d ", triangle(i / 2));
        i = i + 1;
    }
    return 0;
}
""", "", "0 0 1 1 3 3 6 6"
    names = [f"v{i}" for i in range(20)]
    params = ", ".join("int " + n for n in names)
    args = ", ".join(names)
    expr = " + ".join(f"{n} * {i+1}" for i, n in enumerate(names))
    yield "spill", f"""
int many({params}) {{return {expr};}}
int sum(int n) {{ if(n == 0) return 0; return n + sum(n-1); }}
int main() {{
    int pad[9000];
    {''.join('int '+n+' = get_int();' for n in names)}
    pad[8999] = sum(8);
    printf("%d %d", many({args}), pad[8999]);
    return 0;
}}
""", "".join(f"{i}\n" for i in range(20)), f"{sum(i*(i+1) for i in range(20))} 36"
    divisors = [-2147483647, -65536, -17, -3, -2, -1, 1, 2, 3, 5, 7, 11, 64, 65536, 131072, 998244353, 2147483647]
    values = [-2147483648, -2147483647, -1996488706, -100, -7, -1, 0, 1, 7, 1996488706, 2147483647]
    math = "".join(f'printf("%d %d ", x / ({d}), x % ({d}));' for d in divisors)
    expected = []
    for x in values:
        for d in divisors:
            q = abs(x) // abs(d) * (-1 if (x < 0) != (d < 0) else 1)
            expected.extend([(q + 2**31) % 2**32 - 2**31, x - q*d])
    yield "division", f"""
int main() {{
    int i = 0;
    while (i < {len(values)}) {{
        int x = get_int();
        {math}
        i = i + 1;
    }}
    return 0;
}}
""", "".join(f"{x}\n" for x in values), " ".join(map(str, expected))
    source = (ROOT / "tests/testfile14.txt").read_text(encoding="utf8")
    for a, b in [([1, 2, 3], [4, 5]), ([9], [0]), ([3, 10, 0, 7, 4], [1, 9, 3, 3])]:
        coeff = [0] * (len(a) + len(b) - 1)
        for i, x in enumerate(a):
            for j, y in enumerate(b):
                coeff[i+j] = (coeff[i+j] + x*y) % 998244353
        data = "".join(f"{x}\n" for x in [len(a), *a, len(b), *b])
        yield f"14-{len(coeff)}", source, data, f"{len(coeff)}: " + " ".join(map(str, coeff))


def pressure_result():
    xs = list(range(16))
    for _ in range(1000):
        for i in range(16):
            xs[i] = (xs[i] + xs[(i+1) % 16]) % 2**32
    return (sum(xs) + 2**31) % 2**32 - 2**31


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--mars", type=Path, required=True)
    parser.add_argument("--baseline", type=Path, help="Compare against a prior source zip instead of -O0")
    parser.add_argument("names", nargs="*")
    args = parser.parse_args()
    with tempfile.TemporaryDirectory() as tmp:
        cwd = Path(tmp)
        subprocess.run(["javac", "-encoding", "UTF-8", "-sourcepath", ROOT / "src",
                        "-d", cwd, ROOT / "src/Compiler.java"], check=True)
        if args.baseline:
            from zipfile import ZipFile
            with ZipFile(args.baseline) as z:
                z.extractall(cwd / "prior")
            subprocess.run(["javac", "-encoding", "UTF-8", "-d", ".", "Compiler.java"],
                           cwd=cwd / "prior", check=True)
        for name, source, data, expected in cases():
            if args.names and name not in args.names:
                continue
            costs = []
            for cp, mode in [("prior", []) if args.baseline else (tmp, ["-O0"]), (tmp, [])]:
                (cwd / "testfile.txt").write_text(source, encoding="utf8")
                subprocess.run(["java", "-cp", cp, "Compiler", *mode], cwd=cwd, check=True)
                (cwd / "testfile.txt").unlink()
                errors = (cwd / "error.txt").read_text()
                assert not errors, (name, errors)
                if cp != "prior":
                    for stage in ("before", "after"):
                        assert "int @main()" in (cwd / f"ir_{stage}.txt").read_text(encoding="utf8")
                        quads = (cwd / f"quad_{stage}.txt").read_text(encoding="utf8")
                        assert "(FUNC, _, _, @main)" in quads, (name, stage)
                run = subprocess.run(["java", "-jar", args.mars.resolve(), "--no-copyright",
                    "--messages-to-stderr", "--assemble-error-exit-code=2", "--simulate-error-exit-code=3",
                    "--instruction-statistics=stats.json", "--max-steps=30000000", "mips.txt"],
                    input=data, text=True, capture_output=True, cwd=cwd, timeout=100)
                assert not run.returncode and not run.stderr.strip(), (name, mode, run.stderr[:800])
                out = run.stdout.rstrip()
                assert out == expected.rstrip(), (name, mode, out[:400], expected[:400])
                costs.append(json.loads((cwd / "stats.json").read_text())["finalCycles"])
            print(f"{name:10} {costs[0]:12,.1f} -> {costs[1]:12,.1f}  ({1-costs[1]/costs[0]:.1%})", flush=True)
        (cwd / "testfile.txt").write_text("int main(){return no_such_name;}", encoding="utf8")
        subprocess.run(["java", "-cp", tmp, "Compiler"], cwd=cwd, check=True)
        assert (cwd / "error.txt").stat().st_size
        for output in ("mips.txt", "ir.txt", "ir_before.txt", "ir_after.txt", "quad_before.txt", "quad_after.txt"):
            assert not (cwd / output).exists(), output


if __name__ == "__main__":
    main()
