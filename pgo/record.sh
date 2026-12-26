#!/usr/bin/env bash
# Записывает профиль для PGO. Запускается внутри CI-образа Ladybird на ARM64: record.sh <корень репозитория>.
# Собирает настольный Ladybird со счётчиками, гоняет на нём Speedometer 3 и пишет pgo/ladybird.proftext.
set -euo pipefail

ROOT=$1
ENGINE=$ROOT/engine
git config --global --add safe.directory '*'

# Тот же clang 21, что и в Android NDK r29: иначе профиль подойдёт заметно хуже.
apt-get update
apt-get install -y --no-install-recommends clang-21 lld-21 llvm-21 libclang-rt-21-dev

cd "$ENGINE"
# Движок требует, чтобы rustc и clang были на одном LLVM. Счётчики пишем только для C++, поэтому это не нужно.
python3 - <<'PY'
from pathlib import Path

def replace(name, old, new):
    path = Path(name)
    text = path.read_text()
    assert text.count(old) == 1, (name, old)
    path.write_text(text.replace(old, new))

options = "Meta/CMake/compile_options.cmake"
replace(options, 'if (NOT CMAKE_CXX_COMPILER_ID STREQUAL "AppleClang" AND NOT rust_llvm_version STREQUAL clang_major_version)',
        "if (FALSE)")
replace(options, """    set(RUSTC_TARGET_PGO_FLAGS -Cprofile-generate=${CMAKE_BINARY_DIR}/profiles
        -Cllvm-args=-instrprof-atomic-counter-update-all --cfg ladybird_pgo_generate)
""", """    set(RUSTC_TARGET_PGO_FLAGS)
""")
replace("Meta/record-pgo-profile.py", '{"C++", "Rust"} - languages_in_profile', '{"C++"} - languages_in_profile')
# Порог общего числа счётчиков в движке рассчитан на C++ вместе с Rust. Вместо него проверяем главное:
# попали ли в профиль счётчики отрисовщика страниц (вёрстка есть только в нём), и печатаем, что записал каждый процесс.
replace("Meta/record-pgo-profile.py", """    if summary["total_count"] < MINIMUM_TOTAL_COUNT:
        log(f"{workload} recorded a total count below {MINIMUM_TOTAL_COUNT}")
        return None
""", """    for raw_profile in raw_profiles:
        part = profile_summary(llvm_profdata, raw_profile)
        log(f"{raw_profile.name}: {raw_profile.stat().st_size} bytes, count {part['total_count']}")
    hottest = subprocess.run(
        [llvm_profdata, "show", "--topn=40", str(profile)], capture_output=True, text=True, check=True
    ).stdout
    log("hottest functions:")
    print(hottest, flush=True)
    covered = subprocess.run(
        [llvm_profdata, "show", "--all-functions", "--covered", str(profile)], capture_output=True, text=True, check=True
    ).stdout
    if "3Web6Layout" not in covered:
        log(f"{workload} recorded no counts from the page renderer")
        return None
""")
# Браузер со счётчиками выходит медленно, а убитый процесс свой профиль не записывает.
replace("../web-benchmarks/run.py", "SHUTDOWN_GRACE_PERIOD_SECONDS = 10", "SHUTDOWN_GRACE_PERIOD_SECONDS = 600")
PY
export PYTHONUNBUFFERED=1

export VCPKG_ROOT=$ENGINE/Build/vcpkg-distribution
export CC=clang-21 CXX=clang++-21
export PATH="$(python3 Meta/Utils/python_environment.py --print-bin):$PATH"
python3 -c 'import sys, pathlib; sys.path.insert(0, "Meta"); from Utils.build_vcpkg import build_vcpkg; build_vcpkg(pathlib.Path("Build/vcpkg-distribution").resolve())'

cmake --preset Distribution -B Build/pgo \
    -DLADYBIRD_PGO_GENERATE=ON -DLADYBIRD_BASELINE_CPU_TARGET=ON \
    -DPKG_CONFIG_EXECUTABLE="$(command -v pkg-config)" -DPython3_EXECUTABLE="$(command -v python3)" \
    -DCMAKE_C_COMPILER=clang-21 -DCMAKE_CXX_COMPILER=clang++-21
cmake --build Build/pgo --target ladybird
ccache --show-stats || true

python3 -m venv /tmp/web-benchmarks-venv
/tmp/web-benchmarks-venv/bin/pip install -r "$ROOT/web-benchmarks/requirements.txt"
/tmp/web-benchmarks-venv/bin/python Meta/record-pgo-profile.py \
    --executable "$ENGINE/Build/pgo/bin/ladybird" --web-benchmarks "$ROOT/web-benchmarks" \
    --llvm-profdata llvm-profdata-21 --workloads Speedometer3 --output /tmp/ladybird.profdata --work-dir /tmp/pgo-training

# Текстовый вид читается любой версией llvm-profdata, в том числе той, что в NDK.
mkdir -p "$ROOT/pgo-out"
llvm-profdata-21 merge --text -o "$ROOT/pgo-out/ladybird.proftext" /tmp/ladybird.profdata
