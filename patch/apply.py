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

# --- Android 11 и 12 убивают процесс за close_range() (seccomp, SIGSYS) ---
process = ENGINE / "Libraries/LibCore/Process.cpp"
replace(process, """static Optional<int> close_undeclared_descriptors(ReadonlySpan<int> declared_descriptors)
{
""", """static Optional<int> close_undeclared_descriptors(ReadonlySpan<int> declared_descriptors)
{
#if defined(AK_OS_ANDROID)
    return close_undeclared_descriptors_one_by_one(declared_descriptors);
#else
""")
replace(process, """            return close_undeclared_descriptors_one_by_one(declared_descriptors);
        return error;
    }
    return {};
}

struct SpawnedChildContext {""", """            return close_undeclared_descriptors_one_by_one(declared_descriptors);
        return error;
    }
    return {};
#endif
}

struct SpawnedChildContext {""")

launcher = MAIN / "cpp/IsolatedLauncher.cpp"
replace(launcher, """    if (syscall(__NR_close_range, 0u, ~0u, CLOSE_RANGE_CLOEXEC) < 0) {
        for (int fd = 0; fd < 4096; ++fd)
            fcntl(fd, F_SETFD, FD_CLOEXEC);
    }
""", """    for (int fd = 0; fd < 4096; ++fd)
        fcntl(fd, F_SETFD, FD_CLOEXEC);
""")

# Подстраховка для остальных вызовов, которых старый Android не знает: вместо убийства процесса вернуть ENOSYS
# и записать номер вызова в ladybird.log. Песочница движка потом ставит свой обработчик поверх.
format_cpp = ENGINE / "AK/Format.cpp"
format_cpp.write_text(format_cpp.read_text() + r"""
#if defined(AK_OS_ANDROID) && defined(__aarch64__)
#    include <errno.h>
#    include <signal.h>
#    include <stdio.h>
#    include <ucontext.h>
#    include <unistd.h>

static void refuse_trapped_system_call(int, siginfo_t* info, void* context)
{
    static_cast<ucontext_t*>(context)->uc_mcontext.regs[0] = static_cast<unsigned long long>(-ENOSYS);
    char line[64];
    auto length = snprintf(line, sizeof(line), "Android refused system call %d\n", info->si_syscall);
    [[maybe_unused]] auto written = write(STDERR_FILENO, line, static_cast<size_t>(length));
}

__attribute__((constructor)) static void install_refused_system_call_handler()
{
    struct sigaction action {};
    action.sa_sigaction = refuse_trapped_system_call;
    action.sa_flags = SA_SIGINFO;
    sigaction(SIGSYS, &action, nullptr);
}
#endif
""")

# --- Если Hub не запустился, причину пишем в ladybird.log: приложение покажет его на экране ---
hub = MAIN / "cpp/HubConnection.cpp"
replace(hub, "#include <sys/socket.h>\n", """#include <fcntl.h>
#include <sys/socket.h>
#include <sys/wait.h>
#include <unistd.h>
""")
replace(hub, "ErrorOr<NonnullRefPtr<HubConnection>> HubConnection::launch(", """static void log_start_failure(ByteString const& message)
{
    auto const* cache_directory = getenv("XDG_CACHE_HOME");
    if (!cache_directory)
        return;
    auto path = ByteString::formatted("{}/ladybird.log", cache_directory);
    int fd = open(path.characters(), O_WRONLY | O_CREAT | O_APPEND | O_CLOEXEC, 0600);
    if (fd < 0)
        return;
    auto line = ByteString::formatted("{}\\n", message);
    [[maybe_unused]] auto written = write(fd, line.characters(), line.length());
    close(fd);
}

ErrorOr<NonnullRefPtr<HubConnection>> HubConnection::launch(""")
replace(hub, """    if (process.is_error())
        return process.release_error();
""", """    if (process.is_error()) {
        log_start_failure(ByteString::formatted("Unable to spawn the Hub: {}", process.error()));
        return process.release_error();
    }
""")
replace(hub, """    if (state.is_error())
        return Error::from_string_literal("The Hub ended before it answered");
""", """    if (state.is_error()) {
        int status = 0;
        pid_t waited = 0;
        for (int attempt = 0; attempt < 20 && waited == 0; ++attempt) {
            waited = waitpid(process.value().pid(), &status, WNOHANG);
            if (waited == 0)
                usleep(100000);
        }
        log_start_failure(ByteString::formatted("The Hub ended before it answered: waitpid {}, signal {}, exit code {}",
            waited, status & 0x7f, (status >> 8) & 0xff));
        return Error::from_string_literal("The Hub ended before it answered");
    }
""")

# --- Отладочные сообщения движка — ещё и в ladybird.log: не на всех телефонах есть logcat ---
replace(format_cpp, "    __android_log_write(ANDROID_LOG_DEBUG, s_log_tag_name, string.characters_without_null_termination());\n",
        "    __android_log_write(ANDROID_LOG_DEBUG, s_log_tag_name, string.characters_without_null_termination());\n"
        "    [[maybe_unused]] auto rc = ::write(STDERR_FILENO, string.characters_without_null_termination(), string.length() - 1);\n")

replace(format_cpp, "#    include <android/log.h>\n#    include <stdlib.h>\n",
        "#    include <android/log.h>\n#    include <stdlib.h>\n#    include <unistd.h>\n")

# Сервер Firefox DevTools включается из настроек приложения.
replace(hub, """        arguments.append("--force-cpu-painting"sv);
""", """        arguments.append("--force-cpu-painting"sv);
    if (getenv("LADYBIRD_DEVTOOLS"))
        arguments.append("--devtools"sv);
""")

# Куки пишутся на диск раз в 30 секунд: если Android убьёт приложение раньше, вход на сайт пропадёт.
cookie_jar = ENGINE / "Libraries/LibWebView/CookieJar.cpp"
replace(cookie_jar, "DATABASE_SYNCHRONIZATION_TIMER = AK::Duration::from_seconds(30);",
        "DATABASE_SYNCHRONIZATION_TIMER = AK::Duration::from_seconds(5);")

# Ядра до Linux 6.7 (на Android 11 это 4.14) не дают отобразить запечатанную от записи память как MAP_SHARED,
# даже только на чтение: каталог шрифтов не читался, и страница падала. Для чтения годится MAP_PRIVATE.
anonymous_buffer = ENGINE / "Libraries/LibCore/Rust/src/anonymous_buffer.rs"
replace(anonymous_buffer, """        let address = unsafe {
            libc::mmap(
                std::ptr::null_mut(),
                size,
                protection,
                libc::MAP_SHARED,
                file.as_raw_fd(),
                0,
            )
        };
        if address == libc::MAP_FAILED {
""", """        let mut address = unsafe {
            libc::mmap(
                std::ptr::null_mut(),
                size,
                protection,
                libc::MAP_SHARED,
                file.as_raw_fd(),
                0,
            )
        };
        if address == libc::MAP_FAILED
            && matches!(access, Access::ReadOnly)
            && io::Error::last_os_error().raw_os_error() == Some(libc::EPERM)
        {
            // SAFETY: This maps the same open file, privately and for reading only.
            address = unsafe {
                libc::mmap(
                    std::ptr::null_mut(),
                    size,
                    protection,
                    libc::MAP_PRIVATE,
                    file.as_raw_fd(),
                    0,
                )
            };
        }
        if address == libc::MAP_FAILED {
""")

# Отрисовка через GPU на Android 11 обрывала процесс с "Binder driver could not be opened": после песочницы
# Binder уже не открыть. Судя по всему, драйвер открывает его только на первом настоящем графическом буфере, поэтому
# такой буфер создаём и рисуем в него ещё до песочницы. При отрисовке на процессоре буферы не нужны вовсе.
# Сам /dev/binder открываем всегда: он нужен системным библиотекам дисплея.
compositor_sandbox = ENGINE / "Services/Compositor/SandboxLinux.cpp"
replace(compositor_sandbox, """#include <Compositor/SandboxPolicy.h>
""", """#include <Compositor/SandboxPolicy.h>
#if defined(AK_OS_ANDROID)
#    include <Compositor/SkiaBackendContext.h>
#endif
""")
replace(compositor_sandbox, """namespace Compositor {
""", """namespace Compositor {

#if defined(AK_OS_ANDROID)
void warm_up_gpu_before_sandbox(RefPtr<Gfx::SkiaBackendContext> const&);
#endif
""")
replace(compositor_sandbox, """    Sandbox::prepare_android_graphics_buffers();
    Sandbox::open_android_binder();
""", """    if (auto context = Gfx::SkiaBackendContext::the_main_thread_context()) {
        Sandbox::prepare_android_graphics_buffers();
        warm_up_gpu_before_sandbox(context);
    }
    Sandbox::open_android_binder();
""")

backing_header = ENGINE / "Services/Compositor/BackingStoreFactory.h"
replace(backing_header, """bool shared_image_buffer_is_in_use(Gfx::SharedImageBuffer const&);
""", """bool shared_image_buffer_is_in_use(Gfx::SharedImageBuffer const&);

#if defined(AK_OS_ANDROID)
void warm_up_gpu_before_sandbox(RefPtr<Gfx::SkiaBackendContext> const&);
#endif
""")
backing = ENGINE / "Services/Compositor/BackingStoreFactory.cpp"
replace(backing, """#include <LibGfx/SharedImageBuffer.h>
""", """#include <LibGfx/SharedImageBuffer.h>
#if defined(AK_OS_ANDROID)
#    include <core/SkCanvas.h>
#    include <core/SkColor.h>
#endif
""")
replace(backing, """bool shared_image_buffer_is_in_use([[maybe_unused]] Gfx::SharedImageBuffer const& buffer)
""", """#if defined(AK_OS_ANDROID)
void warm_up_gpu_before_sandbox(RefPtr<Gfx::SkiaBackendContext> const& skia_backend_context)
{
    auto store = create_backing_store(RustFFI::StoreKind::SharedGpuImage, { 16, 16 }, skia_backend_context);
    if (store.is_error()) {
        warnln("Could not warm up the GPU before the sandbox: {}", store.error());
        return;
    }
    store.value().surface->canvas().clear(SK_ColorBLACK);
    store.value().surface->flush_and_submit();
    warnln("Warmed up the GPU before the sandbox");
}
#endif

bool shared_image_buffer_is_in_use([[maybe_unused]] Gfx::SharedImageBuffer const& buffer)
""")

# Запасной путь по выбору в настройках: процесс отрисовки без песочницы. Обе половины песочницы (в самом процессе и в
# том, кто его запускает) выключаются вместе.
helpers = ENGINE / "Libraries/LibWebView/HelperProcess.cpp"
replace(helpers, """    RefPtr<Core::ProcessLaunchSandbox> launch_sandbox;
    if (browser_options.disable_sandbox == DisableSandbox::Yes)
""", """    RefPtr<Core::ProcessLaunchSandbox> launch_sandbox;
    bool without_sandbox = browser_options.disable_sandbox == DisableSandbox::Yes;
#if defined(AK_OS_ANDROID)
    if (process_type == ProcessType::Compositor && getenv("LADYBIRD_UNSANDBOXED_GPU"))
        without_sandbox = true;
#endif
    if (without_sandbox)
""")
web_process = ENGINE / "Libraries/LibWebView/Process.cpp"
replace(web_process, """    if (Application::browser_options().disable_sandbox == DisableSandbox::Yes)
        return false;
    return type == ProcessType::WebContent""", """    if (Application::browser_options().disable_sandbox == DisableSandbox::Yes)
        return false;
    if (type == ProcessType::Compositor && getenv("LADYBIRD_UNSANDBOXED_GPU"))
        return false;
    return type == ProcessType::WebContent""")

# AV1 на телефонах без аппаратного декодера считает процессор. Если его выключить, сайты вроде YouTube
# отдают VP9 или H.264, которые декодирует сам телефон.
video_decoder = ENGINE / "Libraries/LibMediaCodecs/Rust/src/ffmpeg/ffmpeg_video_decoder.rs"
replace(video_decoder, """        if !library.has_decoder(codec.codec_id()) {
            return None;
        }
""", """        if !library.has_decoder(codec.codec_id()) {
            return None;
        }
        #[cfg(target_os = "android")]
        if matches!(codec.codec_id(), CodecID::AV1) && std::env::var_os("LADYBIRD_DISABLE_AV1").is_some() {
            return None;
        }
""")

print("Оболочка поставлена")
