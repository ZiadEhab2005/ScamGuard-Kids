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
    private static final long MIN_FRAME_INTERVAL_MS = 120;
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
    private volatile boolean blurBadWords = true, strictWords;
    private final ScrollTracker scrollTracker = new ScrollTracker();
    private HandlerThread trackThread;
    private Handler trackHandler;
    /** Newest frame that OCR has not read yet (track thread only). */
    private Image pendingFrame;
    private long policyReadAt;
    private final AtomicBoolean processing = new AtomicBoolean(false);
    private final AtomicBoolean arabicProcessing = new AtomicBoolean(false);
    private final AtomicBoolean imageSafetyProcessing = new AtomicBoolean(false);
    private final java.util.concurrent.ConcurrentHashMap<String, Long> recentAlerts = new java.util.concurrent.ConcurrentHashMap<>();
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
        workerThread = new HandlerThread("ScamGuard-OCR", android.os.Process.THREAD_PRIORITY_DEFAULT);
        workerThread.start();
        worker = new Handler(workerThread.getLooper());
        liveThread = new HandlerThread("ScamGuard-Live", android.os.Process.THREAD_PRIORITY_DISPLAY);
        liveThread.start();
        liveHandler = new Handler(liveThread.getLooper());
        trackThread = new HandlerThread("ScamGuard-Track", android.os.Process.THREAD_PRIORITY_DISPLAY);
        trackThread.start();
        trackHandler = new Handler(trackThread.getLooper());
        arabicWorkerThread = new HandlerThread("ScamGuard-Arabic-OCR", android.os.Process.THREAD_PRIORITY_LOWEST);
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
        ImageReader reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 4);
        reader.setOnImageAvailableListener(available -> {
            Image image = null;
            try {
                image = available.acquireLatestImage();
                if (image == null) return;
                if (PcLiveView.isSharing(this)) {
                    long now = SystemClock.elapsedRealtime();
                    if (liveDisplay == null) mainHandler.post(this::ensureLiveDisplay);
                    // Live frames normally come from the small dedicated display.
                    if (liveDisplay == null && now - lastLiveFrameAt >= LIVE_FRAME_INTERVAL_MS) {
                        lastLiveFrameAt = now;
                        sendLivePreview(image);
                    }
                }
                if (appVisible) {
                    if (trackedLast) mainHandler.post(() -> { if (wordBlur != null) wordBlur.dismiss(); });
                    trackedLast = false;
                    return;
                }
                trackedLast = true;
                trackMotion(image);
                if (pendingFrame != null) pendingFrame.close();
                pendingFrame = image;
                image = null;
                readPendingFrame();
            } catch (RuntimeException ignored) {
                // Skip this frame; the next one is only milliseconds away.
            } finally {
                if (image != null) image.close();
            }
        }, trackHandler);
        return reader;
    }

    /** Hands the newest unread frame to OCR as soon as the previous pass is done, so the last frame is never missed. */
    private void readPendingFrame() {
        if (stopped || pendingFrame == null || dirtyBottom < dirtyTop || processing.get()) return;
        long wait = MIN_FRAME_INTERVAL_MS - (SystemClock.elapsedRealtime() - lastAcceptedFrameAt);
        if (wait > 0) {
            trackHandler.removeCallbacks(readPending);
            trackHandler.postDelayed(readPending, wait);
            return;
        }
        if (!processing.compareAndSet(false, true)) return;
        lastAcceptedFrameAt = SystemClock.elapsedRealtime();
        Image frame = pendingFrame;
        pendingFrame = null;
        final int top = dirtyTop, bottom = dirtyBottom;
        dirtyTop = Integer.MAX_VALUE;
        dirtyBottom = -1;
        if (!worker.post(() -> analyze(frame, top, bottom))) frame.close();
    }

    /** Rows that changed or scrolled into view since the last frame handed to OCR (written on the track thread only). */
    private volatile int dirtyTop = Integer.MAX_VALUE, dirtyBottom = -1;
    private volatile long lastScrollAt;

    private void markDirty(ScrollTracker.Motion motion) {
        int top = motion.top, bottom = motion.bottom;
        // Another app or screen: read from its title down, so the parent app is recognised before anything is judged.
        if (motion.kind == ScrollTracker.Kind.SCENE && top < captureHeight / 20 && bottom > captureHeight * 17 / 20) firstSlice = 0;
        if (motion.kind == ScrollTracker.Kind.SCROLL) {
            lastScrollAt = SystemClock.elapsedRealtime();
            if (dirtyBottom >= dirtyTop) { dirtyTop += motion.dy; dirtyBottom += motion.dy; }
            // Only the strip that scrolled into view is new; everything else was read before.
            if (motion.dy < 0) top = Math.max(top, bottom + motion.dy); else bottom = Math.min(bottom, top + motion.dy);
        }
        dirtyTop = Math.max(0, Math.min(dirtyTop, top));
        dirtyBottom = Math.max(dirtyBottom, bottom);
    }

    private final Runnable readPending = this::readPendingFrame;

    private void readingDone() {
        processing.set(false);
        trackHandler.post(readPending);
    }

    private boolean trackedLast;

    /** Compares each frame with the one before it and lets the word covers follow any scrolling at once. */
    private void trackMotion(Image image) {
        Image.Plane plane = image.getPlanes()[0];
        ByteBuffer pixels = plane.getBuffer();
        int rows = image.getHeight(), stride = plane.getRowStride(), pixel = plane.getPixelStride();
        int[] columns = new int[ScrollTracker.COLS];
        for (int c = 0; c < columns.length; c++) {
            // Neighbouring pairs share a memory fetch, which is what makes reading the frame slow.
            columns[c] = (Math.round(image.getWidth() * (0.06f + 0.7f * (c / 2) / (columns.length / 2 - 1))) + (c & 1) * 7) * pixel + 1;
        }
        byte[] grid = scrollTracker.begin(rows);
        for (int y = 0, i = 0; y < rows; y++) for (int column : columns) grid[i++] = pixels.get(y * stride + column);
        ScrollTracker.Motion motion = scrollTracker.advance();
        if (motion.kind == ScrollTracker.Kind.STILL) return;
        markDirty(motion);
        long frameNs = image.getTimestamp();
        mainHandler.postAtFrontOfQueue(() -> { if (!stopped && wordBlur != null) wordBlur.onMotion(motion, frameNs); });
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

    /** Extra rows read above and below a changed area so that words on its edge are read whole. */
    private static final int READ_MARGIN = 130;
    private static final long FULL_READ_MAX_WAIT_MS = 4_000;
    /** When the first change arrived that no full read has covered yet; 0 if none (worker thread only). */
    private long fullOwedSince;

    private void analyze(Image image, int dirtyFrom, int dirtyTo) {
        Bitmap frame = null;
        try {
            long started = SystemClock.elapsedRealtime();
            long frameNs = image.getTimestamp();
            frame = copyImageBitmap(image);
            image.close(); // give the buffer back to the capture before the slow part
            // A blinking cursor alone is worth a quick look at its rows, not another read of the whole screen.
            boolean tiny = signature.update(frame) <= 1;
            if (tiny && !blurBadWords) {
                frame.recycle();
                readingDone();
                return;
            }
            dropSettled();
            if (liveDisplay == null) PcLiveView.sendFrame(this, frame);
            refreshWordSettings();
            int height = frame.getHeight();
            int top = Math.max(0, dirtyFrom - READ_MARGIN), bottom = Math.min(height, dirtyTo + READ_MARGIN);
            // The reader does one job at a time, so new rows go first; the slow full read waits until the screen rests.
            if (fullOwedSince == 0 && !tiny) fullOwedSince = started;
            boolean quick = blurBadWords && (bottom - top) * 2 < height
                    && (fullOwedSince == 0 || started - fullOwedSince < FULL_READ_MAX_WAIT_MS);
            if (quick) readPart(frame, frameNs, top, bottom); else readWhole(frame, frameNs);
        } catch (RuntimeException ignored) {
            if (frame != null && !frame.isRecycled()) frame.recycle();
            readingDone();
        } finally {
            image.close();
        }
    }

    private static final long SETTLE_MS = 500;
    /** Frame that got a partial read and waits for its full one (worker thread only). */
    private Bitmap settled;
    private long settledNs;
    private final Runnable readSettled = this::readSettledFrame;

    private void readSettledFrame() {
        Bitmap frame = settled;
        settled = null;
        if (frame == null) return;
        // If a newer frame is already being read, that one takes over the duty of a full read.
        if (stopped || !processing.compareAndSet(false, true)) frame.recycle();
        else readWhole(frame, settledNs);
    }

    private void dropSettled() {
        worker.removeCallbacks(readSettled);
        if (settled != null) settled.recycle();
        settled = null;
    }

    private static Bitmap forReading(Bitmap frame, int top, int bottom) {
        float shrink = shrink(frame);
        android.graphics.Matrix matrix = new android.graphics.Matrix();
        matrix.setScale(shrink, shrink);
        return Bitmap.createBitmap(frame, 0, top, frame.getWidth(), bottom - top, matrix, true);
    }

    private static float shrink(Bitmap frame) { return Math.min(1f, OCR_MAX_WIDTH / (float) frame.getWidth()); }

    /** Quick lane: reads only rows top..bottom, and only looks for words to cover. */
    private void readPart(Bitmap frame, long frameNs, int top, int bottom) {
        final Bitmap input = forReading(frame, top, bottom);
        recognizer.process(InputImage.fromBitmap(input, 0)).addOnCompleteListener(worker::post, task -> {
            if (task.isSuccessful() && !stopped && SystemClock.elapsedRealtime() >= parentScreenUntil)
                updateWordPatches(task.getResult(), 1 / shrink(frame), top, 0, 0, frameNs);
            if (input != frame) input.recycle();
            if (!stopped && fullOwedSince != 0) {
                // Once the screen rests, read it whole so messages are judged complete.
                dropSettled();
                settled = frame;
                settledNs = frameNs;
                worker.postDelayed(readSettled, SETTLE_MS);
            } else frame.recycle();
            readingDone();
        });
    }

    private static final int SLICES = 3;
    /** Slices overlap by more than a long chat message, so every message is whole in at least one of them. */
    private static final int SLICE_OVERLAP = 300;

    /**
     * Reads the whole screen for covers and message rules, in slices from top to bottom.
     * Gives way as soon as something new appears, unless a whole read is overdue. Owns the frame.
     */
    private void readWhole(Bitmap frame, long frameNs) {
        boolean overdue = fullOwedSince != 0 && SystemClock.elapsedRealtime() - fullOwedSince >= FULL_READ_MAX_WAIT_MS;
        java.util.Set<String> messages = firstSlice == 0 ? new java.util.LinkedHashSet<>() : unjudged;
        unjudged = new java.util.LinkedHashSet<>();
        titleRead = false;
        readSlice(frame, frameNs, firstSlice, 0, overdue, messages);
    }

    /** Where the next whole read starts: an interrupted one is continued below the last slice that was read. */
    private volatile int firstSlice;
    /** Messages from an interrupted read that has not seen the top of the screen yet; judged once it has. */
    private java.util.Set<String> unjudged = new java.util.LinkedHashSet<>();

    private boolean titleRead;

    private void readSlice(Bitmap frame, long frameNs, int first, int done, boolean overdue, java.util.Set<String> messages) {
        final int slice = (first + done) % SLICES;
        final int height = frame.getHeight(), step = height / SLICES;
        final int top = Math.max(0, slice * step - SLICE_OVERLAP / 2), bottom = Math.min(height, (slice + 1) * step + SLICE_OVERLAP / 2);
        Bitmap input = null;
        try {
            input = forReading(frame, top, bottom);
            final Bitmap part = input;
            recognizer.process(InputImage.fromBitmap(part, 0)).addOnCompleteListener(worker::post, task -> {
                boolean goOn = !stopped && done + 1 < SLICES && (overdue || dirtyBottom < dirtyTop);
                if (task.isSuccessful() && !stopped) {
                    com.google.mlkit.vision.text.Text text = task.getResult();
                    // The parent app lists flagged messages; never flag or blur its own alert screens.
                    if (text.getText().contains("ScamGuard Parent")) {
                        parentScreenUntil = SystemClock.elapsedRealtime() + 4000;
                        mainHandler.post(() -> { if (wordBlur != null) wordBlur.dismiss(); });
                        messages.clear();
                        firstSlice = 0;
                        goOn = false;
                        fullOwedSince = 0;
                    } else {
                        if (slice == 0) { parentScreenUntil = 0; titleRead = true; }
                        if (SystemClock.elapsedRealtime() >= parentScreenUntil) updateWordPatches(text, 1 / shrink(frame), top, slice * step, (slice + 1) * step, frameNs);
                        messages.addAll(MessageClusterer.cluster(text));
                        if (done + 1 == SLICES) fullOwedSince = 0;
                    }
                }
                if (part != frame) part.recycle();
                if (goOn) { readSlice(frame, frameNs, first, done + 1, overdue, messages); return; }
                boolean parentApp = SystemClock.elapsedRealtime() < parentScreenUntil;
                firstSlice = done + 1 == SLICES || parentApp ? 0 : (slice + 1) % SLICES;
                if (!titleRead && !parentApp) { unjudged = new java.util.LinkedHashSet<>(messages); messages.clear(); }
                finishWhole(frame, messages);
            });
        } catch (RuntimeException closed) {
            if (input != null && input != frame) input.recycle();
            frame.recycle();
            readingDone();
        }
    }

    private void finishWhole(Bitmap frame, java.util.Set<String> messages) {
        try {
            if (stopped || SystemClock.elapsedRealtime() < parentScreenUntil) return;
            for (String message : messages) inspectRecognizedText(message, frame);
            scheduleImageSafetyCheck(frame);
            // These are heavy; while a list is moving, leave the processor to the covers.
            long now = SystemClock.elapsedRealtime();
            if (now - lastScrollAt < 400 && now - lastArabicAcceptedAt < 4_000) return;
            scheduleArabicRecognition(frame);
            rememberView(frame);
        } catch (RuntimeException failure) {
            Log.w("ScamGuard", "Could not check this frame", failure);
        } finally {
            frame.recycle();
            readingDone();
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

    /** Covers bad words; between OCR passes the covers follow the text through {@link #trackMotion}. */
    private void updateWordPatches(com.google.mlkit.vision.text.Text text, float toFrame, int top, int judgeFrom, int judgeTo, long frameNs) {
        java.util.List<WordBlurOverlay.Patch> found = new java.util.ArrayList<>(), lines = new java.util.ArrayList<>();
        for (com.google.mlkit.vision.text.Text.TextBlock block : text.getTextBlocks())
            for (com.google.mlkit.vision.text.Text.Line line : block.getLines()) {
                java.util.Set<String> context = new java.util.HashSet<>();
                java.util.List<android.graphics.Rect> bad = new java.util.ArrayList<>();
                for (com.google.mlkit.vision.text.Text.Element element : line.getElements()) {
                    android.graphics.Rect box = element.getBoundingBox();
                    if (box != null && ProfanityFilter.isBad(element.getText(), strictWords)) {
                        int pad = Math.max(3, Math.round(box.height() * toFrame * 0.12f));
                        bad.add(toScreen(box, toFrame, top, pad));
                    } else {
                        String word = element.getText().toLowerCase(java.util.Locale.ROOT).replaceAll("[^\\p{L}0-9]", "");
                        if (word.length() >= 2) context.add(word);
                    }
                }
                for (android.graphics.Rect rect : bad) found.add(new WordBlurOverlay.Patch(rect, context, 0));
                if (line.getBoundingBox() != null) lines.add(new WordBlurOverlay.Patch(toScreen(line.getBoundingBox(), toFrame, top, 0), context, 0));
            }
        mainHandler.post(() -> {
            if (stopped || wordBlur == null) return;
            if (blurBadWords) wordBlur.onRead(found, lines, judgeFrom, judgeTo, frameNs, captureWidth, captureHeight); else wordBlur.dismiss();
        });
    }

    private static android.graphics.Rect toScreen(android.graphics.Rect box, float scale, int top, int pad) {
        return new android.graphics.Rect(Math.round(box.left * scale) - pad, top + Math.round(box.top * scale) - pad,
                Math.round(box.right * scale) + pad, top + Math.round(box.bottom * scale) + pad);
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
        if (trackThread != null) trackThread.quitSafely();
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
