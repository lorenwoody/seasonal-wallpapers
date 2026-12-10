package com.seasonalwallpapers.manager;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.DatePickerDialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.InputMethodManager;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.VideoView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MainActivity extends Activity {
    private static final int INK = 0xFF142C25;
    private static final int GREEN = 0xFF235347;
    private static final int PALE = 0xFFDCE9D6;
    private static final int BACKGROUND = 0xFFF3F5F0;
    private static final int WHITE = 0xFFFFFFFF;
    private static final int MUTED = 0xFF4F635B;
    private static final int ERROR = 0xFF9C352D;
    private static final ZoneId CHICAGO = ZoneId.of("America/Chicago");
    private static final String[] TABS = {"Schedule", "Collections", "Search"};
    private static final String INTERNET_ARCHIVE = "Internet Archive";
    private static final String COMMONS = "Wikimedia Commons";
    private static final String COLLECTIONS = "Your collections";
    private static final String[] SOURCES = {INTERNET_ARCHIVE, COMMONS, WallpaperSites.DESKTOP_HUT,
            WallpaperSites.MOTION_BGS, COLLECTIONS};

    private final ExecutorService workers = Executors.newFixedThreadPool(2);
    private final List<JSONObject> results = new ArrayList<>();
    private SharedPreferences prefs;
    private SharedSchedule schedule;
    private LinearLayout body;
    private boolean busy;
    private boolean dirty;
    private boolean failure;
    private String message = "";
    private String branch;
    private String selectedCollection;
    private int tab;
    private String searchText = "";
    private int searchSource;
    private boolean animatedOnly = true;
    private boolean searched;
    private boolean hasMore;
    private String cursor = "";

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        prefs = getSharedPreferences("manager", MODE_PRIVATE);
        branch = prefs.getString("branch", "main");
        restoreDraft();
        render();
        if (schedule == null) loadRemote();
    }

    @Override protected void onDestroy() {
        workers.shutdownNow();
        super.onDestroy();
    }

    private void restoreDraft() {
        try {
            String saved = prefs.getString("snapshot", "");
            if (saved.isEmpty()) return;
            JSONObject snapshot = new JSONObject(saved);
            if (!branch.equals(snapshot.getString("branch"))) return;
            schedule = new SharedSchedule(snapshot.getJSONObject("data"), snapshot.getJSONObject("legacy"),
                    snapshot.getString("sha"));
            dirty = snapshot.getBoolean("dirty");
        } catch (Exception damagedCache) {
            schedule = null;
            dirty = false;
            message = "The saved copy could not be read. Loading from GitHub.";
        }
    }

    private void cache() {
        if (schedule == null) return;
        JSONObject snapshot = SharedSchedule.json("branch", branch, "data", schedule.data,
                "legacy", schedule.legacy, "sha", schedule.sha, "dirty", dirty);
        prefs.edit().putString("snapshot", snapshot.toString()).apply();
    }

    private void edited(String status) {
        dirty = true;
        cache();
        message = status;
        failure = false;
        render();
    }

    private interface Job<T> { T run() throws Exception; }
    private interface Success<T> { void run(T result) throws Exception; }

    private <T> void run(String label, Job<T> job, Success<T> success) {
        if (busy) return;
        busy = true;
        message = label;
        failure = false;
        render();
        workers.execute(() -> {
            try {
                T result = job.run();
                runOnUiThread(() -> {
                    if (isDestroyed()) return;
                    busy = false;
                    message = "";
                    try {
                        success.run(result);
                    } catch (Exception error) {
                        showError(error);
                    }
                    render();
                });
            } catch (Exception error) {
                runOnUiThread(() -> {
                    if (isDestroyed()) return;
                    busy = false;
                    showError(error);
                    render();
                });
            }
        });
    }

    private void showError(Exception error) {
        message = error instanceof WallpaperApi.HttpError || error instanceof java.io.IOException
                || error instanceof IllegalArgumentException ? error.getMessage() : "Could not complete the request. Check the data and try again.";
        if (message == null || message.trim().isEmpty()) message = "The request failed.";
        failure = true;
    }

    private void loadRemote() {
        String ref = branch;
        run("Pulling schedule and collections…", () -> WallpaperApi.load(ref, TokenVault.read(prefs)), retrieved -> {
            schedule = retrieved;
            dirty = false;
            selectedCollection = null;
            cache();
            message = "Loaded from " + ref + ".";
        });
    }

    private void pull() {
        if (!dirty) {
            loadRemote();
            return;
        }
        confirm("Replace your draft?", "Pulling from GitHub will replace your unsaved changes.",
                "Pull from GitHub", this::loadRemote);
    }

    private void saveRemote() {
        if (!dirty || schedule == null || busy) return;
        if (!prefs.contains(TokenVault.PREF_KEY)) {
            settings();
            return;
        }
        String ref = branch;
        SharedSchedule draft = schedule;
        run("Saving calendar and collections to GitHub…", () -> {
            String token = TokenVault.read(prefs);
            if (token.isEmpty()) throw new IllegalArgumentException("Enter a GitHub token in Settings.");
            return WallpaperApi.save(draft, ref, token);
        }, sha -> {
            schedule = new SharedSchedule(draft.data, draft.legacy, sha);
            dirty = false;
            cache();
            message = ref.equals("main") ? "Saved. The next scheduled job will use these changes."
                    : "Saved to " + ref + ". The scheduled job reads main.";
        });
    }

    private void render() {
        LinearLayout root = column();
        root.setBackgroundColor(BACKGROUND);
        setContentView(root);

        LinearLayout header = column();
        header.setBackgroundColor(INK);
        header.setPadding(dp(20), dp(10), dp(12), dp(12));
        LinearLayout titleRow = row();
        TextView title = text("Seasonal Wallpapers", 23, WHITE, true);
        titleRow.addView(title, weighted());
        titleRow.addView(action("Settings", false, this::settings));
        header.addView(titleRow);
        root.addView(header);

        LinearLayout nav = row();
        nav.setPadding(dp(12), dp(8), dp(12), dp(5));
        for (int index = 0; index < TABS.length; index++) {
            final int destination = index;
            Button button = action(TABS[index], tab == index, () -> {
                tab = destination;
                render();
            });
            button.setSelected(tab == index);
            LinearLayout.LayoutParams share = weighted();
            share.setMargins(dp(3), 0, dp(3), 0);
            nav.addView(button, share);
        }
        root.addView(nav);

        TextView notice = text(message, 14, failure ? ERROR : MUTED, false);
        notice.setPadding(dp(19), dp(2), dp(19), dp(5));
        notice.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        if (!message.isEmpty()) root.addView(notice);

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        body = column();
        body.setPadding(dp(16), dp(9), dp(16), dp(18));
        scroll.addView(body);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));

        if (tab == 0) renderSchedule();
        if (tab == 1) renderCollections();
        if (tab == 2) renderSearch();

        if (dirty) {
            LinearLayout footer = row();
            footer.setBackgroundColor(PALE);
            footer.setPadding(dp(16), dp(6), dp(16), dp(6));
            footer.addView(text("Draft on this phone", 14, INK, true), weighted());
            footer.addView(action("Save to GitHub", true, this::saveRemote));
            root.addView(footer);
        }
    }

    private void renderSchedule() {
        heading("Seasonal schedule");
        if (schedule == null) {
            paragraph("Pull the calendar and existing playlists from the GitHub job.");
            body.addView(action("Pull from GitHub", true, this::pull));
            return;
        }
        LocalDate today = LocalDate.now(CHICAGO);
        String active = schedule.activeCollection(today);
        LinearLayout current = card(INK);
        current.addView(text(dirty ? "DRAFT FOR TODAY  ·  CHICAGO" : "TODAY  ·  CHICAGO", 12, PALE, true));
        current.addView(text(schedule.name(active), 29, WHITE, true));
        current.addView(text(schedule.items(active).length() + " wallpapers  ·  Shared by 5 TVs", 14, PALE, false));
        if (hasPlaceholders(active)) {
            current.addView(text("Replace the example links before this collection can publish.", 14, PALE, false));
        }
        body.addView(current);

        paragraph("Rules repeat every year. When dates overlap, the first matching rule wins.");
        LinearLayout tools = row();
        tools.addView(action("Add date rule", true, () -> editRule(-1)), weighted());
        tools.addView(action("Pull from GitHub", false, this::pull), weighted());
        body.addView(tools);

        for (int i = 0; i < schedule.rules().length(); i++) {
            int index = i;
            JSONObject rule = schedule.rules().optJSONObject(index);
            LinearLayout card = card(WHITE);
            card.addView(text(schedule.name(rule.optString("collection")), 19, INK, true));
            card.addView(text(SharedSchedule.dateLabel(rule.optString("start")) + " – "
                    + SharedSchedule.dateLabel(rule.optString("end")), 15, MUTED, false));
            LinearLayout actions = row();
            actions.addView(action("Edit", false, () -> editRule(index)));
            actions.addView(action("Options", false, () -> ruleOptions(index)));
            card.addView(actions);
            body.addView(card);
        }
        LinearLayout fallback = card(WHITE);
        fallback.addView(text("When no rule matches", 14, MUTED, true));
        fallback.addView(text(schedule.name(schedule.fallback()), 19, INK, true));
        fallback.addView(action("Change fallback", false, () -> chooseCollection("Fallback collection", true, id -> {
            SharedSchedule.put(schedule.data, "fallback", id);
            edited("Fallback updated.");
        })));
        body.addView(fallback);
    }

    private boolean hasPlaceholders(String id) {
        JSONArray items = schedule.items(id);
        for (int i = 0; i < items.length(); i++) {
            if (SharedSchedule.placeholder(items.optJSONObject(i))) return true;
        }
        return false;
    }

    private void editRule(int index) {
        List<String> eligible = eligibleCollections(true);
        if (eligible.isEmpty()) {
            info("Save some wallpapers to a collection first.");
            return;
        }
        JSONObject original = index < 0 ? null : schedule.rules().optJSONObject(index);
        String[] dates = {original == null ? "01-01" : original.optString("start"),
                original == null ? "12-31" : original.optString("end")};
        LinearLayout form = dialogForm();
        fieldLabel(form, "Collection");
        Spinner collections = spinner(eligible.stream().map(schedule::name).toArray(String[]::new));
        if (original != null) collections.setSelection(Math.max(0, eligible.indexOf(original.optString("collection"))));
        form.addView(collections);
        fieldLabel(form, "Start date");
        Button start = action(SharedSchedule.dateLabel(dates[0]), false, null);
        start.setOnClickListener(view -> pickDate(0, dates, start));
        form.addView(start);
        fieldLabel(form, "End date, inclusive");
        Button end = action(SharedSchedule.dateLabel(dates[1]), false, null);
        end.setOnClickListener(view -> pickDate(1, dates, end));
        form.addView(end);
        new AlertDialog.Builder(this).setTitle(index < 0 ? "Add date rule" : "Edit date rule")
                .setView(form).setNegativeButton("Cancel", null).setPositiveButton("Keep draft", (dialog, button) -> {
                    JSONArray rules = schedule.rules();
                    JSONObject rule = SharedSchedule.json("collection", eligible.get(collections.getSelectedItemPosition()),
                            "start", dates[0], "end", dates[1]);
                    setAt(rules, index < 0 ? rules.length() : index, rule);
                    edited("Date rule saved to your draft.");
                }).show();
    }

    private void pickDate(int index, String[] values, Button label) {
        String[] choices = {"Pick month and day", "Thanksgiving", "Friday after Thanksgiving"};
        new AlertDialog.Builder(this).setTitle(index == 0 ? "Start date" : "End date")
                .setItems(choices, (dialog, selection) -> {
                    if (selection == 0) {
                        LocalDate current = SharedSchedule.boundary(values[index], 2000);
                        DatePickerDialog picker = new DatePickerDialog(this, (view, year, month, day) -> {
                            values[index] = String.format(Locale.US, "%02d-%02d", month + 1, day);
                            label.setText(SharedSchedule.dateLabel(values[index]));
                        }, 2000, current.getMonthValue() - 1, current.getDayOfMonth());
                        java.util.Calendar calendar = java.util.Calendar.getInstance();
                        calendar.clear();
                        calendar.set(2000, 0, 1);
                        picker.getDatePicker().setMinDate(calendar.getTimeInMillis());
                        calendar.set(2000, 11, 31);
                        picker.getDatePicker().setMaxDate(calendar.getTimeInMillis());
                        picker.setTitle("Recurring month and day");
                        picker.show();
                    } else {
                        values[index] = selection == 1 ? SharedSchedule.THANKSGIVING : SharedSchedule.AFTER_THANKSGIVING;
                        label.setText(SharedSchedule.dateLabel(values[index]));
                    }
                }).show();
    }

    private void ruleOptions(int index) {
        JSONArray rules = schedule.rules();
        List<String> actions = new ArrayList<>();
        if (index > 0) actions.add("Move up");
        if (index + 1 < rules.length()) actions.add("Move down");
        actions.add("Remove rule");
        new AlertDialog.Builder(this).setTitle("Date rule").setItems(actions.toArray(new String[0]), (dialog, selected) -> {
            String action = actions.get(selected);
            if (action.equals("Remove rule")) {
                rules.remove(index);
            } else {
                swap(rules, index, index + (action.equals("Move up") ? -1 : 1));
            }
            edited("Rule order updated.");
        }).show();
    }

    private void renderCollections() {
        if (schedule == null) {
            heading("Collections");
            paragraph("Pull your playlists from GitHub to edit them here.");
            body.addView(action("Pull from GitHub", true, this::pull));
            return;
        }
        if (selectedCollection != null) {
            renderCollection(selectedCollection);
            return;
        }
        heading("Collections");
        paragraph("Build playlists for your seasonal schedule.");
        LinearLayout tools = row();
        tools.addView(action("New collection", true, () -> collectionName(null)), weighted());
        tools.addView(action("Import playlist", false, this::importPlaylist), weighted());
        body.addView(tools);
        for (String id : schedule.collectionIds()) {
            LinearLayout item = card(WHITE);
            item.addView(text(schedule.name(id), 20, INK, true));
            JSONArray items = schedule.items(id);
            int videos = 0;
            for (int i = 0; i < items.length(); i++) {
                if (!SharedSchedule.video(items.optJSONObject(i)).isEmpty()) videos++;
            }
            item.addView(text(items.length() + " wallpapers  ·  " + videos + " animated"
                    + (schedule.isScheduled(id) ? "  ·  Scheduled" : ""), 14, MUTED, false));
            item.addView(action("Open", false, () -> {
                selectedCollection = id;
                render();
            }));
            body.addView(item);
        }
    }

    private void renderCollection(String id) {
        body.addView(action("‹  All collections", false, () -> { selectedCollection = null; render(); }));
        heading(schedule.name(id));
        LinearLayout tools = row();
        tools.addView(action("Add link", true, () -> addLink(id)), weighted());
        tools.addView(action("Rename", false, () -> collectionName(id)), weighted());
        body.addView(tools);
        JSONArray items = schedule.items(id);
        if (hasPlaceholders(id)) paragraph("Adding a real wallpaper will replace this collection’s sample links.");
        if (items.length() == 0) paragraph("Add a media link or save something from Search.");
        for (int i = 0; i < items.length(); i++) {
            final int index = i;
            JSONObject item = items.optJSONObject(index);
            LinearLayout card = mediaCard(item);
            LinearLayout buttons = row();
            if (!SharedSchedule.placeholder(item)) buttons.addView(action("Preview", false, () -> preview(item)));
            buttons.addView(action("Options", false, () -> itemOptions(id, index)));
            card.addView(buttons);
            body.addView(card);
        }
        if (!schedule.isScheduled(id)) {
            body.addView(action("Delete collection", false, () -> confirm("Delete " + schedule.name(id) + "?",
                    "This removes the collection from your draft.", "Delete", () -> {
                        schedule.collections().remove(id);
                        selectedCollection = null;
                        edited("Collection removed.");
                    })));
        }
    }

    private void collectionName(String existing) {
        LinearLayout form = dialogForm();
        EditText name = input("Collection name", existing == null ? "" : schedule.name(existing));
        form.addView(name);
        submitDialog(existing == null ? "New collection" : "Rename collection", form, "Keep draft", () -> {
            String value = requireName(name);
            String id = existing == null ? newId(value) : existing;
            if (existing == null) {
                SharedSchedule.put(schedule.collections(), id, SharedSchedule.json("name", value, "items", new JSONArray()));
            } else {
                SharedSchedule.put(schedule.collections().optJSONObject(id), "name", value);
            }
            selectedCollection = id;
            edited("Collection saved to your draft.");
        });
    }

    private String newId(String name) {
        String slug = name.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-").replaceAll("^-|-$", "");
        if (slug.isEmpty()) slug = "collection";
        return slug.substring(0, Math.min(slug.length(), 65)) + "-" + UUID.randomUUID().toString().substring(0, 8);
    }

    private void addLink(String id) {
        LinearLayout form = dialogForm();
        EditText title = input("Wallpaper title", "");
        EditText link = input("Direct HTTPS media URL", "");
        link.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        form.addView(title);
        form.addView(link);
        submitDialog("Add a wallpaper link", form, "Add to collection", () -> {
            String address = link.getText().toString().trim();
            String key = SharedSchedule.mediaKey(address);
            addItem(id, SharedSchedule.json("title", requireName(title), key, address, "location", "Added link"));
        });
    }

    private void importPlaylist() {
        LinearLayout form = dialogForm();
        EditText name = input("New collection name", "");
        EditText link = input("Raw Overflight playlist URL", "");
        link.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        form.addView(name);
        form.addView(link);
        submitDialog("Import an existing playlist", form, "Import", () -> {
            String title = requireName(name);
            String address = link.getText().toString().trim();
            if (address.isEmpty()) throw new IllegalArgumentException("Paste the raw JSON playlist URL.");
            run("Importing playlist…", () -> WallpaperApi.importPlaylist(address), imported -> {
                String id = newId(title);
                SharedSchedule.put(schedule.collections(), id, SharedSchedule.json("name", title, "items", imported));
                selectedCollection = id;
                edited(imported.length() + " wallpapers imported into your draft.");
            });
        });
    }

    private void itemOptions(String id, int index) {
        JSONArray items = copy(schedule.items(id));
        List<String> options = new ArrayList<>();
        if (index > 0) options.add("Move up");
        if (index + 1 < items.length()) options.add("Move down");
        options.add("Remove wallpaper");
        new AlertDialog.Builder(this).setTitle(SharedSchedule.itemTitle(items.optJSONObject(index)))
                .setItems(options.toArray(new String[0]), (dialog, selection) -> {
                    String option = options.get(selection);
                    if (option.equals("Remove wallpaper")) {
                        if (items.length() == 1 && schedule.isScheduled(id)) {
                            info("Add a replacement first, or remove this collection from the schedule.");
                            return;
                        }
                        items.remove(index);
                    } else {
                        swap(items, index, index + (option.equals("Move up") ? -1 : 1));
                    }
                    schedule.setItems(id, items);
                    edited("Playlist updated.");
                }).show();
    }

    private void addItem(String id, JSONObject item) {
        JSONArray current = schedule.items(id);
        Set<String> links = new HashSet<>();
        JSONArray updated = new JSONArray();
        for (int i = 0; i < current.length(); i++) {
            JSONObject entry = current.optJSONObject(i);
            if (SharedSchedule.placeholder(entry)) continue;
            links.add(mediaLink(entry));
            updated.put(entry);
        }
        if (!links.add(mediaLink(item))) throw new IllegalArgumentException("This wallpaper is already in that collection.");
        updated.put(item);
        schedule.setItems(id, updated);
        edited("Added to " + schedule.name(id) + ".");
    }

    private void renderSearch() {
        heading("Find wallpapers");
        EditText query = input("Search themes, e.g. ocean or autumn", searchText);
        query.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH);
        body.addView(query);
        Spinner source = spinner(SOURCES);
        source.setSelection(searchSource);
        body.addView(source);
        CheckBox animated = new CheckBox(this);
        animated.setText("Animated only");
        animated.setChecked(animatedOnly);
        body.addView(animated);
        Runnable submit = () -> {
            String theme = query.getText().toString().trim();
            if (theme.isEmpty()) {
                query.setError("Enter a theme.");
                return;
            }
            ((InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE))
                    .hideSoftInputFromWindow(query.getWindowToken(), 0);
            searchText = theme;
            searchSource = source.getSelectedItemPosition();
            animatedOnly = animated.isChecked();
            cursor = "";
            results.clear();
            searched = false;
            hasMore = false;
            search(false);
        };
        query.setOnEditorActionListener((view, action, event) -> {
            if (action != android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH) return false;
            submit.run();
            return true;
        });
        body.addView(action("Search wallpapers", true, submit));

        if (searched && results.isEmpty()) paragraph("No compatible wallpapers on this page. Try another theme or source.");
        for (int i = 0; i < results.size(); i++) {
            int index = i;
            JSONObject item = results.get(index);
            LinearLayout card = mediaCard(item);
            LinearLayout controls = row();
            controls.addView(action("Preview", false, () -> openSearchResult(index, this::preview)));
            if (schedule != null) {
                controls.addView(action("Save to collection", false, () -> openSearchResult(index,
                        resolved -> chooseCollection("Save to collection", false, id -> addItem(id, resolved)))));
            }
            card.addView(controls);
            body.addView(card);
        }
        if (hasMore) body.addView(action("Load more", false, () -> search(true)));
    }

    private void search(boolean more) {
        final String theme = searchText;
        final String next = more ? cursor : "";
        final boolean animated = animatedOnly;
        final String source = SOURCES[searchSource];
        if (source.equals(COLLECTIONS)) {
            results.clear();
            if (schedule != null) {
                Set<String> seen = new HashSet<>();
                String[] words = theme.toLowerCase(Locale.ROOT).split("\\s+");
                for (String id : schedule.collectionIds()) {
                    JSONArray items = schedule.items(id);
                    for (int i = 0; i < items.length(); i++) {
                        JSONObject item = items.optJSONObject(i);
                        if (SharedSchedule.placeholder(item) || animated && SharedSchedule.video(item).isEmpty()) continue;
                        String metadata = (schedule.name(id) + " " + item).toLowerCase(Locale.ROOT);
                        boolean match = true;
                        for (String word : words) match &= metadata.contains(word);
                        if (match && seen.add(mediaLink(item))) results.add(item);
                    }
                }
            } else {
                message = "Pull the schedule to search your collections.";
            }
            searched = true;
            failure = false;
            render();
            return;
        }
        run("Searching " + source + "…", () -> {
                    switch (source) {
                        case INTERNET_ARCHIVE: return WallpaperApi.archive(theme, next);
                        case COMMONS: return WallpaperApi.commons(theme, animated, next);
                        default: return WallpaperSites.search(source, theme, next);
                    }
                },
                page -> {
                    results.addAll(page.items);
                    searched = true;
                    hasMore = page.more;
                    cursor = page.cursor;
                    if (source.equals(INTERNET_ARCHIVE) && !animated) message = "Internet Archive results are videos.";
                });
    }

    private void openSearchResult(int index, Success<JSONObject> action) {
        JSONObject result = results.get(index);
        if (result.has(WallpaperSites.RESULT_SITE)) {
            run("Checking the available MP4 resolutions…", () -> WallpaperSites.resolve(result), resolved -> {
                results.set(index, resolved);
                action.run(resolved);
            });
            return;
        }
        try {
            action.run(result);
        } catch (Exception error) {
            showError(error);
            render();
        }
    }

    private LinearLayout mediaCard(JSONObject item) {
        LinearLayout card = card(WHITE);
        card.addView(text(SharedSchedule.itemTitle(item), 18, INK, true));
        boolean animated = item.has(WallpaperSites.RESULT_SITE) || !SharedSchedule.video(item).isEmpty();
        String kind = animated ? "Animated video" : "Still image";
        int width = item.optInt("width");
        int height = item.optInt("height");
        if (animated && width > 0 && height > 0) kind += "  ·  " + width + " × " + height;
        String origin = item.optString("location").trim();
        String credit = item.optString("author").trim();
        if (SharedSchedule.placeholder(item)) kind = "Sample link";
        card.addView(text(kind + (origin.isEmpty() ? "" : "  ·  " + origin), 14, MUTED, false));
        if (!credit.isEmpty()) card.addView(text(credit, 14, MUTED, false));
        return card;
    }

    private static String mediaLink(JSONObject item) {
        String video = SharedSchedule.video(item);
        return video.isEmpty() ? item.optString("url_img") : video;
    }

    private void preview(JSONObject item) {
        String videoLink = SharedSchedule.video(item);
        LinearLayout content = dialogForm();
        String license = item.optString("license");
        String source = item.optString("source");
        if (!license.isEmpty()) content.addView(text(license, 14, MUTED, false));
        if (isWebLink(source)) content.addView(action("Open source page", false, () -> openWeb(source)));
        if (isWebLink(item.optString("license_url"))) {
            content.addView(action("View license", false, () -> openWeb(item.optString("license_url"))));
        }
        TextView hint = text("Loading preview…", 14, MUTED, false);
        content.addView(hint);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(SharedSchedule.itemTitle(item))
                .setView(content).setPositiveButton("Close", null).create();
        if (!videoLink.isEmpty()) {
            VideoView video = new VideoView(this);
            content.addView(video, new LinearLayout.LayoutParams(-1, dp(220)));
            video.setOnPreparedListener(player -> {
                hint.setVisibility(View.GONE);
                player.setVolume(0, 0);
                player.setLooping(true);
                video.start();
            });
            video.setOnErrorListener((player, what, extra) -> {
                hint.setText("This video could not be previewed on the phone.");
                return true;
            });
            dialog.setOnDismissListener(window -> video.stopPlayback());
            dialog.show();
            video.setVideoURI(Uri.parse(videoLink));
        } else {
            ImageView image = new ImageView(this);
            image.setAdjustViewBounds(true);
            image.setScaleType(ImageView.ScaleType.FIT_CENTER);
            content.addView(image, new LinearLayout.LayoutParams(-1, dp(230)));
            dialog.show();
            workers.execute(() -> {
                try {
                    byte[] data = WallpaperApi.request(item.optString("url_img"), "", null, 20 * 1024 * 1024);
                    BitmapFactory.Options decode = new BitmapFactory.Options();
                    decode.inJustDecodeBounds = true;
                    BitmapFactory.decodeByteArray(data, 0, data.length, decode);
                    decode.inJustDecodeBounds = false;
                    decode.inSampleSize = Math.max(1, Math.max(decode.outWidth, decode.outHeight) / 1280);
                    Bitmap bitmap = BitmapFactory.decodeByteArray(data, 0, data.length, decode);
                    runOnUiThread(() -> {
                        if (!dialog.isShowing()) return;
                        if (bitmap == null) hint.setText("Image preview unavailable.");
                        else {
                            image.setImageBitmap(bitmap);
                            hint.setVisibility(View.GONE);
                        }
                    });
                } catch (Exception error) {
                    runOnUiThread(() -> { if (dialog.isShowing()) hint.setText("Image preview unavailable."); });
                }
            });
        }
    }

    private static boolean isWebLink(String value) {
        return value.startsWith("https://") || value.startsWith("http://");
    }

    private void openWeb(String url) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (android.content.ActivityNotFoundException unavailable) {
            info("No browser is available to open this page.");
        }
    }

    private void settings() {
        LinearLayout form = dialogForm();
        form.addView(text("GitHub repository", 14, MUTED, true));
        form.addView(text("lorenwoody/seasonal-wallpapers", 16, INK, false));
        fieldLabel(form, "Branch");
        EditText ref = input("main", branch);
        form.addView(ref);
        fieldLabel(form, "GitHub token");
        EditText token = input(prefs.contains(TokenVault.PREF_KEY) ? "Token stored · enter a replacement" : "Paste your fine-grained token", "");
        token.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        form.addView(token);
        TextView guidance = text("Grant Contents read and write for this repository. The existing Gist token stays in GitHub Actions.", 14, MUTED, false);
        form.addView(guidance);
        CheckBox forget = new CheckBox(this);
        forget.setText("Remove the stored token");
        if (prefs.contains(TokenVault.PREF_KEY)) form.addView(forget);
        submitDialog("GitHub connection", form, "Apply", () -> {
            String newBranch = ref.getText().toString().trim();
            if (!newBranch.matches("[A-Za-z0-9][A-Za-z0-9_./-]{0,99}")) {
                throw new IllegalArgumentException("Enter a valid GitHub branch name.");
            }
            if (!newBranch.equals(branch) && dirty) {
                throw new IllegalArgumentException("Save your draft or pull the current branch before switching branches.");
            }
            String replacement = token.getText().toString().trim();
            if (forget.isChecked()) TokenVault.save(prefs, "");
            else if (!replacement.isEmpty()) TokenVault.save(prefs, replacement);
            if (!branch.equals(newBranch)) {
                branch = newBranch;
                schedule = null;
                selectedCollection = null;
                prefs.edit().putString("branch", branch).remove("snapshot").apply();
                loadRemote();
            } else if (schedule == null) {
                loadRemote();
            } else {
                message = "Connection settings saved.";
                failure = false;
                render();
            }
        });
    }

    private List<String> eligibleCollections(boolean requireItems) {
        List<String> items = schedule.collectionIds();
        if (requireItems) items.removeIf(id -> schedule.items(id).length() == 0);
        return items;
    }

    private void chooseCollection(String label, boolean requireItems, Success<String> selection) {
        List<String> ids = eligibleCollections(requireItems);
        if (ids.isEmpty()) {
            info(requireItems ? "Add a wallpaper to a collection first." : "Create a collection first.");
            return;
        }
        String[] names = ids.stream().map(schedule::name).toArray(String[]::new);
        new AlertDialog.Builder(this).setTitle(label).setItems(names, (dialog, index) -> {
            try {
                selection.run(ids.get(index));
            } catch (Exception error) {
                showError(error);
                render();
            }
        }).show();
    }

    private static JSONArray copy(JSONArray array) {
        try {
            return new JSONArray(array.toString());
        } catch (org.json.JSONException error) {
            throw new IllegalArgumentException(error);
        }
    }

    private static void setAt(JSONArray array, int index, Object value) {
        try {
            array.put(index, value);
        } catch (org.json.JSONException error) {
            throw new IllegalArgumentException(error);
        }
    }

    private static void swap(JSONArray values, int first, int second) {
        Object value = values.opt(first);
        setAt(values, first, values.opt(second));
        setAt(values, second, value);
    }

    private interface Submit { void run() throws Exception; }

    private void submitDialog(String title, LinearLayout form, String button, Submit submit) {
        TextView error = text("", 14, ERROR, false);
        error.setVisibility(View.GONE);
        form.addView(error);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(form);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(title).setView(scroll)
                .setPositiveButton(button, null).setNegativeButton("Cancel", null).create();
        dialog.setOnShowListener(window -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            try {
                submit.run();
                dialog.dismiss();
            } catch (Exception problem) {
                String message = problem instanceof IllegalArgumentException ? problem.getMessage() : "Could not complete this action.";
                error.setText(message);
                error.setVisibility(View.VISIBLE);
            }
        }));
        dialog.show();
    }

    private void confirm(String title, String content, String button, Runnable confirmed) {
        new AlertDialog.Builder(this).setTitle(title).setMessage(content).setNegativeButton("Cancel", null)
                .setPositiveButton(button, (dialog, click) -> confirmed.run()).show();
    }

    private void info(String message) {
        new AlertDialog.Builder(this).setMessage(message).setPositiveButton("OK", null).show();
    }

    private static String requireName(EditText input) {
        String name = input.getText().toString().trim();
        if (name.isEmpty() || name.length() > 150) throw new IllegalArgumentException("Enter a name up to 150 characters.");
        return name;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private LinearLayout column() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    private LinearLayout row() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.HORIZONTAL);
        layout.setGravity(Gravity.CENTER_VERTICAL);
        return layout;
    }

    private LinearLayout.LayoutParams weighted() {
        return new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
    }

    private GradientDrawable background(int color, int radius) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(dp(radius));
        return shape;
    }

    private LinearLayout card(int color) {
        LinearLayout card = column();
        card.setPadding(dp(16), dp(14), dp(16), dp(10));
        card.setBackground(background(color, 16));
        LinearLayout.LayoutParams dimensions = new LinearLayout.LayoutParams(-1, -2);
        dimensions.setMargins(0, dp(7), 0, dp(5));
        card.setLayoutParams(dimensions);
        return card;
    }

    private LinearLayout dialogForm() {
        LinearLayout column = column();
        column.setPadding(dp(22), dp(12), dp(22), dp(10));
        return column;
    }

    private TextView text(String value, int size, int color, boolean bold) {
        TextView text = new TextView(this);
        text.setText(value);
        text.setTextSize(size);
        text.setTextColor(color);
        text.setLineSpacing(dp(2), 1);
        if (bold) text.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return text;
    }

    private void heading(String name) {
        TextView title = text(name, 27, INK, true);
        title.setPadding(0, dp(3), 0, dp(6));
        body.addView(title);
    }

    private void paragraph(String content) {
        TextView paragraph = text(content, 15, MUTED, false);
        paragraph.setPadding(0, dp(6), 0, dp(7));
        body.addView(paragraph);
    }

    private void fieldLabel(LinearLayout form, String name) {
        TextView label = text(name, 14, MUTED, true);
        label.setPadding(0, dp(8), 0, 0);
        form.addView(label);
    }

    private Button action(String label, boolean primary, Runnable handler) {
        Button button = new Button(this);
        button.setText(label);
        button.setTextSize(14);
        button.setAllCaps(false);
        button.setTextColor(primary ? WHITE : INK);
        button.setBackgroundTintList(ColorStateList.valueOf(primary ? GREEN : PALE));
        button.setMinWidth(0);
        button.setMinimumWidth(0);
        button.setPadding(dp(10), 0, dp(10), 0);
        button.setMinHeight(dp(48));
        button.setEnabled(!busy);
        if (handler != null) button.setOnClickListener(view -> handler.run());
        return button;
    }

    private EditText input(String hint, String value) {
        EditText edit = new EditText(this);
        edit.setSingleLine(true);
        edit.setHint(hint);
        edit.setText(value);
        edit.setTextSize(16);
        edit.setSelectAllOnFocus(false);
        return edit;
    }

    private Spinner spinner(String[] labels) {
        Spinner spinner = new Spinner(this);
        ArrayAdapter<String> adapter = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, labels);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spinner.setAdapter(adapter);
        spinner.setMinimumHeight(dp(46));
        return spinner;
    }
}
