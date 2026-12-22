/*
 * Copyright (C) 2014 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.android.systemui.recents;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.SystemClock;
import android.os.UserHandle;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import com.android.internal.logging.MetricsLogger;
import com.android.systemui.recents.misc.Console;
import com.android.systemui.recents.misc.SystemServicesProxy;
import com.android.systemui.recents.model.RecentsTaskLoadPlan;
import com.android.systemui.recents.model.RecentsTaskLoader;
import com.android.systemui.recents.model.Task;
import com.android.systemui.recents.model.TaskStack;

import java.util.ArrayList;

/**
 * Lightweight icon-and-label Recents switcher tuned for QVGA (240x320),
 * low-RAM (512 MiB), and physical D-pad / T9 keypad navigation.
 */
public class RecentsActivity extends Activity {

    private static final int MAX_VISIBLE_TASKS = 16;

    // Opaque high-contrast palette so focus is unmistakable and blending is skipped on RGB565
    private static final int COLOR_BG = 0xFF0E1318;
    private static final int COLOR_BAR_BG = 0xFF161D26;
    private static final int COLOR_DIVIDER = 0xFF2B3746;
    private static final int COLOR_HEADER_TEXT = 0xFFECEFF1;
    private static final int COLOR_MUTED_TEXT = 0xFF90A4AE;
    private static final int COLOR_HINT_TEXT = 0xFFB0BEC5;
    private static final int COLOR_ROW_NORMAL_FILL = 0xFF182029;
    private static final int COLOR_ROW_NORMAL_STROKE = 0xFF26323F;
    private static final int COLOR_ROW_NORMAL_TEXT = 0xFFCFD8DC;
    private static final int COLOR_ROW_FOCUS_FILL = 0xFF1E88E5;
    private static final int COLOR_ROW_FOCUS_STROKE = 0xFF90CAF9;
    private static final int COLOR_ROW_FOCUS_TEXT = 0xFFFFFFFF;

    RecentsConfiguration mConfig;
    long mLastTabKeyEventTime;

    private final ArrayList<Task> mTasks = new ArrayList<Task>();
    private TaskListAdapter mAdapter;
    private ListView mListView;
    private TextView mCountView;
    private TextView mEmptyView;
    private int mSelectedIndex = 0;

    /** Broadcast receiver to handle messages from AlternateRecentsComponent. */
    final BroadcastReceiver mServiceBroadcastReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            String action = intent.getAction();
            if (Recents.ACTION_HIDE_RECENTS_ACTIVITY.equals(action)) {
                if (intent.getBooleanExtra(Recents.EXTRA_TRIGGERED_FROM_ALT_TAB, false)) {
                    launchSelectedTaskOrHome();
                } else if (intent.getBooleanExtra(Recents.EXTRA_TRIGGERED_FROM_HOME_KEY, false)) {
                    dismissRecentsToHome();
                }
            } else if (Recents.ACTION_TOGGLE_RECENTS_ACTIVITY.equals(action)) {
                launchSelectedTaskOrHome();
            } else if (Recents.ACTION_START_ENTER_ANIMATION.equals(action)) {
                setResultCode(Activity.RESULT_OK);
            }
        }
    };

    /** Broadcast receiver to handle screen-off dismissal. */
    final BroadcastReceiver mSystemBroadcastReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (Intent.ACTION_SCREEN_OFF.equals(intent.getAction())) {
                dismissRecentsToHome();
            }
        }
    };

    private int dp(int value) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, value, getResources().getDisplayMetrics()));
    }

    private View buildContentView() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(COLOR_BG);
        root.setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Compact header bar
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setBackgroundColor(COLOR_BAR_BG);
        header.setPadding(dp(8), dp(4), dp(8), dp(4));

        TextView title = new TextView(this);
        title.setText("Recent Apps");
        title.setTextColor(COLOR_HEADER_TEXT);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        header.addView(title, titleLp);

        mCountView = new TextView(this);
        mCountView.setTextColor(COLOR_MUTED_TEXT);
        mCountView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        header.addView(mCountView);

        root.addView(header, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(28)));

        View topDivider = new View(this);
        topDivider.setBackgroundColor(COLOR_DIVIDER);
        root.addView(topDivider, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(1))));

        // Scrollable icon-only list (no screenshot thumbnails)
        mListView = new ListView(this);
        mListView.setBackgroundColor(Color.TRANSPARENT);
        mListView.setDivider(new ColorDrawable(Color.TRANSPARENT));
        mListView.setDividerHeight(dp(4));
        mListView.setSelector(new ColorDrawable(Color.TRANSPARENT));
        mListView.setPadding(dp(6), dp(4), dp(6), dp(4));
        mListView.setClipToPadding(false);
        mListView.setFocusable(false);
        mListView.setFocusableInTouchMode(false);
        mListView.setOverScrollMode(View.OVER_SCROLL_NEVER);
        mListView.setCacheColorHint(Color.TRANSPARENT);
        mAdapter = new TaskListAdapter();
        mListView.setAdapter(mAdapter);
        mListView.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                mSelectedIndex = position;
                launchTaskAt(position);
            }
        });
        root.addView(mListView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // Empty state
        mEmptyView = new TextView(this);
        mEmptyView.setText("No recent apps");
        mEmptyView.setTextColor(COLOR_MUTED_TEXT);
        mEmptyView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        mEmptyView.setGravity(Gravity.CENTER);
        mEmptyView.setVisibility(View.GONE);
        root.addView(mEmptyView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        View bottomDivider = new View(this);
        bottomDivider.setBackgroundColor(COLOR_DIVIDER);
        root.addView(bottomDivider, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(1))));

        // Compact keypad hint bar
        TextView hint = new TextView(this);
        hint.setText("OK:Open  *:Close  #:All");
        hint.setTextColor(COLOR_HINT_TEXT);
        hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        hint.setGravity(Gravity.CENTER);
        hint.setBackgroundColor(COLOR_BAR_BG);
        hint.setSingleLine(true);
        root.addView(hint, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(22)));

        return root;
    }

    private void updateRecentsTasks() {
        RecentsTaskLoader loader = RecentsTaskLoader.getInstance();
        RecentsTaskLoadPlan plan = Recents.consumeInstanceLoadPlan();
        if (plan == null) {
            plan = loader.createLoadPlan(this);
        }
        if (!plan.hasTasks()) {
            loader.preloadTasks(plan, mConfig.launchedFromHome);
        }

        // Load only app icons/labels; never allocate heavyweight screenshot thumbnails.
        RecentsTaskLoadPlan.Options loadOpts = new RecentsTaskLoadPlan.Options();
        loadOpts.runningTaskId = mConfig.launchedToTaskId;
        loadOpts.numVisibleTasks = MAX_VISIBLE_TASKS;
        loadOpts.numVisibleTaskThumbnails = 0;
        loadOpts.loadIcons = true;
        loadOpts.loadThumbnails = false;
        loader.loadTasks(this, plan, loadOpts);

        mTasks.clear();
        ArrayList<TaskStack> stacks = plan.getAllTaskStacks();
        for (int s = stacks.size() - 1; s >= 0; s--) {
            ArrayList<Task> stackTasks = stacks.get(s).getTasks();
            // TaskStack is ordered oldest -> newest; reverse so newest is at index 0.
            for (int i = stackTasks.size() - 1; i >= 0; i--) {
                Task t = stackTasks.get(i);
                if (t.key.id == mConfig.launchedToTaskId) {
                    t.isLaunchTarget = true;
                }
                mTasks.add(t);
            }
        }

        mConfig.launchedWithNoRecentTasks = mTasks.isEmpty();

        // When opened from inside an app, pre-select the previous app for fast toggling.
        if (!mConfig.launchedFromHome && mTasks.size() > 1
                && mTasks.get(0).key.id == mConfig.launchedToTaskId) {
            mSelectedIndex = 1;
        } else {
            mSelectedIndex = 0;
        }

        refreshListUi();
        MetricsLogger.histogram(this, "overview_task_count", mTasks.size());
    }

    private void refreshListUi() {
        int count = mTasks.size();
        mCountView.setText(String.valueOf(count));
        if (count == 0) {
            mListView.setVisibility(View.GONE);
            mEmptyView.setVisibility(View.VISIBLE);
            mSelectedIndex = 0;
            return;
        }
        if (mSelectedIndex >= count) {
            mSelectedIndex = count - 1;
        }
        if (mSelectedIndex < 0) {
            mSelectedIndex = 0;
        }
        mEmptyView.setVisibility(View.GONE);
        mListView.setVisibility(View.VISIBLE);
        mAdapter.notifyDataSetChanged();
        mListView.setSelection(mSelectedIndex);
    }

    private void moveSelection(int delta) {
        int count = mTasks.size();
        if (count == 0) {
            return;
        }
        mSelectedIndex = (mSelectedIndex + delta + count) % count;
        mAdapter.notifyDataSetChanged();
        mListView.smoothScrollToPosition(mSelectedIndex);
    }

    private String getTaskLabel(Task task) {
        if (!TextUtils.isEmpty(task.activityLabel)) {
            return task.activityLabel;
        }
        if (task.key != null && task.key.baseIntent != null
                && task.key.baseIntent.getComponent() != null) {
            return task.key.baseIntent.getComponent().getPackageName();
        }
        return "App";
    }

    private void launchTaskAt(int index) {
        if (index < 0 || index >= mTasks.size()) {
            dismissRecentsToHome();
            return;
        }
        Task task = mTasks.get(index);
        SystemServicesProxy ssp = RecentsTaskLoader.getInstance().getSystemServicesProxy();
        if (!ssp.startActivityFromRecents(this, task.key.id, getTaskLabel(task), null)) {
            dismissRecentsToHome();
            return;
        }
        finish();
        overridePendingTransition(0, 0);
    }

    private void launchSelectedTaskOrHome() {
        if (mTasks.isEmpty()) {
            dismissRecentsToHome();
        } else {
            launchTaskAt(mSelectedIndex);
        }
    }

    private void dismissSelectedTask() {
        if (mTasks.isEmpty()) {
            return;
        }
        Task task = mTasks.remove(mSelectedIndex);
        SystemServicesProxy ssp = RecentsTaskLoader.getInstance().getSystemServicesProxy();
        ssp.removeTask(task.key.id);
        MetricsLogger.histogram(this, "overview_task_dismissed_source",
                Constants.Metrics.DismissSourceKeyboard);
        if (mTasks.isEmpty()) {
            dismissRecentsToHome();
        } else {
            refreshListUi();
        }
    }

    private void dismissAllTasks() {
        SystemServicesProxy ssp = RecentsTaskLoader.getInstance().getSystemServicesProxy();
        for (int i = 0; i < mTasks.size(); i++) {
            ssp.removeTask(mTasks.get(i).key.id);
        }
        mTasks.clear();
        dismissRecentsToHome();
    }

    private void dismissRecentsToHome() {
        Intent homeIntent = new Intent(Intent.ACTION_MAIN, null);
        homeIntent.addCategory(Intent.CATEGORY_HOME);
        homeIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
        try {
            startActivityAsUser(homeIntent, UserHandle.CURRENT);
        } catch (Exception e) {
            Console.logError(this, "Unable to launch Home");
        }
        finish();
        overridePendingTransition(0, 0);
    }

    /** Called by RecentsResizeTaskDialog when closing Recents without animation. */
    void dismissRecentsToHomeWithoutTransitionAnimation() {
        finish();
        overridePendingTransition(0, 0);
    }

    @Override
    public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        overridePendingTransition(0, 0);
        RecentsTaskLoader.initialize(this);
        SystemServicesProxy ssp = RecentsTaskLoader.getInstance().getSystemServicesProxy();
        mConfig = RecentsConfiguration.reinitialize(this, ssp);

        setContentView(buildContentView());

        IntentFilter filter = new IntentFilter();
        filter.addAction(Intent.ACTION_SCREEN_OFF);
        registerReceiver(mSystemBroadcastReceiver, filter);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
    }

    @Override
    protected void onStart() {
        super.onStart();
        overridePendingTransition(0, 0);
        MetricsLogger.visible(this, MetricsLogger.OVERVIEW_ACTIVITY);
        RecentsTaskLoader loader = RecentsTaskLoader.getInstance();
        SystemServicesProxy ssp = loader.getSystemServicesProxy();
        Recents.notifyVisibilityChanged(this, ssp, true);

        IntentFilter filter = new IntentFilter();
        filter.addAction(Recents.ACTION_HIDE_RECENTS_ACTIVITY);
        filter.addAction(Recents.ACTION_TOGGLE_RECENTS_ACTIVITY);
        filter.addAction(Recents.ACTION_START_ENTER_ANIMATION);
        registerReceiver(mServiceBroadcastReceiver, filter);

        updateRecentsTasks();
    }

    @Override
    protected void onStop() {
        super.onStop();
        MetricsLogger.hidden(this, MetricsLogger.OVERVIEW_ACTIVITY);
        RecentsTaskLoader loader = RecentsTaskLoader.getInstance();
        SystemServicesProxy ssp = loader.getSystemServicesProxy();
        Recents.notifyVisibilityChanged(this, ssp, false);

        unregisterReceiver(mServiceBroadcastReceiver);

        mConfig.launchedFromHome = false;
        mConfig.launchedFromSearchHome = false;
        mConfig.launchedFromAppWithThumbnail = false;
        mConfig.launchedToTaskId = -1;
        mConfig.launchedWithAltTab = false;
        mConfig.launchedHasConfigurationChanged = false;
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        unregisterReceiver(mSystemBroadcastReceiver);
    }

    @Override
    public void onTrimMemory(int level) {
        RecentsTaskLoader loader = RecentsTaskLoader.getInstance();
        if (loader != null) {
            loader.onTrimMemory(level);
        }
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        switch (keyCode) {
            case KeyEvent.KEYCODE_TAB: {
                long now = SystemClock.elapsedRealtime();
                if (event.getRepeatCount() <= 0 || (now - mLastTabKeyEventTime) > 200) {
                    moveSelection(event.isShiftPressed() ? -1 : 1);
                    mLastTabKeyEventTime = now;
                }
                return true;
            }
            case KeyEvent.KEYCODE_DPAD_UP:
                moveSelection(-1);
                return true;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                moveSelection(1);
                return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
                launchSelectedTaskOrHome();
                return true;
            case KeyEvent.KEYCODE_DEL:
            case KeyEvent.KEYCODE_FORWARD_DEL:
            case KeyEvent.KEYCODE_STAR:
            case KeyEvent.KEYCODE_DPAD_LEFT:
                dismissSelectedTask();
                return true;
            case KeyEvent.KEYCODE_POUND:
            case KeyEvent.KEYCODE_MENU:
                dismissAllTasks();
                return true;
            default:
                return super.onKeyDown(keyCode, event);
        }
    }

    @Override
    public void onBackPressed() {
        if (mConfig.launchedFromHome || mTasks.isEmpty()) {
            dismissRecentsToHome();
            return;
        }
        // Return to the app Recents was launched from if still present.
        for (int i = 0; i < mTasks.size(); i++) {
            if (mTasks.get(i).key.id == mConfig.launchedToTaskId) {
                launchTaskAt(i);
                return;
            }
        }
        dismissRecentsToHome();
    }

    private final class TaskListAdapter extends BaseAdapter {
        @Override
        public int getCount() {
            return mTasks.size();
        }

        @Override
        public Task getItem(int position) {
            return mTasks.get(position);
        }

        @Override
        public long getItemId(int position) {
            return mTasks.get(position).key.id;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            LinearLayout row;
            ImageView icon;
            TextView label;
            if (convertView instanceof LinearLayout) {
                row = (LinearLayout) convertView;
                icon = (ImageView) row.getChildAt(0);
                label = (TextView) row.getChildAt(1);
            } else {
                row = new LinearLayout(RecentsActivity.this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(dp(8), dp(6), dp(8), dp(6));
                row.setMinimumHeight(dp(44));

                icon = new ImageView(RecentsActivity.this);
                icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
                LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(dp(28), dp(28));
                iconLp.rightMargin = dp(8);
                row.addView(icon, iconLp);

                label = new TextView(RecentsActivity.this);
                label.setSingleLine(true);
                label.setEllipsize(TextUtils.TruncateAt.END);
                label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
                LinearLayout.LayoutParams labelLp = new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                row.addView(label, labelLp);
            }

            Task task = mTasks.get(position);
            Drawable d = task.activityIcon;
            if (d != null) {
                icon.setImageDrawable(d);
            } else {
                icon.setImageResource(android.R.drawable.sym_def_app_icon);
            }
            label.setText(getTaskLabel(task));

            boolean selected = (position == mSelectedIndex);
            GradientDrawable bg = new GradientDrawable();
            bg.setShape(GradientDrawable.RECTANGLE);
            bg.setCornerRadius(dp(6));
            bg.setColor(selected ? COLOR_ROW_FOCUS_FILL : COLOR_ROW_NORMAL_FILL);
            bg.setStroke(Math.max(1, dp(selected ? 2 : 1)),
                    selected ? COLOR_ROW_FOCUS_STROKE : COLOR_ROW_NORMAL_STROKE);
            row.setBackground(bg);

            label.setTextColor(selected ? COLOR_ROW_FOCUS_TEXT : COLOR_ROW_NORMAL_TEXT);
            label.setTypeface(selected ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            return row;
        }
    }
}
