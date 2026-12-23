package org.scamguard.kids;

import android.content.Context;
import android.content.res.AssetManager;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Locale;

/** Installs pinned, bundled model assets into private app storage and checks their digests. */
final class AiModelAssets {
    private static final ModelAsset[] MODEL_ASSETS = {
            new ModelAsset("gliclass_edge_v3_s128_wfp16.tflite", 27_012_624L,
                    "b8b5b2f3aee38041d19d73c7a6a39381becd6ed5935eac50d98b6f45126ff7a4"),
            new ModelAsset("tok_embeddings_fp16.bin", 38_684_160L,
                    "b22f9bd2aedb1768089da8126dc6cd69572b61f21e39d6254119773b5e147a27"),
            new ModelAsset("tokenizer.json", 3_583_595L,
                    "7c1979be5ac04a6681dbfbb98a2b01b176883a298f2a7240c93048b244118a01")
    };

    private AiModelAssets() { }

    static void install(Context context) throws IOException {
        Context appContext = context.getApplicationContext();
        AssetManager assets = appContext.getAssets();
        for (ModelAsset modelAsset : MODEL_ASSETS) {
            installOne(assets, appContext.getFilesDir(), modelAsset);
        }
    }

    private static void installOne(AssetManager assets, File filesDir, ModelAsset asset) throws IOException {
        File target = new File(filesDir, asset.name);
        if (target.isFile() && target.length() == asset.bytes && asset.sha256.equals(sha256(target))) return;

        File temporary = new File(filesDir, asset.name + ".partial");
        if (temporary.exists() && !temporary.delete()) throw new IOException("Could not clear a partial model file");
        MessageDigest digest = newSha256();
        long copied = 0;
        try (InputStream input = assets.open("model/" + asset.name);
             FileOutputStream output = new FileOutputStream(temporary)) {
            byte[] buffer = new byte[64 * 1024];
            int count;
            while ((count = input.read(buffer)) != -1) {
                output.write(buffer, 0, count);
                digest.update(buffer, 0, count);
                copied += count;
            }
            output.flush();
            output.getFD().sync();
        } catch (IOException failure) {
            temporary.delete();
            throw failure;
        }

        if (copied != asset.bytes || !asset.sha256.equals(hex(digest.digest()))) {
            temporary.delete();
            throw new IOException("A bundled AI model file failed its integrity check");
        }
        if (target.exists() && !target.delete()) {
            temporary.delete();
            throw new IOException("Could not replace an old model file");
        }
        if (!temporary.renameTo(target)) {
            temporary.delete();
            throw new IOException("Could not install a model file in app storage");
        }
    }

    private static String sha256(File file) throws IOException {
        MessageDigest digest = newSha256();
        try (InputStream input = new java.io.FileInputStream(file)) {
            byte[] buffer = new byte[64 * 1024];
            int count;
            while ((count = input.read(buffer)) != -1) digest.update(buffer, 0, count);
        }
        return hex(digest.digest());
    }

    private static MessageDigest newSha256() throws IOException {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException impossible) { throw new IOException("SHA-256 is unavailable", impossible); }
    }

    private static String hex(byte[] bytes) {
        StringBuilder output = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) output.append(String.format(Locale.ROOT, "%02x", value & 0xff));
        return output.toString();
    }

    private static final class ModelAsset {
        final String name;
        final long bytes;
        final String sha256;

        ModelAsset(String name, long bytes, String sha256) {
            this.name = name;
            this.bytes = bytes;
            this.sha256 = sha256;
        }
    }
}
