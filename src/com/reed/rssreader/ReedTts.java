package com.reed.rssreader;

import android.content.Context;
import android.os.Bundle;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Lightweight offline Read-Aloud engine built on Android's native TextToSpeech.
 * Speaks article paragraphs sequentially, supports pause/resume/skip/speed control,
 * and pushes state updates back to the WebView UI for live paragraph highlighting.
 */
public final class ReedTts {

    private final MainActivity activity;
    private TextToSpeech tts;
    private volatile boolean initialized = false;
    private volatile boolean initializing = false;
    private volatile boolean active = false;
    private volatile boolean paused = false;
    private volatile float rate = 1.0f;
    private volatile int currentIndex = 0;
    private volatile int sessionGen = 0;

    private final List<String> paragraphs = new ArrayList<>();

    public ReedTts(MainActivity activity) {
        this.activity = activity;
    }

    public boolean isSpeaking() {
        return active && !paused;
    }

    public boolean isActive() {
        return active;
    }

    public synchronized void start(String paragraphsJson, int startIndex, float initialRate) {
        paragraphs.clear();
        try {
            JSONArray arr = new JSONArray(paragraphsJson);
            for (int i = 0; i < arr.length(); i++) {
                String p = arr.optString(i, "").trim();
                if (!p.isEmpty()) {
                    paragraphs.add(p);
                }
            }
        } catch (Exception ignored) {}

        if (paragraphs.isEmpty()) {
            emitState("error", 0, 0, "Nothing readable to speak");
            return;
        }

        rate = clampRate(initialRate);
        currentIndex = Math.max(0, Math.min(startIndex, paragraphs.size() - 1));
        active = true;
        paused = false;
        final int gen = ++sessionGen;

        if (initialized && tts != null) {
            speakCurrent(gen);
            return;
        }

        emitState("loading", currentIndex, paragraphs.size(), "");
        if (!initializing) {
            initializing = true;
            tts = new TextToSpeech(activity.getApplicationContext(), status -> {
                initializing = false;
                if (status == TextToSpeech.SUCCESS && tts != null) {
                    int langRes = tts.setLanguage(Locale.getDefault());
                    if (langRes == TextToSpeech.LANG_MISSING_DATA || langRes == TextToSpeech.LANG_NOT_SUPPORTED) {
                        tts.setLanguage(Locale.US);
                    }
                    tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                        @Override
                        public void onStart(String utteranceId) {
                            int[] parsed = parseUtterance(utteranceId);
                            if (parsed[0] != sessionGen || !active || paused) return;
                            currentIndex = parsed[1];
                            emitState("playing", currentIndex, paragraphs.size(), "");
                        }

                        @Override
                        public void onDone(String utteranceId) {
                            int[] parsed = parseUtterance(utteranceId);
                            if (parsed[0] != sessionGen || !active || paused) return;
                            int next = parsed[1] + 1;
                            if (next < paragraphs.size()) {
                                currentIndex = next;
                                speakCurrent(parsed[0]);
                            } else {
                                active = false;
                                paused = false;
                                currentIndex = 0;
                                emitState("ended", 0, paragraphs.size(), "");
                            }
                        }

                        @Override
                        public void onError(String utteranceId) {
                            int[] parsed = parseUtterance(utteranceId);
                            if (parsed[0] != sessionGen || !active || paused) return;
                            int next = parsed[1] + 1;
                            if (next < paragraphs.size()) {
                                currentIndex = next;
                                speakCurrent(parsed[0]);
                            } else {
                                active = false;
                                paused = false;
                                emitState("error", currentIndex, paragraphs.size(), "Speech playback error");
                            }
                        }
                    });
                    initialized = true;
                    synchronized (ReedTts.this) {
                        if (active && !paused && gen == sessionGen) {
                            speakCurrent(gen);
                        }
                    }
                } else {
                    active = false;
                    paused = false;
                    emitState("error", 0, paragraphs.size(), "Text-to-Speech unavailable on this device");
                }
            });
        }
    }

    public synchronized void pause() {
        if (!active) return;
        paused = true;
        sessionGen++;
        if (tts != null && initialized) {
            tts.stop();
        }
        emitState("paused", currentIndex, paragraphs.size(), "");
    }

    public synchronized void resume() {
        if (!active || paragraphs.isEmpty()) return;
        paused = false;
        final int gen = ++sessionGen;
        if (initialized && tts != null) {
            speakCurrent(gen);
        }
    }

    public synchronized void skip(int delta) {
        if (!active || paragraphs.isEmpty()) return;
        int target = Math.max(0, Math.min(currentIndex + delta, paragraphs.size() - 1));
        currentIndex = target;
        final int gen = ++sessionGen;
        if (!paused && initialized && tts != null) {
            speakCurrent(gen);
        } else {
            emitState("paused", currentIndex, paragraphs.size(), "");
        }
    }

    public synchronized void setRate(float newRate) {
        rate = clampRate(newRate);
        if (active && !paused && initialized && tts != null) {
            final int gen = ++sessionGen;
            speakCurrent(gen);
        } else {
            emitState(paused ? "paused" : (active ? "playing" : "stopped"), currentIndex, paragraphs.size(), "");
        }
    }

    public synchronized void stop() {
        active = false;
        paused = false;
        sessionGen++;
        int total = paragraphs.size();
        currentIndex = 0;
        if (tts != null && initialized) {
            tts.stop();
        }
        emitState("stopped", 0, total, "");
    }

    public synchronized void shutdown() {
        active = false;
        paused = false;
        sessionGen++;
        if (tts != null) {
            try {
                tts.stop();
                tts.shutdown();
            } catch (Exception ignored) {}
            tts = null;
        }
        initialized = false;
    }

    private void speakCurrent(int gen) {
        if (tts == null || !initialized) return;
        if (currentIndex < 0 || currentIndex >= paragraphs.size()) {
            stop();
            return;
        }
        String text = paragraphs.get(currentIndex);
        tts.setSpeechRate(rate);
        Bundle params = new Bundle();
        params.putString(TextToSpeech.Engine.KEY_PARAM_UTTERANCE_ID, gen + ":" + currentIndex);
        tts.speak(text, TextToSpeech.QUEUE_FLUSH, params, gen + ":" + currentIndex);
        emitState("playing", currentIndex, paragraphs.size(), "");
    }

    private static int[] parseUtterance(String id) {
        if (id == null) return new int[]{-1, 0};
        try {
            String[] parts = id.split(":");
            if (parts.length == 2) {
                return new int[]{Integer.parseInt(parts[0]), Integer.parseInt(parts[1])};
            }
        } catch (Exception ignored) {}
        return new int[]{-1, 0};
    }

    private static float clampRate(float r) {
        if (Float.isNaN(r) || r <= 0f) return 1.0f;
        return Math.max(0.75f, Math.min(2.25f, r));
    }

    private void emitState(String state, int index, int total, String error) {
        try {
            JSONObject obj = new JSONObject();
            obj.put("state", state);
            obj.put("index", index);
            obj.put("total", total);
            obj.put("rate", rate);
            obj.put("error", error != null ? error : "");
            activity.evalJs("window.__reedTtsEvent && window.__reedTtsEvent(" + obj.toString() + ");");
        } catch (Exception ignored) {}
    }
}
