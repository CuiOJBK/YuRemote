package com.yu.remote;

import android.app.Activity;
import android.os.Bundle;
import android.view.View;

/**
 * 上传配置教程（图文）：说明「魔搭仓库 ID」「访问令牌」在哪里获取、怎么复制填写、所需权限与注意事项。
 * 入口：魔搭上传设置页的「查看上传配置教程」按钮。教程中的网页截图已对令牌区域打码，不含真实访问令牌。
 */
public class UploadGuideActivity extends Activity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        ThemeKit.apply(this);
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_upload_guide);
        ThemeKit.applyWindow(this);

        findViewById(R.id.guideBackButton).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });
    }
}
