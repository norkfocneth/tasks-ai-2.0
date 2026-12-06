package dev.taskai;

import androidx.annotation.Keep;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import kotlin.jvm.functions.Function1;

/**
 * Explicit Java Function1 implementation for Sherpa-ONNX OfflineTts JNI callbacks.
 *
 * <p>libsherpa-onnx-jni.so looks up {@code invoke([F)Ljava/lang/Integer;} via JNI GetMethodID.
 * Declaring only {@link #invoke(float[])} in Java preserves the exact boxed {@code Integer} return
 * descriptor while javac synthesizes the erased {@code Object invoke(Object)} bridge for Kotlin
 * {@link Function1} callers, preventing R8 from stripping the boxed specialization in release builds.
 */
@Keep
public final class SherpaTtsSliceCallback implements Function1<float[], Integer> {
    @Keep
    public interface SliceForwarder {
        boolean send(float[] samplesCopy);
    }

    private final AtomicLong playbackToken;
    private final long myToken;
    private final AtomicBoolean synthActive;
    private final SliceForwarder sliceForwarder;
    private final AtomicBoolean streamedAny = new AtomicBoolean(false);

    public SherpaTtsSliceCallback(
        AtomicLong playbackToken,
        long myToken,
        AtomicBoolean synthActive,
        SliceForwarder sliceForwarder
    ) {
        this.playbackToken = playbackToken;
        this.myToken = myToken;
        this.synthActive = synthActive;
        this.sliceForwarder = sliceForwarder;
    }

    private boolean isAborted() {
        return playbackToken.get() != myToken || !synthActive.get();
    }

    @Override
    @Keep
    public Integer invoke(float[] slice) {
        if (isAborted()) {
            return 0;
        }
        if (slice != null && slice.length > 0) {
            streamedAny.set(true);
            float[] copy = Arrays.copyOf(slice, slice.length);
            try {
                if (!sliceForwarder.send(copy) || isAborted()) {
                    return 0;
                }
            } catch (Throwable ignored) {
                return 0;
            }
        }
        return isAborted() ? 0 : 1;
    }

    public boolean hasStreamed() {
        return streamedAny.get();
    }
}
