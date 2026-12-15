package io.github.alexeyev.morphingbird.core;

import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Extracts candidate strings from a byte stream. No model type, learned
 * probabilities, analysis coverage or decision counts are inferred.
 */
public final class ProbModel {
    public enum Status { EMPTY, ZERO_FILLED, DEFAULT_TEMPLATE, UNKNOWN }
    public final Status status;

    /** MD5 of the default {@code .prob} shipped by {@code apertium-init} (untrained). */
    private static final String DEFAULT_PROB_MD5 = "c5e8275d57e234e4824a5251c9c8e4be";

    /** Legacy signal for an empty or default file. Use status for reporting. */
    @Deprecated public final boolean looksUntrained;
    public final int byteSize;
    /** Distinct tag-shaped strings. */
    public final Set<String> tags;
    /** All string candidates in order. */
    public final List<String> tokens;
    /** A short human-readable note about the model's state. */
    public final String note;
    /** Occurrences in the byte scan, independent of the tagger’s behavior. */
    public final java.util.Map<String, Integer> tagFrequency;

    private ProbModel(Status status, int size, Set<String> tags,
                      List<String> tokens, String note,
                      java.util.Map<String, Integer> tagFrequency) {
        this.status = status;
        this.looksUntrained = status != Status.UNKNOWN;
        this.byteSize = size;
        this.tags = tags;
        this.tokens = tokens;
        this.note = note;
        this.tagFrequency = tagFrequency;
    }

    /** Parses a {@code .prob} from its raw bytes. */
    public static ProbModel parse(byte[] data) {
        int size = data == null ? 0 : data.length;
        if (data == null || data.length == 0) {
            return new ProbModel(Status.EMPTY, 0, Set.of(), List.of(),
                    "Empty .prob file.", java.util.Map.of());
        }

        boolean allZero = true;
        for (byte b : data) if (b != 0) { allZero = false; break; }
        if (allZero) return new ProbModel(Status.ZERO_FILLED, size, Set.of(), List.of(),
                "The file contains only zero bytes. No usable model detected.", java.util.Map.of());
        // Only an exact fingerprint match identifies the template.
        boolean defaultFingerprint = DEFAULT_PROB_MD5.equals(md5(data));

        // Other files remain unverified even when we recover strings.
        List<String> tokens = decodeStrings(data);
        Set<String> tags = new LinkedHashSet<>();
        java.util.Map<String, Integer> freq = new java.util.LinkedHashMap<>();
        for (String t : tokens) {
            if (isTag(t)) {
                tags.add(t);
                freq.merge(t, 1, Integer::sum);
            }
        }

        Status status = defaultFingerprint ? Status.DEFAULT_TEMPLATE : Status.UNKNOWN;
        String note = defaultFingerprint
                ? "This file matches the known apertium-init template fingerprint."
                : "Training status unknown. Found " + tags.size() + " distinct tag-shaped strings. "
                  + "A string scan cannot verify the model format, coverage or decisions.";
        return new ProbModel(status, size, Set.copyOf(tags), List.copyOf(tokens), note, java.util.Map.copyOf(freq));
    }

    /** Heuristic scan for length-prefixed ASCII code units. */
    private static List<String> decodeStrings(byte[] d) {
        List<String> out = new ArrayList<>();
        int i = 0;
        while (i + 1 < d.length) {
            if ((d[i] & 0xff) == 0x01) {
                int len = d[i + 1] & 0xff;
                int j = i + 2;
                StringBuilder sb = new StringBuilder();
                boolean ok = len > 0;
                for (int k = 0; k < len; k++) {
                    if (j + 1 < d.length && (d[j] & 0xff) == 0x01) {
                        int ch = d[j + 1] & 0xff;
                        // Accept printable ASCII and high-byte UTF-8 lead bytes are
                        // not handled here; tags are ASCII, which is what we want.
                        if (ch >= 32 && ch < 127) { sb.append((char) ch); j += 2; }
                        else { ok = false; break; }
                    } else { ok = false; break; }
                }
                if (ok && sb.length() == len) {
                    out.add(sb.toString());
                    i = j;
                    continue;
                }
            }
            i++;
        }
        return out;
    }

    /** Apertium tags are lowercase letters / digits / underscore, short (e.g. {@code ger_perf}). */
    private static boolean isTag(String s) {
        if (s.isEmpty() || s.length() > 16) return false;
        boolean hasLetter = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= 'a' && c <= 'z') hasLetter = true;
            else if (!((c >= '0' && c <= '9') || c == '_')) return false;
        }
        return hasLetter;
    }

    private static String md5(byte[] data) {
        try {
            MessageDigest md = MessageDigest.getInstance("MD5");
            byte[] h = md.digest(data);
            StringBuilder sb = new StringBuilder(h.length * 2);
            for (byte b : h) sb.append(Character.forDigit((b >> 4) & 0xf, 16))
                    .append(Character.forDigit(b & 0xf, 16));
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    /** Canonical {@code <tag>} forms of the candidate strings, for graph cross-checks. */
    public Set<String> canonicalTags() {
        Set<String> out = new LinkedHashSet<>();
        for (String t : tags) out.add("<" + t + ">");
        return out;
    }

    /** Candidates sorted by byte-pattern occurrence count. */
    public List<java.util.Map.Entry<String, Integer>> tagsByFrequency() {
        List<java.util.Map.Entry<String, Integer>> list =
                new ArrayList<>(tagFrequency.entrySet());
        list.sort((a, b) -> {
            int c = Integer.compare(b.getValue(), a.getValue());
            return c != 0 ? c : a.getKey().compareTo(b.getKey());
        });
        return list;
    }

    /** The most frequent byte-string candidate, or null. */
    public String topTag() {
        var byFreq = tagsByFrequency();
        return byFreq.isEmpty() ? null : byFreq.get(0).getKey();
    }

    /** Literal string overlap only. Field names are kept for API compatibility. */
    public static final class CrossCheck {
        public final List<String> shared;
        public final List<String> morphologyOnly;
        public final List<String> taggerOnly;
        public CrossCheck(List<String> shared, List<String> morphologyOnly,
                          List<String> taggerOnly) {
            this.shared = shared; this.morphologyOnly = morphologyOnly;
            this.taggerOnly = taggerOnly;
        }
        public boolean isClean() { return morphologyOnly.isEmpty() && taggerOnly.isEmpty(); }
    }

    /** Compares candidate strings against a set of canonical morphology tags. */
    public CrossCheck crossCheck(Set<String> morphologyTags) {
        List<String> shared = new ArrayList<>();
        List<String> morphOnly = new ArrayList<>();
        List<String> taggerOnly = new ArrayList<>();
        Set<String> probTags = canonicalTags();
        if (morphologyTags == null) morphologyTags = Set.of();
        for (String t : probTags) {
            if (morphologyTags.contains(t)) shared.add(t); else taggerOnly.add(t);
        }
        for (String t : morphologyTags) {
            if (!probTags.contains(t)) morphOnly.add(t);
        }
        java.util.Collections.sort(shared);
        java.util.Collections.sort(morphOnly);
        java.util.Collections.sort(taggerOnly);
        return new CrossCheck(shared, morphOnly, taggerOnly);
    }
}
