package com.reed.rssreader;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.view.View;
import android.widget.RemoteViews;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Minimalist Home Screen AppWidget displaying Reed's unread count and
 * latest 4 headlines. Reads directly from persisted reed_state.json and
 * deep-links taps straight into the chosen article in Reader mode.
 */
public class ReedWidgetProvider extends AppWidgetProvider {

    public static final String EXTRA_ARTICLE_ID = "com.reed.rssreader.OPEN_ARTICLE_ID";
    private static final String STATE_FILE = "reed_state.json";

    private static final int[] ITEM_IDS = {
            R.id.widget_item_1, R.id.widget_item_2, R.id.widget_item_3, R.id.widget_item_4
    };
    private static final int[] TITLE_IDS = {
            R.id.widget_title_1, R.id.widget_title_2, R.id.widget_title_3, R.id.widget_title_4
    };
    private static final int[] META_IDS = {
            R.id.widget_meta_1, R.id.widget_meta_2, R.id.widget_meta_3, R.id.widget_meta_4
    };
    private static final int[] DIV_IDS = {
            R.id.widget_div_1, R.id.widget_div_2, R.id.widget_div_3
    };

    private static final class WidgetItem {
        final String id;
        final String title;
        final String feedTitle;
        final long published;
        final boolean read;

        WidgetItem(String id, String title, String feedTitle, long published, boolean read) {
            this.id = id;
            this.title = title;
            this.feedTitle = feedTitle;
            this.published = published;
            this.read = read;
        }
    }

    @Override
    public void onUpdate(Context context, AppWidgetManager appWidgetManager, int[] appWidgetIds) {
        for (int widgetId : appWidgetIds) {
            updateWidget(context, appWidgetManager, widgetId);
        }
    }

    public static void updateAllWidgets(Context context) {
        try {
            AppWidgetManager mgr = AppWidgetManager.getInstance(context);
            ComponentName cn = new ComponentName(context, ReedWidgetProvider.class);
            int[] ids = mgr.getAppWidgetIds(cn);
            if (ids != null && ids.length > 0) {
                for (int id : ids) {
                    updateWidget(context, mgr, id);
                }
            }
        } catch (Exception ignored) {}
    }

    private static void updateWidget(Context context, AppWidgetManager mgr, int widgetId) {
        RemoteViews views = new RemoteViews(context.getPackageName(), R.layout.reed_widget);

        // Header tap -> open Reed Inbox
        Intent openApp = new Intent(context, MainActivity.class);
        openApp.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent appPi = PendingIntent.getActivity(
                context,
                100,
                openApp,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
        );
        views.setOnClickPendingIntent(R.id.widget_header, appPi);

        int unreadCount = 0;
        List<WidgetItem> allItems = new ArrayList<>();
        List<WidgetItem> unreadItems = new ArrayList<>();

        File file = new File(context.getFilesDir(), STATE_FILE);
        if (file.exists()) {
            try {
                String json = readFile(file);
                JSONObject root = new JSONObject(json);
                JSONArray articles = root.optJSONArray("articles");
                if (articles != null) {
                    for (int i = 0; i < articles.length(); i++) {
                        JSONObject a = articles.optJSONObject(i);
                        if (a == null) continue;
                        String id = a.optString("id", "");
                        String title = a.optString("title", "").trim();
                        String feedTitle = a.optString("feedTitle", "").trim();
                        long pub = a.optLong("published", 0);
                        boolean read = a.optBoolean("read", false);
                        if (title.isEmpty()) continue;
                        WidgetItem item = new WidgetItem(id, title, feedTitle, pub, read);
                        allItems.add(item);
                        if (!read) {
                            unreadCount++;
                            unreadItems.add(item);
                        }
                    }
                }
            } catch (Exception ignored) {}
        }

        Collections.sort(unreadItems, (a, b) -> Long.compare(b.published, a.published));
        Collections.sort(allItems, (a, b) -> Long.compare(b.published, a.published));

        List<WidgetItem> display = unreadItems.isEmpty() ? allItems : unreadItems;
        views.setTextViewText(R.id.widget_unread_badge, unreadCount == 0 ? "Caught up" : (unreadCount + " unread"));

        if (display.isEmpty()) {
            views.setViewVisibility(R.id.widget_empty, View.VISIBLE);
            views.setOnClickPendingIntent(R.id.widget_empty, appPi);
            for (int i = 0; i < 4; i++) {
                views.setViewVisibility(ITEM_IDS[i], View.GONE);
            }
            for (int divId : DIV_IDS) {
                views.setViewVisibility(divId, View.GONE);
            }
        } else {
            views.setViewVisibility(R.id.widget_empty, View.GONE);
            int shown = Math.min(4, display.size());
            for (int i = 0; i < 4; i++) {
                if (i < shown) {
                    WidgetItem it = display.get(i);
                    views.setViewVisibility(ITEM_IDS[i], View.VISIBLE);
                    views.setTextViewText(TITLE_IDS[i], it.title);
                    String ago = formatAgo(it.published);
                    String meta = it.feedTitle + (ago.isEmpty() ? "" : " · " + ago);
                    views.setTextViewText(META_IDS[i], meta);

                    Intent openArt = new Intent(context, MainActivity.class);
                    openArt.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
                    openArt.putExtra(EXTRA_ARTICLE_ID, it.id);
                    PendingIntent pi = PendingIntent.getActivity(
                            context,
                            200 + i + (widgetId * 10),
                            openArt,
                            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
                    );
                    views.setOnClickPendingIntent(ITEM_IDS[i], pi);
                } else {
                    views.setViewVisibility(ITEM_IDS[i], View.GONE);
                }
                if (i < 3) {
                    views.setViewVisibility(DIV_IDS[i], i + 1 < shown ? View.VISIBLE : View.GONE);
                }
            }
        }

        mgr.updateAppWidget(widgetId, views);
    }

    private static String readFile(File file) throws Exception {
        try (FileInputStream fis = new FileInputStream(file);
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[16384];
            int n;
            while ((n = fis.read(buf)) != -1) {
                out.write(buf, 0, n);
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private static String formatAgo(long ts) {
        if (ts <= 0) return "";
        long diff = Math.max(0, System.currentTimeMillis() - ts);
        long m = diff / 60000L;
        if (m < 1) return "now";
        if (m < 60) return m + "m";
        long h = m / 60L;
        if (h < 24) return h + "h";
        long d = h / 24L;
        return d + "d";
    }
}
