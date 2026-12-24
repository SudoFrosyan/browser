#!/usr/bin/env python3
"""Ставит нашу оболочку вместо приложения из порта Ladybird: apply.py <каталог движка>.

Из порта остаются движок, мост к нему на C++ и несколько файлов Kotlin, которые показывают страницу.
Интерфейс, вкладки, история, загрузки, манифест и сборка Gradle — наши, из каталога app/.
"""

import shutil
import sys
from pathlib import Path

ENGINE = Path(sys.argv[1])
ANDROID = ENGINE / "UI/Android"
MAIN = ANDROID / "src/main"
HERE = Path(__file__).resolve().parent
OURS = HERE.parent / "app"
PACKAGE = "java/org/serenityos/ladybird"

# Показ страницы и ввод, изолированные процессы, сертификаты и таймеры.
KEEP = {"WebView.kt", "WebViewImplementation.kt", "PageAutofill.kt", "IsolatedHelperService.kt",
        "SystemCertificates.kt", "TimerExecutorService.kt"}


def replace(path, old, new):
    text = path.read_text()
    found = text.count(old)
    if found != 1:
        sys.exit(f"{path.name}: ожидалось одно совпадение, найдено {found}: {old!r}")
    path.write_text(text.replace(old, new))


# --- Приложение порта убираем целиком, кроме перечисленного ---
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

# --- Ставим своё ---
shutil.copytree(OURS / "res", MAIN / "res")
(MAIN / "res/raw").mkdir(exist_ok=True)
(MAIN / "res/raw/ct_logs.cnf").write_bytes(ct_logs)
shutil.copytree(OURS / "java", MAIN / "java", dirs_exist_ok=True)
shutil.copy(OURS / "AndroidManifest.xml", MAIN / "AndroidManifest.xml")
shutil.copy(OURS / "build.gradle.kts", ANDROID / "build.gradle.kts")
shutil.copy(OURS / "settings.gradle.kts", ANDROID / "settings.gradle.kts")
shutil.copy(OURS / "proguard-rules.pro", ANDROID / "proguard-rules.pro")

# --- Удаление данных одного сайта (в движке такой операции нет) ---
# Идёт через уже существующее сообщение о разрешениях сайта, чтобы не менять протокол и JNI.
operations = ENGINE / "Services/Hub/OperationsAndroid.cpp"
replace(operations, "#include <LibURL/Parser.h>\n", """#include <LibURL/Parser.h>
#include <LibURL/Site.h>
#include <LibWebCommon/StorageAPI/StorageKey.h>
#include <LibWebView/CookieJar.h>
#include <LibWebView/FileSystemStore.h>
#include <LibWebView/IndexedDBRegistry.h>
#include <LibWebView/ServiceWorkerRegistry.h>
#include <LibWebView/StorageJar.h>
""")
replace(operations, "void hub_set_site_permission_decision(Arguments::SetSitePermissionDecision& arguments)\n",
        (HERE / "clear_site.cpp.part").read_text() +
        "\nvoid hub_set_site_permission_decision(Arguments::SetSitePermissionDecision& arguments)\n")
replace(operations, """    auto url = URL::Parser::basic_parse(origin);
    auto name = Web::Permissions::permission_name_from_string(permission);""",
        """    auto url = URL::Parser::basic_parse(origin);
    if (url.has_value() && permission == "clear-site-data"sv) {
        clear_data_of_site(*url);
        return;
    }
    auto name = Web::Permissions::permission_name_from_string(permission);""")

# --- Отмена загрузки, которую качает движок ---
jni = MAIN / "cpp/LadybirdActivity.cpp"
replace(jni, """extern "C" JNIEXPORT void JNICALL
Java_org_serenityos_ladybird_LadybirdActivity_nativeResumeDownload(""",
        """extern "C" JNIEXPORT void JNICALL Java_org_serenityos_ladybird_LadybirdActivity_nativeCancelDownload(JNIEnv*, jobject, jlong);
extern "C" JNIEXPORT void JNICALL
Java_org_serenityos_ladybird_LadybirdActivity_nativeCancelDownload(JNIEnv*, jobject, jlong id)
{
    if (s_hub_connection)
        s_hub_connection->async_cancel_download(static_cast<u64>(id));
}

extern "C" JNIEXPORT void JNICALL
Java_org_serenityos_ladybird_LadybirdActivity_nativeResumeDownload(""")

# --- Причину отказа Hub пишем в logcat: warnln в приложении уходит в никуда ---
replace(jni, 'warnln("Unable to start the Hub: {}", connection.error());',
        'AK::set_debug_enabled(true);\n        dbgln("Unable to start the Hub: {}", connection.error());')

print("Оболочка поставлена")
