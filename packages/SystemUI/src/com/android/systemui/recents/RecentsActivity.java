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
import android.view.Window;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import com.android.internal.logging.MetricsLogger;
import com.android.systemui.R;
import com.android.systemui.recents.misc.Console;
import com.android.systemui.recents.misc.SystemServicesProxy;
import com.android.systemui.recents.model.RecentsTaskLoadPlan;
import com.android.systemui.recents.model.RecentsTaskLoader;
import com.android.systemui.recents.model.Task;
import com.android.systemui.recents.model.TaskStack;

import java.util.ArrayList;

/**
 * Lightweight Material list Recents switcher styled like the Trebuchet app
 * drawer floating over the live wallpaper, for low-RAM and keypad use.
 */
public class RecentsActivity extends Activity {

    private static final int MAX_VISIBLE_TASKS = 16;

    // Android 6.0.1 Material light drawer palette over transparent wallpaper window
    private static final int COLOR_SCRIM = 0x40000000;
    private static final int COLOR_PANEL = 0xF2FAFAFA;
    private static final int COLOR_PANEL_BORDER = 0x22000000;
    private static final int COLOR_ROW_FOCUSED = 0x1F000000;
    private static final int COLOR_DIVIDER = 0x14000000;
    private static final int COLOR_ACCENT = 0xFF009688;
    private static final int COLOR_TEXT_PRIMARY = 0xDE000000;
    private static final int COLOR_TEXT_SECONDARY = 0x8A000000;

    RecentsConfiguration mConfig;
    long mLastTabKeyEventTime;

    private final ArrayList<Task> mTasks = new ArrayList<Task>();
    private TaskListAdapter mAdapter;
    private ListView mListView;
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
        root.setBackgroundColor(COLOR_SCRIM);
        root.setFitsSystemWindows(true);
        root.setPadding(dp(8), dp(8), dp(8), dp(8));
        root.setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Floating drawer panel over wallpaper (matches Trebuchet AllApps card)
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable panelBg = new GradientDrawable();
        panelBg.setColor(COLOR_PANEL);
        panelBg.setCornerRadius(dp(2));
        panelBg.setStroke(1, COLOR_PANEL_BORDER);
        panel.setBackground(panelBg);
        panel.setClipToOutline(true);
        root.addView(panel, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // Clean header inside drawer card
        TextView title = new TextView(this);
        title.setText("Recent apps");
        title.setTextColor(COLOR_TEXT_PRIMARY);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        title.setGravity(Gravity.CENTER_VERTICAL);
        title.setSingleLine(true);
        title.setPadding(dp(12), 0, dp(12), 0);
        panel.addView(title, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(36)));

        View headerDivider = new View(this);
        headerDivider.setBackgroundColor(COLOR_DIVIDER);
        panel.addView(headerDivider, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 1));

        // Icon + app name list
        mListView = new ListView(this);
        mListView.setBackgroundColor(Color.TRANSPARENT);
        mListView.setDivider(new ColorDrawable(COLOR_DIVIDER));
        mListView.setDividerHeight(1);
        mListView.setSelector(new ColorDrawable(Color.TRANSPARENT));
        mListView.setPadding(0, 0, 0, 0);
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
        panel.addView(mListView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // Empty state using AOSP string
        mEmptyView = new TextView(this);
        mEmptyView.setText(R.string.recents_empty_message);
        mEmptyView.setTextColor(COLOR_TEXT_SECONDARY);
        mEmptyView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        mEmptyView.setGravity(Gravity.CENTER);
        mEmptyView.setPadding(dp(16), 0, dp(16), 0);
        mEmptyView.setVisibility(View.GONE);
        panel.addView(mEmptyView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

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

        Window window = getWindow();
        if (window != null) {
            window.setStatusBarColor(COLOR_SCRIM);
            window.setNavigationBarColor(COLOR_SCRIM);
        }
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
            View indicator;
            ImageView icon;
            TextView label;
            if (convertView instanceof LinearLayout) {
                row = (LinearLayout) convertView;
                indicator = row.getChildAt(0);
                icon = (ImageView) row.getChildAt(1);
                label = (TextView) row.getChildAt(2);
            } else {
                row = new LinearLayout(RecentsActivity.this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setMinimumHeight(dp(44));
                row.setPadding(0, 0, dp(12), 0);

                indicator = new View(RecentsActivity.this);
                row.addView(indicator, new LinearLayout.LayoutParams(
                        dp(3), ViewGroup.LayoutParams.MATCH_PARENT));

                icon = new ImageView(RecentsActivity.this);
                icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
                LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(dp(28), dp(28));
                iconLp.leftMargin = dp(11);
                iconLp.rightMargin = dp(12);
                row.addView(icon, iconLp);

                label = new TextView(RecentsActivity.this);
                label.setSingleLine(true);
                label.setEllipsize(TextUtils.TruncateAt.END);
                label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
                label.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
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
            row.setBackgroundColor(selected ? COLOR_ROW_FOCUSED : Color.TRANSPARENT);
            indicator.setBackgroundColor(selected ? COLOR_ACCENT : Color.TRANSPARENT);
            label.setTextColor(COLOR_TEXT_PRIMARY);
            return row;
        }
    }
}
