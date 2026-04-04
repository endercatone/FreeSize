package io.github.endercat.freesize;

import android.app.Activity;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

public final class MainActivity extends Activity {
    private static final int MAX_RATIO_PROGRESS = 450;

    private Switch mEnableSwitch;
    private SeekBar mRatioSeekBar;
    private TextView mRatioValueView;
    private View mPreviewTopView;
    private View mPreviewBottomView;
    private Button mApplyButton;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        mEnableSwitch = findViewById(R.id.enable_switch);
        mRatioSeekBar = findViewById(R.id.ratio_seekbar);
        mRatioValueView = findViewById(R.id.ratio_value);
        mPreviewTopView = findViewById(R.id.preview_top);
        mPreviewBottomView = findViewById(R.id.preview_bottom);
        mApplyButton = findViewById(R.id.apply_button);

        mRatioSeekBar.setMax(MAX_RATIO_PROGRESS);
        ModuleConfig config = ModuleConfigResolver.query(this);
        FreeSizeLog.i("activity onCreate config=" + config);
        bindConfig(config);

        mEnableSwitch.setOnCheckedChangeListener((buttonView, isChecked) -> updatePreview());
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
    }

    private void bindConfig(ModuleConfig config) {
        FreeSizeLog.d("activity bindConfig " + config);
        mEnableSwitch.setChecked(config.enabled);
        mRatioSeekBar.setProgress(Math.round(config.topRatio * 1000f));
        updatePreview();
    }

    private void saveConfig() {
        ModuleConfig config = readUiConfig();
        FreeSizeLog.i("activity saveConfig " + config);
        ModuleConfigResolver.update(this, config);
        Toast.makeText(this,
                config.enabled ? R.string.config_saved : R.string.config_disabled,
                Toast.LENGTH_SHORT).show();
    }

    private ModuleConfig readUiConfig() {
        return new ModuleConfig(mEnableSwitch.isChecked(), mRatioSeekBar.getProgress() / 1000f);
    }

    private void updatePreview() {
        ModuleConfig config = readUiConfig();
        float hiddenPercent = config.enabled ? config.topRatio * 100f : 0f;
        float visiblePercent = 100f - hiddenPercent;
        mRatioValueView.setText(String.format(
                "%1$.1f%% / %2$.1f%%", hiddenPercent, visiblePercent));

        float hiddenWeight = config.enabled ? Math.max(0.001f, config.topRatio) : 0.001f;
        float visibleWeight = Math.max(0.001f, 1f - (config.enabled ? config.topRatio : 0f));

        ViewGroup.LayoutParams topLayoutParams = mPreviewTopView.getLayoutParams();
        if (topLayoutParams instanceof android.widget.LinearLayout.LayoutParams topParams) {
            topParams.weight = hiddenWeight;
            topParams.height = 0;
            mPreviewTopView.setLayoutParams(topParams);
        }

        ViewGroup.LayoutParams bottomLayoutParams = mPreviewBottomView.getLayoutParams();
        if (bottomLayoutParams instanceof android.widget.LinearLayout.LayoutParams bottomParams) {
            bottomParams.weight = visibleWeight;
            bottomParams.height = 0;
            mPreviewBottomView.setLayoutParams(bottomParams);
        }

        mPreviewTopView.setAlpha(config.enabled ? 1f : 0.2f);
        FreeSizeLog.d("activity updatePreview " + config
                + " hiddenPercent=" + hiddenPercent
                + " visiblePercent=" + visiblePercent);
    }
}
