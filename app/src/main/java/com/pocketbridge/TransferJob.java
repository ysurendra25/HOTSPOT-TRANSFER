package com.pocketbridge;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * One transfer that TransferService runs: a send (picked files or a folder to
 * the laptop helper, the other phone, or this phone's inbox for Edge) or a
 * laptop download. It is saved as JSON in the transfer queue, so a send that
 * was stopped (Cancel, Android's time limit, the process killed) carries on:
 * finished files are marked done and never sent twice, and the receiver's
 * resumable sessions (or the download's .part manifest) hold the rest.
 */
final class TransferJob {
    static final String SEND = "send";
    static final String DOWNLOAD = "download";

    /** Where a send goes. */
    static final String TO_LAPTOP = "laptop";
    static final String TO_PEER = "peer";
    static final String TO_INBOX = "inbox";

    static final String QUEUED = "queued";
    static final String RUNNING = "running";
    /** Stopped by the system (time limit, process gone): resumes when the app opens. */
    static final String PAUSED = "paused";
    static final String DONE = "done";
    static final String FAILED = "failed";
    static final String CANCELLED = "cancelled";

    /** A batch holds at most this many small files ... */
    static final int BATCH_MAX_FILES = 500;
    /** ... and at most this many bytes, so a retry resends little. */
    static final long BATCH_MAX_BYTES = 32L * 1024 * 1024;

    static final class Item {
        String uri;
        /** "Folder/sub/a.jpg" for a folder send, "" for a picked file. */
        String relPath;
        String name;
        long size;
        long lastModified;
        boolean done;

        Item(String uri, String relPath, String name, long size, long lastModified) {
            this.uri = uri; this.relPath = relPath == null ? "" : relPath; this.name = name;
            this.size = size; this.lastModified = lastModified;
        }

        boolean resolved() { return size >= 0; }

        JSONObject toJson() throws JSONException {
            return new JSONObject().put("uri", uri).put("relPath", relPath).put("name", name == null ? "" : name)
                    .put("size", size).put("lastModified", lastModified).put("done", done);
        }

        static Item fromJson(JSONObject json) {
            Item item = new Item(json.optString("uri", ""), json.optString("relPath", ""), json.optString("name", ""),
                    json.optLong("size", -1), json.optLong("lastModified", 0));
            item.done = json.optBoolean("done", false);
            return item;
        }
    }

    /** One request to the receiver: a PBB1 batch of small files, or one file. */
    static final class Step {
        final List<Integer> items;
        final List<String> paths;
        final boolean batch;
        Step(List<Integer> items, List<String> paths, boolean batch) { this.items = items; this.paths = paths; this.batch = batch; }
    }

    String id;
    String kind;
    String target = "";
    String label = "";
    /** Receiver: base "http://host:port" and its code or token. */
    String base = "";
    String code = "";
    String token = "";
    /** Folder name for a folder send (title and chat line), else "". */
    String folder = "";
    /** Tree or document Uris whose persisted read grant this job holds. */
    final List<String> grants = new ArrayList<>();
    final List<Item> items = new ArrayList<>();
    /** Download: url, name, listed size. */
    String url = "";
    String name = "";
    long size = -1;

    volatile String state = QUEUED;
    volatile String message = "";
    long updatedAt;

    static TransferJob send(String id, String target, String label, String base, String code, String token) {
        TransferJob job = new TransferJob();
        job.id = id; job.kind = SEND; job.target = target; job.label = label == null ? "" : label;
        job.base = base == null ? "" : base; job.code = code == null ? "" : code; job.token = token == null ? "" : token;
        return job;
    }

    static TransferJob download(String id, String url, String name, long size) {
        TransferJob job = new TransferJob();
        job.id = id; job.kind = DOWNLOAD; job.url = url; job.name = name == null ? "" : name; job.size = size;
        job.label = "this phone";
        return job;
    }

    boolean isSend() { return SEND.equals(kind); }
    boolean isDownload() { return DOWNLOAD.equals(kind); }
    boolean phonePeer() { return TO_PEER.equals(target); }
    boolean active() { return QUEUED.equals(state) || RUNNING.equals(state); }
    /** Done jobs leave the queue; cancelled and failed ones stay a while for Resume / Retry. */
    boolean finished() { return DONE.equals(state); }

    /**
     * A resend of the same job (same id: same files to the same receiver) keeps
     * what the earlier attempt finished, so done files are not sent twice.
     */
    void adoptProgress(TransferJob earlier) {
        if (earlier == null || !kind.equals(earlier.kind)) return;
        java.util.Map<String, Item> before = new java.util.HashMap<>();
        for (Item item : earlier.items) before.put(item.uri + "\n" + item.relPath, item);
        for (Item item : items) {
            Item old = before.get(item.uri + "\n" + item.relPath);
            if (old == null) continue;
            item.done = old.done;
            if (!item.resolved() && old.resolved()) { item.size = old.size; item.lastModified = old.lastModified; }
            if ((item.name == null || item.name.isEmpty()) && old.name != null) item.name = old.name;
        }
    }

    /** A stable id for "these items to this receiver" (or this download), so a resend resumes. */
    static String stableId(String... parts) {
        StringBuilder key = new StringBuilder();
        for (String part : parts) key.append(part == null ? "" : part).append('\n');
        return UploadSessions.sessionId(key.toString()).substring(0, 24);
    }

    /** Every field a job needs to run; anything else in an intent is refused. */
    boolean valid() {
        if (id == null || !id.matches("[A-Za-z0-9_-]{1,64}")) return false;
        if (isDownload()) return url.startsWith("http://") || url.startsWith("https://");
        if (!isSend() || items.isEmpty()) return false;
        if (TO_INBOX.equals(target)) return true;
        if (!TO_LAPTOP.equals(target) && !TO_PEER.equals(target)) return false;
        return base.startsWith("http://") || base.startsWith("https://");
    }

    long totalBytes() {
        if (isDownload()) return Math.max(0, size);
        long sum = 0;
        for (Item item : items) sum += Math.max(0, item.size);
        return sum;
    }

    long doneBytes() {
        long sum = 0;
        for (Item item : items) if (item.done) sum += Math.max(0, item.size);
        return sum;
    }

    int doneCount() {
        int count = 0;
        for (Item item : items) if (item.done) count++;
        return count;
    }

    /** "3 files", "folder Trip (120 files)", or the downloaded name. */
    String title() {
        if (isDownload()) return name;
        int count = items.size();
        String files = count == 1 ? "1 file" : count + " files";
        return folder.isEmpty() ? files : "folder " + folder + " (" + files + ")";
    }

    /**
     * The requests a send makes, in order: small files (at most
     * {@link TransferPlan#SMALL_FILE}) together in PBB1 batches of at most
     * {@link #BATCH_MAX_FILES} files and {@link #BATCH_MAX_BYTES}, then every other
     * file on its own. Done items are left out. A batch of one file is sent on
     * its own. The plan depends only on the saved items, so a resumed job makes
     * the same batches. {@code batches=false} (an older receiver) sends every
     * file on its own.
     */
    List<Step> plan(boolean batches) {
        List<Step> steps = new ArrayList<>();
        List<String> paths = paths();
        List<Integer> small = new ArrayList<>(), large = new ArrayList<>();
        for (int i = 0; i < items.size(); i++) {
            Item item = items.get(i);
            if (item.done) continue;
            (batches && item.size >= 0 && item.size <= TransferPlan.SMALL_FILE ? small : large).add(i);
        }
        List<Integer> group = new ArrayList<>();
        long groupBytes = 0;
        for (int index : small) {
            long bytes = items.get(index).size;
            if (!group.isEmpty() && (group.size() >= BATCH_MAX_FILES || groupBytes + bytes > BATCH_MAX_BYTES)) {
                addGroup(steps, group, paths);
                group = new ArrayList<>();
                groupBytes = 0;
            }
            group.add(index);
            groupBytes += bytes;
        }
        if (!group.isEmpty()) addGroup(steps, group, paths);
        for (int index : large) {
            List<Integer> one = new ArrayList<>();
            one.add(index);
            List<String> path = new ArrayList<>();
            path.add(paths.get(index));
            steps.add(new Step(one, path, false));
        }
        return steps;
    }

    private static void addGroup(List<Step> steps, List<Integer> group, List<String> paths) {
        if (group.size() == 1) {
            List<String> one = new ArrayList<>();
            one.add(paths.get(group.get(0)));
            steps.add(new Step(group, one, false));
            return;
        }
        List<String> groupPaths = new ArrayList<>();
        for (int index : group) groupPaths.add(paths.get(index));
        steps.add(new Step(group, groupPaths, true));
    }

    /**
     * The name each item keeps on the receiver: its folder path, or for a
     * picked file its safe name, made unique within this job ("2-a.jpg") so a
     * batch never holds the same path twice.
     */
    List<String> paths() {
        List<String> out = new ArrayList<>();
        Set<String> used = new HashSet<>();
        for (Item item : items) {
            String base = item.relPath.isEmpty() ? UploadSessions.safeName(item.name) : item.relPath;
            String candidate = base;
            for (int n = 2; !used.add(candidate.toLowerCase(Locale.ROOT)); n++) {
                int slash = base.lastIndexOf('/');
                candidate = base.substring(0, slash + 1) + n + "-" + base.substring(slash + 1);
            }
            out.add(candidate);
        }
        return out;
    }

    JSONObject toJson() throws JSONException {
        JSONArray list = new JSONArray();
        for (Item item : items) list.put(item.toJson());
        JSONArray grantList = new JSONArray();
        for (String grant : grants) grantList.put(grant);
        return new JSONObject().put("id", id).put("kind", kind).put("target", target).put("label", label)
                .put("base", base).put("code", code).put("token", token).put("folder", folder)
                .put("grants", grantList).put("items", list)
                .put("url", url).put("name", name).put("size", size)
                .put("state", state).put("message", message).put("updatedAt", updatedAt);
    }

    static TransferJob fromJson(JSONObject json) {
        TransferJob job = new TransferJob();
        job.id = json.optString("id", "");
        job.kind = json.optString("kind", "");
        job.target = json.optString("target", "");
        job.label = json.optString("label", "");
        job.base = json.optString("base", "");
        job.code = json.optString("code", "");
        job.token = json.optString("token", "");
        job.folder = json.optString("folder", "");
        JSONArray grants = json.optJSONArray("grants");
        if (grants != null) for (int i = 0; i < grants.length(); i++) job.grants.add(grants.optString(i));
        JSONArray list = json.optJSONArray("items");
        if (list != null) {
            for (int i = 0; i < list.length(); i++) {
                JSONObject item = list.optJSONObject(i);
                if (item != null) job.items.add(Item.fromJson(item));
            }
        }
        job.url = json.optString("url", "");
        job.name = json.optString("name", "");
        job.size = json.optLong("size", -1);
        job.state = json.optString("state", QUEUED);
        job.message = json.optString("message", "");
        job.updatedAt = json.optLong("updatedAt", 0);
        return job;
    }

    static TransferJob parse(String text) {
        if (text == null || text.isEmpty()) return null;
        try { return fromJson(new JSONObject(text)); } catch (JSONException bad) { return null; }
    }

    String encode() {
        try { return toJson().toString(); } catch (JSONException impossible) { throw new IllegalStateException(impossible); }
    }
}
