package org.coursecalendar;

import android.Manifest;
import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.text.InputType;
import android.text.TextUtils;
import android.view.*;
import android.widget.*;

import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.*;

public final class MainActivity extends Activity {

    private static final int PAPER = 0xfffaf9f3;
    private static final int WHITE = 0xffffffff;
    private static final int INK = 0xff172f30;
    private static final int MUTED = 0xff526462;
    private static final int ACCENT = 0xff006b61;
    private static final int MINT = 0xffe0f3ed;
    private static final int LIGHT_MINT = 0xff97e6d0;
    private static final int LIGHT_INK = 0xffbdcfcb;
    private static final int LINE = 0xffdce3dd;
    private static final int SOFT = 0xfff0f2ed;
    private static final int DARK_SOFT = 0xff294544;

    private final String[] tabs = {"今天", "本周", "待交", "归档"};

    private LinearLayout page;
    private LinearLayout content;
    private LinearLayout recent;
    private LinearLayout navigation;
    private LinearLayout list;
    private ScrollView scroll;
    private TextView headerDate;
    private TextView syncStatus;
    private TextView permissionStatus;

    private final Button[] tabButtons = new Button[4];

    private int tab = 0;
    private int side;
    private boolean askExactAfterPermission;
    private boolean resumed;

    private final Runnable updateClock = () -> {
        if (!resumed || isFinishing() || isDestroyed()) return;
        try {
            refresh();
        } catch (Exception e) {
            error(e);
        }
    };

    // ---------------------------------------------------------------------
    // Common UI components
    // ---------------------------------------------------------------------

    private int dp(int value) {
        return Math.round(
            value * getResources().getDisplayMetrics().density
        );
    }

    private boolean compact() {
        return getResources().getConfiguration().screenWidthDp < 360
            || getResources().getConfiguration().fontScale > 1.25f;
    }

    private LinearLayout.LayoutParams full() {
        return new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        );
    }

    private LinearLayout.LayoutParams weighted() {
        return new LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
        );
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
        layout.setBaselineAligned(false);
        return layout;
    }

    private void padding(View view, int left, int top,
                         int right, int bottom) {
        view.setPadding(
            dp(left), dp(top), dp(right), dp(bottom)
        );
    }

    private void pad(View view, int value) {
        padding(view, value, value, value, value);
    }

    private void gap(LinearLayout parent, int height) {
        View spacer = new View(this);
        spacer.setImportantForAccessibility(
            View.IMPORTANT_FOR_ACCESSIBILITY_NO
        );
        parent.addView(
            spacer,
            new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(height)
            )
        );
    }

    private void horizontalGap(LinearLayout parent, int width) {
        View spacer = new View(this);
        spacer.setImportantForAccessibility(
            View.IMPORTANT_FOR_ACCESSIBILITY_NO
        );
        parent.addView(
            spacer,
            new LinearLayout.LayoutParams(dp(width), 1)
        );
    }

    private GradientDrawable surface(int color, int radius) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color);
        drawable.setCornerRadius(dp(radius));
        return drawable;
    }

    private GradientDrawable outlined(int color, int radius) {
        GradientDrawable drawable = surface(color, radius);
        drawable.setStroke(Math.max(1, dp(1)), LINE);
        return drawable;
    }

    private RippleDrawable ripple(int color, int radius) {
        int feedback = color == ACCENT || color == INK
            ? 0x30ffffff : 0x18006b61;

        return new RippleDrawable(
            ColorStateList.valueOf(feedback),
            surface(color, radius),
            null
        );
    }

    private TextView label(String text, int size, int color) {
        TextView view = new TextView(this);
        view.setText(text);
        view.setTextSize(size);
        view.setTextColor(color);
        view.setIncludeFontPadding(true);
        view.setLineSpacing(dp(1), 1f);
        view.setBreakStrategy(
            android.text.Layout.BREAK_STRATEGY_HIGH_QUALITY
        );
        view.setHyphenationFrequency(
            android.text.Layout.HYPHENATION_FREQUENCY_NONE
        );
        return view;
    }

    private TextView strong(String text, int size, int color) {
        TextView view = label(text, size, color);
        view.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return view;
    }

    private Button button(String text, int foreground, int background) {
        Button view = new Button(this, null, 0);
        view.setAllCaps(false);
        view.setText(text);
        view.setTextSize(15);
        view.setTextColor(foreground);
        view.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        view.setGravity(Gravity.CENTER);
        view.setMinWidth(0);
        view.setMinimumWidth(0);
        view.setMinHeight(dp(48));
        view.setMinimumHeight(dp(48));
        view.setSingleLine(false);
        view.setMaxLines(Integer.MAX_VALUE);
        view.setEllipsize(null);
        view.setIncludeFontPadding(true);
        view.setBackground(ripple(background, 12));
        view.setStateListAnimator(null);
        view.setElevation(0);
        padding(view, 12, 10, 12, 10);
        return view;
    }

    private Button primary(String text) {
        return button(text, WHITE, ACCENT);
    }

    private Button secondary(String text) {
        return button(text, ACCENT, MINT);
    }

    private Button quiet(String text) {
        return button(text, MUTED, WHITE);
    }

    private TextView fieldLabel(String text) {
        TextView view = strong(text, 14, INK);
        padding(view, 0, 0, 0, 6);
        return view;
    }

    private EditText input(String hint) {
        EditText view = new EditText(this);
        view.setTextSize(16);
        view.setTextColor(INK);
        view.setHintTextColor(MUTED);
        view.setHint(hint);
        view.setSingleLine(true);
        view.setBackground(outlined(PAPER, 12));
        view.setMinimumHeight(dp(52));
        view.setHighlightColor(0x55006b61);
        padding(view, 14, 12, 14, 12);
        return view;
    }

    private void divider(LinearLayout parent) {
        View line = new View(this);
        line.setBackgroundColor(LINE);
        line.setImportantForAccessibility(
            View.IMPORTANT_FOR_ACCESSIBILITY_NO
        );

        LinearLayout.LayoutParams params =
            new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                Math.max(1, dp(1))
            );

        parent.addView(line, params);
    }

    private void heading(TextView view) {
        if (Build.VERSION.SDK_INT >= 28) {
            view.setAccessibilityHeading(true);
        }
    }

    private String format(long time, String pattern) {
        return new SimpleDateFormat(
            pattern, Locale.CHINA
        ).format(new Date(time));
    }

    private String dateLabel(long time, long today, long tomorrow) {
        if (time >= today && time < tomorrow) {
            return "今天";
        }

        Calendar next = Calendar.getInstance();
        next.setTimeInMillis(tomorrow);
        next.add(Calendar.DATE, 1);

        if (time >= tomorrow && time < next.getTimeInMillis()) {
            return "明天";
        }

        Calendar previous = Calendar.getInstance();
        previous.setTimeInMillis(today);
        previous.add(Calendar.DATE, -1);

        if (time >= previous.getTimeInMillis() && time < today) {
            return "昨天";
        }

        return format(time, "yyyy").equals(format(today, "yyyy"))
            ? format(time, "M月d日")
            : format(time, "yyyy年M月d日");
    }

    private String groupDate(long time, long today, long tomorrow) {
        String relative = dateLabel(time, today, tomorrow);

        if ("今天".equals(relative)
            || "明天".equals(relative)
            || "昨天".equals(relative)) {
            return relative + "  ·  " + format(time, "M月d日 E");
        }

        return relative + "  " + format(time, "E");
    }

    // ---------------------------------------------------------------------
    // Small native vector marks
    // ---------------------------------------------------------------------

    private final class CalendarMark extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF bounds = new RectF();
        private final Path check = new Path();

        CalendarMark() {
            super(MainActivity.this);
            setImportantForAccessibility(
                View.IMPORTANT_FOR_ACCESSIBILITY_NO
            );
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);

            float scale = Math.min(getWidth(), getHeight()) / 40f;

            canvas.save();
            canvas.translate(
                (getWidth() - 40f * scale) / 2f,
                (getHeight() - 40f * scale) / 2f
            );
            canvas.scale(scale, scale);

            paint.setStyle(Paint.Style.FILL);
            paint.setColor(MINT);

            bounds.set(2, 5, 38, 39);
            canvas.drawRoundRect(bounds, 10, 10, paint);

            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(2.3f);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeJoin(Paint.Join.ROUND);
            paint.setColor(ACCENT);

            bounds.set(6, 8, 34, 35);
            canvas.drawRoundRect(bounds, 6, 6, paint);

            canvas.drawLine(6, 16, 34, 16, paint);
            canvas.drawLine(13, 5, 13, 11, paint);
            canvas.drawLine(27, 5, 27, 11, paint);

            check.reset();
            check.moveTo(14, 25);
            check.lineTo(18, 29);
            check.lineTo(26, 21);
            canvas.drawPath(check, paint);

            canvas.restore();
        }
    }

    private final class SettingsButton extends ImageButton {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

        SettingsButton() {
            super(MainActivity.this, null, 0);
            setBackground(ripple(WHITE, 24));
            setContentDescription("同步与提醒设置");
            setTooltipText("同步与提醒");
            setMinimumWidth(dp(48));
            setMinimumHeight(dp(48));
            setStateListAnimator(null);
            setElevation(0);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);

            float scale = dp(24) / 24f;

            canvas.save();
            canvas.translate(
                (getWidth() - 24f * scale) / 2f,
                (getHeight() - 24f * scale) / 2f
            );
            canvas.scale(scale, scale);

            paint.setColor(INK);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(1.8f);
            paint.setStrokeCap(Paint.Cap.ROUND);

            canvas.drawLine(3, 7, 7, 7, paint);
            canvas.drawLine(13, 7, 21, 7, paint);
            canvas.drawCircle(10, 7, 3, paint);

            canvas.drawLine(3, 17, 11, 17, paint);
            canvas.drawLine(17, 17, 21, 17, paint);
            canvas.drawCircle(14, 17, 3, paint);

            canvas.restore();
        }
    }

    // ---------------------------------------------------------------------
    // Lifecycle
    // ---------------------------------------------------------------------

    @Override
    public void onCreate(Bundle state) {
        setTheme(android.R.style.Theme_Material_Light_NoActionBar);
        super.onCreate(state);

        if (state != null) {
            tab = state.getInt("tab", 0);
            if (tab < 0 || tab >= tabs.length) tab = 0;
        }

        BackgroundSync.reconcile(this);
        render();
    }

    @Override protected void onStart() {
        super.onStart();
        refreshFromService(false);
    }

    @Override
    protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putInt("tab", tab);
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;

        try {
            Schedule.reconcile(this);
            if (list != null) refresh();
            updateSettingsStatus();
        } catch (Exception e) {
            error(e);
        }
    }

    @Override
    protected void onPause() {
        resumed = false;
        if (page != null) {
            page.removeCallbacks(updateClock);
        }
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        if (page != null) {
            page.removeCallbacks(updateClock);
        }
        super.onDestroy();
    }

    private void error(Exception exception) {
        android.util.Log.e(
            "CourseCalendar", "操作失败", exception
        );

        if (isFinishing() || isDestroyed()) return;

        new AlertDialog.Builder(this)
            .setTitle("操作失败")
            .setMessage("请检查本机存储与提醒权限。原有数据将保留。")
            .setPositiveButton("知道了", null)
            .show();
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }

    // ---------------------------------------------------------------------
    // Main screen
    // ---------------------------------------------------------------------

    private void render() {
        side = compact() ? 16 : 22;

        Window window = getWindow();
        window.setStatusBarColor(PAPER);
        window.setNavigationBarColor(PAPER);

        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false);

            WindowInsetsController controller =
                window.getDecorView().getWindowInsetsController();

            if (controller != null) {
                int appearance =
                    WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                    | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;

                controller.setSystemBarsAppearance(
                    appearance, appearance
                );
            }
        } else {
            window.getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
                | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
            );
        }

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(PAPER);

        if (Build.VERSION.SDK_INT >= 30) {
            root.setOnApplyWindowInsetsListener((view, insets) -> {
                android.graphics.Insets bars = insets.getInsets(
                    WindowInsets.Type.systemBars()
                    | WindowInsets.Type.displayCutout()
                );

                view.setPadding(
                    bars.left, bars.top, bars.right, bars.bottom
                );
                return insets;
            });
        }

        page = new LinearLayout(this) {
            @Override
            protected void onMeasure(int widthSpec, int heightSpec) {
                int width = MeasureSpec.getSize(widthSpec);

                if (width > dp(680)) {
                    widthSpec = MeasureSpec.makeMeasureSpec(
                        dp(680), MeasureSpec.EXACTLY
                    );
                }

                super.onMeasure(widthSpec, heightSpec);
            }
        };

        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(PAPER);

        root.addView(
            page,
            new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
                Gravity.CENTER_HORIZONTAL
            )
        );

        setContentView(root);

        if (Build.VERSION.SDK_INT >= 30) {
            root.requestApplyInsets();
        }

        scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);

        page.addView(
            scroll,
            new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
        );

        content = column();
        padding(content, side, 0, side, 12);

        scroll.addView(
            content,
            new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        );

        buildHeader();

        recent = column();
        content.addView(recent, full());

        navigation = row();
        navigation.setGravity(Gravity.CENTER_VERTICAL);
        navigation.setBackground(outlined(WHITE, 16));
        pad(navigation, 4);

        content.addView(navigation, full());

        for (int i = 0; i < tabs.length; i++) {
            final int index = i;

            Button item = button(tabs[i], MUTED, WHITE);
            item.setTextSize(15);
            padding(item, 4, 10, 4, 10);

            item.setOnClickListener(view -> selectTab(index));

            item.setMinimumHeight(dp(48));
            tabButtons[i] = item;

            navigation.addView(
                item,
                new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
                )
            );

            if (i < tabs.length - 1) {
                horizontalGap(navigation, 3);
            }
        }

        list = column();
        content.addView(list, full());

        LinearLayout footer = column();
        footer.setBackgroundColor(PAPER);
        padding(footer, side, 10, side, 14);

        Button add = primary("＋  新建作业");
        add.setTextSize(17);
        add.setMinHeight(dp(54));
        add.setMinimumHeight(dp(54));
        add.setBackground(ripple(ACCENT, 16));
        add.setContentDescription("新建作业");
        add.setOnClickListener(view -> edit(null));

        footer.addView(add, full());
        page.addView(footer, full());

        refresh();
    }

    private void buildHeader() {
        LinearLayout header = row();
        padding(header, 0, 20, 0, 20);

        CalendarMark mark = new CalendarMark();

        header.addView(
            mark,
            new LinearLayout.LayoutParams(dp(40), dp(40))
        );

        horizontalGap(header, 10);

        LinearLayout text = column();

        TextView brand = strong("课业日历", 23, INK);
        heading(brand);
        text.addView(brand, full());

        headerDate = label("", 13, MUTED);
        padding(headerDate, 0, 2, 0, 0);
        text.addView(headerDate, full());

        header.addView(text, weighted());

        horizontalGap(header, 8);

        SettingsButton settings = new SettingsButton();
        settings.setOnClickListener(view -> showSettings());

        header.addView(
            settings,
            new LinearLayout.LayoutParams(dp(48), dp(48))
        );

        content.addView(header, full());
    }

    private void selectTab(int index) {
        tab = index;

        try {
            refresh();

            scroll.post(() -> {
                if (scroll == null || navigation == null) return;

                int top = Math.max(0, navigation.getTop() - dp(8));

                if (scroll.getScrollY() > top) {
                    scroll.scrollTo(0, top);
                }
            });
        } catch (Exception e) {
            error(e);
        }
    }

    private void showPending() {
        tab = 2;

        try {
            refresh();
            scroll.post(() -> scroll.smoothScrollTo(
                0, Math.max(0, navigation.getTop() - dp(8))
            ));
        } catch (Exception e) {
            error(e);
        }
    }

    private void updateTabs(int[] counts) {
        int available = navigation.getWidth();

        if (available <= 0) {
            available = Math.min(
                getResources().getDisplayMetrics().widthPixels,
                dp(680)
            ) - dp(side * 2);
        }

        int perTab = Math.max(
            dp(40), (available - dp(14)) / tabs.length - dp(10)
        );

        boolean twoLines = false;

        for (int i = 0; i < tabs.length; i++) {
            String text = tabs[i] + "  " + counts[i];

            if (tabButtons[i].getPaint().measureText(text) > perTab) {
                twoLines = true;
                break;
            }
        }

        for (int i = 0; i < tabs.length; i++) {
            boolean selected = i == tab;
            Button item = tabButtons[i];

            item.setText(
                tabs[i] + (twoLines ? "\n" : "  ") + counts[i]
            );

            item.setTextColor(selected ? ACCENT : MUTED);
            item.setBackground(
                ripple(selected ? MINT : WHITE, 12)
            );
            item.setSelected(selected);

            item.setContentDescription(
                tabs[i] + "，" + counts[i] + "项"
                + (selected ? "，已选中" : "")
            );
        }
    }

    // ---------------------------------------------------------------------
    // Data projection and date grouping
    // ---------------------------------------------------------------------

    private void refresh() {
        long now = System.currentTimeMillis();

        Calendar day = Calendar.getInstance();
        day.setTimeInMillis(now);
        day.set(Calendar.HOUR_OF_DAY, 0);
        day.set(Calendar.MINUTE, 0);
        day.set(Calendar.SECOND, 0);
        day.set(Calendar.MILLISECOND, 0);

        long start = day.getTimeInMillis();

        day.add(Calendar.DATE, 1);
        long tomorrow = day.getTimeInMillis();

        day.setTimeInMillis(start);
        int offset = (day.get(Calendar.DAY_OF_WEEK) + 5) % 7;
        day.add(Calendar.DATE, -offset);

        long week = day.getTimeInMillis();

        day.add(Calendar.DATE, 7);
        long end = day.getTimeInMillis();

        Store store = new Store(this);
        ArrayList<JSONObject> items = new ArrayList<>();

        int[] counts = new int[4];
        java.util.List<JSONObject> archive = Archive.items(store.root);
        counts[3] = archive.size();
        int overdueCount = 0;
        int finishedThisWeek = 0;

        JSONObject upcoming = null;
        JSONObject lastOverdue = null;

        for (int i = 0; i < store.events().length(); i++) {
            JSONObject event = store.events().optJSONObject(i);

            if (event == null) continue;

            String state = event.optString("state");

            if (!"open".equals(state) || !Archive.actionable(store.root, event)) continue;

            long due = event.optLong("due");

            boolean todayItem = due >= start && due < tomorrow;
            boolean weekItem = due >= week && due < end;
            boolean open = "open".equals(state);

            if (todayItem) counts[0]++;
            if (weekItem) counts[1]++;
            if (open) counts[2]++;


            if (open) {
                if (due > now) {
                    if (upcoming == null
                        || due < upcoming.optLong("due")) {
                        upcoming = event;
                    }
                } else {
                    overdueCount++;

                    if (lastOverdue == null
                        || due > lastOverdue.optLong("due")) {
                        lastOverdue = event;
                    }
                }
            }

            if ((tab == 0 && todayItem)
                || (tab == 1 && weekItem)
                || (tab == 2 && open)) {
                items.add(event);
            }
        }

        for (JSONObject done : archive) {
            long at = done.optLong("completedAt", 0);
            if ((at > 0 ? at : done.optLong("due")) >= week
                    && (at > 0 ? at : done.optLong("due")) < end) finishedThisWeek++;
        }
        if (tab == 3) items.addAll(archive);
        items.sort((left, right) -> tab == 3
            ? Long.compare(archiveDate(right), archiveDate(left))
            : Long.compare(left.optLong("due"), right.optLong("due")));

        headerDate.setText(format(now, "M月d日  EEEE"));

        updateTabs(counts);

        if (tab == 3) recent.removeAllViews();
        else buildRecent(upcoming, lastOverdue, overdueCount, finishedThisWeek, start, tomorrow);

        list.removeAllViews();

        if (items.isEmpty()) {
            buildEmptyState(counts);
        } else {
            String previousDate = "";
            LinearLayout group = null;

            for (JSONObject event : items) {
                long due = tab == 3 ? archiveDate(event) : event.optLong("due");
                String dateKey = format(due, "yyyyMMdd");

                if (!dateKey.equals(previousDate)) {
                    previousDate = dateKey;

                    TextView date = strong(
                        groupDate(due, start, tomorrow),
                        16, INK
                    );

                    heading(date);
                    padding(date, 2, 24, 0, 10);
                    list.addView(date, full());

                    group = column();
                    group.setBackground(outlined(WHITE, 17));
                    padding(group, 16, 0, 16, 0);

                    list.addView(group, full());
                } else if (group != null) {
                    divider(group);
                }

                if (group != null) {
                    group.addView(
                        taskView(event, now, false, null),
                        full()
                    );
                }
            }

            gap(list, 8);
        }

        updateSettingsStatus();

        // Only redraw visible UI when the next displayed time boundary
        // is reached. Alarm scheduling remains entirely in Schedule.
        page.removeCallbacks(updateClock);

        if (resumed) {
            long nextBoundary = tomorrow;

            if (upcoming != null) {
                nextBoundary = Math.min(
                    nextBoundary, upcoming.optLong("due")
                );
            }

            long delay = Math.max(
                500L,
                nextBoundary - System.currentTimeMillis() + 250L
            );

            page.postDelayed(updateClock, delay);
        }
    }

    private void buildRecent(JSONObject upcoming,
                             JSONObject lastOverdue,
                             int overdueCount,
                             int finishedThisWeek,
                             long today,
                             long tomorrow) {

        recent.removeAllViews();

        JSONObject target = upcoming != null
            ? upcoming : lastOverdue;

        if (target == null) {
            if (finishedThisWeek > 0) {
                LinearLayout summary = column();
                summary.setBackground(surface(MINT, 18));
                padding(summary, 18, 16, 18, 16);

                summary.addView(
                    strong("暂无待交作业", 19, INK),
                    full()
                );

                gap(summary, 4);

                summary.addView(
                    label(
                        "本周已完成 " + finishedThisWeek + " 项作业",
                        14, ACCENT
                    ),
                    full()
                );

                recent.addView(summary, full());
                gap(recent, 18);
            }

            return;
        }

        boolean overdue = upcoming == null;
        long due = target.optLong("due");

        LinearLayout feature = column();
        feature.setBackground(ripple(INK, 21));
        padding(feature, 20, 18, 20, 20);
        feature.setClickable(true);
        feature.setFocusable(true);

        LinearLayout caption = row();

        View dot = new View(this);
        dot.setBackground(surface(LIGHT_MINT, 5));
        dot.setImportantForAccessibility(
            View.IMPORTANT_FOR_ACCESSIBILITY_NO
        );

        caption.addView(
            dot,
            new LinearLayout.LayoutParams(dp(8), dp(8))
        );

        horizontalGap(caption, 8);

        String captionText = overdue ? "最近逾期" : "最近待交";

        TextView captionLabel = strong(
            captionText, 14, LIGHT_MINT
        );

        caption.addView(captionLabel, weighted());

        horizontalGap(caption, 8);

        TextView detail = label("详情  ›", 14, LIGHT_INK);
        caption.addView(detail);

        feature.addView(caption, full());

        gap(feature, 12);

        String name = target.optString("title");
        TextView title = strong(name, 23, WHITE);

        title.setMaxLines(3);
        title.setEllipsize(TextUtils.TruncateAt.END);
        title.setLineSpacing(dp(3), 1f);

        feature.addView(title, full());

        gap(feature, 14);

        String dueText = dateLabel(due, today, tomorrow)
            + "  " + format(due, "HH:mm") + " 截止";

        TextView deadline = strong(dueText, 17, LIGHT_MINT);
        feature.addView(deadline, full());

        feature.setContentDescription(
            captionText + "，" + name + "，" + dueText
            + "，查看作业详情"
        );

        feature.setOnClickListener(view -> showTask(target));

        recent.addView(feature, full());

        if (overdueCount > 0) {
            gap(recent, 5);

            String text = upcoming != null
                ? "另有 " + overdueCount + " 项已逾期，查看待交作业  ›"
                : "共 " + overdueCount + " 项已逾期，查看全部  ›";

            Button overdueButton = button(text, INK, PAPER);
            overdueButton.setTextSize(14);
            overdueButton.setGravity(
                Gravity.START | Gravity.CENTER_VERTICAL
            );

            padding(overdueButton, 4, 8, 4, 8);
            overdueButton.setOnClickListener(view -> showPending());

            recent.addView(overdueButton, full());
            gap(recent, 8);
        } else {
            gap(recent, 18);
        }
    }

    private static long archiveDate(JSONObject event) {
        long completed = event.optLong("completedAt", 0);
        return completed > 0 ? completed : event.optLong("due");
    }

    private void buildEmptyState(int[] counts) {
        LinearLayout empty = column();
        empty.setGravity(Gravity.CENTER_HORIZONTAL);
        padding(empty, 14, 34, 14, 30);

        CalendarMark mark = new CalendarMark();

        empty.addView(
            mark,
            new LinearLayout.LayoutParams(dp(48), dp(48))
        );

        gap(empty, 14);

        String title;
        String explanation;

        if (tab == 0) {
            title = "今天没有截止的作业";
            explanation = counts[2] > 0
                ? "可在「待交」中查看其他日期的作业。"
                : "新建作业后，可以在这里查看当天的安排。";
        } else if (tab == 1) {
            title = "本周没有截止的作业";
            explanation = counts[2] > 0
                ? "其他日期的作业可在「待交」中查看。"
                : "本周的作业将按截止日期排列。";
        } else {
            title = tab == 3 ? "暂无已完成事项" : "暂无待交作业";
            explanation = tab == 3 ? "打勾后会在这里保留完成记录。"
                : "打勾的作业可在「归档」查看。";
        }

        TextView headline = strong(title, 18, INK);
        headline.setGravity(Gravity.CENTER);
        empty.addView(headline, full());

        gap(empty, 7);

        TextView description = label(explanation, 14, MUTED);
        description.setGravity(Gravity.CENTER);
        description.setLineSpacing(dp(3), 1f);
        empty.addView(description, full());

        if (tab < 2 && counts[2] > 0) {
            gap(empty, 16);

            Button pending = secondary(
                "查看待交作业（" + counts[2] + "）"
            );

            pending.setOnClickListener(view -> showPending());
            empty.addView(pending);
        }

        list.addView(empty, full());
    }

    // ---------------------------------------------------------------------
    // Task rows and detail dialog
    // ---------------------------------------------------------------------

    private String sourceText(JSONObject event) {
        if (!Store.remote(event)) {
            return "手动创建";
        }

        JSONObject source = event.optJSONObject("source");

        String type = source == null
            ? "" : source.optString("type").trim();

        return type.isEmpty()
            ? "服务导入" : "服务导入 · " + type;
    }

    private String reminderText(JSONObject event) {
        return event.optBoolean("ring")
            ? "响铃闹钟" : "普通提醒";
    }

    private LinearLayout taskView(JSONObject event,
                                  long now,
                                  boolean detail,
                                  Dialog parentDialog) {

        LinearLayout task = column();

        padding(
            task, 0, detail ? 0 : 16,
            0, detail ? 0 : 14
        );

        String state = event.optString("state");
        long due = event.optLong("due");

        boolean done = "done".equals(state);
        boolean open = "open".equals(state);
        boolean overdue = open && due <= now;
        boolean remote = Store.remote(event);

        String stateText;

        if (done) {
            stateText = "已完成";
        } else if (overdue) {
            stateText = "已逾期";
        } else if (open) {
            stateText = "待交";
        } else {
            stateText = "状态未知";
        }

        String deadline = detail
            ? format(due, "yyyy年M月d日 E HH:mm") + " 截止"
            : format(due, "HH:mm") + " 截止";

        if (detail || compact()) {
            TextView time = strong(
                deadline, 15, done ? MUTED : INK
            );

            task.addView(time, full());

            gap(task, 5);

            TextView status = strong(
                stateText,
                13,
                done ? MUTED : overdue ? INK : ACCENT
            );

            status.setBackground(surface(
                done ? SOFT : overdue ? LINE : MINT,
                8
            ));

            padding(status, 9, 4, 9, 4);
            task.addView(status);
        } else {
            LinearLayout top = row();

            TextView time = strong(
                deadline, 15, done ? MUTED : INK
            );

            top.addView(time, weighted());
            horizontalGap(top, 8);

            TextView status = strong(
                stateText,
                13,
                done ? MUTED : overdue ? INK : ACCENT
            );

            status.setBackground(surface(
                done ? SOFT : overdue ? LINE : MINT,
                8
            ));

            padding(status, 9, 4, 9, 4);
            top.addView(status);

            task.addView(top, full());
        }

        gap(task, 9);

        TextView title = strong(
            event.optString("title"),
            detail ? 21 : 18,
            done ? MUTED : INK
        );

        title.setSingleLine(false);
        title.setMaxLines(Integer.MAX_VALUE);
        title.setEllipsize(null);
        title.setLineSpacing(dp(3), 1f);
        title.setTextIsSelectable(detail);

        task.addView(title, full());

        gap(task, 7);

        String metadata = sourceText(event);

        if (!done) {
            metadata += "  ·  " + reminderText(event);
        }

        TextView meta = label(metadata, 14, MUTED);
        meta.setLineSpacing(dp(2), 1f);

        task.addView(meta, full());

        if (done) {
            long at = event.optLong("completedAt", 0);
            if (at > 0) {
                gap(task, 6);
                task.addView(label(format(at, "M月d日 HH:mm") + " 已完成", 14, MUTED), full());
            }
            return task;
        }
        if (remote) {
            if (open) {
                gap(task, 8);
                task.addView(completeButton(event, parentDialog), full());
            }
            if (detail) {
                gap(task, 16);

                TextView readonly = label(
                    "截止时间由服务提供；完成状态记录在本机。",
                    14, MUTED
                );

                readonly.setBackground(surface(SOFT, 12));
                pad(readonly, 12);

                task.addView(readonly, full());
            }

            return task;
        }

        gap(task, 10);

        LinearLayout actions = row();

        Button editButton = quiet("编辑");
        editButton.setTextColor(ACCENT);
        editButton.setTextSize(14);
        padding(editButton, 6, 9, 6, 9);
        editButton.setContentDescription(
            "编辑作业，" + event.optString("title")
        );

        editButton.setOnClickListener(view -> {
            if (parentDialog != null) parentDialog.dismiss();
            edit(event);
        });

        if (!open) {
            actions.addView(editButton);
            task.addView(actions, full());
            return task;
        }

        Button cancelButton = quiet("取消");
        cancelButton.setTextSize(14);

        padding(cancelButton, 6, 9, 6, 9);

        cancelButton.setContentDescription(
            "取消作业，" + event.optString("title")
        );

        cancelButton.setOnClickListener(view ->
            new AlertDialog.Builder(this)
                .setMessage("取消这项作业及其提醒？")
                .setNegativeButton("返回", null)
                .setPositiveButton("取消作业", (dialog, which) -> {
                    if (parentDialog != null) parentDialog.dismiss();
                    change(event, "cancelled");
                })
                .show()
        );

        Button completeButton = completeButton(event, parentDialog);
        actions.addView(editButton, weighted());
        horizontalGap(actions, 4);
        actions.addView(cancelButton, weighted());
        horizontalGap(actions, 8);
        actions.addView(completeButton, weighted());

        task.addView(actions, full());

        return task;
    }

    private Button completeButton(JSONObject event, Dialog parentDialog) {
        Button button = secondary("✓ 完成");
        button.setTextSize(15);
        padding(button, 6, 9, 6, 9);
        button.setContentDescription("标记完成，" + event.optString("title"));
        button.setOnClickListener(view -> {
            try {
                Store store = new Store(this);
                JSONObject current = store.find(event.optString("id"));
                if (!Archive.complete(store.root, current, System.currentTimeMillis())) return;
                store.save();
                Schedule.reconcile(this);
                if (parentDialog != null) parentDialog.dismiss();
                refresh();
                toast("已移到归档");
            } catch (Exception exception) { error(exception); }
        });
        return button;
    }

    private void showTask(JSONObject event) {
        LinearLayout form = dialogContent("作业详情");
        Dialog dialog = createDialog("作业详情", form);

        form.addView(
            taskView(
                event,
                System.currentTimeMillis(),
                true,
                dialog
            ),
            full()
        );

        gap(form, 16);

        Button close = button("返回", INK, SOFT);
        close.setOnClickListener(view -> dialog.dismiss());

        form.addView(close, full());

        showDialogWindow(dialog);
    }

    private void change(JSONObject event, String state) {
        try {
            Store store = new Store(this);
            JSONObject current = store.find(event.optString("id"));

            if (current == null) return;

            store.revise(
                current,
                current.optString("title"),
                current.optLong("due"),
                current.optBoolean("ring"),
                state
            );

            Schedule.schedule(this, current);
            refresh();
        } catch (Exception exception) {
            error(exception);
        }
    }

    // ---------------------------------------------------------------------
    // Dialog components
    // ---------------------------------------------------------------------

    private LinearLayout dialogContent(String title) {
        LinearLayout form = column();

        int inset = compact() ? 18 : 24;
        padding(form, inset, 22, inset, 20);

        TextView heading = strong(title, 22, INK);
        heading(heading);

        form.addView(heading, full());
        gap(form, 20);

        return form;
    }

    private Dialog createDialog(String title, LinearLayout form) {
        Dialog dialog = new Dialog(
            this, android.R.style.Theme_Material_Light_Dialog
        );

        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setTitle(title);
        dialog.setCanceledOnTouchOutside(true);

        ScrollView container = new ScrollView(this);
        container.setVerticalScrollBarEnabled(true);
        container.setFillViewport(false);
        container.setOverScrollMode(
            View.OVER_SCROLL_IF_CONTENT_SCROLLS
        );

        container.addView(
            form,
            new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        );

        dialog.setContentView(container);

        Window window = dialog.getWindow();

        if (window != null) {
            window.setBackgroundDrawable(surface(WHITE, 22));

            window.setSoftInputMode(
                WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                | WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN
            );

            window.setGravity(Gravity.CENTER);
        }

        return dialog;
    }

    private void showDialogWindow(Dialog dialog) {
        dialog.show();

        Window window = dialog.getWindow();

        if (window != null) {
            int available = getResources()
                .getDisplayMetrics().widthPixels;

            if (page != null && page.getWidth() > 0) {
                available = page.getWidth();
            }

            int margin = compact() ? 14 : 22;
            int width = Math.min(
                dp(500),
                Math.max(dp(180), available - dp(margin * 2))
            );

            window.setLayout(
                width,
                WindowManager.LayoutParams.WRAP_CONTENT
            );
        }
    }

    private void addDialogActions(LinearLayout parent,
                                  Button back,
                                  Button confirm) {
        gap(parent, 22);

        if (compact()) {
            parent.addView(confirm, full());
            gap(parent, 6);
            parent.addView(back, full());
        } else {
            LinearLayout actions = row();
            actions.addView(back, weighted());
            horizontalGap(actions, 10);
            actions.addView(confirm, weighted());
            parent.addView(actions, full());
        }
    }

    // ---------------------------------------------------------------------
    // Sync and permission status
    // ---------------------------------------------------------------------

    private void refreshFromService(boolean manual) {
        Sync.refresh(this, message -> {
            if (isFinishing() || isDestroyed()) return;

            try {
                refresh();
            } catch (RuntimeException exception) {
                error(exception);
                return;
            }

            if (manual) {
                Toast.makeText(
                    this, message, Toast.LENGTH_SHORT
                ).show();
            }
        });
    }

    private String syncDescription() {
        if (Sync.busy()) {
            return "正在同步作业…";
        }

        try {
            SyncSettings.Config configuration =
                new SyncSettings(this).load();

            if (configuration == null) {
                return "同步未启用";
            }

            return "已配置 HTTPS 同步";
        } catch (Exception ignored) {
            return "无法读取同步配置";
        }
    }

    private String notificationDescription() {
        if (Build.VERSION.SDK_INT >= 33
            && checkSelfPermission(
                Manifest.permission.POST_NOTIFICATIONS
            ) != PackageManager.PERMISSION_GRANTED) {
            return "通知权限未授权";
        }

        try {
            NotificationManager manager =
                (NotificationManager) getSystemService(
                    Context.NOTIFICATION_SERVICE
                );

            if (manager == null) {
                return "无法读取应用通知状态";
            }

            return manager.areNotificationsEnabled()
                ? "应用通知已开启"
                : "应用通知已关闭";
        } catch (Exception ignored) {
            return "无法读取应用通知状态";
        }
    }

    private String exactDescription() {
        if (Build.VERSION.SDK_INT < 31) {
            return "当前系统无需单独申请精确闹钟权限";
        }

        try {
            return Schedule.exactAllowed(this)
                ? "精确闹钟已授权"
                : "精确闹钟未授权，提醒可能延迟";
        } catch (Exception ignored) {
            return "无法读取精确闹钟权限";
        }
    }

    private String reminderDescription() {
        return notificationDescription()
            + "\n" + exactDescription();
    }

    private void updateSettingsStatus() {
        if (syncStatus != null) {
            syncStatus.setText(syncDescription());
        }

        if (permissionStatus != null) {
            permissionStatus.setText(reminderDescription());
        }
    }

    private void showSettings() {
        LinearLayout form = dialogContent("同步与提醒");
        Dialog dialog = createDialog("同步与提醒", form);

        TextView syncHeading = strong("作业同步", 17, INK);
        heading(syncHeading);
        form.addView(syncHeading, full());

        gap(form, 8);

        TextView currentSync = label(
            syncDescription(), 15, ACCENT
        );

        syncStatus = currentSync;
        form.addView(currentSync, full());

        gap(form, 6);

        TextView explanation = label(
            "启用后，打开应用或手动刷新时会拉取服务作业并提交回执。",
            14, MUTED
        );

        explanation.setLineSpacing(dp(3), 1f);
        form.addView(explanation, full());

        gap(form, 14);

        Button refreshButton = secondary("刷新服务作业");

        refreshButton.setOnClickListener(view -> {
            dialog.dismiss();
            refreshFromService(true);
        });

        form.addView(refreshButton, full());

        gap(form, 8);

        Button configure = button("同步设置", INK, SOFT);

        configure.setOnClickListener(view -> {
            dialog.dismiss();
            editSyncSettings();
        });

        form.addView(configure, full());

        gap(form, 22);
        divider(form);
        gap(form, 20);

        TextView reminderHeading = strong("提醒权限", 17, INK);
        heading(reminderHeading);
        form.addView(reminderHeading, full());

        gap(form, 10);

        TextView currentPermissions = label(
            reminderDescription(), 14, INK
        );

        currentPermissions.setLineSpacing(dp(5), 1f);
        currentPermissions.setBackground(surface(SOFT, 12));
        pad(currentPermissions, 14);

        permissionStatus = currentPermissions;
        form.addView(currentPermissions, full());

        gap(form, 10);

        TextView permissionHint = label(
            "保存作业时，应用会按所选提醒方式申请所需权限。",
            13, MUTED
        );

        permissionHint.setLineSpacing(dp(2), 1f);
        form.addView(permissionHint, full());

        gap(form, 20);
        divider(form);
        gap(form, 14);
        Button clearArchive = quiet("清空已完成归档");
        clearArchive.setOnClickListener(view -> new AlertDialog.Builder(this)
            .setTitle("清空已完成归档？")
            .setMessage("只清除本机的完成记录，不影响待交事项。此操作不可撤销。")
            .setNegativeButton("返回", null)
            .setPositiveButton("清空归档", (confirm, which) -> {
                try {
                    Store store = new Store(this);
                    int count = Archive.clear(store.root);
                    if (count > 0) {
                        store.save();
                        Schedule.reconcile(this);
                        refresh();
                    }
                    toast(count == 0 ? "没有可清除的记录" : "已清除 " + count + " 项完成记录");
                } catch (Exception exception) { error(exception); }
            }).show());
        form.addView(clearArchive, full());

        gap(form, 20);

        Button close = primary("返回");
        close.setOnClickListener(view -> dialog.dismiss());

        form.addView(close, full());

        dialog.setOnDismissListener(ignored -> {
            if (syncStatus == currentSync) {
                syncStatus = null;
            }

            if (permissionStatus == currentPermissions) {
                permissionStatus = null;
            }
        });

        showDialogWindow(dialog);
    }

    private void editSyncSettings() {
        SyncSettings settings = new SyncSettings(this);
        SyncSettings.Config current = null;

        try {
            current = settings.load();
        } catch (Exception ignored) {
            toast("同步配置无法读取，请重新输入或关闭");
        }

        String previousOrigin = current == null
            ? "" : current.origin;

        String previousToken = current == null
            ? "" : current.token;

        LinearLayout fields = dialogContent("同步设置");
        Dialog dialog = createDialog("同步设置", fields);

        TextView explanation = label(
            "仅填写你信任的 HTTPS 服务。启用后会在联网时由系统安排后台同步。也可以手动刷新。",
            14, MUTED
        );

        explanation.setLineSpacing(dp(3), 1f);
        fields.addView(explanation, full());

        gap(fields, 18);

        TextView addressLabel = fieldLabel("服务地址");
        fields.addView(addressLabel, full());

        EditText address = input("HTTPS 服务地址");
        address.setSingleLine();

        address.setInputType(
            InputType.TYPE_CLASS_TEXT
            | InputType.TYPE_TEXT_VARIATION_URI
        );

        address.setText(previousOrigin);
        address.setId(View.generateViewId());
        addressLabel.setLabelFor(address.getId());

        fields.addView(address, full());

        gap(fields, 16);

        TextView tokenLabel = fieldLabel("访问令牌");
        fields.addView(tokenLabel, full());

        EditText token = input("访问令牌");
        token.setSingleLine();

        token.setInputType(
            InputType.TYPE_CLASS_TEXT
            | InputType.TYPE_TEXT_VARIATION_PASSWORD
        );

        token.setSaveEnabled(false);
        token.setImportantForAutofill(
            View.IMPORTANT_FOR_AUTOFILL_NO
        );

        token.setId(View.generateViewId());
        tokenLabel.setLabelFor(token.getId());

        fields.addView(token, full());

        if (current != null) {
            gap(fields, 6);
            fields.addView(
                label(
                    "服务地址不变时，留空可保留原令牌。",
                    13, MUTED
                ),
                full()
            );
        }

        gap(fields, 18);

        Button disable = button("关闭同步", INK, SOFT);
        fields.addView(disable, full());

        Button back = quiet("返回");
        Button save = primary("保存并启用");

        addDialogActions(fields, back, save);

        back.setOnClickListener(view -> dialog.dismiss());

        disable.setOnClickListener(view -> {
            if (Sync.busy()) {
                toast("同步正在进行，请稍后再试");
                return;
            }

            try {
                settings.disable();
                dialog.dismiss();
                toast("HTTPS 同步已关闭");
            } catch (Exception ignored) {
                toast("无法保存同步设置");
            }
        });

        save.setOnClickListener(view -> {
            if (Sync.busy()) {
                toast("同步正在进行，请稍后再试");
                return;
            }

            try {
                String origin = HttpsSyncTransport.validateOrigin(
                    address.getText().toString().trim()
                );

                String secret = token.getText().toString();

                if (secret.isEmpty()
                    && origin.equals(previousOrigin)) {
                    secret = previousToken;
                }

                HttpsSyncTransport.validateToken(secret);
                settings.save(origin, secret);

                dialog.dismiss();
                toast("HTTPS 同步已启用");
            } catch (Exception ignored) {
                toast("无法保存，请检查 HTTPS 地址、本服务的令牌和设备存储");
            }
        });

        showDialogWindow(dialog);
    }

    // ---------------------------------------------------------------------
    // Shared create and edit form
    // ---------------------------------------------------------------------

    private void edit(JSONObject original) {
        boolean existing = original != null;

        String dialogTitle = existing ? "编辑作业" : "新建作业";

        LinearLayout form = dialogContent(dialogTitle);
        Dialog dialog = createDialog(dialogTitle, form);

        TextView titleLabel = fieldLabel("作业名称");
        form.addView(titleLabel, full());

        EditText title = input("作业名称");
        title.setSingleLine(true);
        title.setId(View.generateViewId());
        titleLabel.setLabelFor(title.getId());

        if (existing) {
            title.setText(original.optString("title"));
            title.setSelection(title.length());
        }

        form.addView(title, full());

        Calendar time = Calendar.getInstance();

        if (existing) {
            time.setTimeInMillis(original.optLong("due"));
        } else {
            time.add(Calendar.HOUR_OF_DAY, 1);
            time.set(Calendar.SECOND, 0);
            time.set(Calendar.MILLISECOND, 0);
        }

        gap(form, 20);

        form.addView(fieldLabel("截止日期"), full());

        Button date = button("", INK, SOFT);
        date.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        date.setTextSize(16);
        padding(date, 14, 12, 14, 12);

        form.addView(date, full());

        gap(form, 14);

        form.addView(fieldLabel("截止时间"), full());

        Button clock = button("", INK, SOFT);
        clock.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        clock.setTextSize(17);
        padding(clock, 14, 12, 14, 12);

        form.addView(clock, full());

        Runnable update = () -> {
            String dateText = format(
                time.getTimeInMillis(), "yyyy年MM月dd日"
            );

            String timeText = format(
                time.getTimeInMillis(), "HH:mm"
            );

            date.setText(dateText);
            clock.setText(timeText);

            date.setContentDescription(
                "截止日期，" + dateText + "，点击修改"
            );

            clock.setContentDescription(
                "截止时间，" + timeText + "，点击修改"
            );
        };

        update.run();

        date.setOnClickListener(view ->
            new DatePickerDialog(
                this,
                (picker, year, month, day) -> {
                    time.set(Calendar.YEAR, year);
                    time.set(Calendar.MONTH, month);
                    time.set(Calendar.DAY_OF_MONTH, day);
                    update.run();
                },
                time.get(Calendar.YEAR),
                time.get(Calendar.MONTH),
                time.get(Calendar.DAY_OF_MONTH)
            ).show()
        );

        clock.setOnClickListener(view ->
            new TimePickerDialog(
                this,
                (picker, hour, minute) -> {
                    time.set(Calendar.HOUR_OF_DAY, hour);
                    time.set(Calendar.MINUTE, minute);
                    time.set(Calendar.SECOND, 0);
                    time.set(Calendar.MILLISECOND, 0);
                    update.run();
                },
                time.get(Calendar.HOUR_OF_DAY),
                time.get(Calendar.MINUTE),
                true
            ).show()
        );

        gap(form, 20);
        divider(form);
        gap(form, 14);

        TextView reminderHeading = strong("提醒方式", 16, INK);
        form.addView(reminderHeading, full());

        gap(form, 4);

        CheckBox ring = new CheckBox(this);
        ring.setText("创建响铃闹钟");
        ring.setTextSize(15);
        ring.setTextColor(INK);
        ring.setMinHeight(dp(48));
        ring.setMinimumHeight(dp(48));
        ring.setChecked(existing && original.optBoolean("ring"));

        ring.setButtonTintList(
            new ColorStateList(
                new int[][]{
                    new int[]{android.R.attr.state_checked},
                    new int[]{}
                },
                new int[]{ACCENT, MUTED}
            )
        );

        form.addView(ring, full());

        TextView hint = label(
            "未勾选时仅发送普通通知。精确响铃需要精确闹钟权限。",
            13, MUTED
        );

        hint.setLineSpacing(dp(2), 1f);
        form.addView(hint, full());

        gap(form, 10);

        TextView permissions = label(
            reminderDescription(), 13, MUTED
        );

        permissions.setLineSpacing(dp(3), 1f);
        permissions.setBackground(surface(SOFT, 10));
        padding(permissions, 12, 10, 12, 10);

        form.addView(permissions, full());

        Button back = quiet("返回");
        Button save = primary("保存");

        addDialogActions(form, back, save);

        back.setOnClickListener(view -> dialog.dismiss());

        save.setOnClickListener(view -> {
            String name = title.getText().toString().trim();
            long due = time.getTimeInMillis();

            if (name.isEmpty()) {
                title.setError("请输入作业名称");
                title.requestFocus();
                return;
            }

            if (due <= System.currentTimeMillis()) {
                Toast.makeText(
                    this,
                    "请选择未来时间",
                    Toast.LENGTH_SHORT
                ).show();

                return;
            }

            try {
                Store store = new Store(this);
                JSONObject event;

                if (existing) {
                    event = store.find(original.optString("id"));

                    store.revise(
                        event,
                        name,
                        due,
                        ring.isChecked(),
                        event.optString("state")
                    );
                } else {
                    event = store.create(
                        name, due, ring.isChecked()
                    );
                }

                String result = Schedule.schedule(this, event);

                dialog.dismiss();
                refresh();

                Toast.makeText(
                    this, result, Toast.LENGTH_SHORT
                ).show();

                if (Build.VERSION.SDK_INT >= 33
                    && checkSelfPermission(
                        Manifest.permission.POST_NOTIFICATIONS
                    ) != PackageManager.PERMISSION_GRANTED) {

                    askExactAfterPermission = ring.isChecked();

                    requestPermissions(
                        new String[]{
                            Manifest.permission.POST_NOTIFICATIONS
                        },
                        10
                    );
                } else if (ring.isChecked()) {
                    offerExact();
                }
            } catch (Exception exception) {
                error(exception);
            }
        });

        showDialogWindow(dialog);
    }

    // ---------------------------------------------------------------------
    // Original permission flow
    // ---------------------------------------------------------------------

    private void offerExact() {
        if (Build.VERSION.SDK_INT >= 31
            && !Schedule.exactAllowed(this)) {

            new AlertDialog.Builder(this)
                .setTitle("精确闹钟权限")
                .setMessage("未授权时将使用非精确响铃，可能延迟。")
                .setNegativeButton("稍后", null)
                .setPositiveButton("打开设置", (dialog, which) -> {
                    try {
                        startActivity(
                            new Intent(
                                Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                                Uri.parse("package:" + getPackageName())
                            )
                        );
                    } catch (Exception exception) {
                        error(exception);
                    }
                })
                .show();
        }
    }

    @Override
    public void onRequestPermissionsResult(
        int code,
        String[] permissions,
        int[] results
    ) {
        super.onRequestPermissionsResult(
            code, permissions, results
        );

        if (code == 10
            && results.length > 0
            && results[0] != PackageManager.PERMISSION_GRANTED) {

            Toast.makeText(
                this,
                "通知权限未开启，普通提醒可能不可见",
                Toast.LENGTH_LONG
            ).show();
        }

        if (code == 10 && askExactAfterPermission) {
            askExactAfterPermission = false;
            offerExact();
        }
    }
}
