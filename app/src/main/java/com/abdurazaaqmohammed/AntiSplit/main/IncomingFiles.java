package com.abdurazaaqmohammed.AntiSplit.main;

import android.content.ClipData;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;

/** Decode external input before handing any files to the merge engine. */
final class IncomingFiles {
    private IncomingFiles() { }

    static List<Uri> share(Intent intent) {
        if (Intent.ACTION_VIEW.equals(intent.getAction()))
            return normalize(Collections.singletonList(intent.getData()));
        Bundle extras = intent.getExtras();
        Object stream = extras == null ? null : extras.get(Intent.EXTRA_STREAM);
        if (Intent.ACTION_SEND.equals(intent.getAction()))
            return stream instanceof Uri
                    ? normalize(Collections.singletonList(stream)) : null;
        return stream instanceof ArrayList<?> ? normalize((ArrayList<?>) stream) : null;
    }

    static List<Uri> documents(Intent intent) {
        if (intent == null) return null;
        ClipData clip = intent.getClipData();
        if (clip == null) return normalize(Collections.singletonList(intent.getData()));
        List<Uri> uris = new ArrayList<>();
        for (int i = 0; i < clip.getItemCount(); i++) {
            ClipData.Item item = clip.getItemAt(i);
            if (item == null || item.getUri() == null) return null;
            uris.add(item.getUri());
        }
        return normalize(uris);
    }

    static List<Uri> normalize(List<?> input) {
        if (input == null || input.isEmpty()) return null;
        LinkedHashSet<Uri> unique = new LinkedHashSet<>();
        for (Object member : input) {
            if (!(member instanceof Uri)) return null;
            unique.add((Uri) member);
        }
        return new ArrayList<>(unique);
    }
}
