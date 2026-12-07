package com.closecells.app;

/** Position is normalized within the edited image. Times refer to the original video. */
record CaptionTrack(String text, float x, float y, int startMs, int endMs) {
    static final float DEFAULT_X = .5f;
    static final float DEFAULT_Y = .83f;
    private static final int MIN_SPAN_MS = 80;

    boolean visibleAt(long sourceMs) {
        return !text.isEmpty() && sourceMs >= startMs && sourceMs < endMs;
    }

    Range exportRange(int clipStart, int clipEnd) {
        int begin = Math.max(clipStart, Math.min(clipEnd, startMs));
        int end = Math.max(begin, Math.min(clipEnd, endMs));
        return new Range(begin - clipStart, end - clipStart);
    }

    Range editorRange(int clipStart, int clipEnd) {
        Range range = exportRange(clipStart, clipEnd);
        if (range.empty()) return new Range(clipStart, clipEnd);
        return new Range(clipStart + range.startMs(), clipStart + range.endMs());
    }

    static Range changeStart(Range old, int target, int clipStart) {
        int limit = Math.max(clipStart, old.endMs() - MIN_SPAN_MS);
        return new Range(Math.max(clipStart, Math.min(target, limit)), old.endMs());
    }

    static Range changeEnd(Range old, int target, int clipEnd) {
        int limit = Math.min(clipEnd, old.startMs() + MIN_SPAN_MS);
        return new Range(old.startMs(), Math.min(clipEnd, Math.max(target, limit)));
    }

    static float center(float requested, float frameSize, float labelSize) {
        float padding = Math.min(.5f, Math.max(0, labelSize / (2 * frameSize)));
        return MediaEdits.clamp(requested, padding, 1 - padding);
    }

    record Range(int startMs, int endMs) {
        boolean empty() { return startMs >= endMs; }
        boolean containsUs(long time) { return time >= startMs * 1000L && time < endMs * 1000L; }
    }
}
