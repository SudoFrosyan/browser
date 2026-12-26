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
        """\
    if (permission == "export-cookies"sv) {
        export_cookies(origin);
        return;
    }
    if (permission == "import-cookies"sv) {
        import_cookies(origin);
        return;
    }
    if (permission == "clear-cookies-except"sv) {
        clear_cookies_except(origin);
        return;
    }
    auto url = URL::Parser::basic_parse(origin);
    if (url.has_value() && permission == "clear-site-data"sv) {
        clear_data_of_site(*url);
        return;
    }
    auto name = Web::Permissions::permission_name_from_string(permission);""")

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

replace(format_cpp, "    __android_log_write(ANDROID_LOG_DEBUG, s_log_tag_name, string.characters_without_null_termination());\n",
        "    __android_log_write(ANDROID_LOG_DEBUG, s_log_tag_name, string.characters_without_null_termination());\n"
        "    [[maybe_unused]] auto rc = ::write(STDERR_FILENO, string.characters_without_null_termination(), string.length() - 1);\n")

replace(format_cpp, "#    include <android/log.h>\n#    include <stdlib.h>\n",
        "#    include <android/log.h>\n#    include <stdlib.h>\n#    include <unistd.h>\n")

replace(hub, """        arguments.append("--force-cpu-painting"sv);
""", """        arguments.append("--force-cpu-painting"sv);
    if (getenv("LADYBIRD_DEVTOOLS"))
        arguments.append("--devtools"sv);
""")

cookie_jar = ENGINE / "Libraries/LibWebView/CookieJar.cpp"
replace(cookie_jar, "DATABASE_SYNCHRONIZATION_TIMER = AK::Duration::from_seconds(30);",
        "DATABASE_SYNCHRONIZATION_TIMER = AK::Duration::from_seconds(5);")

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

build_native = ANDROID / "build-native.sh"
replace(build_native, """        -DCMAKE_BUILD_TYPE=RelWithDebInfo "-DCMAKE_MAP_IMPORTED_CONFIG_RELWITHDEBINFO=RelWithDebInfo;Release;None;NOCONFIG;" \\
""", """        -DCMAKE_BUILD_TYPE=Release -DLADYBIRD_ENABLE_LTO=ON \\
""")
replace(build_native, """        -DCMAKE_CXX_FLAGS=-std=c++23
""", """        "-DCMAKE_CXX_FLAGS=-std=c++23${LADYBIRD_ANDROID_PGO:+ -fprofile-use=$LADYBIRD_ANDROID_PGO -Wno-profile-instr-unprofiled -Wno-profile-instr-out-of-date -Wno-backend-plugin}"
""")

libweb = ENGINE / "Libraries/LibWeb"
rust_web = libweb / "Bindings/Rust/src"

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

offscreen = rust_web / "html/offscreen_canvas.rs"
offscreen.write_text(offscreen.read_text() + """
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

replace(libweb / "MediaCapture/MediaDevices.idl",
        "[CreatesPromise, ImplementedIn=Rust] Promise<MediaStream> getDisplayMedia(",
        "[CreatesPromise, ImplementedIn=Rust, Experimental] Promise<MediaStream> getDisplayMedia(")
replace(libweb / "HTML/Navigator.idl",
        "[SecureContext, SameObject] readonly attribute CredentialsContainer credentials;",
        "[SecureContext, SameObject, Experimental] readonly attribute CredentialsContainer credentials;")
replace(libweb / "WebAuthentication/PublicKeyCredential.idl",
        "[SecureContext, Exposed=Window, ImplementedIn=Rust]\ninterface PublicKeyCredential :",
        "[SecureContext, Exposed=Window, ImplementedIn=Rust, Experimental]\ninterface PublicKeyCredential :")
replace(build_native, "| grep -v '[()]' | tr -d ' ')", "| grep -v '[()]' | grep -v ScreenCaptureServer | tr -d ' ')")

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

document_cpp = ENGINE / "Libraries/LibWeb/DOM/Document.cpp"
replace(document_cpp, "void Document::update_rendering_for_readiness()\n{\n", r"""static i32 viewport_layout_width(Document& document)
{
    auto const& scheme = document.url().scheme();
    if (scheme != "http"sv && scheme != "https"sv && scheme != "file"sv)
        return 0;
    if (document.content_type() != u"text/html"sv && document.content_type() != u"application/xhtml+xml"sv)
        return 0;

    i32 layout_width = 980;
    document.for_each_in_subtree_of_type<HTML::HTMLMetaElement>([&](HTML::HTMLMetaElement& element) {
        auto name = element.name();
        if (!name.has_value())
            return TraversalDecision::Continue;
        if (name->equals_ignoring_ascii_case(u"handheldfriendly"sv) || name->equals_ignoring_ascii_case(u"mobileoptimized"sv)) {
            layout_width = 0;
            return TraversalDecision::Continue;
        }
        auto content = element.attribute(HTML::AttributeNames::content);
        if (!name->equals_ignoring_ascii_case(u"viewport"sv) || !content.has_value())
            return TraversalDecision::Continue;

        auto text = content->to_utf8();
        Optional<i32> width;
        bool has_initial_scale = false;
        auto is_separator = [](char byte) { return byte == ',' || byte == ';'; };
        for (auto part : text.bytes_as_string_view().split_view_if(is_separator)) {
            auto equals = part.find('=');
            if (!equals.has_value())
                continue;
            auto key = part.substring_view(0, *equals).trim_whitespace();
            auto value = part.substring_view(*equals + 1).trim_whitespace();
            if (key.equals_ignoring_ascii_case("initial-scale"sv))
                has_initial_scale = true;
            if (!key.equals_ignoring_ascii_case("width"sv))
                continue;
            i32 number = 0;
            for (auto byte : value) {
                if (byte < '0' || byte > '9' || number > 4000)
                    break;
                number = number * 10 + (byte - '0');
            }
            width = number == 0 ? 0 : clamp(number, 200, 4000);
        }
        if (width.has_value())
            layout_width = *width;
        else if (has_initial_scale)
            layout_width = 0;
        return TraversalDecision::Continue;
    });
    return layout_width;
}

static void report_viewport_layout_width(Document& document)
{
    if (document.readiness() == HTML::DocumentReadyState::Loading)
        return;
    auto navigable = document.navigable();
    if (!navigable || !navigable->is_top_level_traversable() || !document.is_active())
        return;
    document.page().client().page_did_change_viewport_layout_width(viewport_layout_width(document));
}

void Document::update_rendering_for_readiness()
{
    report_viewport_layout_width(*this);

""")
replace(document_cpp, """            if (!navigable || !navigable->is_top_level_traversable() || !document->is_active())
                return;
            if (auto title""", """            if (!navigable || !navigable->is_top_level_traversable() || !document->is_active())
                return;
            report_viewport_layout_width(document);
            if (auto title""")

replace(ENGINE / "Libraries/LibWeb/Page/Page.h", "    virtual void page_did_change_theme_color(Gfx::Color) { }\n",
        "    virtual void page_did_change_theme_color(Gfx::Color) { }\n    virtual void page_did_change_viewport_layout_width(i32) { }\n")
replace(ENGINE / "Services/WebContent/PageClient.h", "    virtual void page_did_change_theme_color(Gfx::Color color) override;\n",
        "    virtual void page_did_change_theme_color(Gfx::Color color) override;\n    virtual void page_did_change_viewport_layout_width(i32 width) override;\n")
replace(ENGINE / "Services/WebContent/PageClient.cpp", "void PageClient::page_did_change_theme_color(Gfx::Color color)\n",
        """void PageClient::page_did_change_viewport_layout_width(i32 width)
{
    client().async_did_change_viewport_layout_width(m_id, width);
}

void PageClient::page_did_change_theme_color(Gfx::Color color)
""")
replace(ENGINE / "Services/WebContent/WebContentClient.ipc", "    did_change_theme_color(Web::PageId page_id, Gfx::Color color) =|\n",
        "    did_change_theme_color(Web::PageId page_id, Gfx::Color color) =|\n    did_change_viewport_layout_width(Web::PageId page_id, i32 width) =|\n")
replace(ENGINE / "Libraries/LibWebView/WebContentPage.h", "    virtual void did_change_theme_color(Gfx::Color color) override;\n",
        "    virtual void did_change_theme_color(Gfx::Color color) override;\n    virtual void did_change_viewport_layout_width(i32 width) override;\n")
replace(ENGINE / "Libraries/LibWebView/WebContentPage.cpp", "void WebContentPage::did_change_theme_color(Gfx::Color color)\n",
        """void WebContentPage::did_change_viewport_layout_width(i32 width)
{
    if (displays_tab())
        view().did_change_viewport_layout_width({}, width);
}

void WebContentPage::did_change_theme_color(Gfx::Color color)
""")

view_h = ENGINE / "Libraries/LibWebView/ViewImplementation.h"
replace(view_h, "    void did_change_background_color(Badge<WebContentPage>, Gfx::Color);\n",
        "    void did_change_background_color(Badge<WebContentPage>, Gfx::Color);\n    void did_change_viewport_layout_width(Badge<WebContentPage>, i32);\n")
replace(view_h, "    double m_zoom_level { 1.0 };\n", """    double m_zoom_level { 1.0 };
    i32 m_viewport_layout_width { 0 };
    double m_viewport_scale { 1.0 };
    bool update_viewport_scale();
""")

import sys

view_cpp = ENGINE / "Libraries/LibWebView/ViewImplementation.cpp"
text = view_cpp.read_text()
for old, new, count in [
    ("async_set_zoom_level(m_zoom_level);", "async_set_zoom_level(m_zoom_level * m_viewport_scale);", 3),
    ("/= zoom_level();", "/= zoom_level() * m_viewport_scale;", 4),
    ("void ViewImplementation::handle_resize()\n{\n", """bool ViewImplementation::update_viewport_scale()
{
    double scale = 1.0;
    double width = viewport_size().width().value() / m_device_pixel_ratio;
    if (m_viewport_layout_width > 0 && width > 0 && width < m_viewport_layout_width)
        scale = width / m_viewport_layout_width;
    if (scale == m_viewport_scale)
        return false;
    m_viewport_scale = scale;
    return true;
}

void ViewImplementation::did_change_viewport_layout_width(Badge<WebContentPage>, i32 width)
{
    m_viewport_layout_width = width;
    if (update_viewport_scale())
        update_zoom();
}

void ViewImplementation::handle_resize()
{
    if (update_viewport_scale())
        update_zoom();

""", 1),
]:
    if text.count(old) != count:
        sys.exit(f"{view_cpp}: ожидалось {count} вхождений {old!r}, найдено {text.count(old)}")
    text = text.replace(old, new)
view_cpp.write_text(text)

fonts = ENGINE / "Libraries/LibGfx/Rust/src/system_fonts/shared_font_provider.rs"
replace(fonts, "impl<Server: FontServer> SystemFontProvider for SharedFontProvider<Server> {\n",
        """\
fn is_hidden(name: &Utf16FlyString) -> bool {
    if std::env::var_os("LADYBIRD_HIDE_FONTS").is_none() {
        return false;
    }
    let name = String::from_utf16_lossy(&name.to_utf16()).to_ascii_lowercase();
    let standard_prefixes = ["roboto", "noto", "droid", "sans-serif", "serif"];
    let standard_names = [
        "monospace",
        "cursive",
        "casual",
        "fantasy",
        "system-ui",
        "arial",
        "helvetica",
        "times",
        "times new roman",
        "courier",
        "courier new",
        "verdana",
        "georgia",
        "tahoma",
        "dancing script",
        "coming soon",
        "cutive mono",
        "carrois gothic sc",
    ];
    !standard_prefixes.iter().any(|prefix| name.starts_with(prefix)) && !standard_names.contains(&name.as_str())
}

impl<Server: FontServer> SystemFontProvider for SharedFontProvider<Server> {
""")
replace(fonts, """            return Some(typeface);
        }
        if let Some(face) = self.catalog.match_style(family, style) {""", """            return Some(typeface);
        }
        if is_hidden(family) {
            return None;
        }
        if let Some(face) = self.catalog.match_style(family, style) {""")
replace(fonts, """        for face in self.catalog.faces_of_family(family) {
            if !matches!(state.typefaces.get(&face.face_id), Some(None)) {""", """        for face in self.catalog.faces_of_family(family) {
            if !is_hidden(family) && !matches!(state.typefaces.get(&face.face_id), Some(None)) {""")
replace(fonts, "self.state().resource_fonts.has_family(family) || self.catalog.faces_of_family(family).next().is_some()",
        "self.state().resource_fonts.has_family(family)\n            || (!is_hidden(family) && self.catalog.faces_of_family(family).next().is_some())")
replace(fonts, """    fn typeface_by_local_name(&self, name: &Utf16FlyString) -> Option<Arc<Typeface>> {
        let mut state""", """    fn typeface_by_local_name(&self, name: &Utf16FlyString) -> Option<Arc<Typeface>> {
        if is_hidden(name) {
            return None;
        }
        let mut state""")
replace(fonts, """    fn resolve_family(&self, family: &Utf16FlyString, weight: u16, slope: u8) -> Option<Utf16FlyString> {
        self.state()""", """    fn resolve_family(&self, family: &Utf16FlyString, weight: u16, slope: u8) -> Option<Utf16FlyString> {
        if is_hidden(family) {
            return None;
        }
        self.state()""")
