"""Check the six base cases by default, or pass case numbers such as 7 8 9."""
import argparse
from pathlib import Path
import shutil
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parent
SRC = ROOT.parents[1] / "src"


def check(case, work, classes):
    source = ROOT / f"{case:02}"
    dest = work / source.name
    dest.mkdir()
    shutil.copyfile(source / "testfile.txt", dest / "testfile.txt")
    try:
        run = subprocess.run(["java", "-Xmx128m", "-cp", classes, "Compiler"],
                             cwd=dest, capture_output=True, timeout=12)
    except subprocess.TimeoutExpired:
        print(f"{case:02} TIMEOUT")
        return False
    errors = dest / "error.txt"
    if run.returncode or not errors.is_file():
        print(f"{case:02} ERROR", run.returncode, run.stderr[:500].decode(errors="replace"))
        return False
    expected = (source / "expected.txt").read_text(encoding="utf8").splitlines()
    actual = errors.read_text(encoding="utf8").splitlines()
    if actual != expected:
        print(f"{case:02} FAIL  expected {expected}  got {actual}")
        return False
    print(f"{case:02} PASS")
    return True


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("cases", type=int, nargs="*")
    cases = list(dict.fromkeys(parser.parse_args().cases or range(1, 7)))
    if not all(1 <= case <= 9 for case in cases):
        parser.error("Choose cases between 1 and 9")
    with tempfile.TemporaryDirectory() as tmp:
        work = Path(tmp)
        classes = work / "classes"
        subprocess.run(["javac", "-encoding", "UTF-8", "-sourcepath", SRC,
                        "-d", classes, SRC / "Compiler.java"], check=True)
        passed = sum(check(case, work, classes) for case in cases)
        print(f"{passed}/{len(cases)}")
        raise SystemExit(int(passed != len(cases)))
