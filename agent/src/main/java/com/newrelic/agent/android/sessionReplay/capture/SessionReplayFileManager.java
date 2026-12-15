package com.newrelic.agent.android.sessionReplay.capture;

import static com.newrelic.agent.android.util.Constants.SessionReplay.SESSION_REPLAY_DATA_DIR;
import static com.newrelic.agent.android.util.Constants.SessionReplay.SESSION_REPLAY_FILE_MASK;

import android.app.Application;


import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.newrelic.agent.android.AgentConfiguration;
import com.newrelic.agent.android.sessionReplay.SessionReplayWindow;
import com.newrelic.agent.android.sessionReplay.touch.TouchTracker;
import com.newrelic.agent.android.logging.AgentLog;
import com.newrelic.agent.android.logging.AgentLogManager;
import com.newrelic.agent.android.sessionReplay.models.RRWebEvent;
import com.newrelic.agent.android.util.NamedThreadFactory;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileReader;
import java.io.IOException;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Callable;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

/**
 * Manages file operations for session replay data.
 * Handles creation, writing, and cleanup of session replay files.
 */
public class SessionReplayFileManager {
    protected static final AgentLog log = AgentLogManager.getAgentLog();
    private static final String TAG = "SessionReplayFileManager";
    static File sessionReplayDataStore = new File(System.getProperty("java.io.tmpdir", "/tmp"), SESSION_REPLAY_DATA_DIR).getAbsoluteFile();
    protected static File workingSessionReplayFile;
    protected static AtomicReference<BufferedWriter> workingSessionReplayFileWriter = new AtomicReference<>(null);

    // Synchronization object for file write/read operations
    private static final Object fileSyncLock = new Object();

    static int POOL_SIZE = Math.max(2, Runtime.getRuntime().availableProcessors() / 4);

    // Gson for serialization
    private static Gson gson;
    // ThreadPoolExecutor for file operations
    private static final ThreadPoolExecutor fileWriteExecutor = new ThreadPoolExecutor(
            2, // Core pool size
            POOL_SIZE, // Maximum pool size
            30, TimeUnit.SECONDS, // Keep alive time
            new LinkedBlockingQueue<>(), // Work queue
            new NamedThreadFactory("SessionReplayFileWriter") // Thread factory
    );

    private final SessionReplayProcessor processor;

    public SessionReplayFileManager(SessionReplayProcessor processor) {
        this.processor = processor;
    }

    /**
     * Initializes the file storage system for session replay.
     * Creates the necessary directories and sets up the data store.
     *
     * @param application The application instance
     */
    public static void initialize(Application application) {
        if (application == null) {
            log.error("Cannot initialize with null application");
            return;
        }


        gson = new Gson();
        File rootDir = application.getCacheDir();
        if (!rootDir.isDirectory() || !rootDir.exists() || !rootDir.canWrite()) {
            log.error("Cache directory is not available or writable");
            return;
        }

        sessionReplayDataStore = new File(rootDir, SESSION_REPLAY_DATA_DIR);
        sessionReplayDataStore.mkdirs();

        // Initialize the file writer
        initializeFileWriter();
    }

    /**
     * @return the directory holding session replay {@code .tmp} buffers
     * ({@code cacheDir/newrelic/sessionReplay/} once {@link #initialize(Application)} has run).
     */
    public static File getSessionReplayDataStore() {
        return sessionReplayDataStore;
    }

    /**
     * Initializes the file writer for session replay data.
     * Creates a new file and sets up the BufferedWriter.
     */
    private static void initializeFileWriter() {
        Callable<Void> initTask = () -> {
            try {
                workingSessionReplayFile = getWorkingSessionReplayFile();
                replaceWorkingSessionReplayFileWriter(workingSessionReplayFile, false);
                log.debug("Initialized session replay file: " + workingSessionReplayFile.getAbsolutePath());
            } catch (IOException e) {
                log.error("Error initializing session replay file", e);
            }
            return null;
        };

        // Execute synchronously during initialization
        try {
            initTask.call();
        } catch (Exception e) {
            log.error( "Failed to initialize file writer", e);
        }
    }

    /**
     * Adds a frame to the working session replay file.
     *
     * @param rrWebEvents The frame to add
     */
    public void addFrameToFile(List<RRWebEvent> rrWebEvents) {
        Callable<Void> fileWriteTask = new Callable<Void>() {
            @Override
            public Void call() throws Exception {
                synchronized (fileSyncLock) {
                    try {
                        if (workingSessionReplayFileWriter.get() != null) {
                            for (RRWebEvent event : rrWebEvents) {
                                workingSessionReplayFileWriter.get().write(gson.toJson(event));
                                workingSessionReplayFileWriter.get().newLine();
                            }
                        }
                        BufferedWriter currentWriter = workingSessionReplayFileWriter.get();
                        if (currentWriter != null) {
                            currentWriter.flush();
                        }
                    } catch (IOException e) {
                        log.error("Error writing " + rrWebEvents.size() + " frame event(s) to file: " + e.getMessage(), e);
                    }
                }
                return null;
            }
        };

        submitFileWriteTask(fileWriteTask);
    }

    /**
     * Adds touch data to the working session replay file.
     *
     * @param touchTracker The touch tracker containing touch data
     */
    public void  addTouchToFile(final TouchTracker touchTracker) {
        Callable<Void> fileWriteTask = new Callable<Void>() {
            @Override
            public Void call() throws Exception {
                synchronized (fileSyncLock) {
                    try {
                        if (workingSessionReplayFileWriter.get() != null) {

                            touchTracker.processTouchData().forEach(position -> {
                                try {
                                    workingSessionReplayFileWriter.get().write(gson.toJson(position));
                                    workingSessionReplayFileWriter.get().newLine();
                                } catch (IOException e) {
                                    throw new RuntimeException(e);
                                }
                            });

                        }
                        BufferedWriter currentWriter = workingSessionReplayFileWriter.get();
                        if (currentWriter != null) {
                            currentWriter.flush();
                        }
                    } catch (IOException e) {
                        log.error("Error writing touch data to file: " + e.getMessage(), e);
                    }
                }
                return null;
            }
        };

        submitFileWriteTask(fileWriteTask);
    }

    /**
     * Appends already-serialized events, one per line, to the working session replay file.
     * <p>
     * Unlike {@link #addFrameToFile}, this runs on the caller's thread and takes {@code fileSyncLock}
     * itself instead of going through {@code fileWriteExecutor}: that pool has several threads, so
     * tasks submitted to it can be reordered, and ingested events must keep the order Dart sent.
     *
     * @param lines one JSON object per element, without a trailing newline
     * @return true if every line was written; false if there is no writer (the session ended) or the write failed
     */
    public static boolean appendRawEvents(List<String> lines) {
        synchronized (fileSyncLock) {
            BufferedWriter writer = workingSessionReplayFileWriter.get();
            if (writer == null) {
                return false;
            }
            try {
                for (String line : lines) {
                    writer.write(line);
                    writer.newLine();
                }
                writer.flush();
                return true;
            } catch (IOException e) {
                log.error("Error appending " + lines.size() + " ingested event(s) to file: " + e.getMessage(), e);
                return false;
            }
        }
    }

    /**
     * Empties the working file and reopens its writer, on the calling thread.
     * <p>
     * This is synchronous on purpose. {@code onHarvest()} calls it, and {@code onHarvestFinalize()}
     * then releases the writes that were held back during the harvest (buffered frames and touches,
     * ingested events) on other threads. If the clear were queued on the file-write pool, one of those
     * writes could run first and the clear would then truncate it.
     */
    public void clearWorkingFileWhileRunningSession() {
        synchronized (fileSyncLock) {
            try {
                // Close the current writer if it exists
                closeWorkingSessionReplayFileWriter();

                // Clear the file contents by creating a new empty file
                if (workingSessionReplayFile != null && workingSessionReplayFile.exists()) {
                    // Truncate the file by creating a new FileWriter in overwrite mode
                    try (java.io.FileWriter fw = new java.io.FileWriter(workingSessionReplayFile, false)) {
                        // Writing nothing effectively clears the file
                    }
                }
                // Reinitialize the writer for new content
                if (workingSessionReplayFile != null) {
                    replaceWorkingSessionReplayFileWriter(workingSessionReplayFile, true);
                }
            } catch (IOException e) {
                log.error("Error clearing working session replay file", e);
            }
        }
    }

    /**
     * Clears the current working session replay file and creates a new one.
     * This is called on application background to ensure we start with a fresh file.
     */
    public void clearWorkingFile() {
        Callable<Void> clearFileTask = new Callable<Void>() {
            @Override
            public Void call() throws Exception {
                // Guard on the same lock as every other writer/file path so this cannot
                // close the writer out from under an in-flight frame or touch write
                // running on another pool thread.
                synchronized (fileSyncLock) {
                    try {
                        // Close the current writer and clear the reference. Clearing matters:
                        // leaving a closed writer published makes every later write fail with
                        // "Stream closed", silently ending capture for the process lifetime.
                        closeWorkingSessionReplayFileWriter();

                        // Delete the current file
                        if (workingSessionReplayFile != null && workingSessionReplayFile.exists()) {
                            boolean deleted = workingSessionReplayFile.delete();
                            if (!deleted) {
                                log.warn("Failed to delete working session replay file");
                            }
                        }

                        // Re-create the file and its writer for the current session so capture
                        // resumes when the app is foregrounded again. Nothing else re-initializes
                        // the writer: initialize() is gated by SessionReplay.isInitialized, and
                        // applicationForegrounded() is a no-op.
                        initializeFileWriter();
                    } catch (IOException e) {
                        log.error("Error clearing working session replay file", e);
                    }
                }
                return null;
            }
        };

        submitFileWriteTask(clearFileTask);
    }

    /**
     * Gets the working session replay file.
     *
     * @return The working session replay file
     * @throws IOException If file creation fails
     */
    static File getWorkingSessionReplayFile() throws IOException {
        File sessionReplayFile = new File(sessionReplayDataStore,
                String.format(Locale.getDefault(),
                        SESSION_REPLAY_FILE_MASK,
                        AgentConfiguration.getInstance().getSessionID(),
                        "tmp"));

        sessionReplayFile.getParentFile().mkdirs();
        if (!sessionReplayFile.exists()) {
            sessionReplayFile.createNewFile();
        }

        sessionReplayFile.setLastModified(System.currentTimeMillis());

        return sessionReplayFile;
    }

    static void closeWorkingSessionReplayFileWriter() throws IOException {
        BufferedWriter currentWriter = workingSessionReplayFileWriter.getAndSet(null);
        if (currentWriter != null) {
            currentWriter.flush();
            currentWriter.close();
        }
    }

    static void replaceWorkingSessionReplayFileWriter(File file, boolean append) throws IOException {
        closeWorkingSessionReplayFileWriter();
        BufferedWriter newWriter = null;
        try {
            newWriter = new BufferedWriter(new java.io.FileWriter(file, append));
            workingSessionReplayFileWriter.set(newWriter);
        } catch (IOException e) {
            if (newWriter != null) {
                try {
                    newWriter.close();
                } catch (IOException closeException) {
                    log.error("Error closing newly created session replay file writer", closeException);
                }
            }
            throw e;
        }
    }

    /**
     * Submits a file write task to be executed asynchronously.
     *
     * @param task The task to submit
     */
    private static void submitFileWriteTask(Callable<Void> task) {
        try {
            fileWriteExecutor.submit(task);
        } catch (Exception e) {
            log.error("Failed to submit file write task", e);
        }
    }

    /**
     * Reads all events from the working session replay file as a JsonArray.
     * Each line in the file is treated as a separate JSON object.
     * This method synchronizes on fileSyncLock to ensure all pending writes complete before reading.
     *
     * @return JsonArray of events, or empty JsonArray if file doesn't exist or is empty
     */
    public static JsonArray readEventsAsJsonArray() {
        JsonArray jsonArray = new JsonArray();

        if (workingSessionReplayFile == null || !workingSessionReplayFile.exists()) {
            log.debug("Session replay file does not exist or is not initialized");
            return jsonArray;
        }

        // Synchronize on fileSyncLock to ensure all pending writes complete
        synchronized (fileSyncLock) {
            try (BufferedReader reader = new BufferedReader(new FileReader(workingSessionReplayFile))) {
                String line;

                while ((line = reader.readLine()) != null) {
                    if (line.trim().isEmpty()) {
                        continue; // Skip empty lines
                    }

                    try {
                        // Parse each line as a JSON object and add to array
                        JsonObject jsonObject = JsonParser.parseString(line).getAsJsonObject();
                        jsonArray.add(jsonObject);

                    } catch (Exception e) {
                        log.warn("Failed to parse event JSON from file: " + line);
                        // Continue reading remaining lines
                    }
                }

                log.debug("Successfully read " + jsonArray.size() + " events from session replay file as JsonArray");

            } catch (IOException e) {
                log.error("Error reading session replay file: " + (workingSessionReplayFile != null ? workingSessionReplayFile.getAbsolutePath() : "unknown"), e);
            }
        }

        return jsonArray;
    }

    /**
     * Prunes events older than the specified threshold from the session replay file.
     * Only keeps events with timestamp >= (currentTime - thresholdMs).
     * This method is used for ERROR mode sliding window (15-second buffer).
     *
     * @param thresholdMs The time threshold in milliseconds (e.g., 15000 for 15 seconds)
     */
    public static void pruneEventsOlderThan(long thresholdMs) {
        pruneEventsOlderThan(thresholdMs, false, () -> true);
    }

    /**
     * Prunes the working file for the ERROR mode sliding window.
     * <p>
     * With {@code keepFromLastMeta} the window is cut at a Meta instead of at the exact age: it starts
     * at the last Meta at or before the cutoff, so it can reach back past the cutoff but always opens
     * on a Meta and its FullSnapshot. Use it for events captured outside the agent, whose snapshots
     * come on their own clock and not on the sliding window's tick. See {@link SessionReplayWindow}.
     *
     * The prune runs later on the file-write pool, so {@code shouldPrune} is asked again once the task
     * holds the file lock. A prune whose window has ended in the meantime leaves the file alone.
     *
     * @param thresholdMs      The time threshold in milliseconds (e.g., 15000 for 15 seconds)
     * @param keepFromLastMeta true to start the kept window at a Meta rather than at the cutoff
     * @param shouldPrune      asked under the file lock; false skips the prune
     */
    public static void pruneEventsOlderThan(long thresholdMs, boolean keepFromLastMeta, BooleanSupplier shouldPrune) {
        Callable<Void> pruneTask = new Callable<Void>() {
            @Override
            public Void call() throws Exception {
                synchronized (fileSyncLock) {
                    try {
                        if (!shouldPrune.getAsBoolean()) {
                            log.debug("Session replay window is no longer active, skipping prune");
                            return null;
                        }

                        if (workingSessionReplayFile == null || !workingSessionReplayFile.exists()) {
                            log.debug("Session replay file does not exist, nothing to prune");
                            return null;
                        }

                        long currentTimeMs = System.currentTimeMillis();
                        long cutoffTimeMs = currentTimeMs - thresholdMs;

                        // Read all events from file
                        JsonArray allEvents = new JsonArray();
                        try (BufferedReader reader = new BufferedReader(new FileReader(workingSessionReplayFile))) {
                            String line;
                            while ((line = reader.readLine()) != null) {
                                if (line.trim().isEmpty()) {
                                    continue;
                                }
                                try {
                                    JsonObject jsonObject = JsonParser.parseString(line).getAsJsonObject();
                                    allEvents.add(jsonObject);
                                } catch (Exception e) {
                                    log.warn("Failed to parse event JSON during pruning: " + line);
                                }
                            }
                        }

                        // Filter events to keep only those within the threshold
                        JsonArray recentEvents;
                        if (keepFromLastMeta) {
                            recentEvents = SessionReplayWindow.keepFromLastMeta(allEvents, cutoffTimeMs);
                        } else {
                            recentEvents = new JsonArray();
                            for (int i = 0; i < allEvents.size(); i++) {
                                JsonObject event = allEvents.get(i).getAsJsonObject();
                                try {
                                    if (event.has("timestamp")) {
                                        long eventTimestamp = event.get("timestamp").getAsLong();
                                        if (eventTimestamp >= cutoffTimeMs) {
                                            recentEvents.add(event);
                                        }
                                    } else {
                                        // Keep events without timestamp (shouldn't happen but be safe)
                                        recentEvents.add(event);
                                    }
                                } catch (Exception e) {
                                    log.warn("Error filtering event during pruning, keeping event anyway");
                                    recentEvents.add(event);
                                }
                            }
                        }

                        if (recentEvents.size() == allEvents.size()) {
                            log.debug("Pruning: no old events to remove, kept " + recentEvents.size() + " events");
                            return null;
                        }

                        log.debug("Pruning: removed " + (allEvents.size() - recentEvents.size()) + " old events, kept " + recentEvents.size() + " recent events");

                        // Close current writer before rewriting file
                        closeWorkingSessionReplayFileWriter();

                        // Rewrite file with only recent events
                        try (BufferedWriter writer = new BufferedWriter(new java.io.FileWriter(workingSessionReplayFile, false))) {
                            for (int i = 0; i < recentEvents.size(); i++) {
                                writer.write(gson.toJson(recentEvents.get(i)));
                                writer.newLine();
                            }
                            writer.flush();
                        }

                        // Reinitialize the writer for new content
                        replaceWorkingSessionReplayFileWriter(workingSessionReplayFile, true);
                        log.debug("Successfully pruned events older than " + thresholdMs + "ms");

                    } catch (IOException e) {
                        log.error("Error during pruning of session replay file", e);
                    }
                }
                return null;
            }
        };

        submitFileWriteTask(pruneTask);
    }

    /**
     * Shuts down the file write executor.
     * Should be called during cleanup.
     */
    public static void shutdown() {
        try {
            // Close the current writer and clear the reference. Uses getAndSet(null) so the
            // reference is cleared even if flush()/close() throws — otherwise a failed close
            // would leave a dead writer published for the next session to write into.
            closeWorkingSessionReplayFileWriter();
        } catch (Exception e) {
            log.error("Error during shutdown", e);
        }
    }
}