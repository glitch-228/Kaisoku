package org.koitharu.kotatsu.core.parser.mihon;

import eu.kanade.tachiyomi.source.model.*;
import eu.kanade.tachiyomi.source.online.HttpSource;
import java.util.Collections;
import java.util.List;
import kotlin.Metadata;
import kotlin.coroutines.Continuation;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

/** Reduced released-APK shape: a real update with metadata that does not list it. */
public abstract class OptimizedCombinedHttpSource extends HttpSource {
    public int combinedCalls;
    public int legacyCalls;
    public boolean requestedDetails;
    public boolean requestedChapters;
    public SManga receivedManga;
    public Throwable failure;
    protected final SChapter chapter = SChapter.Companion.create();

    public OptimizedCombinedHttpSource() {
        chapter.setName("Chapter 1");
        chapter.setUrl("/chapter/1");
    }

    public static OptimizedCombinedHttpSource create() {
        return create(false);
    }

    public static OptimizedCombinedHttpSource createInherited() {
        return create(true);
    }

    private static OptimizedCombinedHttpSource create(boolean inherited) {
        // A factory keeps Kotlin/KSP from interpreting incomplete donor metadata as this Java test API.
        @Metadata(k = 1, mv = {2, 4, 0}, d2 = {
            "Lkeiyoushi/source/Generated;", "Leu/kanade/tachiyomi/source/ConfigurableSource;", "<init>", "()V", "fixture"
        })
        class Optimized extends OptimizedCombinedHttpSource {
            @Override public Object getMangaUpdate(SManga manga, List<? extends SChapter> chapters,
                    boolean fetchDetails, boolean fetchChapters, Continuation<? super SMangaUpdate> continuation) {
                return combinedUpdate(manga, chapters, fetchDetails, fetchChapters);
            }
        }
        return inherited ? new Optimized() {} : new Optimized();
    }

    public static OptimizedCombinedHttpSource createLegacy() {
        return new OptimizedCombinedHttpSource() {
            @Override public Object getMangaDetails(SManga manga, Continuation<? super SManga> continuation) {
                legacyCalls++;
                if (failure != null) return rethrow(failure);
                return manga;
            }

            @Override public Object getChapterList(SManga manga,
                    Continuation<? super List<? extends SChapter>> continuation) {
                legacyCalls++;
                return Collections.singletonList(chapter);
            }
        };
    }

    @Override public String getName() { return "Optimized combined fixture"; }
    @Override public String getLang() { return "ar"; }
    @Override public String getBaseUrl() { return "https://example.invalid"; }
    @Override public boolean getSupportsLatest() { return true; }
    @Override public OkHttpClient getClient() { throw unsupported(); }

    protected final Object combinedUpdate(SManga manga, List<? extends SChapter> chapters,
            boolean fetchDetails, boolean fetchChapters) {
        combinedCalls++;
        requestedDetails = fetchDetails;
        requestedChapters = fetchChapters;
        receivedManga = manga;
        if (failure != null) return rethrow(failure);
        return new SMangaUpdate(manga, fetchChapters ? Collections.singletonList(chapter) : chapters);
    }

    private AbstractMethodError unsupported() {
        legacyCalls++;
        return new AbstractMethodError("HttpSource.chapterListParse(okhttp3.Response)");
    }

    @SuppressWarnings("unchecked")
    private static <T extends Throwable> Object rethrow(Throwable error) throws T { throw (T) error; }

    @Override protected Request popularMangaRequest(int page) { throw unsupported(); }
    @Override protected MangasPage popularMangaParse(Response response) { throw unsupported(); }
    @Override protected Request searchMangaRequest(int page, String query, FilterList filters) { throw unsupported(); }
    @Override protected MangasPage searchMangaParse(Response response) { throw unsupported(); }
    @Override protected Request latestUpdatesRequest(int page) { throw unsupported(); }
    @Override protected MangasPage latestUpdatesParse(Response response) { throw unsupported(); }
    @Override protected SManga mangaDetailsParse(Response response) { throw unsupported(); }
    @Override protected List<SChapter> chapterListParse(Response response) { throw unsupported(); }
    @Override protected List<Page> pageListParse(Response response) { throw unsupported(); }
    @Override protected String imageUrlParse(Response response) { throw unsupported(); }
}
