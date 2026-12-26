#!/usr/bin/env python3

import runpy
import shutil
import sys
from pathlib import Path

ENGINE = Path(sys.argv[1])
ANDROID = ENGINE / "UI/Android"
MAIN = ANDROID / "src/main"
HERE = Path(__file__).resolve().parent
OURS = HERE.parent / "app"
PACKAGE = "java/org/serenityos/ladybird"

KEEP = {"Geolocation.kt", "WebView.kt", "WebViewImplementation.kt", "PageAutofill.kt", "IsolatedHelperService.kt",
        "SystemCertificates.kt", "TimerExecutorService.kt"}

def replace(path, old, new):
    text = path.read_text()
    found = text.count(old)
    if found != 1:
        sys.exit(f"{path.name}: ожидалось одно совпадение, найдено {found}: {old!r}")
    path.write_text(text.replace(old, new))

missing = KEEP - {f.name for f in (MAIN / PACKAGE).iterdir()}
if missing:
    sys.exit(f"В движке нет файлов: {sorted(missing)}")
for source in (MAIN / PACKAGE).iterdir():
    if source.name not in KEEP:
        source.unlink()
ct_logs = (MAIN / "res/raw/ct_logs.cnf").read_bytes()
shutil.rmtree(MAIN / "res")
shutil.rmtree(ANDROID / "src/androidTest", ignore_errors=True)
shutil.rmtree(ANDROID / "src/test", ignore_errors=True)

shutil.copytree(OURS / "res", MAIN / "res")
(MAIN / "res/raw").mkdir(exist_ok=True)
(MAIN / "res/raw/ct_logs.cnf").write_bytes(ct_logs)
shutil.copytree(OURS / "java", MAIN / "java", dirs_exist_ok=True)
shutil.copy(OURS / "AndroidManifest.xml", MAIN / "AndroidManifest.xml")
shutil.copy(OURS / "build.gradle.kts", ANDROID / "build.gradle.kts")
shutil.copy(OURS / "settings.gradle.kts", ANDROID / "settings.gradle.kts")
shutil.copy(OURS / "proguard-rules.pro", ANDROID / "proguard-rules.pro")

geolocation = MAIN / PACKAGE / "Geolocation.kt"
replace(geolocation, "@androidx.annotation.RequiresApi(", "@android.annotation.TargetApi(")
replace(geolocation, "Vedalia isn't allowed to use the location", "The browser isn't allowed to use the location")

runpy.run_path(str(HERE / "engine.py"), {"ENGINE": ENGINE, "ANDROID": ANDROID, "MAIN": MAIN, "HERE": HERE, "replace": replace})

print("Оболочка поставлена")
