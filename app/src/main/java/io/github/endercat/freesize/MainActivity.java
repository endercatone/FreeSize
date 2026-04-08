package io.github.endercat.freesize;

import android.app.Activity;
import android.app.AlertDialog;
import android.os.Bundle;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.RadioGroup;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.util.List;
import java.util.Locale;

public final class MainActivity extends Activity {
    private static final int MAX_RATIO_PROGRESS = 450;

    private View mGuideHost;
    private Switch mEnableSwitch;
    private RadioGroup mModeGroup;
    private SeekBar mRatioSeekBar;
    private TextView mRatioValueView;
    private TextView mPreviewLabelView;
    private TextView mBoundaryBadgeView;
    private View mPreviewTopView;
    private View mPreviewBottomView;
    private View mBoundaryLineView;
    private View mControlSheetView;
    private Button mApplyButton;
    private LinearLayout mAppRuleListView;
    private TextView mAppRuleEmptyView;
    private Button mAddRuleButton;
    private int mSheetBaseLeftMargin;
    private int mSheetBaseTopMargin;
    private int mSheetBaseRightMargin;
    private int mSheetBaseBottomMargin;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        configureEdgeToEdge();
        setContentView(R.layout.activity_main);

        mGuideHost = findViewById(R.id.guide_host);
        mEnableSwitch = findViewById(R.id.enable_switch);
        mModeGroup = findViewById(R.id.mode_group);
        mRatioSeekBar = findViewById(R.id.ratio_seekbar);
        mRatioValueView = findViewById(R.id.ratio_value);
        mPreviewLabelView = findViewById(R.id.preview_label);
        mBoundaryBadgeView = findViewById(R.id.boundary_badge);
        mPreviewTopView = findViewById(R.id.preview_top);
        mPreviewBottomView = findViewById(R.id.preview_bottom);
        mBoundaryLineView = findViewById(R.id.boundary_line);
        mControlSheetView = findViewById(R.id.control_sheet);
        mApplyButton = findViewById(R.id.apply_button);
        mAppRuleListView = findViewById(R.id.app_rule_list);
        mAppRuleEmptyView = findViewById(R.id.app_rule_empty);
        mAddRuleButton = findViewById(R.id.add_rule_button);

        rememberControlSheetMargins();
        applyWindowInsets();
        mRatioSeekBar.setMax(MAX_RATIO_PROGRESS);
        reloadState();
        mGuideHost.addOnLayoutChangeListener((v, left, top, right, bottom, oldLeft, oldTop,
                oldRight, oldBottom) -> updatePreview());

        mEnableSwitch.setOnCheckedChangeListener((buttonView, isChecked) -> updatePreview());
        mModeGroup.setOnCheckedChangeListener((group, checkedId) -> updatePreview());
        mRatioSeekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                updatePreview();
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
            }
        });
        mApplyButton.setOnClickListener(v -> saveConfig());
        mAddRuleButton.setOnClickListener(v -> showRuleDialog(null));
    }

    @Override
    protected void onResume() {
        super.onResume();
        reloadState();
    }

    private void reloadState() {
        ModuleConfig config = ModuleConfigResolver.query(this);
        List<AppRule> appRules = ModuleConfigResolver.queryAppRules(this);
        FreeSizeLog.i("activity reloadState config=" + config + " appRuleCount=" + appRules.size());
        bindConfig(config);
        bindAppRules(appRules);
    }

    private void bindConfig(ModuleConfig config) {
        FreeSizeLog.d("activity bindConfig " + config);
        mEnableSwitch.setChecked(config.enabled);
        mModeGroup.check(config.isCutoutMode() ? R.id.mode_cutout : R.id.mode_crop);
        mRatioSeekBar.setProgress(Math.round(config.topRatio * 1000f));
        updatePreview();
    }

    private void bindAppRules(List<AppRule> appRules) {
        mAppRuleListView.removeAllViews();
        mAppRuleEmptyView.setVisibility(appRules.isEmpty() ? View.VISIBLE : View.GONE);
        LayoutInflater inflater = LayoutInflater.from(this);
        for (AppRule appRule : appRules) {
            View itemView = inflater.inflate(R.layout.item_app_rule, mAppRuleListView, false);
            TextView packageView = itemView.findViewById(R.id.rule_package_name);
            TextView summaryView = itemView.findViewById(R.id.rule_summary);
            Button editButton = itemView.findViewById(R.id.rule_edit_button);
            Button deleteButton = itemView.findViewById(R.id.rule_delete_button);
            packageView.setText(appRule.packageName);
            summaryView.setText(buildRuleSummary(appRule.config));
            editButton.setOnClickListener(v -> showRuleDialog(appRule));
            deleteButton.setOnClickListener(v -> deleteRule(appRule));
            mAppRuleListView.addView(itemView);
        }
    }

    private String buildRuleSummary(ModuleConfig config) {
        return getString(
                R.string.config_rule_summary,
                getString(config.enabled
                        ? R.string.config_rule_state_enabled
                        : R.string.config_rule_state_disabled),
                getString(config.isCutoutMode()
                        ? R.string.config_mode_cutout
                        : R.string.config_mode_crop),
                config.topRatio * 100f);
    }

    private void deleteRule(AppRule appRule) {
        ModuleConfigResolver.deleteAppRule(this, appRule.packageName);
        Toast.makeText(this, R.string.config_rule_deleted, Toast.LENGTH_SHORT).show();
        reloadState();
    }

    private void showRuleDialog(AppRule existingRule) {
        ModuleConfig initialConfig = existingRule != null
                ? existingRule.config
                : ModuleConfigResolver.query(this);
        View dialogView = LayoutInflater.from(this).inflate(R.layout.dialog_app_rule, null, false);
        EditText packageInput = dialogView.findViewById(R.id.rule_package_input);
        Switch enableSwitch = dialogView.findViewById(R.id.rule_enable_switch);
        RadioGroup modeGroup = dialogView.findViewById(R.id.rule_mode_group);
        SeekBar ratioSeekBar = dialogView.findViewById(R.id.rule_ratio_seekbar);
        TextView ratioValueView = dialogView.findViewById(R.id.rule_ratio_value);

        ratioSeekBar.setMax(MAX_RATIO_PROGRESS);
        packageInput.setText(existingRule != null ? existingRule.packageName : "");
        enableSwitch.setChecked(initialConfig.enabled);
        modeGroup.check(initialConfig.isCutoutMode() ? R.id.rule_mode_cutout : R.id.rule_mode_crop);
        ratioSeekBar.setProgress(Math.round(initialConfig.topRatio * 1000f));
        bindRatioText(ratioValueView, initialConfig.topRatio);
        ratioSeekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                bindRatioText(ratioValueView, progress / 1000f);
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
            }
        });

        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(existingRule != null ? R.string.config_edit_rule : R.string.config_add_rule)
                .setView(dialogView)
                .setNegativeButton(R.string.config_rule_cancel, null)
                .setPositiveButton(R.string.config_rule_save, null)
                .create();
        dialog.setOnShowListener(dialogInterface -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(v -> {
                    String packageName = packageInput.getText().toString().trim();
                    if (packageName.isEmpty()) {
                        Toast.makeText(
                                MainActivity.this,
                                R.string.config_rule_invalid_package,
                                Toast.LENGTH_SHORT).show();
                        return;
                    }
                    ModuleConfig config = new ModuleConfig(
                            enableSwitch.isChecked(),
                            ratioSeekBar.getProgress() / 1000f,
                            modeGroup.getCheckedRadioButtonId() == R.id.rule_mode_cutout
                                    ? ConfigContract.MODE_CUTOUT
                                    : ConfigContract.MODE_CROP);
                    ModuleConfigResolver.upsertAppRule(
                            MainActivity.this, new AppRule(packageName, config));
                    if (existingRule != null && !existingRule.packageName.equals(packageName)) {
                        ModuleConfigResolver.deleteAppRule(MainActivity.this, existingRule.packageName);
                    }
                    Toast.makeText(
                            MainActivity.this,
                            R.string.config_rule_saved,
                            Toast.LENGTH_SHORT).show();
                    dialog.dismiss();
                    reloadState();
                }));
        dialog.show();
    }

    private void bindRatioText(TextView ratioValueView, float topRatio) {
        ratioValueView.setText(getString(R.string.config_ratio_value, topRatio * 100f));
    }

    private void saveConfig() {
        ModuleConfig config = readUiConfig();
        FreeSizeLog.i("activity saveConfig " + config);
        ModuleConfigResolver.update(this, config);
        Toast.makeText(this,
                config.enabled ? R.string.config_saved : R.string.config_disabled,
                Toast.LENGTH_SHORT).show();
        reloadState();
    }

    private ModuleConfig readUiConfig() {
        return new ModuleConfig(
                mEnableSwitch.isChecked(),
                mRatioSeekBar.getProgress() / 1000f,
                mModeGroup.getCheckedRadioButtonId() == R.id.mode_cutout
                        ? ConfigContract.MODE_CUTOUT
                        : ConfigContract.MODE_CROP);
    }

    private void updatePreview() {
        ModuleConfig config = readUiConfig();
        float hiddenPercent = config.enabled ? config.topRatio * 100f : 0f;
        float visiblePercent = 100f - hiddenPercent;
        int guideHeight = mGuideHost.getHeight();
        int hiddenHeightPx = config.enabled ? Math.round(guideHeight * config.topRatio) : 0;
        int lineHeight = dpToPx(4);
        int lineTop = clamp(hiddenHeightPx - (lineHeight / 2), 0, Math.max(0, guideHeight - lineHeight));
        int badgeHeight = Math.max(mBoundaryBadgeView.getHeight(), dpToPx(30));
        int badgeTop = clamp(
                lineTop - badgeHeight - dpToPx(10),
                dpToPx(20),
                Math.max(dpToPx(20), guideHeight - badgeHeight - dpToPx(20)));

        mRatioValueView.setText(config.enabled
                ? String.format(Locale.getDefault(),
                        getString(R.string.preview_ratio_enabled), hiddenPercent)
                : getString(R.string.preview_ratio_disabled));
        mPreviewLabelView.setText(config.enabled
                ? String.format(Locale.getDefault(), "%s  %.1f%% / %.1f%%",
                        getString(config.isCutoutMode()
                                ? R.string.preview_hint_cutout
                                : R.string.preview_hint_crop),
                        hiddenPercent,
                        visiblePercent)
                : getString(R.string.preview_hint_crop));

        ViewGroup.LayoutParams topLayoutParams = mPreviewTopView.getLayoutParams();
        topLayoutParams.height = hiddenHeightPx;
        mPreviewTopView.setLayoutParams(topLayoutParams);

        FrameLayout.LayoutParams lineLayoutParams =
                (FrameLayout.LayoutParams) mBoundaryLineView.getLayoutParams();
        lineLayoutParams.width = FrameLayout.LayoutParams.MATCH_PARENT;
        lineLayoutParams.height = lineHeight;
        lineLayoutParams.topMargin = lineTop;
        lineLayoutParams.gravity = Gravity.TOP;
        mBoundaryLineView.setLayoutParams(lineLayoutParams);

        FrameLayout.LayoutParams badgeLayoutParams =
                (FrameLayout.LayoutParams) mBoundaryBadgeView.getLayoutParams();
        badgeLayoutParams.topMargin = badgeTop;
        badgeLayoutParams.gravity = Gravity.TOP | Gravity.START;
        mBoundaryBadgeView.setLayoutParams(badgeLayoutParams);
        mBoundaryBadgeView.setText(String.format(
                Locale.getDefault(),
                getString(config.isCutoutMode()
                        ? R.string.preview_boundary_badge_cutout
                        : R.string.preview_boundary_badge_crop),
                hiddenPercent));

        int guideVisibility = config.enabled ? View.VISIBLE : View.INVISIBLE;
        mBoundaryLineView.setVisibility(guideVisibility);
        mBoundaryBadgeView.setVisibility(guideVisibility);
        mPreviewTopView.setBackgroundColor(config.isCutoutMode() ? 0xFFC6D7D4 : 0xD9000000);
        mPreviewBottomView.setBackgroundColor(config.isCutoutMode() ? 0xFFE8E0CF : 0xFFE8E0CF);
        mPreviewTopView.setAlpha(config.enabled ? (config.isCutoutMode() ? 0.96f : 0.92f) : 0.18f);
        mPreviewBottomView.setAlpha(config.enabled ? 1f : 0.88f);

        FreeSizeLog.d("activity updatePreview " + config
                + " hiddenPercent=" + hiddenPercent
                + " visiblePercent=" + visiblePercent
                + " guideHeight=" + guideHeight
                + " hiddenHeightPx=" + hiddenHeightPx
                + " lineTop=" + lineTop);
    }

    private void configureEdgeToEdge() {
        Window window = getWindow();
        window.setFlags(
                WindowManager.LayoutParams.FLAG_FULLSCREEN,
                WindowManager.LayoutParams.FLAG_FULLSCREEN);
        View decorView = window.getDecorView();
        decorView.setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_FULLSCREEN);
    }

    private void rememberControlSheetMargins() {
        ViewGroup.LayoutParams layoutParams = mControlSheetView.getLayoutParams();
        if (layoutParams instanceof FrameLayout.LayoutParams frameLayoutParams) {
            mSheetBaseLeftMargin = frameLayoutParams.leftMargin;
            mSheetBaseTopMargin = frameLayoutParams.topMargin;
            mSheetBaseRightMargin = frameLayoutParams.rightMargin;
            mSheetBaseBottomMargin = frameLayoutParams.bottomMargin;
        }
    }

    private void applyWindowInsets() {
        mControlSheetView.setOnApplyWindowInsetsListener((view, insets) -> {
            ViewGroup.LayoutParams layoutParams = view.getLayoutParams();
            if (layoutParams instanceof FrameLayout.LayoutParams frameLayoutParams) {
                frameLayoutParams.leftMargin =
                        mSheetBaseLeftMargin + insets.getSystemWindowInsetLeft();
                frameLayoutParams.topMargin = mSheetBaseTopMargin;
                frameLayoutParams.rightMargin =
                        mSheetBaseRightMargin + insets.getSystemWindowInsetRight();
                frameLayoutParams.bottomMargin =
                        mSheetBaseBottomMargin + insets.getSystemWindowInsetBottom();
                view.setLayoutParams(frameLayoutParams);
            }
            return insets;
        });
        mControlSheetView.requestApplyInsets();
    }

    private int clamp(int value, int min, int max) {
        if (value < min) {
            return min;
        }
        if (value > max) {
            return max;
        }
        return value;
    }

    private int dpToPx(int dp) {
        return Math.round(getResources().getDisplayMetrics().density * dp);
    }
}
