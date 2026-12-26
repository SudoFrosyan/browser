# Правки самого движка и его C++. Запускается из apply.py. По этому файлу сборка на GitHub решает, нужен ли новый
# движок или годится готовый из кэша, поэтому ничего про Kotlin здесь быть не должно.
# --- Удаление данных одного сайта (в движке такой операции нет) ---
# Идёт через уже существующее сообщение о разрешениях сайта, чтобы не менять протокол и JNI.
operations = ENGINE / "Services/Hub/OperationsAndroid.cpp"
replace(operations, "#include <LibURL/Parser.h>\n", """#include <LibURL/Parser.h>
#include <LibCore/File.h>
#include <LibURL/Site.h>
#include <LibWebCommon/StorageAPI/StorageKey.h>
#include <LibWebView/CookieJar.h>
#include <LibWebView/FileSystemStore.h>
#include <LibWebView/IndexedDBRegistry.h>
#include <LibWebView/ServiceWorkerRegistry.h>
#include <LibWebView/StorageJar.h>
#include <stdio.h>
""")
replace(operations, "void hub_set_site_permission_decision(Arguments::SetSitePermissionDecision& arguments)\n",
        (HERE / "clear_site.cpp.part").read_text() + (HERE / "cookies.cpp.part").read_text() +
        "\nvoid hub_set_site_permission_decision(Arguments::SetSitePermissionDecision& arguments)\n")
replace(operations, """    auto url = URL::Parser::basic_parse(origin);
    auto name = Web::Permissions::permission_name_from_string(permission);""",
        """    // Куки: вместо адреса здесь путь к файлу.
    if (permission == "export-cookies"sv) {
        export_cookies(origin);
        return;
    }
    if (permission == "import-cookies"sv) {
        import_cookies(origin);
        return;
    }
    auto url = URL::Parser::basic_parse(origin);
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

# --- Скорость: -O3 и оптимизация при компоновке (LTO) вместо -O2 ---
build_native = ANDROID / "build-native.sh"
replace(build_native, """        -DCMAKE_BUILD_TYPE=RelWithDebInfo "-DCMAKE_MAP_IMPORTED_CONFIG_RELWITHDEBINFO=RelWithDebInfo;Release;None;NOCONFIG;" \\
""", """        -DCMAKE_BUILD_TYPE=Release -DLADYBIRD_ENABLE_LTO=ON \\
""")
# PGO только для C++: у rustc другая версия LLVM, чем у clang из NDK, и общий профиль движок не принимает.
replace(build_native, """        -DCMAKE_CXX_FLAGS=-std=c++23
""", """        "-DCMAKE_CXX_FLAGS=-std=c++23${LADYBIRD_ANDROID_PGO:+ -fprofile-use=$LADYBIRD_ANDROID_PGO -Wno-profile-instr-unprofiled -Wno-profile-instr-out-of-date -Wno-backend-plugin}"
""")

# ---------------------------------------------------------------- приватность
# Всё включается переменными окружения из настроек приложения; без них движок ведёт себя как обычно.
libweb = ENGINE / "Libraries/LibWeb"
rust_web = libweb / "Bindings/Rust/src"

# Шум в toDataURL / toBlob: значением переменной служит случайное зерно этого запуска.
serialize_bitmap = libweb / "HTML/Canvas/SerializeBitmap.cpp"
replace(serialize_bitmap, "static ErrorOr<ByteBuffer> encode_bitmap(", """static ErrorOr<NonnullRefPtr<Gfx::Bitmap>> with_canvas_noise(Gfx::Bitmap const& source, u64 seed)
{
    auto bitmap = TRY(source.clone());
    for (int y = 0; y < bitmap->height(); ++y) {
        auto* row = bitmap->scanline_u8(y);
        for (int x = 0; x < bitmap->width(); ++x) {
            u64 hash = seed ^ (static_cast<u64>(y) << 32 | static_cast<u64>(x));
            hash = (hash ^ (hash >> 30)) * 0xbf58476d1ce4e5b9ULL;
            hash = (hash ^ (hash >> 27)) * 0x94d049bb133111ebULL;
            hash ^= hash >> 31;
            if ((hash & 31) != 0)
                continue;
            auto* pixel = row + x * 4;
            auto& channel = pixel[(hash >> 8) % 3];
            // Цвет не должен стать больше прозрачности: пиксели могут быть с предумноженной альфой.
            if (pixel[3] != 0 && (channel ^ 1) <= pixel[3])
                channel ^= 1;
        }
    }
    return bitmap;
}

static ErrorOr<ByteBuffer> encode_bitmap(""")
replace(serialize_bitmap, """void* receiver, void (*receive)(void*, u8 const*, size_t));
""", """u64 noise_seed, void* receiver, void (*receive)(void*, u8 const*, size_t));
""")
replace(serialize_bitmap, "bool as_jpeg, Optional<i32> jpeg_quality)\n{", "bool as_jpeg, Optional<i32> jpeg_quality, u64 noise_seed)\n{")
replace(serialize_bitmap, """i32 jpeg_quality, void* receiver, void (*receive)(void*, u8 const*, size_t))
{""", """i32 jpeg_quality, u64 noise_seed, void* receiver, void (*receive)(void*, u8 const*, size_t))
{""")
replace(serialize_bitmap, "Optional<i32> {});\n", "Optional<i32> {}, noise_seed);\n")
replace(serialize_bitmap, "    auto bitmap = frame.bitmap_sharing_pixels();\n",
        """    NonnullRefPtr<Gfx::Bitmap const> bitmap = frame.bitmap_sharing_pixels();
    if (noise_seed != 0)
        bitmap = TRY(with_canvas_noise(*bitmap, noise_seed));
""")

# Зерно для документа: зерно запуска вместе с временем его загрузки, поэтому после перезагрузки страницы шум другой,
# а внутри одной страницы одинаковый.
offscreen = rust_web / "html/offscreen_canvas.rs"
offscreen.write_text(offscreen.read_text() + """
/// The seed of the noise for a document, or 0 if the noise of this variable is off.
pub(crate) fn noise_seed(variable: &str, time_origin: f64) -> u64 {
    std::env::var(variable)
        .ok()
        .and_then(|seed| seed.parse::<u64>().ok())
        .map_or(0, |seed| {
            let mut hash = seed ^ time_origin.to_bits();
            hash = (hash ^ (hash >> 30)).wrapping_mul(0xbf58_476d_1ce4_e5b9);
            hash = (hash ^ (hash >> 27)).wrapping_mul(0x94d0_49bb_1331_11eb);
            (hash ^ (hash >> 31)) | 1
        })
}
""")
replace(offscreen, """        jpeg_quality: i32,
        receiver: *mut c_void,""", """        jpeg_quality: i32,
        noise_seed: u64,
        receiver: *mut c_void,""")
replace(offscreen, """    quality: Option<f64>,
    read_file: F,
""", """    quality: Option<f64>,
    noise_seed: u64,
    read_file: F,
""")
replace(offscreen, """            jpeg_quality.unwrap_or(0),
""", """            jpeg_quality.unwrap_or(0),
            noise_seed,
""")
replace(offscreen, """            global_realm,
            result,
            bitmap,
            options,
        };""", """            global_realm,
            result,
            bitmap,
            options,
            noise_seed: noise_seed(
                "LADYBIRD_NOISE_CANVAS",
                settings_object_of_realm(vm, global_realm).time_origin(),
            ),
        };""")
replace(offscreen, "serialize_bitmap(bitmap, &request.options.r#type, request.options.quality, <[u8]>::to_vec)",
        "serialize_bitmap(\n                    bitmap,\n                    &request.options.r#type,\n"
        "                    request.options.quality,\n                    request.noise_seed,\n"
        "                    <[u8]>::to_vec,\n                )")
replace(offscreen, """    options: ImageEncodeOptions,
}""", """    options: ImageEncodeOptions,
    #[gc(untraced)]
    noise_seed: u64,
}""")

canvas_element = rust_web / "html/html_canvas_element.rs"
replace(canvas_element, "PlaceholderLink, serialize_bitmap};", "PlaceholderLink, noise_seed, serialize_bitmap};")
canvas_element.write_text(canvas_element.read_text() + """
fn canvas_noise_seed(canvas: &DomNode) -> u64 {
    // SAFETY: The node is live, and LibWeb returns the live relevant settings object of its node document.
    let settings_object = unsafe {
        CppEnvironmentSettingsObject::from_raw(web_bindings_relevant_settings_object_of_node_document(canvas.as_ptr()))
    };
    noise_seed("LADYBIRD_NOISE_CANVAS", settings_object.time_origin())
}
""")
replace(canvas_element, "serialize_bitmap(&bitmap, &r#type, quality_if_number(quality), |bytes| {",
        "serialize_bitmap(&bitmap, &r#type, quality_if_number(quality), canvas_noise_seed(this), |bytes| {")
replace(canvas_element, """    #[gc(untraced)]
    quality: Option<f64>,
}""", """    #[gc(untraced)]
    quality: Option<f64>,
    #[gc(untraced)]
    noise_seed: u64,
}""")
replace(canvas_element, """        quality: quality_if_number(quality),
    };""", """        quality: quality_if_number(quality),
        noise_seed: canvas_noise_seed(this),
    };""")
replace(canvas_element, "serialize_bitmap(&result, &serialization.r#type, serialization.quality, <[u8]>::to_vec)",
        "serialize_bitmap(\n                &result,\n                &serialization.r#type,\n"
        "                serialization.quality,\n                serialization.noise_seed,\n"
        "                <[u8]>::to_vec,\n            )")

# То же для getImageData. Зерно смешивается с координатами, поэтому повторное чтение даёт те же пиксели.
image_data_rs = rust_web / "html/canvas_image_data.rs"
replace(image_data_rs, """                core::ptr::copy_nonoverlapping(source, destination, row_size);
            }
        }
""", """                core::ptr::copy_nonoverlapping(source, destination, row_size);
            }
        }
        let seed = crate::html::offscreen_canvas::noise_seed(
            "LADYBIRD_NOISE_CANVAS",
            crate::bindings::environment_settings_object::settings_object_of_realm(cx.vm(), cx.realm()).time_origin(),
        );
        if seed != 0 {
            for row in 0..rows {
                for column in 0..row_size / BYTES_PER_PIXEL {
                    let mut hash = seed ^ (((top as u64 + row as u64) << 32) | (left as u64 + column as u64));
                    hash = (hash ^ (hash >> 30)).wrapping_mul(0xbf58_476d_1ce4_e5b9);
                    hash = (hash ^ (hash >> 27)).wrapping_mul(0x94d0_49bb_1331_11eb);
                    hash ^= hash >> 31;
                    if hash & 31 != 0 {
                        continue;
                    }
                    let offset =
                        (destination_y + row) * destination_pitch + (destination_x + column) * BYTES_PER_PIXEL;
                    // SAFETY: This is a pixel of a row that was copied above.
                    unsafe {
                        let pixel = image_data_pixels.as_ptr().add(offset);
                        if *pixel.add(3) != 0 {
                            *pixel.add(((hash >> 8) % 3) as usize) ^= 1;
                        }
                    }
                }
            }
        }
""")

# WebGL: шум в readPixels и подмена названия видеочипа.
buffer_source = rust_web / "web_gl/buffer_source.rs"
buffer_source.write_text(buffer_source.read_text() + """
pub(crate) fn with_readback_noise(
    pixels: &[u8],
    format: u32,
    r#type: u32,
    time_origin: f64,
) -> std::borrow::Cow<'_, [u8]> {
    const RGBA: u32 = 0x1908;
    const UNSIGNED_BYTE: u32 = 0x1401;
    let seed = crate::html::offscreen_canvas::noise_seed("LADYBIRD_NOISE_WEBGL", time_origin);
    if seed == 0 {
        return std::borrow::Cow::Borrowed(pixels);
    }
    let (RGBA, UNSIGNED_BYTE) = (format, r#type) else {
        return std::borrow::Cow::Borrowed(pixels);
    };
    let mut noisy = pixels.to_vec();
    for (index, pixel) in noisy.chunks_exact_mut(4).enumerate() {
        let mut hash = seed ^ index as u64;
        hash = (hash ^ (hash >> 30)).wrapping_mul(0xbf58_476d_1ce4_e5b9);
        hash = (hash ^ (hash >> 27)).wrapping_mul(0x94d0_49bb_1331_11eb);
        hash ^= hash >> 31;
        if hash & 31 == 0 && pixel[3] != 0 {
            pixel[((hash >> 8) % 3) as usize] ^= 1;
        }
    }
    std::borrow::Cow::Owned(noisy)
}
""")
webgl1 = rust_web / "web_gl/web_gl_rendering_context_overloads.rs"
replace(webgl1, "if write_checked(&view, pixels, 0).is_err() {",
        "let time_origin =\n"
        "                    crate::bindings::environment_settings_object::settings_object_of_realm(cx.vm(), cx.realm())\n"
        "                        .time_origin();\n"
        "                let pixels = super::buffer_source::with_readback_noise(pixels, format, r#type, time_origin);\n"
        "                if write_checked(&view, &pixels, 0).is_err() {")
webgl2 = rust_web / "web_gl/web_gl2_rendering_context_overloads.rs"
replace(webgl2, "if write_checked(&dst_data, pixels, destination_bytes.start).is_err() {",
        "let time_origin =\n"
        "                    crate::bindings::environment_settings_object::settings_object_of_realm(cx.vm(), cx.realm())\n"
        "                        .time_origin();\n"
        "                let pixels = super::buffer_source::with_readback_noise(pixels, format, r#type, time_origin);\n"
        "                if write_checked(&dst_data, &pixels, destination_bytes.start).is_err() {")
for overloads, name in ((webgl1, "read_pixels"), (webgl2, "read_pixels_with_offset")):
    replace(overloads, f"""pub(crate) fn {name}(
        &self,
        _: &BrandedCallContext<'_>,""", f"""pub(crate) fn {name}(
        &self,
        cx: &BrandedCallContext<'_>,""")
parameters = rust_web / "web_gl/parameters.rs"
replace(parameters, """    let vendor = context.proxy.get_string(GL_VENDOR);
""", """    if let Some(vendor) = std::env::var_os("LADYBIRD_GL_VENDOR") {
        return string_value(cx, Utf16String::from_ascii(vendor.as_encoded_bytes()));
    }
    let vendor = context.proxy.get_string(GL_VENDOR);
""")
replace(parameters, """fn unmasked_renderer(context: &ContextState, cx: &BrandedCallContext<'_>) -> Value {
""", """fn unmasked_renderer(context: &ContextState, cx: &BrandedCallContext<'_>) -> Value {
    if let Some(renderer) = std::env::var_os("LADYBIRD_GL_RENDERER") {
        return string_value(cx, Utf16String::from_ascii(renderer.as_encoded_bytes()));
    }
""")

# Звук: отпечаток снимают через OfflineAudioContext, туда и добавляется неслышимый шум.
offline_audio = rust_web / "web_audio/offline_audio_context.rs"
replace(offline_audio, """                overwrite_float32_array(&channel_data, &rendered_channels[channel_index as usize]);
""", """                let samples = &rendered_channels[channel_index as usize];
                let seed = crate::html::offscreen_canvas::noise_seed(
                    "LADYBIRD_NOISE_AUDIO",
                    crate::bindings::environment_settings_object::settings_object_of_realm(vm, self.context.realm())
                        .time_origin(),
                );
                if seed != 0 {
                    let noisy: Vec<f32> = samples
                        .iter()
                        .enumerate()
                        .map(|(index, sample)| {
                            let hash = (seed ^ index as u64).wrapping_mul(0x9e37_79b9_7f4a_7c15) >> 32;
                            sample * (1.0 + ((hash % 9) as f32 - 4.0) * 1e-7)
                        })
                        .collect();
                    overwrite_float32_array(&channel_data, &noisy);
                } else {
                    overwrite_float32_array(&channel_data, samples);
                }
""")

# Свой отпечаток: число ядер, размер экрана, User-Agent, часовой пояс.
navigator_cpp = libweb / "HTML/Navigator.cpp"
replace(navigator_cpp, "#include <LibWebCommon/Loader/UserAgent.h>\n",
        "#include <LibWebCommon/Loader/UserAgent.h>\n#include <stdlib.h>\n")
replace(navigator_cpp, "    return Core::System::hardware_concurrency();\n",
        """    if (auto const* cores = getenv("LADYBIRD_CORES"))
        return static_cast<u32>(strtoul(cores, nullptr, 10));
    return Core::System::hardware_concurrency();
""")

screen_cpp = libweb / "CSS/Screen.cpp"
replace(screen_cpp, "#include <LibWeb/Page/Page.h>\n", "#include <LibWeb/Page/Page.h>\n#include <stdio.h>\n#include <stdlib.h>\n")
replace(screen_cpp, """    *height = area.height().to_int();
}
""", """    *height = area.height().to_int();
    if (auto const* size = getenv("LADYBIRD_SCREEN")) {
        int fake_width = 0;
        int fake_height = 0;
        if (sscanf(size, "%dx%d", &fake_width, &fake_height) == 2) {
            *x = 0;
            *y = 0;
            *width = fake_width;
            *height = fake_height;
        }
    }
}
""")

view_jni = MAIN / "cpp/WebViewImplementationNativeJNI.cpp"
replace(view_jni, "#include <LibWebView/URL.h>\n", "#include <LibWebView/URL.h>\n#include <stdlib.h>\n#include <string.h>\n")
replace(view_jni, """    return mobile ? mobile_user_agent : desktop_user_agent;
""", """    if (auto const* user_agent = getenv("LADYBIRD_USER_AGENT"))
        return StringView { user_agent, strlen(user_agent) };
    return mobile ? mobile_user_agent : desktop_user_agent;
""")

replace(hub, """        arguments.append("--devtools"sv);
""", """        arguments.append("--devtools"sv);
    if (auto const* time_zone = getenv("LADYBIRD_TIMEZONE"))
        arguments.append(ByteString::formatted("--default-time-zone={}", time_zone));
""")

# WebRTC: выключить совсем или не выдавать сайтам свой IP (соединение только через TURN-серверы).
rtc = libweb / "WebRTC/RTCPeerConnection.cpp"
replace(rtc, "#include <LibWebRTCClient/Client.h>\n", "#include <LibWebRTCClient/Client.h>\n#include <stdlib.h>\n")
replace(rtc, """    config.set("host_candidates"sv, may_capture ? "exposed"sv : "obfuscated"sv);
""", """    config.set("host_candidates"sv, may_capture ? "exposed"sv : "obfuscated"sv);
    if (getenv("LADYBIRD_WEBRTC_HIDE_IP")) {
        config.set("ice_transport_policy"sv, "relay"sv);
        config.set("host_candidates"sv, "obfuscated"sv);
    }
""")
replace(rtc, """    if (!WebRTCAgent::the().is_ready())
        return WebIDL::OperationError::create("Unable to start the WebRTC helper"_utf16);
""", """    if (getenv("LADYBIRD_DISABLE_WEBRTC"))
        return WebIDL::OperationError::create("WebRTC is turned off"_utf16);
    if (!WebRTCAgent::the().is_ready())
        return WebIDL::OperationError::create("Unable to start the WebRTC helper"_utf16);
""")

# Захват экрана и passkey убраны из того, что видят сайты: [Experimental] выключен, пока его не включат явно.
replace(libweb / "MediaCapture/MediaDevices.idl",
        "[CreatesPromise, ImplementedIn=Rust] Promise<MediaStream> getDisplayMedia(",
        "[CreatesPromise, ImplementedIn=Rust, Experimental] Promise<MediaStream> getDisplayMedia(")
replace(libweb / "HTML/Navigator.idl",
        "[SecureContext, SameObject] readonly attribute CredentialsContainer credentials;",
        "[SecureContext, SameObject, Experimental] readonly attribute CredentialsContainer credentials;")
replace(libweb / "WebAuthentication/PublicKeyCredential.idl",
        "[SecureContext, Exposed=Window, ImplementedIn=Rust]\ninterface PublicKeyCredential :",
        "[SecureContext, Exposed=Window, ImplementedIn=Rust, Experimental]\ninterface PublicKeyCredential :")
# Сам процесс захвата экрана не собирается и в APK не попадает.
replace(build_native, "| grep -v '[()]' | tr -d ' ')", "| grep -v '[()]' | grep -v ScreenCaptureServer | tr -d ' ')")

# Сторонние куки: не отдавать и не сохранять. partition_key непустой ровно тогда, когда контекст сторонний.
replace(cookie_jar, "    auto cookie_list = get_matching_cookies(url, source, partition_key_for(url, context), same_site_context);\n",
        """    auto partition_key = partition_key_for(url, context);
    if (!partition_key.is_empty() && getenv("LADYBIRD_BLOCK_THIRD_PARTY_COOKIES"))
        return {};
    auto cookie_list = get_matching_cookies(url, source, partition_key, same_site_context);
""")
replace(cookie_jar, "    // 1. A user agent MAY ignore a received cookie in its entirety. See Section 5.3.\n",
        """    // 1. A user agent MAY ignore a received cookie in its entirety. See Section 5.3.
    if (getenv("LADYBIRD_BLOCK_THIRD_PARTY_COOKIES") && !partition_key_for(url, context).is_empty())
        return {};
""")
cookie_jar.write_text("#include <stdlib.h>\n" + cookie_jar.read_text())

# Случайный User-Agent: для каждого сайта свой из списка, после перезапуска другой. Только вместо мобильного,
# чтобы не мешать режиму ПК. Значением переменной служит зерно этого запуска.
http_cpp = ENGINE / "Libraries/LibFetch/Fetch/Infrastructure/HTTP.cpp"
replace(http_cpp, "#include <LibFetch/Fetch/Infrastructure/HTTP/Requests.h>\n",
        "#include <LibFetch/Fetch/Infrastructure/HTTP/Requests.h>\n#include <LibURL/Site.h>\n#include <stdlib.h>\n")
replace(http_cpp, """    return loader_config.user_agent_for(top_level_origin, origin);
""", """    auto user_agent = loader_config.user_agent_for(top_level_origin, origin);
    auto const* seed = getenv("LADYBIRD_RANDOM_USER_AGENT");
    if (!seed || !user_agent.bytes_as_string_view().contains("Mobile"sv))
        return user_agent;

#define ANDROID_WEBKIT "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) "
    static constexpr StringView templates[] {
        ANDROID_WEBKIT "Chrome/159.0.0.0 Mobile Safari/537.36"sv,
        ANDROID_WEBKIT "Chrome/158.0.0.0 Mobile Safari/537.36"sv,
        ANDROID_WEBKIT "Chrome/157.0.0.0 Mobile Safari/537.36"sv,
        ANDROID_WEBKIT "Chrome/159.0.0.0 Mobile Safari/537.36 EdgA/159.0.0.0"sv,
        ANDROID_WEBKIT "SamsungBrowser/28.0 Chrome/151.0.0.0 Mobile Safari/537.36"sv,
    };
#undef ANDROID_WEBKIT

    u64 hash = strtoull(seed, nullptr, 10);
    if (auto site = URL::Site::serialize_for_partitioning(top_level_origin); site.has_value()) {
        auto name = site->to_utf8();
        for (auto byte : name.bytes())
            hash = (hash ^ byte) * 0x100000001b3ULL;
    }
    auto chosen = templates[(hash >> 32) % (sizeof(templates) / sizeof(templates[0]))];
    return MUST(String::from_utf8(chosen));
""")
