package ai.antigem.data.audio.tinyasr

/**
 * Safe JNI wrapper around `libtinyasr_jni.so` (compiled from `native/tinyasr_jni/tinyasr_jni.c`
 * + `github.com/dkaraush/tinyasr`, Apache 2.0).
 *
 * When the native library is absent (e.g. `armeabi-v7a` build or local build without NDK),
 * [isLoaded] stays `false` and callers fall back gracefully to Android's built-in recognizer.
 */
object TinyAsrNative {
    val isLoaded: Boolean
    val loadError: String?

    init {
        var ok = false
        var err: String? = null
        try {
            System.loadLibrary("tinyasr_jni")
            ok = true
        } catch (t: UnsatisfiedLinkError) {
            err = t.message ?: "libtinyasr_jni.so not packaged in this build"
        } catch (t: Throwable) {
            err = t.message ?: t.javaClass.simpleName
        }
        isLoaded = ok
        loadError = err
    }

    fun safeVersion(): Int = if (!isLoaded) 0 else runCatching { nativeVersion() }.getOrDefault(0)

    @JvmStatic external fun nativeVersion(): Int
    @JvmStatic external fun nativeLoadFile(asrPath: String, vadPath: String, threads: Int): Long
    @JvmStatic external fun nativeFreeModels(modelsHandle: Long)
    @JvmStatic external fun nativeSessionNew(modelsHandle: Long, lang: String, beam: Int, lowCpu: Boolean): Long
    @JvmStatic external fun nativeSessionPush(sessionHandle: Long, pcm: FloatArray, length: Int): String
    @JvmStatic external fun nativeSessionFinish(sessionHandle: Long): String
    @JvmStatic external fun nativeSessionFree(sessionHandle: Long)
}
