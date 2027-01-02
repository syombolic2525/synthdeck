package com.xperia64.timidityae;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.util.Log;

import com.xperia64.timidityae.util.AppBroadcast;
import com.xperia64.timidityae.util.Constants;
import com.xperia64.timidityae.util.MusicDocument;
import com.xperia64.timidityae.util.SettingsStorage;
import com.xperia64.timidityae.util.SongMixPresetStore;
import com.xperia64.timidityae.util.WavSaver;
import com.xperia64.timidityae.util.WavWriter;

import java.io.File;
import java.io.IOException;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Coordinates single-track and current-track WAV export sessions on behalf of {@link MusicService}.
 *
 * <p>Isolates export destination staging, SAF commit I/O, active export URI tracking,
 * and mixer-snapshot handoff from the playback service.</p>
 */
final class WavExportCoordinator {
    private static final String TAG = "WavExportCoordinator";

    interface Host {
        Context appContext();
        File cacheDir();
        boolean isServiceDestroyed();
        boolean isBreakLoops();
        void setBreakLoops(boolean breakLoops);
        long currentGeneration();
        long nextGeneration();
        void submitWorker(Runnable task);
        void postUi(Runnable task);
        Uri resolveSafFallback(String path);
        String baseName(String path);
        void beginStartupPresetApply(String defPresetPath, SongMixPresetStore.SongMixPreset mixPreset, long gen);
        boolean isReloadRunning();
        void onCurrentExportBeforeStart();
        void onCurrentExportFinished(long gen);
    }

    private final AtomicReference<String> activeExportUri = new AtomicReference<>();

    String getActiveExportUri() {
        return activeExportUri.get();
    }

    /** Returns true if a cancel request with {@code canceledUri} applies to the active export (or has no URI filter). */
    boolean matchesStopRequest(String canceledUri) {
        return canceledUri == null || canceledUri.equals(activeExportUri.get());
    }

    /** Notifies UI that an in-flight export was interrupted (e.g. by stop/destroy) and clears tracking. */
    void notifyInterruptedIfActive(Context ctx) {
        String uri = activeExportUri.getAndSet(null);
        if (uri == null) return;
        if (ctx != null) {
            sendExportFinished(ctx, uri, true);
        }
    }

    /** Clears active URI only if no newer export replaced it. */
    void clearIfMatches(String uri) {
        if (uri != null) {
            activeExportUri.compareAndSet(uri, null);
        }
    }

    void startNewExport(Intent intent, Host host) {
        final String input = intent.getStringExtra(Constants.msrv_infile);
        final String output = intent.getStringExtra(Constants.msrv_outfile);
        final String outputUri = intent.getStringExtra(Constants.msrv_outuri);
        final Boolean targetHadContent = intent.hasExtra("exportTargetHadContent")
                ? intent.getBooleanExtra("exportTargetHadContent", false) : null;
        final boolean hasSnapshot = intent.getBooleanExtra("exportHasMixerSnapshot",
                intent.hasExtra("exportSoloMask") || intent.hasExtra("exportMuteMask"));
        final long soloMask = intent.getLongExtra("exportSoloMask", 0L);
        final long muteMask = intent.getLongExtra("exportMuteMask", 0L);

        Log.i(TAG, "WAV export write_new: snapshot=" + hasSnapshot
                + " soloMask=" + Long.toHexString(soloMask)
                + " muteMask=" + Long.toHexString(muteMask));
        activeExportUri.set(outputUri);
        final long exportGen = host.nextGeneration();
        host.submitWorker(() -> {
            boolean startedExport = false;
            WavWriter writer = null;
            String resolvedInput = null;
            try {
                JNIHandler.waitForStop();
                if (exportGen != host.currentGeneration()) return;
                resolvedInput = resolveAndPrepareInput(host, input);
                if (exportGen != host.currentGeneration()) return;
                writer = resolvedInput == null ? null
                        : prepareWaveOutput(host, exportGen, output, outputUri, targetHadContent);
                if (writer != null) {
                    if (exportGen != host.currentGeneration()) {
                        JNIHandler.wavOutput.abortIfCurrent(writer);
                        writer = null;
                        return;
                    }
                    host.setBreakLoops(false);
                    JNIHandler.setPendingExportMixerSnapshot(hasSnapshot
                            ? new JNIHandler.ExportMixerSnapshot(true, soloMask, muteMask)
                            : null);
                    if (JNIHandler.play(resolvedInput, new File(resolvedInput).exists(), true) != 0) {
                        JNIHandler.wavOutput.abortIfCurrent(writer);
                        writer = null;
                    } else {
                        startedExport = true;
                    }
                }
            } finally {
                if (!startedExport) {
                    if (writer != null) JNIHandler.wavOutput.abortIfCurrent(writer);
                    finishNewExport(host, exportGen, outputUri, true);
                }
            }
            if (!startedExport) return;
            final String exportInput = resolvedInput;
            new Thread(() -> awaitNewExportCompletion(host, exportInput, outputUri, exportGen),
                    "timidity-write-new").start();
        });
    }

    private String resolveAndPrepareInput(Host host, String input) {
        if (input == null) return null;
        String resolvedInput = input;
        Context ctx = host.appContext();
        Uri docSrc = MusicDocument.source(ctx, resolvedInput);
        if (docSrc == null) {
            Uri safUri = host.resolveSafFallback(resolvedInput);
            if (safUri != null) {
                android.content.SharedPreferences.Editor ed = MusicDocument.sources(ctx).edit();
                resolvedInput = MusicDocument.register(ctx, ed, safUri, host.baseName(resolvedInput));
                ed.apply();
                docSrc = safUri;
            }
        }
        if (docSrc != null) {
            try {
                MusicDocument.prepare(ctx, docSrc, resolvedInput);
            } catch (IOException | RuntimeException e) {
                Log.w(TAG, "Cannot prepare export MIDI document; aborting instead of using stale cache", e);
                return null;
            }
        }
        return resolvedInput;
    }

    private void awaitNewExportCompletion(Host host, String exportInput, String outputUri, long exportGen) {
        boolean finished = false;
        try {
            while (!host.isBreakLoops() && exportGen == host.currentGeneration()
                    && JNIHandler.state != JNIHandler.PlaybackState.STATE_PLAYING) {
                JNIHandler.PlaybackState st = JNIHandler.state;
                if (st == JNIHandler.PlaybackState.STATE_IDLE
                        || st == JNIHandler.PlaybackState.STATE_ERROR
                        || st == JNIHandler.PlaybackState.STATE_UNINIT
                        || st == JNIHandler.PlaybackState.STATE_STOPPING) {
                    break;
                }
                try {
                    Thread.sleep(10);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            if (!host.isBreakLoops() && exportGen == host.currentGeneration()
                    && JNIHandler.state == JNIHandler.PlaybackState.STATE_PLAYING
                    && exportInput != null
                    && (new File(exportInput + ".def.tcf").exists()
                        || new File(exportInput + ".def.tzf").exists()
                        || JNIHandler.startupMixPreset != null)) {
                final SongMixPresetStore.SongMixPreset exportMixPreset = JNIHandler.startupMixPreset;
                String suffix = choosePresetSuffix(exportInput);
                JNIHandler.shouldPlayNow = false;
                JNIHandler.currTime = 0;

                while (JNIHandler.state == JNIHandler.PlaybackState.STATE_PLAYING
                        && !host.isBreakLoops()
                        && exportGen == host.currentGeneration()
                        && !JNIHandler.startupPresetReady
                        && !JNIHandler.dataWritten) {
                    try {
                        Thread.sleep(25);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
                if (!host.isBreakLoops() && exportGen == host.currentGeneration() && JNIHandler.isActive()) {
                    final String exportDefPreset = (suffix != null) ? (exportInput + suffix) : null;
                    host.beginStartupPresetApply(exportDefPreset, exportMixPreset, exportGen);
                } else if (exportGen == host.currentGeneration()) {
                    JNIHandler.applyPendingExportMixerSnapshotIfPresent();
                    JNIHandler.shouldPlayNow = true;
                }
            }
            if (exportGen != host.currentGeneration()) return;
            JNIHandler.waitForPlaybackEnd();
            JNIHandler.waitForStop();
            if (exportGen != host.currentGeneration()) return;
            finished = true;
            finishNewExport(host, exportGen, outputUri, JNIHandler.state == JNIHandler.PlaybackState.STATE_ERROR);
        } finally {
            if (!finished) {
                finishNewExport(host, exportGen, outputUri, true);
            }
        }
    }

    private void finishNewExport(Host host, long generation, String uri, boolean error) {
        clearIfMatches(uri);
        host.postUi(() -> {
            if (host.isServiceDestroyed()) return;
            sendExportFinished(host.appContext(), uri, error);
        });
    }

    static String choosePresetSuffix(String exportInput) {
        boolean hasTcf = new File(exportInput + ".def.tcf").exists();
        boolean hasTzf = new File(exportInput + ".def.tzf").exists();
        if (hasTcf && hasTzf) {
            return SettingsStorage.compressCfg ? ".def.tzf" : ".def.tcf";
        }
        if (hasTcf) return ".def.tcf";
        if (hasTzf) return ".def.tzf";
        return null;
    }

    void startCurrentExport(Intent intent, Host host) {
        final String output = intent.getStringExtra(Constants.msrv_outfile);
        final String outputUri = intent.getStringExtra(Constants.msrv_outuri);
        final Boolean targetHadContent = intent.hasExtra("exportTargetHadContent")
                ? intent.getBooleanExtra("exportTargetHadContent", false) : null;
        final boolean hasSnapshot = intent.getBooleanExtra("exportHasMixerSnapshot",
                intent.hasExtra("exportSoloMask") || intent.hasExtra("exportMuteMask"));
        final long soloMask = intent.getLongExtra("exportSoloMask", JNIHandler.getChannelSoloMask());
        final long muteMask = intent.getLongExtra("exportMuteMask", JNIHandler.getChannelUserMuteMask());
        if (output == null && outputUri == null) return;
        Log.i(TAG, "WAV export write_curr: fluid=" + JNIHandler.isUsingFluidSynth()
                + " state=" + JNIHandler.state
                + " snapshot=" + hasSnapshot
                + " soloMask=" + Long.toHexString(soloMask)
                + " muteMask=" + Long.toHexString(muteMask));
        if (JNIHandler.isExportingWav() || host.isReloadRunning() || !JNIHandler.isActive()
                || JNIHandler.mediaBackendFormat != JNIHandler.MediaFormat.FMT_TIMIDITY) {
            sendExportFinished(host.appContext(), outputUri, true);
            return;
        }
        if (outputUri != null) {
            if (!activeExportUri.compareAndSet(null, outputUri)) {
                sendExportFinished(host.appContext(), outputUri, true);
                return;
            }
        } else if (activeExportUri.get() != null) {
            sendExportFinished(host.appContext(), null, true);
            return;
        }
        host.onCurrentExportBeforeStart();
        final long currentGen = host.nextGeneration();
        new Thread(() -> {
            boolean recorded = false;
            try {
                if (currentGen != host.currentGeneration()) return;
                boolean startedPaused = JNIHandler.state == JNIHandler.PlaybackState.STATE_PAUSED;
                JNIHandler.seekTo(0);
                JNIHandler.waitUntilReady(25);
                if (currentGen != host.currentGeneration()) return;
                if (!startedPaused || JNIHandler.state != JNIHandler.PlaybackState.STATE_PAUSED) {
                    JNIHandler.pause();
                    JNIHandler.waitUntilReady(25);
                    if (currentGen != host.currentGeneration()) return;
                }
                if (JNIHandler.state == JNIHandler.PlaybackState.STATE_PAUSED) {
                    JNIHandler.flushTrack();
                    WavWriter writer = prepareWaveOutput(host, currentGen, output, outputUri, targetHadContent);
                    if (writer != null) {
                        try {
                            if (currentGen != host.currentGeneration()
                                    || host.isServiceDestroyed()
                                    || JNIHandler.state != JNIHandler.PlaybackState.STATE_PAUSED) {
                                return;
                            }
                            if (hasSnapshot) {
                                JNIHandler.restoreChannelMuteSoloMasks(soloMask, muteMask);
                            } else {
                                JNIHandler.reapplyEffectiveMutesToEngine();
                            }
                            JNIHandler.pause();
                            JNIHandler.waitForPlaybackEnd();
                            if (currentGen != host.currentGeneration()) return;
                            recorded = writer.finishedWriting && !writer.hasFailed()
                                    && JNIHandler.state != JNIHandler.PlaybackState.STATE_ERROR;
                            if (JNIHandler.state == JNIHandler.PlaybackState.STATE_ERROR) {
                                JNIHandler.state = JNIHandler.PlaybackState.STATE_IDLE;
                            }
                        } finally {
                            JNIHandler.wavOutput.abortIfCurrent(writer);
                        }
                    }
                }
                if (currentGen != host.currentGeneration()) return;
                if (!recorded && JNIHandler.state == JNIHandler.PlaybackState.STATE_PAUSED) {
                    JNIHandler.stop();
                    JNIHandler.waitForStop();
                }
            } finally {
                // Even a pause lost or superseded while opening the output must release tracking and dismiss the progress dialog.
                final boolean failed = !recorded;
                clearIfMatches(outputUri);
                host.postUi(() -> {
                    if (host.isServiceDestroyed()) return;
                    sendExportFinished(host.appContext(), outputUri, failed);
                    if (currentGen != host.currentGeneration()) return;
                    host.onCurrentExportFinished(currentGen);
                    Intent stopUi = new Intent(Constants.ta_rec);
                    stopUi.putExtra(Constants.ta_cmd, Constants.ta_cmd_pause_stop);
                    stopUi.putExtra(Constants.ta_pause, false);
                    AppBroadcast.send(host.appContext(), stopUi);
                });
            }
        }, "timidity-write-curr").start();
    }

    private synchronized WavWriter prepareWaveOutput(Host host, long generation, String path,
                                                     String document, Boolean knownTargetHadContent) {
        try {
            Context ctx = host.appContext();
            Uri uri = document == null ? null : Uri.parse(document);
            boolean hadContent = uri != null && (knownTargetHadContent != null
                    ? knownTargetHadContent : WavSaver.hasDocumentContent(ctx, uri));
            // Probing the provider may outlive the request. Never replace a newer session.
            if (generation != host.currentGeneration() || host.isServiceDestroyed()) return null;
            boolean ready = uri == null ? path != null && JNIHandler.setupOutputFile(path)
                    : JNIHandler.setupOutputFile(new File(host.cacheDir(), "wav-export"), hadContent, file -> {
                        if (!hadContent && WavSaver.hasDocumentContent(ctx, uri)) {
                            throw new IOException("Empty WAV destination changed before commit");
                        }
                        WavDocumentCommit.write(file, mode -> ctx.getContentResolver().openOutputStream(uri, mode),
                                hadContent ? () -> ctx.getContentResolver().openInputStream(uri) : null,
                                ctx.getNoBackupFilesDir());
                    });
            return ready ? JNIHandler.wavOutput.currentWriter() : null;
        } catch (RuntimeException e) {
            Log.w(TAG, "Cannot stage export destination", e);
            return null;
        }
    }

    private static void sendExportFinished(Context ctx, String outputUri, boolean error) {
        Intent done = new Intent(Constants.ta_rec);
        done.putExtra(Constants.ta_cmd, Constants.ta_cmd_special_notification_finished);
        done.putExtra(Constants.msrv_outuri, outputUri);
        done.putExtra("exportError", error);
        AppBroadcast.send(ctx, done);
    }
}
