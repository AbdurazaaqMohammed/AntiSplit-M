package com.abdurazaaqmohammed.AntiSplit.main;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/** All outputs of the current batch, plus earlier APKs that still need a destination. */
final class MergeResults<T> {
    private final List<T> files = new ArrayList<>();
    private final Map<T, String> savedNames = new IdentityHashMap<>();
    private int selected;
    private int batchStart;

    void beginBatch() {
        for (int i = files.size() - 1; i >= 0; i--) {
            if (savedNames.containsKey(files.get(i))) files.remove(i);
        }
        savedNames.clear();
        batchStart = files.size();
        selected = Math.max(0, batchStart - 1);
    }

    void add(T file) {
        selected = files.size();
        files.add(file);
    }

    void saved(T file, String name) {
        savedNames.put(file, name);
    }

    String savedName() { return savedNames.get(current()); }
    boolean producedOutput() { return files.size() > batchStart; }
    T current() { return files.isEmpty() ? null : files.get(selected); }
    int position() { return selected + 1; }
    int size() { return files.size(); }
    List<T> snapshot() { return new ArrayList<>(files); }

    void next() {
        if (!files.isEmpty()) selected = (selected + 1) % files.size();
    }
}
