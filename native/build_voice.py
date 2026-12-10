from pathlib import Path
import re
import math
import struct
import subprocess
import sys

root = Path(__file__).resolve().parent.parent
output = root / "build"
source = output / "codec2-source"
revision = "310777b1c6f1af0bc7c72f5b32f80f6fd9136962"
if not source.exists():
    subprocess.run(["git", "clone", "https://github.com/drowe67/codec2.git", str(source)], check=True)
    subprocess.run(["git", "-C", str(source), "checkout", "--detach", revision], check=True)
assert subprocess.check_output(["git", "-C", str(source), "rev-parse", "HEAD"], text=True).strip() == revision
src = source / "src"
build = output / "codec2-generated"
build.mkdir(exist_ok=True)
version = (source / "cmake" / "version.h.in").read_text()
for name, value in {"MAJOR": 1, "MINOR": 2, "PATCH": 0}.items():
    version = version.replace("@CODEC2_VERSION_" + name + "@", str(value))
(build / "codec2").mkdir(exist_ok=True)
(build / "codec2" / "version.h").write_text(version.replace("#cmakedefine", "#define"))
cmake = (src / "CMakeLists.txt").read_text()
tables = dict(re.findall(r"set\((CODEBOOKS\w*)\s+(.*?)\)", cmake, re.S))
for filename, symbol, group in re.findall(
    r"OUTPUT \$\{CMAKE_CURRENT_BINARY_DIR\}/(codebook\w*\.c)\s+COMMAND generate_codebook (\w+) \$\{(CODEBOOKS\w*)\}", cmake
):
    defs, rows = [], []
    for index, name in enumerate(re.findall(r"\$\{D\}/(\S+\.txt)", tables[group])):
        data = " ".join(line.split("#", 1)[0] for line in (src / "codebook" / name).read_text().splitlines()).split()
        width, count = map(int, data[:2])
        assert len(data[2:]) == width * count
        values = [format(struct.unpack("f", struct.pack("f", float(x)))[0], ".6g") for x in data[2:]]
        defs.append(f"static float codes{index}[] = {{" + ",".join(values) + "};")
        rows.append(f"{{{width},{round(math.log2(count))},{count},codes{index}}},")
    (build / filename).write_text('#include "defines.h"\n' + "\n".join(defs)
        + f"\nconst struct lsp_codebook {symbol}[] = {{" + "".join(rows) + "{0,0,0,0}};\n")
sources = "dump.c lpc.c nlp.c postfilter.c sine.c codec2.c codec2_fft.c kiss_fft.c kiss_fftr.c interp.c lsp.c mbest.c newamp1.c phase.c quantise.c pack.c".split()
files = [str(src / name) for name in sources] + [str(path) for path in sorted(build.glob("codebook*.c"))]
ndk = Path(sys.argv[1]) / "ndk" / "27.1.12297006" / "toolchains" / "llvm" / "prebuilt" / "windows-x86_64" / "bin"
for abi, target in {"arm64-v8a": "aarch64-linux-android23", "armeabi-v7a": "armv7a-linux-androideabi23",
                    "x86_64": "x86_64-linux-android23", "x86": "i686-linux-android23"}.items():
    lib = output / "voice-libs" / abi / "libgotenvoice.so"
    lib.parent.mkdir(parents=True, exist_ok=True)
    subprocess.run([str(ndk / "clang.exe"), "--target=" + target, "-shared", "-fPIC", "-O2",
                    "-Wl,--no-undefined,-z,max-page-size=16384", "-I" + str(src), "-I" + str(build), str(root / "native" / "voice.c"),
                    *files, "-lm", "-o", str(lib)], check=True)
