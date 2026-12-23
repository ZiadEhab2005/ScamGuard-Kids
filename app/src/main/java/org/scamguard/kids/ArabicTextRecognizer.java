package org.scamguard.kids;

import android.content.Context;
import android.graphics.Bitmap;
import com.googlecode.tesseract.android.TessBaseAPI;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;

/** Offline Arabic OCR, kept separate from ML Kit's fast Latin checks. */
final class ArabicTextRecognizer implements AutoCloseable {
    private static final String ASSET = "tessdata/ara.traineddata";
    private final Context context;
    private TessBaseAPI engine;

    ArabicTextRecognizer(Context context) {
        this.context = context.getApplicationContext();
    }

    String recognize(Bitmap image) throws IOException {
        ensureInitialized();
        int stripHeight = Math.max(1, image.getHeight() * 2 / 3);
        int[] starts = {0, Math.max(0, image.getHeight() - stripHeight)};
        StringBuilder result = new StringBuilder();
        for (int top : starts) {
            Bitmap strip = Bitmap.createBitmap(image, 0, top, image.getWidth(), stripHeight);
            try {
                engine.setPageSegMode(TessBaseAPI.PageSegMode.PSM_SPARSE_TEXT);
                engine.setImage(strip);
                String recognized = engine.getUTF8Text();
                if (recognized != null && !recognized.trim().isEmpty()) result.append(recognized).append('\n');
            } finally {
                engine.clear();
                strip.recycle();
            }
        }
        return result.toString();
    }

    private void ensureInitialized() throws IOException {
        if (engine != null) return;
        File dataRoot = new File(context.getFilesDir(), "tesseract");
        File tessdata = new File(dataRoot, "tessdata");
        if (!tessdata.isDirectory() && !tessdata.mkdirs())
            throw new IOException("Could not prepare Arabic OCR data");
        File model = new File(tessdata, "ara.traineddata");
        if (!model.isFile() || model.length() > 5_000_000) copyModel(model);

        TessBaseAPI candidate = new TessBaseAPI();
        if (!candidate.init(dataRoot.getAbsolutePath(), "ara", TessBaseAPI.OEM_LSTM_ONLY)) {
            candidate.recycle();
            throw new IOException("Could not load the Arabic OCR model");
        }
        engine = candidate;
    }

    private void copyModel(File destination) throws IOException {
        File temporary = new File(destination.getParentFile(), "ara.traineddata.tmp");
        try {
            try (InputStream input = context.getAssets().open(ASSET);
                 FileOutputStream output = new FileOutputStream(temporary)) {
                byte[] buffer = new byte[16 * 1024];
                int count;
                while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
                output.getFD().sync();
            }
            if (!temporary.renameTo(destination)) {
                if (destination.exists() && !destination.delete())
                    throw new IOException("Could not replace the Arabic OCR model");
                if (!temporary.renameTo(destination))
                    throw new IOException("Could not install the Arabic OCR model");
            }
        } catch (IOException failure) {
            temporary.delete();
            throw failure;
        }
    }

    @Override public void close() {
        if (engine != null) {
            engine.recycle();
            engine = null;
        }
    }
}
