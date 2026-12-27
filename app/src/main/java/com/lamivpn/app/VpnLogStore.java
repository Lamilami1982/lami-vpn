package com.lamivpn.app;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

public class VpnLogStore {
    public interface Listener {
        void onLogAdded(String line);
        void onLogsCleared();
    }

    private static final int MAX_LINES = 250;
    private static final List<String> LINES = new ArrayList<>();
    private static final List<Listener> LISTENERS = new ArrayList<>();
    private static final SimpleDateFormat TIME_FMT = new SimpleDateFormat("HH:mm:ss", Locale.US);

    public static synchronized void add(String message) {
        String entry = "[" + TIME_FMT.format(new Date()) + "] " + message;
        if (LINES.size() >= MAX_LINES) {
            LINES.remove(0);
        }
        LINES.add(entry);
        for (Listener l : new ArrayList<>(LISTENERS)) {
            l.onLogAdded(entry);
        }
    }

    public static synchronized List<String> snapshot() {
        return new ArrayList<>(LINES);
    }

    public static synchronized String asText() {
        StringBuilder sb = new StringBuilder();
        for (String line : LINES) {
            sb.append(line).append('\n');
        }
        return sb.toString();
    }

    public static synchronized void clear() {
        LINES.clear();
        for (Listener l : new ArrayList<>(LISTENERS)) {
            l.onLogsCleared();
        }
    }

    public static synchronized void addListener(Listener listener) {
        if (!LISTENERS.contains(listener)) {
            LISTENERS.add(listener);
        }
    }

    public static synchronized void removeListener(Listener listener) {
        LISTENERS.remove(listener);
    }
}
