import os
import subprocess
import sys
import tempfile
import time
from pathlib import Path

WORKLOAD_SRC = """
public class BenchWorkload {
    private static final String[] TAGS = {"alpha", "beta", "gamma", "delta", "epsilon", "zeta"};

    public static long step(long acc, int i) {
        int v = (i * 31) ^ (i >>> 3);
        switch (v & 3) {
            case 0: acc += (v & 0xFF) * 7L; break;
            case 1: acc ^= ((long) v << 5) + 13L; break;
            case 2: acc -= (v & 0x7F) * 3L; break;
            default: acc += TAGS[i % TAGS.length].hashCode(); break;
        }
        return acc;
    }

    public static void main(String[] args) {
        int iters = args.length > 0 ? Integer.parseInt(args[0]) : 2_000_000;
        long warm = 0;
        for (int i = 0; i < 200_000; i++) warm = step(warm, i);
        long t0 = System.nanoTime();
        long acc = warm;
        for (int i = 0; i < iters; i++) acc = step(acc, i);
        long dt = System.nanoTime() - t0;
        System.out.printf(java.util.Locale.ROOT, "checksum=%d ns=%.2f%n", acc, (double) dt / iters);
    }
}
"""


def run_cmd(cmd, cwd=None):
    res = subprocess.run(cmd, cwd=cwd, capture_output=True, text=True)
    if res.returncode != 0:
        raise RuntimeError(f"command failed ({res.returncode}): {' '.join(cmd)}\n{res.stdout}\n{res.stderr}")
    return res.stdout.strip()


def main():
    root = Path(__file__).resolve().parent.parent
    jars = sorted((root / "target").glob("kiwi-guard-*.jar"))
    if not jars:
        print("Build kiwi-guard first: ./mvnw package -DskipTests", file=sys.stderr)
        return 1
    guard_jar = jars[-1]

    with tempfile.TemporaryDirectory() as tmp:
        td = Path(tmp)
        src = td / "BenchWorkload.java"
        src.write_text(WORKLOAD_SRC, encoding="utf-8")
        classes = td / "classes"
        classes.mkdir()
        run_cmd(["javac", "--release", "17", "-d", str(classes), str(src)])
        base_jar = td / "bench-base.jar"
        run_cmd(["jar", "cfe", str(base_jar), "BenchWorkload", "-C", str(classes), "."])

        print(f"Benchmarking with {guard_jar.name}")
        print(f"{'PRESET':<12} {'JAR_BYTES':>10} {'NS_PER_OP':>12} {'CHECKSUM':>22}")

        def measure(label, jar_path):
            out = run_cmd(["java", "-jar", str(jar_path), "2000000"])
            parts = dict(kv.split("=", 1) for kv in out.split() if "=" in kv)
            print(f"{label:<12} {jar_path.stat().st_size:>10} {float(parts['ns']):>12.2f} {parts['checksum']:>22}")
            return parts["checksum"]

        base_sum = measure("baseline", base_jar)
        for preset in ("mod", "standard", "strong"):
            out_jar = td / f"bench-{preset}.jar"
            t0 = time.perf_counter()
            run_cmd([
                "java", "-jar", str(guard_jar),
                f"--in={base_jar}", f"--out={out_jar}",
                f"--preset={preset}", "--seed=1337", "--verify", "--skipUpdateCheck",
            ], cwd=str(td))
            obf_ms = (time.perf_counter() - t0) * 1000.0
            s = measure(preset, out_jar)
            if s != base_sum:
                raise RuntimeError(f"checksum mismatch for {preset}: {s} != {base_sum}")
            print(f"  -> obfuscate+verify time: {obf_ms:.0f} ms")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
