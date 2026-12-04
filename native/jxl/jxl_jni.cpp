// Decodes a JPEG XL image (first frame) into sRGB RGBA bytes, straight into an Android Bitmap.
// Built into app/src/main/jniLibs/*/libjxldec.so by build.py; decoder-only libjxl, no encoder.
#include <algorithm>
#include <climits>
#include <atomic>
#include <cstddef>
#include <cstdlib>
#include <limits>
#include <jxl/memory_manager.h>
#include <cstdint>
#include <cstdio>
#include <mutex>
#include <utility>

#include <jxl/cms.h>
#include <jxl/decode_cxx.h>
#include <jxl/thread_parallel_runner_cxx.h>

namespace {

// Decoder allocations are independent of the Java bitmap; both budgets are enforced.
struct AllocationBudget {
    struct alignas(std::max_align_t) Header { size_t bytes; };
    std::atomic<size_t> used{0};
    size_t limit;
    explicit AllocationBudget(size_t cap) : limit(cap) {}
    static void* allocate(void* opaque, size_t bytes) {
        auto* budget = static_cast<AllocationBudget*>(opaque);
        if (bytes > std::numeric_limits<size_t>::max() - sizeof(Header)) return nullptr;
        const size_t charged = bytes + sizeof(Header);
        if (charged > budget->limit) return nullptr;
        size_t before = budget->used.load();
        do {
            if (before > budget->limit - charged) return nullptr;
        } while (!budget->used.compare_exchange_weak(before, before + charged));
        auto* allocation = static_cast<Header*>(std::malloc(sizeof(Header) + bytes));
        if (!allocation) { budget->used.fetch_sub(charged); return nullptr; }
        allocation->bytes = charged;
        return allocation + 1;
    }
    static void release(void* opaque, void* pointer) {
        if (!pointer) return;
        auto* allocation = static_cast<Header*>(pointer) - 1;
        static_cast<AllocationBudget*>(opaque)->used.fetch_sub(allocation->bytes);
        std::free(allocation);
    }
    JxlMemoryManager manager() { return JxlMemoryManager{this, allocate, release}; }
};

// Returns a width*height*4 buffer to decode into, or null to abort.
typedef uint8_t* (*AllocPixels)(void* ctx, uint32_t width, uint32_t height);

bool hasValidDimensions(const JxlBasicInfo& info) {
	return info.xsize > 0 && info.ysize > 0 && info.xsize <= INT32_MAX && info.ysize <= INT32_MAX;
}

bool decodeJxlBounds(const uint8_t* bytes, size_t size, uint32_t* width, uint32_t* height) {
	AllocationBudget budget(8 * 1024 * 1024);
	auto memory = budget.manager();
	auto dec = JxlDecoderMake(&memory);
	if (!dec) return false;
	if (JxlDecoderSubscribeEvents(dec.get(), JXL_DEC_BASIC_INFO) != JXL_DEC_SUCCESS) return false;
	if (JxlDecoderSetInput(dec.get(), bytes, size) != JXL_DEC_SUCCESS) return false;
	JxlDecoderCloseInput(dec.get());
	JxlBasicInfo info = {};
	for (;;) {
		switch (JxlDecoderProcessInput(dec.get())) {
			case JXL_DEC_BASIC_INFO:
				if (JxlDecoderGetBasicInfo(dec.get(), &info) != JXL_DEC_SUCCESS || !hasValidDimensions(info)) return false;
				*width = info.xsize;
				*height = info.ysize;
				return true;
			default:
				return false;
		}
	}
}

// On success the buffer from `alloc` holds premultiplied RGBA; `opaque` tells if alpha is all 255.
bool decodeJxl(const uint8_t* bytes, size_t size, AllocPixels alloc, void* ctx, bool* opaque,
               size_t pixelBudget, size_t nativeBudget, bool (*cancelled)(void*) = nullptr) {
    AllocationBudget budget(nativeBudget);
    auto memory = budget.manager();
    auto dec = JxlDecoderMake(&memory);
    auto runner = JxlThreadParallelRunnerMake(&memory, 2);
    if (!dec || !runner) return false;
    if (JxlDecoderSetParallelRunner(dec.get(), JxlThreadParallelRunner, runner.get()) != JXL_DEC_SUCCESS) return false;
	if (JxlDecoderSubscribeEvents(dec.get(), JXL_DEC_BASIC_INFO | JXL_DEC_COLOR_ENCODING | JXL_DEC_FULL_IMAGE) != JXL_DEC_SUCCESS) return false;
	// Lets images with their own colour profile be converted to sRGB too
	JxlDecoderSetCms(dec.get(), *JxlGetDefaultCms());
	if (JxlDecoderSetInput(dec.get(), bytes, size) != JXL_DEC_SUCCESS) return false;
	JxlDecoderCloseInput(dec.get());

	const JxlPixelFormat format = {4, JXL_TYPE_UINT8, JXL_NATIVE_ENDIAN, 0};
	JxlBasicInfo info = {};
	uint8_t* pixels = nullptr;
	size_t length = 0;
	for (;;) {
        if (cancelled && cancelled(ctx)) return false;
		switch (JxlDecoderProcessInput(dec.get())) {
			case JXL_DEC_BASIC_INFO:
				if (JxlDecoderGetBasicInfo(dec.get(), &info) != JXL_DEC_SUCCESS || !hasValidDimensions(info)) return false;
                if (static_cast<uint64_t>(info.xsize) * info.ysize > pixelBudget / 4) return false;
                break;
			case JXL_DEC_COLOR_ENCODING: {
				// Best effort: on failure the pixels stay in the image's own colour space
				JxlColorEncoding srgb = {};
				srgb.color_space = info.num_color_channels == 1 ? JXL_COLOR_SPACE_GRAY : JXL_COLOR_SPACE_RGB;
				srgb.white_point = JXL_WHITE_POINT_D65;
				srgb.primaries = JXL_PRIMARIES_SRGB;
				srgb.transfer_function = JXL_TRANSFER_FUNCTION_SRGB;
				srgb.rendering_intent = JXL_RENDERING_INTENT_RELATIVE;
				if (JxlDecoderSetOutputColorProfile(dec.get(), &srgb, nullptr, 0) != JXL_DEC_SUCCESS) return false;
				break;
			}
			case JXL_DEC_NEED_IMAGE_OUT_BUFFER:
				if (JxlDecoderImageOutBufferSize(dec.get(), &format, &length) != JXL_DEC_SUCCESS) return false;
				if (static_cast<uint64_t>(info.xsize) * info.ysize * 4 != length || length > pixelBudget) return false;
				pixels = alloc(ctx, info.xsize, info.ysize);
				if (!pixels) return false;
				if (JxlDecoderSetImageOutBuffer(dec.get(), &format, pixels, length) != JXL_DEC_SUCCESS) return false;
				break;
			case JXL_DEC_FULL_IMAGE:
				*opaque = info.alpha_bits == 0;
				if (info.alpha_bits != 0 && !info.alpha_premultiplied) {
					// Android bitmaps store premultiplied colour
					for (uint8_t* p = pixels; p != pixels + length; p += 4) {
                        if (((p - pixels) % 16384) == 0 && cancelled && cancelled(ctx)) return false;
						const uint32_t a = p[3];
						if (a == 255) continue;
						p[0] = static_cast<uint8_t>((p[0] * a + 127) / 255);
						p[1] = static_cast<uint8_t>((p[1] * a + 127) / 255);
						p[2] = static_cast<uint8_t>((p[2] * a + 127) / 255);
					}
				}
				return true;
			default: // error, truncated file, or finished without an image
				return false;
		}
	}
}

} // namespace

#ifdef __ANDROID__

#include <android/bitmap.h>
#include <jni.h>

namespace {

struct JniBitmapCache {
	jclass bitmapClass = nullptr;
	jmethodID createBitmap = nullptr;
	jmethodID setHasAlpha = nullptr;
    jmethodID recycle = nullptr;
	jobject argb8888 = nullptr;
};

const JniBitmapCache* getBitmapCache(JNIEnv* env) {
	static std::mutex cacheMutex;
	static JniBitmapCache cache;
	static bool initialized = false;
	std::lock_guard<std::mutex> lock(cacheMutex);
	if (!initialized) {
		jclass localBitmapClass = env->FindClass("android/graphics/Bitmap");
		jclass localConfigClass = env->FindClass("android/graphics/Bitmap$Config");
		if (localBitmapClass && localConfigClass) {
			jfieldID argbField = env->GetStaticFieldID(localConfigClass, "ARGB_8888", "Landroid/graphics/Bitmap$Config;");
			jobject localArgb = argbField ? env->GetStaticObjectField(localConfigClass, argbField) : nullptr;
			cache.createBitmap = env->GetStaticMethodID(
				localBitmapClass, "createBitmap", "(IILandroid/graphics/Bitmap$Config;)Landroid/graphics/Bitmap;");
			cache.setHasAlpha = env->GetMethodID(localBitmapClass, "setHasAlpha", "(Z)V");
            cache.recycle = env->GetMethodID(localBitmapClass, "recycle", "()V");
			if (cache.createBitmap && cache.setHasAlpha && cache.recycle && localArgb) {
				cache.bitmapClass = static_cast<jclass>(env->NewGlobalRef(localBitmapClass));
				cache.argb8888 = env->NewGlobalRef(localArgb);
				initialized = (cache.bitmapClass != nullptr && cache.argb8888 != nullptr);
			}
			if (localArgb) env->DeleteLocalRef(localArgb);
		}
		if (localBitmapClass) env->DeleteLocalRef(localBitmapClass);
		if (localConfigClass) env->DeleteLocalRef(localConfigClass);
	}
	return initialized ? &cache : nullptr;
}

struct BitmapTarget {
	JNIEnv* env;
	jobject bitmap;
	bool locked;
    jobject thread;
    jmethodID isInterrupted;
};

bool bitmapCancelled(void* ctx) {
    auto* target = static_cast<BitmapTarget*>(ctx);
    return target->env->ExceptionCheck() ||
        (target->thread && target->env->CallBooleanMethod(target->thread, target->isInterrupted));
}

uint8_t* allocBitmap(void* ctx, uint32_t width, uint32_t height) {
	auto* target = static_cast<BitmapTarget*>(ctx);
	JNIEnv* env = target->env;
	const JniBitmapCache* cache = getBitmapCache(env);
	if (!cache) return nullptr;
	// Throws for absurd sizes or when out of memory: the exception stays pending for the caller
	target->bitmap = env->CallStaticObjectMethod(
		cache->bitmapClass, cache->createBitmap,
		static_cast<jint>(width), static_cast<jint>(height), cache->argb8888);
	if (env->ExceptionCheck() || !target->bitmap) return nullptr;
	AndroidBitmapInfo info;
	void* pixels = nullptr;
	if (AndroidBitmap_getInfo(env, target->bitmap, &info) != ANDROID_BITMAP_RESULT_SUCCESS || info.stride != static_cast<uint64_t>(width) * 4) return nullptr;
	if (AndroidBitmap_lockPixels(env, target->bitmap, &pixels) != ANDROID_BITMAP_RESULT_SUCCESS) return nullptr;
	target->locked = true;
	return static_cast<uint8_t*>(pixels);
}

} // namespace

extern "C" JNIEXPORT jobject JNICALL
Java_org_koitharu_kotatsu_core_image_JxlDecoder_decode(JNIEnv* env, jobject, jbyteArray data, jlong bitmapBudget, jlong nativeBudget) {
    if (bitmapBudget <= 0 || nativeBudget <= 0 || bitmapBudget > 32LL * 1024 * 1024 || nativeBudget > 48LL * 1024 * 1024) return nullptr;
	if (env->GetArrayLength(data) > 16 * 1024 * 1024) return nullptr;
	jbyte* bytes = env->GetByteArrayElements(data, nullptr);
	if (!bytes) return nullptr;
	jclass threadClass = env->FindClass("java/lang/Thread");
    if (!threadClass) { env->ReleaseByteArrayElements(data, bytes, JNI_ABORT); return nullptr; }
    jmethodID currentThread = env->GetStaticMethodID(threadClass, "currentThread", "()Ljava/lang/Thread;");
    jmethodID isInterrupted = env->GetMethodID(threadClass, "isInterrupted", "()Z");
    jobject thread = (currentThread && isInterrupted) ? env->CallStaticObjectMethod(threadClass, currentThread) : nullptr;
    env->DeleteLocalRef(threadClass);
    if (!thread || env->ExceptionCheck()) { env->ReleaseByteArrayElements(data, bytes, JNI_ABORT); return nullptr; }
    BitmapTarget target = {env, nullptr, false, thread, isInterrupted};
	bool opaque = false;
	const bool ok = decodeJxl(reinterpret_cast<const uint8_t*>(bytes), static_cast<size_t>(env->GetArrayLength(data)), allocBitmap, &target, &opaque, static_cast<size_t>(bitmapBudget), static_cast<size_t>(nativeBudget), bitmapCancelled);
	if (target.locked) AndroidBitmap_unlockPixels(env, target.bitmap);
    env->DeleteLocalRef(thread);
	env->ReleaseByteArrayElements(data, bytes, JNI_ABORT);
	if (!ok) {
        if (target.bitmap && !env->ExceptionCheck()) {
            if (const JniBitmapCache* cache = getBitmapCache(env)) env->CallVoidMethod(target.bitmap, cache->recycle);
        }
        return nullptr;
    }
    if (opaque) {
		if (const JniBitmapCache* cache = getBitmapCache(env)) {
			env->CallVoidMethod(target.bitmap, cache->setHasAlpha, JNI_FALSE);
		}
	}
	return target.bitmap;
}

extern "C" JNIEXPORT jintArray JNICALL
Java_org_koitharu_kotatsu_core_image_JxlDecoder_decodeBounds(JNIEnv* env, jobject, jbyteArray data) {
	if (env->GetArrayLength(data) > 16 * 1024 * 1024) return nullptr;
	jbyte* bytes = env->GetByteArrayElements(data, nullptr);
	if (!bytes) return nullptr;
	uint32_t width = 0, height = 0;
	const bool ok = decodeJxlBounds(reinterpret_cast<const uint8_t*>(bytes), static_cast<size_t>(env->GetArrayLength(data)), &width, &height);
	env->ReleaseByteArrayElements(data, bytes, JNI_ABORT);
	if (!ok) return nullptr;
	jintArray out = env->NewIntArray(2);
	if (!out) return nullptr;
	const jint dims[2] = {static_cast<jint>(width), static_cast<jint>(height)};
	env->SetIntArrayRegion(out, 0, 2, dims);
	return out;
}

#else // self-check on the computer: jxl_check in.jxl out.ppm

#include <fstream>
#include <iterator>
#include <vector>

namespace {

struct HostTarget {
	std::vector<uint8_t> pixels;
	uint32_t width, height;
};

uint8_t* allocHost(void* ctx, uint32_t width, uint32_t height) {
	auto* target = static_cast<HostTarget*>(ctx);
	target->width = width;
	target->height = height;
	target->pixels.resize(static_cast<size_t>(width) * height * 4);
	return target->pixels.data();
}

} // namespace

int main(int argc, char** argv) {
	if (argc < 3) return 2;
	std::ifstream in(argv[1], std::ios::binary);
	std::vector<uint8_t> bytes((std::istreambuf_iterator<char>(in)), std::istreambuf_iterator<char>());
	uint32_t expectedWidth = 0, expectedHeight = 0;
    if (!decodeJxlBounds(bytes.data(), bytes.size(), &expectedWidth, &expectedHeight)) return 1;
    HostTarget target = {};
    bool opaque = false;
	if (!decodeJxl(bytes.data(), bytes.size(), allocHost, &target, &opaque, argc > 3 ? std::strtoull(argv[3], nullptr, 10) : 32 * 1024 * 1024, argc > 4 ? std::strtoull(argv[4], nullptr, 10) : 48 * 1024 * 1024)) {
		std::printf("decode failed\n");
		return 1;
	}
	if (expectedWidth != target.width || expectedHeight != target.height) return 3;
    std::printf("%ux%u opaque=%d\n", target.width, target.height, opaque);
	std::ofstream out(argv[2], std::ios::binary);
	if (std::string(argv[2]).find(".rgba") != std::string::npos) {
        out.write(reinterpret_cast<const char*>(target.pixels.data()), target.pixels.size());
        return 0;
    }
    out << "P6\n" << target.width << " " << target.height << "\n255\n";
	for (size_t i = 0; i < target.pixels.size(); i += 4) out.write(reinterpret_cast<const char*>(&target.pixels[i]), 3);
	return 0;
}

#endif
