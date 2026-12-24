package com.yu.remote;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextPaint;
import android.text.method.LinkMovementMethod;
import android.text.style.ClickableSpan;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import android.widget.Toast;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 上传配置教程（图文）：说明「魔搭仓库 ID」「访问令牌」在哪里获取、怎么复制填写、所需权限与注意事项。
 * 入口：魔搭上传设置页的「查看上传配置教程」按钮。教程中的网页截图已对令牌区域打码，不含真实访问令牌。
 *
 * 链接处理：教程文案里的魔搭社区网址（https://www.modelscope.cn…）显示为主题蓝色、可点击，
 * 点击后用系统默认浏览器打开（ACTION_VIEW）；只加样式，不改动原教程文案与链接地址。
 */
public class UploadGuideActivity extends Activity {

    /** 匹配教程文案中的 http(s) 网址（遇到空白或中文标点结束，允许路径里含中文）。 */
    private static final Pattern URL_PATTERN = Pattern.compile("https?://[^\\s，。；、）)]+");
    /** 黏在网址末尾时需剪掉的标点。 */
    private static final String TRAILING_PUNCT = ".,;:!?，。；：！？、）)";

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
        linkifyGuideUrls(findViewById(android.R.id.content));
    }

    private void linkifyGuideUrls(View view) {
        if (view instanceof TextView) {
            applyUrlSpans((TextView) view);
            return;
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                linkifyGuideUrls(group.getChildAt(i));
            }
        }
    }

    /** 把文本里的网址染成主题蓝色并设为可点击（不改动原字符串内容与网址本身）。 */
    private void applyUrlSpans(TextView tv) {
        CharSequence cs = tv.getText();
        if (cs == null) {
            return;
        }
        String s = cs.toString();
        if (!s.contains("://")) {
            return;
        }
        Matcher m = URL_PATTERN.matcher(s);
        SpannableStringBuilder ssb = null;
        while (m.find()) {
            int start = m.start();
            int end = m.end();
            while (end > start && TRAILING_PUNCT.indexOf(s.charAt(end - 1)) >= 0) {
                end--;
            }
            if (end <= start) {
                continue;
            }
            if (ssb == null) {
                ssb = new SpannableStringBuilder(cs);
            }
            final String url = s.substring(start, end);
            ssb.setSpan(new ClickableSpan() {
                @Override
                public void onClick(View widget) {
                    openWithBrowser(url);
                }

                @Override
                public void updateDrawState(TextPaint ds) {
                    super.updateDrawState(ds);
                    ds.setColor(ThemeKit.color(UploadGuideActivity.this, R.attr.yu_action_blue));
                    ds.setUnderlineText(true);
                }
            }, start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        if (ssb != null) {
            tv.setText(ssb);
            tv.setMovementMethod(LinkMovementMethod.getInstance());
            tv.setHighlightColor(Color.TRANSPARENT);
        }
    }

    /** 用系统默认浏览器打开网址（无浏览器时提示，不影响其它功能）。 */
    private void openWithBrowser(String url) {
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            intent.addCategory(Intent.CATEGORY_BROWSABLE);
            startActivity(intent);
        } catch (Exception e) {
            Toast.makeText(this, R.string.guide_open_link_failed, Toast.LENGTH_SHORT).show();
        }
    }
}
