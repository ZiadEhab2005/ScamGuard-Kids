package org.scamguard.kids;

import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.util.Log;
import org.tensorflow.lite.Interpreter;
import java.io.Closeable;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.MappedByteBuffer;
import java.nio.channels.FileChannel;
import java.util.Arrays;

/** Local-only image classifier. It receives a temporary scaled screen frame, never a saved file. */
final class NudityImageClassifier implements Closeable {
    private static final String MODEL_ASSET = "model/nsfw/nsfw.tflite";
    private static final int INPUT_SIZE = 224;
    private static final int CLASS_COUNT = 5;
    private static final float RISK_THRESHOLD = 0.70f;

    private final Interpreter interpreter;
    private final ByteBuffer input = ByteBuffer.allocateDirect(INPUT_SIZE * INPUT_SIZE * 3 * 4)
            .order(ByteOrder.nativeOrder());
    private final float[][] output = new float[1][CLASS_COUNT];

    NudityImageClassifier(Context context) throws IOException {
        interpreter = new Interpreter(loadModel(context), new Interpreter.Options().setNumThreads(2));
        if (!Arrays.equals(interpreter.getInputTensor(0).shape(), new int[]{1, INPUT_SIZE, INPUT_SIZE, 3})
                || !Arrays.equals(interpreter.getOutputTensor(0).shape(), new int[]{1, CLASS_COUNT})) {
            interpreter.close();
            throw new IOException("The bundled image model has an unexpected tensor shape");
        }
        Log.i("ScamGuard", "On-device image safety model ready");
    }

    /** Samples three overlapping square crops so smaller chat images are not lost in the full screen. */
    boolean containsPotentialNudity(Bitmap screen) {
        int tileSize = Math.min(screen.getWidth(), screen.getHeight());
        if (tileSize < 32) return false;
        int maxTop = screen.getHeight() - tileSize;
        int[] topOffsets = {0, maxTop / 2, maxTop};
        float highestRisk = 0f;
        for (int top : topOffsets) {
            Bitmap crop = Bitmap.createBitmap(screen, 0, top, screen.getWidth(), tileSize);
            Bitmap resized = Bitmap.createScaledBitmap(crop, INPUT_SIZE, INPUT_SIZE, true);
            if (resized != crop) crop.recycle();
            try {
                fillInput(resized);
                interpreter.run(input, output);
                float explicitScore = output[0][1] + output[0][3] + output[0][4];
                highestRisk = Math.max(highestRisk, explicitScore);
            } finally {
                resized.recycle();
            }
        }
        return highestRisk >= RISK_THRESHOLD;
    }

    private void fillInput(Bitmap image) {
        int[] pixels = new int[INPUT_SIZE * INPUT_SIZE];
        image.getPixels(pixels, 0, INPUT_SIZE, 0, 0, INPUT_SIZE, INPUT_SIZE);
        input.clear();
        for (int pixel : pixels) {
            input.putFloat(Color.red(pixel) / 255f);
            input.putFloat(Color.green(pixel) / 255f);
            input.putFloat(Color.blue(pixel) / 255f);
        }
        input.rewind();
    }

    private static MappedByteBuffer loadModel(Context context) throws IOException {
        try (AssetFileDescriptor descriptor = context.getAssets().openFd(MODEL_ASSET);
             FileInputStream stream = new FileInputStream(descriptor.getFileDescriptor())) {
            return stream.getChannel().map(
                    FileChannel.MapMode.READ_ONLY,
                    descriptor.getStartOffset(),
                    descriptor.getLength());
        }
    }

    @Override public void close() {
        interpreter.close();
    }
}
