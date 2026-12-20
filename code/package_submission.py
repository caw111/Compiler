"""Build the compiler archive and four course listings in a clean directory."""
import argparse
from pathlib import Path
import subprocess
import tempfile
from zipfile import ZipFile, ZIP_DEFLATED

ROOT = Path(__file__).resolve().parent


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--student", default="24373168昌昂旺")
    parser.add_argument("--case", type=int, default=14)
    parser.add_argument("--source", type=Path)
    args = parser.parse_args()
    stem = f"testfile{args.case}{args.student}"
    source = args.source or ROOT / "tests" / f"testfile{args.case}.txt"
    dest = ROOT / "submission"
    dest.mkdir(exist_ok=True)
    with tempfile.TemporaryDirectory() as tmp:
        work = Path(tmp)
        src = ROOT / "src"
        archive = work / "Compiler-MIPS.zip"
        with ZipFile(archive, "w", ZIP_DEFLATED) as z:
            for path in sorted(src.rglob("*.java")) + [src / "config.json"]:
                if "test" not in path.relative_to(src).parts:
                    z.write(path, path.relative_to(src).as_posix())
        with ZipFile(archive) as z:
            z.extractall(work)
        subprocess.run(["javac", "-encoding", "UTF-8", "-d", "classes", "Compiler.java"],
                       cwd=work, check=True)
        (work / "testfile.txt").write_bytes(source.read_bytes())
        outputs = {}
        for stage, options in [("前", ["-O0"]), ("后", [])]:
            subprocess.run(["java", "-cp", "classes", "Compiler", *options], cwd=work, check=True)
            errors = (work / "error.txt").read_text(encoding="utf8")
            if errors:
                raise ValueError(errors)
            outputs[f"{stem}_优化{stage}目标代码.txt"] = (work / "mips.txt").read_bytes()
            ir = "ir_before.txt" if stage == "前" else "ir_after.txt"
            outputs[f"{stem}_优化{stage}中间代码.txt"] = (work / ir).read_bytes()
        with ZipFile(dest / f"{stem}.zip", "w", ZIP_DEFLATED) as z:
            for name, data in outputs.items():
                data.decode("utf8")
                z.writestr(name, data)
                (dest / name).write_bytes(data)
        (dest / archive.name).write_bytes(archive.read_bytes())
        print(dest)


if __name__ == "__main__":
    main()
