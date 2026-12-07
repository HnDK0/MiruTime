package dev.mirutime.app.features.manga;

import dev.mirutime.app.features.manga.MangaPageRequest;
import dev.mirutime.app.features.manga.IMangaEngineCallback;

/**
 * Gap between the reader and the isolated engine process.
 * Page translation is asynchronous; the engine calls back for translation (units only).
 */
interface IMangaEngine {
    /** Engine process PID; the client filters the trace by it. */
    String ping();

    void translatePage(in MangaPageRequest request, in IMangaEngineCallback callback);

    void translatePages(in List<MangaPageRequest> requests, in IMangaEngineCallback callback);

    /** App → engine reply to onTranslate. */
    void provideTranslations(String requestId, in List<String> ids, in List<String> texts);

    /** Cooperative cancel for the current page (app left it). */
    void cancel(String pageUrl);

    /** Non-blocking hint when the reader closed and no chapter jobs remain; schedules idle unload. */
    oneway void releaseWhenIdle(long graceMs);
}
