package org.miyorare.kotatsu.runtime;

import android.content.Context;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** Dedicated runtime-pack fixture loaded from a separately installed APK by DexClassLoader. */
public final class KotatsuRuntimeEntrypoint {
    private final Context context;
    private final AtomicInteger policySearchCalls = new AtomicInteger();
    private final CountDownLatch searchEntered = new CountDownLatch(1);
    private final CountDownLatch releaseSearch = new CountDownLatch(1);

    public KotatsuRuntimeEntrypoint(Context context) {
        this.context = context;
    }

    public int protocolVersion() {
        return 1;
    }

    public boolean healthCheck() {
        try {
            ClassLoader runtimeLoader = getClass().getClassLoader();
            if (runtimeLoader == null || runtimeLoader.getParent() == null) {
                return false;
            }
            Class<?> runtimeParser = Class.forName(
                    "org.koitharu.kotatsu.parsers.MangaLoaderContext",
                    false,
                    runtimeLoader
            );
            Class<?> hostParser = Class.forName(
                    "org.koitharu.kotatsu.parsers.MangaLoaderContext",
                    false,
                    runtimeLoader.getParent()
            );
            Object marker = runtimeParser.getMethod("runtimeFixtureMarker").invoke(null);
            return runtimeParser != hostParser
                    && runtimeParser.getClassLoader() == runtimeLoader
                    && hostParser.getClassLoader() != runtimeLoader
                    && "kotatsu-runtime-fixture".equals(marker);
        } catch (Throwable error) {
            return false;
        }
    }

    public String catalogJson() {
        String type = context.getSharedPreferences("p2_runtime_fixture", Context.MODE_PRIVATE)
                .getBoolean("hentai", false) ? "HENTAI" : "MANGA";
        return "[{\"key\":\"FIXTURE\",\"title\":\"Runtime Fixture\",\"locale\":\"en\",\"contentType\":\"" + type + "\",\"broken\":false}]";
    }

    public String getListJson(String source, int offset, String order, String filterJson) throws JSONException, InterruptedException {
        String query = new JSONObject(filterJson).optString("query", "");
        if (offset != 0 || !query.startsWith("p2policy-")) return "[]";
        if (query.equals("p2policy-probe")) {
            return new JSONArray().put(policyItem(820150L, "calls " + policySearchCalls.get(), "SAFE")).toString();
        }
        if (query.equals("p2policy-await")) {
            if (!searchEntered.await(15, TimeUnit.SECONDS)) throw new IllegalStateException("Fixture producer did not enter");
            return "[]";
        }
        if (query.equals("p2policy-release")) {
            releaseSearch.countDown();
            return "[]";
        }
        int count = policySearchCalls.incrementAndGet();
        if (query.startsWith("p2policy-hold-")) {
            searchEntered.countDown();
            if (!releaseSearch.await(15, TimeUnit.SECONDS)) throw new IllegalStateException("Fixture producer was not released");
        }
        return new JSONArray()
                .put(policyItem(820151L, query + " safe " + count, "SAFE"))
                .put(policyItem(820152L, query + " adult " + count, "ADULT")).toString();
    }

    private JSONObject policyItem(long id, String title, String rating) throws JSONException {
        return new JSONObject().put("id", id).put("title", title)
                .put("url", "https://example.invalid/p2/" + id).put("contentRating", rating);
    }

    public String getDetailsJson(String source, String mangaJson) {
        return mangaJson;
    }

    public String getPagesJson(String source, String chapterJson) {
        return "[]";
    }

    public String getPageUrl(String source, String pageJson) {
        return "https://example.invalid/page.jpg";
    }

    public String getRelatedJson(String source, String mangaJson) {
        return "[]";
    }

    public String sortOrdersJson(String source) {
        return "[\"POPULARITY\"]";
    }

    public String filterCapabilitiesJson(String source) {
        return "{\"search\":true,\"isMultipleTagsSupported\":false,\"isTagsExclusionSupported\":false,\"isSearchSupported\":true,\"isSearchWithFiltersSupported\":false,\"isYearSupported\":false,\"isYearRangeSupported\":false,\"isOriginalLocaleSupported\":false,\"isAuthorSearchSupported\":false}";
    }

    public String filterOptionsJson(String source) {
        return "{}";
    }

    public String sourceConfigJson(String source) {
        return "{\"items\":[]}";
    }

    public String setSourceConfigJson(String source, String valuesJson) {
        return sourceConfigJson(source);
    }

    public String requestHeadersJson(String source) {
        return "{}";
    }
}
