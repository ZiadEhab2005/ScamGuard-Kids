package org.scamguard.kids;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.PixelFormat;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.WindowManager;
import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;
import com.google.mlkit.vision.common.InputImage;
import com.google.mlkit.vision.text.TextRecognition;
import com.google.mlkit.vision.text.TextRecognizer;
import com.google.mlkit.vision.text.latin.TextRecognizerOptions;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.util.concurrent.atomic.AtomicBoolean;

/** Visible, user-started capture. Frames and ordinary OCR text stay in memory only. */
public final class ScreenWatchService extends Service {
    static final String ACTION_START = "org.scamguard.kids.START_CAPTURE";
    static final String ACTION_STOP = "org.scamguard.kids.STOP_CAPTURE";
    static final String ACTION_STOP_PC_VIEW = "org.scamguard.kids.STOP_PC_VIEW";
    static final String ACTION_REFRESH_NOTIFICATION = "org.scamguard.kids.REFRESH_NOTIFICATION";
    static final String EXTRA_RESULT_CODE = "capture_result_code";
    static final String EXTRA_RESULT_DATA = "capture_result_data";
    static final String EXTRA_SHARE_LIVE = "share_live_with_pc";
    private static final String CHANNEL = "scamguard_capture";
    private static final int FOREGROUND_ID = 4102;
    private static final long MIN_FRAME_INTERVAL_MS = 250;
    private static final long LIVE_FRAME_INTERVAL_MS = 40;
    private static final long ARABIC_FRAME_INTERVAL_MS = 1_200;
    private static final long IMAGE_SAFETY_INTERVAL_MS = 1_200;
    private static final int OCR_MAX_WIDTH = 960;
    private static final int ARABIC_MAX_WIDTH = 1080;
    private static final int IMAGE_SAFETY_MAX_WIDTH = 720;

    private HandlerThread workerThread;
    private Handler worker;
    private HandlerThread liveThread;
    private Handler liveHandler;
    private HandlerThread arabicWorkerThread;
    private Handler arabicWorker;
    private HandlerThread imageSafetyWorkerThread;
    private Handler imageSafetyWorker;
    private ArabicTextRecognizer arabicRecognizer;
    private NudityImageClassifier nudityImageClassifier;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final Runnable pcHeartbeat = new Runnable() {
        @Override public void run() {
            if (stopped) return;
            PcLiveView.sendHeartbeat(ScreenWatchService.this);
            mainHandler.postDelayed(this, 2_000);
        }
    };
    private DisplayManager displayManager;
    private DisplayManager.DisplayListener displayListener;
    private MediaProjection projection;
    private VirtualDisplay virtualDisplay;
    private VirtualDisplay liveDisplay;
    private ImageReader liveReader;
    private int liveSrcCount;
    private long liveSrcAt;
    private static final int LIVE_WIDTH = 600;
    private ImageReader imageReader;
    private TextRecognizer recognizer;
    private ScamWarningOverlay warningOverlay;
    private WordBlurOverlay wordBlur;
    private final FrameSignature signature = new FrameSignature();
    private boolean blurBadWords = true, strictWords;
    private long policyReadAt;
    private final AtomicBoolean processing = new AtomicBoolean(false);
    private final AtomicBoolean arabicProcessing = new AtomicBoolean(false);
    private final AtomicBoolean imageSafetyProcessing = new AtomicBoolean(false);
    private final java.util.HashMap<String, Long> recentAlerts = new java.util.HashMap<>();
    private long lastAcceptedFrameAt;
    private long lastLiveFrameAt;
    private long lastArabicAcceptedAt;
    private long lastImageSafetyAcceptedAt;
    private volatile boolean arabicUnavailable;
    private volatile boolean imageSafetyUnavailable;
    private volatile boolean stopped;
    private boolean sensitiveContentCoverActive;
    private int captureWidth;
    private int captureHeight;
    private int captureDensity;
    private ByteBuffer livePreviewPixels;
    private int[] livePreviewColumns;
    private int livePreviewSourceWidth;
    private static volatile boolean running;
    private static volatile boolean appVisible;

    static boolean isRunning() { return running; }
    private static int visibleScreens;
    /** Counts ScamGuard screens in front so moving between them does not make the app scan itself. */
    static synchronized void setAppVisible(boolean visible) {
        visibleScreens = Math.max(0, visibleScreens + (visible ? 1 : -1));
        appVisible = visibleScreens > 0;
    }

    @Override public void onCreate() {
        super.onCreate();
        createChannel();
        workerThread = new HandlerThread("ScamGuard-OCR", android.os.Process.THREAD_PRIORITY_BACKGROUND);
        workerThread.start();
        worker = new Handler(workerThread.getLooper());
        liveThread = new HandlerThread("ScamGuard-Live", android.os.Process.THREAD_PRIORITY_DISPLAY);
        liveThread.start();
        liveHandler = new Handler(liveThread.getLooper());
        arabicWorkerThread = new HandlerThread("ScamGuard-Arabic-OCR", android.os.Process.THREAD_PRIORITY_BACKGROUND);
        arabicWorkerThread.start();
        arabicWorker = new Handler(arabicWorkerThread.getLooper());
        imageSafetyWorkerThread = new HandlerThread("ScamGuard-Image-Safety", android.os.Process.THREAD_PRIORITY_BACKGROUND);
        imageSafetyWorkerThread.start();
        imageSafetyWorker = new Handler(imageSafetyWorkerThread.getLooper());
        arabicRecognizer = new ArabicTextRecognizer(this);
        recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS);
        warningOverlay = new ScamWarningOverlay(this);
        wordBlur = new WordBlurOverlay(this);
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null || ACTION_STOP.equals(intent.getAction())) {
            stopCapture();
            return START_NOT_STICKY;
        }
        if (ACTION_STOP_PC_VIEW.equals(intent.getAction())) {
            PcLiveView.setSharing(this, false);
            updateOngoingNotification();
            sendBroadcast(new Intent(MainActivity.ACTION_PC_VIEW_UPDATED).setPackage(getPackageName()));
            return START_NOT_STICKY;
        }
        if (ACTION_REFRESH_NOTIFICATION.equals(intent.getAction())) {
            updateOngoingNotification();
            return START_NOT_STICKY;
        }
        if (ACTION_START.equals(intent.getAction()) && projection == null) {
            PcLiveView.setSharing(this, intent.getBooleanExtra(EXTRA_SHARE_LIVE, false));
            int resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, 0);
            Intent resultData = getResultData(intent);
            if (resultData == null) { stopSelf(); return START_NOT_STICKY; }
            try {
                Notification ongoing = buildOngoingNotification();
                if (AndroidVersionPolicy.usesTypedForegroundStart(Build.VERSION.SDK_INT)) {
                    startForeground(FOREGROUND_ID, ongoing,
                            android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
                } else {
                    startForeground(FOREGROUND_ID, ongoing);
                }
                MediaProjectionManager manager = (MediaProjectionManager) getSystemService(Context.MEDIA_PROJECTION_SERVICE);
                projection = manager.getMediaProjection(resultCode, resultData);
                if (projection == null) { stopCapture(); return START_NOT_STICKY; }
                projection.registerCallback(new MediaProjection.Callback() {
                    @Override public void onStop() { stopCapture(); }
                }, new Handler(Looper.getMainLooper()));
                beginFrames();
                running = true;
                mainHandler.removeCallbacks(pcHeartbeat);
                mainHandler.post(pcHeartbeat);
                updateOngoingNotification();
                sendBroadcast(new Intent(MainActivity.ACTION_PC_VIEW_UPDATED).setPackage(getPackageName()));
            } catch (RuntimeException deniedOrUnavailable) {
                stopCapture();
            }
        }
        return START_NOT_STICKY;
    }

    private Intent getResultData(Intent source) {
        if (Build.VERSION.SDK_INT >= 33) return source.getParcelableExtra(EXTRA_RESULT_DATA, Intent.class);
        //noinspection deprecation
        return source.getParcelableExtra(EXTRA_RESULT_DATA);
    }

    private void beginFrames() {
        WindowManager wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        DisplayMetrics metrics = new DisplayMetrics();
        wm.getDefaultDisplay().getRealMetrics(metrics);
        captureWidth = Math.max(metrics.widthPixels, 1);
        captureHeight = Math.max(metrics.heightPixels, 1);
        captureDensity = metrics.densityDpi;
        imageReader = createImageReader(captureWidth, captureHeight);
        virtualDisplay = projection.createVirtualDisplay("ScamGuard visible safety check",
                captureWidth, captureHeight, captureDensity,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, imageReader.getSurface(), null, worker);

        displayManager = (DisplayManager) getSystemService(DISPLAY_SERVICE);
        displayListener = new DisplayManager.DisplayListener() {
            @Override public void onDisplayAdded(int displayId) { }
            @Override public void onDisplayRemoved(int displayId) { }
            @Override public void onDisplayChanged(int displayId) {
                if (displayId == android.view.Display.DEFAULT_DISPLAY && worker != null)
                    worker.post(ScreenWatchService.this::refreshCaptureSize);
            }
        };
        displayManager.registerDisplayListener(displayListener, worker);
    }

    private ImageReader createImageReader(int width, int height) {
        ImageReader reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2);
        reader.setOnImageAvailableListener(available -> {
            Image image = null;
            try {
                image = available.acquireLatestImage();
                if (image == null) return;
                long now = SystemClock.elapsedRealtime();
                boolean sharingWithPc = PcLiveView.isSharing(this);
                if (sharingWithPc && liveDisplay == null) mainHandler.post(this::ensureLiveDisplay);
                if (sharingWithPc && liveDisplay != null) sharingWithPc = false; // live frames come from the small dedicated display
                if (appVisible && !sharingWithPc) {
                    image.close();
                    return;
                }
                if (sharingWithPc) {
                    if (now - lastLiveFrameAt < LIVE_FRAME_INTERVAL_MS) { image.close(); return; }
                    lastLiveFrameAt = now;
                    boolean analyzeForSafety = !appVisible
                            && now - lastAcceptedFrameAt >= MIN_FRAME_INTERVAL_MS
                            && processing.compareAndSet(false, true);
                    if (!analyzeForSafety) {
                        sendLivePreview(image);
                        image.close();
                        return;
                    }
                } else {
                    if (now - lastAcceptedFrameAt < MIN_FRAME_INTERVAL_MS) { image.close(); return; }
                    if (!processing.compareAndSet(false, true)) { image.close(); return; }
                }
                lastAcceptedFrameAt = now;
                Image frame = image;
                worker.post(() -> analyze(frame));
                image = null;
            } catch (RuntimeException ignored) {
                if (image != null) image.close();
                processing.set(false);
            }
        }, liveHandler);
        return reader;
    }

    /** A second, small virtual display renders the live view in hardware, so no 10 MB copy per frame is needed. */
    private void ensureLiveDisplay() {
        if (stopped || projection == null || liveDisplay != null || captureWidth <= 0) return;
        int w = Math.min(LIVE_WIDTH, captureWidth);
        int h = Math.max(1, Math.round(captureHeight * (w / (float) captureWidth)));
        int density = Math.max(60, Math.round(captureDensity * (w / (float) captureWidth)));
        try {
            ImageReader reader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 3);
            reader.setOnImageAvailableListener(available -> {
                Image img = null;
                try {
                    img = available.acquireLatestImage();
                    if (img == null) return;
                    liveSrcCount++;
                    if (SystemClock.elapsedRealtime() - liveSrcAt > 2000) { android.util.Log.i("ScamGuardPerf", "live source fps " + liveSrcCount / 2f); liveSrcCount = 0; liveSrcAt = SystemClock.elapsedRealtime(); }
                    if (!PcLiveView.wantsFrame(this)) { img.close(); return; }
                    Image.Plane plane = img.getPlanes()[0];
                    int rowPixels = plane.getRowStride() / plane.getPixelStride();
                    Bitmap padded = Bitmap.createBitmap(rowPixels, img.getHeight(), Bitmap.Config.ARGB_8888);
                    ByteBuffer buffer = plane.getBuffer();
                    buffer.rewind();
                    padded.copyPixelsFromBuffer(buffer);
                    Bitmap out = rowPixels == img.getWidth() ? padded
                            : Bitmap.createBitmap(padded, 0, 0, img.getWidth(), img.getHeight());
                    if (out != padded) padded.recycle();
                    PcLiveView.sendOwnedFrame(this, out);
                } catch (RuntimeException ignored) {
                    // Skip this live frame; safety checks continue on the main display.
                } finally {
                    if (img != null) img.close();
                }
            }, liveHandler);
            liveReader = reader;
            liveDisplay = projection.createVirtualDisplay("ScamGuard live preview", w, h, density,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader.getSurface(), null, liveHandler);
        } catch (RuntimeException unavailable) {
            releaseLiveDisplay();
        }
    }

    private void releaseLiveDisplay() {
        if (liveDisplay != null) { liveDisplay.release(); liveDisplay = null; }
        if (liveReader != null) { liveReader.close(); liveReader = null; }
    }

    /** Keeps OCR buffers matched to the device after portrait/landscape changes. */
    private void refreshCaptureSize() {
        if (stopped || virtualDisplay == null || imageReader == null) return;
        WindowManager wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        if (wm == null) return;
        DisplayMetrics metrics = new DisplayMetrics();
        wm.getDefaultDisplay().getRealMetrics(metrics);
        int width = Math.max(metrics.widthPixels, 1);
        int height = Math.max(metrics.heightPixels, 1);
        int density = metrics.densityDpi;
        if (width == captureWidth && height == captureHeight && density == captureDensity) return;

        releaseLiveDisplay();
        ImageReader oldReader = imageReader;
        ImageReader nextReader = createImageReader(width, height);
        captureWidth = width;
        captureHeight = height;
        captureDensity = density;
        imageReader = nextReader;
        virtualDisplay.resize(width, height, density);
        virtualDisplay.setSurface(nextReader.getSurface());
        oldReader.close();
    }

    private static volatile byte[] lastView;
    private static volatile long lastViewAt;

    /** Latest screen (≤2 min old) for a help request; cleared whenever sensitive content is flagged. */
    static byte[] recentView() { return SystemClock.elapsedRealtime() - lastViewAt < 120_000 ? lastView : null; }

    private void rememberView(Bitmap frame) {
        long now = SystemClock.elapsedRealtime();
        if (!HubClient.isLinked(this) || now - lastViewAt < 2_000) return;
        lastView = HubClient.encodeSnapshot(frame, false);
        lastViewAt = now;
    }

    private volatile long parentScreenUntil;

    private void analyze(Image image) {
        Bitmap bitmap = null;
        try {
            bitmap = copyImageBitmap(image);
            if (bitmap == null) { processing.set(false); return; }
            Bitmap frame = bitmap;
            int changedCells = signature.update(frame);
            if (changedCells <= 1) {
                // Nothing moved since the last pass: skip OCR and keep any word patches in place.
                frame.recycle();
                bitmap = null;
                processing.set(false);
                return;
            }
            final boolean[] changed = signature.changedCells();
            rememberView(frame);
            final int frameWidth = frame.getWidth(), frameHeight = frame.getHeight();
            if (liveDisplay == null) PcLiveView.sendFrame(this, frame);
            boolean inParentApp = SystemClock.elapsedRealtime() < parentScreenUntil;
            if (!inParentApp) {
                scheduleImageSafetyCheck(frame);
                scheduleArabicRecognition(frame);
            }
            Bitmap ocrInput = frame;
            float scale = 1f;
            if (frameWidth > OCR_MAX_WIDTH) {
                int h = Math.max(1, Math.round(frameHeight * (OCR_MAX_WIDTH / (float) frameWidth)));
                ocrInput = Bitmap.createScaledBitmap(frame, OCR_MAX_WIDTH, h, true);
                scale = frameWidth / (float) OCR_MAX_WIDTH;
            }
            final Bitmap input = ocrInput;
            final float toFrame = scale;
            final long started = SystemClock.elapsedRealtime();
            refreshWordSettings();
            recognizer.process(InputImage.fromBitmap(input, 0))
                    .addOnSuccessListener(text -> {
                        // The parent app lists flagged messages; never flag or blur its own alert screens.
                        if (text.getText().contains("ScamGuard Parent")) {
                            parentScreenUntil = SystemClock.elapsedRealtime() + 4000;
                            if (wordBlur != null) wordBlur.dismiss();
                            return;
                        }
                        parentScreenUntil = 0;
                        for (String message : MessageClusterer.cluster(text)) {
                            inspectRecognizedText(message, frame);
                        }
                        updateWordPatches(text, toFrame, changed, frameWidth, frameHeight);
                        Log.i("ScamGuardPerf", "ocr " + (SystemClock.elapsedRealtime() - started) + " ms");
                    })
                    .addOnCompleteListener(task -> {
                        if (input != frame) input.recycle();
                        frame.recycle();
                        processing.set(false);
                    });
            bitmap = null;
        } catch (RuntimeException ignored) {
            processing.set(false);
        } finally {
            image.close();
            if (bitmap != null) bitmap.recycle();
        }
    }

    private Bitmap copyImageBitmap(Image image) {
        Image.Plane plane = image.getPlanes()[0];
        int rowPixels = plane.getRowStride() / plane.getPixelStride();
        Bitmap padded = Bitmap.createBitmap(rowPixels, image.getHeight(), Bitmap.Config.ARGB_8888);
        padded.copyPixelsFromBuffer(plane.getBuffer());
        if (rowPixels == image.getWidth()) return padded;
        Bitmap cropped = Bitmap.createBitmap(padded, 0, 0, image.getWidth(), image.getHeight());
        if (cropped != padded) padded.recycle();
        return cropped;
    }

    /** Sends a light live-view sample without waiting for the slower OCR work. */
    private void sendLivePreview(Image image) {
        Bitmap preview = null;
        try {
            long c0 = SystemClock.elapsedRealtime();
            preview = copyLivePreviewBitmap(image);
            android.util.Log.i("ScamGuardPerf", "live copy " + (SystemClock.elapsedRealtime() - c0) + " ms");
            if (preview != null) {
                PcLiveView.sendOwnedFrame(this, preview);
                preview = null;
            }
        } catch (RuntimeException ignored) {
            // Skip this preview frame and keep local safety checks running.
        } finally {
            if (preview != null && !preview.isRecycled()) preview.recycle();
        }
    }

    private Bitmap liveFull;
    private final android.graphics.Paint livePaint = new android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG);

    /** Fast memcpy into a reusable bitmap, then a filtered native downscale (sharper and far quicker than per-pixel Java sampling). */
    private Bitmap copyLivePreviewBitmap(Image image) {
        Image.Plane plane = image.getPlanes()[0];
        int width = image.getWidth();
        int height = image.getHeight();
        int rowPixels = plane.getRowStride() / plane.getPixelStride();
        if (liveFull == null || liveFull.getWidth() != rowPixels || liveFull.getHeight() != height) {
            if (liveFull != null) liveFull.recycle();
            liveFull = Bitmap.createBitmap(rowPixels, height, Bitmap.Config.ARGB_8888);
        }
        ByteBuffer buffer = plane.getBuffer();
        buffer.rewind();
        liveFull.copyPixelsFromBuffer(buffer);
        int previewWidth = Math.min(width, PcLiveView.MAX_WIDTH);
        int previewHeight = Math.max(1, Math.round(height * (previewWidth / (float) width)));
        Bitmap out = Bitmap.createBitmap(previewWidth, previewHeight, Bitmap.Config.ARGB_8888);
        new android.graphics.Canvas(out).drawBitmap(liveFull, new android.graphics.Rect(0, 0, width, height),
                new android.graphics.Rect(0, 0, previewWidth, previewHeight), livePaint);
        return out;
    }

    /** Runs Arabic OCR on a smaller copy and a dedicated thread so Latin checks stay responsive. */
    private void scheduleArabicRecognition(Bitmap frame) {
        long now = SystemClock.elapsedRealtime();
        if (arabicUnavailable || now - lastArabicAcceptedAt < ARABIC_FRAME_INTERVAL_MS
                || !arabicProcessing.compareAndSet(false, true)) return;
        lastArabicAcceptedAt = now;
        Bitmap scaled = null;
        boolean queued = false;
        try {
            int width = Math.min(frame.getWidth(), ARABIC_MAX_WIDTH);
            int height = Math.max(1, Math.round(frame.getHeight() * (width / (float) frame.getWidth())));
            scaled = Bitmap.createScaledBitmap(frame, width, height, true);
            Bitmap arabicFrame = scaled;
            queued = arabicWorker != null && arabicWorker.post(() -> {
                try {
                    String recognized = arabicRecognizer.recognize(arabicFrame);
                    ScamDetector.Finding finding = ScamDetector.inspectScreenText(recognized);
                    if (finding != null) reportScreenFinding(finding, arabicFrame);
                } catch (Exception failure) {
                    arabicUnavailable = true;
                    Log.w("ScamGuard", "Arabic OCR is unavailable; Latin screen checks will continue", failure);
                } finally {
                    arabicFrame.recycle();
                    arabicProcessing.set(false);
                }
            });
            if (queued) scaled = null;
        } finally {
            if (scaled != null) scaled.recycle();
            if (!queued) arabicProcessing.set(false);
        }
    }

    /** Runs visual checks less often than OCR, on a private low-resolution copy. */
    private void scheduleImageSafetyCheck(Bitmap frame) {
        long now = SystemClock.elapsedRealtime();
        if (imageSafetyUnavailable || now - lastImageSafetyAcceptedAt < IMAGE_SAFETY_INTERVAL_MS
                || !imageSafetyProcessing.compareAndSet(false, true)) return;
        lastImageSafetyAcceptedAt = now;
        Bitmap scaled = null;
        boolean queued = false;
        try {
            int width = Math.min(frame.getWidth(), IMAGE_SAFETY_MAX_WIDTH);
            int height = Math.max(1, Math.round(frame.getHeight() * (width / (float) frame.getWidth())));
            scaled = Bitmap.createScaledBitmap(frame, width, height, true);
            Bitmap imageFrame = scaled;
            queued = imageSafetyWorker != null && imageSafetyWorker.post(() -> {
                try {
                    if (nudityImageClassifier == null)
                        nudityImageClassifier = new NudityImageClassifier(this);
                    if (nudityImageClassifier.containsPotentialNudity(imageFrame)) {
                        ScamDetector.Finding finding = new ScamDetector.Finding(
                                ScamDetector.Category.SENSITIVE_CONTENT,
                                "This screen may show a nude or adult image",
                                "possible nudity on screen");
                        reportSensitiveContent(finding, ScreenBlur.createPreview(imageFrame));
                    }
                } catch (IOException | RuntimeException failure) {
                    imageSafetyUnavailable = true;
                    Log.w("ScamGuard", "On-device image checks stopped; word checks will continue", failure);
                } catch (OutOfMemoryError memoryFailure) {
                    imageSafetyUnavailable = true;
                    Log.w("ScamGuard", "Not enough memory for on-device image checks; word checks will continue", memoryFailure);
                } finally {
                    imageFrame.recycle();
                    imageSafetyProcessing.set(false);
                }
            });
            if (queued) scaled = null;
        } finally {
            if (scaled != null) scaled.recycle();
            if (!queued) imageSafetyProcessing.set(false);
        }
    }

    /** Reads the parent's word-blur setting at most every few seconds. */
    private void refreshWordSettings() {
        long now = SystemClock.elapsedRealtime();
        if (now - policyReadAt < 4_000) return;
        policyReadAt = now;
        blurBadWords = true;
        strictWords = false;
        try {
            org.json.JSONObject policy = new org.json.JSONObject(GuardService.prefs(this).getString("policy", ""));
            blurBadWords = policy.optBoolean("blurBadWords", true);
            strictWords = AgeProfile.blursMildWords(policy.optInt("childAge", 10));
        } catch (Exception unlinked) { /* not linked: safe defaults */ }
    }

    /** Blurs bad words: new matches get a patch, old patches stay while the text around them has not moved. */
    private void updateWordPatches(com.google.mlkit.vision.text.Text text, float toFrame, boolean[] changed, int frameWidth, int frameHeight) {
        if (stopped || wordBlur == null) return;
        if (!blurBadWords) { wordBlur.dismiss(); return; }
        java.util.List<android.graphics.Rect> found = new java.util.ArrayList<>();
        for (com.google.mlkit.vision.text.Text.TextBlock block : text.getTextBlocks())
            for (com.google.mlkit.vision.text.Text.Line line : block.getLines())
                for (com.google.mlkit.vision.text.Text.Element element : line.getElements()) {
                    android.graphics.Rect box = element.getBoundingBox();
                    if (box == null || !ProfanityFilter.isBad(element.getText(), strictWords)) continue;
                    int pad = Math.max(3, Math.round(box.height() * toFrame * 0.12f));
                    found.add(new android.graphics.Rect(Math.round(box.left * toFrame) - pad, Math.round(box.top * toFrame) - pad,
                            Math.round(box.right * toFrame) + pad, Math.round(box.bottom * toFrame) + pad));
                }
        long now = SystemClock.elapsedRealtime();
        java.util.List<WordBlurOverlay.Patch> patches = wordBlur.patches();
        for (android.graphics.Rect rect : found) {
            WordBlurOverlay.Patch hit = null;
            for (WordBlurOverlay.Patch patch : patches) if (android.graphics.Rect.intersects(patch.rect, rect)) { hit = patch; break; }
            if (hit != null) { hit.rect.union(rect); hit.lastSeen = now; } else patches.add(new WordBlurOverlay.Patch(rect, now));
        }
        java.util.Iterator<WordBlurOverlay.Patch> iterator = patches.iterator();
        while (iterator.hasNext()) {
            WordBlurOverlay.Patch patch = iterator.next();
            if (patch.lastSeen == now) continue;
            if (now - patch.lastSeen > 30_000 || !FrameSignature.ringStable(changed, patch.rect, frameWidth, frameHeight)) iterator.remove();
        }
        wordBlur.refresh(captureWidth, captureHeight);
    }

    private void inspectRecognizedText(String message, Bitmap frame) {
        ScamDetector.Finding finding = ScamDetector.inspectScreenText(message);
        if (finding != null) reportScreenFinding(finding, frame);
    }

    private void reportScreenFinding(ScamDetector.Finding finding, Bitmap frame) {
        if (SystemClock.elapsedRealtime() < parentScreenUntil) return;
        if (HubClient.mustBlur(finding.category)) { lastView = null; }
        if (finding.category == ScamDetector.Category.SENSITIVE_CONTENT)
            reportSensitiveContent(finding, ScreenBlur.createPreview(frame));
        else {
            byte[] snapshot = null;
            boolean blurred = false;
            if (HubClient.isLinked(this) && !isDuplicate(finding, System.currentTimeMillis())) {
                if (HubClient.mustBlur(finding.category)) {
                    Bitmap cover = ScreenBlur.createPreview(frame);
                    snapshot = HubClient.encodeSnapshot(cover, true);
                    cover.recycle();
                    blurred = true;
                } else {
                    snapshot = HubClient.encodeSnapshot(frame, false);
                }
            }
            reportFinding(finding, snapshot, blurred);
        }
    }

    private boolean isDuplicate(ScamDetector.Finding finding, long now) {
        Long at = recentAlerts.get(finding.category.name() + ":" + finding.excerpt);
        return at != null && now - at < 45_000;
    }

    /** Shows a full-screen blurred snapshot; the snapshot exists only in memory and is recycled on exit. */
    private void reportSensitiveContent(ScamDetector.Finding finding, Bitmap blurredPreview) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            if (!mainHandler.post(() -> reportSensitiveContent(finding, blurredPreview))
                    && blurredPreview != null && !blurredPreview.isRecycled()) blurredPreview.recycle();
            return;
        }
        if (stopped || blurredPreview == null) {
            if (blurredPreview != null && !blurredPreview.isRecycled()) blurredPreview.recycle();
            return;
        }
        if (sensitiveContentCoverActive) {
            if (!blurredPreview.isRecycled()) blurredPreview.recycle();
            return;
        }
        sensitiveContentCoverActive = true;
        long now = System.currentTimeMillis();
        if (recordFinding(finding, now)) {
            if (HubClient.isLinked(this)) HubClient.postEvent(this, finding, HubClient.encodeSnapshot(blurredPreview, true), true);
            postFindingNotification(finding, now);
            sendBroadcast(new Intent(MainActivity.ACTION_ALERT_UPDATED).setPackage(getPackageName()));
        }
        boolean shown;
        if (warningOverlay == null) {
            blurredPreview.recycle();
            shown = false;
        } else {
            shown = warningOverlay.showSensitiveContent(finding, blurredPreview, () -> {
                sensitiveContentCoverActive = false;
                lastImageSafetyAcceptedAt = 0;
            });
        }
        if (!shown) sensitiveContentCoverActive = false;
    }

    private void reportFinding(ScamDetector.Finding finding, byte[] snapshot, boolean blurred) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post(() -> reportFinding(finding, snapshot, blurred));
            return;
        }
        if (stopped || sensitiveContentCoverActive) return;
        long now = System.currentTimeMillis();
        if (!recordFinding(finding, now)) return;
        HubClient.postEvent(this, finding, snapshot, blurred);
        postFindingNotification(finding, now);
        if (warningOverlay != null) warningOverlay.show(finding);
        sendBroadcast(new Intent(MainActivity.ACTION_ALERT_UPDATED).setPackage(getPackageName()));
    }

    private boolean recordFinding(ScamDetector.Finding finding, long now) {
        String key = finding.category.name() + ":" + finding.excerpt;
        Long at = recentAlerts.get(key);
        if (at != null && now - at < 45_000) return false;
        if (recentAlerts.size() > 50) recentAlerts.clear();
        recentAlerts.put(key, now);
        AlertStore.add(this, finding);
        return true;
    }

    private void postFindingNotification(ScamDetector.Finding finding, long now) {
        NotificationManager manager = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        String body = ScamWarning.body(finding);
        if (manager != null) {
            manager.notify((int) (now & 0x7fffffff), new NotificationCompat.Builder(this, CHANNEL)
                    .setSmallIcon(android.R.drawable.ic_dialog_info)
                    .setContentTitle(ScamWarning.title(finding))
                    .setContentText(body.replace('\n', ' '))
                    .setStyle(new NotificationCompat.BigTextStyle().bigText(body))
                    .setContentIntent(PendingIntent.getActivity(this, 1, new Intent(this, MainActivity.class), pendingFlags()))
                    .setAutoCancel(true).setPriority(NotificationCompat.PRIORITY_HIGH).build());
        }
    }

    private Notification buildOngoingNotification() {
        Intent stop = new Intent(this, ScreenWatchService.class).setAction(ACTION_STOP);
        PendingIntent stopPending = PendingIntent.getService(this, 2, stop, pendingFlags());
        NotificationCompat.Builder notification = new NotificationCompat.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_menu_view)
                .setContentTitle("ScamGuard screen check is on")
                .setContentText(PcLiveView.isSharing(this)
                        ? "Your screen is being shared with your PC."
                        : "Tap Stop anytime to end it.")
                .setOngoing(true).setCategory(NotificationCompat.CATEGORY_SERVICE)
                .addAction(android.R.drawable.ic_media_pause, "Stop check", stopPending);
        if (PcLiveView.isSharing(this)) {
            Intent stopPcView = new Intent(this, ScreenWatchService.class).setAction(ACTION_STOP_PC_VIEW);
            PendingIntent stopPcPending = PendingIntent.getService(this, 3, stopPcView, pendingFlags());
            notification.addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop PC view", stopPcPending);
        }
        return notification.build();
    }

    private void updateOngoingNotification() {
        NotificationManager manager = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (manager != null && !stopped) manager.notify(FOREGROUND_ID, buildOngoingNotification());
    }

    private int pendingFlags() { return PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0); }

    private void createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager manager = getSystemService(NotificationManager.class);
            manager.createNotificationChannel(new NotificationChannel(CHANNEL, "ScamGuard screen check", NotificationManager.IMPORTANCE_HIGH));
        }
    }

    private void stopCapture() {
        if (stopped) return;
        stopped = true;
        mainHandler.removeCallbacks(pcHeartbeat);
        PcLiveView.setSharing(this, false);
        livePreviewPixels = null;
        livePreviewColumns = null;
        livePreviewSourceWidth = 0;
        running = false;
        if (warningOverlay != null) warningOverlay.dismiss();
        if (wordBlur != null) wordBlur.dismiss();
        if (displayManager != null && displayListener != null) {
            displayManager.unregisterDisplayListener(displayListener);
            displayListener = null;
            displayManager = null;
        }
        releaseLiveDisplay();
        if (virtualDisplay != null) { virtualDisplay.release(); virtualDisplay = null; }
        if (imageReader != null) { imageReader.close(); imageReader = null; }
        if (projection != null) { MediaProjection old = projection; projection = null; old.stop(); }
        if (recognizer != null) { recognizer.close(); recognizer = null; }
        Handler arabicHandler = arabicWorker;
        HandlerThread arabicThread = arabicWorkerThread;
        if (arabicHandler != null && arabicThread != null) {
            arabicHandler.post(() -> {
                if (arabicRecognizer != null) {
                    arabicRecognizer.close();
                    arabicRecognizer = null;
                }
            });
            arabicThread.quitSafely();
            arabicWorker = null;
            arabicWorkerThread = null;
        }
        Handler imageSafetyHandler = imageSafetyWorker;
        HandlerThread imageSafetyThread = imageSafetyWorkerThread;
        if (imageSafetyHandler != null && imageSafetyThread != null) {
            imageSafetyHandler.post(() -> {
                if (nudityImageClassifier != null) {
                    nudityImageClassifier.close();
                    nudityImageClassifier = null;
                }
            });
            imageSafetyThread.quitSafely();
            imageSafetyWorker = null;
            imageSafetyWorkerThread = null;
        }
        if (Build.VERSION.SDK_INT >= 24) stopForeground(STOP_FOREGROUND_REMOVE);
        else stopForeground(true);
        stopSelf();
        sendBroadcast(new Intent(MainActivity.ACTION_CAPTURE_STOPPED).setPackage(getPackageName()));
        sendBroadcast(new Intent(MainActivity.ACTION_PC_VIEW_UPDATED).setPackage(getPackageName()));
    }

    @Override public void onDestroy() {
        stopCapture();
        if (workerThread != null) workerThread.quitSafely();
        if (liveThread != null) liveThread.quitSafely();
        super.onDestroy();
    }

    @Nullable @Override public IBinder onBind(Intent intent) { return null; }
}
