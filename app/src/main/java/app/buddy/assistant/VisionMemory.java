package app.buddy.assistant;

import android.os.SystemClock;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Temporal visual memory: latest screen understanding for Buddy's text-only main model. */
final class VisionMemory {
    static final class Snapshot {
        final long atMs;
        final long ageMs;
        final String app;
        final String description;
        final String elements;
        final String changes;
        final String source;
        final int frameW;
        final int frameH;
        final boolean stale;

        Snapshot(long atMs, long ageMs, String app, String description, String elements, String changes,
                 String source, int frameW, int frameH, boolean stale) {
            this.atMs = atMs;
            this.ageMs = ageMs;
            this.app = app == null ? "" : app;
            this.description = description == null ? "" : description;
            this.elements = elements == null ? "" : elements;
            this.changes = changes == null ? "" : changes;
            this.source = source == null ? "" : source;
            this.frameW = frameW;
            this.frameH = frameH;
            this.stale = stale;
        }

        boolean hasDescription() {
            return !description.trim().isEmpty();
        }
    }

    private static final Object LOCK = new Object();
    private static long at;
    private static String app = "";
    private static String description = "";
    private static String elements = "";
    private static String source = "";
    private static int frameW;
    private static int frameH;
    private static final ArrayList<String> changes = new ArrayList<>();
    private static String lastFingerprint = "";

    private VisionMemory() {}

    static void clear() {
        synchronized (LOCK) {
            at = 0;
            app = "";
            description = "";
            elements = "";
            source = "";
            frameW = 0;
            frameH = 0;
            changes.clear();
            lastFingerprint = "";
        }
    }

    static void update(String appName, String desc, String elems, String change, String src, int w, int h, String fingerprint) {
        synchronized (LOCK) {
            app = safe(appName);
            description = safe(desc);
            elements = safe(elems);
            source = safe(src);
            frameW = w;
            frameH = h;
            at = SystemClock.elapsedRealtime();
            if (fingerprint != null && !fingerprint.isEmpty()) lastFingerprint = fingerprint;
            String c = safe(change);
            if (!c.isEmpty()) {
                if (changes.isEmpty() || !changes.get(changes.size() - 1).equals(c)) {
                    changes.add(c);
                    while (changes.size() > 6) changes.remove(0);
                }
            }
        }
    }

    static Snapshot get() {
        synchronized (LOCK) {
            long age = at > 0 ? Math.max(0, SystemClock.elapsedRealtime() - at) : -1;
            boolean stale = at <= 0 || age > 20000;
            StringBuilder ch = new StringBuilder();
            int start = Math.max(0, changes.size() - 4);
            for (int i = start; i < changes.size(); i++) {
                if (ch.length() > 0) ch.append(" | ");
                ch.append(changes.get(i));
            }
            return new Snapshot(at, age, app, description, elements, ch.toString(), source, frameW, frameH, stale);
        }
    }

    static String lastFingerprint() {
        synchronized (LOCK) { return lastFingerprint; }
    }

    static String promptBlock(int maxChars) {
        Snapshot s = get();
        if (!s.hasDescription()) return "";
        StringBuilder b = new StringBuilder();
        b.append("[VISIÓN DE PANTALLA - contexto visual en tiempo real]\n");
        if (!s.app.isEmpty()) b.append("Aplicación/pantalla: ").append(s.app).append('\n');
        if (s.frameW > 0 && s.frameH > 0) b.append("Resolución pantalla: ").append(s.frameW).append('x').append(s.frameH).append(" px\n");
        b.append("Actualización: hace ").append(s.ageMs < 0 ? "?" : String.valueOf(s.ageMs)).append(" ms");
        if (s.stale) b.append(" (puede estar desactualizada)");
        b.append('\n');
        if (!s.source.isEmpty()) b.append("Fuente: ").append(s.source).append('\n');
        if (!s.changes.isEmpty()) b.append("Cambios recientes: ").append(s.changes).append('\n');
        if (!s.elements.isEmpty()) b.append("Elementos/UI detectados: ").append(trim(s.elements, 700)).append('\n');
        b.append("Descripción visual: ").append(trim(s.description, Math.max(300, maxChars - b.length() - 40))).append('\n');
        b.append("Usa esta descripción como la visión actual de Buddy. Si necesitas precisión de controles, usa read_screen. Si necesitas confirmar una imagen/canvas, usa screenshot o pide una nueva captura.");
        String out = b.toString();
        return out.length() > maxChars ? out.substring(0, maxChars) + "…" : out;
    }

    static String statusLine() {
        Snapshot s = get();
        if (!s.hasDescription()) return "Sin descripción visual todavía.";
        return (s.stale ? "Desactualizada" : "Actualizada") + " (" + s.ageMs + " ms), fuente=" + s.source
                + (s.app.isEmpty() ? "" : ", app=" + s.app);
    }

    private static String trim(String s, int max) {
        if (s == null) return "";
        String t = s.trim();
        if (t.length() <= max) return t;
        return t.substring(0, Math.max(0, max - 1)).trim() + "…";
    }

    private static String safe(String s) {
        return s == null ? "" : s.trim();
    }
}
