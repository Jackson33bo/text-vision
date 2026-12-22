package app.buddy.assistant;

import android.content.Context;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/** Direct vision-model calls for VisionEngine. Uses existing provider config/keys. */
final class VisionClient {
    static final class Result {
        final boolean ok;
        final String text;
        final String error;
        final String provider;
        final String model;
        final String api;

        Result(boolean ok, String text, String error, String provider, String model, String api) {
            this.ok = ok;
            this.text = text == null ? "" : text.trim();
            this.error = error == null ? "" : error.trim();
            this.provider = provider == null ? "" : provider;
            this.model = model == null ? "" : model;
            this.api = api == null ? "" : api;
        }

        static Result err(String e, String provider, String model, String api) {
            return new Result(false, "", e, provider, model, api);
        }
    }

    static final class Target {
        final Providers.P provider;
        final String model;
        final String api;
        final boolean imageCapable;

        Target(Providers.P provider, String model, String api, boolean imageCapable) {
            this.provider = provider;
            this.model = model;
            this.api = api;
            this.imageCapable = imageCapable;
        }
    }

    private VisionClient() {}

    static Target resolve(Context c) {
        String selectedModel = Prefs.visionModel(c);
        String pid = Prefs.visionProvider(c);
        if (pid != null && !pid.trim().isEmpty()) {
            Providers.P selected = Providers.find(pid.trim());
            if (selected == null) return null;
            String model = selectedModel == null ? "" : selectedModel.trim();
            if (model.isEmpty()) model = pickImageModel(selected, null);
            if (model.isEmpty()) model = selected.defaultModel();
            boolean declared = supportsImage(selected, model);
            // Manual selection: allow user-selected model to be tested/used even if metadata lacks image flag.
            boolean capable = declared || !model.isEmpty();
            return new Target(selected, model, chooseApi(selected), capable);
        }
        // Auto: first enabled provider with an image-capable model declared by metadata.
        for (Providers.P p : Providers.all()) {
            if (p == null || p.off) continue;
            String m = pickImageModel(p, null);
            if (m != null) return new Target(p, m, chooseApi(p), true);
        }
        return null;
    }

    private static Target targetFor(Providers.P p, String model) {
        boolean image = supportsImage(p, model);
        String api = chooseApi(p);
        return new Target(p, model == null ? "" : model, api, image);
    }

    private static Target targetFor(Providers.P p, String model, boolean image) {
        String api = chooseApi(p);
        return new Target(p, model == null ? "" : model, api, image);
    }

    static String chooseApi(Providers.P p) {
        if (p == null) return "chat";
        if (!p.openai.isEmpty()) return "chat"; // most compatible for image data URLs
        if (!p.anthropic.isEmpty()) return "messages";
        return "chat";
    }

    static boolean supportsImage(Providers.P p, String model) {
        if (p == null || model == null || model.trim().isEmpty()) return false;
        JSONObject info = p.modelInfo(model);
        if (info != null && info.optBoolean("image")) return true;
        // Known-safe local heuristic: only trust explicit metadata; no guessing.
        return false;
    }

    private static String pickImageModel(Providers.P p, String preferred) {
        if (preferred != null && !preferred.trim().isEmpty()) {
            if (supportsImage(p, preferred.trim())) return preferred.trim();
        }
        // Prefer explicitly marked image models.
        JSONArray models = p.offered();
        for (int i = 0; i < models.length(); i++) {
            JSONObject m = models.optJSONObject(i);
            if (m != null && m.optBoolean("image")) return m.optString("id");
        }
        // Some providers (OpenAI/Anthropic official) may omit image flag in metadata; allow known official hosts only when model id clearly indicates vision-capable family is unknown? No guessing.
        return null;
    }

    static Result describe(Context c, byte[] jpeg, String prompt) {
        Target t = resolve(c);
        if (t == null) return Result.err("No hay proveedor visual configurado/compatible con imágenes.", "", "", "");
        if (t.provider == null) return Result.err("Proveedor visual no encontrado.", "", t.model, t.api);
        if (t.provider.off) return Result.err("El proveedor visual está desactivado.", t.provider.name, t.model, t.api);
        if (t.model == null || t.model.trim().isEmpty()) return Result.err("No hay modelo visual seleccionado.", t.provider.name, "", t.api);
        // If metadata does not declare image support, we still allow a manual test/request.
        // The provider/API will reject incompatible models; we surface that error.
        String key = Secrets.get(c, Providers.secretName(t.provider.id));
        if (key == null) key = "";
        if (key.trim().isEmpty() && !t.provider.local()) {
            return Result.err("El proveedor visual no tiene clave configurada.", t.provider.name, t.model, t.api);
        }
        try {
            if ("messages".equals(t.api)) return callAnthropic(t, key, jpeg, prompt);
            return callOpenAiChat(t, key, jpeg, prompt);
        } catch (Exception e) {
            return Result.err(String.valueOf(e.getMessage()), t.provider.name, t.model, t.api);
        }
    }

    private static Result callOpenAiChat(Target t, String key, byte[] jpeg, String prompt) throws Exception {
        String base = trim(t.provider.openai);
        if (base.isEmpty()) return Result.err("El proveedor no tiene endpoint OpenAI-compatible.", t.provider.name, t.model, t.api);
        String url = base + "/chat/completions";
        String dataUrl = "data:image/jpeg;base64," + Base64.encodeToString(jpeg, Base64.NO_WRAP);
        JSONArray content = new JSONArray()
                .put(new JSONObject().put("type", "text").put("text", prompt))
                .put(new JSONObject().put("type", "image_url").put("image_url", new JSONObject().put("url", dataUrl)));
        JSONObject body = new JSONObject()
                .put("model", t.model)
                .put("temperature", 0.2)
                .put("max_tokens", 700)
                .put("messages", new JSONArray().put(new JSONObject().put("role", "user").put("content", content)));
        JSONObject res = postJson(url, key, false, body);
        if (res.optBoolean("_error")) return Result.err(res.optString("_message"), t.provider.name, t.model, "chat");
        JSONArray choices = res.optJSONArray("choices");
        JSONObject msg = choices != null && choices.length() > 0 ? choices.optJSONObject(0).optJSONObject("message") : null;
        String text = extractText(msg == null ? null : msg.opt("content"));
        if (text.isEmpty()) text = extractText(res.opt("output_text"));
        if (text.isEmpty()) return Result.err("La respuesta del modelo visual no contenía texto.", t.provider.name, t.model, "chat");
        return new Result(true, text, "", t.provider.name, t.model, "chat");
    }

    private static Result callAnthropic(Target t, String key, byte[] jpeg, String prompt) throws Exception {
        String base = trim(t.provider.anthropic);
        if (base.isEmpty()) return Result.err("El proveedor no tiene endpoint Anthropic.", t.provider.name, t.model, t.api);
        String url = base + "/v1/messages";
        JSONArray content = new JSONArray()
                .put(new JSONObject().put("type", "image").put("source", new JSONObject()
                        .put("type", "base64").put("media_type", "image/jpeg")
                        .put("data", Base64.encodeToString(jpeg, Base64.NO_WRAP))))
                .put(new JSONObject().put("type", "text").put("text", prompt));
        JSONObject body = new JSONObject()
                .put("model", t.model)
                .put("max_tokens", 700)
                .put("messages", new JSONArray().put(new JSONObject().put("role", "user").put("content", content)));
        JSONObject res = postJson(url, key, true, body);
        if (res.optBoolean("_error")) return Result.err(res.optString("_message"), t.provider.name, t.model, "messages");
        String text = extractAnthropicText(res.optJSONArray("content"));
        if (text.isEmpty()) return Result.err("La respuesta del modelo visual no contenía texto.", t.provider.name, t.model, "messages");
        return new Result(true, text, "", t.provider.name, t.model, "messages");
    }

    private static String extractAnthropicText(JSONArray content) {
        if (content == null) return "";
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < content.length(); i++) {
            JSONObject p = content.optJSONObject(i);
            if (p == null) continue;
            if ("text".equals(p.optString("type"))) {
                String t = p.optString("text", "");
                if (!t.isEmpty()) {
                    if (b.length() > 0) b.append('\n');
                    b.append(t.trim());
                }
            }
        }
        return b.toString();
    }

    private static String extractText(Object content) {
        if (content == null) return "";
        if (content instanceof String) return ((String) content).trim();
        if (content instanceof JSONArray) {
            StringBuilder b = new StringBuilder();
            JSONArray a = (JSONArray) content;
            for (int i = 0; i < a.length(); i++) {
                Object it = a.opt(i);
                if (it instanceof String) {
                    if (b.length() > 0) b.append('\n');
                    b.append(((String) it).trim());
                } else if (it instanceof JSONObject) {
                    JSONObject o = (JSONObject) it;
                    String t = o.optString("text", o.optString("content", ""));
                    if (t.isEmpty() && o.has("text") && o.opt("text") instanceof JSONObject) {
                        t = ((JSONObject) o.opt("text")).optString("value", "");
                    }
                    if (!t.isEmpty()) {
                        if (b.length() > 0) b.append('\n');
                        b.append(t.trim());
                    }
                }
            }
            return b.toString();
        }
        return String.valueOf(content).trim();
    }

    private static JSONObject postJson(String url, String key, boolean anthropic, JSONObject body) {
        HttpURLConnection con = null;
        try {
            con = (HttpURLConnection) new URL(url).openConnection();
            con.setConnectTimeout(15000);
            con.setReadTimeout(45000);
            con.setRequestMethod("POST");
            con.setDoOutput(true);
            con.setRequestProperty("Content-Type", "application/json");
            if (anthropic) {
                con.setRequestProperty("anthropic-version", "2023-06-01");
                if (Relay.xApiKey(true, url)) con.setRequestProperty("x-api-key", key);
                else if (key != null && !key.isEmpty()) con.setRequestProperty("Authorization", "Bearer " + key);
            } else {
                if (key != null && !key.isEmpty()) con.setRequestProperty("Authorization", "Bearer " + key);
            }
            byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
            OutputStream os = con.getOutputStream();
            os.write(bytes);
            os.close();
            int code = con.getResponseCode();
            InputStream is = code >= 400 ? con.getErrorStream() : con.getInputStream();
            String text = readAll(is);
            if (code < 200 || code >= 300) {
                String msg = Relay.errorText(text);
                if (msg.isEmpty()) msg = "HTTP " + code;
                JSONObject err = new JSONObject();
                err.put("_error", true);
                err.put("_message", msg);
                return err;
            }
            return new JSONObject(text);
        } catch (Exception e) {
            try {
                JSONObject err = new JSONObject();
                err.put("_error", true);
                err.put("_message", String.valueOf(e.getMessage()));
                return err;
            } catch (Exception ignored) {
                return new JSONObject();
            }
        } finally {
            if (con != null) try { con.disconnect(); } catch (Exception ignored) {}
        }
    }

    private static String readAll(InputStream is) throws Exception {
        if (is == null) return "";
        BufferedInputStream in = new BufferedInputStream(is);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        int total = 0;
        while ((n = in.read(buf)) >= 0) {
            out.write(buf, 0, n);
            total += n;
            if (total > 300000) break; // safety cap
        }
        try { in.close(); } catch (Exception ignored) {}
        return out.toString("UTF-8");
    }

    private static String trim(String b) {
        return b == null ? "" : b.replaceAll("/+$", "");
    }
}
