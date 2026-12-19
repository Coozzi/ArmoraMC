"""Run from a disposable directory with the compiled PaletteGrowthChecks classpath."""
import argparse
import hashlib
import json
from pathlib import Path
import statistics
import subprocess


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("classpath", help="JVM classpath or @argfile containing -cp and the classpath")
    parser.add_argument("library", type=Path)
    parser.add_argument("patterns", type=Path)
    parser.add_argument("output", type=Path)
    parser.add_argument("--kernel", choices=("auto", "neon"), default="neon")
    args = parser.parse_args()
    if args.output.exists():
        parser.error("choose a new output path")
    cp = [args.classpath] if args.classpath.startswith("@") else ["-cp", args.classpath]
    command = ["java", "-Xms128m", "-Xmx512m", "-XX:ActiveProcessorCount=1",
               "--enable-native-access=ALL-UNNAMED", *cp, "org.mcserver.acceleration.PaletteGrowthChecks"]
    vector = args.kernel
    runs = []
    for order in (["shadow"], ["base", "java", "scalar", vector],
                  [vector, "scalar", "java", "base"], ["java", vector, "base", "scalar"]):
        for mode in order:
            result = subprocess.run([*command, mode, str(args.library.resolve()), str(args.patterns.resolve())],
                                    stdout=subprocess.PIPE, check=True, timeout=120)
            row, = [json.loads(line) for line in result.stdout.splitlines() if line.startswith(b'{"mode"')]
            if row["mode"] != mode or (runs and row["checksum"] != runs[0]["checksum"]):
                raise ValueError(f"inconsistent block edits in {mode}")
            runs.append(row)
            print(mode, row["medianNsPerEdit"], flush=True)
    metrics = ("medianNsPerEdit", "batchP99Ns", "maxNs", "cpuNsPerEdit", "bytesPerEdit")
    summary = {mode: {key: statistics.median(r[key] for r in runs if r["mode"] == mode) for key in metrics}
               for mode in ("base", "java", "scalar", vector)}
    report = {"patternsSha256": hashlib.sha256(args.patterns.read_bytes()).hexdigest(),
              "librarySha256": hashlib.sha256(args.library.read_bytes()).hexdigest(),
              "medianAcrossForks": summary, "runs": runs}
    with args.output.open("x", encoding="utf-8") as f:
        json.dump(report, f, indent=2)
        f.write("\n")


if __name__ == "__main__":
    main()
