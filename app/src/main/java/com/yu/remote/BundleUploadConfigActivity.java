package com.yu.remote;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.View;
import android.widget.EditText;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

/**
 * 魔搭上传设置页（M2）：填写「魔搭仓库 ID」「访问令牌」、记住开关、一键创建私有仓库、清除配置。
 * 不预填仓库名；令牌输入框为密码样式（不明文显示）；令牌不写日志、不出现在任何提示里。
 */
public class BundleUploadConfigActivity extends Activity {

    private final Handler main = new Handler(Looper.getMainLooper());
    private EditText repoInput;
    private EditText tokenInput;
    private Switch rememberSwitch;
    private TextView statusView;
    private TextView createRepoButton;
    private boolean creating;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        ThemeKit.apply(this);
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_bundle_upload_config);
        ThemeKit.applyWindow(this);

        repoInput = (EditText) findViewById(R.id.uploadRepoInput);
        tokenInput = (EditText) findViewById(R.id.uploadTokenInput);
        rememberSwitch = (Switch) findViewById(R.id.uploadRememberSwitch);
        statusView = (TextView) findViewById(R.id.uploadConfigStatus);
        createRepoButton = (TextView) findViewById(R.id.uploadCreateRepoButton);

        findViewById(R.id.uploadConfigBack).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });
        findViewById(R.id.uploadSaveButton).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                saveConfig();
            }
        });
        findViewById(R.id.uploadClearButton).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                confirmClear();
            }
        });
        createRepoButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                createRepo();
            }
        });
        findViewById(R.id.uploadGuideButton).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startActivity(new Intent(BundleUploadConfigActivity.this, UploadGuideActivity.class));
            }
        });

        BundleUploadConfig.Config cfg = BundleUploadConfig.load(this);
        boolean imported = false;
        String importedFrom = null;
        if (!BundleUploadConfig.isAutoImportDone(this)) {
            // 首次打开：本地还没有已保存的配置时，尝试从 Download/YUv2资产包/ 里含仓库 ID 与访问令牌的 .json 自动导入
            if (TextUtils.isEmpty(cfg.repoId) || TextUtils.isEmpty(cfg.token)) {
                importedFrom = BundleUploadConfig.autoImportFromDir(this);
                if (importedFrom != null) {
                    cfg = BundleUploadConfig.load(this);
                    imported = true;
                }
            }
            // 只检查一次：之后打开不再自动导入，避免覆盖用户已填写的配置
            BundleUploadConfig.markAutoImportDone(this);
        }
        repoInput.setText(cfg.repoId);
        tokenInput.setText(cfg.token);
        rememberSwitch.setChecked(cfg.remember);
        updateStatus();
        if (imported) {
            toast(getString(R.string.upload_config_imported, importedFrom));
        }
    }

    private void updateStatus() {
        BundleUploadConfig.Config cfg = BundleUploadConfig.load(this);
        if (TextUtils.isEmpty(cfg.repoId) && TextUtils.isEmpty(cfg.token)) {
            statusView.setText(R.string.bundle_upload_status_empty);
        } else if (cfg.remember) {
            statusView.setText(getString(R.string.bundle_upload_status_saved,
                    TextUtils.isEmpty(cfg.repoId) ? "--" : cfg.repoId));
        } else {
            statusView.setText(getString(R.string.bundle_upload_status_session,
                    TextUtils.isEmpty(cfg.repoId) ? "--" : cfg.repoId));
        }
    }

    private void saveConfig() {
        String repo = repoInput.getText().toString().trim();
        String token = tokenInput.getText().toString().trim();
        if (BundleUploadRules.parseRepoId(repo) == null) {
            toast(getString(R.string.bundle_upload_repo_invalid));
            return;
        }
        if (TextUtils.isEmpty(token)) {
            toast(getString(R.string.bundle_upload_token_required));
            return;
        }
        try {
            BundleUploadConfig.save(this, repo, token, rememberSwitch.isChecked());
            repoInput.setText(repo);
            toast(getString(R.string.bundle_upload_saved));
            updateStatus();
        } catch (Exception e) {
            toast("保存失败：" + e.getMessage());
        }
    }

    private void confirmClear() {
        new AlertDialog.Builder(this)
                .setTitle(R.string.bundle_upload_clear_confirm_title)
                .setMessage(R.string.bundle_upload_clear_confirm_msg)
                .setNegativeButton(R.string.action_cancel, null)
                .setPositiveButton(R.string.action_confirm_done, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        BundleUploadConfig.clear(BundleUploadConfigActivity.this);
                        repoInput.setText("");
                        tokenInput.setText("");
                        rememberSwitch.setChecked(true);
                        updateStatus();
                        toast(getString(R.string.bundle_upload_cleared));
                    }
                })
                .show();
    }

    /** 一键创建仓库（Q3）：用当前输入的仓库 ID 与令牌创建私有仓库；仓库名输入框永不预填。 */
    private void createRepo() {
        if (creating) {
            return;
        }
        final String repo = repoInput.getText().toString().trim();
        final String token = tokenInput.getText().toString().trim();
        final String[] parsed = BundleUploadRules.parseRepoId(repo);
        if (parsed == null) {
            toast(getString(R.string.bundle_upload_repo_invalid));
            return;
        }
        if (TextUtils.isEmpty(token)) {
            toast(getString(R.string.bundle_upload_token_required));
            return;
        }
        creating = true;
        setCreateEnabled(false);
        createRepoButton.setText(R.string.bundle_upload_creating_repo);
        final String owner = parsed[0];
        final String repoName = parsed[1];
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    ModelScopeWriteClient.createRepo(owner, repoName, token);
                    main.post(new Runnable() {
                        @Override
                        public void run() {
                            creating = false;
                            if (isFinishing()) {
                                return;
                            }
                            createRepoButton.setText(R.string.bundle_upload_create_repo);
                            setCreateEnabled(true);
                            toast(getString(R.string.bundle_upload_repo_created, repo));
                        }
                    });
                } catch (final ModelScopeWriteClient.WriteException e) {
                    main.post(new Runnable() {
                        @Override
                        public void run() {
                            creating = false;
                            if (isFinishing()) {
                                return;
                            }
                            createRepoButton.setText(R.string.bundle_upload_create_repo);
                            setCreateEnabled(true);
                            toast(e.getMessage());
                        }
                    });
                }
            }
        }, "bundle-create-repo").start();
    }

    private void setCreateEnabled(boolean enabled) {
        createRepoButton.setEnabled(enabled);
        createRepoButton.setAlpha(enabled ? 1f : 0.5f);
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }
}
